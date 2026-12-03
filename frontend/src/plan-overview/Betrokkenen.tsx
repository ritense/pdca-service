import React, { useState } from 'react';
import {
  Button, Checkbox, ContainedList, ContainedListItem, InlineNotification, Layer, Modal, Tag, Tile,
} from '@carbon/react';
import { TrashCan } from '@carbon/react/icons';
import type { Betrokkene, Medewerker } from '../shared/api';
import { MedewerkerKiezer } from '../shared/MedewerkerKiezer';
import { useSubmit } from '../shared/useSubmit';
import type { NieuweBetrokkene } from './overzichtActies';

/** Tag tints the initials tile cycles through, so a plan's betrokkenen stay apart. */
const TINTS = ['blue', 'purple', 'green', 'teal', 'cyan', 'magenta'] as const;

/** First letter of the first two words: "Sanne Jansen" -> "SJ"; "?" without a name. */
const initialen = (naam: string) => naam.trim().split(/\s+/).slice(0, 2).map(w => w[0] ?? '').join('').toUpperCase() || '?';

/** How a betrokkene is named in texts: the register's name, or the reference when the register no longer knows it. */
export const betrokkeneNaam = (b: Betrokkene) => (b.bekend ? b.naam : `Onbekende medewerker (${b.medewerkerUuid})`);

/**
 * The plan's betrokkenen: medewerkers of Open Organisatie added to the
 * plan, shown with what that register knows about them; one of them is the
 * plan's casemanager.
 */
export function Betrokkenen({ betrokkenen, onToevoegen, onVerwijderen }: {
  betrokkenen: Betrokkene[];
  /** Throw on failure, so the modal keeps the error and stays open. */
  onToevoegen: (invoer: NieuweBetrokkene) => Promise<void>;
  onVerwijderen: (betrokkene: Betrokkene) => Promise<void>;
}) {
  const [toevoegen, setToevoegen] = useState(false);
  const [teVerwijderen, setTeVerwijderen] = useState<Betrokkene | null>(null);
  const casemanager = betrokkenen.find(b => b.isPrimary) ?? null;

  return (
    <Tile className="pdca-card">
      <Layer>
        <ContainedList className="pdca-kaartlijst pdca-betrokkenenlijst" label="Betrokkenen" kind="on-page" isInset
          action={<Button size="sm" kind="ghost" onClick={() => setToevoegen(true)}>Toevoegen</Button>}>
          {betrokkenen.length === 0 ? (
            <ContainedListItem className="pdca-betrokkene">
              <span className="pdca-empty">Geen betrokkenen</span>
            </ContainedListItem>
          ) : betrokkenen.map((betrokkene, i) => {
            const functie = [betrokkene.functie, betrokkene.organisatie].filter(Boolean).join(' · ');
            const contact = [betrokkene.email, betrokkene.telefoon].filter(Boolean).join(' / ');
            return (
              <ContainedListItem key={betrokkene.id} className={`pdca-betrokkene pdca-betrokkene--${TINTS[i % TINTS.length]}`}
                renderIcon={() => <span aria-hidden="true">{initialen(betrokkene.naam)}</span>}
                action={(
                  <Button size="sm" kind="danger--ghost" hasIconOnly renderIcon={TrashCan}
                    iconDescription={`${betrokkeneNaam(betrokkene)} verwijderen`} tooltipPosition="left"
                    onClick={() => setTeVerwijderen(betrokkene)} />
                )}>
                <span className="pdca-betrokkene-naam">
                  {betrokkene.bekend ? betrokkene.naam : 'Onbekende medewerker'}
                  {betrokkene.id === casemanager?.id && <Tag size="sm" type="green">Casemanager</Tag>}
                </span>
                {betrokkene.bekend
                  ? <>
                    {functie && <span className="pdca-betrokkene-rol">{functie}</span>}
                    {contact && <span className="pdca-betrokkene-contact">{contact}</span>}
                  </>
                  : <span className="pdca-betrokkene-contact">Niet (meer) bekend in Open Organisatie: {betrokkene.medewerkerUuid}</span>}
              </ContainedListItem>
            );
          })}
        </ContainedList>
      </Layer>
      <ToevoegenModal open={toevoegen} casemanager={casemanager} onClose={() => setToevoegen(false)} onSave={onToevoegen} />
      <VerwijderenModal betrokkene={teVerwijderen} onClose={() => setTeVerwijderen(null)} onSubmit={onVerwijderen} />
    </Tile>
  );
}

