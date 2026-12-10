package com.github.tvbox.osc.api;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * ═══════════════════════════════════════════════════════════════════
 * 非凡TV·IPTV 频道表（v2.1.140）
 * ═══════════════════════════════════════════════════════════════════
 * assets/fjdx_iptv.m3u（福建电信 81 台，PLTV 单播 HLS，宽带内免鉴权秒开）
 * 的进程级单例解析——IptvLiveActivity（直播页）与 HomeActivity（首页大窗
 * 预览 + 左侧频道列表）共享同一份数据与频道下标（iptv_last_index 互通记忆）。
 * ═══════════════════════════════════════════════════════════════════
 */
public class IptvData {

    public static final String ASSET_M3U = "fjdx_iptv.m3u";
    /** 频道记忆键（IptvLiveActivity 与首页大窗互通） */
    public static final String HAWK_LAST = "iptv_last_index";

    public static class Chan {
        public final String name;
        public final String url;
        Chan(String n, String u) { name = n; url = u; }
    }

    private static volatile List<Chan> sChannels = null;

    /** 全部频道（首次调用解析 assets，之后直接返回缓存；解析失败返回空表） */
    public static List<Chan> channels(Context ctx) {
        if (sChannels != null) return sChannels;
        synchronized (IptvData.class) {
            if (sChannels != null) return sChannels;
            List<Chan> out = parse(ctx);
            sChannels = out;
            return out;
        }
    }

    /** 模拟器环境检测：API22 goldfish 的假 MediaCodec 会让 EXO 原生段错误
     *  （libmedia_jni JMediaCodec::getBuffer SIGSEGV 直接杀进程，非 Java 异常，
     *  降级链接不到）——模拟器一律预降级 ijk 软解；真机走 EXO 硬解优先。 */
    public static boolean onEmulator() {
        try {
            String f = android.os.Build.FINGERPRINT;
            String m = android.os.Build.MODEL;
            String p = android.os.Build.PRODUCT;
            String h = android.os.Build.HARDWARE;
            return (f != null && (f.contains("generic") || f.contains("unknown")))
                    || (m != null && (m.contains("Emulator") || m.contains("sdk") || m.contains("google_sdk")))
                    || (p != null && (p.contains("sdk") || p.contains("generic")))
                    || (h != null && (h.contains("ranchu") || h.contains("goldfish")));
        } catch (Throwable t) {
            return false;
        }
    }

    private static List<Chan> parse(Context ctx) {
        List<Chan> out = new ArrayList<>();
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    ctx.getAssets().open(ASSET_M3U), "UTF-8"));
            try {
                String line;
                String pendingName = null;
                while ((line = r.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    if (line.startsWith("#")) {
                        if (line.startsWith("#EXTINF")) {
                            int c = line.lastIndexOf(',');
                            pendingName = (c >= 0 && c + 1 < line.length())
                                    ? line.substring(c + 1).trim() : "";
                        }
                        continue;
                    }
                    if (pendingName != null && !pendingName.isEmpty()
                            && (line.startsWith("http://") || line.startsWith("https://")
                                || line.startsWith("rtp://") || line.startsWith("udp://")
                                || line.startsWith("rtmp://"))) {
                        out.add(new Chan(pendingName, line));
                    }
                    pendingName = null;
                }
            } finally {
                try { r.close(); } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            android.util.Log.e("IptvData", "读 IPTV 频道表失败: " + t);
        }
        return out;
    }
}
