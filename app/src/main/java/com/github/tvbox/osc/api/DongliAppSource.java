package com.github.tvbox.osc.api;

// v2.1.129：照抄菲凡聚合 DongliAppSource（聚合 2026-11-02 建版，协议全实测打通；
// 协议注释见下方聚合原文）。TV 侧唯一改动：删除死 import Prefers
// （聚合侧 grep 确认仅 import 行出现，无实际引用）。

import android.text.TextUtils;

import com.github.tvbox.osc.base.App;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 东梨短剧源 · 纯 Java 直连实现（2026-11-02 建，协议全实测打通）
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 协议（PC probe9/10/11 三连实测）：
 *  - 登录（必须）：POST dlu.xingyao.com.cn/user/v3/account/login
 *      body = Base64(AES-128-ECB-PKCS7(JSON))，key="B@ecf920Od8A4f7"（16字节）
 *      返回 data.token（JWT 约15天）；头 device_id 必须==body 的 device
 *  - 业务域 dlapp.xingyao.com.cn，头集 X-App-Id:104 / platform:1 / device_id /
 *    uuid / device_platform:android / version_name:4.13.2 / UA:okhttp/4.9.3
 *  - categories：GET /cloud/v2/theater/classes（顶层 list 含各 tab）
 *  - 目录：GET /v1/theater/real_time_hot_list（data.list，id=theater_parent_id）
 *  - 搜索：POST /v3/search body {"text":kw} → data.theater.search_data[]
 *  - 详情：GET /v2/theater_parent/detail_v2?theater_parent_id=X
 *  - 播放：POST /v1/video/play_url body {theater_type:1,theater_ids:[],
 *      theater_parent_id:X} → data.list[] 一次返回全部集直链（mp4）
 *  - 直链：Range 206 标准 mp4，裸 GET 无防盗链 → ExoPlayer 直接播，无需本地代理
 *
 * 集成：DuanjuApi 按 source=="dongju" 分流（categories/catalog[含搜索]/detail/
 * resolve），UI 零改动。
 */
public final class DongliAppSource {

    private DongliAppSource() {
    }

    static final String SOURCE_ID = "dongli";
    static final String SOURCE_NAME = "东梨";

    private static final String LOGIN_HOST = "dlu.xingya.com.cn";
    private static final String API_HOST = "dlapp.xingya.com.cn";
    private static final String AES_KEY = "B@ecf920Od8A4df7"; // AES-128-ECB key（16字节）
    private static final String PKG = "com.jz.dldj";

    private static final String PATH_LOGIN = "/user/v3/account/login";
    private static final String PATH_CLASSES = "/cloud/v2/theater/classes";
    private static final String PATH_HOT = "/v1/theater/real_time_hot_list";
    private static final String PATH_SEARCH = "/v3/search";
    private static final String PATH_DETAIL = "/v2/theater_parent/detail_v2";
    private static final String PATH_PLAY = "/v1/video/play_url";

    private static final SecureRandom RNG = new SecureRandom();

    // 设备身份（登录 body + 头共用；进程内持久，Prefers 缓存复用）
    private static final String DEVICE = randomHex(32);
    private static final String AID = randomHex(16);
    private static final String UUID = "randomUUID_" + java.util.UUID.randomUUID();

    private static String cachedToken = null;
    private static long tokenTs = 0L;
    private static final long TOKEN_TTL_MS = 12L * 24 * 3600 * 1000; // 15天有效，12天提前重登

    // 播放直链缓存（同一剧 4 小时有效）
    private static String playParentId = "";
    private static long playExpiry = 0L;
    private static final List<JSONObject> playList = new ArrayList<>();

