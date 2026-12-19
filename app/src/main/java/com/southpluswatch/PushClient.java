package com.southpluswatch;

import android.content.Context;
import android.net.Network;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PushClient {
    private static final String PREF_QUEUE_KEY = "push_retry_queue_v1";
    private static final ExecutorService PUSH_POOL = Executors.newSingleThreadExecutor();
    private static final Object QUEUE_LOCK = new Object();

    private PushClient() {}

    public static void sendAsync(Context ctx, String htmlMessage, boolean enqueueOnFail) {
        Context appCtx = ctx.getApplicationContext();
        PUSH_POOL.execute(() -> {
            AppConfig cfg = new AppConfig(appCtx);
            String token = cfg.getTgToken();
            String chatId = cfg.getTgChatId();
            String webhook = cfg.getWebhook();
            String proxy = cfg.getProxy();

            boolean tgOk = true;
            if (!token.isEmpty() && !chatId.isEmpty()) {
                try {
                    sendTelegram(appCtx, token, chatId, htmlMessage, proxy);
                } catch (Exception ex) {
                    tgOk = false;
                    LogStore.log(appCtx, "LỖI", Strings.t(appCtx, "Gửi Telegram lỗi: ", "Telegram send error: ") + NetworkEngine.rootMessage(ex));
                }
            }

            boolean hookOk = true;
            if (!webhook.isEmpty()) {
                try {
                    sendWebhook(appCtx, webhook, HtmlClassifier.stripHtmlTags(htmlMessage), proxy);
                } catch (Exception ex) {
                    hookOk = false;
                    LogStore.log(appCtx, "LỖI", Strings.t(appCtx, "Gửi Webhook lỗi: ", "Webhook send error: ") + NetworkEngine.rootMessage(ex));
                }
            }

            if (enqueueOnFail && (!tgOk || !hookOk)) {
                enqueue(appCtx, htmlMessage);
            }
        });
    }

    // Retry any queued alerts immediately when network/VPN recovers!
    public static void flushQueueAsync(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        PUSH_POOL.execute(() -> {
            JSONArray q = loadQueue(appCtx);
            if (q.length() == 0) return;

            AppConfig cfg = new AppConfig(appCtx);
            String token = cfg.getTgToken();
            String chatId = cfg.getTgChatId();
            String webhook = cfg.getWebhook();
            String proxy = cfg.getProxy();
            JSONArray remaining = new JSONArray();

            for (int i = 0; i < q.length(); i++) {
                JSONObject item = q.optJSONObject(i);
                if (item == null) continue;
                String msg = item.optString("msg", "");
                int tries = item.optInt("tries", 0);
                if (msg.isEmpty() || tries >= 12) continue;

                boolean delivered = true;
                if (!token.isEmpty() && !chatId.isEmpty()) {
                    try { sendTelegram(appCtx, token, chatId, msg + "\n<i>" + Strings.t(appCtx, "(Gửi bù từ hàng đợi ngoại tuyến)", "(Sent from offline retry queue)") + "</i>", proxy); }
                    catch (Exception ex) { delivered = false; }
                }
                if (delivered && !webhook.isEmpty()) {
                    try { sendWebhook(appCtx, webhook, HtmlClassifier.stripHtmlTags(msg) + Strings.t(appCtx, " (gửi bù)", " (queued retry)"), proxy); }
                    catch (Exception ex) { delivered = false; }
                }

                if (!delivered) {
                    try {
                        item.put("tries", tries + 1);
                        remaining.put(item);
                    } catch (Exception ignored) {}
                } else {
                    LogStore.log(appCtx, "INFO", Strings.t(appCtx, "Đã gửi bù 1 thông báo Telegram/Webhook từ hàng đợi.", "Delivered 1 queued Telegram/Webhook alert."));
                }
            }
            saveQueue(appCtx, remaining);
        });
    }

    public static void sendTelegram(Context ctx, String token, String chatId, String htmlText, String proxyStr) throws Exception {
        String apiUrl = "https://api.telegram.org/bot" + token + "/sendMessage";
        JSONObject htmlBody = new JSONObject();
        htmlBody.put("chat_id", chatId);
        htmlBody.put("text", htmlText);
        htmlBody.put("parse_mode", "HTML");
        htmlBody.put("disable_web_page_preview", true);

        JSONObject plainBody = new JSONObject();
        plainBody.put("chat_id", chatId);
        plainBody.put("text", HtmlClassifier.decodeHtmlEntities(HtmlClassifier.stripHtmlTags(htmlText)));
        plainBody.put("disable_web_page_preview", true);

        postJsonMultiRoute(ctx, apiUrl, htmlBody.toString(), plainBody.toString(), proxyStr);
    }

    public static void sendWebhook(Context ctx, String webhookUrl, String plainText, String proxyStr) throws Exception {
        JSONObject body = new JSONObject();
        body.put("content", plainText);
        body.put("text", plainText);
        postJsonMultiRoute(ctx, webhookUrl, body.toString(), null, proxyStr);
    }

    private static void postJsonMultiRoute(Context ctx, String url, String jsonBody, String plainFallback, String proxyStr) throws Exception {
        Exception last = null;
        NetworkEngine.ProxySpec proxySpec = null;
        if (proxyStr != null && !proxyStr.trim().isEmpty()) {
            try { proxySpec = NetworkEngine.parseProxy(proxyStr); } catch (Exception ignored) {}
        }
        List<Network> nonVpn = NetworkEngine.getNonVpnNetworks(ctx);

        for (int attempt = 0; attempt < 2; attempt++) {
            // Route A: Custom Proxy
            if (proxySpec != null) {
                try { postJson(url, jsonBody, null, proxySpec); return; }
                catch (Exception ex) { last = handlePushErr(ex, url, plainFallback, null, proxySpec); if (last == null) return; }
            }
            // Route B: Active network (VPN / Wi-Fi / 4G)
            try { postJson(url, jsonBody, null, null); return; }
            catch (Exception ex) { last = handlePushErr(ex, url, plainFallback, null, null); if (last == null) return; }

            // Route C: Direct non-VPN underlying networks (if VPN drops or blocks Telegram!)
            for (Network n : nonVpn) {
                try { postJson(url, jsonBody, n, null); return; }
                catch (Exception ex) { last = handlePushErr(ex, url, plainFallback, n, null); if (last == null) return; }
            }
            Thread.sleep(1000L * (attempt + 1));
        }
        throw last != null ? last : new Exception("Không gửi được thông báo qua mọi tuyến mạng");
    }

    private static Exception handlePushErr(Exception ex, String url, String plainFallback, Network net, NetworkEngine.ProxySpec proxy) throws Exception {
        String m = ex.getMessage() == null ? "" : ex.getMessage();
        if (m.startsWith("HTTP 400") && plainFallback != null) {
            postJson(url, plainFallback, net, proxy);
            return null;
        }
        if (m.startsWith("HTTP 401") || m.startsWith("HTTP 403") || m.startsWith("HTTP 404")) {
            throw ex;
        }
        return ex;
    }

    private static void postJson(String urlStr, String jsonBody, Network boundNetwork, NetworkEngine.ProxySpec proxySpec) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn;
        if (boundNetwork != null) {
            conn = (HttpURLConnection) boundNetwork.openConnection(url);
        } else if (proxySpec != null) {
            conn = (HttpURLConnection) url.openConnection(proxySpec.toJavaProxy());
        } else {
            conn = (HttpURLConnection) url.openConnection();
        }

        byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Connection", "close");
        if (proxySpec != null && proxySpec.type == java.net.Proxy.Type.HTTP) {
            String auth = proxySpec.basicAuthHeader();
            if (auth != null) conn.setRequestProperty("Proxy-Authorization", auth);
        }

        try {
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int code = conn.getResponseCode();
            if (code >= 300) {
                String body = "";
                try {
                    InputStream es = conn.getErrorStream();
                    if (es != null) {
                        try (BufferedReader br = new BufferedReader(new InputStreamReader(es, StandardCharsets.UTF_8))) {
                            StringBuilder sb = new StringBuilder();
                            String line;
                            while ((line = br.readLine()) != null) sb.append(line);
                            body = sb.toString();
                        }
                    }
                } catch (Exception ignored) {}
                throw new Exception("HTTP " + code + ": " + HtmlClassifier.shorten(body, 140));
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void enqueue(Context ctx, String htmlMessage) {
        synchronized (QUEUE_LOCK) {
            JSONArray q = loadQueue(ctx);
            while (q.length() >= 15) {
                JSONArray trimmed = new JSONArray();
                for (int i = 1; i < q.length(); i++) trimmed.put(q.opt(i));
                q = trimmed;
            }
            try {
                JSONObject item = new JSONObject();
                item.put("msg", htmlMessage);
                item.put("tries", 1);
                q.put(item);
                saveQueue(ctx, q);
                LogStore.log(ctx, "INFO", Strings.t(ctx, "Đã đưa thông báo vào hàng đợi gửi bù khi có mạng.", "Queued alert for retry when back online."));
            } catch (Exception ignored) {}
        }
    }

    private static JSONArray loadQueue(Context ctx) {
        synchronized (QUEUE_LOCK) {
            try {
                String raw = new AppConfig(ctx).raw().getString(PREF_QUEUE_KEY, "[]");
                return new JSONArray(raw);
            } catch (Exception ex) {
                return new JSONArray();
            }
        }
    }

    private static void saveQueue(Context ctx, JSONArray q) {
        synchronized (QUEUE_LOCK) {
            new AppConfig(ctx).raw().edit().putString(PREF_QUEUE_KEY, q.toString()).apply();
        }
    }
}
