/**
 * The changes the Doelen tab makes, each as one call to the API
 * (lifecycle steps are backend use cases) followed by recording it in the
 * user's running evaluation of this plan (a no-op without one). Reloading
 * is up to the page.
 */

import {
  Actie, Doel, IngeplandInstrument, LevenscyclusResultaat, pdca, PlanInstrument, ProductType, Subdoel,
} from '../shared/api';
import { EvaluationChangeInput, recordEvaluationChange } from '../shared/evaluationSession';
import { formatDate } from '../shared/dates';
import { actieStatus, voortgangStatus } from '../shared/labels';
import type { DoelenModel } from './useDoelenModel';

export type Notities = { interneNotitie: string; externeNotitie: string };
/**
 * Voortgang of a doel: the code of its voortgangsstatus (empty when it has
 * none or the doel is closed) with its interne and externe toelichting
 * (stored as the doel's interne and externe notitie).
 */
export type VoortgangInvoer = Notities & { status: string };
export type RegistratieInvoer = { uren: number | null; score: number | null; toelichting: string };
/**
 * What the subdoel modal saves: the subdoeltype (for a new subdoel), the
 * omschrijving for the inwoner and the beoogde start- and einddatum
 * (yyyy-mm-dd; the einddatum empty for none, else after the startdatum).
 */
export type DoelInvoer = { subdoeltypeUuid: string; omschrijving: string; beoogdeStartdatum: string; beoogdeEinddatum: string };
export type ActieInvoer = Partial<Actie> & { title: string };
/** The doel (and optionally the instrument) a new actie belongs to. */
export type ActieContext = { doelUuid: string; instrumentUuid?: string };

/** An instrument's hours (kept with its product) and effectiviteit (overlay). */
export type Registratie = { uren?: number | null; effectiviteitScore?: number | null };

/** The registration of [inst] as it stands. */
export const registratieVan = (inst: PlanInstrument): Registratie =>
  ({ uren: inst.uren, effectiviteitScore: inst.details?.effectiviteitScore });

/** "12 uur · effectiviteit 4/5": an instrument's registration as recorded in an evaluation. */
export function registratieSamenvatting(r: Registratie | undefined): string | null {
  if (!r) return null;
  const delen = [
    r.uren != null ? `${r.uren} uur` : null,
    r.effectiviteitScore != null ? `effectiviteit ${r.effectiviteitScore}/5` : null,
  ].filter(Boolean);
  return delen.length > 0 ? delen.join(' · ') : null;
}

/** An instrument's name as it shows and is recorded. */
export const instrumentNaam = (inst: PlanInstrument): string => inst.naam ?? inst.producttypeNaam ?? 'Instrument';

