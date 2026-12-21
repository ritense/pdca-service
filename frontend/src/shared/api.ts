/**
 * The API the bundles call, on top of the one HTTP client (`http.ts`): the
 * Maykin registers plus the small PDCA overlay. Every call travels through
 * GZAC to the app's `/data` route; the paths are the app's own API paths.
 *
 * - Open Plan (Plannen API v1: plan, positie, doel, subdoel and the type
 *   lists) is read 1:1 through the backend's register proxy at
 *   /openplan/...: camelCase fields, plain yyyy-mm-dd dates, URN lists as
 *   [{urn}], paginated {count, results}. A plan reads top-down: its overlay
 *   row names its subject, the subject has one positie, the positie one doel
 *   (the hoofddoel) and that doel the subdoelen. The proxy takes only these
 *   reads and one write: the hoofddoel's omschrijving.
 * - Open Product (producttypen) likewise via /openproduct/... (snake_case).
 *   The instruments of a plan are products; the backend lists them
 *   (`pdca.instrumenten.list`), the bundles never read producten directly.
 * - Open Klant (klantcontacten = the plan's contactmomenten) is read via
 *   /openklant/...; creating (also planning) and rescheduling a
 *   contactmoment goes through the overlay API, which writes the
 *   klantcontact with its betrokkene and onderwerpobject.
 * - The PDCA overlay (/api/v1/pdca) stores only what the registers don't
 *   model: voortgang and order per doel, effectiviteit, result and notes
 *   per instrument, the plan's subject index,
 *   deelnemers/actiepunten per contactmoment, completed evaluations with
 *   their plan changes, acties, betrokkenen (references to medewerkers of
 *   Open Organisatie, which the backend reads for the bundles), phase-configs and the
 *   documents generated for the plan (the evaluatieverslag). Its PUT
 *   endpoints are partial updates: an absent field keeps its value, null
 *   clears it.
 * - Every status change and every write with a business rule (the plan's
 *   status and positie, adding, editing, starting, completing, aborting and
 *   removing a subdoel, starting an instrument) is a backend use case under
 *   /api/v1/pdca; the browser never orchestrates them.
 */

import { get, HttpError, listAll, send } from './http';
import {
  type Actie, type AfsluitCheck, type Betrokkene, type BrpPersoon, type CompletedEvaluation, type Configuratie, type ContactmomentDetails,
  type Doel, type DoelDetails, type DoelDetailsInvoer, type Doeltype, type DocumentAanvraag, type DocumentInhoud, type DocumentInstellingen,
  type DocumentSoort, DOELCATEGORIE_FACET, type FacetType, type IngeplandInstrument,
  type InstrumentAanvraag, type InstrumentDetails, type InstrumentDetailsInvoer, type Klantcontact, type LevenscyclusResultaat,
  type Medewerker, type NewContactmoment, type ObjectRecord, type OpenVerzoek, type PhaseConfig, type Plan, type PlanDetails,
  type PlanInstrument, type Positie, type Positietype, type PositieWissel, type ProductType, type Subdoel, type Subdoeltype,
  type VoortgangStatusOptie,
} from './types';

export * from './types';

const OPENPLAN = '/openplan/plannen/api/v1';
const OPENPRODUCT = '/openproduct/producttypen/api/v1';
const OPENKLANT = '/openklant/klantinteracties/api/v1';
/** Base path of the PDCA overlay and use-case API. */
export const PDCA = '/api/v1/pdca';
const ADMIN = '/api/v1/admin';

// ------------------------------------------------------------ Open Plan API

