import React, { useEffect, useRef, useState } from 'react';
import { Button, Layer, OverflowMenu, OverflowMenuItem, Tag } from '@carbon/react';
import { Checkmark, ChevronDown, Close, Launch } from '@carbon/react/icons';
import { navigateHost } from '../shared/bridge';
import { Actie, IngeplandInstrument, OpenVerzoek, PlanInstrument, ProductType, productTypeByUrn, startSoort, Subdoel } from '../shared/api';
import { formatDate } from '../shared/dates';
import {
  actieAfgesloten, actieStatus, heeftOpenTaak, ingeplandStatus, instrumentLopend, instrumentStatus, priorityLabel,
} from '../shared/labels';
import { VERGRENDELD_HINT } from '../shared/planSlot';
import { instrumentNaam } from './doelenActies';
import type { DoelenHandlers } from './SubdoelCard';
import type { DoelenModel } from './useDoelenModel';
import { InstrumentVoortgangNotities } from './VoortgangNotities';

/** After this many minutes an open verzoek says that its dossier has not shown up yet. */
const VERZOEK_TRAAG_MINUTEN = 10;

/** Navigates the GZAC host to a dossier (route /cases/<caseDefKey>/document/<documentId>). */
const openDossier = (caseDefinitionKey: string, documentId: string) =>
  navigateHost(`/cases/${caseDefinitionKey}/document/${documentId}`);

/**
 * One instrument under a subdoel (a product in Open Product): its status,
 * its acties and its "Voortgang & notities". A gereed instrument can be
 * started here; its instrument dossier alone completes or cancels it.
 */
export function InstrumentRij({ inst, doel, model, producttypen, handlers }: {
  inst: PlanInstrument; doel: Subdoel; model: DoelenModel; producttypen: ProductType[] | undefined; handlers: DoelenHandlers;
}) {
  const [voortgangOpen, setVoortgangOpen] = useState(false);
  const pt = producttypen?.find(p => p.uuid === inst.producttypeUuid || (!!inst.producttypeCode && p.code === inst.producttypeCode));
  const idet = inst.details ?? undefined;
  const status = instrumentStatus(inst);
  const lopend = instrumentLopend(inst);
  const gereed = inst.status === 'gereed';
  const naam = instrumentNaam(inst);
  const acties = model.actiesVanInstrument(inst.uuid);
  const dossier = inst.dossier?.caseDefinitionKey ? { ...inst.dossier, caseDefinitionKey: inst.dossier.caseDefinitionKey } : null;
  return (
    <div className="pdca-instrument">
      <div className="pdca-action-row">
        <div className="pdca-row-main">
          <span className="pdca-text-wrap">{naam}</span>
          {pt && <span className="pdca-meta-text">— {pt.organisaties[0]?.organisatie.naam || pt.code}{pt.themas[0] ? ` · ${pt.themas[0].naam}` : ''}</span>}
          {inst.startDatum && <span className="pdca-meta-text">· start {formatDate(inst.startDatum)}</span>}
          {inst.uren != null && <Tag size="sm" type="cool-gray">{inst.uren} uur</Tag>}
          {idet?.effectiviteitScore != null && <Tag size="sm" type="teal">effectiviteit {idet.effectiviteitScore}/5</Tag>}
        </div>
        <div className="pdca-row-actions">
          <Tag size="sm" type={status.tag}>{status.label}</Tag>
          {dossier && (
            <Button size="sm" kind="ghost" renderIcon={Launch} title="Open het instrumentdossier van dit instrument"
              onClick={() => openDossier(dossier.caseDefinitionKey, dossier.documentId)}>
              Dossier
            </Button>
          )}
          {gereed && (
            <Button size="sm" kind="ghost" disabled={handlers.busy} onClick={() => handlers.startInstrument(inst)}>Starten</Button>
          )}
          <OverflowMenu size="sm" flipped aria-label={`Meer acties voor ${naam}`} iconDescription="Meer acties">
            {lopend && (
              <OverflowMenuItem itemText="Actie toevoegen"
                onClick={() => handlers.nieuweActie({ doelUuid: doel.uuid, instrumentUuid: inst.uuid })} />
            )}
            <OverflowMenuItem itemText="Voortgang & notities" onClick={() => setVoortgangOpen(open => !open)} />
          </OverflowMenu>
        </div>
      </div>
      {idet?.afbreekReden && <p className="pdca-afbreekreden">Afbreekreden: {idet.afbreekReden}</p>}
      {/* Taken/opdrachten of this instrument (W&P: instrument -> 0..n taken). */}
      {acties.length > 0 && (
        <div className="pdca-instrument-acties">
          {acties.map(actie => <ActieRow key={actie.id} actie={actie} busy={handlers.busy} onStatus={handlers.actieStatus} />)}
        </div>
      )}
      {voortgangOpen && (
        <InstrumentPanel>
          <InstrumentVoortgangNotities inst={inst}
            onSave={handlers.bewaarInstrumentBijwerken(inst)} onSluiten={() => setVoortgangOpen(false)} />
        </InstrumentPanel>
      )}
    </div>
  );
}

