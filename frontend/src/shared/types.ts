/**
 * The shapes the bundles read and write: register objects as the registers
 * return them (Open Plan and Open Klant camelCase, Open Product snake_case
 * fields) and the PDCA overlay's own rows and use-case results.
 */

import type { EvaluationChange, EvaluationSession } from './evaluationSession';
import { producttypeCode } from './urn';

// ------------------------------------------------------- Open Plan types

export type OpenPlanStatus = 'actief' | 'afgerond' | 'geannuleerd';
export type Resultaat = '' | 'behaald' | 'gefaald';

export interface NestedPlan {
  uuid: string;
  status: OpenPlanStatus;
  titel: string;
  notitie?: string;
  startdatum?: string;
  einddatum?: string | null;
}

export interface Plan extends NestedPlan {
  urn?: string;
  redenEinde?: string;
  plantype?: PlanType;
  overkoepelendPlan?: OverkoepelendPlan;
  zaak?: string;
  domeinregister?: string;
  medewerker?: string;
  startdatum: string;
}

export interface PlanType {
  uuid: string;
  type: string;
}

export interface OverkoepelendPlan {
  urn?: string;
  uuid: string;
  titel: string;
  status?: OpenPlanStatus;
}

export interface Doel {
  uuid: string;
  plannen: NestedPlan[];
  doeltype?: { uuid: string; doelType: string };
  persoon?: Persoon;
  status: OpenPlanStatus;
  titel: string;
  beschrijving?: string;
  startdatum: string;
  einddatum?: string | null;
  resultaat?: Resultaat;
  toelichtingResultaat?: string;
  hoofdDoel?: string | null;
}

export interface DoelType {
  uuid: string;
  doelType: string;
  categorieen: { uuid: string; naam: string }[];
}

export interface Instrument {
  uuid: string;
  titel: string;
  startdatum: string;
  einddatum?: string | null;
  status: OpenPlanStatus;
  product?: string;
  zaak?: string;
  resultaat?: Resultaat;
  doelen: { uuid: string; titel?: string; status?: string }[];
  instrumenttype?: { uuid: string; instrumentType: string };
}

export interface Persoon {
  uuid: string;
  persoonsprofiel?: string;
  klant?: string;
  bsn?: string;
}

// ------------------------------------------------------- Open Klant types

/**
 * A klantcontact as returned by the Klantinteracties API (fields used by the
 * app). A contactmoment that took place has indicatieContactGelukt true; a
 * planned one has null.
 */
export interface Klantcontact {
  uuid: string;
  kanaal: string;
  onderwerp: string;
  /**
   * The klantbeeld entry: the agenda or notitie of a planned contactmoment,
   * or the gespreksverslag of an evaluation as far as it fits; the evaluation
   * itself holds the full text.
   */
  inhoud: string;
  indicatieContactGelukt: boolean | null;
  plaatsgevondenOp: string;
}

// ----------------------------------------------------- Open Product types

export interface ProductType {
  uuid: string;
  code: string;
  naam: string;
  samenvatting?: string;
  doelgroep?: string;
  themas: { uuid?: string; naam: string }[];
  /** The organisaties behind the producttype, each in its rol (e.g. `leverancier`). */
  organisaties: { rol?: string; organisatie: { uuid?: string; naam: string; code?: string; stad?: string } }[];
  /** The facet values of the producttype; those of the facettype `doelcategorie` scope it to subdoelen (`labels.ts`). */
  facetwaarden: { uuid: string; naam: string; omschrijving?: string; actief: boolean; facet_type: { uuid: string; naam: string } }[];
  keywords: string[];
  parameters: { naam: string; waarde: string }[];
  /**
   * The producttype's acties; the one named StartInstrument makes it
   * requestable from the plan page, its type says how.
   */
  acties?: { uuid: string; naam: string; type?: string; method?: string; url?: string; mapping?: unknown }[];
  gepubliceerd?: boolean;
}