export const openplan = {
  plannen: {
    get: (uuid: string) => get<Plan>(`${OPENPLAN}/plan/${uuid}`),
  },
  posities: {
    /** The positie of the plan's subject (one per subject). */
    listBySubject: (subjectUuid: string) => listAll<Positie>(`${OPENPLAN}/positie`, { subject__uuid: subjectUuid }),
  },
  doelen: {
    /** The doel under the plan's positie: its hoofddoel. */
    listByPositie: (positieUuid: string) => listAll<Doel>(`${OPENPLAN}/doel`, { positie__uuid: positieUuid }),
    /** Only the hoofddoel's omschrijving (the toelichting bij het hoofddoel) is edited directly. */
    wijzigOmschrijving: (uuid: string, omschrijving: string) =>
      send<Doel>('PATCH', `${OPENPLAN}/doel/${uuid}`, { omschrijving, redenWijziging: 'wijzigen' }),
  },
  subdoelen: {
    listByDoel: (doelUuid: string) => listAll<Subdoel>(`${OPENPLAN}/subdoel`, { doel__uuid: doelUuid }),
  },
  /**
   * The type lists of a configuratie. Without one (PDCA Beheer, where the
   * configuratie is still being chosen) every type, each naming its
   * configuraties. Positietypen cannot be filtered on a configuratie in Open
   * Plan, so they are filtered here.
   */
  doeltypen: {
    list: (configuratieUuid?: string) =>
      listAll<Doeltype>(`${OPENPLAN}/doeltype`, configuratieUuid ? { configuraties__uuid: configuratieUuid } : {}),
  },
  subdoeltypen: {
    list: (configuratieUuid?: string) =>
      listAll<Subdoeltype>(`${OPENPLAN}/subdoeltype`, configuratieUuid ? { configuraties__uuid: configuratieUuid } : {}),
  },
  positietypen: {
    list: async (configuratieUuid?: string) => {
      const alle = await listAll<Positietype>(`${OPENPLAN}/positietype`);
      return configuratieUuid ? alle.filter(t => t.configuraties?.some(c => c.uuid === configuratieUuid)) : alle;
    },
  },
};

// --------------------------------------------------------- Open Product API

/** Open Product has no facettype of the name the catalog is scoped by; nothing can be requested until it exists. */
export class FacettypeOntbreekt extends Error {
  constructor() {
    super(`Open Product kent geen facettype '${DOELCATEGORIE_FACET}'`);
  }
}

/** The facettypen with this name, matched case-insensitively (Open Product does not keep the name unique). */
const listFacettypen = (naam: string) => listAll<FacetType>(`${OPENPRODUCT}/facettypen`, { naam__iexact: naam });

export const openproduct = {
  producttypen: {
    /**
     * The catalog a plan chooses from: the producttypen carrying an active
     * value of the facettype `doelcategorie`, read in two steps (the
     * facettype's values, then the producttypen with any of them, filtered
     * by Open Product). Rejects with [FacettypeOntbreekt] without that
     * facettype; a facettype without active values is an empty catalog.
     */
    listVoorDoelcategorieen: async (): Promise<ProductType[]> => {
      const facettypen = await listFacettypen(DOELCATEGORIE_FACET);
      if (facettypen.length === 0) throw new FacettypeOntbreekt();
      const waarden = facettypen.flatMap(f => f.waarden.filter(w => w.actief).map(w => w.uuid));
      if (waarden.length === 0) return [];
      return listAll<ProductType>(`${OPENPRODUCT}/producttypen`, { facetwaarden__uuid__in: waarden.join(',') });
    },
  },
};

// ------------------------------------------------------------ Open Klant API

export const openklant = {
  /** The plan's contactmomenten: klantcontacten with an onderwerpobject pointing at the plan. */
  klantcontacten: {
    listByPlan: (planUuid: string) => listAll<Klantcontact>(`${OPENKLANT}/klantcontacten`, {
      onderwerpobject__onderwerpobjectidentificatorObjectId: planUuid,
      onderwerpobject__onderwerpobjectidentificatorCodeObjecttype: 'plan',
      onderwerpobject__onderwerpobjectidentificatorCodeRegister: 'open-plan',
    }),
  },
};

// ------------------------------------------------------------- PDCA overlay

