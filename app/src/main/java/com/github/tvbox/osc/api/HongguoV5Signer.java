package com.github.tvbox.osc.api;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 红果 V5 播放签名栈（v10205，2026-12-04 建）
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 背景：短剧之家 2026-12-02 停止维护并清空仓库（上游档案 §四 12-03 实锤），官方核
 *  4.6.67/4.6.69 陆续被字节封杀（resolve 静默挂起 10s 判死），换装路线走到头——
 *  v10205 自建 V5 取流签名，不再依赖任何 so。
 *
 * 协议（N3urda/hongguoTV GPL-3.0 Kotlin 实现移植，源 .temp/n3urda/，其源溯
 *  drpys 22261ad；SIGNING_V5.md 2026-12-03 最新定稿字段）：
 *  - 端点 POST https://reading.snssdk.com/novel/player/video_model/v1/
 *  - profile 74732（7.4.7.32）；body=flat gzip JSON（video_id/device_level=4/
 *    video_platform=1024/source=4）
 *  - 三签名头 x-khronos / x-helios / x-medusa（V5 只带这三个 + x-ss-stub）
 *  - medusa V5：信封 36 字段（field21=369、flags 全零——12-03 定稿，旧值 200/0B）
 *  - F13 哈希 mobileV5 分支：seed 0x9d4a97c2、96 轮、state 选择 (1,3,4,0,6,5,2,0,7,7)、
 *    终Checksum 置 bit5
 *  - ticket 搜索：_rticket 0..1023 找 hash 分支 12（mobileV5 branch 语义）
 *  - AesV3(v5)：packed 载荷位打包加密（xmxor 变换 + sbox/密钥表）
 *  - SM3 复用 HongguoStreamResolver.sm3（纯 Java，bitLen long 坑已修）
 *
 * License 注记：本文件为 GPL-3.0 派生实现（N3urda 核心算法逐行 Java 化）。
 *  菲凡聚合为自用构建不分发；如未来外发，本模块需按 GPL-3.0 处理。
 */
final class HongguoV5Signer {

    private HongguoV5Signer() {
    }

    // ═══════════════════ V5 wire 常量（SIGNING_V5.md / V5Constants.kt） ═══════════════════

