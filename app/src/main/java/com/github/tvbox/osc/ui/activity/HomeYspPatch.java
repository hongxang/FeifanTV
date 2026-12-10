package com.github.tvbox.osc.ui.activity;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * ═══════════════════════════════════════════════════════════════════════════
 * 首页布局修正 · 配套工具类（对应《activity_home_修正版.xml》）
 * ═══════════════════════════════════════════════════════════════════════════
 * 修正目标（老洪图1实际 → 图2想要）：
 *
 *  ① 播放窗不再遮右侧频道列表：
 *     布局层——播放窗独立左栏容器(weight=6)，物理边界隔绝；
 *     JS层——播放器钉宽用 100% 百分比，绝不写死像素(v2.1.20 的1326px)，
 *     也不做整页 zoom（图1溢出遮挡的两大根源），fixed 全覆盖天然解决
 *     页面白背景/固定宽1067px 的白边问题（全屏模块已验证的方案）。
 *
 *  ② 右侧频道列表改原生 48 台：
 *     图1里"CCTV-1×4 重复+时间戳 2026-08-27"是央视频页面自带的频道列表 DOM。
 *     本类用原生 ListView 渲染 48 台（pid 与 YspApi.BUILTIN_CHANNELS 同源实抓），
 *     页面自带的重复列表/时间元素被 fixed 播放器整体盖住，不再可见。
 *
 *  ③ 底部通栏应用宫格（单行横排）由主任务改一行 GridLayoutManager(3→9)。
 *
 * 零工程依赖：不引用 Hawk/YspApi/TvRecyclerView 等任何工程类，
 * 纯 Android SDK，独立 javac 可编译。Java 8 语法（匿名类，无 lambda）。
 * ═══════════════════════════════════════════════════════════════════════════
 */
public final class HomeYspPatch {

    private HomeYspPatch() {}

    // ───────────────────────── 地址与偏好 ─────────────────────────
    public static final String TV_HOME = "https://www.yangshipin.cn/tv/home";
    private static final String PREF = "home_ysp_patch";
    private static final String KEY_PID = "last_pid";

    /** 频道表：48 台（与 YangshipinLiveActivity / YspApi.BUILTIN_CHANNELS 同源实抓） */
    public static final String[][] CHANNELS = {
            {"600001859", "CCTV-1 综合"},
            {"600001800", "CCTV-2 财经"},
            {"600001801", "CCTV-3 综艺"},
            {"600001814", "CCTV-4 中文国际"},
            {"600001818", "CCTV-5 体育"},
            {"600108442", "CCTV-6 电影"},
            {"600004092", "CCTV-7 国防军事"},
            {"600001803", "CCTV-8 电视剧"},
            {"600004078", "CCTV-9 纪录"},
            {"600001805", "CCTV-10 科教"},
            {"600001806", "CCTV-11 戏曲"},
            {"600001807", "CCTV-12 社会与法"},
            {"600001811", "CCTV-13 新闻"},
            {"600001809", "CCTV-14 少儿"},
            {"600001815", "CCTV-15 音乐"},
            {"600098637", "CCTV-16 奥林匹克"},
            {"600001810", "CCTV-17 农业农村"},
            {"600002475", "湖南卫视"},
            {"600002520", "浙江卫视"},
            {"600002483", "东方卫视"},
            {"600002309", "北京卫视"},
            {"600002521", "江苏卫视"},
            {"600002485", "广东卫视"},
            {"600002481", "深圳卫视"},
            {"600002516", "四川卫视"},
            {"600002525", "河南卫视"},
            {"600002508", "湖北卫视"},
            {"600002513", "山东卫视"},
            {"600002532", "安徽卫视"},
            {"600002493", "河北卫视"},
            {"600152137", "天津卫视"},
            {"600002505", "辽宁卫视"},
            {"600002498", "黑龙江卫视"},
            {"600190405", "吉林卫视"},
            {"600002531", "重庆卫视"},
            {"600002490", "贵州卫视"},
            {"600002503", "江西卫视"},
            {"600002509", "广西卫视"},
            {"600002506", "海南卫视"},
            {"600190402", "云南卫视"},
            {"600190407", "山西卫视"},
            {"600190400", "陕西卫视"},
            {"600190408", "甘肃卫视"},
            {"600190406", "青海卫视"},
            {"600190737", "宁夏卫视"},
            {"600190401", "内蒙古卫视"},
            {"600190403", "西藏卫视"},
            {"600152138", "新疆卫视"},
    };

    /** 记忆上次频道 pid（独立 SharedPreferences，不碰 Hawk） */
    public static String getLastPid(Context ctx) {
        try {
            String pid = ctx.getSharedPreferences(PREF, 0).getString(KEY_PID, "600001859");
            return pid == null || pid.length() == 0 ? "600001859" : pid;
        } catch (Throwable t) {
            return "600001859";
        }
    }

    public static void saveLastPid(Context ctx, String pid) {
        try {
            ctx.getSharedPreferences(PREF, 0).edit().putString(KEY_PID, pid).apply();
        } catch (Throwable ignored) {}
    }

    /** pid → 频道表下标；找不到返回 0 */
    public static int lastIndexOfPid(String pid) {
        if (pid != null) {
            for (int i = 0; i < CHANNELS.length; i++) {
                if (CHANNELS[i][0].equals(pid)) return i;
            }
        }
        return 0;
    }

    /** 首次加载 URL（带时间戳防缓存） */
    public static String buildUrl(String pid) {
        return TV_HOME + "?pid=" + pid + "&_t=" + System.currentTimeMillis();
    }

