import { useCallback, useMemo } from 'react';
import {
  Actie, Doel, DoelDetails, heeftStartActie, IngeplandInstrument, openproduct, OpenVerzoek, pdca, Plan, PlanDetails,
  PlanInstrument, ProductType, Subdoel, VoortgangStatusOptie,
} from '../shared/api';
import { CaseConfig, useCaseConfig, usePlanTypen } from '../shared/caseConfig';
import { doelgroepVoorSubject, heeftOpenTaak, instrumentLopend, producttypenVoorDoel } from '../shared/labels';
import { useOpenVerzoeken } from '../shared/useOpenVerzoeken';
import { PlanData, usePlanData } from '../shared/usePlanData';
import { Bron, useResource } from '../shared/useResource';

const BRONNEN = ['structuur', 'doelDetails', 'acties', 'instrumenten'] as const;

/** A doel's voortgangsstatus (overlay) with its interne and externe toelichting (the doel's notes in Open Plan). */
export interface DoelVoortgang {
  voortgangStatus?: string;
  interneNotitie: string;
  externeNotitie: string;
}

/** What the Doelen tab shows, once all of it is there. */
export interface DoelenModel {
  plan: Plan;
  details: PlanDetails;
  /** The plan's hoofddoel (under its positie) and its subdoelen in their order. */
  hoofddoel: Doel | null;
  subdoelen: Subdoel[];
  acties: Actie[];
  voortgangOpties: VoortgangStatusOptie[];
  caseConfig: CaseConfig;
  detailsVanDoel: (uuid: string) => DoelDetails | undefined;
  voortgangVan: (doel: Doel | Subdoel) => DoelVoortgang;
  doelTitel: (uuid: string) => string | null;
  /** Acties under the doel itself; instrument-bound ones show under their instrument. */
  actiesVan: (doelUuid: string) => Actie[];
  alleActiesVan: (doelUuid: string) => Actie[];
  actiesVanInstrument: (instrumentUuid: string) => Actie[];
  instrumentenVan: (subdoelUuid: string) => PlanInstrument[];
  /**
   * What still runs under a subdoel and keeps it from being aborted or
   * removed: its instruments that are gereed or actief (their instrument
   * dossier ends them), its open verzoeken and the acties whose GZAC task is
   * open — the same rule as the backend, named for the modal.
   */
  lopendWerkVan: (subdoelUuid: string, verzoeken: OpenVerzoek[] | undefined) => string[];
}

/**
 * The data of the Doelen tab, each source with its own state. The page
 * needs the plan data, the voortgangsstatussen and the case configuration
 * (subdoelmapping); the subdoeltypen (to add a subdoel), the producttypen
 * (what can be requested), the open verzoeken and the ingeplande
 * instrumenten are sections of their own that can fail without the rest.
 */
export function useDoelenData(plan: Plan, details: PlanDetails) {
  const planData = usePlanData(details, BRONNEN);
  const voortgangOpties = useResource(() => pdca.voortgangStatussen(plan.uuid), [plan.uuid]);
  const caseConfig = useCaseConfig(details.caseDefinitionKey);
  const typen = usePlanTypen(details.caseDefinitionKey);
  const producttypen = useResource(() => openproduct.producttypen.listVoorDoelcategorieen(), []);
  const { verzoeken, volg, volgFormulier } = useOpenVerzoeken(plan.uuid, planData.reload);
  const ingepland = useResource(() => pdca.instrumenten.ingepland(plan.uuid), [plan.uuid]);

  const herlaadPlanData = planData.reload;
  const herlaadVerzoeken = verzoeken.reload;
  const herlaadIngepland = ingepland.reload;
  const herlaad = useCallback(async () => {
    await Promise.all([herlaadPlanData(), herlaadVerzoeken(), herlaadIngepland()]);
  }, [herlaadPlanData, herlaadVerzoeken, herlaadIngepland]);

  const model = useDoelenModel(plan, details, planData.data, voortgangOpties.data, caseConfig.data);

  return {
    model,
    /** Sources the page cannot do without. */
    vereist: [planData, voortgangOpties, caseConfig] as Bron[],
    typen,
    producttypen,
    verzoeken,
    ingepland,
    volgVerzoek: volg,
    volgFormulier,
    herlaad,
  };
}

