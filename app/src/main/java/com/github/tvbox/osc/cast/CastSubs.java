package com.github.tvbox.osc.cast;

import java.net.Socket;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * v2.1.188：GENA 事件订阅表 + NOTIFY 推送（借鉴 LeanCast SubscriptionRegistry，
 * Apache-2.0，Java 重写）。
 *
 * 发送端靠 NOTIFY 学状态（不轮询）：收订阅但不推，手机端会僵在"连接中"。
 * 每 sid 严格 FIFO（SEQ 0,1,2…），慢订阅者不拖累健康订阅者。
 *
 * LastChange 双层转义：State 变量值本身是转义过的 XML 文档。
 */
public final class CastSubs {

    private static final class Sub {
        final String sid;
        final String service;               // "avt" / "rcs"
        final String callbackUrl;           // CALLBACK 头取第一个 <http://...>
        final long created;
        volatile long expiresAt;
        long seq = 0;
        int failures = 0;
        final ArrayQueue queue = new ArrayQueue();

        Sub(String service, String callbackUrl) {
            this.sid = "uuid:" + UUID.randomUUID();
            this.service = service;
            this.callbackUrl = callbackUrl;
            this.created = System.currentTimeMillis();
        }
    }

    /** 小型环形队列（每订阅者挂起事件上限 8，超出丢最旧）。 */
    private static final class ArrayQueue {
        private static final int CAP = 8;
        private final String[] buf = new String[CAP];
        private int head = 0, size = 0;

        synchronized void add(String s) {
            if (size == CAP) {
                head = (head + 1) % CAP;
                size--;
            }
            buf[(head + size) % CAP] = s;
            size++;
        }

        synchronized String poll() {
            if (size == 0) return null;
            String s = buf[head];
            head = (head + 1) % CAP;
            size--;
            return s;
        }
    }

    public static final int DEFAULT_TIMEOUT_SEC = 1800;
    private static final int MAX_SUBS = 32;
    private static final int MAX_FAILURES = 3;

    private final ConcurrentHashMap<String, Sub> mSubs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> mLastBody = new ConcurrentHashMap<>();

