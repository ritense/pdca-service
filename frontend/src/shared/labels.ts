/**
 * Labels for the register statuses (plan, doel and subdoel in Open Plan,
 * instrument products in Open Product), the local PDCA actie workflow and
 * the other domain values the plan tabs show.
 */

import type { DoelStatus, SubjectSoort, VoortgangBetekenis, VoortgangStatusOptie } from './types';
import { isVerlopen } from './dates';
import { facetwaardeUuid } from './urn';

const PRIORITY_LABELS: Record<string, string> = {
  HIGH: 'Hoog', NORMAL: 'Normaal', LOW: 'Laag',
};

export function priorityLabel(s: string): string { return PRIORITY_LABELS[s] || s; }

/** Carbon tag colours (the `type` of a Carbon Tag). */
export type TagKleur =
  | 'red' | 'magenta' | 'purple' | 'blue' | 'cyan' | 'teal' | 'green'
  | 'gray' | 'cool-gray' | 'warm-gray' | 'high-contrast' | 'outline';

/** A status as shown in the tabs: its label and the colour of its tag. */
export interface StatusWeergave {
  label: string;
  tag: TagKleur;
}

const GEPLAND: StatusWeergave = { label: 'Gepland', tag: 'cool-gray' };
const GESTART: StatusWeergave = { label: 'Gestart', tag: 'blue' };
const AFGEROND: StatusWeergave = { label: 'Afgerond', tag: 'green' };
const AFGEBROKEN: StatusWeergave = { label: 'Afgebroken', tag: 'red' };
const NIET_BEHAALD: StatusWeergave = { label: 'Niet behaald', tag: 'red' };

/**
 * The lifecycle shared by hoofddoel, subdoel and instrument (an actie
 * follows it too, see actieStatus): Gepland -> Gestart -> Afgerond |
 * Afgebroken. Open Plan names the end of a doel behaald; a doel that is not
 * behaald is afgebroken with its toelichting.
 */
const DOEL_STATUSSEN: Record<DoelStatus, StatusWeergave> = {
  gepland: GEPLAND, gestart: GESTART, behaald: AFGEROND, afgebroken: AFGEBROKEN,
};

/** Whether a (sub)doel still runs: gepland or gestart. */
export function isLopend(doel: { status: string }): boolean {
  return doel.status === 'gepland' || doel.status === 'gestart';
}

/** Status of a subdoel or the hoofddoel. */
export function doelStatus(doel: { status: string }): StatusWeergave {
  return DOEL_STATUSSEN[doel.status as DoelStatus] ?? { label: doel.status, tag: 'gray' };
}

/**
 * Status of an instrument, from its product in Open Product: gereed is
 * Gepland, actief Gestart, verlopen Afgerond (Niet behaald when its result
 * is gefaald) and ingetrokken Afgebroken.
 */
export function instrumentStatus(
  instrument: { status: string | null; details?: { resultaat?: string | null } | null },
): StatusWeergave {
  switch (instrument.status) {
    case 'gereed': return GEPLAND;
    case 'actief': return GESTART;
    case 'verlopen': return instrument.details?.resultaat === 'gefaald' ? NIET_BEHAALD : AFGEROND;
    case 'ingetrokken': return AFGEBROKEN;
    default: return { label: instrument.status || 'Onbekend', tag: 'gray' };
  }
}

/** Whether an instrument still runs (gereed or actief): its instrument dossier has to end it. */
export function instrumentLopend(instrument: { status: string | null }): boolean {
  return instrument.status === 'gereed' || instrument.status === 'actief';
}

/**
 * Status of an ingepland instrument: chosen for a subdoel, not requested
 * yet. Gepland like an instrument that has not started, marked (concept)
 * while the plan is in concept, since nothing is requested before the plan
 * is vastgesteld.
 */
export function ingeplandStatus(planInConcept: boolean): StatusWeergave {
  return { label: planInConcept ? 'Gepland (concept)' : 'Gepland', tag: 'purple' };
}

/** The order in which a subdoel's instruments are counted by status. */
const INSTRUMENT_TELVOLGORDE = ['Gestart', 'Aangevraagd', 'Gepland', 'Afgerond', 'Niet behaald', 'Afgebroken'];

/**
 * "1 gestart, 1 gepland": a subdoel's instruments counted by the status they
 * show (open verzoeken as Aangevraagd, ingeplande ones as Gepland), only the
 * statuses that occur; "0" without any.
 */
export function instrumentenTelling(statussen: string[]): string {
  const telling = new Map<string, number>();
  statussen.forEach(s => telling.set(s, (telling.get(s) ?? 0) + 1));
  const volgorde = [...INSTRUMENT_TELVOLGORDE, ...[...telling.keys()].filter(s => !INSTRUMENT_TELVOLGORDE.includes(s))];
  const delen = volgorde.filter(s => telling.has(s)).map(s => `${telling.get(s)} ${s.toLowerCase()}`);
  return delen.length > 0 ? delen.join(', ') : '0';
}

