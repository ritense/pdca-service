/**
 * The changes the Planoverzicht makes, each as one call to the API (closing
 * and reopening are backend use cases) followed by
 * recording it in the user's running evaluation of this plan (a no-op
 * without one). Each returns what the page needs to show the new state.
 */

import { Betrokkene, Medewerker, openplan, pdca, Plan, PlanDetails } from '../shared/api';
import { EvaluationChangeInput, recordEvaluationChange } from '../shared/evaluationSession';
import { planStatus } from '../shared/labels';

/** Closing or reopening the plan, each confirmed in its own modal. */
export type PlanActie = 'afronden' | 'afbreken' | 'heractiveren';

/** The plan fields edited in the Plangegevens card. */
export type PlanVeld = 'casemanager' | 'notitie';

/** A medewerker of Open Organisatie to add as betrokkene; with isPrimary as the plan's casemanager. */
export interface NieuweBetrokkene {
  medewerker: Medewerker;
  isPrimary: boolean;
}

/** How a betrokkene is recorded in an evaluation change: name and functie. */
const betrokkeneTekst = (naam: string, functie: string) => (functie ? `${naam} (${functie})` : naam);

export function overzichtActies(plan: Plan, details: PlanDetails, betrokkenen: Betrokkene[]) {
  const rec = (change: Omit<EvaluationChangeInput, 'subjectType' | 'subjectUuid' | 'subjectTitel'>) =>
    recordEvaluationChange(plan.uuid, { subjectType: 'PLAN', subjectUuid: plan.uuid, subjectTitel: plan.titel, ...change });
  const casemanager = betrokkenen.find(b => b.isPrimary) ?? null;

  return {
    /**
     * Closes the plan with einddatum and redenEinde (optional explanation when
     * afgerond, a required reason when afgebroken) or reopens it, clearing
     * both. The backend owns the rules: closing waits for open instrument
     * dossiers, reopening for the one-active-plan rule.
     */
    async planActie(actie: PlanActie, reden: string): Promise<{ plan: Plan; melding: string }> {
      const updated = actie === 'afronden' ? await pdca.plannen.afronden(plan.uuid, reden)
        : actie === 'afbreken' ? await pdca.plannen.afbreken(plan.uuid, reden)
        : await pdca.plannen.heractiveren(plan.uuid);
      const naar = planStatus(updated.status, details.weergaveStatus).label;
      rec({
        soort: 'PLAN_STATUS', samenvoegen: true,
        vanWaarde: planStatus(plan.status, details.weergaveStatus).label, naarWaarde: naar,
        toelichting: reden || undefined,
      });
      return { plan: updated, melding: actie === 'heractiveren' ? 'Plan heractiveerd' : `Plan ${naar.toLowerCase()}` };
    },

    /** The configurable plan status (Concept, Vastgesteld, ...) in the overlay. */
    async weergaveStatus(weergaveStatus: string): Promise<PlanDetails> {
      const updated = await pdca.plandetails.update(plan.uuid, { weergaveStatus });
      rec({ soort: 'WEERGAVESTATUS', samenvoegen: true, vanWaarde: details.weergaveStatus, naarWaarde: weergaveStatus });
      return updated;
    },

    /**
     * Saves one plan field. notitie lives on the Open Plan plan; the
     * casemanager is one of the plan's betrokkenen (the backend keeps
     * plan.medewerker in step).
     */
    async bewaarVeld(veld: PlanVeld, waarde: string): Promise<{ plan: Plan } | { betrokkenen: Betrokkene[] }> {
      if (veld === 'notitie') {
        const updated = await openplan.plannen.update(plan.uuid, { notitie: waarde.trim() });
        rec({ soort: 'HOOFDDOEL_TOELICHTING', samenvoegen: true, vanWaarde: plan.notitie, naarWaarde: waarde.trim() });
        return { plan: updated };
      }
      if (waarde === casemanager?.id) return { betrokkenen };
      const bijgewerkt = await pdca.betrokkenen.setCasemanager(waarde);
      const nieuw = bijgewerkt.find(b => b.id === waarde);
      rec({ soort: 'CASEMANAGER', samenvoegen: true, vanWaarde: casemanager?.naam, naarWaarde: nieuw?.naam });
      return { betrokkenen: bijgewerkt };
    },

    /** Adds a medewerker as betrokkene; returns the plan's betrokkenen. */
    async voegBetrokkeneToe(invoer: NieuweBetrokkene): Promise<Betrokkene[]> {
      const { medewerker } = invoer;
      await pdca.betrokkenen.create({ planUuid: plan.uuid, medewerkerUuid: medewerker.uuid, isPrimary: invoer.isPrimary });
      rec({ soort: 'BETROKKENE_TOEGEVOEGD', naarWaarde: betrokkeneTekst(medewerker.naam, medewerker.functie) });
      if (invoer.isPrimary) rec({ soort: 'CASEMANAGER', samenvoegen: true, vanWaarde: casemanager?.naam, naarWaarde: medewerker.naam });
      return pdca.betrokkenen.listByPlan(plan.uuid);
    },

    async verwijderBetrokkene(betrokkene: Betrokkene): Promise<void> {
      await pdca.betrokkenen.delete(betrokkene.id);
      rec({ soort: 'BETROKKENE_VERWIJDERD', naarWaarde: betrokkeneTekst(betrokkene.naam, betrokkene.functie) });
      if (betrokkene.isPrimary) rec({ soort: 'CASEMANAGER', samenvoegen: true, vanWaarde: betrokkene.naam, naarWaarde: null });
    },
  };
}
