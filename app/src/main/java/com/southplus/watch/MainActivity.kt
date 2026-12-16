package com.southplus.watch

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : Activity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var banner: TextView
    private lateinit var stats: TextView
    private lateinit var countdown: TextView
    private lateinit var logView: TextView
    private lateinit var btnToggle: Button
    private lateinit var col: LinearLayout

    private lateinit var fUrls: EditText
    private lateinit var fInterval: EditText
    private lateinit var cTurbo: CheckBox
    private lateinit var fGolden: EditText
    private lateinit var cAll: CheckBox
    private lateinit var fOpen: EditText
    private lateinit var fClosed: EditText
    private lateinit var fMarkers: EditText
    private lateinit var fProxy: EditText
    private lateinit var cDoh: CheckBox
    private lateinit var cWebView: CheckBox
    private lateinit var cAutoOpen: CheckBox

    private lateinit var cContinuous: CheckBox
    private lateinit var fRepeat: EditText
    private lateinit var fTgToken: EditText
    private lateinit var fTgChat: EditText
    private lateinit var cTgOpen: CheckBox
    private lateinit var cTgErr: CheckBox
    private lateinit var fWebhook: EditText

    private lateinit var fRegUser: EditText
    private lateinit var fRegPass: EditText
    private lateinit var fRegEmail: EditText
    private lateinit var cAutoCopy: CheckBox

    private val refresh = Runnable { render() }
    private val tick = object : Runnable {
        override fun run() {
            updateCountdown()
            handler.postDelayed(this, 1000)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    // ------------------------------------------------------------------ UI builders
    private fun header(t: String) {
        col.addView(TextView(this).apply {
            text = t
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1F2937"))
            setPadding(0, dp(20), 0, dp(2))
        })
    }

    private fun note(t: String) {
        col.addView(TextView(this).apply {
            text = t
            textSize = 12f
            setTextColor(Color.parseColor("#6B7280"))
            setPadding(0, dp(2), 0, dp(2))
        })
    }

    private fun field(label: String, value: String, input: Int = InputType.TYPE_CLASS_TEXT, multiline: Boolean = false): EditText {
        col.addView(TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.parseColor("#4B5563"))
            setPadding(0, dp(8), 0, 0)
        })
        val e = EditText(this)
        e.setText(value)
        e.textSize = 14f
        if (multiline) {
            e.inputType = input or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            e.minLines = 2
        } else {
            e.inputType = input
            e.setSingleLine(true)
        }
        col.addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return e
    }

    private fun check(t: String, v: Boolean): CheckBox {
        val c = CheckBox(this)
        c.text = t
        c.isChecked = v
        c.textSize = 14f
        col.addView(c)
        return c
    }

    private fun btn(t: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = t
        b.isAllCaps = false
        b.setOnClickListener { onClick() }
        col.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return b
    }

    // ------------------------------------------------------------------ lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WatchState.init(this)
        Notifier.ensureChannels(this)
        val s = Store.load(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL

        banner = TextView(this).apply {
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(20), dp(12), dp(20))
        }
        root.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        stats = TextView(this).apply {
            textSize = 11f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F2F4F8"))
            setTextColor(Color.parseColor("#374151"))
            setPadding(dp(8), dp(6), dp(8), dp(2))
        }
        root.addView(stats, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        countdown = TextView(this).apply {
            textSize = 11f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F2F4F8"))
            setTextColor(Color.parseColor("#374151"))
            setPadding(dp(8), dp(0), dp(8), dp(6))
        }
        root.addView(countdown, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this)
        col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(14), dp(8), dp(14), dp(32))
        scroll.addView(col)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        // --- Điều khiển chính
        btnToggle = btn("Bắt đầu theo dõi") { toggle() }
        btn("Kiểm tra ngay") { checkNowClicked() }
        btn("Mở trang đăng ký") { openSite() }
        btn("Tắt chuông") {
            AlarmPlayer.stop()
            Notifier.cancelAlert(this)
        }

        header("Nhật ký")
        logView = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#111827"))
        }
        col.addView(logView)

        // --- Theo dõi chính
        header("Theo dõi chính")
        fUrls = field("URL mirror (cách nhau bằng dấu phẩy):", s.urlsText, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, true)
        fInterval = field("Chu kỳ kiểm tra (giây, tối thiểu 15):", s.intervalSec.toString(), InputType.TYPE_CLASS_NUMBER)
        cAll = check("Quét hết các mirror mỗi lượt (tránh trễ cache CDN)", s.checkAll)
        cTurbo = check("Tăng tốc 15s đầu giờ tròn (:00-:03, :29-:32) & giờ vàng", s.turbo)
        fGolden = field("Giờ vàng (HH:mm-HH:mm):", s.golden)
        fOpen = field("Dấu hiệu MỞ (regex):", s.openRx)
        fClosed = field("Dấu hiệu ĐÓNG (regex):", s.closedRx)
        fMarkers = field("Nhận diện web (regex):", s.markers)
        fProxy = field("Proxy riêng (vd http://host:port, socks5://host:port):", s.proxy)
        cDoh = check("Bật DoH mã hóa (Cloudflare/Google), tự lùi về DNS hệ thống khi lỗi", s.useDoH)
        cWebView = check("Dùng WebView ẩn dự phòng khi gặp Cloudflare JS", s.webViewFallback)
        cAutoOpen = check("Tự mở trình duyệt khi phát hiện mở đăng ký (cần quyền hiển thị trên ứng dụng khác)", s.autoOpenBrowser)

        // --- Báo động
        header("Báo động & Điện thoại")
        cContinuous = check("Chuông báo động lặp liên tục cho đến khi bấm 'Tắt chuông'", s.continuousAlarm)
        fRepeat = field("Nhắc lại sau (giây):", s.repeatSec.toString(), InputType.TYPE_CLASS_NUMBER)
        fTgToken = field("Telegram Bot Token:", s.tgToken)
        fTgChat = field("Telegram Chat ID:", s.tgChat)
        cTgOpen = check("Báo Telegram khi MỞ đăng ký hoặc TRANG THAY ĐỔI", s.tgOnOpen)
        cTgErr = check("Báo Telegram khi LỖI 3 lần liên tiếp", s.tgOnError)
        btn("Gửi thử Telegram") { testTelegram() }
        fWebhook = field("Webhook URL (Discord/Slack/...):", s.webhook)
        btn("Gửi thử Webhook") { testWebhook() }

        // --- Đăng ký nhanh
        header("Đăng ký nhanh")
        note("Lưu sẵn thông tin dự kiến; bấm 'Copy User' / 'Copy Pass' ngay trên thông báo báo động rồi dán vào form.")
        fRegUser = field("Username dự kiến:", s.regUser)
        fRegPass = field("Password dự kiến:", s.regPass, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        fRegPass.transformationMethod = PasswordTransformationMethod.getInstance()
        val showPass = check("Hiện mật khẩu", false)
        showPass.setOnCheckedChangeListener { _, on ->
            fRegPass.transformationMethod = if (on) null else PasswordTransformationMethod.getInstance()
            fRegPass.setSelection(fRegPass.text.length)
        }
        fRegEmail = field("Email dự kiến:", s.regEmail, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        cAutoCopy = check("Tự động copy Username ngay khi phát hiện MỞ đăng ký", s.autoCopyUser)
        btn("Copy Username") { copyNow("Username", fRegUser.text.toString(), false) }
        btn("Copy Password") { copyNow("Password", fRegPass.text.toString(), true) }
        btn("Copy Email") { copyNow("Email", fRegEmail.text.toString(), false) }

        // --- Quyền hệ thống
        header("Quyền hệ thống (để chạy ổn định nền)")
        note("Nên cho phép để Android không tắt app khi khóa màn hình.")
        btn("Tắt tối ưu hóa pin cho app") { requestIgnoreBattery() }
        btn("Cho phép hiển thị trên ứng dụng khác") { requestOverlay() }
        btn("Khôi phục mặc định (URL, dấu hiệu, giờ vàng)") { resetDefaults() }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        // Tiếp tục theo dõi nếu lần trước đang chạy mà process bị hệ thống dọn
        if (Store.isRunning(this) && !WatchState.running) {
            try {
                WatchService.start(this)
            } catch (e: Exception) {
            }
        }
        render()
    }

    override fun onStart() {
        super.onStart()
        WatchState.addListener(refresh)
        handler.post(tick)
        render()
    }

    override fun onStop() {
        WatchState.removeListener(refresh)
        handler.removeCallbacks(tick)
        try {
            Store.save(this, collect())
        } catch (e: Exception) {
        }
        super.onStop()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ rendering
    private fun render() {
        banner.text = WatchState.bannerText
        banner.setBackgroundColor(WatchState.bannerColor)
        btnToggle.text = if (WatchState.running) "Dừng theo dõi" else "Bắt đầu theo dõi"
        val avg = if (WatchState.successChecks > 0) WatchState.totalLatencyMs / WatchState.successChecks else 0L
        stats.text = "Tổng lượt: ${WatchState.totalChecks} | Thành công: ${WatchState.successChecks} | TB: $avg ms | ${WatchState.lastEngine}"
        logView.text = WatchState.lines().takeLast(80).reversed().joinToString("\n")
        updateCountdown()
    }

    private fun updateCountdown() {
        countdown.text = when {
            !WatchState.running -> "Chưa chạy"
            WatchState.checking -> "Đang kiểm tra…"
            else -> {
                val left = ((WatchState.nextCheckAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                "Kiểm tra tiếp theo sau ${left}s"
            }
        }
    }

    // ------------------------------------------------------------------ settings <-> UI
    private fun collect(): WatchSettings = WatchSettings(
        urlsText = fUrls.text.toString().trim(),
        intervalSec = (fInterval.text.toString().trim().toIntOrNull() ?: 60).coerceIn(15, 86400),
        turbo = cTurbo.isChecked,
        golden = fGolden.text.toString().trim(),
        checkAll = cAll.isChecked,
        openRx = fOpen.text.toString().trim(),
        closedRx = fClosed.text.toString().trim(),
        markers = fMarkers.text.toString().trim(),
        proxy = fProxy.text.toString().trim(),
        useDoH = cDoh.isChecked,
        webViewFallback = cWebView.isChecked,
        autoOpenBrowser = cAutoOpen.isChecked,
        continuousAlarm = cContinuous.isChecked,
        repeatSec = (fRepeat.text.toString().trim().toIntOrNull() ?: 120).coerceIn(30, 3600),
        tgToken = fTgToken.text.toString().trim(),
        tgChat = fTgChat.text.toString().trim(),
        tgOnOpen = cTgOpen.isChecked,
        tgOnError = cTgErr.isChecked,
        webhook = fWebhook.text.toString().trim(),
        regUser = fRegUser.text.toString(),
        regPass = fRegPass.text.toString(),
        regEmail = fRegEmail.text.toString().trim(),
        autoCopyUser = cAutoCopy.isChecked
    )

    private fun validated(): WatchSettings? {
        val s = collect()
        return try {
            Checker.validate(s)
            Store.save(this, s)
            s
        } catch (e: Exception) {
            toast(e.message ?: "Cài đặt không hợp lệ")
            null
        }
    }

    // ------------------------------------------------------------------ actions
    private fun toggle() {
        if (WatchState.running) {
            WatchService.stop(this)
        } else {
            if (validated() == null) return
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                toast("Hãy cho phép thông báo rồi bấm Bắt đầu lại")
                return
            }
            WatchService.start(this)
        }
    }

    private fun checkNowClicked() {
        val s = validated() ?: return
        if (WatchState.running) {
            WatchService.checkNow(this)
            return
        }
        toast("Đang kiểm tra thử 1 lần…")
        uiScope.launch {
            val o = try {
                withContext(Dispatchers.Default) {
                    withTimeoutOrNull(150_000L) { Checker.checkAll(applicationContext, s) }
                } ?: Outcome(CheckState.ERROR, reason = "Quá 150 giây không phản hồi", engine = "Timeout")
            } catch (e: Exception) {
                Outcome(CheckState.ERROR, reason = e.message ?: "Lỗi", engine = "Internal")
            }
            val label = when (o.state) {
                CheckState.OPEN -> "ĐANG MỞ ĐĂNG KÝ!"
                CheckState.CLOSED -> "Chưa mở đăng ký"
                CheckState.CHANGED -> "Trang đã thay đổi"
                else -> "Lỗi kiểm tra"
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle(label)
                .setMessage(
                    "Link: ${o.url}\nEngine: ${o.engine} (${o.elapsedMs} ms)\nLý do: ${o.reason}\n" +
                        "Tiêu đề: ${o.title}\n${Checker.shorten(o.snippet, 200)}"
                )
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun openSite() {
        val u = Store.parseUrls(fUrls.text.toString()).firstOrNull() ?: Store.parseUrls(Defaults.URLS).first()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
        } catch (e: Exception) {
            toast("Không mở được: $u")
        }
    }

    private fun testTelegram() {
        val s = collect()
        if (s.tgToken.isBlank() || s.tgChat.isBlank()) {
            toast("Hãy nhập Bot Token và Chat ID")
            return
        }
        uiScope.launch {
            val r = runCatching {
                Push.telegram(s.tgToken, s.tgChat, "✅ <b>Gửi thử từ South Plus Watch (Android)</b>", s.proxy)
            }
            toast(if (r.isSuccess) "Đã gửi Telegram thành công" else "Lỗi Telegram: ${r.exceptionOrNull()?.message}")
        }
    }

    private fun testWebhook() {
        val s = collect()
        if (s.webhook.isBlank()) {
            toast("Hãy nhập Webhook URL")
            return
        }
        uiScope.launch {
            val r = runCatching { Push.webhook(s.webhook, "✅ Gửi thử từ South Plus Watch (Android)", s.proxy) }
            toast(if (r.isSuccess) "Đã gửi Webhook thành công" else "Lỗi Webhook: ${r.exceptionOrNull()?.message}")
        }
    }

    private fun copyNow(label: String, text: String, sensitive: Boolean) {
        toast(if (Notifier.copy(this, label, text, sensitive)) "Đã copy $label" else "Ô $label đang trống")
    }

    private fun requestIgnoreBattery() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) {
                toast("Đã tắt tối ưu hóa pin cho app")
                return
            }
            startActivity(
                Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            toast("Không mở được cài đặt pin")
        }
    }

    private fun requestOverlay() {
        try {
            if (android.provider.Settings.canDrawOverlays(this)) {
                toast("Đã cấp quyền hiển thị trên ứng dụng khác")
                return
            }
            startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            toast("Không mở được cài đặt quyền")
        }
    }

    private fun resetDefaults() {
        fUrls.setText(Defaults.URLS)
        fOpen.setText(Defaults.OPEN)
        fClosed.setText(Defaults.CLOSED)
        fMarkers.setText(Defaults.MARKERS)
        fGolden.setText(Defaults.GOLDEN)
        fInterval.setText("60")
        toast("Đã khôi phục mặc định")
    }
}
