package com.github.tvbox.osc.ui.activity;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.TranslateAnimation;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.ValueCallback;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * ═══════════════════════════════════════════════════════════════════════════
 * 央视频宫格模块 · 电视直播（独立完整套壳版）
 * ═══════════════════════════════════════════════════════════════════════════
 * 参考《给AI一个网址，电视直播App就做好了》（机汽说）方案，功能逐条对齐：
 *
 *  ① 全屏系统 WebView 加载 https://www.yangshipin.cn/tv/home，无任何浏览器控件
 *     → requestFullscreen() + buildUI()
 *  ② UA 伪装成电脑浏览器（防"下载App"弹窗），但 Chrome 版本号读设备真实内核
 *     → buildDesktopUa()（WebSettings.getDefaultUserAgent 解析真实 Chrome 版本，不写死）
 *  ③ 注入脚本只留播放画面：播放器几何法钉全屏、清登录弹窗/下载横幅/节目单浮层、
 *     不写死 class 名、每 1.2s 自纠、中和祖先 transform/filter/contain
 *     → injectControlScript() 的 pin()/cleanOverlays()/neutralize()
 *  ④ 频道表 48 台：CCTV-1~17 + 31 个省级卫视（pid 与主程序 YspApi.BUILTIN_CHANNELS 同源实抓）
 *     → CHANNELS
 *  ⑤ 遥控器：OK 键从左侧滑出频道列表（选中行高亮），▲▼ 列表关闭时直接换台
 *     → onKeyDown() / buildChannelPanel() / showList() / hideList()
 *  ⑥ 频道列表显示"正在播"：从页面 DOM 多策略抓取（video title → meta og:title →
 *     document.title → "正在播"字样，全部按语义/几何判断，不写死类名）
 *     → JS grabNowPlaying() → Android.onNowPlaying()
 *     注：全 48 台 EPG 需央视频节目单 XHR 接口（本文件不编造接口，当前台为真实
 *     抓取，其余台显示"—"，接口抓包确认后在 updateListRow() 处接入即可）
 *  ⑦ 换台不整页刷新：SPA 路由先跳走、380ms 后带新 pid 跳回，播放器重新挂载换流，
 *     换台期间暂停样式改动（防与重排打架），心跳 1.2s → 0.26s 提速等画面
 *     → JS switchTo()/beat()/resumeStyles() + switchChannel()
 *  ⑧ 换台黑遮罩：中间蓝色频道号+下方频道名，最短 240ms 防一闪而过，最长 14s，
 *     撤罩挂 video 的 playing 事件+0.26s 轮询双保险，画面真出来那一刻才撤
 *     → showMask()/onPlaying()（MASK_MIN_MS / MASK_MAX_MS）
 *  ⑨ 20 秒没出画面自动切央视网 tv.cctv.com 备用源（CCTV 台映射 tv.cctv.com/live/）
 *     → scheduleWatchdogs() / switchToFallback()
 *  ⑩ 启动检查系统网页内核版本，低于 Chrome 60 直接提示（不进黑屏发呆）
 *     → checkKernelVersion()（OK 可强制继续，返回退出）
 *
 * 集成方式见同目录《03-宫格集成指南.md》：Java 文件放入工程 + Manifest 注册一行 +
 * HomeActivity 宫格"央视频"按钮 Intent 换成本类。本文件零依赖（不引用工程任何类），
 * 单文件自包含，minSdk 21 可用，Java 8 语法（匿名类，无 lambda）。
 *
 * ═══════════════════════════════════════════════════════════════
 * 闪退修复版（v2.1.23 交付，对照真机"点宫格央视频闪退"）：
 *  1. 删 requestWindowFeature(FEATURE_NO_TITLE)：应用主题 AppTheme.NoActionBar 是
 *     透明窗口背景（styles.xml:19 windowBackground=transparent），代码去标题与其组合
 *     在部分 ROM 脆弱；改主题化方案（Manifest 加 Theme.Black.NoTitleBar，主程序
 *     YspBareTest 同款先例）
 *  2. 删 setLayerType(LAYER_TYPE_HARDWARE)：低端 4K 盒子 GPU 内存耗尽 → Chromium
 *     native crash → 整 App 闪退；首页 v2.1.20 不设此项可正常播放（实证）
 *  3. 删 onPermissionRequest grant：老内核 EME 实现烂，grant 受保护媒体 ID 是已知
 *     崩溃源；首页不干预权限也能播（实证），改为与首页一致的不干预
 *  4. onDestroy 增 removeJavascriptInterface：防 JS 线程回调已销毁的 Handler
 * （注：Android 8.0+ 渲染进程崩溃由系统多进程架构隔离不会杀宿主，8.0 以下无
 *   API 可拦，防护核心即上述消除崩溃触发源；SDK stub 不提供 onRenderProcessGone）
 * ═══════════════════════════════════════════════════════════════
 */
public class YangshipinLiveActivity extends Activity {

    private static final String TAG = "YspLive";

    // ───────────────────────── 页面地址 ─────────────────────────
    private static final String TV_HOME = "https://www.yangshipin.cn/tv/home";
    private static final String CCTV_LIVE_BASE = "https://tv.cctv.com/live/";

    // ───────────────────────── 时序参数（文章实测值） ─────────────────────────
    private static final long MASK_MIN_MS   = 240;    // 遮罩最短显示，防一闪而过
    private static final long MASK_MAX_MS   = 14000;  // 遮罩最长，超过说明真出问题了
    private static final long FALLBACK_MS   = 20000;  // 20秒没画面切央视网备用源
    private static final long FIRST_PLAY_MS = 22000;  // 首次加载兜底（页面冷启动更慢，留余量）

    // ───────────────────────── 颜色 ─────────────────────────
    private static final int COL_MASK_NUM  = 0xFF00A8FF;  // 遮罩频道号·蓝
    private static final int COL_SELECTED  = 0xFF00A8FF;  // 列表选中行·蓝
    private static final int COL_NORMAL    = 0xFFE8E8E8;  // 列表未选中
    private static final int COL_SUB       = 0xFF8899AA;  // 正在播小字·灰
    private static final int COL_PANEL_BG  = 0xCC000000;  // 侧栏半透明黑

    // ───────────────────────── 频道表：48 台（与 YspApi.BUILTIN_CHANNELS 同源） ─────────────────────────
    // { 序号(1起), pid, 名称 }；央视频 TV 页用 ?pid=xxx 区分频道
    private static final String[][] CHANNELS = {
            {"1",  "600001859", "CCTV-1 综合"},
            {"2",  "600001800", "CCTV-2 财经"},
            {"3",  "600001801", "CCTV-3 综艺"},
            {"4",  "600001814", "CCTV-4 中文国际"},
            {"5",  "600001818", "CCTV-5 体育"},
            {"6",  "600108442", "CCTV-6 电影"},
            {"7",  "600004092", "CCTV-7 国防军事"},
            {"8",  "600001803", "CCTV-8 电视剧"},
            {"9",  "600004078", "CCTV-9 纪录"},
            {"10", "600001805", "CCTV-10 科教"},
            {"11", "600001806", "CCTV-11 戏曲"},
            {"12", "600001807", "CCTV-12 社会与法"},
            {"13", "600001811", "CCTV-13 新闻"},
            {"14", "600001809", "CCTV-14 少儿"},
            {"15", "600001815", "CCTV-15 音乐"},
            {"16", "600098637", "CCTV-16 奥林匹克"},
            {"17", "600001810", "CCTV-17 农业农村"},
            {"18", "600002475", "湖南卫视"},
            {"19", "600002520", "浙江卫视"},
            {"20", "600002483", "东方卫视"},
            {"21", "600002309", "北京卫视"},
            {"22", "600002521", "江苏卫视"},
            {"23", "600002485", "广东卫视"},
            {"24", "600002481", "深圳卫视"},
            {"25", "600002516", "四川卫视"},
            {"26", "600002525", "河南卫视"},
            {"27", "600002508", "湖北卫视"},
            {"28", "600002513", "山东卫视"},
            {"29", "600002532", "安徽卫视"},
            {"30", "600002493", "河北卫视"},
            {"31", "600152137", "天津卫视"},
            {"32", "600002505", "辽宁卫视"},
            {"33", "600002498", "黑龙江卫视"},
            {"34", "600190405", "吉林卫视"},
            {"35", "600002531", "重庆卫视"},
            {"36", "600002490", "贵州卫视"},
            {"37", "600002503", "江西卫视"},
            {"38", "600002509", "广西卫视"},
            {"39", "600002506", "海南卫视"},
            {"40", "600190402", "云南卫视"},
            {"41", "600190407", "山西卫视"},
            {"42", "600190400", "陕西卫视"},
            {"43", "600190408", "甘肃卫视"},
            {"44", "600190406", "青海卫视"},
            {"45", "600190737", "宁夏卫视"},
            {"46", "600190401", "内蒙古卫视"},
            {"47", "600190403", "西藏卫视"},
            {"48", "600152138", "新疆卫视"},
    };