    private static String randomHex(int bytes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bytes; i++) sb.append(Integer.toHexString(RNG.nextInt(16)));
        return sb.toString();
    }

    private static MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

    private static OkHttpClient client() {
        return new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .build();
    }

    /** 通用头（不含 Authorization）。 */
    private static Map<String, String> baseHeaders() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("X-App-Id", "104");
        h.put("platform", "1");
        h.put("manufacturer", "Xiaomi");
        h.put("version_name", "4.13.2");
        h.put("user_agent", "Mozilla/5.0 (Linux; Android 13; 2210132C Build/TP1A.220624.014) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/108.0.0.0 Mobile Safari/537.36");
        h.put("dev_token", "");
        h.put("app_version", "4.13.2");
        h.put("device_platform", "android");
        h.put("personalized_recommend_status", "1");
        h.put("device_type", "2210132C");
        h.put("device_brand", "Xiaomi");
        h.put("os_version", "13");
        h.put("channel", "");
        h.put("raw_channel", "");
        h.put("oaid", "");
        h.put("msa_oaid", "");
        h.put("uuid", UUID);
        h.put("device_id", DEVICE);
        h.put("ab_id", "");
        h.put("support_h265", "1");
        h.put("font_scale", "1.0");
        h.put("User-Agent", "okhttp/4.9.3");
        h.put("Accept-Encoding", "gzip");
        return h;
    }

    /** 东梨登录 body 的 device 必须与头 device_id 一致；这里返回 device 供 body 用。 */
    private static String deviceForBody() {
        return DEVICE;
    }

    // ───────────────────────── 登录 ─────────────────────────

    /** 登录拿 token（缓存 12h；并发加锁防重复登录）。 */
    private static synchronized String token() throws DuanjuApi.CoreError {
        if (cachedToken != null && System.currentTimeMillis() - tokenTs < TOKEN_TTL_MS)
            return cachedToken;
        long now = System.currentTimeMillis();
        try {
            JSONObject body = new JSONObject();
            body.put("device", deviceForBody());
            body.put("package_name", PKG);
            body.put("android_id", AID);
            body.put("install_first_open", true);
            body.put("first_install_time", now - 3L * 86400000L);
            body.put("last_update_time", now - 86400000L);
            body.put("report_link_url", "");
            body.put("authorization", "");
            body.put("timestamp", now);
            String enc = aesEncrypt(body.toString());
            Map<String, String> h = baseHeaders();
            String resp = httpText(LOGIN_HOST, PATH_LOGIN, "POST", h, enc, true);
            JSONObject j = new JSONObject(resp);
            if (!"ok".equals(j.optString("code")))
                throw new IOException("login code=" + j.optString("code"));
            JSONObject data = j.optJSONObject("data");
            String token = data == null ? "" : data.optString("token", "");
            if (token.isEmpty()) throw new IOException("东梨登录无 token");
            cachedToken = token;
            tokenTs = System.currentTimeMillis();
            App.trace("DJ dongju login ok");
            return token;
        } catch (IOException e) {
            App.trace("东梨登录失败: " + e.getMessage());
            throw new DuanjuApi.CoreError("东梨登录失败", "");
        } catch (Throwable t) {
            App.trace("东梨登录异常: " + t);
            throw new DuanjuApi.CoreError("东梨登录异常", "");
        }
    }

    /** AES-128-ECB-PKCS7 加密 → Base64。 */
    private static String aesEncrypt(String plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
        SecretKeySpec key = new SecretKeySpec(AES_KEY.getBytes(StandardCharsets.UTF_8), "AES");
        c.init(Cipher.ENCRYPT_MODE, key);
        byte[] out = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        return android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP);
    }

    // ───────────────────────── HTTP ─────────────────────────

    /** 通用 JSON 请求（host 可带 https:// 前缀或裸域）；login 场景不带 Authorization。 */
    private static String httpText(String host, String path, String method,
                                  Map<String, String> headers, String bodyStr,
                                  boolean noAuth) throws IOException {
        String url = (host.startsWith("http") ? host : "https://" + host) + path;
        OkHttpClient cc = client();
        okhttp3.Request.Builder rb = new okhttp3.Request.Builder().url(url);
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet())
                rb.header(e.getKey(), e.getValue());
        }
        if (!noAuth) {
            try {
                rb.header("Authorization", token());
            } catch (DuanjuApi.CoreError ce) {
                throw new IOException("登录失败: " + ce.getMessage());
            }
        }
        if (bodyStr != null)
            rb.method(method, RequestBody.create(JSON_MEDIA, bodyStr));
        else
            rb.method(method, null);
        try (Response resp = client().newCall(rb.build()).execute()) {
            ResponseBody rb2 = resp.body();
            String text = rb2 == null ? "" : rb2.string();
            if (!resp.isSuccessful())
                throw new IOException("HTTP " + resp.code());
            return text;
        }
    }

    /** 业务请求（带 Authorization）。 */
    private static JSONObject api(String host, String path, String method,
                                  JSONObject body) throws DuanjuApi.CoreError {
        try {
            String resp = httpText(host, path, method, baseHeaders(),
                    body == null ? null : body.toString(), false);
            JSONObject o = new JSONObject(resp);
            String code = o.optString("code", "");
            if (!"ok".equals(code))
                throw new IOException("code=" + code + " msg=" + o.optString("msg"));
            return o;
        } catch (IOException e) {
            App.trace("东梨请求失败 " + path + ": " + e.getMessage());
            throw new DuanjuApi.CoreError("东梨请求失败", "");
        } catch (Throwable t) {
            App.trace("东梨请求异常 " + path + ": " + t);
            throw new DuanjuApi.CoreError("东梨请求异常", "");
        }
    }

    /** 业务请求（带 Authorization）。GET 无 body。 */
    private static JSONObject biz(String host, String path, String method,
                                  JSONObject body) throws DuanjuApi.CoreError {
        return api(host, path, method, body);
    }

    /** 业务请求（带 Authorization）。POST 带 body。 */
    private static JSONObject bizJson(String host, String path, String method,
                                      JSONObject body) throws DuanjuApi.CoreError {
        return api(host, path, method, body);
    }

    // ───────────────────────── 业务 ─────────────────────────

    /** 分类：东梨目前只摸到热榜接口（无分类分页列表），故只暴露“全部”（catalog 恒返回热榜）。 */
    static List<String[]> categories() throws DuanjuApi.CoreError {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{"", "全部"});
        return out;
    }

    /** tags：对象数组取 tag_name（东梨）或字符串数组直接取，统一转字符串数组（最多5）。 */
    private static JSONArray toTagArray(JSONArray src) {
        JSONArray out = new JSONArray();
        if (src == null) return out;
        int limit = Math.min(src.length(), 5);
        for (int i = 0; i < limit; i++) {
            Object e = src.opt(i);
            if (e instanceof JSONObject) {
                String s = ((JSONObject) e).optString("tag_name", "").trim();
                if (s.isEmpty()) s = ((JSONObject) e).optString("name", "").trim();
                if (!s.isEmpty()) out.put(s);
            } else if (e != null) {
                String s = String.valueOf(e).trim();
                if (!s.isEmpty()) out.put(s);
            }
        }
        return out;
    }

    /** 目录（热榜，不分页；id 即 theater_parent_id）。 */
    static DuanjuApi.CatalogPage catalog(String category, int page) throws DuanjuApi.CoreError {
        try {
            JSONObject r = biz(API_HOST, PATH_HOT, "GET", null);
            JSONObject d = r.optJSONObject("data");
            JSONArray list = d == null ? null : d.optJSONArray("list");
            List<DuanjuApi.Drama> items = new ArrayList<>();
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject it = list.optJSONObject(i);
                    if (it == null) continue;
                    DuanjuApi.Drama dr = toDrama(it);
                    if (dr != null) items.add(dr);
                }
            }
            return new DuanjuApi.CatalogPage(items, false);
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new DuanjuApi.CoreError("东梨目录读取失败", "");
        }
    }

    /** 搜索：POST /v3/search {text}。 */
    static DuanjuApi.CatalogPage search(String query, int page) throws DuanjuApi.CoreError {
        try {
            JSONObject body = new JSONObject();
            body.put("text", query);
            JSONObject r = bizJson(API_HOST, PATH_SEARCH, "POST", body);
            JSONObject data = r.optJSONObject("data");
            JSONObject theater = data == null ? null : data.optJSONObject("theater");
            JSONArray list = theater == null ? null : theater.optJSONArray("search_data");
            List<DuanjuApi.Drama> items = new ArrayList<>();
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject it = list.optJSONObject(i);
                    if (it == null) continue;
                    DuanjuApi.Drama dr = toDrama(it);
                    if (dr != null) items.add(dr);
                }
            }
            return new DuanjuApi.CatalogPage(items, false);
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new DuanjuApi.CoreError("东梨搜索失败", "");
        }
    }

    /** 热榜/搜索条目 → Drama（id=theater_parent_id）。 */
    private static DuanjuApi.Drama toDrama(JSONObject it) {
        try {
            String id = it.optString("id", "");
            if (id.isEmpty()) id = it.optString("theater_parent_id", "");
            if (id.isEmpty()) return null;
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("source", SOURCE_ID);
            o.put("title", firstNonEmpty(it.optString("title"), it.optString("name"), "东梨短剧"));
            o.put("cover", it.optString("cover_url", ""));
            o.put("description", it.optString("introduction", ""));
            int total = it.optInt("total", 0);
            if (total <= 0) total = it.optInt("current_num", 0);
            o.put("episodes", total);
            o.put("heat", it.optString("pv_hour_24", it.optString("pv", "0")));
            o.put("category", "");
            JSONArray tags = toTagArray(it.optJSONArray("tags"));
            o.put("tags", tags);
            o.put("vip", false);
            o.put("metadataSchema", 1);
            return new DuanjuApi.Drama(o);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 详情：detail_v2 → merge + 构造章节（theater_id 列表）。 */
    static DuanjuApi.Detail detail(DuanjuApi.Drama drama) throws DuanjuApi.CoreError {
        try {
            JSONObject r = bizJson(API_HOST, PATH_DETAIL + "?theater_parent_id=" + drama.id(),
                    "GET", null);
            JSONObject d = r.optJSONObject("data");
            if (d == null) throw new DuanjuApi.CoreError("东梨详情为空", "");
            JSONObject m = new JSONObject(drama.toJson().toString());
            String title = firstNonEmpty(d.optString("title"), d.optString("name"));
            if (!title.isEmpty()) m.put("title", title);
            String cover = d.optString("cover_url", "");
            if (!cover.isEmpty()) m.put("cover", cover);
            String intro = d.optString("introduction", "");
            if (!intro.isEmpty()) m.put("description", intro);
            int total = d.optInt("total", 0);
            if (total <= 0) total = d.optInt("current_num", 0);
            if (total > 0) m.put("episodes", total);
            JSONArray dTags = toTagArray(d.optJSONArray("tags"));
            if (dTags.length() > 0) m.put("tags", dTags);

            // 章节：东梨 detail 不返回每集 id，复用 play_url 拿全集 theater_id 列表
            List<JSONObject> pl = fetchPlayList(drama.id());
            List<JSONObject> chapters = new ArrayList<>();
            if (!pl.isEmpty()) {
                for (int i = 0; i < pl.size(); i++) {
                    JSONObject e = pl.get(i);
                    if (e == null) continue;
                    JSONObject ch = new JSONObject();
                    ch.put("theater_id", e.optString("theater_id", ""));
                    ch.put("currentEpisode", e.optInt("theater_num", i + 1));
                    chapters.add(ch);
                }
            }
            // 若 play_urls 空（个别剧无直链），退化为 1..total 编号集（resolve 再取）
            if (chapters.isEmpty() && total > 0) {
                for (int i = 1; i <= total; i++) {
                    JSONObject ch = new JSONObject();
                    ch.put("currentEpisode", i);
                    chapters.add(ch);
                }
            }
            if (chapters.isEmpty()) throw new DuanjuApi.CoreError("东梨没有可播集数", "");
            return new DuanjuApi.Detail(new DuanjuApi.Drama(m), chapters, "");
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            App.trace("东梨详情异常: " + t);
            throw new DuanjuApi.CoreError("东梨详情读取失败", "");
        }
    }

    /** 播放：拿全集直链，选 index（theater_num==index 或按位）返回 mp4。 */
    static DuanjuApi.Plan resolve(DuanjuApi.Drama drama, JSONObject chapter, int index, int quality) throws DuanjuApi.CoreError {
        try {
            List<JSONObject> list = fetchPlayList(drama.id());
            if (list.isEmpty()) throw new DuanjuApi.CoreError("东梨无播放直链", "");
            JSONObject sel = null;
            for (JSONObject e : list) {
                if (e.optInt("theater_num", 0) == index) { sel = e; break; }
            }
            if (sel == null && index - 1 < list.size()) sel = list.get(index - 1);
            if (sel == null) throw new DuanjuApi.CoreError("东梨本集暂无播放", "");
            String url = sel.optString("video_url", "");
            if (url.isEmpty()) throw new DuanjuApi.CoreError("东梨本集无直链", "");
            DuanjuApi.Plan p = new DuanjuApi.Plan();
            p.url = url;
            p.session = "";
            p.routeIndex = 0;
            p.routeCount = 1;
            p.quality = 0;
            p.local = false;
            App.trace("DJ dongju resolve ep" + index + " url=" + DuanjuApi.clip(url, 80));
            return p;
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            App.trace("东梨 resolve异常: " + t);
            throw new DuanjuApi.CoreError("东梨解析失败", "");
        }
    }

    /** 取播放列表（4h 缓存，按 theater_parent_id；synchronized 防并发污染）。 */
    private static synchronized List<JSONObject> fetchPlayList(String parentId) throws DuanjuApi.CoreError {
        long now = System.currentTimeMillis();
        if (parentId.equals(playParentId) && now < playExpiry && !playList.isEmpty())
            return playList;
        try {
            JSONObject pb = new JSONObject();
            pb.put("theater_type", 1);
            pb.put("theater_ids", new JSONArray());
            pb.put("theater_parent_id", parentId);
            JSONObject pr = bizJson(API_HOST, PATH_PLAY, "POST", pb);
            JSONObject d = pr.optJSONObject("data");
            JSONArray list = d == null ? null : d.optJSONArray("list");
            playList.clear();
            if (list != null) for (int i = 0; i < list.length(); i++) {
                JSONObject e = list.optJSONObject(i);
                if (e != null) playList.add(e);
            }
            playParentId = parentId;
            // 时效：取第一个 video_expiry_time（秒级转毫秒），无则 3.5h 兜底
            long exp = 0;
            if (!playList.isEmpty()) {
                exp = playList.get(0).optLong("video_expiry_time", 0);
                if (exp > 0 && exp < now / 1000) exp *= 1000;
            }
            playExpiry = exp > 0 ? exp : now + 3L * 3600 * 1000;
            return playList;
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            throw new DuanjuApi.CoreError("东梨取播放失败", "");
        }
    }

    /** 封面：直接返回 cover_url（东梨 qiniu 图床无防盗链）。 */
    static String coverFile(String cover) {
        return cover == null ? "" : cover;
    }

    private static String firstNonEmpty(String... vs) {
        for (String v : vs) if (v != null && !v.trim().isEmpty()) return v;
        return "";
    }
}