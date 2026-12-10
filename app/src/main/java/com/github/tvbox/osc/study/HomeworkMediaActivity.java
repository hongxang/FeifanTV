package com.github.tvbox.osc.study;

import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;

import java.io.File;

/**
 * v2.1.176（老洪：学琴 mp3/视频作业）：多媒体作业播放页。
 * v2.1.178（老洪实案：音频黑屏下系统 MediaController 看不到/唤不出）：
 * 自绘常驻底部状态条（进度+时间+暂停态），不再用系统 MediaController——
 * 纯音频画面全黑没有可点区域，方向键又被 VideoView 消费，系统控制器在
 * 部分 ROM 上根本唤不出来。自绘条常驻显示，每 500ms 走表。
 * 键位：OK=暂停/继续；左右=±10s 快进退（音频也有明确反馈）；上下=音量。
 */
public class HomeworkMediaActivity extends BaseActivity {
    private VideoView video;
    private TextView caption;
    private SeekBar seek;
    private TextView status;   // 时间/暂停状态
    private boolean seekingUi = false;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                if (video != null && !seekingUi) {
                    int pos = video.getCurrentPosition();
                    int dur = video.getDuration();
                    if (dur > 0) seek.setProgress(pos * 100 / dur);
                    status.setText(fmt(pos) + " / " + fmt(dur)
                            + (video.isPlaying() ? "" : "  ‖ 暂停(OK继续)"));
                }
            } catch (Throwable ignored) { }
            ui.postDelayed(this, 500);
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_homework_media;
    }

    @Override
    protected void init() {
        video = findViewById(R.id.hwMedia);
        caption = findViewById(R.id.hwMediaCaption);
        seek = findViewById(R.id.hwMediaSeek);
        status = findViewById(R.id.hwMediaStatus);
        String path = getIntent().getStringExtra("path");
        String title = getIntent().getStringExtra("title");
        String kind = getIntent().getStringExtra("kind");
        if (path == null || !new File(path).exists()) {
            Toast.makeText(this, "文件不存在", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (caption != null) {
            caption.setText((kind != null && kind.equals("video") ? "▶  " : "♪  ")
                    + (title == null || title.isEmpty() ? "播放中" : title)
                    + "   OK 暂停/继续 · ←→ 快退快进10秒");
        }
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { }
            @Override public void onStartTrackingTouch(SeekBar sb) { seekingUi = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                seekingUi = false;
                try {
                    int dur = video.getDuration();
                    if (dur > 0) video.seekTo(sb.getProgress() * dur / 100);
                } catch (Throwable ignored) { }
            }
        });
        try {
            video.setVideoPath(path);
            video.requestFocus();
            video.start();
            ui.postDelayed(tick, 500);
        } catch (Throwable t) {
            Toast.makeText(this, "播放失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        try {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                if (video.isPlaying()) video.pause(); else video.start();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                video.seekTo(Math.min(video.getDuration(), video.getCurrentPosition() + 10000));
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                video.seekTo(Math.max(0, video.getCurrentPosition() - 10000));
                return true;
            }
        } catch (Throwable ignored) { }
        return super.onKeyDown(keyCode, event);
    }

    private static String fmt(int ms) {
        int s = ms / 1000;
        return String.format(java.util.Locale.CHINA, "%02d:%02d", s / 60, s % 60);
    }

    @Override
    protected void onResume() {
        super.onResume();
        LearnPrefs.touchActive();   // v2.1.191：学习活跃标记（看作业也属学习）
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(tick);
        if (isFinishing()) LearnPrefs.clearActive();
        if (video != null) {
            try { video.stopPlayback(); } catch (Throwable ignored) { }
        }
        super.onDestroy();
    }
}
