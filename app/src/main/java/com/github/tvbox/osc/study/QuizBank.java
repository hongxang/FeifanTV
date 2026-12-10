package com.github.tvbox.osc.study;

import android.content.Context;

import com.github.tvbox.osc.base.App;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

/**
 * v2.1.148（Phase 3 题库）：出题引擎。
 * - 数学口算运行时程序生成（范围 10/20/100 可配，加减法、干扰项取易错值 ±1/±2/±10）；
 * - 语文三型（看字选拼音 / 看拼音选字 / 选含字词）+ 古诗「下一句」从内置
 *   grade1.json（部编一年级上下册 693 字 + 拼音 + 组词 + 11 首古诗）随机生成；
 * - 家长自定义题（QuizStore，题了个题兼容格式）优先混入；
 * - 组题配比参考 StudyOnTV（题了个题）按组闯关：自定义 ≤1/3、数学/语文 4:4、古诗 2。
 *   仅参考其机制设计，代码为本地重写。
 */
public class QuizBank {
    /** 出好的题（统一为 2-4 个选项的单选结构） */
    public static class Item {
        public String q;
        public String[] opts = new String[0];
        public int correct;
        public String tip = "";
    }

    private static JSONArray sChars;      // grade1.json chars
    private static JSONArray sPoems;      // grade1.json poems
    private static boolean sLoaded;

    private static synchronized void ensureLoaded() {
        if (sLoaded) return;
        sLoaded = true; // 失败也只试一次，答题页降级为纯数学+自定义题
        try {
            Context c = App.getInstance();
            InputStream in = c.getAssets().open("study/grade1.json");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            JSONObject d = new JSONObject(bo.toString("UTF-8"));
            sChars = d.optJSONArray("chars");
            sPoems = d.optJSONArray("poems");
        } catch (Throwable t) {
            sChars = null;
            sPoems = null;
        }
    }

    // ---- 组题 ----
    public static List<Item> buildGroup(int groupSize, JSONArray custom, Random r, HashSet<String> usedKeys) {
        ensureLoaded();
        List<Item> group = new ArrayList<>();

        // 自定义题：最多占 1/3（组内优先出）
        int customCount = 0;
        if (custom != null && custom.length() > 0) {
            List<JSONObject> cs = new ArrayList<>();
            for (int i = 0; i < custom.length(); i++) {
                JSONObject o = custom.optJSONObject(i);
                if (o != null) cs.add(o);
            }
            int want = Math.min(cs.size(), Math.max(1, groupSize / 3));
            for (int i = 0; i < want; i++) {
                JSONObject o = cs.get(r.nextInt(cs.size()));
                Item it = fromCustom(o);
                if (it != null) group.add(it);
            }
            customCount = group.size();
        }

        // 剩余配额：数学 40% / 语文 40% / 古诗 20%
        int rest = groupSize - customCount;
        int mathCount = (int) Math.round(rest * 0.4);
        int poemCount = rest - mathCount - (int) Math.round(rest * 0.4);
        int zhCount = rest - mathCount - poemCount;
        int zhSub = r.nextInt(3);

        for (int i = 0; i < mathCount; i++) group.add(genMath(QuizPrefs.mathMax(), r));
        for (int i = 0; i < zhCount; i++) {
            Item it = null;
            for (int t = 0; t < 3 && it == null; t++) {
                int type = (zhSub + t + i) % 3; // 三型轮转，一题一型
                it = type == 0 ? genZiPy(r, usedKeys) : type == 1 ? genPyZi(r, usedKeys) : genWord(r, usedKeys);
            }
            group.add(it != null ? it : genMath(QuizPrefs.mathMax(), r)); // 字表不可用兜底
        }
        for (int i = 0; i < poemCount; i++) {
            Item it = genPoem(r, usedKeys);
            group.add(it != null ? it : genMath(QuizPrefs.mathMax(), r));
        }
        return group;
    }

