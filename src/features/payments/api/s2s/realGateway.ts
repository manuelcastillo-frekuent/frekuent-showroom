import { devClientCredentials, readS2sConfig } from '@/shared/config/env';
import { clientCredentialsTokenProvider, nativeTokenProvider, type TokenProvider } from './auth';
import { fetchTransport, nativeTransport } from './http';
import { isNativeAvailable } from './nativeBridge';
import { localChargeStore } from './openCharge';
import { createPaymentsApi } from './paymentsApi';
import { ChargeUnavailableError, S2sGateway } from './s2sGateway';
import { pollingStatusSource } from './statusSource';

/** The test environment runs behind ngrok, which wants this header or answers with a warning page. */
const tunnelHeaders = (url: string): Record<string, string> =>
  /ngrok/.test(url) ? { 'ngrok-skip-browser-warning': '1' } : {};

/** The Spot cannot take a charge now (403 configuration error, disconnected Spot). */
export const isChargeUnavailable = (error: unknown) => error instanceof ChargeUnavailableError;

/** The Payments API gateway, or null when nothing can hand it a token. */
export function createRealGateway(): S2sGateway | null {
  const config = readS2sConfig();
  const native = isNativeAvailable();
  const useNative = config.httpVia === 'native' || (config.httpVia === 'auto' && native);
  let tokens: TokenProvider | null = null;
  if (native) tokens = nativeTokenProvider(config.paymentsUrl);
  else if (devClientCredentials)
    tokens = clientCredentialsTokenProvider({
      transport: fetchTransport(),
      authUrl: config.authUrl,
      headers: tunnelHeaders(config.authUrl),
      ...devClientCredentials,
    });
  if (!tokens) {
    console.warn('[showroom] s2s mode without credentials (no APK, no dev credentials): simulated');
    return null;
  }
  const api = createPaymentsApi({
    transport: useNative ? nativeTransport() : fetchTransport(),
    tokens,
    baseUrl: config.paymentsUrl,
    headers: tunnelHeaders(config.paymentsUrl),
  });
  const real = new S2sGateway(
    api,
    pollingStatusSource(api, { pollMs: config.pollMs }),
    localChargeStore(),
    {
      deviceSerial: config.deviceSerial,
    },
  );
  // A previous run may have left a charge open on the Spot.
  void real.recover();
  return real;
}
