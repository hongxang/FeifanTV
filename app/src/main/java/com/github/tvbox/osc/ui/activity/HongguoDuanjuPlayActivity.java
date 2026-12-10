package com.github.tvbox.osc.ui.activity;

import android.content.Intent;

/**
 * v2.1.131 红果播放页薄壳（:hongguo 进程）。
 *
 * v2.1.136 起 TV 版 DuanjuPlayActivity 已具备 feed 随刷模式（详情回跳走 detailIntent 工厂），
 * 本壳覆写 detailIntent → 红果详情页，保持 :hongguo 进程内闭环。
 */
public class HongguoDuanjuPlayActivity extends DuanjuPlayActivity {

    /** v2.1.136：详情页工厂——红果详情页（父类默认主进程 DuanjuDetailActivity）。 */
    @Override
    protected Intent detailIntent() {
        return new Intent(this, HongguoDuanjuDetailActivity.class);
    }
}