export const pdca = {
  plandetails: {
    /** Edits the plan's overlay row (its subdoelgroep). */
    update: (planUuid: string, data: Patch<Pick<PlanDetails, 'subdoelgroep'>>) =>
      send<PlanDetails>('PUT', `${PDCA}/plandetails/${planUuid}`, data),
  },
  /** The configuratie in Open Plan of a plan case type; 400 when the case type names none or Open Plan does not know it. */
  configuratie: (caseDefinitionKey: string) => get<Configuratie>(`${PDCA}/configuratie/${caseDefinitionKey}`),
  /** The voortgangsstatussen of a plan (its case type's list); without plan the standard list. */
  voortgangStatussen: (planUuid?: string) =>
    get<VoortgangStatusOptie[]>(`${PDCA}/voortgangstatussen`, planUuid ? { planUuid } : undefined),
  doeldetails: {
    listByPlan: (planUuid: string) => get<DoelDetails[]>(`${PDCA}/doeldetails`, { planUuid }),
    /** Voortgang and sortering in the overlay; the interne and externe toelichting go to the doel in Open Plan. */
    upsert: (doelUuid: string, data: Patch<DoelDetailsInvoer>) =>
      send<DoelDetails>('PUT', `${PDCA}/doeldetails/${doelUuid}`, data),
  },
  contactmomentdetails: {
    listByPlan: (planUuid: string) => get<ContactmomentDetails[]>(`${PDCA}/contactmomentdetails`, { planUuid }),
  },
  /**
   * A contactmoment: the klantcontact in Open Klant plus its overlay row.
   * With afgerond false it is planned (indicatieContactGelukt null, the
   * datum as its planned moment). Contactmomenten are never deleted.
   */
  contactmomenten: {
    create: (data: NewContactmoment) =>
      send<ContactmomentDetails>('POST', `${PDCA}/contactmomenten`, data),
    /** Moves a planned contactmoment to another date; 409 once it took place. */
    reschedule: (contactmomentUuid: string, datum: string) =>
      send<ContactmomentDetails>('PATCH', `${PDCA}/contactmomenten/${contactmomentUuid}`, { datum }),
  },
  instrumentdetails: {
    /** Hours (kept with the product), effectiveness and notes; starting goes through `instrumenten`. */
    upsert: (instrumentUuid: string, data: Patch<InstrumentDetailsInvoer>) =>
      send<InstrumentDetails>('PUT', `${PDCA}/instrumentdetails/${instrumentUuid}`, data),
  },
  /** Completed evaluations with their plan changes; running ones are never listed here. */
  evaluaties: {
    listByPlan: (planUuid: string) => get<CompletedEvaluation[]>(`${PDCA}/evaluaties`, { planUuid }),
  },
  /**
   * Generated documents (the evaluatieverslag of a completed evaluation),
   * made asynchronously by a GZAC process; listed as the latest aanvraag
   * per soort and bron.
   */
  documenten: {
    listByPlan: (planUuid: string) => get<DocumentAanvraag[]>(`${PDCA}/documenten`, { planUuid }),
    /** The finished document (base64); 404 until it is GEREED. */
    instellingen: () => get<DocumentInstellingen>(`${PDCA}/documenten/instellingen`),
    inhoud: (id: string) => get<DocumentInhoud>(`${PDCA}/documenten/${id}/inhoud`),
    /** Makes the document (again); 422 when document generation is off. */
    maak: (data: { soort: DocumentSoort; bronUuid: string }) =>
      send<DocumentAanvraag>('POST', `${PDCA}/documenten`, data),
  },
  acties: {
    listByPlan: (planUuid: string) => get<Actie[]>(`${PDCA}/acties`, { planUuid }),
    create: (data: Partial<Actie> & { doelUuid: string; title: string }) =>
      send<Actie>('POST', `${PDCA}/acties`, data),
    update: (id: string, data: Partial<Actie>) =>
      send<Actie>('PATCH', `${PDCA}/acties/${id}`, data),
    approve: (id: string) => send<Actie>('POST', `${PDCA}/acties/${id}/approve`),
    reject: (id: string) => send<Actie>('POST', `${PDCA}/acties/${id}/reject`),
  },
  betrokkenen: {
    listByPlan: (planUuid: string) => get<Betrokkene[]>(`${PDCA}/betrokkenen`, { planUuid }),
    /** Adds a medewerker of Open Organisatie to the plan; with isPrimary it becomes the casemanager. */
    create: (data: { planUuid: string; medewerkerUuid: string; isPrimary: boolean }) =>
      send<Betrokkene>('POST', `${PDCA}/betrokkenen`, data),
    /** Makes this betrokkene the plan's casemanager; returns the plan's betrokkenen. */
    setCasemanager: (id: string) =>
      send<Betrokkene[]>('PUT', `${PDCA}/betrokkenen/${id}/casemanager`),
    delete: (id: string) => send<void>('DELETE', `${PDCA}/betrokkenen/${id}`),
  },
  /** The medewerkers of Open Organisatie, read by the backend (ARCHITECTURE §6.9). */
  medewerkers: {
    /** The active medewerkers whose name or e-mail contains the text (blank: the first by name), at most 20. */
    zoek: (zoek: string) => get<Medewerker[]>(`${PDCA}/medewerkers`, zoek.trim() ? { zoek: zoek.trim() } : undefined),
    /** One medewerker, also one that has left; 404 when Open Organisatie does not know it. */
    get: (uuid: string) => get<Medewerker>(`${PDCA}/medewerkers/${uuid}`),
  },
  dossiers: {
    /** This plan dossier's plan (direct link in the overlay); 404 when there is none. */
    getPlan: (documentId: string) => get<PlanDetails>(`${PDCA}/dossiers/${documentId}/plan`),
  },
  caseDefinitions: {
    /** Case-definition keys from GZAC, for the case-type dropdown in the admin. */
    list: () => get<string[]>(`${PDCA}/case-definitions`),
    /** Document paths from the GZAC document schema, as path suggestions for the prefill mapping. */
    documentPaths: (caseDefinitionKey: string) =>
      get<string[]>(`${PDCA}/case-definitions/${caseDefinitionKey}/document-paths`),
  },
  phaseConfigs: {
    get: (caseDefKey: string) => get<PhaseConfig>(`${ADMIN}/phase-configs/${caseDefKey}`),
    list: () => get<PhaseConfig[]>(`${ADMIN}/phase-configs`),
    create: (data: Partial<PhaseConfig>) =>
      send<PhaseConfig>('POST', `${ADMIN}/phase-configs`, data),
    update: (key: string, data: Partial<PhaseConfig>) =>
      send<PhaseConfig>('PUT', `${ADMIN}/phase-configs/${key}`, data),
    delete: (key: string) =>
      send<void>('DELETE', `${ADMIN}/phase-configs/${key}`),
  },
  instrumenten: {
    /** The plan's instruments: the products under its subdoelen, with their instrument dossier and overlay row. */
    list: (planUuid: string) => get<PlanInstrument[]>(`${PDCA}/instrumenten`, { planUuid }),
    /**
     * Product requests from a startdatum (yyyy-mm-dd, default today): for
     * today on a plan past concept the app files a verzoek for the
     * producttype's StartInstrument actie (Open Product), which GZAC's
     * instrument dossier picks up to create the instrument, or for a
     * `formulier` product returns the prefilled form that files it;
     * otherwise the product is ingepland and requested on its date (not a
     * `formulier` product: 422). 409 while a verzoek for the same subdoel and
     * product is open or it is ingepland already.
     */
    start: (doelUuid: string, producttypeUuid: string, startdatum?: string) =>
      send<InstrumentAanvraag>('POST', `${PDCA}/instrumenten/start`, { doelUuid, producttypeUuid, startdatum }),
    /** The plan's ingeplande instrumenten, earliest startdatum first. */
    ingepland: (planUuid: string) => get<IngeplandInstrument[]>(`${PDCA}/instrumenten/ingepland`, { planUuid }),
    /** Moves an ingepland instrument to another startdatum (not in the past); also retries one the registers refused. */
    wijzigIngepland: (id: string, startdatum: string) =>
      send<IngeplandInstrument>('PATCH', `${PDCA}/instrumenten/ingepland/${id}`, { startdatum }),
    /** Requests an ingepland instrument now; 409 while the plan is in concept. */
    vraagIngeplandAan: (id: string) => send<InstrumentAanvraag>('POST', `${PDCA}/instrumenten/ingepland/${id}/aanvragen`),
    verwijderIngepland: (id: string) => send<void>('DELETE', `${PDCA}/instrumenten/ingepland/${id}`),
    /** The plan's verzoeken whose instrument has not appeared yet. */
    verzoeken: (planUuid: string) => get<OpenVerzoek[]>(`${PDCA}/instrumenten/verzoeken`, { planUuid }),
    /**
     * A gereed instrument starts (actief); a gepland subdoel of it starts
     * along with it. Ending an instrument is its instrument dossier's.
     */
    starten: (uuid: string) => send<LevenscyclusResultaat>('POST', `${PDCA}/instrumenten/${uuid}/starten`),
  },
  /** The subdoelen of a plan; the hoofddoel is created with the plan and stays. */
  doelen: {
    /** A gepland subdoel under the plan's hoofddoel, named after its subdoeltype; dates yyyy-mm-dd. */
    toevoegen: (data: {
      planUuid: string; subdoeltypeUuid: string; omschrijving: string; beoogdeStartdatum: string | null; beoogdeEinddatum: string | null;
    }) => send<Subdoel>('POST', `${PDCA}/doelen`, data),
    /** The omschrijving and beoogde dates; a field left out stays as it is. */
    wijzigen: (uuid: string, data: { omschrijving?: string; beoogdeStartdatum?: string; beoogdeEinddatum?: string }) =>
      send<Subdoel>('PATCH', `${PDCA}/doelen/${uuid}`, data),
    /** A gepland subdoel starts from today. */
    starten: (uuid: string) => send<Subdoel>('POST', `${PDCA}/doelen/${uuid}/starten`),
    /** Behaald, or not behaald (afgebroken with the required toelichting). */
    afronden: (uuid: string, behaald: boolean, toelichting?: string) =>
      send<Subdoel>('POST', `${PDCA}/doelen/${uuid}/afronden`, { behaald, toelichting }),
    /** Removes a subdoel with its acties; 409 while one of its instruments, aanvragen or actie tasks is open. */
    verwijderen: (uuid: string) => send<void>('DELETE', `${PDCA}/doelen/${uuid}`),
    /** Aborts a subdoel; 409 while an instrument, aanvraag or actie task under it still runs. */
    afbreken: (uuid: string, reden: string) => send<void>('POST', `${PDCA}/doelen/${uuid}/afbreken`, { reden }),
  },
  plannen: {
    /** concept -> vastgesteld: from then on the plan lock applies. */
    vaststellen: (planUuid: string) => send<Plan>('POST', `${PDCA}/plannen/${planUuid}/vaststellen`),
    /** vastgesteld -> pauze. */
    pauzeren: (planUuid: string) => send<Plan>('POST', `${PDCA}/plannen/${planUuid}/pauzeren`),
    /** pauze -> vastgesteld. */
    hervatten: (planUuid: string) => send<Plan>('POST', `${PDCA}/plannen/${planUuid}/hervatten`),
    /** Moves the plan's positie to another positietype of its configuratie. */
    wijzigPositie: (planUuid: string, positietypeUuid: string) =>
      send<PositieWissel>('PUT', `${PDCA}/plannen/${planUuid}/positie`, { positietypeUuid }),
    /** What is still open, to warn before closing. */
    afsluitcheck: (planUuid: string) => get<AfsluitCheck>(`${PDCA}/plannen/${planUuid}/afsluitcheck`),
    afronden: (planUuid: string, reden: string) =>
      send<Plan>('POST', `${PDCA}/plannen/${planUuid}/afronden`, { reden }),
    afbreken: (planUuid: string, reden: string) =>
      send<Plan>('POST', `${PDCA}/plannen/${planUuid}/afbreken`, { reden }),
    /** 409 when the inwoner has another active plan of this type. */
    heractiveren: (planUuid: string) => send<Plan>('POST', `${PDCA}/plannen/${planUuid}/heractiveren`),
  },
};

/** A partial update of an overlay row: an absent field keeps its value, null clears it. */
export type Patch<T> = { [K in keyof T]?: T[K] | null };

/**
 * An id the backend takes as one path segment: `[A-Za-z0-9._~-]`, not `.`
 * or `..`. The backend refuses any other path (403) before a register is
 * asked, so an id outside it is answered here as what it is: not found.
 */
const PADSEGMENT = /^[A-Za-z0-9._~-]+$/;

function inRegister<T>(pad: string, id: string): Promise<T> {
  if (!PADSEGMENT.test(id) || id === '.' || id === '..') {
    return Promise.reject(new HttpError(404, 'Niet gevonden in het register', null));
  }
  return get<T>(`${pad}/${id}`);
}

/** Display stubs for registers outside this integration (BRP, objecten); 404 when the register does not know the id. */
export const registers = {
  persoon: (bsn: string) => inRegister<BrpPersoon>('/api/v1/registers/personen', bsn),
  object: (id: string) => inRegister<ObjectRecord>('/api/v1/registers/objecten', id),
};

