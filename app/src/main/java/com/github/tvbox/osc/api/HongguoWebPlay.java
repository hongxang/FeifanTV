package com.github.tvbox.osc.api;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 红果 Web 链 · 方案A播放引擎（v2.1.121 C线）
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 官网 play-info → 全片下载 → 离线解密 → 音视频双轨合并 → 本地文件注册到
 * HongguoProxyServer → 播放器零改动吃 127.0.0.1 代理 URL。
 * （老洪拍板"先A后B"：A=全片下载解密后播本地明文；起播延迟不满意二期再上
 *  边下边解的 B。）
 *
 * PC 全链 100% 验证数据（2026-11-02，魔神弃子 ep1 720p）：
 *  - 视频 4691/4691 样本 NAL 自证通过，音频 6734/6734 全解，熵 7.4→1.2
 *  - key=dc544d36…（unwrap_v1 flag=1），音视频同 key 同 kid
 *  - senc 双模式：entry_size=(盒长-16)/count → 16=纯IV全样本（音频）/
 *    24=IV+count+subsample(24B子项: clear u16 + cipher u32)（视频）
 *  - AES-128-CTR 每样本 counter 从该样本 IV 128 位起算；clear 段不消耗
 *    counter（与 PC 原型一致：每子样本 cipher 段独立从 IV 起算）
 *  - 信令剥离：moov 内 encv→avc1、enca→mp4a、tenc(type首)+10 字节置0
 *    （照 PC 原型 hg_audio_decrypt.py 已验证字节偏移，不动盒结构）
 *  - 合并手术 v2（2026-11-04 NPE 根因修复）：视频 track_id=1、音频=2 → 输出
 *    ftyp_v + moov'(mvhd_v+trak_v+trak_a+mvex(mehd_v+trex_v+trex_a)+udta_v)
 *    + [moof_v+mdat_v+moof_a+mdat_a]×N，丢弃 sidx/mfra；每个 moof 的 traf 剥离
 *    saiz/saio/senc（离线解密后为死数据；saiz 触发 media3 1.8.0 parseTraf
 *    checkNotNull(encryptionBox) 必 NPE——信令剥离后恒 null），trun data_offset
 *    同步减去删除字节数（default-base-is-moof，实测 data_offset=moof_size+8）
 *
 * PC 原型对照（.temp\）：hg_full_decrypt.py / hg_audio_decrypt.py /
 * hg_merge.py / unwrap_spade.py。全部离线算法零依赖，纯 JRE 可移植。
 *
 * 调用约束：仅后台线程（DuanjuPlayActivity resolve 线程）；20s 起播看门狗
 * 从 resolve 返回后才起算，下载解密期间用户看 loading。
 * ═════════════════════════════════════════════════════════════════════════
 */
final class HongguoWebPlay {

    private HongguoWebPlay() {
    }

    /** web 通道 Chrome UA（PC 验证配方：play-info 与 CDN 均用它，CDN 无需 Referer） */
    private static final String WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String PATH_PLAY_INFO = "/api/video/protected/play-info?aid=8662";
    /** CDN 分块下载（8MB 对齐 PC 原型） */
    private static final long DL_CHUNK = 8L * 1024 * 1024;
    private static final int DL_RETRY = 2;
    /** 播放缓存：按集+档缓存合并明文文件，LRU 按总字节淘汰 */
    private static final long MAX_CACHE_BYTES = 600L * 1024 * 1024;
    private static final String CACHE_DIR = "hg_media";

    /** vid_def → 缓存条目（accessOrder LRU；synchronized(resolve) 保护） */
    private static final LinkedHashMap<String, Entry> CACHE =
            new LinkedHashMap<>(16, 0.75f, true);

    private static final class Entry {
        final File file;
        final String id;       // ProxyServer 注册 id（可复用免重复注册）
        final long bytes;
        Entry(File file, String id, long bytes) {
            this.file = file;
            this.id = id;
            this.bytes = bytes;
        }
    }

    // ═══════════════════════════ 主入口 ═══════════════════════════

    /**
     * 方案A全链：play-info → 下载双轨 → 解密 → 合并 → 本地代理 URL。
     * 命中缓存秒回；未命中同步全量处理（调用方保证后台线程）。
     */
    static DuanjuApi.Plan resolve(String sid, String vid, int quality) throws DuanjuApi.CoreError {
        synchronized (HongguoWebPlay.class) {
            String firstDef = definitionOf(quality);
            String cacheKey = vid + "_" + firstDef;
            Entry hit = CACHE.get(cacheKey);
            if (hit != null && hit.file.isFile() && hit.file.length() > 0) {
                String u = HongguoProxyServer.fileUrl(hit.id);
                if (u == null) {
                    try {
                        u = HongguoProxyServer.registerFile(hit.file);
                        Entry neu = new Entry(hit.file, idOf(u), hit.bytes);
                        CACHE.put(cacheKey, neu);
                    } catch (IOException e) {
                        CACHE.remove(cacheKey);
                        hit.file.delete();
                        throw new DuanjuApi.CoreError("红果本地媒体注册失败", "");
                    }
                }
                return plan(u, hit.bytes, firstDef);
            }
            long t0 = System.currentTimeMillis();
            try {
                return resolveFresh(sid, vid, quality, firstDef, t0);
            } catch (DuanjuApi.CoreError e) {
                throw e;
            } catch (Throwable t) {
                com.github.tvbox.osc.base.App.trace("HGweb fail: " + t);
                throw new DuanjuApi.CoreError("红果WEB链解析失败", "");
            }
        }
    }

