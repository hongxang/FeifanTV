package com.github.tvbox.osc.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.github.tvbox.osc.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.SSLException;

/**
 * 首页大钟旁的天气（Open-Meteo：免 key，国内可达）。
 * v2.1.120 halo-tv 移植：整体移植自 aerial-tv Weather.kt（MIT）。
 *
 * 节奏：Home 进前台时 refreshIfStale()——至多 1 小时刷一次；失败 10 分钟重试
 * （网络恢复立即重试）；3 小时前的旧读数不显示；未手选城市时 24 小时重新定位。
 * 位置：用户在设置里点名（chosen=true），否则用网络公网 IP 猜（ipinfo.io，
 * 代理下常猜错——全家走一个出口显示成别的城市，所以设置里可改）。
 * UI 侧用 addListener 订阅，回调一律主线程。
 */
public final class Weather {

    /** WMO 天气码归并后的种类 */
    public enum Kind {Clear, PartlyCloudy, Cloudy, Fog, Rain, Snow, Thunder}

    /** UI 只读的当前读数；high/low 是今天的（老版本存的读数可能没有） */
    public static class Now {
        public final int celsius;
        public final Kind kind;
        public final boolean day;
        public final Integer high;
        public final Integer low;

        Now(int celsius, Kind kind, boolean day, Integer high, Integer low) {
            this.celsius = celsius;
            this.kind = kind;
            this.day = day;
            this.high = high;
            this.low = low;
        }
    }

    public interface Listener {
        void onWeatherChanged();
    }

    /** 设置页点名城市的回调（主线程）；ok=找到了并已保存刷新 */
    public interface ChooseCallback {
        void onResult(boolean ok, String place);
    }

    private static final String TAG = "FanfanWeather";
    private static final String PREFS = "weather";
    private static final long REFRESH_MS = 60L * 60 * 1000;      // 至多 1 小时刷一次
    private static final long RETRY_MS = 10L * 60 * 1000;        // 失败 10 分钟重试
    private static final long RELOCATE_MS = 24L * 60 * 60 * 1000;// 未点名时 24 小时重定位
    private static final long STALE_MS = 3L * 60 * 60 * 1000;     // 超过 3 小时不显示
    private static final int NONE = Integer.MIN_VALUE;           // prefs 里的"没有高低温"

    private static SharedPreferences prefs;
    private static Context app;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Listener> LISTENERS = new ArrayList<>();
    private static volatile boolean started = false;
    private static long lastAttempt = 0L;
    private static volatile boolean failed = false;
    private static Thread worker;          // 单工作线程，防叠
    private static boolean pendingAnother; // 取新时若上一轮还在跑，跑完再来一轮

    /** 当前读数与地名（UI 线程读；后台写 volatile） */
    public static volatile Now now;
    public static volatile String place;

    private Weather() {
    }

    /** Application/Activity 启动时调一次；把上次的新读数（3 小时内）恢复到内存。 */
    public static void init(Context context) {
        if (started) return;
        synchronized (Weather.class) {
            if (started) return;
            started = true;
            app = context.getApplicationContext();
            prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            place = prefs.getString("place", null);
            if (System.currentTimeMillis() - prefs.getLong("fetched_at", 0) < STALE_MS) {
                Kind kind = null;
                try {
                    kind = Kind.valueOf(prefs.getString("kind", ""));
                } catch (Throwable ignored) {
                }
                if (kind != null) {
                    int high = prefs.getInt("high", NONE);
                    int low = prefs.getInt("low", NONE);
                    now = new Now(prefs.getInt("celsius", 0), kind, prefs.getBoolean("day", true),
                            high != NONE ? high : null, low != NONE ? low : null);
                }
            }
        }
    }

    public static void addListener(Listener l) {
        if (l == null) return;
        synchronized (LISTENERS) {
            if (!LISTENERS.contains(l)) LISTENERS.add(l);
        }
    }

    public static void removeListener(Listener l) {
        if (l == null) return;
        synchronized (LISTENERS) {
            LISTENERS.remove(l);
        }
    }