/**
 * The Open Product facettype whose values are the doeltype categories a
 * producttype is offered under: the link between the catalog and the
 * subdoelen (`producttypenVoorDoel` in `labels.ts`, ARCHITECTURE §6.2).
 */
export const DOELCATEGORIE_FACET = 'doelcategorie';

/** An Open Product facettype with its values. */
export interface FacetType {
  uuid: string;
  naam: string;
  waarden: { uuid: string; naam: string; actief: boolean }[];
}

/** Name of the Open Product actie that says how a product is started from a plan. */
const START_ACTIE = 'StartInstrument';

/** The actie types the app starts a product with: an `api` actie files a verzoek, a `formulier` actie opens a form. */
const START_TYPES = ['api', 'formulier'];

const startActie = (producttype: ProductType) =>
  (producttype.acties ?? []).find(a => a.naam.toLowerCase() === START_ACTIE.toLowerCase());

const startType = (producttype: ProductType) => startActie(producttype)?.type?.trim().toLowerCase();

/**
 * Can this producttype be requested from the plan page? Decided by Open
 * Product: it carries a StartInstrument actie of a type the app starts.
 */
export const heeftStartActie = (producttype: ProductType) => START_TYPES.includes(startType(producttype) ?? '');

/**
 * How a producttype is requested, from the type of its StartInstrument
 * actie: `formulier` opens a prefilled Open Formulieren form, `api` files a
 * verzoek. Shapes the menu only; the backend decides.
 */
export function startSoort(producttype: ProductType): 'verzoek' | 'formulier' {
  return startType(producttype) === 'formulier' ? 'formulier' : 'verzoek';
}

/** The producttype an instrument's `product` URN names (by code). */
export function productTypeByUrn(producttypen: ProductType[], productUrn: string | null | undefined): ProductType | undefined {
  const code = producttypeCode(productUrn);
  return code ? producttypen.find(p => p.code === code || p.uuid === code) : undefined;
}

// ------------------------------------------------------ PDCA overlay types

export interface PlanDetails {
  planUuid: string;
  persoonUuid: string;
  caseDefinitionKey?: string;
  /** GZAC dossier (documentId) this plan is linked to; plan = dossier 1:1. */
  dossierId?: string;
  /** Configurable plan status (Concept, Vastgesteld, ...) while the register status is actief. */
  weergaveStatus?: string;
  /** The positie from the positietype register (PhaseConfig.positieTypen); no free text.
   *  Re-determined over time (an evaluation may move it); there is no target position. */
  beginPositie?: string;
  /** W&P subdoelgroep (segmentation the inwonerpositie aggregates), advised by the intake DMN. */
  subdoelgroep?: string;
  streefEinddatum?: string;
}

export type UitvoeringsStatus = 'GEPLAND' | 'GESTART';

/** What a voortgangsstatus means: drives its tag colour and the Voortgang KPI (NEUTRAAL: assessed, neither good nor bad). */
export type VoortgangBetekenis = 'GAAT_GOED' | 'NEUTRAAL' | 'LET_OP' | 'GAAT_NIET_GOED';

/**
 * One voortgangsstatus of a plan case type (PhaseConfig.voortgangStatussen):
 * the stable code stored on a doel, the name users see and its meaning.
 */
export interface VoortgangStatusOptie {
  code: string;
  naam: string;
  betekenis: VoortgangBetekenis;
}

export interface DoelDetails {
  doelUuid: string;
  planUuid: string;
  /** Refinement of register status actief: gepland or gestart. */
  uitvoeringsStatus: UitvoeringsStatus;
  /** How an active subdoel or hoofddoel is going: code of one of the plan's voortgangsstatussen. */
  voortgangStatus?: string;
  /** Interne toelichting of the voortgang: for colleagues only. */
  interneNotitie?: string;
  /** Externe toelichting of the voortgang: may be shared with the inwoner (and goes into the evaluatieverslag). */
  externeNotitie?: string;
  /** Beoogde einddatum of a subdoel (yyyy-mm-dd): not in the past when set, not after the plan's streefEinddatum. */
  streefEinddatum?: string;
  sortering: number;
}

