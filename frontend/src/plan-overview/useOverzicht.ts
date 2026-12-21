import { useMemo } from 'react';
import { BrpPersoon, ObjectRecord, pdca, Plan, PlanDetails, registers, VoortgangStatusOptie } from '../shared/api';
import { usePlanTypen } from '../shared/caseConfig';
import { isHttpStatus } from '../shared/http';
import { PlanData, usePlanData } from '../shared/usePlanData';
import { Bron, useResource } from '../shared/useResource';

const BRONNEN = ['structuur', 'doelDetails', 'acties', 'contactmomenten', 'contactmomentDetails', 'betrokkenen'] as const;

export type OverzichtData = Pick<PlanData, typeof BRONNEN[number]>;

/**
 * The plan subject as its overlay row names it: a persoon (bsn) or an
 * object (id), with its display record; null when the register does not
 * know the id.
 */
export type SubjectData =
  | { kind: 'persoon'; bsn: string; brp: BrpPersoon | null }
  | { kind: 'object'; id: string; object: ObjectRecord | null };

/** A register's display record; a 404 (the register does not know the id) is no record, not a failure. */
const ofNietGevonden = <T>(record: Promise<T>): Promise<T | null> =>
  record.catch((e: unknown) => {
    if (isHttpStatus(e, 404)) return null;
    throw e;
  });

async function laadSubject(details: PlanDetails): Promise<SubjectData> {
  const sleutel = details.subjectSleutel;
  if (details.subjectType === 'PERSON') return { kind: 'persoon', bsn: sleutel, brp: await ofNietGevonden(registers.persoon(sleutel)) };
  return { kind: 'object', id: sleutel, object: await ofNietGevonden(registers.object(sleutel)) };
}

/** What the Planoverzicht shows, once the sources it cannot do without are there. */
export interface OverzichtModel {
  data: OverzichtData;
  voortgangOpties: VoortgangStatusOptie[];
}

/**
 * The data of the Planoverzicht. The plan data (with the plan's positie,
 * hoofddoel and subdoelen) and the voortgangsstatussen (the Voortgang KPI)
 * are needed for the page; the subject's display record and the
 * positietypen (to change the positie) are optional and say so when they
 * fail.
 */
export function useOverzicht(plan: Plan, details: PlanDetails) {
  const planData = usePlanData(details, BRONNEN);
  const voortgangOpties = useResource(() => pdca.voortgangStatussen(plan.uuid), [plan.uuid]);
  const typen = usePlanTypen(details.caseDefinitionKey);
  const subject = useResource(() => laadSubject(details), [details.subjectType, details.subjectSleutel]);

  const model = useMemo((): OverzichtModel | null => {
    if (!planData.data || !voortgangOpties.data) return null;
    return { data: planData.data, voortgangOpties: voortgangOpties.data };
  }, [planData.data, voortgangOpties.data]);

  return {
    model,
    planData,
    vereist: [planData, voortgangOpties] as Bron[],
    typen,
    subject,
  };
}
