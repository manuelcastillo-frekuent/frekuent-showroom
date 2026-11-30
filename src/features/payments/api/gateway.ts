import { config } from '@/shared/config/env';
import type { PaymentGateway } from '../domain/types';
import { MockGateway } from './mock/mockGateway';
import { createRealGateway, isChargeUnavailable } from './s2s/realGateway';

const mock = new MockGateway();
// `__PAYMENTS_S2S__` is false in `build:offline`: the bundler then drops the whole
// Payments API client, so a demo APK handed to third parties carries none of it.
const real = __PAYMENTS_S2S__ && config.paymentMode === 's2s' ? createRealGateway() : null;

/** Simulated from the start in demo mode, or once the real Spot proves unavailable. */
let simulated = real === null;
const modeListeners = new Set<() => void>();

export const paymentMode = {
  get: (): 'demo' | 's2s' => (simulated ? 'demo' : 's2s'),
  subscribe(notify: () => void) {
    modeListeners.add(notify);
    return () => {
      modeListeners.delete(notify);
    };
  },
};

const route = (paymentId: string): PaymentGateway =>
  paymentId.startsWith('mock-') || !real ? mock : real;

/**
 * Real charges while the Spot can take them; the simulated gateway otherwise.
 * A 403 configuration error or a disconnected Spot on /create switches the
 * screen to simulated mode for the rest of the session, with the "demo" mark,
 * so a fair without network keeps the demo running (brief §11).
 */
export const gateway: PaymentGateway = {
  kind: real ? 's2s' : 'mock',
  async start(request, onEvent) {
    if (__PAYMENTS_S2S__ && !simulated && real) {
      try {
        return await real.start(request, onEvent);
      } catch (error) {
        if (!isChargeUnavailable(error)) throw error;
        console.warn('[showroom] payments unavailable, switching to simulated mode', error);
        simulated = true;
        modeListeners.forEach((notify) => notify());
      }
    }
    return mock.start(request, onEvent);
  },
  cancel: (paymentId) => route(paymentId).cancel(paymentId),
  confirmDispense: (paymentId, success) => route(paymentId).confirmDispense(paymentId, success),
};

/** There is no physical Spot in simulated mode, so the screen fakes the tap. */
export const demoGateway = mock;
