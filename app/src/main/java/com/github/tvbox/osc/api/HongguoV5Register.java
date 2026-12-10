package com.github.tvbox.osc.api;

import android.text.TextUtils;

import com.github.catvod.utils.Prefers;
import com.github.tvbox.osc.base.App;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 红果 V5 匿名设备注册（v10205，2026-12-04）
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 协议（N3urda/hongguoTV DeviceRegister.kt 移植，其源溯 charlie901208/HGTV，
 *  与我方 11-24 逆向 HGTV（.temp/hgtv_probe/）独立互证一致）：
 *  - POST https://log5-applog-lf.fqnovel.com/service/2/device_register/
 *      ?tt_data=a&cronet_version=8d40f833_2026-03-03&ttnet_version=4.2.243.31-douyin
 *      &use_store_region_cookie=1
 *  - Content-Type: application/octet-stream;tt-data=a；log-encode-type: gzip
 *  - body = ttEncrypt(gzip(JSON))：MAGIC(74 63 05 10 00 00) + rnd32 +
 *      AES-128-CBC(SHA512(SHA512(rnd)+KDF_SALT)[0:16]/[16:32], PKCS7(SHA512(data)+data))
 *  - ★绝不能带签名头/手动 Accept-Encoding（OkHttp 自动 gzip 透明解压）
 *  - ★body 是原始二进制（发 base64 文本必回 device_id=0）
 *  - ★header.os_version 必须字符串（数字直接拒）
 *  - 响应：{"device_id":…,"install_id":…,"new_user":…}
 *
 * 身份持久化：Prefers("hongguo_v5")；注册失败可重试（幂等），dev 面注册新设备。
 */
final class HongguoV5Register {

    private HongguoV5Register() {
    }

    private static final String HOST = "https://log5-applog-lf.fqnovel.com";
    private static final String PATH = "/service/2/device_register/";
    private static final String QUERY = "?tt_data=a&cronet_version=8d40f833_2026-03-03"
            + "&ttnet_version=4.2.243.31-douyin&use_store_region_cookie=1";
    private static final String CONTENT_TYPE = "application/octet-stream;tt-data=a";
    private static final byte[] MAGIC = {0x74, 0x63, 0x05, 0x10, 0x00, 0x00};
    private static final byte[] KDF_SALT = HongguoV5Signer.unhex(
            "4dd4c2e6b83162090e52b3c7a6733ba41cb2462b829ab58a196b39db57177524"
                    + "f49baf7f08e8d68d26a72e37c1a95a2f1f05a51892aef2949732b62a38aadd58");

    private static final String APP_UA =
            "com.phoenix.read/72232 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3)";

    private static volatile JSONObject sIdentity;   // {device_id, install_id, cdid, openudid}

    // ═══════════════════ ttEncrypt ═══════════════════

