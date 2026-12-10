package com.github.tvbox.osc.ui.activity;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.DuanjuApi;
import com.github.tvbox.osc.api.DuanjuGate;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.player.MyVideoView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Collections;

import xyz.doikki.videoplayer.player.VideoView;

/**
 * 非凡TV·短剧之家连播器（v2.1.84）—— 镜像红果连播交互，取流全走 core。
 *
 * 链路（对齐上游 Dart 播放范式）：
 *   resolve(drama, chapter, index) → plan{url=core本地流代理, headers}
 *   → setUrl+start → [STATE_ERROR / 起播超时 → fallback(plan.session) 换线路（最多3次）]
 *   → 仍败跳下一集；最后一集播完 → 同源 catalog 随机换一部（无限刷）。
 *
 * 交互（v2.1.93 起）：竖划/上下键=换集，OK/单击=暂停，横划/左右键随机换剧已下线
 * （换片只属"随机刷一刷"，该入口已不存在；拖进度条不再误触换片）。
 * 左上徽章"‹剧名·第N集(n/m)"，控件 4s 自动隐藏，进度 500ms 刷新。
 * v2.1.96（借官方 3.0 交互）：播放条可收起——控件显示中按返回=收起（净屏观剧），
 * 再按返回=退出；任意非返回键呼出。熔断停屏态返回仍=直接退出（按文案承诺）。
 * v2.1.98（交互对齐影视播放器，老洪真机反馈）：底部加控制按钮行——上一集/播放暂停/
 * 下一集/选集（网格面板，MENU 键同入口）/画面比例循环（默认/16:9/4:3/铺满/裁剪放大，
 * 竖屏短剧用「裁剪放大」铺满去黑边）。焦点在按钮上时 OK 键走按钮、不再全局暂停。
 * 退出：cancelPlayback + release(当前 plan session)；换集时 release 上一集 session。
 */
public class DuanjuPlayActivity extends BaseActivity {

    private static final String TAG = "Duanju";
    /** 起播看门狗：直链交给播放器后 N 秒仍无画面 → 换线路/跳集（core 代理冷启动也会慢） */
    private static final long PLAY_TIMEOUT_MS = 20000;
    private static final int MAX_FALLBACK_TRIES = 3;
    /** 连续失败熔断阈值：连续 N 集失败后停轮换，错误全文停屏供判读（v2.1.86） */
    private static final int FAIL_STREAK_PAUSE = 3;
    private final Random sRandom = new Random();
    private static final int SWIPE_MIN_DISTANCE = 80;
    private static final int SWIPE_THRESHOLD_VELOCITY = 800;

    // v2.1.98 画面比例循环档位（doikki VideoView 常量；竖屏短剧用 CENTER_CROP 铺满去黑边）
    private static final int[] SCALE_MODES = {
            VideoView.SCREEN_SCALE_DEFAULT,
            VideoView.SCREEN_SCALE_16_9,
            VideoView.SCREEN_SCALE_4_3,
            VideoView.SCREEN_SCALE_MATCH_PARENT,
            VideoView.SCREEN_SCALE_CENTER_CROP};
    private static final String[] SCALE_NAMES = {"默认", "16:9", "4:3", "铺满", "裁剪放大"};

    private MyVideoView mVideoView;
    private ProgressBar mProgress;
    private TextView mError;
    private TextView mInfo;
    private SeekBar mSeekBar;
    private TextView mCurrentTime;
    private TextView mTotalTime;
    private View mBottomBar;
    // v2.1.98 控制按钮行 + 选集面板
    private View mBtnRow;
    private TextView mBtnPlay;
    private TextView mBtnScale;
    private TextView mBtnFullscreen;   // v2.1.100 全屏（横竖屏旋转切换）
    private android.app.Dialog mEpisodeDialog;
    private int mScaleIdx = 0;

    // 左上徽章行 + 控件自动隐藏（同红果）
    private android.widget.LinearLayout mBadgeRow;
    private TextView mBadgeText;
    private boolean mControlsShown = true;
    private final Runnable mControlsHideRun = new Runnable() {
        @Override
        public void run() {
            mControlsShown = false;
            setControlsVisible(false);
        }
    };

    private DuanjuApi.Drama mDrama;
    private final List<JSONObject> mChapters = new ArrayList<>();
    private String mTitle = "";
    private int mCurrentIndex = 0;
    /** 当前播放 plan（fallback 换线路后整体替换） */
    private DuanjuApi.Plan mPlan;
    private int mFallbackTries = 0;
    private boolean mResolving = false;
    private String mLastRandomId = "";
    /** v2.1.136 随刷流（照抄聚合 feedPlayIntent）：入口 extra feed=true 进入推荐池模式 */
    private boolean mFeed;
    /** 推荐池：红果三分类(short_play/comic_series/ai_series)×2页洗牌（照抄聚合 loadFeedPool） */
    private final List<DuanjuApi.Drama> mFeedPool = new ArrayList<>();
    private int mFeedIndex = -1;
    private boolean mFeedHintShown;
    /** 预载下一部（播起来后台预取，换剧零等待；红果 session 空无泄漏） */
    private volatile boolean mPreLoading;
    private DuanjuApi.Drama mPreDrama;
    private List<JSONObject> mPreChapters;
    private DuanjuApi.Plan mPrePlan;
    /** v2.1.86 熔断：连续解析/播放失败计数与停屏态（成功起播放清零） */
    private int mFailStreak = 0;
    private boolean mFailPaused = false;
    private String mLastFailMsg = "";
    /** v2.1.187 观看历史：本集是否已埋点（戏剧id#集号，换集/换剧自然去重） */
    private String mRecordedKey = "";

    private Runnable mWatchdogRun;

