import { describe, expect, it } from 'vitest';
import type { VoortgangStatusOptie } from './types';
import {
  actieAfgesloten, actieStatus, doelcategorieenVan, GERESERVEERDE_STATUSNAMEN, heeftOpenTaak, ingeplandStatus, instrumentenTelling,
  producttypenVoorDoel, voortgangStatus, wijzigingHeeftReden, wijzigingOmschrijving,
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

describe('producttypen voor een doel', () => {
  const doeltype = (...categorieen: string[]) => ({
    uuid: 'dt', doelType: 'Schulden stabiliseren', categorieen: categorieen.map(naam => ({ uuid: `c-${naam}`, naam })),
  });
  const facet = (naam: string, facettype = 'doelcategorie', actief = true) => ({
    uuid: `f-${naam}`, naam, actief, facet_type: { uuid: 'ft', naam: facettype },
  });
  const schuldhulp = { code: 'SCHULDHULP', doelgroep: 'burgers', facetwaarden: [facet('Randvoorwaarden'), facet('Kansen')] };
  const bhv = { code: 'BHV', doelgroep: 'bedrijven_en_instellingen', facetwaarden: [facet('Training & Educatie')] };
  const alles = { code: 'ALLES', facetwaarden: [facet('Randvoorwaarden')] };

  it('offers the producttypen with a doelcategorie of the doeltype, within the doelgroep', () => {
    expect(producttypenVoorDoel([schuldhulp, bhv, alles], doeltype('Randvoorwaarden'), 'burgers').map(p => p.code))
      .toEqual(['SCHULDHULP', 'ALLES']);
    expect(producttypenVoorDoel([schuldhulp, bhv], doeltype('Training & Educatie', 'Inspectie & Controle'), 'bedrijven_en_instellingen')
      .map(p => p.code)).toEqual(['BHV']);
    expect(producttypenVoorDoel([schuldhulp, bhv], doeltype('Randvoorwaarden'), 'bedrijven_en_instellingen')).toEqual([]);
  });

  it('ignores inactive values, values of another facettype and the Hoofddoel marker', () => {
    const inactief = { code: 'OUD', facetwaarden: [facet('Randvoorwaarden', 'doelcategorie', false)] };
    const anderFacet = { code: 'ANDER', facetwaarden: [facet('Randvoorwaarden', 'thema')] };
    const andersGeschreven = { code: 'HOOFDLETTER', facetwaarden: [facet('Randvoorwaarden', 'Doelcategorie')] };
    expect(producttypenVoorDoel([inactief, anderFacet, alles, andersGeschreven], doeltype('Hoofddoel', 'Randvoorwaarden')).map(p => p.code))
      .toEqual(['ALLES', 'HOOFDLETTER']);
  });

  it('scopes nothing for a doeltype without categories or without doeltype, and without doelgroep', () => {
    expect(producttypenVoorDoel([schuldhulp, bhv], doeltype('Hoofddoel')).map(p => p.code)).toEqual(['SCHULDHULP', 'BHV']);
    expect(producttypenVoorDoel([schuldhulp, bhv], undefined, 'burgers').map(p => p.code)).toEqual(['SCHULDHULP']);
    expect(doelcategorieenVan(schuldhulp)).toEqual(['Randvoorwaarden', 'Kansen']);
  });
});