    private static DuanjuApi.Plan resolveFresh(String sid, String vid, int quality,
                                               String firstDef, long t0) throws Exception {
        File dir = cacheDir();
        File tmpV = new File(dir, vid + "_v.part");
        File tmpA = new File(dir, vid + "_a.part");
        File out = new File(dir, md5(vid + "_" + firstDef) + ".mp4");
        File outTmp = new File(dir, out.getName() + ".part");
        tmpV.delete();
        tmpA.delete();
        outTmp.delete();
        try {
            // 1) play-info（首选档失败自动降档）
            JSONObject pi = null;
            String usedDef = firstDef;
            DuanjuApi.CoreError last = null;
            for (String def : defChain(firstDef)) {
                try {
                    JSONObject p = fetchPlayInfo(sid, vid, def);
                    if (p != null && p.optString("main_url", "").startsWith("http")) {
                        pi = p;
                        usedDef = def;
                        break;
                    }
                } catch (DuanjuApi.CoreError e) {
                    last = e;
                }
            }
            if (pi == null)
                throw new DuanjuApi.CoreError(last == null ? "红果play-info无流" : last.getMessage(), "");
            String videoUrl = pi.optString("main_url", "").trim();
            JSONObject audio = pi.optJSONObject("audio");
            String audioUrl = audio == null ? "" : audio.optString("main_url", "").trim();
            String pak = audio == null ? "" : audio.optString("player_access_key", "").trim();
            if (pak.isEmpty()) pak = pi.optString("player_access_key", "").trim();
            com.github.tvbox.osc.base.App.trace("HGweb play-info " + usedDef
                    + (audioUrl.isEmpty() ? " 无音频轨" : " 含音频轨")
                    + " t+" + (System.currentTimeMillis() - t0) + "ms");

            // 2) unwrap_v1(flag=1) → content key
            byte[] key = unwrapKey(android.util.Base64.decode(pak, android.util.Base64.DEFAULT), 1);
            if (key == null || key.length != 16)
                throw new DuanjuApi.CoreError("红果流密钥解析失败", "");

            // 3) 下载双轨（Range 分块）
            downloadTo(videoUrl, tmpV);
            boolean hasAudio = audioUrl.startsWith("http");
            if (hasAudio) downloadTo(audioUrl, tmpA);

            // 4) 离线解密（moof→traf→tfhd/trun/senc 双模式 CENC，原地回写）+ 信令剥离
            decryptTrack(tmpV, key);
            stripSignals(tmpV);
            if (hasAudio) {
                decryptTrack(tmpA, key);
                stripSignals(tmpA);
            }
            com.github.tvbox.osc.base.App.trace("HGweb 解密完成 t+" + (System.currentTimeMillis() - t0) + "ms");

            // 5) 合并（v2 手术：traf 剥离 saiz/saio/senc；无音频轨单轨同手术）
            if (hasAudio) {
                mergeFiles(tmpV, tmpA, outTmp);
                tmpV.delete();
                tmpA.delete();
            } else {
                surgerySingle(tmpV, outTmp);
                tmpV.delete();
            }
            if (out.isFile()) out.delete();
            if (!outTmp.renameTo(out)) {
                outTmp.delete();
                throw new IOException("合并文件落盘失败");
            }
            long bytes = out.length();
            String url = HongguoProxyServer.registerFile(out);
            CACHE.put(vid + "_" + firstDef, new Entry(out, idOf(url), bytes));
            trimCache(dir);
            com.github.tvbox.osc.base.App.trace("HGweb 完成 " + (bytes / 1048576) + "MB q=" + usedDef
                    + " t+" + (System.currentTimeMillis() - t0) + "ms");
            return plan(url, bytes, usedDef);
        } catch (DuanjuApi.CoreError e) {
            throw e;
        } catch (Throwable t) {
            tmpV.delete();
            tmpA.delete();
            outTmp.delete();
            throw t;
        }
    }

    private static DuanjuApi.Plan plan(String url, long bytes, String usedDef) {
        DuanjuApi.Plan p = new DuanjuApi.Plan();
        p.url = url;
        p.session = "";          // 单线路，无 fallback
        p.routeIndex = 0;
        p.routeCount = 1;
        p.local = false;
        p.quality = qualityOfDef(usedDef);
        return p;
    }

    /** definition → 清晰度数值（与 AppSource.qualityOf 对齐语义） */
    private static int qualityOfDef(String def) {
        if ("1080p".equals(def)) return 1080;
        if ("480p".equals(def)) return 480;
        if ("360p".equals(def)) return 360;
        return 720;
    }

    /** "/hgf/xxxx" → "xxxx" */
    private static String idOf(String url) {
        int p = url.lastIndexOf("/hgf/");
        return p >= 0 ? url.substring(p + 5) : "";
    }