    // ───────────────────────── 视图 ─────────────────────────
    private WebView webView;
    private FrameLayout root;
    private LinearLayout channelPanel;      // 左侧滑频道列表
    private ScrollView channelScroll;
    private LinearLayout channelList;        // 48 行容器
    private TextView[] rowTitles;            // 每行第一行（序号+频道名）
    private TextView[] rowSubs;              // 每行第二行（正在播）
    private FrameLayout maskOverlay;         // 换台黑遮罩
    private TextView maskNum, maskName;
    private TextView maskStatus;             // v2.1.28：遮罩阶段状态小字（诊断到哪一步卡住）
    private TextView statusInfo;             // 左下角状态提示
    private LinearLayout kernelWarn;         // 内核过低警告页（预留）

    // ───────────────────────── 运行状态 ─────────────────────────
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int currentIndex = 0;             // 当前播放台
    private int listSelection = 0;            // 列表选中台
    private boolean listOpen = false;
    private boolean videoPlaying = false;    // 本轮切台后画面是否已出
    private boolean usingFallback = false;   // 是否在央视网备用源上
    private boolean loadFailed = false;      // 央视网备用源也失败（错误态）
    private boolean kernelWarnActive = false; // 低内核警告页正在显示
    private long maskShownAt = 0;
    private String[] nowPlaying = new String[CHANNELS.length];
    private int panelWidthPx;

    private final Runnable maskMaxRunnable = new Runnable() {   // 14s：撤罩转"加载缓慢"提示
        @Override public void run() {
            hideMaskNow();
            log("加载缓慢，仍未出画面（将尝试备用源）…");
            setMaskStage("加载缓慢，将尝试备用源…");
        }
    };
    private final Runnable fallbackRunnable = new Runnable() {  // 20s：切央视网备用源
        @Override public void run() { switchToFallback(); }
    };
    private final Runnable errRunnable = new Runnable() {      // 备用源也 20s 不出：错误态
        @Override public void run() {
            videoPlaying = false;
            loadFailed = true;
            showMask("×", CHANNELS[currentIndex][2] + "\n加载失败，按【OK】重试");
            log("备用源也未出画面，请检查网络");
        }
    };
    private final Runnable hideMaskRunnable = new Runnable() { // 撤罩（补齐 240ms 最短显示）
        @Override public void run() { hideMaskNow(); }
    };

    // ───────── v2.1.27：Java 独立探测 + SPA 双保险（老内核 bridge/popstate 不可靠）─────────
    /** 查最大面积 video 播放状态（v2.1.42 正式版，五段 state|jsN|vWxH|pN|src）*/
    private static final String JS_VIDEO_STATE =
            "(function(){try{var on=window.__yspLive?1:0;"
            + "var vs=document.querySelectorAll('video');"
            + "var n=vs.length;if(!n)return '0:页面无视频元素|js'+on+'|v0x0|p0|none';"
            + "var b=null,a=0;for(var i=0;i<vs.length;i++){var r=vs[i].getBoundingClientRect();"
            + "var ar=r.width*r.height;if(ar>a){a=ar;b=vs[i];}}"
            + "if(!b)return '0:页面无视频元素|js'+on+'|v0x0|p0|none';"
            + "var src=b.currentSrc||b.src||'';"
            + "var ok=!b.paused&&!b.ended&&b.readyState>=3&&b.currentTime>0;"
            + "var gr=b.getBoundingClientRect();"
            + "var wh='v'+Math.round(gr.width)+'x'+Math.round(gr.height);"
            + "return (ok?'1':('0:视频'+n+'个 '+(b.paused?'暂停':'缓冲')+' rs='+b.readyState))"
            + "+'|js'+on+'|'+wh+'|p'+(b.__yspPinned?1:0)+'|'+src;"
            + "}catch(e){return '0:'+e.message+'|js0|v0x0|p0|none';}})()";
    /** 查最大面积 video 的流地址（切台前后对比，判断 SPA 是否真换流） */
    private static final String JS_VIDEO_SRC =
            "(function(){try{var vs=document.querySelectorAll('video');"
            + "var b=null,a=0;for(var i=0;i<vs.length;i++){var r=vs[i].getBoundingClientRect();"
            + "var ar=r.width*r.height;if(ar>a){a=ar;b=vs[i];}}"
            + "return b?(b.currentSrc||b.src||''):'none';"
            + "}catch(e){return 'none';}})()";

    /** v2.1.41：切台前流地址（撤罩 src 确认）——null=非切台（首载/备用源，播了即撤）；
     *  ""空串=切台中 src 未抓回，一律不撤；非空=已抓回，需起播+已钉+src 变化三确认才撤 */
    private String preSwitchSrc = null;
    private int preSwitchSrcStamp = 0;   // 快速连切守卫：旧抓 src 回调对不上 stamp 自行作废

