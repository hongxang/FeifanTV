package com.github.tvbox.osc.study;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.ActivityManager;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import com.github.tvbox.osc.R;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v2.1.146（方案B）：整机管控前台服务，独立 :watch 进程。
 * v2.1.173（对齐题了个题 StudyOnTV 最新代码大改，本地重写）：
 *  - 事件驱动锁门：WatchAccessibilityService 窗口切换事件瞬间触发重查（onForegroundChanged），
 *    逃逸窗口从 5s → 亚秒；1s tick 只做兜底；
 *  - 前台识别四级：a11y 事件缓存(30min 保鲜) → rootInActiveWindow 实时 → 使用情况 → 盲管；
 *  - 系统设置拦截：锁态/管控下孩子进设置也锁（防强停/卸载/关无障碍——一击毙命口子），
 *    家长面板密码验证后放行 120s（StudyGuard）；
 *  - 静音背书：只有 LockActivity 真正 onResume 才静音；门被切走立即解除（防静音卡死）；
 *  - 心跳补扣：计时中每 5s 落盘心跳（elapsed+uptime 双时钟），服务复活时
 *    min(elapsed差, uptime差) 补扣被杀期间观看时长（60min 封顶，双时钟剔除深睡）；
 *  - 长按 Home 电视视频黑洞：桌面持焦但音频在放 → 照计时（v2.1.146 已有，保留）。
 * 参考 StudyOnTV（题了个题，个人家庭使用）的 GateService/WatchGap 机制，代码为本地重写。
 */
