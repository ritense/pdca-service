/**
 * The changes the Planoverzicht makes, each as one call to the API (status
 * changes and the positie are backend use cases) followed by
 * recording it in the user's running evaluation of this plan (a no-op
 * without one). Each returns what the page needs to show the new state.
 */

import { Betrokkene, Doel, Medewerker, openplan, pdca, Plan, Positie, Positietype } from '../shared/api';
import { EvaluationChangeInput, recordEvaluationChange } from '../shared/evaluationSession';
import { planStatus } from '../shared/labels';
import type { PlanStructuur } from '../shared/usePlanData';

/** Closing or reopening the plan, each confirmed in its own modal. */
export type PlanActie = 'afronden' | 'afbreken' | 'heractiveren';

/** The status steps of a running plan, taken straight from the menu. */
export type StatusStap = 'vaststellen' | 'pauzeren' | 'hervatten';

/** The plan fields edited in the Plangegevens card. */
export type PlanVeld = 'casemanager' | 'notitie' | 'positie';

/** A medewerker of Open Organisatie to add as betrokkene; with isPrimary as the plan's casemanager. */
export interface NieuweBetrokkene {
  medewerker: Medewerker;
  isPrimary: boolean;
}

/** How a betrokkene is recorded in an evaluation change: name and functie. */
const betrokkeneTekst = (naam: string, functie: string) => (functie ? `${naam} (${functie})` : naam);

export function overzichtActies(
  plan: Plan, structuur: PlanStructuur, betrokkenen: Betrokkene[], positietypen: Positietype[] = [],
) {
  const rec = (change: EvaluationChangeInput) => recordEvaluationChange(plan.uuid, change);
  const recPlan = (change: Omit<EvaluationChangeInput, 'subjectType' | 'subjectUuid' | 'subjectTitel'>) =>
    rec({ subjectType: 'PLAN', subjectUuid: plan.uuid, subjectTitel: plan.naam, ...change });
  const casemanager = betrokkenen.find(b => b.isPrimary) ?? null;
  const { positie, hoofddoel } = structuur;

  const statusGewijzigd = (updated: Plan, reden?: string) =>
    recPlan({
      soort: 'PLAN_STATUS', samenvoegen: true,
      vanWaarde: planStatus(plan.status).label, naarWaarde: planStatus(updated.status).label,
      toelichting: reden || undefined,
    });

  return {
    /**
     * Closes the plan with einddatum and toelichtingReden (optional
     * explanation when afgerond, a required reason when afgebroken) or
     * reopens it as vastgesteld, clearing both. The backend owns the rules:
     * closing waits for running instruments, reopening for the
     * one-active-plan rule.
     */
    async planActie(actie: PlanActie, reden: string): Promise<{ plan: Plan; melding: string }> {
      const updated = actie === 'afronden' ? await pdca.plannen.afronden(plan.uuid, reden)
        : actie === 'afbreken' ? await pdca.plannen.afbreken(plan.uuid, reden)
        : await pdca.plannen.heractiveren(plan.uuid);
      statusGewijzigd(updated, reden);
      const naar = planStatus(updated.status).label;
      return { plan: updated, melding: actie === 'heractiveren' ? 'Plan heractiveerd' : `Plan ${naar.toLowerCase()}` };
    },

    /** Vaststellen (concept -> vastgesteld), pauzeren and hervatten. */
    async statusStap(stap: StatusStap): Promise<{ plan: Plan; melding: string }> {
      const updated = stap === 'vaststellen' ? await pdca.plannen.vaststellen(plan.uuid)
        : stap === 'pauzeren' ? await pdca.plannen.pauzeren(plan.uuid)
        : await pdca.plannen.hervatten(plan.uuid);
      statusGewijzigd(updated);
      return { plan: updated, melding: 'Planstatus gewijzigd naar ' + planStatus(updated.status).label };
    },

    /**
     * Saves one plan field. The notitie is the hoofddoel's omschrijving in
     * Open Plan; the positie moves to another positietype of the plan's
     * configuratie; the casemanager is one of the plan's betrokkenen (the
     * backend keeps plan.eigenaar in step).
     */
    async bewaarVeld(veld: PlanVeld, waarde: string):
      Promise<{ hoofddoel: Doel } | { positie: Positie } | { betrokkenen: Betrokkene[] }> {
      if (veld === 'notitie') {
        if (!hoofddoel) throw new Error('Het plan heeft geen hoofddoel');
        const updated = await openplan.doelen.wijzigOmschrijving(hoofddoel.uuid, waarde.trim());
        rec({
          subjectType: 'HOOFDDOEL', subjectUuid: hoofddoel.uuid, subjectTitel: hoofddoel.naam,
          soort: 'HOOFDDOEL_TOELICHTING', samenvoegen: true, vanWaarde: hoofddoel.omschrijving, naarWaarde: waarde.trim(),
        });
        return { hoofddoel: updated };
      }
      if (veld === 'positie') {
        if (!positie) throw new Error('Het plan heeft geen positie');
        const type = positietypen.find(t => t.uuid === waarde);
        const wissel = await pdca.plannen.wijzigPositie(plan.uuid, waarde);
        if (wissel.gewijzigd) {
          rec({
            subjectType: 'POSITIE', subjectUuid: wissel.positieUuid, subjectTitel: 'Positie',
            soort: 'POSITIE', samenvoegen: true, vanWaarde: wissel.van, naarWaarde: wissel.naar,
          });
        }
        return { positie: { ...positie, naam: wissel.naar ?? positie.naam, positietype: type ?? positie.positietype } };
      }
      if (waarde === casemanager?.id) return { betrokkenen };
      const bijgewerkt = await pdca.betrokkenen.setCasemanager(waarde);
      const nieuw = bijgewerkt.find(b => b.id === waarde);
      recPlan({ soort: 'CASEMANAGER', samenvoegen: true, vanWaarde: casemanager?.naam, naarWaarde: nieuw?.naam });
      return { betrokkenen: bijgewerkt };
    },

    /** Adds a medewerker as betrokkene; returns the plan's betrokkenen. */
    async voegBetrokkeneToe(invoer: NieuweBetrokkene): Promise<Betrokkene[]> {
      const { medewerker } = invoer;
      await pdca.betrokkenen.create({ planUuid: plan.uuid, medewerkerUuid: medewerker.uuid, isPrimary: invoer.isPrimary });
      recPlan({ soort: 'BETROKKENE_TOEGEVOEGD', naarWaarde: betrokkeneTekst(medewerker.naam, medewerker.functie) });
      if (invoer.isPrimary) recPlan({ soort: 'CASEMANAGER', samenvoegen: true, vanWaarde: casemanager?.naam, naarWaarde: medewerker.naam });
      return pdca.betrokkenen.listByPlan(plan.uuid);
    },

    async verwijderBetrokkene(betrokkene: Betrokkene): Promise<void> {
      await pdca.betrokkenen.delete(betrokkene.id);
      recPlan({ soort: 'BETROKKENE_VERWIJDERD', naarWaarde: betrokkeneTekst(betrokkene.naam, betrokkene.functie) });
      if (betrokkene.isPrimary) recPlan({ soort: 'CASEMANAGER', samenvoegen: true, vanWaarde: betrokkene.naam, naarWaarde: null });
    },
  };
}
