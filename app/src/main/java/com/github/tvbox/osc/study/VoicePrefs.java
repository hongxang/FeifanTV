package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.SharedPreferences;

import com.github.tvbox.osc.base.App;

import org.json.JSONObject;

/**
 * v2.1.149（Phase 4 语音助手）：跨进程语音配置。
 * 双模式开关与阈值走 MODE_MULTI_PROCESS 原生 prefs（照 QuizPrefs 模式）——
 * 无障碍服务在 :watch 进程拦语音键时读开关；VoiceService 在主进程读写。
 * B 模式（按键说话）talkUntil 时间戳也放这里：跨进程触发、主进程消费。
 */
public final class VoicePrefs {
    private VoicePrefs() { }

    private static final String PREFS = "study_voice";
    private static final String K_WAKE = "voice_wake_enabled";     // A 常驻唤醒
    private static final String K_KEY = "voice_key_enabled";       // B 遥控按键说话
    private static final String K_KEYCODE = "voice_key_code";      // 语音键 keycode
    private static final String K_THR_A = "voice_threshold_a";     // A 模式阈值
    private static final String K_THR_B = "voice_threshold_b";     // B 模式阈值
    private static final String K_TALK_UNTIL = "voice_talk_until"; // 按键会话截止时间戳

    /** 遥控语音键默认 KEYCODE_VOICE_ASSIST(231)；真机 getevent 实测后可在后台改 */
    public static final int DEFAULT_KEYCODE = 231;

    private static SharedPreferences p() {
        return App.getInstance().getSharedPreferences(PREFS, Context.MODE_MULTI_PROCESS);
    }

    // ---- 双模式开关 ----
    public static boolean wakeEnabled() {
        try { return p().getBoolean(K_WAKE, false); } catch (Throwable t) { return false; }
    }
    public static void setWakeEnabled(boolean v) {
        try { p().edit().putBoolean(K_WAKE, v).commit(); } catch (Throwable ignored) { }
    }

    public static boolean keyEnabled() {
        try { return p().getBoolean(K_KEY, true); } catch (Throwable t) { return true; }
    }
    public static void setKeyEnabled(boolean v) {
        try { p().edit().putBoolean(K_KEY, v).commit(); } catch (Throwable ignored) { }
    }

    /** 两种模式全关时语音功能整体停用 */
    public static boolean anyEnabled() { return wakeEnabled() || keyEnabled(); }

    // ---- 语音键 keycode ----
    public static int keyCode() {
        try { return p().getInt(K_KEYCODE, DEFAULT_KEYCODE); } catch (Throwable t) { return DEFAULT_KEYCODE; }
    }
    public static void setKeyCode(int v) {
        try { p().edit().putInt(K_KEYCODE, Math.max(1, v)).commit(); } catch (Throwable ignored) { }
    }

    // ---- 命中阈值（数值小=更易命中）----
    public static float thresholdA() {
        try { return clamp(p().getFloat(K_THR_A, 0.35f)); } catch (Throwable t) { return 0.35f; }
    }
    public static void setThresholdA(float v) {
        try { p().edit().putFloat(K_THR_A, clamp(v)).commit(); } catch (Throwable ignored) { }
    }

    public static float thresholdB() {
        try { return clamp(p().getFloat(K_THR_B, 0.15f)); } catch (Throwable t) { return 0.15f; }
    }
    public static void setThresholdB(float v) {
        try { p().edit().putFloat(K_THR_B, clamp(v)).commit(); } catch (Throwable ignored) { }
    }

    private static float clamp(float v) { return Math.max(0.02f, Math.min(0.9f, v)); }

    // ---- B 模式按键会话（跨进程触发 → 主进程 VoiceService 消费）----
    public static void startTalkSession() {
        try { p().edit().putLong(K_TALK_UNTIL, System.currentTimeMillis() + 8_000L).commit(); } catch (Throwable ignored) { }
    }
    public static boolean talkActive() {
        try {
            long t = p().getLong(K_TALK_UNTIL, 0);
            return t > 0 && System.currentTimeMillis() < t;
        } catch (Throwable t) {
            return false;
        }
    }
    public static void endTalkSession() {
        try { p().edit().putLong(K_TALK_UNTIL, 0).commit(); } catch (Throwable ignored) { }
    }

    /** 面板状态快照（StudyApi.fullState 合并展示） */
    public static JSONObject state() {
        JSONObject o = new JSONObject();
        try {
            o.put("voiceWakeEnabled", wakeEnabled());
            o.put("voiceKeyEnabled", keyEnabled());
            o.put("voiceKeyCode", keyCode());
            o.put("voiceThresholdA", (double) thresholdA());
            o.put("voiceThresholdB", (double) thresholdB());
        } catch (Exception ignored) { }
        return o;
    }
}