    /** Java 侧播放探测：遮罩期间每 700ms 查一次，真在播（起播+已钉+流已换三确认）
     *  才撤罩（bridge 失效保底；探测详情进日志） */
    private final Runnable probeRunnable = new Runnable() {
        @Override public void run() {
            if (webView == null) return;
            final boolean masked = !videoPlaying;   // 遮罩期=画面未确认
            try {
                webView.evaluateJavascript(JS_VIDEO_STATE, new ValueCallback<String>() {
                    @Override public void onReceiveValue(String value) {
                        if (value == null || value.length() < 2 || "null".equals(value)) return;
                        String v = value;
                        if (v.endsWith("\"")) v = v.substring(0, v.length() - 1);
                        if (v.startsWith("\"")) v = v.substring(1);
                        // 格式（v2.1.41 五段）：state | jsN | vWxH | pN | src
                        String state = v;
                        String js = "js?";
                        String wh = "v?x?";
                        String pn = "p?";
                        String src = "";
                        int p1 = v.indexOf('|');
                        if (p1 > 0) {
                            state = v.substring(0, p1);
                            int p2 = v.indexOf('|', p1 + 1);
                            if (p2 > p1) {
                                js = v.substring(p1 + 1, p2);
                                int p3 = v.indexOf('|', p2 + 1);
                                if (p3 > p2) {
                                    wh = v.substring(p2 + 1, p3);
                                    int p4 = v.indexOf('|', p3 + 1);
                                    if (p4 > p3) {
                                        pn = v.substring(p3 + 1, p4);
                                        src = v.substring(p4 + 1);
                                    } else {
                                        pn = v.substring(p3 + 1);
                                    }
                                } else {
                                    wh = v.substring(p2 + 1);
                                }
                            } else {
                                js = v.substring(p1 + 1);
                            }
                        }
                        // v2.1.42：诊断改入日志不上屏（老洪“去掉调测信息”）——
                        // js/p/几何/状态排查时 adb logcat -s YangshipinLive 可见
                        Log.d(TAG, "probe: " + js + "|" + pn + "|" + state + "|" + wh
                                + "|" + (src.length() > 60 ? src.substring(0, 60) : src));
                        // v2.1.41：撤罩三确认（起播+已钉+流已换）——SPA 废弃后旧流
                        // 不可能出现，但保三确认防一切“在播但不该看”的瞬态：切台中
                        // src 未抓回一律不撤，src 与切台前相同（页面还在旧流）也不撤
                        if (state.startsWith("1")) {
                            if (!videoPlaying) {
                                boolean pinned = "p1".equals(pn);
                                boolean srcOk = preSwitchSrc == null ? true
                                        : (preSwitchSrc.isEmpty() ? false
                                        : !preSwitchSrc.equals(src));
                                if (pinned && srcOk) {
                                    doMarkPlaying();
                                    setMaskStage("视频起播");
                                } else if (pinned) {
                                    setMaskStage("已起播，等待新频道流…");
                                } else {
                                    setMaskStage("已起播，画面就位中…");
                                }
                            }
                        } else if (masked) {
                            // 详情形如 "0:视频2个 缓冲 rs=1" → 遮罩小字实时显示
                            String d = state.startsWith("0:") ? state.substring(2) : state;
                            d = d.replaceAll("\\\\n", " ");
                            setMaskStage(d);
                        }
                    }
                });
            } catch (Throwable ignored) {}
            // v2.1.42：撤罩后停探测（诊断条已撤，不再低频轮询；切台时 showMask 会重启）
            if (masked && !isDestroyed()) handler.postDelayed(this, 700);
        }
    };

    /** v2.1.28：遮罩阶段状态小字（含日志）
     *  v2.1.66：阶段/诊断调测文字（"页面无视频元素|js…|v0x0|p0"、"视频2个 缓冲 rs=1"等）
     *  不再上屏——与首页遮罩统一显示"正在载入中…"（老洪要求去调测信息），细节仍写 Logcat */
    private void setMaskStage(String stage) {
        if (maskStatus != null) maskStatus.setText("正在载入中…");
        Log.d(TAG, "阶段: " + stage);
    }

    // ═══════════════════════════ 生命周期 ═══════════════════════════

    @Override
    @SuppressLint("SetJavaScriptEnabled")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestFullscreen();

