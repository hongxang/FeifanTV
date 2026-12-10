package com.github.tvbox.osc.ui.activity;

import android.content.Intent;

/**
 * v2.1.131 红果详情页薄壳（:hongguo 进程）。
 *
 * 完全复用 DuanjuDetailActivity（同 layout 同逻辑），仅覆写播放页工厂——
 * playIntent→HongguoDuanjuPlayActivity，保持 :hongguo 进程内闭环。
 */
public class HongguoDuanjuDetailActivity extends DuanjuDetailActivity {

    /** v2.1.131：播放页工厂——红果播放页（父类默认主进程 DuanjuPlayActivity）。 */
    @Override
    protected Intent playIntent() {
        return new Intent(this, HongguoDuanjuPlayActivity.class);
    }
}