    // ───────────────────────── WebView 配置 + 注入 ─────────────────────────

    /** v2.1.91：挂起首页直播（HomeActivity.onPause / 切浏览模式时调用）——
     *  暂停页面全部 video，并让 JS 心跳 keepAlive 不再自动续播（根治"离开首页后
     *  直播声音继续+无法暂停"的双声音 bug）；页面尚未注入脚本时表达式安全返回。 */
    public static void suspendLive(WebView webView) {
        if (webView == null) return;
        try {
            webView.evaluateJavascript("window.__yspMini&&__yspMini.suspend()", null);
        } catch (Throwable ignored) {}
    }

    /** v2.1.91：恢复首页直播（回到首页直播模式时调用）与 suspendLive 配对。 */
    public static void resumeLive(WebView webView) {
        if (webView == null) return;
        try {
            webView.evaluateJavascript("window.__yspMini&&__yspMini.resumePlay()", null);
        } catch (Throwable ignored) {}
    }

    /**
     * 配置首页小窗 WebView：电脑UA（Chrome 版本读真实内核，不写死）、允许自动播、
     * EME 权限、加载进度/错误显示、onPageFinished 注入小窗专用脚本。
     */
    @SuppressLint("SetJavaScriptEnabled")
    public static void setupYspWebView(final WebView webView, final ProgressBar progress, final TextView error) {
        setupYspWebView(webView, progress, error, null);
    }

    /**
     * v2.1.91 四参版：onPageInjected 在 onPageFinished 注入迷你脚本后回调
     * （双声音修复闭环）：页面在首页已挂起（如切台加载中用户离开）才加载完时，
     * 由调用方在回调里补一次 suspendLive，堵住"注入后自动开播"窗口。
     */
    public static void setupYspWebView(final WebView webView, final ProgressBar progress,
                                        final TextView error, final Runnable onPageInjected) {
        WebSettings s = webView.getSettings();
        // v2.1.28：换 UA 必清缓存（v2.1.16 验证配方，与全屏模块一致）
        webView.clearCache(true);
        // v2.1.29：关闭跟随系统暗色（老洪"主题传递"猜测的最直接对策）——Android 10+
        // WebView 会把系统暗色主题强制套给网页（forceDark 反色/样式破坏），页面渲染异常
        disableForceDark(s);
        // v2.1.30：钉死缩放 100%——clearCache 后页面重载时老内核 overview 缩放异常
        // 可能把页面放大溢出视口（真机实测"视频范围不对"），固定初始比例
        try { webView.setInitialScale(100); } catch (Throwable ignored) {}
        s.setUserAgentString(buildDesktopUa(webView.getContext()));
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        // 闪退修复版：删 setLayerType(LAYER_TYPE_HARDWARE)——低端 4K 盒子 GPU 内存耗尽
        // → Chromium native crash → 整 App 闪退；首页 v2.1.20 不设此项可正常播放（实证）

        webView.setWebChromeClient(new WebChromeClient() {
            // 闪退修复版：删 onPermissionRequest grant（老内核 EME 实现烂，grant 受保护媒体
            // ID 是已知崩溃源；首页不干预权限也能播，改为一致的不干预）。
            // Android 8.0+ 渲染进程崩溃由系统多进程架构隔离不会杀宿主，无需覆写
            // onRenderProcessGone（SDK stub 也不提供）。
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (progress != null) progress.setVisibility(View.VISIBLE);
                if (error != null) error.setVisibility(View.GONE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (progress != null) progress.setVisibility(View.GONE);
                injectMiniScript(view);
                // v2.1.91：注入完成后回调（宿主确认是否仍处于挂起态，是则立即补挂起）
                try {
                    if (onPageInjected != null) onPageInjected.run();
                } catch (Throwable ignored) {}
            }

            @Override
            public void onReceivedError(WebView view, int code, String desc, String failUrl) {
                super.onReceivedError(view, code, desc, failUrl);
                if (error != null) {
                    error.setVisibility(View.VISIBLE);
                    error.setText("页面加载失败: " + desc);
                }
            }
        });
    }

    /** v2.1.29：关闭 WebView 强制暗色（反射兼容 minSdk 21；API33+ 用 algorithmicDarkening） */
    private static void disableForceDark(WebSettings s) {
        try {
            java.lang.reflect.Method m = WebSettings.class.getMethod("setForceDark", int.class);
            m.invoke(s, 1);   // WebSettings.FORCE_DARK_OFF = 1
        } catch (Throwable ignored) {}
        try {
            java.lang.reflect.Method m2 = WebSettings.class.getMethod("setAlgorithmicDarkeningAllowed", boolean.class);
            m2.invoke(s, false);
        } catch (Throwable ignored) {}
    }

    /** 桌面 UA 框架 + 真实 Chrome 内核版本号（写死高版本会导致页面按新特性加载而白屏） */
    private static String buildDesktopUa(Context ctx) {
        try {
            String defUa = WebSettings.getDefaultUserAgent(ctx);
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("Chrome/(\\d+)").matcher(defUa);
            if (m.find()) {
                return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/" + m.group(1) + ".0.0.0 Safari/537.36";
            }
        } catch (Throwable ignored) {}
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/100.0.0.0 Safari/537.36";
    }

