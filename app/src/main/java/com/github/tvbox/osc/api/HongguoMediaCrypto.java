package com.github.tvbox.osc.api;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * ═══════════════════════════════════════════════════════════════
 * 红果·spade_a 加密流解密器（N3urda/hongguoTV MediaCrypto.kt 的 Java 移植）
 * ═══════════════════════════════════════════════════════════════
 *
 * 背景：红果主流内容是 CTR 加密（spade_a）的 MP4——moov 明文可读（所以播放器能拿到
 * 时长），但视频轨标记为 encv（加密轨）、样本数据被 AES-CTR 加密。标准播放器看到
 * encv 找不到解码器 → 黑屏 + 时长正常走（真机实测症状）。
 *
 * 本类两步根治（N3urda 已在其电视 App 上验证可用）：
 *   prepare：解析 moov 的 saiz/saio/stsz/stsc/stco 加密索引，并把 encv/enca
 *            改写回 frma 里的原始编码（avc1/hev1）、sinf 盒子置为 free —— 播放器
 *            以为这就是个普通 MP4；
 *   decrypt：按样本范围 AES-CTR 逐段解密（每样本独立 IV，子样本只解加密段）。
 *
 * 许可证声明：算法移植自 N3urda/hongguoTV（GPL-3.0，源自 drpys 22261ad）。
 * ═══════════════════════════════════════════════════════════════
 */
public final class HongguoMediaCrypto {

    private HongguoMediaCrypto() {
    }

    // ───────────── 字节基础（大端序，与 N3urda Bytes.kt 对齐） ─────────────

    private static int u(byte b) {
        return b & 255;
    }

    private static long u32(byte[] d, int at) {
        return ByteBuffer.wrap(d, at, 4).order(ByteOrder.BIG_ENDIAN).getInt() & 0xffffffffL;
    }

    private static int i32(byte[] d, int at) {
        return ByteBuffer.wrap(d, at, 4).order(ByteOrder.BIG_ENDIAN).getInt();
    }

    private static long i64(byte[] d, int at) {
        return ByteBuffer.wrap(d, at, 8).order(ByteOrder.BIG_ENDIAN).getLong();
    }

    private static String type4(byte[] d, int at) {
        return new String(d, at, 4, StandardCharsets.US_ASCII);
    }

    // ───────────── 数据结构 ─────────────

    /** 一个加密样本段（start/end 为文件内绝对偏移；encryptedOffset 用于子样本对齐 CTR 计数） */
    public static final class Sample {
        public final long start;
        public final long end;
        public final byte[] iv;
        public final long encryptedOffset;

        Sample(long start, long end, byte[] iv, long encryptedOffset) {
            this.start = start;
            this.end = end;
            this.iv = iv;
            this.encryptedOffset = encryptedOffset;
        }
    }

    /** prepare 的产物：改写后的文件头（ftyp+moov）+ 加密样本索引 */
    public static final class Prepared {
        public final byte[] header;
        public final List<Sample> samples;

        Prepared(byte[] header, List<Sample> samples) {
            this.header = header;
            this.samples = samples;
        }
    }

    private static final class Box {
        final int start, end, body;
        final String type;

        Box(int start, int end, int body, String type) {
            this.start = start;
            this.end = end;
            this.body = body;
            this.type = type;
        }
    }

    // ───────────── MP4 box 解析 ─────────────

    private static Box box(byte[] data, int at, int limit) {
        if (at < 0 || at + 8 > limit) return null;
        long size = u32(data, at);
        int header = 8;
        if (size == 1L) { // 64 位 box
            if (at + 16 > limit) return null;
            size = i64(data, at + 8);
            header = 16;
        }
        if (size == 0L) size = limit - at; // 到结尾
        if (size < header || size > limit - at) return null;
        return new Box(at, at + (int) size, at + header, type4(data, at + 4));
    }

