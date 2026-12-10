package com.github.tvbox.osc.ui.activity;

import android.Manifest;
import android.content.Context;
import android.text.TextUtils;
import android.animation.Animator;
import android.animation.AnimatorSet;
import android.animation.IntEvaluator;
import android.animation.ObjectAnimator;
import android.annotation.SuppressLint;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.BounceInterpolator;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.graphics.Typeface;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ListView;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager.widget.ViewPager;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.api.IptvData;
import com.github.tvbox.osc.api.IptvEpg;
import com.github.tvbox.osc.api.SiteLock;
import com.github.tvbox.osc.api.SourceDiscover;
import com.github.tvbox.osc.api.YspApi;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.AppInfo;
import com.github.tvbox.osc.bean.LiveChannelGroup;
import com.github.tvbox.osc.bean.LiveChannelItem;
import com.github.tvbox.osc.bean.LivePlayerManager;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.adapter.HomePageAdapter;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.adapter.SortAdapter;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.dialog.TipDialog;
import com.github.tvbox.osc.ui.fragment.GridFragment;
import com.github.tvbox.osc.ui.fragment.UserFragment;
import com.github.tvbox.osc.ui.tv.widget.DefaultTransformer;
import com.github.tvbox.osc.ui.tv.widget.FixedSpeedScroller;
import com.github.tvbox.osc.ui.tv.widget.NoScrollViewPager;
import com.github.tvbox.osc.ui.tv.widget.ViewObj;
import com.github.tvbox.osc.util.AppManager;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HawkUtils;
import com.github.tvbox.osc.util.ImgUtil;
import com.github.tvbox.osc.util.JavaUtil;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.LunarUtil;     // v2.1.120 halo 移植：农历推算
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.SystemIntents; // v2.1.120 halo 移植：电视系统页 OEM Intent 链
import com.github.tvbox.osc.util.UA;
import com.github.tvbox.osc.util.Cities;        // v2.1.167 天气城市选择：内置全国城市表
import com.github.tvbox.osc.util.Weather;       // v2.1.120 halo 移植：天气（Open-Meteo 免 key）
import com.github.tvbox.osc.util.live.TxtSubscribe;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import xyz.doikki.videoplayer.player.VideoView;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

import me.jessyan.autosize.utils.AutoSizeUtils;
import kotlin.Pair;
import org.json.JSONArray;
import org.json.JSONObject;

public class HomeActivity extends BaseActivity {

    // takagen99: Added to allow read string
    private static Resources res;

    private View currentView;
    // v2.1.122：topLayout/tvName/tvMenu 已随顶栏删除（老洪“最顶一行去掉”），
    // v2.1.122：tvFind 搜索钮迁入 hero 玻璃钮组（原顶栏）；tvSourceSwitch 声明见下方原位

    private ImageView tvFind;
    // v2.1.122 补回：contentLayout 字段声明（第一轮 Edit 宽松匹配误吞，javac 找不到符号实锤）
    private LinearLayout contentLayout;

    // v2.1.119：hero 大号细字时钟（设计稿 .hero：132px 细字大钟+日期小字）
    private TextView tvHeroClock;
    private TextView tvHeroDate;
    // ─── v2.1.120 halo 移植：横向 hero（农历/天气/右上玻璃钮）+ 壁纸循环 ───
    private TextView tvHeroLunar;
    private ImageView ivWeatherIcon;
    private TextView tvWeatherText;
    private LinearLayout weatherRow;
    private ImageButton btnGlassSource;
    private ImageButton btnGlassNetwork;
    private ImageButton btnGlassWall;
    private ImageButton btnGlassTvSet;
    private View homeRoot;
    /** 天气监听：Worker 刷到读数后回调重渲染（Weather 已保证主线程回调） */
    private final Weather.Listener mWeatherRender = new Weather.Listener() {
        @Override
        public void onWeatherChanged() {
            renderWeather();
        }
    };
    private View tvSourceSwitch;   // v2.1.126：徽章升级 logo+文字组合容器（原 TextView）
    private TvRecyclerView mGridView;
    private NoScrollViewPager mViewPager;
    private SourceViewModel sourceViewModel;
    private SortAdapter sortAdapter;
    private HomePageAdapter pageAdapter;
    private final List<BaseLazyFragment> fragments = new ArrayList<>();
    private boolean isDownOrUp = false;
    private boolean sortChange = false;
    private int currentSelected = 0;
    private int sortFocused = 0;
    public View sortFocusView = null;
    private final Handler mHandler = new Handler();
    private long mExitTime = 0;

    // ─── v2.1.46（老洪拍板）：小窗复原回 v2.1.42 WebView 版——v2.1.43/44 原生
    // 播放路线（隐藏抓流+MyVideoView）真机黑屏有声，方向错误全撤 
    // （YspLiveActivity/YspLiveHelper/小窗原生化逻辑）保留在工程中未删可再启；
    // v2.1.70（老洪拍板）：直播/首页相关改动整体回溯，首页回央视频 WebView 原状 ───
    private android.widget.FrameLayout mYspMask;
    private TextView mYspMaskSub;
    private TextView mYspMaskStage;
    private WebView mYspWeb;
    /** 切台前视频流地址（v2.1.30：撤罩双确认——src 变了且真在播才撤，防切台瞬间旧画面露出）；
     *  ""（空串）特殊值=切台中，src 还没抓回，一律不撤罩 */
    private String mYspPreSrc = null;
    /** v2.1.95：切台时刻（elapsedRealtime，0=非切台）——撤罩时间下限/超时兑底用；
     *  快速连切守卫由时间戳重置天然覆盖（原 mYspSwitchStamp 无任何用途已删） */
    private volatile long mYspSwitchAt = 0L;
    // v2.1.91：首页直播挂起态（双声音修复）——离开首页/切浏览模式时置 true，
    // JS 心跳 keepAlive 不再自动续播；回到直播模式复位。onPause 前视频后台续播
    // 且无法暂停的根因：用户按键在原生层，WebView 内 lastUserAct 恒不刷新，
    // keepAlive 每次被动暂停 2s 后必然 v.play() 拉起。
    private volatile boolean mYspLiveSuspended = false;

    // ─── v2.1.104：首页大窗自定义直播（老洪需求：左侧直播框可自选"央视频/自有直播频道"，
    //     LIVE_ENTRY_MODE=1 时大窗播自有直播源、右侧频道列表联动切台，与"全部›"互通 LivePlayActivity ───
    private boolean mHomeLiveMode = false;                 // init 定格的运行模式（onResume 检测设置变化 recreate）
    private VideoView mHomeLiveView;                        // 大窗原生播放器（yspLiveView，与 WebView 互斥）
    private final LivePlayerManager mHomeLivePlayerManager = new LivePlayerManager();
    private List<LiveChannelGroup> mHomeLiveGroups;         // 全部直播组（applyHomeLiveGroups 填充）
    private List<LiveChannelItem> mHomeChannels;            // 当前组频道（右侧列表数据源+切台列表）
    private int mHomeLiveGrpIdx = 0;                        // 当前组下标
    private int mHomeLiveIdx = -1;                          // 当前播放频道下标（-1 未播）
    private int mHomeLiveErrCount = 0;                      // STATE_ERROR 自动重连计数（上限 3，YspLiveActivity 同款）
    private boolean mHomeRecreating = false;                // v2.1.106：recreate 重建中（onDestroy 据此跳过 appExit 杀进程）
    private int mHomeLiveRescueTried = 0;                   // v2.1.106：直播源兜底换源计数（上限 5，LivePlayActivity 同款）
    // ─── v2.1.140：统一直播口（LIVE_ENTRY_MODE 0/1/2）───
    private int mHomeEntryMode = 1;                         // init 定格：0=央视频WebView 1=电视直播 2=IPTV
    private boolean mHomeIptvMode = false;                   // true=首页大窗播 IPTV（福建电信81台，IptvData 共享）
    private int mHomeIptvExoFails = 0;                      // IPTV 预览 EXO 连败计数（3 败降 ijk，IptvLiveActivity 同款）
    private boolean mHomeIptvDegraded = false;              // IPTV 预览引擎粘性降级标记
    private int mHomeIptvErrCount = 0;                      // 降级后断流重连计数（上限 3）

    /** Java 独立播放探测：遮罩期间每 700ms 查 video 真在播才撤罩（不依赖 JS bridge） */
    private final Runnable mYspProbeRun = new Runnable() {
        @Override public void run() {
            if (mYspWeb == null || mYspMask == null) return;
            final boolean masked = mYspMask.getVisibility() == View.VISIBLE;
            try {
                mYspWeb.evaluateJavascript(HomeYspPatch.JS_VIDEO_STATE_AND_SRC,
                        new android.webkit.ValueCallback<String>() {
                            @Override public void onReceiveValue(String value) {
                                if (value == null || value.length() < 2 || "null".equals(value)) return;
                                String v = value;
                                if (v.endsWith("\"")) v = v.substring(0, v.length() - 1);
                                if (v.startsWith("\"")) v = v.substring(1);
                                String state;
                                String src;
                                boolean jsOn = false;   // v2.1.95：注入脚本存活（js1）
                                boolean pinned = false; // v2.1.95：主视频已钉（p1）
                                int p1 = v.indexOf('|');
                                if (p1 > 0) {
                                    state = v.substring(0, p1);
                                    int p2 = v.indexOf('|', p1 + 1);
                                    if (p2 > p1) {
                                        src = v.substring(p1 + 1, p2);
                                        // 五段 state|src|jsN|vWxH|pN——pN/jsN 从尾部取，防 src 含'|'错位
                                        int bar5 = v.lastIndexOf('|');
                                        if (bar5 > p2) {
                                            pinned = "p1".equals(v.substring(bar5 + 1));
                                            int bar4 = v.lastIndexOf('|', bar5 - 1);
                                            if (bar4 > p2) {
                                                jsOn = v.substring(p2 + 1, bar4).startsWith("js1");
                                            }
                                        }
                                    } else {
                                        src = "";
                                    }
                                } else {
                                    state = v;
                                    src = "";
                                }
                                if (!masked) return;   // 遮罩已撤：不做撤罩逻辑
                                boolean playing = state.startsWith("1");
                                if (mYspPreSrc == null) {
                                    if (playing) {
                                        mYspMask.setVisibility(View.GONE);
                                        yspClickFullscreen();
                                    }
                                } else if (mYspPreSrc.isEmpty()) {
                                    // v2.1.95 修复“切台有声无图”真凶：原“一律不撤”死锁——
                                    // mYspPreSrc 置空串后全工程无任何回写路径，遮罩永不撤
                                    // （黑遮罩+新频道声音在播=有声无图）。v2.1.41 改整页刷新后
                                    // “src 变了才撤”已无意义（旧页面必销毁，无旧流残影），
                                    // 改为三确认+时间：新流在播+注入存活+已钉+切台≥2s
                                    // （2s 下限防切台瞬间旧页面残影误撤闪旧画面）；
                                    // 12s 超时兑底强撤（在播但确认集不齐，宁见画面不卡黑屏）。
                                    long sw = mYspSwitchAt;
                                    long now = android.os.SystemClock.elapsedRealtime();
                                    if (sw > 0 && playing && jsOn && pinned && now - sw >= 2000) {
                                        mYspMask.setVisibility(View.GONE);
                                        mYspSwitchAt = 0L;
                                        yspClickFullscreen();
                                    } else if (sw > 0 && playing && now - sw >= 12000) {
                                        mYspMask.setVisibility(View.GONE);
                                        mYspSwitchAt = 0L;
                                        yspClickFullscreen();
                                    }
                                } else {
                                    boolean srcChanged = !mYspPreSrc.equals(src);
                                    if (playing && srcChanged) {
                                        mYspMask.setVisibility(View.GONE);
                                        yspClickFullscreen();
                                    }
                                }
                            }
                        });
            } catch (Throwable ignored) {}
            if (masked) mHandler.postDelayed(this, 700);
        }
    };

