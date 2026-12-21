import { describe, expect, it } from 'vitest';
import type { VoortgangStatusOptie } from './types';
import {
  actieAfgesloten, actieStatus, doelcategorieenVan, doelgroepVoorSubject, doelStatus, GERESERVEERDE_STATUSNAMEN, heeftOpenTaak,
  ingeplandStatus, instrumentenTelling, instrumentLopend, instrumentStatus, isLopend, planGesloten, planStatus,
  producttypenVoorDoel, subdoelTypenVoorHoofddoel, subjectTypeLabel, voortgangStatus, wijzigingHeeftReden,
  wijzigingOmschrijving,
} from './labels';

describe('actie status', () => {
  it('names a task ended as vervallen', () => {
    expect(actieStatus('CANCELLED').label).toBe('Vervallen');
  });

  it('counts completed, rejected and vervallen acties as ended', () => {
    expect(['COMPLETED', 'REJECTED', 'CANCELLED'].map(status => actieAfgesloten({ status }))).toEqual([true, true, true]);
    expect(['PLANNED', 'IN_PROGRESS', 'PENDING_REVIEW'].map(status => actieAfgesloten({ status }))).toEqual([false, false, false]);
  });

  it('has an open task only while the task has not ended the actie', () => {
    expect(heeftOpenTaak({ status: 'PLANNED', taakProcessInstanceId: 'p1' })).toBe(true);
    expect(heeftOpenTaak({ status: 'COMPLETED', taakProcessInstanceId: 'p1' })).toBe(false);
    expect(heeftOpenTaak({ status: 'CANCELLED', taakProcessInstanceId: 'p1' })).toBe(false);
    expect(heeftOpenTaak({ status: 'PLANNED' })).toBe(false);
  });
});

describe('gepland instrument', () => {
  it('is Gepland, marked concept while nothing can be requested yet', () => {
    expect(ingeplandStatus(true)).toEqual({ label: 'Gepland (concept)', tag: 'purple' });
    expect(ingeplandStatus(false)).toEqual({ label: 'Gepland', tag: 'purple' });
  });
});

describe('instrumenten telling', () => {
  it('counts only the statuses that occur, running ones first', () => {
    expect(instrumentenTelling(['Gepland'])).toBe('1 gepland');
    expect(instrumentenTelling(['Gepland', 'Gestart', 'Gepland', 'Afgerond', 'Aangevraagd']))
      .toBe('1 gestart, 1 aangevraagd, 2 gepland, 1 afgerond');
    expect(instrumentenTelling([])).toBe('0');
  });
});

describe('voortgangsstatus', () => {
  const opties: VoortgangStatusOptie[] = [
    { code: 'STARTEN', naam: 'Starten', betekenis: 'NEUTRAAL' },
    { code: 'BEHAALD', naam: 'Behaald', betekenis: 'GAAT_GOED' },
  ];

  it('colours a neutral status apart from good and bad', () => {
    expect(voortgangStatus('STARTEN', opties)).toEqual({ label: 'Starten', tag: 'teal' });
    expect(voortgangStatus('BEHAALD', opties)).toEqual({ label: 'Behaald', tag: 'green' });
  });

  it('shows a status that left the list by its code, in gray', () => {
    expect(voortgangStatus('OP_KOERS', opties)).toEqual({ label: 'Op koers', tag: 'gray' });
  });

  it('allows Behaald as a voortgangsstatus but not Niet behaald', () => {
    expect(GERESERVEERDE_STATUSNAMEN).not.toContain('behaald');
    expect(GERESERVEERDE_STATUSNAMEN).toContain('niet behaald');
  });
});

describe('wijziging', () => {
  it('describes a toelichting as its new text, without a separate reason', () => {
    expect(wijzigingOmschrijving({ soort: 'EXTERNE_TOELICHTING', vanWaarde: 'Oud', naarWaarde: 'Nieuw' }))
      .toBe('Externe toelichting: Nieuw');
    expect(wijzigingOmschrijving({ soort: 'INTERNE_TOELICHTING', vanWaarde: 'Oud', naarWaarde: '' }))
      .toBe('Interne toelichting verwijderd');
    expect(wijzigingHeeftReden('INTERNE_TOELICHTING')).toBe(false);
    expect(wijzigingHeeftReden('VOORTGANG')).toBe(true);
  });
});

describe('plan status', () => {
  it('names the statuses of Open Plan', () => {
    expect(['concept', 'vastgesteld', 'pauze', 'afgerond', 'afgebroken'].map(s => planStatus(s).label))
      .toEqual(['Concept', 'Vastgesteld', 'Gepauzeerd', 'Afgerond', 'Afgebroken']);
    expect(planStatus('onbekend')).toEqual({ label: 'onbekend', tag: 'gray' });
  });

  it('counts afgerond and afgebroken as closed', () => {
    expect(['concept', 'vastgesteld', 'pauze', 'afgerond', 'afgebroken'].map(status => planGesloten({ status })))
      .toEqual([false, false, false, true, true]);
  });
});

describe('doel status', () => {
  it('shows behaald as Afgerond', () => {
    expect(['gepland', 'gestart', 'behaald', 'afgebroken'].map(status => doelStatus({ status }).label))
      .toEqual(['Gepland', 'Gestart', 'Afgerond', 'Afgebroken']);
  });

  it('runs while gepland or gestart', () => {
    expect(['gepland', 'gestart', 'behaald', 'afgebroken'].map(status => isLopend({ status }))).toEqual([true, true, false, false]);
  });
});

