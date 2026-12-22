package com.dano.mirrormsg

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * libgm's optional second login step. Run on the main thread, using the same
 * WebView cookie store and native user agent as the interactive sign-in.
 * A fresh view also works when the user restarts pairing from saved cookies.
 */
internal object GooglePairingCheck {
    private const val ORIGIN = "https://messages.google.com"
    private const val CONFIG = "$ORIGIN/web/config"

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun run(context: Context, script: String): String {
        val result = CompletableDeferred<String>()
        val view = WebView(context)
        var reply: WebMessagePort? = null
        try {
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
            }
            view.webViewClient = object : WebViewClient() {
                override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                    if (url != CONFIG || reply != null) result.complete("")
                }

                override fun onReceivedError(v: WebView, req: WebResourceRequest, error: WebResourceError) {
                    if (req.isForMainFrame) result.complete("")
                }

                override fun onPageFinished(v: WebView, url: String?) {
                    if (result.isCompleted || reply != null) return
                    if (url != CONFIG || v.url != CONFIG) {
                        result.complete("")
                        return
                    }
                    // Give only this top-level document a single reply port. No
                    // JavaScript interface, page polling or result in the URL.
                    val ports = v.createWebMessageChannel()
                    reply = ports[0]
                    ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                        override fun onMessage(port: WebMessagePort, message: WebMessage) {
                            if (!result.isCompleted) {
                                result.complete(if (v.url == CONFIG) message.data.orEmpty() else "")
                            }
                        }
                    })
                    v.evaluateJavascript("""
                        (() => {
                            if (location.href !== "$CONFIG") return false
                            window.addEventListener("message", async event => {
                                const port = event.ports[0]
                                if (!port || location.href !== "$CONFIG") return
                                try {
                                    const answer = await ($script)
                                    port.postMessage(answer.botguard_token || "")
                                } catch (_) { port.postMessage("") }
                            }, {once: true})
                            return true
                        })()
                    """.trimIndent()) { installed ->
                        if (!result.isCompleted) {
                            if (installed == "true" && v.url == CONFIG) {
                                v.postWebMessage(WebMessage("", arrayOf(ports[1])), Uri.parse(ORIGIN))
                            } else result.complete("")
                        }
                    }
                }
            }
            view.loadUrl(CONFIG)
            // Includes loading the page and libgm's own 25-second check.
            return withTimeoutOrNull(40_000L) { result.await() }.orEmpty()
        } finally {
            result.cancel()
            reply?.close()
            view.stopLoading()
            view.destroy()
        }
    }
}