    /** v2.1.28：查最大面积 video 播放状态（'1'=真在播）——首页遮罩撤除探测用（不依赖 JS bridge） */
    public static final String JS_VIDEO_STATE =
            "(function(){try{var vs=document.querySelectorAll('video');"
            + "var b=null,a=0;for(var i=0;i<vs.length;i++){var r=vs[i].getBoundingClientRect();"
            + "var ar=r.width*r.height;if(ar>a){a=ar;b=vs[i];}}"
            + "if(!b)return '0';"
            + "return (!b.paused&&!b.ended&&b.readyState>=3&&b.currentTime>0)?'1':'0';"
            + "}catch(e){return '0';}})()";

    /** v2.1.30：查最大面积 video 状态+流地址——首页切台撤罩双确认用；
     *  v2.1.38：加 js 存活标志+video 几何；v2.1.40：再加 pinned 段——
     *  五段 state|src|jsN|vWxH|pN：pN=video 是否已被注入脚本钉过样式
     *  （SPA 切台重建 video 后 p0，Java 撤罩加“已钉”确认，画面就位才撤） */
    public static final String JS_VIDEO_STATE_AND_SRC =
            "(function(){try{var on=window.__yspMini?1:0;"
            + "var vs=document.querySelectorAll('video');"
            + "var n=vs.length;if(!n)return '0:页面无视频元素|none|js'+on+'|v0x0|p0';"
            + "var b=null,a=0;for(var i=0;i<vs.length;i++){var r=vs[i].getBoundingClientRect();"
            + "var ar=r.width*r.height;if(ar>a){a=ar;b=vs[i];}}"
            + "if(!b)return '0:页面无视频元素|none|js'+on+'|v0x0|p0';"
            + "var src=b.currentSrc||b.src||'';"
            + "var ok=!b.paused&&!b.ended&&b.readyState>=3&&b.currentTime>0;"
            + "var gr=b.getBoundingClientRect();"
            + "var wh='v'+Math.round(gr.width)+'x'+Math.round(gr.height);"
            + "return (ok?'1':'0:'+(b.paused?'暂停':'缓冲')+' rs='+b.readyState)"
            + "+'|'+src+'|js'+on+'|'+wh+'|p'+(b.__yspPinned?1:0);"
            + "}catch(e){return '0:'+e.message+'|none|js0|v0x0|p0';}})()";

    /** 查最大面积 video 的流地址（切台前后对比，判断 SPA 是否真换流；首页切台撤罩双确认也用） */
    public static final String JS_VIDEO_SRC =
            "(function(){try{var vs=document.querySelectorAll('video');"
            + "var b=null,a=0;for(var i=0;i<vs.length;i++){var r=vs[i].getBoundingClientRect();"
            + "var ar=r.width*r.height;if(ar>a){a=ar;b=vs[i];}}"
            + "return b?(b.currentSrc||b.src||''):'none';"
            + "}catch(e){return 'none';}})()";

    /**
     * v2.1.41：切台改整页刷新——真机实锤 SPA pushState/popstate 对央视频路由无效
     * （模块侧验证：路由不动、旧流还在播还误报 playing 撤罩闪出网页原貌；
     * v2.1.27 的 1.5s 整页兑底因被“在播”短路永不触发）；整页刷新与首载同路径
     * （已验证可靠），撤罩三确认（起播+流已换+已钉）由 HomeActivity 探测把关，
     * 遮罩全程盖到新画面就位（老洪“切台露馅”根治）。
     */
    public static void switchChannel(final WebView webView, final String pid) {
        if (webView == null) return;
        webView.loadUrl(buildUrl(pid));
    }

