package com.github.tvbox.osc.study;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.util.Log;

import com.github.tvbox.osc.R;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotter;
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotterResult;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;

/**
 * v2.1.149（Phase 4 语音助手）：语音前台服务（主进程，通知 9903）。
 * 引擎：sherpa-onnx open-vocabulary KWS（k2-fsa，Apache-2.0），
 * 模型 sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20（int8，assets/voice/）。
 * 双模式（老洪拍板）：
 * - A 常驻唤醒：服务常驻，KWS 全时监听，阈值 0.35
 * - B 遥控按键说话：:watch 无障碍拦语音键 → startTalkSession() → 本服务拉起，
 *   阈值 0.15、8 秒会话窗口；A 关 B 开时空闲即自停（省老电视 CPU）
 * 两模式共用同一 KeywordSpotter 实例与麦克风管线；换词/换阈值只重建 stream（毫秒级）。
 * 调试入口：startService(ACTION_TEST_WAV + path)——读 wav 喂引擎验证命中全链（模拟器无麦克风用）。
 */
public class VoiceService extends Service {
    private static final String TAG = "VoiceService";
    private static final int NOTI_ID = 9903;
    private static final int SAMPLE_RATE = 16000;
    /** 每 100ms 一批（1600 采样点），与官方 demo 一致 */
    private static final int BATCH = 1600;

    public static final String ACTION_RELOAD = "com.laohong.tv.voice.RELOAD";
    public static final String ACTION_TALK = "com.laohong.tv.voice.TALK";
    public static final String ACTION_TEST_WAV = "com.laohong.tv.voice.TEST_WAV";
    public static final String EXTRA_WAV_PATH = "wav_path";

    private KeywordSpotter kws;
    private Thread audioThread;
    private volatile boolean running = false;
    private volatile OnlineStream stream;
    /** 当前 stream 用的模式（A=常驻高阈值 / B=会话低阈值） */
    private volatile boolean streamIsTalk = false;
    private VoiceOverlay overlay;
    private VoiceRouter router;