    // ---- 数学口算 ----
    private static Item genMath(int max, Random r) {
        boolean add = r.nextInt(10) < 6; // 加法略多
        int a, b, c;
        if (add) {
            if (max <= 20) { // 一年级 20 以内：和不超过 20
                a = 1 + r.nextInt(max - 1);
                int bMax = Math.max(1, max - a);
                b = 1 + r.nextInt(bMax);
                if (a + b > max) b = Math.max(1, max - a);
            } else {
                a = 10 + r.nextInt(max - 10);
                b = 1 + r.nextInt(Math.max(1, Math.min(max - a, a)));
            }
            c = a + b;
        } else {
            if (max <= 20) {
                a = 2 + r.nextInt(max - 1);
                b = 1 + r.nextInt(a - 1 + 1);
            } else {
                a = 10 + r.nextInt(max - 10 + 1);
                b = 1 + r.nextInt(Math.min(a, 20));
            }
            c = a - b;
        }
        Item it = new Item();
        it.q = a + (add ? " + " : " - ") + b + " = ?";
        it.tip = "答案是 " + c + "。";
        // 易错干扰项：±1 / ±2 / ±10 / 进退位错
        HashSet<Integer> cand = new HashSet<>();
        int[] deltas = {1, -1, 2, -2, 10, -10, 11, -9};
        for (int d : deltas) {
            int v = c + d;
            if (v >= 0 && v != c) cand.add(v);
        }
        if (add) { cand.add(a + b + 1); cand.add(Math.max(0, a + b - 1)); cand.add(a + (b + 1)); }
        else { cand.add(Math.max(0, a - b + 1)); cand.add(Math.max(0, a - b - 1)); cand.add(Math.max(0, a - (b + 1))); }
        List<Integer> ds = new ArrayList<>(cand);
        List<String> opts = new ArrayList<>();
        opts.add(String.valueOf(c));
        int correct = 0;
        while (opts.size() < 4 && !ds.isEmpty()) {
            int v = ds.get(r.nextInt(ds.size()));
            String s = String.valueOf(v);
            if (!opts.contains(s)) opts.add(s);
        }
        while (opts.size() < 4) opts.add(String.valueOf(c + opts.size() * 3 + 1));
        // 正确项随机落位
        int[] order = new int[opts.size()];
        List<Integer> idxList = new ArrayList<>();
        for (int i = 0; i < opts.size(); i++) idxList.add(i);
        for (int i = 0; i < opts.size(); i++) {
            int pick = r.nextInt(idxList.size());
            order[i] = idxList.remove(pick);
        }
        it.opts = new String[order.length];
        for (int i = 0; i < order.length; i++) {
            it.opts[i] = opts.get(order[i]);
            if (order[i] == 0) it.correct = i;
        }
        return it;
    }

    // ---- 语文：看字选拼音 ----
    private static Item genZiPy(Random r, HashSet<String> used) {
        JSONObject c = pickChar(r, used);
        if (c == null) return null;
        String zi = c.optString("zi");
        String py = c.optString("py");
        JSONArray alt = c.optJSONArray("alt");
        HashSet<String> avoid = new HashSet<>();
        avoid.add(py);
        if (alt != null) for (int i = 0; i < alt.length(); i++) avoid.add(alt.optString(i));

        // 优先同声母（念起来更相近、更有区分度），不足再全池补
        List<String> sameInit = new ArrayList<>();
        List<String> others = new ArrayList<>();
        if (sChars != null) {
            for (int i = 0; i < sChars.length(); i++) {
                JSONObject o = sChars.optJSONObject(i);
                if (o == null) continue;
                String p = o.optString("py");
                if (avoid.contains(p)) continue;
                if (o.optJSONArray("alt") != null) {
                    boolean clash = false;
                    for (int j = 0; j < o.optJSONArray("alt").length(); j++)
                        if (avoid.contains(o.optJSONArray("alt").optString(j))) { clash = true; break; }
                    if (clash) continue;
                }
                if (p.isEmpty() || p.equals(py)) continue;
                (p.charAt(0) == py.charAt(0) && sameInit.size() < 12 ? sameInit : others).add(p);
            }
        }
        List<String> opts = new ArrayList<>();
        opts.add(py);
        List<String> pool = new ArrayList<>(sameInit);
        while (opts.size() < 4) {
            String cand;
            if (!pool.isEmpty()) cand = pool.remove(r.nextInt(pool.size()));
            else if (!others.isEmpty()) cand = others.remove(r.nextInt(others.size()));
            else break;
            if (!opts.contains(cand)) opts.add(cand);
        }
        if (opts.size() < 2) return null;

        Item it = new Item();
        it.q = "「" + zi + "」怎么读？";
        it.tip = zi + " 读 " + py + buildWordsTip(c);
        it.opts = shuffle(opts, r);
        for (int i = 0; i < it.opts.length; i++) if (it.opts[i].equals(py)) it.correct = i;
        return it;
    }

