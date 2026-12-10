package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.SharedPreferences;

import com.github.tvbox.osc.base.App;

import org.json.JSONObject;

/**
 * v2.1.148（Phase 3 题库）：答题解锁的跨进程配置。
 * 题库四参数（每组题量/过关比例/解锁分钟/数学范围）走 MODE_MULTI_PROCESS 原生 prefs——
 * 家长后台在主进程写，答题页在 :watch 进程读（Hawk 单进程缓存跨进程不可见，v2.1.146 的老教训）。
 * 另含 quizActive 时间戳：答题进行中抑制锁页顶门（TimeKeeper/DeviceWatch 两处），
 * 每次出题/按键刷新，5 分钟窗口自动过期，防答题进程被杀后锁死。
 */
public final class QuizPrefs {
    private QuizPrefs() { }

    private static final String PREFS = "study_quiz";
    private static final String K_GROUP = "quiz_group_size";
    private static final String K_PASS = "quiz_pass_rate";
    private static final String K_UNLOCK = "quiz_unlock_min";
    private static final String K_MATH = "quiz_math_max";
    private static final String K_ACTIVE = "quiz_active_ms";
    /** 活动窗口：5 分钟内无刷新视为答题已结束（进程被杀兜底） */
    private static final long ACTIVE_WINDOW_MS = 5L * 60 * 1000;

    private static SharedPreferences p() {
        return App.getInstance().getSharedPreferences(PREFS, Context.MODE_MULTI_PROCESS);
    }

    // ---- 答题四参数 ----
    public static int groupSize() {
        int v = p().getInt(K_GROUP, 10);
        return Math.max(3, Math.min(30, v));
    }
    public static void setGroupSize(int v) { p().edit().putInt(K_GROUP, Math.max(3, Math.min(30, v))).commit(); }

    /** 过关比例（百分比 30-100，默认 70） */
    public static int passRate() {
        int v = p().getInt(K_PASS, 70);
        return Math.max(30, Math.min(100, v));
    }
    public static void setPassRate(int v) { p().edit().putInt(K_PASS, Math.max(30, Math.min(100, v))).commit(); }

    public static int unlockMin() {
        int v = p().getInt(K_UNLOCK, 15);
        return Math.max(3, Math.min(120, v));
    }
    public static void setUnlockMin(int v) { p().edit().putInt(K_UNLOCK, Math.max(3, Math.min(120, v))).commit(); }

    /** 数学口算范围：10 / 20 / 100（一年级默认 20 以内） */
    public static int mathMax() {
        return normalizeMath(p().getInt(K_MATH, 20));
    }
    public static void setMathMax(int v) { p().edit().putInt(K_MATH, normalizeMath(v)).commit(); }
    private static int normalizeMath(int v) { return v >= 100 ? 100 : (v >= 20 ? 20 : 10); }

    // ---- 答题进行中（跨进程锁页抑制）----
    public static void touchActive() {
        try { p().edit().putLong(K_ACTIVE, System.currentTimeMillis()).commit(); } catch (Throwable ignored) { }
    }
    public static void clearActive() {
        try { p().edit().putLong(K_ACTIVE, 0).commit(); } catch (Throwable ignored) { }
    }
    public static boolean quizActive() {
        try {
            long t = p().getLong(K_ACTIVE, 0);
            return t > 0 && System.currentTimeMillis() - t < ACTIVE_WINDOW_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 面板状态快照（StudyApi.fullState 合并展示） */
    public static JSONObject state() {
        JSONObject o = new JSONObject();
        try {
            o.put("quizGroupSize", groupSize());
            o.put("quizPassRate", passRate());
            o.put("quizUnlockMin", unlockMin());
            o.put("quizMathMax", mathMax());
        } catch (Exception ignored) { }
        return o;
    }
}
