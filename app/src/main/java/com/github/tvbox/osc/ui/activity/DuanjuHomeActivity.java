package com.github.tvbox.osc.ui.activity;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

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
import com.github.tvbox.osc.api.DuanjuGate;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.tv.QRCodeGen;
import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.io.File;
import java.util.ArrayList;
import java.util.Random;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 非凡TV·短剧之家主页（v2.1.84）—— 13 站源全量接入（照抄短剧之家 v2.0.67 核心）。
 *
 * 结构：站源行（13 源）+ 分类 Tab（core categories，含"全部"）+ 网格（core catalog，
 * hasMore 精确分页）+ 搜索（catalog?query）→ 点击进 DuanjuDetailActivity。
 *
 * 封面加载（v2.1.89 反转）：drama JSON 自带 cover URL 的源（黄豆/青空/韩小圈/鬼片等）
 * Glide 直载原始 URL（零 so 请求）；直载失败（防盗链站）或无 URL 才回退 core cover 管道。
 * 旧版每个可见项都打一次 so cover op（FFI 单通道，黄豆侧还要走 AES 详情接口 ~1s/张），
 * 30 项可见即堵死 so 通道 30s+，catalog/detail/resolve 全部排队——列表慢与其它页
 * "看不了"的共同根因；本版封面与列表分道，so 通道只留给 catalog/detail/resolve。
 * 核心 initialize 在后台线程完成（ensureInit 幂等）。
 */
public class DuanjuHomeActivity extends BaseActivity {

    private static final int COL_MINT = 0xFF7CFFB2;

    private RecyclerView mRecyclerView;
    private LinearLayout mSourceBar, mTabLayout;
    private TextView mLoading;
    private DramaAdapter mAdapter;
    private View mShuffle;                       // v2.1.116 刷一刷入口（红果源专属）

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mCoverPool = Executors.newFixedThreadPool(3);

    // v2.1.97 封面解码目标尺寸（init 按本机 4 列格实宽计算；旧版固定 480x360 在虚 GPU 盒子上解码/上屏偏重）
    private int mCoverW = 480, mCoverH = 270;

    private String mSource = defaultSourceFor();      // 当前站源（v2.1.141：短剧频道默认东梨，红果频道覆写恒 hongguo）
    private List<String[]> mCategories = new ArrayList<>();
    private int mCurrentTab = 0;                       // 当前分类下标（0=全部）
    private String mCurrentQuery = "";                 // 搜索词（空=浏览态）

