package com.github.tvbox.osc.api;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.Map;

/**
 * 非凡TV·央视频直播授权代理
 * 央视频 auth 使用 WASM 签名（cKey），纯 Java 无法复刻。
 * 方案：隐藏 WebView 加载央视频页面 → JS 完成 auth → 拦截 m3u8 请求 → 交给原生播放器。
 * 用户完全看不到 WebView，播放体验是原生的。
 *
 * v2.1.43 电视适配三处强化：
 *  ① UA 改真实内核版本——旧版写死 Chrome/120 会让央视频页面按新内核下发新特性，
 *    老电视（Android 8，Chrome 60±）实际跑不动 → 隐藏页起不来 → 抓不到流
 *  ② onUrlReady 带上拦截请求的原始 headers（Referer/UA 等），原生播放器请求
 *    带 same 头过 CDN 防盗链
 *  ③ stamp 守卫：快速连切时旧请求回调自行作废
 */
public class YspLiveHelper {

    public interface LiveUrlCallback {
        void onUrlReady(String m3u8Url, String channelName, Map<String, String> headers);
        void onError(String message);
    }

    private WebView mWebView;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private LiveUrlCallback mCallback;
    private String mCurrentPid;
    private boolean mUrlCaptured = false;
    private int mStamp = 0;
    private Runnable mTimeoutRunnable;
    private static final int TIMEOUT_MS = 15000;
    /** v2.1.45：央视网兜底页（CCTV 台→tv.cctv.com/live/cctvN/）——央视频页面
     *  是现代重 JS SPA，老内核电视上页面跑不起来永远拦不到流（真机“取流
     *  超时”）；央视网是老站页面轻，老内核大概率跑得动，超时自动换它再抓 */
    private String mFallbackUrl = null;
    private boolean mInFallback = false;

