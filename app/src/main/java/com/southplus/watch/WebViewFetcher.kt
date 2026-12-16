package com.southplus.watch

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONTokener
import kotlin.coroutines.resume

/**
 * Thay thế cho "Edge chạy ẩn" của bản Windows: dùng WebView ẩn để vượt
 * thử thách JavaScript của Cloudflare. WebView dùng DNS/mạng của hệ thống.
 */
object WebViewFetcher {
    private val gate = Semaphore(1)

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetch(ctx: Context, url: String, timeoutMs: Long = 45_000L): String = gate.withPermit {
        withContext(Dispatchers.Main) {
            var last = ""
            val wv = WebView(ctx.applicationContext)
            try {
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                wv.settings.userAgentString = Defaults.UA
                wv.settings.cacheMode = WebSettings.LOAD_NO_CACHE
                wv.webViewClient = WebViewClient()
                wv.onResume()
                wv.resumeTimers()
                wv.loadUrl(url)
                try {
                    withTimeout(timeoutMs) {
                        delay(2500)
                        while (true) {
                            val html = evalHtml(wv)
                            if (html.isNotEmpty()) last = html
                            if (html.length >= 150 && !Checker.isChallengeOrBlockPage(html, Checker.extractTitle(html))) {
                                delay(500)
                                val h2 = evalHtml(wv)
                                last = if (h2.length >= 150) h2 else html
                                break
                            }
                            delay(1500)
                        }
                    }
                } catch (e: TimeoutCancellationException) {
                    if (last.isEmpty()) throw Exception("WebView hết thời gian chờ")
                }
                last
            } finally {
                try {
                    wv.stopLoading()
                    wv.destroy()
                } catch (e: Exception) {
                }
            }
        }
    }

    private suspend fun evalHtml(wv: WebView): String = suspendCancellableCoroutine { c ->
        try {
            wv.evaluateJavascript("(function(){return document.documentElement ? document.documentElement.outerHTML : '';})()") { v ->
                val s = try {
                    (JSONTokener(v ?: "null").nextValue() as? String) ?: ""
                } catch (e: Exception) {
                    ""
                }
                if (c.isActive) c.resume(s)
            }
        } catch (e: Exception) {
            if (c.isActive) c.resume("")
        }
    }
}