    // ---- 生命周期 ----
    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        startForeground(NOTI_ID, buildNotification());
        if (ACTION_TALK.equals(action)) {
            // B 模式按键会话：刷新窗口并确保监听在跑
            VoicePrefs.startTalkSession();
            if (overlay != null) overlay.show("🎤 请说…", VoiceOverlay.SHOW_MS_TALK);
            ensureEngine();
            ensureAudio();
            switchStream(true);
        } else if (ACTION_RELOAD.equals(action)) {
            // 指令表/阈值变化：重建关键词 stream
            rebuildStreams();
        } else if (ACTION_TEST_WAV.equals(action)) {
            String path = intent.getStringExtra(EXTRA_WAV_PATH);
            testWav(path);
        }
        // 评估开关：两模式全关且无会话 → 自停
        if (!VoicePrefs.anyEnabled() && !VoicePrefs.talkActive()) {
            stopEngine();
            stopSelf();
            return START_NOT_STICKY;
        }
        ensureEngine();
        ensureAudio();
        return START_STICKY;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        overlay = new VoiceOverlay(this);
        router = new VoiceRouter(this, overlay);
    }

    @Override
    public void onDestroy() {
        stopEngine();
        if (overlay != null) overlay.release();
        super.onDestroy();
    }

    // ---- 静态启动口（其他组件调用）----
    /** B 模式：无障碍/BaseActivity 拦到语音键时调用（可跨进程） */
    public static void requestTalk(Context ctx) {
        try {
            Intent it = new Intent(ctx, VoiceService.class);
            it.setAction(ACTION_TALK);
            ctx.startService(it);
        } catch (Throwable t) {
            Log.w(TAG, "requestTalk failed", t);
        }
    }

    /** 开关变化后让服务自我评估（面板/后台改开关后调用） */
    public static void nudge(Context ctx) {
        try {
            Intent it = new Intent(ctx, VoiceService.class);
            ctx.startService(it);
        } catch (Throwable t) {
            Log.w(TAG, "nudge failed", t);
        }
    }

    /** 改指令表后重建关键词（StudyApi 调用） */
    public static void reload(Context ctx) {
        try {
            Intent it = new Intent(ctx, VoiceService.class);
            it.setAction(ACTION_RELOAD);
            ctx.startService(it);
        } catch (Throwable t) {
            Log.w(TAG, "reload failed", t);
        }
    }

    /** 调试：喂 wav 文件验证命中（模拟器验证链路用） */
    public static void testWavFile(Context ctx, String path) {
        try {
            Intent it = new Intent(ctx, VoiceService.class);
            it.setAction(ACTION_TEST_WAV);
            it.putExtra(EXTRA_WAV_PATH, path);
            ctx.startService(it);
        } catch (Throwable t) {
            Log.w(TAG, "testWavFile failed", t);
        }
    }

    // ---- 引擎 ----
    private synchronized void ensureEngine() {
        if (kws != null) return;
        try {
            KeywordSpotterConfig config = new KeywordSpotterConfig(
                    new FeatureConfig(SAMPLE_RATE, 80, 0.0f),
                    new OnlineModelConfig(
                            new OnlineTransducerModelConfig(
                                    "voice/encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
                                    "voice/decoder-epoch-13-avg-2-chunk-16-left-64.onnx",
                                    "voice/joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
                                    new com.k2fsa.sherpa.onnx.QnnConfig()
                            ),
                            // Kotlin data class 参数非空检查严格，Java 侧须传实际对象而非 null
                            new com.k2fsa.sherpa.onnx.OnlineParaformerModelConfig(),
                            new com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig(),
                            new com.k2fsa.sherpa.onnx.OnlineNeMoCtcModelConfig(),
                            new com.k2fsa.sherpa.onnx.OnlineToneCtcModelConfig(),
                            "voice/tokens.txt",
                            1,      // numThreads=1：老电视 CPU 友好
                            false,  // debug
                            "cpu",
                            "zipformer2",
                            "", ""
                    ),
                    4,      // maxActivePaths
                    // C++ 构造时无条件读取 keywordsFile（空路径直接 abort 进程），
                    // 必须给真实文件；空文件=0 默认词，全部词走 createStream 运行时传入
                    "voice/keywords.txt",
                    1.5f,   // keywordsScore（词级 boost 的全局底，默认）
                    0.35f,  // keywordsThreshold（stream 重建时按词行覆盖）
                    2       // numTrailingBlanks
            );
            kws = new KeywordSpotter(getAssets(), config);
            Log.i(TAG, "KeywordSpotter 初始化成功");
        } catch (Throwable t) {
            Log.e(TAG, "KeywordSpotter 初始化失败", t);
            kws = null;
        }
    }

    private synchronized void stopEngine() {
        running = false;
        Thread t = audioThread;
        audioThread = null;
        if (t != null) t.interrupt();
        releaseStream();
        if (kws != null) {
            try { kws.release(); } catch (Throwable ignored) { }
            kws = null;
        }
    }

    private void releaseStream() {
        OnlineStream s = stream;
        stream = null;
        if (s != null) {
            try { s.release(); } catch (Throwable ignored) { }
        }
    }

    /** 按当前模式（talk 会话与否）切 stream：换词/换阈值只重建 stream，不重载模型 */
    private void switchStream(boolean talk) {
        if (kws == null) return;
        if (stream != null && streamIsTalk == talk) return;
        float thr = talk ? VoicePrefs.thresholdB() : VoicePrefs.thresholdA();
        String text = VoiceKwEncoder.buildKeywordsText(thr);
        if (text == null) {
            Log.w(TAG, "没有可编码关键词，stream 保持空");
            releaseStream();
            streamIsTalk = talk;
            return;
        }
        synchronized (this) {
            releaseStream();
            try {
                stream = kws.createStream(text);
                streamIsTalk = talk;
                Log.i(TAG, "stream 重建: talk=" + talk + " thr=" + thr);
            } catch (Throwable e) {
                Log.e(TAG, "createStream 失败", e);
                stream = null;
            }
        }
    }

    /** 指令表/阈值变化：丢掉现有 stream，按当前模式重建 */
    private synchronized void rebuildStreams() {
        releaseStream();
        switchStream(VoicePrefs.talkActive());
    }

    // ---- 麦克风音频线程 ----
    private void ensureAudio() {
        if (running) return;
        if (kws == null) return;
        if (!VoicePrefs.wakeEnabled() && !VoicePrefs.talkActive()) return;
        running = true;
        audioThread = new Thread(new Runnable() {
            @Override public void run() { audioLoop(); }
        }, "voice-audio");
        audioThread.start();
    }

    private void audioLoop() {
        int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) minBuf = SAMPLE_RATE * 2;
        AudioRecord record = null;
        try {
            // Android 5.1 没有运行时权限机制，装机即授予 RECORD_AUDIO（targetSdk 28 + API22）
            record = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf, BATCH * 4));
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord 初始化失败（无麦克风/被占用）");
                return;
            }
            record.startRecording();
            Log.i(TAG, "音频线程启动");
            short[] buf = new short[BATCH];
            float[] floats = new float[BATCH];
            while (running && !Thread.currentThread().isInterrupted()) {
                boolean talk = VoicePrefs.talkActive();
                // 会话窗口判定：B 过了 & A 关 → 退出（服务自停）
                if (!talk && !VoicePrefs.wakeEnabled()) {
                    Log.i(TAG, "B 会话结束且 A 模式关闭，音频线程退出");
                    break;
                }
                if (stream == null || streamIsTalk != talk) {
                    switchStream(talk);
                    if (stream == null) { sleepQuiet(500); continue; }
                }
                int n = record.read(buf, 0, BATCH);
                if (n <= 0) { sleepQuiet(100); continue; }
                for (int i = 0; i < n; i++) floats[i] = buf[i] / 32768.0f;
                try {
                    stream.acceptWaveform(floats, SAMPLE_RATE);
                    // demo 同款：每次 decode 后立即查结果（循环外查会错过命中状态）
                    while (kws.isReady(stream)) {
                        kws.decode(stream);
                        KeywordSpotterResult r = kws.getResult(stream);
                        if (r != null && r.getKeyword() != null && !r.getKeyword().isEmpty()) {
                            Log.i(TAG, "KWS 命中: " + r.getKeyword());
                            onKeywordHit(r.getKeyword());
                            kws.reset(stream);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "decode 异常，重建 stream", t);
                    releaseStream();
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "audioLoop 异常退出", t);
        } finally {
            if (record != null) {
                try { record.stop(); } catch (Throwable ignored) { }
                try { record.release(); } catch (Throwable ignored) { }
            }
            running = false;
            Log.i(TAG, "音频线程退出");
            // A 关 B 关（无窗口）→ 整个服务自停
            if (!VoicePrefs.wakeEnabled() && !VoicePrefs.talkActive()) {
                stopSelf();
            }
        }
    }

    private void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void onKeywordHit(final String kw) {
        if (router == null) return;
        router.onHit(kw);
        // 命中即结束 B 会话（一句话一件事，避免连触发）
        if (VoicePrefs.talkActive()) {
            VoicePrefs.endTalkSession();
        }
    }

    // ---- wav 调试入口 ----
    private void testWav(String path) {
        if (kws == null) { ensureEngine(); }
        if (kws == null) { Log.e(TAG, "引擎不可用，testWav 跳过"); return; }
        try {
            float[] samples = readWav16kMono(path);
            if (samples == null) { Log.e(TAG, "wav 解析失败: " + path); return; }
            Log.i(TAG, "testWav: " + path + " " + samples.length + " samples (" + samples.length / SAMPLE_RATE + "s)");
            ensureEngine();
            String text = VoiceKwEncoder.buildKeywordsText(VoicePrefs.thresholdB());
            if (text == null) { Log.e(TAG, "关键词表为空"); return; }
            // 与官方验证过的 Python 块状喂法完全一致：1600/块 + 块内循环 decode + 块尾查结果命中即 reset
            OnlineStream s = kws.createStream(text);
            float[] chunk = new float[BATCH];
            int hitCount = 0;
            for (int i = 0; i < samples.length; i += BATCH) {
                int len = Math.min(BATCH, samples.length - i);
                System.arraycopy(samples, i, chunk, 0, len);
                float[] feed = len == BATCH ? chunk : java.util.Arrays.copyOf(chunk, len);
                s.acceptWaveform(feed, SAMPLE_RATE);
                // demo 同款：getResult 必须在 isReady 循环内每次 decode 后查
                while (kws.isReady(s)) {
                    kws.decode(s);
                    KeywordSpotterResult r = kws.getResult(s);
                    if (r != null && r.getKeyword() != null && !r.getKeyword().isEmpty()) {
                        Log.i(TAG, "testWav 命中: " + r.getKeyword());
                        if (router != null) router.onHit(r.getKeyword());
                        kws.reset(s);
                        hitCount++;
                    }
                }
            }
            try { s.release(); } catch (Throwable ignored) { }
            Log.i(TAG, "testWav 完成，命中 " + hitCount + " 次");
        } catch (Throwable t) {
            Log.e(TAG, "testWav 异常", t);
        }
    }

    /** 读 wav：RIFF 16bit PCM，非 mono 取左声道；非 16k 线性重采样（测试音频均 16k） */
    private float[] readWav16kMono(String path) {
        try {
            File f = new File(path);
            DataInputStream in = new DataInputStream(new FileInputStream(f));
            byte[] head = new byte[44];
            in.readFully(head);
            if (head[0] != 'R' || head[1] != 'I' || head[2] != 'F' || head[3] != 'F') return null;
            int channels = ((head[23] & 0xFF) << 8) | (head[22] & 0xFF);
            int rate = ((head[27] & 0xFF) << 24) | ((head[26] & 0xFF) << 16)
                    | ((head[25] & 0xFF) << 8) | (head[24] & 0xFF);
            int bits = ((head[35] & 0xFF) << 8) | (head[34] & 0xFF);
            if (bits != 16) return null;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            byte[] pcm = bos.toByteArray();
            int frames = pcm.length / 2 / channels;
            float[] out = new float[frames];
            for (int i = 0; i < frames; i++) {
                int off = i * 2 * channels;
                int lo = pcm[off] & 0xFF, hi = pcm[off + 1];
                out[i] = ((short) ((hi << 8) | lo)) / 32768.0f;
            }
            if (rate == SAMPLE_RATE) return out;
            // 简易线性重采样（测试音频实际都是 16k，此处兜底）
            int len = Math.round(out.length * SAMPLE_RATE / (float) rate);
            float[] rs = new float[len];
            for (int i = 0; i < len; i++) {
                float pos = i * rate / (float) SAMPLE_RATE;
                int i0 = (int) pos;
                int i1 = Math.min(i0 + 1, out.length - 1);
                rs[i] = out[i0] + (out[i1] - out[i0]) * (pos - i0);
            }
            return rs;
        } catch (Throwable t) {
            Log.e(TAG, "readWav 失败", t);
            return null;
        }
    }

    // ---- 前台通知 ----
    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("voice", "语音助手",
                    NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        PendingIntent pi = null;
        try {
            pi = PendingIntent.getActivity(this, 0,
                    new Intent(this, com.github.tvbox.osc.ui.activity.HomeActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT);
        } catch (Throwable ignored) { }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "voice")
                : new Notification.Builder(this);
        b.setContentTitle("非凡TV 语音助手")
                .setContentText(VoicePrefs.wakeEnabled() ? "正在聆听唤醒词" : "语音服务待命")
                .setSmallIcon(R.drawable.icon_film)
                .setContentIntent(pi)
                .setOngoing(true);
        try { b.setColor(0xFF4FC3F7); } catch (Throwable ignored) { }
        return b.build();
    }
}
