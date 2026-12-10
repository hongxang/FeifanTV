package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.ui.activity.HomeActivity;
import com.github.tvbox.osc.ui.activity.IptvLiveActivity;
import com.github.tvbox.osc.util.HawkConfig;

import com.orhanobut.hawk.Hawk;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v2.1.149（Phase 4 语音助手）：命中后动作执行（主进程，VoiceService 调用）。
 * 动作四类：page 页面导航 / app 启动第三方（包名应用名模糊匹配）/ volume 音量 / query 查询反馈。
 * 去抖：同关键词 3 秒内不重复执行（防一句话两次命中）。
 */
public class VoiceRouter {
    private static final String TAG = "VoiceRouter";
    private static final long DEBOUNCE_MS = 3000L;

    private static volatile long sLastHitAt = 0L;
    private static volatile String sLastKw = null;

    private final Context ctx;
    private final VoiceOverlay overlay;
    private final Handler main = new Handler(Looper.getMainLooper());

    public VoiceRouter(Context ctx, VoiceOverlay overlay) {
        this.ctx = ctx.getApplicationContext();
        this.overlay = overlay;
    }

    /** 命中关键词 → 执行对应指令；返回是否已执行（去抖返回 false） */
    public boolean onHit(String kw) {
        JSONObject cmd = findCommand(kw);
        if (cmd == null) {
            Log.w(TAG, "hit 无对应指令: " + kw);
            return false;
        }
        // 去抖
        long now = System.currentTimeMillis();
        if (kw.equals(sLastKw) && now - sLastHitAt < DEBOUNCE_MS) {
            Log.i(TAG, "去抖命中: " + kw);
            return false;
        }
        sLastHitAt = now;
        sLastKw = kw;

        final String act = cmd.optString("act", "");
        final String arg = cmd.optString("arg", "");
        Log.i(TAG, "执行指令: " + kw + " -> " + act + "/" + arg);
        overlay.show("✓ " + kw, VoiceOverlay.SHOW_MS_TALK);
        main.post(new Runnable() {
            @Override public void run() { dispatch(act, arg); }
        });
        return true;
    }

    private JSONObject findCommand(String kw) {
        org.json.JSONArray cmds = VoiceStore.get().enabledList();
        for (int i = 0; i < cmds.length(); i++) {
            JSONObject c = cmds.optJSONObject(i);
            if (c != null && kw.equals(c.optString("kw"))) return c;
        }
        return null;
    }

    private void dispatch(String act, String arg) {
        try {
            if ("page".equals(act)) nav(arg);
            else if ("app".equals(act)) launchApp(arg);
            else if ("volume".equals(act)) volume(arg);
            else if ("query".equals(act)) query(arg);
            else Log.w(TAG, "未知动作类型: " + act);
        } catch (Throwable t) {
            Log.w(TAG, "dispatch 失败", t);
            overlay.show("语音指令执行失败：" + t.getMessage(), VoiceOverlay.SHOW_MS);
        }
    }

    // ---- 页面导航 ----
    private void nav(String page) {
        if ("movie".equals(page)) {
            Intent it = new Intent(ctx, HomeActivity.class);
            it.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            it.putExtra("voiceNav", "movie");
            ctx.startActivity(it);
            return;
        }
        Intent it;
        if ("home".equals(page)) {
            it = new Intent(ctx, HomeActivity.class);
        } else if ("study".equals(page)) {
            it = new Intent(ctx, StudyActivity.class);
        } else if ("quiz".equals(page)) {
            it = new Intent(ctx, QuizActivity.class);
        } else if ("live".equals(page)) {
            // 与首页「直播」胶囊同款路由：IPTV / 电视直播 / 央视频
            int m = Hawk.get(HawkConfig.LIVE_ENTRY_MODE, 2);
            if (m == 2) {
                ctx.startActivity(new Intent(ctx, IptvLiveActivity.class)
                        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            }
            if (m == 1) {
                try { com.github.tvbox.osc.api.ApiConfig.get().ensureLiveGroups(); } catch (Throwable ignored) { }
                it = new Intent(ctx, com.github.tvbox.osc.ui.activity.LivePlayActivity.class);
            } else {
                it = new Intent(ctx, com.github.tvbox.osc.ui.activity.YangshipinLiveActivity.class);
                it.putExtra("pid", com.github.tvbox.osc.api.YspApi.getLastPid());
            }
        } else {
            Log.w(TAG, "未知页面: " + page);
            return;
        }
        it.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        ctx.startActivity(it);
    }

    // ---- 启动第三方 App（arg 为识别关键词）----
    private void launchApp(String keyword) {
        PackageManager pm = ctx.getPackageManager();
        List<ApplicationInfo> apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
        String kw = keyword.toLowerCase(Locale.US);
        ApplicationInfo best = null;
        int bestScore = -1;
        for (ApplicationInfo ai : apps) {
            if (ai.packageName.equals(ctx.getPackageName())) continue;
            String label;
            try { label = String.valueOf(pm.getApplicationLabel(ai)); }
            catch (Throwable t) { label = ""; }
            String pkg = ai.packageName.toLowerCase(Locale.US);
            int score = 0;
            // 包名包含关键词权重最高（maidong 命中包名最准）
            if (pkg.contains(kw)) score = 100;
            else if (label.toLowerCase(Locale.US).contains(kw)) score = 80;
            // 修正：score=0（无匹配）不得成为 best——否则无命中时会误启随机应用
            if (score > 0 && score > bestScore) { bestScore = score; best = ai; }
        }
        if (best == null) {
            overlay.show("没找到「" + keyword + "」对应的应用", VoiceOverlay.SHOW_MS);
            return;
        }
        Intent launch = pm.getLaunchIntentForPackage(best.packageName);
        if (launch == null) {
            overlay.show("应用「" + best.packageName + "」无法启动", VoiceOverlay.SHOW_MS);
            return;
        }
        launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(launch);
        Log.i(TAG, "语音启动 App: " + best.packageName);
    }

    // ---- 音量 ----
    private void volume(String dir) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        if ("up".equals(dir)) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE,
                    AudioManager.FLAG_SHOW_UI);
        } else if ("down".equals(dir)) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI);
        }
    }

    // ---- 查询 ----
    private void query(String what) {
        if ("remain".equals(what)) {
            StudyTime.rollDayIfNeeded();
            long ms = StudyTime.remainingMs();
            if (!StudyTime.timeEnabled()) {
                overlay.show("时间管控未开启，随便看", VoiceOverlay.SHOW_MS);
            } else if (ms <= 0) {
                overlay.show("今天的时间已经用完了", VoiceOverlay.SHOW_MS);
            } else {
                long min = ms / 60000L;
                String s = min >= 60
                        ? String.format(Locale.US, "还能看 %d 小时 %d 分钟", min / 60, min % 60)
                        : String.format(Locale.US, "还能看 %d 分钟", min);
                overlay.show(s, VoiceOverlay.SHOW_MS);
            }
        } else if ("time".equals(what)) {
            String t = new SimpleDateFormat("现在时间 HH:mm", Locale.US).format(new Date());
            overlay.show(t, VoiceOverlay.SHOW_MS);
        }
    }
}
