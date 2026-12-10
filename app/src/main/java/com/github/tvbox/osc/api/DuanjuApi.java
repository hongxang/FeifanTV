package com.github.tvbox.osc.api;

import android.content.Context;

import com.aminography.redirectglide.RedirectGlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 短剧之家核心接入层（v2.1.84 起）—— 1:1 移植上游 lib/core_bridge.dart NativeRepository 语义。
 *
 * 调用范式（全部同步方法，可能带网络 IO，UI 层必须放子线程）：
 *   ensureInit → categories / catalog（浏览/搜索） → detail → resolve → [fallback 换线路]
 *              → 换集再 resolve … → 退出 cancelPlayback + release
 *
 * 契约要点（D:\AndroidDev\dzjz\op_contract.md 定案）：
 *   - 信封 {"ok":true,"data":…}/{"ok":false,"error":…,"code"?…}
 *   - beginRead 组（catalog/categories/suggestions/recommendations/metadata/danmaku/
 *     preload/prepareHandoff）注入 session + 严格递增 sequence（对齐 Dart _read）
 *   - resolve/cancelPlayback 只带 playback sequence；fallback 带 session+sequence
 *   - catalog 分页依据返回 hasMore（core 精确判定，非猜测页数）
 *   - resolve 返回 nativePlan：url=本地流代理（加密流在代理内解密），headers 连同透传播放器
 *   - cover op 返回 {path, heic}：站源海报经 core 管道下载/缓存（部分源需 Referer，直连会挂）
 *
 * v10146 双 so 路由：红果→core1（官方 4.6.25-102 新核，红果播放签名机）；黄豆/韩小圈/
 * 鬼片/剧果等其余站源→core2（自编译全源旧核 duanju_core2，官方新核非全源构建不含它们）；
 * 东梨纯 Java 不经 core。fallback/release 按 resolve 记录的 session→引擎映射路由，
 * cancelPlayback 双发，suggestions 默认 core1。
 * v2.1.131（非凡TV）：本文件自聚合 v10146 双 so 版 1:1 重建，仅封面段保留 TV 原生 RedirectGlideUrl。
 */
public final class DuanjuApi {

    private DuanjuApi() {
    }

    // ═══════════════════════════ 异常与信封 ═══════════════════════════

    /** core 公开错误（对应上游 AppFailure：message + code） */
    public static class CoreError extends Exception {
        public final String code;

        CoreError(String msg, String code) {
            super(msg == null ? "读取失败" : msg);
            this.code = code == null ? "" : code;
        }
    }

    private static final String TAG = "DuanjuApi";

    // ═══════════════════════════ 封面 Glide 模型 ═══════════════════════════

