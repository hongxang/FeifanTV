package com.github.tvbox.osc.ui.activity;

import android.annotation.SuppressLint;
import android.app.Activity;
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

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.api.YspApi;
import com.github.tvbox.osc.api.YspLiveHelper;
import com.github.tvbox.osc.bean.LiveChannelGroup;
import com.github.tvbox.osc.bean.LiveChannelItem;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.util.live.TxtSubscribe;

import android.net.Uri;
import android.util.Base64;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import xyz.doikki.videoplayer.player.VideoView;

/**
 * ═══════════════════════════════════════════════════════════════════
 * 非凡TV·央视频原生直播（v2.1.43，电视可用）
 * ═══════════════════════════════════════════════════════════════════
 * 背景：此前全屏直播走 WebView 嵌网页（YangshipinLiveActivity），聚玩盒子
 * （Android 8 老内核）上视频渲染/EME 全垮（真机诊断视频仅 762x10），手机新内核
 * 正常——网页路线在老电视天花板低，老洪结论“浏览器版本低，没办法解决”。
 *
 * 本页方案（YspLiveHelper 骨架接线成页）：
 *   隐藏 1x1 WebView 加载央视频页面 → 页面 JS 自己完成防盗链签名（WASM cKey，
 *   纯 Java 无法复刻）→ 拦截 m3u8 直链 → MyVideoView 原生播放器播（内核无关）。
 * 用户全程看不到网页；电视上电影/影视（原生播放器）实测正常 = 本路线可行性已验证。
 *
 * 操作：遥控器 ▲▼切台、OK 弹列表、返回退出；触屏轻点弹列表、点行切台。
 * 遮罩：换台黑底大字频道号，真起播才撤（240ms 最短）；失败显示原因+OK 重试；
 * 播放中断流/token 过期自动重连（连错 3 次转手动重试，防死循环）。
 * ═══════════════════════════════════════════════════════════════════
 */
public class YspLiveActivity extends Activity {

    private static final String TAG = "YspLive";
    private static final long MASK_MIN_MS = 240;

    // ─── UI ───
    private FrameLayout root;
    private MyVideoView mVideoView;
    private TextView statusInfo;          // 左下状态提示
    private FrameLayout mMask;            // 换台遮罩
    private TextView mMaskNum, mMaskName, mMaskStatus;
    private LinearLayout channelPanel;   // 左滑频道面板
    private ScrollView channelScroll;
    private LinearLayout channelList;
    private TextView[] rowTitles;        // 频道行

    // ─── 状态 ───
    private final Handler handler = new Handler(Looper.getMainLooper());
    private List<YspApi.Channel> channels;
    private int currentIndex = 0;         // 当前播放台
    private int listSelection = 0;        // 列表选中台
    private boolean listOpen = false;
    private boolean maskShown = false;    // 遮罩在屏（取流/起播中）
    private boolean errorState = false;   // 取流失败态（OK 重试）
    private long maskShownAt = 0;
    private int errorRetryCount = 0;      // 连续播放错误次数（自动重连上限）
    private int panelWidthPx;
    private YspLiveHelper mHelper;
    private int mStamp = 0;               // 快速连切守卫
    // v2.1.139（A2·48台原生面板）：直播源原生取流模式
    private boolean mNativeMode = false;
    private final com.github.tvbox.osc.bean.LivePlayerManager livePlayerManager =
            new com.github.tvbox.osc.bean.LivePlayerManager();

    private final Runnable hideMaskRunnable = new Runnable() {
        @Override public void run() { hideMaskNow(); }
    };

    // ───────────────────────── 生命周期 ─────────────────────────

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 全屏 + 常亮（同 YangshipinLiveActivity 已验证配方）
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        channels = YspApi.getChannels();
        if (channels == null || channels.isEmpty()) channels = new java.util.ArrayList<>();
        // 内置兜底强制保证非空
        if (channels.isEmpty()) {
            for (YspApi.Channel c : YspApi.BUILTIN_CHANNELS) channels.add(c);
        }
        buildUI();

