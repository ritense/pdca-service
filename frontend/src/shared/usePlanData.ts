import {
  Actie, Betrokkene, CompletedEvaluation, ContactmomentDetails, Doel, DoelDetails, Klantcontact, openklant,
  openplan, pdca, PlanDetails, PlanInstrument, Positie, Subdoel,
} from './api';
import { Resource, useResource } from './useResource';

/**
 * The plan in Open Plan, top-down: the positie of its subject, the doel
 * under that positie (the hoofddoel) and the subdoelen under it. A plan
 * whose intake gave no positie or hoofddoel has none.
 */
export interface PlanStructuur {
  positie: Positie | null;
  hoofddoel: Doel | null;
  subdoelen: Subdoel[];
}

/** Everything a plan tab can load about its plan; each tab picks the parts it shows. */
export interface PlanData {
  structuur: PlanStructuur;
  doelDetails: DoelDetails[];
  acties: Actie[];
  /** The plan's instruments: the products under its subdoelen, with dossier and overlay row. */
  instrumenten: PlanInstrument[];
  /** The plan's contactmomenten: klantcontacten in Open Klant. */
  contactmomenten: Klantcontact[];
  contactmomentDetails: ContactmomentDetails[];
  betrokkenen: Betrokkene[];
  /** Completed evaluations with their plan changes (overlay). */
  evaluaties: CompletedEvaluation[];
}

export type PlanBron = keyof PlanData;

/** The plan as [laadPlanData] needs it: its uuid and the subject its overlay row names. */
export type PlanSleutel = Pick<PlanDetails, 'planUuid' | 'subjectUuid'>;

/** Reads the plan's positie, hoofddoel and subdoelen, each from the one above it. */
export async function laadStructuur(subjectUuid: string): Promise<PlanStructuur> {
  const [positie] = await openplan.posities.listBySubject(subjectUuid);
  if (!positie) return { positie: null, hoofddoel: null, subdoelen: [] };
  const [hoofddoel] = await openplan.doelen.listByPositie(positie.uuid);
  if (!hoofddoel) return { positie, hoofddoel: null, subdoelen: [] };
  return { positie, hoofddoel, subdoelen: await openplan.subdoelen.listByDoel(hoofddoel.uuid) };
}

/** One listing per part. */
const LADERS: { [K in Exclude<PlanBron, 'structuur'>]: (planUuid: string) => Promise<PlanData[K]> } = {
  doelDetails: pdca.doeldetails.listByPlan,
  acties: pdca.acties.listByPlan,
  instrumenten: pdca.instrumenten.list,
  contactmomenten: openklant.klantcontacten.listByPlan,
  contactmomentDetails: pdca.contactmomentdetails.listByPlan,
  betrokkenen: pdca.betrokkenen.listByPlan,
  evaluaties: pdca.evaluaties.listByPlan,
};

/**
 * Loads the [bronnen] of a plan in parallel. One failing part fails the
 * whole load: a tab never shows a plan with a part silently missing.
 */
export async function laadPlanData<K extends PlanBron>(plan: PlanSleutel, bronnen: readonly K[]): Promise<Pick<PlanData, K>> {
  const result: Partial<PlanData> = {};
  await Promise.all([...new Set<PlanBron>(bronnen)].map(async bron => {
    if (bron === 'structuur') {
      result.structuur = await laadStructuur(plan.subjectUuid);
    } else {
      (result as Record<string, unknown>)[bron] = await LADERS[bron](plan.planUuid);
    }
  }));
  return result as Pick<PlanData, K>;
}

/** [laadPlanData] as a page resource; pass [bronnen] as a constant. */
export function usePlanData<K extends PlanBron>(plan: PlanSleutel, bronnen: readonly K[]): Resource<Pick<PlanData, K>> {
  return useResource(() => laadPlanData(plan, bronnen), [plan.planUuid, plan.subjectUuid, bronnen.join(',')]);
}
