/**
 * The plan lock as the tabs see it (the backend enforces it, ARCHITECTURE
 * §6.7): once a plan has left the status concept in Open Plan, its
 * subdoelen, their omschrijving and beoogde dates, its positie, the
 * toelichting bij het hoofddoel and its instrument requests change only in
 * the user's own evaluation of the plan. The tabs disable those actions and say why, so
 * nobody runs into the backend's refusal.
 */

import React from 'react';
import { InlineNotification } from '@carbon/react';
import type { EvaluationSession } from './evaluationSession';
import type { Plan } from './types';

/** Whether the plan is still in concept: its subdoelen and instruments are being drawn up. */
export function inConcept(plan: Pick<Plan, 'status'>): boolean {
  return plan.status === 'concept';
}

/** Whether the locked parts of the plan cannot change now: past concept and not in the user's evaluation of it. */
export function isVergrendeld(plan: Pick<Plan, 'uuid' | 'status'>, sessie: EvaluationSession | null): boolean {
  return !inConcept(plan) && sessie?.planUuid !== plan.uuid;
}

/** Why a locked action is disabled, as a short hint next to it. */
export const VERGRENDELD_HINT = 'Wijzig je tijdens een evaluatie';

/** Shown on a plan tab while the plan's locked parts cannot change. */
export function PlanSlotMelding({ wat }: { wat: string }) {
  return (
    <InlineNotification className="pdca-notification" kind="info" lowContrast hideCloseButton title="Plan vastgesteld"
      subtitle={`${wat} wijzig je tijdens een evaluatie, zodat de inwoner op de hoogte is en de reden wordt vastgelegd. Start een evaluatie op het tabblad Evaluaties.`} />
  );
}
