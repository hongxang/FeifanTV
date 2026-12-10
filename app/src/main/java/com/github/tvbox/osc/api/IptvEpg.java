package com.github.tvbox.osc.api;

import android.content.Context;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * ═══════════════════════════════════════════════════════════════════
 * 非凡TV·IPTV 回看 EPG（v2.1.140，对接说明 §4）
 * ═══════════════════════════════════════════════════════════════════
 * 数据源（公共、免登录、每日更新≥2 次）：https://suzukua.github.io/epg/t.xml.gz
 *   约 524KB gzip → 5.8MB XMLTV；覆盖过去 7 天 + 当天 + 未来 2 天，37455+ 条。
 * 缓存策略：files/iptv_epg.xml.gz，>24h 后台重拉；旧缓存下载失败时容忍沿用。
 * 解析：XmlPullParser 流式过 gzip；programme 的 channel/start/stop 全是属性
 *   （顺序无关），start 带 " +0800" 后缀——取空格前 14 位数字按本地时区(北京时间)算。
 * 时间约定：全部用 epoch 秒；设备须在中国时区（老洪设备均为 Asia/Shanghai）。
 * 回看窗口：6 天前可回、7 天前 404（实测）——UI 层只暴露今天+过去 6 天。
 * ═══════════════════════════════════════════════════════════════════
 */
public class IptvEpg {

    /** 单条节目：起止 epoch 秒 + 节目名 */
    public static class Prog {
        public final long startSec, endSec;
        public final String title;
        public Prog(long s, long e, String t) { startSec = s; endSec = e; title = t; }
    }

    private static final String EPG_URL = "https://suzukua.github.io/epg/t.xml.gz";
    private static final String CACHE_NAME = "iptv_epg.xml.gz";
    private static final long MAX_AGE_MS = 24 * 3600 * 1000L;

    /** 解析结果：EPG 频道名 → 该台节目列表（按开始时间升序） */
    private static volatile Map<String, List<Prog>> byChannel = null;
    private static volatile boolean loading = false;
    private static Runnable pendingOnDone = null;

    public static boolean ready() { return byChannel != null; }

    /** 某 EPG 频道的节目列表（无数据返回空表，不返回 null） */
    public static List<Prog> programs(String epgName) {
        Map<String, List<Prog>> m = byChannel;
        if (m == null || epgName == null) return new ArrayList<>();
        List<Prog> l = m.get(epgName);
        return l != null ? l : new ArrayList<>();
    }

