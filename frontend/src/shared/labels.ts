/**
 * Labels for the Open Plan status domain (actief/afgerond/geannuleerd,
 * resultaat behaald/gefaald), the local PDCA actie workflow and the other
 * domain values the plan tabs show.
 */

import { DOELCATEGORIE_FACET, type VoortgangBetekenis, type VoortgangStatusOptie } from './types';
import { isVerlopen } from './dates';
import { parseSubject } from './urn';

const PRIORITY_LABELS: Record<string, string> = {
  HIGH: 'Hoog', NORMAL: 'Normaal', LOW: 'Laag',
};

/** Plantype = the dienstverlening the plan falls under. */
const DIENSTVERLENING_LABELS: Record<string, string> = {
  werk: 'Terug naar werk', pip: 'Inburgering (PIP)', inkomen: 'Inkomensondersteuning',
};

export function priorityLabel(s: string): string { return PRIORITY_LABELS[s] || s; }
export function dienstverleningLabel(s: string): string { return DIENSTVERLENING_LABELS[s] || s; }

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
 * Afgebroken, and Niet behaald for afgerond with resultaat gefaald. The
 * register knows only actief/afgerond/geannuleerd; for actief the caller
 * decides between Gepland and Gestart.
 */
function levenscyclus(
  item: { status: string; resultaat?: string | null }, gestart: boolean,
): StatusWeergave {
  if (item.status === 'geannuleerd') return AFGEBROKEN;
  if (item.status === 'afgerond') return item.resultaat === 'gefaald' ? NIET_BEHAALD : AFGEROND;
  return gestart ? GESTART : GEPLAND;
}

/**
 * Status of a subdoel or the hoofddoel. An active subdoel is Gestart once
 * its overlay uitvoeringsstatus says so and Gepland until then; an active
 * hoofddoel is Gestart unless its overlay explicitly says Gepland.
 */
export function doelStatus(
  doel: { status: string; resultaat?: string | null },
  details?: { uitvoeringsStatus?: string | null } | null,
  hoofddoel = false,
): StatusWeergave {
  const uitvoering = details?.uitvoeringsStatus;
  return levenscyclus(doel, hoofddoel ? uitvoering !== 'GEPLAND' : uitvoering === 'GESTART');
}