    /** 解析 TIMEOUT: Second-1800 / Second-infinite。 */
    public static int parseTimeout(String raw) {
        if (raw != null) {
            String t = raw.trim();
            if (t.toLowerCase().contains("infinite")) return DEFAULT_TIMEOUT_SEC * 4;
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("second[- ]?(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(t);
            if (m.find()) {
                try {
                    return Math.min(Math.max(60, Integer.parseInt(m.group(1))), DEFAULT_TIMEOUT_SEC * 4);
                } catch (Throwable ignored) {
                }
            }
        }
        return DEFAULT_TIMEOUT_SEC;
    }

    /** 解析 CALLBACK 头 <http://192.168.x.x:port/callback> 取首个。 */
    public static String parseCallback(String raw) {
        if (raw == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("<(http://[^>]+)>").matcher(raw);
        return m.find() ? m.group(1) : null;
    }

    /** 新订阅 → sid；容量满淘汰最旧。 */
    public synchronized String subscribe(String service, String callbackUrl, int timeoutSec) {
        pruneExpired();
        while (mSubs.size() >= MAX_SUBS) {
            Sub oldest = null;
            for (Sub s : mSubs.values()) {
                if (oldest == null || s.created < oldest.created) oldest = s;
            }
            if (oldest == null) break;
            mSubs.remove(oldest.sid);
        }
        Sub sub = new Sub(service, callbackUrl);
        sub.expiresAt = System.currentTimeMillis() + timeoutSec * 1000L;
        mSubs.put(sub.sid, sub);
        return sub.sid;
    }

    /** 续订（SUBSCRIBE 带 SID）。 */
    public boolean renew(String sid, int timeoutSec) {
        Sub sub = mSubs.get(sid);
        if (sub == null) return false;
        sub.expiresAt = System.currentTimeMillis() + timeoutSec * 1000L;
        return true;
    }

    /** 退订。 */
    public boolean unsubscribe(String sid) {
        return sid != null && mSubs.remove(sid) != null;
    }

    public void shutdown() {
        mSubs.clear();
    }

    /** 推送（相同 body 去重——单纯重发白烧 SEQ 号）。 */
    public void publish(String service, String body) {
        pruneExpired();
        String prev = mLastBody.put(service, body);
        if (body.equals(prev)) return;   // 未变化不推
        List<Sub> targets = new ArrayList<>();
        for (Sub s : mSubs.values()) {
            if (s.service.equals(service)) targets.add(s);
        }
        for (Sub s : targets) {
            s.queue.add(body);
            deliver(s);
        }
    }

    /** 订阅成功后的首事件（SEQ 0，UPnP 规范强制）。 */
    public void publishInitial(String sid, String body) {
        Sub sub = mSubs.get(sid);
        if (sub == null) return;
        sub.queue.add(body);
        deliver(sub);
    }

    /** 每订阅者串行 drain（简单起见同步投递，队列小 + 超时短，不堵 SOAP 线程另起线程）。 */
    private void deliver(final Sub sub) {
        Thread t = new Thread(() -> {
            String body;
            while ((body = sub.queue.poll()) != null) {
                if (!mSubs.containsKey(sub.sid)) return;
                boolean ok = post(sub.callbackUrl, sub.sid, sub.seq, body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                if (ok) {
                    sub.seq++;
                    sub.failures = 0;
                } else {
                    sub.failures++;
                    if (sub.failures >= MAX_FAILURES) {
                        mSubs.remove(sub.sid);
                        return;
                    }
                }
            }
        }, "fftv-gena-" + sub.service);
        t.setDaemon(true);
        t.start();
    }

    /** 原生 socket 发 NOTIFY（HttpURLConnection 不认 NOTIFY 动词）。 */
    private static boolean post(String url, String sid, long seq, byte[] body) {
        Socket sock = null;
        try {
            java.net.URI uri = java.net.URI.create(url);
            String host = uri.getHost();
            if (host == null) return false;
            int port = uri.getPort() > 0 ? uri.getPort() : 80;
            String path = uri.getRawPath() == null || uri.getRawPath().isEmpty()
                    ? "/" : uri.getRawPath();
            if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
            sock = new Socket();
            sock.connect(new java.net.InetSocketAddress(host, port), 2000);
            sock.setSoTimeout(2000);
            String head = "NOTIFY " + path + " HTTP/1.1\r\n" +
                    "HOST: " + host + ":" + port + "\r\n" +
                    "CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\n" +
                    "NT: upnp:event\r\n" +
                    "NTS: upnp:propchange\r\n" +
                    "SID: " + sid + "\r\n" +
                    "SEQ: " + seq + "\r\n" +
                    "CONTENT-LENGTH: " + body.length + "\r\n" +
                    "CONNECTION: close\r\n\r\n";
            java.io.OutputStream os = sock.getOutputStream();
            os.write(head.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            os.write(body);
            os.flush();
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(sock.getInputStream()));
            String status = r.readLine();
            return status != null && status.contains(" 200");
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (sock != null) sock.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void pruneExpired() {
        long now = System.currentTimeMillis();
        Iterator<java.util.Map.Entry<String, Sub>> it = mSubs.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().expiresAt <= now) it.remove();
        }
    }

    // ═══════════════ LastChange 事件体 ═══════════════

    private static final String PROPSET_NS = "urn:schemas-upnp-org:event-1-0";
    private static final String AVT_NS = "urn:schemas-upnp-org:metadata-1-0/AVT/";
    private static final String RCS_NS = "urn:schemas-upnp-org:metadata-1-0/RCS/";

    /** AVTransport 事件（状态/时长/URI/可用动作）。 */
    public static String lastChangeAvt(CastSession session) {
        String state = session.state();
        String actions = actionsFor(state);
        String inner = "<Event xmlns=\"" + AVT_NS + "\"><InstanceID val=\"0\">" +
                "<TransportState val=\"" + state + "\"/>" +
                "<TransportStatus val=\"OK\"/>" +
                "<TransportPlaySpeed val=\"1\"/>" +
                "<CurrentTrackURI val=\"" + CastSoap.escape(session.currentUri()) + "\"/>" +
                "<CurrentTrackDuration val=\"" + CastSoap.renderHms(session.durationMs()) + "\"/>" +
                "<CurrentMediaDuration val=\"" + CastSoap.renderHms(session.durationMs()) + "\"/>" +
                "<CurrentTransportActions val=\"" + CastSoap.escape(actions) + "\"/>" +
                "</InstanceID></Event>";
        return propertyset(inner);
    }

    /** RenderingControl 事件（音量/静音）。 */
    public static String lastChangeRcs(int volume, boolean mute) {
        String inner = "<Event xmlns=\"" + RCS_NS + "\"><InstanceID val=\"0\">" +
                "<Volume channel=\"Master\" val=\"" + volume + "\"/>" +
                "<Mute channel=\"Master\" val=\"" + (mute ? 1 : 0) + "\"/>" +
                "</InstanceID></Event>";
        return propertyset(inner);
    }

    private static String propertyset(String innerEvent) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n" +
                "<e:propertyset xmlns:e=\"" + PROPSET_NS + "\">" +
                "<e:property><LastChange>" + CastSoap.escape(innerEvent) + "</LastChange></e:property>" +
                "</e:propertyset>";
    }

    private static String actionsFor(String state) {
        if (CastSession.S_PLAYING.equals(state)) return "Play,Pause,Stop,Seek";
        if (CastSession.S_PAUSED.equals(state)) return "Play,Stop,Seek";
        if (CastSession.S_TRANSITIONING.equals(state)) return "Stop";
        if (CastSession.S_STOPPED.equals(state)) return "Play,Seek";
        return "Play";
    }
}
