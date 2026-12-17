package com.frekuent.showroom;

import android.net.Uri;
import android.os.Handler;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * The page's way into the Payments API without holding its secrets (brief QIM-488 §4).
 *
 * <p>The client credentials live in Vercel, behind the web's {@code /api/token} function;
 * this APK only holds the totem key that function asks for, and the page only ever
 * receives the access token. The function also says which Payments API the token is for,
 * and requests to any other URL are refused. Requests go through here, where the API's
 * missing CORS does not apply.
 *
 * <p>JavaScript calls {@code ShowroomNative.call(id, method, argsJson)}; the answer comes
 * back later through {@code window.__showroomNative.settle(id, ok, payloadJson)}.
 * Only the page this APK opened may call it.
 */
final class ShowroomNative {

    private static final String TAG = "ShowroomNative";
    private static final int TIMEOUT_MS = 15_000;

    private final WebView webView;
    private final Handler main;
    private final Supplier<String> allowedPage;
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    // Token cache, touched on the io thread only.
    private String accessToken;
    private String paymentsUrl;
    private long issuedAt;
    private long expiresAt;

    ShowroomNative(WebView webView, Handler main, Supplier<String> allowedPage) {
        this.webView = webView;
        this.main = main;
        this.allowedPage = allowedPage;
    }

    /** Only the Payments API the token function named; any other destination is refused. */
    private void checkAllowed(String url) throws IOException {
        String base = paymentsUrl;
        if (base == null || url == null || !(url.equals(base)
                || url.startsWith(base + "/") || url.startsWith(base + "?"))) {
            throw new IOException("url_not_allowed");
        }
    }

    @JavascriptInterface
    public void call(String id, String method, String argsJson) {
        // Which page is asking can only be read on the UI thread.
        main.post(() -> {
            if (!sameOrigin(webView.getUrl(), allowedPage.get())) {
                Log.w(TAG, "Refused " + method + " from " + webView.getUrl());
                settle(id, false, JSONObject.quote("forbidden_origin"));
                return;
            }
            io.execute(() -> {
                try {
                    JSONObject args = new JSONObject(argsJson == null ? "{}" : argsJson);
                    String result;
                    switch (method) {
                        case "getAccessToken":
                            String token = token(args.optBoolean("forceRefresh"));
                            // The web and the function read the same Vercel variables; a
                            // mismatch means a stale page or a half-done change there.
                            checkAllowed(args.optString("paymentsUrl", null));
                            result = new JSONObject().put("access_token", token).toString();
                            break;
                        case "request":
                            result = request(args);
                            break;
                        default:
                            throw new IllegalArgumentException("unknown_method");
                    }
                    settle(id, true, result);
                } catch (Exception e) {
                    Log.w(TAG, method + " failed", e);
                    settle(id, false, JSONObject.quote(String.valueOf(e.getMessage())));
                }
            });
        });
    }

    void shutdown() {
        io.shutdownNow();
    }

    private void settle(String id, boolean ok, String payloadJson) {
        String js = "window.__showroomNative&&window.__showroomNative.settle("
                + JSONObject.quote(id) + "," + ok + "," + JSONObject.quote(payloadJson) + ")";
        main.post(() -> webView.evaluateJavascript(js, null));
    }

    // ---- Token -------------------------------------------------------------------------

    /** Cached token from the token function, renewed with less than 20 % of its life left. */
    private String token(boolean forceRefresh) throws IOException, JSONException {
        if (BuildConfig.TOKEN_KEY.isEmpty()) throw new IOException("token_key_not_configured");
        long now = System.currentTimeMillis();
        if (!forceRefresh && accessToken != null
                && now < expiresAt - (long) ((expiresAt - issuedAt) * 0.2)) {
            return accessToken;
        }
        Reply reply = send("POST", BuildConfig.TOKEN_URL, new JSONObject()
                .put("authorization", "Bearer " + BuildConfig.TOKEN_KEY), null);
        if (reply.status != 200) throw new IOException("token " + reply.status + " " + reply.body);
        JSONObject json = new JSONObject(reply.body);
        accessToken = json.getString("access_token");
        paymentsUrl = json.getString("payments_url").replaceAll("/$", "");
        issuedAt = now;
        expiresAt = now + json.getLong("expires_in") * 1000L;
        return accessToken;
    }

    // ---- Requests ----------------------------------------------------------------------

    /** A Payments API request from the page; any other destination is refused. */
    private String request(JSONObject args) throws IOException, JSONException {
        String url = args.getString("url");
        checkAllowed(url);
        Reply reply = send(args.getString("method"), url, args.optJSONObject("headers"),
                args.has("body") && !args.isNull("body") ? args.getString("body") : null);
        return new JSONObject().put("status", reply.status).put("body", reply.body).toString();
    }

    private static final class Reply {
        final int status;
        final String body;

        Reply(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private Reply send(String method, String url, JSONObject headers, String body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            if (headers != null) {
                for (Iterator<String> keys = headers.keys(); keys.hasNext(); ) {
                    String key = keys.next();
                    conn.setRequestProperty(key, headers.optString(key));
                }
            }
            // The test environment runs behind ngrok, which wants this or shows a warning page.
            if (url.contains("ngrok")) conn.setRequestProperty("ngrok-skip-browser-warning", "1");
            if (body != null) {
                conn.setDoOutput(true);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = conn.getResponseCode();
            InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            return new Reply(status, read(in));
        } finally {
            conn.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream stream = in) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = stream.read(chunk)) != -1) buffer.write(chunk, 0, n);
            return buffer.toString(StandardCharsets.UTF_8.name());
        }
    }

    static boolean sameOrigin(String a, String b) {
        if (a == null || b == null) return false;
        Uri x = Uri.parse(a);
        Uri y = Uri.parse(b);
        return x.getScheme() != null && x.getScheme().equals(y.getScheme())
                && x.getHost() != null && x.getHost().equals(y.getHost())
                && x.getPort() == y.getPort();
    }
}
