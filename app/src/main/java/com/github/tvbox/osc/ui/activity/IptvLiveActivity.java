package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.github.tvbox.osc.api.IptvData;
import com.github.tvbox.osc.api.IptvEpg;
import com.github.tvbox.osc.bean.IJKCode;
import com.github.tvbox.osc.player.IjkmPlayer;
import com.github.tvbox.osc.player.IptvExoPlayer;
import com.github.tvbox.osc.player.MyVideoView;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

import xyz.doikki.videoplayer.player.VideoView;

/**
 * ═══════════════════════════════════════════════════════════════
 * 非凡TV·IPTV 独立频道（v2.1.139 建，v2.1.140 加回看）
 * ═══════════════════════════════════════════════════════════════
 * 老洪需求（2026-11-14）：福建电信 IPTV（81 台，PLTV 单播 HLS，
 * 家庭宽带内免鉴权秒开）——完全独立的频道，不与央视频/电视直播耦合。
 * v2.1.140（统一直播口）：首页设置「直播入口」三选（IPTV 默认）本页即
 * 直播口之一；频道表/记忆与首页大窗共享（IptvData + iptv_last_index）。
 *
 * 播放：IptvExoPlayer 硬解优先（对接说明 §10）；EXO 连败 3 次粘性降级
 *   ijk 软解；4K 台失败直接提示不重试；10s 起播看门狗。
 * 回看（v2.1.140，对接说明 §4）：遥控【菜单】呼出当前台节目单——
 *   EPG（公共 XMLTV，9 天）取真节目名，◀▶ 切日期（今天+过去 6 天），
 *   ▲▼ 选节目，OK → TVOD playseek 点播；无节目单的台自动降时间轴
 *   （2 小时粒度）回看；EPG 每日拉一次缓存本地。
 * 操作：▲▼切台、OK 弹列表、菜单 回看、返回退出；触屏轻点弹列表。
 * ═══════════════════════════════════════════════════════════════
 */
public class IptvLiveActivity extends Activity {

    private static final String TAG = "IptvLive";
    private static final long MASK_MIN_MS = 240;

    private final ArrayList<IptvData.Chan> channels = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private FrameLayout root;
    private MyVideoView mVideoView;
    private LinearLayout channelPanel;
    private ScrollView channelScroll;
    private LinearLayout channelList;
    private TextView[] rowTitles;
    private TextView statusInfo;
    private FrameLayout mMask;
    private TextView mMaskNum, mMaskName, mMaskStatus;
    private int panelWidthPx;

    private int currentIndex = 0;
    private int listSelection = 0;
    private boolean listOpen = false;
    private boolean maskShown = false;
    private boolean errorState = false;
    /** 引擎降级标记：EXO 连续 3 败后粘性降 ijk（本次会话内不再试 EXO，
     *  4K 台除外——4K 软解必卡死，必须 EXO 硬解） */
    private boolean engineDegraded = false;
    /** EXO 连续失败计数（STATE_PLAYING 清零） */
    private int exoFailCount = 0;
    private int errorRetryCount = 0;
    private long maskShownAt = 0L;
    /** 起播看门狗：EXO 在假 MediaCodec 环境会挂死不上抛错误
     *  （模拟器实证：39 条内部错误、STATE_ERROR 始终未达），
     *  10s 无画面计一次引擎失败进降级链（v2.1.73 看门狗先例） */
    private Runnable engineWatchdog = null;
    private static final long ENGINE_WATCHDOG_MS = 10000;

    // ───────── v2.1.140 回看（对接说明 §4）─────────
    private FrameLayout catchupPanel;
    private LinearLayout dayTabRow;
    private TextView[] dayTabs;
    private ScrollView progScroll;
    private LinearLayout progList;
    private TextView catchupTitle;
    private boolean catchupOpen = false;
    /** 0=今天，1=昨天，… 6=6天前（窗口 6 天，对接说明 §4.4） */
    private int dayTabIdx = 1;
    private int progSel = 0;
    private final List<IptvEpg.Prog> dayProgs = new ArrayList<>();
    /** 正在回看的节目名（null=在播直播）与回看 URL（重连用） */
    private String playingCatchupTitle = null;
    private String lastCatchupUrl = null;
    /** 当前回看节目起止 epoch 秒（◀▶ 进退边界计算）与 OSD 复位器 */
    private long catchupStartSec = 0, catchupEndSec = 0;
    private Runnable seekOsdReset = null;
    private static final long SEEK_STEP_MS = 30000;   // 回看 ◀▶ 步进 30s