    /** quality(int) → play-info definition；0/未知默认 720p（1080p 会员风险不冲） */
    private static String definitionOf(int quality) {
        if (quality >= 1080) return "1080p";
        if (quality >= 720) return "720p";
        if (quality >= 480) return "480p";
        if (quality >= 360) return "360p";
        return "720p";
    }

    /** 档位降级链（去重保序）：首选 → 720p → 480p → 360p */
    private static List<String> defChain(String firstDef) {
        List<String> out = new ArrayList<>();
        for (String d : Arrays.asList(firstDef, "720p", "480p", "360p"))
            if (!out.contains(d)) out.add(d);
        return out;
    }

    /** LRU 淘汰：总字节超限删最老（文件句柄归 ProxyServer LRU 自管，删除仅清盘） */
    private static void trimCache(File dir) {
        long total = 0;
        for (Entry e : CACHE.values()) total += e.bytes;
        Iterator<String> it = CACHE.keySet().iterator();
        while (total > MAX_CACHE_BYTES && it.hasNext()) {
            String k = it.next();
            Entry e = CACHE.get(k);
            it.remove();
            total -= e.bytes;
            e.file.delete();
        }
        // 顺手清孤儿 .part（历史中断残留）
        File[] parts = dir.listFiles();
        if (parts != null)
            for (File f : parts) if (f.getName().endsWith(".part") && CACHE.size() > 0 && !inCache(f)) f.delete();
    }

    private static boolean inCache(File f) {
        for (Entry e : CACHE.values()) if (e.file.equals(f)) return true;
        return false;
    }

    private static File cacheDir() throws IOException {
        File dir = new File(com.github.tvbox.osc.base.App.getInstance().getCacheDir(), CACHE_DIR);
        if (!dir.exists() && !dir.mkdirs() && !dir.exists())
            throw new IOException("缓存目录不可用");
        return dir;
    }

    // ═══════════════════════════ play-info ═══════════════════════════

    /** POST play-info（PC 验证配方全量照搬），返回 play_info 对象 */
    private static JSONObject fetchPlayInfo(String sid, String vid, String def) throws Exception {
        String base = HongguoAppSource.webBase();
        byte[] body = ("{\"series_id\":\"" + sid + "\",\"item_id\":\"" + vid
                + "\",\"definition\":\"" + def + "\"}").getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = null;
        String resp;
        try {
            c = (HttpURLConnection) new URL(base + PATH_PLAY_INFO).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", WEB_UA);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("x-xs-from-web", "1");
            c.setRequestProperty("Referer", base + "/player/" + sid + "/" + vid);
            c.setRequestProperty("Origin", base);
            c.setDoOutput(true);
            OutputStream os = c.getOutputStream();
            try {
                os.write(body);
                os.flush();
            } finally {
                os.close();
            }
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            resp = is == null ? "" : readAll(is, 1 << 20);
            if (code != 200 || resp.trim().isEmpty()) {
                com.github.tvbox.osc.base.App.trace("HGweb play-info http=" + code + " def=" + def);
                throw new DuanjuApi.CoreError("红果play-info HTTP " + code, "");
            }
        } finally {
            if (c != null) c.disconnect();
        }
        JSONObject root = new JSONObject(resp);
        JSONObject pi = root.optJSONObject("play_info");
        if (pi == null || pi.optString("main_url", "").trim().isEmpty()) {
            com.github.tvbox.osc.base.App.trace("HGweb play-info 无流 def=" + def + " "
                    + DuanjuApi.clip(resp, 120));
            throw new DuanjuApi.CoreError("红果该集无播放流（可能为付费集）", "");
        }
        return pi;
    }

    // ═══════════════════════════ unwrap_v1（zhangbaio unwrap_spade.py 逐行移植） ═══════════════════════════

    /** spade 原始字节 + flag → 16 字节 AES key；ver2（app_v2/web_v2）或结构异常返回 null */
    static byte[] unwrapKey(byte[] spade, int flag) {
        int L = spade.length;
        if (L < 3) return null;
        int bVar5 = (spade[0] ^ spade[1] ^ spade[2]) & 0xff;
        int iVar9 = bVar5 - 0x30;                       // type 字符串长度
        if (iVar9 < 1) return null;
        int uVar1 = (L - bVar5) + 0x2f;                 // 工作缓冲长度
        if (uVar1 < 1 || 1 + uVar1 > L) return null;
        int[] dest = new int[uVar1];
        for (int i = 0; i < uVar1; i++) dest[i] = spade[1 + i] & 0xff;

        // type 串解码（仅用于判 v2）
        int b16t = spade[L - iVar9 - 2] & 0xff;
        int b14t = spade[L - iVar9 - 1] & 0xff;
        byte[] s1 = new byte[iVar9];
        for (int i = 0; i < iVar9; i++)
            s1[i] = (byte) ((b14t ^ b16t ^ (spade[i + (L - iVar9)] & 0xff)) & 0xff);
        if (eqZ(s1, "app_v2") || eqZ(s1, "web_v2")) return null;

        // ver1 字节变换：奇偶轮换 b14=0x55 / b16=0xfa（与 Python 逐分支对齐）
        int b14 = 0x55, b16 = 0xfa;
        for (int i = 0; i < uVar1; i++) {
            int b6 = dest[i];
            int u18 = Integer.bitCount(i);
            int b3, b7;
            if ((i & 1) == 0) {
                b3 = b6;
                b7 = b14;
            } else {
                b3 = b16;
                b7 = b6;
                b16 = b14;
            }
            int cVar4 = flag != 0 ? (u18 + 0x15) : (-0x15 - u18);
            dest[i] = (cVar4 + (b16 ^ b6)) & 0xff;
            b14 = b7;
            b16 = b3;
        }

        // 按 dest[0] 的 hex 值切出 key
        int b0 = dest[0];
        int u11;
        if (b0 >= 0x30 && b0 <= 0x39) u11 = b0 - 0x30;
        else if (b0 >= 0x61 && b0 <= 0x7a) u11 = b0 - 0x57;
        else return null;
        int iv9 = uVar1 - (u11 & 0xff);
        if (iv9 < 2) return null;
        StringBuilder sb = new StringBuilder(Math.max(2, iv9 - 1));
        for (int i = 1; i < iv9; i++) sb.append((char) dest[i]);
        return hexToBytes(sb.toString());
    }

