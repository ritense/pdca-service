import React, { useState } from 'react';
import {
  Button, ContainedList, ContainedListItem, IconButton, InlineNotification, Layer, Select, SelectItem, Stack,
  TextArea, Tile,
} from '@carbon/react';
import { CenterCircle, Document, Edit, Group, Milestone, UserFollow, type CarbonIconType } from '@carbon/react/icons';
import type { Betrokkene, Klantcontact, PlanDetails, Positietype } from '../shared/api';
import { formatDate } from '../shared/dates';
import { VERGRENDELD_HINT } from '../shared/planSlot';
import { useSubmit } from '../shared/useSubmit';
import type { PlanVeld } from './overzichtActies';
import type { OverzichtModel } from './useOverzicht';

const betrokkeneNaam = (b: Betrokkene) => (b.bekend ? [b.naam, b.functie].filter(Boolean).join(' · ') : 'Onbekende medewerker');

interface VeldDefinitie {
  key: PlanVeld | 'hoofddoel' | 'subdoelgroep';
  label: string;
  emptyText: string;
  /** Carbon icon marking the field in the list. */
  icon: CarbonIconType;
  /** Carbon tag colour the icon tile takes. */
  tint: 'blue' | 'green' | 'purple' | 'teal' | 'cyan';
  value?: string;
  display?: string;
  /** Register-driven choices; without them the field is free text. */
  options?: { value: string; text: string }[];
  placeholder?: string;
  /** Shown instead of the edit button when the field cannot be edited yet. */
  hint?: string;
  /** Set when the plan is created from the intake and never edited here; shown without edit button. */
  readOnly?: boolean;
}

/**
 * The plan fields. The casemanager (one of the plan's betrokkenen), the
 * explanation for the inwoner (the hoofddoel's omschrijving) and the
 * positie are edited here — the latter two, once the plan is locked, only
 * during an evaluation; hoofddoel and subdoelgroep are set when the plan is
 * created from the intake and shown read-only.
 */
