package com.github.tvbox.osc.study;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.util.HawkConfig;

import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.EventBus;
import org.json.JSONObject;

/**
 * v2.1.143：应用内限时管控（主进程侧）。
 * v2.1.146（方案B）：余额/锁态迁移到共享 StudyTime（多进程 SharedPreferences）——
 * 前台=非凡TV 时由本类扣时；前台=其它 App 时由 :watch 进程的 DeviceWatchService 扣时，
 * 两边条件互斥，不会双扣。锁态共享：谁先耗尽谁弹门（同一个 LockActivity）。
 */
public class TimeKeeper implements Application.ActivityLifecycleCallbacks {
    private static final long TICK_MS = 1000L;

    private static TimeKeeper instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            try { tick(); } catch (Throwable ignored) { }
            handler.postDelayed(this, TICK_MS);
        }
    };
    /** 应用前台 Activity 计数（onActivityStarted/Stopped），>0 即应用可见 */
    private int startedCount = 0;
    /** 上次弹门时间：5 秒节流（防锁态下每秒重弹风暴） */
    private long lastLockLaunch = 0L;
    /** v2.1.147：当前前台 Activity 类名（onActivityResumed/Paused 记录，用于抄作业豁免判定） */
    private volatile String resumedActivity;

    public static synchronized TimeKeeper get() {
        if (instance == null) instance = new TimeKeeper();
        return instance;
    }

    public void init() {
        App.getInstance().registerActivityLifecycleCallbacks(this);
        handler.post(ticker);
    }

    @Override public void onActivityStarted(Activity activity) { startedCount++; }
    @Override public void onActivityStopped(Activity activity) { if (startedCount > 0) startedCount--; }
    @Override public void onActivityResumed(Activity activity) {
        // v2.1.147（老洪指定）：抄作业不计时——记录前台页，学习频道/看图页豁免扣时
        resumedActivity = activity.getClass().getName();
    }
    @Override public void onActivityPaused(Activity activity) {
        if (activity.getClass().getName().equals(resumedActivity)) resumedActivity = null;
    }
    @Override public void onActivityCreated(Activity a, Bundle b) { }
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
    @Override public void onActivityDestroyed(Activity a) { }

    private void tick() {
        if (!StudyTime.timeEnabled()) {
            if (StudyTime.locked()) { StudyTime.setLocked(false); publish("disabled"); }
            return;
        }
        StudyTime.rollDayIfNeeded();
        if (StudyTime.locked()) {
            // 应用内前台（startedCount>0）即门应可见；被切走后由 DeviceWatch 顶门
            // v2.1.148：答题页（:watch 进程）进行中不顶门；v2.1.191：学习页
            // （主进程前台）同豁免——手动锁定但学习/答题能进
            if (startedCount > 0 && !QuizPrefs.quizActive()
                    && !LearnPrefs.active() && !isStudyPage()) {
                ensureLockShown();
            }
            return;
        }
        // 只在非凡TV 前台时计时（整机场景由 DeviceWatchService 计）
        if (startedCount <= 0) return;
        // v2.1.147（老洪指定）：抄作业不计时——孩子在学习频道/看图页抄作业时不扣观看时间
        //（锁态不豁免：已锁还是要家长解锁；整机管控侧 fg=非凡TV 时本就归本类管，豁免于此即全覆盖）
        if (homeworkExempt() && isStudyPage()) return;
        long remain = StudyTime.remainingMs() - TICK_MS;
        if (remain <= 0) { remain = 0; StudyTime.setLocked(true); }
        StudyTime.setRemainingMs(remain);
        if (StudyTime.locked()) { publish("locked"); ensureLockShown(); }
    }

    private void ensureLockShown() {
        // v2.1.191：答题/学习进行中一律不弹门（与 DeviceWatch 收口同款，
        // 老洪实案：点答题 1 秒又被锁的竞象兑底）
        if (QuizPrefs.quizActive() || LearnPrefs.active()) return;
        long now = System.currentTimeMillis();
        if (now - lastLockLaunch < 5000L) return;
        lastLockLaunch = now;
        try {
            Context c = App.getInstance();
            Intent it = new Intent(c, LockActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            c.startActivity(it);
        } catch (Exception ignored) { }
    }

    private void publish(String state) {
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_STUDY_LOCK_CHANGED, state));
    }

    // ---- 家长后台动作（经 StudyApi 调用，主进程内执行）----
    /** v2.1.147：抄作业不计时开关（默认开） */
    public static boolean homeworkExempt() {
        try { return Hawk.get(HawkConfig.STUDY_HOMEWORK_EXEMPT, true); } catch (Throwable t) { return true; }
    }
    public void setHomeworkExempt(boolean on) {
        try { Hawk.put(HawkConfig.STUDY_HOMEWORK_EXEMPT, on); } catch (Throwable ignored) { }
    }
    /** 前台是否为学习频道页或作业看图页 */
    private boolean isStudyPage() {
        String a = resumedActivity;
        return a != null && (a.endsWith(".study.StudyActivity") || a.endsWith(".study.HomeworkImageViewerActivity"));
    }
    public void unlock(int minutes) {
        StudyTime.rollDayIfNeeded();
        if (minutes > 0) {
            // v2.1.175：赠时仍封 8h 绝对上限（可以超日上限——解锁本来就是这个语义），
            // 但单独记账 bonus，面板显示"上限+赠时-已用=剩余"账目透明
            long v = Math.min(StudyTime.remainingMs() + minutes * 60000L, StudyTime.maxDailyMs());
            StudyTime.setRemainingMs(v);
            StudyTime.addBonusMs(minutes * 60000L);
        }
        StudyTime.setLocked(false);
        publish("unlocked");
    }
    public void lockNow() {
        // v2.1.191（老洪指定语义：手动锁定=今日额度没收）：可用时间清 0 ——
        // 锁定后只能靠答题解锁赚时间；明早 rollDay 自动重置。
        // 误锁可面板「解锁并赠时」恢复。
        StudyTime.rollDayIfNeeded();
        StudyTime.setRemainingMs(0);
        StudyTime.setLocked(true);
        publish("locked");
        ensureLockShown();
    }
    public void setDailyLimit(int minutes) {
        long old = StudyTime.dailyLimitMs();
        long m = Math.max(1, Math.min(minutes, 8 * 60)) * 60000L;
        StudyTime.setDailyLimitMs(m);
        // v2.1.175（老洪实案：60改5后余额显示14分钟）：按差额调整后必须
        // 封顶到【新上限】——旧实现封的是 8h 绝对上限，改小上限后余额可以
        // 超过新上限（再叠上解锁赠时，账目彻底看不懂）。
        // 语义现在清晰：已用时长永远保留，剩余 = min(剩余+差额, 新上限)，最低 0。
        long delta = m - old;
        long v = StudyTime.remainingMs() + delta;
        v = Math.max(0, Math.min(v, m));
        StudyTime.setRemainingMs(v);
        if (StudyTime.locked() && v > 0) { StudyTime.setLocked(false); publish("unlocked"); }
    }
    public void setEnabled(boolean on) {
        StudyTime.setTimeEnabled(on);
        if (!on) { StudyTime.setLocked(false); publish("disabled"); }
        // 同步启停整机守护
        syncDeviceWatch();
    }
    /** 按开关状态启停 :watch 守护服务（主进程上下文；<O 走 startService，O+ 走前台服务） */
    public void syncDeviceWatch() {
        try {
            Context c = App.getInstance();
            if (StudyTime.timeEnabled() && StudyTime.deviceWatchEnabled()) {
                androidx.core.content.ContextCompat.startForegroundService(c, new Intent(c, DeviceWatchService.class));
            } else {
                c.stopService(new Intent(c, DeviceWatchService.class));
            }
        } catch (Exception ignored) { }
    }

    // ---- 状态快照（面板展示）----
    public JSONObject state() {
        JSONObject o = new JSONObject();
        try {
            o.put("timeEnabled", StudyTime.timeEnabled());
            o.put("dailyLimitMinutes", StudyTime.dailyLimitMs() / 60000L);
            o.put("remainingMinutes", Math.max(0, StudyTime.remainingMs() / 60000L));
            // v2.1.175：账目透明——今日赠时（答题/解锁加的）与已用时长
            o.put("bonusMinutes", StudyTime.bonusMs() / 60000L);
            o.put("usedMinutes", Math.max(0, (StudyTime.dailyLimitMs() + StudyTime.bonusMs() - StudyTime.remainingMs()) / 60000L));
            o.put("locked", StudyTime.locked());
            o.put("deviceWatchEnabled", StudyTime.deviceWatchEnabled());
            o.put("homeworkExempt", homeworkExempt());
            // v2.1.146：无障碍服务已挂 :watch 进程，主进程静态 isRunning 读不到——
            // 面板展示改用系统设置层面的判断（跨进程准确）
            o.put("accessibilityOn", WatchAccessibilityService.isA11yEnabled(App.getInstance()));
        } catch (Exception ignored) { }
        return o;
    }
}