package com.github.tvbox.osc.study;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v2.1.149（Phase 4 语音助手）：语音状态悬浮条（主进程，VoiceService 持有）。
 * Android 5.1 TYPE_PHONE 无需运行时授权（Manifest 已有 SYSTEM_ALERT_WINDOW）。
 * 顶部渐入一条深色圆角横幅：正在听 / 命中指令 / 执行反馈，4 秒自动消失。
 * 语音提示与反馈设计（方案文档）：低打扰、大字、电视机远看清晰。
 */
public class VoiceOverlay {
    /** B 模式静默期更长的展示窗口（等待说话） */
    public static final long SHOW_MS = 4000L;
    public static final long SHOW_MS_TALK = 8000L;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private LinearLayout view;
    private TextView text;
    private Runnable hideRunnable;
    private int accent = 0xFF4FC3F7;

    public VoiceOverlay(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    /** 主线程调用；show 之后接 timeout 毫秒的延迟隐藏 */
    public void show(final String msg, long timeoutMs) {
        main.post(new Runnable() {
            @Override public void run() { showInternal(msg, timeoutMs); }
        });
    }

    private void showInternal(String msg, long timeoutMs) {
        try {
            if (wm == null) wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (view == null) build();
            text.setText(msg);
            if (view.getParent() == null) {
                // Android 5.1：TYPE_PHONE 装机即有权限；API 26+：TYPE_PHONE 废弃须用 APPLICATION_OVERLAY
                // （6.0+ 设备还需要 SYSTEM_ALERT_WINDOW special access，真机目标 5.1 无此环节）
                int type = android.os.Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE;
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.y = dp(48);
                wm.addView(view, lp);
            } else {
                view.setVisibility(android.view.View.VISIBLE);
            }
            if (hideRunnable != null) main.removeCallbacks(hideRunnable);
            hideRunnable = new Runnable() {
                @Override public void run() { hideInternal(); }
            };
            main.postDelayed(hideRunnable, timeoutMs);
        } catch (Throwable t) {
            // overlay 无权限/被系统拒（6.0+ 未授 special access 等）→ Toast 兜底
            try {
                android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) { }
        }
    }

    private void build() {
        view = new LinearLayout(ctx);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE61B2733);
        bg.setCornerRadius(dp(24));
        bg.setStroke(dp(1), accent & 0x66FFFFFF);
        view.setBackground(bg);
        int padH = dp(20), padV = dp(10);
        view.setPadding(padH, padV, padH, padV);

        text = new TextView(ctx);
        text.setTextColor(Color.WHITE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setMaxLines(2);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        view.addView(text, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    public void hide() {
        main.post(new Runnable() {
            @Override public void run() { hideInternal(); }
        });
    }

    private void hideInternal() {
        try {
            if (view != null && view.getParent() != null) {
                wm.removeView(view);
            }
        } catch (Throwable ignored) { }
        if (hideRunnable != null) {
            main.removeCallbacks(hideRunnable);
            hideRunnable = null;
        }
    }

    public void release() {
        hide();
        try {
            if (view != null) view = null;
        } catch (Throwable ignored) { }
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                v, ctx.getResources().getDisplayMetrics()));
    }
}
