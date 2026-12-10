package com.github.tvbox.osc.cast;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 非凡TV·DLNA 投屏接收端（v2.1.188）—— AVTransport 会话状态机
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 借鉴 LeanCast（github.com/addozhang/leancast，Apache-2.0）CastSession 设计，
 * Java 精简重写。UPnP AVTransport 5 态状态机 + 当前曲目簿记；由 SOAP HTTP
 * worker、TV UI 线程、播放器回调并发驱动。
 *
 * 状态流：SetAVTransportURI(存曲目) → play() [TRANSITIONING] → 播放器
 * rendering → [PLAYING]；出错停车保持可控（发送端按钮仍可用）。
 */
public class CastSession {

    /** UPnP AVTransport 传输态（SOAP GetTransportInfo / LastChange 用） */
    public static final String S_NO_MEDIA = "NO_MEDIA_PRESENT";
    public static final String S_TRANSITIONING = "TRANSITIONING";
    public static final String S_PLAYING = "PLAYING";
    public static final String S_PAUSED = "PAUSED_PLAYBACK";
    public static final String S_STOPPED = "STOPPED";

    /** 播放器最小接口（CastPlayerPort 实现，桥接 CastPlayActivity 的 VideoView） */
    public interface PlayerPort {
        void prepareAndPlay(String uri, String title);

        void play();

        void pause();

        void seekTo(long ms);

        void stop();

        long positionMs();

        long durationMs();
    }

    /** 状态变化回调（Service 拉起播放页 + GENA 事件推送） */
    public interface Listener {
        void onStateChanged(String state);
    }

    private final Object mLock = new Object();
    private final PlayerPort mPort;
    private final List<Listener> mListeners = new CopyOnWriteArrayList<>();

    private String mState = S_NO_MEDIA;
    private volatile String mCurrentUri;
    private volatile String mCurrentTitle;
    private volatile String mCurrentMetaData;
    private volatile String mLastSenderHost;
    /** 音量 0..100 / 静音（RenderingControl 语义；写穿 AudioManager） */
    private volatile int mVolume = 100;
    private volatile boolean mMuted;

    public CastSession(PlayerPort port) {
        mPort = port;
    }

    public void addListener(Listener l) {
        if (l != null) mListeners.add(l);
    }

    public void removeListener(Listener l) {
        mListeners.remove(l);
    }

    public String state() {
        return mState;
    }

    public String currentUri() {
        return mCurrentUri;
    }

    public String currentTitle() {
        return mCurrentTitle;
    }

    public String currentMetaData() {
        return mCurrentMetaData;
    }

    public String currentSenderHost() {
        return mLastSenderHost;
    }

    public int volume() {
        return mVolume;
    }

    public boolean muted() {
        return mMuted;
    }

    /** SetAVTransportURI：停车 → 存曲目。uri 空=清空。 */
    public void setUri(String uri, String metaData, String senderHost) {
        String next;
        synchronized (mLock) {
            if (!S_NO_MEDIA.equals(mState) && !S_STOPPED.equals(mState)) {
                try {
                    mPort.stop();
                } catch (Throwable ignored) {
                }
            }
            String resolved = uri == null ? "" : uri.trim();
            mCurrentUri = resolved.isEmpty() ? null : resolved;
            mLastSenderHost = mCurrentUri == null ? null : senderHost;
            mCurrentMetaData = mCurrentUri == null ? null : metaData;
            mCurrentTitle = mCurrentUri == null ? null : CastSoap.extractTitle(metaData);
            mState = S_NO_MEDIA;
            next = mState;
        }
        notifyListeners(next);
    }

    /** Play：暂停中=恢复；静止=起播；幂等。 */
    public void play() {
        String next = null;
        synchronized (mLock) {
            if (S_PAUSED.equals(mState)) {
                try {
                    mPort.play();
                } catch (Throwable ignored) {
                }
                mState = S_PLAYING;
                next = mState;
            } else if (!S_PLAYING.equals(mState) && !S_TRANSITIONING.equals(mState)) {
                if (mCurrentUri == null) return;
                try {
                    mPort.prepareAndPlay(mCurrentUri, mCurrentTitle);
                } catch (Throwable ignored) {
                }
                mState = S_TRANSITIONING;
                next = mState;
            }
        }
        notifyListeners(next);
    }

    public void pause() {
        String next = null;
        synchronized (mLock) {
            if (S_PLAYING.equals(mState) || S_PAUSED.equals(mState)) {
                try {
                    mPort.pause();
                } catch (Throwable ignored) {
                }
                mState = S_PAUSED;
                next = mState;
            }
        }
        notifyListeners(next);
    }

    public void stop() {
        String next;
        synchronized (mLock) {
            try {
                mPort.stop();
            } catch (Throwable ignored) {
            }
            mState = S_STOPPED;
            next = mState;
        }
        notifyListeners(next);
    }

    /** Seek（REL_TIME 语义，毫秒绝对位置）；播/暂/转中才生效。 */
    public void seekTo(long ms) {
        if (ms < 0) ms = 0;
        synchronized (mLock) {
            if (S_PLAYING.equals(mState) || S_PAUSED.equals(mState) || S_TRANSITIONING.equals(mState)) {
                try {
                    mPort.seekTo(ms);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 播放器回调：起播画面（doikki STATE_PLAYING）→ PLAYING。 */
    public void onPlayerRendering() {
        String next = null;
        synchronized (mLock) {
            if (S_TRANSITIONING.equals(mState)) {
                mState = S_PLAYING;
                next = mState;
            } else if (S_NO_MEDIA.equals(mState) || S_STOPPED.equals(mState)) {
                // 播放器自行恢复（低概率竞态）—— 以播放器为准
                mState = S_PLAYING;
                next = mState;
            }
        }
        notifyListeners(next);
    }

    /** 播放器回调：自然播完 → STOPPED。 */
    public void onPlayerEnded() {
        String next = null;
        synchronized (mLock) {
            if (!S_STOPPED.equals(mState) && !S_NO_MEDIA.equals(mState)) {
                try {
                    mPort.stop();
                } catch (Throwable ignored) {
                }
                mState = S_STOPPED;
                next = mState;
            }
        }
        notifyListeners(next);
    }

    /** 播放器回调：致命错误 → 停车但控件保持可控。 */
    public void onPlayerError() {
        String next = null;
        synchronized (mLock) {
            if (!S_STOPPED.equals(mState)) {
                mState = S_STOPPED;
                next = mState;
            }
        }
        notifyListeners(next);
    }

    public long positionMs() {
        synchronized (mLock) {
            if (S_PLAYING.equals(mState) || S_PAUSED.equals(mState) || S_TRANSITIONING.equals(mState)) {
                try {
                    long p = mPort.positionMs();
                    return Math.max(0, p);
                } catch (Throwable ignored) {
                }
            }
            return 0;
        }
    }

    public long durationMs() {
        synchronized (mLock) {
            if (S_PLAYING.equals(mState) || S_PAUSED.equals(mState) || S_TRANSITIONING.equals(mState)) {
                try {
                    long d = mPort.durationMs();
                    return Math.max(0, d);
                } catch (Throwable ignored) {
                }
            }
            return 0;
        }
    }

    public void setVolume(int percent) {
        mVolume = Math.max(0, Math.min(100, percent));
    }

    public void setMute(boolean mute) {
        mMuted = mute;
    }

    private void notifyListeners(String state) {
        if (state == null) return;
        for (Listener l : mListeners) {
            try {
                l.onStateChanged(state);
            } catch (Throwable ignored) {
            }
        }
    }
}
