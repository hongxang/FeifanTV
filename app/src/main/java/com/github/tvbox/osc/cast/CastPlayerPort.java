package com.github.tvbox.osc.cast;

import android.content.Intent;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

import com.github.tvbox.osc.ui.activity.CastPlayActivity;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v2.1.188：播放器端口——桥接 CastPlayActivity（真播放器在 Activity 里）。
 *
 * 非常驻播放器模式（TV 专用简化）：投屏服务在主进程常驻，但视频必须由
 * Activity 渲染。SetAVTransportURI/Play 到来时：Activity 在前台 → 直接换
 * URL 起播；不在 → startActivity 带上 URL 拉起（5.1 无后台启动限制）。
 * Activity 侧 attach/detach 把实例登记回这里。
 */
public class CastPlayerPort implements CastSession.PlayerPort {

    private static volatile CastPlayActivity sActivity;
    private static volatile String sPendingUri;
    private static volatile String sPendingTitle;

    private final android.content.Context mApp;
    private final Handler mMain = new Handler(Looper.getMainLooper());

    public CastPlayerPort(android.content.Context appContext) {
        mApp = appContext.getApplicationContext();
    }

    public static void attach(CastPlayActivity activity) {
        sActivity = activity;
        // 迟到的 prepareAndPlay（Activity 启动期间到达的请求）
        String uri = sPendingUri, title = sPendingTitle;
        if (uri != null) {
            sPendingUri = null;
            sPendingTitle = null;
            activity.castPlay(uri, title);
        }
    }

    /** Activity onDestroy 时先清引用再 detach（防泄漏）。 */
    public static void detach(CastPlayActivity activity) {
        if (sActivity == activity) sActivity = null;
    }

    public static CastPlayActivity current() {
        return sActivity;
    }

    @Override
    public void prepareAndPlay(String uri, String title) {
        mMain.post(() -> {
            try {
                CastPlayActivity act = sActivity;
                if (act != null && !act.isFinishing()) {
                    act.castPlay(uri, title);
                } else {
                    // Activity 不在：登记 pending（启动完成 attach 后消费）并拉起
                    sPendingUri = uri;
                    sPendingTitle = title;
                    Intent it = new Intent(mApp, CastPlayActivity.class);
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    mApp.startActivity(it);
                }
            } catch (Throwable t) {
                com.github.tvbox.osc.base.App.trace("Cast port起播失败: " + t);
            }
        });
    }

    @Override
    public void play() {
        runOnActivity(act -> act.castResume());
    }

    @Override
    public void pause() {
        runOnActivity(act -> act.castPause());
    }

    @Override
    public void seekTo(long ms) {
        runOnActivity(act -> act.castSeek(ms));
    }

    @Override
    public void stop() {
        runOnActivity(CastPlayActivity::castStopFromRemote);
    }

    /** 当前会话（服务已启动才可能走到本页；未启动返回 null）。 */
    public static CastSession session() {
        try {
            return CastServer.get().session();
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public long positionMs() {
        return readFromActivitySync(act -> act.castPosition());
    }

    @Override
    public long durationMs() {
        return readFromActivitySync(act -> act.castDuration());
    }

    private interface ReadOp {
        long get(CastPlayActivity act);
    }

    /**
     * 主线程同步读播放器状态（SOAP worker 直读会撞内存可见性：
     * mCurrentPlayState 非 volatile，跨线程恒见 STATE_PREPARING → position 0，
     * 发送端进度条不动/直播误判——模拟器实测定位）。
     */
    private long readFromActivitySync(ReadOp op) {
        CastPlayActivity act = sActivity;
        if (act == null || act.isFinishing()) return 0;
        final java.util.concurrent.atomic.AtomicLong out =
                new java.util.concurrent.atomic.AtomicLong(0);
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        mMain.post(() -> {
            try {
                out.set(op.get(act));
            } catch (Throwable ignored) {
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return out.get();
    }

    private interface ActOp {
        void run(CastPlayActivity act);
    }

    private void runOnActivity(ActOp op) {
        mMain.post(() -> {
            try {
                CastPlayActivity act = sActivity;
                if (act != null && !act.isFinishing()) op.run(act);
            } catch (Throwable ignored) {
            }
        });
    }

    // ═══════════════ RenderingControl 音量/静音（写穿系统） ═══════════════

    private static volatile int sLastVolPercent = -1;

    /** SetVolume(0..100) → STREAM_MUSIC 步进映射。 */
    public static void applyVolume(android.content.Context ctx, int percent) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) return;
            int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int steps = Math.round(percent * max / 100f);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(0, Math.min(max, steps)), 0);
            sLastVolPercent = percent;
        } catch (Throwable ignored) {
        }
    }

    /** SetMute → STREAM_MUSIC 静音（5.1 走老 setStreamMute）。 */
    public static void applyMute(android.content.Context ctx, boolean mute) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) return;
            am.setStreamMute(AudioManager.STREAM_MUSIC, mute);
        } catch (Throwable ignored) {
        }
    }

    /** 当前音量百分比（GetVolume）。 */
    public static int currentVolumePercent(android.content.Context ctx) {
        try {
            if (sLastVolPercent >= 0) return sLastVolPercent;
            AudioManager am = (AudioManager) ctx.getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) return 100;
            int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            return Math.round(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max);
        } catch (Throwable t) {
            return 100;
        }
    }

    /** 投屏直链通用头：带浏览器 UA（部分图床/CDN 校验 UA，红果封面同款经验）。 */
    public static Map<String, String> defaultHeaders() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", "Mozilla/5.0 (Linux; Android 5.1) AppleWebKit/537.36 Chrome/70 Mobile Safari/537.36");
        return h;
    }
}
