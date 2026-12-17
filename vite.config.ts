/// <reference types="vitest/config" />
import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath, URL } from 'node:url';

export default defineConfig(({ command, mode }) => {
  // Client credentials for the page, only for the dev server (`pnpm dev:*`). They are
  // not VITE_* variables, so Vite never exposes them on its own, and a build defines
  // them as null: the secret cannot reach a deployed bundle. Deployed, the APK holds it.
  const dev = loadEnv(mode, process.cwd(), 'SHOWROOM_DEV_');
  const devClient =
    command === 'serve' && dev.SHOWROOM_DEV_CLIENT_CODE && dev.SHOWROOM_DEV_CLIENT_SECRET
      ? { clientCode: dev.SHOWROOM_DEV_CLIENT_CODE, clientSecret: dev.SHOWROOM_DEV_CLIENT_SECRET }
      : null;

  // SHOWROOM_DEV_PROXY=1: the Payments API has no CORS, so in a desktop browser the dev
  // server forwards auth and payments itself and the page calls them on its own origin.
  // Builds keep the absolute URLs (inside the APK the requests go native, without CORS).
  const proxied = { define: {} as Record<string, string>, proxy: {} as Record<string, object> };
  if (command === 'serve' && dev.SHOWROOM_DEV_PROXY === '1') {
    const env = loadEnv(mode, process.cwd(), 'VITE_');
    for (const key of ['VITE_AUTH_URL', 'VITE_PAYMENTS_URL']) {
      if (!env[key]) continue;
      const { origin, pathname } = new URL(env[key]);
      proxied.proxy[pathname] = { target: origin, changeOrigin: true, secure: true };
      proxied.define[`import.meta.env.${key}`] = JSON.stringify(pathname);
    }
  }

  return {
    plugins: [react()],
    define: {
      __DEV_CLIENT_CREDENTIALS__: JSON.stringify(devClient),
      // `--mode offline` (the offline APK) leaves the Payments API client out of the bundle.
      __PAYMENTS_S2S__: JSON.stringify(mode !== 'offline'),
      ...proxied.define,
    },
    resolve: {
      alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
    },
    server: { port: 5180, proxy: proxied.proxy },
    build: {
      // The totem's Android 13 WebView may never update past its factory Chromium.
      target: 'chrome100',
    },
    test: {
      environment: 'node',
      include: ['src/**/*.test.ts', 'api/**/*.test.ts'],
    },
  };
});
