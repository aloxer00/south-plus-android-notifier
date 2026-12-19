package com.southpluswatch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

public class AlarmReceiver extends BroadcastReceiver {
    public static final String ACTION_WAKE_TICK = "com.southpluswatch.ALARM_WAKE_TICK";
    public static final String ACTION_CHECK_NOW = "com.southpluswatch.NOTIF_CHECK_NOW";
    public static final String ACTION_START_MONITOR = "com.southpluswatch.NOTIF_START";
    public static final String ACTION_STOP_MONITOR = "com.southpluswatch.NOTIF_STOP";
    public static final String ACTION_STOP_ALARM = "com.southpluswatch.NOTIF_STOP_ALARM";
    public static final String ACTION_OPEN_URL_AND_STOP = "com.southpluswatch.NOTIF_OPEN_URL_AND_STOP";
    public static final String ACTION_COPY_USER = "com.southpluswatch.NOTIF_COPY_USER";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();

        if (ACTION_WAKE_TICK.equals(action)) {
            Intent svc = new Intent(context, MonitorService.class).setAction(MonitorService.ACTION_ALARM_TICK);
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    context.startForegroundService(svc);
                } else {
                    context.startService(svc);
                }
            } catch (Exception ex) {
                LogStore.log(context, "LỖI", "Không đánh thức được MonitorService: " + ex.getMessage());
            }
        } else if (ACTION_CHECK_NOW.equals(action)) {
            MonitorService.triggerCheckNow(context);
        } else if (ACTION_START_MONITOR.equals(action)) {
            MonitorService.startMonitoring(context);
        } else if (ACTION_STOP_MONITOR.equals(action)) {
            MonitorService.stopMonitoring(context);
        } else if (ACTION_STOP_ALARM.equals(action)) {
            AlertManager.stopAlarm(context);
            Toast.makeText(context, Strings.t(context, "Đã tắt chuông báo động", "Alarm stopped"), Toast.LENGTH_SHORT).show();
        } else if (ACTION_OPEN_URL_AND_STOP.equals(action)) {
            AlertManager.stopAlarm(context);
            String url = intent.getStringExtra("url");
            if (url != null && !url.isEmpty()) {
                try {
                    Intent browse = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(browse);
                } catch (Exception ex) {
                    Toast.makeText(context, Strings.t(context, "Không mở được trình duyệt", "Cannot open browser"), Toast.LENGTH_SHORT).show();
                }
            }
        } else if (ACTION_COPY_USER.equals(action)) {
            String u = new AppConfig(context).getRegUser();
            if (AlertManager.copyToClipboard(context, Strings.t(context, "Tên đăng nhập", "Username"), u)) {
                Toast.makeText(context, Strings.t(context, "Đã sao chép tên đăng nhập!", "Username copied!"), Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(context, Strings.t(context, "Chưa lưu tên đăng nhập", "No saved Username"), Toast.LENGTH_SHORT).show();
            }
        }
    }
}
