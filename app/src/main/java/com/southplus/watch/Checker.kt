package com.southplus.watch

import android.content.Context
import android.text.Html
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class CheckState { IDLE, OPEN, CLOSED, CHANGED, ERROR }

data class Outcome(
    val state: CheckState,
    val url: String = "",
    val title: String = "",
    val snippet: String = "",
    val html: String = "",
    val reason: String = "",
    val engine: String = "",
    val elapsedMs: Long = 0
)

class ProxyCfg(val proxy: Proxy, val user: String?, val pass: String?)

/** DNS-over-HTTPS (Cloudflare -> Google), tự lùi về DNS hệ thống khi lỗi. */
object DohDns : Dns {
    private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
    private val ipv4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    override fun lookup(hostname: String): List<InetAddress> {
        val cached = cache[hostname]
        if (cached != null && System.currentTimeMillis() - cached.first < 60_000L) return cached.second

        val result = ArrayList<InetAddress>()
        val enc = URLEncoder.encode(hostname, "UTF-8")
        val endpoints = listOf(
            "https://cloudflare-dns.com/dns-query?name=$enc&type=A",
            "https://dns.google/resolve?name=$enc&type=A"
        )
        val client = Checker.shared.newBuilder()
            .dns(Dns.SYSTEM)
            .callTimeout(4500, TimeUnit.MILLISECONDS)
            .build()
        for (ep in endpoints) {
            try {
                val req = Request.Builder().url(ep).header("Accept", "application/dns-json").build()
                client.newCall(req).execute().use { r ->
                    val txt = r.body?.string() ?: ""
                    val answers = JSONObject(txt).optJSONArray("Answer")
                    if (answers != null) {
                        for (i in 0 until answers.length()) {
                            val a = answers.getJSONObject(i)
                            if (a.optInt("type") == 1) {
                                val ip = a.optString("data")
                                if (ipv4.matches(ip)) {
                                    val addr = InetAddress.getByName(ip)
                                    if (!addr.isLoopbackAddress && !addr.isAnyLocalAddress) result.add(addr)
                                }
                            }
                        }
                    }
                }
                if (result.isNotEmpty()) break
            } catch (e: Exception) {
            }
        }
        try {
            for (a in Dns.SYSTEM.lookup(hostname)) if (!result.contains(a)) result.add(a)
        } catch (e: UnknownHostException) {
            if (result.isEmpty()) throw e
        }
        cache[hostname] = Pair(System.currentTimeMillis(), result)
        return result
    }
}

object Checker {
    val shared: OkHttpClient = OkHttpClient()

    // ------------------------------------------------------------------ helpers
    fun shorten(s: String?, max: Int): String {
        val t = s ?: ""
        return if (t.length <= max) t else t.substring(0, max) + "…"
    }

    fun hostOf(url: String?): String = try {
        URI(url ?: "").host ?: (url ?: "?")
    } catch (e: Exception) {
        url ?: "?"
    }

    private val rxCache = ConcurrentHashMap<String, Regex>()
    private fun rx(p: String): Regex = rxCache.getOrPut(p) { Regex(p, RegexOption.IGNORE_CASE) }

    fun safeIsMatch(input: String, pattern: String): Boolean = try {
        rx(pattern).containsMatchIn(input)
    } catch (e: Throwable) {
        false
    }

    fun decodeEntities(s: String): String = try {
        Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().replace('\u00a0', ' ')
    } catch (e: Exception) {
        s
    }

    // ------------------------------------------------------------------ validation
    fun validate(s: WatchSettings) {
        if (s.urls.isEmpty()) throw IllegalArgumentException("Chưa nhập URL nào")
        for (u in s.urls) {
            val uri = try { URI(u) } catch (e: Exception) { null }
            if (uri == null || (uri.scheme != "http" && uri.scheme != "https") || uri.host.isNullOrEmpty())
                throw IllegalArgumentException("URL không hợp lệ: $u")
        }
        checkRegex(s.openRx, "Dấu hiệu MỞ")
        checkRegex(s.closedRx, "Dấu hiệu ĐÓNG")
        checkRegex(s.markers, "Nhận diện web")
        parseProxy(s.proxy)
    }

