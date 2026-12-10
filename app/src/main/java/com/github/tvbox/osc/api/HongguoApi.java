package com.github.tvbox.osc.api;

import android.text.TextUtils;

import com.github.tvbox.osc.base.App;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 菲凡TV·红果短剧爬取引擎
 * 直接爬取红果短剧官网 hongguoduanju.com（字节跳动旗下，SSR 渲染，数据在 HTML 里）
 * 链路：首页/分类 → 详情(series_id) → 播放器(series_id/episode_id) → MP4 直链
 */
public class HongguoApi {

    private static final String TAG = "HongguoApi";
    private static final String BASE_DEFAULT = "https://hongguoduanju.com";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /** 短剧源体制（2026-10-31）：站点可配置——LxCosSync 下发体检过的活站点写入 Prefers（key: hongguo_base），默认官网 */
    static String base() {
        String v = Prefers.getString("hongguo_base");
        return TextUtils.isEmpty(v) ? BASE_DEFAULT : v;
    }

    /** 供播放器引用 header */
    public static String getUA() { return UA; }

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(4);

    /** 短剧条目 */
    public static class Drama {
        public String seriesId;    // 剧集ID
        public String title;       // 标题
        public String cover;       // 封面图
        public String tags;         // 标签（如"脑洞 重生 系统"）
        public String episodeTotal; // 总集数描述（如"全195集"）
    }

    /** 单集条目 */
    public static class Episode {
        public String episodeId;   // 分集ID
        public String title;       // 集号（如"第1集"）
    }

    /** 剧详情 */
    public static class DramaDetail {
        public String title;       // 标题
        public String cover;       // 封面
        public String desc;         // 简介
        public String tags;         // 标签
        public String heat;         // 热度
        public List<Episode> episodes = new ArrayList<>();
    }

    // ─────────────────────────────────────────────
    // HTTP 基础
    // ─────────────────────────────────────────────

    private static OkHttpClient client() {
        return new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .build();
    }

    /** v2.1.107：package 可见（HongguoAppSource B 线 web 免签层复用）。 */
    static String httpGet(String url) {
        try {
            OkHttpClient cc = client();
            Request req = new Request.Builder().url(url)
                    .header("User-Agent", UA)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .header("Referer",base() + "/")
                    .build();
            Response resp = cc.newCall(req).execute();
            try {
                if (!resp.isSuccessful()) return null;
                ResponseBody body = resp.body();
                if (body == null) return null;
                return body.string();
            } finally {
                resp.close();
            }
        } catch (Throwable t) {
            App.trace("Hongguo.httpGet失败: " + url + " - " + t.getMessage());
            return null;
        }
    }

    /** URL 清洗：解码 HTML 实体和 JSON unicode 转义 */
    private static String cleanUrl(String url) {
        if (url == null) return null;
        return url
                .replace("&amp;", "&")
                .replace("&#x26;", "&")
                .replace("\\u002F", "/")
                .replace("\\u0026", "&")
                .replace("\\/", "/");
    }