    /** 起播确认后模拟点击页面自己的"全屏"按钮（铺满靠页面自己的全屏逻辑） */
    private void yspClickFullscreen() {
        mHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (mYspWeb != null && !isFinishing() && !isDestroyed()) {
                    try {
                        mYspWeb.evaluateJavascript(
                                "window.__yspMini&&__yspMini.clickFullscreen()", null);
                    } catch (Throwable ignored) {}
                }
            }
        }, 800);
    }
    private final Runnable mRunnable = new Runnable() {
        @SuppressLint({"DefaultLocale", "SetTextI18n"})
        @Override
        public void run() {
            Date date = new Date();
            // v2.1.121：顶栏 tvDate 已移除（与 hero 大钟/日期重复，老洪真机反馈）
            // v2.1.119：hero 大号细字时钟刷新（HH:mm + M月d日 星期X）
            try {
                if (tvHeroClock != null) {
                    @SuppressLint("SimpleDateFormat")
                    SimpleDateFormat heroClockFormat = new SimpleDateFormat("HH:mm");
                    tvHeroClock.setText(heroClockFormat.format(date));
                }
                if (tvHeroDate != null) {
                    @SuppressLint("SimpleDateFormat")
                    SimpleDateFormat heroDateFormat = new SimpleDateFormat("M月d日 EEEE");
                    tvHeroDate.setText(heroDateFormat.format(date));
                }
                // v2.1.120 halo 移植：农历（本地纯计算，每秒重算无感；v2.1.121 问候语行已移除）
                if (tvHeroLunar != null) {
                    String lunarText = LunarUtil.text(Calendar.getInstance());
                    tvHeroLunar.setText(lunarText == null ? "" : lunarText);
                }
            } catch (Throwable ignored) {
            }
            mHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_home;
    }

    boolean useCacheConfig = false;

    @Override
    protected void init() {
        App.trace("Home.init开始");
        // takagen99: Added to allow read string
        res = getResources();

        EventBus.getDefault().register(this);
        ControlManager.get().startServer();
        App.startWebserver();
        initView();
        App.trace("Home.initView完成");
        initViewModel();
        App.trace("Home.initViewModel完成");
        // v2.1.120 halo 移植：天气引擎+玻璃钮接线+壁纸还原
        initHaloChrome();
        App.trace("Home.initHaloChrome完成");
        // 非凡TV v2.1.23：首页布局修正（隔壁AI交付）——左60%播放窗+右40%原生48台列表+底部宫格
        yspHomeLayout = findViewById(R.id.yspHomeLayout);
        // v2.1.160：全局焦点防盗链——ViewTreeObserver 监听整页（v2.1.161 简化）：
        // 焦点在普通控件间移动时记 mLastGoodFocus；被偷（置空或落入播放器及其后代
        // RenderView）post 夺回；另外 onResume 挂 2.5s 周期兑底（本监听 + 周期双保险）。
        try {
            yspHomeLayout.getViewTreeObserver().addOnGlobalFocusChangeListener(
                    (oldFocus, newFocus) -> {
                        try {
                            // v2.1.162诊断探针：焦点变化全记录（诊断完删除）
                            App.trace("Home.焦点变化 old=" + (oldFocus == null ? "null" : oldFocus.getClass().getSimpleName() + "#" + Integer.toHexString(System.identityHashCode(oldFocus)))
                                    + " new=" + (newFocus == null ? "null" : newFocus.getClass().getSimpleName() + "#" + Integer.toHexString(System.identityHashCode(newFocus))));
                            if (isPlayerSteal(newFocus)) {
                                yspHomeLayout.post(() -> checkFocusRecover());
                            } else {
                                mLastGoodFocus = newFocus;
                            }
                        } catch (Throwable ignored) { }
                    });
        } catch (Throwable ignored) { }
        findViewById(R.id.yspManageApps).setOnClickListener(v -> showManageAppsDialog());
        initAppsGrid();
        // ── 播放窗（v2.1.46 央视频 WebView 版）+ 原生频道列表（HomeYspPatch 零依赖工具类） ──
        // v2.1.70：整体回溯到 v2.1.67 原状（老洪拍板）
        // v2.1.104：直播入口升级为大窗内容自定义（老洪澄清需求：设置控制的是首页左侧直播框
        // 本身）——0=央视频 WebView（默认，原状）；1=自有直播源原生播放器（大窗直接播，
        // 右侧频道列表联动切台，"全部›"进 LivePlayActivity）──
        // v2.1.140：三选直播口——0=央视频WebView 1=电视直播(源) 2=IPTV(福建电信，默认)
        mHomeEntryMode = Hawk.get(HawkConfig.LIVE_ENTRY_MODE, 2);
        mHomeLiveMode = mHomeEntryMode != 0;   // 原生大窗模式（1/2）；0=央视频 WebView
        mHomeIptvMode = mHomeEntryMode == 2;
        final WebView yspWeb = findViewById(R.id.ysp_webview);
        mYspWeb = yspWeb;
        mYspMask = findViewById(R.id.yspMask);
        mYspMaskSub = findViewById(R.id.yspMaskSub);
        mYspMaskStage = findViewById(R.id.yspMaskStage);
        // v2.1.167：角标自定义（老洪）——渲染 Hawk 记忆（空串=隐藏），点击弹设置框
        applyLiveBadge();
        TextView badge = findViewById(R.id.yspLiveBadge);
        if (badge != null) {
            badge.setOnClickListener(v -> showLiveBadgeSetting());
        }
        if (mHomeLiveMode) {
            // 直播模式：WebView 隐藏不加载（省流量），大窗换 yspLiveView；
            // 频道列表等直播组就绪后动态构建（applyHomeLiveGroups）
            yspWeb.setVisibility(View.GONE);
            mHomeLiveView = findViewById(R.id.yspLiveView);
            mHomeLiveView.setVisibility(View.VISIBLE);
            // v2.1.159：播放器禁聚焦——doikki VideoView 起播会 requestFocus 抢焦（且
            // uiautomator 不可见，表现为“界面无焦点”），晚于焦点守卫 4s 复查就偷走，
            // 用户首个按键被框架甩给最左 tab（实案：盲按 RIGHT+OK 进了影视浏览模式）。
            // 大窗焦点由 yspPlayBox 自身承担，播放器无需焦点。
            mHomeLiveView.setFocusable(false);
            mHomeLiveView.setFocusableInTouchMode(false);
            setupHomeLivePlayer();
            // v2.1.140：IPTV 模式走 assets 本地表（零等待秒开，不依赖 ApiConfig）；1 模式走直播源两段式
            if (mHomeIptvMode) initHomeLiveIptvData(); else initHomeLiveData();
        } else {
            // v2.1.159：央视频模式 WebView 同样禁聚焦（防页面加载 requestFocus 抢焦；
            // 触控/点击不受影响，按键由 yspPlayBox 统一接管）
            yspWeb.setFocusable(false);
            yspWeb.setFocusableInTouchMode(false);
            HomeYspPatch.setupYspWebView(yspWeb,
                (ProgressBar) findViewById(R.id.yspProgress),
                findViewById(R.id.yspError),
                new Runnable() {   // v2.1.91：注入完成回调——首页已挂起则立即补挂起
                    @Override public void run() {
                        if (mYspLiveSuspended) HomeYspPatch.suspendLive(mYspWeb);
                    }
                });
            HomeYspPatch.buildChannelList(this,
                    (ListView) findViewById(R.id.yspChannelList),
                    HomeYspPatch.lastIndexOfPid(HomeYspPatch.getLastPid(this)),
                    new HomeYspPatch.OnChannelSwitch() {
                        @Override
                        public void onSwitch(String pid, String name) {
                            HomeYspPatch.saveLastPid(HomeActivity.this, pid);
                            // 先上遮罩把整个播放区挡死，等新频道流真的在播才撤
                            mYspPreSrc = "";   // 空串=切台中标记：探测按三确认+时间下限撤罩（v2.1.95）
                            mYspSwitchAt = android.os.SystemClock.elapsedRealtime();
                            if (mYspMaskSub != null) mYspMaskSub.setText("正在切换 " + name + " …");
                            if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
                            if (mYspMaskStage != null) mYspMaskStage.setText("");
                            mHandler.removeCallbacks(mYspProbeRun);
                            mHandler.postDelayed(mYspProbeRun, 900);
                            HomeYspPatch.switchChannel(yspWeb, pid);   // 整页刷新换台
                        }
                    });
            // 首次加载（记忆上次频道）——遮罩初始即显示，视频真出来才撤
            showYspMask("正在加载 " + HomeYspPatch.CHANNELS[HomeYspPatch.lastIndexOfPid(
                    HomeYspPatch.getLastPid(this))][1] + " …", null);
            yspWeb.loadUrl(HomeYspPatch.buildUrl(HomeYspPatch.getLastPid(this)));
        }
        // "全部›"：v2.1.104 直播模式进 LivePlayActivity（全台分组/线路/EPG），
        // 央视频模式跳全屏48台（与宫格"央视频"同款 YangshipinLiveActivity）
        findViewById(R.id.yspChannelAll).setOnClickListener(v -> {
            if (mHomeIptvMode) {
                // v2.1.140：IPTV 模式「全部›」进 IPTV 页（81 台完整列表）
                startActivity(new Intent(HomeActivity.this, IptvLiveActivity.class));
            } else if (mHomeLiveMode) {
                try { ApiConfig.get().ensureLiveGroups(); } catch (Throwable ignored) { }
                jumpActivity(LivePlayActivity.class);
            } else {
                startActivity(new Intent(HomeActivity.this, YangshipinLiveActivity.class));
            }
        });
        // v2.1.101：右侧影视推荐栏（3 张竖版海报，豆瓣当日热播，与"我的"页共享 Hawk 缓存）
        buildHomeRecommend();
        // v2.1.133（老洪实案③）：按 browseMode extra 恢复影视浏览——reloadHome() 换源
        // 重启带 true；正常启动/长按历史（reHome 不带）保持宫格首页默认。
        // v2.1.149：voiceNav=movie（喊「看电影」）直接进影视模式。
        boolean resumeBrowse = false;
        boolean voiceMovie = false;
        try {
            Intent hgIntent = getIntent();
            resumeBrowse = hgIntent != null && hgIntent.getBooleanExtra("browseMode", false);
            voiceMovie = hgIntent != null && "movie".equals(hgIntent.getStringExtra("voiceNav"));
        } catch (Throwable ignored) {
        }
        showHomeMode(!resumeBrowse && !voiceMovie);
        App.trace("Home.布局修正首页就绪 browseMode=" + resumeBrowse + " voiceMovie=" + voiceMovie);
        useCacheConfig = false;
        Intent intent = getIntent();
        if (intent != null && intent.getExtras() != null) {
            Bundle bundle = intent.getExtras();
            useCacheConfig = bundle.getBoolean("useCache", false);
        }
        initData();
    }

    // takagen99: Added to allow read string
    public static Resources getRes() {
        return res;
    }

    /** 显示央视频小窗遮罩（防网页原貌穿帮）并启动播放探测（preSrc 非空=切台场景） */
    private void showYspMask(String sub, String preSrc) {
        if (mYspMask == null) return;
        if (mYspMaskSub != null) mYspMaskSub.setText(sub);
        mYspPreSrc = preSrc;
        if (mYspMaskStage != null) mYspMaskStage.setText("");
        mYspMask.setVisibility(View.VISIBLE);
        mHandler.removeCallbacks(mYspProbeRun);
        mHandler.postDelayed(mYspProbeRun, 900);
    }

    // ═══════════════════════════════════════════════════════════════
    // v2.1.104：首页大窗自定义直播（LIVE_ENTRY_MODE=1）——播放器/数据/切台全套。
    // 播放链路与 LivePlayActivity 同源：LivePlayerManager 内核 + setUrl+start +
    // 同款请求头；频道记忆复用 HawkUtils/LIVE_CHANNEL（与直播页选台互通）。
    // ═══════════════════════════════════════════════════════════════

    /** 直播播放器初始化：默认内核 + 状态监听（在播撤罩 / 出错重连 3 次 / 起播中遮罩常驻） */
    private void setupHomeLivePlayer() {
        if (mHomeLiveView == null) return;
        try { mHomeLivePlayerManager.init(mHomeLiveView); } catch (Throwable ignored) { }
        mHomeLiveView.setOnStateChangeListener(new VideoView.SimpleOnStateChangeListener() {
            @Override
            public void onPlayStateChanged(int playState) {
                if (playState == VideoView.STATE_PLAYING) {
                    mHomeLiveErrCount = 0;
                    mHomeIptvExoFails = 0;
                    mHomeIptvErrCount = 0;
                    if (mYspMask != null) mYspMask.setVisibility(View.GONE);
                } else if (playState == VideoView.STATE_ERROR) {
                    if (mHomeIptvMode) {
                        // v2.1.140：IPTV 预览失败链（IptvLiveActivity 同款）：
                        // EXO 3 败粘性降 ijk → 降级后断流重连上限 3 → 提示换台
                        if (!mHomeIptvDegraded) {
                            mHomeIptvExoFails++;
                            if (mHomeIptvExoFails >= 3) {
                                mHomeIptvDegraded = true;
                                if (mYspMaskSub != null) mYspMaskSub.setText("切换备用引擎（ijk 软解）…");
                                if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
                                mHandler.postDelayed(() -> {
                                    if (!isFinishing() && !isDestroyed()) playHomeLiveIptv(mHomeLiveIdx);
                                }, 800);
                                return;
                            }
                        } else {
                            mHomeIptvErrCount++;
                            if (mHomeIptvErrCount >= 3) {
                                if (mYspMaskSub != null) mYspMaskSub.setText("播放失败，请在频道列表换台重试");
                                if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
                                return;
                            }
                        }
                        if (mYspMaskSub != null) mYspMaskSub.setText("播放中断，自动重连…");
                        if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
                        mHandler.postDelayed(() -> {
                            if (!isFinishing() && !isDestroyed()) playHomeLiveIptv(mHomeLiveIdx);
                        }, 2000);
                        return;
                    }
                    // 直播流断连：自动重连（上限3次，YspLiveActivity 同款），失败提示换台
                    if (mHomeLiveErrCount < 3) {
                        mHomeLiveErrCount++;
                        if (mYspMaskSub != null)
                            mYspMaskSub.setText("播放中断，自动重连（" + mHomeLiveErrCount + "/3）…");
                        if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
                        mHandler.postDelayed(() -> {
                            if (!isFinishing() && !isDestroyed()) playHomeLive(mHomeLiveIdx);
                        }, 2000);
                    } else {
                        if (mYspMaskSub != null)
                            mYspMaskSub.setText("播放失败，请在频道列表换台重试");
                        if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
                    }
                }
                // PREPARING/BUFFERING：遮罩保持（切入/起播提示已设），在播才撤
            }
        });
    }

    // ─── v2.1.140：IPTV 模式大窗数据/播放（IptvData 与 IPTV 页共享；不依赖 ApiConfig）───

    /** IPTV 频道初始化：assets 本地表即建即播（秒开）；顺带预热回看 EPG */
    private void initHomeLiveIptvData() {
        if (mYspMaskSub != null) mYspMaskSub.setText("正在加载 IPTV 频道…");
        if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
        if (mYspMaskStage != null) mYspMaskStage.setText("");
        try { IptvEpg.ensureAsync(getApplicationContext(), null); } catch (Throwable ignored) { }
        mHandler.post(() -> applyHomeLiveIptvList());
    }

    /** IPTV 频道列表构建（81 台，记忆 iptv_last_index 与 IPTV 页互通）→ 起播记忆台 */
    private void applyHomeLiveIptvList() {
        if (isFinishing() || isDestroyed()) return;
        java.util.List<IptvData.Chan> chs = IptvData.channels(this);
        if (chs.isEmpty()) { postHomeLiveFail("IPTV 频道表缺失"); return; }
        int sel = 0;
        try { sel = Hawk.get(IptvData.HAWK_LAST, 0); } catch (Throwable ignored) { }
        if (sel < 0 || sel >= chs.size()) sel = 0;
        String[][] arr = new String[chs.size()][2];
        for (int i = 0; i < chs.size(); i++) {
            arr[i][0] = String.valueOf(i);
            arr[i][1] = chs.get(i).name;
        }
        HomeYspPatch.buildChannelList(this,
                (ListView) findViewById(R.id.yspChannelList), sel, arr,
                new HomeYspPatch.OnChannelSwitch() {
                    @Override
                    public void onSwitch(String pid, String name) {
                        try { playHomeLiveIptv(Integer.parseInt(pid)); } catch (Throwable ignored) { }
                    }
                });
        playHomeLiveIptv(sel);
    }

    /** IPTV 大窗切台/起播：引擎走 IptvExoPlayer 硬解优先（对接说明 §10），降级链同 IPTV 页 */
    private void playHomeLiveIptv(int idx) {
        if (mHomeLiveView == null) return;
        java.util.List<IptvData.Chan> chs = IptvData.channels(this);
        if (idx < 0 || idx >= chs.size()) return;
        try {
            mHomeLiveIdx = idx;
            IptvData.Chan c = chs.get(idx);
            try { Hawk.put(IptvData.HAWK_LAST, idx); } catch (Throwable ignored) { }
            if (mYspMaskSub != null) mYspMaskSub.setText("正在切换 " + c.name + " …");
            if (mYspMaskStage != null) mYspMaskStage.setText("");
            if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
            mHomeLiveView.release();
            boolean is4k = c.name != null && c.name.contains("4K");
            // 模拟器假 MediaCodec SIGSEGV 杀进程 → 预降级 ijk；真机 EXO 硬解优先
            if (IptvData.onEmulator() || (mHomeIptvDegraded && !is4k)) {
                mHomeLiveView.setPlayerFactory(buildIptvIjkFactory());
            } else {
                mHomeLiveView.setPlayerFactory(
                        new xyz.doikki.videoplayer.player.PlayerFactory<com.github.tvbox.osc.player.IptvExoPlayer>() {
                            @Override public com.github.tvbox.osc.player.IptvExoPlayer createPlayer(android.content.Context context) {
                                return new com.github.tvbox.osc.player.IptvExoPlayer(context);
                            }
                        });
            }
            HashMap<String, String> header = new HashMap<>();
            header.put("User-Agent", "Lavf/59.27.100");
            App.trace("Home.IPTV起播: " + c.name);
            mHomeLiveView.setUrl(c.url, header);
            mHomeLiveView.start();
        } catch (Throwable t) {
            App.trace("Home.IPTV起播失败: " + t);
            postHomeLiveFail("起播失败，请换台重试");
        }
    }

    /** ijk 软解工厂（自建 IJKCode，不依赖 ApiConfig；IPTV 预览降级兜底） */
    private xyz.doikki.videoplayer.player.PlayerFactory<com.github.tvbox.osc.player.IjkmPlayer> buildIptvIjkFactory() {
        final com.github.tvbox.osc.bean.IJKCode soft = new com.github.tvbox.osc.bean.IJKCode();
        soft.setName("软解码");
        soft.setOption(new LinkedHashMap<String, String>());
        return new xyz.doikki.videoplayer.player.PlayerFactory<com.github.tvbox.osc.player.IjkmPlayer>() {
            @Override public com.github.tvbox.osc.player.IjkmPlayer createPlayer(android.content.Context context) {
                return new com.github.tvbox.osc.player.IjkmPlayer(context, soft);
            }
        };
    }

    /** 直播数据初始化（后台线程）：频道组就绪（含代理源两段式拉取）→ 主线构建列表并起播 */
    private void initHomeLiveData() {
        if (mYspMaskSub != null) mYspMaskSub.setText("正在加载直播频道…");
        if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
        if (mYspMaskStage != null) mYspMaskStage.setText("");
        new Thread(() -> {
            try { ApiConfig.get().ensureLiveGroups(); } catch (Throwable ignored) { }
            List<LiveChannelGroup> list = ApiConfig.get().getChannelGroupList();
            if (list == null || list.isEmpty()) {
                // v2.1.106：搜源保险网（LivePlayActivity.tryNextDiscoveredLive 同款）——
                // 当前源拉不到频道时自动换下一个搜到的直播源，全失败才落遮罩
                if (tryNextHomeDiscoveredLive()) return;
                postHomeLiveFail("未找到直播频道，请在 设置→直播源 配置");
                return;
            }
            if (list.size() == 1 && list.get(0).getGroupName().startsWith("http://127.0.0.1")) {
                // 代理直播源两段式（发现源场景，与 LivePlayActivity.loadProxyLives 同源）：
                // 组名占位 127.0.0.1 代理 URL → 拉 txt → TxtSubscribe 解析 → loadLives 真实组
                loadHomeProxyLives(list.get(0).getGroupName());
            } else {
                mHandler.post(() -> applyHomeLiveGroups());
            }
        }).start();
    }

    /** 代理直播源拉取（OkGo 异步；失败落遮罩提示，不 finish 首页） */
    private void loadHomeProxyLives(String url) {
        try {
            Uri parsedUrl = Uri.parse(url);
            url = new String(Base64.decode(parsedUrl.getQueryParameter("ext"),
                    Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
            if (url.isEmpty()) { postHomeLiveFail("直播源地址为空"); return; }
        } catch (Throwable t) { postHomeLiveFail("直播源地址无效"); return; }
        OkGo.<String>get(url).execute(new AbsCallback<String>() {
            @Override
            public String convertResponse(okhttp3.Response response) throws Throwable {
                return response.body().string();
            }

            @Override
            public void onSuccess(Response<String> response) {
                final String body = response.body();
                new Thread(() -> {
                    try {
                        LinkedHashMap<String, LinkedHashMap<String, ArrayList<String>>> map = new LinkedHashMap<>();
                        TxtSubscribe.parse(map, body);
                        App.trace("Home.直播频道加载: 分组=" + map.size());
                        ApiConfig.get().loadLives(TxtSubscribe.live2JsonArray(map));
                        mHandler.post(() -> applyHomeLiveGroups());
                    } catch (Throwable t) {
                        App.trace("Home.直播频道解析失败: " + t);
                        postHomeLiveFail("直播频道解析失败，请换源重试");
                    }
                }).start();
            }

            @Override
            public void onError(Response<String> response) {
                super.onError(response);
                // v2.1.106：拉取失败先走搜源保险网自动换源（直播页同款行为），全失败才落遮罩
                if (tryNextHomeDiscoveredLive()) return;
                postHomeLiveFail("直播源拉取失败，请检查网络或换源");
            }
        });
    }

    /** 失败落遮罩（主线程安全）：提示 + 引导文案 */
    private void postHomeLiveFail(String msg) {
        mHandler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (mYspMaskSub != null) mYspMaskSub.setText(msg);
            if (mYspMaskStage != null)
                mYspMaskStage.setText("按【全部›】进直播页选源，或到 设置→直播入口 切回央视频");
            if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
        });
    }

    /** v2.1.106：直播源兜底换源（LivePlayActivity.tryNextDiscoveredLive 同款移植）——
     *  当前源拉不到/解析为空时自动应用下一个搜到的直播源并重走 initHomeLiveData；
     *  最多换 5 个，全失败返回 false 由调用方落遮罩。
     *  注意：本方法可能在后台线程被调，不放 Toast（Home 版静默换源）。 */
    private boolean tryNextHomeDiscoveredLive() {
        if (mHomeLiveRescueTried >= 5) return false;
        try {
            List<SourceDiscover.FoundLive> lives = SourceDiscover.getFoundLives();
            // v2.1.111：搜源发现库为空（设备没跑过搜源）时用内置 Guovin 三线路兜底
            // （老洪实案：源活着但数据里没有源可用，拉取失败直接落遮罩）；
            // 两表合并去重（当前源跳过），发现源排在前面。
            for (SourceDiscover.FoundLive fb : SourceDiscover.getFallbackLives()) {
                boolean dup = false;
                for (SourceDiscover.FoundLive l : lives) {
                    if (fb.url != null && fb.url.equals(l.url)) { dup = true; break; }
                }
                if (!dup) lives.add(fb);
            }
            if (lives == null || lives.isEmpty()) return false;
            String cur = Hawk.get(HawkConfig.LIVE_URL, "");
            for (SourceDiscover.FoundLive l : lives) {
                if (l == null || l.url == null || l.url.isEmpty() || l.url.equals(cur)) continue;
                mHomeLiveRescueTried++;
                App.trace("Home.直播源兜底切换 -> " + (l.name == null ? l.url : l.name));
                SourceDiscover.applyLive(l.url);
                initHomeLiveData();
                return true;
            }
        } catch (Throwable t) {
            App.trace("Home.直播源兜底异常: " + t.getMessage());
        }
        return false;
    }

    /** 频道组就绪（主线程）：取记忆组频道 → 动态频道表 → 右侧列表 → 起播记忆频道 */
    private void applyHomeLiveGroups() {
        if (isFinishing() || isDestroyed()) return;
        List<LiveChannelGroup> list = ApiConfig.get().getChannelGroupList();
        if (list == null || list.isEmpty()) {
            // v2.1.106：解析为空（源已挂）同样走搜源保险网换源
            if (tryNextHomeDiscoveredLive()) return;
            postHomeLiveFail("未找到直播频道");
            return;
        }
        mHomeLiveGroups = list;
        int grpIdx = 0, chIdx = 0;
        try {
            Pair<Integer, Integer> last = JavaUtil.findLiveLastChannel(list);
            grpIdx = last.getFirst();
            chIdx = last.getSecond();
        } catch (Throwable ignored) { }
        if (grpIdx < 0 || grpIdx >= list.size()) { grpIdx = 0; chIdx = 0; }
        mHomeLiveGrpIdx = grpIdx;
        mHomeChannels = list.get(grpIdx).getLiveChannels();
        if (mHomeChannels == null || mHomeChannels.isEmpty()) { postHomeLiveFail("当前频道组为空，请换组"); return; }
        // 动态频道表：[i][0]=下标标识（onSwitch 回传） [i][1]=频道名
        String[][] arr = new String[mHomeChannels.size()][2];
        for (int i = 0; i < mHomeChannels.size(); i++) {
            arr[i][0] = String.valueOf(i);
            arr[i][1] = mHomeChannels.get(i).getChannelName();
        }
        int sel = chIdx;
        if (sel < 0 || sel >= arr.length) sel = 0;
        HomeYspPatch.buildChannelList(this,
                (ListView) findViewById(R.id.yspChannelList), sel, arr,
                new HomeYspPatch.OnChannelSwitch() {
                    @Override
                    public void onSwitch(String pid, String name) {
                        try { playHomeLive(Integer.parseInt(pid)); } catch (Throwable ignored) { }
                    }
                });
        playHomeLive(sel);
    }

    /** 切台/起播（对齐 LivePlayActivity.replayChannel 真实顺序：release → 内核选择 → setUrl → start）
     *  v2.1.105：v2.1.104 误将内核选择放在 release 前（与注释宣称顺序不符），已对齐；
     *  另补起播 trace（频道+URL），配合 fftv_trace.txt 定位坏频道/坏源。 */
    private void playHomeLive(int idx) {
        if (mHomeLiveView == null || mHomeChannels == null
                || idx < 0 || idx >= mHomeChannels.size()) return;
        try {
            mHomeLiveIdx = idx;
            LiveChannelItem item = mHomeChannels.get(idx);
            // 频道记忆（与 LivePlayActivity 互通——直播页/首页选台互相继承）
            Hawk.put(HawkConfig.LIVE_CHANNEL, item.getChannelName());
            if (mHomeLiveGroups != null && mHomeLiveGrpIdx < mHomeLiveGroups.size()) {
                HawkUtils.setLastLiveChannelGroup(mHomeLiveGroups.get(mHomeLiveGrpIdx).getGroupName());
            }
            if (mYspMaskSub != null) mYspMaskSub.setText("正在切换 " + item.getChannelName() + " …");
            if (mYspMaskStage != null) mYspMaskStage.setText("");
            if (mYspMask != null) mYspMask.setVisibility(View.VISIBLE);
            mHomeLiveView.release();
            mHomeLivePlayerManager.getLiveChannelPlayer(mHomeLiveView, item.getChannelName());
            String u = item.getUrl();
            App.trace("Home.直播起播: " + item.getChannelName() + " -> "
                    + (u == null ? "null" : (u.length() > 100 ? u.substring(0, 100) : u)));
            mHomeLiveView.setUrl(u, homeLiveHeaders(u));
            mHomeLiveView.start();
        } catch (Throwable t) {
            App.trace("Home.直播起播失败: " + t);
            postHomeLiveFail("起播失败，请换台重试");
        }
    }

    /** v2.1.126：遥控按右从大窗进频道列表——焦点直接钉到当前台行。
     *  v2.1.164：落焦目标从 getSelectedItemPosition（轻路径换台不更新 selection，
     *  恒为初始 0——大窗 RIGHT 会落到行1 并意外换台）改读 HomeYspPatch 挂在
     *  listView tag 里的 sel[0]（真实当前台）。 */
    private void focusHomeChannelRow() {
        try {
            ListView lv = findViewById(R.id.yspChannelList);
            if (lv == null) return;
            int target = -1;
            Object tag = lv.getTag();
            if (tag instanceof int[] && ((int[]) tag).length > 0) {
                target = ((int[]) tag)[0];
            }
            if (target < 0) {
                target = lv.getSelectedItemPosition();
                if (target < 0) target = 0;
            }
            HomeYspPatch.focusChannelRow(lv, target);
        } catch (Throwable ignored) {
        }
    }

    /** 直播请求头（LivePlayActivity.setPlayHeaders 同源：config 配置优先，兜底 Lavf UA） */
    private HashMap<String, String> homeLiveHeaders(String url) {
        HashMap<String, String> header = new HashMap<>();
        try {
            boolean matchTo = false;
            JSONArray livePlayHeaders = new JSONArray(ApiConfig.get().getLivePlayHeaders().toString());
            for (int i = 0; i < livePlayHeaders.length(); i++) {
                JSONObject headerObj = livePlayHeaders.getJSONObject(i);
                JSONArray flags = headerObj.getJSONArray("flag");
                JSONObject headerData = headerObj.getJSONObject("header");
                for (int j = 0; j < flags.length(); j++) {
                    if (url.contains(flags.getString(j))) { matchTo = true; break; }
                }
                if (matchTo) {
                    Iterator<String> keys = headerData.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        header.put(key, headerData.getString(key));
                    }
                    break;
                }
            }
            if (!matchTo) header.put("User-Agent", "Lavf/59.27.100");
        } catch (Throwable t) {
            header.put("User-Agent", "Lavf/59.27.100");
        }
        return header;
    }

    private void initView() {
        // v2.1.122：topLayout/tvName/tvMenu findViewById 已随顶栏删除；tvFind/tvSourceSwitch 迁入 hero 由下处取
        this.tvFind = findViewById(R.id.tvFind);
        // v2.1.119：hero 大号细字时钟
        this.tvHeroClock = findViewById(R.id.tvHeroClock);
        this.tvHeroDate = findViewById(R.id.tvHeroDate);
        // v2.1.120 halo 移植：横向 hero 新增视图 + 壁纸根
        this.tvHeroLunar = findViewById(R.id.tvHeroLunar);
        this.ivWeatherIcon = findViewById(R.id.ivWeatherIcon);
        this.tvWeatherText = findViewById(R.id.tvWeatherText);
        this.weatherRow = findViewById(R.id.weatherRow);
        this.btnGlassSource = findViewById(R.id.btnGlassSource);
        this.btnGlassNetwork = findViewById(R.id.btnGlassNetwork);
        this.btnGlassWall = findViewById(R.id.btnGlassWall);
        this.btnGlassTvSet = findViewById(R.id.btnGlassTvSet);
        this.homeRoot = findViewById(R.id.homeRoot);
        this.tvSourceSwitch = findViewById(R.id.tvSourceSwitch);

        // v2.1.126：大窗改直角（老洪反馈：圆角没意思）——删 v2.1.119 的 13dp outline 圆角裁切
        try {
            FrameLayout playBox = findViewById(R.id.yspPlayBox);
            if (playBox != null) {
                // v2.1.113：遥控焦点落大窗→白描边提示；按 OK 进全屏
                // （自定义直播模式→LivePlayActivity 继续当前台；央视频模式→央视频页带 pid）。
                // 老洪实案：遥控器移到方框上“不能选”，焦点从未落到大窗——
                // 大窗原本不可聚焦，导航胶囊按下直接飞过主区。}
                // v2.1.152：描边改顶层叠加子 View（setForeground 在 5.x FrameLayout 画在
                // onDraw 阶段=子 View 之下，被视频画面盖住不可见——老洪“焦点零反差”根因）
                final android.widget.ImageView focusOverlay = findViewById(R.id.yspFocusOverlay);
                // v2.1.126：大窗按右→焦点钉进频道当前行（老洪实案：焦点从未落进行内——
                // 原来框架 focusSearch 把焦点甩给 ListView 容器，selector 透明零反馈）
                playBox.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
                    if (keyCode != android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                    focusHomeChannelRow();
                    return true;
                });
                playBox.setOnFocusChangeListener((v, hasFocus) -> {
                    try {
                        if (focusOverlay != null)
                            focusOverlay.setVisibility(hasFocus ? View.VISIBLE : View.GONE);
                    } catch (Throwable ignored) {
                    }
                });
                playBox.setOnClickListener(v -> {
                    FastClickCheckUtil.check(v);
                    if (mHomeLiveView != null && mHomeLiveView.getVisibility() == View.VISIBLE) {
                        if (mHomeIptvMode) {
                            // v2.1.140：IPTV 模式大窗点击进 IPTV 页（记忆台互通）
                            startActivity(new Intent(HomeActivity.this, IptvLiveActivity.class));
                        } else {
                            // 电视直播模式：频道记忆已互通（playHomeLive 写 LIVE_CHANNEL），
                            // 直播页进页自动恢复当前台
                            try { ApiConfig.get().ensureLiveGroups(); } catch (Throwable ignored) { }
                            jumpActivity(LivePlayActivity.class);
                        }
                    } else {
                        // 央视频 WebView 模式：带当前 pid 进央视频直播页
                        Intent intent = new Intent(HomeActivity.this, YangshipinLiveActivity.class);
                        intent.putExtra("pid", YspApi.getLastPid());
                        startActivity(intent);
                    }
                 });
                 // v2.1.167：大窗长按=角标设置菜单（老洪：角标自定义入口——角标本体
                 // 在大窗左上，焦点搜索从大窗中心向上够不到，路径太绕；长按大窗直达）
                 playBox.setOnLongClickListener(v -> {
                     showLiveBadgeSetting();
                     return true;
                 });
             }
         } catch (Throwable ignored) {
         }

        // v2.1.129：首页徽章 tvSourceSwitch 改纯展示（点击/焦点已在 activity_home.xml 关闭），
        // 选源入口迁到影视页 btnPickSource

        // v2.1.4 影视浏览模式的"返回首页"按钮
        TextView btnBackHome = findViewById(R.id.btnBackHome);
        if (btnBackHome != null) {
            btnBackHome.setOnClickListener(v -> showHomeMode(true));
        }
        // v2.1.129：影视页换源按钮（源入口从首页徽章迁此；showSiteSwitch 内含 v2.1.128 锁过滤）
        View btnPickSource = findViewById(R.id.btnPickSource);
        if (btnPickSource != null) {
            btnPickSource.setOnClickListener(v -> {
                FastClickCheckUtil.check(v);
                if (dataInitOk && jarInitOk) {
                    showSiteSwitch();
                }
            });
        }
        this.contentLayout = findViewById(R.id.contentLayout);
        this.mGridView = findViewById(R.id.mGridViewCategory);
        this.mViewPager = findViewById(R.id.mViewPager);
        this.sortAdapter = new SortAdapter();
        this.mGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 0, false));
        this.mGridView.setSpacingWithMargins(0, AutoSizeUtils.dp2px(this.mContext, 10.0f));
        this.mGridView.setAdapter(this.sortAdapter);
        sortAdapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override
            public void onChanged() {
                mGridView.post(() -> {
                    View firstChild = Objects.requireNonNull(mGridView.getLayoutManager()).findViewByPosition(0);
                    if (firstChild != null) {
                        mGridView.setSelectedPosition(0);
                        firstChild.requestFocus();
                    }
                });
            }
        });
        this.mGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            public void onItemPreSelected(TvRecyclerView tvRecyclerView, View view, int position) {
                if (view != null && !HomeActivity.this.isDownOrUp) {
                    view.animate().scaleX(1.0f).scaleY(1.0f).setDuration(250).start();
                    TextView textView = view.findViewById(R.id.tvTitle);
                    textView.getPaint().setFakeBoldText(false);
                    textView.setTextColor(HomeActivity.this.getResources().getColor(R.color.color_FFFFFF_70));
                    textView.invalidate();
                    view.findViewById(R.id.tvFilter).setVisibility(View.GONE);
                }
            }

            public void onItemSelected(TvRecyclerView tvRecyclerView, View view, int position) {
                if (view != null) {
                    HomeActivity.this.currentView = view;
                    HomeActivity.this.isDownOrUp = false;
                    HomeActivity.this.sortChange = true;
                    view.animate().scaleX(1.1f).scaleY(1.1f).setInterpolator(new BounceInterpolator()).setDuration(250).start();
                    TextView textView = view.findViewById(R.id.tvTitle);
                    textView.getPaint().setFakeBoldText(true);
                    textView.setTextColor(HomeActivity.this.getResources().getColor(R.color.color_FFFFFF));
                    textView.invalidate();
//                    if (!sortAdapter.getItem(position).filters.isEmpty())
//                        view.findViewById(R.id.tvFilter).setVisibility(View.VISIBLE);
                    if (position == -1) {
                        position = 0;
                        HomeActivity.this.mGridView.setSelection(0);
                    }
                    MovieSort.SortData sortData = sortAdapter.getItem(position);
                    if (null != sortData && !sortData.filters.isEmpty()) {
                        showFilterIcon(sortData.filterSelectCount());
                    }
                    HomeActivity.this.sortFocusView = view;
                    HomeActivity.this.sortFocused = position;
                    mHandler.removeCallbacks(mDataRunnable);
                    mHandler.postDelayed(mDataRunnable, 200);
                }
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                if (itemView != null && currentSelected == position) {
                    BaseLazyFragment baseLazyFragment = fragments.get(currentSelected);
                    if ((baseLazyFragment instanceof GridFragment) && !sortAdapter.getItem(position).filters.isEmpty()) {// 弹出筛选
                        ((GridFragment) baseLazyFragment).showFilter();
                    } else if (baseLazyFragment instanceof UserFragment) {
                        showSiteSwitch();
                    }
                }
            }
        });
        this.mGridView.setOnInBorderKeyEventListener(new TvRecyclerView.OnInBorderKeyEventListener() {
            public boolean onInBorderKeyEvent(int direction, View view) {
                if (direction == View.FOCUS_UP) {
                    BaseLazyFragment baseLazyFragment = fragments.get(sortFocused);
                    if ((baseLazyFragment instanceof GridFragment)) {// 弹出筛选
                        ((GridFragment) baseLazyFragment).forceRefresh();
                    }
                }
                if (direction != View.FOCUS_DOWN) {
                    return false;
                }
                BaseLazyFragment baseLazyFragment = fragments.get(sortFocused);
                if (!(baseLazyFragment instanceof GridFragment)) {
                    return false;
                }
                return !((GridFragment) baseLazyFragment).isLoad();
            }
        });
        // v2.1.122：tvName/tvMenu 监听已随顶栏删除（切源=hero tvSourceSwitch；设置=Dock 设置磁贴；
        // 清缓存/应用详情低频入口丢弃，SettingActivity 内有缓存清理）
        // Button : Search --------------------------------------------
        tvFind.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                jumpActivity(SearchActivity.class);
            }
        });
        // v2.1.122：tvMenu 设置钮已随顶栏删除（Dock 首位“设置”磁贴同功能）
        // v2.1.121：顶栏 tvDate 点击进日期设置已随视图移除（入口由玻璃钮“电视设置”承担）
        // 菲凡TV v2.1.4：LoadSir改注册到首页容器（yspHomeLayout）——
        // 原版注册contentLayout时，数据加载完 showSuccess() 会把影视浏览模式强制VISIBLE，
        // 导致启动后分类栏+推荐卡片叠在首页直播画面上
        setLoadSir(findViewById(R.id.yspHomeLayout));
        //mHandler.postDelayed(mFindFocus, 250);
    }
    //站点切换
    public static void homeRecf() {
        int homeRec = Hawk.get(HawkConfig.HOME_REC, -1);
        int limit = 2;
        if (homeRec == limit) homeRec = -1;
        homeRec++;
        Hawk.put(HawkConfig.HOME_REC, homeRec);
    }
    
    public static boolean reHome(Context appContext) {
        // v2.1.131：同 reloadHome 范式——长按历史切推荐模式重启首页前，先对存活
        // 首页实例置 recreate 标记，防其 onDestroy 走 appExit(0) 杀进程。
        HomeActivity home = (HomeActivity) AppManager.getInstance().getActivity(HomeActivity.class);
        if (home != null) home.mHomeRecreating = true;
        Intent intent = new Intent(appContext, HomeActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Bundle bundle = new Bundle();
        bundle.putBoolean("useCache", true);
        intent.putExtras(bundle);
        appContext.startActivity(intent);
        return true;
    }

    private boolean skipNextUpdate = false;	
    // 菲凡TV：本次启动是否已做过首页源自动兜底（只做一次，不影响后续手动选源）
    private boolean startupRescueUsed = false;

    // 非凡TV v2.1.22：首页宫格容器（央视频已改宫格全屏入口，不再嵌首页）
    private LinearLayout yspHomeLayout;
    /** v2.1.160：焦点防盗链——最近一次持焦的普通控件（被偷时夺回目标） */
    private View mLastGoodFocus;
    /** v2.1.161：焦点防盗链周期任务（onResume 启/onPause 停，2.5s 兑底） */
    private Runnable mHomeFocusTick;
    /** v2.1.162：用户已按过键（true 后开机钉焦永不干预） */
    private volatile boolean mUserInteracted = false;
    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        sourceViewModel.sortResult.observe(this, new Observer<AbsSortXml>() {
            @Override
            public void onChanged(AbsSortXml absXml) {
                if (skipNextUpdate) {
                    skipNextUpdate = false;
                    return;
                }
                // 菲凡TV：首页源拉不到任何分类（源挂了/空源/jar失效）
                // → 自动兜底切到当前连通最快的发现源
                // v2.1.7：手动切到空源后也要兜底（原来 startupRescueUsed 只防启动重入，
                // 手动切聚合源拿到空数据时标记已 true，首页直接白屏——修复）
                if (isNetworkAvailable()
                        && (absXml == null || absXml.classes == null || absXml.classes.sortList == null || absXml.classes.sortList.isEmpty())) {
                    boolean isStartupScene = !startupRescueUsed; // 启动场景（首个加载）
                    startupRescueUsed = true;
                    rescueHome(isStartupScene);
                    return;
                }
                showSuccess();
                if (absXml != null && absXml.classes != null && absXml.classes.sortList != null) {
                    sortAdapter.setNewData(DefaultConfig.adjustSort(ApiConfig.get().getHomeSourceBean().getKey(), absXml.classes.sortList, true));
                } else {
                    sortAdapter.setNewData(DefaultConfig.adjustSort(ApiConfig.get().getHomeSourceBean().getKey(), new ArrayList<>(), true));
                }
                initViewPager(absXml);
                // 菲凡TV v2.1.4：tvName永远显示"非凡TV"，源名显示在右上角源站按钮
                updateSourceButton();
            }
        });
    }

    // 菲凡TV：首页源空内容时自动兜底切换到最快的可用发现源（老洪影视"默认源兜底"同款逻辑）
    // v2.1.7：isStartupScene=true 是启动首次（弹Toast提示）；false 是手动切源后拿到空（静默快速切）
    private void rescueHome(boolean isStartupScene) {
        final String curKey = ApiConfig.get().getHomeSourceBean() == null ? null : ApiConfig.get().getHomeSourceBean().getKey();
        App.trace("Home.首页源无分类(" + curKey + ")，自动寻找可用源兜底 startup=" + isStartupScene);
        if (isStartupScene) {
            try {
                Toast.makeText(this, "首页源无内容，正在自动切换可用源…", Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String bestKey = SourceDiscover.pickFastestAvailable(curKey);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isDestroyed() || isFinishing()) return;
                        if (TextUtils.isEmpty(bestKey) || bestKey.equals(curKey)) {
                            // 没有可切换的可用源：按原样渲染空首页，提示用户
                            App.trace("Home.兜底失败：无可用发现源");
                            sortAdapter.setNewData(DefaultConfig.adjustSort(ApiConfig.get().getHomeSourceBean().getKey(), new ArrayList<>(), true));
                            initViewPager(null);
                            showSuccess();
                            try {
                                Toast.makeText(HomeActivity.this, "暂无可用源：点左上角切源，或去设置-自动搜源", Toast.LENGTH_LONG).show();
                            } catch (Throwable ignored) {
                            }
                            return;
                        }
                        SourceBean sb = ApiConfig.get().getSource(bestKey);
                        if (sb == null) {
                            sortAdapter.setNewData(DefaultConfig.adjustSort(ApiConfig.get().getHomeSourceBean().getKey(), new ArrayList<>(), true));
                            initViewPager(null);
                            showSuccess();
                            return;
                        }
                        App.trace("Home.自动兜底切换首页源 " + curKey + " -> " + bestKey + "(" + sb.getName() + ")");
                        ApiConfig.get().setSourceBean(sb);
                        try {
                            Toast.makeText(HomeActivity.this, "已自动切换到可用源：" + sb.getName(), Toast.LENGTH_LONG).show();
                        } catch (Throwable ignored) {
                        }
                        sourceViewModel.getSort(bestKey);
                    }
                });
            }
        }).start();
    }

    private boolean dataInitOk = false;
    private boolean jarInitOk = false;
    private boolean autoCheckTriggered = false;

    // v2.1.146：首页加载看门狗——源初始化链上任一环挂死（spider getSort 无超时、
    // jar 加载卡死、兜底探测长跑等）时，LoadSir loading 会把整个首页容器 GONE 掉，
    // 遥控彻底失灵、只剩中央转圈（老洪真机实案：IPTV 大窗照常在播、菜单全部点不动）。
    // 30 秒仍未完成就先强制恢复首页操作；源数据由后续事件（桶同步/搜源/手动重试）
    // 的 initData 重跑自动补齐——首页是电视桌面，任何时候不能把人锁在转圈里。
    private final Runnable mLoadingWatchdog = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (isLoading()) {
                App.trace("Home.加载看门狗：源初始化30秒未完成，先恢复首页操作（源数据稍后自动同步）");
                try {
                    Toast.makeText(HomeActivity.this, "首页加载较慢，已先恢复操作；影视数据稍后自动同步", Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) { }
                showSuccess();
            }
        }
    };

    // takagen99 : Switch to show / hide source title
    boolean HomeShow = Hawk.get(HawkConfig.HOME_SHOW_SOURCE, false);

    // takagen99 : Check if network is available
    boolean isNetworkAvailable() {
        ConnectivityManager cm
                = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        NetworkInfo activeNetworkInfo = cm.getActiveNetworkInfo();
        return activeNetworkInfo != null && activeNetworkInfo.isConnectedOrConnecting();
    }

    /**
     * v2.1.9：启动时自动切换首页源到搜源引擎的发现源（"我们的源"）。
     * 背景：老版本搜源每次启动都跑 → 完成后自动切换；v1.3.5 加了 3 天周期后，
     * 老设备（源库已有发现源）在周期内启动时搜源跳过 → 切换逻辑永不触发 →
     * 聚玩盒子 config 源一直占默认位。修复：启动时直接检查并切换，不依赖搜源。
     * 一次性（auto_switched_v1 标记），之后用户手动选什么源都尊重。
     */
    private static final String AUTO_SWITCHED_KEY = "auto_switched_v1";
    private void autoSwitchToDiscoveredOnce() {
        try {
            if (Hawk.get(AUTO_SWITCHED_KEY, false)) return;          // 已切过，不再抢
            String home = Hawk.get(HawkConfig.HOME_API, "");
            if (home != null && home.startsWith("disc_")) {           // 已经是发现源
                Hawk.put(AUTO_SWITCHED_KEY, true);
                return;
            }
            List<SourceDiscover.FoundSite> found = SourceDiscover.getFoundSites();
            if (found == null || found.isEmpty()) {
                // v2.1.134（老洪拍板·桶权威）：源库空不再触发搜源（本地不再解析搜索源）——
                // 慢搜源长跑占死队列把桶同步（统的源）饿死，正是「影视列表出不来」的死循环源头；
                // 改走桶同步快通道：秒级拉统的源重建列表并发 TYPE_SOURCE_DISCOVERED 事件，
                // initData 重跑 → autoSwitch 再触发（此时源库已满）。
                App.trace("autoSwitch: 源库空，触发桶同步快通道");
                try {
                    SourceDiscover.bootstrapEmptyStore(HomeActivity.this);
                } catch (Throwable ignored) {
                }
                return;
            }
            App.trace("autoSwitch: 当前源=" + home + " 源库" + found.size() + "个，寻找最快发现源");
            new Thread(() -> {
                final String bestKey = SourceDiscover.pickFastestAvailable(home);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (TextUtils.isEmpty(bestKey) || bestKey.equals(home)) {
                        Hawk.put(AUTO_SWITCHED_KEY, true);             // 无可用发现源，标记不再重试
                        App.trace("autoSwitch: 无可用发现源");
                        return;
                    }
                    Hawk.put(AUTO_SWITCHED_KEY, true);
                    SourceBean sb = ApiConfig.get().getSource(bestKey);
                    if (sb != null) {
                        Hawk.put(HawkConfig.HOME_API, bestKey);
                        Hawk.put(HawkConfig.HOME_API_USER_SET, false); // 非用户手选
                        ApiConfig.get().setSourceBean(sb);
                        App.trace("autoSwitch: 已切换到 " + sb.getName());
                        try {
                            Toast.makeText(this, "已切换推荐源：" + sb.getName(), Toast.LENGTH_SHORT).show();
                        } catch (Throwable ignored) {
                        }
                        updateSourceButton();
                        // 重新加载首页内容（走 useCache 快速链路）
                        dataInitOk = false;
                        jarInitOk = true;
                        useCacheConfig = true;
                        initData();
                    }
                });
            }).start();
        } catch (Throwable t) {
            App.trace("autoSwitch异常: " + t.getMessage());
        }
    }

    private void initData() {
        App.trace("Home.initData开始 dataInitOk=" + dataInitOk + " jarInitOk=" + jarInitOk);
        mGridView.requestFocus();

        // 菲凡TV v1.3.5：自动搜源默认开启（存量设备升级后一次性开启，之后手动关闭则尊重）；
        // autoCheck 内部按"自动更新天数"超期判断，不会每次启动都全量搜源
        if (!autoCheckTriggered) {
            autoCheckTriggered = true;
            if (!Hawk.get(HawkConfig.DISCOVER_AUTO_ON_MIGRATED, false)) {
                Hawk.put(HawkConfig.DISCOVER_AUTO_ON_MIGRATED, true);
                Hawk.put(HawkConfig.AUTO_DISCOVER_ENABLE, true);
                App.trace("v1.3.5迁移：自动搜源开关一次性开启");
            }
            if (Hawk.get(HawkConfig.AUTO_DISCOVER_ENABLE, true)) {
                mHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        SourceDiscover.autoCheck(HomeActivity.this);
                    }
                }, 3000);
            }
            // v2.1.9：启动自动切换到"我们的源"——不等搜源（3天周期内 autoCheck 跳过后
            // 老版本"一进去就切换"的行为就丢了，聚玩盒子一直占着默认位）。
            // 当前首页源非发现源 且 源库有发现源 → 后台找最快的切过去。一次性标记。
            autoSwitchToDiscoveredOnce();
        }

        if (dataInitOk && jarInitOk) {
            // 菲凡TV：首页源为空（首次启动搜源还没完成）时防崩——不调 getSort(null)
            SourceBean homeBean = ApiConfig.get().getHomeSourceBean();
            String homeKey = homeBean == null ? null : homeBean.getKey();
            if (TextUtils.isEmpty(homeKey)) {
                App.trace("Home.无可用源等待统的源同步");
                showSuccess();
                try {
                    Toast.makeText(this, "正在同步统的源，完成后自动恢复", Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {
                }
                return;
            }
            App.trace("Home.getSort调用 key=" + homeKey);
            sourceViewModel.getSort(homeKey);
            if (hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                LOG.e("有");
            } else {
                LOG.e("无");
            }
            if (Hawk.get(HawkConfig.HOME_DEFAULT_SHOW, false)) {
                jumpActivity(LivePlayActivity.class);
            }
            return;
        }
        // v2.1.122：tvNameAnimation() 已随品牌行删除
        showLoading();
        // v2.1.146：武装加载看门狗（每次进入加载态重新武装；若已恢复则自检空转）
        mHandler.removeCallbacks(mLoadingWatchdog);
        mHandler.postDelayed(mLoadingWatchdog, 30000);
        if (dataInitOk && !jarInitOk) {
            if (!ApiConfig.get().getSpider().isEmpty()) {
                ApiConfig.get().loadJar(useCacheConfig, ApiConfig.get().getSpider(), new ApiConfig.LoadConfigCallback() {
                    @Override
                    public void success() {
                        jarInitOk = true;
                        mHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (!useCacheConfig) {
                                    Toast.makeText(HomeActivity.this, getString(R.string.hm_ok), Toast.LENGTH_SHORT).show();
                                }
                                initData();
                            }
                        }, 50);
                    }

                    @Override
                    public void retry() {

                    }

                    @Override
                    public void error(String msg) {
                        jarInitOk = true;
                        dataInitOk = true;
                        // 凡凡TV：jar 下载失败静默处理，不弹 toast（自动搜源会补 CMS 源）
                        android.util.Log.w("HomeActivity", "jar 加载失败（静默）: " + msg);
                        mHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                initData();
                            }
                        },50);
                    }
                });
            }
            return;
        }
        ApiConfig.get().loadConfig(useCacheConfig, new ApiConfig.LoadConfigCallback() {
            TipDialog dialog = null;

            @Override
            public void retry() {
                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        initData();
                    }
                });
            }

            @Override
            public void success() {
                dataInitOk = true;
                if (ApiConfig.get().getSpider().isEmpty()) {
                    jarInitOk = true;
                }
                mHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        initData();
                    }
                }, 50);
            }

            @Override
            public void error(String msg) {
                if (msg.equalsIgnoreCase("-1")) {
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            dataInitOk = true;
                            jarInitOk = true;
                            initData();
                        }
                    });
                    return;
                }
                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (dialog == null)
                            dialog = new TipDialog(HomeActivity.this, msg, getString(R.string.hm_retry), getString(R.string.hm_cancel), new TipDialog.OnListener() {
                                @Override
                                public void left() {
                                    mHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            initData();
                                            dialog.hide();
                                        }
                                    });
                                }

                                @Override
                                public void right() {
                                    dataInitOk = true;
                                    jarInitOk = true;
                                    mHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            initData();
                                            dialog.hide();
                                        }
                                    });
                                }

                                @Override
                                public void cancel() {
                                    dataInitOk = true;
                                    jarInitOk = true;
                                    mHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            initData();
                                            dialog.hide();
                                        }
                                    });
                                }
                            });
                        if (!dialog.isShowing())
                            dialog.show();
                    }
                });
            }
        }, this);
    }

    private void initViewPager(AbsSortXml absXml) {
        if (sortAdapter.getData().size() > 0) {
            for (MovieSort.SortData data : sortAdapter.getData()) {
                if (data.id.equals("my0")) {
                    if (Hawk.get(HawkConfig.HOME_REC, 0) == 1 && absXml != null && absXml.videoList != null && absXml.videoList.size() > 0) {
                        fragments.add(UserFragment.newInstance(absXml.videoList));
                    } else {
                        fragments.add(UserFragment.newInstance(null));
                    }
                } else {
                    fragments.add(GridFragment.newInstance(data));
                }
            }
            pageAdapter = new HomePageAdapter(getSupportFragmentManager(), fragments);
            try {
                Field field = ViewPager.class.getDeclaredField("mScroller");
                field.setAccessible(true);
                FixedSpeedScroller scroller = new FixedSpeedScroller(mContext, new AccelerateInterpolator());
                field.set(mViewPager, scroller);
                scroller.setmDuration(300);
            } catch (Exception e) {
            }
            mViewPager.setPageTransformer(true, new DefaultTransformer());
            mViewPager.setAdapter(pageAdapter);
            mViewPager.setCurrentItem(currentSelected, false);
        }
    }

    @Override
    public void onBackPressed() {
        // v2.1.120 launcher 化（老洪拍板 halo 移植）：App 声明成桌面（HOME）后，
        // 首页模式下返回键直接消费（桌面语义：想出去按 HOME 键切别的桌面/应用），
        // 浏览模式照旧层层退回首页。doExit 保留成死代码（不再有调用点）。
        try {
            if (yspHomeLayout != null && yspHomeLayout.getVisibility() == View.VISIBLE) {
                return;   // 首页模式：消费返回键，不退 App
            }
        } catch (Throwable ignored) {
        }
        // 菲凡TV v2.1.4：处于影视浏览模式时，返回键先回首页（小窗+宫格）
        try {
            if (contentLayout != null && contentLayout.getVisibility() == View.VISIBLE
                    && yspHomeLayout != null && yspHomeLayout.getVisibility() == View.GONE) {
                showHomeMode(true);
                return;
            }
        } catch (Throwable ignored) {
        }
        //打断加载
        if(isLoading()){
            refreshEmpty();
            return;
        }
        // 如果处于 VOD 删除模式，则退出该模式并刷新界面
        if (HawkConfig.hotVodDelete) {
            HawkConfig.hotVodDelete = false;
            UserFragment.homeHotVodAdapter.notifyDataSetChanged();
            return;
        }

        // 检查 fragments 状态
        if (this.fragments.size() <= 0 || this.sortFocused >= this.fragments.size() || this.sortFocused < 0) {
            showHomeMode(true);
            return;
        }

        BaseLazyFragment baseLazyFragment = this.fragments.get(this.sortFocused);
        if (baseLazyFragment instanceof GridFragment) {
            GridFragment grid = (GridFragment) baseLazyFragment;
            // 如果当前 Fragment 能恢复之前保存的 UI 状态，则直接返回
            if (grid.restoreView()) {
                return;
            }
            // 如果 sortFocusView 存在且没有获取焦点，则请求焦点
            if (this.sortFocusView != null && !this.sortFocusView.isFocused()) {
                this.sortFocusView.requestFocus();
            }
            // 如果当前不是第一个界面，则将列表设置到第一项
            else if (this.sortFocused != 0) {
                this.mGridView.setSelection(0);
            } else {
                showHomeMode(true);
            }
        } else if (baseLazyFragment instanceof UserFragment && UserFragment.tvHotListForGrid.canScrollVertically(-1)) {
            // 如果 UserFragment 列表可以向上滚动，则滚动到顶部
            UserFragment.tvHotListForGrid.scrollToPosition(0);
            this.mGridView.setSelection(0);
        } else {
            showHomeMode(true);
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 菲凡TV v2.1.120：halo-tv 桌面移植（github.com/Null9797/halo-tv，上游 aerial-tv MIT）
    // 问候语/农历/天气/右上玻璃钮/壁纸循环；纯客户端能力，免 key 免服务端。
    // ═══════════════════════════════════════════════════════════════
    /** Hawk key：当前壁纸编号 1~7（v2.1.125 增蓝天/星空，默认 6=蓝天） */
    public static final String HAWK_HOME_WALLPAPER = "home_wallpaper";
    private static final int[] HOME_WALLPAPERS = {
            R.drawable.bg_wallpaper, R.drawable.bg_wallpaper_2, R.drawable.bg_wallpaper_3,
            R.drawable.bg_wallpaper_4, R.drawable.bg_wallpaper_5,
            R.drawable.bg_wallpaper_sky6, R.drawable.bg_wallpaper_stars };
    /** v2.1.125：壁纸显示名（选择面板用；6=蓝天 为新默认） */
    private static final String[] HOME_WALLPAPER_NAMES = {
            "城市暮色", "暮金天光", "深蓝天光", "墨绿天光", "紫调天光", "蓝天", "星空" };
    /** v2.1.125：默认壁纸编号（老洪需求：原 1 号城市剪影方框感不好看，默认换 6=蓝天） */
    private static final int HOME_DEFAULT_WALLPAPER = 6;

    /** halo 桌面接线：天气引擎 + 玻璃钮四件套（信号源/网络/壁纸/电视设置）+ 壁纸还原 */
    private void initHaloChrome() {
        try {
            Weather.init(this);
            Weather.addListener(mWeatherRender);
            renderWeather();
            applyHomeWallpaper();
            tintGlassIcon(btnGlassSource);
            tintGlassIcon(btnGlassNetwork);
            tintGlassIcon(btnGlassWall);
            tintGlassIcon(btnGlassTvSet);
            if (btnGlassSource != null) {
                // 信号源：各家私有面板（海信/TCL/酷开/创维/乐视），全失败才提示
                btnGlassSource.setOnClickListener(v -> {
                    FastClickCheckUtil.check(v);
                    if (!SystemIntents.openInputPicker(this)) {
                        Toast.makeText(this, "该电视没有可调出的信号源面板", Toast.LENGTH_SHORT).show();
                    }
                });
            }
            if (btnGlassNetwork != null) {
                btnGlassNetwork.setOnClickListener(v -> {
                    FastClickCheckUtil.check(v);
                    try {
                        startActivity(SystemIntents.network(this, false));
                    } catch (Throwable t) {
                        Toast.makeText(this, "打不开网络设置", Toast.LENGTH_SHORT).show();
                    }
                });
            }
            if (btnGlassWall != null) {
                // v2.1.125：壁纸改为选择面板（老洪需求：原来只能循环换颜色，没有设置入口）
                btnGlassWall.setOnClickListener(v -> {
                    FastClickCheckUtil.check(v);
                    showWallpaperPicker();
                });
            }
            if (btnGlassTvSet != null) {
                // 电视设置（系统设置）；小米秒退由 onResume 的 settingsBounced 兑底弹浮层
                btnGlassTvSet.setOnClickListener(v -> {
                    FastClickCheckUtil.check(v);
                    try {
                        Intent it = SystemIntents.settings(this);
                        SystemIntents.noteSettingsOpened(it);
                        startActivity(it);
                    } catch (Throwable t) {
                        Toast.makeText(this, "打不开电视设置", Toast.LENGTH_SHORT).show();
                    }
                });
            }
            // v2.1.167：天气行可点选城市（老洪：IP 定位常猜错，遥控移到天气行按 OK 直接选实际城市）
            if (weatherRow != null) {
                weatherRow.setFocusable(true);
                weatherRow.setFocusableInTouchMode(true);
                weatherRow.setBackgroundResource(R.drawable.bg_weather_focus);
                weatherRow.setPadding(
                        (int) (6 * getResources().getDisplayMetrics().density), 0,
                        (int) (6 * getResources().getDisplayMetrics().density), 0);
                weatherRow.setOnClickListener(v -> showWeatherCityPicker());
            }
        } catch (Throwable t) {
            App.trace("initHaloChrome异常: " + t.getMessage());
        }
    }

    /** 天气行渲染：3 小时内的新读数才显示；图标按天气类别+昼夜切换 */
    private void renderWeather() {
        try {
            if (weatherRow == null) return;
            if (!Weather.isFresh()) {
                weatherRow.setVisibility(View.GONE);
                return;
            }
            Weather.Now now = Weather.now;
            if (now == null) {
                weatherRow.setVisibility(View.GONE);
                return;
            }
            weatherRow.setVisibility(View.VISIBLE);
            if (ivWeatherIcon != null) ivWeatherIcon.setImageResource(Weather.iconOf(now));
            if (tvWeatherText != null) {
                String desc = Weather.describe();
                tvWeatherText.setText(desc == null ? "" : desc);
            }
        } catch (Throwable ignored) {
        }
    }

    /** v2.1.167：天气城市选择（老洪）——遥控移到天气行按 OK：自动定位(IP)/按省选市/手动输入。
      *  城市表 Cities(assets/cities-cn.tsv 3940 条)后台首读，避免阻塞主线程。 */
    private void showWeatherCityPicker() {
        final java.util.LinkedHashMap<String, java.util.List<Cities.City>> byProvince =
                new java.util.LinkedHashMap<>();
        new Thread(() -> {
            try {
                for (Cities.City c : Cities.load(this)) {
                    if (c.province == null || c.province.isEmpty()) continue;
                    java.util.List<Cities.City> l = byProvince.get(c.province);
                    if (l == null) {
                        l = new java.util.ArrayList<>();
                        byProvince.put(c.province, l);
                    }
                    l.add(c);
                }
                // rank 0/1（直辖/地级大城）在前，县城在后
                for (java.util.List<Cities.City> l : byProvince.values()) {
                    java.util.Collections.sort(l, (a, b) -> a.rank - b.rank);
                }
            } catch (Throwable ignored) { }
            runOnUiThread(() -> {
                final java.util.List<String> roots = new java.util.ArrayList<>();
                roots.add("自动定位（按网络IP）");
                roots.add("手动输入城市名…");
                roots.addAll(byProvince.keySet());
                new android.app.AlertDialog.Builder(HomeActivity.this)
                        .setTitle("天气城市（当前："
                                + (Weather.currentPlace() == null ? "定位中" : Weather.currentPlace()) + "）")
                        .setItems(roots.toArray(new String[0]), (d, which) -> {
                            if (which == 0) {
                                Weather.useNetworkLocation();
                                Toast.makeText(HomeActivity.this,
                                        "已恢复 IP 自动定位，正在刷新天气…", Toast.LENGTH_SHORT).show();
                            } else if (which == 1) {
                                showWeatherCityInput();
                            } else if (which - 2 < roots.size()) {
                                String prov = roots.get(which);
                                showWeatherProvince(prov, byProvince.get(prov));
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        }, "weather-city-picker").start();
    }

    /** 第二级：省内城市单选（大城在前，遥控上下滚动选） */
    private void showWeatherProvince(String prov, java.util.List<Cities.City> cities) {
        if (cities == null || cities.isEmpty()) return;
        final String[] names = new String[cities.size()];
        for (int i = 0; i < cities.size(); i++) names[i] = cities.get(i).name;
        new android.app.AlertDialog.Builder(HomeActivity.this)
                .setTitle(prov + " — 选城市")
                .setItems(names, (d, which) -> applyWeatherCity(names[which]))
                .setNegativeButton("返回", null)
                .show();
    }

    /** 手动输入（中文/拼音/地名，先内置表再 Open-Meteo 地理编码） */
    private void showWeatherCityInput() {
        final android.widget.EditText ed = new android.widget.EditText(this);
        ed.setSingleLine();
        ed.setHint("如：泉州 / shanghai / 河南商丘");
        int pad = (int) (16 * getResources().getDisplayMetrics().density + 0.5f);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(ed, new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new android.app.AlertDialog.Builder(HomeActivity.this)
                .setTitle("输入城市名")
                .setView(box)
                .setPositiveButton("确定", (d, w) -> {
                    String kw = ed.getText().toString().trim();
                    if (!kw.isEmpty()) applyWeatherCity(kw);
                })
                .setNegativeButton("取消", null)
                .show();
        ed.requestFocus();
    }

    /** 点名城市并反馈结果（Weather.choose 内置表+地理编码，成功即刷新天气） */
    private void applyWeatherCity(String name) {
        Weather.choose(name, (ok, place) -> {
            Toast.makeText(HomeActivity.this, ok
                    ? "天气城市已切换：" + place + "，正在刷新…"
                    : "没找到“" + name + "”，换个名字试试", Toast.LENGTH_SHORT).show();
            renderWeather();
        });
    }

    /** v2.1.167：角标渲染（Hawk LIVE_BADGE_TEXT：未设/非空=显示该文字，空串=隐藏） */
    private void applyLiveBadge() {
        try {
            TextView badge = findViewById(R.id.yspLiveBadge);
            if (badge == null) return;
            String text = Hawk.get(HawkConfig.LIVE_BADGE_TEXT, "菲凡TV");
            if (text == null || text.trim().isEmpty()) {
                badge.setVisibility(View.GONE);
            } else {
                badge.setText(text.trim());
                badge.setVisibility(View.VISIBLE);
            }
        } catch (Throwable ignored) { }
    }

    /** v2.1.167：角标设置（老洪）——开关+自定义文字；遥控焦点在大窗时角标可聚焦点击 */
    private void showLiveBadgeSetting() {
        final String cur = Hawk.get(HawkConfig.LIVE_BADGE_TEXT, "菲凡TV");
        java.util.List<String> opts = new java.util.ArrayList<>();
        opts.add("恢复默认「菲凡TV」");
        opts.add("自定义文字…");
        opts.add("隐藏角标");
        if (cur != null && !cur.trim().isEmpty() && !"菲凡TV".equals(cur.trim())) {
            opts.add("当前「" + cur.trim() + "」保持");
        }
        final String[] arr = opts.toArray(new String[0]);
        new android.app.AlertDialog.Builder(HomeActivity.this)
                .setTitle("直播角标设置")
                .setItems(arr, (d, which) -> {
                    String s = arr[which];
                    if (s.startsWith("恢复默认")) {
                        Hawk.put(HawkConfig.LIVE_BADGE_TEXT, "菲凡TV");
                        applyLiveBadge();
                        Toast.makeText(HomeActivity.this, "角标：菲凡TV", Toast.LENGTH_SHORT).show();
                    } else if (s.equals("隐藏角标")) {
                        Hawk.put(HawkConfig.LIVE_BADGE_TEXT, "");
                        applyLiveBadge();
                        Toast.makeText(HomeActivity.this, "角标已隐藏", Toast.LENGTH_SHORT).show();
                    } else if (s.startsWith("自定义")) {
                        showLiveBadgeInput();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 自定义文字输入（限 8 字内，电视角标宽度有限） */
    private void showLiveBadgeInput() {
        final android.widget.EditText ed = new android.widget.EditText(this);
        ed.setSingleLine();
        ed.setMaxEms(8);
        ed.setHint("如：客厅电视 / 菲凡TV（≤8字）");
        ed.setText(Hawk.get(HawkConfig.LIVE_BADGE_TEXT, "菲凡TV"));
        int pad = (int) (16 * getResources().getDisplayMetrics().density + 0.5f);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(ed, new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new android.app.AlertDialog.Builder(HomeActivity.this)
                .setTitle("角标自定义文字")
                .setView(box)
                .setPositiveButton("确定", (d, w) -> {
                    String t = ed.getText().toString().trim();
                    if (t.isEmpty()) t = "菲凡TV";
                    Hawk.put(HawkConfig.LIVE_BADGE_TEXT, t);
                    applyLiveBadge();
                    Toast.makeText(HomeActivity.this, "角标：" + t, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
        ed.requestFocus();
    }

    /** 应用 Hawk 记忆的壁纸（1~7 号，整窗背景） */
    private void applyHomeWallpaper() {
        try {
            if (homeRoot == null) return;
            int idx = Hawk.get(HAWK_HOME_WALLPAPER, HOME_DEFAULT_WALLPAPER);
            if (idx < 1 || idx > HOME_WALLPAPERS.length) idx = HOME_DEFAULT_WALLPAPER;
            homeRoot.setBackgroundResource(HOME_WALLPAPERS[idx - 1]);
        } catch (Throwable ignored) {
        }
    }

    /** v2.1.125：壁纸选择面板（单选列表；选中即应用+Hawk 持久化，替代旧循环换色） */
    private void showWallpaperPicker() {
        int cur = Hawk.get(HAWK_HOME_WALLPAPER, HOME_DEFAULT_WALLPAPER);
        if (cur < 1 || cur > HOME_WALLPAPERS.length) cur = HOME_DEFAULT_WALLPAPER;
        new android.app.AlertDialog.Builder(this)
                .setTitle("选择壁纸")
                .setSingleChoiceItems(HOME_WALLPAPER_NAMES, cur - 1,
                        (dialog, which) -> {
                            Hawk.put(HAWK_HOME_WALLPAPER, which + 1);
                            applyHomeWallpaper();
                            dialog.dismiss();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 玻璃钮焦点态图标反色：常态白图标 / 焦点亮白底+深色图标 */
    private void tintGlassIcon(ImageButton btn) {
        if (btn == null) return;
        btn.setOnFocusChangeListener((v, hasFocus) -> {
            try {
                btn.setColorFilter(hasFocus ? 0xFF101828 : 0xFFFFFFFF,
                        android.graphics.PorterDuff.Mode.SRC_ATOP);
            } catch (Throwable ignored) {
            }
        });
    }

    /** v2.1.119 及之前：两击返回退 App；v2.1.120 launcher 化后无调用点，保留防误调 */
    private void doExit() {
        // 如果两次返回间隔小于 2000 毫秒，则退出应用
        if (System.currentTimeMillis() - mExitTime < 2000) {
            AppManager.getInstance().finishAllActivity();
            EventBus.getDefault().unregister(this);
            ControlManager.get().stopServer();
            finish();
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(0);
        } else {
            // 否则仅提示用户，再按一次退出应用
            mExitTime = System.currentTimeMillis();
            Toast.makeText(mContext, getString(R.string.hm_exit), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();

        // v2.1.104：设置里切换了「直播入口」→ 重建首页使新模式生效
        // （大窗央视频/自有直播互斥初始化，recreate 最干净、零残留）
        try {
            int entryModeNow = Hawk.get(HawkConfig.LIVE_ENTRY_MODE, 2);
            if (entryModeNow != mHomeEntryMode) {
                mHomeRecreating = true;   // v2.1.106：标记重建，防 onDestroy 遗留 appExit 杀进程
                recreate();
                return;
            }
        } catch (Throwable ignored) { }

        updateSourceButton();

        // 菲凡TV v2.1.4：防御性纠正——两个主布局同时可见/同时隐藏时强制恢复首页模式
        // （修复偶发的浏览模式和首页模式叠屏显示的布局错乱）
        try {
            boolean yspVisible = yspHomeLayout != null && yspHomeLayout.getVisibility() == View.VISIBLE;
            boolean contentVisible = contentLayout != null && contentLayout.getVisibility() == View.VISIBLE;
            if (yspVisible == contentVisible) {
                showHomeMode(true);
            }
        } catch (Throwable ignored) {
        }

        // v2.1.91：回到首页且处于直播模式 → 恢复直播（与 onPause 挂起配对）。
        // 浏览模式不恢复：保持挂起，切回直播模式时由 showHomeMode(true) 恢复。
        try {
            if (yspHomeLayout != null && yspHomeLayout.getVisibility() == View.VISIBLE
                    && mYspLiveSuspended) {
                mYspLiveSuspended = false;
                HomeYspPatch.resumeLive(mYspWeb);
                // v2.1.104：自定义直播模式挂起的是原生播放器（WebView 隐藏时 resumeLive 表达式安全返回）
                // v2.1.126：返回首页强制重载当前台（老洪实案：黑屏只有声音——
                // onPause pause 后 Surface 已销毁，只 start() 不重挂必黑屏）
                if (mHomeLiveMode && mHomeLiveView != null) {
                    if (mHomeLiveIdx >= 0) {
                        if (mHomeIptvMode) playHomeLiveIptv(mHomeLiveIdx);
                        else playHomeLive(mHomeLiveIdx);
                    } else {
                        try { mHomeLiveView.start(); } catch (Throwable ignored) { }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // takagen99: Icon Placement
        if (Hawk.get(HawkConfig.HOME_SEARCH_POSITION, true)) {
            tvFind.setVisibility(View.VISIBLE);
        } else {
            tvFind.setVisibility(View.GONE);
        }
        // v2.1.122：tvMenu VISIBLE/GONE 分支已随顶栏删除（HOME_MENU_POSITION 开关不再生效，仅影响已删视图）
        // v2.1.120 halo 移植：回前台补刷天气（至多 1 小时一次，失败 10 分钟重试）
        try {
            Weather.refreshIfStale();
            // 小米设置秒退兑底：800ms 内弹回就用小米自己的浮层
            if (SystemIntents.settingsBounced(this)) {
                SystemIntents.showXiaomiSettingsPopup(this);
            }
        } catch (Throwable ignored) {
        }
        mHandler.post(mRunnable);
        // v2.1.155：开屏默认焦点守卫②③——起播后播放器抢焦（约 1-8s）分两次复查
        // v2.1.161：改 2.5s 周期偾听兼兜底（一次性复查管不住晚起播，实案 26s 仍被偷），
        // 只在焦点为空/被播放器占时夺回，用户导航永不覆盖
        mHandler.postDelayed(() -> assertDefaultFocus(), 1500);
        if (mHomeFocusTick == null) {
            mHomeFocusTick = new Runnable() {
                @Override public void run() {
                    if (isFinishing() || isDestroyed()) return;
                    checkFocusRecover();
                    mHandler.postDelayed(this, 2500);
                }
            };
        }
        mHandler.postDelayed(mHomeFocusTick, 2500);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // v2.1.155：开屏默认焦点守卫①——窗口首次获焦时钉默认焦点
        if (hasFocus) assertDefaultFocus();
    }

    /** v2.1.160：开屏默认焦点=「直播」胶囊（老洪需求）。
     *  仅在两种情形干预：焦点为空；或焦点被播放器子 View 抢走（doikki VideoView/WebView
     *  起播时会 requestFocus 抢焦且 uiautomator 不可见，表现为"界面无焦点"——真机实案：
     *  开屏 25s 焦点仍为空）。用户一旦把焦点移到任何普通控件（tab/大窗/频道行/宫格），
     *  守卫立即让位不再干预。v2.1.161：播放器判定改 isPlayerSteal（含后代 View）。 */
    private void assertDefaultFocus() {
        try {
            if (isFinishing()) return;
            if (yspHomeLayout == null || yspHomeLayout.getVisibility() != View.VISIBLE) return;
            View cur = getCurrentFocus();
            if (cur != null) {
                View pb = findViewById(R.id.yspPlayBox);
                if (cur == pb) return;   // 大窗持焦=正常导航结果
                if (!isPlayerSteal(cur)) return;   // 普通控件持焦：不干预
            }
            pinFocusToLivePill();
        } catch (Throwable ignored) { }
    }

    /** v2.1.162：钉焦「直播」胶囊；开机窗口（用户未按键前）强制用，平时只在焦点被偷时用 */
    private boolean pinFocusToLivePill() {
        LinearLayout bar = findViewById(R.id.homeTabBar);
        if (bar == null) return false;
        for (int i = 0; i < bar.getChildCount(); i++) {
            View c = bar.getChildAt(i);
            if (c instanceof TextView && "直播".contentEquals(((TextView) c).getText())) {
                c.requestFocus();
                App.trace("Home.默认焦点→直播");
                return true;
            }
        }
        return false;
    }

    /** v2.1.163：当前焦点是否已在「直播」胶囊上（避免开机窗口重复钉焦） */
    private boolean isFocusOnLivePill() {
        LinearLayout bar = findViewById(R.id.homeTabBar);
        if (bar == null) return false;
        for (int i = 0; i < bar.getChildCount(); i++) {
            View c = bar.getChildAt(i);
            if (c instanceof TextView && c.hasFocus()
                    && "直播".contentEquals(((TextView) c).getText())) {
                return true;
            }
        }
        return false;
    }

    /** v2.1.161：焦点被偷判定——空/落在播放器本体或其任意后代（RenderView 等） */
    private boolean isPlayerSteal(View v) {
        if (v == null) return true;
        if (v == findViewById(R.id.ysp_webview) || v == findViewById(R.id.yspLiveView)) return true;
        android.view.ViewParent p = v.getParent();
        while (p instanceof View) {
            View pv = (View) p;
            if (pv == findViewById(R.id.ysp_webview) || pv == findViewById(R.id.yspLiveView)) return true;
            p = pv.getParent();
        }
        return false;
    }

    /** v2.1.161：统一夺回——焦点为空/被播放器占时回 mLastGoodFocus（不可用则回直播胶囊）；
     *  用户导航（焦点在普通控件上）永不干预 */
    private void checkFocusRecover() {
        try {
            if (isFinishing() || yspHomeLayout == null
                    || yspHomeLayout.getVisibility() != View.VISIBLE) return;
            View cur = getCurrentFocus();
            if (cur == null || isPlayerSteal(cur)) {
                View last = mLastGoodFocus;
                if (last != null && last.isShown() && last.isAttachedToWindow()) {
                    android.util.Log.d("FFDBG", "recover→last " + last.getClass().getSimpleName()
                            + " (cur=" + cur + ")");
                    last.requestFocus();
                } else {
                    android.util.Log.d("FFDBG", "recover→pill (cur=" + cur + ")");
                    assertDefaultFocus();
                }
            } else if (!mUserInteracted) {
                // v2.1.162：用户首键前的开机窗口——配置重载会重建 tab 栏（removeAllViews
                // 卸掉持焦胶囊），焦点落到 TvRecyclerView 容器这种“幽灵焦点”（视觉零反馈，
                // 老洪实案“感觉不到遥控器”）；开机窗口内不在胶囊/大窗就强制钉回。
                // v2.1.164：大窗豁免取消——用户零按键期间大窗持焦只可能是起播抢焦上浮
                // （159 只禁了 VideoView/WebView 本体，VideoView requestFocus 焦点请求
                // 沿祖先链上浮被 FInTM=true 的 yspPlayBox 接住），开机必须钉回直播胶囊；
                // 首键后 mUserInteracted 置位，DOWN 导航进大窗不受任何影响。
                if (!isFocusOnLivePill()) {
                    App.trace("Home.开机钉焦 (幽灵=" + cur.getClass().getSimpleName() + ")");
                    pinFocusToLivePill();
                }
            }
        } catch (Throwable ignored) { }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // P1-6：只移除时间刷新任务——原来 removeCallbacksAndMessages(null) 会把
        // autoCheck(3s延迟)和 initData 重载任务一起吞掉，切后台回来搜源不跑
        if (mHandler != null && mRunnable != null) {
            mHandler.removeCallbacks(mRunnable);
        }
        // v2.1.161：停焦点防盗链周期（onResume 重启）
        if (mHandler != null && mHomeFocusTick != null) {
            mHandler.removeCallbacks(mHomeFocusTick);
        }
        // v2.1.91：挂起首页直播——离开首页（进任何播放页/其它应用）后直播不再续播，
        // 否则与新播视频双声音且无法暂停（WebView JS 心跳 keepAlive 会持续拉起）。
        // 页面尚未注入脚本时 suspendLive 表达式安全返回，注入完成回调会补挂起。
        mYspLiveSuspended = true;
        HomeYspPatch.suspendLive(mYspWeb);
        // v2.1.104：自定义直播模式挂起原生播放器（双向双声音/资源占用同防）
        // v2.1.154：pause 改 release——福建电信 IPTV 单播一个客户端只放一路，pause 只停播
        // 不停会话，直播页再起流必卡（老洪实案：切过去不能放，首页会话超时后“又行了”）；
        // 回首页由 onResume 的 playHomeLive/playHomeLiveIptv 全量重播配对，无副作用。
        if (mHomeLiveMode && mHomeLiveView != null) {
            try { mHomeLiveView.release(); } catch (Throwable ignored) { }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_PUSH_URL) {
            if (ApiConfig.get().getSource("push_agent") != null) {
                Intent newIntent = new Intent(mContext, DetailActivity.class);
                newIntent.putExtra("id", (String) event.obj);
                newIntent.putExtra("sourceKey", "push_agent");
                newIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                HomeActivity.this.startActivity(newIntent);
            }
        } else if (event.type == RefreshEvent.TYPE_FILTER_CHANGE) {
            if (currentView != null) {
//                showFilterIcon((int) event.obj);
            }
        } else if (event.type == RefreshEvent.TYPE_SOURCE_DISCOVERED) {
            // 自动搜源完成且切换了首页源 → 更新右上角源站按钮 + 重新加载首页内容
            updateSourceButton();
            dataInitOk = false;
            jarInitOk = true;
            useCacheConfig = true;
            initData();
        } else if (event.type == RefreshEvent.TYPE_STUDY_CHANNELS_CHANGED) {
            // v2.1.142：家长后台改了学习/传输频道可见性 → 重建首页胶囊
            buildHomeTabs();
        }
    }

    private void showFilterIcon(int count) {
        boolean activated = count > 0;
        currentView.findViewById(R.id.tvFilter).setVisibility(View.VISIBLE);
        ImageView imgView = currentView.findViewById(R.id.tvFilter);
        imgView.setColorFilter(activated ? this.getThemeColor() : Color.WHITE);
    }

    private final Runnable mDataRunnable = new Runnable() {
        @Override
        public void run() {
            if (sortChange) {
                sortChange = false;
                if (sortFocused != currentSelected) {
                    currentSelected = sortFocused;
                    mViewPager.setCurrentItem(sortFocused, false);
                    changeTop(sortFocused != 0);
                }
            }
        }
    };

    /**
     * v2.1.149（Phase 4 语音）：singleTask 重入时响应语音导航。
     * 语音服务 startActivity 常常发生在 HomeActivity 已在栈顶时——
     * 走 onNewIntent 而非 onCreate，在此分发 voiceNav extra。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        try {
            setIntent(intent);
            if (intent != null && "movie".equals(intent.getStringExtra("voiceNav"))) {
                showHomeMode(false);
            }
        } catch (Throwable ignored) { }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (topHide < 0)
            return false;
        // v2.1.162：首键即视为用户接管——开机窗口钉焦从让位
        if (event.getAction() == KeyEvent.ACTION_DOWN) mUserInteracted = true;
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            // v2.1.153：频道列表方向键全量接管——挂在 ListView 的 onKey 在"行持焦"时
            // 根本不触发（ViewGroup 只把按键派给持焦子 View，v2.1.103 监听实为死代码）；
            // 原生焦点搜索在可视区边缘会把焦点甩给推荐栏/宫格。接管后 DOWN/UP 一律
            // 自管逐行步进+落焦（行落焦即换台），LEFT 行内返回大窗，到首/末行才放行。
            if (handleChannelListNav(event.getKeyCode())) return true;
            // v2.1.67：菜单键全局弹"选源界面"已删除（老洪实案：添加应用时按到菜单键，
            // 选源界面直接盖过来，误以为添加应用变成添加源）。换源入口统一走顶栏"源站"按钮。
        } else if (event.getAction() == KeyEvent.ACTION_UP) {

        }
        return super.dispatchKeyEvent(event);
    }

    /** v2.1.153：频道列表方向键接管；焦点不在频道行或已到边缘时返回 false 走系统默认。
     *  v2.1.166（老洪设计）：列表内上下键=滚列表追焦点（不受可视区限制，滚到最后一条
     *  为止，不再跳出影视导致后面频道选不到）；跳出列表改走三个口——LEFT 回大窗 /
     *  RIGHT 跳影视推荐卡 / BACK 回大窗。 */
    private boolean handleChannelListNav(int keyCode) {
        if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN && keyCode != KeyEvent.KEYCODE_DPAD_UP
                && keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT
                && keyCode != KeyEvent.KEYCODE_BACK) return false;
        ListView lv = findViewById(R.id.yspChannelList);
        if (lv == null || lv.getVisibility() != View.VISIBLE) return false;
        View focused = lv.getFocusedChild();
        if (focused == null) return false;
        // LEFT / BACK：回大窗（BACK 只在焦点于频道行内才拦，退出首页的返回语义不受影响）
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_BACK) {
            View pb = findViewById(R.id.yspPlayBox);
            if (pb != null && pb.requestFocus()) return true;
            return false;
        }
        // RIGHT：跳影视推荐第一张卡
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            LinearLayout rec = findViewById(R.id.homeRecommendRow);
            if (rec != null && rec.getChildCount() > 0) {
                rec.getChildAt(0).requestFocus();
                return true;
            }
            return false;
        }
        int pos;
        try {
            // v2.1.164：5.1 的 AdapterView.getPositionForView 在列表重绘瞬态拿到已回收的
            // 脏行引用会内部 NPE（FATAL 实案：equals on null → 整进程崩溃）——try 防护，
            // 异常态放行系统默认导航，下一键即恢复正常
            pos = lv.getPositionForView(focused);
        } catch (Throwable t) {
            return false;
        }
        if (pos < 0) return false;
        int count = lv.getAdapter().getCount();
        int target = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? pos + 1 : pos - 1;
        // v2.1.166：上下键在数据范围内一律滚列表追焦点（不再受可视区钳制——
        // 164 及此前"可视区外跳影视"实案：最后可视行按 DOWN 直接飞推荐卡，
        // 第 6 台以后遥控永远选不到）；数据尽头停住不动，「全部›」入口不再抢占
        if (target >= count || target < 0) return true;
        HomeYspPatch.focusChannelRow(lv, target);
        return true;
    }

    byte topHide = 0;

    private void changeTop(boolean hide) {
        // v2.1.122：顶栏已删，沉浸动画置空防 NPE（保留方法签名，调用点不动）
        topHide = (byte) (hide ? 1 : 0);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mHandler.removeCallbacks(mLoadingWatchdog);
        // v2.1.104：释放首页大窗直播播放器
        if (mHomeLiveView != null) {
            try { mHomeLiveView.release(); } catch (Throwable ignored) { }
        }
        EventBus.getDefault().unregister(this);
        // v2.1.120 halo 移植：反注册天气监听（防 recreate 后旧实例回调泄漏）
        try { Weather.removeListener(mWeatherRender); } catch (Throwable ignored) { }
        // v2.1.106：recreate 重建场景（设置改直播入口返回）不杀进程不停服务器——
        // TVBox 遗留的 appExit(0)=killProcess 只应在用户真正退出时执行，否则
        // recreate 会把整个进程带走（手机/电视实测"保存后闪退"根因：旧实例
        // onDestroy → killProcess，8.8s 后进程直接消失且崩溃捕获器无记录）。
        // 新实例 onCreate 会重新 ControlManager.startServer() 接管。
        if (mHomeRecreating) {
            mHomeRecreating = false;
            return;
        }
        AppManager.getInstance().appExit(0);
        ControlManager.get().stopServer();
    }

    // Site Switch on Home Button
    void showSiteSwitch() {
        // 菲凡TV·搜源保险网：开弹窗前主线程现场把源库合并进源列表（幂等去重），
        // 不依赖启动时 parseJson 后台线程合并的跨线程可见性——弹窗必然能看到搜到的源
        try {
            SourceDiscover.ensureMerged();
        } catch (Throwable ignored) {
        }
        List<SourceBean> sites = new ArrayList<>();
        for (SourceBean sb : ApiConfig.get().getSourceBeanList()) {
            if (sb.getHide() == 0) sites.add(sb);
        }
        if (sites.size() > 0) {
            SelectDialog<SourceBean> dialog = new SelectDialog<>(HomeActivity.this);

            // Multi Column Selection
            int spanCount = (int) Math.floor(sites.size() / 10);
            if (spanCount <= 1) spanCount = 1;
            if (spanCount >= 3) spanCount = 3;

            TvRecyclerView tvRecyclerView = dialog.findViewById(R.id.list);
            tvRecyclerView.setLayoutManager(new V7GridLayoutManager(dialog.getContext(), spanCount));
            ConstraintLayout cl_root = dialog.findViewById(R.id.cl_root);
            ViewGroup.LayoutParams clp = cl_root.getLayoutParams();
            if (spanCount != 1) {
                clp.width = AutoSizeUtils.mm2px(dialog.getContext(), 400 + 260 * (spanCount - 1));
            }

            dialog.setTip(getString(R.string.dia_source) + "（共" + sites.size() + "个）");
            dialog.setAdapter(tvRecyclerView, new SelectDialogAdapter.SelectDialogInterface<SourceBean>() {
                @Override
                public void click(SourceBean value, int pos) {
                    if (SiteLock.isLocked(value)) {
                        // v2.1.128：加密频道锁——输密码解锁后才切（聚合版 v10150 同语义）
                        SiteLock.showUnlock(HomeActivity.this, () -> {
                            Hawk.put(HawkConfig.HOME_API_USER_SET, true); // 用户手动选源，不再被自动切换
                            ApiConfig.get().setSourceBean(value);
                            reloadHome();
                        });
                        return;
                    }
                    Hawk.put(HawkConfig.HOME_API_USER_SET, true); // 用户手动选源，不再被自动切换
                    ApiConfig.get().setSourceBean(value);
                    reloadHome();
                }

                @Override
                public String getDisplay(SourceBean val) {
                    return val.getName();
                }
            }, new DiffUtil.ItemCallback<SourceBean>() {
                @Override
                public boolean areItemsTheSame(@NonNull @NotNull SourceBean oldItem, @NonNull @NotNull SourceBean newItem) {
                    return oldItem == newItem;
                }

                @Override
                public boolean areContentsTheSame(@NonNull @NotNull SourceBean oldItem, @NonNull @NotNull SourceBean newItem) {
                    return oldItem.getKey().equals(newItem.getKey());
                }
            }, sites, sites.indexOf(ApiConfig.get().getHomeSourceBean()));
            dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override
                public void onDismiss(DialogInterface dialog) {
//                    if (homeSourceKey != null && !homeSourceKey.equals(Hawk.get(HawkConfig.HOME_API, ""))) {
//                        Intent intent = new Intent(getApplicationContext(), HomeActivity.class);
//                        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
//                        Bundle bundle = new Bundle();
//                        bundle.putBoolean("useCache", true);
//                        intent.putExtras(bundle);
//                        HomeActivity.this.startActivity(intent);
//                    }
                }
            });
            dialog.show();
        }
    }

    void reloadHome() {
        // v2.1.131：换源 CLEAR_TASK 重启首页前置 recreate 标记（v2.1.106 同范式）——
        // 旧实例 onDestroy 遗留 appExit(0)=killProcess 是「换源后闪退且无崩溃记录」的根因。
        mHomeRecreating = true;
        Intent intent = new Intent(getApplicationContext(), HomeActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Bundle bundle = new Bundle();
        bundle.putBoolean("useCache", true);
        // v2.1.133（老洪实案③）：带上当前浏览模式——影视页换源重启后留在影视浏览，
        // 不再被踢回宫格首页（新实例 init 尾读 browseMode extra 恢复）。
        bundle.putBoolean("browseMode", browseMode);
        intent.putExtras(bundle);
        HomeActivity.this.startActivity(intent);
    }

    private void refreshEmpty() {
        skipNextUpdate=true;
        showSuccess();
        sortAdapter.setNewData(DefaultConfig.adjustSort(ApiConfig.get().getHomeSourceBean().getKey(), new ArrayList<>(), true));
        initViewPager(null);
        // v2.1.122：tvName.clearAnimation() 已随品牌行删除
    }

    // v2.1.122：tvNameAnimation() 已随品牌行删除（方法体残留补刀）
//    public void onClick(View v) {
//        FastClickCheckUtil.check(v);
//        if (v.getId() == R.id.tvFind) {
//            jumpActivity(SearchActivity.class);
//        } else if (v.getId() == R.id.tvMenu) {
//            jumpActivity(SettingActivity.class);
//        }
//    }


    /** 首页模式切换：true=宫格首页，false=影视浏览 */
    private boolean browseMode = false;

    @Override
    protected void showSuccess() {
        super.showSuccess();
        // v2.1.135（老洪实案①）：LoadSir 注册在 yspHomeLayout（v2.1.4 定的选择），数据加载完成
        // showSuccess() 会把注册容器强制 VISIBLE——v2.1.133 换源重启带 browseMode=true 留在影视页
        // （yspHomeLayout 已 GONE）后，首页层被拉回 VISIBLE 与 contentLayout 同屏重叠（老洪截图
        // 多层叠顶实锤）。互斥重申：影视页模式下重套一次显隐（showHomeMode 幂等，重复执行无害）。
        if (browseMode) showHomeMode(false);
    }
    private void showHomeMode(boolean showYsp) {
        try {
            browseMode = !showYsp;
            yspHomeLayout.setVisibility(showYsp ? View.VISIBLE : View.GONE);
            contentLayout.setVisibility(showYsp ? View.GONE : View.VISIBLE);
            // v2.1.23：浏览模式暂停小窗省资源，回首页恢复（v2.1.46 复原 WebView 版）
            // v2.1.91：叠加 JS 层挂起/恢复（WebView onPause 不保证停 HTML5 音频，
            // 且 keepAlive 心跳还会拉起）——切浏览模式直播静音，回直播模式续播
            try {
                WebView yspWeb = findViewById(R.id.ysp_webview);
                if (yspWeb != null) {
                    if (showYsp) {
                        yspWeb.onResume();
                        mYspLiveSuspended = false;
                        HomeYspPatch.resumeLive(yspWeb);
                    } else {
                        yspWeb.onPause();
                        mYspLiveSuspended = true;
                        HomeYspPatch.suspendLive(yspWeb);
                    }
                }
                // v2.1.104：自定义直播模式——浏览模式挂起原生播放器，回首页恢复
                // （浏览模式下 mHomeLiveView 与 WebView 同藏，挂起省资源防双声音）
                if (mHomeLiveMode && mHomeLiveView != null) {
                    try {
                        if (showYsp) mHomeLiveView.start();
                        else mHomeLiveView.pause();
                    } catch (Throwable ignored) { }
                }
            } catch (Throwable ignored) {}
            // P1-7：进浏览模式补焦点引导——contentLayout GONE 时 requestFocus 无效，
            // 可见后立刻把焦点给分类栏，遥控器首键才有响应
            if (!showYsp && mGridView != null) {
                mGridView.post(() -> {
                    try {
                        if (mGridView.getVisibility() == View.VISIBLE) mGridView.requestFocus();
                    } catch (Throwable ignored) {
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    /** v2.1.4：更新右上角源站按钮文字（显示当前首页源名称）
     *  v2.1.68：顶栏徽章照云月原型改固定"优质资源"短文案（原长源名挤爆顶栏）——
     *  当前源在换源弹窗里可见，这里保留空实现兼容旧调用点 */
    private void updateSourceButton() {
    }

    // ═══════════════════════════════════════════════════════════════
    // 菲凡TV v2.1：常用应用宫格（内置入口 + 自定义app + 加号管理）
    // ═══════════════════════════════════════════════════════════════
    public static final String HOME_CUSTOM_APPS = "home_custom_apps"; // Hawk key: List<String> 包名
    private TvRecyclerView mGridViewApps;
    private HomeAppsAdapter homeAppsAdapter;

    /** 初始化应用宫格：列数按屏宽自适应 */
    private void initAppsGrid() {
        try {
            buildHomeTabs();
            mGridViewApps = findViewById(R.id.mGridViewApps);
            // v2.1.166（老洪定稿）：Grid 均分铺满——列数=应用数（5..9 列），每个格子
            // 均分 Dock 整行宽，图标撑满格子（不再固定 9 列右空一半）；超 9 仍折防挤频道列表
            mGridViewApps.setLayoutManager(new V7GridLayoutManager(this, 9));
            mGridViewApps.setAdapter(homeAppsAdapter = new HomeAppsAdapter());
            mGridViewApps.setOnItemListener(new TvRecyclerView.OnItemListener() {
                @Override
                public void onItemPreSelected(TvRecyclerView tvRecyclerView, View view, int position) {
                }

                @Override
                public void onItemSelected(TvRecyclerView tvRecyclerView, View view, int position) {
                }

                @Override
                public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                    if (homeAppsAdapter != null) homeAppsAdapter.onItemClick(position);
                }
            });
            homeAppsAdapter.refresh();
        } catch (Throwable t) {
            App.trace("initAppsGrid异常: " + t.getMessage());
        }
    }

    /** v2.1.65：云月TV风五张功能卡（深蓝底+薄荷绿焦点+品牌色图标块竖排）。
     *  历史/收藏移入底部宫格，设置走顶栏原有入口。 */
    private void buildHomeTabs() {
        try {
            LinearLayout bar = findViewById(R.id.homeTabBar);
            if (bar == null) return;
            bar.removeAllViews();
            // {标题, 图标, 品牌色, 动作}——品牌色取云月原型：影视红/直播绿/短剧橙/央视频蓝/搜索紫
            java.util.List<Object[]> tabs = new java.util.ArrayList<>();
            tabs.add(new Object[]{"影视", R.drawable.icon_film, 0xFFF5564B, (Runnable) () -> showHomeMode(false)});
            // v2.1.140（统一直播口）：电视直播/央视频/IPTV 三胶囊收敛为一——
            // 按设置→直播入口路由：2=IPTV（默认）/1=电视直播/0=央视频
            tabs.add(new Object[]{"直播", R.drawable.hm_live, 0xFF3DDC84, (Runnable) () -> {
                int m = Hawk.get(HawkConfig.LIVE_ENTRY_MODE, 2);
                if (m == 2) {
                    startActivity(new Intent(HomeActivity.this, IptvLiveActivity.class));
                } else if (m == 1) {
                    try { ApiConfig.get().ensureLiveGroups(); } catch (Throwable ignored) { }
                    jumpActivity(LivePlayActivity.class);
                } else {
                    Intent it = new Intent(HomeActivity.this, YangshipinLiveActivity.class);
                    it.putExtra("pid", YspApi.getLastPid());
                    startActivity(it);
                }
            }});
            // v2.1.145：短剧/红果频道后台可隐藏（默认显示）
            if (com.github.tvbox.osc.study.StudyStore.get().isDuanjuVisible())
                tabs.add(new Object[]{"短剧", R.drawable.icon_duanju, 0xFFFF9130, (Runnable) () ->
                        com.github.tvbox.osc.api.DuanjuLaunch.start(HomeActivity.this)});
            if (com.github.tvbox.osc.study.StudyStore.get().isHongguoVisible())
                tabs.add(new Object[]{"红果短剧", R.drawable.icon_duanju, 0xFFE53935, (Runnable) () ->
                        com.github.tvbox.osc.ui.activity.HongguoHomeActivity.start(com.github.tvbox.osc.ui.activity.HomeActivity.this)});
            // v2.1.142：学习/传输频道（家长后台推送作业图片/推送文件装APK），默认显示、后台可隐藏
            if (com.github.tvbox.osc.study.StudyStore.get().isStudyChannelVisible())
                tabs.add(new Object[]{"学习", R.drawable.icon_film, 0xFF7EE2A1, (Runnable) () ->
                        startActivity(new Intent(HomeActivity.this, com.github.tvbox.osc.study.StudyActivity.class))});
            if (com.github.tvbox.osc.study.StudyStore.get().isTransferChannelVisible())
                tabs.add(new Object[]{"传输", R.drawable.icon_film, 0xFF58A6FF, (Runnable) () ->
                        startActivity(new Intent(HomeActivity.this, com.github.tvbox.osc.study.TransferActivity.class))});
            tabs.add(new Object[]{"搜索", R.drawable.hm_search, 0xFFB57CFF, (Runnable) () -> jumpActivity(SearchActivity.class)});
            // v2.1.109 桌面化：88dp 图标大卡 → 34dp 胶囊（对齐设计稿胶囊导航）。
            // 四态视觉全部由 bg_nav_pill selector 自动处理：
            //   常态=半透明深底 / 焦点=白描边+提亮层 / 选中=青绿实底（本页无选中态，点击即跳走）。
            // 字色 nav_text_color 同步 selector；纯文字无图标（对齐设计稿）。
            int gap = AutoSizeUtils.dp2px(this, 10.0f);
            for (Object[] tab : tabs) {
                String title = (String) tab[0];
                Runnable action = (Runnable) tab[3];

                TextView pill = new TextView(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.height = AutoSizeUtils.dp2px(this, 30.0f);
                lp.leftMargin = gap;
                lp.gravity = android.view.Gravity.CENTER_VERTICAL;
                pill.setLayoutParams(lp);
                pill.setMinWidth(AutoSizeUtils.dp2px(this, 76.0f));
                pill.setGravity(android.view.Gravity.CENTER);
                int padH = AutoSizeUtils.dp2px(this, 15.0f);
                pill.setPadding(padH, 0, padH, 0);
                pill.setText(title);
                pill.setTextSize(15);
                pill.setTypeface(Typeface.DEFAULT_BOLD);
                pill.setMaxLines(1);
                pill.setTextColor(getResources().getColorStateList(R.color.nav_text_color));
                pill.setBackgroundResource(R.drawable.bg_nav_pill);
                pill.setFocusable(true);
                pill.setFocusableInTouchMode(true);
                // v2.1.113：胶囊按下→落大窗（遥控链路：导航→大窗→OK全屏 / →频道列表切台）
                pill.setNextFocusDownId(R.id.yspPlayBox);
                // v2.1.111：焦点轻微放大 1.05（老洪“移过去很漂亮”；
                // bar 已开 clipChildren=false，放大不被裁）
                pill.setOnFocusChangeListener((v, hasFocus) -> {
                    try {
                        v.animate().scaleX(hasFocus ? 1.06f : 1.0f)
                                .scaleY(hasFocus ? 1.06f : 1.0f)
                                .setDuration(120).start();
                    } catch (Throwable ignored) {
                    }
                });
                pill.setOnClickListener(v -> action.run());
                bar.addView(pill);
            }
            // v2.1.155：开屏默认焦点改由 assertDefaultFocus 守卫机制接管
            // （简单 post 一次性落焦会被 doikki VideoView 起播抢焦夺走，真机实案：
            // 开屏 25s 焦点仍为空；详见 onResume/onWindowFocusChanged）
        } catch (Throwable t) {
            App.trace("buildHomeTabs异常: " + t.getMessage());
        }
    }

    // ═══════════════════════ 右侧影视推荐栏（v2.1.101，对齐云月模板右侧下半）═══════════════════════

    /** 影视推荐栏：3 张竖版海报（豆瓣当日热播前 3；与"我的"页共享 Hawk 缓存 home_hot/home_hot_day，
     *  一处请求两处复用）。点击海报跳搜索影片（豆瓣数据无源内 id，与"我的"页热门卡行为一致）；
     *  "更多 ›"跳影视浏览模式（等价首页「影视」卡）。 */
    private void buildHomeRecommend() {
        try {
            LinearLayout row = findViewById(R.id.homeRecommendRow);
            if (row == null) return;
            TextView more = findViewById(R.id.homeRecMore);
            if (more != null) more.setOnClickListener(v -> showHomeMode(false));
            // 当日缓存优先（与 UserFragment.initHomeHotVod 同 key）
            Calendar cal = Calendar.getInstance();
            String today = String.format("%d%d%d", cal.get(Calendar.YEAR),
                    cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DATE));
            if (today.equals(Hawk.get("home_hot_day", ""))) {
                String json = Hawk.get("home_hot", "");
                if (!json.isEmpty()) {
                    List<Movie.Video> hots = parseDoubanHot(json);
                    if (hots != null && !hots.isEmpty()) {
                        renderRecommendCards(row, hots);
                        return;
                    }
                }
            }
            int year = cal.get(Calendar.YEAR);
            String doubanHotURL = "https://movie.douban.com/j/new_search_subjects?sort=U&range=0,10&tags=&playable=1&start=0&year_range=" + year + "," + year;
            OkGo.<String>get(doubanHotURL).headers("User-Agent", UA.random()).execute(new AbsCallback<String>() {
                @Override
                public void onSuccess(Response<String> response) {
                    String netJson = response.body();
                    Hawk.put("home_hot_day", today);
                    Hawk.put("home_hot", netJson);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            List<Movie.Video> hots = parseDoubanHot(netJson);
                            if (hots != null && !hots.isEmpty()) renderRecommendCards(row, hots);
                        }
                    });
                }

                @Override
                public String convertResponse(okhttp3.Response response) throws Throwable {
                    return response.body().string();
                }
            });
        } catch (Throwable t) {
            App.trace("buildHomeRecommend异常: " + t.getMessage());
        }
    }

    /** 豆瓣热播 JSON → Movie.Video 列表（照抄 UserFragment.loadHots 语义；pic 带豆瓣 Referer/UA 后缀） */
    private List<Movie.Video> parseDoubanHot(String json) {
        List<Movie.Video> result = new ArrayList<>();
        try {
            JsonObject infoJson = new Gson().fromJson(json, JsonObject.class);
            JsonArray array = infoJson.getAsJsonArray("data");
            for (JsonElement ele : array) {
                JsonObject obj = (JsonObject) ele;
                Movie.Video vod = new Movie.Video();
                vod.name = obj.get("title").getAsString();
                vod.note = obj.get("rate").getAsString();
                vod.pic = obj.get("cover").getAsString() + "@User-Agent=" + UA.random() + "@Referer=https://www.douban.com/";
                result.add(vod);
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    /** v2.1.119 设计稿 .poster：168x156px → 84x78dp 圆角 10dp；v2.1.154 扩到 4 张
      *  （老洪反馈 3 张太少；4×84dp+3×10dp 间距在右栏宽度内正好铺满）：
      *  右上评分角标 + 底部片名条；焦点放大 1.06+暖橙描边；点击跳搜索该影片。 */
    private void renderRecommendCards(LinearLayout row, List<Movie.Video> hots) {
        try {
            row.removeAllViews();
            int count = Math.min(4, hots.size());
            int gap = AutoSizeUtils.dp2px(this, 10.0f);
            int cardW = AutoSizeUtils.dp2px(this, 84.0f);
            int cardH = AutoSizeUtils.dp2px(this, 78.0f);
            for (int i = 0; i < count; i++) {
                Movie.Video vod = hots.get(i);
                FrameLayout card = new FrameLayout(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardW, cardH);
                if (i > 0) lp.leftMargin = gap;
                card.setLayoutParams(lp);
                // v2.1.119：暖橙焦点 + 内容圆角裁切（海报圆角 12dp 对齐描边）
                card.setBackgroundResource(R.drawable.shape_focus_warm);
                try {
                    card.setOutlineProvider(new android.view.ViewOutlineProvider() {
                        @Override
                        public void getOutline(android.view.View view, android.graphics.Outline outline) {
                            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                                    AutoSizeUtils.dp2px(HomeActivity.this, 12.0f));
                        }
                    });
                    card.setClipToOutline(true);
                } catch (Throwable ignored) {
                }
                card.setFocusable(true);
                card.setFocusableInTouchMode(true);
                // v2.1.126：推荐卡按下→落应用宫格（动态卡跳出时框架 focusSearch 不稳，显式钉目标）
                card.setNextFocusDownId(R.id.mGridViewApps);

                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                ImgUtil.load(vod.pic, iv, 8);
                card.addView(iv);

                // 右上评分角标（黄字半透明黑底，对齐模板）
                TextView rate = new TextView(this);
                rate.setText(vod.note);
                rate.setTextColor(0xFFFFD166);
                rate.setTextSize(11);
                rate.setBackgroundColor(0x99000000);
                int rPadH = AutoSizeUtils.dp2px(this, 5.0f);
                int rPadV = AutoSizeUtils.dp2px(this, 2.0f);
                rate.setPadding(rPadH, rPadV, rPadH, rPadV);
                FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.TOP | android.view.Gravity.END);
                rlp.topMargin = AutoSizeUtils.dp2px(this, 6.0f);
                rlp.rightMargin = AutoSizeUtils.dp2px(this, 6.0f);
                card.addView(rate, rlp);

                // 底部片名条（半透明黑底白字单行）
                TextView name = new TextView(this);
                name.setText(vod.name);
                name.setTextColor(0xFFFFFFFF);
                name.setTextSize(12);
                name.setMaxLines(1);
                name.setEllipsize(TextUtils.TruncateAt.END);
                int nPadH = AutoSizeUtils.dp2px(this, 7.0f);
                int nPadV = AutoSizeUtils.dp2px(this, 4.0f);
                name.setPadding(nPadH, nPadV, nPadH, nPadV);
                name.setBackgroundColor(0xCC000000);
                card.addView(name, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.BOTTOM));

                // 点击：跳搜索该影片（豆瓣无源内 id；与"我的"页热门卡一致）
                card.setOnClickListener(v -> {
                    Intent newIntent;
                    if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, false)) {
                        newIntent = new Intent(HomeActivity.this, FastSearchActivity.class);
                    } else {
                        newIntent = new Intent(HomeActivity.this, SearchActivity.class);
                    }
                    newIntent.putExtra("title", vod.name);
                    newIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    startActivity(newIntent);
                });
                card.setOnFocusChangeListener((v, hasFocus) ->
                        v.animate().scaleX(hasFocus ? 1.06f : 1.0f).scaleY(hasFocus ? 1.06f : 1.0f)
                                .setDuration(200).start());
                row.addView(card);
            }
        } catch (Throwable t) {
            App.trace("renderRecommendCards异常: " + t.getMessage());
        }
    }

    /** 宫格条目 */
    class AppEntry {
        String title;
        int iconRes;         // 内置图标资源
        Drawable iconDrawable; // 自定义应用图标
        String pkg;          // 自定义应用包名
        boolean isAdd;       // 加号管理项
        Runnable action;

        AppEntry(String title, int iconRes, Runnable action) {
            this.title = title;
            this.iconRes = iconRes;
            this.action = action;
        }
    }

    /** 常用应用宫格适配器：8个内置入口 + 自定义应用 + 加号 */
    class HomeAppsAdapter extends RecyclerView.Adapter<HomeAppsAdapter.Holder> {
        private final List<AppEntry> items = new ArrayList<>();

        void refresh() {
            items.clear();
            // v2.1.120 halo 移植（老洪拍板 Dock 9 列）：第 1 位=设置磁贴（顶栏齿轮双入口保留）
            items.add(new AppEntry("设置", R.drawable.hm_settings, () -> jumpActivity(SettingActivity.class)));
            // v2.1.65：历史/收藏移入宫格（Tab 栏精简为云月五张功能卡）
            items.add(new AppEntry("历史", R.drawable.hm_history, () -> jumpActivity(HistoryActivity.class)));
            items.add(new AppEntry("收藏", R.drawable.hm_fav, () -> jumpActivity(CollectActivity.class)));
            // 自定义应用
            for (String pkg : getSavedCustomApps()) {
                if (TextUtils.isEmpty(pkg)) continue;
                AppEntry e = new AppEntry(getAppName(pkg), 0, () -> launchApp(pkg));
                e.pkg = pkg;
                e.iconDrawable = getAppIcon(pkg);
                items.add(e);
            }
            // 加号（添加/移除管理）
            AppEntry add = new AppEntry("＋ 添加", 0, () -> showManageAppsDialog());
            add.isAdd = true;
            items.add(add);
            // v2.1.166：列数=应用数（单行均分铺满 Dock 整行）
            if (mGridViewApps != null
                    && mGridViewApps.getLayoutManager() instanceof V7GridLayoutManager) {
                ((V7GridLayoutManager) mGridViewApps.getLayoutManager())
                        .setSpanCount(Math.max(1, Math.min(items.size(), 9)));
            }
            notifyDataSetChanged();
        }

        void onItemClick(int position) {
            if (position < 0 || position >= items.size()) return;
            AppEntry e = items.get(position);
            if (e.action != null) e.action.run();
        }

        @Override
        public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
            // v2.1.166（老洪定稿：布局同原玻璃 Dock，图标铺满格子，名称焦点时显示）：
            // 行高 64dp（原 68dp 微收）；iconBox 宽=格宽（MATCH_PARENT，列数=应用数均分
            // Dock 整行），常态半透明白卡片、焦点暖橙光晕（bg_app_tile_atv）；图标
            // FIT_CENTER 撑满格子（留 2dp 边距）；名字条内嵌 iconBox 底部深色条，
            // 常态 GONE、焦点停留时显示（bind 挂 onFocusChange）；放大动画 1.14 保留。
            android.content.Context ctx = parent.getContext();
            FrameLayout item = new FrameLayout(ctx);
            item.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AutoSizeUtils.dp2px(ctx, 64)));
            final FrameLayout iconBox = new FrameLayout(ctx);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            iconBox.setLayoutParams(blp);
            iconBox.setBackgroundResource(R.drawable.bg_app_tile_atv);
            int pad = AutoSizeUtils.dp2px(ctx, 2.0f);
            iconBox.setPadding(pad, pad, pad, pad);
            iconBox.setFocusable(true);
            iconBox.setFocusableInTouchMode(true);
            item.addView(iconBox);
            ImageView iv = new ImageView(ctx);
            iv.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iconBox.addView(iv);
            // 名字条：内嵌 iconBox 底部深色条，焦点停留时显示（常态 GONE）
            TextView tv = new TextView(ctx);
            FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.BOTTOM);
            nlp.leftMargin = pad;
            nlp.rightMargin = pad;
            nlp.bottomMargin = pad;
            tv.setLayoutParams(nlp);
            tv.setGravity(android.view.Gravity.CENTER);
            tv.setBackgroundColor(0xCC14141E);
            tv.setTextColor(0xFFF2F6FB);
            tv.setTextSize(10);
            tv.setMaxLines(1);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setVisibility(View.GONE);
            iconBox.addView(tv);
            // 加号项：icon 中央大＋（bind 时按 isAdd 切换）
            TextView plus = new TextView(ctx);
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER);
            plus.setLayoutParams(plp);
            plus.setText("＋");
            plus.setTextSize(22);
            plus.setTextColor(0xFFFFC680);
            iconBox.addView(plus);
            return new Holder(item, iconBox, tv, iv, plus);
        }

        @Override
        public void onBindViewHolder(Holder holder, int position) {
            AppEntry e = items.get(position);
            TextView tv = holder.nameTv;
            tv.setText(e.isAdd ? "添加" : e.title);
            tv.setTextColor(e.isAdd ? 0xFFFFC680 : 0xFFF2F6FB);
            Drawable d = null;
            if (e.iconDrawable != null) {
                d = e.iconDrawable;
            } else if (e.iconRes != 0) {
                try {
                    d = getResources().getDrawable(e.iconRes);
                } catch (Throwable ignored) {
                }
            }
            ImageView iv = holder.iconIv;
            if (e.isAdd) {
                iv.setImageDrawable(null);   // 加号项无图标，icon 中央大＋
                holder.plusTv.setVisibility(View.VISIBLE);
            } else {
                holder.plusTv.setVisibility(View.GONE);
                if (d != null) {
                    try {
                        if (e.iconRes != 0 && !e.isAdd)
                            d.setColorFilter(0xFFFFC680, android.graphics.PorterDuff.Mode.SRC_ATOP);   // v2.1.119 内置项暖橙
                        iv.setImageDrawable(d);
                    } catch (Throwable ignored) {
                    }
                } else {
                    iv.setImageDrawable(null);
                }
            }
            // v2.1.166（老洪定稿）：名称焦点停留时显示——iconBox 获焦显示底部名字条，
            // 离焦消失；获焦同时轻微放大 1.06（卡片窄高比下 1.14 会溢出 Dock 邻格，
            // 1.06 保留动感不遮邻；复用 holder 防多 listener；iconBox 尺寸固定，
            // GONE↔VISIBLE 不改布局参数，无 relayout 副作用）
            final FrameLayout ib = holder.iconBox;
            ib.setOnFocusChangeListener((v, hasFocus) -> {
                tv.setVisibility(hasFocus ? View.VISIBLE : View.GONE);
                holder.itemView.animate().scaleX(hasFocus ? 1.06f : 1.0f)
                        .scaleY(hasFocus ? 1.06f : 1.0f).setDuration(180).start();
            });
            tv.setVisibility(ib.hasFocus() ? View.VISIBLE : View.GONE);
            // v2.1.166：焦点在 iconBox 上（itemView 不再 focusable），点击挂 iconBox；
            // itemView 的监听保留双保险（触摸屏场景 TvRecyclerView 回调）
            holder.iconBox.setOnClickListener(v -> {
                if (e.action != null) e.action.run();
            });
            holder.itemView.setOnClickListener(v -> {
                if (e.action != null) e.action.run();
            });
            holder.itemView.setOnLongClickListener(v -> {
                if (e.pkg != null) {
                    // 自定义应用长按 = 移除
                    new android.app.AlertDialog.Builder(HomeActivity.this)
                            .setTitle("移除自定义应用")
                            .setMessage("确定移除\"" + e.title + "\"？")
                            .setPositiveButton("移除", (d2, w) -> {
                                List<String> saved = getSavedCustomApps();
                                saved.remove(e.pkg);
                                saveCustomApps(saved);
                                if (homeAppsAdapter != null) homeAppsAdapter.refresh();
                                Toast.makeText(HomeActivity.this, "已移除：" + e.title, Toast.LENGTH_SHORT).show();
                            })
                            .setNegativeButton("取消", null)
                            .show();
                    return true;
                }
                return false;
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            TextView nameTv;
            ImageView iconIv;
            TextView plusTv;
            FrameLayout iconBox;   // v2.1.165：焦点承接块（暖橙光晕只框图标）

            Holder(View itemView, FrameLayout iconBox, TextView tv, ImageView iv, TextView plus) {
                super(itemView);
                this.iconBox = iconBox;
                this.nameTv = tv;
                this.iconIv = iv;
                this.plusTv = plus;
            }
        }
    }

    private List<String> getSavedCustomApps() {
        List<String> list = Hawk.get(HOME_CUSTOM_APPS, new ArrayList<String>());
        return list == null ? new ArrayList<>() : list;
    }

    private void saveCustomApps(List<String> list) {
        Hawk.put(HOME_CUSTOM_APPS, list);
    }

    private String getAppName(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return (String) pm.getApplicationLabel(ai);
        } catch (Throwable t) {
            return pkg;
        }
    }

    private Drawable getAppIcon(String pkg) {
        try {
            return getPackageManager().getApplicationIcon(pkg);
        } catch (Throwable t) {
            return null;
        }
    }

    private void launchApp(String pkg) {
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent != null) {
                startActivity(intent);
            } else {
                Toast.makeText(this, "无法启动该应用", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(this, "启动失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 加号：管理自定义应用（添加 / 移除）。
     *  v2.1.112：默认列表只收第三方应用（v2.1.111 放开系统应用后 272 个候选，
     *  预装垃圾全跑出来，老洪实案反馈“还是跑出添加源出来了”）；
     *  系统/预装工具（奕成天加源等）收进独立二级入口，需要时再进。 */
    private void showManageAppsDialog() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("管理自定义应用")
                .setItems(new String[]{"＋ 添加新应用", "＋ 添加系统/预装应用", "－ 移除已添加"}, (d, which) -> {
                    if (which == 0) showPickAppDialog(false);
                    else if (which == 1) showPickAppDialog(true);
                    else showRemoveAppDialog();
                })
                .show();
    }

    /** 从已安装应用中选择添加。
     *  v2.1.112：includeSystem=true 时才列出系统/预装应用（二级入口专用，
     *  排后+名字带「（系统）」标注）；默认 false 只列第三方，列表干净。 */
    private void showPickAppDialog(boolean includeSystem) {
        final List<AppInfo> apps = getInstallableApps(includeSystem);
        if (apps.isEmpty()) {
            Toast.makeText(this, "没有可添加的应用", Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> already = getSavedCustomApps();
        final List<AppInfo> candidates = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (AppInfo app : apps) {
            if (already.contains(app.getPack())) continue;
            candidates.add(app);
            names.add(app.getName());
        }
        if (candidates.isEmpty()) {
            Toast.makeText(this, "已全部添加", Toast.LENGTH_SHORT).show();
            return;
        }
        SelectDialog<String> dialog = new SelectDialog<>(this);
        // v2.1.119 修 bug：老张实案"添加列表第一行左边第一条应用点击没反应"——
        // SelectDialog 把无默认选中(-1)归一成 0，首项被当"已勾选"拦截点击。
        // 添加/移除列表无选中概念，关闭勾选显示与拦截，全部条目可点。
        dialog.setItemCheckDisplay(false);
        TvRecyclerView list = dialog.findViewById(R.id.list);
        list.setLayoutManager(new V7GridLayoutManager(this, 3));
        ConstraintLayout clRoot = dialog.findViewById(R.id.cl_root);
        ViewGroup.LayoutParams clp = clRoot.getLayoutParams();
        clp.width = AutoSizeUtils.mm2px(this, 700);
        clRoot.setLayoutParams(clp);
        dialog.setTip((includeSystem ? "添加系统/预装应用（" : "添加自定义应用（")
                + candidates.size() + "个可选）");
        dialog.setAdapter(list, new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                dialog.dismiss();
                if (pos >= 0 && pos < candidates.size()) {
                    List<String> saved = getSavedCustomApps();
                    saved.add(candidates.get(pos).getPack());
                    saveCustomApps(saved);
                    if (homeAppsAdapter != null) homeAppsAdapter.refresh();
                    Toast.makeText(HomeActivity.this, "已添加：" + candidates.get(pos).getName(), Toast.LENGTH_SHORT).show();
                }
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, new DiffUtil.ItemCallback<String>() {
            @Override
            public boolean areItemsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }

            @Override
            public boolean areContentsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }
        }, names, -1);
        dialog.show();
    }

    /** 移除已添加的自定义应用 */
    private void showRemoveAppDialog() {
        List<String> pkgs = getSavedCustomApps();
        if (pkgs.isEmpty()) {
            Toast.makeText(this, "还没有自定义应用", Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> names = new ArrayList<>();
        for (String pkg : pkgs) names.add(getAppName(pkg));
        SelectDialog<String> dialog = new SelectDialog<>(this);
        // v2.1.119 修 bug：老张实案"添加列表第一行左边第一条应用点击没反应"——
        // SelectDialog 把无默认选中(-1)归一成 0，首项被当"已勾选"拦截点击。
        // 添加/移除列表无选中概念，关闭勾选显示与拦截，全部条目可点。
        dialog.setItemCheckDisplay(false);
        TvRecyclerView list = dialog.findViewById(R.id.list);
        list.setLayoutManager(new V7GridLayoutManager(this, 3));
        ConstraintLayout clRoot = dialog.findViewById(R.id.cl_root);
        ViewGroup.LayoutParams clp = clRoot.getLayoutParams();
        clp.width = AutoSizeUtils.mm2px(this, 700);
        clRoot.setLayoutParams(clp);
        dialog.setTip("移除已添加（" + pkgs.size() + "个，点击移除）");
        dialog.setAdapter(list, new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                dialog.dismiss();
                if (pos >= 0 && pos < pkgs.size()) {
                    List<String> saved = getSavedCustomApps();
                    saved.remove(pkgs.get(pos));
                    saveCustomApps(saved);
                    if (homeAppsAdapter != null) homeAppsAdapter.refresh();
                    Toast.makeText(HomeActivity.this, "已移除：" + names.get(pos), Toast.LENGTH_SHORT).show();
                }
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, new DiffUtil.ItemCallback<String>() {
            @Override
            public boolean areItemsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }

            @Override
            public boolean areContentsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }
        }, names, -1);
        dialog.show();
    }

    /** 已安装的第三方可启动应用（排除系统应用和自身） */
    /** v2.1.112：候选清单（includeSystem=false 只列第三方应用，保持精选干净；
     *  true 时追加系统/预装应用并标「（系统）」排后——老电视预装工具如
     *  「奕成天加源」只能从这里进）。必须保留“有桌面入口”硬条件（点不开的不能加）。 */
    private List<AppInfo> getInstallableApps(boolean includeSystem) {
        List<AppInfo> items = new ArrayList<>();
        List<AppInfo> sysItems = new ArrayList<>();
        try {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            for (ApplicationInfo app : apps) {
                if (pm.getLaunchIntentForPackage(app.packageName) == null) continue;
                if (app.packageName.equals(getPackageName())) continue;
                if ((app.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) continue;
                if ((app.flags & ApplicationInfo.FLAG_SYSTEM) != 0) {
                    if (includeSystem) sysItems.add(AppInfo.get(app));
                } else {
                    items.add(AppInfo.get(app));
                }
            }
            for (AppInfo si : sysItems) {
                si.name = si.name + "（系统）";
                items.add(si);
            }
        } catch (Throwable ignored) {
        }
        return items;
    }
}
