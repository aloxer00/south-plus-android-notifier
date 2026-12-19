package com.southpluswatch;

import android.content.Context;
import android.net.Network;

import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SelfTestRunner {
    private SelfTestRunner() {}

    public static String runDiagnostics(Context ctx) {
        AppConfig cfg = new AppConfig(ctx);
        StringBuilder sb = new StringBuilder();
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String rawUrls = cfg.getUrls();
        String firstUrl = rawUrls.split("[,;\\r\\n]+")[0].trim();
        if (firstUrl.isEmpty()) firstUrl = "https://south-plus.org/register.php";

        sb.append(Strings.t(ctx,
                "=== CHẨN ĐOÁN MẠNG ANDROID v",
                "=== ANDROID NETWORK DIAGNOSTICS v"))
                .append(AppConfig.APP_VERSION).append(" (").append(time).append(") ===\n");
        sb.append(Strings.t(ctx, "Mục tiêu: ", "Target: ")).append(firstUrl).append('\n');
        sb.append(Strings.t(ctx, "Mạng hiện tại: ", "Active network: ")).append(NetworkEngine.describeActiveNetwork(ctx)).append('\n');
        sb.append(Strings.t(ctx, "VPN đang bật: ", "VPN active: "))
                .append(NetworkEngine.isVpnActive(ctx) ? Strings.t(ctx, "CÓ", "YES") : Strings.t(ctx, "Không", "No")).append('\n');
        List<Network> nonVpn = NetworkEngine.getNonVpnNetworks(ctx);
        sb.append(Strings.t(ctx, "Mạng vật lý ngoài VPN: ", "Non-VPN physical networks: ")).append(nonVpn.size()).append('\n');
        sb.append(Strings.t(ctx, "Proxy riêng: ", "Custom proxy: "))
                .append(cfg.getProxy().isEmpty() ? Strings.t(ctx, "(Không dùng)", "(None)") : cfg.getProxy()).append('\n');
        sb.append("DoH + SNI: ").append(cfg.isUseDoH() ? Strings.t(ctx, "BẬT", "ON") : Strings.t(ctx, "Tắt", "Off"))
                .append(Strings.t(ctx, " | Dự phòng ngoài VPN: ", " | Non-VPN fallback: "))
                .append(cfg.isTryNonVpnFallback() ? Strings.t(ctx, "BẬT", "ON") : Strings.t(ctx, "Tắt", "Off"))
                .append("\n\n");

        URI uri;
        try {
            uri = new URI(firstUrl);
        } catch (Exception ex) {
            return sb.append(Strings.t(ctx, "URL không hợp lệ: ", "Invalid URL: ")).append(ex.getMessage()).toString();
        }

        // 1. System DNS
        try {
            InetAddress[] ips = InetAddress.getAllByName(uri.getHost());
            sb.append(Strings.t(ctx, "[1] DNS hệ thống: TỐT -> ", "[1] System DNS: OK -> "))
                    .append(ips.length > 0 ? ips[0].getHostAddress() : Strings.t(ctx, "trống", "empty")).append('\n');
        } catch (Exception ex) {
            sb.append(Strings.t(ctx, "[1] DNS hệ thống: LỖI -> ", "[1] System DNS: ERROR -> "))
                    .append(NetworkEngine.rootMessage(ex)).append('\n');
        }

        // 2. DoH
        InetAddress dohIp = null;
        try {
            dohIp = NetworkEngine.resolveViaDoH(uri.getHost(), null, () -> false);
            sb.append("[2] DoH (1.1.1.1/CF/Google/Quad9): ")
                    .append(dohIp != null
                            ? Strings.t(ctx, "TỐT -> ", "OK -> ") + dohIp.getHostAddress()
                            : Strings.t(ctx, "THẤT BẠI (tự lùi về DNS máy)", "FAILED (will fall back to system DNS)"))
                    .append('\n');
        } catch (Exception ex) {
            sb.append(Strings.t(ctx, "[2] DoH: LỖI -> ", "[2] DoH: ERROR -> ")).append(NetworkEngine.rootMessage(ex)).append('\n');
        }

        // 3. Raw DoH + TLS SNI
        if (dohIp != null) {
            try {
                long t0 = System.currentTimeMillis();
                Models.HttpFetchResult r = NetworkEngine.executeRawSniGet(uri, dohIp, null, true, () -> false);
                long ms = System.currentTimeMillis() - t0;
                sb.append(Strings.t(ctx, "[3] HTTP DoH+SNI: TỐT (HTTP ", "[3] HTTP DoH+SNI: OK (HTTP "))
                        .append(r.statusCode).append(", ").append(ms).append("ms, ")
                        .append(r.html.length()).append(Strings.t(ctx, " ký tự)\n    Tiêu đề: ", " chars)\n    Title: "))
                        .append(HtmlClassifier.extractTitle(HtmlClassifier.stripNonContentMarkup(r.html))).append('\n');
            } catch (Exception ex) {
                sb.append(Strings.t(ctx, "[3] HTTP DoH+SNI: LỖI -> ", "[3] HTTP DoH+SNI: ERROR -> "))
                        .append(NetworkEngine.rootMessage(ex)).append('\n');
            }
        }

        // 4. Active System Route
        try {
            long t0 = System.currentTimeMillis();
            Models.HttpFetchResult r = NetworkEngine.executeHttpUrlConnection(firstUrl, null, null, () -> false);
            long ms = System.currentTimeMillis() - t0;
            String mode = NetworkEngine.isVpnActive(ctx) ? "VPN" : Strings.t(ctx, "Trực tiếp", "Direct");
            sb.append(Strings.t(ctx, "[4] Tuyến mạng mặc định (", "[4] Default network route ("))
                    .append(mode).append(Strings.t(ctx, "): TỐT (", "): OK ("))
                    .append(ms).append(Strings.t(ctx, "ms) - Đường dẫn cuối: ", "ms) - Final URL: "))
                    .append(r.finalUrl).append('\n');
        } catch (Exception ex) {
            sb.append(Strings.t(ctx, "[4] Tuyến mạng mặc định: LỖI -> ", "[4] Default network route: ERROR -> "))
                    .append(NetworkEngine.rootMessage(ex)).append('\n');
        }

        // 5. Non-VPN physical bypass
        if (NetworkEngine.isVpnActive(ctx) && !nonVpn.isEmpty()) {
            try {
                long t0 = System.currentTimeMillis();
                Models.HttpFetchResult r = NetworkEngine.executeHttpUrlConnection(firstUrl, nonVpn.get(0), null, () -> false);
                long ms = System.currentTimeMillis() - t0;
                sb.append(Strings.t(ctx, "[5] Tuyến vật lý ngoài VPN: TỐT (", "[5] Non-VPN physical route: OK ("))
                        .append(ms).append("ms, ").append(r.html.length())
                        .append(Strings.t(ctx, " ký tự)\n", " chars)\n"));
            } catch (Exception ex) {
                sb.append(Strings.t(ctx, "[5] Tuyến vật lý ngoài VPN: LỖI -> ", "[5] Non-VPN physical route: ERROR -> "))
                        .append(NetworkEngine.rootMessage(ex)).append('\n');
            }
        }

        // 6. WebView Fallback
        if (cfg.isUseWebViewFallback()) {
            try {
                long t0 = System.currentTimeMillis();
                String html = NetworkEngine.fetchViaHeadlessWebView(ctx, firstUrl, 16000);
                long ms = System.currentTimeMillis() - t0;
                sb.append(Strings.t(ctx, "[6] WebView dự phòng: TỐT (", "[6] WebView fallback: OK ("))
                        .append(ms).append("ms, ").append(html.length())
                        .append(Strings.t(ctx, " ký tự)\n", " chars)\n"));
            } catch (Exception ex) {
                sb.append(Strings.t(ctx, "[6] WebView dự phòng: LỖI -> ", "[6] WebView fallback: ERROR -> "))
                        .append(NetworkEngine.rootMessage(ex)).append('\n');
            }
        }

        return sb.toString();
    }

    private static String stateLabel(Context ctx, Models.CheckState s) {
        if (s == Models.CheckState.OPEN) return Strings.t(ctx, "MỞ", "OPEN");
        if (s == Models.CheckState.CLOSED) return Strings.t(ctx, "ĐÓNG", "CLOSED");
        if (s == Models.CheckState.CHANGED) return Strings.t(ctx, "THAY ĐỔI", "CHANGED");
        if (s == Models.CheckState.ERROR) return Strings.t(ctx, "LỖI", "ERROR");
        return Strings.t(ctx, "CHỜ", "IDLE");
    }

    public static String runSelfTestSuite(Context ctx) {
        StringBuilder sb = new StringBuilder();
        String pass = Strings.t(ctx, "[ĐẠT] ", "[PASS] ");
        String fail = Strings.t(ctx, "[LỖI] ", "[FAIL] ");
        String info = Strings.t(ctx, "[THÔNG TIN] ", "[INFO] ");

        sb.append(Strings.t(ctx,
                "=== BỘ KIỂM THỬ ANDROID v",
                "=== ANDROID SELF-TEST SUITE v"))
                .append(AppConfig.APP_VERSION)
                .append(Strings.t(ctx, " (CHẾ ĐỘ IM LẶNG) ===\n", " (SILENT MODE) ===\n"));
        int passed = 0, total = 0;

        Models.CheckConfig cfg = new Models.CheckConfig();
        cfg.urls = new String[]{"https://south-plus.org/register.php"};
        cfg.openPattern = AppConfig.DEFAULT_OPEN_PATTERN;
        cfg.closedPattern = AppConfig.DEFAULT_CLOSED_PATTERN;
        cfg.siteMarkers = AppConfig.DEFAULT_SITE_MARKERS;

        // 01
        total++;
        if (HtmlClassifier.classify("<html><head><title>South Plus - phpwind</title></head><body><div>Member only knows — registration is currently closed.</div></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Sim").state == Models.CheckState.CLOSED) {
            passed++; sb.append(pass).append(Strings.t(ctx, "01: Trang đóng 'Member only knows' -> ĐÓNG\n", "01: Closed 'Member only knows' -> CLOSED\n"));
        } else sb.append(fail).append("01: Closed EN\n");

        // 02
        total++;
        if (HtmlClassifier.classify("<html><head><title>Level Plus</title></head><body><p>本站暂未开放注册，请稍后再试！</p></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Sim").state == Models.CheckState.CLOSED) {
            passed++; sb.append(pass).append(Strings.t(ctx, "02: Trang đóng tiếng Trung ngắn -> ĐÓNG\n", "02: Short Chinese closed page -> CLOSED\n"));
        } else sb.append(fail).append("02: Closed CN\n");

        // 03
        total++;
        if (HtmlClassifier.classify("<html><head><title>Cafe Free Wi-Fi</title></head><body><form><input name='voucher'/>Enter voucher code to continue.</form></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Sim").state == Models.CheckState.ERROR) {
            passed++; sb.append(pass).append(Strings.t(ctx, "03: Trang đăng nhập Wi-Fi lạ -> LỖI\n", "03: Wi-Fi captive portal -> ERROR\n"));
        } else sb.append(fail).append("03: Captive portal\n");

        // 04
        total++;
        Models.FetchOutcome c4 = HtmlClassifier.classify("<html><head><title>Just a moment...</title></head><body><div id='cf-browser-verification'>Checking your browser...</div></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Sim");
        if (c4.state == Models.CheckState.ERROR && c4.reason.contains("Cloudflare")) {
            passed++; sb.append(pass).append(Strings.t(ctx, "04: Trang thử thách Cloudflare -> LỖI (kích hoạt dự phòng)\n", "04: Cloudflare challenge -> ERROR (triggers fallback)\n"));
        } else sb.append(fail).append("04: Cloudflare challenge\n");

        // 05
        total++;
        Models.FetchOutcome c5 = HtmlClassifier.classify("<html><head><title>South Plus</title></head><body><div class='showmsg'>Mở đăng ký lúc 20:00 tối nay! Mã mời: <input name='invite'/></div></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Sim");
        if (c5.state == Models.CheckState.CHANGED && c5.bodySnippet.contains("20:00")) {
            passed++; sb.append(pass).append(Strings.t(ctx, "05: Trang đổi cấu trúc -> THAY ĐỔI + trích đoạn showmsg\n", "05: Layout changed -> CHANGED + showmsg snippet\n"));
        } else sb.append(fail).append("05: Changed\n");

        // 06
        total++;
        if (HtmlClassifier.classify("<html><head><title>South Plus - Register</title></head><body><form><input type='text' name='regname'/><input type='password' name='regpwd'/></form></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Sim").state == Models.CheckState.OPEN) {
            passed++; sb.append(pass).append(Strings.t(ctx, "06: Biểu mẫu đăng ký mở thật -> MỞ\n", "06: Real open registration form -> OPEN\n"));
        } else sb.append(fail).append("06: Open form\n");

        // 07
        total++;
        if (HtmlClassifier.classify("<html><head><title>South Plus</title></head><body><script>var a='regname';</script><!-- <input name='regname'> --><div>Member only knows — closed.</div></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Sim").state == Models.CheckState.CLOSED) {
            passed++; sb.append(pass).append(Strings.t(ctx, "07: Chặn báo giả từ mã <script>/chú thích -> ĐÓNG\n", "07: Blocks false OPEN from <script>/comment -> CLOSED\n"));
        } else sb.append(fail).append("07: Script/comment false positive\n");

        // 08
        total++;
        if (HtmlClassifier.classify("<html><head><title>South Plus</title></head><body><input type='hidden' name='regname'/><div>Member only knows — closed now.</div></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Sim").state == Models.CheckState.CLOSED) {
            passed++; sb.append(pass).append(Strings.t(ctx, "08: Chặn báo giả từ ô ẩn (hidden) -> ĐÓNG\n", "08: Blocks false OPEN from hidden input -> CLOSED\n"));
        } else sb.append(fail).append("08: Hidden input false positive\n");

        // 09
        total++;
        if (HtmlClassifier.classify("<html><head><title>South Plus - Register</title></head><body><script>window.__cf='challenge-platform';</script><form><input name='regname'/><input name='regemail'/></form></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Sim").state == Models.CheckState.OPEN) {
            passed++; sb.append(pass).append(Strings.t(ctx, "09: Trang MỞ có mã Cloudflare nhúng sẵn -> MỞ\n", "09: OPEN page with embedded CF script -> OPEN\n"));
        } else sb.append(fail).append("09: CF script on open page\n");

        // 10
        total++;
        boolean rejected = false;
        try { AppConfig.validateRegexSafe("regname|", "Test"); } catch (Exception ex) { rejected = true; }
        if (rejected) { passed++; sb.append(pass).append(Strings.t(ctx, "10: Chặn biểu thức regex lỗi 'regname|'\n", "10: Rejects invalid regex 'regname|'\n")); }
        else sb.append(fail).append("10: Regex validation\n");

        // 11
        total++;
        try {
            NetworkEngine.ProxySpec p1 = NetworkEngine.parseProxy("http://user:p%40ss@127.0.0.1:8080");
            NetworkEngine.ProxySpec p2 = NetworkEngine.parseProxy("socks5://127.0.0.1:1080");
            if ("user".equals(p1.user) && "p@ss".equals(p1.pass) && p2.type == java.net.Proxy.Type.SOCKS) {
                passed++; sb.append(pass).append(Strings.t(ctx, "11: Phân tích Proxy HTTP có mật khẩu & SOCKS5 đạt\n", "11: HTTP auth proxy & SOCKS5 parsing OK\n"));
            } else sb.append(fail).append("11: Proxy spec mismatch\n");
        } catch (Exception ex) { sb.append(fail).append("11: Proxy parse exception\n"); }

        // 12
        total++;
        String secret = "MatKhau@2026!";
        String enc = AppConfig.protectSecret(secret);
        String dec = AppConfig.unprotectSecret(enc);
        if (enc.startsWith("AKG:") && secret.equals(dec)) {
            passed++; sb.append(pass).append(Strings.t(ctx, "12: Mã hóa Android Keystore AES-GCM đạt\n", "12: Android Keystore AES-GCM roundtrip OK\n"));
        } else sb.append(fail).append("12: Keystore roundtrip\n");

        // 13
        total++;
        Calendar cTop = Calendar.getInstance(); cTop.set(2026, 11, 16, 14, 1, 0);
        Calendar cNight = Calendar.getInstance(); cNight.set(2026, 11, 16, 0, 30, 0);
        Calendar cMid = Calendar.getInstance(); cMid.set(2026, 11, 16, 14, 20, 0);
        if (AppConfig.isInTurboWindow(cTop, true, "19:55-23:05")
                && AppConfig.isInTurboWindow(cNight, true, "22:00-01:30")
                && !AppConfig.isInTurboWindow(cMid, true, "19:55-23:05")
                && AppConfig.parseGoldenRange("24:00-25:00") == null) {
            passed++; sb.append(pass).append(Strings.t(ctx, "13: Lịch giờ vàng & xuyên đêm đạt\n", "13: Golden window & overnight schedule OK\n"));
        } else sb.append(fail).append("13: Golden window\n");

        // 14
        total++;
        if (HtmlClassifier.hostMatchesCertPattern("bbs.level-plus.net", "*.level-plus.net")
                && !HtmlClassifier.hostMatchesCertPattern("a.b.level-plus.net", "*.level-plus.net")
                && !HtmlClassifier.hostMatchesCertPattern("evil.com", "*.level-plus.net")) {
            passed++; sb.append(pass).append(Strings.t(ctx, "14: Khớp chứng chỉ TLS ký tự đại diện RFC 6125 đạt\n", "14: Strict RFC 6125 TLS wildcard matching OK\n"));
        } else sb.append(fail).append("14: TLS wildcard\n");

        // 15
        total++;
        Charset gb = HtmlClassifier.resolveCharset("gb2312");
        byte[] gbBytes = "<meta charset='gb2312'>暂未开放注册".getBytes(gb != null ? gb : StandardCharsets.UTF_8);
        String d1 = HtmlClassifier.decodeHtmlBytes(gbBytes, "");
        String d2 = HtmlClassifier.decodeHtmlBytes("暂未开放注册".getBytes(StandardCharsets.UTF_8), "text/html; charset=utf8");
        if (d1.contains("暂未开放注册") && d2.contains("暂未开放注册")) {
            passed++; sb.append(pass).append(Strings.t(ctx, "15: Giải mã bảng mã GB2312/GB18030 & utf8 đạt\n", "15: Charset GB2312/GB18030 & utf8 alias OK\n"));
        } else sb.append(fail).append("15: Charset decode\n");

        // 16
        total++;
        byte[] chunked = "5\r\nHello\r\n6\r\n World\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        if ("Hello World".equals(new String(HtmlClassifier.decodeChunkedBody(chunked), StandardCharsets.US_ASCII))) {
            passed++; sb.append(pass).append(Strings.t(ctx, "16: Giải mã HTTP dạng chunked đạt\n", "16: HTTP chunked body decoding OK\n"));
        } else sb.append(fail).append("16: Chunked decode\n");

        // 17
        total++;
        String s1 = HtmlClassifier.normalizeForChangeSignature("South Plus | 12:34:56 | Online: 1520");
        String s2 = HtmlClassifier.normalizeForChangeSignature("South Plus | 12:35:09 | Online: 1589");
        if (s1.equals(s2)) {
            passed++; sb.append(pass).append(Strings.t(ctx, "17: Chuẩn hóa chữ ký đổi trang bỏ qua số/giờ vặt\n", "17: Change signature ignores ticking numbers/time\n"));
        } else sb.append(fail).append("17: Change signature\n");

        // 18
        total++;
        try {
            Models.CheckConfig realCfg = new AppConfig(ctx).buildValidatedConfig();
            Models.CheckBatchResult realBatch = NetworkEngine.checkAllUrls(ctx, realCfg, new AtomicBoolean(false));
            Models.FetchOutcome res = realBatch.chosen;
            passed++;
            sb.append(pass).append(Strings.t(ctx, "18: Kết nối thực tế -> ", "18: Live check -> "))
                    .append(stateLabel(ctx, res.state)).append(" | ")
                    .append(res.engineUsed).append(" | ").append(HtmlClassifier.shorten(res.reason, 60)).append('\n');
        } catch (Exception ex) {
            sb.append(info).append(Strings.t(ctx, "18: Lỗi thực tế: ", "18: Live error: ")).append(ex.getMessage()).append('\n');
        }

        return sb.append(Strings.t(ctx, "\n=== TỔNG KẾT: ĐẠT ", "\n=== SUMMARY: PASSED "))
                .append(passed).append("/").append(total)
                .append(Strings.t(ctx, " KỊCH BẢN ===", " CASES ===")).toString();
    }
}
