package com.southpluswatch;

import android.content.Context;

import java.util.Locale;

public final class Strings {
    private Strings() {}

    public static boolean isEn(Context ctx) {
        if (ctx == null) return false;
        String lang = new AppConfig(ctx).getLanguage();
        if ("en".equals(lang)) return true;
        if ("vi".equals(lang)) return false;
        String sys = Locale.getDefault().getLanguage();
        return !"vi".equalsIgnoreCase(sys);
    }

    public static String t(Context ctx, String vi, String en) {
        return isEn(ctx) ? en : vi;
    }

    public static String stateBadge(Context ctx, Models.CheckState state, boolean running, boolean busy, boolean turbo) {
        if (busy) return t(ctx, "ĐANG QUÉT", "SCANNING");
        if (state == Models.CheckState.OPEN) return t(ctx, "ĐANG MỞ!", "OPEN NOW!");
        if (state == Models.CheckState.CHANGED) return t(ctx, "CẢNH BÁO", "CHANGED");
        if (state == Models.CheckState.ERROR) return t(ctx, "LỖI MẠNG", "NET ERROR");
        if (!running) return t(ctx, "TẠM DỪNG", "PAUSED");
        if (turbo) return t(ctx, "GIỜ VÀNG 15s", "TURBO 15s");
        return t(ctx, "ĐANG CANH", "WATCHING");
    }
}
