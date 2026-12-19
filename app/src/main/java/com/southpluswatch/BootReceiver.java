package com.southpluswatch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            try {
                AppConfig cfg = new AppConfig(context);
                if (cfg.isMonitoringEnabled()) {
                    LogStore.log(context, "INFO", "Thiết bị vừa khởi động / cập nhật — tự động bật lại theo dõi nền.");
                    MonitorService.startMonitoring(context);
                }
            } catch (Exception ex) {
                LogStore.log(context, "LỖI", "Chưa thể khởi động nền sau boot: " + ex.getMessage());
            }
        }
    }
}
