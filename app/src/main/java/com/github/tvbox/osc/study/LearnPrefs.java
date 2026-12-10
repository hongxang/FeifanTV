package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.SharedPreferences;

import com.github.tvbox.osc.base.App;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 学习活动跨进程标记（v2.1.191）
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 老洪实案：手动锁定后孩子点「答题解锁」，答题页起 1 秒又被锁门盖死。
 * 根因之一是 a11y 掉线→DeviceWatch 盲管（fg=null 判定"亮屏即锁"），
 * 锁态弹门不识别答题/学习页。本类与 QuizPrefs.quizActive 同款机制
 * （MODE_MULTI_PROCESS 时间戳 + 5 分钟窗口），让 :watch 进程的锁门循环
 * 以"学习标记"为最优先豁免依据——不依赖 a11y/使用权限，盲管也可靠。
 *
 * 接入页面（主进程）：StudyActivity / HomeworkMediaActivity /
 * HomeworkImageViewerActivity /（答题页走 QuizPrefs，同语义不同键）。
 * onResume touchActive；onDestroy 仅 isFinishing 时 clear（被锁门
 * 意外盖住不清——防止豁免自杀，靠 5 分钟窗口自然过期兜底）。
 */
public final class LearnPrefs {
    private LearnPrefs() { }

    private static final String PREFS = "study_quiz";   // 与 QuizPrefs 同文件（同进程同实例，少开一个文件）
    private static final String K_LEARN = "learn_active_ms";
    /** 活动窗口：5 分钟无刷新视为学习已结束（进程被杀/异常退出兜底） */
    private static final long ACTIVE_WINDOW_MS = 5L * 60 * 1000;

    private static SharedPreferences p() {
        return App.getInstance().getSharedPreferences(PREFS, Context.MODE_MULTI_PROCESS);
    }

    /** 学习页可见/活跃（主进程调；:watch 每秒读，MODE_MULTI_PROCESS 即时可见）。 */
    public static void touchActive() {
        try { p().edit().putLong(K_LEARN, System.currentTimeMillis()).commit(); } catch (Throwable ignored) { }
    }

    /** 学习页真正退出才清（isFinishing 时调）；被顶门覆盖不清——防豁免自杀。 */
    public static void clearActive() {
        try { p().edit().putLong(K_LEARN, 0).commit(); } catch (Throwable ignored) { }
    }

    /** 学习活动进行中（锁定态最佳豁免依据，盲管模式也可靠）。 */
    public static boolean active() {
        try {
            long t = p().getLong(K_LEARN, 0);
            return t > 0 && System.currentTimeMillis() - t < ACTIVE_WINDOW_MS;
        } catch (Throwable t) {
            return false;
        }
    }
}
