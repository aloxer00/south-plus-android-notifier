package com.southpluswatch;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

public class AlarmActivity extends AppCompatActivity {
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null) km.requestDismissKeyguard(this, null);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        String title = getIntent().getStringExtra("title");
        String body = getIntent().getStringExtra("body");
        String url = getIntent().getStringExtra("url");
        int accent = getIntent().getIntExtra("color", Color.parseColor("#059669"));
        if (title == null) title = Strings.t(this, "SOUTH PLUS ĐANG MỞ ĐĂNG KÝ!", "SOUTH PLUS REGISTRATION OPEN!");
        if (body == null) body = "";
        if (url == null) url = "https://south-plus.org/register.php";
        final String targetUrl = url;

        AppConfig cfg = new AppConfig(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(24), dp(36), dp(24), dp(36));
        root.setBackgroundColor(Color.parseColor("#0F172A"));

        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(accent);
        badgeBg.setCornerRadius(dp(99));

        TextView badge = new TextView(this);
        badge.setText(Strings.t(this, "BÁO ĐỘNG KHẨN CẤP", "EMERGENCY ALARM"));
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(12);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(dp(18), dp(8), dp(18), dp(8));
        badge.setBackground(badgeBg);
        root.addView(badge);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(22);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setGravity(Gravity.CENTER);
        tvTitle.setPadding(0, dp(24), 0, dp(12));
        root.addView(tvTitle);

        TextView tvBody = new TextView(this);
        tvBody.setText(body + "\n\n" + targetUrl);
        tvBody.setTextColor(Color.parseColor("#CBD5E1"));
        tvBody.setTextSize(14);
        tvBody.setGravity(Gravity.CENTER);
        tvBody.setPadding(0, 0, 0, dp(32));
        root.addView(tvBody);

        Button btnOpen = makeBtn(Strings.t(this, "MỞ TRANG ĐĂNG KÝ NGAY", "OPEN REGISTRATION PAGE"), accent);
        btnOpen.setOnClickListener(v -> {
            AlertManager.stopAlarm(this);
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)));
            } catch (Exception ex) {
                Toast.makeText(this, Strings.t(this, "Không mở được trình duyệt", "Cannot open browser"), Toast.LENGTH_SHORT).show();
            }
            finish();
        });
        root.addView(btnOpen, lpFull(dp(12)));

        LinearLayout copyRow = new LinearLayout(this);
        copyRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnUser = makeBtn(Strings.t(this, "Chép tên ĐN", "Copy User"), Color.parseColor("#334155"));
        btnUser.setOnClickListener(v -> {
            if (AlertManager.copyToClipboard(this, Strings.t(this, "Tên đăng nhập", "Username"), cfg.getRegUser())) {
                btnUser.setText(Strings.t(this, "Đã chép tên ĐN!", "Copied User!"));
            } else {
                Toast.makeText(this, Strings.t(this, "Chưa lưu tên đăng nhập", "No saved Username"), Toast.LENGTH_SHORT).show();
            }
        });
        Button btnPass = makeBtn(Strings.t(this, "Chép mật khẩu", "Copy Pass"), Color.parseColor("#334155"));
        btnPass.setOnClickListener(v -> {
            if (AlertManager.copyToClipboard(this, Strings.t(this, "Mật khẩu", "Password"), cfg.getRegPass())) {
                btnPass.setText(Strings.t(this, "Đã chép mật khẩu!", "Copied Pass!"));
            } else {
                Toast.makeText(this, Strings.t(this, "Chưa lưu mật khẩu", "No saved Password"), Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams half1 = new LinearLayout.LayoutParams(0, dp(50), 1f);
        half1.setMargins(0, 0, dp(6), 0);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(50), 1f);
        half2.setMargins(dp(6), 0, 0, 0);
        copyRow.addView(btnUser, half1);
        copyRow.addView(btnPass, half2);
        root.addView(copyRow, lpFull(dp(12)));

        Button btnStop = makeBtn(Strings.t(this, "TẮT CHUÔNG & ĐÓNG", "STOP ALARM & CLOSE"), Color.parseColor("#DC2626"));
        btnStop.setOnClickListener(v -> {
            AlertManager.stopAlarm(this);
            finish();
        });
        root.addView(btnStop, lpFull(0));

        setContentView(root);
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) {
            AlertManager.stopAlarm(this);
        }
        super.onDestroy();
    }

    private Button makeBtn(String text, int bgColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(null, Typeface.BOLD);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bgColor);
        d.setCornerRadius(dp(14));
        b.setBackground(d);
        return b;
    }

    private LinearLayout.LayoutParams lpFull(int bottomMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(54));
        lp.setMargins(0, 0, 0, bottomMargin);
        return lp;
    }
}
