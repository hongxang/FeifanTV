package com.github.tvbox.osc.api;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * ═══════════════════════════════════════════════════════════════════════════
 * 红果短剧·完整取流器（独立文件，不改动主程序）
 * ═══════════════════════════════════════════════════════════════════════════
 *
 * 用法（一行调用，直接拿直链）：
 *   HongguoStreamResolver.StreamResult r = HongguoStreamResolver.resolve(vid);
 *   String playUrl = r.url;  // https://vxxx-xxx.qznovelvod.com/...mp4 直链
 *
 * 背景：
 *   hongguoduanju.com 只对前2~3集 SSR 渲染播放数据，第3集+必须走 App API。
 *   2026-10-13 字节风控升级：multi_video_model/v1 全拒（code=110001）。
 *   v2.1.71 挖到活路：老版单集接口 /novel/player/video_model/v1/（短剧之家TV同款）
 *   未进黑名单、全集无免费额度墙，POST {"video_id":vid,biz_param:{...}} 带签名即可
 *   明文直链（无 key_seed 步骤），流内容 CENC-AES-CTR 加密走本地解密代理。
 *
 *   本文件把 N3urda/hongguoTV 的 Kotlin 签名栈（Signer.kt + AesV3.kt +
 *   VendorConstants.kt + MediaCrypto.kt + Bytes.kt，GPL-3.0）完整移植成 Java，
 *   并内嵌纯 Java SM3（国密哈希，签名栈依赖）和纯 Java Base64（零Android API依赖）。
 *   除 org.json（Android 内置）外零第三方依赖，minSdk 21 可用。
 *
 * 许可证声明：签名算法移植自 N3urda/hongguoTV（GPL-3.0，源自 drpys 22261ad）。
 *   采纳进菲凡TV前需老洪拍板 GPL-3.0 兼容问题。
 *   固定设备参数（iid/device_id）若被限流，需从真实红果App抓包换新。
 * ═══════════════════════════════════════════════════════════════════════════
 */
public class HongguoStreamResolver {

    /** 老通道：multi_video_model（2026-10-13 起被风控全拒，保留待解封/兜底） */
    public static final String STREAM_API =
            "https://api5-normal-sinfonlineb.fqnovel.com/novel/player/multi_video_model/v1/";
    /** v2.1.71 主通道：老版单集接口（10-13风控后唯一存活，全集无额度墙） */
    public static final String VIDEO_MODEL_API =
            "https://api5-normal-sinfonlineb.fqnovel.com/novel/player/video_model/v1/";
    private static final int DEFAULT_MAX_QUALITY = 1080;

    // ═══════════════════ VendorConstants（设备参数/密表/UA）═══════════════════

    // v2.1.97：71332→73532（2026-10-19 全链探针实测定稿；HongguoAppSource/Proxy 拉流共用）
    static final String VIDEO_UA =
            "com.phoenix.read/73532 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3; Cronet/TTNetVersion:04657795 2026-01-23 QuicVersion:c67e9834 2025-09-08)";
    static final String APP_UA =
            "com.phoenix.read/72232 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3)";

    static final LinkedHashMap<String, String> DEVICE = new LinkedHashMap<>();
    static {
        DEVICE.put("iid", "1905892595382586");
        DEVICE.put("device_id", "1905892595378490");
        DEVICE.put("ac", "wifi");
        DEVICE.put("channel", "update_64");
        DEVICE.put("aid", "8662");
        DEVICE.put("app_name", "novelread");
        DEVICE.put("version_code", "71332");
        DEVICE.put("version_name", "7.1.3.32");
        DEVICE.put("device_platform", "android");
        DEVICE.put("os", "android");
        DEVICE.put("ssmix", "a");
        DEVICE.put("device_type", "25053RT47C");
        DEVICE.put("device_brand", "Redmi");
        DEVICE.put("language", "zh");
        DEVICE.put("os_api", "36");
        DEVICE.put("os_version", "16");
        DEVICE.put("manifest_version_code", "71332");
        DEVICE.put("resolution", "1280*2772");
        DEVICE.put("dpi", "520");
        DEVICE.put("update_version_code", "71332");
        DEVICE.put("host_abi", "arm64-v8a");
        DEVICE.put("dragon_device_type", "phone");
        DEVICE.put("pv_player", "71332");
        DEVICE.put("compliance_status", "0");
        DEVICE.put("need_personal_recommend", "1");
        DEVICE.put("player_so_load", "1");
        DEVICE.put("is_android_pad_screen", "0");
    }

    /** 1024 字节 S-Box（AesV3 用，按 timestamp&3 分四组） */
    static final byte[] SBOX = b64d(
            "+n0Ia5xZs0sEXznQOEqRmQBnpiCf9U2Ccybu3xhmgzOAAxn72f6uqqmwUsYL83klTni0NqxdGieeiNu9PGPsSRXBMB/cuFbUbM3KCUPINaPvHvSW0vwOcnuUhNHqRVpiAj/TEoE0K91+5ijypUYTATsh9mE3KSoN7Yyvv51cuyR2D3XkU4nhmI2xmmVwT1RMWKtub4sjxAcRDLrPoKSO2AU9FLLadMPX577Wf95IFj6FkKFVt3dCIsmGUC4X+WQxLJvxbRxEaOPpqJOXyzJX6+Vxaq3AzMfF/WAdoi1Hp+JRaV56zgpBtpWP97mH4DoGEIq1+FvV8LyS/3wvwugbQOwb2r26mJEMsiuDQTRn+wrYdrVGBVlhI3WQhyrjUBVMrLF5667llUcEaPCGPVGLD8qO5LlO8hKCvA7V9+8oJc9bXelqVQLhM76T5/WtnT45JKji+hdX0HoNCDDWuKON/QeaxB5uImSX0h2wv0VmP2zd2yeApxHcpsVS+MC2yFwAc2B7oBkTqsk1SEvTpM2fmfMQREBUfin0Bh+iq6EvPPavhWI2IX9e3yAas7Tm/3KEj2UmlFp36kN4x0rMLBRrxuh0U/zUHM4xcAMYjJY4MonxOl/X+alpt2M3WMI7w3HLnpIBigtNiJu7T21v4P6lSd5WFgntnMEt7oF92XzRLkJbTcGmXepE/UVOG6E/0YnhfS+q26utWcuxzpooyeD2cDlK1/8w9d28VzsRjbLuALbmGlp8+d7EzS6Au7lMpZ+ECMZvQmzwJ+eLOpxR+2chdUExp8ogQyq3v9l68rX4jCwjg0+PYKAEEzcU4wHFY2ZcdIHfWL1okD3SszT0GZMyKdZJrg1L2AeerB4tC0C4crp2EHGo5FYdSP7lwkeR2ocmnR+Ia8CYviUJlzOjhRZef9xuVOn3qcjow3fQgivsAmKKkg4+sA8F8/GWeDiGNhg8JM8KtFPMYWWkx5TVFX5t73kiNRJqjlIGVXtGZFCV4gzt0xcDopuZ6xz8r9Rzafpf9ywev8jh8592gHFIqpStZPuJxmDDMrNN0uBE3V+oscdoIzTJbRJ/t+sVvqnReJOgDJKk10fjisJwqyZBmnmn2BSFj8BvVtCMEbkuPOKdzw7eA11GPs04Qw8zWtkaZWwiO/wwpojqN6K0jY5RnNZA7vn4hPSul+nKCkVnVwQvg1zVxcSCtqORmB9KrJaBbssbCQivGJVJfVTt+hYxOtq4ZvWl8f4QAQZ0zGPffCgl9s6yT4vlvIdpu4YhBwA25wtQWZsc6GJYGWHyvSdeuh3mmUI9DSq13Fsp8C1MU3tqc04/df9LoTUXVXI5INOw/e8C7Hd+5CvbkMEFnnrUUmskEw==");

