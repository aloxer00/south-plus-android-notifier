package com.southpluswatch;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class HtmlClassifier {
    private static final Pattern COMMENTS_PATTERN = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern SCRIPT_STYLE_PATTERN = Pattern.compile("<(script|style)[^>]*>.*?</\\1>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern INPUT_TAG_PATTERN = Pattern.compile("<input\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern HIDDEN_TYPE_PATTERN = Pattern.compile("\\btype\\s*=\\s*[\"']?\\s*hidden\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern REG_FIELD_NAME_PATTERN = Pattern.compile(
            "\\bname\\s*=\\s*[\"']?\\s*(regname|regpwd|regemail|regpwdrepeat)\\s*[\"']?(?=[\\s/>]|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_REFRESH_PATTERN = Pattern.compile("<meta[^>]+http-equiv\\s*=\\s*[\"']?refresh[\"']?[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_PATTERN = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HEAD_NOISE_PATTERN = Pattern.compile("<(head|noscript|nav|footer)[^>]*>.*?</\\1>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern MSG_BOX_PATTERN = Pattern.compile(
            "<(div|td)[^>]+(?:id|class)\\s*=\\s*[\"'][^\"']*(?:showmsg|f_one|t_msg|notice|main)[^\"']*[\"'][^>]*>(.*?)</\\1>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");
    private static final Pattern CONTENT_TYPE_CHARSET = Pattern.compile("charset\\s*=\\s*[\"']?([\\w\\-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_CHARSET = Pattern.compile("<meta[^>]+charset\\s*=\\s*[\"']?\\s*([\\w\\-]+)", Pattern.CASE_INSENSITIVE);

    private HtmlClassifier() {}

    public static Models.FetchOutcome classify(String html, String activeUrl, String finalUrl, Models.CheckConfig cfg, String engineUsed) {
        Models.FetchOutcome out = new Models.FetchOutcome();
        out.activeUrl = activeUrl == null ? "" : activeUrl;
        out.finalUrl = finalUrl == null ? out.activeUrl : finalUrl;
        out.engineUsed = engineUsed == null ? "" : engineUsed;

        if (html == null || html.trim().length() < 60) {
            out.state = Models.CheckState.ERROR;
            out.reason = "Nội dung phản hồi quá ngắn hoặc trống";
            return out;
        }

        String cleaned = stripNonContentMarkup(html);
        String title = extractTitle(cleaned);
        String snippet = extractBodySummary(cleaned);
        boolean metaRefresh = META_REFRESH_PATTERN.matcher(cleaned).find();

        out.title = title;
        out.bodySnippet = snippet;
        out.rawHtml = html;
        out.metaRefreshDetected = metaRefresh;

        boolean hasSiteIdentity = safeFind(cleaned, cfg.siteMarkers) || safeFind(title, cfg.siteMarkers);
        boolean usingDefaultOpen = AppConfig.DEFAULT_OPEN_PATTERN.equals(cfg.openPattern == null ? "" : cfg.openPattern.trim());
        boolean hasOpenForm = usingDefaultOpen
                ? hasVisibleRegistrationInput(cleaned)
                : (hasVisibleRegistrationInput(cleaned) || safeFind(cleaned, cfg.openPattern));

        // 1) Highest priority: verified site + real open form => OPEN (not blocked by embedded CF scripts)
        if (hasSiteIdentity && hasOpenForm) {
            out.state = Models.CheckState.OPEN;
            out.reason = "Phát hiện form đăng ký thật";
            return out;
        }

        // 2) Challenge / Cloudflare / ISP error pages => ERROR (triggers fallback route / WebView)
        if (isChallengeOrBlockPage(html, cleaned, title)) {
            out.state = Models.CheckState.ERROR;
            out.reason = "Bị chặn / Thử thách Cloudflare / Captive Portal (" + shorten(title, 35) + ")";
            return out;
        }

        // 3) Unknown page without site identity
        if (!hasSiteIdentity) {
            out.state = Models.CheckState.ERROR;
            out.reason = "Trang lạ không có dấu hiệu South Plus (Wi-Fi login / chặn ISP)";
            return out;
        }

        // 4) Closed registration text on verified site
        if (safeFind(cleaned, cfg.closedPattern)) {
            out.state = Models.CheckState.CLOSED;
            out.reason = "Thấy thông báo đóng đăng ký";
            return out;
        }

        // 5) Structure changed (invite code / announcement / notice page)
        out.state = Models.CheckState.CHANGED;
        out.reason = "Đúng trang South Plus nhưng không thấy form mở lẫn thông báo đóng"
                + (metaRefresh ? " (có meta-refresh)" : "");
        return out;
    }

    public static String stripNonContentMarkup(String html) {
        if (html == null || html.isEmpty()) return "";
        String s = COMMENTS_PATTERN.matcher(html).replaceAll(" ");
        s = SCRIPT_STYLE_PATTERN.matcher(s).replaceAll(" ");
        return s;
    }

    public static boolean hasVisibleRegistrationInput(String cleanedHtml) {
        Matcher m = INPUT_TAG_PATTERN.matcher(cleanedHtml);
        while (m.find()) {
            String tag = m.group();
            if (HIDDEN_TYPE_PATTERN.matcher(tag).find()) continue;
            if (REG_FIELD_NAME_PATTERN.matcher(tag).find()) return true;
        }
        return false;
    }

    public static boolean isChallengeOrBlockPage(String rawHtml, String cleanedHtml, String title) {
        String rawHead = rawHtml.length() > 12000 ? rawHtml.substring(0, 12000) : rawHtml;
        String rawLower = rawHead.toLowerCase(Locale.ROOT);
        String[] strongRaw = new String[]{
                "cf-browser-verification",
                "checking your browser before accessing",
                "enable javascript and cookies to continue",
                "main-frame-error",
                "chrome-error://",
                "cf-error-details"
        };
        for (String sig : strongRaw) {
            if (rawLower.contains(sig)) return true;
        }

        String visible = ((title == null ? "" : title) + "\n" + extractVisibleText(cleanedHtml, 700)).toLowerCase(Locale.ROOT);
        String[] textSignals = new String[]{
                "just a moment...",
                "attention required! | cloudflare",
                "sorry, you have been blocked",
                "err_name_not_resolved",
                "err_connection_",
                "err_proxy_",
                "err_timed_out",
                "502 bad gateway",
                "503 service temporarily unavailable",
                "504 gateway time-out",
                "403 forbidden",
                "truy cập bị chặn",
                "không thể truy cập trang web này"
        };
        for (String sig : textSignals) {
            if (visible.contains(sig)) return true;
        }
        return false;
    }

    public static String extractTitle(String html) {
        if (html == null) return "(không có tiêu đề)";
        Matcher m = TITLE_PATTERN.matcher(html);
        if (!m.find()) return "(không có tiêu đề)";
        return decodeHtmlEntities(m.group(1).replaceAll("\\s+", " ").trim());
    }

    public static String extractBodySummary(String cleanedHtml) {
        if (cleanedHtml == null) return "";
        Matcher m = MSG_BOX_PATTERN.matcher(cleanedHtml);
        if (m.find()) {
            String focused = extractVisibleText(m.group(2), 300);
            if (focused.length() >= 15) return focused;
        }
        return extractVisibleText(cleanedHtml, 300);
    }

    public static String extractVisibleText(String cleanedHtml, int max) {
        if (cleanedHtml == null) return "";
        String noHead = HEAD_NOISE_PATTERN.matcher(cleanedHtml).replaceAll(" ");
        String text = HTML_TAG_PATTERN.matcher(noHead).replaceAll(" ");
        text = decodeHtmlEntities(text).replaceAll("\\s+", " ").trim();
        return shorten(text, max);
    }

    public static String normalizeForChangeSignature(String input) {
        if (input == null) return "";
        String s = input.replaceAll("\\b\\d{1,2}:\\d{2}(:\\d{2})?\\b", "#:#");
        s = s.replaceAll("\\b\\d+\\b", "#");
        s = s.replaceAll("\\s+", " ").trim();
        return shorten(s, 260);
    }

    public static String decodeHtmlBytes(byte[] bytes, String contentType) {
        if (bytes == null || bytes.length == 0) return "";
        Charset cs = null;
        if (contentType != null && !contentType.isEmpty()) {
            Matcher m = CONTENT_TYPE_CHARSET.matcher(contentType);
            if (m.find()) cs = resolveCharset(m.group(1));
        }
        if (cs == null) {
            int n = Math.min(bytes.length, 4096);
            String head = new String(bytes, 0, n, StandardCharsets.US_ASCII);
            Matcher m2 = META_CHARSET.matcher(head);
            if (m2.find()) cs = resolveCharset(m2.group(1));
        }

        String text;
        if (cs == null) {
            try {
                CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT);
                text = dec.decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException ex) {
                Charset gb = resolveCharset("gb18030");
                text = new String(bytes, gb != null ? gb : StandardCharsets.UTF_8);
            }
        } else {
            text = new String(bytes, cs);
        }
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return text;
    }

    public static Charset resolveCharset(String name) {
        if (name == null || name.trim().isEmpty()) return null;
        String n = name.trim().toLowerCase(Locale.ROOT);
        if ("utf8".equals(n)) n = "utf-8";
        else if ("gb2312".equals(n) || "gbk".equals(n)) n = "gb18030";
        else if ("latin1".equals(n)) n = "iso-8859-1";
        try {
            return Charset.forName(n);
        } catch (Exception ex) {
            return null;
        }
    }

    public static byte[] decodeChunkedBody(byte[] input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int pos = 0;
        while (pos < input.length) {
            int crlf = -1;
            for (int i = pos; i < input.length - 1; i++) {
                if (input[i] == 13 && input[i + 1] == 10) {
                    crlf = i;
                    break;
                }
            }
            if (crlf < 0) break;
            String sizeLine = new String(input, pos, crlf - pos, StandardCharsets.US_ASCII).trim();
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi).trim();
            int chunkSize;
            try {
                chunkSize = Integer.parseInt(sizeLine, 16);
            } catch (NumberFormatException ex) {
                break;
            }
            if (chunkSize == 0) break;
            pos = crlf + 2;
            int avail = Math.min(chunkSize, input.length - pos);
            if (avail <= 0) break;
            out.write(input, pos, avail);
            pos += avail;
            if (pos + 1 < input.length && input[pos] == 13 && input[pos + 1] == 10) pos += 2;
        }
        return out.toByteArray();
    }

    public static boolean hostMatchesCertPattern(String host, String pattern) {
        if (host == null || pattern == null || host.isEmpty() || pattern.isEmpty()) return false;
        String h = stripTrailingDot(host.toLowerCase(Locale.ROOT));
        String p = stripTrailingDot(pattern.toLowerCase(Locale.ROOT));
        if (h.equals(p)) return true;
        if (p.startsWith("*.")) {
            String suffix = p.substring(1); // ".example.com"
            if (suffix.indexOf('.', 1) < 0) return false;
            if (h.endsWith(suffix) && h.length() > suffix.length()) {
                String label = h.substring(0, h.length() - suffix.length());
                return !label.isEmpty() && label.indexOf('.') < 0;
            }
        }
        return false;
    }

    private static String stripTrailingDot(String s) {
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    private static boolean safeFind(String text, String pattern) {
        if (text == null || pattern == null || pattern.trim().isEmpty()) return false;
        try {
            return Pattern.compile(pattern, Pattern.CASE_INSENSITIVE).matcher(text).find();
        } catch (Exception ex) {
            return false;
        }
    }

    public static String shorten(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return max <= 3 ? s.substring(0, Math.max(0, max)) : s.substring(0, max - 3) + "...";
    }

    public static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public static String stripHtmlTags(String s) {
        if (s == null) return "";
        return HTML_TAG_PATTERN.matcher(s).replaceAll("");
    }

    public static String decodeHtmlEntities(String s) {
        if (s == null) return "";
        return s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#x27;", "'");
    }
}
