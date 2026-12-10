package com.github.tvbox.osc.study;

import android.content.Context;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.server.RequestProcess;

import org.greenrobot.eventbus.EventBus;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD;

/**
 * v2.1.142：家长后台接口（/study/*），挂在 TVBox 自带 NanoHTTPD 服务器（9978）上。
 * - GET  /study、/study/            → 家长面板单页（首次设密码 / 登录）
 * - POST /study/setup               → 首次设置管理密码并签发令牌
 * - POST /study/login               → 密码登录签发令牌（连续 5 次错锁 1 分钟）
 * - GET  /study/state               → 状态（版本/ip/端口/频道开关/数量，公开）
 * - POST /study/homework            → 推送作业（图片+可选标题）
 * - GET  /study/homework/list       → 作业列表（需令牌）
 * - POST /study/homework/delete     → 删作业
 * - GET  /study/homework/file/{id}  → 作业图片（?t=令牌）
 * - POST /study/upload              → 推送文件/APK（需令牌）
 * - GET  /study/transfer/list       → 文件列表（需令牌）
 * - POST /study/transfer/delete     → 删文件
 * - POST /study/settings            → 学习/传输频道显示开关（需令牌）
 * - GET  /study/quiz/questions       → 自定义题库列表（需令牌）
 * - POST /study/quiz/settings        → 答题四参数：每组题量/过关比例/解锁分钟/数学范围（需令牌）
 * - POST /study/quiz/question        → 新增一道自定义题（q/a1..a4/correct/tip，需令牌）
 * - POST /study/quiz/question/delete → 删自定义题（需令牌）
 * - POST /study/quiz/import          → 批量导入题了个题兼容 JSON（整批事务，需令牌）
 * - GET  /study/quiz/export          → 导出题库（需令牌，?t=）
 * - GET  /study/voice/commands       → 语音指令表（含 token 编码诊断，需令牌）
 * - POST /study/voice/settings       → 语音双模式开关/语音键/阈值（需令牌）
 * - POST /study/voice/command        → 新增语音指令 kw/act/arg（需令牌）
 * - POST /study/voice/command/delete → 删除指令（需令牌）
 * - POST /study/voice/command/toggle → 启停指令（需令牌）
 * 令牌取自请求头 x-study-token 或查询参数 t。
 */
public class StudyApi implements RequestProcess {

    private final Context ctx;
    private final StudyStore store;

    public StudyApi(Context ctx) {
        this.ctx = ctx;
        this.store = StudyStore.get();
    }

    @Override
    public boolean isRequest(NanoHTTPD.IHTTPSession session, String fileName) {
        return fileName != null && fileName.startsWith("/study");
    }

    @Override
    public NanoHTTPD.Response doResponse(NanoHTTPD.IHTTPSession session, String fileName,
                                         Map<String, String> params, Map<String, String> files) {
        String path = fileName;
        boolean auth = store.validateToken(extractToken(session, params));

        if (session.getMethod() == NanoHTTPD.Method.GET) {
            if (path.equals("/study") || path.equals("/study/")) return servePanel();
            if (path.equals("/study/state")) return json(200, fullState());
            if (path.startsWith("/study/homework/file/")) {
                if (!auth) return unauthorized();
                String id = path.substring("/study/homework/file/".length()).replace("/", "");
                return serveHomeworkFile(id);
            }
            if (path.equals("/study/homework/list")) {
                if (!auth) return unauthorized();
                JSONObject r = new JSONObject();
                // v2.1.147（老洪指定）：面板列表同样时间近的在前
                try { r.put("list", store.listHomeworkDesc()); } catch (Exception ignored) { }
                return json(200, r);
            }
            if (path.equals("/study/transfer/list")) {
                if (!auth) return unauthorized();
                JSONObject r = new JSONObject();
                try { r.put("items", store.listTransfer()); } catch (Exception ignored) { }
                return json(200, r);
            }
            // v2.1.148（Phase 3 题库）：自定义题库列表 / 导出（题了个题兼容格式）
            if (path.equals("/study/quiz/questions") || path.equals("/study/quiz/export")) {
                if (!auth) return unauthorized();
                if (path.endsWith("/export")) {
                    return json(200, QuizStore.get().exportPack());
                }
                JSONObject r = new JSONObject();
                try { r.put("items", QuizStore.get().list()); } catch (Exception ignored) { }
                return json(200, r);
            }
            // v2.1.149（Phase 4 语音）：指令表 + token 编码诊断
            if (path.equals("/study/voice/commands")) {
                if (!auth) return unauthorized();
                JSONObject r = new JSONObject();
                try {
                    org.json.JSONArray items = VoiceStore.get().list();
                    org.json.JSONArray diag = new org.json.JSONArray();
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject o = items.optJSONObject(i);
                        if (o == null) continue;
                        String kw = o.optString("kw", "");
                        String enc = VoiceKwEncoder.encodeKeyword(kw);
                        o.put("encoded", enc == null ? "" : enc);
                        diag.put(o);
                    }
                    r.put("items", diag);
                } catch (Exception ignored) { }
                return json(200, r);
            }
            return json(404, err("not_found", "未知接口"));
        }

