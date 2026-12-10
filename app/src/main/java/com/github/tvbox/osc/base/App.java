package com.github.tvbox.osc.base;

import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import androidx.core.os.HandlerCompat;
import androidx.multidex.MultiDexApplication;

import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.JsLoader;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.callback.EmptyCallback;
import com.github.tvbox.osc.api.DuanjuProcess;
import com.github.tvbox.osc.callback.LoadingCallback;
import com.github.tvbox.osc.data.AppDataManager;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.util.EpgUtil;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LocaleHelper;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.SubtitleHelper;
import com.hjq.permissions.XXPermissions;
import com.kingja.loadsir.core.LoadSir;
import com.orhanobut.hawk.Hawk;
import com.p2p.P2PClass;
import com.whl.quickjs.android.QuickJSLoader;
import com.yanzhenjie.andserver.AndServer;
import com.yanzhenjie.andserver.Server;

import java.io.File;
import java.util.concurrent.TimeUnit;

import io.github.inflationx.calligraphy3.CalligraphyConfig;
import io.github.inflationx.calligraphy3.CalligraphyInterceptor;
import io.github.inflationx.viewpump.ViewPump;
import me.jessyan.autosize.AutoSize;
import me.jessyan.autosize.AutoSizeConfig;
import me.jessyan.autosize.unit.Subunits;

/**
 * @author pj567
 * @date :2020/12/17
 * @description:
 */
public class App extends MultiDexApplication {
    private static App instance;
    private static P2PClass p;
    public static String burl;
    private static String dashData;
    public static ViewPump viewPump = null;
    private static Server server = null;
    private final Handler handler;