    static byte[] ttEncrypt(byte[] data) throws Exception {
        byte[] rnd = new byte[32];
        new java.security.SecureRandom().nextBytes(rnd);
        byte[] derived = HongguoV5Signer.sha512(
                HongguoV5Signer.concat(HongguoV5Signer.sha512(rnd), KDF_SALT));
        byte[] body = HongguoV5Signer.concat(HongguoV5Signer.sha512(data), data);
        int padding = 16 - (body.length % 16);
        byte[] padded = new byte[body.length + padding];
        System.arraycopy(body, 0, padded, 0, body.length);
        for (int i = body.length; i < padded.length; i++) padded[i] = (byte) padding;
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,
                new SecretKeySpec(java.util.Arrays.copyOfRange(derived, 0, 16), "AES"),
                new IvParameterSpec(java.util.Arrays.copyOfRange(derived, 16, 32)));
        return HongguoV5Signer.concat(HongguoV5Signer.concat(MAGIC, rnd), cipher.doFinal(padded));
    }

    private static byte[] gzip(byte[] data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GZIPOutputStream gz = new GZIPOutputStream(out);
        gz.write(data);
        gz.close();
        return out.toByteArray();
    }

    // ═══════════════════ 请求体（抓包逐字段对齐，73932 profile） ═══════════════════

    private static byte[] payload(String cdid, String openudid, long now) throws Exception {
        JSONObject header = new JSONObject();
        header.put("magic_tag", "ss_app_log");
        JSONObject h = new JSONObject();
        h.put("display_name", "红果免费短剧");
        h.put("update_version_code", 73932);
        h.put("manifest_version_code", 73932);
        h.put("app_version_minor", "7.3.9.32");
        h.put("aid", 8662);
        h.put("channel", "69310258a");
        h.put("package", "com.phoenix.read");
        h.put("app_version", "7.3.9.32");
        h.put("version_code", 73932);
        h.put("sdk_version", "3.7.0-rc.34-fanqie-xiaoshuo");
        h.put("sdk_target_version", 29);
        h.put("git_hash", "3a88f4e");
        h.put("os", "Android");
        h.put("os_version", "16");               // ★字符串，数字被拒
        h.put("os_api", 36);
        h.put("device_model", "25053RT47C");
        h.put("device_brand", "Redmi");
        h.put("device_manufacturer", "Xiaomi");
        h.put("cpu_abi", "arm64-v8a");
        h.put("release_build", "b5e187f");
        h.put("density_dpi", 520);
        h.put("display_density", "mdpi");
        h.put("resolution", "1280x2772");
        h.put("language", "zh");
        h.put("timezone", 8);
        h.put("access", "wifi");
        h.put("not_request_sender", 0);
        h.put("carrier", "CHINA MOBILE");
        h.put("mcc_mnc", "46000");
        h.put("rom", "eng.root.20231116.160340");
        h.put("rom_version", "W528JS release-keys");
        h.put("cdid", cdid);
        h.put("sig_hash", "56a962410c494bbaf0b58dba20cae56f");
        h.put("openudid", openudid);
        h.put("clientudid", UUID.randomUUID().toString());
        h.put("ipv6_list", new org.json.JSONArray());
        h.put("region", "CN");
        h.put("tz_name", "Asia/Shanghai");
        h.put("tz_offset", 28800);
        h.put("sim_region", "cn");
        h.put("sim_serial_number", new org.json.JSONArray());
        h.put("oaid_may_support", false);
        h.put("req_id", UUID.randomUUID().toString());
        h.put("device_platform", "android");
        JSONObject custom = new JSONObject();
        custom.put("account_region_src", "fallback");
        custom.put("host_bit", 64);
        custom.put("account_region", "cn");
        custom.put("dragon_device_type", "phone");
        h.put("custom", custom);
        h.put("pre_installed_channel", "");
        h.put("apk_first_install_time", now);
        h.put("is_system_app", 0);
        h.put("sdk_flavor", "china");
        h.put("guest_mode", 0);
        header.put("header", h);
        header.put("_gen_time", now);
        return ttEncrypt(gzip(header.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    // ═══════════════════ 注册与身份缓存 ═══════════════════

    /** 取注册身份（Prefers 缓存优先，无则注册；失败返回 null）。仅后台线程调用。 */
    static synchronized JSONObject identity() {
        if (sIdentity != null) return sIdentity;
        try {
            String saved = Prefers.getString("hongguo_v5_identity");
            if (!TextUtils.isEmpty(saved)) {
                JSONObject j = new JSONObject(saved);
                if (!j.optString("device_id", "").isEmpty()
                        && !j.optString("install_id", "").isEmpty()) {
                    sIdentity = j;
                    return sIdentity;
                }
            }
        } catch (Throwable ignored) {
        }
        return register();
    }

    /** 强制重新注册（新设备身份；identity 缓存失效/被风控时用）。 */
    static synchronized JSONObject register() {
        try {
            long now = System.currentTimeMillis();
            String cdid = UUID.randomUUID().toString();
            String openudid = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            byte[] body = payload(cdid, openudid, now);
            Request request = new Request.Builder()
                    .url(HOST + PATH + QUERY)
                    .header("User-Agent", APP_UA)
                    .header("Content-Type", CONTENT_TYPE)
                    .header("log-encode-type", "gzip")
                    .header("x-ss-dp", "8662")
                    .header("x-ss-req-ticket", String.valueOf(now))
                    .header("x-vc-bdturing-sdk-version", "4.0.3.cn")
                    .header("lc", "101")
                    .header("sdk-version", "2")
                    .header("passport-sdk-version", "5051452")
                    .header("x-neptune", "-8|50:51:59:30:40:47:49:39")
                    .header("x-ss-stub", HongguoV5Signer.hex(HongguoV5Signer.md5(body)).toUpperCase())
                    // ★ 不设 Accept-Encoding（OkHttp 自动 gzip + 透明解压）
                    .post(RequestBody.create(MediaType.parse(CONTENT_TYPE), body))
                    .build();
            OkHttpClient http = new OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .build();
            Response resp = http.newCall(request).execute();
            String text = resp.body() != null ? resp.body().string() : "";
            resp.close();
            JSONObject json = new JSONObject(text);
            String device = json.optString("device_id_str", "");
            if (device.isEmpty()) device = String.valueOf(json.optLong("device_id", 0));
            String install = json.optString("install_id_str", "");
            if (install.isEmpty()) install = String.valueOf(json.optLong("install_id", 0));
            if (device.isEmpty() || install.isEmpty() || "0".equals(device) || "0".equals(install)) {
                App.trace("HG V5 注册被拒: " + DuanjuApi.clip(text, 120));
                return null;
            }
            JSONObject identity = new JSONObject();
            identity.put("device_id", device);
            identity.put("install_id", install);
            identity.put("cdid", cdid);
            identity.put("openudid", openudid);
            Prefers.put("hongguo_v5_identity", identity.toString());
            sIdentity = identity;
            App.trace("HG V5 注册成功 device=" + device + " new_user=" + json.optInt("new_user", 0));
            return sIdentity;
        } catch (Throwable t) {
            App.trace("HG V5 注册异常: " + t);
            return null;
        }
    }

    /** 身份作废（风控 200/0B 时换设备重注册）。 */
    static synchronized void dropIdentity() {
        sIdentity = null;
        Prefers.put("hongguo_v5_identity", "");
        App.trace("HG V5 身份已作废（下次播放重新注册）");
    }
}