    /**
     * 小窗专用注入脚本（ES5）：
     *  - 几何法找最大面积 video → 播放器容器 → 钉 100% 宽高 fixed（百分比，不写死像素）
     *  - 中和祖先 transform/filter/contain 等（否则 fixed 被困，钉宽失效）
     *  - 清大面积高 z-index 浮层（登录弹窗/下载横幅）
     *  - 2s 心跳自纠（SPA 重渲染重建节点后重新钉）
     *  - 页面自带的频道列表/节目单/时间元素整体被 fixed 播放器盖住 → 不再出现
     *    图1的"CCTV-1×4 重复 + 2026-08-27 时间戳"
     *  - switchTo 切台期间暂停样式 1.2s（防与页面重排打架），之后自动恢复
     */
    private static void injectMiniScript(WebView view) {
        String js = "(function(){"
            + "if(window.__yspMini){__yspMini.rebind();return;}"
            + "var S={video:null,container:null,paused:false,suspended:false,timer:null,playedOnce:false,fsClicked:0,moT:null};"
            // 找面积最大 video（几何判断，不写死类名）
            // v2.1.32：正在播放的优先——央视频页面常有多 video（背景/推荐流），
            // 面积最大未必是用户看到的那一个，"铺满代码没调用上"根因在此
            + "function mainVideo(){var vs=document.querySelectorAll('video');"
            + "var b=null,a=0,p=null,pa=0;"
            + "for(var i=0;i<vs.length;i++){var r=vs[i].getBoundingClientRect();"
            + "var ar=r.width*r.height;if(ar>a){a=ar;b=vs[i];}"
            + "if(!vs[i].paused&&!vs[i].ended&&ar>pa){pa=ar;p=vs[i];}}"
            + "return p||b;}"
            // 播放器容器：父级明显宽于 video（>1.25x）即停
            + "function containerOf(v){var c=v.parentElement;"
            + "while(c&&c!==document.body){var rc=c.getBoundingClientRect(),rv=v.getBoundingClientRect();"
            + "if(rc.width>rv.width*1.25)break;c=c.parentElement;}"
            + "return c||v.parentElement||v;}"
            // 中和祖先 containing block 属性
            + "function neutralize(el){var p=el&&el.parentElement;"
            + "while(p&&p!==document.documentElement){"
            + "try{p.style.setProperty('transform','none','important');"
            + "p.style.setProperty('filter','none','important');"
            + "p.style.setProperty('backdrop-filter','none','important');"
            + "p.style.setProperty('contain','none','important');"
            + "p.style.setProperty('perspective','none','important');"
            + "p.style.setProperty('will-change','auto','important');}catch(e){}"
            + "p=p.parentElement;}}"
            // 钉全屏：容器100%（黑底盖住页面），video只锁宽100%不锁高——
            // 第二轮修正：v1把video拉到全高，低端盒子大面积渲染跟不上是
            // "播一秒就停"的实测诱因；不锁高保持页面原生16:9比例，负荷与v2.1.20相当
            // v2.1.30：页面级锁死滚动/溢出（真机实测"视频范围不对"——防视口外内容撑乱范围）
            + "function pin(){try{"
            + "document.documentElement.style.setProperty('overflow','hidden','important');"
            + "document.body.style.setProperty('overflow','hidden','important');"
            + "document.documentElement.style.setProperty('width','100%','important');"
            + "document.documentElement.style.setProperty('height','100%','important');"
            + "document.body.style.setProperty('margin','0','important');"
            + "document.documentElement.style.setProperty('max-width','100%','important');"
            + "document.body.style.setProperty('max-width','100%','important');}catch(e){}"
            + "var v=mainVideo();if(!v)return false;"
            + "var c=containerOf(v);S.video=v;S.container=c;"
            + "try{neutralize(c);neutralize(v);"
            + "if(c.__yspMiniPinned!==1){"
            + "c.style.setProperty('position','fixed','important');"
            + "c.style.setProperty('left','0','important');"
            + "c.style.setProperty('top','0','important');"
            + "c.style.setProperty('width','100%','important');"
            + "c.style.setProperty('height','100%','important');"
            + "c.style.setProperty('margin','0','important');"
            + "c.style.setProperty('padding','0','important');"
            + "c.style.setProperty('z-index','2147483000','important');"
            + "c.style.setProperty('background','#000','important');"
            // v2.1.27 flex 垂直居中（老洪反馈"首页直播画面只有一半"）：video 只锁宽
            // 不锁高后 16:9 视频顶部对齐下方一大截黑底；flex column 居中让上下黑边
            // 对称，显示面积不变（GPU 负荷不变）
            + "c.style.setProperty('display','flex','important');"
            + "c.style.setProperty('flex-direction','column','important');"
            + "c.style.setProperty('justify-content','center','important');"
            + "c.style.setProperty('align-items','center','important');"
            + "c.__yspMiniPinned=1;}"
            // 容器幂等（页面重建节点后重新钉）；video高不强制，每轮确保宽与铺盖
            + "if(v.__yspMiniVid!==1){v.__yspMiniVid=1;"
            + "v.addEventListener('timeupdate',function(){S.playedOnce=true;});}"
            // v2.1.39：fixed 铺满——真机诊断（js1|v762x233）实锤：absolute 的
            // height:100% 相对包含块（video 与容器间的原生定位层高 233），宽 100%
            // 生效高不生效；“铺一半”根因。改 fixed：包含块恒为视口，height:100%
            // =视口高，彻底绕开所有中间层；z-index 拉过容器黑底(2147483000)，
            // 配合 pin 头部新增的 neutralize(v) 清 video 祖先链 transform/filter
            //（防 fixed 被困在那层）
            + "v.style.setProperty('position','fixed','important');"
            + "v.style.setProperty('visibility','visible','important');"   // v2.1.94 自愈
            + "v.style.setProperty('left','0','important');"
            + "v.style.setProperty('top','0','important');"
            + "v.style.setProperty('margin','0','important');"
            + "v.style.setProperty('padding','0','important');"
            + "v.style.setProperty('width','100%','important');"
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
            + "vsAll[k].style.setProperty('width','100%','important');"
            + "vsAll[k].style.setProperty('height','100%','important');"
            + "vsAll[k].style.setProperty('object-fit','contain','important');"
            + "vsAll[k].style.setProperty('z-index','2147483600','important');"
            + "vsAll[k].__yspPinned=1;"
            + "if(vsAll[k]!==v&&vsAll[k].paused){"
            + "vsAll[k].style.setProperty('visibility','hidden','important');}"
            + "}catch(e){}}"
            + "}catch(e){}return true;}"
            // 清大面积高 z-index 浮层（播放器链除外）
            // 第二轮修正：保护范围扩大到所有 video 的祖先链（防双 video 误藏导致被动暂停）
            // v2.1.29 加强版：fixed/absolute 一律藏（不限面积/zIndex），static/relation
            // 大块（网页频道Tab/重复列表/页脚——真机实测穿帮元素）面积>2% 也藏；
            // 只保播放器链+video，页面只留播放画面
            // v2.1.30：阈值 5%→2%（真机截图实测 logo/分类Tab 等小元素仍穿帮）
            // v2.1.36 修复：函数头在 v2.1.29 改版时被误删——cleanOverlays() 开头
            // （vw/vh/chain 声明）缺失导致注入串语法错误，evaluateJavascript 与
            // loadUrl 双通道自 v2.1.29 起全部静默失败（真机"钉全屏/铺满全没生效"根因）
            + "function cleanOverlays(){var vw=innerWidth,vh=innerHeight;var chain=[];"
            + "if(S.container){var pc=S.container;while(pc){if(chain.indexOf(pc)<0)chain.push(pc);pc=pc.parentElement;}}"
            + "if(S.video){var pv2=S.video;while(pv2){if(chain.indexOf(pv2)<0)chain.push(pv2);pv2=pv2.parentElement;}}"
            + "var vs2=document.querySelectorAll('video');"
            + "for(var q=0;q<vs2.length;q++){var pv=vs2[q];"
            + "while(pv){if(chain.indexOf(pv)<0)chain.push(pv);pv=pv.parentElement;}}"
            + "var all=document.querySelectorAll('body *');"
            + "for(var i=0;i<all.length;i++){var el=all[i];"
            + "if(chain.indexOf(el)>=0||(S.video&&(el===S.video||S.video.contains(el))))continue;"
            + "var st;try{st=getComputedStyle(el);}catch(e){continue;}"
            + "var r=el.getBoundingClientRect();"
            + "var isFa=(st.position==='fixed'||st.position==='absolute');"
            + "var big=r.width*r.height>vw*vh*0.02;"   // v2.1.30：5%→2%（logo/分类Tab 小元素也藏）
            + "if(!isFa&&!big)continue;"
            + "if(r.width<2||r.height<2)continue;"
            + "try{el.style.setProperty('visibility','hidden','important');}catch(e){}}}"
            // 第二轮修正：意外暂停自动恢复（keepAlive）——页面/系统/焦点变化导致的
            // 被动暂停，在无用户操作 2s 后自动续播；用户主动暂停（按键/点击在 2s 内）不干扰
            + "var lastUserAct=0;"
            + "['keydown','pointerdown','touchstart','click'].forEach(function(ev){"
            + "document.addEventListener(ev,function(){lastUserAct=Date.now();},true);});"
            + "function keepAlive(){if(S.suspended)return;var v=S.video||mainVideo();if(!v)return;"
            + "try{if(v.paused&&!v.ended&&!v.seeking&&v.readyState>=3"
            + "&&S.playedOnce&&Date.now()-lastUserAct>2000){"
            + "v.play().catch(function(){});}}catch(e){}}"
            // v2.1.91：suspended 挂起态（Java 层_suspendLive 置位）——首页离开前台/切
            //            浏览模式时置位：暂停全部 video 且 keepAlive 不再自动续播
            //            （根因：keepAlive 心跳在页面外仍运行，用户按键不在 WebView 内
            //            lastUserAct 恒不刷新，主动暂停 2s 后必被拉起 → 双声音无法暂停）
            + "function __suspendAll(){try{var vs=document.querySelectorAll('video');"
            + "for(var i=0;i<vs.length;i++){try{if(!vs[i].paused)vs[i].pause();}catch(e){}}}catch(e){}}"
            + "function suspendLive(){S.suspended=true;__suspendAll();}"
            + "function resumeLive(){if(!S.suspended)return;S.suspended=false;"
            + "try{var v=S.video||mainVideo();if(v&&!v.ended)try{v.play().catch(function(){});}catch(e){}}catch(e){}}"
            // 2s 心跳：自纠 + 保活（挂起态：周期性摁停新 video——对抗切台 SPA 重建
            // video 自动播放，把挂起期漏音窗口压到亚秒级；不 pin 不续播）
            + "function beat(){if(S.suspended){__suspendAll();return;}"
            + "if(!S.paused){pin();if(S.video)cleanOverlays();}keepAlive();}"
            + "function firePop(){try{window.dispatchEvent(new PopStateEvent('popstate'));}"
            + "catch(e){try{var ev=document.createEvent('Event');ev.initEvent('popstate',false,false);"
            + "window.dispatchEvent(ev);}catch(e2){}}}"
            // SPA 换台：跳走→380ms→跳回；期间暂停样式1.2s后自动恢复
            + "function switchTo(pid){S.paused=true;S.fsClicked=0;"
            + "try{history.pushState(null,'','/tv/');firePop();"
            + "setTimeout(function(){history.pushState(null,'','/tv/home?pid='+pid);firePop();},380);}"
            + "catch(e){location.href='/tv/home?pid='+pid;}"
            + "setTimeout(function(){S.paused=false;},1200);}"
            // ── v2.1.33（老洪拍板）：模拟点击页面自己的"全屏"按钮（老洪实测手动点击
            //    有效，铺满靠页面全屏逻辑）；撤罩确认播放后由 Java 侧调用，切台重置 ──
            + "function clickFullscreen(){try{"
            + "if(S.fsClicked)return;var v=S.video||mainVideo();if(!v)return;"
            + "var els=document.querySelectorAll('[class*=fullscreen],[class*=Fullscreen]');"
            + "for(var i=0;i<els.length;i++){var e=els[i];var r=e.getBoundingClientRect();"
            + "if(r.width>4&&r.width<160&&r.height>4&&r.height<160){e.click();S.fsClicked=1;return;}}"
            + "var vr=v.getBoundingClientRect();var best=null,bx=-1;"
            + "var btns=document.querySelectorAll('div,span,svg,button');"
            + "for(var j=0;j<btns.length;j++){var b=btns[j];var br=b.getBoundingClientRect();"
            + "if(br.width>=6&&br.width<=90&&br.height>=6&&br.height<=90"
            + "&&br.bottom>vr.bottom-160&&br.bottom<vr.bottom+80"
            + "&&br.right>vr.right-280&&br.right<=vr.right+40){"
            + "if(br.right>bx){bx=br.right;best=b;}}}"
            + "if(best){best.click();S.fsClicked=1;}}catch(e){}}"
            + "window.__yspMini={rebind:function(){pin();},switchTo:switchTo,clickFullscreen:clickFullscreen,"
            + "suspend:function(){suspendLive();},resumePlay:function(){resumeLive();}};"
            + "S.timer=setInterval(beat,2000);"
            + "pin();"
            // v2.1.40：MutationObserver 加速重钉——SPA 切台/页面重渲染重建 video 后
            // 不等 2s 心跳，DOM 变化 100ms 节流立即 pin+清浮层（配合 Java 撤罩加
            // “已钉”确认，切台全程遮罩盖住画面就位才撤——老洪“切台穿帮”根治）；
            // contain 平铺：老洪实测铺满但“比例不对”（cover 在方屏左右各裁 22%，
            // 台标没了）→ 改 contain 保 16:9 不裁不变形（方屏上下黑边，
            // 16:9 电视屏正好满屏无黑边，自适应）
            // v2.1.94 修复：恢复切台静默（if(S.paused)return，原版行为）——2.1.91
            // 误改为 !S.suspended 放开窗口：切台中 mo 提前跑 pin，旧 video 还在播时
            // S.video 指旧节点，新建 video 尚 paused 被 pin 循环误 visibility:hidden，
            // 之后它开播（有声）但无人恢复可见性 → 切台有声无图真凶。
            // 挂起态只摁停新 video（不 pin，防同样误藏）；正常态照常加速重钉。
            + "try{var mo=new MutationObserver(function(){"
            + "if(S.paused)return;"
            + "if(S.suspended){if(!S.moT)S.moT=setTimeout(function(){S.moT=null;__suspendAll();},100);return;}"
            + "if(S.moT)return;"
            + "S.moT=setTimeout(function(){S.moT=null;pin();if(S.video)cleanOverlays();},100);});"
            + "mo.observe(document.body,{childList:true,subtree:true});}catch(e){}"
            // v2.1.42：诊断浮标已移除（定位使命完成：js1+fixed+contain 三连验收通过）
            + "return 'ok';"
            + "})()";
        // v2.1.34：注入双通道（evaluateJavascript 优先 + loadUrl 兑底——部分 ROM 对
        // evaluateJavascript 静默失败；同一脚本执行两次幂等无害）+ 结果回传诊断
        view.evaluateJavascript(js, new ValueCallback<String>() {
            @Override public void onReceiveValue(String value) {
                android.util.Log.d("YspHome", "注入结果: " + value);
            }
        });
        try { view.loadUrl("javascript:" + js); } catch (Throwable ignored) {}
    }