describe('instrument status', () => {
  it('reads the product status of Open Product', () => {
    expect(['gereed', 'actief', 'verlopen', 'ingetrokken'].map(status => instrumentStatus({ status }).label))
      .toEqual(['Gepland', 'Gestart', 'Afgerond', 'Afgebroken']);
  });

  it('shows a verlopen instrument whose result is gefaald as Niet behaald', () => {
    expect(instrumentStatus({ status: 'verlopen', details: { resultaat: 'gefaald' } }).label).toBe('Niet behaald');
    expect(instrumentStatus({ status: 'verlopen', details: { resultaat: 'behaald' } }).label).toBe('Afgerond');
  });

  it('shows an unknown status as it is, and none as Onbekend', () => {
    expect(instrumentStatus({ status: 'concept' })).toEqual({ label: 'concept', tag: 'gray' });
    expect(instrumentStatus({ status: null }).label).toBe('Onbekend');
  });

  it('runs while gereed or actief', () => {
    expect(['gereed', 'actief', 'verlopen', 'ingetrokken'].map(status => instrumentLopend({ status })))
      .toEqual([true, true, false, false]);
  });
});

describe('subdoeltypen onder een hoofddoel', () => {
  const typen = [{ naam: 'Taalcursus' }, { naam: 'Cv maken' }, { naam: 'Budgetcoaching' }];
  const mapping = JSON.stringify({ 'Werk vinden': ['Cv maken', 'Taalcursus'] });

  it('narrows to the mapping of the hoofddoel, A–Z', () => {
    expect(subdoelTypenVoorHoofddoel(typen, 'Werk vinden', mapping).map(t => t.naam)).toEqual(['Cv maken', 'Taalcursus']);
  });

  it('offers all without mapping, hoofddoel or entry, or with a malformed mapping', () => {
    const alle = ['Budgetcoaching', 'Cv maken', 'Taalcursus'];
    expect(subdoelTypenVoorHoofddoel(typen, 'Werk vinden', null).map(t => t.naam)).toEqual(alle);
    expect(subdoelTypenVoorHoofddoel(typen, null, mapping).map(t => t.naam)).toEqual(alle);
    expect(subdoelTypenVoorHoofddoel(typen, 'Schulden', mapping).map(t => t.naam)).toEqual(alle);
    expect(subdoelTypenVoorHoofddoel(typen, 'Werk vinden', '{').map(t => t.naam)).toEqual(alle);
  });
});

describe('wijziging per onderdeel', () => {
  it('names the positie as an onderdeel of its own', () => {
    expect(subjectTypeLabel('POSITIE')).toBe('Positie');
    expect(wijzigingOmschrijving({ soort: 'POSITIE', vanWaarde: 'Trede 1', naarWaarde: 'Trede 2' })).toBe('Positie: Trede 1 → Trede 2');
  });
});

describe('producttypen voor een subdoel', () => {
  const FACET = 'urn:pdca:openproduct:facetwaarde:';
  const subdoeltype = (...facetten: string[]) => ({ facetten: facetten.map(f => ({ urn: `${FACET}f-${f}` })) });
  const facet = (naam: string, actief = true) => ({ uuid: `f-${naam}`, actief });
  const schuldhulp = { code: 'SCHULDHULP', doelgroep: 'burgers', facetwaarden: [facet('Randvoorwaarden'), facet('Kansen')] };
  const bhv = { code: 'BHV', doelgroep: 'bedrijven_en_instellingen', facetwaarden: [facet('Training')] };
  const alles = { code: 'ALLES', facetwaarden: [facet('Randvoorwaarden')] };

  it('offers the producttypen with a facet value of the subdoeltype, within the doelgroep', () => {
    expect(producttypenVoorDoel([schuldhulp, bhv, alles], subdoeltype('Randvoorwaarden'), 'burgers').map(p => p.code))
      .toEqual(['SCHULDHULP', 'ALLES']);
    expect(producttypenVoorDoel([schuldhulp, bhv], subdoeltype('Training', 'Inspectie'), 'bedrijven_en_instellingen')
      .map(p => p.code)).toEqual(['BHV']);
    expect(producttypenVoorDoel([schuldhulp, bhv], subdoeltype('Randvoorwaarden'), 'bedrijven_en_instellingen')).toEqual([]);
  });

  it('ignores inactive facet values', () => {
    const inactief = { code: 'OUD', facetwaarden: [facet('Randvoorwaarden', false)] };
    expect(producttypenVoorDoel([inactief, alles], subdoeltype('Randvoorwaarden')).map(p => p.code)).toEqual(['ALLES']);
  });

  it('scopes nothing for a subdoeltype without facetten or without subdoeltype, and without doelgroep', () => {
    expect(producttypenVoorDoel([schuldhulp, bhv], subdoeltype()).map(p => p.code)).toEqual(['SCHULDHULP', 'BHV']);
    expect(producttypenVoorDoel([schuldhulp, bhv], undefined, 'burgers').map(p => p.code)).toEqual(['SCHULDHULP']);
  });

  it('reads the doelcategorieën from the facetten, skipping other URNs', () => {
    expect(doelcategorieenVan({ facetten: [{ urn: `${FACET}a` }, { urn: 'urn:pdca:openproduct:producttype:X' }] })).toEqual(['a']);
    expect(doelcategorieenVan(undefined)).toEqual([]);
  });

  it('takes the doelgroep from the subject type', () => {
    expect(doelgroepVoorSubject('PERSON')).toBe('burgers');
    expect(doelgroepVoorSubject('OBJECT')).toBe('bedrijven_en_instellingen');
    expect(doelgroepVoorSubject(null)).toBeUndefined();
  });
});