export function doelenActies(model: DoelenModel) {
  const { plan } = model;
  const rec = (change: EvaluationChangeInput) => recordEvaluationChange(plan.uuid, change);
  const subdoel = (doel: { uuid: string; naam: string }, soort: string, extra: Partial<EvaluationChangeInput> = {}) =>
    rec({ subjectType: 'SUBDOEL', subjectUuid: doel.uuid, subjectTitel: doel.naam, soort, ...extra });
  const instrument = (inst: { uuid: string; naam: string }, soort: string, extra: Partial<EvaluationChangeInput> = {}) =>
    rec({ subjectType: 'INSTRUMENT', subjectUuid: inst.uuid, subjectTitel: inst.naam, soort, ...extra });
  /** The subdoelen the backend started along with an instrument (a subdoel starts with its first started instrument). */
  const gestarteSubdoelen = (resultaat: LevenscyclusResultaat) => resultaat.gestarteSubdoelen.forEach(s =>
    subdoel({ uuid: s.uuid, naam: s.titel ?? model.doelTitel(s.uuid) ?? '' }, 'SUBDOEL_GESTART'));

  /** The internal and external notes of an instrument. */
  const notities = async (inst: PlanInstrument, na: Notities) => {
    const voor = inst.details;
    await pdca.instrumentdetails.upsert(inst.uuid, { planUuid: plan.uuid, ...na });
    const wijziging = (soort: string, van: string | null | undefined, naar: string) => {
      if ((van || '') !== naar) {
        instrument({ uuid: inst.uuid, naam: instrumentNaam(inst) }, soort, { samenvoegen: true, vanWaarde: van, naarWaarde: naar });
      }
    };
    wijziging('INTERNE_NOTITIE', voor?.interneNotitie, na.interneNotitie);
    wijziging('EXTERNE_NOTITIE', voor?.externeNotitie, na.externeNotitie);
  };

  return {
    /**
     * Requests a product from a startdatum (default today). For today on a
     * plan past concept the app files a verzoek and creates nothing in the
     * plan itself; GZAC's instrument dossier picks it up and creates the
     * instrument. For a `formulier` product it returns the prefilled form
     * instead, which files the verzoek once submitted; only the opening is
     * recorded, the filing does not pass through here. Otherwise the backend
     * plans it, and it is requested on its date.
     */
    async vraagProductAan(producttype: ProductType, doelUuid: string, startdatum?: string) {
      const aanvraag = await pdca.instrumenten.start(doelUuid, producttype.uuid, startdatum);
      const doel = { uuid: doelUuid, naam: model.doelTitel(doelUuid) ?? '' };
      if (aanvraag.verzoek) subdoel(doel, 'PRODUCT_AANGEVRAAGD', { naarWaarde: aanvraag.verzoek.productTitel });
      else if (aanvraag.formulier) subdoel(doel, 'PRODUCT_FORMULIER_GEOPEND', { naarWaarde: aanvraag.formulier.productTitel });
      else if (aanvraag.ingepland) {
        subdoel(doel, 'PRODUCT_INGEPLAND', { naarWaarde: `${producttype.naam} vanaf ${formatDate(aanvraag.ingepland.startdatum)}` });
      }
      return aanvraag;
    },

    /** Moves an ingepland instrument to another startdatum; for one the registers refused, also the retry. */
    async wijzigIngepland(rij: IngeplandInstrument, naam: string, startdatum: string) {
      await pdca.instrumenten.wijzigIngepland(rij.id, startdatum);
      if (startdatum !== rij.startdatum) {
        instrument({ uuid: rij.id, naam }, 'INSTRUMENT_STARTDATUM', {
          samenvoegen: true, vanWaarde: formatDate(rij.startdatum), naarWaarde: formatDate(startdatum),
        });
      }
    },

    /** Requests an ingepland instrument now, before its date. */
    async vraagIngeplandAan(rij: IngeplandInstrument, naam: string) {
      const aanvraag = await pdca.instrumenten.vraagIngeplandAan(rij.id);
      subdoel({ uuid: rij.doelUuid, naam: model.doelTitel(rij.doelUuid) ?? '' }, 'PRODUCT_AANGEVRAAGD', {
        naarWaarde: aanvraag.verzoek?.productTitel ?? naam,
      });
      return aanvraag;
    },

    async verwijderIngepland(rij: IngeplandInstrument, naam: string) {
      await pdca.instrumenten.verwijderIngepland(rij.id);
      subdoel({ uuid: rij.doelUuid, naam: model.doelTitel(rij.doelUuid) ?? '' }, 'INGEPLAND_VERWIJDERD', { naarWaarde: naam });
    },

    /**
     * Subdoelen come from the subdoeltypen of the plan's configuratie: the
     * name is the subdoeltype's; free text only as omschrijving for the
     * inwoner. An existing subdoel changes in one call with only what
     * changed; the backend checks the dates against today and the plan's.
     */
    async bewaarDoel(bestaand: Subdoel | null, data: DoelInvoer) {
      if (bestaand) {
        const oudeStart = bestaand.beoogdeStartdatum ?? '';
        const oudeEinde = bestaand.beoogdeEinddatum ?? '';
        const oudeOmschrijving = bestaand.omschrijving ?? '';
        const wijziging = {
          ...(data.beoogdeStartdatum && data.beoogdeStartdatum !== oudeStart ? { beoogdeStartdatum: data.beoogdeStartdatum } : {}),
          ...(data.beoogdeEinddatum && data.beoogdeEinddatum !== oudeEinde ? { beoogdeEinddatum: data.beoogdeEinddatum } : {}),
          ...(data.omschrijving !== oudeOmschrijving ? { omschrijving: data.omschrijving } : {}),
        };
        if (Object.keys(wijziging).length === 0) return;
        await pdca.doelen.wijzigen(bestaand.uuid, wijziging);
        if (wijziging.beoogdeEinddatum) {
          subdoel(bestaand, 'BEOOGDE_EINDDATUM', {
            samenvoegen: true, vanWaarde: formatDate(oudeEinde) || null, naarWaarde: formatDate(wijziging.beoogdeEinddatum),
          });
        }
        if (wijziging.beoogdeStartdatum) {
          subdoel(bestaand, 'STARTDATUM', {
            samenvoegen: true, vanWaarde: formatDate(oudeStart) || null, naarWaarde: formatDate(wijziging.beoogdeStartdatum),
          });
        }
        if (wijziging.omschrijving !== undefined) {
          subdoel(bestaand, 'SUBDOEL_BEWERKT', { vanWaarde: null, naarWaarde: 'toelichting aangepast' });
        }
        return;
      }
      const doel = await pdca.doelen.toevoegen({
        planUuid: plan.uuid,
        subdoeltypeUuid: data.subdoeltypeUuid,
        omschrijving: data.omschrijving,
        beoogdeStartdatum: data.beoogdeStartdatum || null,
        beoogdeEinddatum: data.beoogdeEinddatum || null,
      });
      subdoel(doel, 'SUBDOEL_TOEGEVOEGD');
    },

    async verwijderDoel(doel: { uuid: string; naam: string }) {
      await pdca.doelen.verwijderen(doel.uuid);
      subdoel(doel, 'SUBDOEL_VERWIJDERD');
    },

    async startDoel(doel: Subdoel) {
      await pdca.doelen.starten(doel.uuid);
      subdoel(doel, 'SUBDOEL_GESTART');
    },

    async rondDoelAf(doel: Subdoel) {
      await pdca.doelen.afronden(doel.uuid, true);
      subdoel(doel, 'SUBDOEL_AFGEROND');
    },

    /** Aborting requires a reason; a subdoel is refused while an instrument, aanvraag or actie task under it still runs. */
    async breekAf(doel: { uuid: string; naam: string }, reden: string) {
      await pdca.doelen.afbreken(doel.uuid, reden);
      subdoel(doel, 'SUBDOEL_AFGEBROKEN', { naarWaarde: reden });
    },

    async voegActieToe(ctx: ActieContext, data: ActieInvoer) {
      const actie = await pdca.acties.create({ doelUuid: ctx.doelUuid, instrumentUuid: ctx.instrumentUuid, ...data });
      rec({ subjectType: 'ACTIE', subjectUuid: actie.id, subjectTitel: actie.title, soort: 'ACTIE_TOEGEVOEGD' });
    },

    /** `approve`/`reject` review an actie; anything else is its new status. */
    async wijzigActieStatus(id: string, actie: string) {
      const voor = model.acties.find(a => a.id === id);
      const na = actie === 'approve' ? await pdca.acties.approve(id)
        : actie === 'reject' ? await pdca.acties.reject(id)
        : await pdca.acties.update(id, { status: actie });
      rec({
        subjectType: 'ACTIE', subjectUuid: id, subjectTitel: na.title, soort: 'ACTIE_STATUS', samenvoegen: true,
        vanWaarde: voor ? actieStatus(voor.status).label : null, naarWaarde: actieStatus(na.status).label,
      });
    },

    /** Starts a gereed instrument; its subdoel starts along with it when it was gepland. */
    async startInstrument(inst: PlanInstrument) {
      const resultaat = await pdca.instrumenten.starten(inst.uuid);
      instrument({ uuid: inst.uuid, naam: instrumentNaam(inst) }, 'INSTRUMENT_GESTART');
      gestarteSubdoelen(resultaat);
    },

    /**
     * Voortgang of a subdoel or the hoofddoel with its interne and externe
     * toelichting, written in one call; only what changed is sent and
     * recorded. With a voortgangsstatus the externe toelichting is the
     * reason of the recorded VOORTGANG change (when it was changed itself),
     * so the evaluatieverslag shows it with the voortgang; without one it is
     * recorded on its own. The interne toelichting is recorded as an
     * internal change, which no document shows.
     */
    async bewaarDoelBijwerken(kind: 'SUBDOEL' | 'HOOFDDOEL', doel: Doel | Subdoel, invoer: VoortgangInvoer) {
      const voor = model.voortgangVan(doel);
      const statusGewijzigd = !!invoer.status && invoer.status !== (voor.voortgangStatus ?? '');
      const internGewijzigd = invoer.interneNotitie !== voor.interneNotitie;
      const externGewijzigd = invoer.externeNotitie !== voor.externeNotitie;
      if (!statusGewijzigd && !internGewijzigd && !externGewijzigd) return;
      await pdca.doeldetails.upsert(doel.uuid, {
        planUuid: plan.uuid,
        ...(statusGewijzigd ? { voortgangStatus: invoer.status } : {}),
        ...(internGewijzigd ? { interneNotitie: invoer.interneNotitie } : {}),
        ...(externGewijzigd ? { externeNotitie: invoer.externeNotitie } : {}),
      });
      const doelWijziging = (soort: string, extra: Partial<EvaluationChangeInput>) =>
        rec({ subjectType: kind, subjectUuid: doel.uuid, subjectTitel: doel.naam, soort, samenvoegen: true, ...extra });
      if (statusGewijzigd || (externGewijzigd && invoer.status)) {
        doelWijziging('VOORTGANG', {
          vanWaarde: voor.voortgangStatus ? voortgangStatus(voor.voortgangStatus, model.voortgangOpties).label : null,
          naarWaarde: voortgangStatus(invoer.status, model.voortgangOpties).label,
          toelichting: externGewijzigd ? invoer.externeNotitie : undefined,
        });
      } else if (externGewijzigd) {
        doelWijziging('EXTERNE_TOELICHTING', { vanWaarde: voor.externeNotitie, naarWaarde: invoer.externeNotitie });
      }
      if (internGewijzigd) {
        doelWijziging('INTERNE_TOELICHTING', { vanWaarde: voor.interneNotitie, naarWaarde: invoer.interneNotitie });
      }
    },

    /**
     * Hours (kept with the product), effectiveness and notes of an
     * instrument; emptied fields are sent as null, which clears them.
     */
    async bewaarInstrumentBijwerken(inst: PlanInstrument, registratie: RegistratieInvoer | null, na: Notities | null) {
      const voor = inst.details;
      if (registratie) {
        await pdca.instrumentdetails.upsert(inst.uuid, {
          planUuid: plan.uuid,
          urenBesteed: registratie.uren,
          effectiviteitScore: registratie.score,
          effectiviteitToelichting: registratie.toelichting,
        });
        instrument({ uuid: inst.uuid, naam: instrumentNaam(inst) }, 'INSTRUMENT_REGISTRATIE', {
          samenvoegen: true,
          vanWaarde: registratieSamenvatting(registratieVan(inst)),
          naarWaarde: registratieSamenvatting({ uren: registratie.uren, effectiviteitScore: registratie.score }),
          toelichting: registratie.toelichting !== (voor?.effectiviteitToelichting ?? '') ? registratie.toelichting : undefined,
        });
      }
      if (na) await notities(inst, na);
    },
  };
}
