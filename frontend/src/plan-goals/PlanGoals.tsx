import React, { useState } from 'react';
import { Button, InlineNotification, Select, SelectItem, Tag } from '@carbon/react';
import { Add } from '@carbon/react/icons';
import { Doel, InstrumentAanvraag, ProductType, startSoort } from '../shared/api';
import { openExternalHost } from '../shared/bridge';
import { formatDate, vandaag } from '../shared/dates';
import { EvaluatieBanner } from '../shared/EvaluatieBanner';
import { foutmelding } from '../shared/http';
import { doelStatus } from '../shared/labels';
import { LaadFout, NietGeladen } from '../shared/Meldingen';
import { PlanDossierPagina, PlanPaginaProps } from '../shared/PlanDossierPagina';
import { inConcept, isVergrendeld, PlanSlotMelding, VERGRENDELD_HINT } from '../shared/planSlot';
import { DoelenSkeleton } from '../shared/Skeletons';
import { useEvaluatieSessie } from '../shared/useEvaluatieSessie';
import { eersteFout } from '../shared/useResource';
import { formatUrn } from '../shared/urn';
import { ActieContext, doelenActies } from './doelenActies';
import {
  ActieModal, AfbreekModal, AfbreekTarget, DoelModal, FormulierLink, FormulierModal, StartdatumModal, StartdatumTarget,
  VerwijderModal, VerwijderTarget,
} from './DoelenModals';
import { DoelenHandlers, HoofddoelCard, SubdoelCard } from './SubdoelCard';
import { sorteerSubdoelen, STANDAARD_VOLGORDE, SUBDOEL_VOLGORDES, SubdoelVolgorde } from './subdoelVolgorde';
import { ingeplandVan, useDoelenData } from './useDoelenModel';

/** The "Doelen" case tab. */
export function PlanGoals() {
  return <PlanDossierPagina skeleton={<DoelenSkeleton />}>{props => <DoelenPagina {...props} />}</PlanDossierPagina>;
}

