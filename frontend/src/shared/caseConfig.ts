import { Configuratie, Doeltype, openplan, pdca, PhaseConfig, Positietype, Subdoeltype } from './api';
import { isHttpStatus } from './http';
import { Resource, useResource } from './useResource';
import { opNaam } from './labels';

/** A JSON array from the case configuration as strings; empty when absent or malformed. */
export function jsonLijst(json: string | null | undefined): string[] {
  try {
    const waarde = JSON.parse(json || '[]');
    return Array.isArray(waarde) ? waarde.map(String) : [];
  } catch {
    return [];
  }
}

/** What the plan pages take from a case type's configuration. */
export interface CaseConfig {
  /** JSON object hoofddoeltype name -> subdoeltype names (see `subdoelTypenVoorHoofddoel`). */
  subdoelMapping: string | null;
}

/** The settings of [cfg]; a case type without configuration (null) has none. */
export function caseConfigVan(cfg: PhaseConfig | null): CaseConfig {
  return { subdoelMapping: cfg?.subdoelMapping ?? null };
}

/** The settings of a case type's configuration; empty when it has none (404) or there is no case type. */
export async function laadCaseConfig(caseDefinitionKey: string | null | undefined): Promise<CaseConfig> {
  if (!caseDefinitionKey) return caseConfigVan(null);
  try {
    return caseConfigVan(await pdca.phaseConfigs.get(caseDefinitionKey));
  } catch (e) {
    if (isHttpStatus(e, 404)) return caseConfigVan(null);
    throw e;
  }
}

/** [laadCaseConfig] as a page resource. */
export function useCaseConfig(caseDefinitionKey: string | null | undefined): Resource<CaseConfig> {
  return useResource(() => laadCaseConfig(caseDefinitionKey), [caseDefinitionKey]);
}

/**
 * The type lists of a plan case type: the doeltypen (hoofddoelen),
 * subdoeltypen and positietypen of its configuratie in Open Plan, each A–Z.
 */
export interface PlanTypen {
  configuratie: Configuratie;
  doeltypen: Doeltype[];
  subdoeltypen: Subdoeltype[];
  positietypen: Positietype[];
}

/** The type lists of a plan case type; fails when it names no configuratie (400) or there is no case type. */
export async function laadPlanTypen(caseDefinitionKey: string | null | undefined): Promise<PlanTypen> {
  if (!caseDefinitionKey) throw new Error('Het plan hoort niet bij een plan-dossiertype');
  const configuratie = await pdca.configuratie(caseDefinitionKey);
  const [doeltypen, subdoeltypen, positietypen] = await Promise.all([
    openplan.doeltypen.list(configuratie.uuid),
    openplan.subdoeltypen.list(configuratie.uuid),
    openplan.positietypen.list(configuratie.uuid),
  ]);
  return { configuratie, doeltypen: opNaam(doeltypen), subdoeltypen: opNaam(subdoeltypen), positietypen: opNaam(positietypen) };
}

/** [laadPlanTypen] as a page resource. */
export function usePlanTypen(caseDefinitionKey: string | null | undefined): Resource<PlanTypen> {
  return useResource(() => laadPlanTypen(caseDefinitionKey), [caseDefinitionKey]);
}
