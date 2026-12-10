package com.github.tvbox.osc.api;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 短剧之家核心本地调试网关（v2.1.84 契约定案版）。
 *
 * 三个端点（127.0.0.1，端口每次启动随机）：
 *   GET /ready                 — core 可用性 + 初始化状态 + 端口
 *   GET /probe                 — 契约探针（见下）
 *   GET /req?j=<urlencoded>    — 万能转发：任意 JSON 请求直进 core（契约逆向/手工验证用）
 *
 * /probe 内容（op_contract.md v2.0.67 定案，48 op：
 *   A. 契约标定：空请求（错误文案）、default 桶（"ping"→不支持的应用操作）、initialize
 *   B. 引擎全局只读：resourceSettings/storage/downloadDirectory/rankingBoards/
 *      downloads/coverCache/cacheNextStatus/preloadCacheInfo + suggestions
 *   C. 13 源连通矩阵：每源 categories + catalog第1页 + sourceStatus
 *   D. 端到端样例链（默认开，?e2e=0 关）：catalog→detail→resolve→(有备线则fallback)
 *      →release→cancelPlayback，全走 DuanjuApi 公开方法（真业务代码路径）
 *
 * beginRead 组的 session/sequence 与 DuanjuApi 共享计数器（严格递增要求），probe 自身
 * scope=probe 会话。副作用 op（webdav/cacheNext/clear* 等 11 个二进制独有中的写类）不进
 * 自动探针，通过 /req 手工验证——/probe 返回 ops 字段附 48 op 全名清单供人工核对。
 *
 * start(Context) 挂 DuanjuHomeActivity；启动后 adb forward tcp:PORT tcp:PORT 即可 curl。
 * 参数：?src=huangdou（端到端源）?q=关键词 ?e2e=0（关端到端）
 */
public final class DuanjuCoreServer {

    private DuanjuCoreServer() {
    }

    private static final Object LOCK = new Object();
    private static ServerSocket server = null;
    private static volatile boolean accepting = false;
    private static volatile Context sCtx = null;

    /** 48 op 全集（37 main + 11 短剧之家二进制独有；op_contract.md §4/§5/§6 定案）。 */
    private static final String[] ALL_OPS = {
            // main 37
            "initialize", "lan", "updateSystemProxy", "resourceSettings", "saveResourceSettings",
            "controlDownloadBatch", "preload", "prepareHandoff", "danmaku", "cancelRead",
            "recommendations", "cachedRecommendations", "rankingBoards", "rankings", "suggestions",
            "downloadDirectory", "storage", "moveDownloads", "workLease", "downloads",
            "enqueueDownloads", "controlDownloads", "localPlayback", "catalog", "cached",
            "categories", "sourceStatus", "sourceJob", "cancelSourceJob", "cover",
            "prepareCover", "detail", "metadata", "resolve", "fallback",
            "cancelPlayback", "release",
            // 短剧之家二进制独有 11
            "webdav", "coverCache", "cacheNext", "updateFetch", "localDanmaku",
            "updateDownload", "cancelCacheNext", "cacheNextStatus", "clearCoverCache",
            "preloadCacheInfo", "clearPreloadCache",
    };

    public static String start() {
        if (!DuanjuCore.isReady()) return "core_not_ready";
        synchronized (LOCK) {
            if (server != null && !server.isClosed()) {
                return "http://127.0.0.1:" + server.getLocalPort();
            }
            try {
                server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
                accepting = true;
                Thread acceptor = new Thread(() -> {
                    while (accepting) {
                        try {
                            Socket s = server.accept();
                            s.setSoTimeout(60000);
                            new Thread(new Conn(s)).start();
                        } catch (Throwable ignored) {
                        }
                    }
                }, "DuanjuCoreServer-acp");
                acceptor.setDaemon(true);
                acceptor.start();
                return "http://127.0.0.1:" + server.getLocalPort();
            } catch (IOException e) {
                stopLocked();
                return "bind_failed: " + e.getMessage();
            }
        }
    }

    /** 带上下文启动（HomeActivity 挂载）：探针可自动 ensureInit，脱离 UI 手点。 */
    public static String start(Context ctx) {
        if (ctx != null) sCtx = ctx.getApplicationContext();
        return start();
    }

    public static void stop() {
        synchronized (LOCK) {
            stopLocked();
        }
    }

    private static void stopLocked() {
        accepting = false;
        try {
            if (server != null) server.close();
        } catch (Throwable ignored) {
        }
        server = null;
    }

