import React, { useState } from 'react';
import { InlineNotification } from '@carbon/react';
import { EvaluatieBanner } from '../shared/EvaluatieBanner';
import { foutmelding } from '../shared/http';
import { LaadFout, NietGeladen } from '../shared/Meldingen';
import { PlanDossierPagina, PlanPaginaProps } from '../shared/PlanDossierPagina';
import { isVergrendeld } from '../shared/planSlot';
import { OverzichtSkeleton } from '../shared/Skeletons';
import { useEvaluatieSessie } from '../shared/useEvaluatieSessie';
import { eersteFout } from '../shared/useResource';
import { KpiTegels } from './KpiTegels';
import { overzichtActies, PlanActie, StatusStap } from './overzichtActies';
import { PlanActieModal } from './PlanActieModal';
import { PlanGegevens, RecenteEvaluaties } from './PlanGegevens';
import { PlanKop, SubjectKaart } from './PlanKop';
import { useOverzicht } from './useOverzicht';
import { Betrokkenen } from './Betrokkenen';

/** The "Planoverzicht" case tab. */
export function PlanOverview() {
  return <PlanDossierPagina skeleton={<OverzichtSkeleton />}>{props => <OverzichtPagina {...props} />}</PlanDossierPagina>;
}

function OverzichtPagina({ documentId, plan, details, setPlan }: PlanPaginaProps) {
  const overzicht = useOverzicht(plan, details);
  /** The user's running evaluation; while it is on this plan, every change here is recorded in it. */
  const evaluatie = useEvaluatieSessie(documentId);
  const [error, setError] = useState<string | null>(null);
  const [successMsg, setSuccessMsg] = useState<string | null>(null);
  const [planActie, setPlanActie] = useState<PlanActie | null>(null);

  const fout = eersteFout(...overzicht.vereist);
  const model = overzicht.model;
  if (!model) {
    return fout
      ? <LaadFout pagina titel="Het planoverzicht kon niet geladen worden" error={fout.error} context="dossier" onRetry={fout.reload} />
      : <OverzichtSkeleton />;
  }

  const { betrokkenen, structuur } = model.data;
  const casemanager = betrokkenen.find(b => b.isPrimary) ?? null;
  const positietypen = overzicht.typen.data?.positietypen;
  const acties = overzichtActies(plan, structuur, betrokkenen, positietypen);
  const vergrendeld = isVergrendeld(plan, evaluatie.session);
  const setBetrokkenen = (lijst: typeof betrokkenen) => overzicht.planData.mutate(d => ({ ...d!, betrokkenen: lijst }));
  const setStructuur = (wijziging: Partial<typeof structuur>) =>
    overzicht.planData.mutate(d => ({ ...d!, structuur: { ...d!.structuur, ...wijziging } }));

  const showSuccess = (msg: string) => {
    setSuccessMsg(msg);
    setTimeout(() => setSuccessMsg(null), 3000);
  };

  const statusStap = async (stap: StatusStap) => {
    try {
      const { plan: bijgewerkt, melding } = await acties.statusStap(stap);
      setPlan(bijgewerkt);
      showSuccess(melding);
    } catch (e) {
      setError('Planstatus wijzigen mislukt: ' + foutmelding(e));
    }
  };

  return (
    <div className="pdca-container">
      {error && (
        <InlineNotification className="pdca-notification" kind="error" title="Fout" subtitle={error} lowContrast
          onCloseButtonClick={() => setError(null)} />
      )}
      {fout && <LaadFout titel="Het planoverzicht kon niet worden bijgewerkt" error={fout.error} context="dossier" onRetry={fout.reload} />}
      {successMsg && (
        <InlineNotification className="pdca-notification" kind="success" title="Gelukt" subtitle={successMsg} lowContrast
          onCloseButtonClick={() => setSuccessMsg(null)} />
      )}
      {evaluatie.session?.planUuid === plan.uuid && <EvaluatieBanner />}
      {evaluatie.fout != null && <NietGeladen wat="Je lopende evaluatie" error={evaluatie.fout} onRetry={evaluatie.opnieuw} />}

      <PlanKop plan={plan} details={details} positie={structuur.positie?.naam} casemanager={casemanager}
        onStatusStap={statusStap} onPlanActie={setPlanActie} />
      <SubjectKaart details={details} subject={overzicht.subject} />
      <KpiTegels model={model} />

      <div className="pdca-content-grid">
        <div>
          {overzicht.typen.error != null && (
            <NietGeladen wat="De positietypen van het plan" error={overzicht.typen.error} onRetry={overzicht.typen.reload} />
          )}
          <PlanGegevens details={details} model={model} positietypen={positietypen} casemanager={casemanager}
            vergrendeld={vergrendeld}
            onSave={async (veld, waarde) => {
              const resultaat = await acties.bewaarVeld(veld, waarde);
              if ('hoofddoel' in resultaat) setStructuur({ hoofddoel: resultaat.hoofddoel });
              else if ('positie' in resultaat) setStructuur({ positie: resultaat.positie });
              else setBetrokkenen(resultaat.betrokkenen);
              showSuccess('Wijziging opgeslagen');
            }} />
          <RecenteEvaluaties contactmomenten={model.data.contactmomenten} />
        </div>
        <div>
          <Betrokkenen betrokkenen={betrokkenen}
            onToevoegen={async invoer => {
              setBetrokkenen(await acties.voegBetrokkeneToe(invoer));
              showSuccess('Betrokkene toegevoegd');
            }}
            onVerwijderen={async betrokkene => {
              await acties.verwijderBetrokkene(betrokkene);
              setBetrokkenen(betrokkenen.filter(b => b.id !== betrokkene.id));
              showSuccess('Betrokkene verwijderd');
            }} />
        </div>
      </div>

      <PlanActieModal actie={planActie} planUuid={plan.uuid}
        onClose={() => setPlanActie(null)}
        onSubmit={async (actie, reden) => {
          const { plan: bijgewerkt, melding } = await acties.planActie(actie, reden);
          setPlan(bijgewerkt);
          showSuccess(melding);
        }} />
    </div>
  );
}
