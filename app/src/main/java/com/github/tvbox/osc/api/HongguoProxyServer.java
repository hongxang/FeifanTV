package com.github.tvbox.osc.api;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * ═══════════════════════════════════════════════════════════════
 * 红果加密流·本地解密代理（v2.1.21）
 * ═══════════════════════════════════════════════════════════════
 *
 * 播放器请求 http://127.0.0.1:<port>/hg/<id>，代理按 Range 从红果 CDN 拉加密分段，
 * 用 HongguoMediaCrypto 解密后回给播放器——播放器看到的是改写过容器头的普通 MP4
 * （encv 已改回 avc1/hev1），正常解码出画面。加密流从此原生播放，不再落 WebView。
 *
 * 拉流请求头与 N3urda/hongguoTV 的 RemoteVideo.kt 完全一致（真机可用配方）：
 *   User-Agent = 红果App UA；Referer = https://novel.snssdk.com/；要求 HTTP 206。
 *
 * v2.1.99 曾为 DLNA 投屏改绑全接口（0.0.0.0）并加 toLanUrl()；
 * v2.1.102 投屏取消后已回退：仅绑 127.0.0.1 回环，不再对局域网暴露。
 *
 * v2.1.121 方案A：新增 /hgf/<id> 本地明文文件模式（HongguoWebPlay 全片下载
 * 解密合并后的成品注册进来，FileEntry 直读磁盘）——Conn 原有 Range/HEAD/206
 * 逻辑双路复用，播放器零改动；文件生命周期归 HongguoWebPlay 缓存管理，本类
 * LRU 只挪条目不删盘。
 *
 * 许可证：方案移植自 N3urda/hongguoTV（GPL-3.0，源自 drpys 22261ad）。
 * ═══════════════════════════════════════════════════════════════
 */
public final class HongguoProxyServer {

    private HongguoProxyServer() {
    }

    private static final Object LOCK = new Object();
    private static ServerSocket server = null;
    private static int port = -1;
    private static volatile boolean accepting = false;
    private static final LinkedHashMap<String, StreamEntry> STREAMS = new LinkedHashMap<>();
    private static final int MAX_STREAMS = 4;
    /** v2.1.121 方案A：本地明文文件流（/hgf/<id>）；条目 LRU 上限 8 */
    private static final LinkedHashMap<String, FileEntry> FILES = new LinkedHashMap<>();
    private static final int MAX_FILES = 8;

    /** 注册一条加密流（同步 prepare：拉头+解析索引），成功返回本地代理地址 */
    public static String register(String cdnUrl, byte[] key) throws IOException {
        synchronized (LOCK) {
            ensureServerLocked();
        }
        StreamEntry entry = new StreamEntry(cdnUrl, key);
        entry.prepare(); // 失败直接抛异常，调用方自行降级
        String id = Long.toHexString(System.nanoTime()) + Long.toHexString(Double.doubleToLongBits(Math.random()));
        synchronized (LOCK) {
            STREAMS.put(id, entry);
            while (STREAMS.size() > MAX_STREAMS) {
                Iterator<String> it = STREAMS.keySet().iterator();
                if (it.hasNext()) {
                    StreamEntry old = STREAMS.get(it.next());
                    it.remove();
                    if (old != null) old.close();
                }
            }
        }
        return "http://127.0.0.1:" + port + "/hg/" + id;
    }

    /** v2.1.121 方案A：注册本地明文文件（直读磁盘，不解密），成功返回本地代理地址 */
    public static String registerFile(File f) throws IOException {
        if (f == null || !f.isFile() || f.length() <= 0) throw new IOException("本地媒体文件不存在");
        synchronized (LOCK) {
            ensureServerLocked();
            String id = Long.toHexString(System.nanoTime()) + Long.toHexString(Double.doubleToLongBits(Math.random()));
            FILES.put(id, new FileEntry(f));
            while (FILES.size() > MAX_FILES) {
                Iterator<String> it = FILES.keySet().iterator();
                if (it.hasNext()) {
                    FileEntry old = FILES.get(it.next());
                    it.remove();
                    if (old != null) old.close();
                }
            }
            return "http://127.0.0.1:" + port + "/hgf/" + id;
        }
    }