    /** v2.1.108：短剧封面浏览器 UA——部分图床对 okhttp 默认 UA 挑剔
     *  （guipianwu 403 / snzypic.vip 连接黑洞 22s / huangju 6s 慢放），
     *  换浏览器 UA 后全部 200 且稳定在 0.3~1.1s（PC 双 UA 实测）。 */
    private static final LazyHeaders COVER_HEADERS = new LazyHeaders.Builder()
            .addHeader("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
                            + "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
            .build();

    /** v2.1.108：短剧封面 Glide 模型工厂——裸 String 走全局 OkHttp 链路零 UA，
     *  直载被挑 UA 图床拒绝后逐张落入 core cover op 慢管道（FFI 单通道
     *  0.1~4s/张，PC 实测黄豆首图 4s），列表视觉"全慢"的根因。
     *  带 UA 的 RedirectGlideUrl 走同一 OkHttp 链路但 headers 全程携带
     *  （OkHttpRedirectUrlFetcher/OkHttpStreamFetcher 均透传），直载成功率
     *  拉满，core 兜底退回真正的保底位。 */
    public static RedirectGlideUrl coverModel(String url) {
        return new RedirectGlideUrl(url, COVER_HEADERS, 5);
    }

    private static JSONObject unwrap(String resp) throws CoreError {
        if (resp == null) throw new CoreError("本地核心无应答", "");
        JSONObject o;
        try {
            o = new JSONObject(resp);
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace(TAG + " 应答非JSON: " + clip(resp, 200));
            throw new CoreError("本地核心应答异常", "");
        }
        if (!o.optBoolean("ok", false)) {
            String msg = o.optString("error", "读取失败，请重试");
            String code = o.optString("code", "");
            // v2.1.86：所有 core 错误留痕（真实误因可从 fftv_trace 追溯）
            com.github.tvbox.osc.base.App.trace(TAG + " core错误 code=" + code + ": " + msg);
            throw new CoreError(msg, code);
        }
        JSONObject data = o.optJSONObject("data");
        return data != null ? data : new JSONObject();
    }

    /** v2.1.86：trace 截断工具（单行/限量）。 */
    static String clip(String s, int max) {
        if (s == null) return "";
        s = s.replace("\n", " ").replace("\r", " ");
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    /** 底层请求：action 键 + 信封解包（包级静态：DuanjuCoreServer 探针共用）。
     *  v10146 双 so 路由：按请求内站源（顶层 source 或 drama.source）选引擎——
     *  红果→core1（官方新核）；黄豆/韩小圈/鬼片/剧果等其余站源→core2（全源旧核）；
     *  无站源的 op（suggestions 等）默认 core1；fallback/release/cancelPlayback
     *  无站源可判，走 callEngine 显式指定（session→引擎映射）。 */
    static JSONObject call(JSONObject input) throws CoreError {
        return callEngine(input, engineIs2(input));
    }

    /** v10146：显式引擎调用（探针/会话类 op 用）。 */
    static JSONObject callEngine(JSONObject input, boolean useCore2) throws CoreError {
        if (!inited) throw new CoreError("短剧之家核心未初始化", "");
        try {
            String resp = useCore2 ? DuanjuCore.request2(input.toString())
                    : DuanjuCore.request(input.toString());
            return unwrap(resp);
        } catch (CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new CoreError("本地核心调用失败", "");
        }
    }

    /** v10146：引擎路由判据；v10148 红果独立进程按进程定核——:hongguo 进程恒走
     *  core1；主进程站源非红果/东梨走 core2，无站源 op（suggestions 等）默认 core2。 */
    static boolean engineIs2(JSONObject input) {
        try {
            if (DuanjuProcess.isHongguo()) return false;
            String src = input == null ? "" : input.optString("source", "");
            if (src.isEmpty() && input != null) {
                JSONObject d = input.optJSONObject("drama");
                if (d != null) src = d.optString("source", "");
            }
            if (src.isEmpty()) return true;
            return !"hongguo".equals(src) && !"dongli".equals(src);
        } catch (Throwable t) {
            return true;
        }
    }

    /** beginRead 组请求：注入 session + 严格递增 sequence（对齐 Dart _read；探针共用同一计数器保证全局单调）。 */
    static JSONObject read(String scope, JSONObject input) throws CoreError {
        return call(stamp(scope, input));
    }

    /** beginRead 字段注入（只打戳不执行；探针服务生成请求文本用）。 */
    static JSONObject stamp(String scope, JSONObject input) {
        try {
            input.put("session", OWNER + ":" + scope);
            input.put("sequence", READ_SEQ.incrementAndGet());
        } catch (Throwable ignored) {
        }
        return input;
    }

    // ═══════════════════════════ 初始化 ═══════════════════════════

    private static volatile boolean inited = false;
    private static volatile String coreVersion = "";
    /** v10146：core2（全源旧核）引擎版本。 */
    private static volatile String core2Version = "";
    /** core 引擎目录（initialize 的 directory 参数） */
    private static File engineDir = null;

    /** 幂等初始化：进程内首个使用者调用。
     *  v10148 红果独立进程：:hongguo 进程只装 core1（官方新核，红果付费集签名机，
     *  目录 duanju）；主进程只装 core2（全源旧核，黄豆/韩小圈/鬼片/剧果/东梨，
     *  目录 duanju2）——双 Go runtime 物理隔离。两分支失败即抛（调用方放行走
     *  各自 Java 链：红果 Gorgon 链 / 东梨纯 Java）。 */
    public static synchronized void ensureInit(Context ctx) throws CoreError {
        if (inited) return;
        if (DuanjuProcess.isHongguo()) {
            if (!DuanjuCore.isReady()) {
                throw new CoreError("本地核心不可用: " + DuanjuCore.notReadyReason(), "");
            }
            try {
                File dir = new File(ctx.getFilesDir(), "duanju");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                JSONObject req = new JSONObject();
                req.put("action", "initialize");
                req.put("directory", dir.getAbsolutePath());
                JSONObject data = unwrap(DuanjuCore.request(req.toString()));
                coreVersion = data.optString("version", "");
                engineDir = dir;
                com.github.tvbox.osc.base.App.trace("DuanjuApi init ok: core=" + coreVersion
                        + " allSources=" + data.optBoolean("allSources", false));
                inited = true;
            } catch (CoreError e) {
                throw e;
            } catch (Throwable t) {
                throw new CoreError("核心初始化失败: " + t.getMessage(), "");
            }
            return;
        }
        if (!DuanjuCore.isReady2()) {
            throw new CoreError("本地核心不可用: " + DuanjuCore.notReadyReason2(), "");
        }
        try {
            File dir2 = new File(ctx.getFilesDir(), "duanju2");
            //noinspection ResultOfMethodCallIgnored
            dir2.mkdirs();
            JSONObject req = new JSONObject();
            req.put("action", "initialize");
            req.put("directory", dir2.getAbsolutePath());
            JSONObject data = unwrap(DuanjuCore.request2(req.toString()));
            core2Version = data.optString("version", "");
            engineDir = dir2;
            com.github.tvbox.osc.base.App.trace("DuanjuApi core2 init ok: core=" + core2Version
                    + " allSources=" + data.optBoolean("allSources", false));
            inited = true;
        } catch (CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new CoreError("核心初始化失败: " + t.getMessage(), "");
        }
    }

    public static boolean isInited() {
        return inited;
    }

    public static String coreVersion() {
        return coreVersion;
    }

    /** v10146：core2（全源旧核）引擎版本（未初始化为空串）。 */
    public static String core2Version() {
        return core2Version;
    }

    /** 探针服务用：engine 目录（未初始化为 null）。 */
    static File engineDir() {
        return engineDir;
    }

    // ═══════════════════════════ 会话/序号 ═══════════════════════════
    // 对齐上游：读组与播放组各自计数器，单调递增；OWNER 进程内稳定。

    private static final String OWNER = "fftv" + android.os.Process.myPid();
    private static final AtomicLong READ_SEQ = new AtomicLong(0);
    private static final AtomicLong PLAY_SEQ = new AtomicLong(System.currentTimeMillis() * 1000L);

    /** v10146 双 so：plan.session → 引擎（TRUE=core2），resolve 记录、release 清除；fallback 据此路由。 */
    private static final ConcurrentHashMap<String, Boolean> SESSION_ENGINE = new ConcurrentHashMap<>();

    // ═══════════════════════════ 站源表 ═══════════════════════════
    // 短剧之家 v2.0.67 全站源构建（13 源）；名称按 main 参照源码 SourceSite + 子源语义标注，
    // 仅影响 UI 显示，不影响请求。

    public static final class Source {
        public final String id;
        public final String name;

        Source(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    // v10145（2026-11-05）：红果切 core 引擎——so 升 4.6.25-102（上游 11-02 热修
    // 「修复播放接口失效」全套进 core：hongguoPlayerArgus/Ladon 播放签名+device_register
    // +multi_video_model/preload）。arm64 有 core 走 core 全链（期望免费+付费集全活，
    // 加密流走 core 内置本地流代理）；32 位包缺 so 回落 HongguoAppSource 纯 Java
    // （免费集 C 线活/付费集死；老定案：so 只出过 arm64，32 位包只放红果）。
    // v2.1.97：红果复活（Java 直连轻签名路线，HongguoAppSource）——目录/详情
    // Gorgon 轻签名、取流 video_model 不签名（带签名头反被 200 空体）、全档加密流
    // 走本地解密代理；so 签名机三件套已从工程移除（协议细节见 op_contract.md §11）。
    // v2.1.90：再裁野果（6→5）。2026-10-19 活体探针复诊：野果域名发现链锁死在死域名
    // able.fzchosdi.cc（25s context deadline 超时，两连测同败），analyze.buxefaex.cc 发现
    // 亦不成功，PC 与用户真机表现一致（真机「列表出不来」）。域名表内置于 so（guoapp
    // yeguoBaseURL+transit 发现），Java 层无解，按红果/黄果同批死源处置移除。
    // v2.1.89 遗留说明：黄豆免费线路仅第 1 集（ep2+ 报「本集需金币解锁」），排播放问题
    // 时注意区分付费墙与链路故障。
    // v10141（老洪 2026-11-03）：裁青空次元（sorani）——服务端探活虽 200，真机体验无效，栏目直接移除。
    public static final Source[] SOURCES = {
            new Source("hongguo", "红果"),
            new Source("huangdou", "黄豆"),
            new Source("hanxiaoquan", "韩小圈"),
            new Source("guipian", "鬼片"),
            new Source("huangju", "剧果"),
            new Source("dongli", "东梨"),
    };

    /**
     * v2.1.102（32 位包适配）：可用源视图；v10148 红果独立进程定案（老洪）：
     * :hongguo 进程恒只放红果（官方核付费集链）；主进程摘红果，core2 就绪放
     * 黄豆/韩小圈/鬼片/剧果/东梨 5 源；core2 未就绪（32 位包/so 异常）保底东梨
     * （纯 Java 直连恒可用，L505/545/600/629 四处无条件 Java 分支）。 */
    public static Source[] availableSources() {
        if (DuanjuProcess.isHongguo()) return new Source[]{SOURCES[0]};
        if (DuanjuCore.isReady2()) {
            return new Source[]{SOURCES[1], SOURCES[2], SOURCES[3], SOURCES[4], SOURCES[5]};
        }
        return new Source[]{SOURCES[5]};
    }

    /** v10148 红果独立进程：默认源按进程定——:hongguo 进程恒红果（官方核）。
     *  v2.1.141（老洪 2026-11-14）：主进程默认改东梨（纯 Java 直连零 core 依赖，
     *  最稳；原默认韩小圈）。 */
    public static String defaultSource() {
        return DuanjuProcess.isHongguo() ? SOURCES[0].id : SOURCES[5].id;
    }

    public static String sourceName(String id) {
        for (Source s : SOURCES) if (s.id.equals(id)) return s.name;
        return id;
    }

    // ═══════════════════════════ 数据模型 ═══════════════════════════

    /** 目录/详情中的剧（保留原始 JSON 以无损往返回传 core）。 */
    public static final class Drama {
        public final JSONObject raw;

        public Drama(JSONObject raw) {
            // 防御性拷贝：UI 层不再改动即原样回传
            this.raw = raw;
        }

        public String id() {
            return raw.optString("id", "");
        }

        public String source() {
            return raw.optString("source", "");
        }

        public String title() {
            String t = raw.optString("title", "");
            return t.isEmpty() ? raw.optString("name", "短剧") : t;
        }

        public String cover() {
            // v2.1.168：红果封面出参统一改写——core catalog 给的是字节签名图床
            // HEIC 模板 URL（5.1 无 HEIF 解码全灭，真机 fail-cache 实锤），
            // 换 byteimg 公开域 JPEG 同图（hash 即图片 ID）
            String c = raw.optString("cover", "");
            if ("hongguo".equals(source()) && c.contains("fqnovelpic.com")) {
                String fixed = HongguoAppSource.rewriteHongguoCover(c);
                if (!fixed.isEmpty()) return fixed;
            }
            return c;
        }

        public String description() {
            String d = raw.optString("description", "");
            return d.isEmpty() ? raw.optString("intro", "") : d;
        }

        public int episodes() {
            return raw.optInt("episodes", 0);
        }

        public String category() {
            return raw.optString("category", "");
        }

        public String heat() {
            return raw.optString("heat", "");
        }

        /** VIP 状态：true/false/null（null=未知，黄豆源语义）。 */
        public Boolean vip() {
            if (!raw.has("vip") || raw.isNull("vip")) return null;
            if (raw.optBoolean("vip", false)) return Boolean.TRUE;
            return raw.has("metadataSchema") && raw.optInt("metadataSchema", 0) >= 1
                    ? Boolean.FALSE : null;
        }

        public String tags() {
            StringBuilder sb = new StringBuilder();
            try {
                JSONArray a = raw.optJSONArray("tags");
                if (a != null) {
                    for (int i = 0; i < a.length(); i++) {
                        if (i > 0) sb.append(" ");
                        sb.append(a.optString(i));
                    }
                }
            } catch (Throwable ignored) {
            }
            return sb.toString();
        }

        /** 详情返回的 drama 与原 drama 合并（返回新对象，后者非空字段优先）。 */
        public Drama merge(Drama fresh) {
            try {
                if (fresh == null || fresh.raw == null) return this;
                JSONObject m = new JSONObject(fresh.raw.toString());
                String[] passthrough = {"id", "source", "sourceId"};
                for (String k : new String[]{"title", "description", "cover", "category",
                        "heat", "onlineDate", "releaseStatus"}) {
                    if (!m.has(k) || TextIsEmpty(m.optString(k, ""))) {
                        if (raw.has(k)) m.put(k, raw.opt(k));
                    }
                }
                for (String k : passthrough) {
                    if (TextIsEmpty(m.optString(k, "")) && raw.has(k)) m.put(k, raw.opt(k));
                }
                if (raw.optInt("episodes", 0) > 0 && m.optInt("episodes", 0) <= 0) {
                    m.put("episodes", raw.optInt("episodes", 0));
                }
                return new Drama(m);
            } catch (Throwable t) {
                return this;
            }
        }

        private static boolean TextIsEmpty(String s) {
            return s == null || s.trim().isEmpty();
        }

        /** 回传 core（对齐 Dart Drama.toJson：metadataSchema=1 + 全字段）。 */
        public JSONObject toJson() {
            try {
                JSONObject o = new JSONObject(raw.toString());
                if (!o.has("metadataSchema")) o.put("metadataSchema", 1);
                if (!o.has("id")) o.put("id", "");
                if (!o.has("title")) o.put("title", title());
                if (!o.has("episodes")) o.put("episodes", 0);
                if (!o.has("tags")) o.put("tags", new JSONArray());
                return o;
            } catch (Throwable t) {
                return raw;
            }
        }
    }

    /** detail 返回：{drama, chapters[], warning}。 */
    public static final class Detail {
        public final Drama drama;
        public final List<JSONObject> chapters;
        public final String warning;

        Detail(Drama drama, List<JSONObject> chapters, String warning) {
            this.drama = drama;
            this.chapters = chapters;
            this.warning = warning;
        }

        public int chapterNumber(JSONObject ch, int fallback) {
            Object ce = ch.opt("currentEpisode");
            if (ce instanceof Number) {
                int n = ((Number) ce).intValue();
                if (n > 0) return n;
            } else if (ce instanceof String) {
                try {
                    int n = Integer.parseInt(((String) ce).trim());
                    if (n > 0) return n;
                } catch (Throwable ignored) {
                }
            }
            return fallback;
        }

        public String chapterTitle(JSONObject ch, int pos) {
            String t = ch.optString("title", "");
            return t.isEmpty() ? "第" + pos + "集" : t;
        }

        public boolean chapterVip(JSONObject ch) {
            return ch.optBoolean("vip", false);
        }
    }

    /** catalog 返回：{items[], hasMore, page, warning, fresh}。 */
    public static final class CatalogPage {
        public final List<Drama> items;
        public final boolean hasMore;

        CatalogPage(List<Drama> items, boolean hasMore) {
            this.items = items;
            this.hasMore = hasMore;
        }
    }

    /** nativePlan：url=本地流代理，headers 透传播放器。 */
    public static final class Plan {
        public String url = "";
        public final Map<String, String> headers = new LinkedHashMap<>();
        public String session = "";
        public String danmakuId = "";
        public int routeIndex = 0;
        public int routeCount = 1;
        public int quality = 0;
        public boolean local = false;

        public boolean hasAlternative() {
            return session != null && !session.isEmpty() && routeIndex + 1 < routeCount;
        }
    }

    // ═══════════════════════════ 业务 API ═══════════════════════════

    /**
     * 站源分类（注入"全部"= 空串 id，对齐上游 CatalogCategory.all）。
     * 返回 List<String[]{id, name}。
     */
    public static List<String[]> categories(String source, boolean force) throws CoreError {
        // v2.1.97：红果 Java 直连源（硬编码三分类，不走 core）
        if (HongguoAppSource.SOURCE_ID.equals(source) && !DuanjuCore.isReady()) return HongguoAppSource.categories();
        // 东梨 Java 直连源（只曝“全部”，catalog 恒热榜）
        if (DongliAppSource.SOURCE_ID.equals(source)) return DongliAppSource.categories();
        try {
            JSONObject in = new JSONObject();
            in.put("action", "categories");
            in.put("source", source);
            in.put("force", force);
            JSONObject data = read("categories-" + source, in);
            List<String[]> out = new ArrayList<>();
            out.add(new String[]{"", "全部"});
            JSONArray items = data.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject c = items.optJSONObject(i);
                    if (c == null) continue;
                    String id = c.optString("id", "");
                    String name = c.optString("name", "全部");
                    // 去重（部分源分类含"全部"重复项）
                    boolean dup = false;
                    for (String[] e : out) if (e[0].equals(id)) { dup = true; break; }
                    if (!dup) out.add(new String[]{id, name});
                }
            }
            return out;
        } catch (CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new CoreError("分类读取失败", "");
        }
    }

    /** 目录/搜索（search=带 query 的 catalog；分页由 hasMore 判定）。 */
    public static CatalogPage catalog(String source, String category, int page,
                                      String query, boolean force) throws CoreError {
        // v2.1.97：红果 Java 直连源（浏览走 landpage 轻签名，搜索走双通道）
        if (HongguoAppSource.SOURCE_ID.equals(source) && !DuanjuCore.isReady()) {
            if (query != null && !query.trim().isEmpty())
                return HongguoAppSource.search(query.trim(), page);
            return HongguoAppSource.catalog(category, page);
        }
        // 东梨 Java 直连源（浏览=热榜，搜索=/v3/search）
        if (DongliAppSource.SOURCE_ID.equals(source)) {
            if (query != null && !query.trim().isEmpty())
                return DongliAppSource.search(query.trim(), page);
            return DongliAppSource.catalog(category, page);
        }
        try {
            JSONObject in = new JSONObject();
            in.put("action", "catalog");
            in.put("source", source);
            in.put("category", category == null ? "" : category);
            in.put("page", page);
            in.put("query", query == null ? "" : query);
            in.put("force", force);
            JSONObject data = read("catalog-" + source, in);
            List<Drama> items = new ArrayList<>();
            JSONArray arr = data.optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject d = arr.optJSONObject(i);
                    if (d != null && d.has("id")) items.add(new Drama(d));
                }
            }
            return new CatalogPage(items, data.optBoolean("hasMore", false));
        } catch (CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new CoreError("目录读取失败", "");
        }
    }