const ACTIE_STATUSSEN: Record<string, StatusWeergave> = {
  PLANNED: GEPLAND,
  IN_PROGRESS: GESTART,
  PENDING_REVIEW: { label: 'Ter beoordeling', tag: 'warm-gray' },
  COMPLETED: AFGEROND,
  REJECTED: { label: 'Afgekeurd', tag: 'red' },
  CANCELLED: { label: 'Vervallen', tag: 'gray' },
};

/**
 * Status of an actie: without task the local workflow (PLANNED -> IN_PROGRESS
 * -> PENDING_REVIEW -> COMPLETED/REJECTED), with a GZAC task PLANNED until
 * the task ends it as COMPLETED (uitgevoerd) or CANCELLED (vervallen).
 */
export function actieStatus(status: string): StatusWeergave {
  return ACTIE_STATUSSEN[status] ?? { label: status, tag: 'gray' };
}

/** Whether an actie has ended: its status no longer changes. */
export function actieAfgesloten(actie: { status: string }): boolean {
  return actie.status === 'COMPLETED' || actie.status === 'REJECTED' || actie.status === 'CANCELLED';
}

/** Whether an actie's GZAC task is still open (the task, not the plan page, ends it). */
export function heeftOpenTaak(actie: { status: string; taakProcessInstanceId?: string }): boolean {
  return !!actie.taakProcessInstanceId && !actieAfgesloten(actie);
}

const PLAN_STATUSSEN: Record<string, StatusWeergave> = {
  concept: { label: 'Concept', tag: 'cool-gray' },
  vastgesteld: { label: 'Vastgesteld', tag: 'blue' },
  pauze: { label: 'Gepauzeerd', tag: 'warm-gray' },
  afgerond: AFGEROND,
  afgebroken: AFGEBROKEN,
};

/** Status of a plan in Open Plan: concept, vastgesteld, pauze, afgerond or afgebroken. */
export function planStatus(status: string): StatusWeergave {
  return PLAN_STATUSSEN[status] ?? { label: status, tag: 'gray' };
}

/** Whether a plan is closed (afgerond or afgebroken): only heractiveren is left. */
export function planGesloten(plan: { status: string }): boolean {
  return plan.status === 'afgerond' || plan.status === 'afgebroken';
}

/**
 * Status of a contactmoment, read from its klantcontact in Open Klant: one
 * that took place has indicatieContactGelukt true, a planned one null. A
 * planned one whose date has passed shows as Verlopen.
 */
export function contactmomentStatus(
  c: { indicatieContactGelukt: boolean | null }, geplandeDatum?: string | null,
): StatusWeergave {
  if (c.indicatieContactGelukt === true) return AFGEROND;
  if (c.indicatieContactGelukt === false) return { label: 'Niet gelukt', tag: 'red' };
  return isVerlopen(geplandeDatum) ? { label: 'Verlopen', tag: 'red' } : GEPLAND;
}

/**
 * Date of a contactmoment: for a planned one the planned date from the
 * overlay (its plaatsgevondenOp holds the same planned moment), otherwise
 * the moment it took place.
 */
export function contactmomentDatum(
  c: { indicatieContactGelukt: boolean | null; plaatsgevondenOp: string },
  details?: { geplandeDatum?: string | null } | null,
): string {
  return (c.indicatieContactGelukt == null && details?.geplandeDatum) || c.plaatsgevondenOp;
}

/** "1 actie", "3 acties". */
export function aantal(n: number, enkelvoud: string, meervoud: string): string {
  return `${n} ${n === 1 ? enkelvoud : meervoud}`;
}

/** Register types by naam, A–Z. */
export function opNaam<T extends { naam: string }>(typen: T[]): T[] {
  return [...typen].sort((a, b) => a.naam.localeCompare(b.naam));
}

/**
 * The subdoeltypen that may be chosen under a hoofddoel: the case config's
 * subdoelmapping (PhaseConfig.subdoelMapping, a JSON object keyed by
 * hoofddoeltype naam) narrows the subdoeltypen of the configuratie. Open
 * Plan does not relate a doeltype to subdoeltypen, so that lives in the
 * case config.
 *
 * Unscoped — all subdoeltypen — when there is no mapping, no hoofddoel, or
 * no entry for this hoofddoel ("empty = always").
 */
