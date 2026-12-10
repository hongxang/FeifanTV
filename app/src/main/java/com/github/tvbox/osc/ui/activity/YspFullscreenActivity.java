package com.github.tvbox.osc.ui.activity;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.YspApi;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseActivity;

import java.util.List;

/**
 * 菲凡TV·央视频全屏套壳播放页（v2.1.5 重写）
 *
 * 旧方案（隐藏WebView偷m3u8 URL）失败的四大根因：
 *  1. 隐藏WebView不渲染——页面用 IntersectionObserver/visibilityState 检测可见性，
 *     看不见就不调 video.play() → m3u8 请求根本不发出 → 拦截空等超时
 *  2. 页面用 MSE 播放——manifest 由 JS fetch 后内存拼装，网络层看不到 .m3u8 URL
 *  3. Mobile UA 访问 TV 页面拿到手机版布局，播放器结构不同
 *  4. onPageFinished 时 video 元素还没水合出来，注入脚本白执行
 *
 * 新方案（可见 WebView 套壳，与成功案例同款）：
 *  A. 全屏可见 WebView，页面自己播
 *  B. 换台黑底遮罩盖住画面（防闪出网页原貌），video 的 playing 事件触发撤罩
 *  C. 换台不刷新页面：SPA 内部路由（先跳走再跳回带新pid），失败8秒降级完整加载
 *  D. 不写死类名：按面积找最大的 video 元素（几何方式）
 *  E. TV 端 UA + PROTECTED_MEDIA_ID 媒体权限授予 + 轮询找 video（200ms×50次）
 */
public class YspFullscreenActivity extends BaseActivity {

    private static final String BASE = "https://www.yangshipin.cn/tv/home";