    /** strncmp 语义：遇 NUL 提前成功，逐字节不同即失败 */
    private static boolean eqZ(byte[] a, String target) {
        int n = Math.max(a.length, target.length());
        for (int k = 0; k < n; k++) {
            int ca = k < a.length ? a[k] & 0xff : 0;
            int cb = k < target.length() ? target.charAt(k) : 0;
            if (ca != cb) return false;
            if (ca == 0) return true;
        }
        return true;
    }

    private static byte[] hexToBytes(String hex) {
        int n = hex.length() / 2;
        if (n != 16) return null;
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++)
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    // ═══════════════════════════ 下载（Range 分块 + 重试） ═══════════════════════════

    private static void downloadTo(String url, File out) throws IOException {
        long total = probeTotal(url);
        if (total <= 0) throw new IOException("CDN 无总长");
        FileOutputStream fos = new FileOutputStream(out);
        try {
            long pos = 0;
            while (pos < total) {
                long end = Math.min(pos + DL_CHUNK, total) - 1;
                IOException last = null;
                for (int attempt = 0; attempt <= DL_RETRY; attempt++) {
                    try {
                        fetchRange(url, pos, end, fos);
                        last = null;
                        break;
                    } catch (IOException e) {
                        last = e;
                        try {
                            Thread.sleep(400L * (attempt + 1));
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new IOException("下载中断");
                        }
                    }
                }
                if (last != null) throw last;
                pos = end + 1;
            }
        } finally {
            fos.close();
        }
        if (out.length() != total) {
            out.delete();
            throw new IOException("下载尺寸不符 " + out.length() + "/" + total);
        }
    }

