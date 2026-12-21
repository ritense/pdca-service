import React from 'react';
import { MenuButton, MenuItem, MenuItemDivider, Tag } from '@carbon/react';
import type { Betrokkene, Plan, PlanDetails } from '../shared/api';
import { formatDate, isVerlopen } from '../shared/dates';
import { planGesloten, planStatus } from '../shared/labels';
import { NietGeladen } from '../shared/Meldingen';
import type { Resource } from '../shared/useResource';
import type { PlanActie, StatusStap } from './overzichtActies';
import type { SubjectData } from './useOverzicht';

/** The menu's status step for each running plan status. */
const STATUS_STAPPEN: Record<string, { stap: StatusStap; label: string }> = {
  concept: { stap: 'vaststellen', label: 'Plan vaststellen' },
  vastgesteld: { stap: 'pauzeren', label: 'Plan pauzeren' },
  pauze: { stap: 'hervatten', label: 'Plan hervatten' },
};

/**
 * The plan's title, status with the plan actions, and its key facts. A
 * plan goes from concept to vastgesteld and from there to pauze and back;
 * no step leads back to concept, which would lift the lock outside an
 * evaluation.
 */
export function PlanKop({ plan, details, positie, casemanager, onStatusStap, onPlanActie }: {
  plan: Plan;
  details: PlanDetails;
  /** The naam of the plan's positie. */
  positie: string | undefined;
  casemanager: Betrokkene | null;
  onStatusStap: (stap: StatusStap) => void;
  onPlanActie: (actie: PlanActie) => void;
}) {
  const status = planStatus(plan.status);
  const gesloten = planGesloten(plan);
  const stap = STATUS_STAPPEN[plan.status];
  // The beoogde einddatum cannot be set in the past, but it can pass while the plan runs.
  const einddatumVerlopen = !gesloten && isVerlopen(plan.beoogdeEinddatum);
  return (
    <div className="pdca-page-header">
      <h1>{plan.naam}</h1>
      <div className="pdca-meta">
        <div className="pdca-status-control">
          <Tag type={status.tag}>{status.label}</Tag>
          <MenuButton label="Planacties" size="sm" kind="ghost" menuAlignment="bottom-start">
            {!gesloten ? <>
              {stap && <MenuItem label={stap.label} onClick={() => onStatusStap(stap.stap)} />}
              {stap && <MenuItemDivider />}
              <MenuItem label="Plan afronden" onClick={() => onPlanActie('afronden')} />
              <MenuItem label="Plan afbreken" kind="danger" onClick={() => onPlanActie('afbreken')} />
            </> : (
              <MenuItem label="Plan heractiveren" onClick={() => onPlanActie('heractiveren')} />
            )}
          </MenuButton>
        </div>
        {casemanager && <Tag size="sm" type="green">Casemanager: {casemanager.bekend ? casemanager.naam : 'onbekende medewerker'}</Tag>}
        {details.subdoelgroep && <Tag size="sm" type="teal">Subdoelgroep: {details.subdoelgroep}</Tag>}
        {positie && <Tag size="sm" type="purple">Positie: {positie}</Tag>}
        {plan.startdatum && <span>Start: {formatDate(plan.startdatum)}</span>}
        {plan.beoogdeEinddatum && (
          <span className={einddatumVerlopen ? 'pdca-muted-count--verlopen' : undefined}>
            Beoogd: {formatDate(plan.beoogdeEinddatum)}{einddatumVerlopen && ' · verlopen'}
          </span>
        )}
        {plan.einddatum && <span>Einde: {formatDate(plan.einddatum)}</span>}
      </div>
      {gesloten && plan.toelichtingReden && (
        <p className="pdca-plan-reden">
          {plan.status === 'afgebroken' ? 'Reden afbreken' : 'Toelichting afronden'}: {plan.toelichtingReden}
        </p>
      )}
    </div>
  );
}

function formatAddress(adres: { straat: string; huisnummer?: string; postcode: string; woonplaats: string }): string {
  const street = adres.straat + (adres.huisnummer ? ' ' + adres.huisnummer : '');
  return `${street}, ${adres.postcode} ${adres.woonplaats}`;
}

function Detail({ label, waarde }: { label: string; waarde: string }) {
  return (
    <div className="pdca-subject-detail">
      <div className="detail-label">{label}</div>
      <div className="detail-value">{waarde}</div>
    </div>
  );
}

/** The plan subject with its display record; without the record its id, plus a notice when the lookup failed. */
export function SubjectKaart({ details, subject }: { details: PlanDetails; subject: Resource<SubjectData> }) {
  const data = subject.data;
  if (details.subjectType === 'PERSON') {
    const brp = data?.kind === 'persoon' ? data.brp : null;
    return (
      <div className="pdca-subject-card">
        <h4>{brp?.naam || 'Persoon'}</h4>
        <Detail label="BSN" waarde={details.subjectSleutel} />
        {brp?.geboortedatum && <Detail label="Geboortedatum" waarde={formatDate(brp.geboortedatum)} />}
        {brp?.adres && <Detail label="Adres" waarde={formatAddress(brp.adres)} />}
        {subject.error != null && <NietGeladen wat="De persoonsgegevens" error={subject.error} onRetry={subject.reload} />}
      </div>
    );
  }
  const object = data?.kind === 'object' ? data.object : null;
  return (
    <div className="pdca-subject-card">
      <h4>{object?.naam || 'Object'}</h4>
      <Detail label="Object-ID" waarde={details.subjectSleutel} />
      {object?.type && <Detail label="Type" waarde={object.type} />}
      {object?.eigenaar && <Detail label="Eigenaar" waarde={object.eigenaar} />}
      {object?.adres && <Detail label="Adres" waarde={formatAddress(object.adres)} />}
      {subject.error != null && <NietGeladen wat="De objectgegevens" error={subject.error} onRetry={subject.reload} />}
    </div>
  );
}
