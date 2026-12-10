package com.github.tvbox.osc.player;

import android.content.Context;

/**
 * ═══════════════════════════════════════════════════════════════════
 * 非凡TV·IPTV 专用 EXO 播放器（v2.1.139）
 * ═══════════════════════════════════════════════════════════════════
 * 依据《非凡TV-福建电信IPTV对接说明》§10（隔壁 2026-11-14 交接，全量实测）：
 *   IPTV 高码率 TS 流（普通台 8.2Mbps 1080p、4K 台 24.4Mbps HEVC）必须
 *   EXO 硬解优先。而工程 nextlib-media3ext 下 EXO 默认渲染模式
 *   EXTENSION_RENDERER_MODE_PREFER（ffmpeg 软解抢跑，Hawk 链），老电视
 *   CPU 扛不住——v2.1.73 红果播放事故同根因。
 *
 * 解法照抄 HongguoExoPlayer 先例（项目内已验证）：仅置
 * mForceStandardRenderer = true → DefaultRenderersFactory +
 * EXTENSION_RENDERER_MODE_ON（硬解优先、失败才回退 ffmpeg 软解），
 * 不碰 Hawk 配置链，影视/直播页 EXO 行为零影响。
 * ═══════════════════════════════════════════════════════════════════
 */
public class IptvExoPlayer extends EXOmPlayer {

    public IptvExoPlayer(Context context) {
        super(context);
        mForceStandardRenderer = true;
    }
}