    /** 搜索联想（仅部分源支持；失败返回空列表不致命）。 */
    public static List<String> suggestions(String query) {
        try {
            JSONObject in = new JSONObject();
            in.put("action", "suggestions");
            in.put("query", query);
            JSONObject data = read("suggestions", in);
            List<String> out = new ArrayList<>();
            JSONArray arr = data.optJSONArray("items");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "");
                if (!s.isEmpty()) out.add(s);
            }
            return out;
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    /** 剧详情：{drama, chapters, warning}。 */
    /** v2.1.183：抽分集 vid（V5 通道需要）——chapter.opt("vid") → videoUrl 的
      * hongguo-cenc://<vid> scheme 提取 → 空（聚合 v10194 同款实现照抄） */
    public static String vidOf(JSONObject chapter) {
        if (chapter == null) return "";
        String vid = chapter.optString("vid", "").trim();
        if (!vid.isEmpty()) return vid;
        String vu = chapter.optString("videoUrl", "").trim();
        int p = vu.indexOf("://");
        if (p > 0) {
            String tail = vu.substring(p + 3).trim();
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("hongguo-cenc://([0-9]{8,25})").matcher(vu);
            if (m.find()) return m.group(1);
        }
        String id = chapter.optString("id", "").trim();
        int q = id.lastIndexOf(':');
        if (q >= 0 && id.substring(q + 1).trim().matches("[0-9]{8,25}")) return id.substring(q + 1).trim();
        return "";
    }