public class DeviceWatchService extends Service {
    private static final long TICK_MS = 1000L;
    private static final long LOCK_LAUNCH_THROTTLE_MS = 800L;   // v2.1.173：5s→0.8s（事件驱动后可激进）
    private static final long BEAT_MS = 5000L;                  // v2.1.173：心跳周期
    private static final long GAP_MAX_MS = 60L * 60 * 1000;     // 单次补扣封顶
    public static final String SELF = "com.laohong.tv";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            try { tick(); } catch (Throwable ignored) { }
            if (running) handler.postDelayed(this, TICK_MS);
        }
    };
    private boolean running = false;
    private static volatile long sLastLockLaunch = 0L;

    // ---- v2.1.173：心跳补扣（WatchGap） ----
    private long lastBeatElapsed = 0L, lastBeatUptime = 0L;
    private boolean beatCounting = false;

    // ---- v2.1.173：静音背书 ----
    private boolean muteTaken = false;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startGuard();
        recoverWatchGap();
        return START_STICKY;
    }

    private void startGuard() {
        if (running) return;
        running = true;
        startForeground(9902, buildNotification());
        handler.post(ticker);
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacks(ticker);
        releaseMute();
        super.onDestroy();
    }

    // ===== 事件驱动入口（a11y 窗口切换瞬间调用）=====

    private static volatile DeviceWatchService sInstance;

    public static void onForegroundChanged(Context ctx) {
        DeviceWatchService svc = sInstance;
        if (svc != null) {
            svc.handler.post(svc::checkNow);
        } else {
            ensureRunning(ctx, "a11y_event");
        }
    }

    public static void ensureRunning(Context ctx, String via) {
        try {
            Intent it = new Intent(ctx, DeviceWatchService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(it);
            else ctx.startService(it);
        } catch (Throwable ignored) { }
    }

    private void checkNow() {
        try {
            tick();
            lastImmediateAt = SystemClock.elapsedRealtime();
        } catch (Throwable ignored) { }
    }

    private volatile long lastImmediateAt = 0L;

    // ===== 主循环 =====

    private void tick() {
        // v2.1.174：后台清理独立于限时开关——只开清理不做计量
        boolean watch = StudyTime.timeEnabled() && StudyTime.deviceWatchEnabled();
        boolean bgClean = StudyStore.get().isBgClean();
        if (!watch && !bgClean) {
            releaseMute();
            stopSelf();
            return;
        }
        if (bgClean) maybeBgClean();
        if (!watch) return;
        StudyTime.rollDayIfNeeded();
        String fg = resolveForeground();
        boolean screenOn = screenOn();
        long now = SystemClock.elapsedRealtime();

        boolean settingsBlocked = StudyGuard.shouldBlockSettings(this, now)
                && (fg != null && StudyGuard.isSettings(this, fg));
        // v2.1.173：家长验证放行窗口内——锁门对"设置"退让（grace 挂起一切拦截；
        // 题了个题 SystemSettingsGuard.active 同义：时间未过不弹门不静音）
        boolean settingsGrace = StudyGuard.settingsGraceActive(now);

        if ((StudyTime.locked() || settingsBlocked || StudyGuard.tamperActive(now)) && !settingsGrace) {
            // v2.1.148：答题页进行中不顶门；v2.1.191 补学习页同豁免（老洪需求：
            // 手动锁定但学习能进）——豁免靠跨进程活跃标记，a11y 掉线盲管
            // （fg=null）时依然可靠
            if (QuizPrefs.quizActive() || LearnPrefs.active()) return;
            boolean gateExempt = gateExempt(fg);
            if (fg == null ? screenOn : (!gateExempt && !fg.equals(SELF))) {
                ensureLockShown();
            }
            enforceMuteIfGateVisible();
            return;
        }

        // 计时判定：亮屏 + 前台非豁免非自己（识别不到=盲管亮屏即计）
        boolean active = screenOn && (fg == null || (!consumeExempt(fg) && !fg.equals(SELF)));
        // StudyOnTV 实战经验（TCL 案）：前台判成桌面但音乐在放=误判，照计
        if (!active && fg != null && isLauncher(fg) && isMusicActive()) active = true;
        if (!active) {
            beatWatch(false);
            releaseMute();
            return;
        }

        long remain = StudyTime.remainingMs() - TICK_MS;
        if (remain <= 0) {
            remain = 0;
            StudyTime.setLocked(true);
        }
        StudyTime.setRemainingMs(remain);
        beatWatch(true);
        if (StudyTime.locked()) {
            ensureLockShown();
            enforceMuteIfGateVisible();
        }
    }

    private void ensureLockShown() {
        // v2.1.191：双重兜底收口——答题/学习进行中一律不弹门（即使调用方
        // 漏判也在这里拦住；老洪实案：点答题 1 秒又被锁）
        if (QuizPrefs.quizActive() || LearnPrefs.active()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - sLastLockLaunch < LOCK_LAUNCH_THROTTLE_MS) return;
        sLastLockLaunch = now;
        try {
            Intent it = new Intent(this, LockActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(it);
        } catch (Throwable ignored) { }
    }

    // ---- v2.1.173：静音背书（门真可见才静音；不可见立即解除） ----

    private void enforceMuteIfGateVisible() {
        if (LockActivity.isGateVisible()) {
            takeMute();
        } else {
            releaseMute();
        }
    }

    private void takeMute() {
        if (muteTaken) return;
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            am.setStreamMute(AudioManager.STREAM_MUSIC, true);
            muteTaken = true;
        } catch (Throwable ignored) { }
    }

    private void releaseMute() {
        if (!muteTaken) return;
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.setStreamMute(AudioManager.STREAM_MUSIC, false);
        } catch (Throwable ignored) { }
        muteTaken = false;
    }

    // ---- v2.1.173：心跳补扣（题了个题 WatchGap 同义纯算法） ----

    private void beatWatch(boolean counting) {
        long nowElapsed = SystemClock.elapsedRealtime();
        long nowUptime = SystemClock.uptimeMillis();
        boolean due = (counting && (lastBeatElapsed <= 0 || nowElapsed - lastBeatElapsed >= BEAT_MS))
                || (!counting && beatCounting);
        if (!due) return;
        lastBeatElapsed = nowElapsed;
        lastBeatUptime = nowUptime;
        beatCounting = counting;
        try {
            getSharedPreferences("study_watch", MODE_MULTI_PROCESS).edit()
                    .putBoolean("beatActive", counting)
                    .putLong("beatElapsed", nowElapsed)
                    .putLong("beatUptime", nowUptime)
                    .putLong("beatAtWall", System.currentTimeMillis())
                    .commit();
        } catch (Throwable ignored) { }
    }

    /** 服务复活：按双时钟差补扣被杀期间观看时长（深睡不补，重启不补，封顶60min） */
    private void recoverWatchGap() {
        try {
            android.content.SharedPreferences sp = getSharedPreferences("study_watch", MODE_MULTI_PROCESS);
            if (!sp.getBoolean("beatActive", false)) return;
            long lastElapsed = sp.getLong("beatElapsed", 0L);
            long lastUptime = sp.getLong("beatUptime", 0L);
            sp.edit().putBoolean("beatActive", false).commit();
            if (lastElapsed <= 0 || lastUptime <= 0) return;
            long nowElapsed = SystemClock.elapsedRealtime();
            long nowUptime = SystemClock.uptimeMillis();
            if (nowElapsed < lastElapsed || nowUptime < lastUptime) return;   // 重启
            long awake = Math.min(nowElapsed - lastElapsed, nowUptime - lastUptime);
            if (awake <= 1000L) return;
            long gapMs = Math.min(awake, GAP_MAX_MS);
            long remain = StudyTime.remainingMs() - gapMs;
            if (remain <= 0) {
                remain = 0;
                StudyTime.setLocked(true);
            }
            StudyTime.setRemainingMs(remain);
            com.github.tvbox.osc.base.App.trace("整机守护：进程空档补扣 " + (gapMs / 1000) + " 秒");
        } catch (Throwable ignored) { }
    }

    // ---- v2.1.174：后台清理（抑制其它应用自启闹腾）----

    /** 默认黑名单：TCL 开机广告/瀑布流推荐/全网搜索推广（v2.1.174 已在电视上 pm hide，
      * 这里做进程级兜底；面板开关开启后生效，可换成别的流氓包） */
    private static final String[] BG_BLACKLIST = {
            "com.tcl.bootadservice",
            "com.tcl.waterfall.resource",
            "com.tcl.wholenetsearch",
            "com.tcl.appmarket2"
    };
    private long lastBgCleanAt = 0L;

    private void maybeBgClean() {
        try {
            long now = SystemClock.elapsedRealtime();
            // 开机前 2 分钟每 20s 重点压制自启；之后每 5 分钟一轮
            long interval = now < 120_000L ? 20_000L : 300_000L;
            if (now - lastBgCleanAt < interval) return;
            lastBgCleanAt = now;
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            for (String p : BG_BLACKLIST) {
                try { am.killBackgroundProcesses(p); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }

    // ---- 前台识别（a11y 缓存 → rootInActiveWindow → 使用情况 → 盲管）----

    private String resolveForeground() {
        try {
            if (WatchAccessibilityService.isRunning()) {
                String fg = WatchAccessibilityService.currentForeground();
                if (fg != null && !fg.isEmpty()) return fg;
                // v2.1.173：缓存陈旧时实时读活动窗口（长驻 App 无切窗事件兜底）
                String live = WatchAccessibilityService.activeWindowPackage(this);
                if (live != null && !live.isEmpty()) return live;
                return null;   // a11y 在跑但拿不到 → 不降级使用情况（题了个题同款：a11y 优先级内闭环）
            }
        } catch (Throwable ignored) { }
        return queryUsageForeground();
    }

    private String queryUsageForeground() {
        try {
            UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long now = System.currentTimeMillis();
            UsageEvents events = usm.queryEvents(now - 3600000L, now);
            if (events == null) return null;
            UsageEvents.Event e = new UsageEvents.Event();
            String lastPkg = null;
            while (events.hasNextEvent()) {
                events.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    String p = e.getPackageName();
                    if (p != null && !p.equals(SELF) && !StudyGuard.isTransient(p)) lastPkg = p;
                }
            }
            return lastPkg;
        } catch (Throwable t) {
            return null; // 无使用情况权限 → 盲管
        }
    }

    // ---- 豁免名单（v2.1.173：设置不再无条件豁免——锁态拦设置，计时照旧豁免）----

    private static volatile Set<String> sLaunchers;

    private boolean consumeExempt(String pkg) {
        return pkg.startsWith("com.android.systemui")
                || pkg.contains("packageinstaller")
                || isLauncher(pkg);
        // 注意：com.android.settings 不再豁免——管控/锁态由 StudyGuard.shouldBlockSettings 拦
    }

    /** 门显示豁免（计时豁免同款 + 含自己；设置由 settingsBlocked 分支强化拦截） */
    private boolean gateExempt(String pkg) {
        return pkg.startsWith("com.android.systemui")
                || pkg.contains("packageinstaller");
    }

    private boolean isLauncher(String pkg) {
        try {
            if (sLaunchers == null) {
                Set<String> set = new HashSet<>();
                PackageManager pm = getPackageManager();
                Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                List<ResolveInfo> ris = pm.queryIntentActivities(home, 0);
                if (ris != null) for (ResolveInfo ri : ris) {
                    if (ri.activityInfo != null && ri.activityInfo.packageName != null)
                        set.add(ri.activityInfo.packageName);
                }
                sLaunchers = set;
            }
            return sLaunchers.contains(pkg);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- 系统状态 ----

    private boolean screenOn() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isInteractive();
        } catch (Throwable t) {
            return true;
        }
    }

    private boolean isMusicActive() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.isMusicActive();
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- 常驻通知 ----

    private Notification buildNotification() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel("study_watch", "整机守护", NotificationManager.IMPORTANCE_MIN);
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.createNotificationChannel(ch);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, "study_watch")
                    : new Notification.Builder(this);
            b.setContentTitle("非凡TV")
                    .setContentText("整机守护运行中")
                    .setSmallIcon(R.drawable.app_icon)
                    .setOngoing(true);
            Intent it = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (it != null) {
                b.setContentIntent(PendingIntent.getActivity(this, 0, it,
                        Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE
                                : PendingIntent.FLAG_UPDATE_CURRENT));
            }
            return b.build();
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        // v2.1.192：:watch 进程也要跑双文件迁移（幂等）——否则升级首启时本进程
        // 读空 cfg 误判 deviceWatch=false 而自杀，直到主进程跑过迁移才有机会复活
        try { StudyTime.migrateFromHawkIfNeeded(); } catch (Throwable ignored) { }
    }
}
