package com.github.tvbox.osc.cast;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * v2.1.188：DLNA 控制面 HTTP 服务器（借鉴 LeanCast ControlServer，Apache-2.0，
 * Java 重写）。手写 socket 而非 NanoHTTPD/AndServer：SUBSCRIBE/UNSUBSCRIBE
 * 动词它们都不认（AndServer 注解路由也难挂 SOAP）。
 *
 * 路由：
 *   GET  /desc.xml, /scpd/avt.xml, /scpd/rcs.xml, /scpd/cmn.xml
 *   POST /ctl/avt|rcs|cmn      —— SOAP 控制（SetAVTransportURI/Play/Pause/...）
 *   SUBSCRIBE|UNSUBSCRIBE /evt/avt|rcs —— GENA 事件订阅
 */
public class CastHttpServer {

    public interface Handler {
        /** 设备描述 XML。 */
        String deviceXml();

        /** 三份 SCPD。 */
        String scpdAvt();

        String scpdRcs();

        String scpdCmn();

        /** SOAP 控制：返回响应体（XML）；null=401 Invalid Action。 */
        String onControl(String serviceSeg, String soapActionHeader, String soapBody, String senderHost);

        /** GENA：返回 sid（SUBSCRIBE 新订阅），null=拒绝。 */
        String onSubscribe(String serviceSeg, String callbackHeader, String timeoutHeader);

        /** GENA：续订。 */
        boolean onRenew(String sid, String timeoutHeader);

        /** GENA：退订。 */
        boolean onUnsubscribe(String sid);
    }

    private volatile ServerSocket mServer;
    private volatile boolean mRunning;
    private volatile int mBoundPort;
    private final Handler mHandler;
    private final ThreadPoolExecutor mWorkers;