    public static Detail detail(Drama drama) throws CoreError {
        // v2.1.97：红果 Java 直连源
        if (drama != null && HongguoAppSource.SOURCE_ID.equals(drama.source()) && !DuanjuCore.isReady())
            return HongguoAppSource.detail(drama);
        // 东梨 Java 直连源
        if (drama != null && DongliAppSource.SOURCE_ID.equals(drama.source()))
            return DongliAppSource.detail(drama);
        try {
            JSONObject in = new JSONObject();
            in.put("action", "detail");
            in.put("drama", drama.toJson());
            JSONObject data = call(in);
            JSONObject dj = data.optJSONObject("drama");
            Drama merged = dj != null ? drama.merge(new Drama(dj)) : drama;
            List<JSONObject> chapters = new ArrayList<>();
            JSONArray chs = data.optJSONArray("chapters");
            if (chs != null) for (int i = 0; i < chs.length(); i++) {
                JSONObject c = chs.optJSONObject(i);
                if (c != null) chapters.add(c);
            }
            return new Detail(merged, chapters, data.optString("warning", ""));
        } catch (CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new CoreError("详情读取失败", "");
        }
    }

    /** 解析播放（resolve：只带 playback sequence，对齐 Dart；index=集号非下标）。 */
    public static Plan resolve(Drama drama, JSONObject chapter, int index, int quality) throws CoreError {
        // v2.1.183 修正（老洪真机实测：V5 没被调用，trace 实锤走了 core 10s 超时）：
        // isReady 只证明 so 加载成功，不证明协议活着——4.6.69 核已被字节封杀
        // resolve，isReady=true 反而把 V5 挡在门外。红果 resolve 一律 V5 优先
        //（HongguoAppSource.resolve 内部链：V5 → C 线 → B 线）；无 vid 的合成集
        //（core detail 补全章节）走不了 V5，落回 core 旧链由 10s 守卫兜底。
        if (drama != null && HongguoAppSource.SOURCE_ID.equals(drama.source())
                && !vidOf(chapter).trim().isEmpty())
            return HongguoAppSource.resolve(drama, chapter, index, quality);
        // 东梨 Java 直连源（play_url 一次拿全集直链，裸 mp4）
        if (drama != null && DongliAppSource.SOURCE_ID.equals(drama.source()))
            return DongliAppSource.resolve(drama, chapter, index, quality);
        try {
            JSONObject in = new JSONObject();
            in.put("action", "resolve");
            in.put("drama", drama.toJson());
            if (chapter != null) in.put("chapter", new JSONObject(chapter.toString()));
            in.put("index", index);
            in.put("quality", quality);
            in.put("sequence", PLAY_SEQ.incrementAndGet());
            // v2.1.86：请求/应答留痕（截断），真机无 adb 时从 fftv_trace 可复现完整链
            com.github.tvbox.osc.base.App.trace("DJ resolve req: " + clip(in.toString(), 400));
            long t0 = android.os.SystemClock.elapsedRealtime();
            boolean use2 = engineIs2(in);
            // v2.1.168：10s 守卫（聚合 v10184 定案）——so 失效的症状是静默挂起不抛错，
            // 直接调会把播放页卡死在“解析中”；超时判死抛错，页面可重试/换集
            final JSONObject fin = in;
            Plan p = guarded(10_000L, () -> parsePlan(callEngine(fin, use2)), "解析");
            // v2.1.168：engine 预取缓存命中时 url 是裸文件路径（local=true），
            // 直接喂播放器报 no protocol —— 统一转 file://（移植说明 §2.2 实锤坑）
            if (p.local && !p.url.startsWith("http") && !p.url.startsWith("file:")) {
                p.url = "file://" + p.url;
            }
            if (!p.session.isEmpty()) SESSION_ENGINE.put(p.session, use2 ? Boolean.TRUE : Boolean.FALSE);
            com.github.tvbox.osc.base.App.trace("DJ resolve ok(" + (android.os.SystemClock.elapsedRealtime() - t0)
                    + "ms) url=" + clip(p.url, 120) + " route=" + (p.routeIndex + 1) + "/" + p.routeCount
                    + " local=" + p.local + " session=" + clip(p.session, 16));
            return p;
        } catch (CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new CoreError("解析失败", "");
        }
    }

