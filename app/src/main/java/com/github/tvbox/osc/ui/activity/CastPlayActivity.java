package com.github.tvbox.osc.ui.activity;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.cast.CastPlayerPort;
import com.github.tvbox.osc.cast.CastServer;
import com.github.tvbox.osc.cast.CastSession;
import com.github.tvbox.osc.player.MyVideoView;

import xyz.doikki.videoplayer.player.VideoView;

/**
 * v2.1.188：DLNA 投屏播放页——手机 App 推来的直链全屏播放。
 *
 * 播放器与 protocol 桥接：CastPlayerPort（全局静态单例）持有本页引用；
 * SOAP（手机端控制）/本页遥控都经 CastSession 状态机走，双向一致。
 * 内核：HongguoPlayerCore.setup（标准工厂硬解，解码失败进程内降 ijk 软解）。
 * 键位：OK=暂停/继续；左右=快退/快进 30s；返回=退出（Stop，session 同步）。
 * 信息条 4s 自动隐藏，任意键呼出（对齐红果播放页交互）。
 */
public class CastPlayActivity extends BaseActivity {

    private MyVideoView mVideo;
    private TextView mTitle, mTime, mCenter, mPaused;
    private View mTopbar;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mControlsShown = true;
    private String mUrl = "";
    private boolean mReleased = false;
    /** 本集是否已出画面（看门狗豁免） */
    private boolean mGotPlaying = false;
    /** 播放中缓冲标记（顶栏 time 尾缀“缓冲中”，不在中央打字） */
    private volatile boolean mBuffering = false;

    private final Runnable mHideRun = new Runnable() {
        @Override
        public void run() {
            mControlsShown = false;
            mTopbar.setVisibility(View.GONE);
        }
    };

