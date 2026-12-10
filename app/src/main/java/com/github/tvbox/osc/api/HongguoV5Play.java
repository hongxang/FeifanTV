package com.github.tvbox.osc.api;

import com.github.tvbox.osc.base.App;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 红果 V5 在线取流（v10205，2026-12-04）——so 引擎停供后的自建活通道
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 链路（N3urda/hongguoTV MobilePlayback.ladder currentApp 形态，2026-12-03
 *  ISSUE#179 定稿：74732 profile + field21=369 + 信封 flags 全零）：
 *  1) 匿名设备注册（HongguoV5Register，Prefers 持久）
 *  2) POST https://reading.snssdk.com/novel/player/video_model/v1/
 *     query=74732 profile(iid/cdid/device_id 注册身份) + _rticket
 *     body=gzip({video_id, video_id_type:0, device_level:4,
 *               need_all_video_definition:true, need_mp4_align:false,
 *               use_os_player:false, video_platform:1024, source:4,
 *               from_video_id:""})
 *     头=UA(http.agent)+Accept+Content-Encoding:gzip+x-ss-stub(大写MD5)
 *        +x-khronos/x-helios/x-medusa(V5 签名)+Content-Type
 *  3) 空响应（200/0B）＝身份/签名被风控 → dropIdentity 重注册一次重试
 *  4) 解析 data.video_model（对象/JSON串）→ video_list（对象/数组）
 *     → 过滤 bytevc2/bvc2 → cleanUrl/main_url → spade_a→deriveKey
 *     → HongguoProxyServer.register(url,key)（在线解密代理，全复用 B 线）
 *  5) Plan（选档：非加密优先→分辨率降序→h264 同级加分，对齐 B 线）
 */
final class HongguoV5Play {

    private HongguoV5Play() {
    }

    private static final String ENDPOINT = "https://reading.snssdk.com/novel/player/video_model/v1/";
    private static final int MAX_QUALITY = 1080;

    private static volatile OkHttpClient sHttp;

    private static OkHttpClient http() {
        if (sHttp == null)
            sHttp = new OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .build();
        return sHttp;
    }

    /** V5 取流入口：vid（video_id 字符串）→ Plan；失败抛 CoreError。仅后台线程。 */
    static DuanjuApi.Plan resolve(String vid) throws DuanjuApi.CoreError {
        if (vid == null || vid.isEmpty() || !vid.matches("[0-9]{1,30}"))
            throw new DuanjuApi.CoreError("V5 目标集参数缺失", "");
        for (int round = 0; round < 2; round++) {   // 第2轮=新身份重试
            JSONObject identity = round == 0 ? HongguoV5Register.identity()
                    : HongguoV5Register.register();
            if (identity == null) {
                if (round == 0) continue;
                throw new DuanjuApi.CoreError("V5 设备注册失败", "");
            }
            try {
                DuanjuApi.Plan p = fetch(vid, identity);
                if (p != null) return p;
                // 空响应：身份被风控 → 作废重注册再来一轮
                HongguoV5Register.dropIdentity();
                App.trace("HG V5 空响应(身份风控)，重注册重试 round=" + round);
            } catch (DuanjuApi.CoreError e) {
                if (round == 1) throw e;   // 第二轮仍败直接上抛
                App.trace("HG V5 第1轮失败: " + e.getMessage());
            }
        }
        throw new DuanjuApi.CoreError("V5 取流失败", "");
    }