    private static final byte[] V5_MAGIC = unhex("2d4b4fca49750d433fb5ae2c226dcc56");
    private static final String V5_LICENSE = "646637794";
    /** 7.4.7.32 实网请求用 369（zigzag 738）；312 会被 200/0B 拒（issue #179 A/B 实锤） */
    private static final int V5_FIELD21 = 369;
    private static final byte[] V5_SIGN_KEY = unhex(
            "b23c2a470a20d105dc3f8c4438f8272ed46d6c89ffdcdedd5108698d26e9489d");
    /** AesV3 v5 sbox（2048B） */
    private static final int[] V5_SBOX = unbox(unhex(
            "53290fe9e51f316f90f74a7e034d367784ab49237cd0135cdc632c322fd3be0e2624a417ecd9151a7ff64f60730a87f9445ec6ada2f865d22b696c4188f24c0d" +
            "f37b75510b939f6bc2fe6883e68bc8c722181ba0bdb08c9871b50c9a16b46eea8eed20ba4b8a14e0fcf1468dbbef05a93e5a9d7dcf06898635c1fd99f5de287a" +
            "80c594daaab19b6279fbd75070cb52eb2555c456e39e7839853874e2f0013ac0b64742d8ca10e4b79c955de8b843ce4ed464a6a72ed508091c92e7b3eedd1e1d" +
            "d12afac321618fa3d65f9167c982f43d66a53c6a1997585b346dbf9672ff37cdbc073b2dae11453304df00815476b2a13fccdb30b957a8acafe1274002485912" +
            "38922563e36406d37a24100b7902a028044e218453c2a399199c9d13dc40c55ba67e502273850ebdc1a2e2188b8f2d9e3cb909b8c46a2a9f4a6dd93007eafa65" +
            "b7b3a881aa908cc74f0ad76bbbb58617c37012ca05a469fd44e62eecf1e4272ce860c0ae5eadf99b20d8f0234174006f3f110d7657d01645d4eff8f71471cbfe" +
            "1cb2f52648727bf3c9de55153e031b4d61757db63dbf7782eeafe9018a8891362fb14759ac32bab03b349aeb5a377c5156be4c8dfbe13a684bda39cf836697c8" +
            "94545fe0f2491acea9fc6252f4ff1e0fe72bd2df6e67a7f635e5bcc6d1a5dd951d89960887a18eb40c785cdb1f80ed42299333ab98cdd67f316cd54346585dcc" +
            "d759fb722789b08807cc0fda293f7e5e1819bb0353517020b31d3d00374952bea2c421e862040a9ec892a05b266b7a0d0cc316f483b81af39715657ffe32ad8d" +
            "e0c13077646035236ee5363e5f900e9a7cf850a81cd9960b6df73317226f99eaa6fff15cec34acb98246639b918ab2851466a7cdfc4ad1b52c2ae95a58d3734e" +
            "47ddd5b7560193f644ef9c408b7dee39b4d6aabf4de761e3252d4c7ba3843187745d55e6a5db05d42b45caed43c0c5d0b64bfa9d94a4a9d8f2f0e1a108dcfd28" +
            "8fd2bc1fc7bd675412138169cb09249875ba3b68cfb11180afae104fc9789571c6dfce02413886796ae21e3c488cc21b9f423a066c2eabf98e2fdeeb5776e4f5" +
            "d09a515ba58cbbab3e37b09fd4f6d9244df80512e84cd7956be301cf64f1429d58577cc241f3a2c655144f81aaf95a4e108da894b38970561ae9002619fbbac9" +
            "1fa922ed202bfc62cb08e0de2a7f3631435f8b47c8a3c563b4db4071ce74c46da6fa696a9e282d1e825d663b93bfd56c48dce1884bb10fccea063929f746443f" +
            "d830a4232e53da21a1f2d1bdfebc3a02c10a1b8ad31d04fd616590d272ac737e98eb33af60528716bee78ec0ee8699031177277d9cff32542c67caf5f4459168" +
            "1335ae0e178f3409a7803db83892dde5b9b7f0c750e24aef077badd678a09b850b84ec1597e4963cb5e675df1c0d6fb618496ecd76c35c798325590c2fb27a5e"));
    /** hashF13 mobileV5 轮表（VendorConstants.hashTable 64 项，逐值照抄） */
    private static final int[] HASH_TABLE = new int[]{
            (int) 0xebb64fafL, 0x07aadcc2, (int) 0xcf3187bfL, (int) 0xe01138ffL,
            (int) 0x6d0bfcffL, (int) 0x5a30a3beL, (int) 0xb41ad638L, 0x34180eb8,
            (int) 0xf233eb6fL, (int) 0xb1a584ccL, (int) 0xccc30dc7L, 0x47d1db51,
            (int) 0xd55653deL, (int) 0x70a84fa1L, 0x57473c12, (int) 0xf76f0288L,
            0x2c077f0a, (int) 0xda0dcad0L, (int) 0xfbb86f6cL, (int) 0xfdc4cf00L,
            0x688a020d, (int) 0xe676c6a6L, (int) 0x8cd6338bL, 0x1a3c8d0e,
            (int) 0xcce8b06bL, 0x6ad0ed0b, (int) 0xa0522717L, (int) 0xdc71ac83L,
            0x2285db71, (int) 0xd5b4dda6L, 0x736f8650, 0x6560306c,
            (int) 0x617ce2a6L, (int) 0xe423417eL, 0x0a40e143, (int) 0x544e4032L,
            (int) 0x88dffb2aL, 0x716c1ae0, 0x4c467a88, 0x05b23bb3,
            (int) 0xe1d0b866L, (int) 0xbaa3dcb8L, (int) 0xae3374d3L, (int) 0xc3381a50L,
            0x1702f75b, (int) 0xfe6da368L, (int) 0xf0b4cf48L, (int) 0x4e0ffbb8L,
            0x72aad10d, 0x26c53a3d, (int) 0xf2bce0f6L, (int) 0xb4557581L,
            0x4a257fdd, (int) 0x8c3182a2L, (int) 0xab0b3b86L, (int) 0x3d5dfb14L,
            0x4f103634, (int) 0xd37b52d7L, 0x444eff16, (int) 0xeb0a33d1L,
            0x6ca86f6e, 0x00284ba7, 0x08387cfa, (int) 0x5fb37586L,
    };

    // ═══════════════════ 进程级随机身份（medusa 明文内嵌） ═══════════════════

    private static final SecureRandom SRNG = new SecureRandom();
    /** 进程 nonce：18B base64url（24 字符）；设备令牌 = 'A' + 前 24 字符（25 位）
     *  回归对拍时可注入固定值（N3urda SignerV5Test synthetic） */
    private static final String REAL_NONCE = base64UrlNoPad(randomBytes(18));
    private static final long REAL_STARTED = System.currentTimeMillis();
    // ── 测试注入（默认 null=生产随机；仅对拍 N3urda 向量用，线上无害）──
    static Double sTestRandom;   // 0.5
    static String sTestNonce;    // "synthetic"
    static Long sTestClock;      // 1800000000000（PROCESS_STARTED 与 clock() 共用）
    static byte[][] sDebugParts; // 对拍调试：[query, f13, message, hash]（null=关）

    private static String nonce() {
        return sTestNonce != null ? sTestNonce : REAL_NONCE;
    }

    private static String deviceToken() {
        if (sTestNonce != null) return makeDeviceToken(sTestNonce);
        return makeDeviceToken(REAL_NONCE);
    }

    private static long processStarted() {
        return sTestClock != null ? sTestClock : REAL_STARTED;
    }

    private static long clockNow() {
        return sTestClock != null ? sTestClock : System.currentTimeMillis();
    }