    /** 换线路（fallback：session=当前 plan 会话 + playback sequence）。 */
    public static Plan fallback(String session) throws CoreError {
        try {
            JSONObject in = new JSONObject();
            in.put("action", "fallback");
            in.put("session", session);
            in.put("sequence", PLAY_SEQ.incrementAndGet());
            Boolean eng = SESSION_ENGINE.get(session);
            boolean use2 = eng != null && eng.booleanValue();
            long t0 = android.os.SystemClock.elapsedRealtime();
            final JSONObject fin = in;
            Plan p = guarded(10_000L, () -> parsePlan(callEngine(fin, use2)), "换线路");
            com.github.tvbox.osc.base.App.trace("DJ fallback ok(" + (android.os.SystemClock.elapsedRealtime() - t0)
                    + "ms) url=" + clip(p.url, 120) + " route=" + (p.routeIndex + 1) + "/" + p.routeCount);
            return p;
        } catch (CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new CoreError("换线路失败", "");
        }
    }

    /** v2.1.168：FFI 调用 10s 守卫（聚合 v10184 定案移植）——core 引擎失效时
     *  DuanjuRequest 静默挂起不抛错（上游平均两天失效一次，换装窗口期常见），
     *  超时判死让播放页能提示重试而非卡死。守卫线程 daemon：FFI 阻塞在中途时
     *  interrupt 不生效，线程泄漏到进程结束可接受（只在 so 已死时发生）。 */
    private static <T> T guarded(long timeoutMs, java.util.concurrent.Callable<T> c, String what) throws CoreError {
        java.util.concurrent.FutureTask<T> ft = new java.util.concurrent.FutureTask<>(c);
        Thread t = new Thread(ft, "dj-guarded");
        t.setDaemon(true);
        t.start();
        try {
            return ft.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException ee) {
            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
            if (cause instanceof CoreError) throw (CoreError) cause;
            throw new CoreError(what + "失败", "");
        } catch (Throwable t2) {
            try { t.interrupt(); } catch (Throwable ignored) { }
            throw new CoreError(what + "超时（引擎无响应，短剧核可能已过期）", "TIMEOUT");
        }
    }

