package com.frekuent.showroom;

import android.os.Handler;
import android.webkit.WebView;

import java.util.function.Supplier;

/** Online APK: the page reaches the Payments API through {@link ShowroomNative}. */
final class PaymentsBridge {

    private PaymentsBridge() { }

    /** Registers the bridge on the page; the returned hook stops its worker thread. */
    static Runnable install(WebView webView, Handler main, Supplier<String> allowedPage) {
        ShowroomNative bridge = new ShowroomNative(webView, main, allowedPage);
        webView.addJavascriptInterface(bridge, "ShowroomNative");
        return bridge::shutdown;
    }
}