    private static final Random RNG = new Random();

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        SRNG.nextBytes(b);
        return b;
    }

    private static String makeDeviceToken(String nonce) {
        return "A" + (nonce + "AAAAAAAAAAAAAAAAAAAAAAAA").substring(0, 24);
    }

    private static int rand() {
        if (sTestRandom != null) {
            // Kotlin 语义：.toLong().toInt() 位截断（Java (int)double 是饱和转换，语义不同）
            return (int) (long) (sTestRandom * 4294967296.0);
        }
        return RNG.nextInt();
    }

    // ═══════════════════ 字节工具 ═══════════════════

    static byte[] unhex(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++)
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    private static int[] unbox(byte[] b) {
        int[] out = new int[b.length];
        for (int i = 0; i < b.length; i++) out[i] = b[i] & 0xFF;
        return out;
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte v : b) sb.append(String.format("%02x", v & 0xFF));
        return sb.toString();
    }

    static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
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

    static int i32(byte[] b, int at) {          // BE
        return ByteBuffer.wrap(b, at, 4).order(ByteOrder.BIG_ENDIAN).getInt();
    }

    static int i32le(byte[] b, int at) {
        return ByteBuffer.wrap(b, at, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    static long i64le(byte[] b, int at) {
        return ByteBuffer.wrap(b, at, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
    }

    static byte[] md5(byte[] data) {
        try {
            return MessageDigest.getInstance("MD5").digest(data);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static byte[] sha512(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-512").digest(data);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static byte[] xor(byte[] a, byte[] b) {
        byte[] out = new byte[a.length];
        for (int i = 0; i < a.length; i++)
            out[i] = (byte) ((a[i] & 0xFF) ^ (b[i % b.length] & 0xFF));
        return out;
    }

    private static int rol(int v, int n) { return Integer.rotateLeft(v, n); }
    private static int ror(int v, int n) { return Integer.rotateRight(v, n); }

    static String base64(byte[] b) {
        return java.util.Base64.getEncoder().encodeToString(b);
    }

    private static String base64UrlNoPad(byte[] b) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static byte[] decode64(String s) {
        String n = s.replace('-', '+').replace('_', '/');
        int pad = (4 - n.length() % 4) % 4;
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < pad; i++) sb.append('=');
        return java.util.Base64.getDecoder().decode(sb.toString());
    }

    private static byte[] reverse(byte[] a) {
        byte[] out = a.clone();
        for (int i = 0, j = out.length - 1; i < j; i++, j--) {
            byte t = out[i]; out[i] = out[j]; out[j] = t;
        }
        return out;
    }

    // ═══════════════════ protobuf 微型编码 ═══════════════════

    private static byte[] varint(long v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        while (v > 127) {
            o.write((int) ((v & 127) | 128));
            v >>>= 7;
        }
        o.write((int) v);
        return o.toByteArray();
    }

    private static final int T_STR = 0, T_SINT = 1, T_FLOAT = 2;

    private static final class F {
        final int tag;
        final Object value;
        final int type;

        F(int tag, Object value, int type) {
            this.tag = tag;
            this.value = value;
            this.type = type;
        }
    }

    private static F f(int tag, Object value) { return new F(tag, value, T_STR); }
    private static F fint(int tag, long value) { return new F(tag, value, T_SINT); }
    private static F ffloat(int tag, float value) { return new F(tag, value, T_FLOAT); }

    private static byte[] proto(F... fields) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (F fl : fields) {
            if (fl.type == T_SINT) {
                long n = (Long) fl.value;
                o.write(varint((long) fl.tag << 3), 0, varint((long) fl.tag << 3).length);
                long zz = n < 0 ? -n * 2 - 1 : n * 2;
                byte[] z = varint(zz);
                o.write(z, 0, z.length);
            } else if (fl.type == T_FLOAT) {
                byte[] head = varint(((long) fl.tag << 3) | 5);
                o.write(head, 0, head.length);
                byte[] body = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                        .putFloat((Float) fl.value).array();
                o.write(body, 0, body.length);
            } else {
                byte[] bytes = fl.value instanceof byte[] ? (byte[]) fl.value
                        : String.valueOf(fl.value).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (bytes.length > 0) {
                    byte[] head = varint(((long) fl.tag << 3) | 2);
                    o.write(head, 0, head.length);
                    byte[] len = varint(bytes.length);
                    o.write(len, 0, len.length);
                    o.write(bytes, 0, bytes.length);
                }
            }
        }
        return o.toByteArray();
    }

    // ═══════════════════ IV / 分支 / F13 ═══════════════════

    private static int getIv(int initial, int[] data) {
        int value = initial;
        for (int i = 0; i < data.length; i++) {
            if ((i & 1) == 0)
                value = (value >>> 4) ^ value ^ (value << 6) ^ data[i];
            else {
                value = ((value >>> 7) ^ value ^ (data[i] | (value << 12)));
                // Kotlin .inv() 作用于整个 Int
                value = ~value;
            }
        }
        return value;
    }

    private static int getIvBytes(int initial, byte[] data) {
        int[] arr = new int[data.length];
        for (int i = 0; i < data.length; i++) arr[i] = data[i] & 0xFF;
        return getIv(initial, arr);
    }

    private static int iv(int[] query, byte[] body, int ts) {
        int[] tsArr = new int[4];
        byte[] t = le32(ts);
        for (int i = 0; i < 4; i++) tsArr[i] = t[i] & 0xFF;
        return getIv(getIv(getIv(0x20230928, query), toInts(body)), tsArr);
    }

    private static int[] toInts(byte[] b) {
        int[] out = new int[b.length];
        for (int i = 0; i < b.length; i++) out[i] = b[i] & 0xFF;
        return out;
    }

    /** mobileV5 分支：iv&15==12 → 0（可签），否则 1。 */
    static int branch(String query, byte[] body, int ts) {
        int[] q = toInts(HongguoStreamResolver.sm3(query.getBytes(
                java.nio.charset.StandardCharsets.UTF_8)));
        int v = iv(q, body == null ? new byte[16] : md5(body), ts) & 15;
        return v == 12 ? 0 : 1;
    }

    private static int sumMd5(byte[] data) {
        int check = 0x20220420;
        for (int i = 0; i < 12; i++) {
            int temp = (check >>> ((i & 1) == 0 ? 3 : 5)) ^ check;
            if ((i & 1) == 0) check = (data[i] & 0xFF) ^ (check << 7);
            else {
                check = (data[i] & 0xFF) | (check << 11);
                check = ~check;
            }
            check = check ^ temp;
        }
        return (check | 4) ^ 0x1000000;
    }

    /** mobileV5 F13（调用前须保证 iv&15==12，由 ticket 搜索保证）。 */
    static byte[] hashF13(byte[] querySm3, byte[] bodyMd5, int ts) {
        int ivV1 = 0x9d4a97c2;
        int count = ivV1 + ts;
        int[] table = HASH_TABLE;
        int[] tt = new int[table.length];
        for (int i = 0; i < table.length; i++) tt[i] = ror(table[i], (count + 1) & 255);
        int shift = (count + 2) & 7;
        int[] padSeed = {0xfa, 0x45, 0x61, 0xd7};
        byte[] pad = new byte[4];
        for (int i = 0; i < 4; i++)
            pad[i] = (byte) (((padSeed[i] | (padSeed[i] << 8)) >> shift) & 0xFF);
        byte[] data = concat(concat(concat(querySm3, bodyMd5), le32(ts)),
                concat(pad, unhex("00000000000001a0")));
        int n = data.length / 4;
        int[] di = new int[n + 112];
        for (int i = 0; i < n; i++) di[i] = i32(data, i * 4);
        for (int i = 0; i < 112; i++) {
            int x = di[i + 1];
            int y = di[i + 14];
            di[n + i] = di[i] + di[i + 9] + (rol(x, 14) ^ rol(x, 25) ^ (x >>> 3))
                    + (rol(y, 13) ^ rol(y, 15) ^ (y >>> 10));
        }
        int[] initRaw = {0x7aba4fc8, 0x67166507, 0x6403fa00, 0x340f512f,
                984304912, (int) 3005047866L, (int) 2874125293L, (int) 2152413264L};
        int[] initial = new int[8];
        for (int i = 0; i < 8; i++) initial[i] = ror(initRaw[i], count);
        int[] chosen = {96, 1, 3, 4, 0, 6, 5, 2, 0, 7, 7};
        // d 状态恒 8 项（Kotlin MutableList：removeAt(7)+add(0,...) 不变大小）
        int[] d = initial.clone();
        for (int i = 0; i < chosen[0]; i++) {
            int base = ivV1 + i;
            int n1 = ((d[chosen[3]] ^ d[chosen[4]]) & d[chosen[1]]) ^ d[chosen[3]];
            int n2 = rol(d[chosen[1]], 26) ^ rol(d[chosen[1]], 21) ^ rol(d[chosen[1]], 7);
            int n4 = di[base & 127] + n1 + n2 + tt[base & 63] + d[chosen[5]];
            int n5 = rol(d[chosen[2]], 30) ^ rol(d[chosen[2]], 19) ^ rol(d[chosen[2]], 10);
            int n6 = (d[chosen[2]] & d[chosen[6]])
                    | ((d[chosen[2]] | d[chosen[6]]) & d[chosen[7]]);
            int old = d[chosen[9]];
            // d.add(0, d.removeAt(7))：末位挪到头部，其余右移（仍 8 项）
            int removed = d[7];
            int[] nd = new int[8];
            nd[0] = removed;
            System.arraycopy(d, 0, nd, 1, 7);
            d = nd;
            d[chosen[10]] = n5 + n6 + n4;
            d[chosen[8]] = old + n4;
        }
        byte[] ret = new byte[32];
        for (int i = 0; i < 8; i++)
            System.arraycopy(be32(d[i] + initial[i]), 0, ret, i * 4, 4);
        byte[] folded = xor(java.util.Arrays.copyOfRange(ret, 0, 16),
                java.util.Arrays.copyOfRange(ret, 16, 32));
        return concat(folded, le32(sumMd5(folded) | 0x20));
    }

    // ═══════════════════ gorgon / helios ═══════════════════

    static String gorgon(String query, byte[] body, int ts, int random) {
        byte[] input = concat(concat(concat(
                java.util.Arrays.copyOfRange(md5(query.getBytes(java.nio.charset.StandardCharsets.UTF_8)), 0, 4),
                body == null ? new byte[4] : java.util.Arrays.copyOfRange(md5(body), 0, 4)),
                new byte[4]), concat(le32(67503104), be32(ts)));
        int[] key = {0x4a, 0x40, 0x16, (random >> 8) & 255, 0x47, 0x6c, 1, random & 255};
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
            out[n] = (byte) ((input[n] & 0xFF) ^ s[(y + y) & 255]);
        }
        for (int i = 0; i < out.length; i++) {
            int value = (((out[i] & 0xFF) >> 4) | ((out[i] & 0xFF) << 4)) & 255;
            int next = out[i + 1 < out.length ? i + 1 : 0] & 0xFF;
            int reversed = Integer.reverse((next ^ value) & 255) >>> 24;
            out[i] = (byte) (~(reversed ^ 20) & 0xFF);
        }
        return hex(concat(concat(unhex("8404"),
                new byte[]{(byte) random, (byte) (random >> 8), 0x40, 1}), out));
    }

    static String helios(int ts) {
        int random = rand();
        String ascii = hex(md5(concat(le32(random), "8662".getBytes(
                java.nio.charset.StandardCharsets.UTF_8))));
        byte[] asciiBytes = ascii.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        long[] words = new long[4];
        for (int i = 0; i < 4; i++) words[i] = i64le(asciiBytes, i * 8);
        // helios 34 轮表（对齐 Kotlin words 队列语义）
        long[] table = heliosTable(words);
        String license = V5_LICENSE;
        byte[] text = (ts + "-" + license + "-8662").getBytes(
                java.nio.charset.StandardCharsets.UTF_8);
        int padding = 16 - text.length % 16;
        byte[] data = new byte[text.length + padding];
        System.arraycopy(text, 0, data, 0, text.length);
        for (int i = text.length; i < data.length; i++) data[i] = (byte) padding;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(le32(random), 0, 4);
        for (int at = 0; at < data.length; at += 16) {
            long a = i64le(data, at);
            long b = i64le(data, at + 8);
            for (int i = 0; i < 34; i++) {
                b = table[i] ^ (a + Long.rotateRight(b, 8));
                a = b ^ Long.rotateRight(a, 61);
            }
            output.write(le64(a), 0, 8);
            output.write(le64(b), 0, 8);
        }
        return base64(output.toByteArray());
    }

    /** helios 34 轮表（对齐 Kotlin：words=[w0..w3]；每轮 x8=(rr(b8,8)+b0)^i；add(x8^rr(b0,61))；b0=x8；b8=words.removeAt(0)）。 */
    private static long[] heliosTable(long[] w) {
        java.util.ArrayDeque<Long> words = new java.util.ArrayDeque<>();
        words.addLast(w[2]);
        words.addLast(w[3]);   // Kotlin removeAt(0)×2 后队列剩 [w2,w3]
        long[] table = new long[35];
        table[0] = w[0];
        long b0 = w[0], b8 = w[1];
        for (int i = 0; i < 34; i++) {
            long x8 = (Long.rotateRight(b8, 8) + b0) ^ i;
            words.addLast(x8);
            x8 = x8 ^ Long.rotateRight(b0, 61);
            table[i + 1] = x8;
            b0 = x8;
            b8 = words.pollFirst();
        }
        return table;
    }

    // ═══════════════════ xmxor / AesV3 ═══════════════════

    private static byte[] xmxor(byte[] data, byte[] key) {
        int n = data.length;
        int[] encoded = new int[n];
        for (int i = 0; i < n; i++) {
            int at = (i * 4) & 28;
            int d0 = key[at] & 0xFF;
            int d1 = key[at + 1] & 0xFF;
            int v = data[i] & 0xFF;
            int d2 = (((v << 4) | (v >>> 4)) & 255) + d0;
            d2 = (~d2) ^ d1;
            d2 = (((d2 & 255) << 3) | ((d2 & 255) >>> 5)) & 255;
            d2 = (d2 + d1) & 255;
            d2 = (d2 ^ d0) & 255;
            encoded[n - i - 1] = (~d2) & 255;
        }
        int last = encoded[n - 1] ^ encoded[n - 2];
        int first = encoded[0];
        encoded[0] = (~last + first) & 255;
        encoded[1] = ((encoded[0] ^ encoded[n - 1] ^ 254) + encoded[1]) & 255;
        encoded[2] = (encoded[2] + (((last - first)
                ^ ((((encoded[1] << 3) | (encoded[1] >>> 5)) & 255)) ^ 2))) & 255;
        for (int i = 0; i < n - 4; i++) {
            int temp = ((((encoded[i + 2] << 3) | (encoded[i + 2] >>> 5)) & 255)
                    ^ encoded[i + 1] ^ (i + 3));
            encoded[i + 3] = (~temp + encoded[i + 3]) & 255;
        }
        encoded[n - 1] = encoded[n - 1] ^ encoded[n - 2];
        int sum = 0;
        for (int i = 1; i < n; i++) sum += encoded[i];
        encoded[0] = ((encoded[0] ^ encoded[1]) + sum) & 255;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = (byte) encoded[i];
        return out;
    }

    /** AesV3 v5 变体（协议特定置换，非标准 AES）。 */
    private static final class AesV3 {
        private final int word;
        private final int[] box;
        private final int[] con;
        private final int[] order;
        private final int[][] keys;

        AesV3(byte[] keyBytes, int timestamp) {
            word = timestamp & 3;
            box = new int[256];
            System.arraycopy(V5_SBOX, word * 256, box, 0, 256);
            int[][] CONS = {
                    {2, 0, 3, 1}, {1, 3, 2, 0}, {3, 2, 1, 0}, {2, 3, 1, 0},
            };
            int[][] ORDERS = {
                    {0, 9, 14, 15, 4, 13, 2, 7, 8, 1, 6, 3, 12, 5, 10, 11},
                    {0, 9, 14, 11, 4, 13, 2, 3, 8, 1, 6, 15, 12, 5, 10, 7},
                    {0, 9, 14, 3, 4, 13, 2, 15, 8, 1, 6, 11, 12, 5, 10, 7},
                    {0, 9, 14, 15, 4, 13, 2, 3, 8, 1, 6, 11, 12, 5, 10, 7},
            };
            con = CONS[word];
            order = ORDERS[word];
            int[] INITIALS = {(int) 0xbbb5de72L, (int) 0xd4638d5bL,
                    (int) 0x92a5f73bL, (int) 0x89f8a1c9L};
            int initial = INITIALS[word];
            // expanded = xor(le32(initial)×4 || key, 32零) —— Kotlin: (xor(rep4, key) + 32 zero)
            byte[] rep = concat(concat(le32(initial), le32(initial)),
                    concat(le32(initial), le32(initial)));
            int[] expanded = new int[16 + 32];
            byte[] x = xor(rep, keyBytes);
            for (int i = 0; i < 16; i++) expanded[i] = x[i] & 0xFF;
            for (int i = 16; i < 48; i++) expanded[i] = 0;
            int rounds = 8;
            for (int i = 4; i < 12; i++) {
                int at = 4 * (i - 1);
                int a = expanded[at], b = expanded[at + 1],
                        c = expanded[at + 2], d = expanded[at + 3];
                if ((i & 3) == 0) {
                    int t = ((initial >>> (rounds & 24)) ^ box[b]) & 255;
                    b = box[c];
                    c = box[d];
                    d = box[a];
                    a = t;
                }
                rounds += 2;
                expanded[at + 4] = a ^ expanded[at - 12];
                expanded[at + 5] = b ^ expanded[at - 11];
                expanded[at + 6] = c ^ expanded[at - 10];
                expanded[at + 7] = d ^ expanded[at - 9];
            }
            keys = new int[12][4];
            for (int i = 0; i < 12; i++)
                System.arraycopy(expanded, i * 4, keys[i], 0, 4);
        }

        private byte[] block(byte[] value) {
            int[][] rows = new int[4][4];
            for (int i = 0; i < 4; i++)
                for (int j = 0; j < 4; j++) rows[i][j] = value[i * 4 + j] & 0xFF;
            addCon(rows, 0);
            for (int round = 1; round <= 2; round++) {
                for (int i = 0; i < 4; i++)
                    for (int j = 0; j < 4; j++) rows[i][j] = box[rows[i][j]];
                int[][] before = new int[4][];
                for (int i = 0; i < 4; i++) before[i] = rows[i].clone();
                for (int i = 0; i < 4; i++) rows[i] = before[con[i]].clone();
                int[] flat = new int[16];
                for (int i = 0; i < 4; i++)
                    for (int j = 0; j < 4; j++) flat[i * 4 + j] = rows[i][j];
                for (int i = 0; i <= 15; i++) rows[i / 4][i % 4] = flat[order[i]];
                if (round == 1) {
                    for (int i = 0; i < 4; i++) {
                        int[] old = rows[i].clone();
                        for (int j = 0; j < 4; j++) rows[i][j] = old[con[j]];
                    }
                    for (int i = 0; i < 4; i++) {
                        int t = rows[0][i] ^ rows[1][i] ^ rows[2][i] ^ rows[3][i];
                        int u = rows[0][i];
                        rows[0][i] = rows[0][i] ^ t ^ xt(rows[0][i] ^ rows[1][i]);
                        rows[1][i] = rows[1][i] ^ t ^ xt(rows[1][i] ^ rows[2][i]);
                        rows[2][i] = rows[2][i] ^ t ^ xt(rows[2][i] ^ rows[3][i]);
                        rows[3][i] = rows[3][i] ^ t ^ xt(rows[3][i] ^ u);
                    }
                }
                addCon(rows, round * 4);
            }
            for (int i = 0; i < 4; i++)
                for (int j = 0; j < 4; j++) rows[i][j] ^= keys[4 + i][j];
            byte[] out = new byte[16];
            for (int i = 0; i < 4; i++)
                for (int j = 0; j < 4; j++) out[i * 4 + j] = (byte) rows[i][j];
            return out;
        }

        private void addCon(int[][] rows, int offset) {
            for (int i = 0; i < 4; i++)
                for (int j = 0; j < 4; j++) rows[i][j] ^= keys[offset + i][con[j]];
        }

        private static int xt(int x) {
            return ((x << 1) ^ ((x & 128) != 0 ? 0x1b : 0)) & 255;
        }

        byte[] encrypt(byte[] source, byte[] iv) {
            if (source.length < 248) throw new IllegalArgumentException("source>=248");
            byte[] plaintext = new byte[32];
            int[] wire = {6, 5, 3, 4, 2, 7, 1, 0};
            int[] compact = {1, 7, 3, 6, 2, 0, 4, 5};
            for (int i = 0; i < 31; i++)
                for (int j = 0; j <= 7; j++)
                    plaintext[i] = (byte) ((plaintext[i] & 0xFF)
                            | ((((source[i * 8 + j] & 0xFF) >>> wire[j]) & 1) << compact[j]));
            plaintext[31] = 1;
            byte[] first = block(xor(java.util.Arrays.copyOfRange(plaintext, 0, 16), iv));
            byte[] key = concat(first, block(xor(java.util.Arrays.copyOfRange(plaintext, 16, 32), first)));
            byte[] out = source.clone();
            for (int i = 0; i < 31; i++)
                for (int j = 0; j <= 7; j++) {
                    int at = i * 8 + j;
                    out[at] = (byte) (((out[at] & 0xFF) & ~(1 << wire[j]))
                            | ((((key[i] & 0xFF) >>> compact[j]) & 1) << wire[j]));
                }
            return concat(new byte[]{key[key.length - 1]}, out);
        }
    }

    // ═══════════════════ medusa V5 ═══════════════════

    /** V5 medusa。who=设备身份 map（query 集合：device_id/version_name/channel/os_version/device_type/device_brand）。 */
    static String medusaV5(String url, byte[] body, int ts, Map<String, String> who) {
        byte[] query = HongguoStreamResolver.sm3(url.substring(url.indexOf('?') + 1)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] f13 = hashF13(query, body == null ? new byte[16] : md5(body), ts);
        byte[] flags = new byte[8];
        if (sDebugParts != null) {   // 对拍调试钩子（阶段值回传）
            sDebugParts[0] = query;
            sDebugParts[1] = f13;
        }
        String version = who.get("version_name");
        String brand = who.get("device_brand");
        if (brand == null || brand.isEmpty()) brand = "HONOR";
        String type = who.get("device_type");
        int envLaunch = (sTestRandom != null ? (int) (sTestRandom * 21) : RNG.nextInt(21)) + 100;
        int envPid = (sTestRandom != null ? (int) (sTestRandom * 2000) : RNG.nextInt(2000)) + 10001;
        byte[] deviceInfo = proto(
                fint(1, 1), fint(2, 2), f(3, "8662"), f(4, who.get("device_id")),
                f(5, deviceToken()), f(6, "!noperm!"),
                fint(7, -888888), fint(8, -888888), fint(9, 3), fint(10, -888888),
                f(11, "!notset!"), f(12, "Asia/Shanghai,8"), f(13, "zh_CN"), fint(14, 4),
                ffloat(16, 0f), ffloat(17, 0f), ffloat(18, 0f),
                ffloat(19, 0f), ffloat(20, 0f), ffloat(21, 0f),
                f(22, who.get("os_version")), fint(23, 41), fint(24, 36),
                fint(25, processStarted()), fint(26, processStarted()),
                fint(27, processStarted()), fint(28, clockNow()),
                fint(29, -1), f(30, type), f(31, brand), f(32, type), f(33, type),
                f(34, brand), f(35, brand), f(36, brand), fint(38, 31));
        byte[] env = proto(
                fint(1, envLaunch), fint(2, 247235599), fint(3, 247235596),
                fint(5, 7), f(6, "v04.10.03.04-bugfix"), fint(7, envPid),
                f(8, who.get("channel")), f(12, deviceInfo),
                f(13, proto(fint(1, ts), fint(2, -2), fint(4, 200))),
                f(14, version));
        long messageRand = rand() & 0xFFFFFFFFL;
        byte[] message = proto(
                f(1, V5_MAGIC), fint(2, 5), fint(3, messageRand),
                f(4, "8662"), f(5, who.get("device_id")), f(6, V5_LICENSE),
                f(7, version), f(8, "v04.10.03-ml-android"), fint(9, 0x040a0300L),
                f(10, flags), fint(12, ts), f(13, f13),
                f(14, java.util.Arrays.copyOfRange(query, 0, 6)),
                f(15, proto(fint(1, 305), fint(2, 4), fint(3, 694367), fint(5, 1621072674L))),
                f(16, deviceToken()), fint(17, ts), f(20, "none"), fint(21, V5_FIELD21),
                f(23, env),
                f(24, "{\"cmr\":16777216,\"cmr2\":16777216,\"un_h\":11,\"vpn\":0,\"kd\":0,\"dyn\":\"\",\"do\":1,\"tk\":true}"));
        int nonce = rand();
        byte[] key = V5_SIGN_KEY;
        byte[] hash = HongguoStreamResolver.sm3(concat(concat(key, le32(nonce)), key));
        if (sDebugParts != null) {
            sDebugParts[2] = message;
            sDebugParts[3] = hash;
        }
        int high = (nonce >>> 16) & 255;
        byte[] seed = le32(~((((high << 11) | (nonce >>> 24)) ^ (high >>> 5) ^ high)));
        byte[] transformed = reverse(concat(flags, xmxor(message, hash)));
        for (int i = 0; i < transformed.length; i++)
            transformed[i] = (byte) ((transformed[i] & 0xFF)
                    ^ (seed[~i & 3] & 0xFF));
        int check = 0x18000001 | ((query[0] & 63) << 14) | ((f13[0] & 63) << 8);
        byte[] packed = concat(concat(concat(concat(
                new byte[]{(byte) 0xCA}, le32(rand())), le32(check)), transformed),
                new byte[]{(byte) (nonce >>> 16), (byte) (nonce >>> 24)});
        byte[] encKey = md5(java.util.Arrays.copyOfRange(key, 0, 16));
        byte[] encIv = md5(java.util.Arrays.copyOfRange(key, 16, 32));
        byte[] encrypted = new AesV3(encKey, ts).encrypt(packed, encIv);
        byte[] prefix = concat(le32(5), V5_MAGIC);
        byte[] tsLe = le32(ts);
        for (int i = 0; i < prefix.length; i++)
            prefix[i] = (byte) ((prefix[i] & 0xFF) ^ (tsLe[i & 3] & 0xFF));
        return base64(concat(concat(prefix,
                new byte[]{(byte) nonce, (byte) (nonce >> 8), 0, 1}), encrypted));
    }

    // ═══════════════════ 播放签名入口 ═══════════════════

    static final class Signed {
        final String url;
        final Map<String, String> headers;

        Signed(String url, Map<String, String> headers) {
            this.url = url;
            this.headers = headers;
        }
    }

    /**
     * V5 播放签名（ticket 搜索 1024 找分支 12；最终头只保留 x-khronos/x-helios/x-medusa
     * + body 时的 Content-Type/x-ss-stub——MobilePlayback.ladder currentApp 形态）。
     *
     * @param base   无 query 的端点 URL
     * @param values 有序 query 参数（含 _rticket=now 毫秒）
     * @param body   gzip 后的请求体
     * @param now    毫秒时间戳（与 _rticket 基准一致）
     */
    static Signed signPlayback(String base, LinkedHashMap<String, String> values,
                               byte[] body, long now) {
        int ts = (int) (now / 1000L);
        for (int offset = 0; offset <= 1023; offset++) {
            long ticket = now + offset;
            LinkedHashMap<String, String> q = new LinkedHashMap<>(values);
            q.put("_rticket", String.valueOf(ticket));
            String query = encode(q);
            if (branch(query, body, ts) != 0) continue;
            String url = base + "?" + query;
            LinkedHashMap<String, String> headers = new LinkedHashMap<>();
            // V5 只保留三签名头（retainAll 语义）
            headers.put("x-khronos", String.valueOf(ts));
            headers.put("x-helios", helios(ts));
            headers.put("x-medusa", medusaV5(url, body, ts, values));
            if (body != null) {
                headers.put("Content-Type", "application/json; charset=utf-8");
                headers.put("x-ss-stub", hex(md5(body)).toUpperCase());
            }
            return new Signed(url, headers);
        }
        throw new IllegalStateException("V5 ticket 搜索失败（1024 全拒绝）");
    }

    static String encode(Map<String, String> values) {
        StringBuilder sb = new StringBuilder();
        Iterator<Map.Entry<String, String>> it = values.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, String> e = it.next();
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return sb.toString();
    }

    // ═══════════════════ 回归测试入口（对拍 N3urda 向量用，线上无害） ═══════════════════

    /** AesV3(v5) 对拍（signing-v5-carrier.json）。 */
    static byte[] testAesV3(byte[] key, int ts, byte[] source, byte[] iv) {
        return new AesV3(key, ts).encrypt(source, iv);
    }

    private static String enc(String v) {
        try {
            return URLEncoder.encode(v, "UTF-8").replace("+", "%20").replace("%7E", "~");
        } catch (Exception e) {
            return v;
        }
    }
}
