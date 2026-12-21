import { beforeEach, describe, expect, it, vi } from 'vitest';
import { pdca, type Plan, type PlanDetails, type PlanInstrument, type Subdoel } from '../shared/api';
import { recordEvaluationChange } from '../shared/evaluationSession';
import { doelenActies, registratieSamenvatting } from './doelenActies';
import { doelenModel } from './useDoelenModel';

vi.mock('../shared/api', () => ({
  heeftStartActie: vi.fn(),
  pdca: {
    doelen: { toevoegen: vi.fn(), wijzigen: vi.fn(), starten: vi.fn(), afronden: vi.fn(), afbreken: vi.fn(), verwijderen: vi.fn() },
    doeldetails: { upsert: vi.fn() },
    instrumentdetails: { upsert: vi.fn() },
    instrumenten: { starten: vi.fn() },
  },
}));
vi.mock('../shared/evaluationSession', () => ({ recordEvaluationChange: vi.fn() }));
// The model is built from loaded data here; loading itself is usePlanData's.
vi.mock('../shared/usePlanData', () => ({ usePlanData: vi.fn() }));

const PLAN = { uuid: 'plan-1', naam: 'Plan Erika', status: 'vastgesteld' } as Plan;
const DETAILS = { planUuid: 'plan-1', subjectUuid: 'subject-1', subjectType: 'PERSON', subjectSleutel: '999993653' } as PlanDetails;
const SUBDOEL: Subdoel = {
  uuid: 'sub-1', naam: 'Cv maken', status: 'gestart', omschrijving: 'Oud', beoogdeStartdatum: '2027-01-01', beoogdeEinddatum: '2027-03-01',
  notitieIntern: 'Intern', notitieExtern: '',
};
const INSTRUMENT: PlanInstrument = {
  uuid: 'prod-1', naam: 'Taalcursus', status: 'actief', startDatum: '2027-01-10', eindDatum: null, producttypeUuid: 'pt-1',
  producttypeCode: 'TAAL', producttypeNaam: 'Taalcursus', subdoelUuid: 'sub-1', uren: 4, dossier: null,
  details: {
    instrumentUuid: 'prod-1', planUuid: 'plan-1', resultaat: null, effectiviteitScore: 3, effectiviteitToelichting: null,
    afbreekReden: null, interneNotitie: null, externeNotitie: null,
  },
};

const model = (instrumenten: PlanInstrument[] = [INSTRUMENT]) => doelenModel(PLAN, DETAILS, {
  structuur: { positie: null, hoofddoel: null, subdoelen: [SUBDOEL] },
  doelDetails: [{ doelUuid: 'sub-1', planUuid: 'plan-1', sortering: 0, voortgangStatus: 'OP_KOERS' }],
  acties: [], instrumenten,
}, [{ code: 'OP_KOERS', naam: 'Op koers', betekenis: 'GAAT_GOED' }], { subdoelMapping: null });

const vastgelegd = () => vi.mocked(recordEvaluationChange).mock.calls.map(([, w]) => w);

beforeEach(() => vi.resetAllMocks());

describe('bewaarDoel', () => {
  it('adds a subdoel through the backend and records it by the name it got', async () => {
    vi.mocked(pdca.doelen.toevoegen).mockResolvedValue({ uuid: 'sub-2', naam: 'Taalcursus 2', status: 'gepland' });
    await doelenActies(model()).bewaarDoel(null, {
      subdoeltypeUuid: 'st-1', omschrijving: 'Nederlands', beoogdeStartdatum: '2027-02-01', beoogdeEinddatum: '',
    });

    expect(pdca.doelen.toevoegen).toHaveBeenCalledWith({
      planUuid: 'plan-1', subdoeltypeUuid: 'st-1', omschrijving: 'Nederlands', beoogdeStartdatum: '2027-02-01', beoogdeEinddatum: null,
    });
    expect(vastgelegd()).toEqual([expect.objectContaining({ subjectType: 'SUBDOEL', subjectUuid: 'sub-2', subjectTitel: 'Taalcursus 2', soort: 'SUBDOEL_TOEGEVOEGD' })]);
  });

  it('changes only what changed, in one call, and records each change', async () => {
    await doelenActies(model()).bewaarDoel(SUBDOEL, {
      subdoeltypeUuid: '', omschrijving: 'Nieuw', beoogdeStartdatum: '2027-01-01', beoogdeEinddatum: '2027-04-01',
    });

    expect(pdca.doelen.wijzigen).toHaveBeenCalledWith('sub-1', { omschrijving: 'Nieuw', beoogdeEinddatum: '2027-04-01' });
    expect(vastgelegd().map(w => [w.soort, w.vanWaarde, w.naarWaarde])).toEqual([
      ['BEOOGDE_EINDDATUM', '01-03-2027', '01-04-2027'],
      ['SUBDOEL_BEWERKT', null, 'toelichting aangepast'],
    ]);
  });

  it('calls nothing when nothing changed', async () => {
    await doelenActies(model()).bewaarDoel(SUBDOEL, {
      subdoeltypeUuid: '', omschrijving: 'Oud', beoogdeStartdatum: '2027-01-01', beoogdeEinddatum: '2027-03-01',
    });
    expect(pdca.doelen.wijzigen).not.toHaveBeenCalled();
    expect(recordEvaluationChange).not.toHaveBeenCalled();
  });
});