    static final int[] HASH_TABLE = new int[]{
            (int) 0xebb64fafL, 0x07aadcc2, (int) 0xcf3187bfL, (int) 0xe01138ffL, (int) 0x6d0bfcffL,
            (int) 0x5a30a3beL, (int) 0xb41ad638L, 0x34180eb8, (int) 0xf233eb6fL, (int) 0xb1a584ccL,
            (int) 0xccc30dc7L, 0x47d1db51, (int) 0xd55653deL, (int) 0x70a84fa1L, 0x57473c12,
            (int) 0xf76f0288L, 0x2c077f0a, (int) 0xda0dcad0L, (int) 0xfbb86f6cL, (int) 0xfdc4cf00L,
            0x688a020d, (int) 0xe676c6a6L, (int) 0x8cd6338bL, 0x1a3c8d0e, (int) 0xcce8b06bL,
            0x6ad0ed0b, (int) 0xa0522717L, (int) 0xdc71ac83L, 0x2285db71, (int) 0xd5b4dda6L,
            0x736f8650, 0x6560306c, 0x617ce2a6, (int) 0xe423417eL, 0x0a40e143, 0x544e4032,
            (int) 0x88dffb2aL, 0x716c1ae0, 0x4c467a88, 0x05b23bb3, (int) 0xe1d0b866L,
            (int) 0xbaa3dcb8L, (int) 0xae3374d3L, (int) 0xc3381a50L, 0x1702f75b, (int) 0xfe6da368L,
            (int) 0xf0b4cf48L, 0x4e0ffbb8, 0x72aad10d, 0x26c53a3d, (int) 0xf2bce0f6L,
            (int) 0xb4557581L, (int) 0x4a257fddL, (int) 0x8c3182a2L, (int) 0xab0b3b86L, 0x3d5dfb14,
            0x4f103634, (int) 0xd37b52d7L, 0x444eff16, (int) 0xeb0a33d1L, 0x6ca86f6e,
            0x0284ba7, 0x08387cfa, 0x5fb37586};

    // ═══════════════════ 字节工具（Bytes.kt 移植）═══════════════════

    static int u(byte b) { return b & 0xFF; }

