package com.github.tvbox.osc.util;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 中国城市/县城中文地名表（assets/cities-cn.tsv，GeoNames CC BY 4.0 生成）。
 * v2.1.120 halo-tv 移植：整体移植自 aerial-tv Cities.kt（MIT）。
 *
 * 为什么需要本地表：Open-Meteo 的地理编码器认不了多少中文名——
 * "商丘""泉州"查无结果，"安庆"查到的是江苏的村庄而不是安徽的安庆（aerial issue #187）。
 * 表内先市后县（同名的几个地方按此序取第一个）。
 */
public final class Cities {

    public static class City {
        public final String name;
        public final List<String> aliases;
        public final String province;
        public final double lat;
        public final double lon;
        public final int rank;
        public final String ascii;

        City(String name, List<String> aliases, String province,
             double lat, double lon, int rank, String ascii) {
            this.name = name;
            this.aliases = aliases == null ? Collections.<String>emptyList() : aliases;
            this.province = province == null ? "" : province;
            this.lat = lat;
            this.lon = lon;
            this.rank = rank;
            this.ascii = ascii == null ? "" : ascii;
        }
    }

    private static volatile List<City> all;
    private static final Object LOCK = new Object();
    private static final String TAG = "FanfanCities";

    /** 读 assets（首次调用），后台线程调用；重复调用直接返回缓存。 */
    public static List<City> load(Context context) {
        List<City> result = all;
        if (result != null) return result;
        synchronized (LOCK) {
            if (all != null) return all;
            List<City> list = new ArrayList<>();
            try {
                BufferedReader r = new BufferedReader(new InputStreamReader(
                        context.getAssets().open("cities-cn.tsv"), "UTF-8"));
                try {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (line.startsWith("#") || line.trim().isEmpty()) continue;
                        String[] c = line.split("\t", -1);
                        if (c.length < 7) continue;
                        List<String> aliases = new ArrayList<>();
                        for (String a : c[1].split(",")) {
                            if (!a.isEmpty()) aliases.add(a);
                        }
                        list.add(new City(c[0], aliases, c[2],
                                Double.parseDouble(c[3]), Double.parseDouble(c[4]),
                                Integer.parseInt(c[5]), c[6]));
                    }
                } finally {
                    r.close();
                }
            } catch (Throwable t) {
                Log.w(TAG, "load cities-cn.tsv failed", t);
            }
            all = list;
            return list;
        }
    }

    /** 与 GeoNames 生成脚本相同的地名后缀裁剪。 */
    private static final Pattern SUFFIX = Pattern.compile(
            "(壮族自治区|回族自治区|维吾尔自治区|特别行政区|自治区|自治州|自治县|地区|新区|省|市|县|区|盟|旗)$");

    private static String shortName(String name) {
        String s = SUFFIX.matcher(name).replaceFirst("");
        return s.length() >= 2 ? s : name;
    }

    private static boolean inProvince(City c, String q) {
        return !c.province.isEmpty() && q.startsWith(c.province);
    }

    /** 去掉省前缀与自治区长名，再裁后缀（直译 Kotlin rest()）。 */
    private static String rest(City c, String q) {
        String s = q;
        if (s.startsWith(c.province)) s = s.substring(c.province.length());
        while (s.startsWith("省") || s.startsWith("市")) s = s.substring(1);
        if (s.startsWith("自治区")) s = s.substring(3);
        if (s.startsWith("壮族自治区")) s = s.substring(5);
        return shortName(s);
    }

    /**
     * 手输入的地名："商丘"、"商丘市"、带省的"河南商丘"；重名时"北京朝阳"这样点名。
     * 名字优先于别名（有的地方别名是另一个地方的名字）。
     */
    public static City find(Context context, String typed) {
        StringBuilder q0 = new StringBuilder();
        for (char ch : typed.toCharArray()) {
            if (!Character.isWhitespace(ch)) q0.append(ch);
        }
        String q = q0.toString();
        if (q.startsWith("中国")) q = q.substring(2);
        if (q.isEmpty()) return null;
        for (char ch : q.toCharArray()) {
            if (ch < 0x4e00 || ch > 0x9fff) return null;   // 非中文交给地理编码器
        }
        List<City> cities = load(context);
        String sq = shortName(q);
        for (City c : cities) {
            if (c.name.equals(sq)) return c;
        }
        for (City c : cities) {
            if (inProvince(c, q) && c.name.equals(rest(c, q))) return c;
        }
        for (City c : cities) {
            if (c.aliases.contains(sq)) return c;
        }
        for (City c : cities) {
            if (inProvince(c, q) && c.aliases.contains(rest(c, q))) return c;
        }
        return null;
    }

    /** 表内叫该名、且离这个点最近的一个（在 km 范围内）。ascii=true 用英文名匹配（ipinfo 返回英文城市名）。 */
    public static City near(Context context, String name, double lat, double lon, double km, boolean ascii) {
        City best = null;
        double bestD = Double.MAX_VALUE;
        for (City c : load(context)) {
            boolean match = ascii ? c.ascii.equalsIgnoreCase(name) : c.name.equals(shortName(name));
            if (!match) continue;
            double d = distanceKm(c.lat, c.lon, lat, lon);
            if (d < bestD) {
                bestD = d;
                best = c;
            }
        }
        return best != null && bestD <= km ? best : null;
    }

    public static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double x = (lon2 - lon1) * Math.cos(Math.toRadians((lat1 + lat2) / 2));
        double y = lat2 - lat1;
        return Math.sqrt(x * x + y * y) * 111.2;
    }

    private Cities() {
    }
}