/** Adds a medewerker as betrokkene; a plan without casemanager gets its first one as casemanager by default. */
function ToevoegenModal({ open, casemanager, onClose, onSave }: {
  open: boolean; casemanager: Betrokkene | null;
  onClose: () => void; onSave: (invoer: NieuweBetrokkene) => Promise<void>;
}) {
  const [medewerker, setMedewerker] = useState<Medewerker | null>(null);
  const [isPrimary, setIsPrimary] = useState(false);
  const [wasOpen, setWasOpen] = useState(false);
  const { saving, fout, submit, reset } = useSubmit();
  if (open !== wasOpen) {
    setWasOpen(open);
    if (open) {
      setMedewerker(null);
      setIsPrimary(!casemanager);
      reset();
    }
  }
  const opslaan = async () => {
    if (!medewerker) return;
    if (await submit(() => onSave({ medewerker, isPrimary }))) onClose();
  };
  return (
    <Modal open={open} modalHeading="Betrokkene toevoegen" size="sm" className="pdca-modal--kiezer"
      primaryButtonText={saving ? 'Toevoegen…' : 'Toevoegen'} secondaryButtonText="Annuleren"
      primaryButtonDisabled={saving || !medewerker}
      onRequestClose={onClose} onRequestSubmit={opslaan} onSecondarySubmit={onClose}>
      <div className="pdca-modal-form">
        {fout && <InlineNotification kind="error" title="Toevoegen mislukt" subtitle={fout} lowContrast hideCloseButton />}
        <p className="pdca-field-hint">Een betrokkene is een medewerker uit Open Organisatie; functie en contactgegevens komen daaruit.</p>
        <MedewerkerKiezer id="party-medewerker" label="Medewerker *" value={medewerker} onChange={setMedewerker} />
        {medewerker && (
          <p className="pdca-field-hint">
            {[medewerker.functie, medewerker.organisatie].filter(Boolean).join(' · ') || 'Geen functie bekend'}
            {medewerker.email && ` · ${medewerker.email}`}
          </p>
        )}
        <Checkbox id="party-primary" labelText="Casemanager" checked={isPrimary}
          helperText={casemanager && isPrimary ? `Vervangt ${betrokkeneNaam(casemanager)} als casemanager` : undefined}
          onChange={(_: unknown, { checked }: { checked: boolean }) => setIsPrimary(checked)} />
      </div>
    </Modal>
  );
}

function VerwijderenModal({ betrokkene, onClose, onSubmit }: {
  betrokkene: Betrokkene | null; onClose: () => void; onSubmit: (betrokkene: Betrokkene) => Promise<void>;
}) {
  const [vorige, setVorige] = useState<Betrokkene | null>(null);
  const { saving, fout, submit, reset } = useSubmit();
  if (betrokkene !== vorige) {
    setVorige(betrokkene);
    if (betrokkene) reset();
  }
  const verwijder = async () => {
    if (betrokkene && await submit(() => onSubmit(betrokkene))) onClose();
  };
  return (
    <Modal open={!!betrokkene} danger modalHeading="Betrokkene verwijderen" size="sm"
      primaryButtonText={saving ? 'Verwijderen…' : 'Verwijderen'} secondaryButtonText="Annuleren"
      primaryButtonDisabled={saving} onRequestClose={onClose} onRequestSubmit={verwijder}>
      <div className="pdca-modal-form">
        {fout && <InlineNotification kind="error" title="Verwijderen mislukt" subtitle={fout} lowContrast hideCloseButton />}
        <p>
          <strong>{betrokkene && betrokkeneNaam(betrokkene)}</strong>{betrokkene?.functie && ` (${betrokkene.functie})`} wordt
          verwijderd als betrokkene bij dit plan.
          {betrokkene?.isPrimary && ' Het plan heeft daarna geen casemanager meer.'}
        </p>
      </div>
    </Modal>
  );
}
