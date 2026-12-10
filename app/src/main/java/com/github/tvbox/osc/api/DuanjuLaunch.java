package com.github.tvbox.osc.api;

import android.app.Activity;
import android.content.Intent;
import android.widget.Toast;

/**
 * 非凡TV 短剧之家入口（v2.1.84 建；v2.1.103 改造）。
 *
 * v2.1.84 预检（不涉网络，主线程直跑毫秒级）：arm64 ABI + DuanjuCore.init() 双 so 绑定，
 * 不过双检直接拦门——当时短剧全链依赖 core so。
 * v2.1.103：红果已纯 Java 化（Gorgon 轻签名 + 本地解密代理，零 so），32 位包按老洪
 * 定案只放红果——ABI/core 拦门取消，core 预热失败仅提示"仅红果源"照常进入；
 * 源列表由 DuanjuApi.availableSources() 按 isReady 过滤（arm64 全 6 源不变，
 * 预热保留是因为源行构建依赖 isReady 同步可见）。
 * 排障信息写 fftv_trace.txt（App.trace）。
 * v2.1.131：红果改走 core1 官方核（:hongguo 进程装载），主进程 core2 全源。
 */
public final class DuanjuLaunch {

    private DuanjuLaunch() {
    }

    public static void start(Activity activity) {
        start(activity, null, null);
    }

    /**
     * 带源预选进入（v2.1.85：红果短剧卡走短剧之家核心——自家三层取流链 10-18 判死后切换）。
     *
     * @param source 预选站源 id（如 "huangdou"；null=默认红果，v2.1.97 红果复活后默认 hongguo）
     * @param title  顶栏标题（如 "红果短剧"；null=默认"短剧"）
     */
    public static void start(Activity activity, String source, String title) {
        // v2.1.103：core 预热保留（arm64 主线程毫秒级；DuanjuHomeActivity 源行构建时
        // isReady 必须已就绪才能显示源行），失败不拦门，仅 toast 提示用户本机源受限。
        // v2.1.131：双 so 路由对齐聚合——主进程预热 core2（init2 兜底），红果 core1 在 :hongguo 进程自装。
        try {
            if (!DuanjuCore.isReady2() && !DuanjuCore.init2()) {
                Toast.makeText(activity, "短剧核心不可用，本机源受限", Toast.LENGTH_SHORT).show();
                com.github.tvbox.osc.base.App.trace("Duanju core2 预热失败(放行): "
                        + DuanjuCore.notReadyReason2());
            }
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace("Duanju core2 预热异常(放行): " + t);
        }
        Intent it = new Intent(activity, com.github.tvbox.osc.ui.activity.DuanjuHomeActivity.class);
        if (source != null && !source.isEmpty()) it.putExtra("source", source);
        if (title != null && !title.isEmpty()) it.putExtra("title", title);
        activity.startActivity(it);
    }
}
