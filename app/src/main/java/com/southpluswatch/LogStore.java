package com.southpluswatch;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class LogStore {
    private static final int MAX_MEMORY_LOGS = 600;
    private static final long MAX_LOG_BYTES = 1536 * 1024L;
    private static final List<Models.LogEntry> MEMORY = new ArrayList<>();
    private static final Object LOCK = new Object();
    private static boolean loaded = false;

    public static void ensureLoaded(Context ctx) {
        synchronized (LOCK) {
            if (loaded) return;
            loaded = true;
            File f = new File(ctx.getFilesDir(), "watch.log");
            if (!f.exists()) return;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                List<String> lines = new ArrayList<>();
                String line;
                while ((line = br.readLine()) != null) {
                    if (!line.trim().isEmpty()) lines.add(line);
                }
                int start = Math.max(0, lines.size() - 120);
                for (int i = start; i < lines.size(); i++) {
                    String l = lines.get(i);
                    MEMORY.add(0, new Models.LogEntry(parseLevel(l), l));
                }
            } catch (Exception ignored) {
            }
        }
    }

    public static void log(Context ctx, String level, String message) {
        String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
        String line = ts + "  [" + level + "] " + message;
        synchronized (LOCK) {
            MEMORY.add(0, new Models.LogEntry(level, line));
            if (MEMORY.size() > MAX_MEMORY_LOGS) {
                MEMORY.remove(MEMORY.size() - 1);
            }
            if (ctx != null) {
                try {
                    File f = new File(ctx.getFilesDir(), "watch.log");
                    if (f.exists() && f.length() > MAX_LOG_BYTES) {
                        File old = new File(ctx.getFilesDir(), "watch.log.old");
                        if (old.exists()) old.delete();
                        f.renameTo(old);
                    }
                    try (FileOutputStream fos = new FileOutputStream(f, true)) {
                        fos.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                } catch (Exception ignored) {
                }
            }
        }
    }

    public static List<Models.LogEntry> snapshot(Context ctx) {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            return new ArrayList<>(MEMORY);
        }
    }

    public static void clear(Context ctx) {
        synchronized (LOCK) {
            MEMORY.clear();
            try {
                File f = new File(ctx.getFilesDir(), "watch.log");
                if (f.exists()) f.delete();
            } catch (Exception ignored) {
            }
        }
    }

    public static File saveHtmlSnapshot(Context ctx, String tag, Models.FetchOutcome outcome) {
        if (ctx == null || outcome == null || outcome.rawHtml == null || outcome.rawHtml.isEmpty()) {
            return null;
        }
        try {
            File dir = new File(ctx.getFilesDir(), "snapshots");
            if (!dir.exists()) dir.mkdirs();
            String host = "site";
            try {
                host = new URI(outcome.bestUrl()).getHost().replace('.', '_');
            } catch (Exception ignored) {
            }
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File out = new File(dir, ts + "_" + tag + "_" + host + ".html");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(outcome.rawHtml.getBytes(StandardCharsets.UTF_8));
            }
            pruneSnapshots(dir);
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    public static int snapshotCount(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "snapshots");
        File[] files = dir.listFiles();
        return files == null ? 0 : files.length;
    }

    public static void clearSnapshots(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "snapshots");
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) f.delete();
        }
    }

    private static void pruneSnapshots(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= 40) return;
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        long maxAge = 30L * 24 * 60 * 60 * 1000;
        long now = System.currentTimeMillis();
        for (int i = 0; i < files.length; i++) {
            if (i >= 40 || (now - files[i].lastModified()) > maxAge) {
                files[i].delete();
            }
        }
    }

    private static String parseLevel(String line) {
        int a = line.indexOf("  [");
        if (a < 0) return "INFO";
        int b = line.indexOf(']', a + 3);
        if (b < 0) return "INFO";
        return line.substring(a + 3, b);
    }
}
