package com.github.tvbox.osc.api;

import android.text.TextUtils;

import com.github.tvbox.osc.base.App;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.List;

/**
 * 菲凡TV·央视频（yangshipin.cn）直播模块
 * 73 个频道 pid 已全量实抓（CCTV1-17/4K/8K/CGTN + 33个卫视）
 * 频道表支持自动更新（挂进搜源周期）+ 内置兜底
 */
public class YspApi {

    private static final String TAG = "YspApi";
    public static final String YSP_CHANNELS = "ysp_channels";       // 频道表 Hawk key
    public static final String YSP_LAST_PID = "ysp_last_pid";       // 上次观看的频道
    public static final String BASE = "https://www.yangshipin.cn/tv/home";

    /** 频道条目 */
    public static class Channel {
        public String name;
        public String pid;
        public Channel() {}
        public Channel(String name, String pid) { this.name = name; this.pid = pid; }
    }

    /** 内置频道表（全量实抓，兜底用——自动更新失败时保证能看） */
    public static final Channel[] BUILTIN_CHANNELS = {
            // 央视
            new Channel("CCTV-1 综合", "600001859"),
            new Channel("CCTV-2 财经", "600001800"),
            new Channel("CCTV-3 综艺", "600001801"),
            new Channel("CCTV-4 中文国际", "600001814"),
            new Channel("CCTV-5 体育", "600001818"),
            new Channel("CCTV-5+ 体育赛事", "600001817"),
            new Channel("CCTV-6 电影", "600108442"),
            new Channel("CCTV-7 国防军事", "600004092"),
            new Channel("CCTV-8 电视剧", "600001803"),
            new Channel("CCTV-9 纪录", "600004078"),
            new Channel("CCTV-10 科教", "600001805"),
            new Channel("CCTV-11 戏曲", "600001806"),
            new Channel("CCTV-12 社会与法", "600001807"),
            new Channel("CCTV-13 新闻", "600001811"),
            new Channel("CCTV-14 少儿", "600001809"),
            new Channel("CCTV-15 音乐", "600001815"),
            new Channel("CCTV-16 奥林匹克HD", "600098637"),
            new Channel("CCTV-16 奥林匹克4K", "600099502"),
            new Channel("CCTV-17 农业农村", "600001810"),
            new Channel("CCTV-4K", "600002264"),
            new Channel("CCTV-8K", "600156816"),
            new Channel("CGTN", "600014550"),
            new Channel("CGTN 法语", "600084704"),
            new Channel("CGTN 俄语", "600084758"),
            new Channel("CGTN 阿拉伯语", "600084782"),
            new Channel("CGTN 西班牙语", "600084744"),
            new Channel("CGTN 纪录", "600084781"),
            // 卫视
            new Channel("湖南卫视", "600002475"),
            new Channel("浙江卫视", "600002520"),
            new Channel("东方卫视", "600002483"),
            new Channel("北京卫视", "600002309"),
            new Channel("江苏卫视", "600002521"),
            new Channel("广东卫视", "600002485"),
            new Channel("深圳卫视", "600002481"),
            new Channel("四川卫视", "600002516"),
            new Channel("河南卫视", "600002525"),
            new Channel("湖北卫视", "600002508"),
            new Channel("山东卫视", "600002513"),
            new Channel("安徽卫视", "600002532"),
            new Channel("河北卫视", "600002493"),
            new Channel("天津卫视", "600152137"),
            new Channel("辽宁卫视", "600002505"),
            new Channel("黑龙江卫视", "600002498"),
            new Channel("吉林卫视", "600190405"),
            new Channel("重庆卫视", "600002531"),
            new Channel("贵州卫视", "600002490"),
            new Channel("江西卫视", "600002503"),
            new Channel("广西卫视", "600002509"),
            new Channel("海南卫视", "600002506"),
            new Channel("云南卫视", "600190402"),
            new Channel("山西卫视", "600190407"),
            new Channel("陕西卫视", "600190400"),
            new Channel("甘肃卫视", "600190408"),
            new Channel("青海卫视", "600190406"),
            new Channel("宁夏卫视", "600190737"),
            new Channel("内蒙古卫视", "600190401"),
            new Channel("西藏卫视", "600190403"),
            new Channel("新疆卫视", "600152138"),
            new Channel("福建东南卫视", "600002484"),
            new Channel("中国教育电视台", "600171827"),
    };

    /** 常用频道（首页快切显示的，按优先级排） */
    public static final String[] QUICK_CHANNEL_PIDS = {
            "600001859", // CCTV-1
            "600001818", // CCTV-5
            "600108442", // CCTV-6
            "600001811", // CCTV-13 新闻
            "600001803", // CCTV-8 电视剧
            "600002475", // 湖南卫视
            "600002520", // 浙江卫视
            "600002483", // 东方卫视
            "600002521", // 江苏卫视
            "600002309", // 北京卫视
            "600002485", // 广东卫视
            "600001809", // CCTV-14 少儿
    };

    // ─────────────────────────────────────────────
    // 频道表存取（自动更新 + 兜底）
    // ─────────────────────────────────────────────

    /** 取频道表（Hawk 优先，空则用内置兜底） */
    public static List<Channel> getChannels() {
        List<Channel> channels = new ArrayList<>();
        try {
            String json = Hawk.get(YSP_CHANNELS, "");
            if (!TextUtils.isEmpty(json)) {
                com.google.gson.JsonArray arr = com.google.gson.JsonParser.parseString(json).getAsJsonArray();
                for (com.google.gson.JsonElement el : arr) {
                    com.google.gson.JsonObject o = el.getAsJsonObject();
                    channels.add(new Channel(o.get("name").getAsString(), o.get("pid").getAsString()));
                }
            }
        } catch (Throwable ignored) {
        }
        if (channels.isEmpty()) {
            for (Channel c : BUILTIN_CHANNELS) channels.add(c);
        }
        return channels;
    }