export function subdoelTypenVoorHoofddoel<T extends { naam: string }>(
  subdoeltypen: T[], hoofddoelNaam: string | null | undefined, subdoelMapping?: string | null,
): T[] {
  const alle = opNaam(subdoeltypen);
  if (!hoofddoelNaam || !subdoelMapping?.trim()) return alle;
  let toegestaan: string[] | undefined;
  try {
    toegestaan = (JSON.parse(subdoelMapping) as Record<string, string[]>)[hoofddoelNaam];
  } catch {
    return alle; // malformed config must not empty the choice list
  }
  if (!toegestaan?.length) return alle;
  return alle.filter(t => toegestaan.includes(t.naam));
}

type ProductTypeLike = { facetwaarden: { uuid: string; actief: boolean }[]; doelgroep?: string };

/** The doelcategorieën of a subdoeltype: the facet value uuids its `facetten` name. */
export function doelcategorieenVan(subdoeltype: { facetten?: { urn: string }[] } | undefined): string[] {
  return (subdoeltype?.facetten ?? []).map(f => facetwaardeUuid(f.urn)).filter((u): u is string => !!u);
}

/**
 * The producttypen that fit under a subdoel: an active facet value among
 * the subdoeltype's doelcategorieën, within the doelgroep of the plan
 * subject. A subdoeltype without doelcategorieën scopes nothing and a
 * producttype without doelgroep fits everywhere ("empty = always").
 */
export function producttypenVoorDoel<T extends ProductTypeLike>(
  producttypen: T[], subdoeltype: { facetten?: { urn: string }[] } | undefined, doelgroep?: string,
): T[] {
  const categorieen = doelcategorieenVan(subdoeltype);
  return producttypen.filter(p =>
    (!doelgroep || !p.doelgroep || p.doelgroep === doelgroep) &&
    (categorieen.length === 0 || p.facetwaarden.some(f => f.actief && categorieen.includes(f.uuid))));
}

/** Open Product doelgroep of a plan subject; undefined without subject, which scopes nothing. */
export function doelgroepVoorSubject(subjectType: SubjectSoort | null | undefined): string | undefined {
  if (subjectType === 'PERSON') return 'burgers';
  if (subjectType === 'OBJECT') return 'bedrijven_en_instellingen';
  return undefined;
}

/** What a voortgangsstatus means, as chosen in PDCA Beheer; the tag colour follows it. */
export const VOORTGANG_BETEKENISSEN: { betekenis: VoortgangBetekenis; label: string; tag: TagKleur }[] = [
  { betekenis: 'GAAT_GOED', label: 'Gaat goed', tag: 'green' },
  { betekenis: 'NEUTRAAL', label: 'Neutraal', tag: 'teal' },
  { betekenis: 'LET_OP', label: 'Let op', tag: 'magenta' },
  { betekenis: 'GAAT_NIET_GOED', label: 'Gaat niet goed', tag: 'red' },
];

/**
 * The colour of a doel's bar in the Doelen tab: how it is going when that has
 * been assessed, otherwise where it stands in its lifecycle. Returns the tag
 * colour, so the bar never disagrees with the tags on the same row.
 */
export function doelBalkKleur(
  status: StatusWeergave, voortgangCode: string | null | undefined, opties: VoortgangStatusOptie[],
): TagKleur {
  return voortgangCode ? voortgangStatus(voortgangCode, opties).tag : status.tag;
}

/**
 * Names of the lifecycle statuses a doel shows; a voortgangsstatus may not
 * reuse them. "Behaald" is no lifecycle label and may be one. Mirrors
 * VoortgangStatusOptie in the backend.
 */
export const GERESERVEERDE_STATUSNAMEN = ['gepland', 'gestart', 'afgerond', 'afgebroken', 'niet behaald'];

/** MEE_BEZIG -> "Mee bezig": the name of a status that is no longer in the plan's list. */
function codeAlsNaam(code: string): string {
  const tekst = code.toLowerCase().replace(/_/g, ' ');
  return tekst.charAt(0).toUpperCase() + tekst.slice(1);
}

/**
 * Voortgangsstatus of a running subdoel or hoofddoel (overlay
 * DoelDetails.voortgangStatus), looked up in the plan's list. A status that
 * was removed from the list keeps showing, in gray.
 */
export function voortgangStatus(code: string, opties: VoortgangStatusOptie[], naam?: string | null): StatusWeergave {
  const optie = opties.find(o => o.code === code);
  if (!optie) return { label: naam || codeAlsNaam(code), tag: 'gray' };
  return { label: optie.naam, tag: VOORTGANG_BETEKENISSEN.find(b => b.betekenis === optie.betekenis)?.tag ?? 'gray' };
}

/**
 * Plan changes as recorded in an evaluation (EvaluationChange.soort). The
 * tabs record them; the side panel and the Evaluaties tab describe them.
 */