    private static Box find(byte[] data, String type, int start, int limit) {
        for (int at = start; at <= limit - 8; at++) {
            if (data[at + 4] == (byte) type.charAt(0)) {
                Box b = box(data, at, limit);
                if (b != null && b.type.equals(type)) return b;
            }
        }
        return null;
    }

    // ───────────── 头部结束位置（ftyp+moov 必须在文件开头） ─────────────

    public static int headerEnd(byte[] first, long total) throws IOException {
        if (first.length < 16 || !type4(first, 4).equals("ftyp"))
            throw new IOException("不支持的视频容器");
        long ftyp = u32(first, 0);
        if (ftyp < 8 || ftyp + 8 > first.length || !type4(first, (int) ftyp + 4).equals("moov"))
            throw new IOException("视频索引不在文件开头");
        long size = u32(first, (int) ftyp);
        long end = ftyp + size;
        if (size < 8 || end > total || end > 8L * 1024 * 1024)
            throw new IOException("视频索引大小异常");
        return (int) end;
    }

    // ───────────── prepare：解析加密索引 + 改写容器头 ─────────────

    public static Prepared prepare(byte[] data, byte[] key) throws IOException {
        if (key == null) return new Prepared(Arrays.copyOf(data, data.length), new ArrayList<Sample>());
        Box moov = box(data, (int) u32(data, 0), data.length);
        if (moov == null) throw new IOException("视频索引不完整");
        if (!moov.type.equals("moov")) throw new IOException("视频索引不完整");

        List<Sample> samples = new ArrayList<>();
        byte[] header = Arrays.copyOf(data, data.length);
        int cursor = moov.body;
        while (cursor < moov.end) {
            Box track = box(data, cursor, moov.end);
            if (track == null) throw new IOException("视频轨道格式异常");
            cursor = track.end;
            if (!track.type.equals("trak")) continue;
            Box stbl = find(data, "stbl", track.body, track.end);
            if (stbl == null) continue;
            Box saiz = find(data, "saiz", stbl.body, stbl.end);
            if (saiz == null) continue; // 未加密的轨道
            Box saio = find(data, "saio", stbl.body, stbl.end);
            if (saio == null) throw new IOException("视频加密索引缺失");
            Box stsz = find(data, "stsz", stbl.body, stbl.end);
            if (stsz == null) throw new IOException("样本索引缺失");
            Box stsc = find(data, "stsc", stbl.body, stbl.end);
            if (stsc == null) throw new IOException("块索引缺失");
            Box chunks = find(data, "stco", stbl.body, stbl.end);
            if (chunks == null) chunks = find(data, "co64", stbl.body, stbl.end);
            if (chunks == null) throw new IOException("块偏移缺失");

            int n = count(data, stsz.body + 8, stsz.end);
            long defaultSize = u32(data, stsz.body + 4);
            if (defaultSize == 0L && stsz.body + 12 + (long) n * 4 > stsz.end)
                throw new IOException("样本索引截断");
            long[] sizes = new long[n];
            for (int i = 0; i < n; i++)
                sizes[i] = defaultSize > 0 ? defaultSize : u32(data, stsz.body + 12 + i * 4);

            int chunkCount = count(data, chunks.body + 4, chunks.end);
            int width = chunks.type.equals("co64") ? 8 : 4;
            if (chunks.body + 8 + (long) chunkCount * width > chunks.end)
                throw new IOException("块偏移截断");
            long[] offsets = new long[chunkCount];
            for (int i = 0; i < chunkCount; i++)
                offsets[i] = width == 8 ? i64(data, chunks.body + 8 + i * width)
                        : u32(data, chunks.body + 8 + i * width);

            int entryCount = count(data, stsc.body + 4, stsc.end);
            if (stsc.body + 8 + (long) entryCount * 12 > stsc.end || entryCount == 0)
                throw new IOException("块索引截断");
            long[] entryFirst = new long[entryCount];
            long[] entryCount2 = new long[entryCount];
            for (int i = 0; i < entryCount; i++) {
                entryFirst[i] = u32(data, stsc.body + 8 + i * 12);
                entryCount2[i] = u32(data, stsc.body + 12 + i * 12);
            }

            // ISO BMFF 辅助信息标志可能插入 8 字节的类型/参数对
            int sizeBase = saiz.body + 4 + ((i32(data, saiz.body) & 1) != 0 ? 8 : 0);
            if (sizeBase + 5 > saiz.end) throw new IOException("辅助索引截断");
            int auxDefault = u(data[sizeBase]);
            int auxCount = count(data, sizeBase + 1, saiz.end);
            if (auxCount != n || (auxDefault == 0 && sizeBase + 5 + n > saiz.end))
                throw new IOException("辅助索引数量不一致");
            int[] auxSizes = new int[n];
            for (int i = 0; i < n; i++)
                auxSizes[i] = auxDefault > 0 ? auxDefault : u(data[sizeBase + 5 + i]);

            int offsetBase = saio.body + 4 + ((i32(data, saio.body) & 1) != 0 ? 8 : 0);
            int offsetWidth = u(data[saio.body]) == 1 ? 8 : 4;
            if (count(data, offsetBase, saio.end) != 1 || offsetBase + 4 + offsetWidth > saio.end)
                throw new IOException("不支持的辅助索引布局");
            long aux = offsetWidth == 8 ? i64(data, offsetBase + 4) : u32(data, offsetBase + 4);
            long auxSum = 0;
            for (int s : auxSizes) auxSum += s;
            long auxEnd = aux + auxSum;
            if (aux < 0 || auxEnd > data.length) throw new IOException("辅助数据超出索引范围");

            int sampleIndex = 0;
            int entry = 0;
            for (int chunk = 0; chunk < offsets.length; chunk++) {
                while (entry + 1 < entryCount && entryFirst[entry + 1] <= chunk + 1) entry++;
                long cnt = entryCount2[entry];
                if (cnt > n - sampleIndex || entryFirst[entry] > chunk + 1)
                    throw new IOException("样本与块数量不一致");
                long position = offsets[chunk];
                for (int r = 0; r < cnt; r++) {
                    long length = sizes[sampleIndex];
                    int auxSize = auxSizes[sampleIndex];
                    if (position < 0 || length <= 0 || position > Long.MAX_VALUE - length || auxSize < 8)
                        throw new IOException("样本索引异常");
                    byte[] iv = new byte[16];
                    System.arraycopy(data, (int) aux, iv, 0, 8);
                    if (auxSize == 8) {
                        samples.add(new Sample(position, position + length, iv, 0));
                    } else {
                        if (auxSize < 10) throw new IOException("不支持的加密样本格式");
                        int subs = (u(data[(int) aux + 8]) << 8) | u(data[(int) aux + 9]);
                        if (auxSize != 10 + subs * 6) throw new IOException("加密子样本索引异常");
                        long offset = position;
                        long encrypted = 0;
                        for (int sub = 0; sub < subs; sub++) {
                            int at = (int) aux + 10 + sub * 6;
                            int clear = (u(data[at]) << 8) | u(data[at + 1]);
                            long size2 = u32(data, at + 2);
                            offset += clear;
                            if (offset + size2 > position + length)
                                throw new IOException("加密子样本越界");
                            if (size2 > 0) samples.add(new Sample(offset, offset + size2, iv, encrypted));
                            encrypted += size2;
                            offset += size2;
                        }
                        if (offset != position + length) throw new IOException("加密子样本长度异常");
                    }
                    position += length;
                    aux += auxSize;
                    sampleIndex++;
                }
            }
            if (sampleIndex != n) throw new IOException("视频样本不完整");

            // 保留 frma 里的原始编码（AVC/HEVC），把 encv/enca 改写回去、sinf 置为 free
            int at = stbl.body;
            while (at + 8 <= stbl.end) {
                Box sinf = find(data, "sinf", at, stbl.end);
                if (sinf == null) break;
                Box frma = find(data, "frma", sinf.body, sinf.end);
                if (frma == null) throw new IOException("原始编码格式缺失");
                if (frma.body + 4 > frma.end) throw new IOException("原始编码格式无效");
                byte[] original = Arrays.copyOfRange(data, frma.body, frma.body + 4);
                int entryAt = sinf.start - 1;
                while (entryAt >= stbl.body) {
                    String type = type4(data, entryAt);
                    if (type.equals("encv") || type.equals("enca")) {
                        System.arraycopy(original, 0, header, entryAt, 4);
                        break;
                    }
                    entryAt--;
                }
                header[sinf.start + 4] = 'f';
                header[sinf.start + 5] = 'r';
                header[sinf.start + 6] = 'e';
                header[sinf.start + 7] = 'e';
                Arrays.fill(header, sinf.body, sinf.end, (byte) 0);
                at = sinf.end;
            }
        }
        if (samples.isEmpty()) throw new IOException("视频加密索引不可用");
        List<Sample> sorted = new ArrayList<>(samples);
        sorted.sort((a, b) -> Long.compare(a.start, b.start));
        for (int i = 0; i + 1 < sorted.size(); i++)
            if (sorted.get(i).end > sorted.get(i + 1).start) throw new IOException("视频样本重叠");
        return new Prepared(header, sorted);
    }