    private fun checkRegex(p: String, name: String) {
        if (p.isBlank()) throw IllegalArgumentException("$name đang trống")
        try {
            Regex(p)
        } catch (e: Exception) {
            throw IllegalArgumentException("$name sai cú pháp regex")
        }
    }

    fun parseProxy(str: String): ProxyCfg? {
        val t = str.trim()
        if (t.isEmpty()) return null
        val norm = if (t.contains("://")) t else "http://$t"
        val uri = try { URI(norm) } catch (e: Exception) { throw IllegalArgumentException("Định dạng Proxy không hợp lệ: $str") }
        val host = uri.host ?: throw IllegalArgumentException("Định dạng Proxy không hợp lệ: $str")
        val scheme = (uri.scheme ?: "http").lowercase()
        val isSocks = scheme.startsWith("socks")
        val port = if (uri.port > 0) uri.port else if (isSocks) 1080 else 8080
        var user: String? = null
        var pass: String? = null
        val ui = uri.userInfo
        if (ui != null) {
            val parts = ui.split(":", limit = 2)
            user = parts[0]
            pass = if (parts.size > 1) parts[1] else ""
        }
        val type = if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP
        return ProxyCfg(Proxy(type, InetSocketAddress(host, port)), user, pass)
    }

    fun applyProxy(b: OkHttpClient.Builder, pc: ProxyCfg) {
        b.proxy(pc.proxy)
        val u = pc.user
        if (pc.proxy.type() == Proxy.Type.HTTP && u != null) {
            val p = pc.pass ?: ""
            b.proxyAuthenticator { _, response ->
                if (response.request.header("Proxy-Authorization") != null) null
                else response.request.newBuilder().header("Proxy-Authorization", Credentials.basic(u, p)).build()
            }
        }
    }

    // ------------------------------------------------------------------ schedule
    fun isInTurboWindow(cal: java.util.Calendar, turbo: Boolean, golden: String): Boolean {
        if (!turbo) return false
        val min = cal.get(java.util.Calendar.MINUTE)
        if (min in 0..3 || min in 29..32) return true
        val parts = golden.split("-")
        if (parts.size == 2) {
            val a = parseHm(parts[0])
            val b = parseHm(parts[1])
            if (a != null && b != null) {
                val cur = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + min
                return if (a <= b) cur in a..b else (cur >= a || cur <= b)
            }
        }
        return false
    }

    private fun parseHm(t: String): Int? {
        val p = t.trim().split(":")
        if (p.size < 2) return null
        val h = p[0].trim().toIntOrNull() ?: return null
        val m = p[1].trim().toIntOrNull() ?: return null
        if (h !in 0..24 || m !in 0..59) return null
        return h * 60 + m
    }