    public static String baseUrl() {
        synchronized (LOCK) {
            return (server != null && !server.isClosed())
                    ? "http://127.0.0.1:" + server.getLocalPort() : null;
        }
    }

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
                String line = in.readLine();
                if (line == null || !line.startsWith("GET ")) {
                    reply(socket, 400, "{\"ok\":false,\"error\":\"bad request\"}");
                    return;
                }
                String path = line.substring(4);
                int sp = path.indexOf(' ');
                if (sp > 0) path = path.substring(0, sp);
                while ((line = in.readLine()) != null && !line.isEmpty()) {
                }
                String query = "";
                int qm = path.indexOf('?');
                if (qm >= 0) {
                    query = path.substring(qm + 1);
                    path = path.substring(0, qm);
                }
                Map<String, String> params = parseQuery(query);
                String body = route(path, params);
                reply(socket, 200, body);
            } catch (Throwable t) {
                try {
                    reply(socket, 500, "{\"ok\":false,\"error\":\"" + safe(t.getMessage()) + "\"}");
                } catch (Throwable ignored) {
                }
            } finally {
                try {
                    socket.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String route(String path, Map<String, String> params) {
        try {
            switch (path) {
                case "/ready": {
                    // 首跑顺手 ensureInit（拿 core version 上报）
                    try {
                        if (!DuanjuApi.isInited() && sCtx != null) DuanjuApi.ensureInit(sCtx);
                    } catch (Throwable t) {
                        com.github.tvbox.osc.base.App.trace("DuanjuCoreServer auto-init: " + t.getMessage());
                    }
                    JSONObject o = new JSONObject();
                    try {
                        o.put("ok", DuanjuCore.isReady());
                        o.put("reason", DuanjuCore.notReadyReason());
                        o.put("inited", DuanjuApi.isInited());
                        o.put("coreVersion", DuanjuApi.coreVersion());
                        String base = baseUrl();
                        if (base != null) o.put("base", base);
                    } catch (Throwable ignored) {
                    }
                    return o.toString();
                }
                case "/probe": {
                    return runProbe(params);
                }
                case "/req": {
                    String j = params.get("j");
                    if (j == null || j.isEmpty()) {
                        return "{\"ok\":false,\"error\":\"missing ?j=<urlencoded json>\"}";
                    }
                    long t0 = System.currentTimeMillis();
                    String resp = DuanjuCore.request(j);
                    long dt = System.currentTimeMillis() - t0;
                    JSONObject o = new JSONObject();
                    try {
                        o.put("ms", dt);
                        if (resp == null) {
                            o.put("ok", false);
                        } else if (resp.length() <= 300000) {
                            o.put("ok", true);
                            o.put("resp", new JSONObject(resp));
                        } else {
                            o.put("ok", true);
                            o.put("truncated", true);
                            o.put("head", resp.substring(0, 300000));
                            o.put("len", resp.length());
                        }
                    } catch (Throwable e) {
                        try {
                            o.put("ok", false);
                            o.put("raw", resp == null ? null
                                    : resp.substring(0, Math.min(2000, resp.length())));
                            o.put("parse", e.getMessage());
                        } catch (Throwable ignored) {
                        }
                    }
                    return o.toString();
                }
                default:
                    return "{\"ok\":false,\"error\":\"unknown path " + safe(path)
                            + "\",\"paths\":[\"/ready\",\"/probe\",\"/req\"]}";
            }
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"" + safe(t.getMessage()) + "\"}";
        }
    }

    // ═══════════════════════ /probe ═══════════════════════

    private static String runProbe(Map<String, String> params) {
        JSONObject out = new JSONObject();
        try {
            // 引擎未初始化时自动补（真机 curl 不必先手点 UI）
            try {
                if (!DuanjuApi.isInited() && sCtx != null) DuanjuApi.ensureInit(sCtx);
            } catch (Throwable t) {
                com.github.tvbox.osc.base.App.trace("DuanjuCoreServer probe auto-init: " + t.getMessage());
            }

            JSONArray ops = new JSONArray();
            for (String op : ALL_OPS) ops.put(op);
            out.put("ops", ops);
            out.put("opsCount", ALL_OPS.length);

            // A/B/C/D 静态清单
            List<String> reqs = buildProbeRequests(params);
            JSONArray results = new JSONArray();
            for (String req : reqs) {
                JSONObject item = probeOne(req);
                if (item != null) results.put(item);
            }
            out.put("ok", true);
            out.put("count", results.length());
            out.put("results", results);

            // D. 端到端样例链（默认开）
            if (!"0".equals(params.get("e2e"))) {
                out.put("e2e", runE2E(params));
            }
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", t.getMessage());
            } catch (Throwable ignored) {
            }
        }
        return out.toString();
    }

    /** 单条探针：req 原文 + 耗时 + 信封 ok/error + data（≤2KB 全量，超长截头）。 */
    private static JSONObject probeOne(String req) {
        try {
            JSONObject item = new JSONObject();
            long t0 = System.currentTimeMillis();
            String resp = DuanjuCore.request(req);
            long dt = System.currentTimeMillis() - t0;
            item.put("ms", dt);
            try {
                item.put("req", new JSONObject(req));
            } catch (Throwable e) {
                item.put("reqRaw", req);
            }
            if (resp == null) {
                item.put("ok", false);
                item.put("error", "null response");
                return item;
            }
            if (resp.length() > 2000) {
                item.put("head", resp.substring(0, 2000));
                item.put("len", resp.length());
                try {
                    item.put("ok", resp.contains("\"ok\":true"));
                } catch (Throwable ignored) {
                }
                return item;
            }
            try {
                JSONObject r = new JSONObject(resp);
                item.put("ok", r.optBoolean("ok", false));
                if (!r.optBoolean("ok", false)) {
                    item.put("error", r.optString("error", ""));
                    if (r.has("code")) item.put("code", r.optString("code", ""));
                } else if (r.has("data")) {
                    Object data = r.opt("data");
                    if (data instanceof JSONObject) item.put("data", (JSONObject) data);
                    else if (data instanceof JSONArray) item.put("data", (JSONArray) data);
                    else item.put("data", data);
                }
            } catch (Throwable e) {
                item.put("raw", resp);
                item.put("parse", e.getMessage());
            }
            return item;
        } catch (Throwable t) {
            try {
                JSONObject item = new JSONObject();
                item.put("reqRaw", req);
                item.put("ok", false);
                item.put("error", t.getMessage());
                return item;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    /** 构造静态探针清单（A 契约标定 / B 引擎只读 / C 13源矩阵 / D suggestions）。 */
    private static List<String> buildProbeRequests(Map<String, String> params) {
        List<String> out = new ArrayList<>();
        try {
            // A. 契约标定
            out.add("{}");                                    // action 缺失 → 错误文案
            out.add("{\"action\":\"ping\"}");                 // default 桶 → "不支持的应用操作"
            File dir = DuanjuApi.engineDir();
            JSONObject init = new JSONObject();
            init.put("action", "initialize");
            init.put("directory", dir != null ? dir.getAbsolutePath()
                    : "/data/data/com.laohong.tv/files/duanju");
            out.add(init.toString());

            // B. 引擎全局只读（非 beginRead 组，不带 session）
            for (String op : new String[]{"resourceSettings", "storage", "downloadDirectory",
                    "rankingBoards", "downloads", "coverCache", "cacheNextStatus", "preloadCacheInfo"}) {
                JSONObject in = new JSONObject();
                in.put("action", op);
                out.add(in.toString());
            }

            // D1. suggestions（beginRead 组：只打戳，不预执行——probeOne 统一执行）
            JSONObject sug = DuanjuApi.stamp("probe", base("suggestions"));
            sug.put("query", params.containsKey("q") ? params.get("q") : "总裁");
            out.add(sug.toString());

            // C. 13 源矩阵：categories + catalog p1 + sourceStatus（read 组只打戳）
            for (DuanjuApi.Source s : DuanjuApi.availableSources()) {   // v2.1.102：按可用源探针（32位包只有红果）
                JSONObject cat = DuanjuApi.stamp("probe", base("categories"));
                cat.put("source", s.id);
                cat.put("force", false);
                out.add(cat.toString());

                JSONObject c = DuanjuApi.stamp("probe", base("catalog"));
                c.put("source", s.id);
                c.put("category", "");
                c.put("page", 1);
                c.put("query", "");
                c.put("force", false);
                out.add(c.toString());

                JSONObject st = base("sourceStatus");
                st.put("source", s.id);
                out.add(st.toString());
            }
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("DuanjuCoreServer buildProbe: " + t.getMessage());
        }
        return out;
    }

    private static JSONObject base(String action) throws org.json.JSONException {
        JSONObject o = new JSONObject();
        o.put("action", action);
        return o;
    }

    /**
     * 端到端样例链（走 DuanjuApi 公开真业务路径）：
     * catalog → 第一部 → detail → resolve 第1集 →（有备线）fallback → release / cancelPlayback。
     * 只上报摘要（剧名/集数/plan url会话线路），不倾倒全响应。
     */
    private static JSONObject runE2E(Map<String, String> params) throws org.json.JSONException {
        JSONObject rep = new JSONObject();
        String src = params.containsKey("src") ? params.get("src") : "huangdou";
        rep.put("source", src);
        rep.put("ok", false);
        try {
            // 1. catalog
            DuanjuApi.CatalogPage cp = DuanjuApi.catalog(src, "", 1, "", false);
            rep.put("catalogItems", cp.items.size());
            rep.put("hasMore", cp.hasMore);
            if (cp.items.isEmpty()) {
                rep.put("error", "catalog 空");
                return rep;
            }
            DuanjuApi.Drama pick = cp.items.get(0);
            rep.put("dramaId", pick.id());

            // 2. detail
            DuanjuApi.Detail d = DuanjuApi.detail(pick);
            rep.put("title", d.drama.title());
            rep.put("chapters", d.chapters.size());
            if (!d.warning.isEmpty()) rep.put("detailWarning", d.warning);

            // 3. resolve 第1集
            JSONObject ch0 = d.chapters.get(0);
            rep.put("chapter0", d.chapterTitle(ch0, 1));
            DuanjuApi.Plan p = DuanjuApi.resolve(d.drama, ch0, 0, 0);
            // url 完整地址只进 trace（本地代理端口每次不同，报告只记判定）
            com.github.tvbox.osc.base.App.trace("DuanjuE2E plan url: " + p.url);
            rep.put("planHasUrl", !p.url.isEmpty());
            rep.put("planLocalProxy", p.url.startsWith("http://127."));
            rep.put("session", p.session);
            rep.put("route", p.routeIndex + "/" + p.routeCount);
            rep.put("headers", new JSONArray(p.headers.keySet()));

            // 4. fallback（有备线才试）
            try {
                if (p.hasAlternative()) {
                    DuanjuApi.Plan p2 = DuanjuApi.fallback(p.session);
                    rep.put("fallbackOk", p2.url.startsWith("http"));
                    rep.put("fallbackRoute", p2.routeIndex + "/" + p2.routeCount);
                    rep.put("finalSession", p2.session);
                    rep.put("routeCount2", p2.routeCount);
                    com.github.tvbox.osc.base.App.trace("DuanjuE2E fallback: "
                            + (p.routeIndex + 1) + "/" + p.routeCount + " → " + p2.routeIndex);
                } else {
                    rep.put("fallbackOk", false);
                    rep.put("fallbackSkipped", "单线路");
                }
            } catch (Throwable t) {
                rep.put("fallbackOk", false);
                rep.put("fallbackError", t.getMessage());
            }

            rep.put("ok", true);
        } catch (Throwable t) {
            rep.put("error", t.getMessage());
            com.github.tvbox.osc.base.App.trace("DuanjuE2E 失败: " + t.getMessage());
        } finally {
            // 5. 清理（尽力而为）
            try {
                String s1 = rep.optString("session", "");
                String s2 = rep.optString("finalSession", "");
                if (!s2.isEmpty()) DuanjuApi.releaseQuiet(s2);
                if (!s1.isEmpty() && !s1.equals(s2)) DuanjuApi.releaseQuiet(s1);
                DuanjuApi.cancelPlaybackQuiet();
            } catch (Throwable ignored) {
            }
        }
        return rep;
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new LinkedHashMap<>();
        if (q == null || q.isEmpty()) return m;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                m.put(pair.substring(0, eq),
                        URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
            } catch (Throwable ignored) {
            }
        }
        return m;
    }

    private static void reply(Socket s, int code, String body) throws IOException {
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        OutputStream os = new java.io.BufferedOutputStream(s.getOutputStream());
        String head = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Content-Length: " + payload.length + "\r\n"
                + "Connection: close\r\n\r\n";
        os.write(head.getBytes(StandardCharsets.ISO_8859_1));
        os.write(payload);
        os.flush();
    }

    private static String safe(String s) {
        return s == null ? "" : s.replace("\"", "'").replace("\n", " ").replace("\r", " ");
    }
}
