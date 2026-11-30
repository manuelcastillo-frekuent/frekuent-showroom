package com.frekuent.showroom;

import android.os.Handler;
import android.webkit.WebView;

import java.util.function.Supplier;

/**
 * Offline APK: demo only, handed to third parties, so it ships no Payments API bridge,
 * credentials or endpoints at all. The page simulates every payment.
 */
final class PaymentsBridge {

    private PaymentsBridge() { }

    static Runnable install(WebView webView, Handler main, Supplier<String> allowedPage) {
        return () -> { };
    }
}
