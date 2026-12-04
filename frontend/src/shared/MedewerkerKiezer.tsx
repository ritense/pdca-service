import React, { useEffect, useRef, useState } from 'react';
import { ComboBox } from '@carbon/react';
import { type Medewerker, pdca } from './api';
import { foutmelding } from './http';

/** One line per medewerker in the picker: name, functie and organisatie. */
export const medewerkerLabel = (m: Medewerker) =>
  [m.naam, m.functie, m.organisatie].filter(Boolean).join(' · ');

/**
 * A picker over the medewerkers of Open Organisatie: typing searches by
 * name or e-mail through the backend (debounced), the chosen medewerker is
 * shown with functie and organisatie. The value is the medewerker itself,
 * so the caller can show what was chosen and send its uuid.
 */
export function MedewerkerKiezer({ id, label, value, onChange, invalid, invalidText, size, placeholder = 'Zoek op naam of e-mail' }: {
  id: string;
  label: string;
  value: Medewerker | null;
  onChange: (medewerker: Medewerker | null) => void;
  invalid?: boolean;
  invalidText?: string;
  size?: 'sm' | 'md' | 'lg';
  placeholder?: string;
}) {
  const [items, setItems] = useState<Medewerker[]>([]);
  const [fout, setFout] = useState('');
  const [zoekTekst, setZoekTekst] = useState('');
  const laatste = useRef(0);

  // Search when the typed text settles; the chosen medewerker stays selectable.
  useEffect(() => {
    const run = ++laatste.current;
    const timer = setTimeout(async () => {
      try {
        const gevonden = await pdca.medewerkers.zoek(zoekTekst);
        if (run !== laatste.current) return;
        setFout('');
        setItems(value && !gevonden.some(m => m.uuid === value.uuid) ? [value, ...gevonden] : gevonden);
      } catch (e) {
        if (run === laatste.current) setFout(foutmelding(e));
      }
    }, zoekTekst ? 250 : 0);
    return () => clearTimeout(timer);
    // The current value is only kept selectable; it does not start a search.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [zoekTekst]);

  return (
    <ComboBox<Medewerker>
      id={id}
      titleText={label}
      placeholder={placeholder}
      size={size}
      items={items}
      selectedItem={value}
      itemToString={m => (m ? medewerkerLabel(m) : '')}
      // The backend already matched the text; every item it answered stays visible.
      shouldFilterItem={() => true}
      onInputChange={tekst => setZoekTekst(tekst)}
      onChange={({ selectedItem }) => onChange(selectedItem ?? null)}
      invalid={invalid || !!fout}
      invalidText={fout || invalidText}
    />
  );
}
