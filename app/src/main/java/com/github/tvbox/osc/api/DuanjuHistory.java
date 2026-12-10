package com.github.tvbox.osc.api;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 短剧观看历史（v2.1.187：红果 + 各源通用；老洪：要知道看到哪集、看过哪些集）
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 需求（老洪 2026-12-04）：①详情页已看集数灰显、未看正常（对齐红果官方）
 *  ②知道上次播放到第几集（详情页续播按钮 + 历史页展示）③历史页：最近看过
 *  的剧，点击直达详情。
 *
 * 存储：/sdcard/feifanTV/duanju/duanju_history.json =
 *   {"dramas":[{drama 原始 JSON, ep:当前集号, eps:[已看集号…], ts:亳秒}]}
 *  - 同剧更新（ep/eps/ts/drama 刷新，移到最前）；上限 100 部（超出淘汰最旧）
 *  - 跨进程：红果 :hongguo 与主进程共用同一数据目录（同 applicationId），
 *    低频写（用户操作级），read-modify-write 足够。
 *
 * ═══ v2.1.193：存储层重构（老洪实案：重新推送 APK 后历史/收藏丢失）═══
 *  排查：模拟器复刻电视同款分段安装，数据幸存——排除标准行为，TCL ROM
 *  升级链路存在清私有数据的黑箱。三重防御：
 *  ① 主存储挪 /sdcard/feifanTV/duanju/——任何安装/卸载链路都不碰公共目录；
 *  ② 双文件自动回退：主档损毁/丢失时读 .bak 恢复，写链 tmp→主→旧主转 bak，
 *     任何中断至少留一份；
 *  ③ 首启自动迁移：旧 files/ 有数据且新家为空 → 搬迁（一次性，幂等）。
 *  外部目录不可写时回退私有目录（模拟器/无卡场景功能不中断）。
 *
 * 记录时机：播放页「起播成功」（STATE_PLAYING，非 startPlay——解析失败/跳过
 * 的集不算看过）。eps 上限：每部记最近 500 集（防超长剧无限膨胀）。
 */
public final class DuanjuHistory {

    private DuanjuHistory() {
    }

    private static final String FILE = "duanju_history.json";
    private static final int MAX_DRAMAS = 100;
    private static final int MAX_EPS = 500;

    /** v2.1.193：主存储目录——外部 /sdcard/feifanTV/duanju（不可写时回退私有 files）。 */
    static File storeDir() {
        try {
            File ext = new File(android.os.Environment.getExternalStorageDirectory(),
                    "feifanTV/duanju");
            if (!ext.isDirectory()) ext.mkdirs();
            if (ext.isDirectory() && ext.canWrite()) return ext;
        } catch (Throwable ignored) { }
        return com.github.tvbox.osc.base.App.getInstance().getFilesDir();
    }

    private static File file() {
        return new File(storeDir(), FILE);
    }

    /** v2.1.193：备份档（主档损毁/丢失时回退）。 */
    private static File bakFile() {
        return new File(storeDir(), FILE + ".bak");
    }

    /** v2.1.193：旧私有目录路径（仅迁移读）。 */
    private static File legacyFile() {
        return new File(com.github.tvbox.osc.base.App.getInstance().getFilesDir(), FILE);
    }

    /** 读单个 JSON 文件的 dramas 数组；空/坏/不存在返回 null。 */
    private static JSONArray readFile(File f) {
        try {
            if (f == null || !f.isFile() || f.length() == 0) return null;
            byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
            JSONObject root = new JSONObject(new String(b, StandardCharsets.UTF_8));
            JSONArray arr = root.optJSONArray("dramas");
            return arr == null ? null : arr;
        } catch (Throwable t) {
            return null;
        }
    }

    private static synchronized JSONArray readAll() {
        JSONArray arr = readFile(file());
        if (arr == null) {
            // v2.1.193：主档丢失/损毁 → 备份档回退（并立即写回主档）
            JSONArray bak = readFile(bakFile());
            if (bak != null && bak.length() > 0) {
                com.github.tvbox.osc.base.App.trace("DuanjuHistory 主档异常，已从.bak恢复 " + bak.length() + "条");
                arr = bak;
                writeAll(bak);
            }
        }
        if (arr == null || arr.length() == 0) {
            // v2.1.193：一次性迁移——旧私有目录有数据且新家为空 → 搬迁
            try {
                JSONArray legacy = readFile(legacyFile());
                if (legacy != null && legacy.length() > 0
                        && !legacyFile().getAbsolutePath().equals(file().getAbsolutePath())) {
                    com.github.tvbox.osc.base.App.trace("DuanjuHistory 迁移旧数据 " + legacy.length() + " 条");
                    writeAll(legacy);
                    return legacy;
                }
            } catch (Throwable ignored) { }
        }
        return arr == null ? new JSONArray() : arr;
    }

