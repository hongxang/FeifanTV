package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.SharedPreferences;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * v2.1.146（方案B/设备级管控）：限时数据的跨进程共享存储。
 *
 * ═══ v2.1.192 结构性修复：拆双文件 ═══
 * 老洪实案：面板打开整机管控，转头一看又是关的。
 * 根因（跨进程 SP 全量覆盖竞态）：旧版所有键共用一个 MODE_MULTI_PROCESS 文件，
 * :watch 进程 DeviceWatchService 每秒 setRemainingMs() → commit → SharedPreferences
 * 把【整个内存 map】全量落盘；MODE_MULTI_PROCESS 的重载是异步的（后台线程）——
 * 面板（主进程）刚写入 deviceWatch=true，:watch 下一秒 commit 时内存还是旧 map
 * （deviceWatch=false），全量写盘把 true 冲掉。命中概率≈100%（每秒都在写）。
 * 同一竞态还解释了 v2.1.175 "60改5后余额账目混乱" 与剩余时间离奇回涨。
 *
 * 修复拆分：
 *  - study_cfg（低频配置）：enabled / deviceWatch / dailyLimit——**只主进程写**
 *    （面板操作全在主进程），:watch 进程只读 → 配置永不被秒级计时写盘淹没；
 *  - study_tick（高频计时）：day / remaining / locked / bonus——两进程读写，
 *    内部残余竞态最多影响"这一秒扣没扣"（双进程同时读改写只丢 1 秒），无碍。
 *
 * 迁移：migrateFromHawkIfNeeded 顺带搬迁旧单文件 study_time（v2.1.191 及以前）
 * 的全部键值到双文件；旧文件保留不删（已无任何读写方，留着无害）。
 */
public final class StudyTime {
    private StudyTime() { }

    /** v2.1.192：配置文件（只主进程写） */
    private static final String CFG_PREFS = "study_cfg";
    /** v2.1.192：计时文件（两进程每秒读写） */
    private static final String TICK_PREFS = "study_tick";
    /** v2.1.191 及以前的单文件（只读迁移源，不再写入） */
    private static final String LEGACY_PREFS = "study_time";

    private static final String K_ENABLED = "study_time_enabled";
    private static final String K_DAILY_MIN = "study_daily_limit_min";
    private static final String K_DAY = "study_time_day";
    private static final String K_REMAIN_MS = "study_time_remaining_ms";
    private static final String K_LOCKED = "study_time_locked";
    // v2.1.175：今日赠时记账（答题/解锁加的时长单独累计，面板透明显示"上限+赠时-已用"）
    private static final String K_BONUS_MS = "study_time_bonus_ms";
    private static final String K_DEVICE_WATCH = "study_device_watch";
    private static final long MAX_DAILY_MS = 8L * 3600 * 1000;

    /** 配置文件：面板开关/限额（仅主进程写，:watch 只读）。 */
    private static SharedPreferences cfg() {
        return App.getInstance().getSharedPreferences(CFG_PREFS, Context.MODE_MULTI_PROCESS);
    }

    /** 计时文件：余额/锁态/日期（两进程每秒读写）。 */
    private static SharedPreferences tick() {
        return App.getInstance().getSharedPreferences(TICK_PREFS, Context.MODE_MULTI_PROCESS);
    }

