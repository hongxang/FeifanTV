package com.github.tvbox.osc.api;

import org.json.JSONArray;
import org.json.JSONObject;

import com.github.catvod.utils.Prefers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 红果App源 · Java 直连实现（v2.1.107 B线免签重建：web SSR 目录/搜索/详情 + 批量端点取流）
 * ═════════════════════════════════════════════════════════════════════════
 *
 * v2.1.107 背景：旧 App API 三接口（landpage/video_detail/video_model 单条）全部
 * 200 空体（2026-10-21 双探针实测，字节点端点端侧降级；桌面版同日也挂，官方 1.0.18
 * 修复源码亲口证实单条路由已死"legacy single-video route now returns an empty
 * successful body"）。
 *
 * B 线新链（PC 四 PoC 全绿，全部免签）：
 *  - 目录/搜索/详情：官网 SSR（hongguoduanju.com /category/<route>?page=N、
 *    /search/<kw>?page=N、/detail?series_id=）解析 _ROUTER_DATA 结构化数据——
 *    付费 515 集剧 vid_list 完整返回（与 App 接口逐位一致），search 10条/页
 *    page=N 真翻页，category 路径 real-drama/comic-drama/ai-drama
 *  - 取流：POST /novel/player/multi_video_model/v1/（桌面 1.0.18 修复同款，
 *    ★零签名★；空 200 波次快打重试 v2.1.120（同非凡Web聚合器同日修复），业务错误立即上抛）
 *    → data[vid].video_model.video_list 每轨 main_url(CDN密文) + spade_a
 *  - 解密/播放：沿用既有 deriveKey（unwrap_v1 纯算法）+ HongguoProxyServer
 *    本地解密代理，零改动
 *
 * v2.1.121 C线（当前主链）：官网 web play-info 取流（POST
 * /api/video/protected/play-info，Chrome UA + x-xs-from-web:1）→ 全片下载
 * → unwrap_v1(flag=1) → fMP4 CENC 双模式解密 → 音视频双轨合并 → 本地明文文件
 * 注册进 ProxyServer /hgf/ 播放（HongguoWebPlay，方案A；按集+档 LRU 缓存）。
 * B线批量端点保留为降级链。
 *
 * 历史路线存档：v2.1.97 轻签名（landpage/video_detail X-Gorgon）已死；
 * signGorgon/queryBase 等签名代码保留不调用（节点恢复时可回切）。
 *
 * 集成：DuanjuApi 按 source=="hongguo" 分流（categories/catalog[含搜索]/detail/
 * resolve/coverPath），三个 UI Activity 零改动。
 */
public final class HongguoAppSource {

    private HongguoAppSource() {
    }

    static final String SOURCE_ID = "hongguo";

    private static final String API_BASE = "https://api5-normal-sinfonlineb.fqnovel.com";
    private static final String WEB_BASE_DEFAULT = "https://hongguoduanju.com";

    /** 短剧源体制（2026-10-31）：与 HongguoApi.base() 同源——LxCosSync 下发体检过的活站点写入 Prefers（key: hongguo_base），空则官网 */
    static String webBase() {
        String v = Prefers.getString("hongguo_base");
        return v == null || v.trim().isEmpty() ? WEB_BASE_DEFAULT : v;
    }
    /** v2.1.107 B线：旧三接口存档（已全 200 空体，不再调用）。
     *  PATH_LANDPAGE / PATH_DETAIL / PATH_VIDEO_MODEL */
    private static final String PATH_LANDPAGE = "/reading/distribution/category/landpage/v/";
    private static final String PATH_DETAIL = "/novel/player/video_detail/v1/";
    private static final String PATH_VIDEO_MODEL = "/novel/player/video_model/v1/";
    /** v2.1.107 B线：免签批量取流端点（桌面 1.0.18 修复同款） */
    private static final String PATH_BATCH_VIDEO_MODEL = "/novel/player/multi_video_model/v1/";
    /** 选档清晰度封顶（电视解码/带宽稳定性） */
    private static final int MAX_QUALITY = 1080;
    /** v2.1.103：非 JSON 应答错误标记（postBatch() 据此快速重试） */
    private static final String ERR_RESP_NON_JSON = "hg_nonjson";
    /** v2.1.107 B线：200 空体标记（postBatch() 据此波次快打续发，v2.1.120） */
    private static final String ERR_EMPTY_RESP = "hg_empty";

    // ═══════════════════ 设备标识（随机一次，进程内复用）═══════════════════

    private static final SecureRandom RNG = new SecureRandom();

    private static String randomDeviceId() {
        // 19 位数字（1e18 + rand % 8e18），对齐 guoapp 随机设备策略
        long r = (RNG.nextLong() & 0x7FFFFFFFFFFFFFFFL) % 8000000000000000000L;
        return String.valueOf(1000000000000000000L + r);
    }

    private static final String DEVICE_ID = randomDeviceId();
    private static final String INSTALL_ID = randomDeviceId();

    // ═══════════════════ Gorgon 轻签名（provider_hongguo_sign.go 1:1）═══════════════════

    private static final int[] SIGN_KEY = {
            0x44, 0xb9, 0xb9, 0xd9, 0xa4, 0xae, 0xf9, 0xfc, 0xa4, 0x93,
            0xaa, 0x75, 0x7c, 0xa3, 0xc2, 0xc4, 0xa4, 0x96, 0x93, 0x8f};

    private static int rotl8(int v, int n) {
        return ((v << n) | (v >>> (8 - n))) & 0xFF;
    }

    private static int reverse8(int v) {
        int r = 0;
        for (int i = 0; i < 8; i++) if ((v & (1 << i)) != 0) r |= 1 << (7 - i);
        return r;
    }