    @SuppressLint("SetJavaScriptEnabled")
    public YspLiveHelper(Context context, ViewGroup parent) {
        mWebView = new WebView(context);
        // v2.1.44：视口从 1×1 改 1280×720（全透明 alpha=0）——1×1 极窄视口页面
        // 不挂载播放器组件/不请求视频流，拦不到 m3u8（真机“获取直播流超时”根因）；
        // 大视口页面按桌面布局正常挂播放器，抓到流后停页省资源
        mWebView.setLayoutParams(new ViewGroup.LayoutParams(1280, 720));
        mWebView.setAlpha(0);
        // v2.1.44：插视图树最底层——不挡播放层/遮罩/触摸（首版 addView 到顶层，
        // 隐藏页会截走屏幕触摸，手机上“点屏幕没反应”诱因）
        if (parent != null) parent.addView(mWebView, 0);
        WebSettings settings = mWebView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        // v2.1.43：桌面 UA 框架 + 本机真实 Chrome 内核版本号（写死高版本号会让
        // 页面按新特性下发，老内核真机跑不动——电视抓流失败诱因）
        settings.setUserAgentString(buildDesktopUa(context));
        mWebView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                // 拦截任何 m3u8 请求（央视频直播流可能来自多种CDN域名，不限 ysp.cctv.cn）
                if (url.contains(".m3u8") && !mUrlCaptured && url.startsWith("http")) {
                    mUrlCaptured = true;
                    cancelTimeout();
                    // v2.1.44：抓到即停页——页面不再继续加载/播放，省内存（电视低端机）
                    try { mWebView.stopLoading(); } catch (Throwable ignored) {}
                    final String capturedUrl = url;
                    final String pid = mCurrentPid;
                    final Map<String, String> reqHeaders = safeHeaders(request);
                    final int stamp = mStamp;
                    mHandler.post(() -> {
                        if (stamp != mStamp) return;   // 快速连切：旧回调作废
                        if (mCallback != null) {
                            mCallback.onUrlReady(capturedUrl, YspApi.getChannelName(pid), reqHeaders);
                        }
                    });
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                mUrlCaptured = false; // 新页面重置
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                // 页面加载完后自动播放（央视频页面需要点播放按钮，注入JS自动点）
                if (!mUrlCaptured) {
                    view.evaluateJavascript(
                            "try{var v=document.querySelector('video');if(v){v.muted=true;v.play().catch(function(){});}}catch(e){}", null);
                }
            }
        });
    }

    /** 安全取拦截请求的原始 headers；拿不到时构造最小防盗链头（v2.1.44：
     *  部分 ROM 返回 null/空 → 原生播放器裸请求被 CDN 防盗链拒 403 = 播放失败） */
    private static Map<String, String> safeHeaders(WebResourceRequest request) {
        try {
            Map<String, String> h = request.getRequestHeaders();
            if (h != null && !h.isEmpty()) return h;
        } catch (Throwable ignored) {}
        java.util.Map<String, String> def = new java.util.HashMap<>();
        def.put("Referer", "https://www.yangshipin.cn/");
        return def;
    }

    /** 桌面 UA 框架 + 本机真实 Chrome 内核版本（不写死高版本） */
    private static String buildDesktopUa(Context ctx) {
        try {
            String defUa = WebSettings.getDefaultUserAgent(ctx);
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("Chrome/(\\d+)").matcher(defUa);
            if (m.find()) {
                return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/" + m.group(1) + ".0.0.0 Safari/537.36";
            }
        } catch (Throwable ignored) {}
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/100.0.0.0 Safari/537.36";
    }

    /** 请求某个频道的直播流 */
    public void requestLive(String pid, LiveUrlCallback callback) {
        mCallback = callback;
        mCurrentPid = pid;
        mUrlCaptured = false;
        mStamp++;
        // v2.1.45：预解析央视网兜底页（CCTV-N 台映射，卫视无映射不兜底）
        mFallbackUrl = cctvFallbackUrl(YspApi.getChannelName(pid));
        mInFallback = false;
        final int stamp = mStamp;
        final String url = YspApi.BASE + "?pid=" + pid + "&_t=" + System.currentTimeMillis();
        mHandler.post(() -> {
            try {
                startTimeout(stamp);
                mWebView.loadUrl(url);
            } catch (Throwable t) {
                if (callback != null) callback.onError("WebView加载失败: " + t.getMessage());
            }
        });
    }

    /** v2.1.45："CCTV-N xxx" → https://tv.cctv.com/live/cctvN/（CCTV-5+→cctv5plus；
     *  卫视/其他非 CCTV 台无对应页返 null，诚实不兑底） */
    private static String cctvFallbackUrl(String channelName) {
        try {
            if (channelName == null || !channelName.startsWith("CCTV-")) return null;
            String tail = channelName.substring(6).trim();
            int sp = tail.indexOf(' ');
            if (sp > 0) tail = tail.substring(0, sp);
            tail = tail.replace("+", "plus");
            return "https://tv.cctv.com/live/cctv" + tail + "/";
        } catch (Throwable t) {
            return null;
        }
    }

    private void startTimeout(int stamp) {
        cancelTimeout();
        mTimeoutRunnable = () -> {
            if (stamp != mStamp) return;
            if (mUrlCaptured || mCallback == null) return;
            // v2.1.45：央视频页没抓到 → 自动换央视网兜底页再抓一次（老站页面轻、
            // 老内核电视跑得动；手机上央视频正常时此路不走）
            if (!mInFallback && mFallbackUrl != null) {
                mInFallback = true;
                final String fb = mFallbackUrl;
                mHandler.post(() -> {
                    try {
                        if (mWebView != null) {
                            startTimeout(stamp);
                            mWebView.loadUrl(fb);
                        }
                    } catch (Throwable ignored) {}
                });
                return;
            }
            mCallback.onError("获取直播流超时（15秒）"
                    + (mInFallback ? "，已试央视网兜底" : ""));
        };
        mHandler.postDelayed(mTimeoutRunnable, TIMEOUT_MS);
    }

    private void cancelTimeout() {
        if (mTimeoutRunnable != null) {
            mHandler.removeCallbacks(mTimeoutRunnable);
            mTimeoutRunnable = null;
        }
    }

    public void destroy() {
        cancelTimeout();
        mHandler.post(() -> {
            try {
                if (mWebView != null) {
                    if (mWebView.getParent() instanceof ViewGroup) {
                        ((ViewGroup) mWebView.getParent()).removeView(mWebView);
                    }
                    mWebView.destroy();
                    mWebView = null;
                }
            } catch (Throwable ignored) {
            }
        });
    }

    public boolean isReady() {
        return mWebView != null;
    }
}