    // 分页状态（hasMore 精确分页，core 判定）
    private int mPage = 1;
    private boolean mNoMore = false;
    private boolean mLoadingMore = false;
    private int mGen = 0;                              // 加载代际：切源/切分类+1，丢弃过期回包

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_duanju;
    }

    @Override
    protected void init() {
        mRecyclerView = findViewById(R.id.duanju_list);
        mSourceBar = findViewById(R.id.duanju_source_bar);
        mTabLayout = findViewById(R.id.duanju_tabs);
        mLoading = findViewById(R.id.duanju_loading);

        // v2.1.97 封面提速：按本机屏宽算 4 列格实宽（每格横边距 6dp×2×4 列），高为布局固定 180dp
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        mCoverW = Math.max(1, (dm.widthPixels - dp(48)) / 4);
        mCoverH = dp(180);

        // 入口定制（v2.1.100）：无参进入默认红果（mSource 默认值）；预选 source 参数仍可覆盖
        try {
            String src = getIntent().getStringExtra("source");
            if (!TextUtils.isEmpty(src)) {
                for (DuanjuApi.Source s : sourcesForBar()) {   // v2.1.129：按频道源集匹配（红果频道=仅红果）
                    if (s.id.equals(src)) {
                        // v2.1.117 密码闸门：意图直入受保护源（黄豆/剧果）未解锁时弹密码，通过后才切换
                        if (DuanjuGate.isProtected(src) && !DuanjuGate.unlocked()) {
                            DuanjuGate.showUnlock(this, () -> switchSource(src), null);
                        } else {
                            mSource = src;
                        }
                        break;
                    }
                }
            }
            String title = getIntent().getStringExtra("title");
            TextView tvTitle = findViewById(R.id.duanju_title);
            if (tvTitle != null && !TextUtils.isEmpty(title)) tvTitle.setText(title);
        } catch (Throwable ignored) {
        }

        findViewById(R.id.duanju_back).setOnClickListener(v -> finish());   // v2.1.96 屏幕返回键（借官方 3.0 列表页返回键）
        findViewById(R.id.duanju_search).setOnClickListener(v -> showSearchDialog());
        // v2.1.187：历史/收藏入口（老洪：红果短剧要有历史和收藏）
        findViewById(R.id.duanju_history).setOnClickListener(v -> {
            try {
                startActivity(historyIntent());
            } catch (Throwable t) {
                Toast.makeText(this, "打开历史失败", Toast.LENGTH_SHORT).show();
            }
        });
        findViewById(R.id.duanju_fav).setOnClickListener(v -> {
            try {
                startActivity(favoriteIntent());
            } catch (Throwable t) {
                Toast.makeText(this, "打开收藏失败", Toast.LENGTH_SHORT).show();
            }
        });
        // v2.1.157：订阅远程页扫码「搜短剧」（init 每实例一次，onDestroy 反注册）
        try {
            EventBus.getDefault().register(this);
        } catch (Throwable ignored) {
        }
        // v2.1.164：跨进程扫码通道——独立进程子类（红果 :hongguo）收不到主进程
        // EventBus 事件，改注册动态广播 receiver（ControlManager 同发定向广播）；
        // 主进程本页不注册（仍走 EventBus），避免双重搜索
        if (useBroadcastRemoteSearch()) {
            try {
                mDuanjuRemoteReceiver = new android.content.BroadcastReceiver() {
                    @Override
                    public void onReceive(android.content.Context ctx, android.content.Intent it) {
                        try {
                            String kw = it == null ? "" : String.valueOf(it.getStringExtra("word")).trim();
                            if (!kw.isEmpty()) handleRemoteDuanjuSearch(kw);
                        } catch (Throwable ignored) {
                        }
                    }
                };
                android.content.IntentFilter f = new android.content.IntentFilter("com.laohong.tv.action.DUANJU_SEARCH");
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(mDuanjuRemoteReceiver, f, android.content.Context.RECEIVER_NOT_EXPORTED);
                } else {
                    registerReceiver(mDuanjuRemoteReceiver, f);
                }
            } catch (Throwable ignored) {
            }
        }
        // v2.1.116：随机刷一刷入口恢复（v2.1.93 因横划误触下线；本版数据池/详情/取流
        // 已全部切 B 线活通道，误触问题随旧取流链一并消除）。红果源专属（其他源无随刷数据池）。
        mShuffle = findViewById(R.id.duanju_shuffle);
        // v2.1.136：随刷流播放页工厂（照抄聚合 feedPlayIntent）——红果频道覆写改跳
        // HongguoDuanjuPlayActivity（:hongguo 进程内闭环），替代已删的旧 HongguoFeedActivity。
        mShuffle.setOnClickListener(v -> {
            try {
                Intent intent = feedPlayIntent();
                intent.putExtra("feed", true);
                startActivity(intent);
            } catch (Throwable t) {
                Toast.makeText(this, "打开随刷失败", Toast.LENGTH_SHORT).show();
            }
        });
        mShuffle.setVisibility("hongguo".equals(mSource) ? View.VISIBLE : View.GONE);
        mRecyclerView.setLayoutManager(new GridLayoutManager(this, 4));
        mAdapter = new DramaAdapter();
        mRecyclerView.setAdapter(mAdapter);
        mAdapter.setOnItemClickListener((adapter, view, position) -> {
            DuanjuApi.Drama d = (DuanjuApi.Drama) adapter.getItem(position);
            // v2.1.171（老洪）：列表 OK=单剧连播直进播放页；详情页改长按进入（保留入口）
            if (d != null) openBinge(d);
        });
        // v2.1.171：长按列表卡 = 进详情页（选集/简介等完整功能保留）
        mAdapter.setOnItemLongClickListener((adapter, view, position) -> {
            DuanjuApi.Drama d = (DuanjuApi.Drama) adapter.getItem(position);
            if (d != null) openDetail(d);
            return true;
        });
        mRecyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView rv, int dx, int dy) {
                if (dy <= 0 || mNoMore || mLoadingMore || mCurrentQuery == null) return;
                GridLayoutManager lm = (GridLayoutManager) rv.getLayoutManager();
                int last = lm.findLastVisibleItemPosition();
                if (last >= mAdapter.getItemCount() - 6) loadMore();
            }
        });

        buildSourceRow();

        // 本地调试网关（/ready /probe /req；adb forward 后 curl 调用，探针契约验证用）
        new Thread(() -> {
            try {
                String base = com.github.tvbox.osc.api.DuanjuCoreServer.start(getApplicationContext());
                com.github.tvbox.osc.base.App.trace("DuanjuCoreServer " + base);
            } catch (Throwable ignored) {
            }
        }).start();

        // 核心初始化（进程内幂等）→ 默认源（红果）拉分类
        // v2.1.103：失败不拦门——红果纯 Java 链路恒可用（availableSources() 已按
        // isReady 过滤，核心缺失时源列表只剩红果、mSource 必为 hongguo），
        // 仅留痕；core 源在数据层自然报"短剧核心未初始化"。
        mLoading.setVisibility(View.VISIBLE);
        mLoading.setText("正在初始化短剧核心…");
        final int gen = ++mGen;
        new Thread(() -> {
            try {
                com.github.tvbox.osc.api.DuanjuApi.ensureInit(this);
            } catch (Throwable t) {
                App.trace("Duanju core init 失败(不拦门): " + t.getMessage());
            }
            postSafe(gen, () -> {
                // v2.1.158：32 位机 core2 缺失时默认源（东梨）不可用——退到首个可用源，
                // 否则页面永远卡“加载中”（老洪 TV 实案：短剧核心不可用+加载中不动）。
                // arm64 全源就绪不受影响（默认源可用即原样）。
                try {
                    DuanjuApi.Source[] avail = sourcesForBar();
                    boolean ready = false;
                    for (DuanjuApi.Source s : avail) {
                        if (s.id.equals(mSource)) { ready = true; break; }
                    }
                    if (!ready && avail.length > 0) {
                        mSource = avail[0].id;
                        buildSourceRow();
                    }
                } catch (Throwable ignored) {
                }
                mLoading.setText("正在加载 " + DuanjuApi.sourceName(mSource) + " …");
                loadCategories();
            });
        }).start();
    }

    /** UI 安全投递（过期代际丢弃） */
    private void postSafe(int gen, Runnable r) {
        mHandler.post(() -> {
            if (isFinishing() || isDestroyed() || gen != mGen) return;
            r.run();
        });
    }

    // ═══════════════════════ 站源行 ═══════════════════════

    /** v2.1.129：频道站源集（短剧频道=availableSources；红果频道覆写恒红果）。 */
    protected DuanjuApi.Source[] sourcesForBar() {
        return DuanjuApi.availableSources();
    }

    /** v2.1.141：频道默认源（短剧频道默认东梨，v2.1.129 曾=core2就绪韩小圈；红果频道覆写恒 hongguo）。 */
    protected String defaultSourceFor() {
        return DuanjuApi.defaultSource();
    }

    private void buildSourceRow() {
        mSourceBar.removeAllViews();
        DuanjuApi.Source[] sources = sourcesForBar();   // v2.1.129：频道源集（红果=availableSources，红果频道=仅红果）
        for (int i = 0; i < sources.length; i++) {
            final String id = sources[i].id;
            TextView t = chip(sources[i].name, 15f);
            paintChip(t, id.equals(mSource));
            t.setOnClickListener(v -> switchSource(id));
            // v2.1.157：暖橙焦点——黑字+放大1.06（原薄荷绿字看不清）；失焦回选中/常态色
            t.setOnFocusChangeListener((v, hasFocus) -> {
                t.setTextColor(hasFocus || id.equals(mSource) ? 0xFF181322 : 0xFFFFFFFF);
                t.animate().scaleX(hasFocus ? 1.06f : 1.0f)
                        .scaleY(hasFocus ? 1.06f : 1.0f).setDuration(120).start();
            });
            mSourceBar.addView(t);
        }
    }

    private void repaintSourceRow() {
        for (int i = 0; i < mSourceBar.getChildCount(); i++) {
            View v = mSourceBar.getChildAt(i);
            if (v instanceof TextView) paintChip((TextView) v, i == sourceIndex());
        }
    }

    private int sourceIndex() {
        DuanjuApi.Source[] sources = sourcesForBar();
        for (int i = 0; i < sources.length; i++) {
            if (sources[i].id.equals(mSource)) return i;
        }
        return 0;
    }

    private void switchSource(String id) {
        if (id.equals(mSource)) return;
        // v2.1.117 密码闸门：黄豆/剧果受保护源未解锁，弹密码通过后才切换；取消则不动
        if (DuanjuGate.isProtected(id) && !DuanjuGate.unlocked()) {
            DuanjuGate.showUnlock(this, () -> doSwitchSource(id), null);
            return;
        }
        doSwitchSource(id);
    }

    private void doSwitchSource(String id) {
        if (id.equals(mSource)) return;
        mSource = id;
        if (mShuffle != null)
            mShuffle.setVisibility("hongguo".equals(id) ? View.VISIBLE : View.GONE);   // v2.1.116 随刷入口仅红果源显示
        mCurrentQuery = "";       // 切源退出搜索态
        mAdapter.setNewData(new ArrayList<>());
        repaintSourceRow();
        mLoading.setVisibility(View.VISIBLE);
        mLoading.setText("正在加载 " + DuanjuApi.sourceName(mSource) + " …");
        loadCategories();
    }

    // ═══════════════════════ 分类与列表 ═══════════════════════

    private void loadCategories() {
        final int gen = ++mGen;
        final String src = mSource;
        new Thread(() -> {
            List<String[]> cats;
            try {
                cats = DuanjuApi.categories(src, false);
            } catch (Throwable t) {
                App.trace("Duanju categories失败[" + src + "]: " + t.getMessage());
                List<String[]> fallback = new ArrayList<>();
                fallback.add(new String[]{"", "全部"});
                cats = fallback;
            }
            final List<String[]> result = cats;
            postSafe(gen, () -> {
                mCategories = result;
                buildTabs();
                loadTab(Math.min(mCurrentTab, Math.max(0, mCategories.size() - 1)));
            });
        }).start();
    }

    private void buildTabs() {
        mTabLayout.removeAllViews();
        for (int i = 0; i < mCategories.size(); i++) {
            final int idx = i;
            String name = mCategories.get(i)[1];
            if (name.length() > 6) name = name.substring(0, 6);
            TextView tab = chip(name, 15f);
            paintChip(tab, idx == mCurrentTab);
            tab.setOnClickListener(v -> loadTab(idx));
            // v2.1.157：暖橙焦点——黑字+放大1.06（原薄荷绿字看不清）
            tab.setOnFocusChangeListener((v, hasFocus) -> {
                tab.setTextColor(hasFocus || idx == mCurrentTab ? 0xFF181322 : 0xFFFFFFFF);
                tab.animate().scaleX(hasFocus ? 1.06f : 1.0f)
                        .scaleY(hasFocus ? 1.06f : 1.0f).setDuration(120).start();
            });
            mTabLayout.addView(tab);
        }
    }

    /** 加载某分类首页（搜索态=当前源+query；重置分页） */
    private void loadTab(int idx) {
        mCurrentTab = idx;
        repaintTabs();
        if (idx >= mCategories.size()) return;
        mPage = 1;
        mNoMore = false;
        mLoadingMore = false;
        mLoading.setVisibility(View.VISIBLE);
        mLoading.setText(mCurrentQuery.isEmpty() ? "加载中…" : "搜索中…");
        loadPage(1);
    }

    private void repaintTabs() {
        for (int i = 0; i < mTabLayout.getChildCount(); i++) {
            View v = mTabLayout.getChildAt(i);
            if (v instanceof TextView) paintChip((TextView) v, i == mCurrentTab);
        }
    }

    private void loadPage(int page) {
        final int gen = ++mGen;
        final String src = mSource, cat = categoryAt(mCurrentTab), q = mCurrentQuery;
        new Thread(() -> {
            DuanjuApi.CatalogPage result = null;
            String err = null;
            try {
                result = DuanjuApi.catalog(src, cat, page, q, false);
            } catch (Throwable t) {
                err = t.getMessage();
                App.trace("Duanju catalog失败[" + src + "/" + cat + "/p" + page + "]: " + err);
            }
            final DuanjuApi.CatalogPage page_ = result;
            final String err_ = err;
            final boolean first = page == 1;
            final int pageNo = page;
            postSafe(gen, () -> {
                mLoadingMore = false;
                if (page_ == null) {
                    mLoading.setVisibility(View.VISIBLE);
                    mLoading.setText(err_ != null ? err_ : "加载失败，稍后再试");
                    if (first) mAdapter.setNewData(new ArrayList<>());
                    return;
                }
                mPage = pageNo;
                mNoMore = !page_.hasMore;
                if (first) {
                    mAdapter.setNewData(page_.items);
                    if (page_.items.isEmpty()) {
                        mLoading.setVisibility(View.VISIBLE);
                        mLoading.setText(q.isEmpty()
                                ? "该分类暂无内容，试试其它分类或搜索"
                                : "没找到\"" + q + "\"相关短剧，换个词试试");
                    } else {
                        mLoading.setVisibility(View.GONE);
                        if (!q.isEmpty()) {
                            Toast.makeText(this, "找到 " + page_.items.size() + " 部", Toast.LENGTH_SHORT).show();
                        }
                    }
                } else {
                    if (page_.items.isEmpty()) {
                        mNoMore = true;
                    } else {
                        mAdapter.addData(page_.items);
                    }
                    mLoading.setVisibility(mNoMore ? View.VISIBLE : View.GONE);
                    if (mNoMore) mLoading.setText("没有更多了");
                }
            });
        }).start();
    }

    private void loadMore() {
        if (mLoadingMore || mNoMore) return;
        mLoadingMore = true;
        mLoading.setVisibility(View.VISIBLE);
        mLoading.setText("加载更多…");
        loadPage(mPage + 1);
    }

    // ═══════════════════════ 随机刷（v2.1.169 老洪需求）═══════════════════════
    // 红果列表内：焦点在网格时 UP/DOWN 到边缘（列表已到第一行/最后一行）再按
    // 同向键 = 随机换一批（随机页码拉取 + 全量洗牌顶替）；OK = 进详情（单剧
    // 连播在详情页「从第1集连播」）。非红果源不启用（其他源无随机页语义）。

    /** 随刷加载互斥（与 loadMore 共用 mLoadingMore 语义，另行单独标记防交叉） */
    private boolean mShuffling;

    /** v2.1.169 随机源（页码随机 + 结果洗牌；进程内共享） */
    private static final Random sRandom = new Random();

    private void shuffleBurst() {
        if (mShuffling || !"hongguo".equals(mSource)) return;
        if (!mCurrentQuery.isEmpty()) return;          // 搜索态不随机（结果语义）
        mShuffling = true;
        mLoading.setVisibility(View.VISIBLE);
        mLoading.setText("随机刷剧中…");
        final int gen = ++mGen;
        final String src = mSource, cat = categoryAt(mCurrentTab);
        // 随机页码：1~60 随机（core catalog 分页深；深页偶发空→自动降页重试）
        final int page = 1 + sRandom.nextInt(60);
        new Thread(() -> {
            DuanjuApi.CatalogPage result = null;
            for (int p = page; p >= 1 && result == null; p -= Math.max(1, page / 4)) {
                try {
                    DuanjuApi.CatalogPage r = DuanjuApi.catalog(src, cat, p, "", false);
                    if (r != null && !r.items.isEmpty()) result = r;
                } catch (Throwable t) {
                    App.trace("Duanju shuffle失败 p" + p + ": " + t.getMessage());
                }
            }
            if (result != null) java.util.Collections.shuffle(result.items, sRandom);
            final DuanjuApi.CatalogPage page_ = result;
            postSafe(gen, () -> {
                mShuffling = false;
                if (page_ == null || page_.items.isEmpty()) {
                    mLoading.setVisibility(View.VISIBLE);
                    mLoading.setText("随机刷失败，稍后再试");
                    return;
                }
                mAdapter.setNewData(page_.items);
                mPage = 1;               // 随刷后翻页从头来（防跳页断层）
                mNoMore = false;
                mLoading.setVisibility(View.GONE);
                // 焦点钉回网格第一项（列表内容全换后原焦点位置失效）
                try {
                    mRecyclerView.post(() -> {
                        View c = mRecyclerView.getLayoutManager()
                                != null ? mRecyclerView.getLayoutManager().getChildAt(0) : null;
                        if (c != null) c.requestFocus();
                    });
                } catch (Throwable ignored) { }
            });
        }, "duanju-shuffle").start();
    }

    /** v2.1.194（老洪指定）：边缘语义改为不对称——DOWN 越末行=随机刷剧；
      *  UP 超首行=焦点跳回顶部工具栏（搜索/历史/收藏/返回）。
      *  旧版（169）UP 也触发随机刷剧，想回顶部点搜索回不去。
      *  需要焦点确实落在网格卡上（chip/顶栏焦点不触发）。 */
    private boolean maybeShuffle(int keyCode) {
        if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return false;
        if (!"hongguo".equals(mSource)) return false;
        View focused = getCurrentFocus();
        if (focused == null) return false;
        // 焦点必须在网格 item 上（item 根=FrameLayout；parent 链顶 ViewRootImpl 非 View）
        View p = focused;
        boolean inGrid = false;
        while (p instanceof View) {
            if (p == mRecyclerView) { inGrid = true; break; }
            ViewParent pp = p.getParent();
            p = pp instanceof View ? (View) pp : null;
        }
        if (!inGrid) return false;
        GridLayoutManager lm = (GridLayoutManager) mRecyclerView.getLayoutManager();
        // BaseQuickAdapter item 根 view 持焦：用 focused 的 adapter 位置
        View itemRoot = focusedRoot(focused, mRecyclerView);
        if (itemRoot == null) return false;
        int adapterPos = mRecyclerView.getChildAdapterPosition(itemRoot);
        if (adapterPos < 0) return false;
        int span = lm.getSpanCount();                       // 4 列
        int first = lm.findFirstVisibleItemPosition();
        int last = lm.findLastVisibleItemPosition();
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && adapterPos - first < span) {
            // v2.1.194：UP 越首行——焦点跳顶部工具栏（默认落搜索钮，老洪主用途）。
            // 找不到可见钮则不拦截（走系统默认导航）。
            View dst = null;
            int[] cands = {R.id.duanju_search, R.id.duanju_history,
                    R.id.duanju_fav, R.id.duanju_back, R.id.duanju_shuffle};
            for (int id : cands) {
                View c = findViewById(id);
                if (c != null && c.isShown()) { dst = c; break; }
            }
            if (dst == null) return false;
            dst.requestFocus();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && last - adapterPos < span) {
            shuffleBurst();
            return true;
        }
        return false;
    }

    /** 向上找到 grid 直接子级的 item 根（焦点可能在 item 内部子 View）。
      *  v2.1.169 修：parent 链顶是 ViewRootImpl（非 View）——instanceof 判定，
      *  到顶没命中返回 null（调用方判空）。 */
    private static View focusedRoot(View focused, ViewGroup grid) {
        View cur = focused;
        while (cur != null && cur.getParent() != grid) {
            ViewParent pp = cur.getParent();
            cur = pp instanceof View ? (View) pp : null;
        }
        return cur;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && maybeShuffle(event.getKeyCode())) return true;
        return super.dispatchKeyEvent(event);
    }

    private String categoryAt(int idx) {
        if (mCategories.isEmpty() || idx < 0 || idx >= mCategories.size()) return "";
        return mCategories.get(idx)[0];
    }

    // ═══════════════════════ 搜索 ═══════════════════════

    /** v2.1.164：搜索对话框引用——远程扫码触发搜索时自动关框（结果在底下加载，
      * 框不关会把搜索结果盖住，用户以为没反应） */
    private android.app.Dialog mSearchDialog;

    /** v2.1.164：跨进程扫码 receiver（仅独立进程子类注册，红果 :hongguo） */
    private android.content.BroadcastReceiver mDuanjuRemoteReceiver;

    /** v2.1.164：扫码事件通道选择——true=动态广播（独立进程页用，EventBus 进程内隔离收不到）；
      * 主进程页保持 false（走 EventBus），避免双重搜索。红果子类覆写为 true。 */
    protected boolean useBroadcastRemoteSearch() {
        return false;
    }

    private void showSearchDialog() {
        final EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("输入剧名关键词");
        input.setTextSize(16);
        int pad = (int) (16 * getResources().getDisplayMetrics().density + 0.5f);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // v2.1.157：扫码录入（老洪需求：所有搜索支持扫码，接口=远程页 /action do=duanju）
        // ——手机扫码打开远程页，输完关键词点「搜短剧」直接发到本页搜索框
        try {
            final String addr = ControlManager.get().getAddress(false);
            LinearLayout qrRow = new LinearLayout(this);
            qrRow.setOrientation(LinearLayout.HORIZONTAL);
            qrRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            ImageView ivQr = new ImageView(this);
            Bitmap qr = QRCodeGen.generateBitmap(addr, 240, 240);
            if (qr != null) ivQr.setImageBitmap(qr);
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(96), dp(96));
            ivLp.rightMargin = dp(12);
            qrRow.addView(ivQr, ivLp);
            TextView tvHint = new TextView(this);
            tvHint.setText("遥控打字慢？手机扫码打开远程页\n输入关键词后点「搜短剧」\n" + addr);
            tvHint.setTextSize(12);
            tvHint.setTextColor(0xB3FFFFFF);
            qrRow.addView(tvHint);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(10);
            box.addView(qrRow, rowLp);
        } catch (Throwable ignored) {
        }
        mSearchDialog = new AlertDialog.Builder(this)
                .setTitle("🔍 搜短剧（" + DuanjuApi.sourceName(mSource) + "）")
                .setView(box)
                .setPositiveButton("搜索", (d, w) -> {
                    String kw = input.getText().toString().trim();
                    if (!kw.isEmpty()) doSearch(kw);
                })
                .setNeutralButton("清除搜索", (d, w) -> {
                    if (mCurrentQuery.isEmpty()) return;
                    mCurrentQuery = "";
                    mCurrentTab = 0;
                    loadTab(0);
                })
                .setNegativeButton("取消", null)
                .show();
        input.requestFocus();
    }

    /** v2.1.157：手机扫码「搜短剧」远程输入——远程页 do=duanju → ServerEvent → 本页直接搜索
      *  v2.1.164：触发搜索前先关搜索框（手机扫码场景搜的正是本框的引导词；框不关会盖住
      *  刚加载的结果，实测用户看到"收到扫码输入"却以为没反应）；独立进程子类改走广播
      *  通道，本 EventBus 处理对其跳过 */
    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRemoteDuanjuSearch(ServerEvent event) {
        if (event.type != ServerEvent.SERVER_DUANJU_SEARCH) return;
        if (useBroadcastRemoteSearch()) return;   // 独立进程页由广播 receiver 处理，防止双搜
        try {
            String kw = String.valueOf(event.obj).trim();
            handleRemoteDuanjuSearch(kw);
        } catch (Throwable ignored) {
        }
    }

    /** v2.1.164：扫码搜索统一入口——关框+Toast+搜索（EventBus 与广播通道共用） */
    private void handleRemoteDuanjuSearch(String kw) {
        if (kw == null || kw.isEmpty()) return;
        try {
            if (mSearchDialog != null && mSearchDialog.isShowing()) mSearchDialog.dismiss();
        } catch (Throwable ignored) { }
        Toast.makeText(this, "收到扫码输入：" + kw, Toast.LENGTH_SHORT).show();
        doSearch(kw);
    }

    private void doSearch(String keyword) {
        mCurrentQuery = keyword;
        mCurrentTab = 0;             // 搜索不限定分类
        mPage = 1;
        mNoMore = false;
        mLoading.setVisibility(View.VISIBLE);
        mLoading.setText("搜索中…");
        loadPage(1);
    }

    // ═══════════════════════ 详情跳转 ═══════════════════════

    /** v2.1.131：详情页工厂——红果子类覆写改跳 HongguoDuanjuDetailActivity（:hongguo 进程内闭环）。 */
    protected Intent detailIntent() {
        return new Intent(this, DuanjuDetailActivity.class);
    }

    /** v2.1.136：随刷流播放页工厂——红果频道覆写改跳 HongguoDuanjuPlayActivity（:hongguo 进程内闭环）。 */
    protected Intent feedPlayIntent() {
        return new Intent(this, DuanjuPlayActivity.class);
    }

    /** v2.1.187：历史页工厂——红果频道覆写改跳 HongguoDuanjuHistoryActivity（:hongguo 进程内闭环）。 */
    protected Intent historyIntent() {
        return new Intent(this, DuanjuHistoryActivity.class);
    }

    /** v2.1.187：收藏页工厂——红果频道覆写改跳 HongguoDuanjuFavoriteActivity（:hongguo 进程内闭环）。 */
    protected Intent favoriteIntent() {
        return new Intent(this, DuanjuFavoriteActivity.class);
    }

    private void openDetail(DuanjuApi.Drama d) {
        try {
            Intent intent = detailIntent();
            intent.putExtra("drama", d.raw.toString());
            intent.putExtra("title", d.title());
            intent.putExtra("cover", d.cover());
            startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(this, "打开详情失败", Toast.LENGTH_SHORT).show();
        }
    }

    /** v2.1.171（老洪：刷一刷确认动作）：列表 OK 直接进单剧连播——Play 页自己拉
      *  detail 组装 chapters，从第 1 集连播（自动下一集）；详情页仍保留（长按/菜单进）。
      *  drama 经 extra 透传，与 openDetail 同源。 */
    private void openBinge(DuanjuApi.Drama d) {
        try {
            Intent intent = feedPlayIntent();
            intent.putExtra("drama", d.raw.toString());
            intent.putExtra("title", d.title());
            intent.putExtra("binge", true);      // 单剧连播模式：非 feed 池
            startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(this, "打开播放失败", Toast.LENGTH_SHORT).show();
        }
    }

    // ═══════════════════════ 控件与适配器 ═══════════════════════

    private TextView chip(String text, float sizeSp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sizeSp);
        tv.setTextColor(0xFFFFFFFF);
        tv.setPadding(dp(22), dp(8), dp(22), dp(8));
        tv.setClickable(true);
        tv.setFocusable(true);
        // v2.1.157：暖橙焦点体系（对齐首页频道行）——原 shape_setting_model_focus
        // + 薄荷绿文字焦点在深底上几乎不可见（老洪实案：“绿色看不清，感觉不到遥控器”）。
        // 焦点=暖橙底黑字，选中=白底黑字，常态=半透明白底白字。
        float density = getResources().getDisplayMetrics().density;
        GradientDrawable chipNormal = new GradientDrawable();
        chipNormal.setColor(0x1AFFFFFF);
        chipNormal.setCornerRadius(10 * density);
        GradientDrawable chipFocused = new GradientDrawable();
        chipFocused.setColor(0xCCFFC680);
        chipFocused.setCornerRadius(10 * density);
        chipFocused.setStroke((int) (2.5f * density), 0xFFFFC680);
        GradientDrawable chipSelected = new GradientDrawable();
        chipSelected.setColor(0xF2FFFFFF);
        chipSelected.setCornerRadius(10 * density);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, chipFocused);
        bg.addState(new int[]{android.R.attr.state_selected}, chipSelected);
        bg.addState(new int[]{}, chipNormal);
        tv.setBackgroundDrawable(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(6, 8, 6, 8);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void paintChip(TextView tv, boolean selected) {
        // v2.1.157：选中态=白底黑字（setSelected 走 chip 的 state_selected drawable 分支），
        // 原薄荷绿字太不显眼
        tv.setSelected(selected);
        tv.setTextColor(selected ? 0xFF181322 : 0xFFFFFFFF);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 短剧网格适配器（v2.1.89：封面 URL 直载优先 → core 管道兜底） */
    class DramaAdapter extends BaseQuickAdapter<DuanjuApi.Drama, BaseViewHolder> {
        DramaAdapter() {
            super(R.layout.item_hongguo_drama, new ArrayList<>());
        }

        /** v2.1.185：焦点描边 overlay 联动——182/184 的 background 描边被
          * 海报+文字条全覆盖（230dp 满铺）不可见，白细边实为海报图片杂边；
          * 叠加层置顶，焦点进显焦离隐。 */
        private void bindFocusOverlay(BaseViewHolder holder) {
            try {
                View root = holder.itemView;
                final View overlay = root.findViewById(R.id.dramaFocusOverlay);
                if (overlay == null) return;
                root.setOnFocusChangeListener((v, hasFocus) ->
                        overlay.setVisibility(hasFocus ? View.VISIBLE : View.INVISIBLE));
                overlay.setVisibility(root.hasFocus() ? View.VISIBLE : View.INVISIBLE);
            } catch (Throwable ignored) { }
        }

        @Override
        protected void convert(BaseViewHolder holder, DuanjuApi.Drama d) {
            bindFocusOverlay(holder);
            holder.setText(R.id.drama_title, TextUtils.isEmpty(d.title()) ? "未知短剧" : d.title());
            String sub = "";
            if (d.episodes() > 0) sub += "共" + d.episodes() + "集";
            if (!TextUtils.isEmpty(d.heat())) {
                if (!sub.isEmpty()) sub += " · ";
                sub += d.heat();
            }
            String tags = d.tags();
            if (!TextUtils.isEmpty(tags)) {
                if (!sub.isEmpty()) sub += " · ";
                sub += tags;
            }
            Boolean vip = d.vip();
            if (vip != null && vip && !sub.isEmpty()) sub += " · VIP";
            holder.setText(R.id.drama_sub, sub);

            ImageView img = holder.getView(R.id.drama_cover);
            img.setImageDrawable(null);          // 复用 holder 先清旧图，防闪图串图
            final String url = d.cover();
            final int pos = holder.getAdapterPosition();   // 固定发起时的位置：回调查新位置会在复用时串图
            if (TextUtils.isEmpty(url)) {
                loadCoverViaCore(img, d, pos);
                return;
            }
            try {
                Glide.with(DuanjuHomeActivity.this)
                        .load(DuanjuApi.coverModel(url))  // v2.1.108 带浏览器 UA：挑 UA 图床直载成功，不再逐张落 core 慢管道
                        .override(mCoverW, mCoverH)        // v2.1.97 按本机格子实宽解码：清晰保持，解码像素不再浪费
                        .format(DecodeFormat.PREFER_RGB_565)  // 565 半内存：0.66→0.33MB/张，缓存可容封面翻倍，解码上屏更快
                        .dontAnimate()                     // 去交叉淡入动画，加载完即上屏
                        .centerCrop()
                        .listener(new RequestListener<Drawable>() {
                            @Override
                            public boolean onLoadFailed(GlideException e, Object model,
                                                        Target<Drawable> target, boolean isFirstResource) {
                                loadCoverViaCore(img, d, pos);       // 防盗链站回退 core 管道
                                return true;         // 已接管，不再走默认错误占位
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
                loadCoverViaCore(img, d, pos);
            }
        }
    }

    /** core cover 管道兜底（后台线程 so op → 回主线程落图；失败静默灰块）。 */
    private void loadCoverViaCore(ImageView img, DuanjuApi.Drama d, int pos) {
        img.setTag(pos);
        if (mCoverPool.isShutdown()) return;
        mCoverPool.submit(() -> {
            String path = "";
            try {
                path = DuanjuApi.coverPath(d);
            } catch (Throwable ignored) {
            }
            final String p = path;
            mHandler.post(() -> {
                if (isFinishing() || isDestroyed() || img.getTag() == null
                        || !(((Integer) img.getTag()) == pos)) return;
                try {
                    if (!TextUtils.isEmpty(p) && new File(p).exists()) {
                        Glide.with(DuanjuHomeActivity.this).load(new File(p))
                                .override(mCoverW, mCoverH).format(DecodeFormat.PREFER_RGB_565)
                                .dontAnimate().centerCrop().into(img);   // v2.1.97 同步实宽+提速
                    } else {
                        // v2.1.105：core 无产出（负缓存/下载失败/无 HEIF）→ 首字+渐变占位
                        img.setImageDrawable(makeCoverPlaceholder(d.title()));
                    }
                } catch (Throwable ignored) {
                }
            });
        });
    }

    /** v2.1.105：封面占位（剧名首字 + 深蓝渐变底）——老电视（Android 8）解不动
     *  签名图床 HEIC 时的永久灰块终结者；纯 Canvas 绘制零资源。 */
    private android.graphics.drawable.Drawable makeCoverPlaceholder(String title) {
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
        String ch = TextUtils.isEmpty(title) ? "剧"
                : String.valueOf(title.trim().charAt(0));
        cv.drawText(ch, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, pa);
        return new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            EventBus.getDefault().unregister(this);
        } catch (Throwable ignored) {
        }
        // v2.1.164：反注册跨进程扫码广播（仅注册过的独立进程页走这里）
        try {
            if (mDuanjuRemoteReceiver != null) unregisterReceiver(mDuanjuRemoteReceiver);
        } catch (Throwable ignored) {
        }
        mHandler.removeCallbacksAndMessages(null);
        try {
            mCoverPool.shutdownNow();
        } catch (Throwable ignored) {
        }
    }
}