    // ------------------------------------------------------------------ classification
    private val rxScript = Regex("<(script|style|head)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val rxTag = Regex("<[^>]+>")
    private val rxWs = Regex("\\s+")
    private val rxTitle = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun extractTitle(html: String): String {
        val m = rxTitle.find(html) ?: return "(không có tiêu đề)"
        return decodeEntities(rxWs.replace(m.groupValues[1], " ").trim())
    }

    fun extractVisibleText(html: String, max: Int): String = try {
        val src = if (html.length > 400_000) html.substring(0, 400_000) else html
        var text = rxTag.replace(rxScript.replace(src, " "), " ")
        if (text.length > 30_000) text = text.substring(0, 30_000)
        shorten(rxWs.replace(decodeEntities(text), " ").trim(), max)
    } catch (e: Throwable) {
        ""
    }

    fun isChallengeOrBlockPage(html: String, title: String): Boolean {
        val rawHead = if (html.length > 12000) html.substring(0, 12000) else html
        val strongRaw = listOf(
            "cf-browser-verification",
            "Checking your browser before accessing",
            "Enable JavaScript and cookies to continue",
            "main-frame-error",
            "chrome-error://"
        )
        for (sig in strongRaw) if (rawHead.contains(sig, ignoreCase = true)) return true

        val visible = title + "\n" + extractVisibleText(html, 700)
        val textSignals = listOf(
            "Just a moment...",
            "Attention Required! | Cloudflare",
            "ERR_NAME_NOT_RESOLVED",
            "ERR_CONNECTION_",
            "ERR_PROXY_",
            "ERR_TIMED_OUT",
            "502 Bad Gateway",
            "503 Service Temporarily Unavailable",
            "504 Gateway Time-out",
            "403 Forbidden",
            "truy cập bị chặn",
            "không thể truy cập trang web này"
        )
        for (sig in textSignals) if (visible.contains(sig, ignoreCase = true)) return true
        return false
    }

    fun classifyHtml(html: String, url: String, s: WatchSettings, engine: String): Outcome {
        if (html.isBlank() || html.length < 150) {
            return Outcome(CheckState.ERROR, url = url, reason = "Nội dung phản hồi quá ngắn hoặc trống", engine = engine)
        }
        val title = extractTitle(html)
        val snippet = extractVisibleText(html, 300)
        val hasIdentity = safeIsMatch(html, s.markers)
        val hasOpenForm = safeIsMatch(html, s.openRx)

        // Đúng trang South Plus + có form đăng ký => MỞ (ưu tiên tuyệt đối)
        if (hasIdentity && hasOpenForm) {
            return Outcome(CheckState.OPEN, url, title, snippet, html, "Khớp form đăng ký", engine)
        }
        if (isChallengeOrBlockPage(html, title)) {
            return Outcome(CheckState.ERROR, url, title, snippet, html,
                "Bị chặn / Thử thách Cloudflare / Captive Portal (" + shorten(title, 35) + ")", engine)
        }
        if (!hasIdentity) {
            return Outcome(CheckState.ERROR, url, title, snippet, html,
                "Trang lạ không có dấu hiệu South Plus (có thể là Wi-Fi login / trang chặn ISP)", engine)
        }
        if (safeIsMatch(html, s.closedRx)) {
            return Outcome(CheckState.CLOSED, url, title, snippet, html, "Thấy thông báo đóng đăng ký", engine)
        }
        return Outcome(CheckState.CHANGED, url, title, snippet, html,
            "Đúng trang South Plus nhưng không có cả form mở lẫn thông báo đóng", engine)
    }

    // ------------------------------------------------------------------ decoding
    private fun tryCharset(name: String): Charset? = try { Charset.forName(name) } catch (e: Exception) { null }

    fun decodeHtmlBytes(bytes: ByteArray, contentType: String?): String {
        var cs: Charset? = null
        if (!contentType.isNullOrEmpty()) {
            val m = Regex("charset\\s*=\\s*[\"']?([\\w\\-]+)", RegexOption.IGNORE_CASE).find(contentType)
            if (m != null) cs = tryCharset(m.groupValues[1])
        }
        if (cs == null) {
            val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
            val m2 = Regex("<meta[^>]+charset\\s*=\\s*[\"']?\\s*([\\w\\-]+)", RegexOption.IGNORE_CASE).find(head)
            if (m2 != null) cs = tryCharset(m2.groupValues[1])
        }
        val chosen = cs
        var text: String
        if (chosen == null) {
            text = strictUtf8(bytes) ?: strictUtf8(bytes.copyOf(maxOf(0, bytes.size - 3)))
                ?: String(bytes, tryCharset("GB18030") ?: Charsets.UTF_8)
        } else {
            text = String(bytes, chosen)
        }
        if (text.isNotEmpty() && text[0] == '\uFEFF') text = text.substring(1)
        return text
    }

    private fun strictUtf8(b: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b)).toString()
    } catch (e: CharacterCodingException) {
        null
    }

    private fun readLimited(s: InputStream?, max: Int): ByteArray {
        if (s == null) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16384)
        s.use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                if (out.size() >= max) break
            }
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ network
    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            try { cancel() } catch (e: Throwable) { }
        }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private suspend fun fetchViaHttp(url: String, s: WatchSettings, pc: ProxyCfg?): Pair<String, String> {
        val b = shared.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
        val engine: String
        if (pc != null) {
            applyProxy(b, pc)
            engine = "HTTP+Proxy"
        } else if (s.useDoH) {
            b.dns(DohDns)
            engine = "HTTP+DoH"
        } else {
            engine = "HTTP"
        }
        val req = Request.Builder().url(url)
            .header("User-Agent", Defaults.UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7,vi;q=0.6")
            .header("Cache-Control", "no-cache")
            .header("Pragma", "no-cache")
            .build()
        val resp = b.build().newCall(req).await()
        return resp.use { r ->
            val bytes = withContext(Dispatchers.IO) { readLimited(r.body?.byteStream(), 3 * 1024 * 1024) }
            val html = decodeHtmlBytes(bytes, r.header("Content-Type"))
            val code = r.code
            if (code >= 400) {
                if (html.contains("cf-browser-verification", true) || html.contains("Just a moment...", true))
                    throw Exception("Cloudflare JS challenge (HTTP $code)")
                throw Exception("HTTP $code (${r.message})")
            }
            Pair(html, engine)
        }
    }

    private suspend fun fetchAndClassify(ctx: Context, url: String, s: WatchSettings): Outcome {
        val pc = parseProxy(s.proxy)
        var tier1Error: String? = null
        var tier1Outcome: Outcome? = null
        try {
            val (html, engine) = fetchViaHttp(url, s, pc)
            val c = classifyHtml(html, url, s, engine)
            if (c.state != CheckState.ERROR) return c
            tier1Error = c.reason
            tier1Outcome = c
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            tier1Error = e.message ?: e.javaClass.simpleName
        }

        if (s.webViewFallback) {
            try {
                val html = WebViewFetcher.fetch(ctx, url)
                return classifyHtml(html, url, s, "WebView-Fallback")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                return Outcome(CheckState.ERROR, url = url,
                    reason = "HTTP($tier1Error) -> WebView(${e.message})", engine = "WebView-Fallback")
            }
        }
        return tier1Outcome ?: Outcome(CheckState.ERROR, url = url,
            reason = tier1Error ?: "Không tải được trang", engine = "HTTP")
    }

    private suspend fun fetchSingleNoThrow(ctx: Context, url: String, s: WatchSettings): Outcome {
        val t0 = System.currentTimeMillis()
        return try {
            fetchAndClassify(ctx, url, s).copy(elapsedMs = System.currentTimeMillis() - t0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome(CheckState.ERROR, url = url, reason = e.message ?: e.javaClass.simpleName,
                engine = "HTTP", elapsedMs = System.currentTimeMillis() - t0)
        }
    }

    // ------------------------------------------------------------------ multi mirror
    suspend fun checkAll(ctx: Context, s: WatchSettings): Outcome {
        val urls = s.urls
        if (urls.isEmpty()) return Outcome(CheckState.ERROR, reason = "Chưa có URL", engine = "Config")
        return if (s.checkAll && urls.size > 1) parallel(ctx, s, urls) else sequential(ctx, s, urls)
    }

    private suspend fun parallel(ctx: Context, s: WatchSettings, urls: List<String>): Outcome = coroutineScope {
        val ch = Channel<Outcome>(urls.size)
        val jobs = urls.map { u -> launch(Dispatchers.IO) { ch.send(fetchSingleNoThrow(ctx, u, s)) } }
        val errors = ArrayList<String>()
        var best: Outcome? = null
        var result: Outcome? = null
        for (i in urls.indices) {
            val r = ch.receive()
            // BẤT KỲ mirror nào MỞ -> báo ngay, không chờ các mirror chậm còn lại
            if (r.state == CheckState.OPEN) {
                result = r
                break
            }
            if (r.state == CheckState.ERROR) errors.add(hostOf(r.url) + ": " + r.reason)
            else if (best == null || r.state == CheckState.CHANGED) best = r
        }
        jobs.forEach { it.cancel() }
        result ?: best ?: Outcome(CheckState.ERROR, reason = errors.joinToString(" | "), engine = "Multi-Mirror")
    }

    private suspend fun sequential(ctx: Context, s: WatchSettings, urls: List<String>): Outcome {
        val errors = ArrayList<String>()
        var best: Outcome? = null
        for (u in urls) {
            val r = fetchSingleNoThrow(ctx, u, s)
            if (r.state == CheckState.OPEN) return r
            if (r.state != CheckState.ERROR) {
                if (!s.checkAll) return r
                if (best == null || r.state == CheckState.CHANGED) best = r
            } else {
                errors.add(hostOf(u) + ": " + r.reason)
            }
        }
        return best ?: Outcome(CheckState.ERROR, reason = errors.joinToString(" | "), engine = "Multi-Mirror")
    }
}
