package com.github.tvbox.osc.study;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

/**
 * v2.1.146（方案B）：开机自启整机守护。
 * 电视开机时若家长后台已开启「整机管控」，直接拉起 :watch 守护服务——
 * 不依赖用户先打开非凡TV（孩子开电视就能被管控）。
 * v2.1.174（参考 Aerial「开机自动进入」）：面板开关「开机自动打开非凡TV」开启时，
 * BOOT_COMPLETED 后延时 8 秒自动拉起首页（Android 5.1 允许后台启动 Activity；
 * 该限制从 Android 10 才开始；延时等系统稳定避免被 TCL 桌面顶回去）。
 */
public class StudyBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        try {
            if (StudyTime.timeEnabled() && StudyTime.deviceWatchEnabled()) {
                androidx.core.content.ContextCompat.startForegroundService(context, new Intent(context, DeviceWatchService.class));
            }
        } catch (Throwable ignored) { }
        // v2.1.174：开机自动打开非凡TV（面板开关；默认关）
        try {
            if (StudyStore.get().isBootLaunch()) {
                final Context app = context.getApplicationContext();
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override public void run() {
                        try {
                            Intent it = new Intent();
                            it.setClassName(app.getPackageName(),
                                    "com.github.tvbox.osc.ui.activity.HomeActivity");
                            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            app.startActivity(it);
                            com.github.tvbox.osc.base.App.trace("开机自启：已拉起非凡TV首页");
                        } catch (Throwable ignored) { }
                    }
                }, 2000L);   // v2.1.180：8s→2s 保底（a11y 抢跑通道通常更早到达）
            }
        } catch (Throwable ignored) { }
        // v2.1.149：A 模式常驻唤醒开机自启（B 模式按键说话无需常驻，按下才拉服务）
        try {
            if (VoicePrefs.wakeEnabled()) {
                context.startService(new Intent(context, VoiceService.class));
            }
        } catch (Throwable ignored) { }
    }
}