package com.southplus.watch

import android.content.Context
import android.content.SharedPreferences

object Defaults {
    const val URLS = "https://south-plus.org/register.php, https://south-plus.net/register.php, https://bbs.level-plus.net/register.php"
    const val OPEN = "regname|regpwd|regemail|regpwdrepeat|name=[\"']regname[\"']"
    const val CLOSED = "Member only knows|暂未开放注册|关闭注册|禁止注册|目前未开放注册"
    const val MARKERS = "South Plus|Level Plus|north-plus|white-plus|snow-plus|spring-plus|summer-plus|phpwind|windid"
    const val GOLDEN = "19:55-23:05"
    const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
}

data class WatchSettings(
    val urlsText: String,
    val intervalSec: Int,
    val turbo: Boolean,
    val golden: String,
    val checkAll: Boolean,
    val openRx: String,
    val closedRx: String,
    val markers: String,
    val proxy: String,
    val useDoH: Boolean,
    val webViewFallback: Boolean,
    val autoOpenBrowser: Boolean,
    val continuousAlarm: Boolean,
    val repeatSec: Int,
    val tgToken: String,
    val tgChat: String,
    val tgOnOpen: Boolean,
    val tgOnError: Boolean,
    val webhook: String,
    val regUser: String,
    val regPass: String,
    val regEmail: String,
    val autoCopyUser: Boolean
) {
    val urls: List<String> get() = Store.parseUrls(urlsText)
}

object Store {
    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun SharedPreferences.str(k: String, d: String): String = getString(k, d) ?: d

    fun parseUrls(text: String): List<String> =
        text.split(Regex("[,;\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }

    fun load(ctx: Context): WatchSettings {
        val sp = prefs(ctx)
        return WatchSettings(
            urlsText = sp.str("urls", Defaults.URLS),
            intervalSec = sp.getInt("interval", 60),
            turbo = sp.getBoolean("turbo", true),
            golden = sp.str("golden", Defaults.GOLDEN),
            checkAll = sp.getBoolean("checkAll", true),
            openRx = sp.str("openRx", Defaults.OPEN),
            closedRx = sp.str("closedRx", Defaults.CLOSED),
            markers = sp.str("markers", Defaults.MARKERS),
            proxy = sp.str("proxy", ""),
            useDoH = sp.getBoolean("doh", true),
            webViewFallback = sp.getBoolean("webview", true),
            autoOpenBrowser = sp.getBoolean("autoOpen", true),
            continuousAlarm = sp.getBoolean("continuous", true),
            repeatSec = sp.getInt("repeat", 120),
            tgToken = sp.str("tgToken", ""),
            tgChat = sp.str("tgChat", ""),
            tgOnOpen = sp.getBoolean("tgOnOpen", true),
            tgOnError = sp.getBoolean("tgOnError", true),
            webhook = sp.str("webhook", ""),
            regUser = sp.str("regUser", ""),
            regPass = sp.str("regPass", ""),
            regEmail = sp.str("regEmail", ""),
            autoCopyUser = sp.getBoolean("autoCopy", true)
        )
    }

    fun save(ctx: Context, s: WatchSettings) {
        prefs(ctx).edit()
            .putString("urls", s.urlsText)
            .putInt("interval", s.intervalSec)
            .putBoolean("turbo", s.turbo)
            .putString("golden", s.golden)
            .putBoolean("checkAll", s.checkAll)
            .putString("openRx", s.openRx)
            .putString("closedRx", s.closedRx)
            .putString("markers", s.markers)
            .putString("proxy", s.proxy)
            .putBoolean("doh", s.useDoH)
            .putBoolean("webview", s.webViewFallback)
            .putBoolean("autoOpen", s.autoOpenBrowser)
            .putBoolean("continuous", s.continuousAlarm)
            .putInt("repeat", s.repeatSec)
            .putString("tgToken", s.tgToken)
            .putString("tgChat", s.tgChat)
            .putBoolean("tgOnOpen", s.tgOnOpen)
            .putBoolean("tgOnError", s.tgOnError)
            .putString("webhook", s.webhook)
            .putString("regUser", s.regUser)
            .putString("regPass", s.regPass)
            .putString("regEmail", s.regEmail)
            .putBoolean("autoCopy", s.autoCopyUser)
            .apply()
    }

    fun isRunning(ctx: Context): Boolean = prefs(ctx).getBoolean("running", false)

    fun setRunning(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("running", v).apply()
    }
}