/** The model of the Doelen tab from its loaded data; exported for tests. */
export function doelenModel(
  plan: Plan,
  details: PlanDetails,
  data: Pick<PlanData, typeof BRONNEN[number]>,
  voortgangOpties: VoortgangStatusOptie[],
  caseConfig: CaseConfig,
): DoelenModel {
  const { structuur, acties, instrumenten } = data;
  const doelDetails = new Map(data.doelDetails.map(d => [d.doelUuid, d]));
  const { hoofddoel } = structuur;
  // The subdoelen render as one flat list under the hoofddoel, ordered by the overlay sortering.
  const subdoelen = [...structuur.subdoelen].sort((a, b) =>
    (doelDetails.get(a.uuid)?.sortering ?? 999) - (doelDetails.get(b.uuid)?.sortering ?? 999));
  const instrumentenVan = (subdoelUuid: string) => instrumenten.filter(i => i.subdoelUuid === subdoelUuid);
  return {
    plan, details, hoofddoel, subdoelen, acties, voortgangOpties, caseConfig,
    detailsVanDoel: uuid => doelDetails.get(uuid),
    voortgangVan: doel => ({
      voortgangStatus: doelDetails.get(doel.uuid)?.voortgangStatus,
      interneNotitie: doel.notitieIntern ?? '',
      externeNotitie: doel.notitieExtern ?? '',
    }),
    doelTitel: uuid => (hoofddoel?.uuid === uuid ? hoofddoel.naam : subdoelen.find(d => d.uuid === uuid)?.naam) ?? null,
    actiesVan: doelUuid => acties.filter(a => a.doelUuid === doelUuid && !a.instrumentUuid),
    alleActiesVan: doelUuid => acties.filter(a => a.doelUuid === doelUuid),
    actiesVanInstrument: instrumentUuid => acties.filter(a => a.instrumentUuid === instrumentUuid),
    instrumentenVan,
    lopendWerkVan: (subdoelUuid, verzoeken) => [
      ...instrumentenVan(subdoelUuid).filter(instrumentLopend)
        .map(i => `${i.naam ?? i.producttypeNaam ?? 'instrument'} (instrumentdossier)`),
      ...verzoekenVan(verzoeken, subdoelUuid).map(v => `${v.productTitel || 'instrument'} (aanvraag)`),
      ...acties.filter(a => a.doelUuid === subdoelUuid && heeftOpenTaak(a)).map(a => `${a.title} (taak)`),
    ],
  };
}

function useDoelenModel(
  plan: Plan,
  details: PlanDetails,
  data: Pick<PlanData, typeof BRONNEN[number]> | undefined,
  voortgangOpties: VoortgangStatusOptie[] | undefined,
  caseConfig: CaseConfig | undefined,
): DoelenModel | null {
  return useMemo(() => {
    if (!data || !voortgangOpties || !caseConfig) return null;
    return doelenModel(plan, details, data, voortgangOpties, caseConfig);
  }, [plan, details, data, voortgangOpties, caseConfig]);
}

/**
 * The producttypen that can be requested under a subdoel: the catalog
 * scoped to the subdoel (a `doelcategorie` facet value among its
 * subdoeltype's facetten, the doelgroep of the plan subject), narrowed to
 * the producttypen Open Product marks as requestable with a StartInstrument
 * actie. Nothing is configured in the app for this.
 */
export function aanvraagbareProducttypen(model: DoelenModel, producttypen: ProductType[], subdoel: Subdoel): ProductType[] {
  return producttypenVoorDoel(producttypen, subdoel.subdoeltype, doelgroepVoorSubject(model.details.subjectType))
    .filter(heeftStartActie);
}

/** The verzoeken of a subdoel that have no instrument yet. */
export const verzoekenVan = (verzoeken: OpenVerzoek[] | undefined, doelUuid: string) =>
  (verzoeken ?? []).filter(v => v.doelUuid === doelUuid);

/** The ingeplande instrumenten of one subdoel, earliest startdatum first (the order the backend lists them in). */
export const ingeplandVan = (ingepland: IngeplandInstrument[] | undefined, doelUuid: string) =>
  (ingepland ?? []).filter(i => i.doelUuid === doelUuid);