/** A requested product whose instrument has not appeared yet. */
export function VerzoekRij({ verzoek, producttypen }: { verzoek: OpenVerzoek; producttypen: ProductType[] | undefined }) {
  const naam = verzoek.productTitel
    ?? (producttypen ? productTypeByUrn(producttypen, verzoek.productUrn)?.naam : undefined)
    ?? 'Instrument';
  return (
    <div className="pdca-action-row">
      <div className="pdca-row-main">
        <span className="pdca-text-wrap">{naam}</span>
        {verzoek.minutenOpen != null && verzoek.minutenOpen >= VERZOEK_TRAAG_MINUTEN && (
          <span className="pdca-meta-text">
            — nog geen dossier na {verzoek.minutenOpen} minuten; controleer de aanvraag in GZAC
          </span>
        )}
      </div>
      <div className="pdca-row-actions">
        <Tag size="sm" type="blue" title={verzoek.aangevraagdOp ? `Aangevraagd op ${formatDate(verzoek.aangevraagdOp)}` : undefined}>
          Aangevraagd
        </Tag>
      </div>
    </div>
  );
}

/** The name a gepland instrument shows: its producttype's, else its code. */
export function ingeplandNaam(rij: IngeplandInstrument, producttypen: ProductType[] | undefined): string {
  return (producttypen ? productTypeByUrn(producttypen, rij.productUrn)?.naam : undefined)
    ?? rij.productUrn.split(':').pop() ?? 'Instrument';
}

/**
 * A product gepland under a subdoel and not requested yet: it is requested
 * from its startdatum once the plan is past concept. Its date, early request
 * and removal are locked like the instrument requests; a refusal of the
 * registers shows with its reason and a retry.
 */
export function GeplandRij({ rij, producttypen, planInConcept, handlers }: {
  rij: IngeplandInstrument; producttypen: ProductType[] | undefined; planInConcept: boolean; handlers: DoelenHandlers;
}) {
  const naam = ingeplandNaam(rij, producttypen);
  const status = ingeplandStatus(planInConcept);
  const slot = handlers.vergrendeld;
  return (
    <div className="pdca-instrument">
      <div className="pdca-action-row">
        <div className="pdca-row-main">
          <span className="pdca-text-wrap">{naam}</span>
          <span className="pdca-meta-text">
            — start {formatDate(rij.startdatum)}{planInConcept ? ', zodra het plan is vastgesteld' : ''}
          </span>
        </div>
        <div className="pdca-row-actions">
          <Tag size="sm" type={status.tag} title="Nog niet aangevraagd">{status.label}</Tag>
          {rij.fout && (
            <Button size="sm" kind="ghost" disabled={handlers.busy || slot} title={slot ? VERGRENDELD_HINT : undefined}
              onClick={() => handlers.probeerIngeplandOpnieuw(rij, naam)}>Opnieuw proberen</Button>
          )}
          <OverflowMenu size="sm" flipped aria-label={`Meer acties voor ${naam}`} iconDescription="Meer acties">
            <OverflowMenuItem itemText="Startdatum wijzigen" disabled={slot} onClick={() => handlers.wijzigIngepland(rij, naam)} />
            {!planInConcept && (
              <OverflowMenuItem itemText="Nu aanvragen" disabled={slot || handlers.busy} onClick={() => handlers.vraagIngeplandAan(rij, naam)} />
            )}
            <OverflowMenuItem itemText="Verwijderen" isDelete hasDivider disabled={slot || handlers.busy}
              onClick={() => handlers.verwijderIngepland(rij, naam)} />
          </OverflowMenu>
        </div>
      </div>
      {rij.fout && <p className="pdca-afbreekreden">Niet aangevraagd: {rij.fout}</p>}
    </div>
  );
}

