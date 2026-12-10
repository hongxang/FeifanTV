package com.github.tvbox.osc.api;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 短剧收藏（v2.1.187：红果 + 各源通用；老洪：红果短剧要有历史和收藏）
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 存储：/sdcard/feifanTV/duanju/duanju_favorites.json = {"dramas":[drama 原始 JSON, ...]}，
 * 新收藏插队头（新→旧展示）。收藏存完整 drama 对象（点击零网络直达详情页）。
 *
 * ═══ v2.1.193：存储层重构（老洪实案：重新推送 APK 后历史/收藏丢失）═══
 *  同 DuanjuHistory：主存储挪 /sdcard/feifanTV/duanju/（TCL ROM 升级黑箱
 *  不碰公共目录）+ 主/备双文件自动回退 + 旧 files/ 数据自动迁移。
 *  外部目录不可写时回退私有目录。
 *
 * 跨进程：红果系（:hongguo）与短剧系（主进程）共用同一数据目录（同
 * applicationId）。低频操作（用户手点），每次 read-modify-write 前重读文件
 * + 原子写，竞态窗口远小于操作间隔，最后写赢语义足够。
 */
public final class DuanjuFavorite {

    private DuanjuFavorite() {
    }

    private static final String FILE = "duanju_favorites.json";

    /** v2.1.193：主存储目录（与历史同目录）。 */
    private static File storeDir() {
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

    private static File bakFile() {
        return new File(storeDir(), FILE + ".bak");
    }

    private static File legacyFile() {
        return new File(com.github.tvbox.osc.base.App.getInstance().getFilesDir(), FILE);
    }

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
            JSONArray bak = readFile(bakFile());
            if (bak != null && bak.length() > 0) {
                com.github.tvbox.osc.base.App.trace("DuanjuFav 主档异常，已从.bak恢复 " + bak.length() + "条");
                arr = bak;
                writeAll(bak);
            }
        }
        if (arr == null || arr.length() == 0) {
            try {
                JSONArray legacy = readFile(legacyFile());
                if (legacy != null && legacy.length() > 0
                        && !legacyFile().getAbsolutePath().equals(file().getAbsolutePath())) {
                    com.github.tvbox.osc.base.App.trace("DuanjuFav 迁移旧数据 " + legacy.length() + " 条");
                    writeAll(legacy);
                    return legacy;
                }
            } catch (Throwable ignored) { }
        }
        return arr == null ? new JSONArray() : arr;
    }

    /** 写回：tmp→主→旧主转 .bak（任意中断至少留一份）。 */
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
            boolean ok = tmp.renameTo(f);
            if (!ok) {
                f.delete();
                ok = tmp.renameTo(f);
            }
            if (!ok) throw new IOException("收藏写盘失败");
            try (java.io.FileInputStream in = new java.io.FileInputStream(f);
                 FileOutputStream out = new FileOutputStream(bakFile())) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            } catch (Throwable ignored) { }
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("DuanjuFav 写盘失败: " + t);
        }
    }

    /** 是否已收藏。 */
    public static boolean isFav(String dramaId) {
        if (dramaId == null || dramaId.isEmpty()) return false;
        JSONArray arr = readAll();
        for (int i = 0; i < arr.length(); i++)
            if (dramaId.equals(arr.optJSONObject(i).optString("id"))) return true;
        return false;
    }

    /** 收藏/取消切换。返回切换后状态：true=已收藏。 */
    public static boolean toggle(DuanjuApi.Drama d) {
        if (d == null || d.id().isEmpty()) return false;
        String id = d.id();
        JSONArray arr = readAll();
        for (int i = 0; i < arr.length(); i++) {
            if (id.equals(arr.optJSONObject(i).optString("id"))) {
                JSONArray neu = new JSONArray();
                for (int k = 0; k < arr.length(); k++) if (k != i) neu.put(arr.opt(k));
                writeAll(neu);
                return false;
            }
        }
        // 新收藏插队头（新→旧）
        JSONArray neu = new JSONArray();
        neu.put(d.raw);
        for (int k = 0; k < arr.length(); k++) neu.put(arr.opt(k));
        writeAll(neu);
        return true;
    }

    /** 取消收藏（确定删，不切换）。 */
    public static void remove(String dramaId) {
        if (dramaId == null || dramaId.isEmpty()) return;
        JSONArray arr = readAll();
        JSONArray neu = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && dramaId.equals(o.optString("id"))) continue;
            neu.put(o);
        }
        writeAll(neu);
    }

    /** 收藏列表（新→旧），读档失败给空表。 */
    public static List<DuanjuApi.Drama> list() {
        List<DuanjuApi.Drama> out = new ArrayList<>();
        JSONArray arr = readAll();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            try {
                out.add(new DuanjuApi.Drama(new JSONObject(o.toString())));
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    public static int size() {
        return readAll().length();
    }
}
