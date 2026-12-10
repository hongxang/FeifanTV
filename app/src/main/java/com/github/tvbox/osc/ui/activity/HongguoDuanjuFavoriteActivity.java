package com.github.tvbox.osc.ui.activity;

import android.content.Intent;

import com.github.tvbox.osc.api.DuanjuApi;

/**
 * v2.1.187 红果收藏页薄壳（:hongguo 进程）。
 *
 * 复用 DuanjuFavoriteActivity（同 layout 同逻辑），两点差异：
 *  - 详情跳转经工厂虚化 → HongguoDuanjuDetailActivity（:hongguo 进程内闭环）；
 *  - 只显示红果源条目——:hongguo 进程只装官方核 core1，其他源详情页打不开。
 */
public class HongguoDuanjuFavoriteActivity extends DuanjuFavoriteActivity {

    @Override
    protected Intent detailIntent() {
        return new Intent(this, HongguoDuanjuDetailActivity.class);
    }

    @Override
    protected boolean accept(DuanjuApi.Drama d) {
        return d != null && !d.id().isEmpty() && "hongguo".equals(d.source());
    }
}