    // ---- 语文：看拼音选字 ----
    private static Item genPyZi(Random r, HashSet<String> used) {
        JSONObject c = pickChar(r, used);
        if (c == null) return null;
        String zi = c.optString("zi");
        String py = c.optString("py");
        List<String> opts = new ArrayList<>();
        opts.add(zi);
        List<JSONObject> sameInit = new ArrayList<>();
        List<JSONObject> others = new ArrayList<>();
        if (sChars != null) {
            for (int i = 0; i < sChars.length(); i++) {
                JSONObject o = sChars.optJSONObject(i);
                if (o == null) continue;
                String z = o.optString("zi");
                if (z.equals(zi) || z.isEmpty()) continue;
                // 干扰字不能与目标同音（含异读）
                if (o.optString("py").equals(py)) continue;
                JSONArray alt = o.optJSONArray("alt");
                boolean clash = false;
                if (alt != null) for (int j = 0; j < alt.length(); j++)
                    if (py.equals(alt.optString(j))) { clash = true; break; }
                if (clash) continue;
                (o.optString("py").charAt(0) == py.charAt(0) && sameInit.size() < 12 ? sameInit : others).add(o);
            }
        }
        List<JSONObject> pool = new ArrayList<>(sameInit);
        while (opts.size() < 4) {
            JSONObject cand;
            if (!pool.isEmpty()) cand = pool.remove(r.nextInt(pool.size()));
            else if (!others.isEmpty()) cand = others.remove(r.nextInt(others.size()));
            else break;
            if (!opts.contains(cand.optString("zi"))) opts.add(cand.optString("zi"));
        }
        if (opts.size() < 2) return null;

        Item it = new Item();
        it.q = "哪个字读「" + py + "」？";
        it.tip = "「" + zi + "」读 " + py + buildWordsTip(c);
        it.opts = shuffle(opts, r);
        for (int i = 0; i < it.opts.length; i++) if (it.opts[i].equals(zi)) it.correct = i;
        return it;
    }

    // ---- 语文：选含字词 ----
    private static Item genWord(Random r, HashSet<String> used) {
        // 只挑组词 ≥2 的字
        JSONObject c = null;
        for (int t = 0; t < 24 && c == null; t++) {
            JSONObject o = pickChar(r, used);
            if (o != null && o.optJSONArray("words") != null && o.optJSONArray("words").length() >= 2) c = o;
        }
        if (c == null) return null;
        String zi = c.optString("zi");
        JSONArray words = c.optJSONArray("words");
        String right = words.optString(r.nextInt(words.length()), "");

        List<String> opts = new ArrayList<>();
        opts.add(right);
        List<String> sameLen = new ArrayList<>();
        List<String> others = new ArrayList<>();
        if (sChars != null) {
            for (int i = 0; i < sChars.length() && others.size() + sameLen.size() < 40; i++) {
                JSONObject o = sChars.optJSONObject(i);
                if (o == null) continue;
                JSONArray ws = o.optJSONArray("words");
                if (ws == null) continue;
                for (int j = 0; j < ws.length(); j++) {
                    String w = ws.optString(j);
                    if (w.isEmpty() || w.contains(zi) || opts.contains(w)) continue;
                    (w.length() == right.length() && sameLen.size() < 10 ? sameLen : others).add(w);
                }
            }
        }
        List<String> pool = new ArrayList<>(sameLen);
        while (opts.size() < 4) {
            String cand;
            if (!pool.isEmpty()) cand = pool.remove(r.nextInt(pool.size()));
            else if (!others.isEmpty()) cand = others.remove(r.nextInt(others.size()));
            else break;
            if (!opts.contains(cand)) opts.add(cand);
        }
        if (opts.size() < 2) return null;

        Item it = new Item();
        it.q = "下面哪个词里有「" + zi + "」？";
        it.tip = "「" + zi + "」" + buildWordsTip(c);
        it.opts = shuffle(opts, r);
        for (int i = 0; i < it.opts.length; i++) if (it.opts[i].equals(right)) it.correct = i;
        return it;
    }

