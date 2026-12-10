package com.github.tvbox.osc.cast;

import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * v2.1.188：SSDP 网络代理（借鉴 LeanCast SsdpAgent，Apache-2.0，Java 重写）。
 *
 * 加入组播组 239.255.255.250:1900：收 M-SEARCH → MX 内随机延迟单播回包
 * （双发冗余防 Wi-Fi 丢包）；周期 NOTIFY alive（30s）保持被动监听者的
 * 缓存新鲜。开机 Wi-Fi 未就绪时（BOOT 早于 DHCP）由 CastServer 重试 rebind。
 */
public class SsdpAgent {

    public static final String GROUP = "239.255.255.250";
    public static final int PORT = 1900;
    private static final byte[] GROUP_BYTES = {(byte) 239, (byte) 255, (byte) 255, (byte) 250};
    private static final int ALIVE_INTERVAL_SEC = 30;
    private static final int REPLY_REDUNDANCY_GAP_MS = 200;

    public interface Callbacks {
        String locationUrl();   // http://lan-ip:port/desc.xml，无 LAN IP 返回 null（不广播 0.0.0.0）

        String uuid();          // uuid:xxxx 持久化

        String serverToken();   // OS/1.0 UPnP/1.0 Product/1.0
    }

    private final Callbacks mCb;
    private volatile boolean mRunning;
    private volatile MulticastSocket mSocket;
    private Thread mListenThread;
    private final ScheduledExecutorService mScheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "fftv-ssdp");
                t.setDaemon(true);
                return t;
            });

    public SsdpAgent(Callbacks cb) {
        mCb = cb;
    }

    public void start() {
        if (mRunning) return;
        mRunning = true;
        try {
            InetAddress group = InetAddress.getByAddress(GROUP_BYTES);
            mScheduler.execute(() -> {
                openSocket(group);
                aliveBurst(group);
            });
            mListenThread = new Thread(() -> listenLoop(group), "fftv-ssdp-listen");
            mListenThread.setDaemon(true);
            mListenThread.start();
            mScheduler.scheduleAtFixedRate(() -> {
                try {
                    multicast(aliveMessages(), group);
                } catch (Throwable ignored) {
                }
            }, ALIVE_INTERVAL_SEC, ALIVE_INTERVAL_SEC, TimeUnit.SECONDS);
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("Cast ssdp启动失败: " + t);
        }
    }

    public void stop() {
        if (!mRunning) return;
        mRunning = false;
        try {
            InetAddress group = InetAddress.getByAddress(GROUP_BYTES);
            MulticastSocket sock = mSocket;
            if (sock != null && !sock.isClosed()) {
                for (byte[] b : byebyeMessages()) {
                    try {
                        sock.send(new DatagramPacket(b, b.length, group, PORT));
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        mScheduler.shutdownNow();
        if (mListenThread != null) mListenThread.interrupt();
        try {
            if (mSocket != null) mSocket.close();
        } catch (Throwable ignored) {
        }
        mSocket = null;
    }

    /** 网络 IP 变化后重绑并立刻再广播（CastServer 监听网络回调触发）。 */
    public void rebind() {
        if (!mRunning) return;
        try {
            InetAddress group = InetAddress.getByAddress(GROUP_BYTES);
            mScheduler.execute(() -> {
                openSocket(group, true);
                aliveBurst(group);
            });
        } catch (Throwable ignored) {
        }
    }

    private void listenLoop(InetAddress group) {
        byte[] buf = new byte[2048];
        while (mRunning) {
            MulticastSocket sock = mSocket;
            if (sock == null || sock.isClosed()) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    if (!mRunning) break;
                }
                if (mRunning) openSocket(group);
                continue;
            }
            try {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                sock.receive(packet);
                if (packet.getAddress().isLoopbackAddress()) continue;
                byte[] copy = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), 0, copy, 0, packet.getLength());
                handlePacket(copy, packet.getAddress(), packet.getPort());
            } catch (Throwable ignored) {
                if (!mRunning) break;
            }
        }
    }

    private void handlePacket(byte[] data, InetAddress from, int fromPort) {
        try {
            String msg = new String(data, java.nio.charset.StandardCharsets.US_ASCII);
            if (!msg.startsWith("M-SEARCH")) return;
            String st = headerValue(msg, "ST");
            if (st == null || st.isEmpty()) return;
            String mxRaw = headerValue(msg, "MX");
            int mx = 1;
            try {
                mx = Math.max(0, Math.min(1, Integer.parseInt(mxRaw == null ? "1" : mxRaw.trim())));
            } catch (Throwable ignored) {
            }
            List<byte[]> responses = responsesFor(st);
            if (responses.isEmpty()) return;
            long delayMs = mx == 0 ? 0 : (long) (Math.random() * 1000);
            java.net.SocketAddress target = new InetSocketAddress(from, fromPort);
            Runnable send = () -> {
                MulticastSocket sock = mSocket;
                if (sock == null || sock.isClosed()) return;
                for (byte[] b : responses) {
                    try {
                        sock.send(new DatagramPacket(b, b.length, target));
                    } catch (Throwable ignored) {
                    }
                }
            };
            mScheduler.schedule(send, delayMs, TimeUnit.MILLISECONDS);
            mScheduler.schedule(send, delayMs + REPLY_REDUNDANCY_GAP_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    private static String headerValue(String msg, String key) {
        for (String line : msg.split("\r\n")) {
            int i = line.indexOf(':');
            if (i > 0 && line.substring(0, i).trim().equalsIgnoreCase(key)) {
                return line.substring(i + 1).trim();
            }
        }
        return null;
    }

    // ═══════════════ 报文工厂 ═══════════════

    private static final String[] TARGETS = {
            "upnp:rootdevice",
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1",
            "urn:schemas-upnp-org:service:RenderingControl:1",
            "urn:schemas-upnp-org:service:ConnectionManager:1",
    };

    /** M-SEARCH 响应集（ssdp:all=6 条：root+udn+设备类型+3 服务）。 */
    private List<byte[]> responsesFor(String st) {
        List<byte[]> out = new ArrayList<>();
        String loc = mCb.locationUrl();
        if (loc == null || loc.isEmpty()) return out;
        String uuid = mCb.uuid();
        String t = st.trim();
        if (t.toLowerCase().startsWith("uuid:")) {
            if (!t.equalsIgnoreCase(uuid)) return out;
            out.add(response(uuid, uuid, loc));
            return out;
        }
        if (t.equalsIgnoreCase("ssdp:all")) {
            out.add(response(TARGETS[0], uuid + "::" + TARGETS[0], loc));
            out.add(response(uuid, uuid, loc));
            for (int i = 1; i < TARGETS.length; i++) {
                out.add(response(TARGETS[i], uuid + "::" + TARGETS[i], loc));
            }
            return out;
        }
        for (String nt : TARGETS) {
            if (nt.equalsIgnoreCase(t)) out.add(response(nt, uuid + "::" + nt, loc));
        }
        return out;
    }

    private List<byte[]> aliveMessages() {
        List<byte[]> out = new ArrayList<>();
        String loc = mCb.locationUrl();
        if (loc == null || loc.isEmpty()) return out;
        String uuid = mCb.uuid();
        out.add(alive(TARGETS[0], uuid + "::" + TARGETS[0], loc));
        out.add(alive(uuid, uuid, loc));
        for (int i = 1; i < TARGETS.length; i++) {
            out.add(alive(TARGETS[i], uuid + "::" + TARGETS[i], loc));
        }
        return out;
    }

    private List<byte[]> byebyeMessages() {
        List<byte[]> out = new ArrayList<>();
        String uuid = mCb.uuid();
        out.add(byebye(TARGETS[0], uuid + "::" + TARGETS[0]));
        out.add(byebye(uuid, uuid));
        for (int i = 1; i < TARGETS.length; i++) {
            out.add(byebye(TARGETS[i], uuid + "::" + TARGETS[i]));
        }
        return out;
    }

    private byte[] response(String st, String usn, String loc) {
        return ("HTTP/1.1 200 OK\r\n" +
                "CACHE-CONTROL: max-age=1800\r\n" +
                "EXT:\r\n" +
                "LOCATION: " + loc + "\r\n" +
                "SERVER: " + mCb.serverToken() + "\r\n" +
                "ST: " + st + "\r\n" +
                "USN: " + usn + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }

    private byte[] alive(String nt, String usn, String loc) {
        return ("NOTIFY * HTTP/1.1\r\n" +
                "HOST: " + GROUP + ":" + PORT + "\r\n" +
                "CACHE-CONTROL: max-age=1800\r\n" +
                "LOCATION: " + loc + "\r\n" +
                "NT: " + nt + "\r\n" +
                "NTS: ssdp:alive\r\n" +
                "SERVER: " + mCb.serverToken() + "\r\n" +
                "USN: " + usn + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }

    private byte[] byebye(String nt, String usn) {
        return ("NOTIFY * HTTP/1.1\r\n" +
                "HOST: " + GROUP + ":" + PORT + "\r\n" +
                "NT: " + nt + "\r\n" +
                "NTS: ssdp:byebye\r\n" +
                "USN: " + usn + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }

    private void openSocket(InetAddress group) {
        openSocket(group, false);
    }

    private synchronized void openSocket(InetAddress group, boolean force) {
        try {
            if (!force && mSocket != null && !mSocket.isClosed()) return;
            if (mSocket != null) {
                try {
                    mSocket.close();
                } catch (Throwable ignored) {
                }
            }
            mSocket = null;
            MulticastSocket sock = new MulticastSocket(null);
            sock.setReuseAddress(true);
            try {
                sock.setTimeToLive(4);
            } catch (Throwable ignored) {
            }
            sock.bind(new InetSocketAddress(PORT));
            try {
                sock.joinGroup(group);   // API24- OK；高版本也有 overload 兼容
            } catch (Throwable t) {
                // 组接口失败兜底：所有接口加入
                try {
                    java.util.Enumeration<java.net.NetworkInterface> nis = java.net.NetworkInterface.getNetworkInterfaces();
                    while (nis.hasMoreElements()) {
                        java.net.NetworkInterface ni = nis.nextElement();
                        if (ni.isUp() && !ni.isLoopback()) {
                            try {
                                sock.joinGroup(new InetSocketAddress(group, PORT), ni);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            mSocket = sock;
            com.github.tvbox.osc.base.App.trace("Cast ssdp绑定 :1900 ok");
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("Cast ssdp绑定失败: " + t);
        }
    }

    private void aliveBurst(InetAddress group) {
        for (int i = 0; i < 3; i++) {
            final int delay = i * 350;
            mScheduler.schedule(() -> {
                if (mRunning) multicast(aliveMessages(), group);
            }, delay, TimeUnit.MILLISECONDS);
        }
    }

    private void multicast(List<byte[]> messages, InetAddress group) {
        MulticastSocket sock = mSocket;
        if (sock == null || sock.isClosed()) return;
        for (byte[] b : messages) {
            try {
                sock.send(new DatagramPacket(b, b.length, group, PORT));
            } catch (Throwable ignored) {
            }
        }
    }
}