    /** 尽力而为的释放（换集/退出时调用，失败静默）。 */
    public static void releaseQuiet(String session) {
        if (session == null || session.isEmpty()) return;
        Boolean eng = SESSION_ENGINE.remove(session);
        boolean use2 = eng != null && eng.booleanValue();
        try {
            JSONObject in = new JSONObject();
            in.put("action", "release");
            in.put("session", session);
            callEngine(in, use2);
        } catch (Throwable ignored) {
        }
    }

    /** 尽力而为的取消播放（退出时调用）。v10146 双 so：两引擎各发一次
     *  （无活跃会话一方的错误被静默吞）。 */
    public static void cancelPlaybackQuiet() {
        for (int i = 0; i < 2; i++) {
            try {
                JSONObject in = new JSONObject();
                in.put("action", "cancelPlayback");
                in.put("sequence", PLAY_SEQ.incrementAndGet());
                callEngine(in, i == 1);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 站源海报：core 管道下载/缓存 → {path, heic}，失败返回空串。 */
    public static String coverPath(Drama drama) {
        if (drama != null && HongguoAppSource.SOURCE_ID.equals(drama.source())) {
            // v2.1.98：红果签名图床唯一可访问格式是完整模板 HEIC URL（剥模板段=403，
            // v2.1.97"剥模板留原图直载"方案作废）→ Java 下载转码 JPEG 缓存；
            // 失败返回 ""（Home 兜底 Glide 直载完整 URL，能解 HEIC 的盒子直接成功）
            return HongguoAppSource.coverFile(drama.cover());
        }
        // 东梨：封面为标准 webp/jpg CDN URL 无防盗链，Glide 直载；返回 "" 让 UI 兜底直载
        if (drama != null && DongliAppSource.SOURCE_ID.equals(drama.source())) {
            return "";
        }
        try {
            JSONObject in = new JSONObject();
            in.put("action", "cover");
            in.put("drama", drama.toJson());
            JSONObject data = call(in);
            String p = data.optString("path", "");
            return p == null ? "" : p;
        } catch (Throwable t) {
            return "";
        }
    }

    private static Plan parsePlan(JSONObject data) throws CoreError {
        Plan p = new Plan();
        p.url = data.optString("url", "");
        if (p.url.isEmpty()) throw new CoreError("本集暂时无法播放", "");
        JSONObject h = data.optJSONObject("headers");
        if (h != null) {
            Iterator<String> it = h.keys();
            while (it.hasNext()) {
                String k = it.next();
                p.headers.put(k, h.optString(k, ""));
            }
        }
        p.session = data.optString("session", "");
        p.danmakuId = data.optString("danmakuId", "");
        p.routeIndex = data.optInt("routeIndex", 0);
        p.routeCount = data.optInt("routeCount", 1);
        if (p.routeCount < 1) p.routeCount = 1;
        p.quality = data.optInt("quality", 0);
        p.local = data.optBoolean("local", false);
        return p;
    }
}
