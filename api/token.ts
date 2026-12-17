import { createHash, timingSafeEqual } from 'node:crypto';

/**
 * Hands the Online APK a Payments API access token, so the client credentials live in
 * Vercel (server-only variables, never VITE_*) and change with a redeploy, not a reinstall.
 *
 * The URL is public, so only a caller with the totem key gets a token: the APK sends it
 * as `Authorization: Bearer <SHOWROOM_TOTEM_KEY>`. The page itself never calls this.
 *
 * Server-only variables: SHOWROOM_CLIENT_CODE, SHOWROOM_CLIENT_SECRET, SHOWROOM_TOTEM_KEY.
 * The environment is the web's own: VITE_AUTH_URL and VITE_PAYMENTS_URL.
 */
export type TokenEnv = Partial<
  Record<
    | 'SHOWROOM_CLIENT_CODE'
    | 'SHOWROOM_CLIENT_SECRET'
    | 'SHOWROOM_TOTEM_KEY'
    | 'VITE_AUTH_URL'
    | 'VITE_PAYMENTS_URL',
    string
  >
>;

type Fetch = (url: string, init: RequestInit) => Promise<Response>;

const json = (status: number, body: object) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { 'content-type': 'application/json', 'cache-control': 'no-store' },
  });

/** Compares digests, so neither the key's content nor its length leaks through timing. */
const sameKey = (given: string, expected: string) =>
  timingSafeEqual(
    createHash('sha256').update(given).digest(),
    createHash('sha256').update(expected).digest(),
  );

export async function handleTokenRequest(
  request: Request,
  env: TokenEnv,
  fetchFn: Fetch = (url, init) => fetch(url, init),
): Promise<Response> {
  if (request.method !== 'POST') return json(405, { error: 'method_not_allowed' });

  const { SHOWROOM_CLIENT_CODE, SHOWROOM_CLIENT_SECRET, SHOWROOM_TOTEM_KEY } = env;
  const authUrl = env.VITE_AUTH_URL?.replace(/\/$/, '');
  const paymentsUrl = env.VITE_PAYMENTS_URL?.replace(/\/$/, '');
  if (!SHOWROOM_TOTEM_KEY) return json(503, { error: 'not_configured' });

  const given = /^Bearer (.+)$/.exec(request.headers.get('authorization') ?? '')?.[1] ?? '';
  if (!given || !sameKey(given, SHOWROOM_TOTEM_KEY)) return json(401, { error: 'unauthorized' });

  if (!SHOWROOM_CLIENT_CODE || !SHOWROOM_CLIENT_SECRET || !authUrl || !paymentsUrl)
    return json(503, { error: 'not_configured' });

  let reply: Response;
  try {
    reply = await fetchFn(`${authUrl}/clients/token`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        client_code: SHOWROOM_CLIENT_CODE,
        client_secret: SHOWROOM_CLIENT_SECRET,
      }),
    });
  } catch {
    return json(502, { error: 'auth_unreachable' });
  }
  if (reply.status !== 200) return json(502, { error: 'auth_failed', status: reply.status });

  const token = (await reply.json().catch(() => null)) as {
    access_token?: unknown;
    expires_in?: unknown;
  } | null;
  if (typeof token?.access_token !== 'string' || typeof token.expires_in !== 'number')
    return json(502, { error: 'auth_bad_response' });

  return json(200, {
    access_token: token.access_token,
    expires_in: token.expires_in,
    payments_url: paymentsUrl,
  });
}

export const POST = (request: Request) => handleTokenRequest(request, process.env);