    private static int count(byte[] data, int at, int limit) throws IOException {
        if (at + 4 > limit) throw new IOException("索引越界");
        long v = u32(data, at);
        if (v > 200000L) throw new IOException("索引数量过大");
        return (int) v;
    }

    // ───────────── decrypt：按样本 AES-CTR 解密 ─────────────

    public static byte[] decrypt(byte[] data, long start, byte[] key, Prepared prepared) {
        if (start < 0) throw new IllegalArgumentException("start<0");
        byte[] result = Arrays.copyOf(data, data.length);
        long end = start + data.length;
        // 命中改写后的文件头（0..headerEnd）直接用 prepare 的版本
        if (start < prepared.header.length) {
            int to = (int) Math.min(end, prepared.header.length);
            System.arraycopy(prepared.header, (int) start, result, 0, to - (int) start);
        }
        if (key == null) return result;
        List<Sample> samples = prepared.samples;
        // 二分找第一个 end > start 的样本
        int low = 0, high = samples.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (samples.get(mid).end <= start) low = mid + 1;
            else high = mid;
        }
        for (int i = low; i < samples.size(); i++) {
            Sample s = samples.get(i);
            if (s.start >= end) break;
            long begin = Math.max(start, s.start);
            long stop = Math.min(end, s.end);
            if (begin >= stop) continue;
            long relative = begin - s.start + s.encryptedOffset;
            int skip = (int) (relative % 16);
            // CTR 计数器 = IV + relative/16（mod 2^128）
            BigInteger counter = new BigInteger(1, s.iv)
                    .add(BigInteger.valueOf(relative / 16))
                    .and(BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE));
            byte[] counterBytes = counter.toByteArray();
            byte[] iv = new byte[16];
            int srcPos = Math.max(0, counterBytes.length - 16);
            int dstPos = Math.max(0, 16 - counterBytes.length);
            System.arraycopy(counterBytes, srcPos, iv, dstPos, counterBytes.length - srcPos);
            // 前面垫 skip 个零对齐密钥流，解密后丢弃前 skip 字节
            byte[] segment = Arrays.copyOfRange(result, (int) (begin - start), (int) (stop - start));
            byte[] padded = new byte[skip + segment.length];
            System.arraycopy(segment, 0, padded, skip, segment.length);
            byte[] decrypted = aesCtr(key, iv, padded);
            System.arraycopy(decrypted, skip, result, (int) (begin - start), segment.length);
        }
        return result;
    }

    private static byte[] aesCtr(byte[] key, byte[] iv, byte[] data) {
        try {
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(data);
        } catch (Exception e) {
            throw new IllegalArgumentException("CTR解密失败", e);
        }
    }
}
