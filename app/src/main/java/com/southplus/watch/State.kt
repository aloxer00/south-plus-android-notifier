package com.southplus.watch

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

object Colors {
    val GREEN = 0xFF2E8B57.toInt()
    val BLUE = 0xFF4682B4.toInt()
    val GRAY = 0xFF696969.toInt()
    val RED = 0xFFB22222.toInt()
    val ORANGE = 0xFFFF8C00.toInt()
}

/** Trạng thái dùng chung giữa Service và giao diện (cùng một process). */
object WatchState {
    @Volatile var running = false
    @Volatile var checking = false
    @Volatile var bannerText = "Chưa bắt đầu theo dõi"
    @Volatile var bannerColor = Colors.GRAY
    @Volatile var nextCheckAt = 0L
    @Volatile var totalChecks = 0L
    @Volatile var successChecks = 0L
    @Volatile var totalLatencyMs = 0L
    @Volatile var lastEngine = "Chưa chạy"

    private val lines = ArrayDeque<String>()
    private val listeners = CopyOnWriteArrayList<Runnable>()
    private val main = Handler(Looper.getMainLooper())
    private var logFile: File? = null
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    @Synchronized
    fun init(ctx: Context) {
        if (logFile != null) return
        val f = File(ctx.applicationContext.filesDir, "watch.log")
        logFile = f
        try {
            if (f.exists()) {
                lines.addAll(f.readLines().takeLast(300))
            }
        } catch (e: Exception) {
        }
    }

    fun setBanner(text: String, color: Int) {
        bannerText = text
        bannerColor = color
    }

    @Synchronized
    fun log(level: String, msg: String) {
        val line = fmt.format(Date()) + " [" + level + "] " + msg.replace("\n", " ")
        lines.addLast(line)
        while (lines.size > 300) lines.removeFirst()
        try {
            val f = logFile
            if (f != null) {
                f.appendText(line + "\n")
                if (f.length() > 200_000) f.writeText(lines.joinToString("\n") + "\n")
            }
        } catch (e: Exception) {
        }
        changed()
    }

    @Synchronized
    fun lines(): List<String> = lines.toList()

    fun addListener(r: Runnable) {
        listeners.addIfAbsent(r)
    }

    fun removeListener(r: Runnable) {
        listeners.remove(r)
    }

    fun changed() {
        main.post { for (l in listeners) l.run() }
    }
}