export interface InstrumentDetails {
  instrumentUuid: string;
  planUuid: string;
  /** Refinement of register status actief: gepland or gestart (an active instrument without a row is gestart). */
  uitvoeringsStatus: UitvoeringsStatus;
  urenBesteed?: number;
  effectiviteitScore?: number;
  effectiviteitToelichting?: string;
  afbreekReden?: string;
  interneNotitie?: string;
  externeNotitie?: string;
}

/** A contactmoment to record or plan (`afgerond` false: planned on `datum`). */
export interface NewContactmoment {
  planUuid: string;
  /** Plain date, yyyy-mm-dd. */
  datum: string;
  afgerond: boolean;
  /** Agenda or notitie of a planned contactmoment (at most 1000 characters). */
  verslag?: string;
}

export interface ContactmomentDetails {
  contactmomentUuid: string;
  planUuid: string;
  geplandeDatum?: string;
  deelnemers?: string;
  actiepunten?: string;
  /** Set when the contactmoment is the result of a completed evaluation session. */
  evaluationSessionId?: string;
}

/** A completed evaluation: its session (contactmoment fields) and the plan changes made during it. */
export interface CompletedEvaluation {
  sessie: EvaluationSession;
  wijzigingen: EvaluationChange[];
}

export interface Actie {
  id: string;
  doelUuid: string;
  /** Optional instrument this taak/opdracht supports (W&P: instrument -> 0..n taken). */
  instrumentUuid?: string;
  title: string;
  description?: string;
  status: string;
  assigneeName?: string;
  priority: string;
  startDate?: string;
  dueDate?: string;
  contactmomentUuid?: string;
  completedDate?: string;
  result?: string;
  /**
   * The GZAC process whose task carries this actie (building block
   * pdca-taak on the plan dossier): its task ends it, and its title,
   * description and deadline are fixed. Absent for an actie from before
   * acties became tasks.
   */
  taakProcessInstanceId?: string;
}

/** Outcome of a product request: the verzoek object in the Objecten API and the product it asks for. */
export interface InstrumentVerzoek {
  objectUrl: string | null;
  productTitel: string;
}

/**
 * A product chosen for a subdoel that is not requested yet: the verzoek is
 * filed from its startdatum (yyyy-mm-dd) once the plan is past concept.
 * `fout` is why the registers refused it when it came up; it then waits for
 * a retry.
 */
export interface IngeplandInstrument {
  id: string;
  planUuid: string;
  doelUuid: string;
  producttypeUuid: string;
  productUrn: string;
  startdatum: string;
  fout: string | null;
}

/** A prefilled form to open for a product: submitting it files the verzoek. */
export interface InstrumentFormulier {
  url: string;
  productTitel: string;
}

/** Outcome of requesting a product: the verzoek filed now, the form to open now, or the instrument ingepland. */
export interface InstrumentAanvraag {
  verzoek: InstrumentVerzoek | null;
  ingepland: IngeplandInstrument | null;
  formulier: InstrumentFormulier | null;
}

/** A verzoek whose instrument has not appeared in the plan yet ("Aangevraagd"). */
export interface OpenVerzoek {
  objectUrl: string | null;
  planUuid: string | null;
  doelUuid: string;
  productUrn: string | null;
  productTitel: string | null;
  /** When it was filed (ISO). */
  aangevraagdOp: string | null;
  /** How long it has been open, in minutes. */
  minutenOpen: number | null;
}

/** The kinds of document the app generates. */
export type DocumentSoort = 'EVALUATIEVERSLAG';

/** AANGEVRAAGD and BEZIG are open: the document is still being made. */
export type DocumentStatus = 'AANGEVRAAGD' | 'BEZIG' | 'GEREED' | 'MISLUKT';