    private GestureDetector mGestureDetector;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mSeeking = false;
    private final Runnable mProgressUpdateRun = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            mHandler.postDelayed(this, 500);
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_hongguo_play;
    }

    @Override
    protected void init() {
        mVideoView = findViewById(R.id.hg_video);
        // 与红果同款：钉死标准工厂 + 硬解 ON（老电视ffmpeg软解1080P会卡死）
        com.github.tvbox.osc.util.HongguoPlayerCore.setup(mVideoView);
        mProgress = findViewById(R.id.hg_progress);
        mError = findViewById(R.id.hg_error);
        mInfo = findViewById(R.id.hg_info);
        mSeekBar = findViewById(R.id.hg_seekbar);
        mCurrentTime = findViewById(R.id.hg_current_time);
        mTotalTime = findViewById(R.id.hg_total_time);
        mBottomBar = findViewById(R.id.hg_bottom_bar);
        buildBadgeRow();

        // v2.1.98 控制按钮行
        mBtnRow = findViewById(R.id.hg_btn_row);
        mBtnPlay = findViewById(R.id.hg_btn_play);
        mBtnScale = findViewById(R.id.hg_btn_scale);
        findViewById(R.id.hg_btn_prev).setOnClickListener(v -> playPrev());
        findViewById(R.id.hg_btn_next).setOnClickListener(v -> playNext());
        findViewById(R.id.hg_btn_eps).setOnClickListener(v -> showEpisodeDialog());
        findViewById(R.id.hg_btn_scale).setOnClickListener(v -> cycleScale());
        // v2.1.145：电视不需要全屏按钮，布局已移除（mBtnFullscreen 恒为 null，toggleFullscreen 无入口仅保留兼容）
        mBtnPlay.setOnClickListener(v -> togglePlayPause());

        Intent it = getIntent();
        mTitle = it.getStringExtra("title");
        int start = it.getIntExtra("startIndex", 0);
        try {
            mDrama = new DuanjuApi.Drama(new JSONObject(it.getStringExtra("drama")));
        } catch (Throwable t) {
            try {
                mDrama = new DuanjuApi.Drama(new JSONObject());
            } catch (Throwable ignored) {
            }
        }
        ArrayList<String> chapters = it.getStringArrayListExtra("chapters");
        if (chapters != null) {
            for (String s : chapters) {
                try {
                    mChapters.add(new JSONObject(s));
                } catch (Throwable ignored) {
                }
            }
        }
        if (TextUtils.isEmpty(mTitle)) mTitle = mDrama != null ? mDrama.title() : "短剧";
        // v2.1.136：刷一刷入口（短剧首页/红果频道「刷一刷」）→ feed 模式
        mFeed = it.getBooleanExtra("feed", false);
        // v2.1.171：单剧连播模式（红果列表 OK 直进）——只带 drama 不带 chapters，
        // 本页后台拉 detail 组装剧集后从第 1 集连播（自动下一集）
        final boolean binge = it.getBooleanExtra("binge", false);

        // v2.1.117 密码闸门：受保护源（黄豆/剧果）未解锁先过密码再起播；取消则退出播放页
        final Runnable doStart = () -> {
            if (binge && mChapters.isEmpty()) {
                // v2.1.171：单剧连播无 chapters → 拉 detail 组装后再连播
                showResolveStatus("正在加载剧集…");
                new Thread(() -> {
                    try { DuanjuApi.ensureInit(this); } catch (Throwable t) { App.trace(TAG + " binge core跳过: " + t.getMessage()); }
                    DuanjuApi.Detail dd = null;
                    String err = null;
                    try {
                        dd = DuanjuApi.detail(mDrama);
                    } catch (Throwable t) {
                        err = t.getMessage();
                        App.trace(TAG + " binge detail失败: " + err);
                    }
                    final DuanjuApi.Detail fdd = dd;
                    final String ferr = err;
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (fdd == null || fdd.chapters.isEmpty()) {
                            showError("剧集读取失败：" + (ferr != null ? ferr : "无剧集"));
                            return;
                        }
                        mDrama = fdd.drama;
                        mChapters.addAll(fdd.chapters);
                        startPlay(0);               // 从第 1 集连播
                    });
                }, "binge-detail").start();
            } else if (mFeed && mChapters.isEmpty()) {
                // v2.1.136：刷一刷无剧进入 → 先建推荐池再播第一部
                showResolveStatus("正在准备随刷流…");
                loadFeedPool();
            } else if (!mChapters.isEmpty()) {
                startPlay(Math.max(0, Math.min(start, mChapters.size() - 1)));
            } else {
                showError("未收到剧集列表，请返回详情页重试");
            }
        };
        if (DuanjuGate.isProtected(mDrama.source()) && !DuanjuGate.unlocked()) {
            DuanjuGate.showUnlock(this, doStart, this::finish);
        } else {
            doStart.run();
        }

        // 手势：竖划换集，单击暂停/继续。
        // v2.1.93：删横划随机换剧（老洪反馈：拖底下时间条松手被误判为右滑，
        // 明明在拖进度条却触发换片——dispatchTouchEvent 在 dispatch 层先于
        // SeekBar 收到全部事件，手势检测全量喂入且横判分支不查 mSeeking）。
        // 随机刷一刷入口已不存在，换片手势整体下线；播完最后一集仍自动随机
        // 换一部（无限刷闭环，非手势，不受影响）。双保险：拖进度条期间（mSeeking）
        // 手势检测不喂事件。
        mGestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (mSeeking) return false;   // v2.1.93：拖进度条期间不判手势（防竖划误触）
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dy) > Math.abs(dx)
                        && Math.abs(dy) > SWIPE_MIN_DISTANCE && Math.abs(velocityY) > SWIPE_THRESHOLD_VELOCITY) {
                    if (mFeed) playFeedOffset(dy < 0 ? 1 : -1);   // 随刷：上滑换一部，下滑上一部（换剧只走手势）
                    else if (dy < 0) playNext();
                    else playPrev();
                    return true;
                }
                return false;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                togglePlayPause();
                return true;
            }
        });

        // 进度条拖拽
        mSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) mCurrentTime.setText(formatTime(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                mSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                mSeeking = false;
                try {
                    mVideoView.seekTo(seekBar.getProgress());
                } catch (Throwable ignored) {
                }
            }
        });

        // 播放状态：播完自动下集；出错先换线路再跳集
        mVideoView.setOnStateChangeListener(new VideoView.SimpleOnStateChangeListener() {
            @Override
            public void onPlayStateChanged(int playState) {
                if (playState == VideoView.STATE_PLAYBACK_COMPLETED) {
                    feedPlayNext();
                } else if (playState == VideoView.STATE_ERROR) {
                    String exo = com.github.tvbox.osc.player.HongguoExoPlayer.lastError;
                    onPlaybackFailure("播放器报错" + (TextUtils.isEmpty(exo) ? "" : "：" + clip(exo, 90)));
                } else if (playState == VideoView.STATE_PLAYING) {
                    cancelWatchdog();
                    mProgress.setVisibility(View.GONE);
                    mFailStreak = 0;
                    mFailPaused = false;
                    mError.setVisibility(View.GONE);
                    if (mBtnPlay != null) mBtnPlay.setText("暂停");   // v2.1.98 按钮文案同步
                    updateInfo();
                    recordHistoryOnce();   // v2.1.187：起播成功才记历史（解析失败/跳过的集不算看过）
                    mHandler.post(mProgressUpdateRun);
                    if (mFeed && !mFeedHintShown) {
                        mFeedHintShown = true;
                        showInfo("上滑换一部 · 按钮换集 · 点顶部剧名追剧", false);
                    }
                    if (mFeed) preloadFeedNext();   // 播起来后台预载下一部（换剧零等待）
                    scheduleHideControls();
                } else if (playState == VideoView.STATE_PAUSED) {
                    if (mBtnPlay != null) mBtnPlay.setText("播放");
                    showControls();
                } else if (playState == VideoView.STATE_PREPARING || playState == VideoView.STATE_BUFFERING) {
                    if (mError.getVisibility() == View.GONE) mProgress.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    // ═══════════════════════ 播放链路（core）═══════════════════════

    /** 换集入口：释放上一集 plan → resolve 新集。 */
    private void startPlay(int index) {
        if (index < 0 || index >= mChapters.size()) return;
        releasePlanQuiet();
        cancelWatchdog();
        mResolving = false;
        mFallbackTries = 0;
        mCurrentIndex = index;
        updateInfo();
        mProgress.setVisibility(View.VISIBLE);
        mError.setVisibility(View.GONE);
        mSeekBar.setProgress(0);
        mSeekBar.setMax(100);
        mCurrentTime.setText("00:00");
        mTotalTime.setText("00:00");
        showResolveStatus("解析中:第" + (index + 1) + "集…");
        com.github.tvbox.osc.player.HongguoExoPlayer.lastError = "";
        resolveAndPlay();
    }

    /** resolve 当前集 → 起 plan（url = core 本地流代理，headers 透传播放器）。 */
    private void resolveAndPlay() {
        if (isFinishing() || isDestroyed() || mResolving) return;
        mResolving = true;
        final int idx = mCurrentIndex;
        final JSONObject ch = mChapters.get(idx);
        new Thread(() -> {
            DuanjuApi.Plan plan = null;
            String err = null;
            try {
                // v2.1.103：ensureInit 失败不拦门（红果纯 Java 链路；core 源由数据层自然报错）
                try { DuanjuApi.ensureInit(this); } catch (Throwable t) { App.trace(TAG + " resolve core跳过: " + t.getMessage()); }
                // index 传集号（对齐上游 Episode.number：currentEpisode>0 否则位次+1；
                // 黄豆源 EpisodeString 回退/本地下载 localPlan 均按集号语义消费）
                plan = DuanjuApi.resolve(mDrama, ch, episodeNumber(ch, idx), 0);
            } catch (Throwable t) {
                err = t.getMessage();
                App.trace(TAG + " resolve失败 idx=" + idx + ": " + err);
            }
            String probe = "";
            if (plan != null) {
                // v2.1.86 诊断：主动探测本地流代理（3s），把故障劈成 core代理 vs 播放器 两半
                probe = probePlanUrl(plan.url);
                App.trace(TAG + " plan探测 idx=" + idx + " " + probe);
            }
            final DuanjuApi.Plan p = plan;
            final String e = err;
            final String pv = probe;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                mResolving = false;
                if (p == null) {
                    onResolveFailed(e);
                    return;
                }
                mPlan = p;
                playPlan(p);
            });
        }).start();
    }

    /** plan 喂播放器（headers 直接透传；core 代理/直链均适用）。 */
    private void playPlan(DuanjuApi.Plan plan) {
        try {
            Map<String, String> headers = new LinkedHashMap<>(plan.headers);
            App.trace(TAG + " 起播 url=" + clip(plan.url, 100)
                    + " route=" + (plan.routeIndex + 1) + "/" + plan.routeCount
                    + (plan.local ? " local" : ""));
            mVideoView.release();
            mVideoView.setUrl(plan.url, headers);
            mVideoView.start();
            scheduleWatchdog();
        } catch (Throwable t) {
            App.trace(TAG + " 起播异常: " + t.getMessage());
            onPlaybackFailure("起播异常");
        }
    }

    /** resolve 失败：VIP/付费/风控等 → 提示后自动换下一集（连续失败达到阈值则熔断停屏）。 */
    private void onResolveFailed(String err) {
        mProgress.setVisibility(View.GONE);
        mError.setVisibility(View.VISIBLE);
        String full = err == null ? "无错误信息" : err;
        mLastFailMsg = full;
        mFailStreak++;
        App.trace(TAG + " 解析失败(第" + mFailStreak + "次) idx=" + mCurrentIndex + ": " + full);
        if (mFailStreak >= FAIL_STREAK_PAUSE) {
            failPause("本集解析失败：" + clip(full, 90));
            return;
        }
        mError.setText("本集解析失败：" + clip(full, 90) + "\n自动换下一集…");
        mHandler.postDelayed(() -> {
                    if (!isFinishing() && !isDestroyed() && !mFailPaused) feedNextStep();
        }, 1500);
    }

    /** 解码类错误判定（media3：4001=解码器初始化失败 4003=解码失败；含 Decoder/Codec 特征词） */
    private static boolean looksLikeDecodeError(String reason) {
        if (TextUtils.isEmpty(reason)) return false;
        return reason.contains("4001") || reason.contains("4003")
                || reason.contains("Decoder") || reason.contains("decoder")
                || reason.contains("MediaCodec") || reason.contains("Codec");
    }

    /** 播放失败（STATE_ERROR/看门狗超时）：解码类先降内核，再 fallback 换线路，仍败跳集（连续失败达到阈值则熔断停屏）。 */
    private void onPlaybackFailure(String reason) {
        cancelWatchdog();
        // v2.1.141：解码类错误（5.1 H.264 High Profile avc1.64001F 4003/4001，隔壁 2026-11-14
        // 诊断交接）→ EXO 降级 ijk/ffmpeg 软解重播本集（方案 1）；解码器能力问题换线路/换集救不了
        if (!com.github.tvbox.osc.util.HongguoPlayerCore.isDegraded() && looksLikeDecodeError(reason)) {
            com.github.tvbox.osc.util.HongguoPlayerCore.markDegraded();
            App.trace(TAG + " 播放内核降级 ijk 软解(" + clip(reason, 80) + ")，重播本集");
            showInfo("切换软解内核重播本集…", false);
            com.github.tvbox.osc.util.HongguoPlayerCore.setup(mVideoView);
            startPlay(mCurrentIndex);
            return;
        }
        if (mPlan != null && mPlan.hasAlternative() && mFallbackTries < MAX_FALLBACK_TRIES) {
            doFallback();
            return;
        }
        App.trace(TAG + " 播放失败(" + reason + ") idx=" + mCurrentIndex
                + " route=" + (mPlan != null ? (mPlan.routeIndex + 1) + "/" + mPlan.routeCount : "-"));
        mLastFailMsg = reason;
        mFailStreak++;
        showInfo("播放失败，自动换下一集…", false);
        if (mFailStreak >= FAIL_STREAK_PAUSE) {
            failPause("播放失败：" + clip(reason, 90));
            return;
        }
        mHandler.postDelayed(() -> {
                    if (!isFinishing() && !isDestroyed() && !mFailPaused) feedNextStep();
        }, 1200);
    }

    /** v2.1.86 熔断：连续失败停轮换，错误全文+操作指引停屏（OK=重试本集，上=下一集）。 */
    private void failPause(String title) {
        mFailPaused = true;
        mProgress.setVisibility(View.GONE);
        mError.setVisibility(View.VISIBLE);
        mError.setText(title
                + "\n已连续" + mFailStreak + "集失败，自动换集已暂停"
                + "\nOK=重试本集  上=跳下一集  返回=退出"
                + "\n可回首页换源试（黄豆/青空次元/韩小圈等活源）");
        App.trace(TAG + " 熔断停屏: " + title);
    }

    /** 换线路（fallback：send 当前 plan 的 session，返回新 plan 整体替换）。 */
    private void doFallback() {
        final DuanjuApi.Plan old = mPlan;
        if (old == null || TextUtils.isEmpty(old.session)) {
            onPlaybackFailure("无会话");
            return;
        }
        mFallbackTries++;
        int next = old.routeIndex + 2;
        showResolveStatus("换线路 " + next + "/" + Math.max(next, old.routeCount) + "…");
        App.trace(TAG + " fallback " + mFallbackTries + "/" + MAX_FALLBACK_TRIES
                + " route=" + (old.routeIndex + 1) + "/" + old.routeCount);
        new Thread(() -> {
            DuanjuApi.Plan np = null;
            String err = null;
            try {
                np = DuanjuApi.fallback(old.session);
            } catch (Throwable t) {
                err = t.getMessage();
                App.trace(TAG + " fallback失败: " + err);
            }
            final DuanjuApi.Plan nP = np;
            final String e = err;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (nP == null) {
                    onPlaybackFailure(e != null ? e : "换线路失败");
                    return;
                }
                mPlan = nP;   // 旧 session 由 core 在 fallback 内部废弃，勿手动 release
                playPlan(nP);
            });
        }).start();
    }

    /** 释放上一集 plan（换集/退出时；fallback 替换不算）。 */
    private void releasePlanQuiet() {
        final DuanjuApi.Plan p = mPlan;
        mPlan = null;
        if (p == null || TextUtils.isEmpty(p.session)) return;
        new Thread(() -> DuanjuApi.releaseQuiet(p.session)).start();
    }

    // ═══════════════════════ 看门狗 ═══════════════════════

    private void scheduleWatchdog() {
        cancelWatchdog();
        final int idx = mCurrentIndex;
        mWatchdogRun = () -> {
            mWatchdogRun = null;
            if (isFinishing() || isDestroyed() || mCurrentIndex != idx) return;
            App.trace(TAG + " 起播超时(" + (PLAY_TIMEOUT_MS / 1000) + "s无画面) idx=" + idx);
            onPlaybackFailure("起播超时");
        };
        mHandler.postDelayed(mWatchdogRun, PLAY_TIMEOUT_MS);
    }

    private void cancelWatchdog() {
        if (mWatchdogRun != null) {
            mHandler.removeCallbacks(mWatchdogRun);
            mWatchdogRun = null;
        }
    }

    // ═══════════════════════ 换集 / 换剧 ═══════════════════════

    private void playNext() {
        if (mChapters.isEmpty()) return;
        if (mCurrentIndex + 1 < mChapters.size()) {
            startPlay(mCurrentIndex + 1);
        } else {
            showInfo("《" + mTitle + "》播完了\n正在随机换一部…", false);
            loadRandomDrama();
        }
    }

    private void playPrev() {
        if (mChapters.isEmpty()) return;
        if (mCurrentIndex > 0) {
            startPlay(mCurrentIndex - 1);
        } else {
            showInfo("已经是第1集了", true);
        }
    }

    /** 随机换一部：同源 catalog（优先当前分类）随机选剧 → detail → 从第1集播。 */
    private void loadRandomDrama() {
        final DuanjuApi.Drama origin = mDrama;
        new Thread(() -> {
            try {
                // v2.1.103：ensureInit 失败不拦门（红果纯 Java 链路；core 源由数据层自然报错）
                try { DuanjuApi.ensureInit(this); } catch (Throwable t) { App.trace(TAG + " random core跳过: " + t.getMessage()); }
                String src = origin != null ? origin.source() : "";
                if (TextUtils.isEmpty(src)) src = "huangdou";
                String cat = origin != null ? origin.category() : "";
                DuanjuApi.CatalogPage cp = null;
                for (int pg : new int[]{1 + sRandom.nextInt(3), 1}) {
                    try {
                        DuanjuApi.CatalogPage c = DuanjuApi.catalog(src, cat, pg, "", false);
                        if (c != null && !c.items.isEmpty()) {
                            cp = c;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (cp == null || cp.items.isEmpty()) {
                    postUi(() -> showError("换剧失败：目录拉不到，返回重选"));
                    return;
                }
                DuanjuApi.Drama pick = null;
                if (cp.items.size() > 1) {
                    for (int tries = 0; tries < 6; tries++) {
                        DuanjuApi.Drama c = cp.items.get(sRandom.nextInt(cp.items.size()));
                        if (c.id().equals(mLastRandomId)) continue;
                        pick = c;
                        break;
                    }
                }
                if (pick == null) pick = cp.items.get(sRandom.nextInt(cp.items.size()));
                mLastRandomId = pick.id();
                DuanjuApi.Detail d = DuanjuApi.detail(pick);
                if (d == null || d.chapters.isEmpty()) {
                    postUi(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            showInfo("这部没有可播剧集，再换一部…", false);
                            mHandler.postDelayed(() -> {
                                if (!isFinishing() && !isDestroyed()) loadRandomDrama();
                            }, 800);
                        }
                    });
                    return;
                }
                final List<JSONObject> chs = d.chapters;
                final DuanjuApi.Drama dd = d.drama;
                postUi(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    mDrama = dd;
                    mChapters.clear();
                    mChapters.addAll(chs);
                    mTitle = dd.title();
                    mPlan = null;          // 新剧无旧会话
                    startPlay(0);
                });
            } catch (Throwable t) {
                App.trace(TAG + " 随机换剧失败: " + t.getMessage());
                postUi(() -> showError("换剧失败：请稍后再试或返回重选"));
            }
        }).start();
    }


    // ═══════════════════════ 随刷流（v2.1.136 照抄聚合 feedPlayIntent）═══════════════════════

    /** 推荐池：红果三分类(short_play/comic_series/ai_series) web SSR catalog 各2页并行，
     *  合并去重洗牌——即"随刷一部"的推荐流（红果官方千人千面需登录，多分类随机池等价实现）。 */
    private void loadFeedPool() {
        final String[] cats = {"short_play", "comic_series", "ai_series"};
        new Thread(() -> {
            try {
                DuanjuApi.ensureInit(this);
            } catch (Throwable t) {
                App.trace(TAG + " Feed pool core跳过: " + t);
            }
            final List<DuanjuApi.Drama> all = Collections.synchronizedList(new ArrayList<>());
            final java.util.Set<String> seen = Collections.synchronizedSet(new java.util.HashSet<>());
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(cats.length);
            for (String cat : cats) {
                new Thread(() -> {
                    try {
                        for (int pg = 1; pg <= 2; pg++) {
                            try {
                                DuanjuApi.CatalogPage cp = DuanjuApi.catalog("hongguo", cat, pg, "", false);
                                if (cp == null || cp.items.isEmpty()) continue;
                                for (DuanjuApi.Drama d : cp.items) {
                                    if (d == null || TextUtils.isEmpty(d.id())) continue;
                                    if (seen.add(d.id())) all.add(d);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    } finally {
                        latch.countDown();
                    }
                }).start();
            }
            try {
                latch.await(20, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            postUi(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (all.isEmpty()) {
                    showError("随刷流拉取失败：红果目录不可用，返回重试");
                    return;
                }
                mFeedPool.clear();
                mFeedPool.addAll(all);
                Collections.shuffle(mFeedPool, sRandom);   // 洗牌：每次进入推荐顺序都不同
                playFeedOffset(1);
            });
        }).start();
    }

    /** 池内换剧（正=下一部/负=上一部；池尾重新洗牌回头部无限刷）；命中预载零等待。 */
    private void playFeedOffset(int offset) {
        if (mFeedPool.isEmpty()) return;
        int next = mFeedIndex + offset;
        if (next < 0) {
            showInfo("已经是这部了", true);
            return;
        }
        if (next >= mFeedPool.size()) {
            Collections.shuffle(mFeedPool, sRandom);
            next = 0;
        }
        mFeedIndex = next;
        DuanjuApi.Drama d = mFeedPool.get(next);
        releasePlanQuiet();
        cancelWatchdog();
        if (consumePreload(d)) return;
        mProgress.setVisibility(View.VISIBLE);
        mError.setVisibility(View.GONE);
        mSeekBar.setProgress(0);
        showResolveStatus("正在换剧：《" + clip(d.title(), 18) + "》…");
        new Thread(() -> {
            DuanjuApi.Detail det = null;
            try {
                det = DuanjuApi.detail(d);
            } catch (Throwable ignored) {
            }
            final DuanjuApi.Detail fdet = det;
            postUi(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (fdet == null || fdet.chapters.isEmpty()) {
                    mFailStreak++;
                    if (mFailStreak >= FAIL_STREAK_PAUSE) {
                        failPause("随刷流连续" + mFailStreak + "部无可用剧集");
                        return;
                    }
                    playFeedOffset(1);   // 跳过无剧集的，继续下一部
                    return;
                }
                mDrama = fdet.drama != null ? fdet.drama : d;
                mChapters.clear();
                mChapters.addAll(fdet.chapters);
                mTitle = mDrama.title();
                startPlay(0);
            });
        }).start();
    }

    /** 消费预载缓存（目标剧一致才用）：直接喂播放器零等待；跨剧 session 不安全则弃用。 */
    private boolean consumePreload(DuanjuApi.Drama d) {
        DuanjuApi.Drama pd = mPreDrama;
        List<JSONObject> pc = mPreChapters;
        DuanjuApi.Plan pp = mPrePlan;
        mPreDrama = null;
        mPreChapters = null;
        mPrePlan = null;
        if (pd == null || pp == null || pc == null || pc.isEmpty() || d == null
                || !TextUtils.equals(pd.id(), d.id())) return false;
        if (!TextUtils.isEmpty(pp.session)) return false;   // 有会话的 plan 跨剧复用不安全（红果 session 恒空）
        mDrama = pd;
        mChapters.clear();
        mChapters.addAll(pc);
        mTitle = pd.title();
        mPlan = pp;
        mCurrentIndex = 0;
        updateInfo();
        mProgress.setVisibility(View.VISIBLE);
        playPlan(pp);
        scheduleWatchdog();
        return true;
    }

    /** 预载下一部详情+第1集 plan（播起来后台预取，换剧零等待；失败静默作废）。 */
    private void preloadFeedNext() {
        if (!mFeed || mFeedPool.isEmpty() || mPreLoading || mPrePlan != null) return;
        int next = mFeedIndex + 1;
        if (next >= mFeedPool.size()) next = 0;
        final DuanjuApi.Drama d = mFeedPool.get(next);
        if (d == null || TextUtils.equals(d.id(), mFeedIndex >= 0 && mFeedIndex < mFeedPool.size() ? mFeedPool.get(mFeedIndex).id() : null)) return;
        mPreLoading = true;
        new Thread(() -> {
            DuanjuApi.Drama pd = null;
            List<JSONObject> pc = null;
            DuanjuApi.Plan pp = null;
            try {
                DuanjuApi.ensureInit(this);
                DuanjuApi.Detail det = DuanjuApi.detail(d);
                if (det != null && !det.chapters.isEmpty()) {
                    pd = det.drama != null ? det.drama : d;
                    pc = det.chapters;
                    pp = DuanjuApi.resolve(pd, pc.get(0), episodeNumber(pc.get(0), 0), 0);
                }
            } catch (Throwable ignored) {
            }
            final DuanjuApi.Drama fpd = pd;
            final List<JSONObject> fpc = pc;
            final DuanjuApi.Plan fpp = pp;
            postUi(() -> {
                mPreDrama = fpd;
                mPreChapters = fpc;
                mPrePlan = fpp;
                mPreLoading = false;
            });
        }).start();
    }

    /** v2.1.136：详情页工厂——红果子类覆写改跳 HongguoDuanjuDetailActivity（:hongguo 进程内闭环）。 */
    protected Intent detailIntent() {
        return new Intent(this, DuanjuDetailActivity.class);
    }

    /** 刷一刷：点顶部剧名进详情页选集（追剧语义）。 */
    private void openFeedDetail() {
        if (mDrama == null) return;
        try {
            Intent intent = detailIntent();
            intent.putExtra("drama", mDrama.raw.toString());
            intent.putExtra("title", mTitle);
            intent.putExtra("cover", mDrama.cover());
            startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    /** 下一步（失败自动恢复/熔断跳过统一入口）：随刷=换下一部（跳过坏剧），普通=下一集。 */
    private void feedNextStep() {
        if (mFeed) playFeedOffset(1);
        else playNext();
    }

    /** 播完自动流转：随刷=换下一部，普通=下一集。 */
    private void feedPlayNext() {
        if (mFeed) playFeedOffset(1);
        else playNext();
    }

    private void postUi(Runnable r) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) r.run();
        });
    }

    // ═══════════════════════ 进度与 UI ═══════════════════════

    private String chapterName(int idx) {
        try {
            JSONObject ch = mChapters.get(idx);
            String t = ch.optString("title", "");
            if (!t.trim().isEmpty()) return t;
            int n = 0;
            Object ce = ch.opt("currentEpisode");
            if (ce instanceof Number) n = ((Number) ce).intValue();
            else if (ce instanceof String) {
                try {
                    n = Integer.parseInt(((String) ce).trim());
                } catch (Throwable ignored) {
                }
            }
            return n > 0 ? "第" + n + "集" : "第" + (idx + 1) + "集";
        } catch (Throwable t) {
            return "第" + (idx + 1) + "集";
        }
    }

    private void updateProgress() {
        try {
            if (mSeeking || mVideoView == null) return;
            long current = mVideoView.getCurrentPosition();
            long duration = mVideoView.getDuration();
            if (duration > 0) {
                mSeekBar.setMax((int) duration);
                mSeekBar.setProgress((int) current);
                mCurrentTime.setText(formatTime((int) current));
                mTotalTime.setText(formatTime((int) duration));
            }
        } catch (Throwable ignored) {
        }
    }

    private String formatTime(int ms) {
        if (ms <= 0) return "00:00";
        int totalSec = ms / 1000;
        return String.format("%02d:%02d", totalSec / 60, totalSec % 60);
    }

    private void updateInfo() {
        if (mChapters.isEmpty()) return;
        String name = TextUtils.isEmpty(mTitle) ? "短剧" : mTitle;
        showInfo(name + " · " + chapterName(mCurrentIndex)
                + "  (" + (mCurrentIndex + 1) + "/" + mChapters.size() + ")", true);
        if (mBadgeText != null)
            mBadgeText.setText("‹ " + name + " · 第" + (mCurrentIndex + 1)
                    + "集 (" + (mCurrentIndex + 1) + "/" + mChapters.size() + ")");
    }

    /** 解析过程实时上屏（常驻到 STATE_PLAYING 时 updateInfo 覆盖）。 */
    private void showResolveStatus(final String s) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            mInfo.removeCallbacks(mInfoFadeRun);
            mInfo.setAlpha(1f);
            mInfo.setText(s);
            mInfo.setVisibility(View.VISIBLE);
        });
    }

    private void showInfo(String text, boolean fadeOut) {
        mInfo.setText(text);
        mInfo.setVisibility(View.VISIBLE);
        mInfo.setAlpha(1f);
        mInfo.removeCallbacks(mInfoFadeRun);
        if (fadeOut) mInfo.postDelayed(mInfoFadeRun, 3000);
    }

    private final Runnable mInfoFadeRun = () -> mInfo.animate().alpha(0f).setDuration(500).start();

    private void showError(String msg) {
        mProgress.setVisibility(View.GONE);
        mError.setVisibility(View.VISIBLE);
        mError.setText(msg);
    }

    private void togglePlayPause() {
        try {
            if (mVideoView.isPlaying()) {
                mVideoView.pause();
                if (mBtnPlay != null) mBtnPlay.setText("播放");   // v2.1.98 状态回调双保险
                showInfo("已暂停", true);
            } else {
                mVideoView.start();
                if (mBtnPlay != null) mBtnPlay.setText("暂停");
                showInfo("继续播放", true);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String brief(String s) {
        if (s == null) return "";
        s = s.replace("\n", " ").replace("\r", " ").trim();
        return s.length() > 24 ? s.substring(0, 24) : s;
    }

    /** v2.1.86：诊断用截断（较 brief 更长，供错误停屏/trace） */
    private static String clip(String s, int max) {
        if (s == null) return "";
        s = s.replace("\n", " ").replace("\r", " ").trim();
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    /** 集号（对齐上游 Episode.number：currentEpisode>0，否则位次+1）。 */
    private static int episodeNumber(JSONObject ch, int pos) {
        int n = 0;
        Object ce = ch.opt("currentEpisode");
        if (ce instanceof Number) {
            n = ((Number) ce).intValue();
        } else if (ce instanceof String) {
            try {
                n = Integer.parseInt(((String) ce).trim());
            } catch (Throwable ignored) {
            }
        }
        return n > 0 ? n : pos + 1;
    }

    /** v2.1.187：起播成功埋历史（每剧每集只记一次；写盘走后台线程）。
      *  详情页据此灰显已看集数、续播到上次集；历史页按新→旧展示。 */
    private void recordHistoryOnce() {
        try {
            if (mDrama == null || mDrama.id().isEmpty()) return;
            if (mCurrentIndex < 0 || mCurrentIndex >= mChapters.size()) return;
            final String key = mDrama.id() + "#" + mCurrentIndex;
            if (key.equals(mRecordedKey)) return;
            mRecordedKey = key;
            final DuanjuApi.Drama d = mDrama;
            final int ep = episodeNumber(mChapters.get(mCurrentIndex), mCurrentIndex);
            new Thread(() -> {
                try {
                    com.github.tvbox.osc.api.DuanjuHistory.record(d, ep);
                } catch (Throwable ignored) {
                }
            }, "duanju-hist").start();
        } catch (Throwable ignored) {
        }
    }

    /**
     * v2.1.86 诊断：core 本地流代理主动探测（GET 头段 1KB）。
     * 返回 "code=200 type=… head=#EXTM3U…" → 代理通、流为 HLS；
     * code=4xx/5xx/异常 → core/网络侧问题（如 "播放已结束"=会话失效）。
     */
    private static String probePlanUrl(String url) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(3000);
            c.setRequestMethod("GET");
            c.setRequestProperty("Range", "bytes=0-1023");
            int code = c.getResponseCode();
            String type = c.getContentType();
            StringBuilder head = new StringBuilder();
            try {
                java.io.InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                if (is != null) {
                    byte[] buf = new byte[64];
                    int r = is.read(buf);
                    for (int i = 0; i < r; i++) {
                        int b = buf[i] & 0xFF;
                        head.append(b >= 0x20 && b < 0x7F ? (char) b : '.');
                    }
                    is.close();
                }
            } catch (Throwable ignored) {
            }
            return "code=" + code + " type=" + type + " head=" + head;
        } catch (Throwable t) {
            return "异常: " + t.getMessage();
        } finally {
            if (c != null) try {
                c.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    // ═══════════════════════ 输入：手势 + 遥控器 ═══════════════════════

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN) showControls();
        // v2.1.93：拖进度条期间不喂手势检测（dispatch 层先于 SeekBar 收到全部
        // 事件，不挡的话拖条的 fling 分量会被手势判定吞掉）
        if (mGestureDetector != null && !mSeeking) mGestureDetector.onTouchEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // v2.1.96：BACK 不呼出控件（旧版无条件 showControls，BACK 也会先把控件
        // 呼出，导致 onBackPressed 的"控件隐藏"分支永远走不到——实为死代码）。
        // 其余键照旧呼出。
        if (keyCode != KeyEvent.KEYCODE_BACK) showControls();
        // v2.1.86 熔断停屏时：OK=重试本集（清计数），上=下一集，其余键保持导航/退出
        if (mFailPaused) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    mFailStreak = 0;
                    mFailPaused = false;
                    mError.setVisibility(View.GONE);
                    startPlay(mCurrentIndex);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    mFailStreak = 0;
                    mFailPaused = false;
                    mError.setVisibility(View.GONE);
                    playNext();
                    return true;
            }
        }
        // v2.1.182（老洪实案：播放中遥控选不到"上一集/选集/比例"按钮）：旧键位
        // UP/DOWN=换集、OK=暂停——按键全被吞，按钮 focusable 但焦点永远到不了。
        // 新键位（焦点分流）：
        //   净屏/焦点不在按钮行：UP=下一集（原手感保留）、DOWN=焦点进按钮行
        //   第一颗就是"‹ 上一集"（DOWN+OK 两键上一集）、OK=暂停/继续
        //   焦点在按钮行：左右=按钮间移动（系统默认）、OK=点击按钮（系统默认）、
        //   UP=收起控件回净屏
        if (focusOnControls()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    hideControls();
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    return super.onKeyDown(keyCode, event);   // 系统焦点导航/点击
            }
        }
        switch (keyCode) {
            // v2.1.93：删左右键随机换剧（与横划换片同源下线——随机刷一刷入口已不存在；
            // 左右键落回系统默认焦点导航，焦点在进度条上时天然支持微调 seek）
            case KeyEvent.KEYCODE_DPAD_UP:
                playNext();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                // v2.1.182：DOWN=焦点进按钮行（代替原 playPrev——上一集改走
                // "DOWN 进按钮行 → 第一颗就是 ‹ 上一集 → OK"，两键）
                showControls();
                View first = findViewById(R.id.hg_btn_prev);
                if (first != null) first.requestFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                togglePlayPause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                playNext();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                playPrev();
                return true;
            case KeyEvent.KEYCODE_MENU:          // v2.1.98：MENU 键同「选集」按钮入口
                showControls();
                showEpisodeDialog();
                return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    /** v2.1.182：焦点是否在底部按钮行（hg_btn_row 内）——按键分流判据 */
    private boolean focusOnControls() {
        View v = getCurrentFocus();
        if (v == null) return false;
        android.view.ViewParent p = v.getParent();
        while (p instanceof View) {
            if (p == findViewById(R.id.hg_btn_row)) return true;
            p = ((View) p).getParent();
        }
        return false;
    }

    // ═══════════════════════ 选集面板 / 画面比例（v2.1.98）═══════════════════════

    /** 选集面板：5 列网格，当前集薄荷绿高亮，点击跳播；遥控可导航（AlertDialog 焦点链）。 */
    private void showEpisodeDialog() {
        if (mChapters.isEmpty() || isFinishing() || isDestroyed()) return;
        dismissEpisodeDialog();
        android.widget.GridView gv = new android.widget.GridView(this);
        gv.setNumColumns(5);
        gv.setHorizontalSpacing(dp(8));
        gv.setVerticalSpacing(dp(8));
        gv.setPadding(dp(16), dp(12), dp(16), dp(12));
        gv.setSelector(R.drawable.shape_setting_model_focus);
        gv.setAdapter(new android.widget.BaseAdapter() {
            @Override
            public int getCount() {
                return mChapters.size();
            }

            @Override
            public Object getItem(int position) {
                return position;
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                TextView tv = (convertView instanceof TextView) ? (TextView) convertView
                        : new TextView(DuanjuPlayActivity.this);
                if (convertView == null) {
                    tv.setGravity(android.view.Gravity.CENTER);
                    tv.setTextSize(15);
                    tv.setBackgroundResource(R.drawable.shape_setting_model_focus);
                    tv.setPadding(dp(4), dp(10), dp(4), dp(10));
                }
                tv.setText(chapterName(position));
                tv.setTextColor(position == mCurrentIndex ? 0xFF4CD9A5 : 0xFFFFFFFF);
                return tv;
            }
        });
        gv.setOnItemClickListener((parent, view, position, id) -> {
            dismissEpisodeDialog();
            if (position != mCurrentIndex) startPlay(position);
        });
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("选集 · 《" + clip(mTitle, 22) + "》 共" + mChapters.size() + "集")
                .setView(gv)
                .setOnCancelListener(d -> showControls())
                .create();
        dlg.show();
        mEpisodeDialog = dlg;
        // 长列表滚到当前集（须在 show 之后定位）
        final int cur = mCurrentIndex;
        gv.post(() -> {
            try {
                if (cur > 4) gv.smoothScrollToPosition(Math.max(0, cur - 4));
            } catch (Throwable ignored) {
            }
        });
    }

    private void dismissEpisodeDialog() {
        try {
            if (mEpisodeDialog != null && mEpisodeDialog.isShowing()) mEpisodeDialog.dismiss();
        } catch (Throwable ignored) {
        }
        mEpisodeDialog = null;
    }

    /** 画面比例循环：默认→16:9→4:3→铺满→裁剪放大（竖屏短剧铺满去黑边用「裁剪放大」）。 */
    private void cycleScale() {
        mScaleIdx = (mScaleIdx + 1) % SCALE_MODES.length;
        applyScale();
    }

    private void applyScale() {
        try {
            mVideoView.setScreenScaleType(SCALE_MODES[mScaleIdx]);
        } catch (Throwable ignored) {
        }
        if (mBtnScale != null) mBtnScale.setText("比例:" + SCALE_NAMES[mScaleIdx]);
        showInfo("画面比例：" + SCALE_NAMES[mScaleIdx], true);
        scheduleHideControls();
    }

    /** v2.1.100 全屏：横竖屏旋转切换（对齐影视播放器 landscape_portrait；Manifest 固定
     *  sensorLandscape，运行时 setRequestedOrientation 覆盖之）。竖屏短剧切竖屏=画面最大化。 */
    private void toggleFullscreen() {
        try {
            int orient = getRequestedOrientation();
            boolean landscape = orient == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    || orient == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    || orient == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
            if (landscape) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
                if (mBtnFullscreen != null) mBtnFullscreen.setText("还原");
                showInfo("已切竖屏（画面最大化），再按「还原」回横屏", true);
            } else {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                if (mBtnFullscreen != null) mBtnFullscreen.setText("全屏");
                showInfo("已切横屏，再按「全屏」回竖屏", true);
            }
            scheduleHideControls();
        } catch (Throwable t) {
            showInfo("全屏切换失败：" + t.getMessage(), true);
        }
    }

    // ═══════════════════════ 控件自动隐藏 / 徽章 ═══════════════════════

    private void setControlsVisible(boolean visible) {
        int v = visible ? View.VISIBLE : View.GONE;
        if (mBadgeRow != null) mBadgeRow.setVisibility(v);
        if (mBottomBar != null) mBottomBar.setVisibility(v);
        if (mBtnRow != null) mBtnRow.setVisibility(v);   // v2.1.98 按钮行随进度条同显隐
    }

    private void showControls() {
        mControlsShown = true;
        setControlsVisible(true);
        mHandler.removeCallbacks(mControlsHideRun);
    }

    private void scheduleHideControls() {
        mHandler.removeCallbacks(mControlsHideRun);
        mHandler.postDelayed(mControlsHideRun, 4000);
    }

    /** 左上徽章：‹ 剧名 · 第N集 (n/m)（同红果） */
    private void buildBadgeRow() {
        try {
            android.view.ViewGroup root = (android.view.ViewGroup) mVideoView.getParent();
            mBadgeRow = new android.widget.LinearLayout(this);
            mBadgeRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            mBadgeRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.TOP | android.view.Gravity.LEFT);
            lp.leftMargin = dp(24);
            lp.topMargin = dp(20);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(0x66000000);
            bg.setCornerRadius(dp(16));
            mBadgeRow.setBackground(bg);
            int padH = dp(14), padV = dp(8);
            mBadgeRow.setPadding(padH, padV, padH, padV);
            mBadgeText = new TextView(this);
            mBadgeText.setTextSize(15);
            mBadgeText.setTextColor(0xFFFFFFFF);
            mBadgeText.setSingleLine();
            mBadgeText.setEllipsize(TextUtils.TruncateAt.END);
            // v2.1.136：点顶部剧名进详情页追剧（feed 语义，对齐聚合 duanjuBadgeText）。
            mBadgeText.setOnClickListener(v -> openFeedDetail());
            mBadgeRow.addView(mBadgeText, new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(mBadgeRow, lp);
        } catch (Throwable ignored) {
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ═══════════════════════ 生命周期 ═══════════════════════

    @Override
    protected void onResume() {
        super.onResume();
        if (mVideoView != null) mVideoView.resume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        mHandler.removeCallbacks(mProgressUpdateRun);
        if (mVideoView != null) mVideoView.pause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mHandler.removeCallbacksAndMessages(null);
        dismissEpisodeDialog();
        final DuanjuApi.Plan p = mPlan;
        mPlan = null;
        // 后台尽力通知 core（进程未死则生效；进程死了 core 随进程消亡）
        new Thread(() -> {
            DuanjuApi.cancelPlaybackQuiet();
            if (p != null && !TextUtils.isEmpty(p.session)) DuanjuApi.releaseQuiet(p.session);
        }).start();
        if (mVideoView != null) mVideoView.release();
    }

    @Override
    public void onBackPressed() {
        // v2.1.96：熔断停屏态按文案承诺（"返回=退出"）直接退出
        if (mFailPaused) {
            if (mVideoView != null) mVideoView.release();
            super.onBackPressed();
            return;
        }
        // v2.1.96 播放条可收起（借官方 3.0）：显示中按返回=收起（净屏观剧），
        // 隐藏时按返回=退出
        if (mControlsShown) {
            hideControls();
            return;
        }
        if (mVideoView != null) mVideoView.release();
        super.onBackPressed();
    }

    /** v2.1.96：收起播放控件并取消 4s 自动隐藏定时（与自动隐藏殊途回归） */
    private void hideControls() {
        mControlsShown = false;
        setControlsVisible(false);
        mHandler.removeCallbacks(mControlsHideRun);
    }
}
