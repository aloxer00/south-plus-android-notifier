package com.southpluswatch;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import javax.net.SocketFactory;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

public final class NetworkEngine {
    private static final int MAX_BODY_BYTES = 3 * 1024 * 1024;
    private static final Semaphore WEBVIEW_GATE = new Semaphore(1);
    private static final Pattern HTTP_STATUS_RX = Pattern.compile("^HTTP/\\d\\.\\d\\s+(\\d{3})");

    private static final String[] DOH_ENDPOINTS = new String[]{
            "https://1.1.1.1/dns-query?name=",
            "https://cloudflare-dns.com/dns-query?name=",
            "https://dns.google/resolve?name=",
            "https://dns.quad9.net:5053/dns-query?name="
    };

    private NetworkEngine() {}

    public static String describeActiveNetwork(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return Strings.t(ctx, "Không rõ", "Unknown");
            Network active = cm.getActiveNetwork();
            if (active == null) return Strings.t(ctx, "Mất mạng", "Offline");
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps == null) return Strings.t(ctx, "Mất mạng", "Offline");

            List<String> parts = new ArrayList<>();
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) parts.add("VPN");
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) parts.add("Wi-Fi");
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) parts.add(Strings.t(ctx, "Di động", "Mobile"));
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) parts.add("LAN");
            if (parts.isEmpty()) parts.add(Strings.t(ctx, "Khác", "Other"));

            boolean validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            return String.join(" • ", parts) + (validated ? "" : Strings.t(ctx, " (chưa xác thực)", " (unvalidated)"));
        } catch (Exception ex) {
            return Strings.t(ctx, "Không rõ", "Unknown");
        }
    }

    public static boolean isVpnActive(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network active = cm.getActiveNetwork();
            if (active == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
        } catch (Exception ex) {
            return false;
        }
    }

    public static List<Network> getNonVpnNetworks(Context ctx) {
        List<Network> list = new ArrayList<>();
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return list;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null) continue;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    list.add(n);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static String safeHost(String url) {
        try {
            String h = new URI(url).getHost();
            return h != null ? h : url;
        } catch (Exception ex) {
            return url == null ? "?" : url;
        }
    }

    public static Models.CheckBatchResult checkAllUrls(Context ctx, Models.CheckConfig cfg, AtomicBoolean cancelled) {
        Models.CheckBatchResult batch = new Models.CheckBatchResult();
        if (cfg.urls == null || cfg.urls.length == 0) {
            Models.FetchOutcome err = new Models.FetchOutcome();
            err.state = Models.CheckState.ERROR;
            err.reason = "Chưa cấu hình URL";
            err.engineUsed = "Validator";
            batch.chosen = err;
            return batch;
        }

        if (!cfg.checkAllMirrors || cfg.urls.length == 1) {
            return checkSequential(ctx, cfg, cancelled);
        }

        AtomicBoolean localCancel = new AtomicBoolean(false);
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, cfg.urls.length));
        List<Future<Models.FetchOutcome>> futures = new ArrayList<>();
        for (String u : cfg.urls) {
            final String url = u;
            futures.add(pool.submit(() -> fetchSingleNoThrow(ctx, url, cfg, () -> cancelled.get() || localCancel.get())));
        }

        List<String> errors = new ArrayList<>();
        Models.FetchOutcome best = null;
        boolean[] done = new boolean[futures.size()];
        int remaining = futures.size();

        try {
            while (remaining > 0 && !cancelled.get()) {
                boolean progressed = false;
                for (int i = 0; i < futures.size(); i++) {
                    if (done[i]) continue;
                    Future<Models.FetchOutcome> f = futures.get(i);
                    if (f.isDone()) {
                        done[i] = true;
                        remaining--;
                        progressed = true;
                        Models.FetchOutcome r = f.get();
                        batch.mirrors.add(toMirrorStatus(r));

                        if (r.state == Models.CheckState.OPEN) {
                            localCancel.set(true);
                            for (Future<Models.FetchOutcome> other : futures) {
                                other.cancel(true);
                            }
                            batch.chosen = r;
                            return batch;
                        }
                        if (r.state == Models.CheckState.ERROR) {
                            errors.add(safeHost(r.activeUrl) + ": " + r.reason);
                        } else if (best == null || r.state == Models.CheckState.CHANGED) {
                            best = r;
                        }
                    }
                }
                if (!progressed) {
                    Thread.sleep(50);
                }
            }
        } catch (Exception ex) {
            errors.add(ex.getMessage());
        } finally {
            localCancel.set(true);
            pool.shutdownNow();
        }

        if (best != null) {
            batch.chosen = best;
        } else {
            Models.FetchOutcome err = new Models.FetchOutcome();
            err.state = Models.CheckState.ERROR;
            err.reason = errors.isEmpty() ? "Đã hủy kiểm tra" : String.join(" | ", errors);
            err.engineUsed = "Multi-Mirror";
            batch.chosen = err;
        }
        return batch;
    }

    private static Models.CheckBatchResult checkSequential(Context ctx, Models.CheckConfig cfg, AtomicBoolean cancelled) {
        Models.CheckBatchResult batch = new Models.CheckBatchResult();
        List<String> errors = new ArrayList<>();
        Models.FetchOutcome best = null;

        for (String url : cfg.urls) {
            if (cancelled.get()) break;
            Models.FetchOutcome r = fetchSingleNoThrow(ctx, url, cfg, cancelled::get);
            batch.mirrors.add(toMirrorStatus(r));
            if (r.state == Models.CheckState.OPEN) {
                batch.chosen = r;
                return batch;
            }
            if (r.state != Models.CheckState.ERROR) {
                if (!cfg.checkAllMirrors) {
                    batch.chosen = r;
                    return batch;
                }
                if (best == null || r.state == Models.CheckState.CHANGED) {
                    best = r;
                }
            } else {
                errors.add(safeHost(url) + ": " + r.reason);
            }
        }

        if (best != null) {
            batch.chosen = best;
        } else {
            Models.FetchOutcome err = new Models.FetchOutcome();
            err.state = Models.CheckState.ERROR;
            err.reason = String.join(" | ", errors);
            err.engineUsed = "Multi-Mirror";
            batch.chosen = err;
        }
        return batch;
    }

    private static Models.MirrorStatus toMirrorStatus(Models.FetchOutcome r) {
        Models.MirrorStatus m = new Models.MirrorStatus();
        m.url = r.bestUrl();
        m.host = safeHost(r.activeUrl);
        m.state = r.state;
        m.elapsedMs = r.elapsedMs;
        m.engineUsed = r.engineUsed;
        m.reason = r.reason;
        return m;
    }

    interface CancelCheck {
        boolean isCancelled();
    }

    public static Models.FetchOutcome fetchSingleNoThrow(Context ctx, String url, Models.CheckConfig cfg, CancelCheck cancel) {
        long start = System.currentTimeMillis();
        try {
            Models.FetchOutcome r = fetchSingleWithLadder(ctx, url, cfg, cancel);
            r.elapsedMs = System.currentTimeMillis() - start;
            return r;
        } catch (Exception ex) {
            Models.FetchOutcome err = new Models.FetchOutcome();
            err.state = Models.CheckState.ERROR;
            err.activeUrl = url;
            err.finalUrl = url;
            err.reason = rootMessage(ex);
            err.engineUsed = "HTTP";
            err.elapsedMs = System.currentTimeMillis() - start;
            return err;
        }
    }

    private static Models.FetchOutcome fetchSingleWithLadder(Context ctx, String url, Models.CheckConfig cfg, CancelCheck cancel) throws Exception {
        String lastErr = null;
        Models.FetchOutcome lastClassified = null;
        URI uri = new URI(url);
        boolean hasProxy = cfg.proxy != null && !cfg.proxy.trim().isEmpty();

        // Route 1: Custom Proxy (HTTP or SOCKS5)
        if (hasProxy) {
            try {
                ProxySpec spec = parseProxy(cfg.proxy);
                Models.HttpFetchResult res = executeHttpUrlConnection(url, null, spec, cancel);
                Models.FetchOutcome out = HtmlClassifier.classify(res.html, url, res.finalUrl, cfg, "Proxy(" + spec.type.name() + ")");
                if (out.state != Models.CheckState.ERROR) return out;
                lastClassified = out;
                lastErr = out.reason;
            } catch (Exception ex) {
                lastErr = "Proxy: " + rootMessage(ex);
            }
        }

        // Route 2: Active Network (VPN / Wi-Fi / 4G) + Multi-provider DoH with real TLS SNI
        if (!hasProxy && cfg.useDoH && !cancel.isCancelled()) {
            InetAddress dohIp = resolveViaDoH(uri.getHost(), null, cancel);
            if (dohIp != null) {
                try {
                    Models.HttpFetchResult res = executeRawSniGet(uri, dohIp, null, true, cancel);
                    Models.FetchOutcome out = HtmlClassifier.classify(res.html, url, res.finalUrl, cfg, "DoH+SNI(" + dohIp.getHostAddress() + ")");
                    if (out.state != Models.CheckState.ERROR) return out;
                    lastClassified = out;
                    lastErr = out.reason;
                } catch (Exception ex) {
                    lastErr = "DoH: " + rootMessage(ex);
                }
            }
        }

        // Route 3: Active Network (VPN / Wi-Fi / 4G) with System DNS
        if (!hasProxy && !cancel.isCancelled()) {
            try {
                String tag = isVpnActive(ctx) ? "VPN+SysDNS" : "SysDNS";
                Models.HttpFetchResult res = executeHttpUrlConnection(url, null, null, cancel);
                Models.FetchOutcome out = HtmlClassifier.classify(res.html, url, res.finalUrl, cfg, tag);
                if (out.state != Models.CheckState.ERROR) return out;
                lastClassified = out;
                lastErr = out.reason;
            } catch (Exception ex) {
                lastErr = (lastErr == null ? "" : lastErr + " -> ") + "SysDNS: " + rootMessage(ex);
            }
        }

        // Route 4: Underlying Non-VPN Physical Network Bypass (if VPN is active & failed!)
        if (!hasProxy && cfg.tryNonVpnFallback && isVpnActive(ctx) && !cancel.isCancelled()) {
            for (Network net : getNonVpnNetworks(ctx)) {
                if (cancel.isCancelled()) break;
                try {
                    if (cfg.useDoH) {
                        InetAddress ip = resolveViaDoH(uri.getHost(), net, cancel);
                        if (ip != null) {
                            Models.HttpFetchResult res = executeRawSniGet(uri, ip, net, true, cancel);
                            Models.FetchOutcome out = HtmlClassifier.classify(res.html, url, res.finalUrl, cfg, "NoVPN+DoH");
                            if (out.state != Models.CheckState.ERROR) return out;
                            lastClassified = out;
                            lastErr = out.reason;
                        }
                    }
                    Models.HttpFetchResult res = executeHttpUrlConnection(url, net, null, cancel);
                    Models.FetchOutcome out = HtmlClassifier.classify(res.html, url, res.finalUrl, cfg, "NoVPN+SysDNS");
                    if (out.state != Models.CheckState.ERROR) return out;
                    lastClassified = out;
                    lastErr = out.reason;
                } catch (Exception ex) {
                    lastErr = (lastErr == null ? "" : lastErr + " -> ") + "NoVPN: " + rootMessage(ex);
                }
            }
        }

        // Route 5: Off-screen Android WebView fallback (for JS-rendered pages / Cloudflare soft pages)
        if (cfg.useWebViewFallback && !cancel.isCancelled() && ctx != null) {
            try {
                String html = fetchViaHeadlessWebView(ctx, url, 18000);
                Models.FetchOutcome out = HtmlClassifier.classify(html, url, url, cfg, "WebView");
                if (out.state != Models.CheckState.ERROR) return out;
                lastClassified = out;
                lastErr = "WebView: " + out.reason;
            } catch (Exception ex) {
                lastErr = (lastErr == null ? "" : lastErr + " -> ") + "WebView: " + rootMessage(ex);
            }
        }

        if (lastClassified != null) return lastClassified;

        Models.FetchOutcome err = new Models.FetchOutcome();
        err.state = Models.CheckState.ERROR;
        err.activeUrl = url;
        err.finalUrl = url;
        err.reason = lastErr == null ? "Không tải được trang qua mọi tuyến mạng" : lastErr;
        err.engineUsed = "Multi-Route";
        return err;
    }

    public static final class ProxySpec {
        public Proxy.Type type;
        public String host;
        public int port;
        public String user;
        public String pass;

        public Proxy toJavaProxy() {
            return new Proxy(type, new InetSocketAddress(host, port));
        }

        public String basicAuthHeader() {
            if (user == null || user.isEmpty()) return null;
            String raw = user + ":" + (pass == null ? "" : pass);
            return "Basic " + Base64.encodeToString(raw.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }
    }

    public static ProxySpec parseProxy(String proxyStr) throws Exception {
        String s = proxyStr.trim();
        if (!s.contains("://")) s = "http://" + s;
        URI u = new URI(s);
        String scheme = u.getScheme() == null ? "http" : u.getScheme().toLowerCase(Locale.ROOT);
        ProxySpec spec = new ProxySpec();
        spec.type = scheme.startsWith("socks") ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
        spec.host = u.getHost();
        spec.port = u.getPort() > 0 ? u.getPort() : (spec.type == Proxy.Type.SOCKS ? 1080 : 8080);
        if (spec.host == null || spec.host.isEmpty()) {
            throw new Exception("Định dạng Proxy không hợp lệ: " + proxyStr);
        }
        String ui = u.getRawUserInfo();
        if (ui != null && !ui.isEmpty()) {
            String[] kv = ui.split(":", 2);
            spec.user = URLDecoder.decode(kv[0], "UTF-8");
            spec.pass = kv.length > 1 ? URLDecoder.decode(kv[1], "UTF-8") : "";
        }
        return spec;
    }

    public static Models.HttpFetchResult executeHttpUrlConnection(String urlStr, Network boundNetwork, ProxySpec proxySpec, CancelCheck cancel) throws Exception {
        String currentUrl = urlStr;
        for (int redirect = 0; redirect <= 5; redirect++) {
            if (cancel != null && cancel.isCancelled()) throw new Exception("Đã hủy");
            URL url = new URL(currentUrl);
            HttpURLConnection conn;
            if (boundNetwork != null) {
                conn = (HttpURLConnection) boundNetwork.openConnection(url);
            } else if (proxySpec != null) {
                conn = (HttpURLConnection) url.openConnection(proxySpec.toJavaProxy());
            } else {
                conn = (HttpURLConnection) url.openConnection();
            }

            conn.setRequestMethod("GET");
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", AppConfig.MODERN_USER_AGENT);
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7,vi;q=0.6");
            conn.setRequestProperty("Accept-Encoding", "gzip, deflate");
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("Connection", "close");
            if (proxySpec != null && proxySpec.type == Proxy.Type.HTTP) {
                String auth = proxySpec.basicAuthHeader();
                if (auth != null) conn.setRequestProperty("Proxy-Authorization", auth);
            }

            try {
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    if (loc != null && !loc.isEmpty()) {
                        currentUrl = new URL(url, loc).toString();
                        continue;
                    }
                }
                InputStream rawStream = (code >= 400) ? conn.getErrorStream() : conn.getInputStream();
                byte[] bytes = readLimited(wrapDecompression(rawStream, conn.getContentEncoding()), MAX_BODY_BYTES, cancel);
                String html = HtmlClassifier.decodeHtmlBytes(bytes, conn.getContentType());
                if (code >= 400) {
                    if (html.toLowerCase(Locale.ROOT).contains("cf-browser-verification")
                            || html.toLowerCase(Locale.ROOT).contains("just a moment...")) {
                        throw new Exception("Cloudflare JS challenge (HTTP " + code + ")");
                    }
                    throw new Exception("HTTP " + code);
                }
                Models.HttpFetchResult r = new Models.HttpFetchResult();
                r.html = html;
                r.finalUrl = conn.getURL() != null ? conn.getURL().toString() : currentUrl;
                r.statusCode = code;
                return r;
            } finally {
                conn.disconnect();
            }
        }
        throw new Exception("Chuyển hướng quá 5 lần");
    }

    // Raw socket + SSLSocket with genuine TLS SNI (supports DoH IP override & strict RFC 6125 cert check)
    public static Models.HttpFetchResult executeRawSniGet(URI startUri, InetAddress initialIp, Network boundNetwork, boolean useDoHForRedirects, CancelCheck cancel) throws Exception {
        URI currentUri = startUri;
        InetAddress currentIp = initialIp;

        for (int redirect = 0; redirect <= 5; redirect++) {
            if (cancel != null && cancel.isCancelled()) throw new Exception("Đã hủy");
            if (currentIp == null) {
                if (useDoHForRedirects) {
                    currentIp = resolveViaDoH(currentUri.getHost(), boundNetwork, cancel);
                }
                if (currentIp == null) {
                    return executeHttpUrlConnection(currentUri.toString(), boundNetwork, null, cancel);
                }
            }

            boolean isHttps = "https".equalsIgnoreCase(currentUri.getScheme());
            int port = currentUri.getPort() > 0 ? currentUri.getPort() : (isHttps ? 443 : 80);
            SocketFactory sf = boundNetwork != null ? boundNetwork.getSocketFactory() : SocketFactory.getDefault();

            try (Socket rawSocket = sf.createSocket()) {
                rawSocket.setSoTimeout(12000);
                rawSocket.connect(new InetSocketAddress(currentIp, port), 10000);

                Socket ioSocket = rawSocket;
                SSLSocket sslSocket = null;
                if (isHttps) {
                    SSLSocketFactory sslFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                    sslSocket = (SSLSocket) sslFactory.createSocket(rawSocket, currentUri.getHost(), port, true);
                    sslSocket.setSoTimeout(12000);

                    SSLParameters params = sslSocket.getSSLParameters();
                    params.setServerNames(Collections.singletonList(new SNIHostName(currentUri.getHost())));
                    sslSocket.setSSLParameters(params);
                    sslSocket.startHandshake();

                    verifyTlsHostname(currentUri.getHost(), sslSocket.getSession());
                    ioSocket = sslSocket;
                }

                try {
                    String hostHeader = (currentUri.getPort() > 0 && currentUri.getPort() != (isHttps ? 443 : 80))
                            ? (currentUri.getHost() + ":" + currentUri.getPort())
                            : currentUri.getHost();
                    String path = currentUri.getRawPath();
                    if (path == null || path.isEmpty()) path = "/";
                    if (currentUri.getRawQuery() != null && !currentUri.getRawQuery().isEmpty()) {
                        path = path + "?" + currentUri.getRawQuery();
                    }

                    String req = "GET " + path + " HTTP/1.1\r\n"
                            + "Host: " + hostHeader + "\r\n"
                            + "User-Agent: " + AppConfig.MODERN_USER_AGENT + "\r\n"
                            + "Accept: text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8\r\n"
                            + "Accept-Language: zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7,vi;q=0.6\r\n"
                            + "Accept-Encoding: gzip, deflate\r\n"
                            + "Cache-Control: no-cache\r\n"
                            + "Connection: close\r\n\r\n";

                    OutputStream out = ioSocket.getOutputStream();
                    out.write(req.getBytes(StandardCharsets.US_ASCII));
                    out.flush();

                    byte[] all = readLimited(ioSocket.getInputStream(), MAX_BODY_BYTES + 65536, cancel);
                    int headerEnd = findHeaderEnd(all);
                    if (headerEnd < 0) throw new Exception("Phản hồi HTTP không hợp lệ");

                    String headerBlock = new String(all, 0, headerEnd, StandardCharsets.US_ASCII);
                    String[] lines = headerBlock.split("\r\n");
                    int code = parseStatusCode(lines.length > 0 ? lines[0] : "");
                    Map<String, String> headers = new HashMap<>();
                    for (int i = 1; i < lines.length; i++) {
                        int c = lines[i].indexOf(':');
                        if (c > 0) {
                            String k = lines[i].substring(0, c).trim().toLowerCase(Locale.ROOT);
                            String v = lines[i].substring(c + 1).trim();
                            headers.putIfAbsent(k, v);
                        }
                    }

                    if (code >= 300 && code < 400 && headers.containsKey("location")) {
                        URI next = currentUri.resolve(headers.get("location"));
                        currentIp = next.getHost().equalsIgnoreCase(currentUri.getHost()) ? currentIp : null;
                        currentUri = next;
                        continue;
                    }

                    int bodyStart = headerEnd + 4;
                    int bodyLen = Math.max(0, all.length - bodyStart);
                    byte[] body = new byte[bodyLen];
                    System.arraycopy(all, bodyStart, body, 0, bodyLen);

                    String te = headers.getOrDefault("transfer-encoding", "");
                    if (te.toLowerCase(Locale.ROOT).contains("chunked")) {
                        body = HtmlClassifier.decodeChunkedBody(body);
                    }

                    String ce = headers.getOrDefault("content-encoding", "");
                    body = decompressBody(body, ce, cancel);

                    String html = HtmlClassifier.decodeHtmlBytes(body, headers.getOrDefault("content-type", ""));
                    if (code >= 400) {
                        if (html.toLowerCase(Locale.ROOT).contains("cf-browser-verification")
                                || html.toLowerCase(Locale.ROOT).contains("just a moment...")) {
                            throw new Exception("Cloudflare JS challenge (HTTP " + code + ")");
                        }
                        throw new Exception("HTTP " + code);
                    }

                    Models.HttpFetchResult r = new Models.HttpFetchResult();
                    r.html = html;
                    r.finalUrl = currentUri.toString();
                    r.statusCode = code;
                    return r;
                } finally {
                    if (sslSocket != null) {
                        try { sslSocket.close(); } catch (Exception ignored) {}
                    }
                }
            }
        }
        throw new Exception("Chuyển hướng quá 5 lần");
    }

    private static void verifyTlsHostname(String expectedHost, SSLSession session) throws Exception {
        HostnameVerifier hv = HttpsURLConnection.getDefaultHostnameVerifier();
        if (hv != null && hv.verify(expectedHost, session)) return;

        Certificate[] certs = session.getPeerCertificates();
        if (certs != null && certs.length > 0 && certs[0] instanceof X509Certificate) {
            X509Certificate x509 = (X509Certificate) certs[0];
            Collection<List<?>> sans = x509.getSubjectAlternativeNames();
            if (sans != null) {
                for (List<?> item : sans) {
                    if (item.size() >= 2 && Integer.valueOf(2).equals(item.get(0))) {
                        String dns = String.valueOf(item.get(1));
                        if (HtmlClassifier.hostMatchesCertPattern(expectedHost, dns)) return;
                    }
                }
            }
        }
        throw new Exception("Chứng chỉ TLS không khớp tên miền " + expectedHost);
    }

    public static InetAddress resolveViaDoH(String host, Network boundNetwork, CancelCheck cancel) {
        if (host == null || host.isEmpty()) return null;
        if (isIpLiteral(host)) {
            try { return InetAddress.getByName(host); } catch (Exception ignored) { return null; }
        }
        String encoded;
        try { encoded = URLEncoder.encode(host, "UTF-8"); } catch (Exception ex) { return null; }

        for (String base : DOH_ENDPOINTS) {
            if (cancel != null && cancel.isCancelled()) return null;
            HttpURLConnection conn = null;
            try {
                URL url = new URL(base + encoded + "&type=A");
                conn = (HttpURLConnection) (boundNetwork != null ? boundNetwork.openConnection(url) : url.openConnection());
                conn.setRequestMethod("GET");
                conn.setRequestProperty("Accept", "application/dns-json");
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(4000);
                conn.setUseCaches(false);
                if (conn.getResponseCode() != 200) continue;

                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                JSONObject root = new JSONObject(sb.toString());
                JSONArray answers = root.optJSONArray("Answer");
                if (answers != null) {
                    for (int i = 0; i < answers.length(); i++) {
                        JSONObject rec = answers.optJSONObject(i);
                        if (rec != null && rec.optInt("type") == 1) {
                            String ipStr = rec.optString("data", "").trim();
                            if (!ipStr.isEmpty() && !ipStr.equals("0.0.0.0") && !ipStr.equals("127.0.0.1")) {
                                return InetAddress.getByName(ipStr);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    private static boolean isIpLiteral(String host) {
        return host.matches("^\\d{1,3}(\\.\\d{1,3}){3}$") || host.contains(":");
    }

    private static byte[] decompressBody(byte[] body, String contentEncoding, CancelCheck cancel) throws Exception {
        if (contentEncoding == null || contentEncoding.isEmpty()) return body;
        String ce = contentEncoding.toLowerCase(Locale.ROOT);
        if (ce.contains("gzip")) {
            return readLimited(new GZIPInputStream(new ByteArrayInputStream(body)), MAX_BODY_BYTES, cancel);
        }
        if (ce.contains("deflate")) {
            try {
                return readLimited(new InflaterInputStream(new ByteArrayInputStream(body), new Inflater(true)), MAX_BODY_BYTES, cancel);
            } catch (Exception ex) {
                return readLimited(new InflaterInputStream(new ByteArrayInputStream(body), new Inflater(false)), MAX_BODY_BYTES, cancel);
            }
        }
        return body;
    }

    private static InputStream wrapDecompression(InputStream is, String contentEncoding) throws Exception {
        if (is == null) return null;
        if (contentEncoding == null) return is;
        String ce = contentEncoding.toLowerCase(Locale.ROOT);
        if (ce.contains("gzip")) return new GZIPInputStream(is);
        if (ce.contains("deflate")) return new InflaterInputStream(is, new Inflater(true));
        return is;
    }

    private static byte[] readLimited(InputStream is, int maxBytes, CancelCheck cancel) throws Exception {
        if (is == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) != -1) {
            if (cancel != null && cancel.isCancelled()) throw new Exception("Đã hủy");
            out.write(buf, 0, n);
            if (out.size() >= maxBytes) break;
        }
        return out.toByteArray();
    }

    private static int findHeaderEnd(byte[] data) {
        for (int i = 0; i <= data.length - 4; i++) {
            if (data[i] == 13 && data[i + 1] == 10 && data[i + 2] == 13 && data[i + 3] == 10) return i;
        }
        return -1;
    }

    private static int parseStatusCode(String line) {
        Matcher m = HTTP_STATUS_RX.matcher(line == null ? "" : line);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    @SuppressLint("SetJavaScriptEnabled")
    public static String fetchViaHeadlessWebView(Context ctx, String url, long timeoutMs) throws Exception {
        if (!WEBVIEW_GATE.tryAcquire(2, TimeUnit.SECONDS)) {
            throw new Exception("WebView đang bận");
        }
        try {
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<String> htmlRef = new AtomicReference<>("");
            AtomicReference<String> errRef = new AtomicReference<>(null);
            AtomicReference<WebView> wvRef = new AtomicReference<>(null);
            Handler main = new Handler(Looper.getMainLooper());

            main.post(() -> {
                try {
                    WebView wv = new WebView(ctx.getApplicationContext());
                    wvRef.set(wv);
                    WebSettings ws = wv.getSettings();
                    ws.setJavaScriptEnabled(true);
                    ws.setDomStorageEnabled(true);
                    ws.setBlockNetworkImage(true);
                    ws.setLoadsImagesAutomatically(false);
                    ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
                    ws.setUserAgentString(AppConfig.MODERN_USER_AGENT);

                    wv.setWebViewClient(new WebViewClient() {
                        @Override
                        public void onPageFinished(WebView view, String loadedUrl) {
                            main.postDelayed(() -> {
                                try {
                                    view.evaluateJavascript(
                                            "(function(){return document.documentElement.outerHTML;})()",
                                            value -> {
                                                htmlRef.set(unescapeJsString(value));
                                                done.countDown();
                                            });
                                } catch (Exception ex) {
                                    errRef.set(ex.getMessage());
                                    done.countDown();
                                }
                            }, 2500);
                        }
                    });
                    wv.loadUrl(url);
                } catch (Exception ex) {
                    errRef.set(ex.getMessage());
                    done.countDown();
                }
            });

            boolean finished = done.await(timeoutMs, TimeUnit.MILLISECONDS);
            main.post(() -> {
                WebView wv = wvRef.get();
                if (wv != null) {
                    try {
                        wv.stopLoading();
                        wv.destroy();
                    } catch (Exception ignored) {}
                }
            });
            if (!finished) throw new Exception("WebView quá hạn " + (timeoutMs / 1000) + "s");
            if (errRef.get() != null) throw new Exception(errRef.get());
            return htmlRef.get();
        } finally {
            WEBVIEW_GATE.release();
        }
    }

    private static String unescapeJsString(String jsVal) {
        if (jsVal == null || "null".equals(jsVal)) return "";
        try {
            JSONArray arr = new JSONArray("[" + jsVal + "]");
            return arr.getString(0);
        } catch (Exception ex) {
            return jsVal;
        }
    }

    public static String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null) cur = cur.getCause();
        String msg = cur.getMessage();
        return (msg == null || msg.trim().isEmpty()) ? cur.getClass().getSimpleName() : msg;
    }
}
