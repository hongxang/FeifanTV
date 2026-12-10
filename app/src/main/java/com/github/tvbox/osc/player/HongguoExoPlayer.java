package com.github.tvbox.osc.player;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.media3.common.PlaybackException;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.util.PlayerHelper;

/**
 * v2.1.73（非凡TV）：红果短剧专用 EXO 播放器。
 *
 * 背景：v2.1.72 强制 EXO 内核后老洪电视反馈行为混乱——
 * 有的集 12s 看门狗超时落 WebView（"走网页"）、有的集 STATE_ERROR 自动跳下一集。
 * 根因：工程带 nextlib-media3ext（EXO ffmpeg 软解扩展），而 TV 版 doikki
 * ExoMediaPlayer 的渲染配置走 Hawk 链，EXO_RENDERER_MODE 默认 1=PREFER
 * （优先扩展软解）→ 老电视 ffmpeg 软解 1080P HEVC（video_model/v1 主通道
 * 唯一可用档）起播极慢/失败 → 看门狗/STATE_ERROR 两路误判。
 * 非凡短剧（手机，无 nextlib 依赖、EXTENSION_RENDERER_MODE_ON 硬解优先）
 * 同流实测正常，故对齐手机配置。
 *
 * 本类仅置 mForceStandardRenderer=true：DefaultRenderersFactory +
 * EXTENSION_RENDERER_MODE_ON（硬解优先，失败回退软解扩展），不碰 Hawk 配置，
 * 影视/直播页的 EXO 配置链零影响。
 *
 * v2.1.86：短剧之家诊断增强——onPlayerError 落痕真实错误
 * （errorCode + root cause）到 fftv_trace 并暴露 lastError 供播放页上屏，
 * 破解"一集不能播放"类问题时不再只有"播放器报错"四字。
 */
public class HongguoExoPlayer extends EXOmPlayer {

    /** 最近一次底层播放错误全文（v2.1.86；起播前置空，ERROR 后读）。 */
    public static volatile String lastError = "";

    public HongguoExoPlayer(Context context) {
        super(context);
        mForceStandardRenderer = true;
    }

    @Override
    public void onPlayerError(@NonNull PlaybackException error) {
        try {
            String root = PlayerHelper.getRootCauseMessage(error);
            lastError = "code=" + error.errorCode
                    + (root == null || root.trim().isEmpty() ? "" : " " + root.trim());
            App.trace("HGExo error: " + lastError);
        } catch (Throwable ignored) {
            lastError = "code=" + error.errorCode;
        }
        super.onPlayerError(error);
    }
}