    private static void notifyChanged() {
        final Listener[] snapshot;
        synchronized (LISTENERS) {
            snapshot = LISTENERS.toArray(new Listener[0]);
        }
        if (snapshot.length == 0) return;
        MAIN.post(() -> {
            for (Listener l : snapshot) {
                try {
                    l.onWeatherChanged();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** 超期就刷新；失败后在网络恢复（networkCameUp=true）或满 10 分钟时重试。 */
    public static void refreshIfStale() {
        refreshIfStale(false);
    }

    public static void refreshIfStale(boolean networkCameUp) {
        if (!started) return;
        long since = System.currentTimeMillis() - lastAttempt;
        if (since >= REFRESH_MS || (failed && (networkCameUp || since >= RETRY_MS))) refresh();
    }

    private static synchronized void refresh() {
        if (!started) return;
        lastAttempt = System.currentTimeMillis();
        if (worker != null && worker.isAlive()) {
            pendingAnother = true;   // 上一轮还在跑：标记，跑完自动补一轮（协程 cancel+restart 的等价物）
            return;
        }
        startWorker();
    }

    private static void startWorker() {
        worker = new Thread(() -> {
            try {
                Now reading = null;
                try {
                    reading = fetch();
                } catch (Throwable t) {
                    Log.w(TAG, "weather unavailable: " + t);
                }
                place = prefs.getString("place", null);
                failed = reading == null;
                if (reading != null) {
                    prefs.edit()
                            .putLong("fetched_at", System.currentTimeMillis())
                            .putInt("celsius", reading.celsius)
                            .putString("kind", reading.kind.name())
                            .putBoolean("day", reading.day)
                            .putInt("high", reading.high != null ? reading.high : NONE)
                            .putInt("low", reading.low != null ? reading.low : NONE)
                            .apply();
                    now = reading;
                }
                notifyChanged();
            } finally {
                synchronized (Weather.class) {
                    if (pendingAnother) {
                        pendingAnother = false;
                        startWorker();
                    }
                }
            }
        }, "fanfan-weather");
        worker.start();
    }

    /** 后台线程：拿位置 → 拿天气。 */
    private static Now fetch() throws Exception {
        float lat = prefs.getFloat("lat", Float.NaN);
        float lon = prefs.getFloat("lon", Float.NaN);
        boolean guessedLongAgo = System.currentTimeMillis() - prefs.getLong("located_at", 0) > RELOCATE_MS;
        // 1.29 之前点名的城市来自 Open-Meteo 地理编码（会把"安庆"点到江苏的村庄）：
        // 若表内同名城市不在这个坐标附近，说明点的是城市本身，纠一次。
        if (prefs.getBoolean("chosen", false) && !Float.isNaN(lat)
                && !prefs.getBoolean("checked_against_cities", false)) {
            Cities.City city = correctChosenPlace(lat, lon);
            if (city != null) {
                lat = (float) city.lat;
                lon = (float) city.lon;
            }
        }
        if (!prefs.getBoolean("chosen", false) && (Float.isNaN(lat) || guessedLongAgo)) {
            // ipinfo.io：免 key，loc 字段就是 "lat,lon"
            JSONObject ip = new JSONObject(get("https://ipinfo.io/json"));
            String[] loc = ip.getString("loc").split(",");
            lat = Float.parseFloat(loc[0]);
            lon = Float.parseFloat(loc[1]);
            // ipinfo 的城市名是英文（"Shangqiu"）；在中国就换成电视主人会说的中文
            String city = ip.optString("city");
            String zh = null;
            if (!city.isEmpty() && "CN".equals(ip.optString("country"))
                    && "zh".equals(Locale.getDefault().getLanguage())) {
                Cities.City hit = Cities.near(app, city, lat, lon, 80.0, true);
                zh = hit != null ? hit.name : null;
            }
            String shown = zh != null ? zh : (city.isEmpty() ? null : city);
            prefs.edit()
                    .putFloat("lat", lat).putFloat("lon", lon)
                    .putString("place", shown)
                    .putLong("located_at", System.currentTimeMillis())
                    .apply();
        }
        String u = "https://api.open-meteo.com/v1/forecast?latitude=" + lat
                + "&longitude=" + lon
                + "&current=temperature_2m,weather_code,is_day"
                + "&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timezone=auto";
        JSONObject json = new JSONObject(get(u));
        JSONObject current = json.getJSONObject("current");
        JSONObject daily = json.optJSONObject("daily");
        Integer high = today(daily, "temperature_2m_max");
        Integer low = today(daily, "temperature_2m_min");
        return new Now(round(current.getDouble("temperature_2m")),
                kindOf(current.getInt("weather_code")),
                current.optInt("is_day", 1) == 1,
                high, low);
    }

    /** 点名城市的一次性纠偏（checked_against_cities 置位，只查一次） */
    private static Cities.City correctChosenPlace(float lat, float lon) {
        String name = prefs.getString("place", null);
        Cities.City hit = null;
        if (name != null) {
            try {
                Cities.City city = Cities.find(app, name);
                if (city != null && Cities.near(app, city.name, lat, lon, 30.0, false) == null) {
                    hit = city;   // 表内同名城市不在这个坐标附近：点的是那个城市
                }
            } catch (Throwable t) {
                Log.w(TAG, "could not read the city list: " + t);
            }
        }
        prefs.edit().putBoolean("checked_against_cities", true).apply();
        if (hit != null) {
            Log.i(TAG, "chosen place " + name + " moved to the city of that name");
            prefs.edit().putFloat("lat", (float) hit.lat).putFloat("lon", (float) hit.lon).apply();
        }
        return hit;
    }

    /**
     * 设置页点名城市并立刻取它的天气。中文先查内置城市表，
     * 其余（拼音/国外地名）走 Open-Meteo 地理编码；找不到返回 false。
     * 异步执行，结果回调主线程。
     */
    public static void choose(final String name, final ChooseCallback cb) {
        if (!started) return;
        new Thread(() -> {
            Cities.City hit = null;
            try {
                hit = lookup(name);
            } catch (Throwable t) {
                Log.w(TAG, "choose failed: " + t);
            }
            boolean ok = hit != null;
            if (ok) {
                prefs.edit()
                        .putFloat("lat", (float) hit.lat)
                        .putFloat("lon", (float) hit.lon)
                        .putString("place", hit.name)
                        .putBoolean("chosen", true)
                        .putBoolean("checked_against_cities", true)
                        .apply();
                place = prefs.getString("place", null);
                refresh();
            }
            if (cb != null) {
                final boolean fOk = ok;
                final String fPlace = place;
                MAIN.post(() -> cb.onResult(fOk, fPlace));
            }
        }, "fanfan-weather-choose").start();
    }

    /** 后台线程：先内置表，再 Open-Meteo 地理编码（重名先城市后村庄，PPLA/PPLC 优先）。 */
    private static Cities.City lookup(String name) throws Exception {
        Cities.City hit = null;
        try {
            hit = Cities.find(app, name);
        } catch (Throwable t) {
            Log.w(TAG, "could not read the city list: " + t);
        }
        if (hit != null) return hit;
        String q = URLEncoder.encode(name.trim(), "UTF-8");
        JSONObject json = new JSONObject(get(
                "https://geocoding-api.open-meteo.com/v1/search?name=" + q
                        + "&count=10&language=zh&format=json"));
        JSONArray results = json.optJSONArray("results");
        JSONObject best = null;
        if (results != null) {
            for (int i = 0; i < results.length(); i++) {
                JSONObject o = results.getJSONObject(i);
                String fc = o.optString("feature_code");
                if (fc.startsWith("PPLA") || "PPLC".equals(fc)) {
                    best = o;   // 同名里先市镇后村庄
                    break;
                }
            }
            if (best == null && results.length() > 0) best = results.getJSONObject(0);
        }
        if (best == null) return null;
        String shown = best.optString("name");
        return new Cities.City(shown.isEmpty() ? name.trim() : shown,
                Collections.<String>emptyList(), "",
                best.getDouble("latitude"), best.getDouble("longitude"), 0, "");
    }

    /** 恢复自动（网络 IP）定位。 */
    public static void useNetworkLocation() {
        if (!started) return;
        prefs.edit().putBoolean("chosen", false)
                .remove("lat").remove("lon").remove("located_at")
                .apply();
        refresh();
    }

    /** WMO 天气码归并（Open-Meteo 报的）：毛毛雨/雨/阵雨都归 Rain。 */
    private static Kind kindOf(int code) {
        if (code == 0) return Kind.Clear;
        if (code == 1 || code == 2) return Kind.PartlyCloudy;
        if (code == 3) return Kind.Cloudy;
        if (code == 45 || code == 48) return Kind.Fog;
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return Kind.Snow;
        if (code >= 95 && code <= 99) return Kind.Thunder;
        return Kind.Rain;
    }

    /**
     * Android 7.1 之前不信任这些主机的 Let's Encrypt 根证书；它们对 http 也一样答
     * （工程已开 usesCleartextTraffic，无需改 network_security_config）。
     */
    private static String get(String url) throws Exception {
        try {
            return read(url);
        } catch (SSLException e) {
            return read(url.replaceFirst("https://", "http://"));
        }
    }

    private static String read(String urlStr) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(8_000);
        c.setReadTimeout(10_000);
        try {
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            } finally {
                in.close();
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static Integer today(JSONObject daily, String key) {
        try {
            if (daily == null) return null;
            JSONArray arr = daily.optJSONArray(key);
            if (arr == null || arr.length() == 0) return null;
            double v = arr.optDouble(0, Double.NaN);
            if (Double.isNaN(v)) return null;
            return round(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int round(double v) {
        return (int) Math.round(v);
    }

    // ═══════════════════ UI 侧读取 ═══════════════════

    /** 读数是否还新鲜（3 小时内且非空）——不新鲜就不显示天气行。 */
    public static boolean isFresh() {
        return started && now != null
                && System.currentTimeMillis() - prefs.getLong("fetched_at", 0) < STALE_MS;
    }

    /** 用户是否点过名；false=还在用网络猜。 */
    public static boolean hasChosen() {
        return started && prefs.getBoolean("chosen", false);
    }

    /** 当前地名（显示用；可能为 null）。 */
    public static String currentPlace() {
        return place;
    }

    /** 天气状况中文名。 */
    public static String kindName(Kind k) {
        switch (k) {
            case Clear: return "晴";
            case PartlyCloudy: return "多云";
            case Cloudy: return "阴";
            case Fog: return "雾";
            case Snow: return "雪";
            case Thunder: return "雷阵雨";
            default: return "雨";
        }
    }

    /** 一行显示："26°  商丘 · 多云 · 高21° 低12°"（地名超 12 字不显示）。 */
    public static String describe() {
        Now n = now;
        if (n == null) return null;
        StringBuilder sb = new StringBuilder();
        sb.append(n.celsius).append("°");
        String p = place;
        if (p != null && !p.isEmpty() && p.length() <= 12) sb.append("  ").append(p);
        sb.append(" · ").append(kindName(n.kind));
        if (n.high != null && n.low != null) {
            sb.append(" · 高").append(n.high).append("° 低").append(n.low).append("°");
        }
        return sb.toString();
    }

    /** 当前读数对应的天气图标。 */
    public static int iconOf(Now n) {
        Kind k = n.kind;
        if (k == Kind.Clear) return n.day ? R.drawable.ic_w_sun : R.drawable.ic_w_moon;
        if (k == Kind.PartlyCloudy) return n.day ? R.drawable.ic_w_cloud_sun : R.drawable.ic_w_cloud;
        if (k == Kind.Cloudy) return R.drawable.ic_w_cloud;
        if (k == Kind.Fog) return R.drawable.ic_w_fog;
        if (k == Kind.Snow) return R.drawable.ic_w_snow;
        if (k == Kind.Thunder) return R.drawable.ic_w_bolt;
        return R.drawable.ic_w_rain;
    }
}