    /**
     * v2.1.28：从 HTML 里提取 _ROUTER_DATA 的平衡大括号 JSON（详情/搜索共用）。
     * 返回 null 表示没有或格式坏。v2.1.107：package 可见（HongguoAppSource 复用）。
     */
    static JsonObject extractRouterJson(String html) {
        try {
            int start = html.indexOf("_ROUTER_DATA");
            if (start == -1) return null;
            start = html.indexOf("=", start);
            if (start == -1) return null;
            int jsonStart = html.indexOf("{", start);
            if (jsonStart == -1) return null;
            int depth = 0;
            int end = -1;
            boolean inString = false;
            for (int i = jsonStart; i < html.length(); i++) {
                char c = html.charAt(i);
                if (inString) {
                    if (c == '\\') { i++; continue; }
                    if (c == '"') inString = false;
                    continue;
                }
                if (c == '"') { inString = true; continue; }
                if (c == '{') depth++;
                if (c == '}') {
                    depth--;
                    if (depth == 0) { end = i; break; }
                }
            }
            if (end == -1) return null;
            return JsonParser.parseString(html.substring(jsonStart, end + 1)).getAsJsonObject();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * v2.1.28：官网 SSR 搜索（签名 App API 空响应时的兜底，N3urda search() 同源完整链路）。
     * 页面渲染层显示“下载App解锁”是误导，SSR 数据层 _ROUTER_DATA.search_page.searchList
     * 有真实结果（Playwright + N3urda 原版真机验证双实测）。官网 GET 无需签名。
     *
     * @return Drama 列表；空=没搜到或网络失败
     */
    public static List<Drama> searchWebsite(String keyword, int page) {
        List<Drama> result = new ArrayList<>();
        if (TextUtils.isEmpty(keyword)) return result;
        try {
            String kw;
            try {
                kw = java.net.URLEncoder.encode(keyword.trim(), "UTF-8").replace("+", "%20");
            } catch (Exception e) {
                kw = keyword.trim();
            }
            String html = httpGet(base() + "/search/" + kw + "?page=" + Math.max(1, page));
            if (TextUtils.isEmpty(html)) return result;
            JsonObject root = extractRouterJson(html);
            if (root == null) return result;
            JsonObject loaderData = root.getAsJsonObject("loaderData");
            if (loaderData == null) return result;
            // 键名可能是 search_(keyword)/page 或 search_page（N3urda 两键兼容）
            JsonObject section = null;
            for (java.util.Map.Entry<String, com.google.gson.JsonElement> e : loaderData.entrySet()) {
                String k = e.getKey();
                if ((k.startsWith("search_") && k.endsWith("/page")) || "search_page".equals(k)) {
                    if (e.getValue().isJsonObject()) section = e.getValue().getAsJsonObject();
                }
            }
            if (section == null) return result;
            JsonArray rows = section.getAsJsonArray("searchList");
            if (rows == null) return result;
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < rows.size(); i++) {
                try {
                    JsonObject item = rows.get(i).isJsonObject() ? rows.get(i).getAsJsonObject() : null;
                    if (item == null) continue;
                    JsonObject o = item.getAsJsonObject("video_data");
                    if (o == null) o = item;
                    String id = o.has("series_id") ? o.get("series_id").getAsString() : "";
                    if (TextUtils.isEmpty(id) || !seen.add(id)) continue;
                    Drama d = new Drama();
                    d.seriesId = id;
                    String name = "";
                    if (o.has("series_name") && !o.get("series_name").isJsonNull()) name = o.get("series_name").getAsString();
                    if (TextUtils.isEmpty(name) && o.has("series_title") && !o.get("series_title").isJsonNull())
                        name = o.get("series_title").getAsString();
                    if (TextUtils.isEmpty(name) && item.has("name") && !item.get("name").isJsonNull())
                        name = item.get("name").getAsString();
                    if (TextUtils.isEmpty(name)) continue;
                    d.title = cleanTitle(name);
                    if (o.has("series_cover") && !o.get("series_cover").isJsonNull())
                        d.cover = cleanUrl(o.get("series_cover").getAsString());
                    // 集数：episode_right_text 优先，否则 episode_cnt 拼“全N集”
                    String right = "";
                    if (o.has("episode_right_text") && !o.get("episode_right_text").isJsonNull())
                        right = o.get("episode_right_text").getAsString();
                    int cnt = 0;
                    if (o.has("episode_cnt") && o.get("episode_cnt").isJsonPrimitive())
                        cnt = o.get("episode_cnt").getAsInt();
                    else if (o.has("series_episode_info") && o.get("series_episode_info").isJsonObject()) {
                        JsonObject sei = o.getAsJsonObject("series_episode_info");
                        if (sei.has("episode_cnt") && sei.get("episode_cnt").isJsonPrimitive())
                            cnt = sei.get("episode_cnt").getAsInt();
                    }
                    if (!TextUtils.isEmpty(right)) d.episodeTotal = right;
                    else if (cnt > 0) d.episodeTotal = "全" + cnt + "集";
                    // 标签：tags/category_list 数组 join " · "
                    JsonArray tags = null;
                    if (o.has("tags") && o.get("tags").isJsonArray()) tags = o.getAsJsonArray("tags");
                    else if (o.has("category_list") && o.get("category_list").isJsonArray())
                        tags = o.getAsJsonArray("category_list");
                    if (tags != null && tags.size() > 0) {
                        StringBuilder sb = new StringBuilder();
                        int limit = Math.min(tags.size(), 5);
                        for (int t = 0; t < limit; t++) {
                            com.google.gson.JsonElement te = tags.get(t);
                            String tn = "";
                            if (te.isJsonObject() && te.getAsJsonObject().has("name"))
                                tn = te.getAsJsonObject().get("name").getAsString();
                            else if (te.isJsonPrimitive()) tn = te.getAsString();
                            if (!TextUtils.isEmpty(tn)) {
                                if (sb.length() > 0) sb.append(" · ");
                                sb.append(tn);
                            }
                        }
                        d.tags = sb.toString();
                    }
                    result.add(d);
                } catch (Throwable ignored) {
                }
            }
            App.trace("Hongguo.searchWebsite: " + keyword + " p" + page + " -> " + result.size() + "部");
        } catch (Throwable t) {
            App.trace("Hongguo.searchWebsite失败: " + t.getMessage());
        }
        return result;
    }

    // ─────────────────────────────────────────────
    // 1. 首页：短剧列表
    // ─────────────────────────────────────────────

    /** 拉取首页短剧列表（SSR HTML 里提取） */
    public static List<Drama> fetchHome() {
        return fetchPage(base() + "/");
    }

    /** 拉取分类页短剧列表 */
    public static List<Drama> fetchCategory(String categoryUrl) {
        return fetchPage(categoryUrl);
    }

    /** 从页面 HTML 提取短剧列表（公开给列表页调用） */
    public static List<Drama> fetchPage(String url) {
        List<Drama> result = new ArrayList<>();
        String html = httpGet(url);
        if (TextUtils.isEmpty(html)) return result;
        // 提取 detail?series_id=xxx 链接 + 标题
        // 链接格式：<a href="/detail?series_id=7689844778497739800">
        Pattern p = Pattern.compile("series_id=(\\d+)[^>]*>");
        Matcher m = p.matcher(html);
        // 用更精确的方式：找 a 标签块
        Pattern linkP = Pattern.compile(
                "<a[^>]*href=\"[^\"]*series_id=(\\d+)\"[^>]*>(.*?)</a>",
                Pattern.DOTALL);
        Matcher linkM = linkP.matcher(html);
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        while (linkM.find()) {
            try {
                String sid = linkM.group(1);
                if (seen.contains(sid)) continue;
                String inner = linkM.group(2);
                Drama d = new Drama();
                d.seriesId = sid;
                // 提取标题：alt 或 img title 或文本
                Pattern titleP = Pattern.compile("(?:alt|title)=\"([^\"]+)\"");
                Matcher titleM = titleP.matcher(inner);
                if (titleM.find()) d.title = cleanTitle(titleM.group(1));
                // 提取封面
                Pattern imgP = Pattern.compile("src=\"(https?://[^\"]+?novel-pic[^\"]+)\"");
                Matcher imgM = imgP.matcher(inner);
                if (imgM.find()) d.cover = imgM.group(1);
                // 提取集数描述（如"全195集"）
                Pattern epP = Pattern.compile("全(\\d+)集");
                Matcher epM = epP.matcher(inner);
                if (epM.find()) d.episodeTotal = "全" + epM.group(1) + "集";
                // 提取标签
                Pattern tagP = Pattern.compile("(?:alt|title)=\"[^\"]*?\\d+集([^\"\\d][^\"]*)\"");
                Matcher tagM = tagP.matcher(inner);
                if (tagM.find()) d.tags = tagM.group(1).trim();
                if (!TextUtils.isEmpty(d.title)) {
                    seen.add(sid);
                    result.add(d);
                }
            } catch (Throwable ignored) {
            }
        }
        App.trace("Hongguo.fetchPage: " + url + " -> " + result.size() + "部");
        return result;
    }

    private static String cleanTitle(String raw) {
        if (raw == null) return "";
        return raw.replace("高清完整版全集免费观看", "")
                .replace("免费短剧", "").replace("_红果短剧", "")
                .trim();
    }

    // ─────────────────────────────────────────────
    // 2. 详情页：集数列表
    // ─────────────────────────────────────────────

    /** 拉取剧详情（含集数列表） */
    public static DramaDetail fetchDetail(String seriesId) {
        DramaDetail detail = new DramaDetail();
        String html = httpGet(base() + "/detail?series_id=" + seriesId);
        if (TextUtils.isEmpty(html)) return detail;
        // 提取标题（og:title 或 <h1>）
        Pattern titleP = Pattern.compile("<h1[^>]*>([^<]+)</h1>");
        Matcher titleM = titleP.matcher(html);
        if (titleM.find()) detail.title = cleanTitle(titleM.group(1).trim());
        if (TextUtils.isEmpty(detail.title)) {
            Pattern ogP = Pattern.compile("property=\"og:title\" content=\"([^\"]+)\"");
            Matcher ogM = ogP.matcher(html);
            if (ogM.find()) detail.title = cleanTitle(ogM.group(1));
        }
        // 提取封面（og:image）
        Pattern imgP = Pattern.compile("property=\"og:image\" content=\"([^\"]+)\"");
        Matcher imgM = imgP.matcher(html);
        if (imgM.find()) detail.cover = imgM.group(1);
        // 提取简介
        Pattern descP = Pattern.compile("property=\"og:description\" content=\"([^\"]+)\"");
        Matcher descM = descP.matcher(html);
        if (descM.find()) detail.desc = descM.group(1);
        if (TextUtils.isEmpty(detail.desc)) {
            Pattern introP = Pattern.compile("简介[：:]([^<]{10,200})");
            Matcher introM = introP.matcher(html);
            if (introM.find()) detail.desc = introM.group(1).trim();
        }
        // 提取热度
        Pattern heatP = Pattern.compile("(\\d+(?:\\.\\d+)?万?)热度");
        Matcher heatM = heatP.matcher(html);
        if (heatM.find()) detail.heat = heatM.group(1) + "热度";

        // 菲凡TV v1.5.3：优先从 _ROUTER_DATA JSON 提取全部集数（vid_list 是完整数组）
        // SSR 只渲染前3集的 <a href> 链接，其余集数在 JSON 数据里
        if (extractVidListFromRouterData(html, detail)) {
            App.trace("Hongguo.fetchDetail(RouterData): " + seriesId + " -> " + detail.episodes.size() + "集");
            return detail;
        }

        // 回退：老方式（只能拿到 SSR 渲染的前几集）
        Pattern epP = Pattern.compile("/player/" + seriesId + "/(\\d+)");
        Matcher epM = epP.matcher(html);
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        int idx = 0;
        while (epM.find()) {
            String eid = epM.group(1);
            if (seen.contains(eid)) continue;
            seen.add(eid);
            Episode e = new Episode();
            e.episodeId = eid;
            e.title = "第" + (++idx) + "集";
            detail.episodes.add(e);
        }
        App.trace("Hongguo.fetchDetail(fallback): " + seriesId + " -> " + detail.episodes.size() + "集");
        return detail;
    }

    /** 从 _ROUTER_DATA JSON 提取全部集数 ID（vid_list）+ 标题/封面/简介 */
    private static boolean extractVidListFromRouterData(String html, DramaDetail detail) {
        try {
            JsonObject root = extractRouterJson(html);
            if (root == null) return false;
            JsonObject loaderData = root.getAsJsonObject("loaderData");
            if (loaderData == null) return false;
            JsonObject detailPage = loaderData.getAsJsonObject("detail_page");
            if (detailPage == null) return false;
            JsonObject seriesDetail = detailPage.getAsJsonObject("seriesDetail");
            if (seriesDetail == null) return false;

            // vid_list：全部集数 ID 数组
            JsonArray vidList = seriesDetail.getAsJsonArray("vid_list");
            if (vidList == null || vidList.size() == 0) return false;
            for (int i = 0; i < vidList.size(); i++) {
                String vid = vidList.get(i).getAsString();
                Episode e = new Episode();
                e.episodeId = vid;
                e.title = "第" + (i + 1) + "集";
                detail.episodes.add(e);
            }
            // 顺带更新标题/封面/简介（比 og 标签更准）
            if (seriesDetail.has("series_name") && TextUtils.isEmpty(detail.title))
                detail.title = cleanTitle(seriesDetail.get("series_name").getAsString());
            if (seriesDetail.has("series_cover") && TextUtils.isEmpty(detail.cover))
                detail.cover = seriesDetail.get("series_cover").getAsString();
            if (seriesDetail.has("series_intro") && TextUtils.isEmpty(detail.desc))
                detail.desc = seriesDetail.get("series_intro").getAsString();
            return true;
        } catch (Throwable t) {
            App.trace("Hongguo.RouterData解析失败: " + t.getMessage());
            return false;
        }
    }

    // ─────────────────────────────────────────────
    // 3. 播放器页：MP4 直链
    // ─────────────────────────────────────────────

    /** 拉取某集的 MP4 直链（从播放器页 _ROUTER_DATA JSON 提取，回退正则） */
    public static String fetchPlayUrl(String seriesId, String episodeId) {
        String url;
        if (TextUtils.isEmpty(episodeId)) {
            url = base() + "/player/" + seriesId;
        } else {
            url = base() + "/player/" + seriesId + "/" + episodeId;
        }
        String html = httpGet(url);
        if (TextUtils.isEmpty(html)) {
            App.trace("Hongguo.fetchPlayUrl: 页面为空 " + seriesId + "/" + episodeId);
            return null;
        }
        App.trace("Hongguo.fetchPlayUrl: 页面长度=" + html.length() + " 含ROUTER_DATA=" + (html.contains("_ROUTER_DATA") ? "Y" : "N") + " 含main_url=" + (html.contains("main_url") ? "Y" : "N"));

        // 方案1：从 _ROUTER_DATA JSON 的 video_player_info.main_url 提取（最可靠）
        String jsonUrl = extractPlayUrlFromRouterData(html);
        if (!TextUtils.isEmpty(jsonUrl)) {
            String cleaned = cleanUrl(jsonUrl);
            App.trace("Hongguo.fetchPlayUrl(JSON): " + seriesId + "/" + episodeId + " -> " + cleaned.substring(0, Math.min(80, cleaned.length())));
            return cleaned;
        }

        // 方案2：原始文本直接搜 "main_url":"..."（不依赖JSON解析，手动解码unicode）
        Pattern rawP = Pattern.compile("main_url\":\"(https[^\"]+)\"");
        Matcher rawM = rawP.matcher(html);
        if (rawM.find()) {
            String cleaned = cleanUrl(rawM.group(1));
            if (cleaned.startsWith("https://") && cleaned.contains(".com/")) {
                App.trace("Hongguo.fetchPlayUrl(raw): " + seriesId + "/" + episodeId + " -> " + cleaned.substring(0, Math.min(80, cleaned.length())));
                return cleaned;
            }
        }

        // 方案3：回退正则（从 HTML <video> 标签或 JS 变量中匹配），并做HTML实体解码
        Pattern p = Pattern.compile("https://v\\d+-[a-z\\-]+\\.qznovelvod\\.com/[^\"'\\s<>\\\\]+");
        Matcher m = p.matcher(html);
        if (m.find()) {
            String playUrl = cleanUrl(m.group(0));
            App.trace("Hongguo.fetchPlayUrl(regex): " + seriesId + "/" + episodeId + " -> " + playUrl.substring(0, Math.min(80, playUrl.length())));
            return playUrl;
        }

        // 方案4：更宽松的兜底——任何 qznovelvod 或 video/tos 域名的 URL
        Pattern looseP = Pattern.compile("https://[a-z0-9\\-]+\\.(?:qznovelvod|douyinvod|bytecdn)\\.[a-z]+/[^\"'\\s<>\\\\]+");
        Matcher looseM = looseP.matcher(html.replace("https:\\u002F\\u002F", "https://"));
        if (looseM.find()) {
            String playUrl = cleanUrl(looseM.group(0));
            App.trace("Hongguo.fetchPlayUrl(loose): " + seriesId + "/" + episodeId + " -> " + playUrl.substring(0, Math.min(80, playUrl.length())));
            return playUrl;
        }

        App.trace("Hongguo.fetchPlayUrl: 所有方案均未找到视频流 " + seriesId + "/" + episodeId);
        return null;
    }

    /** 从播放器页 _ROUTER_DATA JSON 提取 video_player_info.main_url */
    private static String extractPlayUrlFromRouterData(String html) {
        try {
            int start = html.indexOf("_ROUTER_DATA");
            if (start == -1) return null;
            start = html.indexOf("=", start);
            if (start == -1) return null;
            int jsonStart = html.indexOf("{", start);
            if (jsonStart == -1) return null;
            // 找平衡大括号
            int depth = 0;
            int end = -1;
            boolean inStr = false;
            for (int i = jsonStart; i < html.length(); i++) {
                char c = html.charAt(i);
                if (inStr) {
                    if (c == '\\') { i++; continue; }
                    if (c == '"') inStr = false;
                    continue;
                }
                if (c == '"') { inStr = true; continue; }
                if (c == '{') depth++;
                if (c == '}') { depth--; if (depth == 0) { end = i; break; } }
            }
            if (end == -1) return null;
            String json = html.substring(jsonStart, end + 1);
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            JsonObject loaderData = root.getAsJsonObject("loaderData");
            if (loaderData == null) return null;
            // 找 player_(series_id)/page 键（键名含特殊字符，遍历找）
            for (java.util.Map.Entry<String, com.google.gson.JsonElement> entry : loaderData.entrySet()) {
                if (entry.getKey().contains("player_") && entry.getValue().isJsonObject()) {
                    JsonObject page = entry.getValue().getAsJsonObject();
                    JsonObject vpi = page.getAsJsonObject("video_player_info");
                    if (vpi != null && vpi.has("main_url")) {
                        String mainUrl = vpi.get("main_url").getAsString();
                        if (!TextUtils.isEmpty(mainUrl) && mainUrl.startsWith("http")) {
                            return mainUrl;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            App.trace("Hongguo.extractPlayUrlFromRouterData失败: " + t.getMessage());
        }
        return null;
    }

    // ─────────────────────────────────────────────
    // 分类 URL 列表
    // ─────────────────────────────────────────────

    /** 获取红果短剧的分类列表（名称+URL）。
     *  优先从首页导航解析，解析不到用硬编码兜底（已知可用地址） */
    public static List<String[]> fetchCategories() {
        List<String[]> cats = new ArrayList<>();
        String html = httpGet(base() + "/");
        if (!TextUtils.isEmpty(html)) {
            // 从首页提取分类链接：<a href="/category/xxx"> 或导航链接
            Pattern p = Pattern.compile("<a[^>]*href=\"(/[a-zA-Z0-9_/-]+)\"[^>]*>([^<]{2,10})</a>");
            Matcher m = p.matcher(html);
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            while (m.find()) {
                String href = m.group(1);
                String name = m.group(2).trim();
                if (seen.contains(href)) continue;
                if (name.equals("首页") || name.equals("下载") || name.equals("榜单") || name.equals("分类")) continue;
                if (href.equals("/")) continue;
                seen.add(href);
                cats.add(new String[]{name,base() + href});
            }
        }
        // 兜底/补充：硬编码已知可用分类（首页导航解析不到时保证有内容）
        if (cats.isEmpty()) {
            cats.add(new String[]{"热播短剧",base() + "/"});
            cats.add(new String[]{"真人剧热播榜",base() + "/rank/hot-real-drama"});
            cats.add(new String[]{"漫剧热播榜",base() + "/rank/hot-comic-drama"});
            cats.add(new String[]{"AI剧热播榜",base() + "/rank/hot-ai-drama"});
            cats.add(new String[]{"红果热播榜",base() + "/rank/hot-all"});
        }
        return cats;
    }
}
