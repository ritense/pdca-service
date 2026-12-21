/**
 * The shapes the bundles read and write: register objects as the registers
 * return them (Open Plan and Open Klant camelCase, Open Product snake_case
 * fields) and the PDCA overlay's own rows and use-case results.
 */

import type { EvaluationChange, EvaluationSession } from './evaluationSession';
import { producttypeCode } from './urn';

// ------------------------------------------------------- Open Plan types
// Plannen API v1: Plan -> Subject -> Positie -> Doel (the hoofddoel) ->
// Subdoelen, plus the plan's Evaluaties. Dates are plain yyyy-mm-dd; URN
// lists are `[{ urn }]`.

/** Status of a plan; the plan lock applies once it has left `concept`. */
export type PlanStatus = 'concept' | 'vastgesteld' | 'pauze' | 'afgerond' | 'afgebroken';

/** Status of a doel, subdoel and evaluatie; "niet behaald" is `afgebroken` with a toelichting. */
export type DoelStatus = 'gepland' | 'gestart' | 'behaald' | 'afgebroken';

/** One entry of a URN list in Open Plan. */
export interface UrnRef {
  urn: string;
}

export interface Plan {
  uuid: string;
  /** The plan's titel, unique in Open Plan. */
  naam: string;
  omschrijving?: string;
  status: PlanStatus;
  startdatum?: string | null;
  einddatum?: string | null;
  beoogdeStartdatum?: string | null;
  beoogdeEinddatum?: string | null;
  /** The plan dossier as a dossier URN. */
  tsaverwijzing?: string;
  contactmomenten?: UrnRef[];
  /** The casemanager as a medewerker URN; empty without one. */
  eigenaar?: string;
  redenWijziging?: string;
  /** Why the plan was closed (afgerond or afgebroken). */
  toelichtingReden?: string;
}

/** An Open Plan configuratie: the type lists of one plan case type. */
export interface Configuratie {
  uuid: string;
  naam: string;
}

/** What the type registers (doeltype, subdoeltype, positietype, evaluatietype) have in common. */
interface RegisterType {
  uuid: string;
  naam: string;
  omschrijving?: string;
  status?: string;
  /** The configuraties the type belongs to. */
  configuraties?: { uuid: string; naam?: string }[];
}

export type Doeltype = RegisterType;
export type Positietype = RegisterType;

export interface Subdoeltype extends RegisterType {
  /** The doelcategorieën: facet value URNs of Open Product (see `producttypenVoorDoel`). */
  facetten?: UrnRef[];
}

/** The plan's one positie under its subject; its naam is its positietype's. */
export interface Positie {
  uuid: string;
  subject?: { uuid: string };
  positietype?: Positietype;
  naam: string;
}

/** What a doel (the hoofddoel) and a subdoel have in common. */
interface DoelBasis {
  uuid: string;
  /** Named after its (sub)doeltype. */
  naam: string;
  /** The toelichting for the inwoner; of the hoofddoel: the toelichting bij het hoofddoel. */
  omschrijving?: string;
  status: DoelStatus;
  notitieIntern?: string;
  notitieExtern?: string;
  startdatum?: string | null;
  einddatum?: string | null;
  beoogdeStartdatum?: string | null;
  beoogdeEinddatum?: string | null;
  /** Why it was afgebroken (or not behaald). */
  toelichtingReden?: string;
}

/** The plan's hoofddoel: the one doel under its positie. */
export interface Doel extends DoelBasis {
  positie?: { uuid: string; naam?: string };
  doeltype?: Doeltype;
}