    public App() {
        instance = this;
        handler = HandlerCompat.createAsync(Looper.getMainLooper());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // ═══ v2.1.133（老洪实案①）：:hongguo 进程最小集早退——红果频道秒退修复 ═══
        // 红果三页（HongguoHome/Detail/Play）挂 :hongguo 进程，App.onCreate 若全套重跑，
        // 低配盒子新进程要重载 Ijk/QuickJS 等全部 so（内存峰值秒退主因）；且下面一串
        // （SubtitleHelper/OkGo/EPG/ControlManager/DB/LoadSir/PlayerHelper/QuickJS/清缓存）
        // 在红果链零引用。早退只保留红果链硬依赖：崩溃捕获+trace（排障）、Hawk
        // （BaseActivity 主题/语言、HongguoPlayerCore 渲染档）、AutoSize+屏幕修正
        // （BaseActivity.getResources 密度换算）。对齐菲凡聚合 :hongguo 零负担模式。
        if (DuanjuProcess.isHongguo()) {
            trace("App.onCreate开始[:hongguo]");
            try {
                trace("版本: " + com.github.tvbox.osc.BuildConfig.VERSION_NAME
                        + " (" + com.github.tvbox.osc.BuildConfig.VERSION_CODE + ")");
            } catch (Throwable ignored) {
            }
            installCrashHandler();
            trace("崩溃捕获器已装[:hongguo]");
            // v2.1.185：V5 自签通道硬依赖——Prefers 走 Init.context()，:hongguo
            // 最小集没 Init.set 时 V5Register 注册即 NPE（真机 trace 实锤
            // 「WeakReference.get() on a null」→ V5 设备注册失败全链降级）
            com.github.catvod.Init.set(this);
            initParams();
            initLocale();
            // v2.1.134（实案②真因）：InitProvider 无 android:process 属性 → :hongguo 进程
            // 恒不装 provider → AutoSize 恒未 init → 一进红果页 BaseActivity.getResources
            // 密度换算即 NPE「Please call AutoSizeConfig#init() first」（133 只做配置没 init）。
            // checkAndInit 与 InitProvider.onCreate 字节码同款且幂等，主进程重复调用零副作用。
            AutoSize.checkAndInit(this);
            trace("AutoSize.init完成[:hongguo]");
            AutoSizeConfig.getInstance().setCustomFragment(true).getUnitsManager()
                    .setSupportDP(false)
                    .setSupportSP(false)
                    .setSupportSubunits(Subunits.MM);
            // 同款 Android 14+ 竖屏宽高修正（BaseActivity 密度依赖，必带）
            int screenWidth = AutoSizeConfig.getInstance().getScreenWidth();
            int screenHeight = AutoSizeConfig.getInstance().getScreenHeight();
            if (screenWidth < screenHeight) {
                AutoSizeConfig.getInstance().setScreenWidth(screenHeight);
                AutoSizeConfig.getInstance().setScreenHeight(screenWidth);
            }
            trace("App.onCreate完成[:hongguo最小集]");
            return;
        }
        // ═══ v2.1.146（方案B）：:watch 整机守护进程最小集早退 ═══
        // DeviceWatchService/LockActivity 挂 :watch 进程；App.onCreate 只保留
        // 守护链硬依赖：崩溃捕获+trace、Hawk（LockActivity 的 BaseActivity 主题）、
        // AutoSize（BaseActivity 密度换算）——同 :hongguo 模式，其余（OkGo/EPG/DB/
        // QuickJS/ControlManager 等）在守护链零引用，跳过省内存省启动。
        if (DuanjuProcess.isWatch()) {
            trace("App.onCreate开始[:watch]");
            try {
                trace("版本: " + com.github.tvbox.osc.BuildConfig.VERSION_NAME
                        + " (" + com.github.tvbox.osc.BuildConfig.VERSION_CODE + ")");
            } catch (Throwable ignored) {
            }
            installCrashHandler();
            Hawk.init(this).build(); // LockActivity 主题/语言用
            AutoSize.checkAndInit(this);
            AutoSizeConfig.getInstance().setCustomFragment(true).getUnitsManager()
                    .setSupportDP(false)
                    .setSupportSP(false)
                    .setSupportSubunits(Subunits.MM);
            int sw = AutoSizeConfig.getInstance().getScreenWidth();
            int sh = AutoSizeConfig.getInstance().getScreenHeight();
            if (sw < sh) {
                AutoSizeConfig.getInstance().setScreenWidth(sh);
                AutoSizeConfig.getInstance().setScreenHeight(sw);
            }
            trace("App.onCreate完成[:watch最小集]");
            return;
        }
        // 不再启动时删除 fftv_trace.txt——HongguoLaunch.lastSessionTail 按"最后一次 HG enter"定位，
        // 启动即删会把上次红果会话的断点证据清掉，导致"上次启动中断"诊断永远读不到（v2.1.55 实案）
        trace("App.onCreate开始");
        try {
            trace("版本: " + com.github.tvbox.osc.BuildConfig.VERSION_NAME
                    + " (" + com.github.tvbox.osc.BuildConfig.VERSION_CODE + ")");
        } catch (Throwable ignored) {
        }
        installCrashHandler();
        trace("崩溃捕获器已装");
        SubtitleHelper.initSubtitleColor(this);
        initParams();
        // takagen99 : Initialize Locale
        initLocale();
        // OKGo
        OkGoHelper.init();
        // 闭关检查模式
        XXPermissions.setCheckMode(false);
        // Get EPG Info
        EpgUtil.init();
        // 初始化Web服务器
        ControlManager.init(this);
        // v2.1.188：DLNA 投屏接收端（替代已卸载的 TCL 多屏互动广告版）——
        // 后台线程起 SSDP+HTTP+SOAP 服务，手机 B站/腾讯/爱奇艺点「TV」发现"非凡TV"
        new Thread(() -> {
            try {
                com.github.tvbox.osc.cast.CastServer.get().start(instance);
            } catch (Throwable t) {
                trace("CastServer启动失败: " + t);
            }
        }, "fftv-cast-boot").start();
        // v2.1.190（老洪实案：孩子退出非凡TV改看云视听，家长面板 9978 进不去）：
        // 面板/远程服务器从 HomeActivity 挪到主进程 onCreate——旧版只有 HomeActivity
        // 启动它；开机后主进程被系统查杀、复活链只拉回进程没有 Activity，
        // RemoteServer(9978) 随之死透，家长面板断连。挪到这里进程只要活着面板就在；
        // startServer/startWebserver 均幂等（已起直接 return），HomeActivity 重进不双起。
        try {
            if (!(DuanjuProcess.isWatch() || DuanjuProcess.isHongguo())) {
                ControlManager.get().startServer();
                startWebserver();
            }
        } catch (Throwable t) {
            trace("App.onCreate 面板服务器启动失败: " + t);
        }
        //初始化数据库
        AppDataManager.init();
        LoadSir.beginBuilder()
                .addCallback(new EmptyCallback())
                .addCallback(new LoadingCallback())
                .commit();
        AutoSizeConfig.getInstance().setCustomFragment(true).getUnitsManager()
                .setSupportDP(false)
                .setSupportSP(false)
                .setSupportSubunits(Subunits.MM);
        // 修复 Android 14+：冷启动时 ScreenUtils 可能获取到竖屏宽度，导致 xdpi 计算错误、UI 变小
        int screenWidth = AutoSizeConfig.getInstance().getScreenWidth();
        int screenHeight = AutoSizeConfig.getInstance().getScreenHeight();
        if (screenWidth < screenHeight) {
            AutoSizeConfig.getInstance().setScreenWidth(screenHeight);
            AutoSizeConfig.getInstance().setScreenHeight(screenWidth);
        }
        PlayerHelper.init();

        // Delete Cache
        /*File dir = getCacheDir();
        FileUtils.recursiveDelete(dir);
        dir = getExternalCacheDir();
        FileUtils.recursiveDelete(dir);*/

        FileUtils.cleanPlayerCache();

        // Add JS support
        QuickJSLoader.init();
        // v2.1.143：应用内限时管控（前台秒级扣时 + 到点锁页）
        com.github.tvbox.osc.study.TimeKeeper.get().init();
        // v2.1.146（方案B）：Hawk 旧限时数据一次性迁移到共享 prefs；按开关拉起 :watch 整机守护
        com.github.tvbox.osc.study.StudyTime.migrateFromHawkIfNeeded();
        com.github.tvbox.osc.study.TimeKeeper.get().syncDeviceWatch();
        trace("App.onCreate完成");

        // add font support, my tv embed font not include emoji
        String extStorageDir = Environment.getExternalStorageDirectory().getAbsolutePath();
        File fontFile = new File(extStorageDir + "/tvbox.ttf");
        if (fontFile.exists()) {
            viewPump = ViewPump.builder()
                    .addInterceptor(new CalligraphyInterceptor(
                            new CalligraphyConfig.Builder()
                                    .setDefaultFontPath(fontFile.getAbsolutePath())
                                    .setFontAttrId(R.attr.fontPath)
                                    .build()))
                    .build();
        }
    }