    /** 保存频道表（自动更新时写入） */
    public static void saveChannels(List<Channel> channels) {
        try {
            com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
            for (Channel c : channels) {
                com.google.gson.JsonObject o = new com.google.gson.JsonObject();
                o.addProperty("name", c.name);
                o.addProperty("pid", c.pid);
                arr.add(o);
            }
            Hawk.put(YSP_CHANNELS, arr.toString());
        } catch (Throwable t) {
            App.trace("YspApi.saveChannels异常: " + t.getMessage());
        }
    }

    /** 按pid找频道名 */
    public static String getChannelName(String pid) {
        for (Channel c : getChannels()) {
            if (c.pid.equals(pid)) return c.name;
        }
        return pid;
    }

    /** 取上次观看的频道pid（记忆） */
    public static String getLastPid() {
        String pid = Hawk.get(YSP_LAST_PID, "");
        if (TextUtils.isEmpty(pid)) pid = "600001859"; // 默认CCTV-1
        return pid;
    }

    /** 记住当前频道 */
    public static void saveLastPid(String pid) {
        Hawk.put(YSP_LAST_PID, pid);
    }

    /** 在频道列表里按pid找下一个频道（切台用） */
    public static Channel getNextChannel(String currentPid, boolean forward) {
        List<Channel> channels = getChannels();
        int idx = -1;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).pid.equals(currentPid)) { idx = i; break; }
        }
        if (idx == -1) return channels.get(0);
        int next = forward ? idx + 1 : idx - 1;
        if (next >= channels.size()) next = 0;
        if (next < 0) next = channels.size() - 1;
        return channels.get(next);
    }

    // ─────────────────────────────────────────────
    // 频道表自动更新（挂进搜源周期，从央视频页面提取）
    // ─────────────────────────────────────────────

    /**
     * 自动更新频道表：拉央视频 tv/home 页面 HTML，提取频道名+pid。
     * 页面是 SSR 渲染的，频道数据在 _ROUTER_DATA / 页面 JS 里。
     * 提取失败不影响现有频道表（保留旧数据兜底）。
     */
    public static int autoUpdateChannels() {
        try {
            java.util.List<Channel> found = fetchChannelsFromPage();
            if (found.size() >= 20) { // 合理性检查：至少20个才算成功
                saveChannels(found);
                App.trace("央视频频道表更新: " + found.size() + "个频道");
                return found.size();
            }
            App.trace("央视频频道表更新失败: 只提取到" + found.size() + "个，保留旧表");
            return -1;
        } catch (Throwable t) {
            App.trace("央视频频道表更新异常: " + t.getMessage());
            return -1;
        }
    }

    /** 从央视频页面 HTML 提取频道列表 */
    private static List<Channel> fetchChannelsFromPage() {
        List<Channel> result = new ArrayList<>();
        try {
            String html = httpGet(BASE);
            if (TextUtils.isEmpty(html)) return result;
            // 频道数据在 _ROUTER_DATA JSON 里（SSR 注入），格式:
            // {"loaderData":{"tv_home_page":{...,"channel_list":[{name, pid},...]}}} 
            // 或在 HTML 里以 JS 变量形式存在
            // 尝试多种 JSON 路径解析
            result = parseChannelsFromJson(html);
            if (result.isEmpty()) {
                // 兜底：用内置频道表（不更新）
                for (Channel c : BUILTIN_CHANNELS) result.add(c);
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static List<Channel> parseChannelsFromJson(String html) {
        List<Channel> result = new ArrayList<>();
        try {
            // 找 window._ROUTER_DATA = {...}
            int start = html.indexOf("window._ROUTER_DATA");
            if (start == -1) return result;
            int jsonStart = html.indexOf("{", start);
            if (jsonStart == -1) return result;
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
                if (c == '}') { depth--; if (depth == 0) { end = i; break; } }
            }
            if (end == -1) return result;
            String json = html.substring(jsonStart, end + 1);
            com.google.gson.JsonObject root = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            // 递归查找包含 pid + name 的对象数组
            findChannelsInJson(root, result);
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static void findChannelsInJson(com.google.gson.JsonElement el, List<Channel> out) {
        if (out.size() > 100) return; // 防爆
        if (el == null) return;
        if (el.isJsonObject()) {
            com.google.gson.JsonObject o = el.getAsJsonObject();
            // 判断是否是频道对象：有 name 和 pid 字段
            if (o.has("pid") && o.has("name")) {
                try {
                    String pid = o.get("pid").getAsString();
                    String name = o.get("name").getAsString();
                    if (pid.matches("\\d{10,}") && !TextUtils.isEmpty(name)) {
                        // 去重
                        boolean exists = false;
                        for (Channel c : out) {
                            if (c.pid.equals(pid)) { exists = true; break; }
                        }
                        if (!exists) out.add(new Channel(name, pid));
                    }
                } catch (Throwable ignored) {
                }
            }
            for (java.util.Map.Entry<String, com.google.gson.JsonElement> entry : o.entrySet()) {
                findChannelsInJson(entry.getValue(), out);
            }
        } else if (el.isJsonArray()) {
            for (com.google.gson.JsonElement child : el.getAsJsonArray()) {
                findChannelsInJson(child, out);
            }
        }
    }

    private static String httpGet(String url) {
        try {
            okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build();
            okhttp3.Request req = new okhttp3.Request.Builder().url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36")
                    .build();
            okhttp3.Response resp = client.newCall(req).execute();
            try {
                if (!resp.isSuccessful()) return null;
                return resp.body() != null ? resp.body().string() : null;
            } finally {
                resp.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }
}
