package com.southplus.watch

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.random.Random

class WatchService : Service() {

    companion object {
        const val ACTION_START = "com.southplus.watch.START"
        const val ACTION_STOP = "com.southplus.watch.STOP"
        const val ACTION_CHECK_NOW = "com.southplus.watch.CHECK_NOW"

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, WatchService::class.java).setAction(ACTION_START))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, WatchService::class.java).setAction(ACTION_STOP))
        }

        fun checkNow(ctx: Context) {
            ctx.startService(Intent(ctx, WatchService::class.java).setAction(ACTION_CHECK_NOW))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loopJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val checkNowSignal = Channel<Unit>(Channel.CONFLATED)
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    private var isOpen = false
    private var browserOpened = false
    private var changedAlerted = false
    private var lastSig = ""
    private var consecutiveErrors = 0
    private var lastState = CheckState.IDLE
    private var lastAlertAt = 0L
    private var lastSuccessUrl = "https://south-plus.org/register.php"
    private var lastCheckStartedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        WatchState.init(this)
        val act = intent?.action
        if (act == ACTION_STOP) {
            stopWatching()
            return START_NOT_STICKY
        }
        if (intent == null && !Store.isRunning(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (act == ACTION_CHECK_NOW && loopJob?.isActive == true) {
            checkNowSignal.trySend(Unit)
            return START_STICKY
        }
        beginForegroundAndLoop()
        return START_STICKY
    }

    private fun beginForegroundAndLoop() {
        Notifier.ensureChannels(this)
        val n = Notifier.foreground(this, WatchState.bannerText)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Notifier.ID_FG, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notifier.ID_FG, n)
        }
        startLoop()
    }

    // ------------------------------------------------------------------ loop
    private fun startLoop() {
        if (loopJob?.isActive == true) return
        Store.setRunning(this, true)
        WatchState.running = true
        WatchState.log("INFO", "Bắt đầu theo dõi.")
        renewWakeLock()
        registerNet()

        loopJob = scope.launch {
            var waitSec = 1
            while (isActive) {
                WatchState.nextCheckAt = System.currentTimeMillis() + waitSec * 1000L
                WatchState.checking = false
                WatchState.changed()

                withTimeoutOrNull(waitSec * 1000L) { checkNowSignal.receive() }

                renewWakeLock()
                val s = Store.load(this@WatchService)
                lastCheckStartedAt = System.currentTimeMillis()
                WatchState.checking = true
                WatchState.setBanner("Đang kiểm tra…", Colors.BLUE)
                WatchState.changed()

                val outcome: Outcome = try {
                    withTimeoutOrNull(150_000L) { Checker.checkAll(this@WatchService, s) }
                        ?: Outcome(CheckState.ERROR, reason = "Quá 150 giây không phản hồi", engine = "Timeout")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Outcome(CheckState.ERROR, reason = e.message ?: e.javaClass.simpleName, engine = "Internal")
                }

                WatchState.totalChecks++
                if (outcome.state != CheckState.ERROR) {
                    WatchState.successChecks++
                    WatchState.totalLatencyMs += outcome.elapsedMs
                }
                WatchState.lastEngine = outcome.engine

                try {
                    applyOutcome(outcome, s)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    WatchState.log("LỖI", "Lỗi xử lý kết quả: " + e.message)
                }

                waitSec = nextDelaySeconds(s, outcome.state == CheckState.ERROR)
                WatchState.checking = false
                updateForeground()
                WatchState.nextCheckAt = System.currentTimeMillis() + waitSec * 1000L
                WatchState.changed()
            }
        }
    }

    private fun nextDelaySeconds(s: WatchSettings, hadError: Boolean): Int {
        val base = s.intervalSec.coerceIn(15, 86400)
        if (hadError) {
            return if (consecutiveErrors <= 2) minOf(15, base) else minOf(maxOf(30, base), 60)
        }
        if (lastState == CheckState.CHANGED) return minOf(20, base)
        if (Checker.isInTurboWindow(Calendar.getInstance(), s.turbo, s.golden)) return minOf(15, base)
        val jitter = maxOf(1, (base * 0.15).toInt())
        val delta = Random.nextInt(-jitter, jitter + 1)
        return maxOf(10, base + delta)
    }

    // ------------------------------------------------------------------ outcome handling
    private fun applyOutcome(o: Outcome, s: WatchSettings) {
        lastState = o.state
        when (o.state) {
            CheckState.OPEN -> {
                consecutiveErrors = 0
                changedAlerted = false
                lastSig = ""
                if (o.url.isNotEmpty()) lastSuccessUrl = o.url
                val firstOpen = !isOpen
                isOpen = true
                if (firstOpen) saveSnapshot("OPEN", o)
                WatchState.log("MỞ", "TRANG ĐANG MỞ ĐĂNG KÝ! (${o.url} | ${o.engine} | ${o.elapsedMs}ms | ${o.title})")
                WatchState.setBanner("SOUTH PLUS ĐANG MỞ ĐĂNG KÝ!", Colors.GREEN)
                val now = System.currentTimeMillis()
                if (firstOpen || now - lastAlertAt >= s.repeatSec.coerceIn(30, 3600) * 1000L) {
                    triggerOpenAlert(firstOpen, o, s)
                }
            }
            CheckState.CLOSED -> {
                val recovered = consecutiveErrors >= 3
                consecutiveErrors = 0
                isOpen = false
                browserOpened = false
                changedAlerted = false
                lastSig = ""
                if (o.url.isNotEmpty()) lastSuccessUrl = o.url
                if (recovered) WatchState.log("INFO", "Kết nối đã phục hồi bình thường (${o.engine}).")
                WatchState.log("ĐÓNG", "Chưa mở (${o.reason} | ${o.engine} | ${o.elapsedMs}ms | ${o.title})")
                WatchState.setBanner("Chưa mở đăng ký", Colors.BLUE)
            }
            CheckState.CHANGED -> {
                consecutiveErrors = 0
                if (o.url.isNotEmpty()) lastSuccessUrl = o.url
                val sig = o.title + "|" + o.snippet
                val isNew = !changedAlerted || sig != lastSig
                WatchState.log("ĐỔI", "CẢNH BÁO: Trang thay đổi (${o.url} | Nội dung: ${Checker.shorten(o.snippet, 90)})")
                WatchState.setBanner("TRANG ĐÃ THAY ĐỔI! Hãy vào kiểm tra ngay", Colors.ORANGE)
                if (isNew) {
                    changedAlerted = true
                    lastSig = sig
                    saveSnapshot("CHANGED", o)
                    triggerChangedAlert(o, s)
                }
            }
            else -> {
                // Giữ nguyên isOpen khi lỗi mạng để tránh báo lặp khi mạng chập chờn
                consecutiveErrors++
                WatchState.log("LỖI", "Không kiểm tra được (lần $consecutiveErrors): ${o.reason}")
                WatchState.setBanner("Lỗi kiểm tra (lần $consecutiveErrors): ${Checker.shorten(o.reason, 40)}", Colors.RED)
                if (consecutiveErrors == 3 || (consecutiveErrors > 3 && (consecutiveErrors - 3) % 10 == 0)) {
                    triggerErrorWarning(consecutiveErrors, o.reason, s)
                }
            }
        }
    }

    private fun stamp(): String = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault()).format(Date())

    private fun triggerOpenAlert(firstOpen: Boolean, o: Outcome, s: WatchSettings) {
        lastAlertAt = System.currentTimeMillis()

        // 1) Điện thoại/Telegram trước tiên
        if (s.tgOnOpen) {
            pushAll(
                s,
                "🟢 <b>SOUTH PLUS ĐANG MỞ ĐĂNG KÝ!</b>\n" +
                    "🔗 Link: " + Push.htmlEsc(o.url) + "\n" +
                    "📄 Tiêu đề: " + Push.htmlEsc(o.title) + "\n" +
                    "📝 Trích đoạn: " + Push.htmlEsc(Checker.shorten(o.snippet, 220)) + "\n" +
                    "⏰ Lúc: " + stamp()
            )
        }

        guard("Âm thanh") { AlarmPlayer.start(this, s.continuousAlarm, 8) }

        if (firstOpen && s.autoCopyUser && s.regUser.isNotBlank()) {
            guard("Copy user") { Notifier.copy(this, "Username", s.regUser, false) }
        }

        guard("Thông báo") {
            Notifier.alert(
                this,
                "SOUTH PLUS ĐANG MỞ ĐĂNG KÝ!",
                "Link: ${o.url}\nTiêu đề: ${o.title}\n${Checker.shorten(o.snippet, 140)}",
                o.url,
                Colors.GREEN
            )
        }

        if (firstOpen && s.autoOpenBrowser && !browserOpened) {
            browserOpened = true
            guard("Mở trình duyệt") {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(o.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    private fun triggerChangedAlert(o: Outcome, s: WatchSettings) {
        lastAlertAt = System.currentTimeMillis()
        if (s.tgOnOpen) {
            pushAll(
                s,
                "🟠 <b>CẢNH BÁO: TRANG SOUTH PLUS ĐÃ THAY ĐỔI!</b>\n" +
                    "🔗 Link: " + Push.htmlEsc(o.url) + "\n" +
                    "📄 Tiêu đề: " + Push.htmlEsc(o.title) + "\n" +
                    "📝 Nội dung trang: " + Push.htmlEsc(Checker.shorten(o.snippet, 280))
            )
        }
        guard("Âm thanh") { AlarmPlayer.start(this, false, 6) }
        guard("Thông báo") {
            Notifier.alert(
                this,
                "TRANG SOUTH PLUS ĐÃ THAY ĐỔI!",
                "Link: ${o.url}\nNội dung mới: ${Checker.shorten(o.snippet, 160)}",
                o.url,
                Colors.ORANGE
            )
        }
    }

    private fun triggerErrorWarning(count: Int, reason: String, s: WatchSettings) {
        if (s.tgOnError) {
            pushAll(
                s,
                "🔴 <b>CẢNH BÁO: APP KHÔNG KIỂM TRA ĐƯỢC ($count LẦN LIÊN TIẾP)</b>\n" +
                    "Nguyên nhân: " + Push.htmlEsc(reason) + "\n" +
                    "Hãy kiểm tra lại VPN / WARP / Proxy / mạng trên điện thoại."
            )
        }
        guard("Thông báo lỗi") {
            Notifier.warn(
                this,
                "MẤT KHẢ NĂNG KIỂM TRA ($count LẦN)",
                "Nguyên nhân: ${Checker.shorten(reason, 160)}\nHãy kiểm tra lại VPN / WARP / Proxy."
            )
        }
    }

    private fun guard(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            WatchState.log("LỖI", "$what: ${e.message}")
        }
    }

    private fun pushAll(s: WatchSettings, htmlText: String) {
        scope.launch(Dispatchers.IO) {
            if (s.tgToken.isNotBlank() && s.tgChat.isNotBlank()) {
                try {
                    Push.telegram(s.tgToken.trim(), s.tgChat.trim(), htmlText, s.proxy)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    WatchState.log("LỖI", "Gửi Telegram thất bại (đã thử lại nhiều lần): ${e.message}")
                }
            }
            if (s.webhook.isNotBlank()) {
                try {
                    Push.webhook(s.webhook.trim(), htmlText, s.proxy)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    WatchState.log("LỖI", "Gửi Webhook thất bại (đã thử lại nhiều lần): ${e.message}")
                }
            }
        }
    }

    // ------------------------------------------------------------------ snapshots
    private fun saveSnapshot(tag: String, o: Outcome) {
        try {
            if (o.html.isEmpty()) return
            val dir = File(filesDir, "snapshots")
            dir.mkdirs()
            val name = tag + "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".html"
            File(dir, name).writeText("<!-- ${o.url} | ${o.engine} -->\n" + o.html)
            val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
            if (files.size > 20) files.take(files.size - 20).forEach { it.delete() }
        } catch (e: Exception) {
        }
    }

    // ------------------------------------------------------------------ housekeeping
    private fun updateForeground() {
        try {
            val text = WatchState.bannerText + " • " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            getSystemService(NotificationManager::class.java).notify(Notifier.ID_FG, Notifier.foreground(this, text))
        } catch (e: Exception) {
        }
    }

    private fun renewWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SouthPlusWatch:loop").also {
                it.setReferenceCounted(false)
                wakeLock = it
            }
            wl.acquire(24 * 60 * 60 * 1000L)
        } catch (e: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
        }
        wakeLock = null
    }

    private fun registerNet() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (System.currentTimeMillis() - lastCheckStartedAt > 8000L) {
                        WatchState.log("INFO", "Mạng thay đổi -> kiểm tra lại ngay.")
                        checkNowSignal.trySend(Unit)
                    }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (e: Exception) {
        }
    }

    private fun unregisterNet() {
        try {
            val cb = netCallback ?: return
            (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb)
        } catch (e: Exception) {
        }
        netCallback = null
    }

    private fun stopWatching() {
        loopJob?.cancel()
        loopJob = null
        unregisterNet()
        releaseWakeLock()
        AlarmPlayer.stop()
        Store.setRunning(this, false)
        WatchState.running = false
        WatchState.checking = false
        WatchState.nextCheckAt = 0L
        lastState = CheckState.IDLE
        WatchState.setBanner("Đã tạm dừng theo dõi", Colors.GRAY)
        WatchState.log("INFO", "Người dùng đã tạm dừng theo dõi.")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        unregisterNet()
        releaseWakeLock()
        scope.cancel()
        WatchState.running = false
        WatchState.changed()
        super.onDestroy()
    }
}