    public static P2PClass getp2p() {
        try {
            if (p == null) {
                p = new P2PClass(FileUtils.getExternalCachePath());
            }
            return p;
        } catch (Exception e) {
            LOG.e(e.toString());
            return null;
        }
    }


    private void initParams() {
        // Hawk
        Hawk.init(this).build();
        Hawk.put(HawkConfig.DEBUG_OPEN, false);

        // 首页选项
        putDefault(HawkConfig.HOME_SHOW_SOURCE, true);       //数据源显示: true=开启, false=关闭
        putDefault(HawkConfig.HOME_SEARCH_POSITION, false);  //按钮位置-搜索: true=上方, false=下方
        putDefault(HawkConfig.HOME_MENU_POSITION, true);     //按钮位置-设置: true=上方, false=下方
        putDefault(HawkConfig.HOME_REC, 1);                  //推荐: 0=豆瓣热播, 1=站点推荐, 2=观看历史
        putDefault(HawkConfig.HOME_NUM, 4);                  //历史条数: 0=20条, 1=40条, 2=60条, 3=80条, 4=100条
        // 播放器选项
        putDefault(HawkConfig.SHOW_PREVIEW, true);           //窗口预览: true=开启, false=关闭
        putDefault(HawkConfig.PLAY_SCALE, 0);                //画面缩放: 0=默认, 1=16:9, 2=4:3, 3=填充, 4=原始, 5=裁剪
        putDefault(HawkConfig.BACKGROUND_PLAY_TYPE, 0);      //后台：0=关闭, 1=开启, 2=画中画
        putDefault(HawkConfig.PLAY_TYPE, 1);                 //播放器: 0=系统, 1=IJK, 2=Exo, 3=MX, 4=Reex, 5=Kodi
        putDefault(HawkConfig.IJK_CODEC, "硬解码");           //IJK解码: 软解码, 硬解码
        // 系统选项
        putDefault(HawkConfig.HOME_LOCALE, 0);               //语言: 0=中文, 1=英文
        putDefault(HawkConfig.THEME_SELECT, 0);              //主题: 0=奈飞, 1=哆啦, 2=百事, 3=鸣人, 4=小黄, 5=八神, 6=樱花
        putDefault(HawkConfig.SEARCH_VIEW, 1);               //搜索展示: 0=文字列表, 1=缩略图
        putDefault(HawkConfig.PARSE_WEBVIEW, true);          //嗅探Webview: true=系统自带, false=XWalkView
        putDefault(HawkConfig.DOH_URL, 0);                   //安全DNS: 0=关闭, 1=腾讯, 2=阿里, 3=360, 4=Google, 5=AdGuard, 6=Quad9

        // v2.1.46（老洪拍板）：撤 v2.1.45 的 ijkplayer 全局内核配置，复原 doikki
        // 默认内核（系统 MediaPlayer）——红果短剧链路一直用默认内核且验收正常，
        // 央视频已复原 WebView 版（页面自己播）不再依赖 MyVideoView；保持零改动
    }

    private void initLocale() {
        if (Hawk.get(HawkConfig.HOME_LOCALE, 0) == 0) {
            LocaleHelper.setLocale(App.this, "zh");
        } else {
            LocaleHelper.setLocale(App.this, "");
        }
    }