    private final Runnable hideMaskRunnable = new Runnable() {
        @Override public void run() {
            if (mMask != null) mMask.setVisibility(View.GONE);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 全屏 + 常亮（同 YspLiveActivity 已验证配方）
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        channels.addAll(IptvData.channels(this));
        if (channels.isEmpty()) {
            android.util.Log.e(TAG, "IPTV 频道表为空（assets/" + IptvData.ASSET_M3U + " 缺失或损坏）");
            finish();
            return;
        }
        buildUI();

        // 回看 EPG 预热（公共源 ~524KB，后台拉+解析，菜单键打开时基本已就绪）
        try { IptvEpg.ensureAsync(getApplicationContext(), null); } catch (Throwable ignored) { }

        // 初始台：上次观看，越界兜底 0
        int start = 0;
        try { start = Hawk.get(IptvData.HAWK_LAST, 0); } catch (Throwable ignored) { }
        if (start < 0 || start >= channels.size()) start = 0;
        currentIndex = start;
        listSelection = start;
        refreshListColors();
        playChannel(start);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        try { Hawk.put(IptvData.HAWK_LAST, currentIndex); } catch (Throwable ignored) { }
        if (mVideoView != null) {
            try { mVideoView.release(); } catch (Throwable ignored) { }
            mVideoView = null;
        }
    }

    // ───────────────────────── UI 构建 ─────────────────────────

    private void buildUI() {
        root = new FrameLayout(this);
        root.setBackgroundColor(android.graphics.Color.BLACK);

        // 原生播放器（全屏）
        mVideoView = new MyVideoView(this);
        mVideoView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mVideoView.setOnStateChangeListener(new VideoView.SimpleOnStateChangeListener() {
            @Override
            public void onPlayStateChanged(int playState) {
                android.util.Log.d(TAG, "播放状态: " + playState);
                if (playState == VideoView.STATE_PLAYING) {
                    errorRetryCount = 0;
                    exoFailCount = 0;
                    disarmEngineWatchdog();
                    tryHideMask();
                    statusInfo.setText(playingCatchupTitle != null
                            ? "▶ 回看 · " + playingCatchupTitle
                            : "▶ " + safeName(currentIndex));
                } else if (playState == VideoView.STATE_ERROR) {
                    disarmEngineWatchdog();
                    handlePlaybackFailure("播放错误");
                } else if (playState == VideoView.STATE_PLAYBACK_COMPLETED) {
                    // v2.1.140：回看播完自动回直播；直播是无限流不会触发
                    if (playingCatchupTitle != null) {
                        android.util.Log.d(TAG, "回看播完，自动回直播");
                        statusInfo.setText("回看结束 · 回到直播");
                        handler.postDelayed(new Runnable() {
                            @Override public void run() {
                                if (!isFinishing()) playChannel(currentIndex);
                            }
                        }, 800);
                    }
                } else if (playState == VideoView.STATE_PREPARING
                        || playState == VideoView.STATE_BUFFERING) {
                    if (maskShown) setMaskStage("起播中…");
                }
            }
        });
        // 触屏轻点弹/收列表（无遥控器设备入口）
        mVideoView.setOnTouchListener(new View.OnTouchListener() {
            private float downX = 0f, downY = 0f;
            @Override public boolean onTouch(View w, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    downX = ev.getX(); downY = ev.getY();
                    return true;
                }
                if (ev.getAction() == MotionEvent.ACTION_UP) {
                    float dx = ev.getX() - downX, dy = ev.getY() - downY;
                    if (dx * dx + dy * dy < 25 * 25) {
                        if (listOpen) hideList(); else showList();
                    }
                    return true;
                }
                return true;
            }
        });
        root.addView(mVideoView);

        // 频道面板（左滑 35% 宽）
        buildChannelPanel();

        // 回看节目单面板（v2.1.140，菜单键呼出）
        buildCatchupPanel();

        // 左下状态提示
        statusInfo = new TextView(this);
        statusInfo.setTextSize(14);
        statusInfo.setTextColor(0xFF7FB6D9);
        statusInfo.setPadding(24, 12, 24, 12);
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.LEFT);
        sl.bottomMargin = 36; sl.leftMargin = 20;
        root.addView(statusInfo, sl);