    private static byte[] md5(byte[] data) throws IOException {
        try {
            return MessageDigest.getInstance("MD5").digest(data);
        } catch (Throwable t) {
            throw new IOException("MD5 unavailable");
        }
    }

    /** X-Gorgon：hex(84 04 40 1c 00 00 + 20字节混淆payload)，小写。 */
    static String signGorgon(String rawQuery, byte[] body, long unixSec) throws IOException {
        int[] p = new int[20];
        byte[] qh = md5(rawQuery.getBytes(StandardCharsets.UTF_8));
        p[0] = qh[0] & 0xFF;
        p[1] = qh[1] & 0xFF;
        p[2] = qh[2] & 0xFF;
        p[3] = qh[3] & 0xFF;
        if (body != null && body.length > 0) {
            byte[] bh = md5(body);
            p[4] = bh[0] & 0xFF;
            p[5] = bh[1] & 0xFF;
            p[6] = bh[2] & 0xFF;
            p[7] = bh[3] & 0xFF;
        }
        p[12] = 0;
        p[13] = 6;
        p[14] = 11;
        p[15] = 28;
        p[16] = (int) ((unixSec >>> 24) & 0xFF);
        p[17] = (int) ((unixSec >>> 16) & 0xFF);
        p[18] = (int) ((unixSec >>> 8) & 0xFF);
        p[19] = (int) (unixSec & 0xFF);
        for (int i = 0; i < 20; i++) p[i] ^= SIGN_KEY[i];
        for (int i = 0; i < 20; i++) {
            int mixed = rotl8(p[i], 4) ^ p[(i + 1) % 20];
            p[i] = (reverse8(mixed) ^ 0xFF) ^ 20;
        }
        StringBuilder sb = new StringBuilder(52);
        sb.append("8404401c0000");
        for (int v : p) sb.append(String.format("%02x", v));
        return sb.toString();
    }

    // ═══════════════════ 请求（query 键排序 + 签名开关）═══════════════════

    /** query 参数集（73532 版参数；_rticket 每请求刷新，键排序走 TreeMap）。 */
    private static Map<String, String> queryBase(long ms) {
        Map<String, String> q = new TreeMap<>();
        q.put("_rticket", String.valueOf(ms));
        q.put("ac", "wifi");
        q.put("aid", "8662");
        q.put("app_name", "novelread");
        q.put("channel", "update_64");
        q.put("device_brand", "Redmi");
        q.put("device_id", DEVICE_ID);
        q.put("device_platform", "android");
        q.put("device_type", "25053RT47C");
        q.put("dpi", "520");
        q.put("iid", INSTALL_ID);
        q.put("language", "zh");
        q.put("manifest_version_code", "73532");
        q.put("os", "android");
        q.put("os_api", "36");
        q.put("os_version", "16");
        q.put("resolution", "1280*2772");
        q.put("ssmix", "a");
        q.put("update_version_code", "73532");
        q.put("version_code", "73532");
        q.put("version_name", "7.3.5.32");
        return q;
    }