    // ---- 古诗：下一句 ----
    private static Item genPoem(Random r, HashSet<String> used) {
        if (sPoems == null || sPoems.length() == 0) return null;
        JSONObject poem = null;
        int lineAt = -1;
        for (int t = 0; t < 24 && poem == null; t++) {
            JSONObject p = sPoems.optJSONObject(r.nextInt(sPoems.length()));
            if (p == null) continue;
            JSONArray l = p.optJSONArray("l");
            if (l == null || l.length() < 2) continue;
            int i = r.nextInt(l.length() - 1);
            String key = "poem:" + p.optString("t") + ":" + i;
            if (used != null && used.contains(key)) continue;
            poem = p;
            lineAt = i;
            if (used != null) used.add(key);
        }
        if (poem == null) return null;
        JSONArray lines = poem.optJSONArray("l");
        String right = lines.optString(lineAt + 1, "");
        String title = poem.optString("t");
        String author = poem.optString("a");

        List<String> opts = new ArrayList<>();
        opts.add(right);
        if (sPoems != null) {
            int guard = 0;
            while (opts.size() < 4 && guard++ < 60) {
                JSONObject p2 = sPoems.optJSONObject(r.nextInt(sPoems.length()));
                JSONArray l2 = p2 == null ? null : p2.optJSONArray("l");
                if (l2 == null || l2.length() == 0) continue;
                String cand = l2.optString(r.nextInt(l2.length()), "");
                if (cand.isEmpty() || cand.equals(title) || opts.contains(cand)) continue;
                if (poem.optJSONArray("l") != null) {
                    boolean inSame = false;
                    JSONArray l1 = poem.optJSONArray("l");
                    for (int j = 0; j < l1.length(); j++) if (l1.optString(j).equals(cand)) { inSame = true; break; }
                    if (inSame) continue;
                }
                opts.add(cand);
            }
        }
        if (opts.size() < 2) return null;

        Item it = new Item();
        it.q = "《" + title + "》「" + lines.optString(lineAt, "") + "」的下一句是？";
        it.tip = "《" + title + "》" + author + "：" + joinLines(lines);
        it.opts = shuffle(opts, r);
        for (int i = 0; i < it.opts.length; i++) if (it.opts[i].equals(right)) it.correct = i;
        return it;
    }

    // ---- 自定义题（题了个题格式 → 统一结构）----
    public static Item fromCustom(JSONObject o) {
        try {
            String type = o.optString("type", "single");
            Item it = new Item();
            it.q = o.optString("q", "");
            it.tip = o.optString("tip", "");
            if ("boolean".equals(type)) {
                it.opts = new String[]{"正确", "错误"};
                it.correct = o.optInt("k", 0) == 1 ? 1 : 0;
            } else {
                JSONArray a = o.optJSONArray("a");
                if (a == null || a.length() < 2) return null;
                List<String> os = new ArrayList<>();
                for (int i = 0; i < a.length() && os.size() < 4; i++) {
                    String s = a.optString(i, "");
                    if (!s.isEmpty()) os.add(s);
                }
                it.opts = os.toArray(new String[0]);
                int k = o.optInt("k", 0);
                it.correct = Math.max(0, Math.min(k, it.opts.length - 1));
            }
            if (it.q.isEmpty() || it.opts.length < 2) return null;
            return it;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---- 工具 ----
    /** 随机挑一个没出过的字（used 去重；耗尽则放行重复） */
    private static JSONObject pickChar(Random r, HashSet<String> used) {
        if (sChars == null || sChars.length() == 0) return null;
        for (int t = 0; t < 24; t++) {
            int i = r.nextInt(sChars.length());
            JSONObject o = sChars.optJSONObject(i);
            if (o == null) continue;
            String zi = o.optString("zi");
            if (zi.isEmpty() || o.optString("py").isEmpty()) continue;
            String key = "char:" + zi;
            if (used != null && used.contains(key) && t < 16) continue;
            if (used != null) used.add(key);
            return o;
        }
        return null;
    }

    private static String buildWordsTip(JSONObject c) {
        JSONArray ws = c.optJSONArray("words");
        if (ws == null || ws.length() == 0) return "";
        StringBuilder sb = new StringBuilder("，组词：");
        for (int i = 0; i < ws.length() && i < 4; i++) {
            if (i > 0) sb.append("、");
            sb.append(ws.optString(i));
        }
        return sb.toString();
    }

    private static String joinLines(JSONArray lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length(); i++) {
            if (i > 0) sb.append("，");
            sb.append(lines.optString(i));
        }
        return sb.append("。").toString();
    }

    private static String[] shuffle(List<String> list, Random r) {
        String[] a = list.toArray(new String[0]);
        for (int i = a.length - 1; i > 0; i--) {
            int j = r.nextInt(i + 1);
            String t = a[i]; a[i] = a[j]; a[j] = t;
        }
        return a;
    }
}