const WIJZIGING_LABELS: Record<string, string> = {
  SUBDOEL_TOEGEVOEGD: 'Subdoel toegevoegd',
  SUBDOEL_BEWERKT: 'Subdoel bewerkt',
  SUBDOEL_GESTART: 'Subdoel gestart',
  SUBDOEL_AFGEROND: 'Subdoel afgerond',
  SUBDOEL_AFGEBROKEN: 'Subdoel afgebroken',
  SUBDOEL_VERWIJDERD: 'Subdoel verwijderd',
  STARTDATUM: 'Startdatum',
  BEOOGDE_EINDDATUM: 'Beoogde einddatum',
  VOORTGANG: 'Voortgang',
  INTERNE_NOTITIE: 'Interne notitie',
  EXTERNE_NOTITIE: 'Externe notitie',
  INTERNE_TOELICHTING: 'Interne toelichting',
  EXTERNE_TOELICHTING: 'Externe toelichting',
  INSTRUMENT_TOEGEVOEGD: 'Instrument toegevoegd',
  INSTRUMENT_GESTART: 'Instrument gestart',
  INSTRUMENT_AFGEROND: 'Instrument afgerond',
  INSTRUMENT_AFGEBROKEN: 'Instrument afgebroken',
  INSTRUMENT_REGISTRATIE: 'Uren/effectiviteit',
  ACTIE_TOEGEVOEGD: 'Actie toegevoegd',
  ACTIE_STATUS: 'Actiestatus',
  PRODUCT_AANGEVRAAGD: 'Instrument aangevraagd',
  PRODUCT_INGEPLAND: 'Instrument gepland',
  PRODUCT_FORMULIER_GEOPEND: 'Formulier geopend voor instrument',
  INSTRUMENT_STARTDATUM: 'Startdatum instrument',
  INGEPLAND_VERWIJDERD: 'Gepland instrument verwijderd',
  HOOFDDOEL_TOELICHTING: 'Toelichting bij hoofddoel',
  PLAN_STATUS: 'Status plan',
  POSITIE: 'Positie',
  SUBDOELGROEP: 'Subdoelgroep',
  CASEMANAGER: 'Casemanager',
  BETROKKENE_TOEGEVOEGD: 'Betrokkene toegevoegd',
  BETROKKENE_VERWIJDERD: 'Betrokkene verwijderd',
};

/** Text changes: only the new text is shown, not old → new. */
const TEKST_WIJZIGINGEN = new Set([
  'INTERNE_NOTITIE', 'EXTERNE_NOTITIE', 'INTERNE_TOELICHTING', 'EXTERNE_TOELICHTING', 'HOOFDDOEL_TOELICHTING',
]);

/** A text change is its own explanation; every other change can be given a reason. */
export function wijzigingHeeftReden(soort: string): boolean { return !TEKST_WIJZIGINGEN.has(soort); }

const SUBJECT_TYPE_LABELS: Record<string, string> = {
  PLAN: 'Plan', POSITIE: 'Positie', HOOFDDOEL: 'Hoofddoel', SUBDOEL: 'Subdoel', INSTRUMENT: 'Instrument', ACTIE: 'Actie',
};

export function subjectTypeLabel(s: string): string { return SUBJECT_TYPE_LABELS[s] || s; }

export function wijzigingOmschrijving(w: { soort: string; vanWaarde?: string | null; naarWaarde?: string | null }): string {
  const label = WIJZIGING_LABELS[w.soort] || w.soort;
  if (TEKST_WIJZIGINGEN.has(w.soort)) return w.naarWaarde ? `${label}: ${w.naarWaarde}` : `${label} verwijderd`;
  if (w.vanWaarde && w.naarWaarde && w.vanWaarde !== w.naarWaarde) return `${label}: ${w.vanWaarde} → ${w.naarWaarde}`;
  if (w.naarWaarde) return `${label}: ${w.naarWaarde}`;
  if (w.vanWaarde) return `${label}: ${w.vanWaarde} → leeg`;
  return label;
}

/** Changes grouped per plan onderdeel, in the order the onderdelen were first changed. */
export function wijzigingenPerOnderdeel<T extends { subjectType: string; subjectUuid: string; subjectTitel?: string | null }>(
  wijzigingen: T[],
): { key: string; subjectType: string; titel: string; wijzigingen: T[] }[] {
  const groepen = new Map<string, { key: string; subjectType: string; titel: string; wijzigingen: T[] }>();
  for (const w of wijzigingen) {
    const key = `${w.subjectType}:${w.subjectUuid}`;
    const groep = groepen.get(key) ?? { key, subjectType: w.subjectType, titel: '', wijzigingen: [] };
    groep.titel = w.subjectTitel || groep.titel || subjectTypeLabel(w.subjectType);
    groep.wijzigingen.push(w);
    groepen.set(key, groep);
  }
  return [...groepen.values()];
}