export function PlanGegevens({ details, model, positietypen, casemanager, vergrendeld, onSave }: {
  details: PlanDetails;
  model: OverzichtModel;
  /** The positietypen of the plan's configuratie; undefined while they are not loaded. */
  positietypen: Positietype[] | undefined;
  casemanager: Betrokkene | null;
  /** The plan's locked parts cannot change now (see isVergrendeld). */
  vergrendeld: boolean;
  /** Saves one field; throws on failure so the field stays in edit mode with the error. */
  onSave: (veld: PlanVeld, waarde: string) => Promise<void>;
}) {
  const [bewerkt, setBewerkt] = useState<PlanVeld | null>(null);
  const [waarde, setWaarde] = useState('');
  const { saving, fout, submit, reset } = useSubmit();
  const betrokkenen = model.data.betrokkenen;
  const { positie, hoofddoel } = model.data.structuur;
  const positietypeUuid = positie?.positietype?.uuid ?? positietypen?.find(t => t.naam === positie?.naam)?.uuid;

  const velden: VeldDefinitie[] = [
    {
      key: 'hoofddoel', label: 'Hoofddoel', emptyText: 'Nog geen hoofddoel gekozen', icon: CenterCircle, tint: 'blue',
      value: hoofddoel?.naam, readOnly: true,
    },
    {
      key: 'notitie', label: 'Toelichting bij hoofddoel', emptyText: 'Geen toelichting', icon: Document, tint: 'green',
      value: hoofddoel?.omschrijving, readOnly: !hoofddoel, hint: hoofddoel && vergrendeld ? VERGRENDELD_HINT : undefined,
    },
    {
      key: 'casemanager', label: 'Casemanager', emptyText: 'Nog geen casemanager', icon: UserFollow,
      tint: 'purple',
      value: casemanager?.id || '', display: casemanager ? betrokkeneNaam(casemanager) : '',
      options: betrokkenen.map(b => ({ value: b.id, text: betrokkeneNaam(b) })),
      placeholder: '-- Kies een betrokkene --',
      hint: betrokkenen.length === 0 ? 'Voeg eerst een betrokkene toe onder Betrokkenen.' : undefined,
    },
    {
      key: 'subdoelgroep', label: 'Subdoelgroep', emptyText: 'Nog niet bepaald', icon: Group, tint: 'teal',
      value: details.subdoelgroep, readOnly: true,
    },
    {
      key: 'positie', label: 'Positie', emptyText: 'Nog niet gezet', icon: Milestone, tint: 'cyan',
      value: positietypeUuid ?? '', display: positie?.naam ?? '',
      options: positietypen?.map(t => ({ value: t.uuid, text: t.naam })),
      placeholder: '-- Kies een positie --',
      readOnly: !positie,
      hint: !positie ? undefined : vergrendeld ? VERGRENDELD_HINT
        : !positietypen ? 'De positietypen zijn niet geladen.' : undefined,
    },
  ];

  const bewerk = (veld: VeldDefinitie) => {
    if (veld.readOnly) return;
    reset();
    setBewerkt(veld.key as PlanVeld);
    setWaarde(veld.value || '');
  };

  const opslaan = async () => {
    if (!bewerkt) return;
    if (await submit(() => onSave(bewerkt, waarde))) setBewerkt(null);
  };

  return (
    <Tile className="pdca-card">
      <Layer>
        <ContainedList className="pdca-kaartlijst pdca-veldenlijst" label="Plangegevens" kind="on-page" isInset>
          {velden.map(veld => {
            const Icoon = veld.icon;
            const bewerkbaar = !veld.readOnly && !veld.hint;
            const inBewerking = bewerkt === veld.key;
            return (
              <ContainedListItem key={veld.key} className={`pdca-veld pdca-veld--${veld.tint}`}
                renderIcon={() => <Icoon size={20} />}
                action={bewerkbaar && !inBewerking ? (
                  <IconButton kind="ghost" size="sm" align="left" label={`${veld.label} bewerken`}
                    onClick={() => bewerk(veld)}>
                    <Edit size={16} />
                  </IconButton>
                ) : undefined}>
                {inBewerking ? (
                  <Stack gap={4}>
                    <span className="pdca-veld-label">{veld.label}</span>
                    {veld.options ? (
                      <Select id={`edit-${veld.key}`} labelText="" hideLabel value={waarde}
                        onChange={(e: React.ChangeEvent<HTMLSelectElement>) => setWaarde(e.target.value)}>
                        <SelectItem value="" text={veld.placeholder ?? '-- Kies uit het register --'} />
                        {veld.options.map(o => <SelectItem key={o.value} value={o.value} text={o.text} />)}
                      </Select>
                    ) : (
                      <TextArea id={`edit-${veld.key}`} labelText="" hideLabel value={waarde} rows={3}
                        onChange={(e: React.ChangeEvent<HTMLTextAreaElement>) => setWaarde(e.target.value)} />
                    )}
                    {fout && <InlineNotification kind="error" title="Opslaan mislukt" subtitle={fout} lowContrast hideCloseButton />}
                    <div className="pdca-edit-actions">
                      <Button size="sm" kind="secondary" disabled={saving} onClick={() => setBewerkt(null)}>Annuleren</Button>
                      <Button size="sm" kind="primary" onClick={opslaan} disabled={saving || (!!veld.options && !waarde)}>
                        {saving ? 'Opslaan…' : 'Opslaan'}
                      </Button>
                    </div>
                  </Stack>
                ) : <>
                  <span className={`pdca-veld-waarde${(veld.display ?? veld.value) ? '' : ' empty'}`}>
                    {(veld.display ?? veld.value) || veld.emptyText}
                  </span>
                  <span className="pdca-veld-label">{veld.label}</span>
                  {veld.hint && <span className="pdca-field-hint">{veld.hint}</span>}
                </>}
              </ContainedListItem>
            );
          })}
        </ContainedList>
      </Layer>
    </Tile>
  );
}

/** The last three contactmomenten that took place. */
export function RecenteEvaluaties({ contactmomenten }: { contactmomenten: Klantcontact[] }) {
  const recent = contactmomenten
    .filter(c => c.indicatieContactGelukt === true)
    .sort((a, b) => (b.plaatsgevondenOp || '').localeCompare(a.plaatsgevondenOp || ''))
    .slice(0, 3);
  return (
    <Tile className="pdca-card">
      <Layer>
        <div className="pdca-card-header"><h4>Recente evaluaties</h4></div>
        <div className="pdca-card-body">
          {recent.length === 0 ? <p className="pdca-empty">Nog geen evaluaties</p> : recent.map(cm => (
            <div key={cm.uuid} className="pdca-eval-item">
              <div className="pdca-eval-info">
                <div className="pdca-eval-date">{cm.plaatsgevondenOp ? formatDate(cm.plaatsgevondenOp) : 'Geen datum'}</div>
                <div className={`pdca-eval-summary${cm.inhoud ? '' : ' empty'}`}>{cm.inhoud || 'Geen notitie'}</div>
              </div>
            </div>
          ))}
        </div>
      </Layer>
    </Tile>
  );
}
