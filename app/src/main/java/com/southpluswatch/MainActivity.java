package com.southpluswatch;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.Calendar;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements MonitorService.StateListener {
    private static final int COL_BG = Color.parseColor("#F1F5F9");
    private static final int COL_CARD = Color.WHITE;
    private static final int COL_BORDER = Color.parseColor("#E2E8F0");
    private static final int COL_TEXT = Color.parseColor("#0F172A");
    private static final int COL_SUB = Color.parseColor("#475569");
    private static final int COL_MUTED = Color.parseColor("#64748B");

    private static final int COL_IDLE = Color.parseColor("#475569");
    private static final int COL_CHECKING = Color.parseColor("#4338CA");
    private static final int COL_CLOSED = Color.parseColor("#1D4ED8");
    private static final int COL_OPEN = Color.parseColor("#059669");
    private static final int COL_CHANGED = Color.parseColor("#D97706");
    private static final int COL_ERROR = Color.parseColor("#DC2626");

    private AppConfig cfg;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgPool = Executors.newSingleThreadExecutor();
    private int currentTab = 0;
    private int logFilter = 0;
    private boolean loadingUi = false;
    private boolean switchingLang = false;
    private boolean hasDiagResult = false;
    private String savedDiagText = null;

    // Hero header
    private LinearLayout heroCard;
    private TextView tvHeroTitle, tvHeroSub, tvHeroBadge;
    private ProgressBar heroProgress;
    private TextView tvStats, tvNetBadge, tvLangPill;
    private LinearLayout mirrorRow;
    private final Button[] tabButtons = new Button[4];
    private final View[] tabViews = new View[4];

    // Tab 1: Monitor
    private Button btnToggle, btnCheckNow, btnOpenSite;
    private EditText etUrls, etInterval, etGolden, etOpenRx, etClosedRx, etMarkers, etProxy;
    private CheckBox cbAllMirrors, cbTurbo, cbDoH, cbNoVpn, cbWebView, cbAutoOpen, cbWakeLock;

    // Tab 2: Alerts & Survival
    private CheckBox cbContinuous, cbFullScreen, cbVibrate, cbTgOpen, cbTgErr3;
    private EditText etAlertRepeat, etTgToken, etTgChat, etWebhook;
    private LinearLayout checklistBox;

    // Tab 3: Quick-Fill
    private EditText etRegUser, etRegPass, etRegEmail, etRegNote;
    private CheckBox cbShowPass, cbAutoCopyUser;

    // Tab 4: Diag & Logs
    private TextView tvDiagOut;
    private LinearLayout logContainer;
    private Button btnLogAll, btnLogImp, btnLogErr;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshHeroAndStats();
            uiHandler.postDelayed(this, 1000);
        }
    };

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private String t(String vi, String en) {
        return Strings.t(this, vi, en);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cfg = new AppConfig(this);
        AlertManager.ensureChannels(this);
        LogStore.ensureLoaded(this);

        if (savedInstanceState != null) {
            currentTab = savedInstanceState.getInt("tab", 0);
            logFilter = savedInstanceState.getInt("logFilter", 0);
            hasDiagResult = savedInstanceState.getBoolean("hasDiagResult", false);
            savedDiagText = hasDiagResult ? savedInstanceState.getString("diagText", null) : null;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COL_BG);

        root.addView(buildHeroHeader());
        root.addView(buildStatsStrip());
        root.addView(buildTabBar());

        FrameLayout content = new FrameLayout(this);
        tabViews[0] = buildMonitorTab();
        tabViews[1] = buildAlertTab();
        tabViews[2] = buildQuickFillTab();
        tabViews[3] = buildDiagTab();
        for (View v : tabViews) content.addView(v);
        root.addView(content, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Handle edge-to-edge system bars cleanly on Android 15/16/17+
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            heroCard.setPadding(dp(16), bars.top + dp(12), dp(16), 0);
            root.setPadding(bars.left, 0, bars.right, bars.bottom);
            return insets;
        });

        setContentView(root);
        loadingUi = true;
        loadConfigIntoUi();
        loadingUi = false;
        if (savedDiagText != null && tvDiagOut != null) {
            tvDiagOut.setText(savedDiagText);
        }
        switchTab(currentTab);
        requestNotificationPermissionIfNeeded();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tab", currentTab);
        outState.putInt("logFilter", logFilter);
        outState.putBoolean("hasDiagResult", hasDiagResult);
        if (hasDiagResult && tvDiagOut != null) {
            outState.putString("diagText", tvDiagOut.getText().toString());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        MonitorService.setListener(this);
        refreshPermissionChecklist();
        refreshHeroAndStats();
        refreshLogs();
        uiHandler.removeCallbacks(ticker);
        uiHandler.post(ticker);
    }

    @Override
    protected void onPause() {
        uiHandler.removeCallbacks(ticker);
        MonitorService.setListener(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        bgPool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onStateChanged() {
        refreshHeroAndStats();
        refreshLogs();
    }

    private View buildHeroHeader() {
        heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setPadding(dp(16), dp(36), dp(16), 0);
        heroCard.setBackgroundColor(COL_IDLE);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        tvHeroTitle = new TextView(this);
        tvHeroTitle.setText("South Plus Watch v" + AppConfig.APP_VERSION);
        tvHeroTitle.setTextColor(Color.WHITE);
        tvHeroTitle.setTextSize(18.5f);
        tvHeroTitle.setTypeface(null, Typeface.BOLD);

        tvHeroSub = new TextView(this);
        tvHeroSub.setText(t("Sẵn sàng theo dõi đa tuyến mạng", "Ready for multi-route monitoring"));
        tvHeroSub.setTextColor(Color.parseColor("#E2E8F0"));
        tvHeroSub.setTextSize(12);
        textCol.addView(tvHeroTitle);
        textCol.addView(tvHeroSub);
        topRow.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        tvHeroBadge = new TextView(this);
        tvHeroBadge.setText(t("TẠM DỪNG", "PAUSED"));
        tvHeroBadge.setTextColor(Color.WHITE);
        tvHeroBadge.setTextSize(11);
        tvHeroBadge.setTypeface(null, Typeface.BOLD);
        tvHeroBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(Color.parseColor("#44FFFFFF"));
        pill.setStroke(dp(1), Color.parseColor("#88FFFFFF"));
        pill.setCornerRadius(dp(99));
        tvHeroBadge.setBackground(pill);
        topRow.addView(tvHeroBadge);

        heroCard.addView(topRow);

        heroProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        heroProgress.setMax(100);
        heroProgress.setProgress(0);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(4));
        plp.setMargins(0, dp(10), 0, 0);
        heroCard.addView(heroProgress, plp);
        return heroCard;
    }

    private View buildStatsStrip() {
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.VERTICAL);
        strip.setBackgroundColor(COL_CARD);
        strip.setPadding(dp(14), dp(8), dp(14), dp(8));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        tvStats = new TextView(this);
        tvStats.setText(t("Lượt: 0 • OK: -- • TB: 0 ms", "Checks: 0 • OK: -- • Avg: 0 ms"));
        tvStats.setTextColor(COL_SUB);
        tvStats.setTextSize(11.5f);
        row.addView(tvStats, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // 1-tap Language Switcher pill
        tvLangPill = new TextView(this);
        tvLangPill.setText(Strings.isEn(this) ? "EN" : "VI");
        tvLangPill.setTextColor(COL_TEXT);
        tvLangPill.setTextSize(11);
        tvLangPill.setTypeface(null, Typeface.BOLD);
        tvLangPill.setPadding(dp(8), dp(2), dp(8), dp(2));
        tvLangPill.setBackground(rounded(Color.parseColor("#F1F5F9"), Color.parseColor("#CBD5E1"), 99));
        tvLangPill.setOnClickListener(v -> {
            if (switchingLang || isFinishing() || isDestroyed()) return;
            switchingLang = true;
            saveConfigFromUi(false);
            String nextLang = Strings.isEn(this) ? "vi" : "en";
            cfg.setLanguage(nextLang);
            AlertManager.ensureChannels(this);
            MonitorService.refreshLanguage(this);
            recreate();
        });
        LinearLayout.LayoutParams langLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        langLp.setMargins(0, 0, dp(6), 0);
        row.addView(tvLangPill, langLp);

        tvNetBadge = new TextView(this);
        tvNetBadge.setText(t("Mạng...", "Net..."));
        tvNetBadge.setTextColor(COL_CLOSED);
        tvNetBadge.setTextSize(11);
        tvNetBadge.setTypeface(null, Typeface.BOLD);
        tvNetBadge.setPadding(dp(8), dp(2), dp(8), dp(2));
        tvNetBadge.setBackground(rounded(Color.parseColor("#EFF6FF"), Color.parseColor("#BFDBFE"), 99));
        row.addView(tvNetBadge);
        strip.addView(row);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        mirrorRow = new LinearLayout(this);
        mirrorRow.setOrientation(LinearLayout.HORIZONTAL);
        mirrorRow.setPadding(0, dp(6), 0, 0);
        hsv.addView(mirrorRow);
        strip.addView(hsv);

        View div = new View(this);
        div.setBackgroundColor(COL_BORDER);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(strip);
        wrap.addView(div, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        return wrap;
    }

    private View buildTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(COL_CARD);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));
        String[] labels = {
                t("Theo dõi", "Monitor"),
                t("Báo động", "Alerts"),
                t("ĐK nhanh", "Quick-Fill"),
                t("Chẩn đoán", "Diag")
        };
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(labels[i]);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setIncludeFontPadding(false);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setTextSize(12);
            b.setPadding(dp(4), dp(6), dp(4), dp(6));
            b.setOnClickListener(v -> switchTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            bar.addView(b, lp);
            tabButtons[i] = b;
        }
        return bar;
    }

    private void switchTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < 4; i++) {
            tabViews[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            boolean sel = (i == idx);
            tabButtons[i].setTextColor(sel ? Color.WHITE : COL_SUB);
            tabButtons[i].setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            tabButtons[i].setBackground(rounded(sel ? COL_CLOSED : Color.parseColor("#F1F5F9"),
                    sel ? COL_CLOSED : COL_BORDER, 10));
        }
        if (idx == 1) refreshPermissionChecklist();
        if (idx == 3) refreshLogs();
    }

    private ScrollView newTabScroll(LinearLayout container) {
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(12), dp(12), dp(12), dp(24));
        ScrollView sv = new ScrollView(this);
        sv.addView(container);
        return sv;
    }

    private LinearLayout addCard(LinearLayout parent, String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(COL_CARD, COL_BORDER, 12));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(10));
        parent.addView(card, lp);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(COL_SUB);
        t.setTextSize(11);
        t.setTypeface(null, Typeface.BOLD);
        t.setPadding(0, 0, 0, dp(8));
        card.addView(t);
        return card;
    }

    private EditText addInput(LinearLayout card, String label, String hint, int inputType) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(COL_SUB);
        tv.setTextSize(12);
        tv.setPadding(0, dp(4), 0, dp(2));
        card.addView(tv);

        EditText et = new EditText(this);
        et.setHint(hint);
        et.setTextSize(13.5f);
        et.setTextColor(COL_TEXT);
        et.setInputType(inputType);
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        et.setBackground(rounded(Color.parseColor("#F8FAFC"), Color.parseColor("#CBD5E1"), 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(6));
        card.addView(et, lp);
        return et;
    }

    private CheckBox addCheck(LinearLayout card, String text) {
        CheckBox cb = new CheckBox(this);
        cb.setText(text);
        cb.setTextColor(COL_TEXT);
        cb.setTextSize(13);
        card.addView(cb);
        return cb;
    }

    private Button makeActionBtn(String text, int bg, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setIncludeFontPadding(false);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextColor(fg);
        b.setTextSize(13);
        b.setTypeface(null, Typeface.BOLD);
        b.setBackground(rounded(bg, bg == COL_CARD ? COL_BORDER : bg, 10));
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
        return b;
    }

    private View buildMonitorTab() {
        LinearLayout col = new LinearLayout(this);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        btnToggle = makeActionBtn(t("Bắt đầu theo dõi", "Start Monitoring"), COL_OPEN, Color.WHITE);
        btnToggle.setTextSize(12.5f);
        btnToggle.setOnClickListener(v -> {
            saveConfigFromUi(false);
            if (MonitorService.LIVE.running) MonitorService.stopMonitoring(this);
            else MonitorService.startMonitoring(this);
        });
        btnCheckNow = makeActionBtn(t("Kiểm tra ngay", "Check Now"), COL_CLOSED, Color.WHITE);
        btnCheckNow.setTextSize(12.5f);
        btnCheckNow.setOnClickListener(v -> {
            saveConfigFromUi(false);
            MonitorService.triggerCheckNow(this);
        });
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, dp(44), 1.15f);
        p1.setMargins(0, 0, dp(6), dp(10));
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        p2.setMargins(0, 0, 0, dp(10));
        actions.setWeightSum(2.15f);
        actions.addView(btnToggle, p1);
        actions.addView(btnCheckNow, p2);
        col.addView(actions, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        btnOpenSite = makeActionBtn(t("Mở trang đăng ký trong trình duyệt", "Open Registration Page in Browser"), COL_CARD, COL_TEXT);
        btnOpenSite.setOnClickListener(v -> openUrl(MonitorService.LIVE.lastUrl));
        LinearLayout.LayoutParams pOpen = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        pOpen.setMargins(0, 0, 0, dp(10));
        col.addView(btnOpenSite, pOpen);

        LinearLayout c1 = addCard(col, t("MÁY CHỦ DỰ PHÒNG & LỊCH QUÉT", "MIRROR URLS & SCHEDULE"));
        etUrls = addInput(c1, t("Địa chỉ máy chủ (cách nhau dấu phẩy):", "Mirror URLs (comma-separated):"),
                AppConfig.DEFAULT_URLS, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        etInterval = addInput(c1, t("Chu kỳ kiểm tra (giây, tối thiểu 15):", "Check interval (seconds, min 15):"),
                "60", InputType.TYPE_CLASS_NUMBER);
        cbAllMirrors = addCheck(c1, t("Quét song song tất cả máy chủ mỗi lượt", "Scan all mirrors in parallel each cycle"));
        cbTurbo = addCheck(c1, t("Tăng tốc 15s đầu giờ (:00-:03, :29-:32) & giờ vàng:", "Turbo 15s at top/half hour & golden window:"));
        etGolden = addInput(c1, t("Khung giờ vàng (HH:mm-HH:mm, hỗ trợ qua đêm):", "Golden window (HH:mm-HH:mm, supports overnight):"),
                "19:55-23:05", InputType.TYPE_CLASS_TEXT);

        LinearLayout c2 = addCard(col, t("MẠNG, VPN, DNS & CHỐNG NGỦ", "NETWORK, VPN, DNS & WAKE LOCK"));
        etProxy = addInput(c2, t("Máy chủ proxy riêng (trống = theo mạng máy / VPN):", "Custom proxy (empty = device/VPN route):"),
                t("127.0.0.1:7890 hoặc socks5://127.0.0.1:1080", "127.0.0.1:7890 or socks5://127.0.0.1:1080"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        cbDoH = addCheck(c2, t("DoH mã hóa (1.1.1.1/CF/Google/Quad9) + TLS SNI thật", "Encrypted DoH (1.1.1.1/CF/Google/Quad9) + real TLS SNI"));
        cbNoVpn = addCheck(c2, t("Tự thử mạng vật lý ngoài VPN nếu VPN lỗi / bị chặn", "Try physical non-VPN network if VPN fails"));
        cbWebView = addCheck(c2, t("Dùng trình duyệt ẩn dự phòng khi gặp trang JS / Cloudflare", "Use headless WebView fallback for JS / Cloudflare"));
        cbWakeLock = addCheck(c2, t("Giữ CPU thức liên tục khi canh đêm (tốn pin hơn)", "Keep CPU wake lock overnight (uses more battery)"));
        cbAutoOpen = addCheck(c2, t("Tự mở trình duyệt ngay khi phát hiện MỞ", "Auto-open browser immediately when OPEN"));

        LinearLayout c3 = addCard(col, t("QUY TẮC NHẬN DIỆN HTML (BIỂU THỨC REGEX)", "HTML DETECTION RULES (REGEX)"));
        etOpenRx = addInput(c3, t("Dấu hiệu MỞ:", "OPEN pattern:"), AppConfig.DEFAULT_OPEN_PATTERN, InputType.TYPE_CLASS_TEXT);
        etClosedRx = addInput(c3, t("Dấu hiệu ĐÓNG:", "CLOSED pattern:"), AppConfig.DEFAULT_CLOSED_PATTERN, InputType.TYPE_CLASS_TEXT);
        etMarkers = addInput(c3, t("Nhận diện web:", "Site markers:"), AppConfig.DEFAULT_SITE_MARKERS, InputType.TYPE_CLASS_TEXT);

        Button btnSave = makeActionBtn(t("Lưu cấu hình theo dõi", "Save Monitoring Settings"), COL_CLOSED, Color.WHITE);
        btnSave.setOnClickListener(v -> saveConfigFromUi(true));
        col.addView(btnSave, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));
        return newTabScroll(col);
    }

    private View buildAlertTab() {
        LinearLayout col = new LinearLayout(this);

        LinearLayout cPerm = addCard(col, t("DANH SÁCH QUYỀN CHỐNG LỠ THÔNG BÁO (QUAN TRỌNG)", "ANTI-MISS PERMISSION CHECKLIST (IMPORTANT)"));
        checklistBox = new LinearLayout(this);
        checklistBox.setOrientation(LinearLayout.VERTICAL);
        cPerm.addView(checklistBox);

        TextView oemTip = new TextView(this);
        oemTip.setText(t(
                "Mẹo máy Samsung/Xiaomi/OPPO/Vivo: Khóa ứng dụng ở màn hình đa nhiệm, bật Tự khởi động và chọn Pin: Không hạn chế.",
                "Tip for Samsung/Xiaomi/OPPO/Vivo: Lock app in Recents, enable Auto-start, and set Battery to Unrestricted."));
        oemTip.setTextColor(COL_MUTED);
        oemTip.setTextSize(11.5f);
        oemTip.setPadding(0, dp(6), 0, 0);
        cPerm.addView(oemTip);

        LinearLayout c1 = addCard(col, t("BÁO ĐỘNG KHẨN CẤP TRÊN ĐIỆN THOẠI", "PHONE EMERGENCY ALARM"));
        cbContinuous = addCheck(c1, t("Chuông kêu lặp liên tục đến khi bấm 'Tắt chuông'", "Loop alarm sound until 'Stop Alarm' is tapped"));
        cbFullScreen = addCheck(c1, t("Bật màn hình báo động khẩn cấp trên màn hình khóa", "Show full-screen alarm over lock screen"));
        cbVibrate = addCheck(c1, t("Rung mạnh khi phát hiện MỞ / ĐỔI (tắt để chỉ reo chuông)", "Vibrate on OPEN / CHANGED (uncheck to disable vibration)"));
        cbContinuous.setOnCheckedChangeListener((b, c) -> {
            if (!loadingUi) cfg.setContinuousAlarm(c);
        });
        cbFullScreen.setOnCheckedChangeListener((b, c) -> {
            if (!loadingUi) cfg.setFullScreenAlert(c);
        });
        cbVibrate.setOnCheckedChangeListener((b, c) -> {
            if (loadingUi) return;
            cfg.setVibrateEnabled(c);
            if (!c) AlertManager.stopAlarm(this);
        });

        etAlertRepeat = addInput(c1, t("Nhắc lại sau (giây):", "Repeat alert every (seconds):"), "120", InputType.TYPE_CLASS_NUMBER);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnTest = makeActionBtn(t("Thử chuông & báo", "Test Alarm & Alert"), COL_OPEN, Color.WHITE);
        btnTest.setOnClickListener(v -> {
            saveConfigFromUi(false);
            AlertManager.triggerTestAlarm(this, MonitorService.LIVE.lastUrl);
        });
        Button btnStop = makeActionBtn(t("Tắt chuông", "Stop Alarm"), COL_ERROR, Color.WHITE);
        btnStop.setOnClickListener(v -> {
            AlertManager.stopAlarm(this);
            Toast.makeText(this, t("Đã tắt chuông & rung", "Alarm & vibration stopped"), Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        lp1.setMargins(0, dp(6), dp(6), 0);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        lp2.setMargins(0, dp(6), 0, 0);
        btnRow.addView(btnTest, lp1);
        btnRow.addView(btnStop, lp2);
        c1.addView(btnRow);

        LinearLayout c2 = addCard(col, t("TELEGRAM BOT (CÓ HÀNG ĐỢI GỬI BÙ NGOẠI TUYẾN)", "TELEGRAM BOT (WITH OFFLINE RETRY QUEUE)"));
        etTgToken = addInput(c2, t("Mã Bot Token (mã hóa an toàn):", "Bot Token (Keystore-encrypted):"), "123456:ABC...", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        etTgChat = addInput(c2, t("Mã phòng chat (Chat ID):", "Chat ID:"), "123456789", InputType.TYPE_CLASS_TEXT);
        cbTgOpen = addCheck(c2, t("Báo Telegram khi MỞ đăng ký hoặc TRANG THAY ĐỔI", "Notify Telegram on OPEN or PAGE CHANGED"));
        cbTgErr3 = addCheck(c2, t("Báo Telegram khi LỖI 3 lần liên tiếp", "Notify Telegram after 3 consecutive errors"));
        Button btnTestTg = makeActionBtn(t("Lưu & Gửi thử Telegram", "Save & Test Telegram"), COL_CLOSED, Color.WHITE);
        btnTestTg.setOnClickListener(v -> {
            saveConfigFromUi(false);
            testTelegram();
        });
        c2.addView(btnTestTg, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)));

        LinearLayout c3 = addCard(col, t("WEBHOOK DỰ PHÒNG (DISCORD / CUSTOM)", "FALLBACK WEBHOOK (DISCORD / CUSTOM)"));
        etWebhook = addInput(c3, "Webhook URL:", "https://discord.com/api/webhooks/...", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        Button btnTestWh = makeActionBtn(t("Lưu & Gửi thử Webhook", "Save & Test Webhook"), COL_CARD, COL_TEXT);
        btnTestWh.setOnClickListener(v -> {
            saveConfigFromUi(false);
            testWebhook();
        });
        c3.addView(btnTestWh, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)));

        return newTabScroll(col);
    }

    private View buildQuickFillTab() {
        LinearLayout col = new LinearLayout(this);
        LinearLayout c = addCard(col, t("HỒ SƠ ĐĂNG KÝ NHANH (MÃ HÓA AN TOÀN AES-GCM)", "QUICK-FILL PROFILE (KEYSTORE AES-GCM ENCRYPTED)"));

        TextView intro = new TextView(this);
        intro.setText(t(
                "Lưu sẵn để sao chép 1 chạm khi đợt mở diễn ra chớp nhoáng. Mật khẩu được mã hóa bằng Android Keystore.",
                "Pre-save credentials for 1-tap copy during flash registration windows. Password is encrypted with Android Keystore."));
        intro.setTextColor(COL_SUB);
        intro.setTextSize(12);
        intro.setPadding(0, 0, 0, dp(8));
        c.addView(intro);

        etRegUser = addInput(c, t("Tên đăng nhập dự kiến:", "Planned Username:"), "", InputType.TYPE_CLASS_TEXT);
        Button btnCu = makeActionBtn(t("Sao chép tên đăng nhập", "Copy Username"), Color.parseColor("#F1F5F9"), COL_TEXT);
        btnCu.setOnClickListener(v -> copyFlash(btnCu, t("tên đăng nhập", "Username"), etRegUser.getText().toString()));
        c.addView(btnCu, marginLp(dp(8)));

        etRegPass = addInput(c, t("Mật khẩu dự kiến:", "Planned Password:"), "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        cbShowPass = addCheck(c, t("Hiện mật khẩu", "Show password"));
        cbShowPass.setOnCheckedChangeListener((b, checked) -> {
            etRegPass.setInputType(checked
                    ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
            etRegPass.setSelection(etRegPass.getText().length());
        });
        Button btnCp = makeActionBtn(t("Sao chép mật khẩu", "Copy Password"), Color.parseColor("#F1F5F9"), COL_TEXT);
        btnCp.setOnClickListener(v -> copyFlash(btnCp, t("mật khẩu", "Password"), etRegPass.getText().toString()));
        c.addView(btnCp, marginLp(dp(8)));

        etRegEmail = addInput(c, t("Email dự kiến:", "Planned Email:"), "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        Button btnCe = makeActionBtn(t("Sao chép Email", "Copy Email"), Color.parseColor("#F1F5F9"), COL_TEXT);
        btnCe.setOnClickListener(v -> copyFlash(btnCe, "Email", etRegEmail.getText().toString()));
        c.addView(btnCe, marginLp(dp(8)));

        etRegNote = addInput(c, t("Ghi chú / câu hỏi bảo mật:", "Notes / security question:"), "", InputType.TYPE_CLASS_TEXT);
        cbAutoCopyUser = addCheck(c, t("Tự động sao chép tên đăng nhập khi phát hiện MỞ", "Auto-copy Username as soon as OPEN is detected"));

        Button btnSave = makeActionBtn(t("Lưu & Mã hóa hồ sơ", "Save & Encrypt Profile"), COL_OPEN, Color.WHITE);
        btnSave.setOnClickListener(v -> saveConfigFromUi(true));
        c.addView(btnSave, marginLp(0));
        return newTabScroll(col);
    }

    private View buildDiagTab() {
        LinearLayout col = new LinearLayout(this);
        LinearLayout c = addCard(col, t("CHẨN ĐOÁN MẠNG & KIỂM THỬ TỰ ĐỘNG", "NETWORK DIAGNOSTICS & SELF-TEST"));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        Button btnDiag = makeActionBtn(t("Chẩn đoán mạng", "Network Diag"), COL_CLOSED, Color.WHITE);
        btnDiag.setOnClickListener(v -> runDiagnostics());
        Button btnTest = makeActionBtn(t("Kiểm thử (18)", "Self-Test (18)"), COL_OPEN, Color.WHITE);
        btnTest.setOnClickListener(v -> runSelfTest());
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        lp1.setMargins(0, 0, dp(6), dp(6));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        lp2.setMargins(0, 0, 0, dp(6));
        row1.addView(btnDiag, lp1);
        row1.addView(btnTest, lp2);
        c.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCopy = makeActionBtn(t("Sao chép", "Copy"), Color.parseColor("#F1F5F9"), COL_TEXT);
        btnCopy.setOnClickListener(v -> copyFlash(btnCopy, t("báo cáo", "Report"), tvDiagOut.getText().toString()));
        Button btnSnap = makeActionBtn(t("Xóa ảnh HTML", "Clear Snapshots"), Color.parseColor("#F1F5F9"), COL_TEXT);
        btnSnap.setOnClickListener(v -> {
            int n = LogStore.snapshotCount(this);
            LogStore.clearSnapshots(this);
            Toast.makeText(this, t("Đã xóa " + n + " ảnh chụp HTML", "Deleted " + n + " HTML snapshots"), Toast.LENGTH_SHORT).show();
        });
        Button btnReset = makeActionBtn(t("Mặc định", "Defaults"), Color.parseColor("#FEF2F2"), COL_ERROR);
        btnReset.setOnClickListener(v -> {
            cfg.resetDefaults();
            loadingUi = true;
            loadConfigIntoUi();
            loadingUi = false;
            Toast.makeText(this, t("Đã khôi phục cài đặt mặc định", "Restored default settings"), Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(0, dp(36), 0.9f);
        l3.setMargins(0, 0, dp(4), dp(8));
        LinearLayout.LayoutParams l4 = new LinearLayout.LayoutParams(0, dp(36), 1.25f);
        l4.setMargins(0, 0, dp(4), dp(8));
        LinearLayout.LayoutParams l5 = new LinearLayout.LayoutParams(0, dp(36), 0.9f);
        l5.setMargins(0, 0, 0, dp(8));
        row2.addView(btnCopy, l3);
        row2.addView(btnSnap, l4);
        row2.addView(btnReset, l5);
        c.addView(row2);

        tvDiagOut = new TextView(this);
        tvDiagOut.setTypeface(Typeface.MONOSPACE);
        tvDiagOut.setTextSize(11);
        tvDiagOut.setTextColor(Color.parseColor("#E2E8F0"));
        tvDiagOut.setBackground(rounded(Color.parseColor("#0F172A"), Color.parseColor("#1E293B"), 10));
        tvDiagOut.setPadding(dp(12), dp(10), dp(12), dp(10));
        tvDiagOut.setTextIsSelectable(true);
        tvDiagOut.setText(t(
                "Bấm 'Chẩn đoán mạng' để kiểm tra DNS/DoH/VPN/Proxy/WebView.\nBấm 'Kiểm thử (18)' để kiểm tra 18 kịch bản phân loại, mã hóa và kết nối thật.",
                "Tap 'Network Diag' to test DNS/DoH/VPN/Proxy/WebView.\nTap 'Self-Test (18)' to run 18 offline & live verification scenarios."));
        c.addView(tvDiagOut);

        LinearLayout cLog = addCard(col, t("NHẬT KÝ HOẠT ĐỘNG (CHẠM DÒNG ĐỂ SAO CHÉP)", "ACTIVITY LOG (TAP LINE TO COPY)"));
        LinearLayout fRow = new LinearLayout(this);
        fRow.setOrientation(LinearLayout.HORIZONTAL);
        btnLogAll = makeMiniFilter(t("Tất cả", "All"), 0);
        btnLogImp = makeMiniFilter(t("MỞ / ĐỔI", "OPEN / CHG"), 1);
        btnLogErr = makeMiniFilter(t("LỖI", "ERROR"), 2);
        Button btnClearLog = new Button(this);
        btnClearLog.setText(t("Xóa", "Clear"));
        btnClearLog.setAllCaps(false);
        btnClearLog.setSingleLine(true);
        btnClearLog.setIncludeFontPadding(false);
        btnClearLog.setMinHeight(0);
        btnClearLog.setMinimumHeight(0);
        btnClearLog.setTextSize(11);
        btnClearLog.setBackground(rounded(Color.parseColor("#F1F5F9"), COL_BORDER, 8));
        btnClearLog.setOnClickListener(v -> { LogStore.clear(this); refreshLogs(); });
        fRow.addView(btnLogAll, miniLp());
        fRow.addView(btnLogImp, miniLp());
        fRow.addView(btnLogErr, miniLp());
        fRow.addView(btnClearLog, miniLp());
        cLog.addView(fRow);

        logContainer = new LinearLayout(this);
        logContainer.setOrientation(LinearLayout.VERTICAL);
        logContainer.setPadding(0, dp(6), 0, 0);
        cLog.addView(logContainer);
        updateLogFilterStyles();
        return newTabScroll(col);
    }

    private Button makeMiniFilter(String label, int mode) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setIncludeFontPadding(false);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextSize(11);
        b.setOnClickListener(v -> {
            logFilter = mode;
            updateLogFilterStyles();
            refreshLogs();
        });
        return b;
    }

    private LinearLayout.LayoutParams miniLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(32), 1f);
        lp.setMargins(dp(2), 0, dp(2), 0);
        return lp;
    }

    private void updateLogFilterStyles() {
        Button[] arr = {btnLogAll, btnLogImp, btnLogErr};
        int[] cols = {COL_CLOSED, COL_CHANGED, COL_ERROR};
        for (int i = 0; i < 3; i++) {
            boolean sel = (logFilter == i);
            arr[i].setTextColor(sel ? Color.WHITE : COL_SUB);
            arr[i].setBackground(rounded(sel ? cols[i] : Color.parseColor("#F1F5F9"), sel ? cols[i] : COL_BORDER, 8));
        }
    }

    private LinearLayout.LayoutParams marginLp(int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38));
        lp.setMargins(0, 0, 0, bottom);
        return lp;
    }

    private void loadConfigIntoUi() {
        etUrls.setText(cfg.getUrls());
        etInterval.setText(String.valueOf(cfg.getIntervalSeconds()));
        cbAllMirrors.setChecked(cfg.isCheckAllMirrors());
        cbTurbo.setChecked(cfg.isTurboHour());
        etGolden.setText(cfg.getGoldenWindow());
        etOpenRx.setText(cfg.getOpenRx());
        etClosedRx.setText(cfg.getClosedRx());
        etMarkers.setText(cfg.getMarkersRx());
        etProxy.setText(cfg.getProxy());
        cbDoH.setChecked(cfg.isUseDoH());
        cbNoVpn.setChecked(cfg.isTryNonVpnFallback());
        cbWebView.setChecked(cfg.isUseWebViewFallback());
        cbWakeLock.setChecked(cfg.isKeepWakeLock());
        cbAutoOpen.setChecked(cfg.isAutoOpenBrowser());

        cbContinuous.setChecked(cfg.isContinuousAlarm());
        cbFullScreen.setChecked(cfg.isFullScreenAlert());
        cbVibrate.setChecked(cfg.isVibrateEnabled());
        etAlertRepeat.setText(String.valueOf(cfg.getAlertRepeatSeconds()));
        etTgToken.setText(cfg.getTgToken());
        etTgChat.setText(cfg.getTgChatId());
        cbTgOpen.setChecked(cfg.isTgOnOpen());
        cbTgErr3.setChecked(cfg.isTgOnError3());
        etWebhook.setText(cfg.getWebhook());

        etRegUser.setText(cfg.getRegUser());
        etRegPass.setText(cfg.getRegPass());
        etRegEmail.setText(cfg.getRegEmail());
        etRegNote.setText(cfg.getRegNote());
        cbAutoCopyUser.setChecked(cfg.isAutoCopyUser());
    }

    private void saveConfigFromUi(boolean showToast) {
        cfg.setUrls(etUrls.getText().toString());
        try { cfg.setIntervalSeconds(Integer.parseInt(etInterval.getText().toString().trim())); } catch (Exception ignored) {}
        cfg.setCheckAllMirrors(cbAllMirrors.isChecked());
        cfg.setTurboHour(cbTurbo.isChecked());
        cfg.setGoldenWindow(etGolden.getText().toString());
        cfg.setOpenRx(etOpenRx.getText().toString());
        cfg.setClosedRx(etClosedRx.getText().toString());
        cfg.setMarkersRx(etMarkers.getText().toString());
        cfg.setProxy(etProxy.getText().toString());
        cfg.setUseDoH(cbDoH.isChecked());
        cfg.setTryNonVpnFallback(cbNoVpn.isChecked());
        cfg.setUseWebViewFallback(cbWebView.isChecked());
        cfg.setKeepWakeLock(cbWakeLock.isChecked());
        cfg.setAutoOpenBrowser(cbAutoOpen.isChecked());

        cfg.setContinuousAlarm(cbContinuous.isChecked());
        cfg.setFullScreenAlert(cbFullScreen.isChecked());
        cfg.setVibrateEnabled(cbVibrate.isChecked());
        try { cfg.setAlertRepeatSeconds(Integer.parseInt(etAlertRepeat.getText().toString().trim())); } catch (Exception ignored) {}
        cfg.setTgToken(etTgToken.getText().toString());
        cfg.setTgChatId(etTgChat.getText().toString());
        cfg.setTgOnOpen(cbTgOpen.isChecked());
        cfg.setTgOnError3(cbTgErr3.isChecked());
        cfg.setWebhook(etWebhook.getText().toString());

        cfg.setRegUser(etRegUser.getText().toString());
        cfg.setRegPass(etRegPass.getText().toString());
        cfg.setRegEmail(etRegEmail.getText().toString());
        cfg.setRegNote(etRegNote.getText().toString());
        cfg.setAutoCopyUser(cbAutoCopyUser.isChecked());

        if (showToast) Toast.makeText(this, t("Đã lưu cấu hình & mã hóa an toàn!", "Settings saved & encrypted!"), Toast.LENGTH_SHORT).show();
    }

    @SuppressLint("SetTextI18n")
    private void refreshHeroAndStats() {
        MonitorService.LiveState s = MonitorService.LIVE;
        int color = COL_IDLE;
        if (s.busy) color = COL_CHECKING;
        else if (s.state == Models.CheckState.OPEN) color = COL_OPEN;
        else if (s.state == Models.CheckState.CLOSED) color = COL_CLOSED;
        else if (s.state == Models.CheckState.CHANGED) color = COL_CHANGED;
        else if (s.state == Models.CheckState.ERROR) color = COL_ERROR;

        boolean turbo = s.running && AppConfig.isInTurboWindow(Calendar.getInstance(), cfg.isTurboHour(), cfg.getGoldenWindow());
        String badge = Strings.stateBadge(this, s.state, s.running, s.busy, turbo);

        heroCard.setBackgroundColor(color);
        if (s.state == Models.CheckState.IDLE && !s.running && !s.busy) {
            tvHeroTitle.setText(t("Sẵn sàng", "Ready"));
        } else {
            tvHeroTitle.setText(s.title);
        }

        if (s.running && !s.busy && s.nextCheckAtMs > 0) {
            long remSec = Math.max(0, (s.nextCheckAtMs - System.currentTimeMillis()) / 1000L);
            tvHeroSub.setText(t("Kiểm tra tiếp sau " + remSec + "s • " + s.lastEngine,
                    "Next check in " + remSec + "s • " + s.lastEngine));
            int pct = s.lastWaitSec > 0 ? Math.max(0, Math.min(100, (int) ((1f - remSec / (float) s.lastWaitSec) * 100))) : 0;
            heroProgress.setProgress(pct);
        } else {
            tvHeroSub.setText(s.state == Models.CheckState.IDLE && !s.running && !s.busy
                    ? t("Bấm Bắt đầu để theo dõi", "Tap Start to begin monitoring")
                    : s.subtitle);
            heroProgress.setProgress(s.busy ? 100 : 0);
        }
        tvHeroBadge.setText(badge);

        if (s.running) {
            btnToggle.setText(t("Dừng theo dõi", "Stop Monitoring"));
            btnToggle.setBackground(rounded(Color.parseColor("#334155"), Color.parseColor("#334155"), 10));
        } else {
            btnToggle.setText(t("Bắt đầu theo dõi", "Start Monitoring"));
            btnToggle.setBackground(rounded(COL_OPEN, COL_OPEN, 10));
        }

        long avgMs = s.successChecks > 0 ? (s.totalLatencyMs / s.successChecks) : 0;
        String pctStr = s.totalChecks > 0 ? Math.round((s.successChecks * 100.0) / s.totalChecks) + "%" : "--";
        tvStats.setText(t("Lượt: " + s.totalChecks + " • Đạt: " + pctStr + " • TB: " + avgMs + " ms",
                "Checks: " + s.totalChecks + " • OK: " + pctStr + " • Avg: " + avgMs + " ms"));

        tvNetBadge.setText(NetworkEngine.describeActiveNetwork(this));

        mirrorRow.removeAllViews();
        for (Models.MirrorStatus m : s.mirrors) {
            int dotCol = COL_IDLE;
            int bg = Color.parseColor("#F1F5F9");
            if (m.state == Models.CheckState.OPEN) { dotCol = COL_OPEN; bg = Color.parseColor("#ECFDF5"); }
            else if (m.state == Models.CheckState.CLOSED) { dotCol = COL_CLOSED; bg = Color.parseColor("#EFF6FF"); }
            else if (m.state == Models.CheckState.CHANGED) { dotCol = COL_CHANGED; bg = Color.parseColor("#FFFBEB"); }
            else if (m.state == Models.CheckState.ERROR) { dotCol = COL_ERROR; bg = Color.parseColor("#FEF2F2"); }

            String shortHost = m.host.startsWith("bbs.") ? m.host.substring(4) : m.host;
            TextView chip = new TextView(this);
            chip.setText("● " + shortHost + " (" + m.elapsedMs + "ms)");
            chip.setTextColor(dotCol);
            chip.setTextSize(11);
            chip.setTypeface(null, Typeface.BOLD);
            chip.setPadding(dp(8), dp(3), dp(8), dp(3));
            chip.setBackground(rounded(bg, COL_BORDER, 99));
            final String u = m.url;
            chip.setOnClickListener(v -> openUrl(u));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, dp(6), 0);
            mirrorRow.addView(chip, lp);
        }
    }

    private void refreshPermissionChecklist() {
        if (checklistBox == null) return;
        checklistBox.removeAllViews();

        boolean notifOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        addChecklistRow(t("Quyền Thông báo (Android 13+)", "Notification Permission (Android 13+)"),
                notifOk, this::requestNotificationPermissionIfNeeded);

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        boolean batteryOk = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        addChecklistRow(t("Bỏ tối ưu pin (chống ngủ nền tắt ứng dụng)", "Ignore Battery Optimization (Anti-Doze)"),
                batteryOk, () -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception ex) {
                        startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    }
                });

        AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        boolean exactOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || (am != null && am.canScheduleExactAlarms());
        addChecklistRow(t("Quyền báo thức chính xác", "Exact Alarm Permission"),
                exactOk, () -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + getPackageName())));
                    }
                });

        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        boolean fsiOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || (nm != null && nm.canUseFullScreenIntent());
        addChecklistRow(t("Báo động toàn màn hình khóa", "Full-Screen Lockscreen Alert"),
                fsiOk, () -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        startActivity(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                Uri.parse("package:" + getPackageName())));
                    }
                });

        boolean dndOk = nm != null && nm.isNotificationPolicyAccessGranted();
        addChecklistRow(t("Quyền vượt chế độ Không làm phiền", "Do Not Disturb Bypass Access"),
                dndOk, () -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));
    }

    private void addChecklistRow(String label, boolean ok, Runnable onFix) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));

        TextView tv = new TextView(this);
        tv.setText((ok ? "✅ " : "⚠️ ") + label);
        tv.setTextColor(ok ? COL_OPEN : COL_ERROR);
        tv.setTextSize(12.5f);
        row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (!ok) {
            Button b = new Button(this);
            b.setText(t("Cấp", "Grant"));
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setIncludeFontPadding(false);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setPadding(dp(10), dp(4), dp(10), dp(4));
            b.setTextSize(11.5f);
            b.setTextColor(Color.WHITE);
            b.setBackground(rounded(COL_CLOSED, COL_CLOSED, 8));
            b.setOnClickListener(v -> {
                try { onFix.run(); }
                catch (Exception ex) { Toast.makeText(this, t("Không mở được cài đặt", "Cannot open settings"), Toast.LENGTH_SHORT).show(); }
            });
            row.addView(b, new LinearLayout.LayoutParams(dp(64), dp(32)));
        }
        checklistBox.addView(row);
    }

    private void refreshLogs() {
        if (logContainer == null) return;
        logContainer.removeAllViews();
        List<Models.LogEntry> entries = LogStore.snapshot(this);
        int shown = 0;
        for (Models.LogEntry e : entries) {
            if (logFilter == 1 && !("MỞ".equals(e.level) || "ĐỔI".equals(e.level))) continue;
            if (logFilter == 2 && !"LỖI".equals(e.level)) continue;
            if (shown++ >= 80) break;

            int col = COL_MUTED;
            if ("MỞ".equals(e.level)) col = COL_OPEN;
            else if ("ĐỔI".equals(e.level)) col = COL_CHANGED;
            else if ("LỖI".equals(e.level)) col = COL_ERROR;
            else if ("ĐÓNG".equals(e.level)) col = COL_CLOSED;
            else if ("TEST".equals(e.level)) col = COL_CHECKING;

            TextView tv = new TextView(this);
            tv.setText(e.line);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextSize(10.5f);
            tv.setTextColor(col);
            tv.setPadding(dp(4), dp(3), dp(4), dp(3));
            tv.setBackgroundColor(shown % 2 == 0 ? Color.parseColor("#F8FAFC") : COL_CARD);
            final String lineCopy = e.line;
            tv.setOnClickListener(v -> {
                if (AlertManager.copyToClipboard(this, t("Nhật ký", "Log"), lineCopy)) {
                    Toast.makeText(this, t("Đã sao chép dòng nhật ký", "Log line copied"), Toast.LENGTH_SHORT).show();
                }
            });
            logContainer.addView(tv);
        }
        if (shown == 0) {
            TextView empty = new TextView(this);
            empty.setText(t("(Chưa có dòng nhật ký phù hợp bộ lọc)", "(No log entries match filter)"));
            empty.setTextColor(COL_MUTED);
            empty.setTextSize(12);
            logContainer.addView(empty);
        }
    }

    private void runDiagnostics() {
        hasDiagResult = true;
        tvDiagOut.setText(t("Đang chẩn đoán toàn bộ tuyến mạng...", "Running full network diagnostics..."));
        final Context appCtx = getApplicationContext();
        bgPool.execute(() -> {
            String report = SelfTestRunner.runDiagnostics(appCtx);
            uiHandler.post(() -> {
                if (isFinishing() || isDestroyed() || tvDiagOut == null) return;
                hasDiagResult = true;
                tvDiagOut.setText(report);
            });
        });
    }

    private void runSelfTest() {
        hasDiagResult = true;
        tvDiagOut.setText(t("Đang chạy 18 kịch bản kiểm thử (chế độ im lặng)...", "Running 18 self-test scenarios (silent mode)..."));
        final Context appCtx = getApplicationContext();
        bgPool.execute(() -> {
            String report = SelfTestRunner.runSelfTestSuite(appCtx);
            LogStore.log(appCtx, "TEST", Strings.t(appCtx, "Hoàn tất bộ kiểm thử Android v", "Completed Android self-test suite v") + AppConfig.APP_VERSION);
            uiHandler.post(() -> {
                if (isFinishing() || isDestroyed() || tvDiagOut == null) return;
                hasDiagResult = true;
                tvDiagOut.setText(report);
                refreshLogs();
            });
        });
    }

    private void testTelegram() {
        String token = cfg.getTgToken();
        String chat = cfg.getTgChatId();
        String proxy = cfg.getProxy();
        if (token.isEmpty() || chat.isEmpty()) {
            Toast.makeText(this, t("Nhập đủ Bot Token và Chat ID trước", "Enter Bot Token and Chat ID first"), Toast.LENGTH_SHORT).show();
            return;
        }
        final Context appCtx = getApplicationContext();
        bgPool.execute(() -> {
            try {
                PushClient.sendTelegram(appCtx, token, chat,
                        "✅ <b>South Plus Watch Android v" + AppConfig.APP_VERSION + ":</b> "
                                + Strings.t(appCtx, "Gửi thử Telegram thành công! Mạng: ", "Telegram test succeeded! Network: ")
                                + HtmlClassifier.escapeHtml(NetworkEngine.describeActiveNetwork(appCtx)), proxy);
                uiHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(appCtx, Strings.t(appCtx, "Đã gửi thử Telegram thành công!", "Telegram test sent!"), Toast.LENGTH_SHORT).show();
                });
            } catch (Exception ex) {
                String msg = NetworkEngine.rootMessage(ex);
                uiHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(appCtx, Strings.t(appCtx, "Lỗi Telegram: ", "Telegram error: ") + msg, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void testWebhook() {
        String hook = cfg.getWebhook();
        String proxy = cfg.getProxy();
        if (hook.isEmpty()) {
            Toast.makeText(this, t("Nhập địa chỉ Webhook trước", "Enter Webhook URL first"), Toast.LENGTH_SHORT).show();
            return;
        }
        final Context appCtx = getApplicationContext();
        bgPool.execute(() -> {
            try {
                PushClient.sendWebhook(appCtx, hook,
                        "✅ South Plus Watch Android v" + AppConfig.APP_VERSION + ": "
                                + Strings.t(appCtx, "Kết nối Webhook thành công!", "Webhook test succeeded!"), proxy);
                uiHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(appCtx, Strings.t(appCtx, "Đã gửi thử Webhook thành công!", "Webhook test sent!"), Toast.LENGTH_SHORT).show();
                });
            } catch (Exception ex) {
                String msg = NetworkEngine.rootMessage(ex);
                uiHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(appCtx, Strings.t(appCtx, "Lỗi Webhook: ", "Webhook error: ") + msg, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void copyFlash(Button btn, String label, String val) {
        if (val == null || val.isEmpty()) {
            Toast.makeText(this, t("Chưa có dữ liệu ", "No data for ") + label, Toast.LENGTH_SHORT).show();
            return;
        }
        if (AlertManager.copyToClipboard(this, label, val)) {
            CharSequence old = btn.getText();
            btn.setText(t("Đã chép!", "Copied!"));
            uiHandler.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()) btn.setText(old);
            }, 1000);
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception ex) {
            Toast.makeText(this, t("Không mở được liên kết", "Cannot open link"), Toast.LENGTH_SHORT).show();
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
        }
    }

    private GradientDrawable rounded(int bg, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setStroke(dp(1), stroke);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }
}
