package com.github.tvbox.osc.study;

import android.content.Context;
import android.util.Log;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Random;

/**
 * v2.1.142：学习/传输频道的数据层。
 * 家长后台（/study）推送的作业图片与文件存在应用私有目录 filesDir/study/ 下，
 * 索引（homework.json / files.json）与频道开关、管理密码、登录令牌都走 Hawk。
 * 仅参考 StudyOnTV（题了个题，仅限个人家庭使用）的机制设计，代码为本地重写。
 */
public class StudyStore {
    private static final String TAG = "StudyStore";
    private static final int MAX_HOMEWORK = 50;
    private static final int MAX_TRANSFER = 30;
    private static final long MAX_UPLOAD_BYTES = 24L * 1024 * 1024;

    private static StudyStore instance;
    private final Context ctx;

    private StudyStore() { this.ctx = App.getInstance(); }

    public static synchronized StudyStore get() {
        if (instance == null) instance = new StudyStore();
        return instance;
    }

    private File root() { return new File(ctx.getFilesDir(), "study"); }
    private File homeworkDir() { return new File(root(), "homework"); }
    private File transferDir() { return new File(root(), "transfer"); }
    public long maxUploadBytes() { return MAX_UPLOAD_BYTES; }

    /** 家长后台地址（静态取 IP+端口，不依赖服务器实例，任何入口打开都不崩） */
    public String panelUrl() {
        try {
            return "http://" + com.github.tvbox.osc.server.RemoteServer.getLocalIPAddress(ctx) + ":"
                    + com.github.tvbox.osc.server.RemoteServer.serverPort + "/study/";
        } catch (Exception e) {
            return "";
        }
    }

    // ---- 频道可见性（默认显示，后台可隐藏）----
    public boolean isStudyChannelVisible() { return Hawk.get(HawkConfig.STUDY_CHANNEL_VISIBLE, true); }
    public void setStudyChannelVisible(boolean v) { Hawk.put(HawkConfig.STUDY_CHANNEL_VISIBLE, v); }
    public boolean isTransferChannelVisible() { return Hawk.get(HawkConfig.TRANSFER_CHANNEL_VISIBLE, true); }
    public void setTransferChannelVisible(boolean v) { Hawk.put(HawkConfig.TRANSFER_CHANNEL_VISIBLE, v); }
    // v2.1.145：短剧/红果频道后台可隐藏
    public boolean isDuanjuVisible() { return Hawk.get(HawkConfig.STUDY_DUANJU_VISIBLE, true); }
    public void setDuanjuVisible(boolean v) { Hawk.put(HawkConfig.STUDY_DUANJU_VISIBLE, v); }
    public boolean isHongguoVisible() { return Hawk.get(HawkConfig.STUDY_HONGGUO_VISIBLE, true); }
    public void setHongguoVisible(boolean v) { Hawk.put(HawkConfig.STUDY_HONGGUO_VISIBLE, v); }
    // v2.1.174：开机自动打开非凡TV / 定时清理黑名单后台（默认都关，面板开启）
    // 存储走 MODE_MULTI_PROCESS prefs：BOOT_COMPLETED 与 DeviceWatchService 都在 :watch
    // 进程读，Hawk 跨进程写后另一进程可能拿旧缓存（StudyTime 同款教训）
    private static boolean watchPref(String key, boolean def) {
        try {
            Context c = App.getInstance();
            if (c == null) return def;
            return c.getSharedPreferences("study_watch", Context.MODE_MULTI_PROCESS).getBoolean(key, def);
        } catch (Throwable ignored) { return def; }
    }
    private static void putWatchPref(String key, boolean v) {
        try {
            Context c = App.getInstance();
            if (c != null) c.getSharedPreferences("study_watch", Context.MODE_MULTI_PROCESS)
                    .edit().putBoolean(key, v).commit();
        } catch (Throwable ignored) { }
    }
    public boolean isBootLaunch() { return watchPref("bootLaunch", false); }
    public void setBootLaunch(boolean v) { putWatchPref("bootLaunch", v); Hawk.put(HawkConfig.STUDY_BOOT_LAUNCH, v); }
    public boolean isBgClean() { return watchPref("bgClean", false); }
    public void setBgClean(boolean v) { putWatchPref("bgClean", v); Hawk.put(HawkConfig.STUDY_BG_CLEAN, v); }

