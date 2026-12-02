import { useCallback, useEffect, useRef } from 'react';
import { OpenVerzoek, pdca } from './api';
import { useResource } from './useResource';

/** Polling for the instrument of a new verzoek: first pause, longest pause and how long to keep trying. */
const POLL_EERSTE_MS = 2000;
const POLL_MAX_MS = 16000;
const POLL_TOTAAL_MS = 60000;

/**
 * The plan's verzoeken whose instrument has not appeared yet ("Aangevraagd";
 * read from the Objecten API, so it can fail on its own). [volg] follows a
 * verzoek just filed: it reloads the verzoeken and, through [herlaadPlan],
 * the plan's instruments with growing pauses until the verzoek is no longer
 * open or a minute has passed. [volgFormulier] follows a verzoek that a
 * form in another tab will file: each time the user comes back to this tab
 * it follows it the same way, also while it has not appeared yet, until it
 * has been seen. Polling and listening stop on unmount.
 */
export function useOpenVerzoeken(planUuid: string, herlaadPlan: () => Promise<unknown>) {
  const verzoeken = useResource(() => pdca.instrumenten.verzoeken(planUuid), [planUuid]);
  const timer = useRef<number | null>(null);
  /** Bumped by [stop]: a tick of an older run that is still waiting for its reload schedules nothing more. */
  const run = useRef(0);
  const herlaadRef = useRef(herlaadPlan);
  herlaadRef.current = herlaadPlan;
  const reloadVerzoeken = verzoeken.reload;

  const stop = useCallback(() => {
    run.current++;
    if (timer.current !== null) window.clearTimeout(timer.current);
    timer.current = null;
  }, []);

  /** The visibilitychange listener of [volgFormulier], while it waits for the user to come back. */
  const terugListener = useRef<(() => void) | null>(null);
  const stopLuisteren = useCallback(() => {
    if (terugListener.current) document.removeEventListener('visibilitychange', terugListener.current);
    terugListener.current = null;
  }, []);

  useEffect(() => () => { stop(); stopLuisteren(); }, [planUuid, stop, stopLuisteren]);

  /** Follows a verzoek; [totGezien]: also while it has not appeared yet (a form still has to file it). */
  const volgTot = useCallback((isDitVerzoek: (verzoek: OpenVerzoek) => boolean, totGezien: boolean) => {
    stop();
    const id = run.current;
    const begin = Date.now();
    let pauze = POLL_EERSTE_MS;
    let gezien = !totGezien;
    const tick = async () => {
      timer.current = null;
      const [open] = await Promise.all([reloadVerzoeken(), herlaadRef.current()]);
      if (id !== run.current) return;
      if (totGezien && open?.some(isDitVerzoek)) {
        gezien = true;
        stopLuisteren();
      }
      // A failed read decides nothing: keep trying until the time is up.
      const nogOpen = open === undefined || open.some(isDitVerzoek) || !gezien;
      pauze = Math.min(pauze * 2, POLL_MAX_MS);
      if (nogOpen && Date.now() - begin + pauze <= POLL_TOTAAL_MS) timer.current = window.setTimeout(tick, pauze);
    };
    timer.current = window.setTimeout(tick, pauze);
  }, [stop, stopLuisteren, reloadVerzoeken]);

  const volg = useCallback((isDitVerzoek: (verzoek: OpenVerzoek) => boolean) => volgTot(isDitVerzoek, false), [volgTot]);

  const volgFormulier = useCallback((isDitVerzoek: (verzoek: OpenVerzoek) => boolean) => {
    stopLuisteren();
    const terug = () => { if (document.visibilityState === 'visible') volgTot(isDitVerzoek, true); };
    terugListener.current = terug;
    document.addEventListener('visibilitychange', terug);
  }, [volgTot, stopLuisteren]);

  return { verzoeken, volg, volgFormulier };
}