    // ───────────────────────── 原生频道列表（48 台） ─────────────────────────

    /** 切台回调 */
    public interface OnChannelSwitch {
        /**
         * v2.1.104：参数语义按模式区分——央视频模式 pid/name；自定义直播模式
         * 第一参传频道下标字符串（"0","1"…），第二参为频道名（HomeActivity 侧自行解析）。
         */
        void onSwitch(String pid, String name);
    }

    /**
     * 在布局的 ListView 上构建 48 台原生频道列表。
     * 选中台青色高亮；方向键焦点移动；OK/点击触发 onSwitch；
     * 焦点视觉用代码 StateListDrawable（零资源文件依赖）。
     * 第二轮修正（老洪反馈）：屏幕/触屏点击——ListView 的 onItemClick 机制在
     * 部分 TV 触屏上不触发，改为行级 View.OnClickListener 直点（双保险）；
     * 行高同步加大（触屏好点）。
     *
     * v2.1.104：新增动态频道表重载——自定义直播模式传入直播组频道
     * （{下标, 频道名}）；原 48 台签名保留（内部委托 CHANNELS 静态表）。
     */
    public static ListView buildChannelList(final Activity activity, final ListView listView,
                                            int selectedIdx, final OnChannelSwitch cb) {
        return buildChannelList(activity, listView, selectedIdx, CHANNELS, cb);
    }