    /** v2.1.121：已注册本地文件的 URL（LRU touch）；未注册返回 null（调用方重新 registerFile） */
    public static String fileUrl(String id) {
        if (id == null || id.isEmpty()) return null;
        synchronized (LOCK) {
            FileEntry e = FILES.remove(id);
            if (e == null) return null;
            FILES.put(id, e);   // touch LRU 尾
            return "http://127.0.0.1:" + port + "/hgf/" + id;
        }
    }

    /** Activity onDestroy 调用：关服务、取消全部在途请求 */
    public static void stopAll() {
        synchronized (LOCK) {
            for (StreamEntry e : STREAMS.values()) e.close();
            STREAMS.clear();
            for (FileEntry e : FILES.values()) e.close();
            FILES.clear();
            accepting = false;
            try {
                if (server != null) server.close();
            } catch (Throwable ignored) {
            }
            server = null;
            port = -1;
        }
    }

    private static void ensureServerLocked() throws IOException {
        if (server != null && !server.isClosed()) return;
        // 仅绑回环（127.0.0.1）：本机播放器专用，不对局域网暴露（v2.1.99 投屏改绑全接口，v2.1.102 回退）
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        port = server.getLocalPort();
        accepting = true;
        Thread acceptor = new Thread(() -> {
            while (accepting) {
                try {
                    Socket socket = server.accept();
                    socket.setSoTimeout(45000);
                    new Thread(new Conn(socket)).start();
                } catch (Throwable t) {
                    if (accepting) {
                        try {
                            Thread.sleep(200);
                        } catch (InterruptedException ignored) {
                            return;
                        }
                    }
                }
            }
        }, "hg-proxy-accept");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    // ═══════════════ 单条流（RemoteVideo.kt 的移植） ═══════════════

    private static final class StreamEntry {
        final String url;
        final byte[] key;
        final OkHttpClient http;
        final Set<okhttp3.Call> calls = Collections.synchronizedSet(new HashSet<okhttp3.Call>());
        volatile long total = 0;
        volatile byte[] prefix = new byte[0];
        HongguoMediaCrypto.Prepared prepared;

        StreamEntry(String url, byte[] key) {
            this.url = url;
            this.key = key;
            this.http = new OkHttpClient.Builder()
                    .connectTimeout(java.util.concurrent.TimeUnit.SECONDS.toMillis(15), java.util.concurrent.TimeUnit.MILLISECONDS)
                    .readTimeout(java.util.concurrent.TimeUnit.SECONDS.toMillis(30), java.util.concurrent.TimeUnit.MILLISECONDS)
                    .callTimeout(java.util.concurrent.TimeUnit.SECONDS.toMillis(45), java.util.concurrent.TimeUnit.MILLISECONDS)
                    .build();
        }

        private static final class Range {
            final byte[] bytes;
            final long total;

            Range(byte[] bytes, long total) {
                this.bytes = bytes;
                this.total = total;
            }
        }

        /** 从 CDN 拉一个分段（206 强制） */
        Range range(long start, long end) throws IOException {
            if (end - start >= 8L * 1024 * 1024) throw new IOException("分段过大");
            Request request = new Request.Builder().url(url)
                    .header("User-Agent", HongguoStreamResolver.VIDEO_UA)
                    .header("Referer", "https://novel.snssdk.com/")
                    .header("Range", "bytes=" + start + "-" + end)
                    .header("Accept-Encoding", "identity")
                    .build();
            okhttp3.Call call = http.newCall(request);
            calls.add(call);
            try {
                Response response = call.execute();
                if (response.code() != 206) {
                    String cl = response.header("Content-Length", "?");
                    response.close();
                    throw new IOException("CDN不支持分段(HTTP " + response.code() + " len=" + cl + ")");
                }
                String contentRange = response.header("Content-Range", "");
                Matcher m = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)").matcher(contentRange);
                if (!m.matches()) {
                    response.close();
                    throw new IOException("分段响应异常: " + contentRange);
                }
                long begin = Long.parseLong(m.group(1));
                long finish = Long.parseLong(m.group(2));
                long full = Long.parseLong(m.group(3));
                long last = Math.min(end, full - 1);
                if (begin != start || finish != last || full <= 0) {
                    response.close();
                    throw new IOException("分段范围不匹配");
                }
                if (total != 0 && full != total) {
                    response.close();
                    throw new IOException("视频资源已变化");
                }
                ResponseBody body = response.body();
                if (body == null) {
                    response.close();
                    throw new IOException("视频分段为空");
                }
                byte[] bytes = readAll(body.byteStream(), (int) (last - start + 1));
                response.close();
                return new Range(bytes, full);
            } finally {
                calls.remove(call);
            }
        }

        /** prepare：拉头部 → 解析加密索引 → 改写容器头（N3urda RemoteVideo.prepare 移植） */
        void prepare() throws IOException {
            Range first = range(0, 256L * 1024 - 1);
            total = first.total;
            prefix = first.bytes;
            int end = HongguoMediaCrypto.headerEnd(prefix, total);
            byte[] header;
            if (end > prefix.length) {
                header = concat(prefix, range(prefix.length, end - 1L).bytes);
            } else {
                header = Arrays.copyOf(prefix, end);
            }
            prepared = HongguoMediaCrypto.prepare(header, key);
            for (HongguoMediaCrypto.Sample s : prepared.samples) {
                if (s.end > total) throw new IOException("视频样本超出资源大小");
            }
        }

        /** 播放器读：命中缓存直接用，缺的从 CDN 拉，解密后返回（绝对偏移解密） */
        byte[] read(long start, int length) throws IOException {
            if (length < 1 || length > 1024 * 1024 || start < 0) throw new IOException("读取参数异常");
            if (start >= total) return new byte[0];
            long end = Math.min(total, start + length);
            byte[] cached = prefix;
            int available = (int) Math.max(0, Math.min(end, cached.length) - start);
            byte[] first = available > 0 ? Arrays.copyOfRange(cached, (int) start, (int) start + available) : new byte[0];
            byte[] raw;
            if (start + available < end) {
                raw = concat(first, range(start + available, end - 1).bytes);
            } else {
                raw = first;
            }
            return HongguoMediaCrypto.decrypt(raw, start, key, prepared);
        }

        void close() {
            synchronized (calls) {
                for (okhttp3.Call c : calls) {
                    try {
                        c.cancel();
                    } catch (Throwable ignored) {
                    }
                }
                calls.clear();
            }
        }
    }