    private final Runnable mTimeRun = new Runnable() {
        @Override
        public void run() {
            updateTime();
            mHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_cast_play;
    }

    @Override
    protected void init() {
        mVideo = findViewById(R.id.cast_video);
        mTitle = findViewById(R.id.cast_title);
        mTime = findViewById(R.id.cast_time);
        mCenter = findViewById(R.id.cast_center);
        mPaused = findViewById(R.id.cast_paused);
        mTopbar = findViewById(R.id.cast_topbar);

        // 标准工厂 + 硬解 ON（老电视 ffmpeg 软解 1080P 会卡死；解码失败自动降 ijk）
        com.github.tvbox.osc.util.HongguoPlayerCore.setup(mVideo);

        mVideo.setOnStateChangeListener(new VideoView.SimpleOnStateChangeListener() {
            @Override
            public void onPlayStateChanged(int playState) {
                if (mReleased) return;
                switch (playState) {
                    case VideoView.STATE_PLAYING:
                        // v2.1.189：画面已出，中央加载字全清；取消看门狗（防出画后被误判超时）
                        mGotPlaying = true;
                        mBuffering = false;
                        mPaused.setVisibility(View.GONE);
                        mCenter.setVisibility(View.GONE);
                        CastPlayerPort.session().onPlayerRendering();
                        mHandler.removeCallbacks(mWatchdogRun);
                        mHandler.removeCallbacks(mTimeRun);
                        mHandler.post(mTimeRun);
                        break;
                    case VideoView.STATE_PREPARED:
                    case VideoView.STATE_BUFFERED:
                        // v2.1.189 根因修复：doikki 缓冲结束走 STATE_BUFFERED(7) 而非
                        // STATE_PLAYING(3)（onInfo: BUFFERING_END→BUFFERED）——旧版漏处理，
                        // 播放中一旦缓冲，“正在加载”永远挂中央（老洪实案：明明正常播放
                        // 中间却显示正在加载）。PREPARED/BUFFERED 一律清中央字。
                        mBuffering = false;
                        mCenter.setVisibility(View.GONE);
                        showControls();   // 缓冲结束：重新计时顶栏 4s 自动隐藏
                        break;
                    case VideoView.STATE_BUFFERING:
                        if (mGotPlaying) {
                            // 播放中缓冲：中央不打扰，顶栏 time 尾缀“缓冲中”（轻量）
                            mBuffering = true;
                            showControls();
                        } else {
                            // 初次起播加载：中央大字（此时无画可看）
                            mCenter.setVisibility(View.VISIBLE);
                            mCenter.setText("正在加载…");
                        }
                        break;
                    case VideoView.STATE_PREPARING:
                        if (!mGotPlaying) {
                            mCenter.setVisibility(View.VISIBLE);
                            mCenter.setText("正在接收投屏…");
                        }
                        break;
                    case VideoView.STATE_PAUSED:
                        mPaused.setVisibility(View.VISIBLE);
                        break;
                    case VideoView.STATE_ERROR: {
                        String exo = com.github.tvbox.osc.player.HongguoExoPlayer.lastError;
                        mCenter.setVisibility(View.VISIBLE);
                        mCenter.setText("播放失败" + (TextUtils.isEmpty(exo) ? "" : "\n" + exo));
                        CastPlayerPort.session().onPlayerError();
                        break;
                    }
                    case VideoView.STATE_PLAYBACK_COMPLETED:
                        CastPlayerPort.session().onPlayerEnded();
                        break;
                    default:
                        break;
                }
            }
        });

        CastPlayerPort.attach(this);
        showControls();

        // pending 流程：port.prepareAndPlay 在 Activity 启动前到达 → attach 后
        // 由 attach() 主动调 castPlay；onNewIntent 兜底重复拉起场景
        String pendingTitle = CastPlayerPort.session() != null
                ? CastPlayerPort.session().currentTitle() : null;
        if (!TextUtils.isEmpty(pendingTitle)) mTitle.setText(pendingTitle);
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        // SINGLE_TOP 复用：新投屏直接透传给 port 处理
        CastPlayerPort.attach(this);
    }

    // ═══════════════ CastPlayerPort 桥（主线程调） ═══════════════

    /** 换 URL 起播（SetAVTransportURI + 自动 Play / 发送端 Play）。 */
    public void castPlay(String url, String title) {
        mUrl = url == null ? "" : url;
        mReleased = false;
        mGotPlaying = false;
        mBuffering = false;
        mCenter.setVisibility(View.VISIBLE);
        mCenter.setText("正在接收投屏…");
        mPaused.setVisibility(View.GONE);
        mTitle.setText(TextUtils.isEmpty(title) ? "正在投屏" : title);
        mTime.setText("00:00 / 00:00");
        showControls();
        mHandler.removeCallbacks(mTimeRun);
        mHandler.removeCallbacks(mWatchdogRun);
        scheduleWatchdog();
        try {
            mVideo.release();
        } catch (Throwable ignored) {
        }
        try {
            mVideo.setUrl(mUrl, CastPlayerPort.defaultHeaders());
            mVideo.start();
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("CastPlay 起播异常: " + t);
            mCenter.setText("起播失败");
            CastPlayerPort.session().onPlayerError();
        }
    }

    /** 起播看门狗：20s 无画面（弱网/被墙源）→ 报错停车，不永久卡“接收中”。 */
    private void scheduleWatchdog() {
        mHandler.postDelayed(mWatchdogRun, 20000);
    }

    private final Runnable mWatchdogRun = new Runnable() {
        @Override
        public void run() {
            if (mReleased || mGotPlaying) return;
            mCenter.setVisibility(View.VISIBLE);
            mCenter.setText("投屏加载超时\n手机端换一部或稍后重试");
            CastPlayerPort.session().onPlayerError();
        }
    };

    public void castResume() {
        try {
            mVideo.start();
            mPaused.setVisibility(View.GONE);
        } catch (Throwable ignored) {
        }
    }

    public void castPause() {
        try {
            mVideo.pause();
            mPaused.setVisibility(View.VISIBLE);
        } catch (Throwable ignored) {
        }
    }

    public void castSeek(long ms) {
        try {
            mVideo.seekTo((int) Math.min(Integer.MAX_VALUE, Math.max(0, ms)));
        } catch (Throwable ignored) {
        }
    }

    /** 手机端 Stop / 播完到达：停播但保留页面（显示等待态，可继续接下一次投屏）。 */
    public void castStopFromRemote() {
        stopPlayback();
        mBuffering = false;
        mGotPlaying = false;
        mCenter.setVisibility(View.VISIBLE);
        mCenter.setText("投屏已停止\n在手机视频 App 里选「非凡TV」继续投");
        mPaused.setVisibility(View.GONE);
        mTitle.setText("非凡TV · 手机投屏");
        mTime.setText("00:00 / 00:00");
        mUrl = "";
    }

    /** 实例级停播。 */
    private void stopPlayback() {
        try {
            mReleased = true;
            mHandler.removeCallbacks(mTimeRun);
            mHandler.removeCallbacks(mWatchdogRun);
            mVideo.release();
        } catch (Throwable ignored) {
        }
    }

    public long castPosition() {
        try {
            return mVideo.getCurrentPosition();
        } catch (Throwable t) {
            return 0;
        }
    }

    public long castDuration() {
        try {
            return mVideo.getDuration();
        } catch (Throwable t) {
            return 0;
        }
    }

    // ═══════════════ 遥控 ═══════════════

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) showControls();
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                togglePlayPause();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                seekBy(-30000);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                seekBy(30000);
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public void onBackPressed() {
        stopPlaybackSilent();
        super.onBackPressed();
    }