    static byte[] concat(byte[]... arrays) {
        int total = 0;
        for (byte[] a : arrays) total += a.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] a : arrays) { System.arraycopy(a, 0, out, pos, a.length); pos += a.length; }
        return out;
    }

    static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++)
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    static String toHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format("%02x", u(b)));
        return sb.toString();
    }

    /** 纯 Java Base64 解码（支持 URL-safe 字符，minSdk 21 零依赖） */
    static byte[] b64d(String s) {
        s = s.replace('-', '+').replace('_', '/');
        int[] rev = new int[128];
        Arrays.fill(rev, -1);
        for (int i = 0; i < 26; i++) { rev['A' + i] = i; rev['a' + i] = 26 + i; }
        for (int i = 0; i < 10; i++) rev['0' + i] = 52 + i;
        rev['+'] = 62; rev['/'] = 63;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int acc = 0, bits = 0;
        byte[] one = new byte[1];
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=') break;
            if (c >= 128 || rev[c] < 0) continue;
            acc = (acc << 6) | rev[c];
            bits += 6;
            if (bits >= 8) { bits -= 8; one[0] = (byte) (acc >> bits); out.write(one, 0, 1); }
        }
        return out.toByteArray();
    }

    /** 纯 Java Base64 编码（标准，带填充） */
    static String b64e(byte[] data) {
        final String T = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder sb = new StringBuilder((data.length * 4 + 2) / 3);
        int acc = 0, bits = 0;
        for (byte b : data) {
            acc = (acc << 8) | u(b);
            bits += 8;
            while (bits >= 6) { bits -= 6; sb.append(T.charAt((acc >> bits) & 63)); }
        }
        if (bits > 0) sb.append(T.charAt((acc << (6 - bits)) & 63));
        while (sb.length() % 4 != 0) sb.append('=');
        return sb.toString();
    }

    static byte[] le32(int n) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array();
    }

    static byte[] be32(int n) {
        return ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(n).array();
    }

    static byte[] le64(long n) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(n).array();
    }

    static int i32(byte[] data, int at) {
        return ByteBuffer.wrap(data, at, 4).order(ByteOrder.BIG_ENDIAN).getInt();
    }

    static int i32le(byte[] data, int at) {
        return ByteBuffer.wrap(data, at, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    static long i64le(byte[] data, int at) {
        return ByteBuffer.wrap(data, at, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
    }

    static byte[] md5(byte[] data) { return digest("MD5", data); }

    static byte[] sha512(byte[] data) { return digest("SHA-512", data); }

    static byte[] digest(String algorithm, byte[] data) {
        try {
            return MessageDigest.getInstance(algorithm).digest(data);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static byte[] xor(byte[] a, byte[] b) {
        byte[] out = new byte[a.length];
        for (int i = 0; i < a.length; i++) out[i] = (byte) (u(a[i]) ^ u(b[i % b.length]));
        return out;
    }

    static int rol(int v, int n) { return Integer.rotateLeft(v, n); }

    static int ror(int v, int n) { return Integer.rotateRight(v, n); }

    static byte[] aesCbcDecrypt(byte[] key, byte[] iv, byte[] data) {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static byte[] reverse(byte[] data) {
        byte[] out = data.clone();
        for (int i = 0, j = out.length - 1; i < j; i++, j--) { byte t = out[i]; out[i] = out[j]; out[j] = t; }
        return out;
    }

    // ═══════════════════ SM3 国密哈希（纯 Java 实现，签名栈依赖）═══════════════════

    static byte[] sm3(byte[] data) {
        // 注意：bitLen 必须是 long！Java 对 int 的移位距离会掩码成5位（>>>32 等于 >>>0），
        // 会把长度字节错误写进 W[14]，导致非空消息的 SM3 全错（空串 bitLen=0 测不出来）
        long bitLen = (long) data.length * 8L;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(data, 0, data.length);
        buf.write(0x80);
        while (buf.size() % 64 != 56) buf.write(0);
        for (int i = 7; i >= 0; i--) buf.write((int) ((bitLen >>> (i * 8)) & 0xFF));
        byte[] padded = buf.toByteArray();

        int[] v = {0x7380166F, 0x4914B2B9, 0x172442D7, (int) 0xDA8A0600L,
                (int) 0xA96F30BCL, 0x163138AA, (int) 0xE38DEE4DL, (int) 0xB0FB0E4EL};
        int[] w = new int[68], w1 = new int[64];
        for (int off = 0; off < padded.length; off += 64) {
            for (int i = 0; i < 16; i++) w[i] = i32(padded, off + i * 4);
            for (int i = 16; i < 68; i++)
                w[i] = p1(w[i - 16] ^ w[i - 9] ^ rol(w[i - 3], 15)) ^ rol(w[i - 13], 7) ^ w[i - 6];
            for (int i = 0; i < 64; i++) w1[i] = w[i] ^ w[i + 4];
            int a = v[0], b = v[1], c = v[2], d = v[3], e = v[4], f = v[5], g = v[6], h = v[7];
            for (int j = 0; j < 64; j++) {
                int t = (j < 16) ? (int) 0x79CC4519L : (int) 0x7A879D8AL;
                int ss1 = rol(rol(a, 12) + e + rol(t, j % 32), 7);
                int ss2 = ss1 ^ rol(a, 12);
                int tt1 = (j < 16 ? (a ^ b ^ c) : ((a & b) | (a & c) | (b & c))) + d + ss2 + w1[j];
                int tt2 = (j < 16 ? (e ^ f ^ g) : ((e & f) | (~e & g))) + h + ss1 + w[j];
                d = c; c = rol(b, 9); b = a; a = tt1;
                h = g; g = rol(f, 19); f = e; e = p0(tt2);
            }
            v[0] ^= a; v[1] ^= b; v[2] ^= c; v[3] ^= d;
            v[4] ^= e; v[5] ^= f; v[6] ^= g; v[7] ^= h;
        }
        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) {
            out[i * 4] = (byte) (v[i] >>> 24);
            out[i * 4 + 1] = (byte) (v[i] >>> 16);
            out[i * 4 + 2] = (byte) (v[i] >>> 8);
            out[i * 4 + 3] = (byte) v[i];
        }
        return out;
    }

    static int p0(int x) { return x ^ rol(x, 9) ^ rol(x, 17); }

    static int p1(int x) { return x ^ rol(x, 15) ^ rol(x, 23); }


    // ═══════════════════ AesV3（AesV3.kt 移植：协议专用变换，非标准AES）═══════════════════

    static class AesV3 {
        private final int word;
        private final int[] box = new int[256];
        private final int[] con;
        private final int[] order;
        private final int[][] keys;

        AesV3(byte[] key, int timestamp) {
            this.word = timestamp & 3;
            for (int i = 0; i < 256; i++) box[i] = u(SBOX[word * 256 + i]);
            int[][] cons = {{1, 0, 2, 3}, {2, 0, 3, 1}, {0, 1, 3, 2}, {1, 0, 2, 3}};
            con = cons[word];
            int[][] orders = {
                    {0, 9, 14, 11, 4, 13, 2, 7, 8, 1, 6, 15, 12, 5, 10, 3},
                    {0, 9, 14, 15, 4, 13, 2, 7, 8, 1, 6, 3, 12, 5, 10, 11},
                    {0, 9, 14, 7, 4, 13, 2, 11, 8, 1, 6, 3, 12, 5, 10, 15},
                    {0, 9, 14, 11, 4, 13, 2, 7, 8, 1, 6, 15, 12, 5, 10, 3}};
            order = orders[word];
            int initial = new int[]{(int) 0xca025ddcL, (int) 0x823dc546L, (int) 0xc9420583L, (int) 0xc298225fL}[word];
            byte[] x = xor(concat(le32(initial), le32(initial), le32(initial), le32(initial)), key);
            byte[] src = concat(x, new byte[32]);
            int[] expanded = new int[48];
            for (int i = 0; i < 48; i++) expanded[i] = u(src[i]);
            int rounds = 8;
            for (int i = 4; i < 12; i++) {
                int at = 4 * (i - 1);
                int a = expanded[at], b = expanded[at + 1], c = expanded[at + 2], d = expanded[at + 3];
                if ((i & 3) == 0) {
                    int t = ((initial >> (rounds & 24)) ^ box[b]) & 255;
                    b = box[c]; c = box[d]; d = box[a]; a = t;
                }
                rounds += 2;
                expanded[at + 4] = a ^ expanded[at - 12];
                expanded[at + 5] = b ^ expanded[at - 11];
                expanded[at + 6] = c ^ expanded[at - 10];
                expanded[at + 7] = d ^ expanded[at - 9];
            }
            keys = new int[12][];
            for (int i = 0; i < 12; i++) keys[i] = Arrays.copyOfRange(expanded, i * 4, i * 4 + 4);
        }

        private void addCon(int[][] rows, int offset) {
            for (int i = 0; i < 4; i++)
                for (int j = 0; j < 4; j++) rows[i][j] = rows[i][j] ^ keys[offset + i][con[j]];
        }

        private static int xt(int x) { return ((x << 1) ^ ((x & 128) != 0 ? 0x1b : 0)) & 255; }

        private byte[] block(byte[] value) {
            int[][] rows = new int[4][4];
            for (int i = 0; i < 4; i++)
                for (int j = 0; j < 4; j++) rows[i][j] = u(value[i * 4 + j]);
            addCon(rows, 0);
            for (int round = 1; round <= 2; round++) {
                for (int i = 0; i < 4; i++)
                    for (int j = 0; j < 4; j++) rows[i][j] = box[rows[i][j]];
                int[][] before = new int[4][];
                for (int i = 0; i < 4; i++) before[i] = rows[i].clone();
                for (int i = 0; i < 4; i++) rows[i] = before[con[i]].clone();
                int[] flat = new int[16];
                int idx = 0;
                for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) flat[idx++] = rows[i][j];
                for (int i = 0; i < 16; i++) rows[i / 4][i % 4] = flat[order[i]];
                if (round == 1) {
                    for (int i = 0; i < 4; i++) {
                        int[] old = rows[i].clone();
                        for (int t = 0; t < 4; t++) rows[i][t] = old[con[t]];
                    }
                    for (int i = 0; i < 4; i++) {
                        int t = rows[0][i] ^ rows[1][i] ^ rows[2][i] ^ rows[3][i];
                        int uu = rows[0][i];
                        rows[0][i] = rows[0][i] ^ t ^ xt(rows[0][i] ^ rows[1][i]);
                        rows[1][i] = rows[1][i] ^ t ^ xt(rows[1][i] ^ rows[2][i]);
                        rows[2][i] = rows[2][i] ^ t ^ xt(rows[2][i] ^ rows[3][i]);
                        rows[3][i] = rows[3][i] ^ t ^ xt(rows[3][i] ^ uu);
                    }
                }
                addCon(rows, round * 4);
            }
            for (int i = 0; i < 4; i++)
                for (int j = 0; j < 4; j++) rows[i][j] = rows[i][j] ^ keys[4 + i][j];
            byte[] out = new byte[16];
            int o = 0;
            for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) out[o++] = (byte) rows[i][j];
            return out;
        }

        byte[] encrypt(byte[] source, byte[] iv) {
            if (source.length < 248) throw new IllegalArgumentException("AesV3 source >= 248 required");
            byte[] plaintext = new byte[32];
            for (int i = 0; i < 31; i++) {
                int at = i * 8;
                plaintext[i] = (byte) ((((u(source[at]) >> 4) & 2)
                        | (u(source[at + 1]) & 64)
                        | ((u(source[at + 2]) >> 2) & 1)
                        | ((u(source[at + 3]) << 3) & 128)
                        | ((u(source[at + 4]) >> 1) & 4)
                        | ((u(source[at + 5]) << 3) & 16)
                        | ((u(source[at + 6]) << 5) & 32)
                        | ((u(source[at + 7]) >> 4) & 8)));
            }
            plaintext[31] = 1;
            byte[] first = block(xor(Arrays.copyOfRange(plaintext, 0, 16), iv));
            byte[] key = concat(first, block(xor(Arrays.copyOfRange(plaintext, 16, 32), first)));
            byte[] out = source.clone();
            for (int i = 0; i < 31; i++) {
                int at = i * 8;
                int k = u(key[i]);
                out[at] = (byte) ((u(out[at]) & 0xdf) | ((k << 4) & 32));
                out[at + 1] = (byte) ((u(out[at + 1]) & 0xbf) | (k & 64));
                out[at + 2] = (byte) ((u(out[at + 2]) & 0xfb) | ((k << 2) & 4));
                out[at + 3] = (byte) ((u(out[at + 3]) & 0xef) | ((k >> 3) & 16));
                out[at + 4] = (byte) ((u(out[at + 4]) & 0xf7) | ((k + k) & 8));
                out[at + 5] = (byte) ((u(out[at + 5]) & 0xfd) | ((k >> 3) & 2));
                out[at + 6] = (byte) ((u(out[at + 6]) & 0xfe) | ((k >> 5) & 1));
                out[at + 7] = (byte) ((u(out[at + 7]) & 0x7f) | ((k << 4) & 128));
            }
            byte[] result = new byte[out.length + 1];
            result[0] = key[key.length - 1];
            System.arraycopy(out, 0, result, 1, out.length);
            return result;
        }
    }

    // ═══════════════════ Signer（Signer.kt 移植：字节系签名全套）═══════════════════

    static class Signer {

        static class SignedRequest {
            final String url;
            final LinkedHashMap<String, String> headers;
            final byte[] body;

            SignedRequest(String url, LinkedHashMap<String, String> headers, byte[] body) {
                this.url = url;
                this.headers = headers;
                this.body = body;
            }
        }

        static final byte T_STR = 0, T_SINT = 1, T_FLOAT = 2;

        static class Field {
            final int tag;
            final Object value;
            final byte type;

            Field(int tag, Object value, byte type) {
                this.tag = tag;
                this.value = value;
                this.type = type;
            }
        }

        static Field f(int tag, long value) { return new Field(tag, value, T_SINT); }

        static Field f(int tag, String value) { return new Field(tag, value, T_STR); }

        static Field f(int tag, byte[] value) { return new Field(tag, value, T_STR); }

        static Field f(int tag, double value) { return new Field(tag, value, T_FLOAT); }

        static int rand() { return (int) (long) (Math.random() * 4294967296.0); }

        private static byte[] varint(long value) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            long n = value;
            byte[] one = new byte[1];
            while (n > 127) { one[0] = (byte) ((n & 127) | 128); b.write(one, 0, 1); n = n >>> 7; }
            one[0] = (byte) n;
            b.write(one, 0, 1);
            return b.toByteArray();
        }

        private static byte[] proto(Field... fields) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            for (Field fd : fields) {
                if (fd.type == T_SINT) {
                    long n = (Long) fd.value;
                    byte[] h = varint((long) fd.tag << 3);
                    b.write(h, 0, h.length);
                    byte[] v = varint(n < 0 ? -n * 2 - 1 : n * 2);
                    b.write(v, 0, v.length);
                } else if (fd.type == T_FLOAT) {
                    byte[] h = varint(((long) fd.tag << 3) | 5);
                    b.write(h, 0, h.length);
                    byte[] fb = new byte[4];
                    ByteBuffer.wrap(fb).order(ByteOrder.LITTLE_ENDIAN).putFloat(((Double) fd.value).floatValue());
                    b.write(fb, 0, 4);
                } else {
                    byte[] bytes = fd.value instanceof byte[] ? (byte[]) fd.value
                            : String.valueOf(fd.value).getBytes(StandardCharsets.UTF_8);
                    if (bytes.length > 0) {
                        byte[] h = varint(((long) fd.tag << 3) | 2);
                        b.write(h, 0, h.length);
                        byte[] l = varint(bytes.length);
                        b.write(l, 0, l.length);
                        b.write(bytes, 0, bytes.length);
                    }
                }
            }
            return b.toByteArray();
        }

        private int getIv(int initial, byte[] data) {
            int value = initial;
            for (int i = 0; i < data.length; i++) {
                if ((i & 1) == 0) {
                    value = (value >>> 4) ^ value ^ (value << 6) ^ u(data[i]);
                } else {
                    value = ~((value >>> 7) ^ value ^ (u(data[i]) | (value << 12)));
                }
            }
            return value;
        }

        private int iv(byte[] query, byte[] body, int ts) {
            return getIv(getIv(getIv(0x20230928, query), body), le32(ts));
        }

        int branch(String query, byte[] body, int ts) {
            return (iv(sm3(query.getBytes(StandardCharsets.UTF_8)),
                    body != null ? md5(body) : new byte[16], ts) & 15) % 3;
        }

        private int sumMd5(byte[] data) {
            int check = 0x20220420;
            for (int i = 0; i < 12; i++) {
                int temp = (check >>> ((i & 1) == 0 ? 3 : 5)) ^ check;
                check = (i & 1) == 0 ? (u(data[i]) ^ (check << 7)) : ~(u(data[i]) | (check << 11));
                check = check ^ temp;
            }
            return (check | 4) ^ 0x1000000;
        }

        private byte[] hashF13(byte[] query, byte[] body, int ts) {
            int ivVal = iv(query, body, ts);
            int index = (ivVal & 15) / 3;
            if ((ivVal & 15) % 3 != 0) throw new IllegalStateException("Unsupported hash branch");
            int ivV1 = new int[]{(int) 0xc4a78580L, (int) 0xb3c0fd39L, (int) 0xc58c5686L,
                    (int) 0xc9aa3ba7L, (int) 0xf5a7adf2L, (int) 0x963c2ed1L}[index];
            int count = ivV1 + ts;
            int[] tt = new int[HASH_TABLE.length];
            for (int i = 0; i < HASH_TABLE.length; i++) tt[i] = ror(HASH_TABLE[i], (count + 1) & 255);
            int shift = (count + 2) & 7;
            byte[] pad = new byte[4];
            int[] padSrc = {0xfa, 0x45, 0x61, 0xd7};
            for (int i = 0; i < 4; i++) pad[i] = (byte) (((padSrc[i] | (padSrc[i] << 8)) >> shift) & 0xFF);
            byte[] data = concat(query, body, le32(ts), pad, hex("00000000000001a0"));
            List<Integer> di = new ArrayList<>();
            for (int at = 0; at < data.length; at += 4) di.add(i32(data, at));
            for (int i = 0; i < 112; i++) {
                int x = di.get(i + 1), y = di.get(i + 14);
                di.add(di.get(i) + di.get(i + 9) + (rol(x, 14) ^ rol(x, 25) ^ (x >>> 3))
                        + (rol(y, 13) ^ rol(y, 15) ^ (y >>> 10)));
            }
            int[] initialRaw = {0x7aba4fc8, 0x67166507, 0x6403fa00, 0x340f512f, 984304912,
                    (int) 3005047866L, (int) 2874125293L, (int) 2152413264L};
            int[] initial = new int[8];
            for (int i = 0; i < 8; i++) initial[i] = ror(initialRaw[i], count);
            int[][] chosenAll = {
                    {101, 5, 7, 6, 3, 2, 1, 0, 5, 4, 3},
                    {96, 0, 6, 7, 5, 3, 2, 1, 5, 4, 4},
                    {96, 7, 6, 2, 1, 4, 0, 5, 4, 3, 5},
                    {99, 3, 6, 2, 4, 5, 1, 0, 0, 7, 6},
                    {96, 0, 5, 6, 7, 3, 1, 2, 5, 4, 4},
                    {100, 2, 0, 3, 5, 4, 6, 7, 2, 1, 5}};
            int[] chosen = chosenAll[index];
            List<Integer> d = new ArrayList<>();
            for (int v : initial) d.add(v);
            for (int i = 0; i < chosen[0]; i++) {
                int base = ivV1 + i;
                int n1 = ((d.get(chosen[3]) ^ d.get(chosen[4])) & d.get(chosen[1])) ^ d.get(chosen[3]);
                int n2 = rol(d.get(chosen[1]), 26) ^ rol(d.get(chosen[1]), 21) ^ rol(d.get(chosen[1]), 7);
                int n4 = di.get(base & 127) + n1 + n2 + tt[base & 63] + d.get(chosen[5]);
                int n5 = rol(d.get(chosen[2]), 30) ^ rol(d.get(chosen[2]), 19) ^ rol(d.get(chosen[2]), 10);
                int n6 = (d.get(chosen[2]) & d.get(chosen[6]))
                        | ((d.get(chosen[2]) | d.get(chosen[6])) & d.get(chosen[7]));
                int old = d.get(chosen[9]);
                d.add(0, d.remove(7));
                d.set(chosen[10], n5 + n6 + n4);
                d.set(chosen[8], old + n4);
            }
            byte[] ret = new byte[0];
            for (int i = 0; i < 8; i++) ret = concat(ret, be32(d.get(i) + initial[i]));
            byte[] folded = xor(Arrays.copyOfRange(ret, 0, 16), Arrays.copyOfRange(ret, 16, 32));
            return concat(folded, le32(sumMd5(folded)));
        }

        private String gorgon(String query, byte[] body, int ts, int random) {
            byte[] input = concat(
                    Arrays.copyOfRange(md5(query.getBytes(StandardCharsets.UTF_8)), 0, 4),
                    body != null ? Arrays.copyOfRange(md5(body), 0, 4) : new byte[4],
                    new byte[4], le32(67503104), be32(ts));
            int[] key = {0x4a, 0x40, 0x16, (random >>> 8) & 255, 0x47, 0x6c, 0x01, random & 255};
            int[] s = new int[256];
            for (int i = 0; i < 256; i++) s[i] = i;
            int j = 0;
            for (int i = 0; i <= 255; i++) {
                j = (j + s[i] + key[i % 8]) & 255;
                s[i] = s[j];
            }
            j = 0;
            byte[] out = new byte[input.length];
            for (int n = 0; n < input.length; n++) {
                int i = n + 1;
                j += s[i];
                int y = s[j & 255];
                s[i] = y;
                out[n] = (byte) (u(input[n]) ^ s[(y + y) & 255]);
            }
            for (int i = 0; i < out.length; i++) {
                int value = ((u(out[i]) >> 4) | (u(out[i]) << 4)) & 255;
                int next = u(out[i + 1 < out.length ? i + 1 : 0]);
                int reversed = Integer.reverse((next ^ value) & 255) >>> 24;
                out[i] = (byte) (~(reversed ^ 20));
            }
            return toHex(concat(hex("8404"),
                    new byte[]{(byte) random, (byte) (random >>> 8), 0x40, 0x01}, out));
        }

        private byte[] deviceProto() {
            return proto(
                    f(1, 1L), f(2, 2L), f(3, "8662"), f(4, DEVICE.get("device_id")),
                    f(5, "Ai6svO3PyrwDOUSmO6ZcResxu"), f(6, "!noperm!"),
                    f(7, -888888L), f(8, -888888L), f(9, 3L), f(10, -888888L),
                    f(11, "!notset!"), f(12, "Asia/Shanghai,8"), f(13, "zh_CN"), f(14, 4L),
                    f(16, 255.24993896484375), f(17, 35.58599090576172), f(18, 3.467449188232422),
                    f(19, 3.467449188232422), f(20, 255.1754913330078), f(21, 42.17544174194336),
                    f(22, "16"), f(23, 41L), f(24, 36L),
                    f(25, 1728388016635L), f(26, 1728388016635L), f(27, 1728388016635L), f(28, 1728388016637L),
                    f(29, -1L), f(30, "25053RT47C"), f(31, "Redmi"), f(32, "25053RT47C"),
                    f(33, "25053RT47C"), f(34, "Xiaomi"), f(35, "Redmi"), f(36, "Redmi"), f(38, 31L));
        }

        private byte[] xmxor(byte[] data, byte[] key) {
            int[] encoded = new int[data.length];
            for (int i = 0; i < data.length; i++) {
                int at = (i * 4) & 28;
                int d0 = u(key[at]), d1 = u(key[at + 1]), v = u(data[i]);
                int d2 = (((v << 4) | (v >>> 4)) & 255) + d0;
                d2 = (~d2) ^ d1;
                d2 = (((d2 & 255) << 3) | ((d2 & 255) >>> 5)) & 255;
                d2 = (d2 + d1) & 255;
                d2 = (d2 ^ d0) & 255;
                encoded[data.length - i - 1] = ~d2 & 255;
            }
            int last = encoded[encoded.length - 1] ^ encoded[encoded.length - 2];
            int first = encoded[0];
            encoded[0] = (~last + first) & 255;
            encoded[1] = ((encoded[0] ^ encoded[encoded.length - 1] ^ 254) + encoded[1]) & 255;
            encoded[2] = (encoded[2] + ((last - first) ^ (((encoded[1] << 3) | (encoded[1] >>> 5)) & 255) ^ 2)) & 255;
            for (int i = 0; i < encoded.length - 4; i++) {
                int temp = (((encoded[i + 2] << 3) | (encoded[i + 2] >>> 5)) & 255) ^ encoded[i + 1] ^ (i + 3);
                encoded[i + 3] = (~temp + encoded[i + 3]) & 255;
            }
            encoded[encoded.length - 1] = encoded[encoded.length - 1] ^ encoded[encoded.length - 2];
            int sum = 0;
            for (int i = 1; i < encoded.length; i++) sum += encoded[i];
            encoded[0] = ((encoded[0] ^ encoded[1]) + sum) & 255;
            byte[] out = new byte[encoded.length];
            for (int i = 0; i < encoded.length; i++) out[i] = (byte) encoded[i];
            return out;
        }

        private String medusa(String url, byte[] body, int ts) {
            byte[] bodyMd5 = body != null ? md5(body) : new byte[16];
            String q = url.substring(url.indexOf('?') + 1);
            byte[] query = q.getBytes(StandardCharsets.UTF_8);
            byte[] querySm3 = sm3(query);
            byte[] queryBodyTs = hashF13(querySm3, bodyMd5, ts);
            byte[] nested = proto(f(1, 111L), f(2, 10L), f(3, 694367L), f(5, 586952199L));
            long messageRand = rand() & 0xFFFFFFFFL;
            int envLaunch = (int) (Math.random() * 21) + 100;
            int envPid = (int) (Math.random() * 2000) + 10001;
            String version = DEVICE.get("version_name");
            byte[] env = proto(
                    f(1, (long) envLaunch), f(2, 146331399L), f(3, 146331396L), f(5, 7L),
                    f(6, "v04.06.04.03-bugfix"), f(7, (long) envPid), f(12, deviceProto()),
                    f(13, proto(f(1, System.currentTimeMillis() / 1000), f(2, -2L), f(4, 200L))),
                    f(14, version));
            byte[] queryHash = sm3(concat(query, bodyMd5, "none".getBytes(StandardCharsets.UTF_8)));
            byte[] message = proto(
                    f(1, hex("f7e85ffad7d7dc3bd62ac87057cf6118")), f(2, 3L), f(3, messageRand),
                    f(4, "8662"), f(5, DEVICE.get("device_id")), f(6, "1588093228"), f(7, version),
                    f(8, "v04.06.04-ml-android"), f(9, 67503104L), f(10, hex("4001000000000000")),
                    f(12, (long) ts), f(13, queryBodyTs),
                    f(14, Arrays.copyOfRange(querySm3, 0, 6)), f(15, nested),
                    f(16, "AXYQOS6n2m60x1fVZHIrH3iol"), f(17, (long) ts), f(19, queryHash),
                    f(20, "none"), f(21, 312L), f(23, env),
                    f(24, "{\"cmr\":16777216,\"cmr2\":16777216,\"un_h\":1879194040,\"vpn\":0,\"kd\":0,\"fkd\":3672518972,\"pd\":-1872573247,\"dyn\":\"\",\"do\":0,\"tk\":true}"));
            int r = rand();
            byte[] signKey = hex("8ebdfa3806ecc5cee79423e6029ed82540bc2218bb7eaef71cb691f7aa8aa2f5");
            byte[] hash = sm3(concat(signKey, le32(r), signKey));
            int d1 = (r >>> 16) & 255;
            byte[] seed = le32(~((((d1 << 11) | (r >>> 24)) ^ (d1 >> 5) ^ d1)));
            byte[] transformed = reverse(concat(hex("4001000000000000"), xmxor(message, hash)));
            for (int i = 0; i < transformed.length; i++)
                transformed[i] = (byte) (u(transformed[i]) ^ u(seed[(~i) & 3]));
            int check = ((u(querySm3[0]) & 63) << 14) | 0x18000001 | ((u(queryBodyTs[0]) & 63) << 8);
            byte[] packed = concat(new byte[]{0x35}, le32(rand()), le32(check), transformed,
                    new byte[]{(byte) (r >>> 16), (byte) (r >>> 24)});
            byte[] encrypted = new AesV3(hex("f1593376766ea98d34f31b057a9d5be4"), ts)
                    .encrypt(packed, hex("1fe109a4125283f418de9e051a969e12"));
            byte[] versionBytes = hex("03000000f7e85ffad7d7dc3bd62ac87057cf6118");
            byte[] prefix = new byte[0];
            for (int i = 0; i < 20; i += 4) prefix = concat(prefix, le32(i32le(versionBytes, i) ^ ts));
            return b64e(concat(prefix, new byte[]{(byte) r, (byte) (r >>> 8), 0, 1}, encrypted));
        }

        private String helios(int ts) {
            int random = rand();
            byte[] ascii = toHex(md5(concat(le32(random), "8662".getBytes(StandardCharsets.UTF_8))))
                    .getBytes(StandardCharsets.US_ASCII);
            List<Long> words = new ArrayList<>();
            for (int i = 0; i < 4; i++) words.add(i64le(ascii, i * 8));
            List<Long> table = new ArrayList<>();
            table.add(words.get(0));
            long b0 = words.remove(0);
            long b8 = words.remove(0);
            for (int i = 0; i < 34; i++) {
                long x8 = (Long.rotateRight(b8, 8) + b0) ^ (long) i;
                words.add(x8);
                x8 = x8 ^ Long.rotateRight(b0, 61);
                table.add(x8);
                b0 = x8;
                b8 = words.remove(0);
            }
            byte[] text = (ts + "-1588093228-8662").getBytes(StandardCharsets.UTF_8);
            int padding = 16 - text.length % 16;
            byte[] data = new byte[text.length + padding];
            System.arraycopy(text, 0, data, 0, text.length);
            for (int i = text.length; i < data.length; i++) data[i] = (byte) padding;
            byte[] output = le32(random);
            for (int at = 0; at < data.length; at += 16) {
                long a = i64le(data, at);
                long b = i64le(data, at + 8);
                for (int i = 0; i < 34; i++) {
                    b = table.get(i) ^ (a + Long.rotateRight(b, 8));
                    a = b ^ Long.rotateRight(a, 61);
                }
                output = concat(output, le64(a), le64(b));
            }
            return b64e(output);
        }

        SignedRequest sign(String base, Map<String, String> values, byte[] body) {
            long now = System.currentTimeMillis();
            int ts = (int) (now / 1000);
            for (int offset = 0; offset <= 127; offset++) {
                long ticket = now + offset;
                LinkedHashMap<String, String> vals = new LinkedHashMap<>(values);
                vals.put("ts", String.valueOf(ts));
                vals.put("_rticket", String.valueOf(ticket));
                String query = encode(vals);
                if (branch(query, body, ts) == 0) {
                    String url = base + "?" + query;
                    int random = (int) (Math.random() * 65536);
                    LinkedHashMap<String, String> headers = new LinkedHashMap<>();
                    headers.put("User-Agent", body != null ? VIDEO_UA : APP_UA);
                    headers.put("Accept", "application/json; charset=utf-8,application/x-protobuf");
                    headers.put("Accept-Language", "zh-CN,zh;q=0.9");
                    headers.put("x-ss-req-ticket", String.valueOf(ticket));
                    headers.put("x-tt-request-tag", "t=0;n=0");
                    headers.put("sdk-version", "2");
                    headers.put("passport-sdk-version", "50561");
                    headers.put("x-xs-from-web", "0");
                    headers.put("x-khronos", String.valueOf(ts));
                    headers.put("x-ladon", b64e(be32(ts)));
                    headers.put("x-argus", b64e(le32(ts)));
                    headers.put("x-gorgon", gorgon(query, body, ts, random));
                    headers.put("x-helios", helios(ts));
                    headers.put("x-medusa", medusa(url, body, ts));
                    headers.put("x-tt-dt", "");
                    if (body != null) {
                        headers.put("Content-Type", "application/json; charset=UTF-8");
                        headers.put("x-vc-bdturing-sdk-version", "3.7.2.cn");
                        headers.put("x-ss-stub", toHex(md5(body)).toUpperCase());
                    }
                    return new SignedRequest(url, headers, body);
                }
            }
            throw new IllegalStateException("无法生成请求签名");
        }

        static String encode(Map<String, String> values) {
            StringBuilder sb = new StringBuilder();
            boolean first = true;
            for (Map.Entry<String, String> e : values.entrySet()) {
                if (!first) sb.append('&');
                first = false;
                sb.append(encode(e.getKey())).append('=').append(encode(e.getValue()));
            }
            return sb.toString();
        }

        static String encode(String value) {
            try {
                return java.net.URLEncoder.encode(value, "UTF-8")
                        .replace("+", "%20").replace("%7E", "~");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }


    // ═══════════════════ MediaCrypto（URL解密部分移植）═══════════════════

    /** spade_a 推导流解密密钥（加密流需要，直链流返回null） */
    static byte[] deriveKey(String value) {
        byte[] raw = b64d(value);
        if (raw.length < 3) throw new IllegalArgumentException("内容密钥格式异常");
        int length = Math.min(raw.length - (u(raw[0]) ^ u(raw[1]) ^ u(raw[2])) + 47, raw.length - 1);
        if (length < 33) throw new IllegalArgumentException("内容密钥长度异常");
        byte[] work = Arrays.copyOfRange(raw, 1, 1 + length);
        int a = 85, b = 246;
        for (int i = 0; i < work.length; i++) {
            int old = u(work[i]);
            int previous = (i & 1) != 0 ? a : b;
            if ((i & 1) != 0) a = old;
            else b = old;
            work[i] = (byte) (-21 - Integer.bitCount(i) + (previous ^ old));
        }
        byte[] key = hex(new String(Arrays.copyOfRange(work, 1, 33), StandardCharsets.US_ASCII));
        if (key.length != 16) throw new IllegalStateException("deriveKey 长度异常");
        return key;
    }

    /** key_seed 解密被加密的 main_url */
    static String decryptUrl(String value, byte[] seed) {
        byte[] raw = b64d(value);
        if (raw.length < 20 || u(raw[0]) != 0xa8 || u(raw[2]) != 1 || u(raw[3]) != 0)
            throw new IllegalArgumentException("播放地址密文格式异常");
        byte[] constants = hex("4dd4c2e6b83162090e52b3c7a6733ba41cb2462b829ab58a196b39db57177524f49baf7f08e8d68d26a72e37c1a95a2f1f05a51892aef2949732b62a38aadd58");
        byte[] h = sha512(concat(sha512(seed), constants));
        int encLen = ((raw.length - 4) / 16) * 16;
        byte[] bytes = aesCbcDecrypt(Arrays.copyOfRange(h, 0, 16), Arrays.copyOfRange(h, 16, 32),
                Arrays.copyOfRange(raw, 4, 4 + encLen));
        int end = bytes.length;
        int padding = u(bytes[bytes.length - 1]);
        if (padding >= 1 && padding <= 16 && padding <= end) end -= padding;
        while (end > 0 && u(bytes[end - 1]) == 0) end--;
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    // ═══════════════════ HTTP（零依赖 HttpURLConnection）═══════════════════

    /** org.json 构造包装：JSONException 统一转 IOException（简化集成） */
    private static JSONObject jsonObj(String s) throws IOException {
        try {
            return new JSONObject(s);
        } catch (org.json.JSONException e) {
            throw new IOException("JSON解析失败: " + e.getMessage());
        }
    }

    static String httpText(String url, Map<String, String> headers, byte[] body) throws IOException {
        // v2.1.28：真机搜索实测偶发空 body（"JSON解析失败: End of input at character 0"）——
        // 空响应重发一次再放弃（字节系边缘节点偶发空回包）
        String resp = httpTextOnce(url, headers, body);
        if (resp == null || resp.trim().isEmpty()) {
            try { Thread.sleep(300); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            resp = httpTextOnce(url, headers, body);
        }
        return resp;
    }

    /** v2.1.28：单次请求（gzip 透明解压——N3urda 用 OkHttp 自动处理，HttpURLConnection 必须手动） */
    private static String httpTextOnce(String url, Map<String, String> headers, byte[] body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            if (headers != null)
                for (Map.Entry<String, String> e : headers.entrySet())
                    conn.setRequestProperty(e.getKey(), e.getValue());
            if (body != null) {
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.getOutputStream().write(body);
                conn.getOutputStream().flush();
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            // gzip 响应解压（服务器强制 gzip 时 HttpURLConnection 不会自动解）
            if (is != null && "gzip".equalsIgnoreCase(conn.getContentEncoding()))
                is = new java.util.zip.GZIPInputStream(is);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while (is != null && (n = is.read(buf)) > 0) bos.write(buf, 0, n);
            if (is != null) is.close();
            if (code < 200 || code >= 400)
                throw new IOException("HTTP " + code + " " + bos.toString("UTF-8"));
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    static String cleanUrl(String s) {
        return s.replace("\\/", "/").replace("\\u002F", "/")
                .replace("\\u0026", "&").replace("&amp;", "&");
    }

    private static int qualityNumber(String value) {
        Matcher m = Pattern.compile("2160|1440|1080|720|576|540|480|360").matcher(value);
        if (m.find()) return Integer.parseInt(m.group());
        if ("1920".equals(value)) return 1080;
        if ("1280".equals(value)) return 720;
        if ("1024".equals(value)) return 576;
        if ("854".equals(value)) return 480;
        if ("640".equals(value)) return 360;
        try { return Integer.parseInt(value); } catch (NumberFormatException e) { return 0; }
    }

    // ═══════════════════ 结果 ═══════════════════

    /** 取流结果 */
    public static class StreamResult {
        /** 可直接交给播放器的 MP4 直链 */
        public final String url;
        /** 清晰度标签（如"1080P"） */
        public final String quality;
        /** 流解密密钥（spade_a 存在时非空；直链流为 null） */
        public final byte[] streamDecryptKey;

        StreamResult(String url, String quality, byte[] streamDecryptKey) {
            this.url = url;
            this.quality = quality;
            this.streamDecryptKey = streamDecryptKey;
        }
    }

    // ═══════════════════ 入口：取某集的播放直链 ═══════════════════

    /**
     * 取某集的播放地址（全集有效，不依赖 SSR 渲染范围）。
     *
     * @param vid 分集ID（从详情页 _ROUTER_DATA.vid_list 获取，HongguoApi 已有此能力）
     * @return StreamResult，url 可直接 setUrl 播放
     */
    public static StreamResult resolve(String vid) throws IOException {
        return resolve(vid, DEFAULT_MAX_QUALITY);
    }

    public static StreamResult resolve(String vid, int maxQuality) throws IOException {
        if (vid == null || !vid.matches("\\d{1,30}"))
            throw new IllegalArgumentException("vid 格式异常: " + vid);

        // v2.1.71 主通道：老版单集接口 video_model/v1（10-13 风控后 multi 全拒 110001，
        // 唯独这条老接口漏网；全集有效，含超出网页免费额度的集数）
        try {
            return resolveViaVideoModel(vid, maxQuality);
        } catch (Throwable t) {
            // 新通道失败（接口被封/个别剧无流）→ 落老通道 multi_video_model（当前被风控会抛错），
            // 再由上层落官网免费集 → WebView 兜底，链路完整
        }

        // 1. 构建请求体（老通道）
        String payload = "{\"biz_param\":{\"detail_page_version\":0,\"device_level\":3,"
                + "\"disable_digg_stat\":false,\"need_all_video_definition\":true,"
                + "\"need_mp4_align\":false,\"use_os_player\":false,\"use_server_dns\":false,"
                + "\"video_platform\":1024},\"mixed_video_id_map\":{\"1004\":[\"" + vid + "\"]}}";
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);

        // 2. 签名（字节系全套签名头）
        Signer signer = new Signer();
        Signer.SignedRequest signed = signer.sign(STREAM_API, DEVICE, body);

        // 3. 调 API
        String resp = httpText(signed.url, signed.headers, signed.body);
        JSONObject root = jsonObj(resp);
        int code = root.optInt("Code", root.optInt("code", 0));
        if (code != 0) throw new IOException("播放接口暂不可用 code=" + code + " resp=" + trunc(resp));

        // 4. 解析 video_model.fallback_api
        JSONObject map = root.optJSONObject("data");
        if (map == null) throw new IOException("播放信息为空");
        JSONObject entry = map.optJSONObject(vid);
        if (entry == null) {
            Iterator<String> it = map.keys();
            while (it.hasNext()) {
                JSONObject cand = map.optJSONObject(it.next());
                if (cand != null) { entry = cand; break; }
            }
        }
        if (entry == null) throw new IOException("播放信息为空");
        JSONObject model = entry.optJSONObject("video_model");
        if (model == null) model = jsonObj(entry.optString("video_model"));
        Object raw = model.opt("fallback_api");
        String fallback;
        if (raw instanceof JSONObject) fallback = ((JSONObject) raw).optString("fallback_api").trim();
        else if (raw instanceof JSONArray) fallback = ((JSONArray) raw).optString(0);
        else {
            fallback = raw == null ? "" : raw.toString();
            try {
                fallback = new JSONObject(fallback).optString("fallback_api").trim();
            } catch (Throwable ignored) {
            }
        }
        if (!fallback.startsWith("https://") && !fallback.startsWith("http://"))
            throw new IOException("播放地址格式异常: " + trunc(fallback));

        // 5. 拉 fallback → video_info → video_list
        LinkedHashMap<String, String> fbHeaders = new LinkedHashMap<>();
        fbHeaders.put("User-Agent", VIDEO_UA);
        fbHeaders.put("Accept", "application/json");
        String fbBody = httpText(fallback, fbHeaders, null);
        JSONObject info = jsonObj(fbBody).optJSONObject("video_info");
        if (info == null) throw new IOException("没有播放资源");
        JSONObject infoData = info.optJSONObject("data");
        if (infoData == null) throw new IOException("没有播放资源");
        JSONObject videoList = infoData.optJSONObject("video_list");
        if (videoList == null) throw new IOException("没有可用清晰度");

        // 6. 选清晰度（排除 bytevc2/bvc2 —— Android MP4 解码器不兼容）
        //    优先选非加密流（spade_a 为空）：可直接交给普通播放器
        //    全部加密时才退回加密流（需要解密代理才能播）
        List<Integer> qualities = new ArrayList<>();
        List<JSONObject> items = new ArrayList<>();
        List<Boolean> encrypted = new ArrayList<>();
        Iterator<String> keys = videoList.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            JSONObject o = videoList.optJSONObject(k);
            if (o == null) continue;
            String mainUrl = o.optString("main_url", "").trim();
            String codec = o.optString("codec_type", "").trim().toLowerCase();
            if (mainUrl.isEmpty() || codec.contains("bytevc2") || codec.contains("bvc2")) continue;
            String qDesc = o.optString("quality_desc", "").trim();
            if (qDesc.isEmpty()) qDesc = o.optString("height", "").trim();
            if (qDesc.isEmpty()) qDesc = o.optString("vheight", "").trim();
            if (qDesc.isEmpty()) qDesc = o.optString("quality", "").trim();
            if (qDesc.isEmpty()) qDesc = k;
            qualities.add(qualityNumber(qDesc));
            items.add(o);
            encrypted.add(!o.optString("spade_a", "").trim().isEmpty());
        }
        if (items.isEmpty()) throw new IOException("没有电视可播放的清晰度");
        // 排序：非加密优先，其次清晰度降序
        Integer[] idx = new Integer[items.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, new java.util.Comparator<Integer>() {
            @Override
            public int compare(Integer x, Integer y) {
                if (encrypted.get(x) != encrypted.get(y))
                    return Boolean.compare(encrypted.get(x), encrypted.get(y));
                return Integer.compare(qualities.get(y), qualities.get(x));
            }
        });
        // 先在 ≤maxQuality 且非加密里选最高；没有非加密的再在 ≤maxQuality 里选最高；还不行选兼容
        int sel = idx[0];
        for (int i : idx)
            if (!encrypted.get(i) && qualities.get(i) <= maxQuality) { sel = i; break; }
        if (encrypted.get(sel)) {
            for (int i : idx) if (qualities.get(i) <= maxQuality) { sel = i; break; }
        }
        JSONObject item = items.get(sel);
        int selQ = qualities.get(sel);

        // 7. 取 main_url + key_seed 解密
        String url = cleanUrl(item.optString("main_url", "").trim());
        String seedStr = infoData.optString("key_seed", "").trim();
        if (!seedStr.isEmpty()) url = decryptUrl(url, b64d(seedStr));
        if (!url.startsWith("https://") && !url.startsWith("http://"))
            throw new IOException("播放地址无效");

        // 8. spade_a 流密钥
        String spadeA = item.optString("spade_a", "").trim();
        byte[] streamKey = spadeA.isEmpty() ? null : deriveKey(spadeA);

        String quality = selQ > 0
                ? selQ + "P" + (selQ > maxQuality ? "（兼容资源）" : "")
                : "自动";
        return new StreamResult(url, quality, streamKey);
    }

    private static String trunc(String s) {
        if (s == null) return "";
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }

    // ═══════════════════ v2.1.71 主通道：老版单集接口 video_model/v1 ═══════════════════

    /**
     * 老版单集播放接口（短剧之家TV v2.0.5 同款，2026-10-13 风控后唯一存活的取流路径）。
     * PC + 非凡短剧 v1.0.2 手机真机双重实测：515集长剧第12/39/515集（额度外）均 code=0
     * 出流；多部剧交叉验证通过。
     *
     * 与老通道差异：
     *  - 请求体 {"video_id":vid,"biz_param":{need_all_video_definition,device_level,use_os_player}}
     *  - 响应 data.video_model 是 JSON 字符串（解开再取 video_list 数组）
     *  - main_url 为明文直链（无 key_seed URL 解密步骤）
     *  - 流内容全部 CENC-AES-CTR 加密，密钥在 encrypt_info.spade_a（老结构是顶层 spade_a）
     *  - gear_des_key "0:MP4|1:encrypt|2:codec|4:分辨率"：360~720p 档是 bytevc2(VVC)
     *    Android MP4 抽取器解不了，1080p 档 hvc1(HEVC) 电视盒子普遍可硬解 → 沿用排除+选流策略
     */
    private static StreamResult resolveViaVideoModel(String vid, int maxQuality) throws IOException {
        // 1. 请求体（biz_param 带上才能拿全部清晰度档，实测5流含1080p）
        String payload = "{\"video_id\":\"" + vid + "\",\"biz_param\":"
                + "{\"need_all_video_definition\":true,\"device_level\":3,"
                + "\"use_os_player\":false}}";
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);

        // 2. 签名 + 调接口
        Signer signer = new Signer();
        Signer.SignedRequest signed = signer.sign(VIDEO_MODEL_API, DEVICE, body);
        String resp = httpText(signed.url, signed.headers, signed.body);
        JSONObject root = jsonObj(resp);
        int code = root.optInt("Code", root.optInt("code", 0));
        if (code != 0)
            throw new IOException("video_model接口暂不可用 code=" + code + " resp=" + trunc(resp));

        // 3. data.video_model 是 JSON 字符串，解开取 video_list
        JSONObject data = root.optJSONObject("data");
        if (data == null) throw new IOException("播放信息为空");
        JSONObject model = data.optJSONObject("video_model");
        if (model == null) model = jsonObj(data.optString("video_model"));
        JSONArray list = model.optJSONArray("video_list");
        if (list == null || list.length() == 0) throw new IOException("没有可用清晰度");

        // 4. 收集可用流（排除 bytevc2/bvc2——Android MP4 抽取器不兼容）
        List<JSONObject> items = new ArrayList<>();
        List<Integer> qualities = new ArrayList<>();
        List<Boolean> encrypted = new ArrayList<>();
        List<String> spadeAs = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) continue;
            if (o.optString("main_url", "").trim().isEmpty()) continue;
            // 编码/分辨率从 gear_des_key 取（老字段 codec_type 兜底）
            String codec = o.optString("codec_type", "").trim().toLowerCase();
            String resTag = "";
            String gear = o.optString("gear_des_key", "");
            for (String seg : gear.split("\\|")) {
                if (seg.startsWith("2:") && codec.isEmpty()) codec = seg.substring(2).toLowerCase();
                else if (seg.startsWith("4:")) resTag = seg.substring(2);
            }
            if (codec.contains("bytevc2") || codec.contains("bvc2")) continue;
            // 流密钥：新结构 encrypt_info.spade_a（老结构顶层 spade_a 兼容）
            String spadeA = "";
            JSONObject enc = o.optJSONObject("encrypt_info");
            if (enc != null) spadeA = enc.optString("spade_a", "").trim();
            if (spadeA.isEmpty()) spadeA = o.optString("spade_a", "").trim();
            int q = qualityNumber(resTag);
            if (q == 0) q = qualityNumber(o.optString("quality_desc", "").trim());
            items.add(o);
            qualities.add(q);
            encrypted.add(!spadeA.isEmpty());
            spadeAs.add(spadeA);
        }
        if (items.isEmpty()) throw new IOException("没有电视可播放的清晰度");

        // 5. 选流：非加密优先，其次清晰度降序（与老通道同策略）
        Integer[] idx = new Integer[items.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, new java.util.Comparator<Integer>() {
            @Override
            public int compare(Integer x, Integer y) {
                if (encrypted.get(x) != encrypted.get(y))
                    return Boolean.compare(encrypted.get(x), encrypted.get(y));
                return Integer.compare(qualities.get(y), qualities.get(x));
            }
        });
        int sel = idx[0];
        for (int i : idx)
            if (!encrypted.get(i) && qualities.get(i) <= maxQuality) { sel = i; break; }
        if (encrypted.get(sel)) {
            for (int i : idx) if (qualities.get(i) <= maxQuality) { sel = i; break; }
        }

        // 6. main_url 此接口为明文直链（无需 key_seed 解密）
        String url = cleanUrl(items.get(sel).optString("main_url", "").trim());
        if (!url.startsWith("https://") && !url.startsWith("http://"))
            throw new IOException("播放地址格式异常: " + trunc(url));
        String spadeA = spadeAs.get(sel);
        byte[] streamKey = spadeA.isEmpty() ? null : deriveKey(spadeA);
        int selQ = qualities.get(sel);
        String quality = selQ > 0
                ? selQ + "P" + (selQ > maxQuality ? "（兼容资源）" : "")
                : "自动";
        return new StreamResult(url, quality, streamKey);
    }

    // ═══════════════════ 搜索（v2.1.27，N3urda appSearch 同源签名 API）═══════════════════

    /** 红果 App 搜索接口（tab_type=11=短剧）；官网搜索已废（页面显示"下载App解锁"） */
    private static final String SEARCH_API =
            "https://api5-normal-sinfonlinea.fqnovel.com/reading/bookapi/search/tab/v";

    /**
     * 搜索短剧（v2.1.28 双通道，N3urda search() 同源完整链路）：
     *  ① 签名 App API（tab_type=11）——真机+PC 双实测对当前固定设备参数返回 200 空 body
     *    （N3urda 原版 Kotlin 直调同样空响应，非移植 bug），保留通道待风控解除；
     *  ② 官网 SSR 兜底——hongguoduanju.com/search/关键词 的 _ROUTER_DATA.search_page.searchList
     *    有真实数据（渲染层"下载App解锁"是误导，数据层是活的）。
     */
    public static List<HongguoApi.Drama> searchDramas(String keyword) throws IOException {
        List<HongguoApi.Drama> viaApi = null;
        try {
            viaApi = appSearchSigned(keyword);
            if (viaApi != null && !viaApi.isEmpty()) return viaApi;
        } catch (Throwable t) {
            // 签名通道失败不致命，落官网兜底
        }
        List<HongguoApi.Drama> viaWeb = HongguoApi.searchWebsite(keyword, 1);
        if (!viaWeb.isEmpty()) return viaWeb;
        if (viaApi != null && !viaApi.isEmpty()) return viaApi;
        throw new IOException("没有找到\"" + keyword + "\"相关短剧（签名API与官网搜索均无结果）");
    }

    /** 签名 App API 搜索通道（tab_type=11）——当前服务器对固定设备参数返回空 body */
    private static List<HongguoApi.Drama> appSearchSigned(String keyword) throws IOException {
        if (keyword == null || keyword.trim().isEmpty() || keyword.length() > 80)
            throw new IOException("搜索词为空或过长");
        LinkedHashMap<String, String> values = new LinkedHashMap<>(DEVICE);
        for (String k : new String[]{"version_code", "manifest_version_code",
                "update_version_code", "pv_player"})
            values.put(k, "72232");
        values.put("version_name", "7.2.2.32");
        values.put("query", keyword.trim());
        values.put("count", "20");
        values.put("offset", "0");
        values.put("tab_type", "11");
        values.put("bookshelf_search_plan", "4");
        values.put("use_correct", "true");
        values.put("user_is_login", "0");

        Signer signer = new Signer();
        Signer.SignedRequest signed = signer.sign(SEARCH_API, values, null);
        String resp = httpText(signed.url, signed.headers, null);
        JSONObject root = jsonObj(resp);
        if (root.optInt("code", -1) != 0)
            throw new IOException("搜索接口暂不可用 code=" + root.optInt("code", -1) + " resp=" + trunc(resp));
        JSONArray tabs = root.optJSONArray("search_tabs");
        if (tabs == null && root.optJSONObject("data") != null)
            tabs = root.optJSONObject("data").optJSONArray("search_tabs");
        if (tabs == null) throw new IOException("搜索格式异常");
        JSONObject tab = null;
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject t = tabs.optJSONObject(i);
            if (t != null && t.optInt("tab_type") == 11) { tab = t; break; }
        }
        if (tab == null) throw new IOException("短剧搜索暂不可用");

        List<HongguoApi.Drama> out = new ArrayList<>();
        JSONArray cells = tab.optJSONArray("data");
        if (cells == null) return out;
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < cells.length(); i++) {
            JSONObject cell = cells.optJSONObject(i);
            if (cell == null) continue;
            List<JSONObject> rows = new ArrayList<>();
            rows.add(cell);
            // lynx 卡片：真实数据嵌在 lynx_data.cell_data 里（N3urda 实测结构）
            String lynx = cell.optString("lynx_data", "");
            if (!lynx.isEmpty()) {
                try {
                    JSONArray inner = jsonObj(lynx).optJSONArray("cell_data");
                    if (inner != null)
                        for (int j = 0; j < inner.length(); j++) {
                            JSONObject c = inner.optJSONObject(j);
                            if (c != null) rows.add(c);
                        }
                } catch (Throwable ignored) {}
            }
            for (JSONObject row : rows) {
                JSONArray vd = row.optJSONArray("video_data");
                JSONObject video = (vd != null && vd.length() > 0) ? vd.optJSONObject(0) : null;
                if (video == null) continue;
                String id = video.optString("series_id", "").trim();
                if (id.isEmpty()) id = row.optString("book_id", "").trim();
                if (id.isEmpty()) id = row.optString("search_result_id", "").trim();
                if (id.isEmpty() || !seen.add(id)) continue;
                HongguoApi.Drama d = new HongguoApi.Drama();
                d.seriesId = id;
                // 标题：搜索高亮结构优先（带 <em> 标记的 text 字段），纯文本兜底
                JSONObject hl = row.optJSONObject("search_high_light");
                if (hl != null) {
                    JSONObject tl = hl.optJSONObject("title");
                    if (tl != null) d.title = tl.optString("text", "").trim();
                }
                if (d.title == null || d.title.trim().isEmpty())
                    d.title = video.optString("title", "").trim();
                if (d.title == null || d.title.trim().isEmpty())
                    d.title = row.optString("cell_name", "").trim();
                if (d.title == null || d.title.trim().isEmpty()) continue;
                d.cover = cleanUrl(video.optString("cover", "").trim());
                if (d.cover == null || d.cover.trim().isEmpty())
                    d.cover = cleanUrl(video.optString("cover_url", "").trim());
                int cnt = video.optInt("episode_cnt", 0);
                if (cnt > 0) d.episodeTotal = "全" + cnt + "集";
                d.tags = video.optString("sub_title", "").trim();
                out.add(d);
            }
        }
        return out;
    }


    // ═══════════════════ 与菲凡TV集成建议（不改主程序，仅供参考）═══════════════════
    //
    // 在 HongguoApi.fetchPlayUrl() 末尾（返回 null 前）加一层降级：
    //
    //   if (playUrl == null) {
    //       try {
    //           HongguoStreamResolver.StreamResult r = HongguoStreamResolver.resolve(episodeId);
    //           return r.url;  // 拿到直链直接给 MyVideoView 播放
    //       } catch (Throwable t) {
    //           App.trace("Hongguo.API降级失败: " + t.getMessage());
    //       }
    //   }
    //
    // 降级链：第1层 原HTML爬取（ep1~2 快）→ 第2层 本API方案（全集有效）→ 报错
}
