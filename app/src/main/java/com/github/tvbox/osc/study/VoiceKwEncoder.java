package com.github.tvbox.osc.study;

import android.content.Context;
import android.util.Log;

import com.github.tvbox.osc.base.App;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;

/**
 * v2.1.149（Phase 4 语音助手）：关键词 → sherpa-onnx KWS token 编码器。
 * - 汉字查 assets/voice/ppinyin.json（GB2312 6761 字，Mac pypinyin 预生成，
 *   与官方 keywords.txt 编码交叉验证 8/8 一致：声母+带调韵母两 token，零声母只写韵母）
 * - 英文字母/数字查 assets/voice/mini_enphone.json（ARPABET 音素，KTV→"K EY1 T IY1 V IY1"）
 * - 输出行格式：`tokens... :boost #threshold @关键词原文`
 *   （sherpa KWS createStream 运行时吃 token 编码文本；每词可配 boost 加权与 threshold）
 * 全部懒加载静态缓存（VoiceService 主进程单实例使用）。
 */
public final class VoiceKwEncoder {
    private static final String TAG = "VoiceKwEncoder";

    private static volatile JSONObject sPpinyin;
    private static volatile JSONObject sEnphone;
    private static volatile boolean sLoaded = false;

    private VoiceKwEncoder() { }

    private static void ensureLoaded() {
        if (sLoaded) return;
        synchronized (VoiceKwEncoder.class) {
            if (sLoaded) return;
            Context ctx = App.getInstance();
            sPpinyin = loadJsonAsset(ctx, "voice/ppinyin.json");
            sEnphone = loadJsonAsset(ctx, "voice/mini_enphone.json");
            sLoaded = true;
            Log.i(TAG, "encoder ready: ppinyin=" + (sPpinyin != null ? sPpinyin.length() : -1)
                    + " enphone=" + (sEnphone != null ? sEnphone.length() : -1));
        }
    }

    private static JSONObject loadJsonAsset(Context ctx, String path) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(ctx.getAssets().open(path), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            return new JSONObject(sb.toString());
        } catch (Throwable t) {
            Log.w(TAG, "loadJsonAsset " + path + " failed", t);
            return null;
        }
    }

    /** 单个关键词 → token 序列；失败返回 null（内容含无法编码的字符） */
    public static String encodeKeyword(String kw) {
        ensureLoaded();
        StringBuilder tokens = new StringBuilder();
        int len = kw.length();
        for (int i = 0; i < len; i++) {
            String ch = kw.substring(i, i + 1);
            if (ch.equals(" ") || ch.equals("　")) continue; // 空格跳过
            String t = null;
            // 1) 汉字表
            if (sPpinyin != null) t = sPpinyin.optString(ch, null);
            // 2) 英文字母大写查 en.phone；数字查数字读法
            if (t == null && sEnphone != null) {
                String up = ch.toUpperCase();
                t = sEnphone.optString(up, null);
            }
            if (t == null) return null;
            if (tokens.length() > 0) tokens.append(' ');
            tokens.append(t);
        }
        return tokens.length() == 0 ? null : tokens.toString();
    }

    /**
     * 指令表 → sherpa keywords 文本（\n 分行）。
     * 每行：`tokens :boost #threshold @kw`
     * threshold 传入当前会话阈值（A/B 模式不同）；指令自带 thr>0 时优先生效。
     * 返回 null=没有可编码的指令。
     */
    public static String buildKeywordsText(float sessionThreshold) {
        JSONArray cmds = VoiceStore.get().enabledList();
        StringBuilder sb = new StringBuilder();
        int ok = 0;
        for (int i = 0; i < cmds.length(); i++) {
            JSONObject c = cmds.optJSONObject(i);
            if (c == null) continue;
            String kw = c.optString("kw", "").trim();
            if (kw.isEmpty()) continue;
            String tokens = encodeKeyword(kw);
            if (tokens == null) {
                Log.w(TAG, "无法编码关键词，跳过: " + kw);
                continue;
            }
            double boost = Math.max(0.5, Math.min(3.0, c.optDouble("boost", 1.0)));
            float thr = (float) c.optDouble("thr", 0.0);
            if (thr <= 0f) thr = sessionThreshold;
            thr = Math.max(0.02f, Math.min(0.9f, thr));
            if (sb.length() > 0) sb.append('\n');
            sb.append(tokens).append(" :").append(String.valueOf(boost))
              .append(" #").append(String.valueOf(thr))
              .append(" @").append(kw);
            ok++;
        }
        Log.i(TAG, "buildKeywordsText: " + ok + "/" + cmds.length() + " 条可编码 (thr=" + sessionThreshold + ")");
        if (ok > 0) Log.i(TAG, "keywords 文本:\n" + sb);
        return ok == 0 ? null : sb.toString();
    }

    /** 编码诊断（面板展示每条指令的 token 编码） */
    public static Map<String, String> diagnose() {
        ensureLoaded();
        Map<String, String> r = new HashMap<>();
        JSONArray cmds = VoiceStore.get().list();
        for (int i = 0; i < cmds.length(); i++) {
            JSONObject c = cmds.optJSONObject(i);
            if (c == null) continue;
            String kw = c.optString("kw", "");
            if (kw.isEmpty()) continue;
            String t = encodeKeyword(kw);
            r.put(kw, t == null ? "✗ 无法编码" : t);
        }
        return r;
    }
}