        // 切台遮罩：黑底 + 大字频道号 + 频道名 + 状态行
        mMask = new FrameLayout(this);
        mMask.setBackgroundColor(android.graphics.Color.BLACK);
        mMask.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout mc = new LinearLayout(this);
        mc.setOrientation(LinearLayout.VERTICAL);
        mc.setGravity(Gravity.CENTER);
        mMask.addView(mc, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        mMaskNum = new TextView(this);
        mMaskNum.setTextSize(90);
        mMaskNum.setTextColor(0xFF00E5C7);
        mMaskNum.setGravity(Gravity.CENTER);
        mc.addView(mMaskNum, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mMaskName = new TextView(this);
        mMaskName.setTextSize(30);
        mMaskName.setTextColor(0xFFEEEEEE);
        mMaskName.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mnl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mnl.topMargin = 24;
        mc.addView(mMaskName, mnl);
        mMaskStatus = new TextView(this);
        mMaskStatus.setTextSize(15);
        mMaskStatus.setTextColor(0xFF7FB6D9);
        mMaskStatus.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams msl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msl.topMargin = 18;
        mc.addView(mMaskStatus, msl);
        mMask.setVisibility(View.GONE);
        root.addView(mMask);

        setContentView(root);
    }

    private void buildChannelPanel() {
        channelPanel = new LinearLayout(this);
        channelPanel.setOrientation(LinearLayout.VERTICAL);
        channelPanel.setBackgroundColor(0xE6141418);
        panelWidthPx = Math.max(360,
                getResources().getDisplayMetrics().widthPixels * 35 / 100);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(
                panelWidthPx, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.LEFT | Gravity.TOP);
        channelPanel.setLayoutParams(pl);
        channelPanel.setVisibility(View.GONE);

        TextView title = new TextView(this);
        title.setTextSize(16);
        title.setTextColor(0xFF00E5C7);
        title.setPadding(28, 24, 20, 10);
        title.setText("IPTV · 福建电信 · " + channels.size() + " 台");
        // v2.1.140：点标题也能呼出回看（触屏入口）
        title.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showCatchupPanel(); }
        });
        channelPanel.addView(title);

        TextView hint = new TextView(this);
        hint.setTextSize(12);
        hint.setTextColor(0xFF8899AA);
        hint.setPadding(28, 0, 20, 14);
        hint.setText("▲▼ 选台　OK 播放　菜单 回看");
        channelPanel.addView(hint);

        channelScroll = new ScrollView(this);
        channelScroll.setVerticalScrollBarEnabled(false);
        channelList = new LinearLayout(this);
        channelList.setOrientation(LinearLayout.VERTICAL);
        channelScroll.addView(channelList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rowTitles = new TextView[channels.size()];
        for (int i = 0; i < channels.size(); i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(28, 10, 20, 10);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            TextView t = new TextView(this);
            t.setTextSize(17);
            t.setTextColor(0xFFE8E8E8);
            t.setSingleLine();
            row.addView(t, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            rowTitles[i] = t;
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { playSelected(idx); }
            });
            channelList.addView(row, rl);
            updateListRow(i);
        }
        channelPanel.addView(channelScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(channelPanel);
    }

    private void updateListRow(int i) {
        if (rowTitles == null || i < 0 || i >= rowTitles.length) return;
        rowTitles[i].setText(String.format("%02d  %s%s", i + 1,
                i == currentIndex ? "▶ " : "", channels.get(i).name));
        rowTitles[i].setTextColor(i == listSelection ? 0xFF00E5C7 : 0xFFE8E8E8);
    }

    // ───────────────────────── 切台与播放 ─────────────────────────

    private String safeName(int idx) {
        try { return channels.get(idx).name; } catch (Throwable t) { return ""; }
    }

    /** 切台（含初始起播）：遮罩 → 引擎选择（防御）→ setUrl 起播
     *  注意：这里不清 errorRetryCount——重连重进本方法时若清零，
     *  3 次上限会被每次重试自我复位 → 无限循环（模拟器实证过）。 */
    private void playChannel(int idx) {
        if (idx < 0 || idx >= channels.size()) return;
        currentIndex = idx;
        listSelection = idx;
        refreshListColors();
        errorState = false;
        playingCatchupTitle = null;   // 切台即回直播
        lastCatchupUrl = null;
        catchupStartSec = 0;
        catchupEndSec = 0;
        showMask(String.format("%02d", idx + 1), safeName(idx));
        statusInfo.setText("切台 → " + safeName(idx));
        android.util.Log.d(TAG, "IPTV 播放: " + safeName(idx) + " " + channels.get(idx).url);
        try {
            mVideoView.release();
            applyEngine(idx);
            HashMap<String, String> header = new HashMap<>();
            header.put("User-Agent", "Lavf/59.27.100");
            mVideoView.setUrl(channels.get(idx).url, header);
            mVideoView.start();
            setMaskStage("起播中…");
            armEngineWatchdog();
        } catch (Throwable t) {
            setMaskStage("播放器异常: " + t.getMessage());
            errorState = true;
        }
    }

    /** 播放失败统一处理（STATE_ERROR 与看门狗共用）：
     *  4K 台直接提示不重试（软解 4K 必卡死，对接说明 §10.4）；
     *  EXO 连败 3 次粘性降级 ijk 软解；已降级则普通重连上限 3 */
    private void handlePlaybackFailure(String reason) {
        boolean is4k = safeName(currentIndex).contains("4K");
        if (is4k) {
            android.util.Log.d(TAG, "4K 台播放失败(" + reason + ")，提示不重试");
            setMaskStage("4K 超出本机解码能力\n按【OK】重试");
            statusInfo.setText("4K 解码失败");
            errorState = true;
            return;
        }
        if (!engineDegraded) {
            exoFailCount++;
            android.util.Log.d(TAG, "EXO 失败(" + reason + ") 连败 " + exoFailCount + "/3");
            if (exoFailCount >= 3) {
                engineDegraded = true;
                setMaskStage("切换备用引擎（ijk 软解）…");
                statusInfo.setText("切换备用引擎");
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (!isFinishing()) replayCurrent();
                    }
                }, 800);
                return;
            }
        } else {
            errorRetryCount++;
            android.util.Log.d(TAG, "ijk 失败(" + reason + ") 重连 " + errorRetryCount + "/3");
            if (errorRetryCount >= 3) {
                setMaskStage("播放连续失败，按【OK】重试");
                statusInfo.setText("播放失败");
                errorState = true;
                return;
            }
        }
        if (!engineDegraded) {
            errorRetryCount++;
            if (errorRetryCount > 3) {
                setMaskStage("播放连续失败，按【OK】重试");
                statusInfo.setText("播放失败");
                errorState = true;
                return;
            }
        }
        setMaskStage("播放中断，自动重连（" + Math.max(1, errorRetryCount) + "/3）…");
        statusInfo.setText("播放中断，重连中…");
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!isFinishing()) replayCurrent();
            }
        }, 2000);
    }

    /** 重播当前内容：回看中重播回看流，否则播当前台直播 */
    private void replayCurrent() {
        if (lastCatchupUrl != null && playingCatchupTitle != null) {
            playCatchupUrl(currentIndex, playingCatchupTitle, lastCatchupUrl,
                    catchupStartSec, catchupEndSec);
        } else {
            playChannel(currentIndex);
        }
    }

    /** 起播看门狗：起播后 10s 仍无画面（mask 还在）计一次引擎失败 */
    private void armEngineWatchdog() {
        disarmEngineWatchdog();
        final int watchIdx = currentIndex;
        engineWatchdog = new Runnable() {
            @Override public void run() {
                if (isFinishing() || isDestroyed()) return;
                if (!maskShown || currentIndex != watchIdx) return;
                android.util.Log.d(TAG, "起播看门狗：10s 无画面，计引擎失败");
                handlePlaybackFailure("起播超时10s");
            }
        };
        handler.postDelayed(engineWatchdog, ENGINE_WATCHDOG_MS);
    }

    private void disarmEngineWatchdog() {
        if (engineWatchdog != null) {
            handler.removeCallbacks(engineWatchdog);
            engineWatchdog = null;
        }
    }

    /** 引擎策略（对接说明 §10）：IptvExoPlayer 硬解优先（IPTV 页自管内核，
     *  不碰 Hawk/ApiConfig 配置链，影视/直播页零影响）；
     *  已粘性降级且非 4K 台时直接用 ijk 软解 */
    private void applyEngine(int idx) {
        boolean is4k = safeName(idx).contains("4K");
        // 模拟器假 MediaCodec 会 SIGSEGV 杀进程（实证）→ 预降级 ijk；真机 EXO 硬解优先
        boolean useIjk = IptvData.onEmulator() || (engineDegraded && !is4k);
        android.util.Log.d(TAG, "引擎: " + (useIjk ? "ijk 软解" + (IptvData.onEmulator() ? "（模拟器预降级）" : "（已降级）") : "IptvExoPlayer（EXO 硬解优先）")
                + (is4k && !useIjk ? " [4K 台强制 EXO]" : ""));
        if (useIjk) {
            mVideoView.setPlayerFactory(buildIjkFactory());
            return;
        }
        mVideoView.setPlayerFactory(
                new xyz.doikki.videoplayer.player.PlayerFactory<IptvExoPlayer>() {
                    @Override public IptvExoPlayer createPlayer(Context context) {
                        return new IptvExoPlayer(context);
                    }
                });
    }

    /** ijk 软解工厂（自建 IJKCode，不依赖 ApiConfig；EXO 极端环境兜底） */
    private xyz.doikki.videoplayer.player.PlayerFactory<IjkmPlayer> buildIjkFactory() {
        final IJKCode soft = new IJKCode();
        soft.setName("软解码");
        soft.setOption(new LinkedHashMap<String, String>());
        return new xyz.doikki.videoplayer.player.PlayerFactory<IjkmPlayer>() {
            @Override public IjkmPlayer createPlayer(Context context) {
                return new IjkmPlayer(context, soft);
            }
        };
    }

    // ───────────────────────── 遮罩控制 ─────────────────────────

    private void showMask(String num, String name) {
        maskShownAt = SystemClock.uptimeMillis();
        maskShown = true;
        mMaskNum.setText(num);
        mMaskName.setText(name);
        mMaskStatus.setText("");
        mMask.setVisibility(View.VISIBLE);
        mMask.bringToFront();
    }

    private void setMaskStage(String stage) {
        if (mMaskStatus != null) mMaskStatus.setText(stage);
    }

    /** 撤罩：不足 240ms 补齐再撤（防一闪而过） */
    private void tryHideMask() {
        if (!maskShown) return;
        maskShown = false;
        handler.removeCallbacks(hideMaskRunnable);
        long elapsed = SystemClock.uptimeMillis() - maskShownAt;
        long remain = MASK_MIN_MS - elapsed;
        if (remain > 0) handler.postDelayed(hideMaskRunnable, remain);
        else hideMaskRunnable.run();
    }

    // ───────────────────────── 列表 ─────────────────────────

    private void showList() {
        listOpen = true;
        listSelection = currentIndex;
        refreshListColors();
        channelPanel.setVisibility(View.VISIBLE);
        channelPanel.bringToFront();
        android.view.animation.TranslateAnimation in =
                new android.view.animation.TranslateAnimation(-panelWidthPx, 0, 0, 0);
        in.setDuration(200);
        channelPanel.startAnimation(in);
        channelScroll.post(new Runnable() {
            @Override public void run() {
                View row = (View) rowTitles[listSelection].getParent();
                channelScroll.scrollTo(0, Math.max(0, row.getTop() - channelScroll.getHeight() / 2));
            }
        });
    }

    private void hideList() {
        if (!listOpen) return;
        listOpen = false;
        android.view.animation.TranslateAnimation out =
                new android.view.animation.TranslateAnimation(0, -panelWidthPx, 0, 0);
        out.setDuration(180);
        channelPanel.startAnimation(out);
        channelPanel.setVisibility(View.GONE);
    }

    private void playSelected(int idx) {
        hideList();
        if (idx == currentIndex) {
            // 当前台：仅撤遮罩不重启（避免无谓断流重连）
            if (errorState) replayCurrent();
            return;
        }
        playChannel(idx);
    }

    private void moveSelection(int delta) {
        int n = listSelection + delta;
        if (n < 0) n = 0;
        if (n > channels.size() - 1) n = channels.size() - 1;
        if (n == listSelection) return;
        listSelection = n;
        updateListRow(listSelection - delta < 0 ? listSelection : listSelection - delta);
        updateListRow(listSelection);
        View row = (View) rowTitles[listSelection].getParent();
        channelScroll.smoothScrollTo(0, Math.max(0, row.getTop() - channelScroll.getHeight() / 2));
    }

    private void refreshListColors() {
        for (int i = 0; i < channels.size(); i++) updateListRow(i);
    }

    // ───────────────────────── 遥控器按键 ─────────────────────────

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // 回看面板打开时：面板内导航（◀▶ 切日期 ▲▼ 选节目 OK 播放）
        if (catchupOpen) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_MENU:
                    hideCatchupPanel();
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    moveDayTab(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    moveDayTab(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    moveProgSel(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    moveProgSel(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    playSelectedProg();
                    return true;
                default:
                    return true;   // 其它键面板内一律吃掉，防误触发切台
            }
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_MENU:
                if (listOpen) hideList();
                showCatchupPanel();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (listOpen) {
                    playSelected(listSelection);
                } else if (errorState) {
                    replayCurrent();
                } else {
                    showList();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                // v2.1.140：回看 ◀▶ 进退 30s（直播是无限流，seek 无意义不处理）
                if (playingCatchupTitle != null && lastCatchupUrl != null) {
                    seekCatchup(keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -SEEK_STEP_MS : SEEK_STEP_MS);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                if (listOpen) moveSelection(-1);
                else playChannel((currentIndex - 1 + channels.size()) % channels.size());
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                if (listOpen) moveSelection(1);
                else playChannel((currentIndex + 1) % channels.size());
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (listOpen) { hideList(); return true; }
                break;
            default:
                break;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ───────────── v2.1.140 回看：节目单面板（对接说明 §4） ─────────────

    /** 构建回看面板（一次性，隐藏状态）：标题 + 日期页签 + 提示 + 节目列表 */
    private void buildCatchupPanel() {
        catchupPanel = new FrameLayout(this);
        catchupPanel.setBackgroundColor(0xB3000000);   // 半透明黑，底下视频不暂停
        catchupPanel.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(0xF0141418);
        int pad = Math.max(28, getResources().getDisplayMetrics().widthPixels * 3 / 100);
        box.setPadding(pad, pad, pad, pad);
        catchupPanel.addView(box, new FrameLayout.LayoutParams(
                getResources().getDisplayMetrics().widthPixels * 82 / 100,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        catchupTitle = new TextView(this);
        catchupTitle.setTextSize(16);
        catchupTitle.setTextColor(0xFF00E5C7);
        catchupTitle.setPadding(0, 0, 0, 12);
        box.addView(catchupTitle);

        dayTabRow = new LinearLayout(this);
        dayTabRow.setOrientation(LinearLayout.HORIZONTAL);
        dayTabs = new TextView[7];
        for (int i = 0; i < 7; i++) {
            final int tab = i;
            TextView t = new TextView(this);
            t.setTextSize(13);
            t.setSingleLine();
            t.setFocusable(false);
            t.setFocusableInTouchMode(false);
            int tp = 16;
            t.setPadding(tp, 8, tp, 8);
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (dayTabIdx != tab) { dayTabIdx = tab; rebuildCatchupAll(); }
                }
            });
            dayTabs[i] = t;
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.rightMargin = 14;
            dayTabRow.addView(t, tlp);
        }
        box.addView(dayTabRow);

        TextView hint = new TextView(this);
        hint.setTextSize(12);
        hint.setTextColor(0xFF8899AA);
        hint.setPadding(0, 12, 0, 12);
        hint.setText("◀▶ 切日期　▲▼ 选节目　OK 播放　菜单/返回 关闭");
        box.addView(hint);

        progScroll = new ScrollView(this);
        progScroll.setVerticalScrollBarEnabled(false);
        progScroll.setFocusable(false);
        progScroll.setFocusableInTouchMode(false);
        progList = new LinearLayout(this);
        progList.setOrientation(LinearLayout.VERTICAL);
        progScroll.addView(progList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int maxH = getResources().getDisplayMetrics().heightPixels * 62 / 100;
        box.addView(progScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        catchupPanel.setVisibility(View.GONE);
        catchupPanel.setFocusable(false);
        // 关键：封锁子视图焦点——ScrollView 默认可聚焦会拦截 DPAD/OK 键
        //（实证：面板打开后 OK 键根本进不了 onKeyDown，被面板内控件吃掉），
        //  封锁后全部按键直达 activity 路由；触屏点击不受影响
        catchupPanel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        root.addView(catchupPanel);
    }

    /** 打开回看面板：EPG 未就绪先拉（拉到后自动重建成真节目单） */
    private void showCatchupPanel() {
        if (listOpen) hideList();
        catchupOpen = true;
        if (dayTabs == null) return;
        catchupPanel.setVisibility(View.VISIBLE);
        catchupPanel.bringToFront();
        catchupTitle.setText("回看 · " + safeName(currentIndex)
                + (IptvEpg.ready() ? "" : "（节目单加载中…）"));
        if (!IptvEpg.ready()) {
            IptvEpg.ensureAsync(this, new Runnable() {
                @Override public void run() {
                    handler.post(new Runnable() {
                        @Override public void run() {
                            if (catchupOpen && !isFinishing()) rebuildCatchupAll();
                        }
                    });
                }
            });
        }
        rebuildCatchupAll();
    }

    private void hideCatchupPanel() {
        if (!catchupOpen) return;
        catchupOpen = false;
        if (catchupPanel != null) catchupPanel.setVisibility(View.GONE);
    }

    private void moveDayTab(int delta) {
        int n = dayTabIdx + delta;
        if (n < 0) n = 0;
        if (n > 6) n = 6;
        if (n == dayTabIdx) return;
        dayTabIdx = n;
        rebuildCatchupAll();
    }

    private void rebuildCatchupAll() {
        updateDayTabStyles();
        buildDayPrograms();
    }

    /** 日期页签文案与选中态 */
    private void updateDayTabStyles() {
        for (int i = 0; i < 7; i++) {
            String label;
            if (i == 0) label = "今天";
            else if (i == 1) label = "昨天";
            else {
                Calendar c = Calendar.getInstance();
                c.add(Calendar.DAY_OF_YEAR, -i);
                label = String.format("%02d-%02d",
                        c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
            }
            dayTabs[i].setText(label);
            if (i == dayTabIdx) {
                dayTabs[i].setBackgroundColor(0xFF00E5C7);
                dayTabs[i].setTextColor(0xFF141418);
            } else {
                dayTabs[i].setBackgroundColor(0x33FFFFFF);
                dayTabs[i].setTextColor(0xFFE8E8E8);
            }
        }
    }

    /** 当日可选回看内容：有节目单→已结束节目；无→时间轴 2 小时段（§4.5 兑底） */
    private void buildDayPrograms() {
        dayProgs.clear();
        long dayStart = startOfDayOffset(dayTabIdx);
        long dayEnd = dayStart + 86400;
        long now = System.currentTimeMillis() / 1000;
        String epgName = IptvEpg.ready() ? IptvEpg.iptvNameToEpg(safeName(currentIndex)) : null;
        if (epgName != null) {
            for (IptvEpg.Prog p : IptvEpg.programs(epgName)) {
                if (p.startSec >= dayStart && p.startSec < dayEnd && p.endSec <= now) {
                    dayProgs.add(p);
                }
            }
        } else {
            for (int h = 0; h < 24; h += 2) {
                long s = dayStart + h * 3600L;
                long e = s + 7200;
                if (s >= now) break;
                if (e > now - 60) e = now - 60;
                if (e <= s) continue;
                dayProgs.add(new IptvEpg.Prog(s, e,
                        IptvEpg.fmtHm(s) + " 起回看" + (epgName == null ? "（无节目单）" : "")));
            }
        }
        progList.removeAllViews();
        if (dayProgs.isEmpty()) {
            dayProgs.add(new IptvEpg.Prog(0, 0, "当日无节目数据"));
        }
        for (int i = 0; i < dayProgs.size(); i++) {
            final int idx = i;
            IptvEpg.Prog p = dayProgs.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(6, 10, 6, 10);
            row.setFocusable(false);
            TextView time = new TextView(this);
            time.setTextSize(15);
            time.setSingleLine();
            time.setTextColor(0xFF8899AA);
            time.setText(p.startSec > 0
                    ? IptvEpg.fmtHm(p.startSec) + "-" + IptvEpg.fmtHm(p.endSec) : "");
            row.addView(time, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView name = new TextView(this);
            name.setTextSize(15);
            name.setSingleLine();
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nlp.leftMargin = 16;
            row.addView(name, nlp);
            name.setText(p.title == null ? "" : p.title);
            name.setTextColor(0xFFE8E8E8);
            final IptvEpg.Prog prog = p;
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    progSel = idx;
                    playSelectedProg();
                }
            });
            progList.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        progSel = dayProgs.size() - 1;
        updateProgRowStyles();
        progScroll.post(new Runnable() {
            @Override public void run() {
                View row = progList.getChildAt(Math.max(0, progSel - 3));
                if (row != null) progScroll.scrollTo(0, Math.max(0, row.getTop()));
            }
        });
    }

    private void moveProgSel(int delta) {
        int n = progSel + delta;
        if (n < 0) n = 0;
        if (n > dayProgs.size() - 1) n = dayProgs.size() - 1;
        if (n == progSel) return;
        progSel = n;
        updateProgRowStyles();
        View row = progList.getChildAt(progSel);
        if (row != null) {
            progScroll.smoothScrollTo(0, Math.max(0,
                    row.getTop() - progScroll.getHeight() / 2 + row.getHeight() / 2));
        }
    }

    private void updateProgRowStyles() {
        for (int i = 0; i < progList.getChildCount() && i < dayProgs.size(); i++) {
            LinearLayout row = (LinearLayout) progList.getChildAt(i);
            TextView time = (TextView) row.getChildAt(0);
            TextView name = (TextView) row.getChildAt(1);
            boolean sel = (i == progSel);
            boolean playable = dayProgs.get(i).startSec > 0;
            int color = sel ? 0xFF00E5C7 : (playable ? 0xFFE8E8E8 : 0xFF8899AA);
            time.setTextColor(sel ? 0xFF00E5C7 : 0xFF8899AA);
            name.setTextColor(color);
            name.setText((sel && playable ? "▶ " : "")
                    + (dayProgs.get(i).title == null ? "" : dayProgs.get(i).title));
        }
    }

    /** OK：播放选中节目（TVOD playseek，对接说明 §2.2） */
    private void playSelectedProg() {
        if (progSel < 0 || progSel >= dayProgs.size()) return;
        IptvEpg.Prog p = dayProgs.get(progSel);
        if (p.startSec <= 0) return;   // 占位行（当日无节目）
        String url = IptvEpg.catchupUrl(channels.get(currentIndex).url, p.startSec, p.endSec);
        if (url == null) {
            setMaskStage("该源不支持回看");
            return;
        }
        hideCatchupPanel();
        playCatchupUrl(currentIndex, p.title, url, p.startSec, p.endSec);
    }

    /** 回看起播：同直播链路（EXO 优先/降级/看门狗），仅换 URL 与状态文案 */
    private void playCatchupUrl(int chanIdx, String title, String url, long startSec, long endSec) {
        if (chanIdx < 0 || chanIdx >= channels.size()) return;
        currentIndex = chanIdx;
        listSelection = chanIdx;
        refreshListColors();
        errorState = false;
        playingCatchupTitle = title;
        lastCatchupUrl = url;
        catchupStartSec = startSec;
        catchupEndSec = endSec;
        showMask(String.format("%02d", chanIdx + 1), "回看 · " + title);
        statusInfo.setText("回看 ▶ " + title);
        android.util.Log.d(TAG, "IPTV 回看: " + title + " " + url);
        try {
            mVideoView.release();
            applyEngine(chanIdx);
            HashMap<String, String> header = new HashMap<>();
            header.put("User-Agent", "Lavf/59.27.100");
            mVideoView.setUrl(url, header);
            mVideoView.start();
            setMaskStage("回看起播中…");
            armEngineWatchdog();
        } catch (Throwable t) {
            setMaskStage("播放器异常: " + t.getMessage());
            errorState = true;
        }
    }

    /** 回看 ◀▶ 进退：边界钳制 + 节目内时间 OSD（2.5s 后还原） */
    private void seekCatchup(long deltaMs) {
        try {
            long durMs = (catchupEndSec - catchupStartSec) * 1000L;
            if (durMs <= 0) return;
            long cur = mVideoView.getCurrentPosition();
            long target = Math.max(0, Math.min(durMs - 1000, cur + deltaMs));
            mVideoView.seekTo(target);
            long atSec = catchupStartSec + target / 1000;
            statusInfo.setText("回看 · " + playingCatchupTitle + "　"
                    + IptvEpg.fmtHm(atSec) + " / " + IptvEpg.fmtHm(catchupEndSec));
            android.util.Log.d(TAG, "回看进退: " + (deltaMs / 1000) + "s → " + IptvEpg.fmtHm(atSec));
            if (seekOsdReset != null) handler.removeCallbacks(seekOsdReset);
            seekOsdReset = new Runnable() {
                @Override public void run() {
                    if (isFinishing() || playingCatchupTitle == null) return;
                    statusInfo.setText("▶ 回看 · " + playingCatchupTitle);
                }
            };
            handler.postDelayed(seekOsdReset, 2500);
        } catch (Throwable t) {
            android.util.Log.d(TAG, "回看进退失败: " + t);
        }
    }

    /** 某天 00:00 的 epoch 秒（0=今天，1=昨天，…） */
    private long startOfDayOffset(int dayBefore) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_YEAR, -dayBefore);
        return c.getTimeInMillis() / 1000;
    }
}
