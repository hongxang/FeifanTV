package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.content.Intent;

import com.github.tvbox.osc.api.DuanjuApi;

/**
 * v2.1.131 红果独立频道首页（照抄菲凡聚合 HongguoHomeActivity v10148 模式）。
 *
 * 页面完全复用 DuanjuHomeActivity（同 layout 同逻辑），四点差异：
 *  - 本类注册 android:process=":hongguo"，进程内只装官方核 core1（红果付费链）；
 *  - 站源行恒只放红果（覆写 sourcesForBar，与 DuanjuApi.availableSources 进程过滤双保险）；
 *  - 默认源恒 hongguo（覆写 defaultSourceFor）；
 *  - 详情跳转经父类工厂方法虚化：detailIntent→HongguoDuanjuDetailActivity
 *    （其 playIntent→HongguoDuanjuPlayActivity），:hongguo 进程内闭环。
 *  TV 无随刷 feed 入口钩子（随刷按钮直跳 HongguoFeedActivity，今日即如此），不覆写 feedPlayIntent。
 */
public class HongguoHomeActivity extends DuanjuHomeActivity {

    /** 首页「红果」卡入口：带源预选（source=hongguo）+ 顶栏标题。 */
    public static void start(Activity activity) {
        Intent intent = new Intent(activity, HongguoHomeActivity.class);
        intent.putExtra("source", "hongguo");
        intent.putExtra("title", "红果短剧");
        activity.startActivity(intent);
    }

    /** v2.1.131：详情页工厂——:hongguo 进程内闭环（父类默认主进程 DuanjuDetailActivity）。 */
    @Override
    protected Intent detailIntent() {
        return new Intent(this, HongguoDuanjuDetailActivity.class);
    }

    /** v2.1.136：随刷流播放页工厂——:hongguo 进程内闭环（父类默认主进程 DuanjuPlayActivity）。 */
    @Override
    protected Intent feedPlayIntent() {
        return new Intent(this, HongguoDuanjuPlayActivity.class);
    }

    /** v2.1.187：历史页工厂——:hongguo 进程内闭环（父类默认主进程 DuanjuHistoryActivity）。 */
    @Override
    protected Intent historyIntent() {
        return new Intent(this, HongguoDuanjuHistoryActivity.class);
    }

    /** v2.1.187：收藏页工厂——:hongguo 进程内闭环（父类默认主进程 DuanjuFavoriteActivity）。 */
    @Override
    protected Intent favoriteIntent() {
        return new Intent(this, HongguoDuanjuFavoriteActivity.class);
    }

    /** 站源行恒只放红果（父类=短剧频道源集，不含红果）。 */
    @Override
    protected DuanjuApi.Source[] sourcesForBar() {
        return new DuanjuApi.Source[]{DuanjuApi.SOURCES[0]};
    }

    /** 默认源恒红果（父类=韩小圈/东梨保底）。 */
    @Override
    protected String defaultSourceFor() {
        return "hongguo";
    }

    /** v2.1.164：扫码搜索改走跨进程广播——本页在 :hongguo 独立进程，主进程
      * ControlManager 的 EventBus 事件进程内隔离送不到（157 设计缺口，实测
      * 红果页扫码零反应）；基类据此注册动态 receiver，EventBus 处理跳过防双搜。 */
    @Override
    protected boolean useBroadcastRemoteSearch() {
        return true;
    }
}
