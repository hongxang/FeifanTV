package com.github.tvbox.osc.study;

import android.content.Context;
import android.util.Log;

import com.github.tvbox.osc.base.App;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * v2.1.149（Phase 4 语音助手）：语音指令表（filesDir/study/voice_commands.json，照 QuizStore 模式）。
 * 每条指令：{id, kw(喊的话), act(动作类型), arg(动作参数), on(启用), boost(加权), thr(阈值,0=用默认)}。
 * 动作类型：
 * - page : home(首页)/movie(影视)/live(直播)/study(学习)/quiz(答题) —— 页面导航
 * - app  : arg 为识别关键词（maidong/ktv/karaoke 模糊匹配包名与应用名）
 * - volume : up(大点声)/down(小点声)
 * - query : remain(还能看多久)/time(现在几点)
 * 主进程（StudyApi/VoiceService）读写；默认表首启 seed，家长可增删改。
 */
public class VoiceStore {
    private static final String TAG = "VoiceStore";
    private static final int MAX_COMMANDS = 100;

    private static VoiceStore instance;
    private final Context ctx;

    private VoiceStore() { this.ctx = App.getInstance(); }

    public static synchronized VoiceStore get() {
        if (instance == null) instance = new VoiceStore();
        return instance;
    }

    private File index() {
        return new File(new File(ctx.getFilesDir(), "study"), "voice_commands.json");
    }

    // ---- 默认指令表（首启 seed；kw 与方案文档关键词规划一致）----
    private static Object[][] DEFAULTS = {
            // 麦动KTV——喊歌就开（老洪拍板的核心场景）
            {"打开麦动", "app", "麦动"},
            {"我要唱歌", "app", "麦动"},
            {"唱卡拉OK", "app", "麦动"},
            // 页面导航
            {"看电视", "page", "home"},
            {"我要看电视", "page", "home"},
            {"看电影", "page", "movie"},
            {"看直播", "page", "live"},
            {"写作业", "page", "study"},
            {"我要答题", "page", "quiz"},
            // 音量
            {"大点声", "volume", "up"},
            {"声音大一点", "volume", "up"},
            {"小点声", "volume", "down"},
            {"声音小一点", "volume", "down"},
            // 查询
            {"还能看多久", "query", "remain"},
            {"现在几点", "query", "time"},
    };

    // ---- 读 ----
    public synchronized JSONArray list() {
        try {
            File f = index();
            if (!f.exists()) {
                JSONArray seeded = seedDefaults();
                return seeded;
            }
            String s = readString(f);
            return s.isEmpty() ? new JSONArray() : new JSONArray(s);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** 启用的指令（生成 KWS 关键词表用） */
    public synchronized JSONArray enabledList() {
        JSONArray all = list();
        JSONArray r = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && o.optInt("on", 1) == 1) r.put(o);
        }
        return r;
    }

    // ---- 写 ----
    private void save(JSONArray a) {
        try {
            writeString(index(), a.toString());
        } catch (Exception e) {
            Log.w(TAG, "save", e);
        }
    }

    private JSONArray seedDefaults() {
        JSONArray a = new JSONArray();
        try {
            for (Object[] d : DEFAULTS) {
                JSONObject o = new JSONObject();
                o.put("id", "vc" + System.currentTimeMillis() + "_" + a.length());
                o.put("kw", d[0]);
                o.put("act", d[1]);
                o.put("arg", d[2]);
                o.put("on", 1);
                o.put("boost", 1.0);
                o.put("thr", 0.0);
                a.put(o);
            }
            save(a);
        } catch (Exception e) {
            Log.w(TAG, "seedDefaults", e);
        }
        return a;
    }

    /** 新增一条指令（校验后），返回带 id 的对象 */
    public synchronized JSONObject add(String kw, String act, String arg) {
        if (kw == null || kw.trim().isEmpty()) return null;
        kw = kw.trim();
        // 去重：同关键词只留一条
        JSONArray a = list();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && kw.equals(o.optString("kw"))) return o;
        }
        JSONObject o = new JSONObject();
        try {
            o.put("id", "vc" + System.currentTimeMillis());
            o.put("kw", kw);
            o.put("act", act);
            o.put("arg", arg == null ? "" : arg.trim());
            o.put("on", 1);
            o.put("boost", 1.0);
            o.put("thr", 0.0);
        } catch (Exception e) {
            return null;
        }
        while (a.length() >= MAX_COMMANDS) a.remove(0);
        a.put(o);
        save(a);
        return o;
    }

    public synchronized boolean delete(String id) {
        JSONArray a = list();
        boolean hit = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && id != null && id.equals(o.optString("id"))) {
                a.remove(i);
                hit = true;
                break;
            }
        }
        if (hit) save(a);
        return hit;
    }

    /** 启/停一条指令 */
    public synchronized boolean toggle(String id, boolean on) {
        JSONArray a = list();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && id != null && id.equals(o.optString("id"))) {
                try {
                    o.put("on", on ? 1 : 0);
                    save(a);
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }
        }
        return false;
    }

    // ---- 文件 IO（照 QuizStore）----
    private String readString(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return bos.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private void writeString(File f, String s) throws Exception {
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        FileOutputStream out = new FileOutputStream(f, false);
        out.write(s.getBytes("UTF-8"));
        out.flush();
        out.close();
    }
}
