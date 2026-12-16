package com.southplus.watch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Notifier.ACTION_COPY_USER -> {
                val s = Store.load(ctx)
                val ok = Notifier.copy(ctx, "Username", s.regUser, false)
                Toast.makeText(ctx, if (ok) "Đã copy Username" else "Chưa nhập Username trong tab Đăng ký nhanh", Toast.LENGTH_SHORT).show()
            }
            Notifier.ACTION_COPY_PASS -> {
                val s = Store.load(ctx)
                val ok = Notifier.copy(ctx, "Password", s.regPass, true)
                Toast.makeText(ctx, if (ok) "Đã copy Password" else "Chưa nhập Password trong tab Đăng ký nhanh", Toast.LENGTH_SHORT).show()
            }
            Notifier.ACTION_STOP_ALARM -> {
                AlarmPlayer.stop()
                Notifier.cancelAlert(ctx)
            }
            Notifier.ACTION_STOP_SERVICE -> {
                try {
                    ctx.startService(Intent(ctx, WatchService::class.java).setAction(WatchService.ACTION_STOP))
                } catch (e: Exception) {
                }
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Store.isRunning(ctx)) {
            try {
                WatchService.start(ctx)
            } catch (e: Exception) {
            }
        }
    }
}