        // v2.1.139（A2 改道目标升级）：老内核秒切「央视频·48台原生面板」
        // （YspLiveActivity + native_source=1：自己的频道列表身份保留，流从
        // 直播源按台名匹配、原生播放器直出），不再跳通用「电视直播」页——
        // 老洪实测反馈：跳电视直播和入口二一模一样，央视频失去自身频道列表。
        int chrome = kernelChromeVersion();
        if (chrome < 60) {
            try { com.github.tvbox.osc.api.ApiConfig.get().ensureLiveGroups(); } catch (Throwable ignored) {}
            android.widget.Toast.makeText(this,
                    "本机网页内核过老" + (chrome > 0 ? "（Chrome " + chrome + "）" : "") +
                    "，已切换央视频原生直播（直播源）",
                    android.widget.Toast.LENGTH_LONG).show();
            android.content.Intent it = new android.content.Intent(this, YspLiveActivity.class);
            it.putExtra("native_source", "1");
            if (getIntent().hasExtra("pid")) it.putExtra("pid", getIntent().getStringExtra("pid"));
            startActivity(it);
            finish();
            return;
        }
        startModule();
    }

    private void startModule() {
        buildUI();
        setupWebView();
        // 初始台：优先用 Intent 传入 pid，否则 CCTV-1
        String pid = getIntent().getStringExtra("pid");
        int start = 0;
        if (pid != null) {
            for (int i = 0; i < CHANNELS.length; i++) {
                if (CHANNELS[i][1].equals(pid)) { start = i; break; }
            }
        }
        currentIndex = start;
        listSelection = start;
        loadFirst();
    }

    private void requestFullscreen() {
        // 闪退修复版：删 requestWindowFeature(FEATURE_NO_TITLE)——主程序应用主题为
        // AppTheme.NoActionBar（windowBackground=transparent），代码层去标题与透明主题
        // 在部分 ROM 上是脆弱组合；改为与主程序其他页面一致的主题化方案
        // （Manifest 建议加 @android:style/Theme.Black.NoTitleBar，见 05-闪退修复说明.md）
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        // 电视端保持常亮
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    // ═══════════════════════════ 要求⑩：内核版本检测 ═══════════════════════════

    /** 解析系统 WebView 默认 UA 里的 Chrome 主版本号；解析失败返回 -1 */
    private int kernelChromeVersion() {
        try {
            String ua = WebSettings.getDefaultUserAgent(YangshipinLiveActivity.this);
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("Chrome/(\\d+)").matcher(ua);
            if (m.find()) return Integer.parseInt(m.group(1));
        } catch (Throwable ignored) {}
        return -1;
    }

    /** 低内核警告页（黑底白字，OK 强制继续 / 返回退出） */
    private void buildKernelWarn(int ver) {
        kernelWarnActive = true;
        FrameLayout w = new FrameLayout(this);
        w.setBackgroundColor(Color.BLACK);

        TextView tv = new TextView(this);
        tv.setTextSize(20);
        tv.setTextColor(0xFFDDDDDD);
        tv.setLineSpacing(0, 1.4f);
        tv.setPadding(80, 0, 80, 0);
        tv.setGravity(Gravity.CENTER);
        tv.setText("系统网页内核版本过低（Chrome " + ver + "）\n\n"
                + "央视频电视直播页面需要 Chrome 60 及以上内核。\n"
                + "请先到「应用商店」搜索升级 Android System WebView，\n"
                + "或使用系统内置的「电视直播」（Guovin 直播源）。\n\n"
                + "按【OK】仍要尝试打开　｜　按【返回】退出");
        w.addView(tv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(w);
    }

    // ═══════════════════════════ 要求①：UI 构建（全屏 WebView + 侧栏 + 遮罩） ═══════════════════════════

    private void buildUI() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // WebView（全屏、可见——页面自己播放）
        webView = new WebView(this);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // v2.1.40：触屏切台入口（老洪折叠手机无遥控器）——轻点画面弹出/收起频道列表，
        // 行级点击选台（buildChannelPanel 行 OnClickListener 已有，触屏点行即切）；
        // 页面可用交互元素已被 cleanOverlays 藏清，拦截触摸无害
        webView.setOnTouchListener(new View.OnTouchListener() {
            private float downX = 0f, downY = 0f;
            @Override public boolean onTouch(View w, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    downX = ev.getX(); downY = ev.getY();
                    return true;   // 消费：页面无可用交互，跟踪完整手势防误触网页
                }
                if (ev.getAction() == MotionEvent.ACTION_UP) {
                    float dx = ev.getX() - downX, dy = ev.getY() - downY;
                    if (dx * dx + dy * dy < 25 * 25) {   // 位移<25px=轻点（非滑动）
                        if (listOpen) hideList(); else showList();
                    }
                    return true;
                }
                return true;
            }
        });
        root.addView(webView);

        // 左侧滑频道列表（要求⑤⑥）
        buildChannelPanel();

        // 换台遮罩（要求⑧）：黑底、中间蓝色频道号、下方频道名
        maskOverlay = new FrameLayout(this);
        maskOverlay.setBackgroundColor(Color.BLACK);
        maskOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout mc = new LinearLayout(this);
        mc.setOrientation(LinearLayout.VERTICAL);
        mc.setGravity(Gravity.CENTER);
        maskOverlay.addView(mc, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        maskNum = new TextView(this);
        maskNum.setTextSize(90);
        maskNum.setTextColor(COL_MASK_NUM);
        maskNum.setGravity(Gravity.CENTER);
        mc.addView(maskNum, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        maskName = new TextView(this);
        maskName.setTextSize(30);
        maskName.setTextColor(0xFFEEEEEE);
        maskName.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mnl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mnl.topMargin = 24;
        mc.addView(maskName, mnl);
        // v2.1.28：阶段状态小字（加载页面/页面就绪/视频元素出现/起播/切备用源）
        maskStatus = new TextView(this);
        maskStatus.setTextSize(15);
        maskStatus.setTextColor(0xFF7FB6D9);
        maskStatus.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams msl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msl.topMargin = 18;
        mc.addView(maskStatus, msl);
        maskOverlay.setVisibility(View.GONE);
        root.addView(maskOverlay);

        // 左下角状态提示
        statusInfo = new TextView(this);
        statusInfo.setTextSize(14);
        statusInfo.setTextColor(0xFF7FB6D9);
        statusInfo.setPadding(24, 12, 24, 12);
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.LEFT);
        sl.bottomMargin = 36; sl.leftMargin = 20;
        root.addView(statusInfo, sl);

        setContentView(root);
    }

    /** 频道侧栏：标题 + 48 行（序号+频道名 / 正在播） */
    private void buildChannelPanel() {
        channelPanel = new LinearLayout(this);
        channelPanel.setOrientation(LinearLayout.VERTICAL);
        channelPanel.setBackgroundColor(COL_PANEL_BG);
        panelWidthPx = Math.max(360, getResources().getDisplayMetrics().widthPixels * 35 / 100);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(
                panelWidthPx, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.LEFT | Gravity.TOP);
        channelPanel.setLayoutParams(pl);
        channelPanel.setVisibility(View.GONE);

        TextView title = new TextView(this);
        title.setTextSize(16);
        title.setTextColor(COL_SELECTED);
        title.setPadding(28, 24, 20, 10);
        title.setText("央视频 · 电视直播");
        channelPanel.addView(title);

        TextView hint = new TextView(this);
        hint.setTextSize(12);
        hint.setTextColor(COL_SUB);
        hint.setPadding(28, 0, 20, 14);
        hint.setText("▲▼ 选择　OK 播放　返回 关闭");
        channelPanel.addView(hint);

        channelScroll = new ScrollView(this);
        channelScroll.setVerticalScrollBarEnabled(false);
        channelList = new LinearLayout(this);
        channelList.setOrientation(LinearLayout.VERTICAL);
        channelScroll.addView(channelList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rowTitles = new TextView[CHANNELS.length];
        rowSubs = new TextView[CHANNELS.length];
        for (int i = 0; i < CHANNELS.length; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(28, 10, 20, 10);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);

            TextView t = new TextView(this);
            t.setTextSize(17);
            t.setTextColor(COL_NORMAL);
            row.addView(t, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            rowTitles[i] = t;

            TextView s = new TextView(this);
            s.setTextSize(12);
            s.setTextColor(COL_SUB);
            s.setSingleLine();
            row.addView(s, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            rowSubs[i] = s;

            // 行点击兜底（触屏设备点行也可播放）
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { playSelectedFromList(idx); }
            });
            channelList.addView(row, rl);
            updateListRow(i);
        }
        channelPanel.addView(channelScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(channelPanel);
    }

    /** 刷新一行文本（选中态颜色由 listSelection 决定） */
    private void updateListRow(int i) {
        rowTitles[i].setText(String.format("%02d  %s%s",
                i + 1, (i == currentIndex && videoPlaying ? "▶ " : ""), CHANNELS[i][2]));
        rowSubs[i].setText(nowPlaying[i] == null ? "—" : ("正在播: " + nowPlaying[i]));
        rowTitles[i].setTextColor(i == listSelection ? COL_SELECTED : COL_NORMAL);
    }

    // ═══════════════════════════ 要求②：WebView 配置（电脑UA + 真实内核版本号） ═══════════════════════════

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings s = webView.getSettings();

        // v2.1.27：换 UA 必清缓存（v2.1.16 验证配方）——旧缓存按旧 UA 渲染，
        // 页面行为不一致是"宫格能播但模块黑屏"的诱因之一
        webView.clearCache(true);

        // v2.1.29：关闭跟随系统暗色（老洪"主题传递"猜测的直接对策）——Android 10+
        // WebView 把暗色主题强制套给网页（forceDark 反色/样式破坏），页面渲染异常黑屏
        try {
            java.lang.reflect.Method m = WebSettings.class.getMethod("setForceDark", int.class);
            m.invoke(s, 1);   // WebSettings.FORCE_DARK_OFF = 1
        } catch (Throwable ignored) {}
        try {
            java.lang.reflect.Method m2 = WebSettings.class.getMethod("setAlgorithmicDarkeningAllowed", boolean.class);
            m2.invoke(s, false);
        } catch (Throwable ignored) {}

        // UA 伪装成电脑浏览器（否则央视频弹"下载App"），
        // 但 Chrome 版本号必须读设备真实内核版本——写死高版本页面会按新特性加载，
        // 实际内核不支持直接白屏（文章明确要求）
        s.setUserAgentString(buildDesktopUa());

        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);        // TV 无手势，允许自动播
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        // 闪退修复版：删 setLayerType(LAYER_TYPE_HARDWARE)——WebView 默认已硬件加速，
        // 强制硬件层在低端 4K 盒子（老 GPU+1080P MSE 视频）上是 Chromium native crash
        // 的典型触发点；首页 v2.1.20 不设此项在老洪盒子上可正常播放，实证不需要

        webView.addJavascriptInterface(new JsBridge(), "Android");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                // v2.1.28：阶段状态（遮罩小字+日志，卡在哪一步一眼可见）
                setMaskStage("正在加载央视频页面…");
                log("页面加载开始: " + url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                log("页面就绪: " + url);
                if (!videoPlaying) setMaskStage("页面就绪，等待视频流…");
                // 注入控制脚本（幂等：SPA 内部路由不会重复触发，备用源切换后再注入会 rebind）
                injectControlScript(view);
                // 页面就绪后首次抓"正在播"
                view.evaluateJavascript("__yspLive&&__yspLive.reportNowPlaying()", null);
                // v2.1.28：页面就绪后首次探测状态（无前缀——evaluateJavascript 应传纯代码，
                // 带 javascript: 前缀在部分老内核 ROM 上静默失败，这是真机注入全没生效的根因）
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            // 闪退修复版：删 onPermissionRequest 覆写（grant 受保护媒体ID）——首页
            // v2.1.20 不干预权限也能播，实证老洪盒子上不需要；老内核 EME 实现烂，
            // grant 是已知崩溃源，改为与首页一致的不干预（默认拒绝）。
            // 注：Android 8.0+ WebView 渲染进程崩溃由系统多进程架构隔离不会杀宿主，
            // 无需（SDK stub 也不提供）onRenderProcessGone 覆写。
        });
    }

    /** 桌面 UA 框架 + 真实 Chrome 内核版本号（不写死） */
    private String buildDesktopUa() {
        try {
            String defUa = WebSettings.getDefaultUserAgent(this);
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("Chrome/(\\d+)").matcher(defUa);
            if (m.find()) {
                return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/" + m.group(1)
                        + ".0.0.0 Safari/537.36";
            }
        } catch (Throwable ignored) {}
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/100.0.0.0 Safari/537.36";
    }

    // ═══════════════════════════ 频道加载与切台 ═══════════════════════════

    /** 首次加载：整页加载（带时间戳防缓存），遮罩盖住直到 playing */
    private void loadFirst() {
        videoPlaying = false;
        usingFallback = false;
        preSwitchSrc = null;   // v2.1.41：首载非切台，播了即撤
        showMask(CHANNELS[currentIndex][0], CHANNELS[currentIndex][2]);
        log("加载 " + CHANNELS[currentIndex][2] + " …");
        scheduleWatchdogs(FIRST_PLAY_MS);
        webView.loadUrl(TV_HOME + "?pid=" + CHANNELS[currentIndex][1]
                + "&_t=" + System.currentTimeMillis());
    }

    /**
     * 要求⑦⑧：换台不刷新页面。
     * SPA 路由先跳到 /tv/（无播放器路由），380ms 后带新 pid 跳回 /tv/home?pid=xxx，
     * 播放器组件重新挂载换流，JS 包/CSS 全程不重下，比整页 loadUrl 快得多。
     * 期间：遮罩立刻盖全屏（防闪出网页原貌），JS 侧暂停样式改动+心跳提速 0.26s。
     */
    private void switchChannel(int idx) {
        if (idx == currentIndex && videoPlaying && !usingFallback) return;
        currentIndex = idx;
        videoPlaying = false;
        usingFallback = false;
        loadFailed = false;
        hideList();
        showMask(CHANNELS[idx][0], CHANNELS[idx][2]);
        log("切台 → " + CHANNELS[idx][2]);
        scheduleWatchdogs(FALLBACK_MS);
        // v2.1.41：整页刷新切台——真机实锤 SPA pushState/popstate 对央视频路由无效：
        // 路由不动、旧流还在播还误报 playing 撤罩（老洪“点了2台画面没切+闪网页
        // 原貌”根因，v2.1.27 的 1.5s 兜底又被“在播”短路永不触发）；整页刷新与
        // 首载同路径（已验证可靠），撤罩三确认（起播+已钉+流已换）保证遮罩全程
        // 盖到新画面就位。记切台前流地址供撤罩 src 确认。
        final int stamp = ++preSwitchSrcStamp;
        preSwitchSrc = "";   // 空串=src 未抓回，一律不撤罩
        // v2.1.42：去 JSON 引号真值对比——旧版直接存回传值（带引号）而探测侧不带，
        // 两者永不相等→“流已换”恒真（假阳性）：切台后旧流还在播的窗口误撤罩闪出
        // 加载中的网页（老洪“宫格遮罩还是不行”根因，首页因首轮探测延迟碰巧避开）
        webView.evaluateJavascript(JS_VIDEO_SRC, new ValueCallback<String>() {
            @Override public void onReceiveValue(String pre) {
                String s = pre;
                if (s != null && s.length() > 1 && s.startsWith("\"") && s.endsWith("\"")) {
                    s = s.substring(1, s.length() - 1);
                }
                if (stamp == preSwitchSrcStamp && s != null && !s.equals("null")
                        && preSwitchSrc != null && preSwitchSrc.isEmpty()) {
                    preSwitchSrc = s;
                }
            }
        });
        // v2.1.42：8s 抓不回切台前流地址（回调丢失）→ 放弃 src 确认转二确认（起播+
        // 已钉），防遮罩卡死（14s maskMax 强撤/20s 备用源兑底仍在）
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (stamp == preSwitchSrcStamp && preSwitchSrc != null && preSwitchSrc.isEmpty()) {
                    preSwitchSrc = null;
                }
            }
        }, 8000);
        webView.loadUrl(TV_HOME + "?pid=" + CHANNELS[idx][1]
                + "&_t=" + System.currentTimeMillis());
    }

    /** 排看门狗：14s 强撤遮罩（转提示）、N s 无画面切央视网备用源 */
    private void scheduleWatchdogs(long fallbackMs) {
        handler.removeCallbacks(maskMaxRunnable);
        handler.removeCallbacks(fallbackRunnable);
        handler.removeCallbacks(errRunnable);
        handler.postDelayed(maskMaxRunnable, MASK_MAX_MS);
        handler.postDelayed(fallbackRunnable, fallbackMs);
    }

    /** 要求⑨：20 秒没出画面 → 央视网 tv.cctv.com 备用源（CCTV 台映射，卫视无备用转错误态） */
    private void switchToFallback() {
        if (videoPlaying) return;
        preSwitchSrc = null;   // v2.1.41：备用源不要求 src 确认（跨域页面必然新流，播了即撤）
        String fb = fallbackUrlFor(currentIndex);
        if (fb == null) {
            videoPlaying = false;
            loadFailed = true;
            showMask("×", CHANNELS[currentIndex][2] + "\n加载失败，按【OK】重试");
            log(CHANNELS[currentIndex][2] + "：无央视网备用源");
            return;
        }
        usingFallback = true;
        log("20 秒未出画面，切换央视网备用源…");
        showMask(CHANNELS[currentIndex][0], CHANNELS[currentIndex][2]);
        setMaskStage("切换央视网备用源…");
        webView.loadUrl(fb);
        handler.removeCallbacks(errRunnable);
        handler.postDelayed(errRunnable, FALLBACK_MS);   // 备用源再 20s 不出 → 错误态
    }

    /** CCTV-1~17 → tv.cctv.com/live/cctvN/；卫视无对应页返回 null（诚实处理，不编造） */
    private String fallbackUrlFor(int idx) {
        String name = CHANNELS[idx][2];
        if (!name.startsWith("CCTV-")) return null;
        String tail = name.substring(6).trim();          // "1 综合" → 取频道数字段
        int sp = tail.indexOf(' ');
        if (sp > 0) tail = tail.substring(0, sp);        // "1"
        tail = tail.replace("+", "plus");                // CCTV-5+ → cctv5plus
        return CCTV_LIVE_BASE + "cctv" + tail + "/";
    }

    // ═══════════════════════════ 遮罩控制（要求⑧：240ms 最短 / playing 撤罩） ═══════════════════════════

    private void showMask(String num, String name) {
        maskShownAt = SystemClock.uptimeMillis();
        maskNum.setText(num);
        maskName.setText(name);
        if (maskStatus != null) maskStatus.setText("");
        maskOverlay.setVisibility(View.VISIBLE);
        maskOverlay.bringToFront();
        // v2.1.27：同步启动 Java 独立探测——老内核 JS bridge（Android.onPlaying）
        // 可能永远不回调，视频实际在播但遮罩不撤 = "黑屏不能播"假象
        handler.removeCallbacks(probeRunnable);
        handler.postDelayed(probeRunnable, 700);
    }

    /** 撤罩：若还没显示满 240ms，补齐后再撤（防遮罩一闪而过） */
    private void tryHideMask() {
        handler.removeCallbacks(hideMaskRunnable);
        long elapsed = SystemClock.uptimeMillis() - maskShownAt;
        long remain = MASK_MIN_MS - elapsed;
        if (remain > 0) handler.postDelayed(hideMaskRunnable, remain);
        else hideMaskNow();
    }

    private void hideMaskNow() {
        maskOverlay.setVisibility(View.GONE);
    }

    /** v2.1.27：画面真出来了（JS bridge 与 Java 探测两条路共用）——撤罩+清看门狗+恢复样式心跳+刷列表行；
     *  v2.1.38：不再 removeCallbacks(probeRunnable)——探测转 2s 低频诊断模式常驻更新；
     *  v2.1.41：切台场景（preSwitchSrc 非空）不直接撤罩——转探测做三确认（起播+
     *  已钉+流已换），防旧流还在播时误撤闪出未就位页面；非切台（首载/备用源）播了即撤 */
    private void markPlaying() {
        if (videoPlaying || webView == null) return;
        if (preSwitchSrc != null) {
            handler.removeCallbacks(probeRunnable);
            handler.post(probeRunnable);   // 立即探测：三确认过了里面会调 doMarkPlaying
            return;
        }
        doMarkPlaying();
    }

    /** 画面真出来了（三确认/首载确认后执行）：撤罩 + 清看门狗 + 恢复样式心跳 + 刷列表行 */
    private void doMarkPlaying() {
        if (videoPlaying || webView == null) return;
        videoPlaying = true;
        loadFailed = false;
        handler.removeCallbacks(maskMaxRunnable);
        handler.removeCallbacks(fallbackRunnable);
        handler.removeCallbacks(errRunnable);
        tryHideMask();
        // 恢复 JS 样式心跳（换台期间暂停过）
        webView.evaluateJavascript("__yspLive&&__yspLive.resumeStyles()", null);
        log("▶ " + CHANNELS[currentIndex][2] + (usingFallback ? "（央视网备用源）" : ""));
        updateListRow(currentIndex);
        // v2.1.33（老洪拍板）：起播后模拟点击页面自己的"全屏"按钮——老洪实测手动点击
        // 有效（铺满要靠页面自己的全屏逻辑，我们外部 CSS 强推不可靠）；延迟 1.2s
        // 等播放器控件渲染完（老洪"要么时间不对，还没完全载入就执行了"——起播确认后才点）
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (webView != null && !isFinishing() && videoPlaying) {
                    webView.evaluateJavascript("__yspLive&&__yspLive.clickFullscreen()", null);
                }
            }
        }, 1200);
    }

    // ═══════════════════════════ JS 桥（playing 撤罩 / 正在播上报） ═══════════════════════════

    private class JsBridge {
        /** video 画面真出来了（playing 事件 + 轮询双保险），幂等；v2.1.27 起与 markPlaying 合流 */
        @JavascriptInterface
        public void onPlaying() {
            handler.post(new Runnable() {
                @Override public void run() {
                    markPlaying();
                    // 抓一次当前台"正在播"（要求⑥）
                    webView.evaluateJavascript("__yspLive&&__yspLive.reportNowPlaying()", null);
                }
            });
        }

        /** 页面抓到的正在播节目名（当前台） */
        @JavascriptInterface
        public void onNowPlaying(final String title) {
            handler.post(new Runnable() {
                @Override public void run() {
                    if (title == null || title.trim().length() == 0) return;
                    nowPlaying[currentIndex] = title.trim();
                    updateListRow(currentIndex);
                }
            });
        }
    }

    // ═══════════════════════════ 要求③：注入控制脚本 ═══════════════════════════
    // 几何法（不写死 class 名）：
    //   pin()          找面积最大 video → 往上爬到"父级明显宽于 video(>1.25x)"得播放器容器 → 钉全屏
    //   neutralize()   中和祖先链 transform/filter/contain 等（否则 position:fixed 被困那层，全屏失效）
    //   cleanOverlays()清大面积 fixed/absolute 浮层（登录弹窗/下载横幅/节目单），播放器链除外
    //   beat()         1.2s 常规自纠（SPA 重渲染会重建节点，需反复钉）；
    //                  换台时 stylePaused=true 暂停样式改动（防与重排打架）+ 提速 0.26s 只查播放
    //   switchTo()     SPA 换台：跳走 → 380ms → 带新 pid 跳回，播放器重挂换流
    // ES5 语法（老内核兼容）
    private void injectControlScript(WebView view) {
        // v2.1.28：低内核降载——低端 4K 盒子（Chrome<70）GPU 大面积合成跟不上，
        // video 宽降 70%（flex 居中左右黑边对称），显示面积骤减保播放不卡死；
        // 新内核仍 100% 满屏。
        // v2.1.30（老洪真机反馈"视频秒退"）：阈值放宽到 90——首页小窗(≈1133×745)
        // 实证能播、全屏(1920×1080)秒退，说明该盒子 GPU 合成极限在小窗尺寸附近；
        // 70% 宽=1344×756 与小窗相当，把降载覆盖扩大到内核 90 以下全部生效
        int kv = kernelChromeVersion();
        final String videoW = (kv > 0 && kv < 90) ? "70%" : "100%";
        Log.d(TAG, "内核 Chrome" + kv + "，video宽=" + videoW);
        String js = "(function(){"
            // 幂等：已安装则只重绑
            + "if(window.__yspLive){__yspLive.rebind();return;}"
            + "var S={video:null,container:null,stylePaused:false,hb:1200,timer:null,playedOnce:false,oldSrc:'',fsClicked:0,moT:null};"
            // ── 找面积最大 video（几何判断，不写死类名）──
            // v2.1.32：正在播放的优先——页面常有多 video（背景/推荐流），
            // 面积最大未必是用户看到的那一个（"铺满代码没调用上"根因在此）
            + "function mainVideo(){var vs=document.querySelectorAll('video');"
            + "var b=null,a=0,p=null,pa=0;"
            + "for(var i=0;i<vs.length;i++){var r=vs[i].getBoundingClientRect();"
            + "var ar=r.width*r.height;if(ar>a){a=ar;b=vs[i];}"
            + "if(!vs[i].paused&&!vs[i].ended&&ar>pa){pa=ar;p=vs[i];}}"
            + "return p||b;}"
            // ── 播放器容器：父级明显宽于 video（>1.25x）说明横跨到别的栏目，停在那儿 ──
            + "function containerOf(v){var c=v.parentElement;"
            + "while(c&&c!==document.body){var rc=c.getBoundingClientRect(),rv=v.getBoundingClientRect();"
            + "if(rc.width>rv.width*1.25)break;c=c.parentElement;}"
            + "return c||v.parentElement||v;}"
            // ── 中和祖先链的 containing block 属性，position:fixed 才能真正全屏 ──
            + "function neutralize(el){var p=el&&el.parentElement;"
            + "while(p&&p!==document.documentElement){"
            + "try{p.style.setProperty('transform','none','important');"
            + "p.style.setProperty('filter','none','important');"
            + "p.style.setProperty('backdrop-filter','none','important');"
            + "p.style.setProperty('contain','none','important');"
            + "p.style.setProperty('perspective','none','important');"
            + "p.style.setProperty('will-change','auto','important');}catch(e){}"
            + "p=p.parentElement;}}"
            // ── 钉全屏 ──
            + "function pin(){var v=mainVideo();if(!v)return false;"
            + "var c=containerOf(v);S.video=v;S.container=c;"
            + "try{neutralize(c);neutralize(v);"
            + "c.style.setProperty('position','fixed','important');"
            + "c.style.setProperty('left','0','important');"
            + "c.style.setProperty('top','0','important');"
            + "c.style.setProperty('width','100vw','important');"
            + "c.style.setProperty('height','100vh','important');"
            + "c.style.setProperty('margin','0','important');"
            + "c.style.setProperty('padding','0','important');"
            + "c.style.setProperty('z-index','2147483000','important');"
            + "c.style.setProperty('background','#000','important');"
            // v2.1.27 flex 垂直居中（老洪反馈"画面只有一半"）：video 只锁宽不锁高后
            // 16:9 视频在容器内顶部对齐，下方一大截黑底；flex column 居中让上下黑边
            // 对称，显示面积不变（GPU 合成负荷不变，不回退"播1秒就停"）
            + "c.style.setProperty('display','flex','important');"
            + "c.style.setProperty('flex-direction','column','important');"
            + "c.style.setProperty('justify-content','center','important');"
            + "c.style.setProperty('align-items','center','important');"
            // 第二轮修正（真机“播一秒就停”实测诱因）：video只锁宽100%不锁高——
            // 全高video低端盒子大面积GPU合成跟不上；黑底容器仍100vh盖满，视觉不变
            + "if(v.__ysp!==1){v.__ysp=1;v.addEventListener('playing',function(){if(playing())Android.onPlaying();});"
            + "v.addEventListener('canplay',function(){setTimeout(function(){if(playing())Android.onPlaying();},80);});"
            + "v.addEventListener('timeupdate',function(){S.playedOnce=true;});}"
            // v2.1.39：fixed 铺满——真机诊断（js1|v762x233）实锤：absolute 的
            // height:100% 相对包含块（video 与容器间的原生定位层高 233），宽 100%
            // 生效高不生效，"铺一半"根因。改 fixed：包含块恒为视口，height:100%
            // =视口高，彻底绕开所有中间层；z-index 拉过容器黑底(2147483000)，
            // 配合 pin 头部新增的 neutralize(v) 清 video 祖先链 transform/filter
            //（防 fixed 被困在那层）；低内核 videoW=70% 降载逻辑保留
            + "v.style.setProperty('position','fixed','important');"
            + "v.style.setProperty('left','0','important');"
            + "v.style.setProperty('top','0','important');"
            + "v.style.setProperty('margin','0','important');"
            + "v.style.setProperty('padding','0','important');"
            + "v.style.setProperty('width','" + videoW + "','important');"
            + "v.style.setProperty('height','100%','important');"
            + "v.style.setProperty('object-fit','contain','important');"
            + "v.style.setProperty('z-index','2147483600','important');"
            + "v.__yspPinned=1;"
            + "var vsAll=document.querySelectorAll('video');"
            + "for(var k=0;k<vsAll.length;k++){try{"
            + "vsAll[k].style.setProperty('position','fixed','important');"
            + "vsAll[k].style.setProperty('left','0','important');"
            + "vsAll[k].style.setProperty('top','0','important');"
            + "vsAll[k].style.setProperty('margin','0','important');"
            + "vsAll[k].style.setProperty('width','" + videoW + "','important');"
            + "vsAll[k].style.setProperty('height','100%','important');"
            + "vsAll[k].style.setProperty('object-fit','contain','important');"
            + "vsAll[k].style.setProperty('z-index','2147483600','important');"
            + "vsAll[k].__yspPinned=1;"
            + "if(vsAll[k]!==v&&vsAll[k].paused){"
            + "vsAll[k].style.setProperty('visibility','hidden','important');}"
            + "}catch(e){}}"
            + "}catch(e){}return true;}"
            // ── 清大面积浮层（播放器已 z-index 最高，此处只防比播放器更高/同级的弹窗）──
            // v2.1.29 加强版：fixed/absolute 一律藏（不限面积/zIndex），static 大块
            // （网页导航/节目单/页脚）面积>5% 也藏；只保播放器链+video，页面只留播放画面
            + "function cleanOverlays(){var vw=innerWidth,vh=innerHeight;"
            + "var chain=[],n=S.container;while(n){chain.push(n);n=n.parentElement;}"
            // 第二轮修正：保护范围扩大到所有video的祖先链（防双video误藏导致被动暂停）
            + "var vs2=document.querySelectorAll('video');"
            + "for(var q=0;q<vs2.length;q++){var pv=vs2[q];"
            + "while(pv){if(chain.indexOf(pv)<0)chain.push(pv);pv=pv.parentElement;}}"
            + "var all=document.querySelectorAll('body *');"
            + "for(var i=0;i<all.length;i++){var el=all[i];"
            + "if(chain.indexOf(el)>=0||(S.video&&(el===S.video||S.video.contains(el))))continue;"
            + "var st;try{st=getComputedStyle(el);}catch(e){continue;}"
            + "var r=el.getBoundingClientRect();"
            + "var isFa=(st.position==='fixed'||st.position==='absolute');"
            + "var big=r.width*r.height>vw*vh*0.05;"
            + "if(!isFa&&!big)continue;"
            + "if(r.width<2||r.height<2)continue;"
            + "try{el.style.setProperty('visibility','hidden','important');}catch(e){}}}"
            // ── 播放中判定（playing 事件之外的轮询双保险）──
            // v2.1.27：切台等待期（oldSrc 非空）若视频 src 没变 = SPA 没生效、
            // 画面还停在旧台 —— 判 false 不报 playing，配合 Java 侧 1.5s 整页刷新兑底
            + "function playing(){try{var v=S.video||mainVideo();"
            + "if(!v)return false;"
            + "if(S.oldSrc&&(v.currentSrc||v.src||'')===S.oldSrc)return false;"
            + "return !v.paused&&!v.ended&&v.readyState>=3&&v.currentTime>0;}catch(e){return false;}}"
            // ── 正在播抓取（多策略，全语义/几何判断，不写死类名）──
            + "function grabNowPlaying(){var t='';try{"
            + "var v=S.video||mainVideo();"
            + "if(v){t=v.getAttribute('title')||v.getAttribute('aria-label')||'';"
            + "if(!t){var p=v.parentElement,ho=0;while(p&&ho++<6&&!t){"
            + "t=(p.getAttribute&&(p.getAttribute('title')||p.getAttribute('data-title')||p.getAttribute('aria-label')))||'';"
            + "p=p.parentElement;}}}"
            + "if(!t){var m=document.querySelector('meta[property=\"og:title\"]');t=(m&&m.content)||'';}"
            + "if(!t&&document.title){t=document.title.split(/[_|｜\\-]/)[0];}"
            + "if(!t){var all=document.querySelectorAll('body *');"
            + "for(var i=0;i<all.length;i++){var el=all[i];"
            + "if(el.children.length===0){var tx=(el.textContent||'').trim();"
            + "if(tx&&tx.length<40&&/^(正在播|正在直播|直播中|正在播放)/.test(tx)){t=tx;break;}}}}"
            + "t=(t+'').replace(/[_｜]\\s*央视频.*$/,'').replace(/_央视网.*$/,'')"
            + ".replace(/_中央广播电视总台.*$/,'').replace(/^\\s+|\\s+$/g,'');"
            + "if(t.length>36)t=t.substring(0,36)+'…';"
            + "}catch(e){t='';}return t;}"
            + "function reportNowPlaying(){var t=grabNowPlaying();if(t)Android.onNowPlaying(t);}"
            // ── 意外暂停自动恢复（第二轮修正）：页面/系统/焦点变化导致的被动暂停，
            //    无用户操作2s后自动续播（直播无Java侧主动暂停，不会误伤） ──
            + "var lastUserAct=0;"
            + "['keydown','pointerdown','touchstart','click'].forEach(function(ev){"
            + "document.addEventListener(ev,function(){lastUserAct=Date.now();},true);});"
            + "function keepAlive(){var v=S.video||mainVideo();if(!v)return;"
            + "try{if(v.paused&&!v.ended&&!v.seeking&&v.readyState>=3"
            + "&&S.playedOnce&&Date.now()-lastUserAct>2000){"
            + "v.play().catch(function(){});}}catch(e){}}"
            // ── 心跳：常规 1.2s 自纠钉全屏+清浮层；换台时 0.26s 只查播放（样式暂停防重排打架）──
            // v2.1.36 修复：末尾多了一个 '}'（v2.1.27 加 stylePaused 分支时引入）——
            // 多余的 '}' 把 IIFE 提前闭合，注入串自 v2.1.27 起语法错误、双通道全部静默失败
            // （真机"钉全屏/铺满/清浮层全没生效"的模块侧根因）
            + "function beat(){"
            + "if(!S.stylePaused){pin();if(S.video)cleanOverlays();if(playing())Android.onPlaying();}"
            + "else{if(playing())Android.onPlaying();}keepAlive();}"
            + "function setHb(ms){if(S.hb===ms)return;S.hb=ms;"
            + "if(S.timer)clearInterval(S.timer);S.timer=setInterval(beat,ms);}"
            // ── SPA 换台：跳走 → 380ms → 带新 pid 跳回；v2.1.27 记切台前 src 供 playing 校验 ──
            + "function firePop(){try{window.dispatchEvent(new PopStateEvent('popstate'));}"
            + "catch(e){try{var ev=document.createEvent('Event');ev.initEvent('popstate',false,false);"
            + "window.dispatchEvent(ev);}catch(e2){}}}"
            + "function switchTo(pid){S.stylePaused=true;S.fsClicked=0;setHb(260);"
            + "var v0=mainVideo();S.oldSrc=v0?(v0.currentSrc||v0.src||''):'';"
            + "try{history.pushState(null,'','/tv/');firePop();"
            + "setTimeout(function(){history.pushState(null,'','/tv/home?pid='+pid);firePop();},380);}"
            + "catch(e){location.href='/tv/home?pid='+pid;}}"
            + "function resumeStyles(){if(!S.stylePaused)return;S.stylePaused=false;S.oldSrc='';setHb(1200);pin();}"
            // ── v2.1.33（老洪拍板）：模拟点击页面自己的"全屏"按钮（老洪实测手动点击有效：
            //    铺满靠页面自己的全屏逻辑，外部 CSS 强推不可靠）；起播确认后由 Java 侧调用 ──
            + "function clickFullscreen(){try{"
            + "if(S.fsClicked)return;var v=S.video||mainVideo();if(!v)return;"
            // ① 类名含 fullscreen 的可见元素优先
            + "var els=document.querySelectorAll('[class*=fullscreen],[class*=Fullscreen]');"
            + "for(var i=0;i<els.length;i++){var e=els[i];var r=e.getBoundingClientRect();"
            + "if(r.width>4&&r.width<160&&r.height>4&&r.height<160){e.click();S.fsClicked=1;return;}}"
            // ② 兼容位置兑底：播放器控件条右下角最靠右的按钮（全屏惯例在最右）
            + "var vr=v.getBoundingClientRect();var best=null,bx=-1;"
            + "var btns=document.querySelectorAll('div,span,svg,button');"
            + "for(var j=0;j<btns.length;j++){var b=btns[j];var br=b.getBoundingClientRect();"
            + "if(br.width>=6&&br.width<=90&&br.height>=6&&br.height<=90"
            + "&&br.bottom>vr.bottom-160&&br.bottom<vr.bottom+80"
            + "&&br.right>vr.right-280&&br.right<=vr.right+40){"
            + "if(br.right>bx){bx=br.right;best=b;}}}"
            + "if(best){best.click();S.fsClicked=1;}}catch(e){}}"
            // ── 对外接口 ──
            + "window.__yspLive={"
            + "rebind:function(){pin();if(S.video)cleanOverlays();},"
            + "switchTo:switchTo,resumeStyles:resumeStyles,reportNowPlaying:reportNowPlaying,"
            + "clickFullscreen:clickFullscreen};"
            + "S.timer=setInterval(beat,1200);pin();"
            // v2.1.40：MutationObserver 加速重钉——SPA 切台/页面重渲染重建 video 后
            // 不等 1.2s 心跳，DOM 变化 100ms 节流立即 pin+清浮层；配合 Java 撤罩加
            // “已钉”确认，切台全程遮罩盖住画面就位才撤（老洪“切台穿帮/露馅”根治）
            + "try{var mo=new MutationObserver(function(){"
            + "if(S.stylePaused)return;if(S.moT)return;"
            + "S.moT=setTimeout(function(){S.moT=null;pin();if(S.video)cleanOverlays();},100);});"
            + "mo.observe(document.body,{childList:true,subtree:true});}catch(e){}"
            // v2.1.42：诊断浮标已移除（定位使命完成：js1+fixed+contain 三连验收通过）
            + "return 'ok';"
            + "})()";
        // v2.1.34：注入双通道（evaluateJavascript 优先 + loadUrl 兜底——新内核/部分 ROM
        // 对 evaluateJavascript 静默失败；同脚本二次执行幂等无害）+ IIFE 结果回传诊断
        view.evaluateJavascript(js, new ValueCallback<String>() {
            @Override public void onReceiveValue(String value) {
                if (value != null && !"null".equals(value) && value.length() > 2) {
                    setMaskStage("注入: " + value);
                    Log.d(TAG, "注入结果: " + value);
                }
            }
        });
        try { view.loadUrl("javascript:" + js); } catch (Throwable ignored) {}
    }

    // ═══════════════════════════ 要求⑤：遥控器按键 ═══════════════════════════

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // 低内核警告页：OK 强制继续，返回退出
        if (kernelWarnActive) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                kernelWarnActive = false;
                startModule();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_BACK) { finish(); return true; }
            return true;
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (listOpen) {
                    playSelectedFromList(listSelection);
                } else if (loadFailed) {
                    // 错误态：OK 重试当前台
                    switchChannel(currentIndex);
                } else {
                    showList();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                if (listOpen) moveSelection(-1);
                else switchChannel((currentIndex - 1 + CHANNELS.length) % CHANNELS.length);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                if (listOpen) moveSelection(1);
                else switchChannel((currentIndex + 1) % CHANNELS.length);
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (listOpen) { hideList(); return true; }
                break;
            default:
                break;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void playSelectedFromList(int idx) {
        hideList();
        switchChannel(idx);
    }

    private void moveSelection(int delta) {
        int n = listSelection + delta;
        if (n < 0) n = 0;
        if (n > CHANNELS.length - 1) n = CHANNELS.length - 1;
        if (n == listSelection) return;
        listSelection = n;
        updateListRow(listSelection - delta < 0 ? listSelection : listSelection - delta);
        updateListRow(listSelection);
        // 选中行滚到可视区中间
        View row = (View) rowTitles[listSelection].getParent();
        channelScroll.smoothScrollTo(0, Math.max(0, row.getTop() - channelScroll.getHeight() / 2));
    }

    // ═══════════════════════════ 列表侧栏滑入滑出 ═══════════════════════════

    private void showList() {
        listOpen = true;
        listSelection = currentIndex;
        refreshListColors();
        channelPanel.setVisibility(View.VISIBLE);
        channelPanel.bringToFront();
        TranslateAnimation in = new TranslateAnimation(-panelWidthPx, 0, 0, 0);
        in.setDuration(200);
        channelPanel.startAnimation(in);
        // 打开列表时顺带刷新一次当前台"正在播"
        webView.evaluateJavascript("__yspLive&&__yspLive.reportNowPlaying()", null);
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
        TranslateAnimation out = new TranslateAnimation(0, -panelWidthPx, 0, 0);
        out.setDuration(180);
        channelPanel.startAnimation(out);
        channelPanel.setVisibility(View.GONE);
    }

    private void refreshListColors() {
        for (int i = 0; i < CHANNELS.length; i++) updateListRow(i);
    }

    // ═══════════════════════════ 辅助 ═══════════════════════════

    private void log(String msg) {
        statusInfo.setText(msg);
        Log.d(TAG, msg);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 集成增强（03-宫格集成指南授权）：记忆上次频道，宫格入口下次进入恢复
        try { com.github.tvbox.osc.api.YspApi.saveLastPid(CHANNELS[currentIndex][1]); } catch (Throwable ignored) {}
        handler.removeCallbacksAndMessages(null);
        if (webView != null) {
            try { webView.removeJavascriptInterface("Android"); } catch (Throwable ignored) {}
            webView.stopLoading();
            webView.loadUrl("about:blank");
            webView.destroy();
            webView = null;
        }
    }
}
