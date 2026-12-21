import React from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { type CompletedEvaluation, type Klantcontact, pdca, type Subdoel } from '../shared/api';
import { currentEvaluationSession, EvaluationSession, listEvaluationChanges } from '../shared/evaluationSession';
import { ContactmomentKaart, LopendeEvaluatieKaart } from './EvaluatieKaarten';

vi.mock('../shared/api', () => ({ pdca: { acties: { create: vi.fn() } } }));
vi.mock('../shared/evaluationSession', () => ({ currentEvaluationSession: vi.fn(), listEvaluationChanges: vi.fn() }));
vi.mock('../shared/Evaluatieverslag', () => ({ Evaluatieverslag: () => <div data-testid="evaluatieverslag" /> }));

const INGEKORT = 'Erika heeft de afgelopen weken […] Het volledige gespreksverslag staat bij de evaluatie van het plan.';
const VOLLEDIG = 'Erika heeft de afgelopen weken drie sollicitatiegesprekken gevoerd.\n\nDe schulden zijn in beeld.';

const sessie = (extra: Partial<EvaluationSession> = {}): EvaluationSession => ({
  id: 'sessie-1', dossierId: 'dossier-1', caseDefinitionKey: 'inwonerplan', planUuid: 'plan-1', userLogin: 'jan',
  status: 'COMPLETED', startedAt: '2026-11-20T10:00:00', endedAt: '2026-11-20T10:40:00',
  deelnemers: 'Erika de Goede, Mila de Boer', verslag: VOLLEDIG, geenVerslag: false, geenVerslagToelichting: null,
  contactmomentUuid: 'cm-1', geplandContactmomentUuid: null, vastgesteldGewijzigd: false, ...extra,
});

const afgerond = (inhoud: string): Klantcontact => ({
  uuid: 'cm-1', kanaal: 'gesprek', onderwerp: 'Evaluatie: Plan Erika', inhoud,
  indicatieContactGelukt: true, plaatsgevondenOp: '2026-11-20T10:00:00+01:00',
});

/** Renders a contactmoment that took place and opens it. */
function geopend(cm: Klantcontact, evaluatie: CompletedEvaluation | undefined) {
  render(<ContactmomentKaart cm={cm} details={undefined} datum={cm.plaatsgevondenOp} evaluatie={evaluatie}
    verslag={null} verslagMaken={false} onMaakVerslag={vi.fn()} subdoelen={[]} startenUit={false}
    onStart={vi.fn()} onVerzet={vi.fn()} />);
  fireEvent.click(screen.getByText('Afgerond'));
}

describe('ContactmomentKaart', () => {
  it('shows the full gespreksverslag of the evaluation, not the klantcontact entry', () => {
    geopend(afgerond(INGEKORT), { sessie: sessie(), wijzigingen: [] });

    expect(screen.getByText('Gespreksverslag')).toBeTruthy();
    // Matched on a phrase: the matcher collapses the line breaks the block keeps.
    expect(screen.getByText(/drie sollicitatiegesprekken gevoerd/).textContent).toBe(VOLLEDIG);
    expect(screen.queryByText(INGEKORT)).toBeNull();
  });

  it('says why an evaluation has no gespreksverslag', () => {
    geopend(afgerond('Geen gespreksverslag: Inwoner wilde geen verslag'), {
      sessie: sessie({ verslag: null, geenVerslag: true, geenVerslagToelichting: 'Inwoner wilde geen verslag' }), wijzigingen: [],
    });

    expect(screen.getByText('Geen gespreksverslag')).toBeTruthy();
    expect(screen.getByText('Inwoner wilde geen verslag')).toBeTruthy();
    expect(screen.queryByText('Gespreksverslag')).toBeNull();
  });

  it('shows the notitie of a contactmoment that is no evaluation', () => {
    geopend(afgerond('Telefonisch bijgepraat.'), undefined);

    expect(screen.getByText('Notitie')).toBeTruthy();
    expect(screen.getByText('Telefonisch bijgepraat.')).toBeTruthy();
  });
});

describe('actiepunten', () => {
  const subdoel = (uuid: string, naam: string, status: Subdoel['status']): Subdoel => ({ uuid, naam, status });

  it('turn into an actie under a subdoel that was not afgebroken, chosen by its name', async () => {
    vi.mocked(pdca.acties.create).mockResolvedValue({} as never);
    render(<ContactmomentKaart cm={afgerond('Gesprek')} datum="2026-11-20T10:00:00+01:00" evaluatie={undefined}
      details={{ contactmomentUuid: 'cm-1', planUuid: 'plan-1', actiepunten: JSON.stringify(['Cv opsturen']) }}
      verslag={null} verslagMaken={false} onMaakVerslag={vi.fn()} startenUit={false} onStart={vi.fn()} onVerzet={vi.fn()}
      subdoelen={[subdoel('s1', 'Cv maken', 'gestart'), subdoel('s2', 'Taalcursus', 'afgebroken'), subdoel('s3', 'Budget', 'behaald')]} />);
    fireEvent.click(screen.getByText('Afgerond'));

    const keuze = screen.getByRole('combobox') as HTMLSelectElement;
    expect([...keuze.options].map(o => o.text)).toEqual(['Maak actie onder doel...', 'Cv maken', 'Budget']);
    fireEvent.change(keuze, { target: { value: 's1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Maak actie' }));

    expect(await screen.findByText('Actie aangemaakt onder "Cv maken"')).toBeTruthy();
    expect(pdca.acties.create).toHaveBeenCalledWith({ doelUuid: 's1', title: 'Cv opsturen', contactmomentUuid: 'cm-1' });
  });
});

describe('LopendeEvaluatieKaart', () => {
  function geopend(s: EvaluationSession) {
    vi.mocked(currentEvaluationSession).mockResolvedValue(s);
    vi.mocked(listEvaluationChanges).mockResolvedValue([]);
    render(<LopendeEvaluatieKaart session={s} uitgevoerd={null} uitgevoerdOp={null} onSession={vi.fn()} />);
    fireEvent.click(screen.getByText('Loopt'));
  }

  it('shows the gespreksverslag so far', () => {
    geopend(sessie({ status: 'RUNNING', endedAt: null, verslag: null }));

    expect(screen.getByText('Gespreksverslag (concept)')).toBeTruthy();
    expect(screen.getByText('Nog geen gespreksverslag')).toBeTruthy();
  });

  it('shows the toelichting of an evaluation that has no gespreksverslag', () => {
    geopend(sessie({ status: 'RUNNING', endedAt: null, verslag: null, geenVerslag: true, geenVerslagToelichting: 'Kort telefonisch contact' }));

    expect(screen.getByText('Geen gespreksverslag')).toBeTruthy();
    expect(screen.getByText('Kort telefonisch contact')).toBeTruthy();
  });
});