    /** 动态频道表版（channels=[n][2]：[i][0]=标识 [i][1]=显示名；滚动拦截同步参数化） */
    public static ListView buildChannelList(final Activity activity, final ListView listView,
                                            int selectedIdx, final String[][] channels, final OnChannelSwitch cb) {
        final int[] sel = {selectedIdx < 0 || selectedIdx >= channels.length ? 0 : selectedIdx};

        final BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return channels.length; }
            @Override public Object getItem(int position) { return channels[position][1]; }
            @Override public long getItemId(int position) { return position; }
            // v2.1.153：stableIds——换台 notifyDataSetChanged 重绑时保持行号↔View
            // 绑定不变；5.x 不稳定 ID 重绑会把持焦 View 洗到别的频道行，配合滚动中断
            // 把布局压成 1px 行、焦点彻底卡死（老洪实案：白底CCTV4+黄框CCTV6不动）
            @Override public boolean hasStableIds() { return true; }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                final int pos = position;
                TextView tv;
                if (convertView instanceof TextView) {
                    tv = (TextView) convertView;
                } else {
                    tv = new TextView(activity);
                    tv.setTextSize(18);   // v2.1.62：频道字放大（老洪需求）
                    int padH = (int) (16 * activity.getResources().getDisplayMetrics().density);
                    int padV = (int) (10 * activity.getResources().getDisplayMetrics().density);
                    tv.setPadding(padH, padV, padH, padV);   // 行高加大：触屏点击区域≥54dp
                    tv.setGravity(Gravity.CENTER_VERTICAL);
                    tv.setSingleLine();
                    tv.setFocusable(true);
                    // v2.1.126：行可触摸聚焦（设备进过触屏模式后 false 的行不可持焦）
                    tv.setFocusableInTouchMode(true);
                }
                boolean current = (position == sel[0]);
                // v2.1.164：文本去掉"▶"标记（换台轻刷零 setText，▶ 无处安放）；
                // 当前台=白底胶囊+黑字双重标识（粗体/▶均取消——setTypeface/setText 都
                // requestLayout，5.1 上必触发 ListView.layoutChildren 焦点恢复扫回首行）
                tv.setText(String.format("%02d  %s", position + 1, channels[position][1]));
                applyRowStyleLight(tv, current);
                tv.setClickable(true);
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        // listView.getAdapter()：点击发生在 setAdapter 之后，返回同一实例
                        selectChannelRow(pos, sel, (BaseAdapter) listView.getAdapter(), listView, channels, cb);
                    }
                });
                // v2.1.151：焦点移动即换台（TV 标准行为，对齐直播页 LivePlayActivity）——
                // 老洪 TCL 实案：上下键焦点在行间移动但大窗不换台（原只挂 click 需按 OK 才切）。
                // v2.1.164：换台改轻刷新——只改背景/字色（applyRowStyleLight，零 requestLayout。
                // 栈实锤：5.1 ListView.layoutChildren 在 relayout 中会把焦点恢复给可视首行，
                // setText/setTypeface/notifyDataSetChanged 均触发该 relayout → 焦点乒乓/崩溃）。
                // v2.1.167：残留白底修复——164 的 post 只重刷 prev/pos 两行且被"sel!=pos 跳过"，
                // 快速连按时中间行的当台白底永不重刷（真机截图实锤连续4行白底）；
                // 改为全可视区按最新 sel 重刷（≤8行，恒保证白底只有当台一行），
                // 换台仍只认最终焦点（防抖保留）。
                tv.setOnFocusChangeListener((v, hasFocus) -> {
                    if (!hasFocus || pos == sel[0]) return;
                    sel[0] = pos;
                    v.post(() -> {
                        restyleAllVisible(listView);          // 全区重刷：清掉一切旧当台白底
                        if (sel[0] != pos) return;            // 换台只认最终焦点
                        if (cb != null) cb.onSwitch(channels[pos][0], channels[pos][1]);
                    });
                    // v2.1.164：50ms sel 权威补焦——5.1 若因任何 relayout 把焦点扫走
                    // （layoutChildren:1623 焦点恢复给可视首行），钉回 sel 行；sel 若
                    // 已被后续焦点事件更新则以最新为准。补焦触发 OnFocusChange 时
                    // pos==sel 幂等 return，无换台副作用。
                    v.postDelayed(() -> {
                        try {
                            View c = listView.getChildAt(sel[0] - listView.getFirstVisiblePosition());
                            if (c != null && !c.hasFocus()) c.requestFocus();
                        } catch (Throwable ignored) { }
                    }, 50);
                });
                return tv;
            }

            /** v2.1.164：轻量行样式（背景三态/字色，无 setText/无 setTypeface）——零
              * requestLayout：5.1 TextView.setTypeface 与 setText 均 requestLayout，
              * 换台刷样式必触发 ListView.layoutChildren:1623 焦点恢复（扫回可视首行，
              * 行1↔行2 无限乒乓换台白按，调用栈实锤）。当前台视觉=白底胶囊+黑字
              * 双重标识（粗体/▶取消）；纯色 GradientDrawable 互切不触发 requestLayout
              * （minimum/opacity 均相同）。 */
            private void applyRowStyleLight(TextView tv, boolean current) {
                float density = activity.getResources().getDisplayMetrics().density;
                float corner = 12f * density;
                int strokePx = (int) (2.5f * density);
                GradientDrawable focused = new GradientDrawable();
                focused.setColor(0xCCFFC680);
                focused.setCornerRadius(corner);
                focused.setStroke(strokePx, 0xF2FFC680);
                GradientDrawable normalGd = new GradientDrawable();
                normalGd.setColor(0x1AFFFFFF);
                normalGd.setCornerRadius(corner);
                GradientDrawable selectedGd = new GradientDrawable();
                selectedGd.setColor(0xF2FFFFFF);
                selectedGd.setCornerRadius(corner);
                StateListDrawable bg = new StateListDrawable();
                bg.addState(new int[]{android.R.attr.state_focused}, focused);
                bg.addState(new int[]{}, current ? selectedGd : normalGd);
                tv.setBackgroundDrawable(bg);
                tv.setTextColor(new android.content.res.ColorStateList(
                        new int[][]{ {android.R.attr.state_focused}, {} },
                        new int[]{ 0xFF181322, current ? 0xFF181322 : 0xFFE8E8E8 }));
            }

            /** v2.1.167：全可视区按最新 sel 重刷（≤8行）——不管中间发生过多少次防抖跳过，
              * 白底（当台选中断）恒只有当前台一行；纯背景互切零 relayout。 */
            private void restyleAllVisible(ListView lv) {
                try {
                    int first = lv.getFirstVisiblePosition();
                    for (int i = 0; i < lv.getChildCount(); i++) {
                        View c = lv.getChildAt(i);
                        if (c instanceof TextView) {
                            applyRowStyleLight((TextView) c, first + i == sel[0]);
                        }
                    }
                } catch (Throwable ignored) { }
            }
        };
        listView.setAdapter(adapter);
        // v2.1.164：sel 数组挂 tag——焦点换台轻路径只改 sel[0] 不动 ListView 的
        // selected（getSelectedItemPosition 恒为初始值），大窗按右要回"当前台行"
        // 必须从 tag 读真实 sel（HomeActivity.focusHomeChannelRow 消费）
        listView.setTag(sel);
        listView.setSelection(sel[0]);
        listView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        listView.setCacheColorHint(Color.TRANSPARENT);
        // v2.1.126：容器不可聚焦——焦点只能落在频道行上（原来容器持焦，按方向键
        // 移动的是 selection 而非焦点，视觉无任何反馈——老洪"选择框没搞对"根因）
        listView.setFocusable(false);
        listView.setFocusableInTouchMode(false);

        // 兜底：保留 ListView onItemClick（行 OnClickListener 拦截后不触发，双保险无害）
        listView.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view,
                                    int position, long id) {
                selectChannelRow(position, sel, adapter, listView, channels, cb);
            }
        });

        // v2.1.103：TV 遥控器焦点滚动（老洪实案：频道列表往下翻翻不到最后）。
        // 纯 ListView 焦点模式下按 DOWN，框架全局焦点搜索找不到未 attach 的下一行，
        // 直接把焦点甩给列表下方的推荐栏/宫格，列表永远滚不下去。处理：焦点已在
        // 可视区边缘且同侧还有未显示行时拦截方向键——目标行滚入可视区并落焦
        // （单行步进，与原生 arrowScroll 观感对齐）；到列表真实边缘后不再拦截，
        // 焦点可正常移出到推荐栏。
        listView.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                // v2.1.126：行内按左→焦点回大窗（列表在右栏，左=回主区播放窗）
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    try {
                        View pb = activity.findViewById(com.github.tvbox.osc.R.id.yspPlayBox);
                        if (pb != null && pb.requestFocus()) return true;
                    } catch (Throwable ignored) {
                    }
                    return false;
                }
                if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN && keyCode != KeyEvent.KEYCODE_DPAD_UP) return false;
                View focused = listView.getFocusedChild();
                if (focused == null) return false;
                int pos = listView.getPositionForView(focused);
                if (pos == AdapterView.INVALID_POSITION) return false;
                // v2.1.125：全量接管 DOWN/UP（老洪真机反馈"频道列表遥控器操作不下来"）——
                // 旧版只在可视区边缘拦截，中段全靠框架 focusSearch，实机焦点常被下方
                // 推荐栏/磁贴抢走（列表永远滚不下去）；改为列表内一律自管逐行步进+
                // 滚动落焦，仅到列表真实首/末行才放行焦点外流（DOWN 出去推荐栏/UP 回 hero）。
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (pos + 1 < channels.length) {
                        scrollFocusRow(listView, pos + 1);
                        return true;
                    }
                } else {
                    if (pos - 1 >= 0) {
                        scrollFocusRow(listView, pos - 1);
                        return true;
                    }
                }
                return false;
            }
        });
        return listView;
    }

    /** v2.1.103：目标行落焦。v2.1.155：目标行已 attach 直接落焦。
      * v2.1.166（老洪设计）：焦点居中滚动——目标行已 attach 且位于列表"中间带"
      * （可视高中部 1/3）直接落焦不动布局；否则 setSelectionFromTop 把目标行
      * 滚到列表垂直正中（如 7 台居中，456 在前 8/9/10 在后），数据头尾由
      * 5.1 自动钳制到顶/底。落焦 post 一帧 + 50ms 双兜底（relayout 后焦点
      * 若被扫走钉回目标行）。 */
    private static void scrollFocusRow(final ListView listView, final int target) {
        final int h = listView.getHeight();
        // 估算行高：取首个子 View（列表必有行）；拿不到按 90px 兜底
        int rowH = 90;
        if (listView.getChildCount() > 0 && listView.getChildAt(0) != null) {
            rowH = listView.getChildAt(0).getHeight();
        }
        View attached = listView.getChildAt(target - listView.getFirstVisiblePosition());
        if (attached != null) {
            int top = attached.getTop();
            int center = top + rowH / 2;
            // 中间带（中部 1/3）：直接落焦不滚动，避免每次按键都滚一下的晃动
            if (center > h / 3 && center < h * 2 / 3) {
                attached.requestFocus();
                return;
            }
        }
        // 居中滚动：目标行顶边 = 列表高/2 - 行高/2；数据头尾 5.1 自动钳制
        try {
            listView.setSelectionFromTop(target, Math.max(0, (h - rowH) / 2));
        } catch (Throwable ignored) {
            listView.setSelection(target);
        }
        listView.post(() -> {
            View c = listView.getChildAt(target - listView.getFirstVisiblePosition());
            if (c != null) c.requestFocus();
        });
        listView.postDelayed(() -> {
            View c = listView.getChildAt(target - listView.getFirstVisiblePosition());
            if (c != null && !c.hasFocus()) c.requestFocus();
        }, 50);
    }

    /** v2.1.126：公开落焦入口——HomeActivity 大窗按右时把焦点钉到指定频道行 */
    public static void focusChannelRow(ListView listView, int target) {
        scrollFocusRow(listView, target);
    }

    /** 选中并切台（行点击与 onItemClick 共用）：高亮记忆选中台 + 滚动跟随 + 回调 */
    private static void selectChannelRow(int position, int[] sel, BaseAdapter adapter,
                                          ListView listView, String[][] channels, OnChannelSwitch cb) {
        if (channels == null || position < 0 || position >= channels.length) return;
        sel[0] = position;
        adapter.notifyDataSetChanged();
        listView.setSelection(position);
        if (cb != null) cb.onSwitch(channels[position][0], channels[position][1]);
    }
}