    private void stopPlaybackSilent() {
        CastSession s = CastPlayerPort.session();
        if (s != null) {
            try {
                s.stop();   // 状态置 STOPPED + GENA 通知手机端
            } catch (Throwable ignored) {
            }
        }
        stopPlayback();
    }

    private void togglePlayPause() {
        try {
            if (mVideo.isPlaying()) {
                mVideo.pause();
                mPaused.setVisibility(View.VISIBLE);
            } else {
                mVideo.start();
                mPaused.setVisibility(View.GONE);
            }
        } catch (Throwable ignored) {
        }
    }

    private void seekBy(int deltaMs) {
        try {
            long target = mVideo.getCurrentPosition() + deltaMs;
            long dur = mVideo.getDuration();
            if (dur > 0) target = Math.max(0, Math.min(target, dur - 1000));
            else target = Math.max(0, target);
            mVideo.seekTo((int) target);
            updateTime();
        } catch (Throwable ignored) {
        }
    }

    private void showControls() {
        mControlsShown = true;
        mTopbar.setVisibility(View.VISIBLE);
        mHandler.removeCallbacks(mHideRun);
        // v2.1.189：缓冲中顶栏常驻（定格画面无提示易误判死机），恢复后重新计时隐藏
        if (!mBuffering) {
            mHandler.postDelayed(mHideRun, 4000);
        }
    }

    private void updateTime() {
        try {
            long cur = mVideo.getCurrentPosition();
            long dur = mVideo.getDuration();
            String state = CastPlayerPort.session() != null
                    ? CastPlayerPort.session().state() : "";
            StringBuilder sb = new StringBuilder();
            sb.append(fmt(cur)).append(" / ");
            if (dur <= 0) sb.append("直播中");
            else sb.append(fmt(dur));
            if (CastSession.S_TRANSITIONING.equals(state)) sb.append(" · 连接中");
            if (mBuffering) sb.append(" · 缓冲中");
            mTime.setText(sb.toString());
        } catch (Throwable ignored) {
        }
    }

    private static String fmt(long ms) {
        long total = Math.max(0, ms) / 1000;
        long h = total / 3600, m = (total % 3600) / 60, s = total % 60;
        return h > 0 ? String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
                : String.format(java.util.Locale.US, "%02d:%02d", m, s);
    }

    @Override
    protected void onResume() {
        super.onResume();
        try {
            if (mUrl.isEmpty() && !mVideo.isPlaying()) {
                mCenter.setVisibility(View.VISIBLE);
                mCenter.setText("等待手机投屏…\n在手机视频 App 里选「非凡TV」");
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            mVideo.pause();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        mReleased = true;
        mHandler.removeCallbacksAndMessages(null);
        try {
            mVideo.release();
        } catch (Throwable ignored) {
        }
        CastPlayerPort.detach(this);
        super.onDestroy();
    }
}