describe('subdoel lifecycle', () => {
  it('starts, completes as behaald and aborts through the backend use cases', async () => {
    const acties = doelenActies(model());
    await acties.startDoel(SUBDOEL);
    await acties.rondDoelAf(SUBDOEL);
    await acties.breekAf(SUBDOEL, 'Niet meer nodig');

    expect(pdca.doelen.starten).toHaveBeenCalledWith('sub-1');
    expect(pdca.doelen.afronden).toHaveBeenCalledWith('sub-1', true);
    expect(pdca.doelen.afbreken).toHaveBeenCalledWith('sub-1', 'Niet meer nodig');
    expect(vastgelegd().map(w => w.soort)).toEqual(['SUBDOEL_GESTART', 'SUBDOEL_AFGEROND', 'SUBDOEL_AFGEBROKEN']);
  });
});

describe('bewaarDoelBijwerken', () => {
  it('writes the voortgang and the notes the doel carries in Open Plan, recording only what changed', async () => {
    await doelenActies(model()).bewaarDoelBijwerken('SUBDOEL', SUBDOEL, {
      status: 'OP_KOERS', interneNotitie: 'Intern', externeNotitie: 'Gaat goed',
    });

    expect(pdca.doeldetails.upsert).toHaveBeenCalledWith('sub-1', { planUuid: 'plan-1', externeNotitie: 'Gaat goed' });
    expect(vastgelegd()).toEqual([expect.objectContaining({
      soort: 'VOORTGANG', vanWaarde: 'Op koers', naarWaarde: 'Op koers', toelichting: 'Gaat goed',
    })]);
  });
});

describe('instruments', () => {
  it('starts a gereed instrument and records the subdoel that started with it', async () => {
    vi.mocked(pdca.instrumenten.starten).mockResolvedValue({ gestarteSubdoelen: [{ uuid: 'sub-1', titel: null }] });
    await doelenActies(model()).startInstrument({ ...INSTRUMENT, status: 'gereed' });

    expect(pdca.instrumenten.starten).toHaveBeenCalledWith('prod-1');
    expect(vastgelegd().map(w => [w.subjectType, w.subjectTitel, w.soort])).toEqual([
      ['INSTRUMENT', 'Taalcursus', 'INSTRUMENT_GESTART'], ['SUBDOEL', 'Cv maken', 'SUBDOEL_GESTART'],
    ]);
  });

  it('records hours kept with the product and the effectiviteit as one registration', async () => {
    await doelenActies(model()).bewaarInstrumentBijwerken(INSTRUMENT, { uren: 6, score: 4, toelichting: '' }, null);

    expect(pdca.instrumentdetails.upsert).toHaveBeenCalledWith('prod-1', {
      planUuid: 'plan-1', urenBesteed: 6, effectiviteitScore: 4, effectiviteitToelichting: '',
    });
    expect(vastgelegd()).toEqual([expect.objectContaining({
      soort: 'INSTRUMENT_REGISTRATIE', vanWaarde: '4 uur · effectiviteit 3/5', naarWaarde: '6 uur · effectiviteit 4/5',
    })]);
  });

  it('summarises a registration, empty without one', () => {
    expect(registratieSamenvatting({ uren: 0, effectiviteitScore: null })).toBe('0 uur');
    expect(registratieSamenvatting({})).toBeNull();
  });
});

describe('lopend werk', () => {
  it('names the instruments that are gereed or actief, not the ended ones', () => {
    const m = model([INSTRUMENT, { ...INSTRUMENT, uuid: 'prod-2', naam: 'Budgetcursus', status: 'verlopen' }]);
    expect(m.lopendWerkVan('sub-1', [])).toEqual(['Taalcursus (instrumentdossier)']);
  });
});