        // 初始台：Intent pid 优先，否则上次观看，再兜底 CCTV-1
        String pid = getIntent().getStringExtra("pid");
        if (pid == null || pid.length() == 0) pid = YspApi.getLastPid();
        int start = 0;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).pid.equals(pid)) { start = i; break; }
        }
        currentIndex = start;
        listSelection = start;
        // v2.1.139（A2·48台原生面板）：native_source=1 时不建隐藏 WebView，
        // 改按台名从直播源（Guovin 等已加载分组）匹配取流，原生播放器直出；
        // 网页抓流老路线保留（mHelper），B 方案（原生 cKey）成熟后回接这里。
        mNativeMode = "1".equals(getIntent().getStringExtra("native_source"));
        if (mNativeMode) {
            // v2.1.139 修复：先 init（读 Hawk 默认引擎填充 defaultPlayerConfig），否则
            // getLiveChannelPlayer→PlayerHelper.updateCfg 打 "No value for pl" 且引擎
            // 选择失效；配置未就绪时抛错被吞，回落 VideoView 默认引擎
            try { livePlayerManager.init(mVideoView); } catch (Throwable ignored) { }
            // 原生模式：开关页直接起播初始台（switchChannel 对 idx==currentIndex 有
            // 防重入早退，冷启动拿它起不了播——这里手动走一遍切台流程再取流）
            currentIndex = start;
            listSelection = start;
            refreshListColors();
            showMask(String.format("%02d", start + 1), safeName(start));
            statusInfo.setText("切台 → " + safeName(start));
            requestNativeCurrent();
        } else {
            mHelper = new YspLiveHelper(this, root);
            switchChannel(start);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        try {
            if (channels != null && !channels.isEmpty() && currentIndex >= 0
                    && currentIndex < channels.size()) {
                YspApi.saveLastPid(channels.get(currentIndex).pid);
            }
        } catch (Throwable ignored) {}
        if (mHelper != null) { mHelper.destroy(); mHelper = null; }
        if (mVideoView != null) {
            try { mVideoView.release(); } catch (Throwable ignored) {}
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
                if (playState == VideoView.STATE_PLAYING) {
                    errorRetryCount = 0;
                    tryHideMask();
                    statusInfo.setText("▶ " + safeName(currentIndex));
                } else if (playState == VideoView.STATE_ERROR) {
                    // 直播 token 过期/网络抖动断流：自动重连（上限 3 次，防死循环）
                    if (errorRetryCount < 3) {
                        errorRetryCount++;
                        setMaskStage("播放中断，自动重连（" + errorRetryCount + "/3）…");
                        statusInfo.setText("播放中断，重连中…");
                        handler.postDelayed(new Runnable() {
                            @Override public void run() {
                                if (!isFinishing()) requestCurrent();
                            }
                        }, 2000);
                    } else {
                        setMaskStage("播放连续失败，按【OK】重试");
                        statusInfo.setText("播放失败");
                    }
                } else if (playState == VideoView.STATE_PREPARING
                        || playState == VideoView.STATE_BUFFERING) {
                    if (maskShown) setMaskStage("起播中…");
                }
            }
        });
        // v2.1.40 同款触屏：轻点画面弹/收频道列表（无遥控器设备入口）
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

        // 换台遮罩：黑底 + 大字频道号 + 频道名 + 状态行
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

    /** 频道侧栏：48+ 台（YspApi 全量 73 台，自动更新+内置兜底） */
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
        title.setText("央视频 · 电视直播");
        channelPanel.addView(title);

        TextView hint = new TextView(this);
        hint.setTextSize(12);
        hint.setTextColor(0xFF8899AA);
        hint.setPadding(28, 0, 20, 14);
        hint.setText("▲▼ 选择　OK 播放　返回 关闭");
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
            // 触屏点行即切台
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

    // ───────────────────────── 切台与取流 ─────────────────────────

    private String safeName(int idx) {
        try { return channels.get(idx).name; } catch (Throwable t) { return ""; }
    }

    private void switchChannel(int idx) {
        if (idx < 0 || idx >= channels.size()) return;
        if (idx == currentIndex && !maskShown && !errorState) return;
        currentIndex = idx;
        listSelection = idx;
        errorState = false;
        errorRetryCount = 0;
        refreshListColors();
        showMask(String.format("%02d", idx + 1), safeName(idx));
        statusInfo.setText("切台 → " + safeName(idx));
        requestCurrent();
    }

    /** 重新取当前台（自动重连也走这里，不重置遮罩状态） */
    private void requestCurrent() {
        if (mNativeMode) { requestNativeCurrent(); return; }
        if (mHelper == null || mHelper.isReady() == false) {
            setMaskStage("取流组件未就绪，按【OK】重试");
            errorState = true;
            return;
        }
        final int stamp = ++mStamp;
        final String pid = channels.get(currentIndex).pid;
        setMaskStage("取流中…");
        mHelper.requestLive(pid, new YspLiveHelper.LiveUrlCallback() {
            @Override public void onUrlReady(String m3u8Url, String channelName,
                                             java.util.Map<String, String> headers) {
                if (stamp != mStamp || isFinishing() || isDestroyed()) return;
                try {
                    mVideoView.release();
                    mVideoView.setUrl(m3u8Url, headers);
                    mVideoView.start();
                    setMaskStage("起播中…");
                } catch (Throwable t) {
                    setMaskStage("播放器异常: " + t.getMessage());
                    errorState = true;
                }
            }

            @Override public void onError(String message) {
                if (stamp != mStamp || isFinishing() || isDestroyed()) return;
                setMaskStage("取流失败: " + message + "\n按【OK】重试");
                statusInfo.setText("取流失败");
                errorState = true;
            }
        });
    }

    // ═══════════ v2.1.139：A2 原生直播源匹配取流（48台面板专用） ═══════════

    /** 原生模式取流入口：直播组为本地代理占位时先两段式加载（HomeActivity 同款），再匹配起播 */
    private void requestNativeCurrent() {
        final String name = safeName(currentIndex);
        final int stamp = ++mStamp;
        setMaskStage("匹配直播源…");
        java.util.List<LiveChannelGroup> gl;
        try { gl = ApiConfig.get().getChannelGroupList(); } catch (Throwable t) { gl = null; }
        if (gl != null && gl.size() == 1 && gl.get(0).getGroupName() != null
                && gl.get(0).getGroupName().startsWith("http://127.0.0.1")) {
            // 两段式：组名是本地代理占位 URL → 先拉直播源解析成真实组
            setMaskStage("正在加载直播频道…");
            loadNativeProxyLives(gl.get(0).getGroupName(), name, stamp);
            return;
        }
        playNativeResolved(name, stamp);
    }

    /** 两段式第二段：拉直播源 → TxtSubscribe 解析 → loadLives（与首页/电视直播同机制） */
    private void loadNativeProxyLives(String url, final String name, final int stamp) {
        try {
            Uri parsedUrl = Uri.parse(url);
            url = new String(Base64.decode(parsedUrl.getQueryParameter("ext"),
                    Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
            if (url.isEmpty()) { nativeResolveFail(name, "直播源地址为空", stamp); return; }
        } catch (Throwable t) { nativeResolveFail(name, "直播源地址无效", stamp); return; }
        android.util.Log.d(TAG, "原生两段式拉源: " + url);
        OkGo.<String>get(url).execute(new AbsCallback<String>() {
            @Override
            public String convertResponse(okhttp3.Response response) throws Throwable {
                return response.body().string();
            }

            @Override
            public void onSuccess(Response<String> response) {
                final String body = response.body();
                new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            LinkedHashMap<String, LinkedHashMap<String, ArrayList<String>>> map =
                                    new LinkedHashMap<>();
                            TxtSubscribe.parse(map, body);
                            ApiConfig.get().loadLives(TxtSubscribe.live2JsonArray(map));
                            android.util.Log.d(TAG, "原生两段式: 分组=" + map.size());
                            handler.post(new Runnable() {
                                @Override public void run() {
                                    if (stamp != mStamp || isFinishing() || isDestroyed()) return;
                                    playNativeResolved(name, stamp);
                                }
                            });
                        } catch (final Throwable t) {
                            handler.post(new Runnable() {
                                @Override public void run() {
                                    if (stamp != mStamp || isFinishing() || isDestroyed()) return;
                                    nativeResolveFail(name, "直播频道解析失败", stamp);
                                }
                            });
                        }
                    }
                }).start();
            }

            @Override
            public void onError(Response<String> response) {
                super.onError(response);
                if (stamp != mStamp || isFinishing() || isDestroyed()) return;
                nativeResolveFail(name, "直播源拉取失败（检查网络或到电视直播换源）", stamp);
            }
        });
    }

    /** 匹配 → 引擎选择（防御）→ setUrl 起播 */
    private void playNativeResolved(String name, int stamp) {
        if (stamp != mStamp || isFinishing() || isDestroyed()) return;
        LiveChannelItem hit = resolveLiveChannel(name);
        if (hit == null) {
            android.util.Log.d(TAG, "原生取流: 「" + name + "」无匹配频道");
            nativeResolveFail(name, "「" + name + "」未在直播源中找到", stamp);
            return;
        }
        android.util.Log.d(TAG, "原生取流: " + name + " -> [" + hit.getChannelName()
                + "] " + (hit.getUrl() == null ? "" : hit.getUrl()));
        try {
            mVideoView.release();
            // 按频道名套播放器配置（同「电视直播」页）；全新安装配置未就绪时
            // 跳过（MyVideoView 自带默认引擎），防 LivePlayActivity:1935 同类 NPE
            try {
                if (ApiConfig.get().getIjkCodes() != null && !ApiConfig.get().getIjkCodes().isEmpty()) {
                    livePlayerManager.getLiveChannelPlayer(mVideoView, hit.getChannelName());
                }
            } catch (Throwable ignored) {}
            mVideoView.setUrl(hit.getUrl(), buildLiveHeaders(hit.getUrl()));
            mVideoView.start();
            setMaskStage("起播中…");
        } catch (Throwable t) {
            setMaskStage("播放器异常: " + t.getMessage());
            errorState = true;
        }
    }

    private void nativeResolveFail(String name, String msg, int stamp) {
        if (stamp != mStamp || isFinishing() || isDestroyed()) return;
        setMaskStage(msg + "\n按【OK】重试");
        statusInfo.setText("取流失败");
        errorState = true;
    }

    /** 从当前直播源全部分组里按台名匹配频道；找不到返回 null */
    private com.github.tvbox.osc.bean.LiveChannelItem resolveLiveChannel(String yspName) {
        try {
            java.util.List<com.github.tvbox.osc.bean.LiveChannelGroup> groups =
                    com.github.tvbox.osc.api.ApiConfig.get().getChannelGroupList();
            if (groups == null) return null;
            com.github.tvbox.osc.bean.LiveChannelItem best = null;
            int bestScore = -1;
            for (com.github.tvbox.osc.bean.LiveChannelGroup g : groups) {
                java.util.ArrayList<com.github.tvbox.osc.bean.LiveChannelItem> items = g.getLiveChannels();
                if (items == null) continue;
                for (com.github.tvbox.osc.bean.LiveChannelItem it : items) {
                    String cn = it.getChannelName();
                    if (cn == null || cn.isEmpty()) continue;
                    int s = matchScore(yspName, cn);
                    if (s > bestScore) { bestScore = s; best = it; }
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 台名归一：小写去空格/连字符（全半角） */
    private static String norm(String s) {
        if (s == null) return "";
        return s.toLowerCase().replace(" ", "").replace("　", "")
                .replace("-", "").replace("－", "").replace("_", "");
    }

    /** "CCTV-1 综合"→"cctv1"；"CCTV-5+ 体育"→"cctv5p"；非央视台返回 null */
    private static String cctvKey(String name) {
        String n = norm(name);
        if (!n.startsWith("cctv") || n.length() <= 4) return null;
        String rest = n.substring(4);
        StringBuilder digits = new StringBuilder();
        int i = 0;
        while (i < rest.length() && Character.isDigit(rest.charAt(i))) {
            digits.append(rest.charAt(i)); i++;
        }
        if (digits.length() == 0) return null;
        boolean plus = i < rest.length()
                && (rest.charAt(i) == '+' || rest.charAt(i) == '＋' || rest.charAt(i) == '加');
        return "cctv" + digits + (plus ? "p" : "");
    }

    /** 台名匹配打分：-1 不匹配；分越高越优（同号取名字最短的裸频道） */
    private static int matchScore(String yspName, String cand) {
        String q = norm(yspName);
        String c = norm(cand);
        if (q.isEmpty() || c.isEmpty()) return -1;
        String qk = cctvKey(q);
        if (qk != null) {
            String ck = cctvKey(c);
            if (ck != null && ck.equals(qk)) return 100 - Math.min(50, cand.length());
            return -1;
        }
        // 卫视等普通台：全等 > 包含（如「上海东方卫视」含「东方卫视」）
        if (c.equals(q)) return 100;
        if (c.contains(q)) return 50 - Math.min(30, cand.length());
        return -1;
    }

    /** 同 LivePlayActivity.setPlayHeaders：直播源 header 规则匹配；无命中兑底 UA=Lavf */
    private java.util.HashMap<String, String> buildLiveHeaders(String url) {
        java.util.HashMap<String, String> header = new java.util.HashMap<>();
        boolean matchTo = false;
        try {
            com.google.gson.JsonArray livePlayHeaders =
                    com.github.tvbox.osc.api.ApiConfig.get().getLivePlayHeaders();
            if (livePlayHeaders != null) {
                org.json.JSONArray arr = new org.json.JSONArray(livePlayHeaders.toString());
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject obj = arr.getJSONObject(i);
                    org.json.JSONArray flags = obj.getJSONArray("flag");
                    org.json.JSONObject data = obj.getJSONObject("header");
                    for (int j = 0; j < flags.length(); j++) {
                        if (url.contains(flags.getString(j))) { matchTo = true; break; }
                    }
                    if (matchTo) {
                        java.util.Iterator<String> keys = data.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            header.put(k, data.getString(k));
                        }
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            matchTo = false;
        }
        if (!matchTo) header.put("User-Agent", "Lavf/59.27.100");
        return header;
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

    private void hideMaskNow() {
        if (mMask != null) mMask.setVisibility(View.GONE);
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
        switchChannel(idx);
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
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (listOpen) {
                    playSelected(listSelection);
                } else if (errorState) {
                    errorState = false;
                    errorRetryCount = 0;
                    showMask(String.format("%02d", currentIndex + 1), safeName(currentIndex));
                    requestCurrent();
                } else {
                    showList();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                if (listOpen) moveSelection(-1);
                else switchChannel((currentIndex - 1 + channels.size()) % channels.size());
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                if (listOpen) moveSelection(1);
                else switchChannel((currentIndex + 1) % channels.size());
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (listOpen) { hideList(); return true; }
                break;
            default:
                break;
        }
        return super.onKeyDown(keyCode, event);
    }
}
