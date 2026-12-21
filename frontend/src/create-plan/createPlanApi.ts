/**
 * Endpoints of the create-plan task form (on the shared HTTP client): the
 * prefill from the intake dossier's content and the one-call plan creation.
 * A refusal is an `HttpError` carrying the backend's own `detail` (unknown
 * hoofddoel, positie outside the configuratie, the one-active-plan rule, a
 * titel that is taken), so the
 * form can tell a refusal (4xx) from an interrupted creation (409 "wordt al
 * aangemaakt", 5xx, no answer) that a retry completes.
 */

import { PDCA } from '../shared/api';
import { get, send } from '../shared/http';

export type SubjectType = 'PERSON' | 'OBJECT';

/** How long the create-plan form waits for the plan: a few minutes, within the backend's claim lease (10 min). */
export const PLAN_AANMAKEN_TIMEOUT_MS = 180_000;

/** Prefill fields found in the dossier content through the case type's prefill mapping. */
export interface PlanPrefill {
  subjectType?: SubjectType;
  subjectId?: string;
  naam?: string;
  objectNaam?: string;
  titel?: string;
  notitie?: string;
  startdatum?: string;
  streefEinddatum?: string;
  beginPositie?: string;
  hoofddoel?: string;
  subdoelgroep?: string;
  doelen?: Record<string, unknown>[];
  instrumenten?: Record<string, unknown>[];
  contactmomenten?: Record<string, unknown>[];
  betrokkenen?: Record<string, unknown>[];
}

export interface PlanPrefillResponse {
  documentId: string;
  caseDefinitionKey?: string | null;
  /** Case type of the plan resulting from this intake dossier; null when the dossier's case type is no intake. */
  planCaseDefinitionKey?: string | null;
  mapping?: Record<string, string>;
  prefill?: PlanPrefill | null;
}

/** Status of an intake subdoel; an afgerond one is behaald unless its `resultaat` is gefaald. */
export type DoelStatus = 'gepland' | 'gestart' | 'afgerond';

/** The backend's reason when the titel is taken: plan titles are unique in Open Plan. */
export const TITEL_BESTAAT = 'er bestaat al een plan met deze titel';
export type EvaluatieStatus = 'gepland' | 'afgerond';

export interface PlanIntakeRequest {
  /** The intake dossier the task form runs in. */
  documentId: string;
  subjectType: SubjectType;
  subjectId: string;
  subjectNaam: string | null;
  titel: string;
  notitie: string;
  /** Doeltype naam of the hoofddoel; it needs a beginPositie (positietype naam). */
  hoofddoel: string;
  subdoelgroep: string | null;
  beginPositie: string | null;
  startdatum: string | null;
  streefEinddatum: string | null;
  doelen: (Record<string, unknown> & {
    doelType: string; beschrijving: string; status: DoelStatus; startdatum: string | null; streefEinddatum: string | null;
  })[];
  /**
   * Instrumenten the plan gets as gepland: producttype code, subdoel
   * (subdoeltype name; empty = the first) and startdatum (null = the subdoel's).
   */
  instrumenten: { product: string; doel: string; startdatum: string | null }[];
  contactmomenten: (Record<string, unknown> & { datum: string; status: EvaluatieStatus; notitie: string })[];
  /** Medewerkers of Open Organisatie by uuid; at most one marked as the casemanager. */
  betrokkenen: { medewerkerUuid: string; casemanager: boolean }[];
}

export interface PlanIntakeResponse {
  planUuid: string;
  documentId: string;
  /** Always set: a plan is only reported once its plan dossier exists. */
  planDossierId: string;
  doelen: number;
  /** Instrumenten gepland; each is requested from its startdatum once the plan is past concept. */
  instrumentenIngepland: number;
  contactmomenten: number;
  betrokkenen?: number;
  warnings?: string[];
  /** This intake's plan was complete already; nothing was created. */
  bestaand?: boolean;
  /** This call completed a plan an earlier, interrupted attempt had started. */
  hervat?: boolean;
}

export const createPlanApi = {
  prefill: (documentId: string) =>
    get<PlanPrefillResponse>(`${PDCA}/dossiers/${documentId}/plan-prefill`),
  /**
   * Plan, doelen, contactmomenten, betrokkenen and the plan dossier in one
   * go, then a verzoek per instrument. Safe to repeat: a retry resumes an
   * interrupted attempt; 409 while another attempt is still running. The
   * call makes dozens of register and GZAC calls, so it may wait well
   * beyond the bridge's default 30 seconds.
   */
  createPlan: (request: PlanIntakeRequest) =>
    send<PlanIntakeResponse>('POST', `${PDCA}/plan-intake`, request, PLAN_AANMAKEN_TIMEOUT_MS),
};
