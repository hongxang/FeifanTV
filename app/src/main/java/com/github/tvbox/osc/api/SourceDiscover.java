package com.github.tvbox.osc.api;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Toast;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.util.HawkConfig;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.orhanobut.hawk.Hawk;

import java.io.IOException;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.lang.reflect.Type;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 老洪影视·自动搜源引擎
 * 移植自老洪聚合器影视模块 service/routes.js（自动搜源：拉 TVBox 订阅 → 解析 → 连通检测 → 可用全导入）
 * 老洪规则：不加过滤，连得上就要；连不上的不要。
 * <p>
 * 数据结构：
 * - 发现源库（discover_sites）：搜到的可用 CMS 源，启动/配置加载时合并进源列表
 * - 订阅列表（discover_subs）：搜源订阅（内置 19 个，用户可增删/启停）
 * - 更新日志（source_update_log）：手动/自动/上游同步均记录，保留最近 50 条
 */
public class SourceDiscover {

    private static final String TAG = "SourceDiscover";

    // 老洪影视同款 UA（DISCOVER_UA）
    private static final String DISCOVER_UA =
            "Mozilla/5.0 (Linux; Android 11; M2007J3SC) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/77.0.3865.120 Mobile Safari/537.36";
    private static final String UA_OKHTTP = "okhttp/3.15";

    // ─────────────────────────────────────────────────────────────────────────────
    // 内置搜源订阅（与老洪聚合器影视模块完全一致，19 个）
    // ─────────────────────────────────────────────────────────────────────────────
    public static final String[][] BUILTIN_SUBS = {
            {"肥猫", "http://肥猫.net/"},
            {"王二小", "http://new.王二小放牛娃.top"},
            // 公开版：内置发现源清单已清空，自配你的源
            {"老刘备", "https://raw.liucn.cc/box/m.json"},
            {"嗷呜", "http://itv666.cc/aowu/config.webp"},
            {"拾光多仓", "http://xmbjm.fh4u.org/dc.txt"},
            {"挺好分享多仓", "http://ztha.top/TVBox/GYCK.json"},
            {"无名", "https://6800.kstore.vip/fish.json"},
            {"傲舞", "https://9763.kstore.vip/aowu.json"},
            {"ctys", "http://www.cttv.vip/ys/json/ctys.json"},
            {"thdjk", "https://ztha.top/TVBox/thdjk.json"},
            {"gx", "https://pic.12580.wang/f/WnHV/gx.json"},
            {"wmz", "https://8815.kstore.vip/tvbox/wmz"},
            {"newwex", "https://9280.kstore.vip/newwex.json"},
            {"ymshaoer", "https://jihulab.com/ymz1231/xymz/-/raw/main/ymshaoer"},
            {"qiqiv", "http://z.qiqiv.cn/6661"},
            {"老tv", "https://700sjro44343.vicp.fun/eggp/0211/tv.json"},
    };

    // ─────────────────────────────────────────────────────────────────────────────
    // 内置高质量直播源（v1.4.4：Guovin/iptv-api，已测速过滤，1619频道，每天自动更新）
    // v1.4.5：地址改为可在设置里管理（LIVE_SUB_URLS），此处仅作默认值——镜像挂了用户自己换，不用改程序
    // ─────────────────────────────────────────────────────────────────────────────
    public static final String[][] BUILTIN_LIVES = {
            {"Guovin·直连", "https://raw.githubusercontent.com/guovin/iptv-api/gd/output/result.m3u", "https://gh-proxy.com/https://raw.githubusercontent.com/Guovin/iptv-api/refs/heads/master/output/epg/epg.gz"},
            {"Guovin·镜像1", "https://gh-proxy.com/https://raw.githubusercontent.com/guovin/iptv-api/gd/output/result.m3u", "https://gh-proxy.com/https://raw.githubusercontent.com/Guovin/iptv-api/refs/heads/master/output/epg/epg.gz"},
            {"Guovin·镜像2", "https://ghfast.top/https://raw.githubusercontent.com/guovin/iptv-api/gd/output/result.m3u", "https://gh-proxy.com/https://raw.githubusercontent.com/Guovin/iptv-api/refs/heads/master/output/epg/epg.gz"},
            {"Guovin·IPV6", "https://raw.githubusercontent.com/guovin/iptv-api/gd/output/ipv6/result.m3u", "https://gh-proxy.com/https://raw.githubusercontent.com/Guovin/iptv-api/refs/heads/master/output/epg/epg.gz"},
    };
    /** 直播源 EPG（Guovin 节目单） */
    public static final String LIVE_EPG_URL = "https://gh-proxy.com/https://raw.githubusercontent.com/Guovin/iptv-api/refs/heads/master/output/epg/epg.gz";

    /** v1.4.5：取用户配置的直播源地址列表（Hawk 优先，空则用默认 Guovin 地址） */
    public static List<String> getLiveSubUrls() {
        try {
            String json = hawkGetStr(HawkConfig.LIVE_SUB_URLS);
            if (!TextUtils.isEmpty(json)) {
                List<String> urls = GSON.fromJson(json, new TypeToken<List<String>>(){}.getType());
                if (urls != null && !urls.isEmpty()) return urls;
            }
        } catch (Throwable ignored) {
        }
        // 默认：内置 Guovin 地址
        List<String> def = new ArrayList<>();
        for (String[] bl : BUILTIN_LIVES) def.add(bl[1]);
        return def;
    }

    /** v1.4.5：保存直播源地址列表（设置页管理） */
    public static void saveLiveSubUrls(List<String> urls) {
        try {
            Hawk.put(HawkConfig.LIVE_SUB_URLS, GSON.toJson(urls));
        } catch (Throwable t) {
            android.util.Log.e(TAG, "saveLiveSubUrls error: " + t.getMessage());
        }
    }

    /** v1.4.5：恢复默认直播源地址 */
    public static void resetLiveSubUrls() {
        try {
            Hawk.delete(HawkConfig.LIVE_SUB_URLS);
        } catch (Throwable ignored) {
        }
    }

    // 上游订阅清单（awesome-zhuiju-free），直连 + 镜像依次尝试
    private static final String UPSTREAM_RAW = "laoma2053/awesome-zhuiju-free/main/resources/resources.json";
    private static final String[] UPSTREAM_ENDPOINTS = {
            "https://raw.githubusercontent.com/" + UPSTREAM_RAW,
            "https://ghproxy.com/https://raw.githubusercontent.com/" + UPSTREAM_RAW,
            "https://mirror.ghproxy.com/https://raw.githubusercontent.com/" + UPSTREAM_RAW,
            "https://gh-proxy.com/https://raw.githubusercontent.com/" + UPSTREAM_RAW,
            "https://ghfast.top/https://raw.githubusercontent.com/" + UPSTREAM_RAW,
    };

    // ─────────────────────────────────────────────────────────────────────────────
    // 公共数据结构
    // ─────────────────────────────────────────────────────────────────────────────

    /** 搜源订阅 */
    public static class Sub {
        public String label;
        public String url;
        public boolean isActive = true;

        public Sub() {}

        public Sub(String label, String url, boolean isActive) {
            this.label = label;
            this.url = url;
            this.isActive = isActive;
        }
    }

    /** 发现的可用 CMS 源 */
    public static class FoundSite {
        public String key;
        public String name;
        public String api;
        public int type; // 0 xml / 1 json
        public String source; // v2.1.126："bucket"=调度桶源（桶更新整批替换），空=端侧搜源
        public int locked; // v2.1.128：=1 桶下发加密源（名称🧿❤前缀或桶locked:1）

        public FoundSite() {}

        public FoundSite(String name, String api, int type) {
            this.name = name;
            this.api = api;
            this.type = type;
            this.key = "disc_" + md8(api);
        }
    }

    /** 发现的直播源（config 里的 lives 数组项） */
    public static class FoundLive {
        public String name;
        public String url;
        public String epg;
        public int playerType;
        public String source; // v2.1.126："bucket"=调度桶直播源（桶更新整批替换）

        public FoundLive() {}

        public FoundLive(String name, String url, String epg, int playerType) {
            this.name = name;
            this.url = url;
            this.epg = epg;
            this.playerType = playerType;
        }
    }

    /** 更新日志条目 */
    public static class LogEntry {
        public String trigger;
        public long start;
        public long end;
        public int duration;
        public int candidates;
        public int ok;
        public int added;
        public int failedSubs;
        public String msg;

        public LogEntry() {}

        public String summary() {
            String time = new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new java.util.Date(end > 0 ? end : start));
            String trig = "manual".equals(trigger) ? "手动" : "auto".equals(trigger) ? "自动" : "同步";
            return String.format("[%s·%s] %s", trig, time, msg == null ? "" : msg);
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // Gson + TypeToken（解决 Hawk 存取泛型集合的类型擦除问题）
    // ─────────────────────────────────────────────────────────────────────────────
    private static final Gson GSON = new Gson();
    private static final Type TYPE_SUBS = new TypeToken<List<Sub>>(){}.getType();
    private static final Type TYPE_FOUND_SITES = new TypeToken<List<FoundSite>>(){}.getType();
    private static final Type TYPE_FOUND_LIVES = new TypeToken<List<FoundLive>>(){}.getType();
    private static final Type TYPE_LOGS = new TypeToken<List<LogEntry>>(){}.getType();

    // 数据格式版本标记：旧格式数据一次性清理（v1.2.2 前直接存 List 对象，新版本存 JSON 字符串）
    private static final String DATA_VER_KEY = "fftv_data_ver";
    private static final int DATA_VER = 2; // v1.4.4：升版强制清空旧直播源库（之前入库的未检测死源）

    static {
        try {
            com.github.tvbox.osc.base.App.trace("SourceDiscover类加载开始");
            if (Hawk.get(DATA_VER_KEY, 0) != DATA_VER) {
                // 旧格式数据全部清除，避免反序列化类型不匹配闪退
                Hawk.delete(HawkConfig.DISCOVER_SITES);
                Hawk.delete(HawkConfig.DISCOVER_SUBS);
                Hawk.delete(HawkConfig.DISCOVER_LIVES);
                Hawk.delete(HawkConfig.SOURCE_UPDATE_LOG);
                Hawk.delete(HawkConfig.LAST_VERSION_CODE);
                // v1.4.4：清空旧的 LIVE_URL，让新版的 Guovin 内置源自动应用
                Hawk.delete(HawkConfig.LIVE_URL);
                Hawk.delete(HawkConfig.DISCOVER_LIVE_APPLIED);
                Hawk.put(DATA_VER_KEY, DATA_VER);
                android.util.Log.i(TAG, "旧格式搜源数据已清理");
            }
            com.github.tvbox.osc.base.App.trace("SourceDiscover类加载完成");
        } catch (Throwable t) {
            try {
                com.github.tvbox.osc.base.App.trace("SourceDiscover类加载异常: " + t.getMessage());
            } catch (Throwable ignored) {
            }
        }
    }

