package com.southplus.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.VibrationEffect
import android.os.Vibrator

object Notifier {
    const val CH_WATCH = "watch"
    const val CH_ALERT = "alert_v1"
    const val CH_WARN = "warn"
    const val ID_FG = 1
    const val ID_ALERT = 2
    const val ID_WARN = 3

    const val ACTION_COPY_USER = "com.southplus.watch.COPY_USER"
    const val ACTION_COPY_PASS = "com.southplus.watch.COPY_PASS"
    const val ACTION_STOP_ALARM = "com.southplus.watch.STOP_ALARM"
    const val ACTION_STOP_SERVICE = "com.southplus.watch.STOP_SERVICE"

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_WATCH, "Đang theo dõi", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Thông báo thường trực khi đang theo dõi South Plus"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Báo động South Plus", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Báo khi South Plus mở đăng ký hoặc trang thay đổi"
                setSound(null, null)
                enableVibration(false)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_WARN, "Cảnh báo lỗi kết nối", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Báo khi app không kiểm tra được nhiều lần liên tiếp"
            }
        )
    }

    private fun broadcast(ctx: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, code,
            Intent(ctx, ActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun openApp(ctx: Context): PendingIntent =
        PendingIntent.getActivity(
            ctx, 20,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun openUrl(ctx: Context, url: String): PendingIntent =
        PendingIntent.getActivity(
            ctx, 10,
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun action(ctx: Context, label: String, pi: PendingIntent): Notification.Action =
        Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat), label, pi).build()

    fun foreground(ctx: Context, text: String): Notification =
        Notification.Builder(ctx, CH_WATCH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("South Plus Watch")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx))
            .addAction(action(ctx, "Dừng theo dõi", broadcast(ctx, ACTION_STOP_SERVICE, 4)))
            .build()

    fun alert(ctx: Context, title: String, body: String, url: String, color: Int) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val n = Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(body.lineSequence().firstOrNull() ?: body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setCategory(Notification.CATEGORY_ALARM)
            .setColor(color)
            .setAutoCancel(false)
            .setContentIntent(openUrl(ctx, url))
            .setFullScreenIntent(openApp(ctx), true)
            .addAction(action(ctx, "Mở trang ĐK", openUrl(ctx, url)))
            .addAction(action(ctx, "Copy User", broadcast(ctx, ACTION_COPY_USER, 1)))
            .addAction(action(ctx, "Copy Pass", broadcast(ctx, ACTION_COPY_PASS, 2)))
            .addAction(action(ctx, "Tắt chuông", broadcast(ctx, ACTION_STOP_ALARM, 3)))
            .build()
        nm.notify(ID_ALERT, n)
    }

    fun warn(ctx: Context, title: String, body: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val n = Notification.Builder(ctx, CH_WARN)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setColor(Colors.RED)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .build()
        nm.notify(ID_WARN, n)
    }

    fun cancelAlert(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(ID_ALERT)
    }

    fun copy(ctx: Context, label: String, text: String, sensitive: Boolean): Boolean {
        if (text.isBlank()) return false
        return try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText(label, text)
            if (sensitive) {
                try {
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                } catch (e: Exception) {
                }
            }
            cm.setPrimaryClip(clip)
            true
        } catch (e: Exception) {
            false
        }
    }
}

/** Chuông báo động (dùng luồng ALARM, kêu cả khi tắt tiếng thông báo) + rung. */
object AlarmPlayer {
    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private val autoStop = Runnable { stop() }

    @Synchronized
    fun start(ctx: Context, continuous: Boolean, seconds: Int) {
        val app = ctx.applicationContext
        appCtx = app
        stopInternal()
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            mp.setDataSource(app, uri)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            player = mp
        } catch (e: Exception) {
            player = null
        }
        try {
            @Suppress("DEPRECATION")
            val v = app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0))
        } catch (e: Exception) {
        }
        handler.removeCallbacks(autoStop)
        val secs = if (continuous) 15 * 60 else seconds
        handler.postDelayed(autoStop, secs * 1000L)
    }

    @Synchronized
    fun stop() {
        stopInternal()
    }

    private fun stopInternal() {
        handler.removeCallbacks(autoStop)
        try {
            player?.let {
                try { it.stop() } catch (e: Exception) { }
                it.release()
            }
        } catch (e: Exception) {
        }
        player = null
        try {
            @Suppress("DEPRECATION")
            val v = appCtx?.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            v?.cancel()
        } catch (e: Exception) {
        }
    }
}