/** A request for a generated document of a bron (for an evaluatieverslag: the evaluation session). */
export interface DocumentAanvraag {
  id: string;
  planUuid: string;
  soort: DocumentSoort;
  bronUuid: string;
  status: DocumentStatus;
  /** ISO datetimes. */
  aangevraagdOp: string;
  bijgewerktOp: string | null;
  bestandsnaam: string | null;
  /** Why it failed (MISLUKT). */
  foutmelding: string | null;
}

/** The content of a finished document, base64-encoded. */
/** Whether documents can be made (a document process is configured). */
export interface DocumentInstellingen { actief: boolean }

export interface DocumentInhoud {
  bestandsnaam: string;
  mediatype: string;
  inhoud: string;
}

/** The subdoelen a lifecycle step started along with an instrument. */
export interface LevenscyclusResultaat {
  gestarteSubdoelen: { uuid: string; titel: string | null }[];
}

export interface HoofddoelWissel {
  gewijzigd: boolean;
  hoofddoelUuid: string;
  van: string | null;
  naar: string | null;
}

/** What is still open in a plan before it is closed. */
export interface AfsluitCheck {
  openSubdoelen: number;
  openInstrumenten: number;
  /** Titles of running instruments managed by an instrument dossier; closing waits for these. */
  openInstrumentdossiers: string[];
  /** null: the Objecten API could not be read. */
  openVerzoeken: number | null;
  /** Acties whose GZAC task is still open. */
  openTaken: number;
  /** Ingeplande instrumenten, not requested yet; closing drops them. */
  ingeplandeInstrumenten: number;
}

/**
 * A medewerker of Open Organisatie as the app shows one: name, contact
 * details, the functie(s) held today and their organisatie. `actief` is
 * false once the medewerker has left; such a medewerker is still named on
 * the plans that refer to it but is no longer offered.
 */
export interface Medewerker {
  uuid: string;
  naam: string;
  email: string;
  telefoon: string;
  functie: string;
  organisatie: string;
  actief: boolean;
}

/**
 * A betrokkene of a plan: a reference to a medewerker of Open Organisatie
 * with what that register knows about it. `bekend` is false (and the
 * register fields empty) when Open Organisatie no longer knows the
 * medewerker.
 */
export interface Betrokkene {
  id: string;
  planUuid: string;
  medewerkerUuid: string;
  /** The plan's casemanager (at most one per plan). */
  isPrimary: boolean;
  bekend: boolean;
  naam: string;
  email: string;
  telefoon: string;
  functie: string;
  organisatie: string;
}

export interface PhaseConfig {
  id: string;
  caseDefinitionKey: string;
  /** JSON array: configurable plan statuses (Concept, Vastgesteld, ...). */
  planStatussen?: string | null;
  /** JSON array of VoortgangStatusOptie: voortgangsstatussen of doelen; empty = the standard list. */
  voortgangStatussen?: string | null;
  /** JSON array: the domein's positietype register (begin/target positions). */
  positieTypen?: string | null;
  /** JSON object: hoofddoeltype name -> subdoeltype names allowed under it. */
  subdoelMapping?: string | null;
  /** JSON object: prefill field -> document path for the create-plan task form. */
  prefillMapping?: string | null;
  /** For an intake case type: the plan case type that results from the intake. */
  planCaseDefinitionKey?: string | null;
}

// ------------------------------------------------------------- stub types

export interface BrpPersoon {
  bsn: string;
  naam: string;
  geboortedatum: string;
  geslacht: string;
  nationaliteit: string;
  adres: { straat: string; huisnummer: string; postcode: string; woonplaats: string };
  burgerlijkeStaat: string;
  kinderen: { naam: string; geboortedatum: string }[];
}

export interface ObjectRecord {
  id: string;
  naam: string;
  type: string;
  monumentnummer?: string;
  bouwperiode?: string;
  adres: { straat: string; huisnummer?: string; postcode: string; woonplaats: string };
  eigenaar: string;
  beheerder: string;
  functie: string;
  status: string;
}