export interface Subdoel extends DoelBasis {
  doel?: { uuid: string; naam?: string; status?: DoelStatus };
  subdoeltype?: Subdoeltype;
  /** The instruments under it, as product URNs. */
  producten?: UrnRef[];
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
 * The Open Product facettype whose values are the doelcategorieën a
 * producttype is offered under; a subdoeltype names its doelcategorieën as
 * facet value URNs: the link between the catalog and the subdoelen
 * (`producttypenVoorDoel` in `labels.ts`).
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

/** The producttype a producttype URN names (by code), as verzoeken and ingeplande instrumenten carry it. */
export function productTypeByUrn(producttypen: ProductType[], productUrn: string | null | undefined): ProductType | undefined {
  const code = producttypeCode(productUrn);
  return code ? producttypen.find(p => p.code === code || p.uuid === code) : undefined;
}

/**
 * Status of a product in Open Product: gereed (the instrument is gepland),
 * actief (gestart), verlopen (afgerond) or ingetrokken (afgebroken).
 */
export type ProductStatus = 'gereed' | 'actief' | 'verlopen' | 'ingetrokken';

/** The instrument dossier that manages an instrument: GZAC's route to it. */
export interface InstrumentDossier {
  documentId: string;
  caseDefinitionKey: string | null;
  url: string | null;
}

/**
 * One instrument of a plan: a product in Open Product listed under one of
 * its subdoelen, with its instrument dossier and its overlay row.
 */
export interface PlanInstrument {
  /** The product's uuid. */
  uuid: string;
  naam: string | null;
  /** A [ProductStatus]; another status of Open Product shows as it is. */
  status: string | null;
  startDatum: string | null;
  eindDatum: string | null;
  producttypeUuid: string | null;
  producttypeCode: string | null;
  producttypeNaam: string | null;
  subdoelUuid: string;
  /** Hours spent, kept with the product. */
  uren: number | null;
  dossier: InstrumentDossier | null;
  details: InstrumentDetails | null;
}

// ------------------------------------------------------ PDCA overlay types

/** What a plan is about: an inwoner (PERSON) or an object (OBJECT). */
export type SubjectSoort = 'PERSON' | 'OBJECT';

export interface PlanDetails {
  planUuid: string;
  /** The plan's subject in Open Plan; its positie hangs under it. */
  subjectUuid: string;
  subjectType: SubjectSoort;
  /** The bsn of an inwoner, the object id of an object. */
  subjectSleutel: string;
  caseDefinitionKey?: string;
  /** GZAC dossier (documentId) this plan is linked to; plan = dossier 1:1. */
  dossierId?: string;
  /** W&P subdoelgroep (segmentation the inwonerpositie aggregates), advised by the intake DMN. */
  subdoelgroep?: string;
}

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

/** The overlay row of the hoofddoel or a subdoel; its notes live on the doel in Open Plan. */
export interface DoelDetails {
  doelUuid: string;
  planUuid: string;
  /** How a running subdoel or hoofddoel is going: code of one of the plan's voortgangsstatussen. */
  voortgangStatus?: string;
  sortering: number;
}

/**
 * What [pdca.doeldetails.upsert] writes: the voortgang in the overlay, the
 * interne and externe toelichting as the doel's notitieIntern and
 * notitieExtern in Open Plan.
 */
export interface DoelDetailsInvoer {
  planUuid: string;
  voortgangStatus: string;
  interneNotitie: string;
  externeNotitie: string;
  sortering: number;
}

export interface InstrumentDetails {
  /** The product's uuid. */
  instrumentUuid: string;
  planUuid: string;
  /** How an afgerond instrument ended: behaald or gefaald. */
  resultaat?: string | null;
  effectiviteitScore?: number | null;
  effectiviteitToelichting?: string | null;
  afbreekReden?: string | null;
  interneNotitie?: string | null;
  externeNotitie?: string | null;
}

/** What [pdca.instrumentdetails.upsert] writes; the hours go to the product in Open Product. */
export interface InstrumentDetailsInvoer {
  planUuid: string;
  urenBesteed: number;
  effectiviteitScore: number;
  effectiviteitToelichting: string;
  interneNotitie: string;
  externeNotitie: string;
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
  /** The subdoel (or hoofddoel) the actie belongs to. */
  doelUuid: string;
  /** Optional instrument (product uuid) this taak/opdracht supports (W&P: instrument -> 0..n taken). */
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
  /** The subdoel. */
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
  /** The subdoel. */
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

/** A change of the plan's positie: from and to which positietype naam. */
export interface PositieWissel {
  gewijzigd: boolean;
  positieUuid: string;
  van: string | null;
  naar: string | null;
}

/** What is still open in a plan before it is closed. */
export interface AfsluitCheck {
  /** Subdoelen still gepland or gestart. */
  openSubdoelen: number;
  /** Names of instruments still gereed or actief; closing waits for their instrument dossiers. */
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
  /** For a plan case type: the naam of its configuratie in Open Plan, which supplies its type lists. */
  configuratieNaam?: string | null;
  /** JSON array of VoortgangStatusOptie: voortgangsstatussen of doelen; empty = the standard list. */
  voortgangStatussen?: string | null;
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