    // ---- 管理密码 ----
    public boolean hasPassword() {
        String h = Hawk.get(HawkConfig.STUDY_PASSWORD_HASH, "");
        return h != null && !h.isEmpty();
    }
    public void setPassword(String plain) { Hawk.put(HawkConfig.STUDY_PASSWORD_HASH, sha256(plain)); }
    public boolean verifyPassword(String plain) {
        String h = Hawk.get(HawkConfig.STUDY_PASSWORD_HASH, "");
        return h != null && !h.isEmpty() && h.equals(sha256(plain));
    }
    public static String sha256(String s) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] b = d.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    // ---- 登录失败锁定（连续 5 次错等 1 分钟）----
    public boolean loginLocked() {
        long until = Hawk.get(HawkConfig.STUDY_LOCK_UNTIL, 0L);
        return until > System.currentTimeMillis();
    }
    public void recordFailure() {
        int f = Hawk.get(HawkConfig.STUDY_FAILURES, 0) + 1;
        if (f >= 5) {
            Hawk.put(HawkConfig.STUDY_LOCK_UNTIL, System.currentTimeMillis() + 60000);
            Hawk.put(HawkConfig.STUDY_FAILURES, 0);
        } else {
            Hawk.put(HawkConfig.STUDY_FAILURES, f);
        }
    }
    public void clearFailures() { Hawk.put(HawkConfig.STUDY_FAILURES, 0); }

    // ---- 登录令牌 ----
    public String currentToken() { return Hawk.get(HawkConfig.STUDY_TOKEN, ""); }
    public boolean validateToken(String t) {
        if (t == null || t.isEmpty()) return false;
        String cur = currentToken();
        boolean ok = cur != null && !cur.isEmpty() && cur.equals(t);
        // v2.1.173：家长带正确令牌的任何操作=家长在场——放行系统设置 120s
        //（题了个题 AdminAuth.recentlyVerified 同义）。放行截止写入共享 prefs
        //（MODE_MULTI_PROCESS），DeviceWatchService(:watch) 跨进程读
        try {
            if (ok) {
                android.content.Context ctx = com.github.tvbox.osc.base.App.getInstance();
                if (ctx != null) ctx.getSharedPreferences("study_watch", android.content.Context.MODE_MULTI_PROCESS)
                        .edit()
                        .putLong("settingsGraceUntilElapsed",
                                android.os.SystemClock.elapsedRealtime() + StudyGuard.GRACE_MS)
                        .commit();
            }
        } catch (Throwable ignored) { }
        return ok;
    }
    public String issueToken() {
        String t = Long.toHexString(System.currentTimeMillis()) + "-" + Integer.toHexString(new Random().nextInt());
        Hawk.put(HawkConfig.STUDY_TOKEN, t);
        return t;
    }

    // ---- 作业索引 ----
    private File homeworkIndex() { return new File(root(), "homework.json"); }
    public JSONArray listHomework() {
        try {
            String s = readString(homeworkIndex());
            return s.isEmpty() ? new JSONArray() : new JSONArray(s);
        } catch (Exception e) { return new JSONArray(); }
    }
    /** v2.1.147（老洪指定）：展示层倒序——时间近的在前面。
     *  存储层保持时间正序不动（addHomework 尾部追加 + 溢出 remove(0) 删最旧的逻辑依赖它），
     *  电视作业页与面板列表统一走本方法。 */
    public JSONArray listHomeworkDesc() {
        // v2.1.178 修复（老洪实案：置顶反而排到最后）：normalize 返回
        // [pinned(头部), rest(时间正序)]，旧代码对整体再倒序 → 置顶被翻到尾部。
        // 正确：pinned 与 rest 各自倒序后仍按 [置顶在前, 其余时间近在前] 拼接。
        JSONArray a = normalizeHomework();
        int pinCount = 0;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optBoolean("pinned", false)) pinCount++;
        }
        JSONArray pinned = new JSONArray();
        JSONArray rest = new JSONArray();
        try {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                if (o.optBoolean("pinned", false)) pinned.put(o); else rest.put(o);
            }
        } catch (Exception ignored) { }
        reverse(pinned);   // 多条置顶：最近置顶的排最前
        reverse(rest);     // 非置顶：时间近的排前面（v2.1.147 原语义）
        return concat(pinned, rest);
    }

    private static void reverse(JSONArray a) {
        try {
            for (int i = 0, j = a.length() - 1; i < j; i++, j--) {
                Object t = a.get(i); a.put(i, a.get(j)); a.put(j, t);
            }
        } catch (Exception ignored) { }
    }
    private void saveHomework(JSONArray a) {
        try { writeString(homeworkIndex(), a.toString()); } catch (Exception e) { Log.w(TAG, "saveHomework", e); }
    }
    /** v2.1.176（老洪：学琴歌 mp3/视频等多媒体）：作业支持的扩展白名单。
      * 图片沿用原集；音频/视频按扩展名直存（文件头嗅探只对图片有意义）。 */
    public static final java.util.Set<String> HOMEWORK_EXTS = new java.util.HashSet<>(java.util.Arrays.asList(
            "png", "jpg", "jpeg", "gif", "webp",
            "mp3", "wav", "m4a", "aac", "flac", "ogg",
            "mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "mpg"));

    /** v2.1.176：条目类型（image/audio/video）——电视端按类型分流播放/看图 */
    public static String homeworkKind(String ext) {
        String e = ext == null ? "" : ext.toLowerCase();
        if (e.equals("mp3") || e.equals("wav") || e.equals("m4a") || e.equals("aac")
                || e.equals("flac") || e.equals("ogg")) return "audio";
        if (e.equals("mp4") || e.equals("mkv") || e.equals("webm") || e.equals("avi")
                || e.equals("mov") || e.equals("3gp") || e.equals("m4v") || e.equals("mpg")) return "video";
        return "image";
    }

    public JSONObject addHomework(String title, File tmp, String ext) {
        if (!homeworkDir().exists()) homeworkDir().mkdirs();
        String safe = safeExt(ext);
        // v2.1.176：图片仍嗅探（防误传）；多媒体扩展直接信任白名单
        if (!HOMEWORK_EXTS.contains(safe)) safe = detectImageExt(tmp, "jpg");
        if (!HOMEWORK_EXTS.contains(safe)) return null;
        String id = "hw" + System.currentTimeMillis();
        File dst = new File(homeworkDir(), id + "." + safe);
        if (!copy(tmp, dst)) return null;
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("title", title == null ? "" : title);
            o.put("date", new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date()));
            o.put("ext", safe);
            o.put("size", dst.length());
            o.put("time", System.currentTimeMillis());
            o.put("kind", homeworkKind(safe));   // v2.1.176：image/audio/video（面板/电视分流）
        } catch (Exception ignored) { }
        JSONArray a = listHomework();
        a.put(o);
        while (a.length() > MAX_HOMEWORK) a.remove(0);
        saveHomework(a);
        return o;
    }

    // ---- v2.1.176：置顶与自动过期（老洪：多个置顶；非置顶 7 天自动删） ----

    /** 置顶/取消置顶（kind 视为收藏夹，可多条并存；置顶项永不自动过期） */
    public boolean pinHomework(String id, boolean pin) {
        JSONArray a = listHomework();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) {
                try { o.put("pinned", pin); } catch (Exception ignored) { }
                saveHomework(a);
                return true;
            }
        }
        return false;
    }

    /** 列表输出前做两件事（展示与存储共用，幂等）：
      *  ① 非置顶且超过 7 天的条目连文件一起删除（v2.1.176 老洪指定）；
      *  ② 置顶项排到最前（多条置顶保持置顶动作的先后序，其后仍按时间序）。
      *  注意：列表是时间正序，置顶排"头部"即=最旧位，展示层倒序后自然在顶部。 */
    public JSONArray normalizeHomework() {
        JSONArray a = listHomework();
        long cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000;
        JSONArray pinned = new JSONArray();
        JSONArray rest = new JSONArray();
        boolean changed = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            boolean pin = o.optBoolean("pinned", false);
            long time = o.optLong("time", 0);
            if (!pin && time > 0 && time < cutoff) {
                // 七天前非置顶 → 连文件删除
                File f = homeworkFile(o.optString("id"), o.optString("ext"));
                if (f.exists()) f.delete();
                changed = true;
                continue;
            }
            if (pin) pinned.put(o); else rest.put(o);
        }
        if (changed) saveHomework(pinned.length() > 0 || rest.length() > 0 ? concat(pinned, rest) : new JSONArray());
        return concat(pinned, rest);
    }
    private static JSONArray concat(JSONArray a, JSONArray b) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < a.length(); i++) out.put(a.optJSONObject(i));
        for (int i = 0; i < b.length(); i++) out.put(b.optJSONObject(i));
        return out;
    }
    public File homeworkFile(String id, String ext) { return new File(homeworkDir(), id + "." + safeExt(ext)); }
    public void deleteHomework(String id) {
        JSONArray a = listHomework();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) {
                File f = homeworkFile(id, o.optString("ext"));
                if (f.exists()) f.delete();
                a.remove(i);
                break;
            }
        }
        saveHomework(a);
    }

    // ---- 传输文件索引 ----
    private File transferIndex() { return new File(root(), "files.json"); }
    public JSONArray listTransfer() {
        try {
            String s = readString(transferIndex());
            return s.isEmpty() ? new JSONArray() : new JSONArray(s);
        } catch (Exception e) { return new JSONArray(); }
    }
    private void saveTransfer(JSONArray a) {
        try { writeString(transferIndex(), a.toString()); } catch (Exception e) { Log.w(TAG, "saveTransfer", e); }
    }
    public JSONObject addTransfer(String fileName, File tmp, long size) {
        if (!transferDir().exists()) transferDir().mkdirs();
        String ext = extOf(fileName);
        String id = "tf" + System.currentTimeMillis();
        File dst = new File(transferDir(), id + "." + ext);
        if (!copy(tmp, dst)) return null;
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", fileName != null && !fileName.isEmpty() ? fileName : id + "." + ext);
            o.put("ext", ext);
            o.put("size", size > 0 ? size : dst.length());
            o.put("time", System.currentTimeMillis());
        } catch (Exception ignored) { }
        JSONArray a = listTransfer();
        a.put(o);
        while (a.length() > MAX_TRANSFER) a.remove(0);
        saveTransfer(a);
        return o;
    }
    public File transferFile(String id, String ext) { return new File(transferDir(), id + "." + safeExt(ext)); }
    public void deleteTransfer(String id) {
        JSONArray a = listTransfer();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) {
                File f = transferFile(id, o.optString("ext"));
                if (f.exists()) f.delete();
                a.remove(i);
                break;
            }
        }
        saveTransfer(a);
    }

    // ---- 状态（家长面板顶部展示）----
    public JSONObject state() {
        JSONObject o = new JSONObject();
        try {
            o.put("hasPassword", hasPassword());
            o.put("studyChannelVisible", isStudyChannelVisible());
            o.put("transferChannelVisible", isTransferChannelVisible());
            o.put("duanjuChannelVisible", isDuanjuVisible());
            o.put("hongguoChannelVisible", isHongguoVisible());
            o.put("liveEntryMode", Hawk.get(HawkConfig.LIVE_ENTRY_MODE, 2));
            o.put("homework", listHomework().length());
            o.put("transfer", listTransfer().length());
            o.put("version", AppVersion.versionName());
            o.put("ip", com.github.tvbox.osc.server.RemoteServer.getLocalIPAddress(ctx));
            o.put("port", com.github.tvbox.osc.server.RemoteServer.serverPort);
        } catch (Exception e) { Log.w(TAG, "state", e); }
        return o;
    }

    // ---- 工具 ----
    /** 按文件头嗅探图片类型（png/jpg/gif/webp），识别不出用兜底扩展名 */
    private static String detectImageExt(File f, String fallback) {
        try {
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] b = new byte[12];
                int n = in.read(b);
                if (n >= 8 && b[0] == (byte) 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
                if (n >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "jpg";
                if (n >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return "gif";
                if (n >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                        && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "webp";
            }
        } catch (Exception e) { }
        return fallback;
    }

    private static String safeExt(String e) {
        if (e == null) return "bin";
        String s = e.replaceAll("[^A-Za-z0-9]", "").toLowerCase();
        return s.isEmpty() ? "bin" : s;
    }
    private static String extOf(String name) {
        if (name == null) return "bin";
        int i = name.lastIndexOf('.');
        return i >= 0 && i < name.length() - 1 ? name.substring(i + 1) : "bin";
    }
    private static boolean copy(File src, File dst) {
        try {
            FileInputStream in = new FileInputStream(src);
            try (FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            in.close();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "copy fail", e);
            return false;
        }
    }
    private static String readString(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 1 << 20)];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, "UTF-8") : "";
        } catch (Exception e) { return ""; }
    }
    private static void writeString(File f, String s) throws Exception {
        if (!f.getParentFile().exists()) f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes("UTF-8"));
        }
    }
}