    /** 安全读取 Hawk 字符串（任何异常都返回空，不崩） */
    private static String hawkGetStr(String key) {
        try {
            Object raw = Hawk.get(key, (Object) "");
            if (raw instanceof String) return (String) raw;
            if (raw != null) return GSON.toJson(raw); // 兼容旧格式（List/Map）转 JSON
        } catch (Throwable ignored) {
        }
        return "";
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 运行状态（供 UI 轮询）
    // ─────────────────────────────────────────────────────────────────────────────
    public static volatile boolean running = false;
    public static volatile String progress = "";
    public static volatile int subsOk = 0;
    public static volatile int subsTotal = 0;
    public static volatile int tested = 0;
    public static volatile int candidates = 0;
    public static volatile int added = 0;
    public static volatile String lastTime = "";
    public static volatile String lastMsg = "";
    /** 诊断：启动时(parseJson)源库→源列表合并结果，状态页展示 */
    public static volatile String startupMergeInfo = "未运行";
    /** 诊断：最近一次源库→源列表合并结果（含弹窗现场合并），状态页展示 */
    public static volatile String lastMergeInfo = "未合并";

    // 搜源主执行器（单线程串行，防重入）
    private static final ExecutorService MAIN_EXEC = Executors.newSingleThreadExecutor();
    // v2.1.134：桶同步专用执行器——独立于搜源 MAIN_EXEC，统的源同步不再被任何长跑饿死（实案③真因）
    private static final ExecutorService BUCKET_EXEC = Executors.newSingleThreadExecutor();
    // 网络执行器（拉订阅/检测共用池，内部再按阶段限流）
    private static final ExecutorService NET_EXEC = Executors.newFixedThreadPool(12);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static volatile OkHttpClient client;

    private static OkHttpClient client() {
        if (client == null) {
            synchronized (SourceDiscover.class) {
                if (client == null) {
                    client = new OkHttpClient.Builder()
                            .connectTimeout(10, TimeUnit.SECONDS)
                            .readTimeout(15, TimeUnit.SECONDS)
                            .writeTimeout(15, TimeUnit.SECONDS)
                            .retryOnConnectionFailure(true)
                            .followRedirects(true)
                            .build();
                }
            }
        }
        return client;
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 订阅列表管理
    // ─────────────────────────────────────────────────────────────────────────────

    /** 取订阅列表：优先用户设置，未设置用内置默认 */
    public static List<Sub> getSubs() {
        String json = hawkGetStr(HawkConfig.DISCOVER_SUBS);
        if (!TextUtils.isEmpty(json)) {
            try {
                List<Sub> raw = GSON.fromJson(json, TYPE_SUBS);
                if (raw != null && !raw.isEmpty()) return raw;
            } catch (Throwable ignored) {
            }
        }
        List<Sub> subs = new ArrayList<>();
        for (String[] s : BUILTIN_SUBS) subs.add(new Sub(s[0], s[1], true));
        return subs;
    }

    /** 取启用中的订阅 */
    public static List<Sub> getActiveSubs() {
        List<Sub> out = new ArrayList<>();
        for (Sub s : getSubs()) if (s.isActive) out.add(s);
        return out;
    }

    /** 保存订阅列表 */
    public static void saveSubs(List<Sub> subs) {
        Hawk.put(HawkConfig.DISCOVER_SUBS, GSON.toJson(subs));
    }

    /** 重置为内置订阅 */
    public static List<Sub> resetSubs() {
        List<Sub> subs = new ArrayList<>();
        for (String[] s : BUILTIN_SUBS) subs.add(new Sub(s[0], s[1], true));
        saveSubs(subs);
        return subs;
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 发现源库（可用源持久化 + 合并进源列表）
    // ─────────────────────────────────────────────────────────────────────────────

    public static List<FoundSite> getFoundSites() {
        String json = hawkGetStr(HawkConfig.DISCOVER_SITES);
        if (TextUtils.isEmpty(json)) return new ArrayList<>();
        try {
            List<FoundSite> sites = GSON.fromJson(json, TYPE_FOUND_SITES);
            return sites != null ? sites : new ArrayList<>();
        } catch (Throwable t) {
            android.util.Log.e(TAG, "getFoundSites 反序列化失败: " + t.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * 把发现源库合并进 sourceBeanList（去重 by api）。
     * ApiConfig.parseJson 解析完 config sites 后调用；返回合并进去的第一个源（供首页兜底）。
     */
    public static SourceBean appendDiscovered(LinkedHashMap<String, SourceBean> sourceBeanList) {
        List<FoundSite> found = getFoundSites();
        if (found == null || found.isEmpty()) {
            lastMergeInfo = "源库为空(0个)，无可合并";
            return null;
        }
        // 现有 api 集合
        java.util.HashSet<String> apis = new java.util.HashSet<>();
        for (SourceBean sb : sourceBeanList.values()) {
            if (sb.getApi() != null) apis.add(sb.getApi().trim());
        }
        SourceBean first = null;
        int merged = 0;
        for (FoundSite f : found) {
            if (f == null || TextUtils.isEmpty(f.api) || TextUtils.isEmpty(f.name)) continue;
            String fKey = TextUtils.isEmpty(f.key) ? "disc_" + md8(f.api) : f.key;
            if (apis.contains(f.api.trim())) continue;
            if (sourceBeanList.containsKey(fKey)) continue;
            SourceBean sb = toSourceBean(f);
            sourceBeanList.put(fKey, sb);
            if (first == null && !SiteLock.isLocked(f.name, f.api)) first = sb; // v2.1.128：加密源不作默认源
            merged++;
        }
        lastMergeInfo = "源库" + found.size() + "个，本次并入" + merged + "个 → 列表共" + sourceBeanList.size() + "个";
        return first;
    }

    /**
     * 保险网（必须在主线程调用）：弹切源框/打开设置首页源前，现场把源库合并进源列表。
     * 幂等（appendDiscovered 内部按 api/key 去重）。不依赖启动时 parseJson 后台线程
     * 合并的跨线程可见性——无论启动合并有没有生效，弹窗必然能看到搜到的源。
     */
    public static void ensureMerged() {
        try {
            LinkedHashMap<String, SourceBean> map = ApiConfig.get().getSourceBeanMap();
            if (map == null || map.isEmpty()) {
                lastMergeInfo = "源列表未加载(0个)";
                com.github.tvbox.osc.base.App.trace("ensureMerged: 源列表未加载");
                return;
            }
            int before = map.size();
            appendDiscovered(map);
            lastMergeInfo = "弹窗时合并：列表" + before + "→" + map.size() + "个（源库" + getFoundSites().size() + "个）";
            com.github.tvbox.osc.base.App.trace("ensureMerged: 列表" + before + "→" + map.size() + " 源库" + getFoundSites().size());
        } catch (Throwable t) {
            lastMergeInfo = "弹窗合并异常: " + t.getMessage();
            com.github.tvbox.osc.base.App.trace("ensureMerged异常: " + t.getMessage());
        }
    }

    /**
     * 挑一个当前连通最快的发现源（首页源空内容时的自动兜底）。
     * 排除 excludeKey，最多取 8 个候选并发检测，全部失败返回 null。
     */
    public static String pickFastestAvailable(String excludeKey) {
        try {
            List<FoundSite> found = getFoundSites();
            LinkedHashMap<String, SourceBean> map = ApiConfig.get().getSourceBeanMap();
            if (found == null || found.isEmpty() || map == null || map.isEmpty()) return null;
            List<SourceBean> candidates = new ArrayList<>();
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            for (FoundSite f : found) {
                if (f == null || TextUtils.isEmpty(f.api) || TextUtils.isEmpty(f.name)) continue;
                String fKey = TextUtils.isEmpty(f.key) ? "disc_" + md8(f.api) : f.key;
                if (SiteLock.isLocked(f.name, f.api)) continue; // v2.1.128：加密源不参与自动选源
                if (fKey.equals(excludeKey) || seen.contains(fKey)) continue;
                SourceBean sb = map.get(fKey);
                if (sb == null || sb.getApi() == null) continue;
                seen.add(fKey);
                candidates.add(sb);
                if (candidates.size() >= 8) break;
            }
            if (candidates.isEmpty()) return null;
            final ConcurrentHashMap<String, Long> passMs = new ConcurrentHashMap<>();
            final CountDownLatch latch = new CountDownLatch(candidates.size());
            for (final SourceBean sb : candidates) {
                NET_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            FoundSite t = new FoundSite(sb.getName(), sb.getApi(), sb.getType());
                            long t0 = System.currentTimeMillis();
                            if (dTest(t)) passMs.put(sb.getKey(), System.currentTimeMillis() - t0);
                        } catch (Throwable ignored) {
                        } finally {
                            latch.countDown();
                        }
                    }
                });
            }
            try {
                latch.await(12, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            long best = Long.MAX_VALUE;
            String bestKey = null;
            for (Map.Entry<String, Long> e : passMs.entrySet()) {
                if (e.getValue() < best) {
                    best = e.getValue();
                    bestKey = e.getKey();
                }
            }
            android.util.Log.i(TAG, "pickFastestAvailable: " + candidates.size() + "个候选, 可用" + passMs.size() + ", 最快=" + bestKey);
            return bestKey;
        } catch (Throwable t) {
            android.util.Log.e(TAG, "pickFastestAvailable error: " + t.getMessage());
            return null;
        }
    }

    private static SourceBean toSourceBean(FoundSite f) {
        SourceBean sb = new SourceBean();
        // null 保护：Gson 反序列化可能字段为 null
        String key = TextUtils.isEmpty(f.key) ? "disc_" + md8(TextUtils.isEmpty(f.api) ? f.name : f.api) : f.key;
        String name = TextUtils.isEmpty(f.name) ? "未知源" : f.name;
        String api = f.api == null ? "" : f.api;
        sb.setKey(key);
        sb.setName(name);
        sb.setType(f.type);
        sb.setApi(api);
        sb.setSearchable(1);
        sb.setQuickSearch(1);
        sb.setFilterable(1);
        sb.setHide(0);
        sb.setPlayerUrl("");
        sb.setExt("");
        sb.setJar("");
        // 关键补全：原版 config 解析必设的字段，缺失(null)会导致首页加载直接 NPE 闪退
        // categories=null → DefaultConfig.adjustSort 崩；style=null → ImgUtil.initStyle 崩
        sb.setCategories(new ArrayList<String>());
        sb.setStyle("");
        sb.setClickSelector("");
        sb.setPlayerType(-1);
        return sb;
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // v2.1.126：调度桶同步（影视源上"统"——对接 PC 每日 04:00 源桶调度）。
    // 桶（COS 公有读）：version.txt（11B 版本号）+ sources.json（video[]/live[]）。
    // 启动拉 version 比对缓存，变了才拉大文件；video[] 并入发现源库、live[] 并入
    // 直播源库（均标记 bucket，下一轮桶更新整批替换——掉线源自动淘汰，不残留）。
    // 公开版：源桶地址已移除（私有版经内部配置下发）；为空即自动禁用桶同步
    private static final String BUCKET_BASE = "";
    // v2.1.132：版本 key 升 v2——旧 key 是合并制时代的版本号，若沿用旧值会出现
    // 「本地版本==桶版本 → 跳过同步 → 合并制旧源库永不清洗」的死角；换 key 后首次启动
    // 必然视为版本变化，强制做一次桶权威全量替换（一次性迁移，此后恢复常规版本比对）
    private static final String BUCKET_VER_KEY = "fftv_bucket_ver2";

    /** 桶同步（后台线程调用；任何失败静默——桶不可达不影响端侧搜源） */
    private static void syncBucket() {
        if (BUCKET_BASE == null || BUCKET_BASE.isEmpty()) return;   // 公开版：无桶直通
        try {
            FetchResult vr = dFetch(BUCKET_BASE + "/version.txt", 8000);
            if (!vr.ok || TextUtils.isEmpty(vr.text)) return;
            final String ver = vr.text.trim();
            if (TextUtils.isEmpty(ver) || ver.equals(hawkGetStr(BUCKET_VER_KEY))) return;
            FetchResult sr = dFetch(BUCKET_BASE + "/sources.json", 20000);
            if (!sr.ok || TextUtils.isEmpty(sr.text)) return;
            JsonObject j = dParse(sr.text).getAsJsonObject();

            // video[] → 桶影视源（FoundSite 三参构造器 key=disc_+md8(api)，与桶 key 同算法）
            List<FoundSite> bucketSites = new ArrayList<>();
            try {
                JsonArray video = j.getAsJsonArray("video");
                for (JsonElement el : video) {
                    try {
                        JsonObject o = el.getAsJsonObject();
                        String name = o.has("name") ? o.get("name").getAsString().trim() : "";
                        String api = o.has("api") ? o.get("api").getAsString().trim() : "";
                        int type = o.has("type") && o.get("type").isJsonPrimitive() ? o.get("type").getAsInt() : 1;
                        int locked = o.has("locked") && o.get("locked").isJsonPrimitive() ? o.get("locked").getAsInt() : 0;
                        if (name.isEmpty() || api.isEmpty() || !api.matches("(?i)^https?://.+")) continue;
                        FoundSite fs = new FoundSite(name, api, type);
                        fs.locked = locked;
                        fs.source = "bucket";
                        bucketSites.add(fs);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }

            // live[] → 桶直播源
            List<FoundLive> bucketLives = new ArrayList<>();
            try {
                JsonArray live = j.getAsJsonArray("live");
                for (JsonElement el : live) {
                    try {
                        JsonObject o = el.getAsJsonObject();
                        String name = o.has("name") ? o.get("name").getAsString().trim() : "";
                        String url = o.has("url") ? o.get("url").getAsString().trim() : "";
                        if (name.isEmpty() || url.isEmpty() || !url.matches("(?i)^https?://.+")) continue;
                        FoundLive fl = new FoundLive(name, url, "", -1);
                        fl.source = "bucket";
                        bucketLives.add(fl);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }

            // v2.1.132（老洪拍板「1,2全动，不留原来源」）：桶权威全量替换——影视源库=桶清单，
            // 端侧搜源不再保留（历史累积的多余源全部退场，列表恒等于桶）；
            // 空桶清单=桶文件异常，弃权本轮（不写版本号，下轮重拉），防异常把源库清空
            if (bucketSites.isEmpty()) {
                android.util.Log.e(TAG, "syncBucket 桶清单为空，弃权本轮同步");
                return;
            }
            Hawk.put(HawkConfig.DISCOVER_SITES, GSON.toJson(bucketSites));

            // v2.1.128：桶锁源 api 集合覆盖回写（含名称前缀源）——第二重保险，桶版本没变时保持旧集合继续兜底
            java.util.HashSet<String> lockedApis = new java.util.HashSet<>();
            for (FoundSite b : bucketSites) {
                if ((b.locked == 1 || SiteLock.isMarked(b.name)) && b.api != null && !b.api.trim().isEmpty())
                    lockedApis.add(b.api.trim());
            }
            SiteLock.syncLockedApis(lockedApis);

            // 直播源库同法
            List<FoundLive> lives = getFoundLives();
            List<FoundLive> newLives = new ArrayList<>();
            java.util.HashSet<String> urls = new java.util.HashSet<>();
            for (FoundLive l : lives) {
                if (l == null) continue;
                if ("bucket".equals(l.source)) continue;
                if (l.url != null) urls.add(l.url.trim());
                newLives.add(l);
            }
            int addedLives = 0;
            for (FoundLive b : bucketLives) {
                if (urls.contains(b.url.trim())) continue;
                urls.add(b.url.trim());
                newLives.add(b);
                addedLives++;
            }
            if (!newLives.isEmpty()) Hawk.put(HawkConfig.DISCOVER_LIVES, GSON.toJson(newLives));

            Hawk.put(BUCKET_VER_KEY, ver);
            com.github.tvbox.osc.base.App.trace("桶同步: v" + ver + " 影视源全量替换为桶清单" + bucketSites.size()
                    + "个（旧源清除）直播源+" + addedLives + "（库" + newLives.size() + "）");
            // v2.1.132：主线程重建——先 removeDiscovered() 清掉内存里全部 disc_ 旧条目（含 120+ 历史遗留），
            // 再 appendDiscovered() 从新源库（=桶清单）并入，当次启动切源列表即等于桶清单，
            // 不用等下次 parseJson；HOME_API 指向已退场源时自动切桶首源（非加密）
            UI.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        ApiConfig.get().removeDiscovered();
                        SourceBean first = appendDiscovered(ApiConfig.get().getSourceBeanMap());
                        String hk = Hawk.get(HawkConfig.HOME_API, "");
                        if (ApiConfig.get().getSource(hk) == null && first != null) {
                            ApiConfig.get().setSourceBean(first);
                            com.github.tvbox.osc.base.App.trace("桶同步: 首页源已退场，自动切桶源 " + first.getName());
                        }
                        com.github.tvbox.osc.base.App.trace("桶同步: 列表重建完成 共" + ApiConfig.get().getSourceBeanList().size() + "个");
                        // v2.1.134：重建完成发 TYPE_SOURCE_DISCOVERED 事件——132 桶权威改造后无人再发，
                        // Home 页等不到自愈信号（列表不刷新）；现在桶同步重建即发，initData 重跑出新源
                        try {
                            org.greenrobot.eventbus.EventBus.getDefault().post(
                                    new com.github.tvbox.osc.event.RefreshEvent(
                                            com.github.tvbox.osc.event.RefreshEvent.TYPE_SOURCE_DISCOVERED));
                        } catch (Throwable ignored) {
                        }
                    } catch (Throwable t2) {
                        android.util.Log.e(TAG, "桶同步重建异常: " + t2.getMessage());
                        try { ensureMerged(); } catch (Throwable ignored) { }
                    }
                }
            });
        } catch (Throwable t) {
            android.util.Log.e(TAG, "syncBucket error: " + t.getMessage());
        }
    }

    /**
     * v2.1.134（老洪拍板·桶权威）：源库空启动引导——桶同步快通道（独立 BUCKET_EXEC，秒级），
     * 统的源救活列表即重建并发 TYPE_SOURCE_DISCOVERED 自愈；本地不再触发搜源
     * （对齐聚合：空库/桶不可达均不自动搜源，静默等下轮桶同步）。
     */
    public static void bootstrapEmptyStore(final Context context) {
        BUCKET_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try { syncBucket(); } catch (Throwable ignored) { }
                List<FoundSite> found = getFoundSites();
                if (found != null && !found.isEmpty()) {
                    com.github.tvbox.osc.base.App.trace("bootstrap: 桶同步救活源库 共" + found.size() + "个");
                } else {
                    com.github.tvbox.osc.base.App.trace("bootstrap: 桶同步后源库仍空（桶不可达或清单异常），等下轮同步");
                }
            }
        });
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 自动更新（每次启动都跑一次 + 手动也可随时触发）
    // ─────────────────────────────────────────────────────────────────────────────
    public static void autoCheck(final Context context) {
        // v2.1.134（老洪实案③）：桶同步改走独立 BUCKET_EXEC 即时执行，不再挤 MAIN_EXEC——
        // 旧序源库空时 startManual 慢搜源长跑占死队列，桶同步排队饿死（统的源恒进不来）→ 列表恒空死循环。
        BUCKET_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try { syncBucket(); } catch (Throwable ignored) { }
            }
        });
        MAIN_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (running) return;
                    // 菲凡TV v1.3.5：超期才自动搜源（AUTO_UPDATE_SOURCE_DAYS 天一次，0=关闭），
                    // 避免每次启动都跑全量搜源；以"上次搜源完成时间"计
                    int days = Hawk.get(HawkConfig.AUTO_UPDATE_SOURCE_DAYS, 3);
                    if (days <= 0) return;
                    long last = Hawk.get(HawkConfig.LAST_SOURCE_UPDATE_END, 0L);
                    if (last > 0 && System.currentTimeMillis() - last < (long) days * 24L * 60L * 60L * 1000L) {
                        android.util.Log.i(TAG, "autoCheck 跳过：距上次搜源完成不足 " + days + " 天");
                        return;
                    }
                    // 订阅自动增长：上游清单静默增量合并（新增订阅自动进订阅管理）
                    try {
                        int addedSubs = mergeUpstreamSilent();
                        if (addedSubs > 0)
                            com.github.tvbox.osc.base.App.trace("autoCheck 上游订阅增量合并: +" + addedSubs + " 个");
                    } catch (Throwable ignored) {
                    }
                    // 菲凡TV v2.0：央视频频道表也跟随搜源周期自动更新（新增频道自动出现，失败不影响）
                    try {
                        int yspCount = YspApi.autoUpdateChannels();
                        if (yspCount > 0)
                            com.github.tvbox.osc.base.App.trace("autoCheck 央视频频道表已更新: " + yspCount + "个");
                    } catch (Throwable ignored) {
                    }
                    // v2.1.134（老洪拍板·桶权威）：本地不再自动解析/搜索源——影视源=桶清单唯一权威，
                    // 对齐菲凡聚合（autoCheck 零调用点、桶同步独立通道）；手动搜源入口保留但受
                    // 桶权威 gate 约束（BUCKET_VER_KEY 已写 → 检测不导入，源库恒=桶清单）。
                } catch (Throwable t) {
                    android.util.Log.e(TAG, "启动自动搜源失败: " + t.getMessage());
                }
            }
        });
    }

    /** 上游订阅清单静默增量合并（autoCheck 周期调用，无 toast 无回调）：
     *  上游新增 → 自动加入订阅管理并启用；上游已下架的内置项 → 停用（用户自定义订阅永不自动停用） */
    private static int mergeUpstreamSilent() {
        String data = null;
        for (String ep : UPSTREAM_ENDPOINTS) {
            FetchResult r = dFetch(ep, 8000);
            if (!r.ok || TextUtils.isEmpty(r.text)) continue;
            try {
                JsonParser.parseString(r.text);
                data = r.text;
                break;
            } catch (Throwable ignored) {
            }
        }
        if (data == null) return -1;
        List<Sub> upstream = new ArrayList<>();
        try {
            JsonObject obj = JsonParser.parseString(data).getAsJsonObject();
            JsonArray res = obj.has("resources") ? obj.getAsJsonArray("resources") : null;
            if (res != null) {
                for (JsonElement el : res) {
                    try {
                        JsonObject x = el.getAsJsonObject();
                        String cat = x.has("category") ? x.get("category").getAsString() : "";
                        if (!("tvbox_config".equals(cat))) continue;
                        JsonObject ver = x.has("verification") ? x.getAsJsonObject("verification") : null;
                        if (ver != null && ver.has("status") && "removed".equals(ver.get("status").getAsString()))
                            continue;
                        String url = x.has("url") ? x.get("url").getAsString().trim() : "";
                        String name = x.has("name") ? x.get("name").getAsString().trim() : "";
                        if (url.matches("(?i)^https?://.+") && !name.isEmpty())
                            upstream.add(new Sub(name, url, true));
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            return -1;
        }
        if (upstream.isEmpty()) return 0;
        List<Sub> local = getSubs();
        java.util.HashSet<String> localUrls = new java.util.HashSet<>();
        java.util.HashSet<String> builtinUrls = new java.util.HashSet<>();
        for (String[] b : BUILTIN_SUBS) builtinUrls.add(b[1]);
        for (Sub s : local) localUrls.add(s.url);
        java.util.HashSet<String> upstreamUrls = new java.util.HashSet<>();
        for (Sub s : upstream) upstreamUrls.add(s.url);
        int addedSubs = 0, disabledSubs = 0;
        for (Sub s : upstream) {
            if (!localUrls.contains(s.url)) {
                local.add(new Sub(s.label, s.url, true));
                localUrls.add(s.url);
                addedSubs++;
            }
        }
        for (Sub s : local) {
            if (!upstreamUrls.contains(s.url) && s.isActive && builtinUrls.contains(s.url)) {
                s.isActive = false;
                disabledSubs++;
            }
        }
        if (addedSubs > 0 || disabledSubs > 0) saveSubs(local);
        android.util.Log.i(TAG, "autoCheck上游订阅合并: +" + addedSubs + " / 停用" + disabledSubs);
        return addedSubs;
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 手动搜源（立即后台运行，UI 轮询 progress）
    // ─────────────────────────────────────────────────────────────────────────────
    public static boolean startManual(Context context) {
        if (running) {
            toast(context, "搜源进行中，请稍候");
            return false;
        }
        List<Sub> subs = getActiveSubs();
        if (subs.isEmpty()) {
            toast(context, "订阅列表为空，请先添加订阅");
            return false;
        }
        MAIN_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                runDiscover(subs, "manual");
            }
        });
        return true;
    }

    /** 导入单条自定义订阅（增量合并，不清现有源） */
    public static boolean importSub(final Context context, final String url) {
        if (running) {
            toast(context, "搜源进行中，请稍候");
            return false;
        }
        if (TextUtils.isEmpty(url) || !url.matches("(?i)^https?://.+")) {
            toast(context, "无效的订阅地址");
            return false;
        }
        final List<Sub> subs = new ArrayList<>();
        subs.add(new Sub("自定义订阅", url, true));
        MAIN_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                runDiscover(subs, "manual");
            }
        });
        return true;
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 上游订阅清单同步：拉 awesome-zhuiju-free 最新清单 → 增量合并订阅 → 触发搜源
    // ─────────────────────────────────────────────────────────────────────────────
    public interface SyncUpstreamCallback {
        void onResult(boolean ok, String msg);
    }

    public static void syncUpstream(final Context context, final SyncUpstreamCallback callback) {
        if (running) {
            if (callback != null) callback.onResult(false, "搜源进行中，请等本次完成后再同步");
            return;
        }
        MAIN_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                String data = null, usedEndpoint = "";
                for (String ep : UPSTREAM_ENDPOINTS) {
                    FetchResult r = dFetch(ep, 8000);
                    if (!r.ok || TextUtils.isEmpty(r.text)) continue;
                    try {
                        JsonParser.parseString(r.text);
                        data = r.text;
                        usedEndpoint = ep;
                        break;
                    } catch (Throwable ignored) {
                    }
                }
                if (data == null) {
                    notifySyncUpstream(context, callback, false, "上游清单拉取失败（直连与镜像均不可达）");
                    return;
                }
                List<Sub> upstream = new ArrayList<>();
                try {
                    JsonObject obj = JsonParser.parseString(data).getAsJsonObject();
                    JsonArray res = obj.has("resources") ? obj.getAsJsonArray("resources") : null;
                    if (res != null) {
                        for (JsonElement el : res) {
                            try {
                                JsonObject x = el.getAsJsonObject();
                                String cat = x.has("category") ? x.get("category").getAsString() : "";
                                if (!"tvbox_config".equals(cat)) continue;
                                JsonObject ver = x.has("verification") ? x.getAsJsonObject("verification") : null;
                                if (ver != null && ver.has("status") && "removed".equals(ver.get("status").getAsString()))
                                    continue;
                                String url = x.has("url") ? x.get("url").getAsString().trim() : "";
                                String name = x.has("name") ? x.get("name").getAsString().trim() : "";
                                if (url.matches("(?i)^https?://.+") && !name.isEmpty())
                                    upstream.add(new Sub(name, url, true));
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable t) {
                    notifySyncUpstream(context, callback, false, "上游清单解析失败");
                    return;
                }
                if (upstream.isEmpty()) {
                    notifySyncUpstream(context, callback, false, "上游清单中未找到可用的 TVBox 订阅");
                    return;
                }
                // 增量合并：上游新增→加；上游已下架→本地内置项停用（用户自定义订阅永不自动停用）
                List<Sub> local = getSubs();
                java.util.HashSet<String> localUrls = new java.util.HashSet<>();
                java.util.HashSet<String> builtinUrls = new java.util.HashSet<>();
                for (String[] b : BUILTIN_SUBS) builtinUrls.add(b[1]);
                for (Sub s : local) localUrls.add(s.url);
                java.util.HashSet<String> upstreamUrls = new java.util.HashSet<>();
                for (Sub s : upstream) upstreamUrls.add(s.url);
                int addedSubs = 0, disabledSubs = 0;
                for (Sub s : upstream) {
                    if (!localUrls.contains(s.url)) {
                        local.add(new Sub(s.label, s.url, true));
                        localUrls.add(s.url);
                        addedSubs++;
                    }
                }
                for (Sub s : local) {
                    if (!upstreamUrls.contains(s.url) && s.isActive && builtinUrls.contains(s.url)) {
                        s.isActive = false;
                        disabledSubs++;
                    }
                }
                saveSubs(local);
                String msg = String.format("订阅同步完成：新增 %d 个，停用失效内置 %d 个，共 %d 个，正在搜源…",
                        addedSubs, disabledSubs, local.size());
                notifySyncUpstream(context, callback, true, msg);
                android.util.Log.i(TAG, "sync-upstream via " + usedEndpoint + ": +" + addedSubs + " / -" + disabledSubs);
                // 第二步：立即用新列表触发搜源
                List<Sub> active = new ArrayList<>();
                for (Sub s : local) if (s.isActive) active.add(s);
                if (!active.isEmpty()) runDiscover(active, "sync");
            }
        });
    }

    private static void notifySyncUpstream(final Context context, final SyncUpstreamCallback cb, final boolean ok, final String msg) {
        if (cb != null) {
            UI.post(new Runnable() {
                @Override
                public void run() {
                    cb.onResult(ok, msg);
                }
            });
        } else {
            toast(context, msg);
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 搜源主流程（runDiscover）
    // 1.拉主订阅(并发4) → 2.拉子仓(并发4) → 3.连通检测(并发6) → 4.可用全导入
    // ─────────────────────────────────────────────────────────────────────────────
    private static void runDiscover(List<Sub> subList, String trigger) {
        running = true;
        progress = "拉取订阅中";
        subsTotal = subList.size();
        subsOk = 0;
        tested = 0;
        candidates = 0;
        added = 0;
        long t0 = System.currentTimeMillis();
        LogEntry log = new LogEntry();
        log.trigger = trigger;
        log.start = t0;
        android.util.Log.i(TAG, ">>> 搜源开始 trigger=" + trigger + " 订阅数=" + subList.size());
        com.github.tvbox.osc.base.App.trace("搜源开始: " + trigger + " 订阅" + subList.size() + "个");
        List<String> failedSubLabels = new ArrayList<>();
        int failedSubs = 0;
        try {
            // 现有源 api 集合（config 源 + 发现库已有）
            java.util.HashSet<String> existingApis = new java.util.HashSet<>();
            try {
                for (SourceBean sb : ApiConfig.get().getSourceBeanList()) {
                    if (sb.getApi() != null) existingApis.add(sb.getApi().trim());
                }
            } catch (Throwable ignored) {
            }
            Map<String, FoundSite> candidateMap = new LinkedHashMap<>();
            List<String> subUrlQueue = new ArrayList<>();
            java.util.HashSet<String> seenSubUrls = new java.util.HashSet<>();
            // 直播源收集容器（去重 by url）
            final Map<String, FoundLive> liveMap = new LinkedHashMap<>();

            // 1. 主订阅（并发 4）
            List<Sub> queue = new ArrayList<>(subList);
            AtomicInteger okCounter = new AtomicInteger(0);
            runWorkers(4, new WorkerTask<Sub>() {
                @Override
                public Sub take() {
                    synchronized (queue) {
                        return queue.isEmpty() ? null : queue.remove(0);
                    }
                }

                @Override
                public void process(Sub sub) {
                    FetchResult r = dFetch(sub.url, 15000);
                    String head = r.text == null ? "" : r.text.trim();
                    // 老洪规则：内容不以 { [ / 开头时用 okhttp UA 重试一次
                    if (r.ok && !head.startsWith("{") && !head.startsWith("[") && !head.startsWith("/")) {
                        FetchResult r2 = dFetch(sub.url, 15000, UA_OKHTTP);
                        if (r2.ok) r = r2;
                    }
                    if (r.ok) {
                        try {
                            JsonElement j = dParse(r.text);
                            List<FoundSite> sites = new ArrayList<>();
                            dExtract(j, sites, subUrlQueue, seenSubUrls);
                            int got = 0;
                            for (FoundSite c : sites) {
                                if (!existingApis.contains(c.api)) {
                                    synchronized (candidateMap) {
                                        if (!candidateMap.containsKey(c.api)) candidateMap.put(c.api, c);
                                        got++;
                                    }
                                }
                            }
                            com.github.tvbox.osc.base.App.trace("订阅[" + sub.label + "] OK 提取" + sites.size() + "个候选+" + got + "新");
                            // 菲凡TV v1.4.6：不再从订阅提取直播源（质量参差不齐，混进库导致很多台打不开）。
                            // 直播源只从“直播源地址管理”的列表来（Guovin），地址可在设置里增删改
                            // List<FoundLive> lives = new ArrayList<>();
                            // dExtractLives(j, lives, sub.label);
                            // for (FoundLive l : lives) {
                            //     synchronized (liveMap) {
                            //         if (!liveMap.containsKey(l.url)) liveMap.put(l.url, l);
                            //     }
                            // }
                            int n = okCounter.incrementAndGet();
                            subsOk = n;
                        } catch (Throwable t) {
                            com.github.tvbox.osc.base.App.trace("订阅[" + sub.label + "] 解析失败: " + t.getMessage());
                            synchronized (failedSubLabels) {
                                failedSubLabels.add(sub.label);
                            }
                        }
                    } else {
                        com.github.tvbox.osc.base.App.trace("订阅[" + sub.label + "] 拉取失败: " + (r.msg == null ? "无响应" : r.msg));
                        synchronized (failedSubLabels) {
                            failedSubLabels.add(sub.label);
                        }
                    }
                }
            });
            progress = "拉取子仓中(" + subUrlQueue.size() + "个)";

            // 2. 子仓（并发 4）
            runWorkers(4, new WorkerTask<String>() {
                @Override
                public String take() {
                    synchronized (subUrlQueue) {
                        return subUrlQueue.isEmpty() ? null : subUrlQueue.remove(0);
                    }
                }

                @Override
                public void process(String url) {
                    FetchResult r = dFetch(url, 12000);
                    if (!r.ok) return;
                    try {
                        JsonElement j = dParse(r.text);
                        List<FoundSite> sites = new ArrayList<>();
                        dExtract(j, sites, null, null);
                        for (FoundSite c : sites) {
                            if (!existingApis.contains(c.api)) {
                                synchronized (candidateMap) {
                                    if (!candidateMap.containsKey(c.api)) candidateMap.put(c.api, c);
                                }
                            }
                        }
                        // 菲凡TV v1.4.6：子仓也不再提取直播源（同主订阅，只从地址管理列表来）
                        // List<FoundLive> lives = new ArrayList<>();
                        // dExtractLives(j, lives, "子仓");
                        // for (FoundLive l : lives) {
                        //     synchronized (liveMap) {
                        //         if (!liveMap.containsKey(l.url)) liveMap.put(l.url, l);
                        //     }
                        // }
                    } catch (Throwable ignored) {
                    }
                }
            });

            // 3. 连通检测（并发 6）
            final List<FoundSite> list = new ArrayList<>(candidateMap.values());
            candidates = list.size();
            log.candidates = list.size();
            com.github.tvbox.osc.base.App.trace("搜源: 候选" + candidates + "个子仓" + subUrlQueue.size() + "个，开始检测");
            android.util.Log.i(TAG, ">>> 候选源 " + candidates + " 个，开始连通检测");
            progress = "检测中(0/" + list.size() + ")";
            final List<FoundSite> good = new ArrayList<>();
            final AtomicInteger done = new AtomicInteger(0);
            runWorkers(6, new WorkerTask<FoundSite>() {
                @Override
                public FoundSite take() {
                    synchronized (list) {
                        return list.isEmpty() ? null : list.remove(0);
                    }
                }

                @Override
                public void process(FoundSite c) {
                    int n = done.incrementAndGet();
                    tested = n;
                    progress = "检测中(" + n + "/" + candidates + ")";
                    if (dTest(c)) {
                        synchronized (good) {
                            good.add(c);
                        }
                    }
                }
            });
            log.ok = good.size();
            android.util.Log.i(TAG, ">>> 检测完成 可用=" + good.size() + " 个");

            // 4. 可用全部导入（不判断内容，全启用；连得上就要）
            // v2.1.132（老洪拍板「不留原来源」）：桶权威模式——本地已同步过桶版本（桶清单在手），
            // 检测照跑但结果不再入库/入列表（源库恒=桶清单），防搜源回染；
            // 桶从未同步过（全新安装离线兜底）才走原导入逻辑
            List<FoundSite> foundStore = getFoundSites();
            java.util.HashSet<String> storeApis = new java.util.HashSet<>();
            java.util.HashSet<String> storeKeys = new java.util.HashSet<>();
            for (FoundSite f : foundStore) {
                storeApis.add(f.api);
                storeKeys.add(f.key);
            }
            List<SourceBean> newBeans = new ArrayList<>();
            if (!TextUtils.isEmpty(hawkGetStr(BUCKET_VER_KEY))) {
                log.added = 0;
                com.github.tvbox.osc.base.App.trace("搜源: 桶权威模式，检测可用" + good.size() + "个不导入（源库=桶清单" + foundStore.size() + "个）");
                android.util.Log.i(TAG, ">>> 桶权威模式跳过导入 可用=" + good.size() + " 源库=" + foundStore.size());
            } else {
                for (FoundSite g : good) {
                    if (storeApis.contains(g.api)) continue;
                    storeApis.add(g.api);
                    foundStore.add(g);
                    newBeans.add(toSourceBean(g));
                    added++;
                }
                log.added = added;
                Hawk.put(HawkConfig.DISCOVER_SITES, GSON.toJson(foundStore));
                com.github.tvbox.osc.base.App.trace("搜源: 检测可用" + good.size() + " 导入" + added + " 源库" + foundStore.size() + "个");
                android.util.Log.i(TAG, ">>> 导入完成 新增=" + added + " 个，源库总计=" + foundStore.size() + " 个");
            }
            // 动态追加进当前源列表：必须在主线程执行（sourceBeanList 非线程安全，
            // 后台线程写入时 UI 线程读切源弹窗会读到旧列表——这就是"搜完源列表没变化"的根因）
            if (!newBeans.isEmpty()) {
                final List<SourceBean> toAdd = newBeans;
                App.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            ApiConfig.get().appendSites(toAdd);
                            com.github.tvbox.osc.base.App.trace("搜源: appendSites完成(主线程) 当前源列表=" + ApiConfig.get().getSourceBeanList().size() + "个");
                        } catch (Throwable t) {
                            com.github.tvbox.osc.base.App.trace("搜源: appendSites异常 " + t.getMessage());
                        }
                    }
                });
            }

            // 菲凡TV v1.4.8：首页源恢复——DATA_VER 清库升级会把当前首页源顶回 config 默认源（聚玩）
            // 并持久化，重新搜源后也不切回来（用户手动选过的发现源丢了）。
            // 检测"用户手动选过源但首页源不是发现源"时，自动切回最快的可用发现源。
            App.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        String hk = Hawk.get(HawkConfig.HOME_API, "");
                        boolean userSet = Hawk.get(HawkConfig.HOME_API_USER_SET, false);
                        boolean isDisc = hk != null && hk.startsWith("disc_");
                        if (!userSet || isDisc) return; // 没被顶掉（或从未手动选过源），无需恢复
                        com.github.tvbox.osc.base.App.trace("搜源: 首页源被顶回config默认(" + hk + ")，开始恢复发现源");
                        final String excludeKey = hk;
                        MAIN_EXEC.execute(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    final String bestKey = pickFastestAvailable(excludeKey);
                                    if (TextUtils.isEmpty(bestKey)) {
                                        com.github.tvbox.osc.base.App.trace("搜源: 无可用发现源可恢复首页");
                                        return;
                                    }
                                    App.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            try {
                                                SourceBean sb = ApiConfig.get().getSourceBeanMap().get(bestKey);
                                                if (sb != null) {
                                                    ApiConfig.get().setSourceBean(sb);
                                                    com.github.tvbox.osc.base.App.trace("搜源: 首页源已恢复为 " + sb.getName());
                                                    try {
                                                        Toast.makeText(com.github.tvbox.osc.base.App.getInstance(),
                                                                "首页源已切换为：" + sb.getName(), Toast.LENGTH_LONG).show();
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                            } catch (Throwable t) {
                                                com.github.tvbox.osc.base.App.trace("搜源: 恢复首页源异常 " + t.getMessage());
                                            }
                                        }
                                    });
                                } catch (Throwable t) {
                                    com.github.tvbox.osc.base.App.trace("搜源: 恢复首页源挑源异常 " + t.getMessage());
                                }
                            }
                        });
                    } catch (Throwable ignored) {
                    }
                }
            });

            // 菲凡TV：搜源完成后只入列表，不自动切首页（原版行为，用户手动切）
            // 直播源检测 + 入库 + 首次自动应用
            int livesAdded = 0;
            int oldLiveRemoved = 0;

            // 菲凡TV v1.4.5：把设置里管理的直播源地址加进候选（受开关控制）
            // 地址在设置-直播源地址管理里可增删改，镜像挂了用户自己换，不用改程序
            if (Hawk.get(HawkConfig.USE_GUOVIN_LIVE, true)) {
                List<String> liveUrls = getLiveSubUrls();
                for (String url : liveUrls) {
                    if (TextUtils.isEmpty(url) || !url.matches("(?i)^https?://.+")) continue;
                    if (!liveMap.containsKey(url)) {
                        String label = url.replaceFirst("(?i)^https?://", "");
                        int cut = label.indexOf('/');
                        if (cut > 20) cut = 20;
                        if (cut > 0) label = label.substring(0, cut);
                        liveMap.put(url, new FoundLive("直播·" + label, url, LIVE_EPG_URL, -1));
                    }
                }
            }

            if (!liveMap.isEmpty()) {
                // 菲凡TV v1.3.8：直播源连通检测（跟电影源 dTest 同理）
                // 请求直播源 URL → 能返回内容 + 能解析出至少1个频道才算可用，死源全滤掉
                final List<FoundLive> liveCandidates = new ArrayList<>(liveMap.values());
                android.util.Log.i(TAG, ">>> 直播源候选 " + liveCandidates.size() + " 个，开始连通检测");
                com.github.tvbox.osc.base.App.trace("搜源: 直播源候选" + liveCandidates.size() + "个，开始检测");
                progress = "直播源检测中(0/" + liveCandidates.size() + ")";
                final List<FoundLive> goodLives = new ArrayList<>();
                final AtomicInteger liveDone = new AtomicInteger(0);
                runWorkers(6, new WorkerTask<FoundLive>() {
                    @Override
                    public FoundLive take() {
                        synchronized (liveCandidates) {
                            return liveCandidates.isEmpty() ? null : liveCandidates.remove(0);
                        }
                    }

                    @Override
                    public void process(FoundLive l) {
                        int n = liveDone.incrementAndGet();
                        progress = "直播源检测中(" + n + "/" + liveCandidates.size() + ")";
                        if (dTestLive(l)) {
                            synchronized (goodLives) {
                                goodLives.add(l);
                            }
                        }
                    }
                });
                android.util.Log.i(TAG, ">>> 直播源检测完成 可用=" + goodLives.size() + "/" + liveCandidates.size());
                com.github.tvbox.osc.base.App.trace("搜源: 直播源检测可用" + goodLives.size() + "/" + liveCandidates.size());

                List<FoundLive> liveStore = getFoundLives();
                // 菲凡TV v1.4.6：旧直播源清理——只保留"直播源地址管理"列表里的地址，
                // 订阅时代提取的旧源（质量参差不齐）全部删除，库彻底换血为 Guovin
                int oldRemoved = 0;
                if (!liveStore.isEmpty()) {
                    List<String> managedUrls = getLiveSubUrls();
                    java.util.HashSet<String> managedSet = new java.util.HashSet<>(managedUrls);
                    List<FoundLive> kept = new ArrayList<>();
                    int dropped = 0;
                    for (FoundLive l : liveStore) {
                        if (managedSet.contains(l.url)) {
                            kept.add(l);
                        } else {
                            dropped++;
                        }
                    }
                    // 对保留下来的（地址列表里的）再检测连通
                    final List<FoundLive> oldList = new ArrayList<>(kept);
                    final List<FoundLive> oldGood = new ArrayList<>();
                    if (!oldList.isEmpty()) {
                        android.util.Log.i(TAG, ">>> 旧直播源复检 " + oldList.size() + " 个（丢弃非地址列表 " + dropped + " 个）");
                        com.github.tvbox.osc.base.App.trace("搜源: 旧直播源复检" + oldList.size() + "个, 丢弃非地址列表" + dropped + "个");
                        runWorkers(6, new WorkerTask<FoundLive>() {
                            @Override
                            public FoundLive take() {
                                synchronized (oldList) {
                                    return oldList.isEmpty() ? null : oldList.remove(0);
                                }
                            }
                            @Override
                            public void process(FoundLive l) {
                                if (dTestLive(l)) {
                                    synchronized (oldGood) {
                                        oldGood.add(l);
                                    }
                                }
                            }
                        });
                    }
                    oldRemoved = liveStore.size() - oldGood.size();
                    oldLiveRemoved = oldRemoved;
                    liveStore.clear();
                    liveStore.addAll(oldGood);
                    if (oldRemoved > 0)
                        com.github.tvbox.osc.base.App.trace("搜源: 清理旧直播源" + oldRemoved + "个（非地址列表+死源）");
                }
                java.util.HashSet<String> liveUrls = new java.util.HashSet<>();
                for (FoundLive l : liveStore) liveUrls.add(l.url);
                for (FoundLive l : goodLives) {
                    if (liveUrls.contains(l.url)) continue;
                    liveUrls.add(l.url);
                    liveStore.add(l);
                    livesAdded++;
                }
                Hawk.put(HawkConfig.DISCOVER_LIVES, GSON.toJson(liveStore));
                // 菲凡TV v1.4.3：自动应用频道数最多的活源（而不是第一个）
                // 之前的 bug：取 liveStore.get(0) 可能是个频道很少的死源
                String curLive = Hawk.get(HawkConfig.LIVE_URL, "");
                if (TextUtils.isEmpty(curLive) && !liveStore.isEmpty()) {
                    FoundLive best = pickBestLive(liveStore);
                    Hawk.put(HawkConfig.LIVE_URL, best.url);
                    if (!TextUtils.isEmpty(best.epg)) Hawk.put(HawkConfig.EPG_URL, best.epg);
                    Hawk.put(HawkConfig.DISCOVER_LIVE_APPLIED, best.url);
                    android.util.Log.i(TAG, "直播源自动应用(频道最多): " + best.name + " -> " + best.url);
                    com.github.tvbox.osc.base.App.trace("直播源自动应用: " + best.name + " (" + best.url + ")");
                }
                // 菲凡TV v1.4.7：LIVE_URL 悬空修复——旧源清理后当前应用的源可能已不在库里
                // （比如虎牙源被清掉了，但 LIVE_URL 还指着它）→ 自动切到库内频道最多的源
                if (!TextUtils.isEmpty(curLive) && !liveStore.isEmpty()) {
                    boolean stillInStore = false;
                    for (FoundLive l : liveStore) {
                        if (curLive.equals(l.url)) { stillInStore = true; break; }
                    }
                    if (!stillInStore) {
                        FoundLive best = pickBestLive(liveStore);
                        Hawk.put(HawkConfig.LIVE_URL, best.url);
                        if (!TextUtils.isEmpty(best.epg)) Hawk.put(HawkConfig.EPG_URL, best.epg);
                        Hawk.put(HawkConfig.DISCOVER_LIVE_APPLIED, best.url);
                        android.util.Log.i(TAG, "LIVE_URL悬空修复: " + curLive + " -> " + best.url);
                        com.github.tvbox.osc.base.App.trace("直播源切换: 当前源已不在库内, 自动切到 " + best.name + " (" + best.url + ")");
                    }
                }
                // 菲凡TV v1.4.3：搜源后自动重置频道列表（之前要手动点"重置频道列表"）
                try {
                    ApiConfig.get().forceClearLiveGroups();
                    ApiConfig.get().ensureLiveGroups();
                    com.github.tvbox.osc.base.App.trace("搜源完成: 频道列表已自动重置");
                } catch (Throwable ignored) {
                }
            }

            failedSubs = failedSubLabels.size();
            StringBuilder lastMsgB = new StringBuilder();
            lastMsgB.append(String.format("候选 %d 个，可用 %d 个，已导入 %d 个", candidates, good.size(), added));
            if (livesAdded > 0) {
                lastMsgB.append(String.format("，直播源 +%d 个", livesAdded));
            }
            if (oldLiveRemoved > 0) {
                lastMsgB.append(String.format("，清理死直播源 %d 个", oldLiveRemoved));
            }
            if (failedSubLabels.size() > 0) {
                StringBuilder sb = new StringBuilder();
                int n = 0;
                for (String l : failedSubLabels) {
                    if (sb.length() > 0) sb.append("、");
                    sb.append(l);
                    if (++n >= 3) break;
                }
                lastMsgB.append("，").append(failedSubLabels.size()).append(" 个订阅失效(").append(sb)
                        .append(failedSubLabels.size() > 3 ? "等" : "").append("，可在订阅管理中处理)");
            }
            lastMsgB.append(String.format("（耗时 %d 秒）", (System.currentTimeMillis() - t0) / 1000));
            lastMsg = lastMsgB.toString();
            lastTime = fmtTime(System.currentTimeMillis());
            progress = "完成: " + lastMsg;
            log.msg = lastMsg;
            // 写入 trace 供远程诊断
            com.github.tvbox.osc.base.App.trace("搜源完成: 候选=" + candidates + " 可用=" + log.ok + " 导入=" + added
                    + " 源库=" + getFoundSites().size() + " 订阅成功=" + subsOk + "/" + subsTotal + " 失败订阅=" + failedSubLabels.size());
            // 弹 toast 让用户直接看到搜源结果（完整数字 + 操作指引）
            final String toastMsg = "搜源完成：本轮新增" + added + "个（新候选" + candidates + "·可用" + log.ok + "）\n源库累计" + getFoundSites().size() + "个已并入切源列表，点左上角选用";
            UI.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Toast.makeText(App.getInstance(), toastMsg, Toast.LENGTH_LONG).show();
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            progress = "失败: " + t.getMessage();
            log.msg = "失败: " + t.getMessage();
            android.util.Log.e(TAG, "runDiscover error: " + t.getMessage(), t);
            final String errMsg = "搜源失败: " + t.getMessage();
            UI.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Toast.makeText(App.getInstance(), errMsg, Toast.LENGTH_LONG).show();
                    } catch (Throwable ignored) {
                    }
                }
            });
        } finally {
            running = false;
            long end = System.currentTimeMillis();
            Hawk.put(HawkConfig.LAST_SOURCE_UPDATE_END, end);
            // 写入更新日志（保留最近 50 条）
            try {
                log.end = end;
                log.duration = (int) ((end - t0) / 1000);
                log.failedSubs = failedSubs;
                String logJson = hawkGetStr(HawkConfig.SOURCE_UPDATE_LOG);
                List<LogEntry> logs;
                if (TextUtils.isEmpty(logJson)) {
                    logs = new ArrayList<>();
                } else {
                    try {
                        logs = GSON.fromJson(logJson, TYPE_LOGS);
                        if (logs == null) logs = new ArrayList<>();
                    } catch (Throwable e) {
                        logs = new ArrayList<>();
                    }
                }
                logs.add(0, log);
                while (logs.size() > 50) logs.remove(logs.size() - 1);
                Hawk.put(HawkConfig.SOURCE_UPDATE_LOG, GSON.toJson(logs));
            } catch (Throwable ignored) {
            }
        }
    }

    private interface WorkerTask<T> {
        T take();

        void process(T item);
    }

    /** 并发跑 worker 池直到队列取空（阻塞至全部完成） */
    private static <T> void runWorkers(int pool, WorkerTask<T> task) {
        if (pool <= 0) pool = 1;
        List<Runnable> runners = new ArrayList<>();
        for (int i = 0; i < pool; i++) {
            runners.add(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        T item = task.take();
                        if (item == null) return;
                        try {
                            task.process(item);
                        } catch (Throwable t) {
                            android.util.Log.e(TAG, "worker error: " + t.getMessage());
                        }
                    }
                }
            });
        }
        try {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (Runnable r : runners) futures.add(NET_EXEC.submit(r));
            for (java.util.concurrent.Future<?> f : futures) {
                try {
                    f.get();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 网络与解析（dFetch / dParse / dExtract / dMap / dTest）
    // ─────────────────────────────────────────────────────────────────────────────

    private static class FetchResult {
        boolean ok;
        String text = "";
        String msg;
    }

    /** 拉文本：UTF-8 优先，乱码多则 GBK 重解码（老洪 dFetch） */
    private static FetchResult dFetch(String url, long timeoutMs) {
        return dFetch(url, timeoutMs, DISCOVER_UA);
    }

    private static FetchResult dFetch(String url, long timeoutMs, String ua) {
        FetchResult out = new FetchResult();
        try {
            Request req = new Request.Builder()
                    .url(url)
                    .header("User-Agent", ua)
                    .header("Accept", "*/*")
                    .build();
            OkHttpClient c = client().newBuilder()
                    .connectTimeout(Math.min(timeoutMs, 15000), TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .build();
            Response resp = c.newCall(req).execute();
            try {
                if (!resp.isSuccessful()) {
                    out.msg = "HTTP " + resp.code();
                    return out;
                }
                ResponseBody body = resp.body();
                if (body == null) {
                    out.msg = "empty body";
                    return out;
                }
                byte[] bytes = body.bytes();
                String text = new String(bytes, Charset.forName("UTF-8"));
                int bad = 0;
                for (int i = 0; i < text.length() && bad <= 5; i++) {
                    if (text.charAt(i) == '\uFFFD') bad++;
                }
                if (bad > 5) {
                    try {
                        text = new String(bytes, Charset.forName("GBK"));
                    } catch (Throwable ignored) {
                    }
                }
                out.ok = true;
                out.text = text;
                return out;
            } finally {
                resp.close();
            }
        } catch (Throwable t) {
            out.msg = t.getMessage();
            return out;
        }
    }

    /** 容错 JSON 解析（老洪 dParse）：BOM/控制字符/注释/裸key/尾逗号/图种/"sites"定位 */
    private static JsonElement dParse(String text) {
        String t = String.valueOf(text == null ? "" : text);
        try {
            return JsonParser.parseString(loose(t));
        } catch (Throwable ignored) {
        }
        // 图种提取：JSON 藏在二进制尾部
        int first = t.indexOf('{');
        int last = t.lastIndexOf('}');
        if (first >= 0 && last > first) {
            try {
                return JsonParser.parseString(loose(t.substring(first, last + 1)));
            } catch (Throwable ignored) {
            }
        }
        // 图种改进：按 "sites" 特征定位 JSON 真实起点
        int idx = t.indexOf("\"sites\"");
        if (idx > 0) {
            int start = t.lastIndexOf('{', idx);
            int end = t.lastIndexOf('}');
            if (start >= 0 && end > start) {
                try {
                    return JsonParser.parseString(loose(t.substring(start, end + 1)));
                } catch (Throwable ignored) {
                }
            }
        }
        throw new IllegalArgumentException("订阅内容解析失败");
    }

    private static String loose(String t) {
        String s = t;
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        s = s.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", " ");
        s = s.replaceAll("/\\*[\\s\\S]*?\\*/", "");
        s = s.replaceAll("(?m)^[ \\t]*//[^\n]*$", "");
        s = s.replaceAll("([^:])//[^\\n\"']*$", "$1");
        s = s.replaceAll("(?m)\\n([ \\t]*)([A-Za-z_$][\\w$]*)\"\\s*:", "\n$1\"$2\":"); // 修复裸 key（ext": → "ext":）
        s = s.replaceAll(",([ \\t]*[}\\]])", "$1");
        return s.trim();
    }

    /** 提取 sites + 子仓 urls（老洪 dExtract + dMap 合一）；支持对象与数组两种顶层格式 */
    private static void dExtract(JsonElement j, List<FoundSite> outSites, List<String> subUrls, java.util.HashSet<String> seenSubUrls) {
        if (j == null) return;
        // 数组顶层：每项有 api/url 即视为源（老洪：多仓数组格式）
        if (j.isJsonArray()) {
            try {
                for (JsonElement el : j.getAsJsonArray()) {
                    try {
                        if (!el.isJsonObject()) continue;
                        FoundSite c = dMap(el.getAsJsonObject());
                        if (c != null) outSites.add(c);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if (!j.isJsonObject()) return;
        JsonObject o = j.getAsJsonObject();
        if (o.has("sites")) {
            try {
                JsonArray sites = o.getAsJsonArray("sites");
                for (JsonElement el : sites) {
                    try {
                        JsonObject s = el.getAsJsonObject();
                        FoundSite c = dMap(s);
                        if (c != null) outSites.add(c);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 子仓 urls
        if (subUrls != null && o.has("urls")) {
            try {
                JsonArray urls = o.getAsJsonArray("urls");
                for (JsonElement el : urls) {
                    try {
                        JsonObject u = el.getAsJsonObject();
                        String url = u.has("url") ? u.get("url").getAsString() : "";
                        if (url.matches("(?i)^https?:.+") && seenSubUrls != null) {
                            if (!seenSubUrls.contains(url)) {
                                seenSubUrls.add(url);
                                synchronized (subUrls) {
                                    subUrls.add(url);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 只收 CMS 采集源（type 0 xml / type 1 json），能连通即可，内容不做判断（老洪 dMap） */
    private static FoundSite dMap(JsonObject s) {
        try {
            String name = s.has("name") ? s.get("name").getAsString().trim() : "";
            String api = s.has("api") ? s.get("api").getAsString().trim() : "";
            if (s.has("url") && (api.isEmpty() || !api.matches("(?i)^https?://.+"))) {
                String u = s.get("url").getAsString().trim();
                if (u.matches("(?i)^https?://.+")) api = u;
            }
            if (name.isEmpty() || api.isEmpty() || !api.matches("(?i)^https?://.+")) return null;
            int type = s.has("type") && s.get("type").isJsonPrimitive() ? s.get("type").getAsInt() : -1;
            if (type == 0 || api.toLowerCase().contains(".xml")) return new FoundSite(name, api, 0);
            if (type == 1 || api.toLowerCase().contains("provide/vod") || api.toLowerCase().contains("api.php"))
                return new FoundSite(name, api, 1);
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 直播源连通检测（跟电影源 dTest 同理）：
     *  请求 URL → HTTP 200 + 能解析出至少1个频道才算可用。
     *  m3u 格式验 #EXTINF 或纯 txt 验“频道名,url”行。超时8秒。 */
    /** 菲凡TV v1.4.3：从可用直播源里选频道数最多的一个（拉取内容计算频道数）。
     *  并发6个检测，每个8秒超时，全部完成或超时后返回频道最多的那个。 */
    private static FoundLive pickBestLive(List<FoundLive> lives) {
        if (lives == null || lives.isEmpty()) return null;
        // P0-3：优先排除 IPv6 源——机顶盒普遍无 IPv6 网络，Guovin·IPV6 频道数常最多但播不了
        List<FoundLive> filtered = new ArrayList<>();
        for (FoundLive l : lives) {
            if (l.url != null && l.url.toLowerCase().contains("ipv6")) continue; // ipv6 路径排除
            filtered.add(l);
        }
        if (filtered.isEmpty()) filtered = lives; // 全是 ipv6 时保留（总比没有强）
        lives = filtered;
        if (lives.size() == 1) return lives.get(0);
        final ConcurrentHashMap<String, Integer> channelCounts = new ConcurrentHashMap<>();
        final CountDownLatch latch = new CountDownLatch(lives.size());
        final List<FoundLive> taskList = new ArrayList<>(lives);
        for (final FoundLive l : taskList) {
            NET_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        OkHttpClient cc = client().newBuilder()
                                .connectTimeout(8, TimeUnit.SECONDS)
                                .readTimeout(8, TimeUnit.SECONDS)
                                .build();
                        Request req = new Request.Builder().url(l.url)
                                .header("User-Agent", DISCOVER_UA)
                                .header("Accept", "*/*")
                                .build();
                        Response resp = cc.newCall(req).execute();
                        try {
                            if (!resp.isSuccessful()) { return; }
                            ResponseBody body = resp.body();
                            if (body == null) return;
                            String text = body.string();
                            int count = 0;
                            if (text.contains("#EXTINF")) {
                                count = countOccurrences(text, "#EXTINF");
                            } else {
                                for (String line : text.split("\n")) {
                                    String t = line.trim();
                                    if (t.isEmpty() || t.startsWith("#")) continue;
                                    if (t.contains(",") && t.toLowerCase().contains("http")) count++;
                                }
                            }
                            channelCounts.put(l.url, count);
                        } finally {
                            resp.close();
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }
        try {
            latch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        // 选优先非ipv6；平手时 preferNonIpv6
        FoundLive best = null;
        int bestCount = -1;
        for (FoundLive l : lives) {
            Integer cnt = channelCounts.get(l.url);
            if (cnt != null && cnt > bestCount) {
                bestCount = cnt;
                best = l;
            }
        }
        // 兜底：全挂时选第一个非ipv6
        if (best == null) {
            for (FoundLive l : lives) {
                if (!l.url.toLowerCase().contains("ipv6")) { best = l; break; }
            }
            if (best == null && !lives.isEmpty()) best = lives.get(0);
        }
        android.util.Log.i(TAG, "pickBestLive: " + lives.size() + "个候选, 最多频道=" + bestCount + " (" + (best == null ? "null" : best.name) + ")");
        return best;
    }

    private static int countOccurrences(String text, String sub) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(sub, idx)) != -1) {
            count++;
            idx += sub.length();
        }
        return count;
    }

    private static boolean dTestLive(FoundLive l) {
        try {
            OkHttpClient cc = client().newBuilder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(8, TimeUnit.SECONDS)
                    .build();
            Request req = new Request.Builder().url(l.url)
                    .header("User-Agent", DISCOVER_UA)
                    .header("Accept", "*/*")
                    .build();
            Response resp = cc.newCall(req).execute();
            try {
                if (!resp.isSuccessful()) return false;
                ResponseBody body = resp.body();
                if (body == null) return false;
                String text = body.string();
                if (TextUtils.isEmpty(text) || text.length() < 20) return false;
                // m3u 格式：有 #EXTINF 即可
                if (text.contains("#EXTINF")) return true;
                // txt 格式：至少有一行“频道名,http”才算有效
                String[] lines = text.split("\n");
                int channelCount = 0;
                for (String line : lines) {
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("#")) continue;
                    // 频道名,url 或 组名,#genre#
                    if (t.contains(",") && t.toLowerCase().contains("http")) channelCount++;
                    if (channelCount >= 1) return true;
                }
                return false;
            } finally {
                resp.close();
            }
        } catch (Throwable t) {
            return false;
        }
    }

    /** 检测并清理已入库的死直播源（跟 dTestLive 同检测逻辑）。
     *  异步执行，callback 回调清理前/后数量。 */
    public interface CleanLivesCallback {
        void onResult(int before, int after, int removed);
    }
    public static void cleanDeadLives(final CleanLivesCallback callback) {
        final List<FoundLive> lives = getFoundLives();
        if (lives == null || lives.isEmpty()) {
            if (callback != null) callback.onResult(0, 0, 0);
            return;
        }
        NET_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                int before = lives.size();
                android.util.Log.i(TAG, ">>> 清理直播源: 检测 " + before + " 个");
                final List<FoundLive> good = new ArrayList<>();
                final AtomicInteger done = new AtomicInteger(0);
                final List<FoundLive> taskList = new ArrayList<>(lives);
                runWorkers(6, new WorkerTask<FoundLive>() {
                    @Override
                    public FoundLive take() {
                        synchronized (taskList) {
                            return taskList.isEmpty() ? null : taskList.remove(0);
                        }
                    }
                    @Override
                    public void process(FoundLive l) {
                        done.incrementAndGet();
                        if (dTestLive(l)) {
                            synchronized (good) {
                                good.add(l);
                            }
                        }
                    }
                });
                Hawk.put(HawkConfig.DISCOVER_LIVES, GSON.toJson(good));
                int removed = before - good.size();
                android.util.Log.i(TAG, ">>> 清理直播源完成: 可用" + good.size() + " / 删除" + removed);
                com.github.tvbox.osc.base.App.trace("清理直播源: 检测" + before + "个 可用" + good.size() + " 删除" + removed);
                if (callback != null) {
                    UI.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onResult(before, good.size(), removed);
                        }
                    });
                }
            }
        });
    }

    /** 提取直播源（config 里的 lives 数组），兼容 FongMi 格式和经典格式 */
    private static void dExtractLives(JsonElement j, List<FoundLive> out, String fromLabel) {
        if (j == null || !j.isJsonObject()) return;
        JsonObject o = j.getAsJsonObject();
        if (!o.has("lives")) return;
        try {
            JsonArray lives = o.getAsJsonArray("lives");
            for (JsonElement el : lives) {
                try {
                    if (!el.isJsonObject()) continue;
                    JsonObject live = el.getAsJsonObject();
                    // FongMi 格式：{type:"0", url:"http://...", epg:"...", playerType:-1}
                    // 经典格式：{name:"xxx", url:"http://...", epg:"..."}
                    String url = live.has("url") ? live.get("url").getAsString().trim() : "";
                    if (TextUtils.isEmpty(url) || !url.matches("(?i)^https?://.+")) continue;
                    String name = live.has("name") ? live.get("name").getAsString().trim() : fromLabel;
                    String epg = live.has("epg") ? live.get("epg").getAsString().trim() : "";
                    int playerType = live.has("playerType") && live.get("playerType").isJsonPrimitive()
                            ? live.get("playerType").getAsInt() : -1;
                    out.add(new FoundLive(name, url, epg, playerType));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 取搜到的直播源库 */
    public static List<FoundLive> getFoundLives() {
        String json = hawkGetStr(HawkConfig.DISCOVER_LIVES);
        if (TextUtils.isEmpty(json)) return new ArrayList<>();
        try {
            List<FoundLive> lives = GSON.fromJson(json, TYPE_FOUND_LIVES);
            return lives != null ? lives : new ArrayList<>();
        } catch (Throwable t) {
            android.util.Log.e(TAG, "getFoundLives 反序列化失败: " + t.getMessage());
            return new ArrayList<>();
        }
    }

    /** v2.1.111：内置直播源兜底名单（老洪实案：设备从未跑过搜源 → DISCOVER_LIVES 空
     *  → 首页/直播页"拉取失败自动换源"找不到下一个源，直接落遮罩报"直播源拉取失败"，
     *  而源本身（Guovin）是活的——"源没问题，是没添加到数据里"）。
     *  名单与 BUILTIN_LIVES 三线路一致（直连/镜像1/镜像2），2026-10-22 PC 实测三条：
     *  直连 200 / 镜像1 200 / 镜像2 403（连通检测会筛掉死线）。 */
    public static List<FoundLive> getFallbackLives() {
        List<FoundLive> list = new ArrayList<>();
        for (String[] b : BUILTIN_LIVES) {
            if (b.length >= 2 && b[1] != null && b[1].matches("(?i)^https?://.+")) {
                list.add(new FoundLive(b[0], b[1], LIVE_EPG_URL, -1));
            }
        }
        return list;
    }

    /** 取更新日志（供 UI 显示） */
    public static List<LogEntry> getUpdateLogs() {
        String json = hawkGetStr(HawkConfig.SOURCE_UPDATE_LOG);
        if (TextUtils.isEmpty(json)) return new ArrayList<>();
        try {
            List<LogEntry> logs = GSON.fromJson(json, TYPE_LOGS);
            return logs != null ? logs : new ArrayList<>();
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    /** 手动应用某个直播源到 LIVE_URL */
    public static void applyLive(String url) {
        if (TextUtils.isEmpty(url)) return;
        Hawk.put(HawkConfig.LIVE_URL, url);
        // 同步 EPG
        for (FoundLive l : getFoundLives()) {
            if (l.url.equals(url) && !TextUtils.isEmpty(l.epg)) {
                Hawk.put(HawkConfig.EPG_URL, l.epg);
                break;
            }
        }
        Hawk.put(HawkConfig.DISCOVER_LIVE_APPLIED, url);
        // 菲凡TV v1.3.5：立即重建直播频道组（原来要重启 App 才生效——点直播就没反应）
        try {
            ApiConfig.get().ensureLiveGroups();
        } catch (Throwable ignored) {
        }
    }

    /** 菲凡TV v1.4.1：重置直播频道列表——清空已解析的频道缓存，用当前 LIVE_URL 重建代理组。
     *  下次进直播会重新拉取直播源并解析出最新频道列表。
     *  场景：搜源清理死直播源后，频道列表还是旧数据（死源生成的分组），需要重置。 */
    public static void resetLiveGroups() {
        try {
            ApiConfig api = ApiConfig.get();
            String liveURL = Hawk.get(HawkConfig.LIVE_URL, "");
            if (liveURL == null || liveURL.trim().isEmpty()) {
                android.util.Log.w(TAG, "resetLiveGroups: LIVE_URL 为空，无直播源可重置");
                return;
            }
            // 强制清空所有已解析的频道组（不管来源）
            api.forceClearLiveGroups();
            // 重建代理组
            api.ensureLiveGroups();
            android.util.Log.i(TAG, "resetLiveGroups: 频道列表已重置 -> " + liveURL);
            com.github.tvbox.osc.base.App.trace("重置频道列表: 当前直播源=" + liveURL);
        } catch (Throwable t) {
            android.util.Log.e(TAG, "resetLiveGroups error: " + t.getMessage());
        }
    }

    /** 连通检测：api?ac=videolist&pg=1，type0 验 XML、type1 验 JSON code==1（老洪 dTest） */
    private static boolean dTest(FoundSite c) {
        try {
            String url = c.api + (c.api.contains("?") ? "&" : "?") + "ac=videolist&pg=1";
            Request req = new Request.Builder().url(url).header("User-Agent", DISCOVER_UA).build();
            OkHttpClient cc = client().newBuilder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .build();
            Response resp = cc.newCall(req).execute();
            try {
                if (!resp.isSuccessful()) return false;
                ResponseBody body = resp.body();
                if (body == null) return false;
                String text = body.string();
                if (c.type == 0) {
                    return text.contains("<?xml") || text.toLowerCase().contains("<list");
                }
                try {
                    JsonObject j = JsonParser.parseString(text).getAsJsonObject();
                    return j.has("code") && j.get("code").getAsInt() == 1;
                } catch (Throwable e) {
                    return false;
                }
            } finally {
                resp.close();
            }
        } catch (Throwable t) {
            return false;
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 工具
    // ─────────────────────────────────────────────────────────────────────────────

    /** 线程安全 md5 前 8 位（源 key 生成） */
    private static String md8(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(Math.abs(s.hashCode()));
        }
    }

    public static String fmtTime(long ts) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new java.util.Date(ts));
    }

    private static void toast(final Context context, final String msg) {
        if (context == null) return;
        UI.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(context.getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** 供 UI 显示的当前状态文本 */
    public static String stateText(Context context) {
        StringBuilder sb = new StringBuilder();
        if (running) {
            sb.append("进行中：").append(progress);
        } else {
            if (!TextUtils.isEmpty(lastMsg)) {
                sb.append("上次结果：").append(lastMsg);
            } else {
                sb.append("尚未搜过源");
            }
        }
        int days = Hawk.get(HawkConfig.AUTO_UPDATE_SOURCE_DAYS, 3);
        long last = Hawk.get(HawkConfig.LAST_SOURCE_UPDATE_END, 0L);
        sb.append("\n自动更新：").append(days <= 0 ? "已关闭" : days + " 天一次");
        sb.append("\n上次完成：").append(last > 0 ? fmtTime(last) : "无记录");
        int found = getFoundSites().size();
        sb.append("\n已导入可用源：").append(found).append(" 个");
        // 诊断：当前源列表实际数量 + 两次合并结果（定位"列表没源"问题的铁证）
        int listSize = 0;
        try {
            listSize = ApiConfig.get().getSourceBeanList().size();
        } catch (Throwable ignored) {
        }
        sb.append("\n源列表当前：").append(listSize).append(" 个（配置+源库").append(found).append("）");
        sb.append("\n").append(startupMergeInfo);
        sb.append("\n").append(lastMergeInfo);
        int lives = getFoundLives().size();
        if (lives > 0) sb.append("\n已导入直播源：").append(lives).append(" 个");
        return sb.toString();
    }
}