    /**
     * 一次性迁移（两进程都可能首跑，幂等）：
     * ① 旧单文件 study_time（≤v2.1.191）→ 拆搬双文件；
     * ② Hawk（v2.1.143~145）→ 双文件（新装或更早升级路径）。
     * 以 cfg 文件含 K_ENABLED 为"已迁移"标志。 HawkConfig 若无
     * STUDY_DEVICE_WATCH（旧 migrate 写死 false 的坑），经 Hawk.get 容错。
     */
    public static void migrateFromHawkIfNeeded() {
        try {
            if (cfg().contains(K_ENABLED)) return;   // 已迁移/已初始化
            SharedPreferences.Editor cfgE = cfg().edit();
            SharedPreferences.Editor tickE = tick().edit();
            SharedPreferences legacy = App.getInstance()
                    .getSharedPreferences(LEGACY_PREFS, Context.MODE_MULTI_PROCESS);
            boolean hasLegacy = legacy.contains(K_ENABLED) || legacy.contains(K_DAY);
            boolean hasHawk = Hawk.get(HawkConfig.STUDY_TIME_DAY, "").length() > 0
                    || Hawk.get(HawkConfig.STUDY_TIME_REMAINING_MS, 0L) > 0;
            if (!hasLegacy && !hasHawk) {
                // 全新安装：写默认配置（各默认值与旧版 getter 一致）+ 当日空档
                cfgE.putBoolean(K_ENABLED, true);
                cfgE.putBoolean(K_DEVICE_WATCH, false);
                cfgE.putLong(K_DAILY_MIN, 60L);
                tickE.putString(K_DAY, "");
                tickE.putLong(K_REMAIN_MS, 0L);
                tickE.putBoolean(K_LOCKED, false);
                tickE.putLong(K_BONUS_MS, 0L);
                cfgE.commit();
                tickE.commit();
                return;
            }
            SharedPreferences src = hasLegacy ? legacy : null;
            boolean en = src != null && src.contains(K_ENABLED)
                    ? src.getBoolean(K_ENABLED, true)
                    : Hawk.get(HawkConfig.STUDY_TIME_ENABLED, true);
            boolean dw = src != null && src.contains(K_DEVICE_WATCH)
                    ? src.getBoolean(K_DEVICE_WATCH, false)
                    : false;   // Hawk 从未存过 deviceWatch（旧 migrate 写死 false 的语义保持）
            long dailyMin = src != null && src.contains(K_DAILY_MIN)
                    ? src.getLong(K_DAILY_MIN, 60L)
                    : Hawk.get(HawkConfig.STUDY_DAILY_LIMIT_MIN, 60L);
            cfgE.putBoolean(K_ENABLED, en);
            cfgE.putBoolean(K_DEVICE_WATCH, dw);
            cfgE.putLong(K_DAILY_MIN, Math.max(1, Math.min(dailyMin, 8 * 60)));
            String day = src != null && src.contains(K_DAY)
                    ? src.getString(K_DAY, "") : Hawk.get(HawkConfig.STUDY_TIME_DAY, "");
            long remain = src != null && src.contains(K_REMAIN_MS)
                    ? src.getLong(K_REMAIN_MS, 0L)
                    : Hawk.get(HawkConfig.STUDY_TIME_REMAINING_MS, 0L);
            boolean locked = src != null && src.contains(K_LOCKED)
                    ? src.getBoolean(K_LOCKED, false)
                    : Hawk.get(HawkConfig.STUDY_TIME_LOCKED, false);
            long bonus = src != null && src.contains(K_BONUS_MS) ? src.getLong(K_BONUS_MS, 0L) : 0L;
            tickE.putString(K_DAY, day);
            tickE.putLong(K_REMAIN_MS, Math.max(0, remain));
            tickE.putBoolean(K_LOCKED, locked);
            tickE.putLong(K_BONUS_MS, Math.max(0, bonus));
            cfgE.commit();
            tickE.commit();
        } catch (Throwable ignored) { }
    }

    public static String todayKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
    }

    // ═══════════ 配置（study_cfg；只主进程写） ═══════════

    public static boolean timeEnabled() { return cfg().getBoolean(K_ENABLED, true); }
    public static void setTimeEnabled(boolean v) { cfg().edit().putBoolean(K_ENABLED, v).commit(); }

    public static boolean deviceWatchEnabled() { return cfg().getBoolean(K_DEVICE_WATCH, false); }
    public static void setDeviceWatchEnabled(boolean v) { cfg().edit().putBoolean(K_DEVICE_WATCH, v).commit(); }

    public static long dailyLimitMs() {
        long m = cfg().getLong(K_DAILY_MIN, 60L);
        return Math.max(1, Math.min(m, 8 * 60)) * 60000L;
    }
    public static void setDailyLimitMs(long ms) { cfg().edit().putLong(K_DAILY_MIN, ms / 60000L).commit(); }

    // ═══════════ 计时（study_tick；两进程读写） ═══════════

    public static long remainingMs() { return Math.max(0, tick().getLong(K_REMAIN_MS, 0L)); }
    public static void setRemainingMs(long ms) { tick().edit().putLong(K_REMAIN_MS, Math.max(0, ms)).commit(); }

    public static boolean locked() { return tick().getBoolean(K_LOCKED, false); }
    public static void setLocked(boolean v) { tick().edit().putBoolean(K_LOCKED, v).commit(); }

    /** v2.1.175：今日累计赠时（跨天清零） */
    public static long bonusMs() { return Math.max(0, tick().getLong(K_BONUS_MS, 0L)); }
    public static void addBonusMs(long ms) {
        tick().edit().putLong(K_BONUS_MS, bonusMs() + Math.max(0, ms)).commit();
    }

    public static String dayKey() { return tick().getString(K_DAY, ""); }

    /** 跨天重置：余额恢复当日上限、清锁（两进程都会跑，幂等） */
    public static void rollDayIfNeeded() {
        String today = todayKey();
        if (!today.equals(dayKey())) {
            SharedPreferences.Editor e = tick().edit();
            e.putString(K_DAY, today);
            e.putLong(K_REMAIN_MS, dailyLimitMs());
            e.putLong(K_BONUS_MS, 0L);   // v2.1.175：新一天赠时清零
            e.putBoolean(K_LOCKED, false);
            e.commit();
        }
    }

    public static long maxDailyMs() { return MAX_DAILY_MS; }
}
