package com.github.tvbox.osc.ui.activity;

import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.DuanjuApi;
import com.github.tvbox.osc.api.DuanjuFavorite;
import com.github.tvbox.osc.base.BaseActivity;
import com.owen.tvrecyclerview.widget.TvRecyclerView;

import java.util.ArrayList;
import java.util.List;

/**
 * 非凡TV·短剧收藏（v2.1.187，红果短剧历史/收藏需求）。
 *
 * 数据：DuanjuFavorite（files/duanju_favorites.json，跨进程共享文件）。
 * UI：TV 网格 4 列（复用短剧卡 item_hongguo_drama + 185 顶层焦点描边 overlay）。
 * 交互：OK=进详情；长按=取消收藏；顶栏「清空」=全部取消收藏（确认框）。
 * 红果频道薄壳 HongguoDuanjuFavoriteActivity 覆写 detailIntent + 源过滤。
 */
public class DuanjuFavoriteActivity extends BaseActivity {

    protected TvRecyclerView mGrid;
    protected TextView mEmpty;
    private RecordAdapter mAdapter;
    private final List<DuanjuApi.Drama> mItems = new ArrayList<>();
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private int mCoverW = 480, mCoverH = 270;
    private boolean mFocusGiven = false;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_duanju_record;
    }

    @Override
    protected void init() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        mCoverW = Math.max(1, (dm.widthPixels - dp(48)) / 4);
        mCoverH = dp(180);

        ((TextView) findViewById(R.id.rec_title)).setText("⭐ 我的收藏");
        findViewById(R.id.rec_back).setOnClickListener(v -> finish());
        findViewById(R.id.rec_clear).setOnClickListener(v -> confirmClear());

        mEmpty = findViewById(R.id.rec_empty);
        mGrid = findViewById(R.id.rec_grid);
        mGrid.setLayoutManager(new GridLayoutManager(this, 4));
        mAdapter = new RecordAdapter();
        mGrid.setAdapter(mAdapter);
        mAdapter.setOnItemClickListener((adapter, view, position) -> {
            if (position >= 0 && position < mItems.size()) openDetail(mItems.get(position));
        });
        mAdapter.setOnItemLongClickListener((adapter, view, position) -> {
            if (position >= 0 && position < mItems.size()) {
                DuanjuApi.Drama d = mItems.get(position);
                DuanjuFavorite.remove(d.id());
                Toast.makeText(this, "已取消收藏：" + d.title(), Toast.LENGTH_SHORT).show();
                reload();
            }
            return true;
        });
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mAdapter != null) reload();   // 详情页取消收藏后返回：列表同步
    }

    /** 红果频道覆写：只收红果源（:hongguo 进程无其他源内核）。 */
    protected boolean accept(DuanjuApi.Drama d) {
        return d != null && !d.id().isEmpty();
    }

    /** 详情页工厂——红果子类覆写改跳 HongguoDuanjuDetailActivity（:hongguo 进程内闭环）。 */
    protected Intent detailIntent() {
        return new Intent(this, DuanjuDetailActivity.class);
    }

    private void reload() {
        List<DuanjuApi.Drama> all = DuanjuFavorite.list();
        mItems.clear();
        for (DuanjuApi.Drama d : all) {
            try {
                if (accept(d)) mItems.add(d);
            } catch (Throwable ignored) {
            }
        }
        mAdapter.setNewData(new ArrayList<>(mItems));
        boolean empty = mItems.isEmpty();
        mEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        mEmpty.setText("暂无收藏\n在短剧详情页点「⭐ 收藏」即可加入这里");
        if (!empty && !mFocusGiven) {
            mFocusGiven = true;
            mGrid.post(() -> {
                try {
                    View c = mGrid.getLayoutManager() != null
                            ? mGrid.getLayoutManager().getChildAt(0) : null;
                    if (c != null) c.requestFocus();
                } catch (Throwable ignored) {
                }
            });
        }
    }

    private void openDetail(DuanjuApi.Drama d) {
        try {
            Intent it = detailIntent();
            it.putExtra("drama", d.raw.toString());
            it.putExtra("title", d.title());
            it.putExtra("cover", d.cover());
            startActivity(it);
        } catch (Throwable t) {
            Toast.makeText(this, "打开详情失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmClear() {
        if (mItems.isEmpty()) {
            Toast.makeText(this, "收藏已是空的", Toast.LENGTH_SHORT).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("清空收藏")
                .setMessage("将取消全部 " + mItems.size() + " 部收藏，确定？")
                .setPositiveButton("清空", (d, w) -> {
                    for (DuanjuApi.Drama it : new ArrayList<>(mItems)) {
                        try {
                            DuanjuFavorite.remove(it.id());
                        } catch (Throwable ignored) {
                        }
                    }
                    Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show();
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** v2.1.185：焦点描边 overlay 联动（顶层叠加层，焦点进显焦离隐）。 */
    private void bindFocusOverlay(BaseViewHolder holder) {
        try {
            View root = holder.itemView;
            final View overlay = root.findViewById(R.id.dramaFocusOverlay);
            if (overlay == null) return;
            root.setOnFocusChangeListener((v, hasFocus) ->
                    overlay.setVisibility(hasFocus ? View.VISIBLE : View.INVISIBLE));
            overlay.setVisibility(root.hasFocus() ? View.VISIBLE : View.INVISIBLE);
        } catch (Throwable ignored) {
        }
    }

    class RecordAdapter extends BaseQuickAdapter<DuanjuApi.Drama, BaseViewHolder> {
        RecordAdapter() {
            super(R.layout.item_hongguo_drama, new ArrayList<>());
        }

        @Override
        protected void convert(BaseViewHolder holder, DuanjuApi.Drama d) {
            bindFocusOverlay(holder);
            holder.setText(R.id.drama_title, TextUtils.isEmpty(d.title()) ? "未知短剧" : d.title());
            String sub = "";
            if (d.episodes() > 0) sub += "共" + d.episodes() + "集";
            String tags = d.tags();
            if (!TextUtils.isEmpty(tags)) {
                if (!sub.isEmpty()) sub += " · ";
                sub += tags;
            }
            if (sub.isEmpty()) sub = DuanjuApi.sourceName(d.source());
            holder.setText(R.id.drama_sub, sub);

            ImageView img = holder.getView(R.id.drama_cover);
            img.setImageDrawable(null);
            final String url = d.cover();
            if (TextUtils.isEmpty(url)) {
                img.setImageDrawable(makeCoverPlaceholder(d.title()));
                return;
            }
            try {
                Glide.with(DuanjuFavoriteActivity.this)
                        .load(DuanjuApi.coverModel(url))
                        .override(mCoverW, mCoverH)
                        .format(DecodeFormat.PREFER_RGB_565)
                        .dontAnimate()
                        .centerCrop()
                        .listener(new RequestListener<Drawable>() {
                            @Override
                            public boolean onLoadFailed(GlideException ex, Object model,
                                                        Target<Drawable> target, boolean isFirstResource) {
                                img.setImageDrawable(makeCoverPlaceholder(d.title()));
                                return true;
                            }

                            @Override
                            public boolean onResourceReady(Drawable resource, Object model,
                                                           Target<Drawable> target, DataSource dataSource,
                                                           boolean isFirstResource) {
                                return false;
                            }
                        })
                        .into(img);
            } catch (Throwable t) {
                img.setImageDrawable(makeCoverPlaceholder(d.title()));
            }
        }
    }

    /** 封面占位（剧名首字 + 深蓝渐变底），同列表页兜底。 */
    private Drawable makeCoverPlaceholder(String title) {
        int w = Math.max(1, mCoverW), h = Math.max(1, mCoverH);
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
        String ch = TextUtils.isEmpty(title) ? "剧" : String.valueOf(title.trim().charAt(0));
        cv.drawText(ch, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, pa);
        return new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mHandler.removeCallbacksAndMessages(null);
    }
}