    public static App getInstance() {
        return instance;
    }

    private void putDefault(String key, Object value) {
        if (!Hawk.contains(key)) {
            Hawk.put(key, value);
        }
    }

    @Override
    public void onTerminate() {
        super.onTerminate();
        JsLoader.destroy();
    }

    public void setDashData(String data) {
        dashData = data;
    }

    public String getDashData() {
        return dashData;
    }

    public static void startWebserver() {
        if (server != null) return;
        server = AndServer
                .webServer(instance)
                .port(12345)
                .timeout(60, TimeUnit.SECONDS)
                .listener(new Server.ServerListener() {
                    @Override
                    public void onStarted() {

                    }

                    @Override
                    public void onStopped() {

                    }

                    @Override
                    public void onException(Exception e) {

                    }
                }).build();
        server.startup();
    }

    public static void post(Runnable runnable) {
        getInstance().handler.post(runnable);
    }

    /** 菲凡TV：启动埋点追踪——双写 trace（每步一行，定位闪退死点）。
     *  内部 files/fftv_trace.txt（传统位置）+ 外部私有目录
     *  /sdcard/Android/data/com.laohong.tv/files/fftv_trace.txt（v2.1.76：文件管理器可直接看到，
     *  用户无需 root/adb 即可发日志排查）。 */
    public static void trace(String tag) {
        String line = tag + " @ " + System.currentTimeMillis() + "\n";
        try {
            File inter = instance.getFilesDir();
            if (!inter.exists()) inter.mkdirs();
            java.io.FileWriter fw = new java.io.FileWriter(new File(inter, "fftv_trace.txt"), true);
            fw.write(line);
            fw.close();
        } catch (Throwable ignored) {
        }
        // v2.1.76：外部私有目录双写（文件管理器可见路径）
        try {
            File ext = instance.getExternalFilesDir(null);
            if (ext != null) {
                if (!ext.exists()) ext.mkdirs();
                java.io.FileWriter fw = new java.io.FileWriter(new File(ext, "fftv_trace.txt"), true);
                fw.write(line);
                fw.close();
            }
        } catch (Throwable ignored) {
        }
    }

    public static void post(Runnable runnable, long delayMillis) {
        getInstance().handler.removeCallbacks(runnable);
        if (delayMillis >= 0) getInstance().handler.postDelayed(runnable, delayMillis);
    }

    /**
     * 菲凡TV：崩溃捕获器——崩溃堆栈写入应用外部私有目录 fftv_crash.txt
     * 路径：/sdcard/Android/data/com.laohong.tv/files/fftv_crash.txt（无需任何权限，绝对可写）
     * 同时写入内部 files 目录备份
     */
    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler defaultHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    java.io.StringWriter sw = new java.io.StringWriter();
                    e.printStackTrace(new java.io.PrintWriter(sw));
                    // 附带 fftv_trace.txt 启动打点（红果会话断点证据链），App 启动不再清 trace 后此快照保底
                    String traceSnap = "";
                    try {
                        // 纯 java.io——java.nio.file.Files 是 API 26+，老电视上会 NoClassDefFoundError
                        File tf = new File(getFilesDir(), "fftv_trace.txt");
                        if (tf.isFile() && tf.length() < 65536) {
                            java.io.BufferedReader tr = new java.io.BufferedReader(new java.io.FileReader(tf));
                            StringBuilder sb = new StringBuilder();
                            String tl;
                            while ((tl = tr.readLine()) != null) sb.append(tl).append('\n');
                            tr.close();
                            traceSnap = "\n---- 启动打点 ----\n" + sb.toString();
                        }
                    } catch (Throwable ignored) {
                    }
                    String body = "\n===== " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date())
                            + " Thread: " + t.getName() + " =====\n" + sw.toString() + traceSnap + "\n";
                    // 双写：外部私有目录（文件管理器可见）+ 内部 files 目录
                    try {
                        File ext = getExternalFilesDir(null);
                        if (ext != null) {
                            if (!ext.exists()) ext.mkdirs();
                            java.io.FileWriter fw = new java.io.FileWriter(new File(ext, "fftv_crash.txt"), true);
                            fw.write(body);
                            fw.close();
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        File inter = getFilesDir();
                        if (!inter.exists()) inter.mkdirs();
                        java.io.FileWriter fw2 = new java.io.FileWriter(new File(inter, "fftv_crash.txt"), true);
                        fw2.write(body);
                        fw2.close();
                    } catch (Throwable ignored) {
                    }
                } catch (Throwable ignored) {
                }
                if (defaultHandler != null) {
                    defaultHandler.uncaughtException(t, e);
                }
            }
        });
    }
}
