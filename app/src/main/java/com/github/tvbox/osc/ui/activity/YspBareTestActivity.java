package com.github.tvbox.osc.ui.activity;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * ═══════════════════════════════════════════════════════════
 * 央视频 WebView 最小化测试页 v4（v2.1.13）
 * ═══════════════════════════════════════════════════════════
 *
 * 老洪指示：手机报头 + 直接加载央视频主页，不拦请求/不注JS/不去元素。
 *
 * v2.1.10 真机：白屏。
 * v2.1.11/12 真机：闪退（崩溃堆栈实锤：代码里 new TextView 时
 *   AppCompat 注入 Theme.AppCompat.Empty，主题无 textColor →
 *   "Failed to resolve attribute at index 6"）。改 AppCompatActivity 无效，
 *   因为崩在构造函数读主题默认样式，与继承类无关。
 *
 * v2.1.13 真机：仍崩（ContextThemeWrapper 也无效——AppTheme 链在本机解析
 *   textColor 本身失败，与 Activity 继承/包装无关）。
 *
 * v2.1.14 根治：不用 AppCompat，用裸 Activity + Manifest 指定纯系统主题
 *   android:theme="@android:style/Theme.Black.NoTitleBar"——控件读系统主题
 *   （必有 textColor），彻底脱离 AppCompat 主题链。
 *
 * 纯被动诊断保留：底部日志条实时透传页面 JS console、加载回调、
 *   渲染状态、内核版本。白屏时日志直接显示 JS 挂在哪。
 */
public class YspBareTestActivity extends Activity {

    private WebView webView;
    private TextView logView;
    private ScrollView logScroll;
    private final StringBuilder logs = new StringBuilder();
    private final Handler handler = new Handler(Looper.getMainLooper());

    /**
     * 电脑端 Chrome 报头（v2.1.15：老洪纠正——手机 UA 访问央视频会触发
     * "下载客户端"遮罩盖住画面；电脑 UA 才是电视网页版，无遮罩全屏播放）
     */
    private static final String MOBILE_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 裸 Activity + Manifest 系统黑主题（Theme.Black.NoTitleBar）——
        // 所有 new View 都从系统主题读样式，不再碰 AppCompat 链
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // ─── WebView：全屏（页面本体）───
        webView = new WebView(this);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(webView);

        // ─── 底部诊断日志条（纯被动观察器，不影响页面）───
        logScroll = new ScrollView(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 300);
        lp.gravity = Gravity.BOTTOM;
        logScroll.setLayoutParams(lp);
        logScroll.setBackgroundColor(0xCC000000);
        root.addView(logScroll);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        logScroll.addView(inner);

        logView = new TextView(this);
        logView.setTextColor(0xFF00E5C7);
        logView.setTextSize(11);
        logView.setPadding(20, 12, 20, 20);
        inner.addView(logView);

        setContentView(root);

        addLog("内核版本: " + sysWebViewVersion());

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(MOBILE_UA);
        s.setMediaPlaybackRequiresUserGesture(false);
        // v2.1.16：清掉旧版手机 UA 访问污染的缓存（换 UA 后命中旧缓存还是手机版页面）
        try {
            webView.clearCache(true);
        } catch (Throwable ignored) {
        }
        // 日志显示实际生效的 UA（前40字符）——验证 setUserAgentString 没被设备忽略
        String realUa = s.getUserAgentString();
        addLog("实际UA: " + (realUa == null ? "null" : realUa.substring(0, Math.min(40, realUa.length()))));
        if (realUa == null || !realUa.contains("Windows")) {
            addLog("⚠ UA设置未生效！（设备WebView忽略setUserAgentString）");
        }

        // ─── 纯被动观察：页面 JS console 透传 ───
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                addLog("[" + cm.messageLevel() + "] " + cm.message() +
                        (cm.sourceId() != null ? " @" + shortSrc(cm.sourceId()) + ":" + cm.lineNumber() : ""));
                return super.onConsoleMessage(cm);
            }
        });

        // ─── 纯被动观察：加载回调透传 ───
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                addLog("▶ 开始加载: " + url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                addLog("✓ 加载完成: " + url);
                // 加载完成后 3 秒报告渲染状态（白屏会显示 0/0）
                handler.postDelayed(() -> {
                    try {
                        webView.evaluateJavascript(
                                "(function(){var d=document.body;return d?d.innerText.length+'/'+d.querySelectorAll('*').length:'no-body';})()",
                                val -> addLog("页面渲染: 文本/元素=" + val));
                    } catch (Throwable t) {
                        addLog("状态检查失败: " + t.getMessage());
                    }
                }, 3000);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame()) {
                    addLog("✗ 主文档失败: " + error.getDescription());
                }
            }
        });

        // v2.1.16：URL 加时间戳防缓存——确保服务器返回全新响应（桌面版），
        // 而不是命中 v2.1.14 手机 UA 时留下的手机版缓存
        String url = "https://www.yangshipin.cn/tv/home?_fftv=" + System.currentTimeMillis();
        addLog("加载: " + url);
        webView.loadUrl(url);
    }

    /** 系统 WebView 实际内核版本（判断代际） */
    private String sysWebViewVersion() {
        try {
            String sysUa = android.webkit.WebSettings.getDefaultUserAgent(this);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("Chrome/(\\d+[.\\d]*)").matcher(sysUa);
            if (m.find()) return m.group(1) + (sysUa.contains("; wv") ? " (WebView模式)" : " (浏览器模式)");
            return sysUa;
        } catch (Throwable t) {
            return "未知";
        }
    }

    private String shortSrc(String src) {
        if (TextUtils.isEmpty(src)) return "";
        int idx = src.lastIndexOf('/');
        return idx >= 0 ? src.substring(idx + 1) : src;
    }

    private void addLog(String msg) {
        handler.post(() -> {
            try {
                logs.append(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()))
                        .append("  ").append(msg).append("\n");
                logView.setText(logs.toString());
                logScroll.post(() -> logScroll.fullScroll(ScrollView.FOCUS_DOWN));
            } catch (Throwable ignored) {
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (webView != null) {
            try {
                webView.destroy();
                webView = null;
            } catch (Throwable ignored) {
            }
        }
    }
}