    /** bytes=0-0 探总长（Content-Range 优先，退 Content-Length） */
    private static long probeTotal(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", WEB_UA);
            c.setRequestProperty("Range", "bytes=0-0");
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            String cr = c.getHeaderField("Content-Range");
            if (cr != null && cr.contains("/")) {
                try {
                    return Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
                } catch (NumberFormatException ignored) {
                }
            }
            long cl = c.getContentLength();
            if (code == 200 || code == 206) return cl > 0 ? cl : -1;
            throw new IOException("CDN HTTP " + code);
        } finally {
            c.disconnect();
        }
    }

    private static void fetchRange(String url, long start, long end, OutputStream fos) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", WEB_UA);
            c.setRequestProperty("Range", "bytes=" + start + "-" + end);
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code != 206 && code != 200)
                throw new IOException("CDN 分段 HTTP " + code);
            InputStream is = c.getInputStream();
            try {
                byte[] buf = new byte[64 * 1024];
                int r;
                while ((r = is.read(buf)) > 0) fos.write(buf, 0, r);
            } finally {
                is.close();
            }
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in, int max) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8 * 1024);
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) > 0) {
            bos.write(buf, 0, r);
            if (bos.size() > max) break;
        }
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    // ═══════════════════════════ fMP4 盒子工具 ═══════════════════════════

    private static final class Box {
        final String type;
        final long off;
        final long size;
        Box(String type, long off, long size) {
            this.type = type;
            this.off = off;
            this.size = size;
        }
    }

    private static long u32(byte[] b, int o) {
        return ((b[o] & 0xffL) << 24) | ((b[o + 1] & 0xffL) << 16)
                | ((b[o + 2] & 0xffL) << 8) | (b[o + 3] & 0xffL);
    }

    private static long s32(byte[] b, int o) {
        return (int) u32(b, o);
    }

    private static void putU32(byte[] b, int o, long v) {
        b[o] = (byte) (v >>> 24);
        b[o + 1] = (byte) (v >>> 16);
        b[o + 2] = (byte) (v >>> 8);
        b[o + 3] = (byte) v;
    }

    private static String type4(byte[] b, int o) {
        return new String(b, o, 4, StandardCharsets.ISO_8859_1);
    }

    /** 顶层索引（RandomAccessFile 流式 walk，只读盒头） */
    private static List<Box> indexTop(RandomAccessFile r) throws IOException {
        List<Box> out = new ArrayList<>();
        long len = r.length();
        long p = 0;
        byte[] h = new byte[8];
        while (p + 8 <= len) {
            r.seek(p);
            r.readFully(h);
            long sz = u32(h, 0);
            if (sz == 1) {
                byte[] ext = new byte[8];
                r.readFully(ext);
                sz = 0;
                for (byte x : ext) sz = (sz << 8) | (x & 0xff);
            } else if (sz == 0) {
                sz = len - p;
            }
            if (sz < 8 || p + sz > len) throw new IOException("坏盒 @" + p + " sz=" + sz);
            out.add(new Box(type4(h, 4), p, sz));
            p += sz;
        }
        if (p != len) throw new IOException("顶层walk未闭合 " + p + "/" + len);
        return out;
    }

    /** 字节区间内子盒 walk（start/end 相对所在数组） */
    private static List<Box> walk(byte[] b, int start, int end) throws IOException {
        List<Box> out = new ArrayList<>();
        int p = start;
        while (p + 8 <= end) {
            long sz = u32(b, p);
            if (sz < 8 || p + sz > end) throw new IOException("子盒越界 @" + p);
            out.add(new Box(type4(b, p + 4), p, sz));
            p += (int) sz;
        }
        if (p != end) throw new IOException("子盒walk未闭合 " + p + "/" + end);
        return out;
    }

    private static byte[] mkbox(String tag, byte[] body) {
        byte[] out = new byte[8 + body.length];
        putU32(out, 0, 8L + body.length);
        System.arraycopy(tag.getBytes(StandardCharsets.ISO_8859_1), 0, out, 4, 4);
        System.arraycopy(body, 0, out, 8, body.length);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, o, p.length);
            o += p.length;
        }
        return out;
    }

    // ═══════════════════════════ fMP4 CENC 解密（hg_audio_decrypt.py 全量对照） ═══════════════════════════

    private static final class Sub {
        final int clear;
        final int cipher;
        Sub(int clear, int cipher) {
            this.clear = clear;
            this.cipher = cipher;
        }
    }

    private static final class SencEntry {
        final byte[] iv = new byte[16];
        final List<Sub> subs = new ArrayList<>();
    }

    /** 整轨解密：walk moof → traf → tfhd/trun/senc → 逐样本 AES-CTR 回写 */
    static void decryptTrack(File f, byte[] key) throws Exception {
        RandomAccessFile r = new RandomAccessFile(f, "rw");
        try {
            List<Box> tops = indexTop(r);
            int frags = 0, samples = 0;
            for (Box top : tops) {
                if (!"moof".equals(top.type)) continue;
                frags++;
                byte[] moof = new byte[(int) top.size];
                r.seek(top.off);
                r.readFully(moof);
                // traf → tfhd(base_data_offset) / trun×(sizes+data_offset) / senc(IVs)
                Long tfhdBase = null;
                Long dataOffset = null;
                List<Integer> sizes = new ArrayList<>();
                List<SencEntry> senc = null;
                for (Box b : walk(moof, 8, moof.length)) {
                    if (!"traf".equals(b.type)) continue;
                    for (Box c : walk(moof, (int) b.off + 8, (int) (b.off + b.size))) {
                        if ("tfhd".equals(c.type) && tfhdBase == null) {
                            int flags = (int) ((moof[(int) c.off + 9] & 0xff) << 16)
                                    | ((moof[(int) c.off + 10] & 0xff) << 8)
                                    | (moof[(int) c.off + 11] & 0xff);
                            if ((flags & 0x1) != 0) {
                                long v = 0;
                                for (int k = 0; k < 8; k++)
                                    v = (v << 8) | (moof[(int) c.off + 16 + k] & 0xff);
                                tfhdBase = v;
                            }
                        } else if ("trun".equals(c.type)) {
                            int flags = (int) ((moof[(int) c.off + 9] & 0xff) << 16)
                                    | ((moof[(int) c.off + 10] & 0xff) << 8)
                                    | (moof[(int) c.off + 11] & 0xff);
                            int cnt = (int) u32(moof, (int) c.off + 12);
                            int p = (int) c.off + 16;
                            if ((flags & 0x1) != 0 && dataOffset == null) {
                                dataOffset = s32(moof, p);
                                p += 4;
                            }
                            if ((flags & 0x4) != 0) p += 4;
                            for (int i = 0; i < cnt; i++) {
                                if ((flags & 0x100) != 0) p += 4;
                                Integer size = null;
                                if ((flags & 0x200) != 0) {
                                    size = (int) u32(moof, p);
                                    p += 4;
                                }
                                if ((flags & 0x400) != 0) p += 4;
                                if ((flags & 0x800) != 0) p += 4;
                                sizes.add(size);
                            }
                        } else if ("senc".equals(c.type) && senc == null) {
                            senc = parseSenc(moof, (int) c.off, (int) c.size);
                        }
                    }
                }
                if (dataOffset == null || senc == null || sizes.size() != senc.size())
                    throw new IOException("fragment@" + top.off + " 结构异常 sizes=" + sizes.size()
                            + " senc=" + (senc == null ? -1 : senc.size()));
                long cur = (tfhdBase != null ? tfhdBase : top.off) + dataOffset;
                for (int i = 0; i < sizes.size(); i++) {
                    int size = sizes.get(i);
                    if (size <= 0) throw new IOException("样本尺寸异常 " + size);
                    r.seek(cur);
                    byte[] smp = new byte[size];
                    r.readFully(smp);
                    byte[] plain = decryptSample(smp, key, senc.get(i));
                    r.seek(cur);
                    r.write(plain);
                    cur += size;
                    samples++;
                }
            }
            if (frags == 0 || samples == 0)
                throw new IOException("无 fragment/样本 frags=" + frags);
            com.github.tvbox.osc.base.App.trace("HGweb 解密 frags=" + frags + " samples=" + samples);
        } finally {
            r.close();
        }
    }

    /**
     * senc 双模式：entry_size=(盒长-16)/count → 16=纯IV全样本；24=IV+count+子样本。
     * （视频 24B 单子样本 clear+cipher==size；音频 16B 全样本；多子样本每段独立
     *  counter 从 IV 起算——与 PC 原型逐位一致。）
     */
    private static List<SencEntry> parseSenc(byte[] moof, int off, int size) throws IOException {
        int cnt = (int) u32(moof, off + 12);
        if (cnt <= 0 || cnt > 100000) throw new IOException("senc 样本数异常 " + cnt);
        int entrySize = (size - 16) / cnt;
        int p = off + 16;
        List<SencEntry> out = new ArrayList<>(cnt);
        for (int i = 0; i < cnt; i++) {
            SencEntry e = new SencEntry();
            System.arraycopy(moof, p, e.iv, 0, 16);
            p += 16;
            if (entrySize != 16) {
                int ns = ((moof[p] & 0xff) << 8) | (moof[p + 1] & 0xff);
                p += 2;
                for (int k = 0; k < ns; k++) {
                    int clr = ((moof[p] & 0xff) << 8) | (moof[p + 1] & 0xff);
                    int cip = (int) u32(moof, p + 2);
                    p += 6;
                    e.subs.add(new Sub(clr, cip));
                }
            }
            out.add(e);
        }
        if (p - off != size) throw new IOException("senc 尺寸不闭合 " + (p - off) + "/" + size);
        return out;
    }

    private static byte[] decryptSample(byte[] smp, byte[] key, SencEntry e) throws Exception {
        if (e.subs.isEmpty())
            return newCipher(key, e.iv).doFinal(smp);
        byte[] out = smp.clone();
        int pos = 0;
        for (Sub s : e.subs) {
            if (s.cipher > 0 && pos + s.clear + s.cipher <= smp.length) {
                byte[] seg = Arrays.copyOfRange(smp, pos + s.clear, pos + s.clear + s.cipher);
                byte[] plain = newCipher(key, e.iv).doFinal(seg);
                System.arraycopy(plain, 0, out, pos + s.clear, plain.length);
            }
            pos += s.clear + s.cipher;
        }
        return out;
    }

    private static Cipher newCipher(byte[] key, byte[] iv) throws Exception {
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return c;
    }

    // ═══════════════════════════ 信令剥离（照 hg_audio_decrypt.py 已验证偏移） ═══════════════════════════

    /** moov 内 encv→avc1、enca→mp4a、tenc(type首字节+10)置0；零结构改动 */
    static void stripSignals(File f) throws IOException {
        RandomAccessFile r = new RandomAccessFile(f, "rw");
        try {
            Box moov = null;
            for (Box b : indexTop(r))
                if ("moov".equals(b.type)) {
                    moov = b;
                    break;
                }
            if (moov == null) throw new IOException("无moov");
            byte[] body = new byte[(int) moov.size];
            r.seek(moov.off);
            r.readFully(body);
            int nEncv = replaceTag(body, "encv", "avc1");
            int nEnca = replaceTag(body, "enca", "mp4a");
            int nTenc = 0;
            int p = indexOf(body, "tenc", 0);
            while (p >= 0) {
                body[p + 10] = 0;
                nTenc++;
                p = indexOf(body, "tenc", p + 4);
            }
            r.seek(moov.off);
            r.write(body);
            com.github.tvbox.osc.base.App.trace("HGweb 信令剥离 encv×" + nEncv
                    + " enca×" + nEnca + " tenc×" + nTenc);
        } finally {
            r.close();
        }
    }

    private static int replaceTag(byte[] b, String from, String to) {
        int n = 0;
        int p = indexOf(b, from, 0);
        while (p >= 0) {
            System.arraycopy(to.getBytes(StandardCharsets.ISO_8859_1), 0, b, p, 4);
            n++;
            p = indexOf(b, from, p + 4);
        }
        return n;
    }

    private static int indexOf(byte[] b, String tag, int from) {
        byte[] t = tag.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = Math.max(0, from); i + 4 <= b.length; i++) {
            for (int k = 0; k < 4; k++)
                if (b[i + k] != t[k]) continue outer;
            return i;
        }
        return -1;
    }

    // ═══════════════════════════ 双轨合并（hg_merge.py 全量对照） ═══════════════════════════

    private static final class MoovParts {
        byte[] mvhd;
        final List<byte[]> traks = new ArrayList<>();
        byte[] mehd;
        byte[] trex;
        byte[] udta;
    }

    /**
     * 合并手术 v2 核心（2026-11-04 NPE 根因修复）：seg=(moof+相邻mdat) 连续段，
     * traf 内剥离 saiz/saio/senc——离线解密后三者均为死数据；且 saiz 触发 media3
     * 1.8.0 FragmentedMp4Extractor.parseTraf:1059 checkNotNull(encryptionBox)，
     * moov 信令剥离后 encryptionBox 恒 null → 必 NPE。本 moof 全部 trun
     * data_offset 同步减去删除字节数（default-base-is-moof，实测
     * data_offset=moof_size+8 指向 mdat 首样本）。重建 moof 写 os，mdat 原样拷贝。
     * 返回剥离字节数。PC E2E 镜像：hg_c_e2e_today.py fix_moof()。
     */
    static long fixMoof(RandomAccessFile r, long segOff, long segLen, OutputStream os) throws IOException {
        long moofSize = u32(readRange(r, segOff, 8), 0);
        if (moofSize < 8 || moofSize + 8 > segLen)
            throw new IOException("moof 头异常 @" + segOff + " sz=" + moofSize);
        byte[] moof = readRange(r, segOff, (int) moofSize);
        List<Object> slots = new ArrayList<>();   // byte[]=非 traf 子盒；List<byte[]>=traf 保留子盒
        List<byte[]> truns = new ArrayList<>();
        long dropped = 0;
        for (Box b : walk(moof, 8, moof.length)) {
            if (!"traf".equals(b.type)) {
                slots.add(Arrays.copyOfRange(moof, (int) b.off, (int) (b.off + b.size)));
                continue;
            }
            List<byte[]> keep = new ArrayList<>();
            for (Box c : walk(moof, (int) b.off + 8, (int) (b.off + b.size))) {
                if (c.type.equals("saiz") || c.type.equals("saio") || c.type.equals("senc")) {
                    dropped += c.size;
                    continue;
                }
                byte[] craw = Arrays.copyOfRange(moof, (int) c.off, (int) (c.off + c.size));
                if ("trun".equals(c.type)) truns.add(craw);
                keep.add(craw);
            }
            slots.add(keep);
        }
        for (byte[] trun : truns) {
            int flags = (int) (u32(trun, 8) & 0xffffffL);
            if ((flags & 0x1) == 0) throw new IOException("trun 无 data_offset @" + segOff);
            putU32(trun, 16, s32(trun, 16) - dropped);
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Object s : slots) {
            if (s instanceof byte[]) body.write((byte[]) s);
            else {
                ByteArrayOutputStream tb = new ByteArrayOutputStream();
                for (Object k : (List<?>) s) tb.write((byte[]) k);
                body.write(mkbox("traf", tb.toByteArray()));
            }
        }
        os.write(mkbox("moof", body.toByteArray()));
        copyRange(r, segOff + moofSize, segLen - moofSize, os);
        return dropped;
    }

    /** 单轨手术：无音频轨时对视频轨成品做同样的 traf 加密信令盒剥离（v2 根因修复）。 */
    static void surgerySingle(File in, File out) throws IOException {
        RandomAccessFile r = new RandomAccessFile(in, "r");
        OutputStream os = new FileOutputStream(out);
        try {
            List<Box> tops = indexTop(r);
            long dropped = 0;
            for (int i = 0; i < tops.size(); i++) {
                Box b = tops.get(i);
                if ("moof".equals(b.type) && i + 1 < tops.size()
                        && "mdat".equals(tops.get(i + 1).type)
                        && tops.get(i + 1).off == b.off + b.size) {
                    dropped += fixMoof(r, b.off, b.size + tops.get(i + 1).size, os);
                    i++;
                } else {
                    copyRange(r, b.off, b.size, os);
                }
            }
            os.flush();
            com.github.tvbox.osc.base.App.trace("HGweb 单轨手术 剥离 " + (dropped / 1024) + "KB");
        } finally {
            os.close();
            r.close();
        }
    }

    /**
     * 合并手术 v2：输出 ftyp_v + moov'(mvhd_v+trak_v+trak_a+mvex'+udta_v)
     * + [moof_v+mdat_v+moof_a+mdat_a]×N；丢弃 sidx/mfra；仅重算 moov'/mvex 两个 size。
     * v2（2026-11-04 NPE 根因修复）：每个 moof 的 traf 剥离 saiz/saio/senc，
     * trun data_offset 减去删除字节数（fixMoof）。PC E2E 镜像：hg_c_e2e_today.py。
     */
    static void mergeFiles(File fV, File fA, File out) throws IOException {
        RandomAccessFile rv = new RandomAccessFile(fV, "r");
        RandomAccessFile ra = new RandomAccessFile(fA, "r");
        try {
            List<Box> tv = indexTop(rv);
            List<Box> ta = indexTop(ra);
            Box ftyp = findBox(tv, "ftyp");
            Box moovV = findBox(tv, "moov");
            Box moovA = findBox(ta, "moov");
            if (ftyp == null || moovV == null || moovA == null)
                throw new IOException("缺 ftyp/moov");
            byte[] mv = readRange(rv, moovV.off, (int) moovV.size);
            byte[] ma = readRange(ra, moovA.off, (int) moovA.size);
            MoovParts pv = parseMoov(mv);
            MoovParts pa = parseMoov(ma);
            checkTrackId(pv.traks.get(0), mv, 1, "video");
            checkTrackId(pa.traks.get(0), ma, 2, "audio");

            byte[] mvexBody = concat(pv.mehd != null ? pv.mehd : new byte[0], pv.trex, pa.trex);
            byte[] moovBody = concat(pv.mvhd, pv.traks.get(0), pa.traks.get(0), mkbox("mvex", mvexBody));
            if (pv.udta != null) moovBody = concat(moovBody, pv.udta);
            byte[] moovNew = mkbox("moov", moovBody);

            List<long[]> frV = fragPairs(tv);
            List<long[]> frA = fragPairs(ta);
            if (frV.size() != frA.size() || frV.isEmpty())
                throw new IOException("fragment 数不齐 v=" + frV.size() + " a=" + frA.size());

            OutputStream os = new FileOutputStream(out);
            try {
                copyRange(rv, ftyp.off, ftyp.size, os);
                os.write(moovNew);
                long dropped = 0;
                for (int i = 0; i < frV.size(); i++) {
                    dropped += fixMoof(rv, frV.get(i)[0], frV.get(i)[1], os);
                    dropped += fixMoof(ra, frA.get(i)[0], frA.get(i)[1], os);
                }
                os.flush();
                com.github.tvbox.osc.base.App.trace("HGweb 合并手术 v2 剥离 "
                        + (dropped / 1024) + "KB 加密信令盒");
            } finally {
                os.close();
            }
        } finally {
            rv.close();
            ra.close();
        }
    }

    private static Box findBox(List<Box> tops, String type) {
        for (Box b : tops)
            if (type.equals(b.type)) return b;
        return null;
    }

    /** (moof,mdat) 相邻对 → [off, moof+mdat 连续拷贝长度] */
    private static List<long[]> fragPairs(List<Box> tops) throws IOException {
        List<long[]> out = new ArrayList<>();
        for (int i = 0; i < tops.size(); i++) {
            Box b = tops.get(i);
            if (!"moof".equals(b.type)) continue;
            if (i + 1 >= tops.size() || !"mdat".equals(tops.get(i + 1).type)
                    || tops.get(i + 1).off != b.off + b.size)
                throw new IOException("moof 后非相邻 mdat @" + b.off);
            out.add(new long[]{b.off, b.size + tops.get(i + 1).size});
            i++;
        }
        return out;
    }

    private static MoovParts parseMoov(byte[] moov) throws IOException {
        MoovParts p = new MoovParts();
        for (Box b : walk(moov, 8, moov.length)) {
            byte[] raw = Arrays.copyOfRange(moov, (int) b.off, (int) (b.off + b.size));
            if ("mvhd".equals(b.type)) p.mvhd = raw;
            else if ("trak".equals(b.type)) p.traks.add(raw);
            else if ("mvex".equals(b.type)) {
                for (Box c : walk(moov, (int) b.off + 8, (int) (b.off + b.size))) {
                    byte[] craw = Arrays.copyOfRange(moov, (int) c.off, (int) (c.off + c.size));
                    if ("mehd".equals(c.type)) p.mehd = craw;
                    else if ("trex".equals(c.type)) p.trex = craw;
                }
            } else if ("udta".equals(b.type)) p.udta = raw;
        }
        if (p.mvhd == null || p.traks.size() != 1 || p.trex == null)
            throw new IOException("moov 结构异常 traks=" + p.traks.size());
        return p;
    }

    /** trak(含原始 moov 数组上下文) 的 tkhd track_id 断言 */
    private static void checkTrackId(byte[] trak, byte[] moov, int expect, String tag) throws IOException {
        for (Box b : walk(trak, 8, trak.length)) {
            if (!"tkhd".equals(b.type)) continue;
            int ver = trak[(int) b.off + 8] & 0xff;
            int idOff = (int) b.off + 8 + 4 + (ver == 0 ? 8 : 16);
            long id = u32(trak, idOff);
            if (id != expect) throw new IOException(tag + " track_id=" + id + " 期望 " + expect);
            return;
        }
        throw new IOException(tag + " 无 tkhd");
    }

    // ═══════════════════════════ 文件工具 ═══════════════════════════

    private static byte[] readRange(RandomAccessFile r, long off, int len) throws IOException {
        byte[] out = new byte[len];
        r.seek(off);
        r.readFully(out);
        return out;
    }

    private static void copyRange(RandomAccessFile r, long off, long len, OutputStream os) throws IOException {
        r.seek(off);
        byte[] buf = new byte[256 * 1024];
        long left = len;
        while (left > 0) {
            int want = (int) Math.min(buf.length, left);
            int got = r.read(buf, 0, want);
            if (got <= 0) throw new IOException("拷贝读到EOF @" + off);
            os.write(buf, 0, got);
            left -= got;
        }
    }

    private static boolean copyWhole(File src, File dst) {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new java.io.FileInputStream(src);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            return true;
        } catch (IOException e) {
            dst.delete();
            return false;
        } finally {
            if (in != null) try {
                in.close();
            } catch (IOException ignored) {
            }
            if (out != null) try {
                out.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String md5(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