        // POST
        try {
            switch (path) {
                case "/study/setup": {
                    if (store.hasPassword()) return json(403, err("already_setup", "已设置过管理密码"));
                    String pass = param(params, "passphrase");
                    if (pass == null || pass.length() < 4) return json(400, err("weak", "管理密码至少 4 位"));
                    store.setPassword(pass);
                    store.clearFailures();
                    return json(200, new JSONObject().put("ok", true).put("token", store.issueToken()));
                }
                case "/study/login": {
                    if (store.loginLocked()) return json(429, err("locked", "尝试过多，请 1 分钟后再试"));
                    String pass = param(params, "passphrase");
                    if (pass == null || !store.verifyPassword(pass)) {
                        store.recordFailure();
                        return json(401, err("bad_password", store.loginLocked() ? "错误过多，已锁定 1 分钟" : "管理密码错误"));
                    }
                    store.clearFailures();
                    return json(200, new JSONObject().put("token", store.issueToken()));
                }
                case "/study/settings": {
                    if (!auth) return unauthorized();
                    String study = param(params, "studyChannelVisible");
                    String transfer = param(params, "transferChannelVisible");
                    String duanju = param(params, "duanjuChannelVisible");
                    String hongguo = param(params, "hongguoChannelVisible");
                    String live = param(params, "liveEntry");
                    if (study != null) store.setStudyChannelVisible("1".equals(study));
                    if (transfer != null) store.setTransferChannelVisible("1".equals(transfer));
                    if (duanju != null) store.setDuanjuVisible("1".equals(duanju));
                    if (hongguo != null) store.setHongguoVisible("1".equals(hongguo));
                    if (live != null) {
                        try {
                            int m = Integer.parseInt(live.trim());
                            com.orhanobut.hawk.Hawk.put(com.github.tvbox.osc.util.HawkConfig.LIVE_ENTRY_MODE, Math.max(0, Math.min(m, 2)));
                        } catch (Exception ignored) { }
                    }
                    EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_STUDY_CHANNELS_CHANGED));
                    return json(200, fullState());
                }
                case "/study/homework": {
                    if (!auth) return unauthorized();
                    String tmpPath = files != null ? files.get("file") : null;
                    if (tmpPath == null) return json(400, err("no_file", "没有收到作业图片"));
                    File tmp = new File(tmpPath);
                    if (tmp.length() > store.maxUploadBytes()) return json(413, err("too_large", "图片过大（≤24MB）"));
                    String title = param(params, "title");
                    // v2.1.176 修正：扩展名从上传文件名取（旧代码从标题取——标题无后缀
                    // 恒 fallback=jpg，mp3/wav 全被误判成图片；真机实锤"小星星练习曲(测试)"）
                    String uploadName = null;
                    if (files != null) for (String k : files.keySet()) {
                        String n = param(params, k);
                        if (n != null && !n.isEmpty()) { uploadName = n; break; }
                    }
                    if (uploadName == null || uploadName.isEmpty()) uploadName = param(params, "filename");
                    String ext = extOf(uploadName != null ? uploadName : (title != null ? title : "homework.jpg"), "jpg");
                    JSONObject added = store.addHomework(title, tmp, ext);
                    if (added == null) return json(500, err("save_fail", "保存失败"));
                    StudyActivity.notifyChanged();   // v2.1.176：推送后电视端 1 秒内自动出新条目
                    return json(200, new JSONObject().put("ok", true).put("list", store.listHomeworkDesc()));
                }
                case "/study/homework/pin": {
                    // v2.1.176（老洪）：作业置顶/取消置顶（多条并存；置顶项不过期）
                    if (!auth) return unauthorized();
                    String id = param(params, "id");
                    boolean pin = "1".equals(param(params, "pin"));
                    if (id != null) store.pinHomework(id, pin);
                    return json(200, new JSONObject().put("ok", true).put("list", store.listHomeworkDesc()));
                }
                case "/study/homework/delete": {
                    if (!auth) return unauthorized();
                    String id = param(params, "id");
                    if (id != null) store.deleteHomework(id);
                    return json(200, new JSONObject().put("ok", true).put("list", store.listHomeworkDesc()));
                }
                case "/study/upload": {
                    if (!auth) return unauthorized();
                    String tmpPath = files != null ? files.get("file") : null;
                    if (tmpPath == null) return json(400, err("no_file", "没有收到文件"));
                    File tmp = new File(tmpPath);
                    if (tmp.length() > store.maxUploadBytes()) return json(413, err("too_large", "文件过大（≤24MB）"));
                    String name = null;
                    // NanoHTTPD 把 multipart 原始文件名放在 parms[filesKey]（与 TVBox 原 /upload 同一约定）
                    if (files != null) for (String k : files.keySet()) {
                        String n = param(params, k);
                        if (n != null && !n.isEmpty()) { name = n; break; }
                    }
                    if (name == null || name.isEmpty()) name = param(params, "filename");
                    if (name == null || name.isEmpty()) name = new File(tmpPath).getName();
                    JSONObject o = store.addTransfer(name, tmp, tmp.length());
                    if (o == null) return json(500, err("storage_fail", "保存失败"));
                    return json(200, new JSONObject().put("ok", true).put("items", store.listTransfer()));
                }
                case "/study/transfer/delete": {
                    if (!auth) return unauthorized();
                    String id = param(params, "id");
                    if (id != null) store.deleteTransfer(id);
                    return json(200, new JSONObject().put("ok", true).put("items", store.listTransfer()));
                }
                case "/study/remote": {
                    if (!auth) return unauthorized();
                    TimeKeeper tk = TimeKeeper.get();
                    String action = param(params, "action");
                    int minutes = optInt(params, "minutes");
                    // v2.1.192：布尔型开关（minutes 0/1）的参数缺失 → 显式报错，
                    // 不再静默当 0 关闭（老洪实案：开关被静默反向）；动作全量 trace 便于事后诊断
                    boolean boolAction = "enable".equals(action) || "setDeviceWatch".equals(action)
                            || "setHomeworkExempt".equals(action) || "setBootLaunch".equals(action)
                            || "setBgClean".equals(action);
                    if (boolAction && params == null
                            || (boolAction && params != null && !params.containsKey("minutes"))) {
                        com.github.tvbox.osc.base.App.trace("Study.remote 参数缺失 " + action);
                        return json(400, err("minutes_required", "开关指令缺少 minutes 参数"));
                    }
                    com.github.tvbox.osc.base.App.trace("Study.remote action=" + action + " minutes=" + minutes);
                    if ("unlock".equals(action)) {
                        tk.unlock(minutes);
                    } else if ("lock".equals(action)) {
                        tk.lockNow();
                    } else if ("setDaily".equals(action)) {
                        tk.setDailyLimit(minutes);
                    } else if ("enable".equals(action)) {
                        tk.setEnabled(minutes != 0);
                    } else if ("setDeviceWatch".equals(action)) {
                        StudyTime.setDeviceWatchEnabled(minutes != 0);
                        tk.syncDeviceWatch();
                        // v2.1.192：写后回读校验（拆双文件后应永真；防任何残余竞态静默丢失）
                        boolean back = StudyTime.deviceWatchEnabled();
                        if (back != (minutes != 0)) {
                            com.github.tvbox.osc.base.App.trace("Study.setDeviceWatch 写丢失! 期望" + (minutes != 0) + " 回读" + back);
                        }
                    } else if ("setHomeworkExempt".equals(action)) {
                        // v2.1.147（老洪指定）：抄作业不计时开关
                        tk.setHomeworkExempt(minutes != 0);
                    } else if ("setBootLaunch".equals(action)) {
                        // v2.1.174（参考Aerial）：开机后自动打开非凡TV
                        store.setBootLaunch(minutes != 0);
                    } else if ("setBgClean".equals(action)) {
                        // v2.1.174：定时清理黑名单后台（开启时拉起常驻服务）
                        store.setBgClean(minutes != 0);
                        if (minutes != 0) {
                            try { DeviceWatchService.ensureRunning(ctx, "panel_bgclean"); } catch (Throwable ignored) { }
                        }
                    } else {
                        return json(400, err("bad_action", "未知动作"));
                    }
                    return json(200, fullState());
                }
                // ---- v2.1.149（Phase 4 语音）：设置与指令 CRUD ----
                case "/study/voice/settings": {
                    if (!auth) return unauthorized();
                    String wake = param(params, "wakeEnabled");
                    String key = param(params, "keyEnabled");
                    String kc = param(params, "keyCode");
                    String ta = param(params, "thresholdA");
                    String tb = param(params, "thresholdB");
                    if (wake != null) VoicePrefs.setWakeEnabled("1".equals(wake));
                    if (key != null) VoicePrefs.setKeyEnabled("1".equals(key));
                    if (kc != null) VoicePrefs.setKeyCode(optInt(params, "keyCode"));
                    try {
                        if (ta != null) VoicePrefs.setThresholdA(Float.parseFloat(ta.trim()));
                        if (tb != null) VoicePrefs.setThresholdB(Float.parseFloat(tb.trim()));
                    } catch (Exception ignored) { }
                    // 开关变化后让服务自我评估（开→拉起，全关→自停）
                    VoiceService.nudge(ctx);
                    return json(200, fullState());
                }
                case "/study/voice/command": {
                    if (!auth) return unauthorized();
                    String kw = param(params, "kw");
                    String act = param(params, "act");
                    String arg = param(params, "arg");
                    if (kw == null || kw.trim().isEmpty()) return json(400, err("bad_kw", "关键词不能为空"));
                    if (act == null || act.trim().isEmpty()) return json(400, err("bad_act", "动作类型不能为空"));
                    // 编码预检：关键词必须可编码（含无法编码字符直接拒绝，防死词入库）
                    if (VoiceKwEncoder.encodeKeyword(kw.trim()) == null) {
                        return json(400, err("unencodable", "关键词含无法编码的字符（生僻字/符号）"));
                    }
                    JSONObject added = VoiceStore.get().add(kw, act.trim(), arg);
                    if (added == null) return json(500, err("save_fail", "保存失败（或关键词已存在）"));
                    VoiceService.reload(ctx);
                    return json(200, new JSONObject().put("ok", true));
                }
                case "/study/voice/command/delete": {
                    if (!auth) return unauthorized();
                    String id = param(params, "id");
                    if (id != null) VoiceStore.get().delete(id);
                    VoiceService.reload(ctx);
                    return json(200, new JSONObject().put("ok", true));
                }
                case "/study/voice/command/toggle": {
                    if (!auth) return unauthorized();
                    String id = param(params, "id");
                    String on = param(params, "on");
                    if (id != null && on != null) VoiceStore.get().toggle(id, "1".equals(on));
                    VoiceService.reload(ctx);
                    return json(200, new JSONObject().put("ok", true));
                }
                // ---- v2.1.148（Phase 3 题库）：答题四参数 ----
                case "/study/quiz/settings": {
                    if (!auth) return unauthorized();
                    String g = param(params, "groupSize");
                    String p = param(params, "passRate");
                    String u = param(params, "unlockMin");
                    String m = param(params, "mathMax");
                    if (g != null) QuizPrefs.setGroupSize(optInt(params, "groupSize"));
                    if (p != null) QuizPrefs.setPassRate(optInt(params, "passRate"));
                    if (u != null) QuizPrefs.setUnlockMin(optInt(params, "unlockMin"));
                    if (m != null) QuizPrefs.setMathMax(optInt(params, "mathMax"));
                    return json(200, fullState());
                }
                // ---- 新增一道自定义题（面板表单）----
                case "/study/quiz/question": {
                    if (!auth) return unauthorized();
                    JSONObject raw = new JSONObject();
                    String q = param(params, "q");
                    if (q == null || q.trim().isEmpty()) return json(400, err("bad_q", "题干不能为空"));
                    raw.put("type", "single");
                    raw.put("q", q.trim());
                    org.json.JSONArray a = new org.json.JSONArray();
                    String correctStr = param(params, "correct");
                    int correct = parseIntSafe(correctStr, 1);
                    for (int i = 1; i <= 4; i++) {
                        String opt = param(params, "a" + i);
                        if (opt != null && !opt.trim().isEmpty()) a.put(opt.trim());
                    }
                    raw.put("a", a);
                    raw.put("k", Math.max(0, correct - 1));
                    String tip = param(params, "tip");
                    if (tip != null && !tip.trim().isEmpty()) raw.put("tip", tip.trim());
                    raw.put("difficulty", 2);
                    try {
                        QuizStore.get().add(QuizStore.validateItem(raw, 1));
                    } catch (IllegalArgumentException e) {
                        return json(400, err("bad_question", e.getMessage()));
                    }
                    JSONObject r = new JSONObject();
                    try { r.put("ok", true).put("items", QuizStore.get().list()); } catch (Exception ignored) { }
                    return json(200, r);
                }
                case "/study/quiz/question/delete": {
                    if (!auth) return unauthorized();
                    String id = param(params, "id");
                    if (id != null) QuizStore.get().delete(id);
                    JSONObject r = new JSONObject();
                    try { r.put("ok", true).put("items", QuizStore.get().list()); } catch (Exception ignored) { }
                    return json(200, r);
                }
                // ---- 批量导入（题了个题兼容 JSON，整批事务）----
                case "/study/quiz/import": {
                    if (!auth) return unauthorized();
                    String text = param(params, "json");
                    if (text == null || text.trim().isEmpty()) return json(400, err("no_json", "没有收到题库内容"));
                    try {
                        org.json.JSONObject pack = new org.json.JSONObject(text.trim());
                        org.json.JSONArray items = pack.optJSONArray("items");
                        if (items == null) throw new IllegalArgumentException("缺少 items 数组");
                        return json(200, QuizStore.get().importItems(items));
                    } catch (IllegalArgumentException e) {
                        return json(400, err("bad_import", e.getMessage()));
                    } catch (Exception e) {
                        // 允许纯数组文本
                        try {
                            org.json.JSONArray items = new org.json.JSONArray(text.trim());
                            return json(200, QuizStore.get().importItems(items));
                        } catch (IllegalArgumentException e2) {
                            return json(400, err("bad_import", e2.getMessage()));
                        } catch (Exception e2) {
                            return json(400, err("bad_json", "JSON 格式错误：" + e2.getMessage()));
                        }
                    }
                }
            }
        } catch (Exception e) {
            android.util.Log.w("StudyApi", path + " failed", e);
            return json(500, err("server_error", e.getMessage()));
        }
        return json(404, err("not_found", "未知接口"));
    }

    public static boolean checkAuthorized(NanoHTTPD.IHTTPSession session) {
        return StudyStore.get().validateToken(extractTokenStatic(session));
    }

    private static String extractTokenStatic(NanoHTTPD.IHTTPSession session) {
        Map<String, String> headers = session.getHeaders();
        if (headers != null) {
            String h = headers.get("x-study-token");
            if (h != null && !h.isEmpty()) return h;
        }
        Map<String, String> parms = session.getParms();
        if (parms != null) {
            String t = parms.get("t");
            if (t != null && !t.isEmpty()) return t;
        }
        return null;
    }

    // ---- 辅助 ----
    /** 合并频道/文件状态 + 时间管控状态 + 答题题库状态（面板展示用） */
    private JSONObject fullState() {
        JSONObject s = store.state();
        try {
            JSONObject t = TimeKeeper.get().state();
            java.util.Iterator<String> it = t.keys();
            while (it.hasNext()) {
                String k = it.next();
                s.put(k, t.get(k));
            }
            JSONObject qz = QuizPrefs.state();
            java.util.Iterator<String> qit = qz.keys();
            while (qit.hasNext()) {
                String k = qit.next();
                s.put(k, qz.get(k));
            }
            // v2.1.149：语音状态合并
            JSONObject vc = VoicePrefs.state();
            java.util.Iterator<String> vit = vc.keys();
            while (vit.hasNext()) {
                String k = vit.next();
                s.put(k, vc.get(k));
            }
            s.put("quizQuestions", QuizStore.get().count());
            s.put("usageStatsOn", usageStatsGranted());
            // v2.1.174：开机自启与后台清理开关状态
            s.put("bootLaunchEnabled", store.isBootLaunch());
            s.put("bgCleanEnabled", store.isBgClean());
        } catch (Exception ignored) { }
        return s;
    }

    /** 使用情况访问是否已授权（无障碍未开时的识别降级） */
    private boolean usageStatsGranted() {
        try {
            android.app.AppOpsManager ops = (android.app.AppOpsManager)
                    ctx.getSystemService(android.content.Context.APP_OPS_SERVICE);
            if (ops == null) return false;
            int mode = ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), ctx.getPackageName());
            return mode == android.app.AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    private int optInt(Map<String, String> params, String key) {
        if (params == null) return 0;
        String v = params.get(key);
        if (v == null) return 0;
        try { return Integer.parseInt(v.trim()); } catch (Exception e) { return 0; }
    }

    private int parseIntSafe(String v, int def) {
        try { return Integer.parseInt(v.trim()); } catch (Exception e) { return def; }
    }

    private String extractToken(NanoHTTPD.IHTTPSession session, Map<String, String> params) {
        Map<String, String> headers = session.getHeaders();
        if (headers != null) {
            String h = headers.get("x-study-token");
            if (h != null && !h.isEmpty()) return h;
        }
        if (params != null) {
            String t = params.get("t");
            if (t != null && !t.isEmpty()) return t;
        }
        return null;
    }

    private String param(Map<String, String> params, String key) {
        return params != null ? params.get(key) : null;
    }

    private NanoHTTPD.Response servePanel() {
        try {
            InputStream in = ctx.getResources().openRawResource(R.raw.study);
            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK,
                    "text/html; charset=utf-8", in, (long) in.available());
        } catch (Exception e) {
            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR,
                    NanoHTTPD.MIME_PLAINTEXT, "panel missing");
        }
    }

    private NanoHTTPD.Response serveHomeworkFile(String id) {
        JSONArray list = store.listHomework();
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) {
                File f = store.homeworkFile(id, o.optString("ext"));
                if (f.exists()) {
                    String mime = "image/" + o.optString("ext", "jpg").toLowerCase();
                    try {
                        return NanoHTTPD.newChunkedResponse(NanoHTTPD.Response.Status.OK, mime,
                                new FileInputStream(f));
                    } catch (Exception e) {
                        return json(404, err("not_found", "图片读取失败"));
                    }
                }
            }
        }
        return json(404, err("not_found", "图片不存在"));
    }

    private NanoHTTPD.Response unauthorized() {
        return json(401, err("unauthorized", "请先在家长后台登录"));
    }

    private NanoHTTPD.Response json(int code, JSONObject o) {
        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.lookup(code),
                "application/json; charset=utf-8", o.toString());
    }

    private JSONObject err(String code, String message) {
        JSONObject o = new JSONObject();
        try { o.put("error", code).put("message", message); } catch (Exception ignored) { }
        return o;
    }

    private static String extOf(String name, String fallback) {
        if (name == null) return fallback;
        int i = name.lastIndexOf('.');
        if (i >= 0 && i < name.length() - 1) {
            String e = name.substring(i + 1).replaceAll("[^A-Za-z0-9]", "").toLowerCase();
            if (!e.isEmpty()) return e;
        }
        return fallback;
    }
}