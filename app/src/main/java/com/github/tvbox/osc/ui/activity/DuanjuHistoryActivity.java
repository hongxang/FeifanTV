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
import com.github.tvbox.osc.api.DuanjuHistory;
import com.github.tvbox.osc.base.BaseActivity;
import com.owen.tvrecyclerview.widget.TvRecyclerView;

import java.util.ArrayList;
import java.util.List;

/**
 * 非凡TV·短剧观看历史（v2.1.187，红果短剧历史/收藏需求）。
 *
 * 数据：DuanjuHistory（files/duanju_history.json，跨进程共享文件，同收藏模式）。
 * UI：TV 网格 4 列（复用短剧卡 item_hongguo_drama + 185 顶层焦点描边 overlay）；
 * 副标题显示「上次看到第N集 · 已看M集」。
 * 交互：OK=进详情（详情页续播按钮直达上次进度）；长按=从历史移除；
 * 顶栏「清空」=全部清除（确认框）。
 * 红果频道薄壳 HongguoDuanjuHistoryActivity 覆写 detailIntent + 源过滤
 * （:hongguo 进程只装官方核 core1，其他源详情页打不开）。
 */
public class DuanjuHistoryActivity extends BaseActivity {

    protected TvRecyclerView mGrid;
    protected TextView mEmpty;
    private RecordAdapter mAdapter;
    private final List<DuanjuHistory.Entry> mEntries = new ArrayList<>();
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

        ((TextView) findViewById(R.id.rec_title)).setText("🕘 观看历史");
        findViewById(R.id.rec_back).setOnClickListener(v -> finish());
        findViewById(R.id.rec_clear).setOnClickListener(v -> confirmClear());

        mEmpty = findViewById(R.id.rec_empty);
        mGrid = findViewById(R.id.rec_grid);
        mGrid.setLayoutManager(new GridLayoutManager(this, 4));
        mAdapter = new RecordAdapter();
        mGrid.setAdapter(mAdapter);
        mAdapter.setOnItemClickListener((adapter, view, position) -> {
            if (position >= 0 && position < mEntries.size()) openDetail(mEntries.get(position));
        });
        mAdapter.setOnItemLongClickListener((adapter, view, position) -> {
            if (position >= 0 && position < mEntries.size()) {
                DuanjuApi.Drama d = mEntries.get(position).drama;
                DuanjuHistory.remove(d.id());
                Toast.makeText(this, "已从历史移除：" + d.title(), Toast.LENGTH_SHORT).show();
                reload();
            }
            return true;
        });
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mAdapter != null) reload();   // 从详情/播放页返回：集数进度可能已更新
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
        List<DuanjuHistory.Entry> all = DuanjuHistory.list();
        mEntries.clear();
        for (DuanjuHistory.Entry e : all) {
            try {
                if (accept(e.drama)) mEntries.add(e);
            } catch (Throwable ignored) {
            }
        }
        mAdapter.setNewData(new ArrayList<>(mEntries));
        boolean empty = mEntries.isEmpty();
        mEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        mEmpty.setText("暂无观看历史\n在短剧列表点开一部剧看几集，这里就会出现");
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

    private void openDetail(DuanjuHistory.Entry e) {
        try {
            DuanjuApi.Drama d = e.drama;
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
        if (mEntries.isEmpty()) {
            Toast.makeText(this, "历史已是空的", Toast.LENGTH_SHORT).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("清空观看历史")
                .setMessage("将删除全部 " + mEntries.size() + " 条观看记录，确定？")
                .setPositiveButton("清空", (d, w) -> {
                    DuanjuHistory.clear();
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

    class RecordAdapter extends BaseQuickAdapter<DuanjuHistory.Entry, BaseViewHolder> {
        RecordAdapter() {
            super(R.layout.item_hongguo_drama, new ArrayList<>());
        }

        @Override
        protected void convert(BaseViewHolder holder, DuanjuHistory.Entry e) {
            bindFocusOverlay(holder);
            DuanjuApi.Drama d = e.drama;
            holder.setText(R.id.drama_title, TextUtils.isEmpty(d.title()) ? "未知短剧" : d.title());
            String sub = "上次看到第" + Math.max(1, e.ep) + "集";
            if (e.watched > 0) sub += " · 已看" + e.watched + "集";
            holder.setText(R.id.drama_sub, sub);

            ImageView img = holder.getView(R.id.drama_cover);
            img.setImageDrawable(null);
            final String url = d.cover();
            if (TextUtils.isEmpty(url)) {
                img.setImageDrawable(makeCoverPlaceholder(d.title()));
                return;
            }
            try {
                Glide.with(DuanjuHistoryActivity.this)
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
