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
 * v2.1.148（Phase 3 题库）：家长自定义题库（filesDir/study/questions.json）。
 * - 格式兼容「题了个题」(StudyOnTV) 的 JSON 题库：{type,q,a[],k,tip,difficulty,...}，
 *   家长群流通的题库文件可直接导入（v1 支持 single 单选 / boolean 判断两类）。
 * - 主进程（StudyApi）写、:watch 进程（QuizActivity）读——每次调用都重读文件，不做静态缓存。
 * - 导入是整批事务：任何一题不合格本批全部拒绝（与题了个题一致，防脏数据入库）。
 *   仅参考 StudyOnTV（题了个题，仅限个人家庭使用）的机制设计，代码为本地重写。
 */
public class QuizStore {
    private static final String TAG = "QuizStore";
    private static final int MAX_QUESTIONS = 500;

    private static QuizStore instance;
    private final Context ctx;

    private QuizStore() { this.ctx = App.getInstance(); }

    public static synchronized QuizStore get() {
        if (instance == null) instance = new QuizStore();
        return instance;
    }

    private File index() {
        return new File(new File(ctx.getFilesDir(), "study"), "questions.json");
    }

    // ---- 读 ----
    public synchronized JSONArray list() {
        try {
            String s = readString(index());
            return s.isEmpty() ? new JSONArray() : new JSONArray(s);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public synchronized int count() { return list().length(); }

    // ---- 写 ----
    private void save(JSONArray a) {
        try {
            writeString(index(), a.toString());
        } catch (Exception e) {
            Log.w(TAG, "save", e);
        }
    }

    /** 新增一道（已过校验的完整题对象；自动分配 id），返回带 id 的对象 */
    public synchronized JSONObject add(JSONObject item) {
        JSONArray a = list();
        while (a.length() >= MAX_QUESTIONS) a.remove(0);
        JSONObject o = item;
        try {
            o = new JSONObject(item.toString());
            o.put("id", "qz" + System.currentTimeMillis());
            o.put("time", System.currentTimeMillis());
        } catch (Exception e) { return null; }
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

    /**
     * 批量导入（整批事务）。全部合法才入库。
     * @return JSONObject {ok, added, items}
     * @throws IllegalArgumentException 校验失败时抛出，message 说明第几题、什么问题
     */
    public synchronized JSONObject importItems(JSONArray items) throws IllegalArgumentException {
        if (items == null || items.length() == 0) throw new IllegalArgumentException("没有可导入的题目");
        if (items.length() > MAX_QUESTIONS) throw new IllegalArgumentException("单次导入最多 " + MAX_QUESTIONS + " 题");
        JSONArray cleaned = new JSONArray();
        for (int i = 0; i < items.length(); i++) {
            JSONObject raw = items.optJSONObject(i);
            if (raw == null) throw new IllegalArgumentException("第 " + (i + 1) + " 题不是有效对象");
            cleaned.put(validateItem(raw, i + 1));
        }
        // 分配 id（面板删题/导出去重依赖）
        long now = System.currentTimeMillis();
        for (int i = 0; i < cleaned.length(); i++) {
            JSONObject o = cleaned.optJSONObject(i);
            if (o != null) {
                try {
                    o.put("id", "qz" + now + "" + i);
                    o.put("time", now + i);
                } catch (Exception ignored) { }
            }
        }
        // 追加（超上限时先淘汰最旧的）
        JSONArray a = list();
        for (int i = 0; i < cleaned.length(); i++) a.put(cleaned.optJSONObject(i));
        while (a.length() > MAX_QUESTIONS) a.remove(0);
        save(a);
        JSONObject r = new JSONObject();
        try {
            r.put("ok", true).put("added", cleaned.length()).put("items", list());
        } catch (Exception ignored) { }
        return r;
    }

    /** 导出为题了个题兼容格式 */
    public synchronized JSONObject exportPack() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", "非凡TV自定义题库");
            o.put("version", 1);
            o.put("items", list());
        } catch (Exception ignored) { }
        return o;
    }

    // ---- 校验与归一化 ----
    /** single：q + 2-8 个非空选项 + k 在范围内；boolean：k 为 0(题干正确)/1(题干错误) */
    public static JSONObject validateItem(JSONObject raw, int seq) throws IllegalArgumentException {
        String where = "第 " + seq + " 题：";
        String type = raw.optString("type", "single");
        String q = raw.optString("q", "").trim();
        if (q.isEmpty()) throw new IllegalArgumentException(where + "题干不能为空");
        if (q.length() > 5000) throw new IllegalArgumentException(where + "题干过长（≤5000 字）");

        JSONObject o = new JSONObject();
        try {
            o.put("type", type);
            o.put("q", q);
            if ("boolean".equals(type)) {
                int k = raw.optInt("k", -1);
                if (k != 0 && k != 1) throw new IllegalArgumentException(where + "判断题 k 必须是 0(题干正确) 或 1(题干错误)");
                o.put("k", k);
            } else if ("single".equals(type)) {
                JSONArray src = raw.optJSONArray("a");
                if (src == null) throw new IllegalArgumentException(where + "缺少选项数组 a");
                JSONArray a = new JSONArray();
                for (int i = 0; i < src.length() && a.length() < 8; i++) {
                    String s = src.optString(i, "").trim();
                    if (!s.isEmpty()) a.put(s);
                }
                if (a.length() < 2) throw new IllegalArgumentException(where + "至少 2 个非空选项（2-8 个）");
                int k = raw.optInt("k", -1);
                if (k < 0 || k >= a.length()) throw new IllegalArgumentException(where + "正确项序号 k 越界（从 0 开始，共 " + a.length() + " 个选项）");
                o.put("a", a);
                o.put("k", k);
            } else {
                throw new IllegalArgumentException(where + "暂只支持 single(单选) / boolean(判断) 题型");
            }
            String tip = raw.optString("tip", "").trim();
            if (!tip.isEmpty()) o.put("tip", tip);
            int d = raw.optInt("difficulty", 2);
            o.put("difficulty", Math.max(1, Math.min(5, d)));
            String subject = raw.optString("subject", "").trim();
            if (!subject.isEmpty()) o.put("subject", subject);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException(where + "字段格式错误");
        }
        return o;
    }

    // ---- 文件 IO ----
    private static String readString(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 1 << 20)];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, "UTF-8") : "";
        } catch (Exception e) {
            return "";
        }
    }
    private static void writeString(File f, String s) throws Exception {
        if (!f.getParentFile().exists()) f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes("UTF-8"));
        }
    }
}