function DoelenPagina({ documentId, plan, details }: PlanPaginaProps) {
  const data = useDoelenData(plan, details);
  /** The user's running evaluation; while it is on this plan, every change here is recorded in it. */
  const evaluatie = useEvaluatieSessie(documentId);
  const [error, setError] = useState<string | null>(null);
  /** Confirmation after requesting or planning a product. */
  const [productStarted, setProductStarted] = useState<{ titel: string; tekst: string } | null>(null);
  /** A prepared form GZAC did not open in a new tab, shown as a link to copy. */
  const [formulierLink, setFormulierLink] = useState<FormulierLink | null>(null);
  /** The startdatum modal: a product to request, or a gepland instrument to move. */
  const [startdatumTarget, setStartdatumTarget] = useState<StartdatumTarget>(null);
  /** The subdoel modal: closed, a new subdoel (null) or the subdoel being edited. */
  const [doelModal, setDoelModal] = useState<{ doel: Doel | null } | null>(null);
  const [actieModal, setActieModal] = useState<ActieContext | null>(null);
  const [afbreekTarget, setAfbreekTarget] = useState<AfbreekTarget>(null);
  const [verwijderTarget, setVerwijderTarget] = useState<VerwijderTarget>(null);
  /** Key of the state action (starten, afronden, actiestatus) under way; one at a time. */
  const [busy, setBusy] = useState<string | null>(null);
  /** The order the subdoelen show in; the viewer's own, for as long as the tab is open. */
  const [volgorde, setVolgorde] = useState<SubdoelVolgorde>(STANDAARD_VOLGORDE);

  const fout = eersteFout(...data.vereist);
  const model = data.model;
  if (!model) {
    return fout
      ? <LaadFout pagina titel="De doelen konden niet geladen worden" error={fout.error} context="dossier" onRetry={fout.reload} />
      : <DoelenSkeleton />;
  }

  const acties = doelenActies(model);
  const vergrendeld = isVergrendeld(plan.uuid, details, model.caseConfig.planStatussen, evaluatie.session);
  const planInConcept = inConcept(details, model.caseConfig.planStatussen);

  /** Runs a state action from a button, one at a time, then reloads; a failure shows as the page error. */
  const run = (key: string, melding: string, action: () => Promise<unknown>) => async () => {
    if (busy) return;
    setBusy(key);
    try {
      await action();
      await data.herlaad();
    } catch (e) {
      setError(`${melding}: ${foutmelding(e)}`);
    } finally {
      setBusy(null);
    }
  };

  /** A modal's save: throws on failure so the modal keeps the error and stays open. */
  const opslaan = (action: () => Promise<unknown>, sluit: () => void) => async () => {
    await action();
    sluit();
    await data.herlaad();
  };

  /**
   * After a product request: a filed verzoek shows as "Aangevraagd" under its
   * subdoel and the page follows it until GZAC's instrument dossier created
   * the instrument; a gepland one just says when it will be requested.
   */
  const naAanvraag = async (aanvraag: InstrumentAanvraag, naam: string, doelUuid: string, productUrn: string) => {
    if (aanvraag.verzoek) {
      setProductStarted({
        titel: 'Instrument aangevraagd',
        tekst: `Verzoek voor "${aanvraag.verzoek.productTitel}" ingediend — het instrument verschijnt zodra GZAC het instrumentdossier heeft aangemaakt.`,
      });
      await data.herlaad();
      data.volgVerzoek(v => v.doelUuid === doelUuid && v.productUrn === productUrn);
    } else if (aanvraag.ingepland) {
      setProductStarted({
        titel: 'Instrument gepland',
        tekst: `"${naam}" wordt aangevraagd vanaf ${formatDate(aanvraag.ingepland.startdatum)}`
          + (planInConcept ? ', zodra het plan is vastgesteld.' : '.'),
      });
      await data.herlaad();
    }
  };

  /**
   * A product requested through a form: the backend prepares the prefilled
   * form and GZAC opens it in a new tab (the sandbox keeps the bundle from
   * doing so; GZAC only opens a page within the Open Formulieren URL of the
   * PDCA configuration, and only during the user activation of the click,
   * so this happens straight after the backend answers); the page stays.
   * When GZAC does not open it, the link is shown to copy, with the reason.
   * Nothing is requested yet: the form files the verzoek once submitted, so
   * the page reloads when the user comes back and shows the product as
   * "Aangevraagd" once the verzoek exists.
   */
  const openFormulier = (producttype: ProductType, doelUuid: string) => {
    const productUrn = formatUrn('producttype', producttype.code || producttype.uuid);
    void run(`formulier-${doelUuid}`, `Formulier voor "${producttype.naam}" openen mislukt`, async () => {
      const aanvraag = await acties.vraagProductAan(producttype, doelUuid);
      const formulier = aanvraag.formulier;
      if (!formulier) {
        // Open Product changed the product to a verzoek meanwhile: it is requested as one.
        await naAanvraag(aanvraag, producttype.naam, doelUuid, productUrn);
        return;
      }
      const geopend = await openExternalHost(formulier.url);
      if (!geopend.opened) setFormulierLink({ formulier, reden: geopend.reason ?? 'not_allowed' });
      setProductStarted({
        titel: geopend.opened ? 'Formulier geopend' : 'Formulier klaargezet',
        tekst: `"${formulier.productTitel}" verschijnt hier als Aangevraagd zodra het formulier is ingezonden.`,
      });
      data.volgFormulier(v => v.doelUuid === doelUuid && v.productUrn === productUrn);
    })();
  };

  const handlers: DoelenHandlers = {
    busy: !!busy,
    vergrendeld,
    planInConcept,
    startDoel: doel => run(`doel-${doel.uuid}`, 'Subdoel starten mislukt', () => acties.startDoel(doel))(),
    rondDoelAf: doel => run(`doel-${doel.uuid}`, 'Subdoel afronden mislukt', () => acties.rondDoelAf(doel))(),
    bewerkDoel: doel => setDoelModal({ doel }),
    breekAf: setAfbreekTarget,
    verwijderDoel: doel => setVerwijderTarget({
      uuid: doel.uuid,
      titel: doel.titel,
      // Removing a doel takes only the instruments that belong to this doel alone.
      instrumenten: model.instrumentenVan(doel.uuid).filter(i => i.doelen.every(d => d.uuid === doel.uuid)).length,
      gepland: ingeplandVan(data.ingepland.data, doel.uuid).length,
      acties: model.alleActiesVan(doel.uuid).length,
      lopendWerk: model.lopendWerkVan(doel.uuid, data.verzoeken.data, 'verwijderen'),
    }),
    nieuweActie: setActieModal,
    actieStatus: (id, actie) => run(`actie-${id}`, 'Actiestatus wijzigen mislukt', () => acties.wijzigActieStatus(id, actie))(),
    startInstrument: inst => run(`instrument-${inst.uuid}`, 'Instrument starten mislukt', () => acties.startInstrument(inst))(),
    rondInstrumentAf: inst => run(`instrument-${inst.uuid}`, 'Instrument afronden mislukt', () => acties.rondInstrumentAf(inst))(),
    kiesProduct: (producttype, doelUuid) => startSoort(producttype) === 'formulier'
      ? openFormulier(producttype, doelUuid)
      : setStartdatumTarget({ soort: 'aanvragen', producttype, doelUuid }),
    wijzigIngepland: (rij, naam) => setStartdatumTarget({ soort: 'wijzigen', rij, naam }),
    vraagIngeplandAan: (rij, naam) => run(`ingepland-${rij.id}`, `Instrument "${naam}" aanvragen mislukt`, async () => {
      const aanvraag = await acties.vraagIngeplandAan(rij, naam);
      await naAanvraag(aanvraag, naam, rij.doelUuid, rij.productUrn);
    })(),
    verwijderIngepland: (rij, naam) =>
      run(`ingepland-${rij.id}`, `Gepland instrument "${naam}" verwijderen mislukt`, () => acties.verwijderIngepland(rij, naam))(),
    probeerIngeplandOpnieuw: (rij, naam) => run(`ingepland-${rij.id}`, `Instrument "${naam}" opnieuw proberen mislukt`,
      () => acties.wijzigIngepland(rij, naam, rij.startdatum > vandaag() ? rij.startdatum : vandaag()))(),
    bewaarDoelBijwerken: (kind, doel) => async invoer => {
      await acties.bewaarDoelBijwerken(kind, doel, invoer);
      await data.herlaad();
    },
    bewaarInstrumentBijwerken: inst => async (registratie, notities) => {
      await acties.bewaarInstrumentBijwerken(inst, registratie, notities);
      await data.herlaad();
    },
  };

  return (
    <div className="pdca-container">
      {error && <InlineNotification className="pdca-notification" kind="error" title="Fout" subtitle={error} lowContrast onCloseButtonClick={() => setError(null)} />}
      {fout && <LaadFout titel="De doelen konden niet worden bijgewerkt" error={fout.error} context="dossier" onRetry={fout.reload} />}
      {evaluatie.session?.planUuid === plan.uuid && <EvaluatieBanner />}
      {evaluatie.fout != null && <NietGeladen wat="Je lopende evaluatie" error={evaluatie.fout} onRetry={evaluatie.opnieuw} />}
      {vergrendeld && plan.status === 'actief' && <PlanSlotMelding wat="Subdoelen en instrumentaanvragen" />}
      {productStarted && (
        <InlineNotification className="pdca-notification" kind="success" title={productStarted.titel} subtitle={productStarted.tekst}
          lowContrast onCloseButtonClick={() => setProductStarted(null)} />
      )}
      {model.actiefHoofddoel && <HoofddoelCard doel={model.actiefHoofddoel} model={model} handlers={handlers} />}
      {model.eerdereHoofddoelen.map(d => {
        const status = doelStatus(d, model.detailsVanDoel(d.uuid), true);
        return (
          <div key={d.uuid} className="pdca-tags pdca-eerder-hoofddoel">
            <span className="pdca-text-wrap">Eerder hoofddoel: {d.titel}</span>
            <Tag size="sm" type={status.tag}>{status.label}</Tag>
          </div>
        );
      })}

      <div className="pdca-phase-bar">
        {model.subdoelen.length > 1 && (
          <Select id="subdoel-volgorde" className="pdca-volgorde" inline size="sm" labelText="Sorteren op" value={volgorde}
            onChange={e => setVolgorde(e.target.value as SubdoelVolgorde)}>
            {SUBDOEL_VOLGORDES.map(v => <SelectItem key={v.key} value={v.key} text={v.label} />)}
          </Select>
        )}
        <div className="pdca-spacer" />
        <Button size="sm" renderIcon={Add} disabled={vergrendeld} title={vergrendeld ? VERGRENDELD_HINT : undefined}
          onClick={() => setDoelModal({ doel: null })}>Subdoel toevoegen</Button>
      </div>

      {model.subdoelen.length === 0 && <div className="pdca-empty"><p>Geen subdoelen gevonden</p></div>}
      {sorteerSubdoelen(model.subdoelen, volgorde, model.detailsVanDoel).map(doel => (
        <SubdoelCard key={doel.uuid} doel={doel} model={model} producttypen={data.producttypen}
          verzoeken={data.verzoeken} ingepland={data.ingepland} handlers={handlers} />
      ))}

      <DoelModal open={!!doelModal} doel={doelModal?.doel ?? null} doeltypen={model.doeltypen}
        hoofddoelNaam={model.actiefHoofddoelNaam} subdoelMapping={model.caseConfig.subdoelMapping}
        huidigeEinddatum={doelModal?.doel ? model.detailsVanDoel(doelModal.doel.uuid)?.streefEinddatum : undefined}
        planEinddatum={details.streefEinddatum}
        onClose={() => setDoelModal(null)}
        onSave={invoer => opslaan(() => acties.bewaarDoel(doelModal?.doel ?? null, invoer), () => setDoelModal(null))()} />
      <StartdatumModal target={startdatumTarget} planInConcept={planInConcept} onClose={() => setStartdatumTarget(null)}
        onSubmit={async startdatum => {
          const target = startdatumTarget!;
          if (target.soort === 'wijzigen') {
            await opslaan(() => acties.wijzigIngepland(target.rij, target.naam, startdatum), () => setStartdatumTarget(null))();
            return;
          }
          const { producttype, doelUuid } = target;
          const aanvraag = await acties.vraagProductAan(producttype, doelUuid, startdatum);
          setStartdatumTarget(null);
          await naAanvraag(aanvraag, producttype.naam, doelUuid, formatUrn('producttype', producttype.code || producttype.uuid));
        }} />
      <FormulierModal link={formulierLink} onClose={() => setFormulierLink(null)} />
      <ActieModal open={!!actieModal} ctx={actieModal} onClose={() => setActieModal(null)}
        onSave={(ctx, invoer) => opslaan(() => acties.voegActieToe(ctx, invoer), () => setActieModal(null))()} />
      <AfbreekModal target={afbreekTarget} onClose={() => setAfbreekTarget(null)}
        onSubmit={reden => opslaan(() => acties.breekAf(afbreekTarget!, reden), () => setAfbreekTarget(null))()} />
      <VerwijderModal target={verwijderTarget} onClose={() => setVerwijderTarget(null)}
        onSubmit={() => opslaan(() => acties.verwijderDoel(verwijderTarget!), () => setVerwijderTarget(null))()} />
    </div>
  );
}