/**
 * One actie, under a doel or under an instrument. An actie with a GZAC task
 * is ended by completing that task in the dossier's task list, so it shows
 * no status buttons; an older actie without task keeps the plan page's
 * status steps.
 */
export function ActieRow({ actie, busy, onStatus }: { actie: Actie; busy: boolean; onStatus: (id: string, action: string) => void }) {
  const status = actieStatus(actie.status);
  const taak = !!actie.taakProcessInstanceId;
  return (
    <div className="pdca-action-row">
      <div className="pdca-row-main">
        <span className="pdca-text-wrap">{actie.title}</span>
        {actie.assigneeName && <span className="pdca-meta-text">— {actie.assigneeName}</span>}
        {actie.dueDate && <span className="pdca-meta-text">({formatDate(actie.dueDate)})</span>}
        {actie.result && actieAfgesloten(actie) && (
          <span className="pdca-text-ellipsis pdca-meta-text pdca-meta-text--italic">— {actie.result}</span>
        )}
      </div>
      <div className="pdca-row-actions">
        {actie.priority && <Tag size="sm" type={actie.priority === 'HIGH' ? 'red' : 'gray'}>{priorityLabel(actie.priority)}</Tag>}
        <Tag size="sm" type={status.tag}>{status.label}</Tag>
        {heeftOpenTaak(actie) && (
          <Tag size="sm" type="cool-gray" title="Rond de taak af in de takenlijst van dit dossier">Taak in GZAC</Tag>
        )}
        {!taak && actie.status === 'PLANNED' && <Button size="sm" kind="ghost" disabled={busy} onClick={() => onStatus(actie.id, 'IN_PROGRESS')}>Starten</Button>}
        {!taak && actie.status === 'IN_PROGRESS' && <Button size="sm" kind="ghost" disabled={busy} onClick={() => onStatus(actie.id, 'PENDING_REVIEW')}>Ter beoordeling</Button>}
        {!taak && actie.status === 'PENDING_REVIEW' && <>
          <Button size="sm" kind="primary" renderIcon={Checkmark} disabled={busy} onClick={() => onStatus(actie.id, 'approve')}>Goedkeuren</Button>
          <Button size="sm" kind="danger" renderIcon={Close} disabled={busy} onClick={() => onStatus(actie.id, 'reject')}>Afkeuren</Button>
        </>}
      </div>
    </div>
  );
}

/** "Instrument aanvragen": a dropdown of the producttypen that can be requested under a doel; the startdatum is asked next. */
export function ProductMenu({ producttypen, disabled, planInConcept, onKies }: {
  producttypen: ProductType[];
  /** Why nothing can be requested now, shown on the button; null when it can. */
  disabled: string | null;
  /** A product requested through a form cannot be planned, so it waits until the plan is vastgesteld. */
  planInConcept: boolean;
  onKies: (producttype: ProductType) => void;
}) {
  const [open, setOpen] = useState(false);
  return (
    <div className="pdca-menu-anker">
      <Button size="sm" kind="tertiary" renderIcon={ChevronDown} disabled={!!disabled}
        title={disabled ?? undefined} onClick={() => setOpen(o => !o)}>
        Instrument aanvragen
      </Button>
      {open && !disabled && (
        <div className="pdca-menu">
          {producttypen.map(p => {
            const formulier = startSoort(p) === 'formulier';
            const wacht = formulier && planInConcept;
            const sub = [p.organisaties[0]?.organisatie.naam, p.samenvatting, formulier ? 'via formulier' : null].filter(Boolean).join(' · ');
            return (
              <button key={p.uuid} type="button" className="pdca-menu-item" disabled={wacht}
                title={wacht ? 'Via een formulier aan te vragen zodra het plan is vastgesteld'
                  : formulier ? 'Opent een vooringevuld formulier in een nieuw tabblad' : undefined}
                onClick={() => { setOpen(false); onKies(p); }}>
                <span className="pdca-menu-item-naam">{p.naam}</span>
                {sub && <span className="pdca-menu-item-sub">{sub}</span>}
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}

/** The nested "Voortgang & notities" panel under an instrument row; scrolls into view when it opens. */
function InstrumentPanel({ children }: { children: React.ReactNode }) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => { ref.current?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }); }, []);
  return <Layer className="pdca-instrument-panel"><div ref={ref}>{children}</div></Layer>;
}