    /** 确保 EPG 就绪：缓存新鲜直接解析；否则后台下载+解析；完成后回调（在后台线程，
     *  UI 需自行 post）。重复调用安全——进行中时挂 pending，完成时一起回调。 */
    public static void ensureAsync(final Context ctx, final Runnable onDone) {
        if (ready()) { if (onDone != null) onDone.run(); return; }
        synchronized (IptvEpg.class) {
            if (ready()) { if (onDone != null) onDone.run(); return; }
            if (!loading) {
                loading = true;
                new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            File f = new File(ctx.getFilesDir(), CACHE_NAME);
                            if (!f.exists() || System.currentTimeMillis() - f.lastModified() > MAX_AGE_MS) {
                                try { download(f); }
                                catch (Throwable t) { if (!f.exists()) throw t; /* 旧缓存容忍 */ }
                            }
                            Map<String, List<Prog>> parsed = parse(f);
                            if (parsed != null && !parsed.isEmpty()) {
                                byChannel = parsed;
                            } else {
                                f.delete(); // 缓存损坏：删掉下次重下
                            }
                        } catch (Throwable ignored) { }
                        Runnable pend;
                        synchronized (IptvEpg.class) {
                            loading = false;
                            pend = pendingOnDone;
                            pendingOnDone = null;
                        }
                        if (onDone != null) onDone.run();
                        if (pend != null) pend.run();
                    }
                }).start();
            } else {
                pendingOnDone = onDone;
            }
        }
    }

    /** 下载 EPG gzip 到临时文件再原子改名，防半截文件污染缓存 */
    private static void download(File f) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(EPG_URL).openConnection();
        File tmp = new File(f.getParentFile(), CACHE_NAME + ".tmp");
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "Dalvik/2.1.0");
            InputStream in = c.getInputStream();
            OutputStream out = new FileOutputStream(tmp);
            try {
                byte[] b = new byte[16384];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            } finally {
                try { out.close(); } catch (Throwable ignored) { }
                try { in.close(); } catch (Throwable ignored) { }
            }
            if (tmp.length() < 10000) throw new IllegalStateException("EPG 下载过小: " + tmp.length());
            if (!tmp.renameTo(f)) throw new IllegalStateException("EPG 缓存改名失败");
        } finally {
            c.disconnect();
            if (tmp.exists() && f.exists()) tmp.delete();
        }
    }

    /** XMLTV 流式解析（gzip 直解），返回 频道名 → 节目列表（升序） */
    private static Map<String, List<Prog>> parse(File f) {
        Map<String, List<Prog>> map = new HashMap<>();
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(new GZIPInputStream(new FileInputStream(f)), "UTF-8");
            int ev = p.getEventType();
            String ch = null, start = null, stop = null, title = null;
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "programme".equals(p.getName())) {
                    ch = p.getAttributeValue(null, "channel");
                    start = p.getAttributeValue(null, "start");
                    stop = p.getAttributeValue(null, "stop");
                    title = null;
                } else if (ev == XmlPullParser.START_TAG && "title".equals(p.getName())) {
                    title = p.nextText();
                } else if (ev == XmlPullParser.END_TAG && "programme".equals(p.getName())) {
                    long s = parseSec(start), e = parseSec(stop);
                    if (ch != null && title != null && s > 0 && e > s) {
                        List<Prog> l = map.get(ch);
                        if (l == null) { l = new ArrayList<>(); map.put(ch, l); }
                        l.add(new Prog(s, e, title));
                    }
                    ch = start = stop = title = null;
                }
                ev = p.next();
            }
            Comparator<Prog> byStart = new Comparator<Prog>() {
                @Override public int compare(Prog a, Prog b) {
                    return Long.compare(a.startSec, b.startSec);
                }
            };
            for (List<Prog> l : map.values()) Collections.sort(l, byStart);
        } catch (Throwable t) {
            return null;
        }
        return map;
    }

    /** "yyyyMMddHHmmss +0800" → epoch 秒（按设备本地时区=北京时间） */
    public static long parseSec(String t) {
        try {
            if (t == null) return -1;
            int sp = t.indexOf(' ');
            String d = sp > 0 ? t.substring(0, sp) : t;
            if (d.length() != 14) return -1;
            Calendar c = Calendar.getInstance();
            c.clear();
            c.set(Integer.parseInt(d.substring(0, 4)), Integer.parseInt(d.substring(4, 6)) - 1,
                    Integer.parseInt(d.substring(6, 8)), Integer.parseInt(d.substring(8, 10)),
                    Integer.parseInt(d.substring(10, 12)), Integer.parseInt(d.substring(12, 14)));
            return c.getTimeInMillis() / 1000;
        } catch (Throwable e) {
            return -1;
        }
    }

    /** epoch 秒 → "yyyyMMddHHmmss"（playseek 参数格式） */
    public static String fmtPlayseek(long sec) {
        return new SimpleDateFormat("yyyyMMddHHmmss").format(new Date(sec * 1000));
    }

    /** epoch 秒 → "HH:mm"（节目单显示） */
    public static String fmtHm(long sec) {
        return new SimpleDateFormat("HH:mm").format(new Date(sec * 1000));
    }

    /** IPTV 台名 → EPG 频道名；映射不上返回 null（该台无节目单，走时间轴兜底）。
     *  规则（对接说明 §4.2）：凤凰卫视中文/资讯→凤凰中文/资讯；CGTN→CGTN英语；
     *  非央视台的「xx卫视4K」共用普通卫视节目单；其余去连字符（CCTV-1→CCTV1）。 */
    public static String iptvNameToEpg(String name) {
        Map<String, List<Prog>> m = byChannel;
        if (m == null || name == null) return null;
        String n = name.trim();
        if (n.contains("凤凰卫视中文")) return m.containsKey("凤凰中文") ? "凤凰中文" : null;
        if (n.contains("凤凰卫视资讯")) return m.containsKey("凤凰资讯") ? "凤凰资讯" : null;
        if (n.equals("CGTN")) return m.containsKey("CGTN英语") ? "CGTN英语" : null;
        if (n.endsWith("4K") && !n.startsWith("CCTV")) n = n.substring(0, n.length() - 2).trim();
        String key = n.replace("-", "").replace("－", "");
        if (m.containsKey(key)) return key;
        if (m.containsKey(n)) return n;
        return null;
    }

    /** 直播 URL → 回看 URL（对接说明 §2.2）：
     *  http://…/PLTV/88888888/224/{cid}/1.m3u8
     *    → http://…/TVOD/88888888/224/{cid}/1.m3u8?playseek={start}-{end}
     *  非 PLTV 模式源返回 null（不支持回看） */
    public static String catchupUrl(String liveUrl, long startSec, long endSec) {
        if (liveUrl == null) return null;
        int p = liveUrl.indexOf("/PLTV/");
        if (p < 0) return null;
        return liveUrl.substring(0, p) + "/TVOD/" + liveUrl.substring(p + 6)
                + "?playseek=" + fmtPlayseek(startSec) + "-" + fmtPlayseek(endSec);
    }
}