    /** 手机 UA（v2.1.9：老洪实测——浏览器能播但报头要对，手机报头页面正常出画面，
     *  TV BOX UA 反而打不开；微信内核打不开不影响我们，我们用自己的 WebView 内核） */
    private static final String TV_UA =
            "Mozilla/5.0 (Linux; Android 12; HN-MBH) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private WebView webView;
    private FrameLayout maskOverlay;
    private TextView maskNum;
    private TextView maskName;
    private TextView statusInfo;
    private TextView infoText;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private List<YspApi.Channel> channels;
    private int currentIndex = 0;
    private boolean videoPlaying = false;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_ysp_fullscreen;
    }

    @Override
    protected void init() {
        webView = findViewById(R.id.ysp_webview);
        maskOverlay = findViewById(R.id.ysp_mask);
        maskNum = findViewById(R.id.ysp_mask_num);
        maskName = findViewById(R.id.ysp_mask_name);
        statusInfo = findViewById(R.id.ysp_status);
        infoText = findViewById(R.id.ysp_info);

        channels = YspApi.getChannels();

        // 内核版本检测：< 60 跑不动现代 SPA（Next.js + MSE + WASM）
        checkWebViewVersion();

        setupWebView();

        // 入口指定频道 or 上次频道 or 第1个
        String pid = getIntent().getStringExtra("pid");
        if (TextUtils.isEmpty(pid)) pid = YspApi.getLastPid();
        int idx = 0;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).pid.equals(pid)) { idx = i; break; }
        }
        loadChannel(idx);
    }

    /** WebView 内核版本检测（双轨降级：内核<60 跑不动央视频 SPA → 直接进电视直播） */
    private void checkWebViewVersion() {
        try {
            String ver = webView.getSettings().getUserAgentString();
            if (ver == null) return;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("Chrome/(\\d+)").matcher(ver);
            if (m.find()) {
                int chrome = Integer.parseInt(m.group(1));
                if (chrome < 60) {
                    Toast.makeText(this, "本机WebView内核过低(" + chrome + ")，央视频跑不动，已切换电视直播", Toast.LENGTH_LONG).show();
                    // 双轨降级：老内核直接进 Guovin 电视直播（全部频道可用）
                    try { com.github.tvbox.osc.api.ApiConfig.get().ensureLiveGroups(); } catch (Throwable ignored) {}
                    startActivity(new Intent(this, LivePlayActivity.class));
                    finish();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings s = webView.getSettings();
        s.setUserAgentString(TV_UA);                     // v2.1.9：手机报头（老洪实测 TV UA 打不开）
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);    // 允许无手势自动播放
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setDatabaseEnabled(true);
        // v2.1.7：WASM 流式编译兼容——不改 LAYER_TYPE_HARDWARE（部分内核硬解码层
        // 会破坏 WASM streaming，改为软渲染让 WASM 走 ArrayBuffer 编译路径）
        // s.setLayerType(View.LAYER_TYPE_HARDWARE, null);  // ← 原来开着，是 wasm MIME 报错诱因之一

        // JS 桥（playing 事件回调撤罩）
        webView.addJavascriptInterface(new JsBridge(), "Android");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest request) {
                String url = request.getUrl().toString();
                // v2.1.8：WASM MIME 修复（对症下药）——
                // 报错原文 "Expected 'application/wasm'"：央视频签名器是 WASM 模块，
                // CDN/反代返回的 Content-Type 不对，WebView 流式编译直接失败。
                // 拦截 .wasm 请求 → 重新拉取 → 用正确的 application/wasm 包装返回
                if (url.toLowerCase().contains(".wasm")) {
                    try {
                        okhttp3.OkHttpClient cli = new okhttp3.OkHttpClient.Builder()
                                .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                                .build();
                        okhttp3.Request req = new okhttp3.Request.Builder().url(url).build();
                        okhttp3.Response resp = cli.newCall(req).execute();
                        if (resp.isSuccessful() && resp.body() != null) {
                            java.io.InputStream is = resp.body().byteStream();
                            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                            is.close();
                            java.util.Map<String, String> headers = new java.util.HashMap<>();
                            headers.put("Content-Type", "application/wasm");
                            headers.put("Access-Control-Allow-Origin", "*");
                            return new android.webkit.WebResourceResponse("application/wasm", null, 200, "OK", headers,
                                    new java.io.ByteArrayInputStream(bos.toByteArray()));
                        } else {
                            resp.close();
                        }
                    } catch (Throwable t) {
                        App.trace("YSP wasm拦截失败: " + t.getMessage());
                    }
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                injectBridge(view);   // 页面加载完注入桥接脚本（轮询找 video）
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                // 授予受保护媒体权限（EME/DRM 需要，不授予 MSE 播放器初始化失败）
                runOnUiThread(() -> {
                    try {
                        request.grant(request.getResources());
                    } catch (Throwable ignored) {
                    }
                });
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                // 页面 JS 错误透传到状态栏（定位问题用）
                String msg = cm.message();
                if (msg != null) {
                    String lower = msg.toLowerCase();
                    // v2.1.7：WASM 流式编译失败是已知兼容问题：
                    // 部分内核（尤其安卓8机顶盒）不支持 wasm streaming，
                    // 页面可能自动降级 ArrayBuffer；3秒后主动重试
                    if (lower.contains("wasm streaming compile failed")
                            && !videoPlaying && wasmRetryCount < 2) {
                        handler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (!videoPlaying) retryOnWasmFailure();
                            }
                        }, 3000);
                    }
                    if (lower.contains("error") && !lower.contains("wasm streaming compile failed")
                            && !lower.contains("mime type")) {
                        showStatus("页面JS异常: " + msg, true);
                    }
                }
                return super.onConsoleMessage(cm);
            }
        });
    }

    // ═══════════════════ 频道加载与切换 ═══════════════════

    private String chName(int i) {
        return channels.get(i) == null ? "频道" : channels.get(i).name;
    }

    private String chPid(int i) {
        return channels.get(i) == null ? "" : channels.get(i).pid;
    }

    /** v2.1.7：WASM 编译失败后的自动重试（最多2次：清缓存+软渲染直载） */
    private int wasmRetryCount = 0;
    private void retryOnWasmFailure() {
        if (wasmRetryCount >= 2) return;
        wasmRetryCount++;
        showStatus("正在重试加载(" + wasmRetryCount + "/2)…", false);
        try {
            webView.clearCache(true);
        } catch (Throwable ignored) {
        }
        // 重载（带时间戳防缓存）
        String url = BASE + "?pid=" + chPid(currentIndex) + "&_r=" + System.currentTimeMillis() % 100000;
        webView.loadUrl(url);
    }

    private void loadChannel(int index) {
        if (channels.isEmpty()) return;
        currentIndex = index;
        YspApi.saveLastPid(chPid(index));
        showMask(String.valueOf(index + 1), chName(index));
        showStatus("加载 " + chName(index) + " …", false);
        webView.loadUrl(BASE + "?pid=" + chPid(index));
        // 首次加载保险：20秒还没 playing 则提示
        handler.postDelayed(() -> {
            if (!videoPlaying) showStatus("加载较慢，请稍候…（页面可能需要登录）", true);
        }, 20000);
    }

    /**
     * 换台：不刷新页面，SPA 内部路由切换。
     * 先跳到无播放器路由再带新 pid 跳回来，播放器组件重新挂载加载新流。
     * 全程不重新下载 JS/CSS，比 loadUrl 快得多。
     */
    private void switchChannel(int newIndex) {
        if (channels.isEmpty() || newIndex < 0 || newIndex >= channels.size()) return;
        currentIndex = newIndex;
        videoPlaying = false;
        YspApi.saveLastPid(chPid(newIndex));

        // 先显示黑底遮罩再换台（防闪出网页原貌）
        showMask(String.valueOf(newIndex + 1), chName(newIndex));
        showStatus("切台 → " + chName(newIndex), false);

        String pid = chPid(newIndex);
        String js = "javascript:(function(){"
                // 方法1：SPA 内部路由（history API + popstate 触发 Next.js Router）
                + "try{"
                + "  history.pushState(null,'','/tv/');"
                + "  window.dispatchEvent(new PopStateEvent('popstate'));"
                + "  setTimeout(function(){"
                + "    history.pushState(null,'','/tv/home?pid=" + pid + "');"
                + "    window.dispatchEvent(new PopStateEvent('popstate'));"
                + "  },80);"
                + "  return;"
                + "}catch(e){}"
                // 方法2兜底：SPA 路由不响应，直接换 URL（慢但保底）
                + "window.location.href='/tv/home?pid=" + pid + "';"
                + "})()";
        webView.evaluateJavascript(js, null);

        // 保险：8秒 playing 没回调（SPA 路由失败）→ 降级完整加载
        handler.postDelayed(() -> {
            if (!videoPlaying) {
                showStatus("切换中…完整加载", false);
                webView.loadUrl(BASE + "?pid=" + chPid(currentIndex));
            }
        }, 8000);
    }

    // ═══════════════════ 遮罩控制 ═══════════════════

    private void showMask(String num, String name) {
        maskNum.setText(num);
        maskName.setText(name);
        maskOverlay.setVisibility(View.VISIBLE);
        infoText.setVisibility(View.GONE);
    }

    private void hideMask() {
        maskOverlay.setVisibility(View.GONE);
    }

    /** 状态提示（fadeOut=true 时10秒后自动隐藏） */
    private void showStatus(String msg, boolean fadeOut) {
        statusInfo.setText(msg);
        statusInfo.setVisibility(View.VISIBLE);
        statusInfo.removeCallbacks(mStatusFade);
        if (fadeOut) statusInfo.postDelayed(mStatusFade, 10000);
    }

    private final Runnable mStatusFade = () -> statusInfo.setVisibility(View.GONE);

    // ═══════════════════ JS 桥（playing → 撤罩）═══════════════════

    private class JsBridge {
        @JavascriptInterface
        public void onVideoPlaying() {
            // 撤罩时机挂在 playing 事件：画面真出来了才撤
            handler.post(() -> {
                videoPlaying = true;
                hideMask();
                infoText.setText(chName(currentIndex));
                infoText.setVisibility(View.VISIBLE);
                showStatus("▶ 正在播放 " + chName(currentIndex), true);
            });
        }

        @JavascriptInterface
        public void onVideoError(String message) {
            handler.post(() -> {
                showStatus("播放错误: " + message + "，按↑↓换台", true);
                hideMask();
            });
        }
    }

    /**
     * 注入桥接脚本：
     * 1. 轮询找面积最大的 video 元素（几何方式，不写死 class 名）
     * 2. 监听 playing/error → JS 桥通知 Android
     * 3. 自动播放；play() 被拒则模拟点击绕过 autoplay 门控
     */
    private void injectBridge(WebView view) {
        String js = "javascript:(function(){"
                + "function findMainVideo(){"
                + "  var videos=document.querySelectorAll('video');"
                + "  if(!videos.length)return null;"
                + "  var largest=null,maxArea=0;"
                + "  for(var i=0;i<videos.length;i++){"
                + "    var r=videos[i].getBoundingClientRect();"
                + "    var area=r.width*r.height;"
                + "    if(area>maxArea){maxArea=area;largest=videos[i];}"
                + "  }"
                + "  return largest;"
                + "}"
                + "var tries=0;"
                + "var timer=setInterval(function(){"
                + "  tries++;"
                + "  var v=findMainVideo();"
                + "  if(v){"
                + "    clearInterval(timer);"
                + "    v.addEventListener('playing',function(){Android.onVideoPlaying();});"
                + "    v.addEventListener('error',function(e){Android.onVideoError('video element error');});"
                + "    try{v.play().catch(function(){"
                + "      var r=v.getBoundingClientRect();"
                + "      var ev=new MouseEvent('click',{"
                + "        clientX:r.left+r.width/2,"
                + "        clientY:r.top+r.height/2,"
                + "        bubbles:true"
                + "      });"
                + "      v.dispatchEvent(ev);"
                + "    });}catch(e){}"
                + "  }"
                + "  if(tries>50)clearInterval(timer);"
                + "},200);"
                + "})()";
        view.evaluateJavascript(js, null);
    }

    // ═══════════════════ 遥控器/按键 ═══════════════════

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                switchChannel((currentIndex + 1) % channels.size());
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                switchChannel((currentIndex - 1 + channels.size()) % channels.size());
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                webView.evaluateJavascript(
                        "javascript:(function(){var v=document.querySelector('video');"
                                + "if(v){v.paused?v.play():v.pause();}})()", null);
                return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.destroy();
                webView = null;
            } catch (Throwable ignored) {
            }
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.destroy();
                webView = null;
            } catch (Throwable ignored) {
            }
        }
    }
}