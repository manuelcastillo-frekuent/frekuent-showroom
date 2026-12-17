import { describe, expect, it, vi } from 'vitest';
import { handleTokenRequest, type TokenEnv } from './token';

const env: TokenEnv = {
  SHOWROOM_CLIENT_CODE: 'code',
  SHOWROOM_CLIENT_SECRET: 'secret',
  SHOWROOM_TOTEM_KEY: 'totem-key',
  VITE_AUTH_URL: 'https://frekuent.io/auth/',
  VITE_PAYMENTS_URL: 'https://frekuent.io/payments/v1/external',
};

const request = (key?: string, method = 'POST') =>
  new Request('https://showroom.test/api/token', {
    method,
    headers: key ? { authorization: `Bearer ${key}` } : {},
  });

const authReplies = (status: number, body: unknown) =>
  vi.fn(async () => new Response(JSON.stringify(body), { status }));

describe('handleTokenRequest', () => {
  it('asks the auth-service for a token and returns it with the payments URL', async () => {
    const fetchFn = authReplies(200, { access_token: 'abc', expires_in: 3600, refresh_token: 'r' });

    const reply = await handleTokenRequest(request('totem-key'), env, fetchFn);

    expect(reply.status).toBe(200);
    expect(reply.headers.get('cache-control')).toBe('no-store');
    expect(await reply.json()).toEqual({
      access_token: 'abc',
      expires_in: 3600,
      payments_url: 'https://frekuent.io/payments/v1/external',
    });
    expect(fetchFn).toHaveBeenCalledWith('https://frekuent.io/auth/clients/token', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: '{"client_code":"code","client_secret":"secret"}',
    });
  });

  it.each([undefined, 'wrong-key'])('refuses a caller without the totem key (%s)', async (key) => {
    const fetchFn = authReplies(200, {});

    const reply = await handleTokenRequest(request(key), env, fetchFn);

    expect(reply.status).toBe(401);
    expect(fetchFn).not.toHaveBeenCalled();
  });

  it('refuses anything but POST', async () => {
    expect((await handleTokenRequest(request('totem-key', 'GET'), env)).status).toBe(405);
  });

  it('refuses everyone while no totem key is set', async () => {
    const reply = await handleTokenRequest(request('x'), { ...env, SHOWROOM_TOTEM_KEY: '' });

    expect(reply.status).toBe(503);
  });

  it('says so when the client credentials are missing', async () => {
    const reply = await handleTokenRequest(request('totem-key'), {
      ...env,
      SHOWROOM_CLIENT_SECRET: undefined,
    });

    expect(reply.status).toBe(503);
    expect(await reply.json()).toEqual({ error: 'not_configured' });
  });

  it('passes on an auth-service refusal as 502 with its status, never the secret', async () => {
    const reply = await handleTokenRequest(
      request('totem-key'),
      env,
      authReplies(401, { error: 'bad' }),
    );

    expect(reply.status).toBe(502);
    expect(await reply.json()).toEqual({ error: 'auth_failed', status: 401 });
  });

  it('reports an unreachable auth-service', async () => {
    const fetchFn = vi.fn(async () => {
      throw new Error('ECONNREFUSED');
    });

    const reply = await handleTokenRequest(request('totem-key'), env, fetchFn);

    expect(await reply.json()).toEqual({ error: 'auth_unreachable' });
  });

  it('rejects a token reply without access_token or expires_in', async () => {
    const reply = await handleTokenRequest(
      request('totem-key'),
      env,
      authReplies(200, { access_token: 'abc' }),
    );

    expect(await reply.json()).toEqual({ error: 'auth_bad_response' });
  });
});
