package com.southpluswatch;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class AppConfig {
    public static final String APP_VERSION = "3.1";
    public static final String PREFS_NAME = "spw_prefs_v31";
    private static final String KEY_ALIAS = "spw_secret_aes_key_v1";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";

    public static final String DEFAULT_URLS =
            "https://south-plus.org/register.php, https://south-plus.net/register.php, https://bbs.level-plus.net/register.php";
    public static final String DEFAULT_OPEN_PATTERN =
            "regname|regpwd|regemail|regpwdrepeat|name=[\"']regname[\"']";
    public static final String DEFAULT_CLOSED_PATTERN =
            "Member only knows|暂未开放注册|关闭注册|禁止注册|目前未开放注册|暂停注册|注册已关闭|停止注册";
    public static final String DEFAULT_SITE_MARKERS =
            "South Plus|Level Plus|north-plus|white-plus|snow-plus|spring-plus|summer-plus|phpwind|windid";
    public static final String DEFAULT_GOLDEN_WINDOW = "19:55-23:05";
    public static final String MODERN_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private final SharedPreferences prefs;

    public AppConfig(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public SharedPreferences raw() {
        return prefs;
    }

    // Language ("vi", "en", "auto")
    public String getLanguage() { return prefs.getString("language", "vi"); }
    public void setLanguage(String v) { prefs.edit().putString("language", v == null ? "vi" : v).apply(); }

    // Monitoring
    public boolean isMonitoringEnabled() { return prefs.getBoolean("monitoring_enabled", false); }
    public void setMonitoringEnabled(boolean v) { prefs.edit().putBoolean("monitoring_enabled", v).apply(); }

    public String getUrls() { return prefs.getString("urls", DEFAULT_URLS); }
    public void setUrls(String v) { prefs.edit().putString("urls", v == null ? "" : v.trim()).apply(); }

    public int getIntervalSeconds() { return clamp(prefs.getInt("interval_sec", 60), 15, 86400); }
    public void setIntervalSeconds(int v) { prefs.edit().putInt("interval_sec", clamp(v, 15, 86400)).apply(); }

    public boolean isCheckAllMirrors() { return prefs.getBoolean("check_all_mirrors", true); }
    public void setCheckAllMirrors(boolean v) { prefs.edit().putBoolean("check_all_mirrors", v).apply(); }

    public boolean isTurboHour() { return prefs.getBoolean("turbo_hour", true); }
    public void setTurboHour(boolean v) { prefs.edit().putBoolean("turbo_hour", v).apply(); }

    public String getGoldenWindow() { return prefs.getString("golden_window", DEFAULT_GOLDEN_WINDOW); }
    public void setGoldenWindow(String v) { prefs.edit().putString("golden_window", v == null ? "" : v.trim()).apply(); }

    public String getOpenRx() { return prefs.getString("open_rx", DEFAULT_OPEN_PATTERN); }
    public void setOpenRx(String v) { prefs.edit().putString("open_rx", v == null ? "" : v.trim()).apply(); }

    public String getClosedRx() { return prefs.getString("closed_rx", DEFAULT_CLOSED_PATTERN); }
    public void setClosedRx(String v) { prefs.edit().putString("closed_rx", v == null ? "" : v.trim()).apply(); }

    public String getMarkersRx() { return prefs.getString("markers_rx", DEFAULT_SITE_MARKERS); }
    public void setMarkersRx(String v) { prefs.edit().putString("markers_rx", v == null ? "" : v.trim()).apply(); }

    public String getProxy() { return prefs.getString("proxy", ""); }
    public void setProxy(String v) { prefs.edit().putString("proxy", v == null ? "" : v.trim()).apply(); }

    public boolean isUseDoH() { return prefs.getBoolean("use_doh", true); }
    public void setUseDoH(boolean v) { prefs.edit().putBoolean("use_doh", v).apply(); }

    public boolean isTryNonVpnFallback() { return prefs.getBoolean("try_non_vpn_fallback", true); }
    public void setTryNonVpnFallback(boolean v) { prefs.edit().putBoolean("try_non_vpn_fallback", v).apply(); }

    public boolean isUseWebViewFallback() { return prefs.getBoolean("use_webview_fallback", true); }
    public void setUseWebViewFallback(boolean v) { prefs.edit().putBoolean("use_webview_fallback", v).apply(); }

    public boolean isKeepWakeLock() { return prefs.getBoolean("keep_wakelock", false); }
    public void setKeepWakeLock(boolean v) { prefs.edit().putBoolean("keep_wakelock", v).apply(); }

    public boolean isAutoOpenBrowser() { return prefs.getBoolean("auto_open_browser", false); }
    public void setAutoOpenBrowser(boolean v) { prefs.edit().putBoolean("auto_open_browser", v).apply(); }

    // Alerts
    public boolean isContinuousAlarm() { return prefs.getBoolean("continuous_alarm", true); }
    public void setContinuousAlarm(boolean v) { prefs.edit().putBoolean("continuous_alarm", v).apply(); }

    public boolean isFullScreenAlert() { return prefs.getBoolean("fullscreen_alert", true); }
    public void setFullScreenAlert(boolean v) { prefs.edit().putBoolean("fullscreen_alert", v).apply(); }

    public boolean isVibrateEnabled() { return prefs.getBoolean("vibrate_enabled", true); }
    public void setVibrateEnabled(boolean v) { prefs.edit().putBoolean("vibrate_enabled", v).apply(); }

    public int getAlertRepeatSeconds() { return clamp(prefs.getInt("alert_repeat_sec", 120), 30, 3600); }
    public void setAlertRepeatSeconds(int v) { prefs.edit().putInt("alert_repeat_sec", clamp(v, 30, 3600)).apply(); }

    public String getTgToken() { return unprotectSecret(prefs.getString("tg_token", "")); }
    public void setTgToken(String v) { prefs.edit().putString("tg_token", protectSecret(v == null ? "" : v.trim())).apply(); }

    public String getTgChatId() { return prefs.getString("tg_chat_id", ""); }
    public void setTgChatId(String v) { prefs.edit().putString("tg_chat_id", v == null ? "" : v.trim()).apply(); }

    public boolean isTgOnOpen() { return prefs.getBoolean("tg_on_open", true); }
    public void setTgOnOpen(boolean v) { prefs.edit().putBoolean("tg_on_open", v).apply(); }

    public boolean isTgOnError3() { return prefs.getBoolean("tg_on_error3", true); }
    public void setTgOnError3(boolean v) { prefs.edit().putBoolean("tg_on_error3", v).apply(); }

    public String getWebhook() { return prefs.getString("webhook", ""); }
    public void setWebhook(String v) { prefs.edit().putString("webhook", v == null ? "" : v.trim()).apply(); }

    // Quick-Fill (password encrypted with Android Keystore AES-GCM)
    public String getRegUser() { return prefs.getString("reg_user", ""); }
    public void setRegUser(String v) { prefs.edit().putString("reg_user", v == null ? "" : v).apply(); }

    public String getRegPass() { return unprotectSecret(prefs.getString("reg_pass", "")); }
    public void setRegPass(String v) { prefs.edit().putString("reg_pass", protectSecret(v == null ? "" : v)).apply(); }

    public String getRegEmail() { return prefs.getString("reg_email", ""); }
    public void setRegEmail(String v) { prefs.edit().putString("reg_email", v == null ? "" : v).apply(); }

    public String getRegNote() { return prefs.getString("reg_note", ""); }
    public void setRegNote(String v) { prefs.edit().putString("reg_note", v == null ? "" : v).apply(); }

    public boolean isAutoCopyUser() { return prefs.getBoolean("auto_copy_user", true); }
    public void setAutoCopyUser(boolean v) { prefs.edit().putBoolean("auto_copy_user", v).apply(); }

    public void resetDefaults() {
        prefs.edit()
                .putString("urls", DEFAULT_URLS)
                .putInt("interval_sec", 60)
                .putBoolean("check_all_mirrors", true)
                .putBoolean("turbo_hour", true)
                .putString("golden_window", DEFAULT_GOLDEN_WINDOW)
                .putString("open_rx", DEFAULT_OPEN_PATTERN)
                .putString("closed_rx", DEFAULT_CLOSED_PATTERN)
                .putString("markers_rx", DEFAULT_SITE_MARKERS)
                .putString("proxy", "")
                .putBoolean("use_doh", true)
                .putBoolean("try_non_vpn_fallback", true)
                .putBoolean("use_webview_fallback", true)
                .putBoolean("keep_wakelock", false)
                .putBoolean("continuous_alarm", true)
                .putBoolean("fullscreen_alert", true)
                .putBoolean("vibrate_enabled", true)
                .putInt("alert_repeat_sec", 120)
                .apply();
    }

    public Models.CheckConfig buildValidatedConfig() throws Exception {
        String rawUrls = getUrls();
        String[] parts = rawUrls.split("[,;\\r\\n]+");
        List<String> valid = new ArrayList<>();
        for (String p : parts) {
            String u = p.trim();
            if (u.startsWith("http://") || u.startsWith("https://")) {
                valid.add(u);
            }
        }
        if (valid.isEmpty()) {
            throw new Exception("Không có URL hợp lệ (cần bắt đầu bằng http:// hoặc https://).");
        }
        validateRegexSafe(getOpenRx(), "Dấu hiệu MỞ");
        validateRegexSafe(getClosedRx(), "Dấu hiệu ĐÓNG");
        validateRegexSafe(getMarkersRx(), "Nhận diện web");

        Models.CheckConfig c = new Models.CheckConfig();
        c.urls = valid.toArray(new String[0]);
        c.openPattern = getOpenRx();
        c.closedPattern = getClosedRx();
        c.siteMarkers = getMarkersRx();
        c.proxy = getProxy();
        c.useDoH = isUseDoH();
        c.tryNonVpnFallback = isTryNonVpnFallback();
        c.useWebViewFallback = isUseWebViewFallback();
        c.checkAllMirrors = isCheckAllMirrors();
        return c;
    }

    public static void validateRegexSafe(String pattern, String fieldName) throws Exception {
        if (pattern == null || pattern.trim().isEmpty()) {
            throw new Exception(fieldName + " đang để trống.");
        }
        Pattern rx;
        try {
            rx = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE);
        } catch (Exception ex) {
            throw new Exception(fieldName + " sai cú pháp regex: " + ex.getMessage());
        }
        if (rx.matcher("").find()) {
            throw new Exception(fieldName + " quá rộng (khớp chuỗi rỗng — kiểm tra dấu '|' thừa).");
        }
        String dummy = "<html><head><title>Portal</title></head><body><h1>Welcome</h1><p>Login required</p></body></html>";
        if (rx.matcher(dummy).find()) {
            throw new Exception(fieldName + " quá chung chung (khớp cả trang HTML thường).");
        }
    }

    public static int[] parseGoldenRange(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        String[] parts = text.split("-");
        if (parts.length != 2) return null;
        int start = parseMinutesOfDay(parts[0].trim());
        int end = parseMinutesOfDay(parts[1].trim());
        if (start < 0 || end < 0) return null;
        return new int[]{start, end};
    }

    private static int parseMinutesOfDay(String hhmm) {
        String[] seg = hhmm.split(":");
        if (seg.length != 2) return -1;
        try {
            int h = Integer.parseInt(seg[0].trim());
            int m = Integer.parseInt(seg[1].trim());
            if (h < 0 || h > 23 || m < 0 || m > 59) return -1;
            return h * 60 + m;
        } catch (Exception ex) {
            return -1;
        }
    }

    public static boolean isInTurboWindow(Calendar cal, boolean enabled, String goldenText) {
        if (!enabled) return false;
        int min = cal.get(Calendar.MINUTE);
        if ((min >= 0 && min <= 3) || (min >= 29 && min <= 32)) {
            return true;
        }
        int[] range = parseGoldenRange(goldenText);
        if (range != null) {
            int cur = cal.get(Calendar.HOUR_OF_DAY) * 60 + min;
            if (range[0] <= range[1]) {
                return cur >= range[0] && cur <= range[1];
            } else {
                return cur >= range[0] || cur <= range[1];
            }
        }
        return false;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        if (!ks.containsAlias(KEY_ALIAS)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
            kg.init(new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            return kg.generateKey();
        }
        return (SecretKey) ks.getKey(KEY_ALIAS, null);
    }

    public static String protectSecret(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            SecretKey key = getOrCreateKey();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            byte[] enc = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return "AKG:" + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP);
        } catch (Exception ex) {
            return plain;
        }
    }

    public static String unprotectSecret(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (!stored.startsWith("AKG:")) return stored;
        try {
            String[] parts = stored.split(":", 3);
            if (parts.length != 3) return "";
            byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP);
            byte[] enc = Base64.decode(parts[2], Base64.NO_WRAP);
            SecretKey key = getOrCreateKey();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(enc), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return "";
        }
    }
}