/** Status of an instrument: an active one is Gestart unless its overlay says Gepland. */
export function instrumentStatus(
  instrument: { status: string; resultaat?: string | null },
  details?: { uitvoeringsStatus?: string | null } | null,
): StatusWeergave {
  return levenscyclus(instrument, details?.uitvoeringsStatus !== 'GEPLAND');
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

/**
 * Status of a plan: while it runs (register actief) its configured
 * weergavestatus (Concept, Vastgesteld, ...); a closed plan is Afgerond or
 * Afgebroken (register geannuleerd).
 */
export function planStatus(status: string, weergaveStatus?: string | null): StatusWeergave {
  if (status === 'afgerond') return AFGEROND;
  if (status === 'geannuleerd') return AFGEBROKEN;
  return { label: weergaveStatus || 'Concept', tag: 'blue' };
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

/**
 * Doeltype register: DoelType.doelType carries the name
 * of the fixed, defined doel; the category "Hoofddoel" marks hoofddoel
 * types and every other category is a doelcategorie (below).
 */
type DoelTypeLike = { uuid: string; doelType: string; categorieen: { naam: string }[] };

/** Marker category separating hoofddoel types from subdoel types. */
const HOOFDDOEL_CATEGORIE = 'Hoofddoel';

export function doelTypeNaam(doelType: DoelTypeLike | undefined): string {
  return doelType?.doelType || '';
}

export function isHoofddoelType(doelType: DoelTypeLike): boolean {
  return doelType.categorieen?.some(c => c.naam === HOOFDDOEL_CATEGORIE) ?? false;
}

export function hoofddoelTypen(doeltypen: DoelTypeLike[]): DoelTypeLike[] {
  return doeltypen.filter(isHoofddoelType);
}

export function subdoelTypen(doeltypen: DoelTypeLike[]): DoelTypeLike[] {
  return doeltypen
    .filter(t => !isHoofddoelType(t))
    .sort((a, b) => a.doelType.localeCompare(b.doelType));
}

/**
 * The subdoeltypen that may be chosen under a hoofddoel: the case config's
 * subdoelmapping (PhaseConfig.subdoelMapping, a JSON object keyed by
 * hoofddoeltype name) narrows the register's subdoeltypen. The register
 * cannot relate two doeltypen, so the catalog lives in the case config until
 * Open Plan models it.
 *
 * Unscoped — all subdoeltypen — when there is no mapping, no hoofddoel, or
 * no entry for this hoofddoel: the same "empty = always" convention as the
 * categories of a doeltype.
 */
export function subdoelTypenVoorHoofddoel(
  doeltypen: DoelTypeLike[], hoofddoelNaam: string | null | undefined, subdoelMapping?: string | null,
): DoelTypeLike[] {
  const alle = subdoelTypen(doeltypen);
  if (!hoofddoelNaam || !subdoelMapping?.trim()) return alle;
  let toegestaan: string[] | undefined;
  try {
    toegestaan = (JSON.parse(subdoelMapping) as Record<string, string[]>)[hoofddoelNaam];
  } catch {
    return alle; // malformed config must not empty the choice list
  }
  if (!toegestaan?.length) return alle;
  return alle.filter(t => toegestaan.includes(t.doelType));
}

type ProductTypeLike = { facetwaarden: { naam: string; actief: boolean; facet_type: { naam: string } }[]; doelgroep?: string };

/**
 * Categories of a doeltype: its categories minus the Hoofddoel marker (W&P
 * portfolio themes in the inwonerdomein, own categories in the
 * objectdomein). A producttype carries the categories it is offered under
 * as values of the facettype `doelcategorie`, by the same names.
 */
export function doelTypeCategorieen(doelType: DoelTypeLike | undefined): string[] {
  return (doelType?.categorieen ?? []).map(c => c.naam).filter(n => n !== HOOFDDOEL_CATEGORIE);
}

/** The doelcategorieën of a producttype: its active values of the facettype `doelcategorie` (name matched case-insensitively, as the catalog is loaded). */
export function doelcategorieenVan(producttype: ProductTypeLike): string[] {
  return producttype.facetwaarden
    .filter(f => f.actief && f.facet_type.naam.toLowerCase() === DOELCATEGORIE_FACET)
    .map(f => f.naam);
}

/**
 * The producttypen that fit under a doel: a doelcategorie among the
 * doeltype's categories, within the doelgroep of the plan subject. A
 * doeltype without categories scopes nothing and a producttype without
 * doelgroep fits everywhere ("empty = always").
 */
export function producttypenVoorDoel<T extends ProductTypeLike>(
  producttypen: T[], doelType: DoelTypeLike | undefined, doelgroep?: string,
): T[] {
  const categorieen = doelTypeCategorieen(doelType);
  return producttypen.filter(p =>
    (!doelgroep || !p.doelgroep || p.doelgroep === doelgroep) &&
    (categorieen.length === 0 || doelcategorieenVan(p).some(c => categorieen.includes(c))));
}

/**
 * Open Product doelgroep of a plan subject, read from the domeinregister URN
 * (a persoon or object URN, see `urn.ts`); undefined for a plan without
 * subject, which scopes nothing.
 */
export function doelgroepVoorSubject(domeinregister: string | null | undefined): string | undefined {
  const subject = parseSubject(domeinregister);
  if (subject?.kind === 'persoon') return 'burgers';
  if (subject?.kind === 'object') return 'bedrijven_en_instellingen';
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
 * Names of the lifecycle statuses a doel shows (register status plus
 * gepland/gestart); a voortgangsstatus may not reuse them. "Behaald" is no
 * lifecycle label and may be one. Mirrors VoortgangStatusOptie in the backend.
 */
export const GERESERVEERDE_STATUSNAMEN = ['gepland', 'gestart', 'afgerond', 'afgebroken', 'niet behaald'];

/** MEE_BEZIG -> "Mee bezig": the name of a status that is no longer in the plan's list. */
function codeAlsNaam(code: string): string {
  const tekst = code.toLowerCase().replace(/_/g, ' ');
  return tekst.charAt(0).toUpperCase() + tekst.slice(1);
}

/**
 * Voortgangsstatus of an active subdoel or hoofddoel (overlay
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
  HOOFDDOEL_GEWISSELD: 'Hoofddoel gewisseld',
  HOOFDDOEL_TOELICHTING: 'Toelichting bij hoofddoel',
  PLAN_STATUS: 'Status plan',
  WEERGAVESTATUS: 'Planstatus',
  POSITIE: 'Positie',
  SUBDOELGROEP: 'Subdoelgroep',
  PROCESBEGELEIDER: 'Procesbegeleider',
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
  PLAN: 'Plan', HOOFDDOEL: 'Hoofddoel', SUBDOEL: 'Subdoel', INSTRUMENT: 'Instrument', ACTIE: 'Actie',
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
