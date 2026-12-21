import React from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { openklant } from '../shared/api';
import {
  currentEvaluationSession, EvaluationChange, EvaluationSession, listEvaluationChanges, planTitle, updateEvaluationDraft,
} from '../shared/evaluationSession';
import type { Klantcontact } from '../shared/types';
import { EvaluationPanel } from './EvaluationPanel';

vi.mock('../shared/bridge', () => ({ withdrawPanel: vi.fn() }));
// One object for every render: the panel reloads when the init context changes.
const INIT_CONTEXT = {};
vi.mock('../shared/PdcaRoot', () => ({ useInitContext: () => INIT_CONTEXT }));
vi.mock('../shared/useDocumenten', () => ({
  useDocumenten: () => ({ documenten: { data: [], error: null, loading: false, reload: vi.fn() }, maakVerslag: vi.fn(), actief: false }),
}));
vi.mock('../shared/api', () => ({
  openklant: { klantcontacten: { listByPlan: vi.fn() } },
  pdca: { contactmomenten: { create: vi.fn() } },
}));
vi.mock('../shared/evaluationSession', () => ({
  EVALUATION_PANEL_BUNDLE_KEY: 'evaluation',
  EVALUATION_POLL_MS: 3000,
  currentEvaluationSession: vi.fn(),
  completeEvaluationSession: vi.fn(),
  cancelEvaluationSession: vi.fn(),
  updateEvaluationDraft: vi.fn(),
  listEvaluationChanges: vi.fn(),
  updateChangeToelichting: vi.fn(),
  planTitle: vi.fn(),
}));

const sessie = (extra: Partial<EvaluationSession> = {}): EvaluationSession => ({
  id: 'sessie-1', dossierId: 'dossier-1', caseDefinitionKey: 'inwonerplan', planUuid: 'plan-1', userLogin: 'jan',
  status: 'RUNNING', startedAt: '2026-11-27T10:00:00', endedAt: null,
  deelnemers: 'Erika de Goede, Mila de Boer', verslag: null, geenVerslag: false, geenVerslagToelichting: null,
  contactmomentUuid: null, geplandContactmomentUuid: null, vastgesteldGewijzigd: false, ...extra,
});

const draft = vi.mocked(updateEvaluationDraft);
/** The autosave runs 700 ms after the last edit. */
const opgeslagen = (verwacht: Parameters<typeof updateEvaluationDraft>[0]) =>
  waitFor(() => expect(draft).toHaveBeenCalledWith(verwacht), { timeout: 2500 });

async function gerenderd(s: EvaluationSession = sessie(), klantcontacten: Klantcontact[] = [], wijzigingen: EvaluationChange[] = []) {
  vi.mocked(currentEvaluationSession).mockResolvedValue(s);
  vi.mocked(listEvaluationChanges).mockResolvedValue(wijzigingen);
  vi.mocked(planTitle).mockResolvedValue('Plan Erika');
  vi.mocked(openklant.klantcontacten.listByPlan).mockResolvedValue(klantcontacten);
  draft.mockResolvedValue(s);
  render(<EvaluationPanel />);
  await screen.findByLabelText('Deelnemers');
}

const afronden = () => screen.getByRole('button', { name: 'Evaluatie afronden' }) as HTMLButtonElement;

