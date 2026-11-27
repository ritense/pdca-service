import { cleanup } from '@testing-library/react';
import { afterEach } from 'vitest';

// Unmounts what a test rendered (automatic only with vitest globals, which are off).
afterEach(() => cleanup());

// Carbon's TextArea watches its own size; jsdom has no ResizeObserver.
class ResizeObserverStub {
  observe() {}
  unobserve() {}
  disconnect() {}
}
globalThis.ResizeObserver ??= ResizeObserverStub as unknown as typeof ResizeObserver;
