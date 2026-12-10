package com.github.tvbox.osc.study;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import me.jessyan.autosize.utils.AutoSizeUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * v2.1.142：学习频道——查看家长后台推送的作业列表，遥控上下选择，OK 打开。
 * v2.1.176（老洪）：
 *  - 多媒体作业：图片看图、mp3/视频用内置播放器播放（addHomework 已放开格式白名单）；
 *  - 置顶：pinned 条目排最前（列表头固定区，多条并存），带 📌 标；
 *  - 刷新按钮 + 推送自动刷新（面板 upload 后电视 1 秒内出新条目——广播拉取；
 *    RemoteServer 与本页同进程，EventBus 即可）；
 *  - 非置顶作业超 7 天由 StudyStore.normalizeHomework 自动清理（含文件）。
 */
public class StudyActivity extends BaseActivity {
    private LinearLayout rows;
    private TextView empty;
    private TextView refreshBtn;
    private JSONArray homework;

    /** v2.1.176：推送自动刷新——面板 /study/homework 上传成功后 post 本事件
      * （同进程 EventBus；每 2 秒兜底轮询一次防漏，双保险） */
    public static final String EVT_HW_CHANGED = "study_hw_changed";
    private final Handler poll = new Handler(Looper.getMainLooper());
    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            try { reloadQuiet(); } catch (Throwable ignored) { }
            poll.postDelayed(this, 2000L);
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_study;
    }

    @Override
    protected void init() {
        rows = findViewById(R.id.studyRows);
        empty = findViewById(R.id.studyEmpty);
        setQr();
        addRefreshButton();
        try { org.greenrobot.eventbus.EventBus.getDefault().register(this); } catch (Throwable ignored) { }
        reload();
        poll.postDelayed(pollTask, 2000L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // v2.1.191：学习频道活跃标记（跨进程）——锁态下 DeviceWatch 盲管
        // 也能识别"孩子在学"不弹门（老洪需求：手动锁定但学习能进）
        LearnPrefs.touchActive();
        reloadQuiet();   // 从播放器/看图回来也刷一次
    }

    @Override
    protected void onDestroy() {
        poll.removeCallbacks(pollTask);
        if (isFinishing()) LearnPrefs.clearActive();
        try { org.greenrobot.eventbus.EventBus.getDefault().unregister(this); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    /** 面板上传后广播拉（StudyApi upload 分支 post） */
    public static void notifyChanged() {
        try {
            org.greenrobot.eventbus.EventBus.getDefault().post(EVT_HW_CHANGED);
        } catch (Throwable ignored) { }
    }

    @org.greenrobot.eventbus.Subscribe(threadMode = org.greenrobot.eventbus.ThreadMode.MAIN)
    public void onHwChanged(String evt) {
        if (EVT_HW_CHANGED.equals(evt)) reload();
    }

    /** v2.1.176：标题行加「⟳ 刷新」按钮（遥控可达，二维码左侧） */
    private void addRefreshButton() {
        // 布局头是 LinearLayout（studyTitle + 二维码列）——插在二维码列之前
        LinearLayout head = (LinearLayout) rows.getParent().getParent(); // 不用——直接找标题行
        android.view.ViewParent sv = rows.getParent();                 // ScrollView
        android.view.ViewParent ll = sv.getParent();                   // 根 LinearLayout
        LinearLayout root = ll instanceof LinearLayout ? (LinearLayout) ll : null;
        if (root == null || root.getChildCount() < 1) return;
        LinearLayout titleRow = root.getChildAt(0) instanceof LinearLayout
                ? (LinearLayout) root.getChildAt(0) : null;
        if (titleRow == null) return;
        refreshBtn = new TextView(this);
        refreshBtn.setText("⟳ 刷新");
        refreshBtn.setTextSize(14);
        refreshBtn.setTextColor(0xFF2EE6A8);
        refreshBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        refreshBtn.setBackgroundResource(R.drawable.shape_source_series_focus);
        refreshBtn.setFocusable(true);
        refreshBtn.setFocusableInTouchMode(false);
        refreshBtn.setOnClickListener(v -> {
            Toast.makeText(this, "已刷新", Toast.LENGTH_SHORT).show();
            reload();
        });
        // 插在二维码列（最后一个 child）之前
        titleRow.addView(refreshBtn, titleRow.getChildCount() > 1 ? titleRow.getChildCount() - 1 : titleRow.getChildCount());
    }

    private void reload() {
        // v2.1.176：normalize 内部做七天清理+置顶归位
        homework = StudyStore.get().listHomeworkDesc();
        buildList();
    }

    private void reloadQuiet() {
        try {
            JSONArray fresh = StudyStore.get().listHomeworkDesc();
            String a = homework == null ? "[]" : homework.toString();
            String b = fresh.toString();
            if (!a.equals(b)) {
                homework = fresh;
                buildList();
            }
        } catch (Throwable ignored) { }
    }

    /** v2.1.144：右上角二维码=家长后台地址，家长扫码直达登录页 */
    private void setQr() {
        ImageView qr = findViewById(R.id.studyQr);
        if (qr == null) return;
        android.graphics.Bitmap b = StudyQr.qr(StudyStore.get().panelUrl(), 220);
        if (b != null) qr.setImageBitmap(b);
    }

    private void buildList() {
        rows.removeAllViews();
        // v2.1.148（Phase 3 题库）：固定首行「今日答题」入口，做完一组题解锁观看时间
        TextView quizRow = new TextView(this);
        quizRow.setText("★  今日答题  ·  做完一组题解锁观看时间");
        quizRow.setTextSize(18);
        quizRow.setTextColor(0xFF2EE6A8);
        quizRow.setPadding(dp(14), dp(14), dp(14), dp(14));
        quizRow.setBackgroundResource(R.drawable.shape_source_series_focus);
        quizRow.setFocusable(true);
        quizRow.setFocusableInTouchMode(false);
        quizRow.setOnClickListener(v -> startActivity(new Intent(this, QuizActivity.class)));
        rows.addView(quizRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (homework == null || homework.length() == 0) {
            empty.setVisibility(View.VISIBLE);
            String addr = StudyStore.get().panelUrl();
            empty.setText("还没有推送的作业\n请家长用手机 / 电脑浏览器打开\n" + addr + "\n登录后推送作业（图片 / MP3 / 视频都支持）");
            quizRow.requestFocus();
            return;
        }
        empty.setVisibility(View.GONE);
        for (int i = 0; i < homework.length(); i++) {
            final JSONObject item = homework.optJSONObject(i);
            if (item == null) continue;
            final int index = i;
            final String kind = StudyStore.homeworkKind(item.optString("ext"));
            TextView row = new TextView(this);
            String date = item.optString("date", "");
            String title = item.optString("title", "");
            boolean pinned = item.optBoolean("pinned", false);
            String typeTag = kind.equals("audio") ? "♪ 音频" : kind.equals("video") ? "▶ 视频" : "🖼 图片";
            String label = (pinned ? "📌  " : "") + date + "  " + (title.isEmpty() ? "(无标题)" : title)
                    + "  " + typeTag;
            row.setText(label);
            row.setTextSize(16);
            row.setTextColor(pinned ? 0xFFFFD98A : 0xFFE6EEF5);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setBackgroundResource(R.drawable.shape_source_series_focus);
            row.setFocusable(true);
            row.setFocusableInTouchMode(false);
            row.setOnClickListener(v -> openItem(index));
            rows.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        View first = rows.getChildAt(0);
        if (first != null) first.requestFocus();
    }

    /** v2.1.176：按类型分流——图片→看图（上下缩放由看图页 v2.1.176 支持），
      * 音频/视频→HomeworkMediaActivity 播放 */
    private void openItem(int index) {
        JSONObject item = homework.optJSONObject(index);
        if (item == null) return;
        String kind = StudyStore.homeworkKind(item.optString("ext"));
        if (kind.equals("image")) {
            Intent it = new Intent(this, HomeworkImageViewerActivity.class);
            it.putExtra("list", homework.toString());
            it.putExtra("start", index);
            startActivity(it);
        } else {
            File f = StudyStore.get().homeworkFile(item.optString("id"), item.optString("ext"));
            if (!f.exists()) {
                Toast.makeText(this, "文件不存在（可能已过期清理）", Toast.LENGTH_SHORT).show();
                reload();
                return;
            }
            Intent it = new Intent(this, HomeworkMediaActivity.class);
            it.putExtra("path", f.getAbsolutePath());
            it.putExtra("title", item.optString("title", ""));
            it.putExtra("kind", kind);
            startActivity(it);
        }
    }

    private int dp(float v) { return AutoSizeUtils.dp2px(this, v); }
}