describe('EvaluationPanel', () => {
  it('opens with the deelnemers the evaluation started with and a gespreksverslag without a limit', async () => {
    await gerenderd();

    expect((screen.getByLabelText('Deelnemers') as HTMLInputElement).value).toBe('Erika de Goede, Mila de Boer');
    expect(screen.getByLabelText('Gespreksverslag')).toBeTruthy();
    expect(screen.queryByText(/\/1000/)).toBeNull();
    expect(afronden().disabled).toBe(true);
    expect(screen.getByText('Vul het gespreksverslag in om af te ronden, of geef aan dat er geen gespreksverslag is.')).toBeTruthy();
  });

  it('can be completed once the gespreksverslag is filled in, and says what is recorded', async () => {
    await gerenderd();

    fireEvent.change(screen.getByLabelText('Gespreksverslag'), { target: { value: 'Goed gesprek gehad.' } });
    expect(afronden().disabled).toBe(false);
    fireEvent.click(afronden());

    expect(screen.getByText(/^Het gespreksverslag, de deelnemers en 0 wijzigingen worden vastgelegd als contactmoment\./)).toBeTruthy();
    await opgeslagen({ verslag: 'Goed gesprek gehad.' });
  });

  it('can be completed without gespreksverslag only with the toelichting why, sent as an explicit choice', async () => {
    await gerenderd();
    fireEvent.change(screen.getByLabelText('Gespreksverslag'), { target: { value: 'Half getypt' } });

    fireEvent.click(screen.getByLabelText('Er is geen gespreksverslag'));

    expect(screen.queryByLabelText('Gespreksverslag')).toBeNull();
    expect(screen.getByText('Het ingevulde gespreksverslag wordt bij afronden niet vastgelegd.')).toBeTruthy();
    expect(afronden().disabled).toBe(true);
    expect(screen.getByText('Geef aan waarom er geen gespreksverslag is om af te ronden.')).toBeTruthy();

    fireEvent.change(screen.getByLabelText('Waarom is er geen gespreksverslag?'), { target: { value: 'Inwoner wilde geen verslag' } });
    expect(afronden().disabled).toBe(false);
    fireEvent.click(afronden());
    expect(screen.getByText(/^De toelichting waarom er geen gespreksverslag is, de deelnemers en 0 wijzigingen/)).toBeTruthy();
    await opgeslagen({ verslag: 'Half getypt', geenVerslag: true, geenVerslagToelichting: 'Inwoner wilde geen verslag' });

    // Back to a gespreksverslag: the choice travels as false, not as a field left out.
    fireEvent.click(screen.getByRole('button', { name: 'Terug' }));
    fireEvent.click(screen.getByLabelText('Er is geen gespreksverslag'));
    expect((screen.getByLabelText('Gespreksverslag') as HTMLTextAreaElement).value).toBe('Half getypt');
    await opgeslagen({ geenVerslag: false });
  });

  it('shows the agenda of the planned evaluation it carries out', async () => {
    await gerenderd(sessie({ geplandContactmomentUuid: 'cm-1' }), [{
      uuid: 'cm-1', kanaal: 'gesprek', onderwerp: 'Evaluatie: Plan Erika', inhoud: 'Bespreken: sollicitaties en budget',
      indicatieContactGelukt: null, plaatsgevondenOp: '2026-11-27T12:00:00+01:00',
    }]);

    expect(await screen.findByText('Bespreken: sollicitaties en budget')).toBeTruthy();
    expect(screen.getByText(/^Geplande evaluatie van /)).toBeTruthy();
  });

  it('lists a change of the positie and of the toelichting bij het hoofddoel under their own onderdeel', async () => {
    const wijziging = (extra: Partial<EvaluationChange>): EvaluationChange => ({
      id: 'w', subjectType: 'PLAN', subjectUuid: 'plan-1', subjectTitel: null, soort: 'PLAN_STATUS',
      vanWaarde: null, naarWaarde: null, toelichting: null, createdAt: '2026-11-27T10:05:00', ...extra,
    });
    await gerenderd(sessie(), [], [
      wijziging({ id: 'w1', subjectType: 'POSITIE', subjectUuid: 'positie-1', subjectTitel: 'Positie', soort: 'POSITIE',
        vanWaarde: 'Trede 1', naarWaarde: 'Trede 2' }),
      wijziging({ id: 'w2', subjectType: 'HOOFDDOEL', subjectUuid: 'doel-1', subjectTitel: 'Werk vinden', soort: 'HOOFDDOEL_TOELICHTING',
        naarWaarde: 'Erika wil binnen een jaar werk' }),
    ]);

    expect(await screen.findByText('Positie: Trede 1 → Trede 2')).toBeTruthy();
    expect(screen.getByText('Werk vinden')).toBeTruthy();
    expect(screen.getByText('Toelichting bij hoofddoel: Erika wil binnen een jaar werk')).toBeTruthy();
  });
});