    /** Go 风格转义：空格 %20、星号 %2A（Java URLEncoder 两者都不符合）。 */
    private static String encQ(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8")
                    .replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
        } catch (Throwable t) {
            return s;
        }
    }

    /**
     * v2.1.120 波次快打：批量取流端点专用 POST 编排（唯一调用方=resolve）。
     * 2026-10-29 上游进入高比例 200 空体（非凡Web聚合器裸探针实测单发空体率 60~94%
     * 波动、时间窗口式放行；换 lf/sinfonlinec 网关 / X-XS 标记 / Chrome UA /
     * preload 端点均无效，curl 对照排除本方层）→ 原 0/5/12s 三发命中率不足（~20%），
     * 照抄 Web 版 hongguo.js postBatch 同日修复（18/18 集全过）:
     * 4 波 × 6 发（波起始 0/4/9/17s，按 t0 绝对时间对齐），波内间隔 250ms，命中即返，
     * 空体波内续发；最坏 ~21s（与旧版相当），平均命中 <3s。
     * 非 JSON 应答保留 v2.1.103 真机实证的 400/800ms 快速重试 2 次；
     * 业务错误（code!=0）与接口无响应立即上抛。
     */
    private static JSONObject postBatch(String path, JSONObject body) throws DuanjuApi.CoreError {
        final long[] WAVES = {0L, 4000L, 9000L, 17000L};
        final int PER_WAVE = 6;
        final long INTRA_MS = 250L;
        int nonJsonRetry = 0;
        final long t0 = System.currentTimeMillis();
        int attempt = 0;
        for (int w = 0; w < WAVES.length; w++) {
            if (w > 0) hgSleep(Math.max(0L, WAVES[w] - (System.currentTimeMillis() - t0)));
            for (int i = 0; i < PER_WAVE; i++) {
                if (i > 0) hgSleep(INTRA_MS);
                attempt++;
                try {
                    JSONObject r = postOnce(path, body, false);
                    com.github.tvbox.osc.base.App.trace("HG batch 命中 第" + attempt + "发 t+" + (System.currentTimeMillis() - t0) + "ms " + path);
                    return r;
                } catch (DuanjuApi.CoreError e) {
                    if (ERR_EMPTY_RESP.equals(e.code)) continue; // 空体 → 波内快打续发
                    if (ERR_RESP_NON_JSON.equals(e.code) && nonJsonRetry < 2) {
                        nonJsonRetry++;
                        com.github.tvbox.osc.base.App.trace("HG 应答异常重试" + nonJsonRetry + " " + path);
                        hgSleep(400L * nonJsonRetry);
                        continue;
                    }
                    throw e;
                }
            }
        }
        throw new DuanjuApi.CoreError("红果取流持续空体(上游限流)，请稍后重试", ERR_EMPTY_RESP);
    }

    /** 波内等待：中断即恢复中断位并上抛（App 退出/任务取消时快速终止，不拖满 ~21s）。 */
    private static void hgSleep(long ms) throws DuanjuApi.CoreError {
        if (ms <= 0L) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new DuanjuApi.CoreError("红果取流已中断", "");
        }
    }

    /** 单次尝试（v2.1.107：唯一调用方 postBatch，signed=false 免签；重试由其编排）。 */
    private static JSONObject postOnce(String path, JSONObject body, boolean signed) throws DuanjuApi.CoreError {
        long ms = System.currentTimeMillis();
        long sec = ms / 1000L;
        StringBuilder qs = new StringBuilder();
        for (Map.Entry<String, String> e : queryBase(ms).entrySet()) {
            if (qs.length() > 0) qs.append('&');
            qs.append(encQ(e.getKey())).append('=').append(encQ(e.getValue()));
        }
        String rawQuery = qs.toString();
        byte[] bodyBytes = body.toString().getBytes(StandardCharsets.UTF_8);

        LinkedHashMap<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", HongguoStreamResolver.VIDEO_UA);
        h.put("Accept", "application/json");
        h.put("X-XS-From-Web", "0");
        h.put("Sdk-Version", "2");
        h.put("Content-Type", "application/json; charset=utf-8");
        if (signed) {
            try {
                h.put("X-SS-STUB", HongguoStreamResolver.toHex(md5(bodyBytes)).toUpperCase());
                h.put("X-Khronos", String.valueOf(sec));
                h.put("X-Gorgon", signGorgon(rawQuery, bodyBytes, sec));
                h.put("X-SS-Req-Ticket", String.valueOf(ms));
            } catch (IOException e) {
                throw new DuanjuApi.CoreError("红果签名失败", "");
            }
        }

        String resp;
        try {
            resp = HongguoStreamResolver.httpText(API_BASE + path + "?" + rawQuery, h, bodyBytes);
        } catch (IOException e) {
            com.github.tvbox.osc.base.App.trace("HG post fail " + path + ": " + e.getMessage());
            throw new DuanjuApi.CoreError("红果接口无响应", "");
        }
        if (resp == null || resp.trim().isEmpty()) {
            // 200 空体（上游时间窗口式限流）——上抛交 postBatch 走波次快打续发
            com.github.tvbox.osc.base.App.trace("HG post 空体(200) " + path);
            throw new DuanjuApi.CoreError("红果应答为空", ERR_EMPTY_RESP);
        }
        JSONObject root;
        try {
            root = new JSONObject(resp);
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("HG post resp-非JSON " + path + ": " + DuanjuApi.clip(resp, 160));
            throw new DuanjuApi.CoreError("红果应答异常", ERR_RESP_NON_JSON);
        }
        int code = root.optInt("code", -1);
        if (code != 0)
            throw new DuanjuApi.CoreError("红果服务异常 code=" + code + " " + root.optString("message", "").trim(), "");
        JSONObject data = root.optJSONObject("data");
        return data != null ? data : new JSONObject();
    }

    // ═══════════════════ 分类 ═══════════════════

    /** 三分类（guoapp hongguoAppGenres）；“全部”=空串 id → 默认真人短剧。 */
    static List<String[]> categories() {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{"", "全部"});
        out.add(new String[]{"short_play", "真人短剧"});
        out.add(new String[]{"comic_series", "漫剧"});
        out.add(new String[]{"ai_series", "AI剧"});
        return out;
    }

    private static String genreOf(String category) {
        if ("comic_series".equals(category)) return "comic_series";
        if ("ai_series".equals(category)) return "ai_series";
        return "short_play";
    }

    /** v2.1.107：web 分类路由映射（PoC E2 实测：real-drama/comic-drama/ai-drama）。 */
    private static String webRouteOf(String category) {
        if ("comic_series".equals(category)) return "comic-drama";
        if ("ai_series".equals(category)) return "ai-drama";
        return "real-drama";
    }

    // ═══════════════════ 目录（v2.1.107 B线：web 分类 SSR）═══════════════════

    /**
     * 目录页：GET /category/<route>?page=N → _ROUTER_DATA.category_$.recommendList。
     * 24 卡/页；页面 loader key 不定名（category_$ 等），按含 recommendList 字段识别。
     */
    static DuanjuApi.CatalogPage catalog(String category, int page) throws DuanjuApi.CoreError {
        try {
            int pg = Math.max(1, page);
            String html = HongguoApi.httpGet(webBase() + "/category/" + webRouteOf(category) + "?page=" + pg);
            if (html == null || html.trim().isEmpty())
                throw new DuanjuApi.CoreError("红果目录页无响应", "");
            JsonObject pageData = webLoader(html, "recommendList");
            if (pageData == null || !pageData.get("recommendList").isJsonArray())
                throw new DuanjuApi.CoreError("红果目录无数据", "");
            List<DuanjuApi.Drama> items = new ArrayList<>();
            JsonArray cards = pageData.getAsJsonArray("recommendList");
            for (int i = 0; i < cards.size(); i++) {
                if (!cards.get(i).isJsonObject()) continue;
                DuanjuApi.Drama d = webCardToDrama(cards.get(i).getAsJsonObject(), genreOf(category));
                if (d != null) items.add(d);
            }
            // 空页防御：0 卡即停止翻页（防无限滚动死循环）
            return new DuanjuApi.CatalogPage(items, !items.isEmpty());
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("HG catalog(web) fail: " + t);
            throw new DuanjuApi.CoreError("红果目录读取失败", "");
        }
    }

    /** web 卡片（gson）→ Drama：分类页 recommendList / 搜索页 searchList[].video_data 同构。 */
    private static DuanjuApi.Drama webCardToDrama(JsonObject card, String genre) {
        try {
            JsonElement sidEl = card.get("series_id");
            String id = sidEl == null ? "" : sidEl.isJsonPrimitive() ? sidEl.getAsString().trim() : "";
            if (id.isEmpty()) return null;
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("source", SOURCE_ID);
            // 分类卡 series_name / 搜索卡 series_title（2026-10-21 PC 实测），统一兜底
            o.put("title", firstNonEmpty(jStr(card, "series_name"), jStr(card, "series_title"),
                    jStr(card, "name"), "红果短剧"));
            o.put("cover", normalizeCover(jStr(card, "series_cover")));
            o.put("description", jStr(card, "series_intro"));
            o.put("episodes", Math.max(0, jInt(card, "episode_cnt")));
            o.put("heat", "0");
            if (genre != null && !genre.isEmpty()) o.put("category", genre);
            o.put("tags", webTags(card.get("tags")));
            o.put("vip", false);
            o.put("metadataSchema", 1);
            return new DuanjuApi.Drama(o);
        } catch (Throwable t) {
            return null;
        }
    }

    // ═══════════════════ 详情 ═══════════════════

    /** 剧详情（v2.1.107 B线：web SSR /detail?series_id=）→ vid_list 章节 + 剧信息 merge。 */
    static DuanjuApi.Detail detail(DuanjuApi.Drama drama) throws DuanjuApi.CoreError {
        try {
            // PoC C 实测：付费 515 集剧 vid_list 完整 515 条（与 App 接口逐位一致）
            String html = HongguoApi.httpGet(webBase() + "/detail?series_id=" + drama.id());
            if (html == null || html.trim().isEmpty())
                throw new DuanjuApi.CoreError("红果详情页无响应", "");
            JsonObject loader = webLoader(html, "seriesDetail");
            JsonObject sd = null;
            if (loader != null) {
                JsonElement sde = loader.get("seriesDetail");
                if (sde != null && sde.isJsonObject()) sd = sde.getAsJsonObject();
            }
            if (sd == null) throw new DuanjuApi.CoreError("红果详情为空", "");

            // 剧信息 merge：详情更完整，非空即覆盖（标题实测干净，无需 SEO 清洗）
            JSONObject m = new JSONObject(drama.toJson().toString());
            String dTitle = firstNonEmpty(jStr(sd, "series_name"), jStr(sd, "series_title"), jStr(sd, "name"));
            if (!dTitle.isEmpty()) m.put("title", dTitle);
            String dIntro = jStr(sd, "series_intro");
            if (!dIntro.isEmpty()) m.put("description", dIntro);
            String dCover = normalizeCover(jStr(sd, "series_cover"));
            if (!dCover.isEmpty()) m.put("cover", dCover);
            int epCnt = jInt(sd, "episode_cnt");
            if (epCnt > 0) m.put("episodes", epCnt);
            JSONArray dTags = webTags(sd.get("tags"));
            if (dTags.length() > 0) m.put("tags", dTags);

            // 章节：vid_list（纯字符串数组）逐位 → {vid, vid_index, currentEpisode}
            List<JSONObject> chapters = new ArrayList<>();
            JsonElement vle = sd.get("vid_list");
            if (vle != null && vle.isJsonArray()) {
                JsonArray vl = vle.getAsJsonArray();
                for (int i = 0; i < vl.size(); i++) {
                    JsonElement e = vl.get(i);
                    if (e == null || !e.isJsonPrimitive()) continue;
                    String vid = e.getAsString().trim();
                    if (vid.isEmpty() || "null".equals(vid)) continue;
                    JSONObject ch = new JSONObject();
                    ch.put("vid", vid);
                    ch.put("vid_index", i + 1);
                    ch.put("currentEpisode", i + 1);
                    chapters.add(ch);
                }
            }
            if (chapters.isEmpty()) throw new DuanjuApi.CoreError("红果没有可播集数", "");
            Collections.sort(chapters, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return a.optInt("currentEpisode", 0) - b.optInt("currentEpisode", 0);
                }
            });
            return new DuanjuApi.Detail(new DuanjuApi.Drama(m), chapters, "");
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("HG detail(web) fail: " + t);
            throw new DuanjuApi.CoreError("红果详情读取失败", "");
        }
    }

    // ═══════════════════ 取流 ═══════════════════

    /**
     * 解析播放（v2.1.121：C线web优先，B线批量端点降级）。
     * C线（方案A）：官网 play-info → 全片下载 → 离线解密 → 双轨合并 → 本地文件
     * 代理播放（PC 已 100% 验证：视频 4691/4691 NAL 自证、音频 6734/4694 全解）；
     * 命中缓存秒回，首次同集下载期间用户看 loading。C线失败落 B线
     * （免签批量端点 → 选档 → spade_a → 本地解密代理，旧代码不动）。
     * 单线路：session 空 → Play 页无换线路按钮语义；index 仅用于日志留痕。
     */
    static DuanjuApi.Plan resolve(DuanjuApi.Drama drama, JSONObject chapter, int index, int quality) throws DuanjuApi.CoreError {
        String vid = chapter == null ? "" : DuanjuApi.vidOf(chapter).trim();
        if (vid.isEmpty()) throw new DuanjuApi.CoreError("红果分集信息缺失", "");
        // ═══ v10205 V5 自签通道（短剧之家 12-02 停维、官方核全灭后的自建活路）：
        //  匿名设备注册 + 74732 profile 三签名 + POST video_model/v1，
        //  spade 解密与 HongguoProxyServer 全复用现有链。
        //  空响应(200/0B)=身份风控 → V5 内部自动重注册重试一轮，仍败才落旧链。
        //  v2.1.183 接入（聚合 v10205 同日对齐：核被封杀后唯一活路）
        try {
            if (vid.matches("[0-9]{1,30}")) {
                DuanjuApi.Plan v5 = HongguoV5Play.resolve(vid);
                com.github.tvbox.osc.base.App.trace("HG resolve(V5) ok ep" + index + " q=" + v5.quality);
                return v5;
            }
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("HG V5降级C线 ep" + index + ": " + t);
        }
        // v2.1.121 C线：web play-info 方案A（失败降级 B线）
        try {
            DuanjuApi.Plan web = HongguoWebPlay.resolve(drama.id(), vid, quality);
            com.github.tvbox.osc.base.App.trace("HG resolve(C线web) ok ep" + index
                    + " q=" + web.quality);
            return web;
        } catch (DuanjuApi.CoreError e) {
            com.github.tvbox.osc.base.App.trace("HG C线降级B线 ep" + index + ": " + e.getMessage());
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("HG C线异常降级B线 ep" + index + ": " + t);
        }
        try {
            // v2.1.107 B线：免签批量端点（桌面 1.0.18 契约；PC PoC A 三测全绿：
            // 免费ep1/付费ep1/付费末集全部一次成功，5 档 360p~1080p）
            JSONObject biz = new JSONObject();
            biz.put("detail_page_version", 0);
            biz.put("device_level", 3);
            biz.put("disable_digg_stat", false);
            biz.put("disable_video_relate_book", false);
            biz.put("need_all_video_definition", true);
            biz.put("need_mp4_align", false);
            biz.put("use_os_player", false);
            biz.put("use_server_dns", false);
            biz.put("video_platform", 1024);
            JSONArray vids = new JSONArray();
            vids.put(vid);
            JSONObject vidMap = new JSONObject();
            vidMap.put("1", vids);
            JSONObject body = new JSONObject();
            body.put("mixed_video_id_map", vidMap);
            body.put("biz_param", biz);

            // ★ 零签名；data 按数字 vid 为键，video_model 对象/JSON字符串双兼容
            JSONObject data = postBatch(PATH_BATCH_VIDEO_MODEL, body);
            JSONObject item = data.optJSONObject(vid);
            if (item == null)
                throw new DuanjuApi.CoreError("红果取流无数据", "");
            JSONObject model = item.optJSONObject("video_model");
            if (model == null) model = new JSONObject(item.optString("video_model"));
            JSONArray list = model.optJSONArray("video_list");
            if (list == null || list.length() == 0)
                throw new DuanjuApi.CoreError("红果没有可用清晰度", "");

            List<String> urls = new ArrayList<>();
            List<Integer> quals = new ArrayList<>();
            List<Boolean> enc = new ArrayList<>();
            List<String> spades = new ArrayList<>();
            List<String> codecs = new ArrayList<>();
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) continue;
                String url = HongguoStreamResolver.cleanUrl(o.optString("main_url", "").trim());
                if (!url.startsWith("https://") && !url.startsWith("http://")) continue;
                String codec = "";
                String defn = "";
                int height = 0;
                JSONObject meta = o.optJSONObject("video_meta");
                if (meta != null) {
                    codec = meta.optString("codec_type", "").trim().toLowerCase();
                    defn = meta.optString("definition", "").trim();
                    height = meta.optInt("vheight", 0);
                }
                if (codec.isEmpty()) codec = o.optString("codec_type", "").trim().toLowerCase();
                if (codec.isEmpty() || defn.isEmpty()) {
                    // gear_des_key "0:MP4|1:加密|2:编码|4:分辨率" 兜底
                    for (String seg : o.optString("gear_des_key", "").split("\\|")) {
                        if (seg.startsWith("2:") && codec.isEmpty()) codec = seg.substring(2).toLowerCase();
                        else if (seg.startsWith("4:") && defn.isEmpty()) defn = seg.substring(2);
                    }
                }
                // VVC：Android MP4 抽取器解不了，直接跳档
                if (codec.contains("bytevc2") || codec.contains("bvc2")) continue;
                String spadeA = "";
                JSONObject encInfo = o.optJSONObject("encrypt_info");
                if (encInfo != null) spadeA = encInfo.optString("spade_a", "").trim();
                if (spadeA.isEmpty()) spadeA = o.optString("spade_a", "").trim();
                urls.add(url);
                quals.add(qualityOf(defn, height));
                enc.add(!spadeA.isEmpty());
                spades.add(spadeA);
                codecs.add(codec);
            }
            if (urls.isEmpty()) throw new DuanjuApi.CoreError("红果没有电视可播的清晰度", "");

            // 选档：非加密优先 → 分辨率降序 → h264 同级加分（guoapp native_media 策略）
            int maxQ = quality > 0 ? Math.min(quality, MAX_QUALITY) : MAX_QUALITY;
            Integer[] idx = new Integer[urls.size()];
            for (int i = 0; i < idx.length; i++) idx[i] = i;
            final List<Boolean> encF = enc;
            final List<Integer> qualsF = quals;
            final List<String> codecsF = codecs;
            Arrays.sort(idx, new Comparator<Integer>() {
                @Override
                public int compare(Integer x, Integer y) {
                    if (encF.get(x) != encF.get(y)) return Boolean.compare(encF.get(x), encF.get(y));
                    int qc = Integer.compare(qualsF.get(y), qualsF.get(x));
                    if (qc != 0) return qc;
                    boolean hx = codecsF.get(x).contains("h264") || codecsF.get(x).contains("avc");
                    boolean hy = codecsF.get(y).contains("h264") || codecsF.get(y).contains("avc");
                    return hx == hy ? 0 : (hx ? -1 : 1);
                }
            });
            int sel = idx[0];
            for (int i : idx) if (quals.get(i) <= maxQ) { sel = i; break; }

            // 流密钥 + 本地解密代理（明文流 key=null 时代理直通透传）
            String spadeA = spades.get(sel);
            byte[] key = null;
            if (!spadeA.isEmpty()) {
                try {
                    key = HongguoStreamResolver.deriveKey(spadeA);
                } catch (Throwable t) {
                    throw new DuanjuApi.CoreError("红果流密钥异常", "");
                }
            }
            String proxyUrl;
            try {
                proxyUrl = HongguoProxyServer.register(urls.get(sel), key);
            } catch (IOException e) {
                com.github.tvbox.osc.base.App.trace("HG proxy注册失败: " + e.getMessage());
                throw new DuanjuApi.CoreError("红果流预处理失败", "");
            }

            DuanjuApi.Plan plan = new DuanjuApi.Plan();
            plan.url = proxyUrl;
            plan.session = "";          // 单线路，无 fallback
            plan.routeIndex = 0;
            plan.routeCount = 1;
            plan.quality = quals.get(sel);
            plan.local = false;
            com.github.tvbox.osc.base.App.trace("HG resolve ok ep" + index + " q=" + plan.quality
                    + " codec=" + codecs.get(sel) + " enc=" + enc.get(sel)
                    + " url=" + DuanjuApi.clip(urls.get(sel), 80));
            return plan;
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("HG resolve fail: " + t);
            throw new DuanjuApi.CoreError("红果解析失败", "");
        }
    }

    /** 分辨率高度 → 清晰度数值（height 优先；definition 如 "1080p"/"high" 数字兜底）。 */
    private static int qualityOf(String defn, int height) {
        if (height >= 2000) return 2160;
        if (height >= 1400) return 1440;
        if (height >= 1000) return 1080;
        if (height >= 700) return 720;
        if (height >= 600) return 576;
        if (height >= 500) return 540;
        if (height >= 400) return 480;
        if (height >= 300) return 360;
        Matcher m = Pattern.compile("2160|1440|1080|720|576|540|480|360")
                .matcher(defn == null ? "" : defn);
        if (m.find()) return Integer.parseInt(m.group());
        return 0;
    }

    // ═══════════════════ 搜索 ═══════════════════

    /**
     * 搜索（v2.1.114：SSR /search/ 页已 CSR 空壳化，换联想 JSON 接口）。
     * 2026-10-22 PC 实测：/search/<kw> 三词返回 byte 级相同的 37KB 空壳（无
     * _ROUTER_DATA/searchList，正文连"搜索"二字都无，ModernJS 客户端渲染）；
     * 而同站三通道里分类页 recommendList / 详情页 seriesDetail 仍是 SSR 活的。
     * 替代：GET /incent_resource/suggestion?app_id=8662&query=<kw>&count=50
     * 实测 200 活，suggest_list 20 条/词，word_type 分布：
     *   short_play_name——video_data 带 series_id/series_cover/series_intro/
     *     episode_cnt（无 name 字段，标题在外层 record.name）；
     *   title——keyword 即纯数字 series_id，video_data 空（最小卡，进详情页 merge 补全）。
     * 联想接口无翻页语义 → hasMore 恒 false，page>1 直接空返回（loadPage/底部滚动天然兼容）。
     */
    static DuanjuApi.CatalogPage search(String query, int page) throws DuanjuApi.CoreError {
        try {
            String kw = query == null ? "" : query.trim();
            if (kw.isEmpty())
                return new DuanjuApi.CatalogPage(new ArrayList<DuanjuApi.Drama>(), false);
            if (page > 1)
                return new DuanjuApi.CatalogPage(new ArrayList<DuanjuApi.Drama>(), false);   // 联想单页
            String body = HongguoApi.httpGet(webBase() + "/incent_resource/suggestion?app_id=8662&query="
                    + encQ(kw) + "&count=50");
            if (body == null || body.trim().isEmpty())
                throw new DuanjuApi.CoreError("红果搜索无响应", "");
            JsonElement rootEl = com.google.gson.JsonParser.parseString(body);
            JsonObject root = rootEl.isJsonObject() ? rootEl.getAsJsonObject() : null;
            JsonElement sle = root == null ? null : root.get("suggest_list");
            if (sle == null || !sle.isJsonArray()) {           // data.suggest_list 兜底
                JsonElement dataEl = root == null ? null : root.get("data");
                sle = dataEl != null && dataEl.isJsonObject() ? dataEl.getAsJsonObject().get("suggest_list") : null;
            }
            if (sle == null || !sle.isJsonArray())
                throw new DuanjuApi.CoreError("红果搜索无数据", "");
            List<DuanjuApi.Drama> items = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            JsonArray sl = sle.getAsJsonArray();
            // 主通道：short_play_name 型（video_data 结构完整）
            List<JsonObject> titleCards = new ArrayList<>();
            for (int i = 0; i < sl.size(); i++) {
                if (!sl.get(i).isJsonObject()) continue;
                JsonObject rec = sl.get(i).getAsJsonObject();
                String wt = jStr(rec, "word_type");
                JsonElement vde = rec.get("video_data");
                JsonObject vd = vde != null && vde.isJsonObject() ? vde.getAsJsonObject() : null;
                if ("short_play_name".equals(wt) && vd != null) {
                    // video_data 无 name/series_name 字段（PC 实测键：series_id/series_cover/
                    // series_intro/episode_cnt/…）——标题在外层，注入后 webCardToDrama 命中 name 兜底
                    JsonObject card = vd.deepCopy();
                    String name = jStr(rec, "name");
                    if (!name.isEmpty()) card.addProperty("name", name);
                    DuanjuApi.Drama d = webCardToDrama(card, "");
                    if (d != null && seen.add(d.id())) items.add(d);
                } else if ("title".equals(wt)) {
                    titleCards.add(rec);
                }
            }
            // 补充通道：title 型（keyword 即纯数字 series_id；无封面 → 详情页 merge 补全）
            for (JsonObject rec : titleCards) {
                String kid = jStr(rec, "keyword");
                if (kid.isEmpty() || !kid.matches("\\d+")) continue;
                if (!seen.add(kid)) continue;
                JsonObject card = new JsonObject();
                card.addProperty("series_id", kid);
                String name = jStr(rec, "name");
                if (!name.isEmpty()) card.addProperty("name", name);
                DuanjuApi.Drama d = webCardToDrama(card, "");
                if (d != null) items.add(d);
            }
            if (items.isEmpty())
                throw new DuanjuApi.CoreError("红果搜索无结果，换个词试试", "");
            return new DuanjuApi.CatalogPage(items, false);
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("HG search(suggest) fail: " + t);
            throw new DuanjuApi.CoreError("红果搜索读取失败", "");
        }
    }

    // ═══════════════════ 工具 ═══════════════════

    private static String firstNonEmpty(String... vs) {
        for (String v : vs) if (v != null && !v.trim().isEmpty()) return v.trim();
        return "";
    }

    /**
     * 封面清洗（guoapp hongguoCoverAddress 同款，v2.1.98 纠错）：仅协议补全 + 合法性校验。
     * ★绝不剥 ~tplv 模板段、绝不改后缀：p3-reading-sign 是字节签名图床，路径（含模板段）
     * 即签名域——2026-10-20 实测：完整 HEIC URL 200，剥模板段 403，模板改 .jpeg/.webp 403。
     * 电视 Glide 未必带 HEIF 解码器 → 解码兜底走 coverFile() 本地 HEIC→JPEG 转码管道。
     */
    private static String normalizeCover(String url) {
        if (url == null) return "";
        String u = HongguoStreamResolver.cleanUrl(url.trim());
        if (u.isEmpty() || u.length() > 8192) return "";
        if (u.startsWith("//")) u = "https:" + u;
        if (u.startsWith("http://")) u = "https://" + u.substring(7);
        if (!u.startsWith("https://")) return "";
        return rewriteHongguoCover(u);
    }

    /**
     * v2.1.168：签名域换公开域（DuanjuApi.Drama.cover()/normalizeCover 共用）。
     * core catalog 给的 pX-reading-sign.fqnovelpic.com 模板 URL 是字节签名图床
     * （TV 侧 5.1 无 HEIF 解码器全灭，coverFile 转码管道也解不动 HEIC，真机
     * fail-cache 24h 实锤）；同一 hash 在官网 SSR 用的 pX-novel.byteimg.com/
     * ~tplv-shrink:640:0.image 是无签名 JPEG（200 实测，BitmapFactory 直解）。
     * hash 即图片 ID 两域同图。非签名域 URL 原样返回。
     */
    static String rewriteHongguoCover(String u) {
        int rs = u.indexOf("-reading-sign.fqnovelpic.com/novel-pic/");
        if (rs > 8) {
            String node = u.substring(8, rs);          // 形如 p1/p3/p9
            String tail = u.substring(rs + "-reading-sign.fqnovelpic.com/novel-pic/".length());
            int hashEnd = tail.indexOf('~');
            String hash = hashEnd > 0 ? tail.substring(0, hashEnd) : tail;
            if (hash.matches("[0-9a-f]{16,64}")) {
                return "https://" + node + "-novel.byteimg.com/novel-pic/"
                        + hash + "~tplv-shrink:640:0.image";
            }
        }
        return u;
    }

    // ═══════════════════ web SSR 工具（v2.1.107 B线）═══════════════════

    /** gson 安全取字符串（缺失/非原始类型返回 ""）。 */
    private static String jStr(JsonObject o, String key) {
        if (o == null) return "";
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive()) return "";
        try {
            return e.getAsString().trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** gson 安全取整数（缺失/非法返回 0；字符串数字同样可解析）。 */
    private static int jInt(JsonObject o, String key) {
        if (o == null) return 0;
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive()) return 0;
        try {
            return e.getAsInt();
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * web 标签数组 → JSONArray（≤5 条）。PoC C/E2 实测元素是纯字符串数组；
     * 保留 {name:"…"} 对象形态防御（分类/搜索/详情三处共用）。
     */
    private static JSONArray webTags(JsonElement te) {
        JSONArray out = new JSONArray();
        if (te == null || !te.isJsonArray()) return out;
        JsonArray ta = te.getAsJsonArray();
        int limit = Math.min(ta.size(), 5);
        for (int i = 0; i < limit; i++) {
            JsonElement e = ta.get(i);
            String s = e.isJsonPrimitive() ? e.getAsString().trim()
                    : (e.isJsonObject() ? jStr(e.getAsJsonObject(), "name") : "");
            if (!s.isEmpty()) out.put(s);
        }
        return out;
    }

    /**
     * SSR 页解析：_ROUTER_DATA.loaderData 里找含指定字段的 loader 对象。
     * loader key 不定名（category_$ / detail_page / search_(keyword)/page…），
     * 按内容字段识别（PoC C/D/E2 实测）。null=结构不符。
     */
    private static JsonObject webLoader(String html, String field) {
        try {
            JsonObject root = HongguoApi.extractRouterJson(html);
            if (root == null) return null;
            JsonElement ld = root.get("loaderData");
            if (ld == null || !ld.isJsonObject()) return null;
            for (Map.Entry<String, JsonElement> e : ld.getAsJsonObject().entrySet()) {
                if (e.getValue() != null && e.getValue().isJsonObject()
                        && e.getValue().getAsJsonObject().has(field))
                    return e.getValue().getAsJsonObject();
            }
            return null;
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("HG webLoader fail: " + t);
            return null;
        }
    }

    // ═══════════════════ 封面转码缓存（HEIC→JPEG，v2.1.98）═══════════════════

    private static final String COVER_DIR = "hg_covers";
    /** 与 URL 自带 x-expires（约 30 天）同寿命，过期重下 */
    private static final long COVER_TTL_MS = 30L * 24 * 60 * 60 * 1000;
    /** v2.1.105：解码失败负缓存寿命 24h——Android 8 无 HEIF 解不了签名图床 HEIC，
     *  防止同封面反复白_download 大图；下载失败（网络突发）不记负缓存。 */
    private static final long COVER_FAIL_TTL_MS = 24L * 60 * 60 * 1000;
    private static final int COVER_MAX_BYTES = 20 << 20;
    /** 缩到列表 4 列格实宽级别（省盘+上屏快），详情页同规格复用 */
    private static final int COVER_MAX_EDGE = 480;

    /**
     * 红果封面 Java 直连管道：签名图床唯一可访问格式是完整模板 HEIC（见 normalizeCover
     * 实测注释），电视 Glide 未必带 HEIF 解码器 → 后台下载解码转 JPEG 缓存，UI 永远
     * 只吃 JPEG 文件路径。★仅后台线程调用（Home 封面线程池/详情加载线程）。
     *
     * @return 缓存 jpg 绝对路径；失败返回 ""（UI 各自兜底：灰块/直载原图 URL）
     */
    static String coverFile(String url) {
        String u = normalizeCover(url);
        if (u.isEmpty()) return "";
        java.io.File dir = new java.io.File(
                com.github.tvbox.osc.base.App.getInstance().getCacheDir(), COVER_DIR);
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) return "";
        java.io.File out = new java.io.File(dir, md5Hex(u) + ".jpg");
        java.io.File fail = new java.io.File(dir, md5Hex(u) + ".fail");   // v2.1.105 解码失败负缓存
        long now = System.currentTimeMillis();
        if (out.isFile() && out.length() > 0 && now - out.lastModified() < COVER_TTL_MS) {
            return out.getAbsolutePath();          // 命中缓存
        }
        if (fail.isFile() && now - fail.lastModified() < COVER_FAIL_TTL_MS) {
            return "";                             // 命中负缓存：近期已确认解不动，不再白下载
        }
        java.io.File tmp = new java.io.File(dir, out.getName()
                + ".tmp" + Thread.currentThread().getId());
        try {
            byte[] raw = download(u, COVER_MAX_BYTES);
            if (raw == null || raw.length == 0) return "";   // 网络失败：不记负缓存（可能突发）
            android.graphics.Bitmap bmp = decodeImage(raw);
            if (bmp == null) {
                // v2.1.105：解码失败（无 HEIF 等）写 24h 负缓存，下次直接短路；UI 画首字占位
                markDecodeFail(fail, now);
                com.github.tvbox.osc.base.App.trace("HG cover fail-cache(24h): "
                        + DuanjuApi.clip(u, 80));
                return "";
            }
            bmp = limitEdge(bmp, COVER_MAX_EDGE);
            if (bmp == null) return "";
            java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp);
            try {
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 86, fos);
                fos.getFD().sync();
            } finally {
                fos.close();
            }
            bmp.recycle();
            if (!tmp.renameTo(out)) {
                out.delete();
                if (!tmp.renameTo(out)) return "";
            }
            out.setLastModified(now);
            return out.getAbsolutePath();
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("HG coverFile fail: " + t);
            tmp.delete();
            return "";
        }
    }

    /** 写解码失败负缓存标记文件（空文件，仅用 lastModified 计寿）。 */
    private static void markDecodeFail(java.io.File fail, long now) {
        try {
            if (!fail.isFile()) new java.io.FileOutputStream(fail).close();
            fail.setLastModified(now);
        } catch (Throwable ignored) {
        }
    }

    /** 下载（限长；html 拦截页视作失败）。 */
    private static byte[] download(String url, int maxBytes) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(10000);
            c.setRequestMethod("GET");
            c.setRequestProperty("User-Agent", HongguoStreamResolver.VIDEO_UA);
            c.setInstanceFollowRedirects(true);
            if (c.getResponseCode() != 200) return null;
            String ct = c.getContentType();
            if (ct != null && ct.contains("text/html")) return null;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(32 * 1024);
            java.io.InputStream is = c.getInputStream();
            try {
                byte[] buf = new byte[8192];
                int r;
                while ((r = is.read(buf)) > 0) {
                    bos.write(buf, 0, r);
                    if (bos.size() > maxBytes) return null;
                }
            } finally {
                is.close();
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) try {
                c.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 解码：API28+ 走 ImageDecoder（系统级 HEIF 支持，软件位图便于压缩），
     *  失败/低版本退 BitmapFactory（Android 9+ 大多也可直接解 HEIC）。 */
    private static android.graphics.Bitmap decodeImage(byte[] raw) {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                android.graphics.ImageDecoder.Source src =
                        android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(raw));
                return android.graphics.ImageDecoder.decodeBitmap(src,
                        (decoder, info, size) -> decoder.setAllocator(
                                android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE));
            } catch (Throwable ignored) {
            }
        }
        try {
            return android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 等比缩到最长边 maxEdge。 */
    private static android.graphics.Bitmap limitEdge(android.graphics.Bitmap bmp, int maxEdge) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int edge = Math.max(w, h);
        if (edge <= maxEdge) return bmp;
        float s = maxEdge / (float) edge;
        android.graphics.Bitmap nb = android.graphics.Bitmap.createScaledBitmap(
                bmp, Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)), true);
        if (nb != bmp) bmp.recycle();
        return nb;
    }

    /** MD5 十六进制（文件名唯一键）；MD5 异常退 hashCode（仅需稳定唯一）。 */
    private static String md5Hex(String s) {
        try {
            byte[] d = md5(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
