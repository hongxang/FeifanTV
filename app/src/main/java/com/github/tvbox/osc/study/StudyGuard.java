package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * v2.1.173（对齐题了个题 SystemSettingsGuard/Foreground 机制，本地重写）：
 *  - 系统设置拦截：管控/锁态期间孩子进"设置"也拦（防强停应用、卸载、关无障碍——
 *    一击毙命口子）；家长面板密码验证后放行 120 秒；
 *  - transient 窗口包名单：systemui/权限弹窗/安装器不覆盖前台缓存、不计时误判；
 *  - 防篡改标记：检测到卸载本应用/关无障碍的尝试后 60s 内强化拦截。
 * 参考 StudyOnTV（题了个题，个人家庭使用）机制，代码为本地实现。
 */
public final class StudyGuard {

    private StudyGuard() { }

    /** 家长验证放行时长（题了个题 GRACE_MS 同义） */
    public static final long GRACE_MS = 120_000L;

    /** 系统临时窗口包（TYPE_WINDOW_STATE_CHANGED 会抢前台但不是"孩子在用的应用"） */
    private static final Set<String> TRANSIENT;
    static {
        Set<String> s = new HashSet<>();
        s.add("com.android.systemui");
        s.add("android");
        s.add("com.android.permissioncontroller");
        s.add("com.google.android.permissioncontroller");
        s.add("com.android.packageinstaller");
        s.add("com.google.android.packageinstaller");
        TRANSIENT = Collections.unmodifiableSet(s);
    }

    public static boolean isTransient(String pkg) {
        return pkg != null && TRANSIENT.contains(pkg);
    }

    // ---- 系统设置识别 ----

    private static volatile boolean sResolved = false;
    private static Set<String> sSettingsPkgs = Collections.emptySet();

    private static void ensureResolved(Context ctx) {
        if (sResolved) return;
        synchronized (StudyGuard.class) {
            if (sResolved) return;
            Set<String> set = new HashSet<>();
            set.add("com.android.settings");
            set.add("com.android.tv.settings");
            set.add("com.google.android.tv.settings");
            try {
                PackageManager pm = ctx.getPackageManager();
                String self = ctx.getPackageName();
                pm.resolveActivity(new Intent(Settings.ACTION_SETTINGS), 0);
                java.util.List<Intent> probes = new java.util.ArrayList<>();
                probes.add(new Intent(Settings.ACTION_SETTINGS));
                probes.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", self, null)));
                probes.add(new Intent(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS));
                probes.add(new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS));
                for (Intent it : probes) {
                    try {
                        ResolveInfo ri = pm.resolveActivity(it, 0);
                        if (ri != null && ri.activityInfo != null) {
                            String p = ri.activityInfo.packageName;
                            if (p != null && !p.isEmpty() && !"android".equals(p) && !p.equals(self)) set.add(p);
                        }
                    } catch (Throwable ignored) { }
                }
            } catch (Throwable ignored) { }
            sSettingsPkgs = set;
            sResolved = true;
        }
    }

    public static boolean isSettings(Context ctx, String pkg) {
        if (pkg == null) return false;
        ensureResolved(ctx);
        return sSettingsPkgs.contains(pkg);
    }

    // ---- 家长验证放行窗口（跨进程：主进程写 prefs，:watch 进程读）----

    private static volatile long sGraceUntil = 0L;

    /** 家长密码验证通过：放行设置 120 秒（主进程调用；写共享 prefs 供 :watch 读） */
    public static void grantSettings(long nowElapsed) {
        sGraceUntil = nowElapsed + GRACE_MS;
        sTamperAt = 0L;
        try {
            Context ctx = com.github.tvbox.osc.base.App.getInstance();
            if (ctx != null) ctx.getSharedPreferences("study_watch", Context.MODE_MULTI_PROCESS)
                    .edit().putLong("settingsGraceUntilElapsed", sGraceUntil).commit();
        } catch (Throwable ignored) { }
    }

    public static void revokeSettings() {
        sGraceUntil = 0L;
        sTamperAt = 0L;
        try {
            Context ctx = com.github.tvbox.osc.base.App.getInstance();
            if (ctx != null) ctx.getSharedPreferences("study_watch", Context.MODE_MULTI_PROCESS)
                    .edit().remove("settingsGraceUntilElapsed").commit();
        } catch (Throwable ignored) { }
    }

    /** 放行窗口是否有效（读静态缓存 + 共享 prefs 双通道；:watch 进程无静态值走 prefs） */
    public static boolean settingsGraceActive(long nowElapsed) {
        if (sGraceUntil > 0 && nowElapsed < sGraceUntil) return true;
        try {
            Context ctx = com.github.tvbox.osc.base.App.getInstance();
            if (ctx != null) {
                long until = ctx.getSharedPreferences("study_watch", Context.MODE_MULTI_PROCESS)
                        .getLong("settingsGraceUntilElapsed", 0L);
                return until > 0 && nowElapsed < until;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    // ---- 防篡改标记（卸载本应用 / 关无障碍尝试）----

    private static volatile long sTamperAt = 0L;
    private static final long TAMPER_MAX_MS = 60_000L;

    /**
     * 锁态/管控期间，系统设置是否也要拦回去。
     * 家长验证放行窗口内、或整机管控总开关关闭时放行。
     */
    public static boolean shouldBlockSettings(Context ctx, long nowElapsed) {
        if (!StudyTime.locked() && !StudyTime.deviceWatchEnabled()) return false;
        if (settingsGraceActive(nowElapsed)) return false;
        return true;
    }

    /** a11y 捕获到卸载本应用弹窗时调用：标记篡改尝试，让设置拦截立即强化 */
    public static boolean onPotentialTamper(Context ctx) {
        try {
            if (StudyTime.deviceWatchEnabled() && !settingsGraceActive(SystemClock.elapsedRealtime())) {
                sTamperAt = SystemClock.elapsedRealtime();
                DeviceWatchService.ensureRunning(ctx, "tamper_guard");
                return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    public static boolean tamperActive(long nowElapsed) {
        long at = sTamperAt;
        if (at <= 0) return false;
        if (nowElapsed - at >= TAMPER_MAX_MS) {
            sTamperAt = 0L;
            return false;
        }
        return true;
    }
}
