package com.github.tvbox.osc.study;

import android.view.KeyEvent;
import android.widget.ImageView;
import android.widget.TextView;

import com.bumptech.glide.Glide;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * v2.1.142：作业全屏看图。
 * v2.1.176（老洪）：左右键切图，上下键缩放（放大/缩小步进 1.25x，0.5~8x 夹取，
 * 切图重置）；替代旧"上下也切图"（与缩放需求冲突，切图只留左右）。
 */
public class HomeworkImageViewerActivity extends BaseActivity {
    private ImageView image;
    private TextView caption;
    private JSONArray list;
    private int index;
    private float scale = 1f;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_homework_viewer;
    }

    @Override
    protected void init() {
        image = findViewById(R.id.hwImage);
        caption = findViewById(R.id.hwCaption);
        String raw = getIntent().getStringExtra("list");
        index = getIntent().getIntExtra("start", 0);
        try {
            list = raw == null ? new JSONArray() : new JSONArray(raw);
        } catch (Exception e) {
            list = new JSONArray();
        }
        show(index);
    }

    @Override
    protected void onResume() {
        super.onResume();
        LearnPrefs.touchActive();   // v2.1.191：学习活跃标记（看图作业）
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) LearnPrefs.clearActive();
        super.onDestroy();
    }

    private void show(int i) {
        if (list == null || list.length() == 0) {
            finish();
            return;
        }
        i = ((i % list.length()) + list.length()) % list.length();
        index = i;
        JSONObject item = list.optJSONObject(i);
        if (item == null) return;
        String id = item.optString("id");
        String ext = item.optString("ext");
        File f = StudyStore.get().homeworkFile(id, ext);
        scale = 1f;
        image.setScaleX(1f);
        image.setScaleY(1f);
        Glide.with(this).load(f).into(image);
        String date = item.optString("date", "");
        String title = item.optString("title", "");
        boolean pinned = item.optBoolean("pinned", false);
        caption.setText((i + 1) + "/" + list.length() + "  " + date + "  "
                + (title.isEmpty() ? "(无标题)" : title) + (pinned ? "  📌" : "")
                + "   ←→ 换图  ↑↓ 缩放");
        caption.setVisibility(TextView.VISIBLE);
    }

    private void zoom(float factor) {
        scale = Math.max(0.5f, Math.min(8f, scale * factor));
        image.setScaleX(scale);
        image.setScaleY(scale);
        caption.setText(((int) (scale * 100)) + "%  ↑放大 ↓缩小 ←→ 换图");
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (event.getRepeatCount() == 0) show(index - 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (event.getRepeatCount() == 0) show(index + 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                zoom(1.25f);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                zoom(0.8f);
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public void onBackPressed() {
        super.onBackPressed();
        finish();
    }
}
