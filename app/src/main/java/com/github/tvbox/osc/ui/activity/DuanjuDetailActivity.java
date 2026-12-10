package com.github.tvbox.osc.ui.activity;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;

import android.graphics.drawable.Drawable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.DuanjuApi;
import com.github.tvbox.osc.api.DuanjuFavorite;
import com.github.tvbox.osc.api.DuanjuGate;
import com.github.tvbox.osc.api.DuanjuHistory;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseActivity;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 非凡TV·短剧之家详情页（v2.1.84）—— core detail：{drama(merge), chapters, warning}。
 *
 * intent：drama(原始 JSON 串) + title + cover。
 * 加载后 drama 与 detail 返回值 merge（弱字段补全）；chapters 保持原始 JSON 无损透传
 * DuanjuPlayActivity（对齐上游 Dart：Chapter 即 episode 原始对象回传）。
 * 封面走 core cover 管道（部分源需 Referer），失败回退原始 URL。
 */
public class DuanjuDetailActivity extends BaseActivity {

    private DuanjuApi.Drama mDrama;
    private DuanjuApi.Detail mDetail;
    private String mTitle = "", mCover = "";

    private TextView mTxtTitle, mTxtDesc, mTxtInfo, mTxtWarning, mLoading;
    private com.owen.tvrecyclerview.widget.TvRecyclerView mGrid;   // v2.1.115：焦点滚动网格
    private ChapterAdapter mAdapter;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    // v2.1.187：观看历史（已看集灰显 + 续播）与收藏
    private TextView mBtnPlayAll, mBtnFav;
    private Set<Integer> mWatched = new HashSet<>();
    private int mLastEp = 0;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_duanju_detail;
    }

    @Override
    protected void init() {
        Intent it = getIntent();
        mTitle = it.getStringExtra("title");
        mCover = it.getStringExtra("cover");
        String raw = it.getStringExtra("drama");
        if (raw == null) raw = "{}";
        try {
            mDrama = new DuanjuApi.Drama(new JSONObject(raw));
        } catch (Throwable t) {
            try {
                mDrama = new DuanjuApi.Drama(new JSONObject());
            } catch (Throwable ignored) {
            }
        }

        findViewById(R.id.duanju_detail_back).setOnClickListener(v -> finish());   // v2.1.96 屏幕返回键（借官方 3.0）
        mTxtTitle = findViewById(R.id.duanju_detail_title);
        mTxtInfo = findViewById(R.id.duanju_detail_info);
        mTxtDesc = findViewById(R.id.duanju_detail_desc);
        mTxtWarning = findViewById(R.id.duanju_detail_warning);
        mLoading = findViewById(R.id.duanju_detail_loading);
        mGrid = findViewById(R.id.duanju_detail_grid);

        mGrid.setLayoutManager(new GridLayoutManager(this, 5));
        mAdapter = new ChapterAdapter();
        mGrid.setAdapter(mAdapter);
        mAdapter.setOnItemClickListener((adapter, view, position) -> {
            if (mDetail != null && !mDetail.chapters.isEmpty()) playChapter(position);
        });
        // v2.1.187：连播/续播按钮（看过则从上次集开始）+ 收藏按钮
        mBtnPlayAll = findViewById(R.id.duanju_detail_play_all);
        mBtnFav = findViewById(R.id.duanju_detail_fav);
        mBtnPlayAll.setOnClickListener(v -> playResume());
        mBtnFav.setOnClickListener(v -> toggleFav());
        // v2.1.167：进页焦点给「连播」钮——默认焦点原落在左上返回键（真机 dump
        // 实锤 F 标记在 duanju_detail_back），用户进页第一个 OK 会误触退出；
        // 连播/选集才是详情页主操作。post 等布局落定再要焦点。
        final View playAll = findViewById(R.id.duanju_detail_play_all);
        if (playAll != null) {
            playAll.post(() -> {
                try {
                    if (!playAll.hasFocus()) playAll.requestFocus();
                } catch (Throwable ignored) { }
            });
        }

        mTxtTitle.setText(TextUtils.isEmpty(mTitle) ? mDrama.title() : mTitle);
        updateFavButton();   // v2.1.187：收藏态先按 intent 剧对象点亮，详情回来后二次校正
        // v2.1.117 密码闸门：受保护源（黄豆/剧果）未解锁不加载内容，通过后才加载；取消则退出
        if (DuanjuGate.isProtected(mDrama.source()) && !DuanjuGate.unlocked()) {
            DuanjuGate.showUnlock(this, this::loadDetail, this::finish);
        } else {
            loadDetail();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // v2.1.187：从播放页返回 → 已看集/续播进度刷新（集数灰显 + 续播按钮联动）
        if (mDetail != null) refreshHistoryState();
    }

    /** core 详情：drama merge + chapters；失败给出 core 错误信息。 */
    private void loadDetail() {
        final DuanjuApi.Drama origin = mDrama;
        new Thread(() -> {
            DuanjuApi.Detail d = null;
            String err = null;
            try {
                // v2.1.103：ensureInit 失败不拦门（红果纯 Java 链路；core 源由数据层自然报错）
                try { DuanjuApi.ensureInit(this); } catch (Throwable t) { App.trace("Duanju detail core跳过: " + t.getMessage()); }
                d = DuanjuApi.detail(origin);
            } catch (Throwable t) {
                err = t.getMessage();
                App.trace("Duanju detail失败[" + origin.id() + "]: " + err);
            }
            final DuanjuApi.Detail dd = d;
            final String e = err;
            mHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (dd == null) {
                    mLoading.setVisibility(View.VISIBLE);
                    mLoading.setText(e != null ? e : "详情读取失败，请重试");
                    return;
                }
                mDetail = dd;
                mDrama = dd.drama;               // merge 后的剧信息
                if (!TextUtils.isEmpty(mDrama.title())) mTxtTitle.setText(mDrama.title());

                String info = DuanjuApi.sourceName(mDrama.source());
                if (mDrama.episodes() > 0) info += " · 共" + mDrama.episodes() + "集";
                if (!TextUtils.isEmpty(mDrama.heat())) info += " · " + mDrama.heat();
                String tags = mDrama.tags();
                if (!TextUtils.isEmpty(tags)) info += " · " + tags;
                mTxtInfo.setText(info);
                mTxtDesc.setText(TextUtils.isEmpty(mDrama.description()) ? "暂无简介" : mDrama.description());

                if (!TextUtils.isEmpty(dd.warning)) {
                    mTxtWarning.setText("⚠ " + dd.warning);
                    mTxtWarning.setVisibility(View.VISIBLE);
                }

                loadCover();
                mLoading.setVisibility(dd.chapters.isEmpty() ? View.VISIBLE : View.GONE);
                if (dd.chapters.isEmpty()) mLoading.setText("该源未返回剧集列表");
                // v2.1.167：官方核 detail 只回前 5 章（对齐官方 App 试看商品化策略，
                // 真机《温夜潮湿》78 集只给 5 个按钮的根因）；drama.episodes 是完整集数——
                // 按总数补全集按钮（合成 chapter 无 vid，Play 页 episodeNumber 位次兜底，
                // resolve 带 drama+index 引擎按集号解析，实测合成集可正常起播）
                int total = mDrama.episodes();
                List<JSONObject> chs = dd.chapters;
                if (total > chs.size()) {
                    Set<Integer> have = new HashSet<>();
                    for (JSONObject c : chs) {
                        int n = c.optInt("currentEpisode", 0);
                        if (n > 0) have.add(n);
                    }
                    for (int i = 1; i <= total; i++) {
                        if (have.contains(i)) continue;
                        try {
                            JSONObject c = new JSONObject();
                            c.put("currentEpisode", i);
                            chs.add(c);
                        } catch (Throwable ignored) {
                        }
                    }
                    java.util.Collections.sort(chs, (a, b) ->
                            a.optInt("currentEpisode", 0) - b.optInt("currentEpisode", 0));
                }
                refreshHistoryState();   // v2.1.187：灰显集合/续播集号先就位，再刷新列表
                mAdapter.setNewData(chs);
                updateFavButton();
            });
        }).start();
    }

    /** 封面：core 管道优先 → 原始 URL 兜底。 */
    private void loadCover() {
        final ImageView cover = findViewById(R.id.duanju_detail_cover);
        final DuanjuApi.Drama d = mDrama;
        new Thread(() -> {
            String path = "";
            try {
                path = DuanjuApi.coverPath(d);
            } catch (Throwable ignored) {
            }
            final String p = path;
            mHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                try {
                    if (!TextUtils.isEmpty(p) && new File(p).exists()) {
                        Glide.with(this).load(new File(p)).into(cover);
                    } else {
                        String url = TextUtils.isEmpty(p) ? null : d.cover();
                        if (TextUtils.isEmpty(url)) url = mCover;
                        if (!TextUtils.isEmpty(url)) {
                            // v2.1.105：直载失败（老电视解不动 HEIC 等）→ 首字占位兜底
                            // v2.1.108：带浏览器 UA（挑 UA 图床直载成功）
                            Glide.with(this).load(DuanjuApi.coverModel(url))
                                    .listener(new RequestListener<Drawable>() {
                                        @Override
                                        public boolean onLoadFailed(GlideException e, Object model,
                                                                    Target<Drawable> target, boolean isFirstResource) {
                                            cover.setImageDrawable(makeCoverPlaceholder(cover));
                                            return true;
                                        }

                                        @Override
                                        public boolean onResourceReady(Drawable resource, Object model,
                                                                       Target<Drawable> target, DataSource dataSource,
                                                                       boolean isFirstResource) {
                                            return false;
                                        }
                                    })
                                    .into(cover);
                        } else {
                            cover.setImageDrawable(makeCoverPlaceholder(cover));   // v2.1.105 无任何封面可用
                        }
                    }
                } catch (Throwable ignored) {
                }
            });
        }).start();
    }

    /** v2.1.105：封面占位（剧名首字 + 深蓝渐变底）——core 管道与直载均失败时兜底；
     *  尺寸取控件实宽高（未布局时 240x320 保守值）。 */
    private Drawable makeCoverPlaceholder(ImageView cover) {
        int w = cover.getWidth(), h = cover.getHeight();
        if (w <= 0 || h <= 0) { w = 240; h = 320; }
        String title = TextUtils.isEmpty(mTitle) ? (mDrama == null ? "" : mDrama.title()) : mTitle;
        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                w, h, android.graphics.Bitmap.Config.RGB_565);
        android.graphics.Canvas cv = new android.graphics.Canvas(bmp);
        android.graphics.Paint pa = new android.graphics.Paint();
        pa.setShader(new android.graphics.LinearGradient(0, 0, 0, h,
                0xFF3B3B60, 0xFF20203A, android.graphics.Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, pa);
        pa.setShader(null);
        pa.setColor(0xFFEDEDF8);
        pa.setAntiAlias(true);
        pa.setTextAlign(android.graphics.Paint.Align.CENTER);
        pa.setTextSize(h * 0.34f);
        android.graphics.Paint.FontMetrics fm = pa.getFontMetrics();
        String ch = TextUtils.isEmpty(title) ? "剧"
                : String.valueOf(title.trim().charAt(0));
        cv.drawText(ch, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, pa);
        return new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
    }

    /** v2.1.131：播放页工厂——红果子类覆写改跳 HongguoDuanjuPlayActivity（:hongguo 进程内闭环）。 */
    protected Intent playIntent() {
        return new Intent(this, DuanjuPlayActivity.class);
    }

    // ═══════════════════════ v2.1.187 历史/收藏 ═══════════════════════

    /** 刷新已看集/上次集 → 续播按钮文案 + 集数灰显重绘。 */
    private void refreshHistoryState() {
        if (mDrama != null && !mDrama.id().isEmpty()) {
            mWatched = DuanjuHistory.watchedSet(mDrama.id());
            mLastEp = DuanjuHistory.lastEpisode(mDrama.id());
        } else {
            mWatched = new HashSet<>();
            mLastEp = 0;
        }
        if (mBtnPlayAll != null) {
            mBtnPlayAll.setText(mLastEp > 0
                    ? "▶  续播第" + mLastEp + "集（自动下一集）"
                    : "▶  从第1集连播（自动下一集）");
        }
        if (mAdapter != null && mDetail != null) mAdapter.notifyDataSetChanged();
    }

    /** 连播/续播：看过则从上次集开始（集号找不到退位次），否则从第1集。 */
    private void playResume() {
        if (mDetail == null || mDetail.chapters.isEmpty()) return;
        if (mLastEp <= 0) {
            playChapter(0);
            return;
        }
        int idx = -1;
        for (int i = 0; i < mDetail.chapters.size(); i++) {
            if (chapterEp(mDetail.chapters.get(i), i) == mLastEp) {
                idx = i;
                break;
            }
        }
        playChapter(idx >= 0 ? idx : Math.max(0, Math.min(mLastEp - 1, mDetail.chapters.size() - 1)));
    }

    /** 收藏按钮状态：★ 已收藏 / ☆ 收藏。 */
    private void updateFavButton() {
        if (mBtnFav == null) return;
        boolean fav = mDrama != null && DuanjuFavorite.isFav(mDrama.id());
        mBtnFav.setText(fav ? "★ 已收藏" : "☆ 收藏");
    }

    private void toggleFav() {
        if (mDrama == null || mDrama.id().isEmpty()) return;
        boolean fav = DuanjuFavorite.toggle(mDrama);
        updateFavButton();
        Toast.makeText(this, fav ? "已收藏：" + mDrama.title() : "已取消收藏", Toast.LENGTH_SHORT).show();
    }

    /** 集号（与播放页 episodeNumber 一致：currentEpisode>0 否则位次+1）。 */
    private static int chapterEp(JSONObject ch, int pos) {
        int n = 0;
        Object ce = ch.opt("currentEpisode");
        if (ce instanceof Number) {
            n = ((Number) ce).intValue();
        } else if (ce instanceof String) {
            try {
                n = Integer.parseInt(((String) ce).trim());
            } catch (Throwable ignored) {
            }
        }
        return n > 0 ? n : pos + 1;
    }

    /** 进播放页：merged drama + chapters 原始 JSON 列表 + 起始下标。 */
    private void playChapter(int index) {
        if (mDetail == null || mDetail.chapters.isEmpty()) return;
        ArrayList<String> chs = new ArrayList<>();
        for (JSONObject c : mDetail.chapters) chs.add(c.toString());
        Intent it = playIntent();
        it.putExtra("drama", mDrama.toJson().toString());
        it.putExtra("title", TextUtils.isEmpty(mTitle) ? mDrama.title() : mTitle);
        it.putStringArrayListExtra("chapters", chs);
        it.putExtra("startIndex", index);
        startActivity(it);
    }

    /** 集网格：第N集（title 缺省）/ VIP 标记（对齐 core chapterVip 语义）。 */
    class ChapterAdapter extends BaseQuickAdapter<JSONObject, BaseViewHolder> {
        ChapterAdapter() {
            super(R.layout.item_hongguo_episode, new ArrayList<>());
        }

        @Override
        protected void convert(BaseViewHolder holder, JSONObject ch) {
            int pos = holder.getAdapterPosition() + 1;   // 1-based 集号
            if (pos < 1) pos = holder.getLayoutPosition() + 1;
            if (pos < 1) pos = 1;
            String name;
            try {
                name = mDetail != null ? mDetail.chapterTitle(ch, pos) : ("第" + pos + "集");
                if (mDetail != null && mDetail.chapterVip(ch)) name += " ·VIP";
            } catch (Throwable t) {
                name = "第" + pos + "集";
            }
            holder.setText(R.id.ep_name, name);
            // v2.1.187：看过=灰色、未看=正常白（对齐红果官方；深色底上的"黑色"即醒目白）
            boolean watched = mWatched != null && mWatched.contains(chapterEp(ch, pos - 1));
            holder.setTextColor(R.id.ep_name, watched ? 0xFF6E6E6E : 0xFFFFFFFF);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mHandler.removeCallbacksAndMessages(null);
    }
}