    // ═══════════════ 本地明文文件流（v2.1.121 方案A，synchronized 读保句柄安全） ═══════════════

    private static final class FileEntry {
        final File file;
        final long total;
        private RandomAccessFile raf;

        FileEntry(File file) throws IOException {
            this.file = file;
            this.total = file.length();
        }

        /** 播放器读：绝对偏移直读磁盘（文件长度在注册时定格，删盘后读到 EOF 自然终止） */
        synchronized byte[] read(long start, int length) throws IOException {
            if (length < 1 || start < 0) throw new IOException("读取参数异常");
            if (start >= total) return new byte[0];
            long end = Math.min(total, start + length);
            int want = (int) (end - start);
            if (raf == null) raf = new RandomAccessFile(file, "r");
            raf.seek(start);
            byte[] b = new byte[want];
            int done = 0;
            while (done < want) {
                int n = raf.read(b, done, want - done);
                if (n < 0) break;
                done += n;
            }
            return done == want ? b : Arrays.copyOf(b, done);
        }

        synchronized void close() {
            if (raf != null) {
                try {
                    raf.close();
                } catch (Throwable ignored) {
                }
                raf = null;
            }
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static byte[] readAll(InputStream in, int want) throws IOException {
        byte[] out = new byte[want];
        int done = 0;
        try {
            while (done < want) {
                int n = in.read(out, done, want - done);
                if (n < 0) break;
                done += n;
            }
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
        if (done != want) return Arrays.copyOf(out, done);
        return out;
    }

    // ═══════════════ HTTP 连接处理（支持 Range / HEAD） ═══════════════

    private static final class Conn implements Runnable {
        private final Socket socket;

        Conn(Socket socket) {
            this.socket = socket;
        }

        @Override
        public void run() {
            try {
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
                String requestLine = in.readLine();
                if (requestLine == null) return;
                String[] parts = requestLine.split(" ");
                if (parts.length < 2) return;
                String method = parts[0];
                String path = parts[1];
                String rangeHeader = null;
                String line;
                while ((line = in.readLine()) != null && !line.isEmpty()) {
                    int c = line.indexOf(':');
                    if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("range"))
                        rangeHeader = line.substring(c + 1).trim();
                }
                String id;
                boolean isFile;
                if (path.startsWith("/hgf/")) {          // v2.1.121 方案A本地文件
                    isFile = true;
                    id = path.substring(5);
                } else if (path.startsWith("/hg/")) {
                    isFile = false;
                    id = path.substring(4);
                } else {
                    isFile = false;
                    id = path;
                }
                int q = id.indexOf('?');
                if (q >= 0) id = id.substring(0, q);

                OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);
                StreamEntry entry = null;
                FileEntry fileEntry = null;
                synchronized (LOCK) {
                    if (isFile) fileEntry = FILES.get(id);
                    else entry = STREAMS.get(id);
                }
                if (entry == null && fileEntry == null) {
                    writeResponse(out, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n", true);
                    return;
                }
                long total = entry != null ? entry.total : fileEntry.total;
                if (total <= 0) {
                    writeResponse(out, "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n", true);
                    return;
                }
                long start = 0;
                long endByte = total - 1;
                boolean partial = false;
                if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                    String spec = rangeHeader.substring(6).trim();
                    int dash = spec.indexOf('-');
                    try {
                        if (dash > 0) {
                            start = Long.parseLong(spec.substring(0, dash).trim());
                            if (dash + 1 < spec.length())
                                endByte = Long.parseLong(spec.substring(dash + 1).trim());
                        } else if (dash == 0) { // 后缀范围 bytes=-N
                            long n = Long.parseLong(spec.substring(1).trim());
                            start = Math.max(0, total - n);
                            endByte = total - 1;
                        }
                        if (start < 0) start = 0;
                        if (endByte >= total) endByte = total - 1;
                        partial = true;
                    } catch (NumberFormatException e) {
                        start = 0;
                        endByte = total - 1;
                        partial = false;
                    }
                }
                if (start > endByte) {
                    writeResponse(out, "HTTP/1.1 416 Range Not Satisfiable\r\n"
                            + "Content-Range: bytes */" + total + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n", true);
                    return;
                }
                long len = endByte - start + 1;
                StringBuilder head = new StringBuilder();
                head.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
                if (partial)
                    head.append("Content-Range: bytes ").append(start).append('-').append(endByte)
                            .append('/').append(total).append("\r\n");
                head.append("Content-Length: ").append(len).append("\r\n");
                head.append("Content-Type: video/mp4\r\n");
                head.append("Accept-Ranges: bytes\r\n");
                head.append("Connection: close\r\n\r\n");
                writeResponse(out, head.toString(), true);
                if (method.equalsIgnoreCase("HEAD")) return;

                final int chunk = 256 * 1024;
                long pos = start;
                while (pos <= endByte) {
                    int want = (int) Math.min(chunk, endByte - pos + 1);
                    byte[] block = entry != null ? entry.read(pos, want) : fileEntry.read(pos, want);
                    if (block == null || block.length == 0) break;
                    out.write(block, 0, block.length);
                    pos += block.length;
                }
                out.flush();
            } catch (Throwable ignored) {
                // 播放器中断/断开属正常（IJK 探测后关连接），静默
            } finally {
                try {
                    socket.close();
                } catch (Throwable ignored) {
                }
            }
        }

        private static void writeResponse(OutputStream out, String text, boolean flush) throws IOException {
            out.write(text.getBytes(StandardCharsets.ISO_8859_1));
            if (flush) out.flush();
        }
    }
}