    public CastHttpServer(Handler handler) {
        mHandler = handler;
        AtomicInteger seq = new AtomicInteger(1);
        mWorkers = new ThreadPoolExecutor(2, 6, 15, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(64),
                r -> {
                    Thread t = new Thread(r, "fftv-cast-http-" + seq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                });
        mWorkers.allowCoreThreadTimeOut(true);
    }

    /** 绑定 preferred（失败退随机端口）；返回真实端口，-1=失败。 */
    public int start(int preferredPort) {
        ServerSocket s = bind(preferredPort);
        if (s == null) s = bind(0);
        if (s == null) return -1;
        mServer = s;
        mBoundPort = s.getLocalPort();
        mRunning = true;
        final ServerSocket sock = s;
        Thread t = new Thread(() -> acceptLoop(sock), "fftv-cast-accept");
        t.setDaemon(true);
        t.start();
        return mBoundPort;
    }

    public int boundPort() {
        return mBoundPort;
    }

    public void stop() {
        mRunning = false;
        try {
            if (mServer != null) mServer.close();
        } catch (Throwable ignored) {
        }
        mServer = null;
        mWorkers.shutdownNow();
    }

    private static ServerSocket bind(int port) {
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(port), 16);
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    private void acceptLoop(ServerSocket server) {
        while (mRunning) {
            try {
                Socket client = server.accept();
                try {
                    mWorkers.execute(() -> serve(client));
                } catch (Throwable saturated) {
                    try {
                        client.close();
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable t) {
                if (mRunning) break;
            }
        }
    }

    private static final int MAX_BODY = 512 * 1024;
    private static final int SOCKET_TIMEOUT_MS = 10000;

    private void serve(Socket client) {
        try {
            client.setSoTimeout(SOCKET_TIMEOUT_MS);
            InputStream in = new BufferedInputStream(client.getInputStream());
            String head = readHead(in);
            if (head == null) return;
            String[] lines = head.split("\r\n");
            String[] requestLine = lines[0].split(" ");
            if (requestLine.length < 2) {
                respond(client, 400, "text/plain", "bad request".getBytes());
                return;
            }
            String method = requestLine[0].toUpperCase(Locale.US);
            String path = requestLine[1];
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c > 0) {
                    headers.put(lines[i].substring(0, c).trim().toLowerCase(Locale.US),
                            lines[i].substring(c + 1).trim());
                }
            }
            int len = 0;
            try {
                String cl = headers.get("content-length");
                if (cl != null) len = Math.max(0, Integer.parseInt(cl));
            } catch (Throwable ignored) {
            }
            if (len > MAX_BODY) {
                respond(client, 413, "text/plain", new byte[0]);
                return;
            }
            String body = len > 0 ? new String(readBody(in, len), java.nio.charset.StandardCharsets.UTF_8) : "";
            String senderHost = client.getInetAddress() == null ? null : client.getInetAddress().getHostAddress();

            dispatch(client, method, path, headers, body, senderHost);
        } catch (Throwable ignored) {
        } finally {
            try {
                client.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void dispatch(Socket client, String method, String path,
                          Map<String, String> headers, String body, String senderHost) {
        try {
            if ("GET".equals(method) || "HEAD".equals(method)) {
                String xml;
                switch (path) {
                    case "":
                    case "/desc.xml":
                        xml = mHandler.deviceXml();
                        break;
                    case "/scpd/avt.xml":
                        xml = mHandler.scpdAvt();
                        break;
                    case "/scpd/rcs.xml":
                        xml = mHandler.scpdRcs();
                        break;
                    case "/scpd/cmn.xml":
                        xml = mHandler.scpdCmn();
                        break;
                    default:
                        respond(client, 404, "text/plain", new byte[0]);
                        return;
                }
                respond(client, 200, "text/xml; charset=\"utf-8\"",
                        xml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                return;
            }
            if ("POST".equals(method) && path.startsWith("/ctl/")) {
                String seg = path.substring("/ctl/".length());
                String resp = mHandler.onControl(seg, headers.get("soapaction"), body, senderHost);
                if (resp == null) {
                    // UPnP §3.2.2：SOAP 错误走 HTTP 500
                    respond(client, 500, "text/xml; charset=\"utf-8\"",
                            CastSoap.fault(401, "Invalid Action").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                } else {
                    respond(client, 200, "text/xml; charset=\"utf-8\"",
                            resp.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                return;
            }
            if (("SUBSCRIBE".equals(method) || "UNSUBSCRIBE".equals(method))
                    && path.startsWith("/evt/")) {
                String seg = path.substring("/evt/".length());
                String sid = headers.get("sid");
                if ("UNSUBSCRIBE".equals(method)) {
                    mHandler.onUnsubscribe(sid);
                    respond(client, 200, "text/plain", new byte[0]);
                    return;
                }
                if (sid != null && !sid.isEmpty()) {
                    // 续订
                    boolean ok = mHandler.onRenew(sid, headers.get("timeout"));
                    if (ok) {
                        respondSubscribed(client, sid, headers.get("timeout"));
                    } else {
                        respond(client, 412, "text/plain", new byte[0]);
                    }
                    return;
                }
                String newSid = mHandler.onSubscribe(seg, headers.get("callback"), headers.get("timeout"));
                if (newSid == null) {
                    respond(client, 412, "text/plain", new byte[0]);
                    return;
                }
                respondSubscribed(client, newSid, headers.get("timeout"));
                return;
            }
            respond(client, 405, "text/plain", new byte[0]);
        } catch (Throwable t) {
            try {
                respond(client, 500, "text/plain", new byte[0]);
            } catch (Throwable ignored) {
            }
        }
    }

    private void respondSubscribed(Socket client, String sid, String timeoutHeader) throws Exception {
        int timeout = CastSubs.parseTimeout(timeoutHeader);
        String head = "HTTP/1.1 200 OK\r\n" +
                "DATE: " + rfc1123() + "\r\n" +
                "SERVER: " + CastServer.get().serverToken() + "\r\n" +
                "SID: " + sid + "\r\n" +
                "TIMEOUT: Second-" + timeout + "\r\n" +
                "CONTENT-LENGTH: 0\r\n" +
                "CONNECTION: close\r\n\r\n";
        OutputStream os = client.getOutputStream();
        os.write(head.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        os.flush();
    }

    private void respond(Socket client, int status, String contentType, byte[] body) throws Exception {
        String statusText = status == 200 ? "OK"
                : status == 400 ? "Bad Request"
                : status == 404 ? "Not Found"
                : status == 405 ? "Method Not Allowed"
                : status == 412 ? "Precondition Failed"
                : status == 413 ? "Payload Too Large"
                : status == 500 ? "Internal Server Error"
                : "Error";
        ByteArrayOutputStream buf = new ByteArrayOutputStream(body.length + 256);
        String head = "HTTP/1.1 " + status + " " + statusText + "\r\n" +
                "SERVER: " + CastServer.get().serverToken() + "\r\n" +
                "CONTENT-TYPE: " + contentType + "\r\n" +
                "CONTENT-LENGTH: " + body.length + "\r\n" +
                "CONNECTION: close\r\n\r\n";
        buf.write(head.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        buf.write(body);
        OutputStream os = client.getOutputStream();
        os.write(buf.toByteArray());
        os.flush();
    }

    private static String rfc1123() {
        return new java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US) {{
            setTimeZone(java.util.TimeZone.getTimeZone("GMT"));
        }}.format(new java.util.Date());
    }

    /** 读到 \r\n\r\n 为止（返回不含结尾空行的头文本）；超长/断流返回 null。 */
    private static String readHead(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
        int a = -1, b = -1, c2 = -1;
        int r;
        while ((r = in.read()) != -1) {
            buf.write(r);
            if (a == '\r' && b == '\n' && c2 == '\r' && r == '\n') {
                byte[] data = buf.toByteArray();
                return new String(data, 0, data.length - 4,
                        java.nio.charset.StandardCharsets.ISO_8859_1);
            }
            a = b;
            b = c2;
            c2 = r;
            if (buf.size() > 16384) return null;
        }
        return null;
    }

    private static byte[] readBody(InputStream in, int len) throws Exception {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r <= 0) break;
            off += r;
        }
        return buf;
    }
}
