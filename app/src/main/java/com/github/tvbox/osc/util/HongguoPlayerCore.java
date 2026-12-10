package com.github.tvbox.osc.util;

import android.content.Context;

import com.github.tvbox.osc.player.HongguoExoPlayer;
import com.orhanobut.hawk.Hawk;

import java.util.LinkedHashMap;

import xyz.doikki.videoplayer.player.PlayerFactory;
import xyz.doikki.videoplayer.player.VideoView;
import xyz.doikki.videoplayer.render.PlayerViewRenderViewFactory;

/**
 * v2.1.73（非凡TV）：红果短剧播放内核配置（Play/Feed 两页共用）。
 *
 * v2.1.141 加降级链（隔壁 2026-11-14《红果5.1播放诊断交接》方案 1）：
 *   - 常规：HongguoExoPlayer（EXO 硬解优先，保住 1080P HEVC 硬解——v2.1.73
 *     老电视 ffmpeg 软解卡死教训，不能直接全量切软解）
 *   - 解码类失败（H.264 High Profile avc1.64001F 在窄能力表环境判
 *     NO_EXCEEDS_CAPABILITIES → 4003/4001）由播放页触发 markDegraded()，
 *     本进程粘性切 ijk/ffmpeg 软解（全 profile 通吃，720p 电视级 CPU 跑得动），
 *     setup() 重挂内核后重播即可。
 *
 * - 渲染视图：PlayerViewRenderViewFactory（PlayerHelper playerType==2 同款）
 * - 画面比例/渲染模式：沿用用户 Hawk 全局设置
 */
public class HongguoPlayerCore {

    /** 粘性降级标记（进程级；Play/Feed 共用，降级后红果恒软解） */
    private static volatile boolean sDegraded = false;

    public static boolean isDegraded() { return sDegraded; }

    public static void markDegraded() { sDegraded = true; }

    public static void setup(VideoView videoView) {
        if (sDegraded) {
            // 降级：ijk/ffmpeg 软解（自建 IJKCode，不依赖 ApiConfig）
            final com.github.tvbox.osc.bean.IJKCode soft = new com.github.tvbox.osc.bean.IJKCode();
            soft.setName("软解码");
            soft.setOption(new LinkedHashMap<String, String>());
            videoView.setPlayerFactory(new PlayerFactory<com.github.tvbox.osc.player.IjkmPlayer>() {
                @Override
                public com.github.tvbox.osc.player.IjkmPlayer createPlayer(Context context) {
                    return new com.github.tvbox.osc.player.IjkmPlayer(context, soft);
                }
            });
        } else {
            videoView.setPlayerFactory(new PlayerFactory<HongguoExoPlayer>() {
                @Override
                public HongguoExoPlayer createPlayer(Context context) {
                    return new HongguoExoPlayer(context);
                }
            });
        }
        int renderType = Hawk.get(HawkConfig.PLAY_RENDER, 0);
        videoView.setRenderViewFactory(PlayerViewRenderViewFactory.create(renderType));
        int scale = Hawk.get(HawkConfig.PLAY_SCALE, 0);
        videoView.setScreenScaleType(scale);
    }
}