    private static DuanjuApi.Plan fetch(String vid, JSONObject identity) throws DuanjuApi.CoreError {
        try {
            long now = System.currentTimeMillis();
            // 有序 query（74732 profile + 注册身份）
            LinkedHashMap<String, String> values = new LinkedHashMap<>();
            values.put("aid", "8662");
            values.put("app_name", "novelread");
            values.put("version_code", "74732");
            values.put("version_name", "7.4.7.32");
            values.put("update_version_code", "74732");
            values.put("manifest_version_code", "74732");
            values.put("os", "android");
            values.put("ssmix", "a");
            values.put("channel", "update_64");
            values.put("device_platform", "android");
            values.put("device_type", "25053RT47C");
            values.put("device_brand", "Redmi");
            values.put("os_version", "16");
            values.put("os_api", "36");
            values.put("ac", "wifi");
            values.put("language", "zh");
            values.put("host_abi", "arm64-v8a");
            values.put("iid", identity.optString("install_id"));
            values.put("cdid", identity.optString("cdid"));
            values.put("device_id", identity.optString("device_id"));
            values.put("_rticket", String.valueOf(now));

            // flat gzip body
            JSONObject payload = new JSONObject();
            payload.put("video_id", vid);
            payload.put("video_id_type", 0);
            payload.put("device_level", 4);
            payload.put("need_all_video_definition", true);
            payload.put("need_mp4_align", false);
            payload.put("use_os_player", false);
            payload.put("video_platform", 1024);
            payload.put("source", 4);
            payload.put("from_video_id", "");
            ByteArrayOutputStream gz = new ByteArrayOutputStream();
            GZIPOutputStream out = new GZIPOutputStream(gz);
            out.write(payload.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.close();
            byte[] body = gz.toByteArray();

            // V5 签名（ticket 搜索 + 三头）
            HongguoV5Signer.Signed signed = HongguoV5Signer.signPlayback(
                    ENDPOINT, values, body, now);

            Request.Builder rb = new Request.Builder()
                    .url(signed.url)
                    .header("User-Agent",
                            System.getProperty("http.agent", "okhttp/4.12.0"))
                    .header("Accept", "application/json")
                    .header("Content-Encoding", "gzip")
                    .header("x-ss-stub", HongguoV5Signer.hex(HongguoV5Signer.md5(body)).toUpperCase());
            for (java.util.Map.Entry<String, String> e : signed.headers.entrySet())
                rb.header(e.getKey(), e.getValue());
            rb.post(RequestBody.create(MediaType.parse("application/json; charset=utf-8"), body));

            Response resp = http().newCall(rb.build()).execute();
            String text = resp.body() != null ? resp.body().string() : "";
            int code = resp.code();
            resp.close();
            if (code != 200)
                throw new DuanjuApi.CoreError("V5 HTTP " + code, "");
            if (text == null || text.trim().isEmpty())
                return null;   // 200/0B：身份风控（调用方重注册重试）
            return parse(text, vid);
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            App.trace("HG V5 fetch异常: " + t);
            throw new DuanjuApi.CoreError("V5 取流异常", "");
        }
    }

    /** 响应解析：video_model → video_list → 选档 → 解密代理 Plan（全复用 B 线消费逻辑）。 */
    private static DuanjuApi.Plan parse(String text, String vid) throws DuanjuApi.CoreError {
        try {
            JSONObject root = new JSONObject(text);
            int code = root.optInt("Code", root.optInt("code", 0));
            if (code != 0)
                throw new DuanjuApi.CoreError("V5 上游拒绝（" + code + "）", "");
            JSONObject data = root.optJSONObject("data");
            if (data == null) throw new DuanjuApi.CoreError("V5 数据缺失", "");
            JSONObject model = objectValue(data.opt("video_model"));
            if (model == null) {
                JSONObject entry = data.optJSONObject(vid);
                model = entry == null ? null : objectValue(entry.opt("video_model"));
            }
            if (model == null) throw new DuanjuApi.CoreError("V5 无播放模型", "");

            JSONArray list = model.optJSONArray("video_list");
            List<JSONObject> entries = new ArrayList<>();
            List<String> names = new ArrayList<>();
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject o = list.optJSONObject(i);
                    if (o != null) { entries.add(o); names.add(""); }
                }
            } else {
                JSONObject map = model.optJSONObject("video_list");
                if (map != null) {
                    java.util.Iterator<String> keys = map.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        JSONObject o = map.optJSONObject(k);
                        if (o != null) { entries.add(o); names.add(k); }
                    }
                }
            }
            List<String> urls = new ArrayList<>();
            List<Integer> quals = new ArrayList<>();
            List<String> spades = new ArrayList<>();
            List<String> codecs = new ArrayList<>();
            for (int i = 0; i < entries.size(); i++) {
                JSONObject o = entries.get(i);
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
                    for (String seg : o.optString("gear_des_key", "").split("\\|")) {
                        if (seg.startsWith("2:") && codec.isEmpty()) codec = seg.substring(2).toLowerCase();
                        else if (seg.startsWith("4:") && defn.isEmpty()) defn = seg.substring(2);
                    }
                }
                // ByteVC2/VVC 私有编码跳档（VVC 直解与引擎转码救活链由 core 侧兜底）
                if (codec.contains("bytevc2") || codec.contains("bvc2")) continue;
                String raw = o.optString("main_url", "").trim();
                if (raw.isEmpty()) raw = o.optString("play_url", "").trim();
                String url = decodeUrl(raw);
                if (url == null) continue;
                String spadeA = "";
                JSONObject encInfo = o.optJSONObject("encrypt_info");
                if (encInfo != null) spadeA = encInfo.optString("spade_a", "").trim();
                if (spadeA.isEmpty()) spadeA = o.optString("spade_a", "").trim();
                urls.add(url);
                quals.add(qualityOf(defn, height));
                spades.add(spadeA);
                codecs.add(codec);
            }
            if (urls.isEmpty()) throw new DuanjuApi.CoreError("V5 无电视可播清晰度", "");

            // 选档：非加密优先 → 分辨率降序 → h264 同级加分（B 线同策略）
            Integer[] idx = new Integer[urls.size()];
            for (int i = 0; i < idx.length; i++) idx[i] = i;
            final List<String> spadesF = spades;
            final List<Integer> qualsF = quals;
            final List<String> codecsF = codecs;
            Arrays.sort(idx, new Comparator<Integer>() {
                @Override
                public int compare(Integer x, Integer y) {
                    boolean ex = !spadesF.get(x).isEmpty(), ey = !spadesF.get(y).isEmpty();
                    if (ex != ey) return Boolean.compare(ex, ey);
                    int qc = Integer.compare(qualsF.get(y), qualsF.get(x));
                    if (qc != 0) return qc;
                    boolean hx = codecsF.get(x).contains("h264") || codecsF.get(x).contains("avc");
                    boolean hy = codecsF.get(y).contains("h264") || codecsF.get(y).contains("avc");
                    return hx == hy ? 0 : (hx ? -1 : 1);
                }
            });
            int sel = idx[0];
            for (int i : idx) if (quals.get(i) <= MAX_QUALITY) { sel = i; break; }

            byte[] key = null;
            if (!spades.get(sel).isEmpty()) {
                key = HongguoStreamResolver.deriveKey(spades.get(sel));
                if (key == null) throw new DuanjuApi.CoreError("V5 流密钥异常", "");
            }
            String proxyUrl = HongguoProxyServer.register(urls.get(sel), key);
            DuanjuApi.Plan plan = new DuanjuApi.Plan();
            plan.url = proxyUrl;
            plan.session = "";
            plan.routeIndex = 0;
            plan.routeCount = 1;
            plan.quality = quals.get(sel);
            plan.local = false;
            App.trace("HG V5 resolve ok vid=" + vid + " q=" + plan.quality
                    + " codec=" + codecs.get(sel) + " enc=" + !spades.get(sel).isEmpty()
                    + " url=" + DuanjuApi.clip(urls.get(sel), 80));
            return plan;
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            App.trace("HG V5 parse异常: " + t);
            throw new DuanjuApi.CoreError("V5 解析失败", "");
        }
    }

    private static JSONObject objectValue(Object v) {
        if (v instanceof JSONObject) return (JSONObject) v;
        if (v instanceof String) {
            try {
                return new JSONObject((String) v);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** main_url 解码：cleanUrl 剥 hex 前缀 → 有效 http(s) 直用；否则 base64 兜底。 */
    private static String decodeUrl(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String cleaned = HongguoStreamResolver.cleanUrl(raw);
        if (cleaned.startsWith("http://") || cleaned.startsWith("https://"))
            return cleaned.contains("://") && !cleaned.contains(" ") ? cleaned : null;
        try {
            String b64 = new String(HongguoV5Signer.decode64(raw),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            if (b64.startsWith("http://") || b64.startsWith("https://")) return b64;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int qualityOf(String defn, int height) {
        if (defn != null) {
            String d = defn.toLowerCase();
            if (d.contains("1080")) return 1080;
            if (d.contains("720")) return 720;
            if (d.contains("480")) return 480;
            if (d.contains("360")) return 360;
        }
        if (height >= 1000) return 1080;
        if (height >= 700) return 720;
        if (height >= 400) return 480;
        return height > 0 ? 360 : 720;
    }
}
