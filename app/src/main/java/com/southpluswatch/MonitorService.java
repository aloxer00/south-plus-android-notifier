package com.southpluswatch;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MonitorService extends Service {
    public static final String ACTION_START = "com.southpluswatch.START";
    public static final String ACTION_STOP = "com.southpluswatch.STOP";
    public static final String ACTION_CHECK_NOW = "com.southpluswatch.CHECK_NOW";
    public static final String ACTION_ALARM_TICK = "com.southpluswatch.ALARM_TICK";
    public static final String ACTION_REFRESH_LANG = "com.southpluswatch.REFRESH_LANG";

    private static final int ALARM_REQ_CODE = 5501;
    private static final Random RNG = new Random();

    // Shared observable state for MainActivity
    public static final class LiveState {
        public volatile boolean running = false;
        public volatile boolean busy = false;
        public volatile Models.CheckState state = Models.CheckState.IDLE;
        public volatile String title = "Sẵn sàng";
        public volatile String subtitle = "Bấm Bắt đầu để theo dõi";
        public volatile String lastEngine = "Chưa chạy";
        public volatile String lastUrl = "https://south-plus.org/register.php";
        public volatile String activeNetwork = "Đang dò...";
        public volatile long totalChecks = 0;
        public volatile long successChecks = 0;
        public volatile long totalLatencyMs = 0;
        public volatile int consecutiveErrors = 0;
        public volatile long nextCheckAtMs = 0;
        public volatile int lastWaitSec = 60;
        public volatile List<Models.MirrorStatus> mirrors = new ArrayList<>();
    }

    public static final LiveState LIVE = new LiveState();
    public interface StateListener { void onStateChanged(); }
    private static volatile StateListener listener;
    public static void setListener(StateListener l) { listener = l; }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private ConnectivityManager.NetworkCallback networkCallback;
    private PowerManager.WakeLock continuousWakeLock;

    private boolean isOpen = false;
    private boolean autoOpenedForOpen = false;
    private boolean changedAlerted = false;
    private String lastChangedSig = "";
    private long lastAlertAtMs = 0;
    private long lastNetworkEventAtMs = 0;

    public static void startMonitoring(Context ctx) {
        Intent i = new Intent(ctx, MonitorService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    public static void stopMonitoring(Context ctx) {
        Intent i = new Intent(ctx, MonitorService.class).setAction(ACTION_STOP);
        ctx.startService(i);
    }

    public static void triggerCheckNow(Context ctx) {
        Intent i = new Intent(ctx, MonitorService.class).setAction(ACTION_CHECK_NOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    public static void refreshLanguage(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        LIVE.activeNetwork = NetworkEngine.describeActiveNetwork(appCtx);
        if (LIVE.busy) {
            LIVE.title = Strings.t(appCtx, "Đang kiểm tra...", "Checking...");
            LIVE.subtitle = Strings.t(appCtx, "Đang quét các máy chủ dự phòng song song", "Scanning mirrors in parallel");
        } else if (LIVE.state == Models.CheckState.IDLE) {
            LIVE.title = LIVE.running
                    ? Strings.t(appCtx, "Đang theo dõi", "Monitoring")
                    : Strings.t(appCtx, "Sẵn sàng", "Ready");
            LIVE.subtitle = LIVE.running
                    ? Strings.t(appCtx, "Chuẩn bị kiểm tra...", "Preparing check...")
                    : Strings.t(appCtx, "Bấm Bắt đầu để theo dõi", "Tap Start to begin monitoring");
        } else if (LIVE.state == Models.CheckState.OPEN) {
            LIVE.title = Strings.t(appCtx, "ĐANG MỞ ĐĂNG KÝ!", "REGISTRATION OPEN!");
        } else if (LIVE.state == Models.CheckState.CLOSED) {
            LIVE.title = Strings.t(appCtx, "Chưa mở đăng ký", "Registration closed");
            LIVE.subtitle = Strings.t(appCtx, "Kiểm tra lại sau ", "Next check in ") + LIVE.lastWaitSec + "s • " + LIVE.lastEngine;
        } else if (LIVE.state == Models.CheckState.CHANGED) {
            LIVE.title = Strings.t(appCtx, "TRANG ĐÃ THAY ĐỔI!", "PAGE CHANGED!");
        } else if (LIVE.state == Models.CheckState.ERROR) {
            LIVE.title = Strings.t(appCtx, "Lỗi kiểm tra (lần " + LIVE.consecutiveErrors + ")", "Check error (#" + LIVE.consecutiveErrors + ")");
        }
        if (LIVE.running) {
            NotificationManager nm = (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(AlertManager.NOTIF_MONITOR_ID,
                        AlertManager.buildMonitorNotification(appCtx, LIVE.title, LIVE.subtitle, true));
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        AlertManager.ensureChannels(this);
        LogStore.ensureLoaded(this);
        registerNetworkWatcher();
        LIVE.activeNetwork = NetworkEngine.describeActiveNetwork(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        AppConfig cfg = new AppConfig(this);

        if (ACTION_STOP.equals(action)) {
            LIVE.running = false;
            cfg.setMonitoringEnabled(false);
            cancelled.set(true);
            cancelNextAlarm();
            releaseContinuousWakeLock();
            LIVE.state = Models.CheckState.IDLE;
            LIVE.title = Strings.t(this, "Đã tạm dừng", "Paused");
            LIVE.subtitle = Strings.t(this, "Bấm Bắt đầu để tiếp tục theo dõi", "Tap Start to resume monitoring");
            LIVE.nextCheckAtMs = 0;
            LogStore.log(this, "INFO", Strings.t(this, "Người dùng đã tạm dừng theo dõi.", "Monitoring paused by user."));
            notifyUi();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }

        // Start/ensure foreground immediately so Android never kills the service
        Notification notif = AlertManager.buildMonitorNotification(this,
                LIVE.title, LIVE.subtitle, true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(AlertManager.NOTIF_MONITOR_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(AlertManager.NOTIF_MONITOR_ID, notif);
        }

        if (ACTION_START.equals(action)) {
            boolean wasRunning = LIVE.running;
            LIVE.running = true;
            cfg.setMonitoringEnabled(true);
            cancelled.set(false);
            updateContinuousWakeLock(cfg.isKeepWakeLock());
            if (!wasRunning) {
                LogStore.log(this, "INFO", Strings.t(this, "Bắt đầu theo dõi nền (", "Started background monitoring (")
                        + NetworkEngine.describeActiveNetwork(this) + ").");
            }
            notifyUi();
            runCheckAsync(false);
        } else if (ACTION_REFRESH_LANG.equals(action)) {
            refreshLanguage(this);
            notifyUi();
        } else if (ACTION_CHECK_NOW.equals(action) || ACTION_ALARM_TICK.equals(action)) {
            if (ACTION_ALARM_TICK.equals(action) && !cfg.isMonitoringEnabled()) {
                stopSelf();
                return START_NOT_STICKY;
            }
            if (ACTION_ALARM_TICK.equals(action)) {
                LIVE.running = true;
            }
            cancelled.set(false);
            updateContinuousWakeLock(cfg.isKeepWakeLock());
            runCheckAsync(ACTION_CHECK_NOW.equals(action));
        }

        return START_STICKY;
    }

    private void runCheckAsync(boolean manual) {
        if (LIVE.busy) return;
        LIVE.busy = true;
        LIVE.title = Strings.t(this, "Đang kiểm tra...", "Checking...");
        LIVE.subtitle = Strings.t(this, "Đang quét các mirror song song", "Scanning mirrors in parallel");
        LIVE.activeNetwork = NetworkEngine.describeActiveNetwork(this);
        updateMonitorNotification();
        notifyUi();

        worker.execute(() -> {
            PowerManager.WakeLock tempWl = acquireTempWakeLock();
            try {
                // Always try delivering any queued offline Telegram/Webhook alerts first
                PushClient.flushQueueAsync(this);

                AppConfig cfg = new AppConfig(this);
                Models.CheckConfig checkCfg = cfg.buildValidatedConfig();
                if (!containsUrl(checkCfg.urls, LIVE.lastUrl)) {
                    LIVE.lastUrl = checkCfg.urls[0];
                }

                long sw = System.currentTimeMillis();
                Models.CheckBatchResult batch = NetworkEngine.checkAllUrls(this, checkCfg, cancelled);
                Models.FetchOutcome outcome = batch.chosen;
                outcome.elapsedMs = System.currentTimeMillis() - sw;
                LIVE.mirrors = new ArrayList<>(batch.mirrors);

                LIVE.totalChecks++;
                if (outcome.state != Models.CheckState.ERROR) {
                    LIVE.successChecks++;
                    LIVE.totalLatencyMs += outcome.elapsedMs;
                }
                if (outcome.engineUsed != null && !outcome.engineUsed.isEmpty()) {
                    LIVE.lastEngine = outcome.engineUsed;
                }

                int nextWait = computeNextDelaySeconds(cfg, outcome.state);
                LIVE.lastWaitSec = nextWait;
                LIVE.nextCheckAtMs = LIVE.running ? (System.currentTimeMillis() + nextWait * 1000L) : 0;

                applyOutcome(cfg, outcome, nextWait);
                if (LIVE.running) {
                    scheduleNextAlarm(nextWait);
                }
            } catch (Exception ex) {
                LIVE.consecutiveErrors++;
                String reason = NetworkEngine.rootMessage(ex);
                LIVE.state = Models.CheckState.ERROR;
                LIVE.title = "Lỗi cấu hình / kiểm tra (lần " + LIVE.consecutiveErrors + ")";
                LIVE.subtitle = reason;
                LogStore.log(this, "LỖI", reason);
                int nextWait = 30;
                LIVE.lastWaitSec = nextWait;
                LIVE.nextCheckAtMs = LIVE.running ? (System.currentTimeMillis() + nextWait * 1000L) : 0;
                if (LIVE.running) scheduleNextAlarm(nextWait);
            } finally {
                LIVE.busy = false;
                if (tempWl != null && tempWl.isHeld()) {
                    try { tempWl.release(); } catch (Exception ignored) {}
                }
                updateMonitorNotification();
                notifyUi();
            }
        });
    }

    private void applyOutcome(AppConfig cfg, Models.FetchOutcome out, int nextWaitSec) {
        LIVE.state = out.state;
        String url = out.bestUrl();
        if (url != null && !url.isEmpty() && out.state != Models.CheckState.ERROR) {
            LIVE.lastUrl = url;
        }

        if (out.state == Models.CheckState.OPEN) {
            LIVE.consecutiveErrors = 0;
            changedAlerted = false;
            lastChangedSig = "";
            boolean firstOpen = !isOpen;
            isOpen = true;

            if (firstOpen) {
                LogStore.saveHtmlSnapshot(this, "OPEN", out);
            }
            LogStore.log(this, "MỞ", Strings.t(this, "TRANG ĐANG MỞ ĐĂNG KÝ! (", "REGISTRATION IS OPEN! (") + url + " | " + out.engineUsed + " | " + out.elapsedMs + "ms)");
            LIVE.title = Strings.t(this, "ĐANG MỞ ĐĂNG KÝ!", "REGISTRATION OPEN!");
            LIVE.subtitle = url + " • " + out.title;

            long now = System.currentTimeMillis();
            if (firstOpen || (now - lastAlertAtMs) >= cfg.getAlertRepeatSeconds() * 1000L) {
                lastAlertAtMs = now;
                AlertManager.triggerOpenAlert(this, url, out.title, out.bodySnippet, firstOpen);
                if (firstOpen && cfg.isAutoOpenBrowser() && !autoOpenedForOpen) {
                    autoOpenedForOpen = true;
                    try {
                        Intent browse = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(browse);
                    } catch (Exception ignored) {}
                }
            }
        } else if (out.state == Models.CheckState.CLOSED) {
            boolean recovered = LIVE.consecutiveErrors >= 3;
            LIVE.consecutiveErrors = 0;
            isOpen = false;
            autoOpenedForOpen = false;
            changedAlerted = false;
            lastChangedSig = "";

            if (recovered) {
                LogStore.log(this, "INFO", Strings.t(this, "Kết nối đã phục hồi (", "Connection recovered (") + out.engineUsed + ").");
            }
            LogStore.log(this, "ĐÓNG", Strings.t(this, "Chưa mở (", "Closed (") + out.engineUsed + " | " + out.elapsedMs + "ms | " + NetworkEngine.safeHost(url) + ")");
            LIVE.title = Strings.t(this, "Chưa mở đăng ký", "Registration closed");
            LIVE.subtitle = Strings.t(this, "Kiểm tra lại sau ", "Next check in ") + nextWaitSec + "s • " + out.engineUsed;
        } else if (out.state == Models.CheckState.CHANGED) {
            LIVE.consecutiveErrors = 0;
            String sig = HtmlClassifier.normalizeForChangeSignature((out.title == null ? "" : out.title) + "|" + (out.bodySnippet == null ? "" : out.bodySnippet));
            boolean isNew = !changedAlerted || !sig.equals(lastChangedSig);
            long now = System.currentTimeMillis();
            boolean repeatDue = (now - lastAlertAtMs) >= Math.max(60, cfg.getAlertRepeatSeconds()) * 1000L;

            LogStore.log(this, "ĐỔI", Strings.t(this, "Trang đã thay đổi (", "Page changed (") + url + " | " + HtmlClassifier.shorten(out.bodySnippet, 80) + ")");
            LIVE.title = Strings.t(this, "TRANG ĐÃ THAY ĐỔI!", "PAGE CHANGED!");
            LIVE.subtitle = HtmlClassifier.shorten(out.bodySnippet, 90);

            if (isNew || repeatDue) {
                changedAlerted = true;
                lastChangedSig = sig;
                lastAlertAtMs = now;
                if (isNew) LogStore.saveHtmlSnapshot(this, "CHANGED", out);
                AlertManager.triggerChangedAlert(this, url, out.title, out.bodySnippet);
            }
        } else {
            LIVE.consecutiveErrors++;
            LogStore.log(this, "LỖI", Strings.t(this, "Lỗi lần ", "Error #") + LIVE.consecutiveErrors + ": " + out.reason);
            LIVE.title = Strings.t(this, "Lỗi kiểm tra (lần " + LIVE.consecutiveErrors + ")", "Check error (#" + LIVE.consecutiveErrors + ")");
            LIVE.subtitle = HtmlClassifier.shorten(out.reason, 90);

            if (LIVE.consecutiveErrors == 3 || (LIVE.consecutiveErrors > 3 && (LIVE.consecutiveErrors - 3) % 10 == 0)) {
                AlertManager.triggerErrorWarning(this, LIVE.consecutiveErrors, out.reason);
            }
        }
    }

    private int computeNextDelaySeconds(AppConfig cfg, Models.CheckState state) {
        int base = cfg.getIntervalSeconds();
        if (state == Models.CheckState.ERROR) {
            return LIVE.consecutiveErrors <= 2 ? Math.min(15, base) : Math.min(Math.max(30, base), 60);
        }
        if (state == Models.CheckState.CHANGED) {
            return Math.min(20, base);
        }
        if (AppConfig.isInTurboWindow(Calendar.getInstance(), cfg.isTurboHour(), cfg.getGoldenWindow())) {
            return Math.min(15, base);
        }
        int jitter = Math.max(1, (int) (base * 0.15));
        int delta = RNG.nextInt(jitter * 2 + 1) - jitter;
        return Math.max(10, base + delta);
    }

    private void scheduleNextAlarm(int delaySeconds) {
        AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(this, AlarmReceiver.class).setAction(AlarmReceiver.ACTION_WAKE_TICK);
        PendingIntent pi = PendingIntent.getBroadcast(this, ALARM_REQ_CODE, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        long triggerAt = System.currentTimeMillis() + Math.max(10, delaySeconds) * 1000L;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        } catch (SecurityException ex) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
        }
    }

    private void cancelNextAlarm() {
        AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(this, AlarmReceiver.class).setAction(AlarmReceiver.ACTION_WAKE_TICK);
        PendingIntent pi = PendingIntent.getBroadcast(this, ALARM_REQ_CODE, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
    }

    private void registerNetworkWatcher() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                onNetworkEvent("Có mạng mới");
            }

            @Override
            public void onLost(Network network) {
                LIVE.activeNetwork = NetworkEngine.describeActiveNetwork(MonitorService.this);
                notifyUi();
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    onNetworkEvent("Trạng thái VPN thay đổi");
                } else {
                    LIVE.activeNetwork = NetworkEngine.describeActiveNetwork(MonitorService.this);
                }
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties linkProperties) {
                onNetworkEvent("DNS / tuyến mạng thay đổi");
            }
        };

        try {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            cm.registerNetworkCallback(req, networkCallback);
        } catch (Exception ignored) {}
    }

    private void onNetworkEvent(String label) {
        LIVE.activeNetwork = NetworkEngine.describeActiveNetwork(this);
        PushClient.flushQueueAsync(this);
        if (!LIVE.running) {
            notifyUi();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastNetworkEventAtMs < 6000L) return;
        lastNetworkEventAtMs = now;
        LogStore.log(this, "INFO", label + " (" + LIVE.activeNetwork + ") — kiểm tra lại sau 3s.");
        scheduleNextAlarm(3);
        notifyUi();
    }

    private PowerManager.WakeLock acquireTempWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm == null) return null;
            PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SouthPlusWatch:CheckLock");
            wl.acquire(60_000L);
            return wl;
        } catch (Exception ex) {
            return null;
        }
    }

    private void updateContinuousWakeLock(boolean enable) {
        if (enable) {
            if (continuousWakeLock == null) {
                try {
                    PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        continuousWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SouthPlusWatch:KeepAlive");
                        continuousWakeLock.acquire();
                    }
                } catch (Exception ignored) {}
            }
        } else {
            releaseContinuousWakeLock();
        }
    }

    private void releaseContinuousWakeLock() {
        if (continuousWakeLock != null) {
            try {
                if (continuousWakeLock.isHeld()) continuousWakeLock.release();
            } catch (Exception ignored) {}
            continuousWakeLock = null;
        }
    }

    private void updateMonitorNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(AlertManager.NOTIF_MONITOR_ID,
                    AlertManager.buildMonitorNotification(this, LIVE.title, LIVE.subtitle, LIVE.running));
        }
    }

    private void notifyUi() {
        StateListener l = listener;
        if (l != null) {
            mainHandler.post(l::onStateChanged);
        }
    }

    private static boolean containsUrl(String[] arr, String target) {
        if (arr == null || target == null) return false;
        for (String u : arr) {
            if (u.equalsIgnoreCase(target)) return true;
        }
        return false;
    }

    @Override
    public void onDestroy() {
        releaseContinuousWakeLock();
        if (networkCallback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {}
        }
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
