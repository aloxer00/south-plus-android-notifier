package com.southpluswatch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

import androidx.core.app.NotificationCompat;

public final class AlertManager {
    public static final String CH_MONITOR = "spw_monitor_v2";
    public static final String CH_ALARM_VIB = "spw_alarm_vib_v2";
    public static final String CH_ALARM_NOVIB = "spw_alarm_novib_v2";
    public static final String CH_CHANGED_VIB = "spw_changed_vib_v2";
    public static final String CH_CHANGED_NOVIB = "spw_changed_novib_v2";
    public static final String CH_ERROR = "spw_error_v2";

    public static final int NOTIF_MONITOR_ID = 1001;
    public static final int NOTIF_ALERT_ID = 2001;
    public static final int NOTIF_ERROR_ID = 3001;

    private static Ringtone activeRingtone;
    private static Vibrator activeVibrator;
    private static VibratorManager activeVibratorManager;
    private static Handler alarmHandler;
    private static Runnable vibratePulseTask;
    private static volatile boolean alarmLoopRunning = false;
    private static final Object AUDIO_LOCK = new Object();

    private AlertManager() {}

    public static void ensureChannels(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        NotificationChannel monitor = new NotificationChannel(
                CH_MONITOR,
                Strings.t(ctx, "Trạng thái theo dõi nền", "Background Monitoring Status"),
                NotificationManager.IMPORTANCE_LOW);
        monitor.setDescription(Strings.t(ctx,
                "Thông báo cố định để giữ dịch vụ theo dõi chạy nền bền bỉ.",
                "Persistent notification keeping the background monitor alive."));
        monitor.setShowBadge(false);
        monitor.enableVibration(false);
        nm.createNotificationChannel(monitor);

        Uri alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (alarmSound == null) alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        AudioAttributes alarmAttrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();

        // Alarm channel WITH vibration
        NotificationChannel alarmVib = new NotificationChannel(
                CH_ALARM_VIB,
                Strings.t(ctx, "BÁO ĐỘNG MỞ ĐĂNG KÝ (Rung)", "REGISTRATION OPEN ALARM (Vibrate)"),
                NotificationManager.IMPORTANCE_HIGH);
        alarmVib.setDescription(Strings.t(ctx,
                "Báo động khẩn cấp vượt chế độ Không làm phiền khi South Plus mở đăng ký.",
                "Emergency DND-bypass alarm when registration opens."));
        alarmVib.enableVibration(true);
        alarmVib.setVibrationPattern(new long[]{0, 500, 250, 500});
        alarmVib.enableLights(true);
        alarmVib.setLightColor(Color.GREEN);
        alarmVib.setBypassDnd(true);
        alarmVib.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        alarmVib.setSound(alarmSound, alarmAttrs);
        nm.createNotificationChannel(alarmVib);

        // Alarm channel WITHOUT vibration
        NotificationChannel alarmNoVib = new NotificationChannel(
                CH_ALARM_NOVIB,
                Strings.t(ctx, "BÁO ĐỘNG MỞ ĐĂNG KÝ (Không rung)", "REGISTRATION OPEN ALARM (No Vibrate)"),
                NotificationManager.IMPORTANCE_HIGH);
        alarmNoVib.setDescription(Strings.t(ctx,
                "Báo động khẩn cấp chỉ chuông/thông báo, tắt rung hoàn toàn.",
                "Emergency alarm without vibration."));
        alarmNoVib.enableVibration(false);
        alarmNoVib.setVibrationPattern(null);
        alarmNoVib.enableLights(true);
        alarmNoVib.setLightColor(Color.GREEN);
        alarmNoVib.setBypassDnd(true);
        alarmNoVib.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        alarmNoVib.setSound(alarmSound, alarmAttrs);
        nm.createNotificationChannel(alarmNoVib);

        // Changed channel WITH vibration
        NotificationChannel changedVib = new NotificationChannel(
                CH_CHANGED_VIB,
                Strings.t(ctx, "Cảnh báo trang thay đổi (Rung)", "Page Changed Alert (Vibrate)"),
                NotificationManager.IMPORTANCE_HIGH);
        changedVib.enableVibration(true);
        changedVib.setBypassDnd(true);
        changedVib.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(changedVib);

        // Changed channel WITHOUT vibration
        NotificationChannel changedNoVib = new NotificationChannel(
                CH_CHANGED_NOVIB,
                Strings.t(ctx, "Cảnh báo trang thay đổi (Không rung)", "Page Changed Alert (No Vibrate)"),
                NotificationManager.IMPORTANCE_HIGH);
        changedNoVib.enableVibration(false);
        changedNoVib.setVibrationPattern(null);
        changedNoVib.setBypassDnd(true);
        changedNoVib.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(changedNoVib);

        NotificationChannel error = new NotificationChannel(
                CH_ERROR,
                Strings.t(ctx, "Cảnh báo mất kết nối", "Connection Error Alerts"),
                NotificationManager.IMPORTANCE_DEFAULT);
        error.setDescription(Strings.t(ctx,
                "Nhắc kiểm tra VPN / DNS / mạng khi lỗi 3 lần liên tiếp.",
                "Reminds to check VPN / DNS / network after 3 consecutive errors."));
        nm.createNotificationChannel(error);
    }