    private static synchronized void writeAll(JSONArray dramas) {
        try {
            JSONObject root = new JSONObject();
            root.put("dramas", dramas);
            File dir = storeDir();
            File f = file();
            File tmp = new File(dir, FILE + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(root.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            // v2.1.193：写链 tmp→主；成功后旧主滚动为 .bak（任意中断至少留一份）
            boolean ok = tmp.renameTo(f);
            if (!ok) {
                f.delete();
                ok = tmp.renameTo(f);
            }
            if (!ok) throw new java.io.IOException("历史写盘失败");
            try (java.io.FileInputStream in = new java.io.FileInputStream(f);
                 FileOutputStream out = new FileOutputStream(bakFile())) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            } catch (Throwable ignored) { }
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("DuanjuHistory 写盘失败: " + t);
        }
    }

    private static JSONObject find(JSONArray arr, String dramaId) {
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && dramaId.equals(o.optJSONObject("drama").optString("id"))) return o;
        }
        return null;
    }

    /**
     * 记录播放（播放页起播成功时调用）。
     *
     * @param d   剧（存完整对象——历史页点击零网络直达详情，同收藏策略）
     * @param ep  集号（章节 currentEpisode 语义，1 起）
     */
    public static void record(DuanjuApi.Drama d, int ep) {
        if (d == null || d.id().isEmpty() || ep <= 0) return;
        try {
            JSONArray arr = readAll();
            // 移除旧位（更新后插回队头）
            JSONArray neu = new JSONArray();
            JSONObject old = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && d.id().equals(o.optJSONObject("drama").optString("id"))) old = o;
                else neu.put(o);
            }
            if (old == null) {
                old = new JSONObject();
                old.put("eps", new JSONArray());
            }
            // drama 元数据刷新（封面/集数可能更新）
            old.put("drama", new JSONObject(d.raw.toString()));
            JSONArray eps = old.optJSONArray("eps");
            if (eps == null) eps = new JSONArray();
            Set<String> set = new HashSet<>();
            for (int i = 0; i < eps.length(); i++) set.add(String.valueOf(eps.optInt(i, 0)));
            set.add(String.valueOf(ep));
            JSONArray epsNew = new JSONArray();
            for (String s : set) if (!"0".equals(s)) epsNew.put(Integer.parseInt(s));
            // 上限裁剪：保最近 MAX_EPS（排序后取前 N）
            List<Integer> nums = new ArrayList<>();
            for (int i = 0; i < epsNew.length(); i++) nums.add(epsNew.optInt(i));
            java.util.Collections.sort(nums);
            while (nums.size() > MAX_EPS) nums.remove(0);
            JSONArray trimmed = new JSONArray();
            for (int n : nums) trimmed.put(n);
            old.put("eps", trimmed);
            old.put("ep", ep);
            old.put("ts", System.currentTimeMillis());
            // 插队头 + 总量上限
            JSONArray out = new JSONArray();
            out.put(old);
            for (int i = 0; i < neu.length() && i < MAX_DRAMAS - 1; i++) out.put(neu.opt(i));
            writeAll(out);
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("DuanjuHistory record失败: " + t);
        }
    }

    /** 上次看到第几集（没看过返回 0）。 */
    public static int lastEpisode(String dramaId) {
        if (dramaId == null || dramaId.isEmpty()) return 0;
        JSONObject o = find(readAll(), dramaId);
        return o == null ? 0 : o.optInt("ep", 0);
    }

    /** 已看集号集合（详情页灰显用）。 */
    public static Set<Integer> watchedSet(String dramaId) {
        Set<Integer> out = new HashSet<>();
        if (dramaId == null || dramaId.isEmpty()) return out;
        JSONObject o = find(readAll(), dramaId);
        if (o == null) return out;
        JSONArray eps = o.optJSONArray("eps");
        if (eps != null) for (int i = 0; i < eps.length(); i++) {
            int n = eps.optInt(i, 0);
            if (n > 0) out.add(n);
        }
        return out;
    }

    /** 单条历史（历史页用）。 */
    public static final class Entry {
        public final DuanjuApi.Drama drama;
        public final int ep;          // 上次看到
        public final int watched;     // 累计看过几集
        public final long ts;

        Entry(JSONObject o) {
            this.drama = new DuanjuApi.Drama(o.optJSONObject("drama"));
            this.ep = o.optInt("ep", 0);
            JSONArray eps = o.optJSONArray("eps");
            this.watched = eps == null ? 0 : eps.length();
            this.ts = o.optLong("ts", 0);
        }
    }

    /** 历史列表（新→旧），读档失败给空表。 */
    public static List<Entry> list() {
        List<Entry> out = new ArrayList<>();
        JSONArray arr = readAll();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null || o.optJSONObject("drama") == null) continue;
            try {
                out.add(new Entry(o));
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** 移除一部（历史页长按）。 */
    public static void remove(String dramaId) {
        if (dramaId == null || dramaId.isEmpty()) return;
        JSONArray arr = readAll();
        JSONArray neu = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && dramaId.equals(o.optJSONObject("drama").optString("id"))) continue;
            neu.put(o);
        }
        writeAll(neu);
    }

    /** 清空全部。 */
    public static void clear() {
        writeAll(new JSONArray());
    }
}