    public static Notification buildMonitorNotification(Context ctx, String title, String subtitle, boolean running) {
        ensureChannels(ctx);
        Intent openIntent = new Intent(ctx, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(ctx, 1, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent checkNow = new Intent(ctx, AlarmReceiver.class).setAction(AlarmReceiver.ACTION_CHECK_NOW);
        PendingIntent checkPi = PendingIntent.getBroadcast(ctx, 2, checkNow,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent toggle = new Intent(ctx, AlarmReceiver.class).setAction(running ? AlarmReceiver.ACTION_STOP_MONITOR : AlarmReceiver.ACTION_START_MONITOR);
        PendingIntent togglePi = PendingIntent.getBroadcast(ctx, 3, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(ctx, CH_MONITOR)
                .setSmallIcon(R.drawable.ic_stat_watch)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setContentIntent(openPi)
                .setOngoing(running)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(0, Strings.t(ctx, "Kiểm tra ngay", "Check Now"), checkPi)
                .addAction(0, running ? Strings.t(ctx, "Tạm dừng", "Pause") : Strings.t(ctx, "Tiếp tục", "Resume"), togglePi)
                .build();
    }

    public static void triggerOpenAlert(Context ctx, String url, String title, String snippet, boolean firstOpen) {
        ensureChannels(ctx);
        AppConfig cfg = new AppConfig(ctx);

        if (cfg.isTgOnOpen()) {
            String msg = "🟢 <b>" + Strings.t(ctx, "SOUTH PLUS ĐANG MỞ ĐĂNG KÝ!", "SOUTH PLUS REGISTRATION IS OPEN!") + "</b>\n"
                    + "🔗 Link: " + HtmlClassifier.escapeHtml(url) + "\n"
                    + "📄 " + Strings.t(ctx, "Tiêu đề: ", "Title: ") + HtmlClassifier.escapeHtml(title) + "\n"
                    + "📝 " + Strings.t(ctx, "Trích đoạn: ", "Snippet: ") + HtmlClassifier.escapeHtml(HtmlClassifier.shorten(snippet, 220)) + "\n"
                    + "🌐 " + Strings.t(ctx, "Mạng: ", "Network: ") + HtmlClassifier.escapeHtml(NetworkEngine.describeActiveNetwork(ctx));
            PushClient.sendAsync(ctx, msg, true);
        }

        if (firstOpen && cfg.isAutoCopyUser() && !cfg.getRegUser().isEmpty()) {
            copyToClipboard(ctx, "Username", cfg.getRegUser());
        }

        boolean vib = cfg.isVibrateEnabled();
        startAlarmSound(ctx, cfg.isContinuousAlarm(), vib);

        String ch = vib ? CH_ALARM_VIB : CH_ALARM_NOVIB;
        showEmergencyNotification(ctx, ch, NOTIF_ALERT_ID,
                Strings.t(ctx, "SOUTH PLUS ĐANG MỞ ĐĂNG KÝ!", "SOUTH PLUS REGISTRATION OPEN!"),
                title + "\n" + HtmlClassifier.shorten(snippet, 160),
                url, Color.parseColor("#059669"), cfg.isFullScreenAlert(), vib);
    }

    public static void triggerChangedAlert(Context ctx, String url, String title, String snippet) {
        ensureChannels(ctx);
        AppConfig cfg = new AppConfig(ctx);

        if (cfg.isTgOnOpen()) {
            String msg = "🟠 <b>" + Strings.t(ctx, "CẢNH BÁO: TRANG SOUTH PLUS ĐÃ THAY ĐỔI!", "ALERT: SOUTH PLUS PAGE CHANGED!") + "</b>\n"
                    + "🔗 Link: " + HtmlClassifier.escapeHtml(url) + "\n"
                    + "📄 " + Strings.t(ctx, "Tiêu đề: ", "Title: ") + HtmlClassifier.escapeHtml(title) + "\n"
                    + "📝 " + Strings.t(ctx, "Nội dung: ", "Content: ") + HtmlClassifier.escapeHtml(HtmlClassifier.shorten(snippet, 260));
            PushClient.sendAsync(ctx, msg, true);
        }

        boolean vib = cfg.isVibrateEnabled();
        startAlarmSound(ctx, false, vib);

        String ch = vib ? CH_CHANGED_VIB : CH_CHANGED_NOVIB;
        showEmergencyNotification(ctx, ch, NOTIF_ALERT_ID,
                Strings.t(ctx, "TRANG SOUTH PLUS ĐÃ THAY ĐỔI!", "SOUTH PLUS PAGE CHANGED!"),
                HtmlClassifier.shorten(snippet, 160),
                url, Color.parseColor("#D97706"), cfg.isFullScreenAlert(), vib);
    }

    public static void triggerErrorWarning(Context ctx, int errCount, String reason) {
        ensureChannels(ctx);
        AppConfig cfg = new AppConfig(ctx);

        if (cfg.isTgOnError3()) {
            String msg = "🔴 <b>" + Strings.t(ctx,
                    "CẢNH BÁO: KHÔNG KIỂM TRA ĐƯỢC (" + errCount + " LẦN LIÊN TIẾP)",
                    "WARNING: CHECK FAILED (" + errCount + " CONSECUTIVE TIMES)") + "</b>\n"
                    + Strings.t(ctx, "Nguyên nhân: ", "Reason: ") + HtmlClassifier.escapeHtml(reason) + "\n"
                    + Strings.t(ctx, "Mạng: ", "Network: ") + HtmlClassifier.escapeHtml(NetworkEngine.describeActiveNetwork(ctx));
            PushClient.sendAsync(ctx, msg, true);
        }

        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        PendingIntent openPi = PendingIntent.getActivity(ctx, 10, new Intent(ctx, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification n = new NotificationCompat.Builder(ctx, CH_ERROR)
                .setSmallIcon(R.drawable.ic_stat_watch)
                .setContentTitle(Strings.t(ctx,
                        "Lỗi kiểm tra (" + errCount + " lần liên tiếp)",
                        "Check failed (" + errCount + " times in a row)"))
                .setContentText(HtmlClassifier.shorten(reason, 120))
                .setStyle(new NotificationCompat.BigTextStyle().bigText(
                        reason + "\n" + Strings.t(ctx, "Hãy kiểm tra lại VPN / DNS / Proxy.", "Please check your VPN / DNS / Proxy.")))
                .setColor(Color.parseColor("#DC2626"))
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .build();
        nm.notify(NOTIF_ERROR_ID, n);
    }

    public static void triggerTestAlarm(Context ctx, String targetUrl) {
        ensureChannels(ctx);
        AppConfig cfg = new AppConfig(ctx);
        boolean vib = cfg.isVibrateEnabled();
        startAlarmSound(ctx, cfg.isContinuousAlarm(), vib);
        String ch = vib ? CH_ALARM_VIB : CH_ALARM_NOVIB;
        showEmergencyNotification(ctx, ch, NOTIF_ALERT_ID,
                Strings.t(ctx, "THỬ BÁO ĐỘNG SOUTH PLUS WATCH", "TEST ALARM - SOUTH PLUS WATCH"),
                Strings.t(ctx,
                        "Nếu bạn thấy màn hình này và nghe chuông, báo động vượt DND đang hoạt động tốt!\nBấm 'Tắt chuông' để dừng.",
                        "If you see this screen and hear the alarm, DND-bypass alerts are working!\nTap 'Stop Alarm' to silence."),
                targetUrl, Color.parseColor("#059669"), true, vib);
    }

    private static void showEmergencyNotification(Context ctx, String channelId, int notifId,
                                                  String title, String body, String url, int color,
                                                  boolean fullScreen, boolean vibrate) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        Intent alarmIntent = new Intent(ctx, AlarmActivity.class)
                .putExtra("title", title)
                .putExtra("body", body)
                .putExtra("url", url)
                .putExtra("color", color)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent fullPi = PendingIntent.getActivity(ctx, 20, alarmIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent openUrlIntent = new Intent(ctx, AlarmReceiver.class)
                .setAction(AlarmReceiver.ACTION_OPEN_URL_AND_STOP)
                .putExtra("url", url);
        PendingIntent openUrlPi = PendingIntent.getBroadcast(ctx, 21, openUrlIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent copyUserIntent = new Intent(ctx, AlarmReceiver.class).setAction(AlarmReceiver.ACTION_COPY_USER);
        PendingIntent copyUserPi = PendingIntent.getBroadcast(ctx, 22, copyUserIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopAlarmIntent = new Intent(ctx, AlarmReceiver.class).setAction(AlarmReceiver.ACTION_STOP_ALARM);
        PendingIntent stopPi = PendingIntent.getBroadcast(ctx, 23, stopAlarmIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, channelId)
                .setSmallIcon(R.drawable.ic_stat_watch)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body + "\n" + url))
                .setColor(color)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(fullPi)
                .setDeleteIntent(stopPi)
                .setAutoCancel(true)
                .addAction(0, Strings.t(ctx, "Mở ĐK", "Open"), openUrlPi)
                .addAction(0, Strings.t(ctx, "Chép tên ĐN", "Copy User"), copyUserPi)
                .addAction(0, Strings.t(ctx, "Tắt chuông", "Stop Alarm"), stopPi);

        if (!vibrate) {
            b.setVibrate(new long[0]);
        }
        if (fullScreen) {
            b.setFullScreenIntent(fullPi, true);
        }
        nm.notify(notifId, b.build());
    }

    public static void startAlarmSound(Context ctx, boolean continuous, boolean vibrate) {
        Context appCtx = ctx.getApplicationContext();
        synchronized (AUDIO_LOCK) {
            if (alarmLoopRunning && continuous) return;
            stopAlarmLocked(appCtx, false);
            alarmLoopRunning = true;

            try {
                Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                if (uri != null) {
                    Ringtone r = RingtoneManager.getRingtone(appCtx, uri);
                    if (r != null) {
                        r.setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build());
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            r.setLooping(continuous);
                        }
                        activeRingtone = r;
                        r.play();
                    }
                }
            } catch (Exception ignored) {}

            if (vibrate) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    activeVibratorManager = (VibratorManager) appCtx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                    activeVibrator = activeVibratorManager != null ? activeVibratorManager.getDefaultVibrator() : null;
                } else {
                    activeVibrator = getLegacyVibrator(appCtx);
                }

                // Use finite one-shot pulses (repeat = -1) driven by alarmHandler instead of
                // infinite HAL repeat=0 so vibration can NEVER get stuck on Android 12-17/Samsung.
                final Vibrator vibRef = activeVibrator;
                alarmHandler = new Handler(Looper.getMainLooper());
                vibratePulseTask = new Runnable() {
                    @Override
                    public void run() {
                        synchronized (AUDIO_LOCK) {
                            if (!alarmLoopRunning || vibRef == null || activeVibrator != vibRef) return;
                            try {
                                if (vibRef.hasVibrator()) {
                                    long[] pulse = new long[]{0, 450, 200, 450};
                                    VibrationEffect effect = VibrationEffect.createWaveform(pulse, -1);
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        VibrationAttributes attrs = new VibrationAttributes.Builder()
                                                .setUsage(VibrationAttributes.USAGE_ALARM)
                                                .build();
                                        vibRef.vibrate(effect, attrs);
                                    } else {
                                        vibRef.vibrate(effect);
                                    }
                                }
                            } catch (Exception ignored) {}
                            if (continuous && alarmLoopRunning && alarmHandler != null) {
                                alarmHandler.postDelayed(this, 1800L);
                            }
                        }
                    }
                };
                alarmHandler.post(vibratePulseTask);
            } else {
                alarmHandler = new Handler(Looper.getMainLooper());
            }

            alarmHandler.postDelayed(() -> stopAlarm(appCtx), continuous ? 180_000L : 8_000L);
        }
    }

    public static void stopAlarm(Context ctx) {
        Context appCtx = ctx != null ? ctx.getApplicationContext() : null;
        synchronized (AUDIO_LOCK) {
            stopAlarmLocked(appCtx != null ? appCtx : ctx, true);
        }
    }

    private static void stopAlarmLocked(Context ctx, boolean cancelNotification) {
        alarmLoopRunning = false;
        if (alarmHandler != null) {
            if (vibratePulseTask != null) {
                alarmHandler.removeCallbacks(vibratePulseTask);
            }
            alarmHandler.removeCallbacksAndMessages(null);
            alarmHandler = null;
        }
        vibratePulseTask = null;

        if (activeRingtone != null) {
            try { activeRingtone.stop(); } catch (Exception ignored) {}
            activeRingtone = null;
        }

        // Cancel using the EXACT SAME Vibrator / VibratorManager token that started the vibration
        if (activeVibrator != null) {
            try { activeVibrator.cancel(); } catch (Exception ignored) {}
            activeVibrator = null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && activeVibratorManager != null) {
            try { activeVibratorManager.cancel(); } catch (Exception ignored) {}
            activeVibratorManager = null;
        }
        if (ctx != null) {
            try {
                Vibrator fallback = getVibrator(ctx.getApplicationContext());
                if (fallback != null) fallback.cancel();
            } catch (Exception ignored) {}
        }

        if (cancelNotification && ctx != null) {
            try {
                NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(NOTIF_ALERT_ID);
            } catch (Exception ignored) {}
        }
    }

    @SuppressWarnings("deprecation")
    private static Vibrator getLegacyVibrator(Context ctx) {
        return (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
    }

    private static Vibrator getVibrator(Context ctx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibratorManager vm = (VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            return vm != null ? vm.getDefaultVibrator() : null;
        }
        return (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
    }

    public static boolean copyToClipboard(Context ctx, String label, String value) {
        if (value == null || value.isEmpty()) return false;
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, value));
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }
}
