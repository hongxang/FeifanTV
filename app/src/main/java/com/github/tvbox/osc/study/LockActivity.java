package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.TextView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.event.RefreshEvent;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/**
 * v2.1.146：全屏锁页（挂 :watch 进程，主进程与整机守护都能拉起）。
 * - 拦截返回键，防止孩子直接退出；
 * - 锁态下由 TimeKeeper（应用内）/ DeviceWatchService（整机）按 5 秒节流重新顶到最前；
 * - 每秒轮询共享锁态（跨进程 EventBus 不可用）：家长后台解锁后本页 1 秒内自动关闭；
 * - 门开→抢音频焦点+静音 STREAM_MUSIC 兜底（其它 App 视频声音必须停），门关→恢复音量。
 */
public class LockActivity extends BaseActivity {
    /** v2.1.173：门可见标记（跨进程静态由本 Activity 自身进程维护；DeviceWatchService
      * 在同一 :watch 进程读它判断"门真的弹出来了"，静音由可见门背书） */
    private static volatile boolean sResumed = false;

    /** v2.1.173：门是否真正在前台可见（onResume~onPause 窗口内） */
    public static boolean isGateVisible() { return sResumed; }

    private TextView sub;
    private TextView addr;
    private Button quizBtn;
    private final Handler poll = new Handler(Looper.getMainLooper());
    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            try {
                if (!StudyTime.locked()) { finish(); return; }
            } catch (Throwable ignored) { }
            poll.postDelayed(this, 1000L);
        }
    };
    private boolean audioTaken = false;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_lock;
    }

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        sub = findViewById(R.id.lockSub);
        addr = findViewById(R.id.lockAddr);
        addr.setText("家长后台：请家长在手机 / 电脑浏览器打开\n" + StudyStore.get().panelUrl() + "\n登录后解锁或赠送时间");
        // v2.1.148（Phase 3 题库）：答题解锁入口，默认焦点——孩子直接按 OK 即可开始答题
        quizBtn = findViewById(R.id.lockQuiz);
        if (quizBtn != null) {
            quizBtn.setOnClickListener(v -> startActivity(new Intent(this, QuizActivity.class)));
            quizBtn.post(new Runnable() { @Override public void run() { quizBtn.requestFocus(); } });
        }
        if (!StudyTime.locked()) finish();
        // 轮询解锁（跨进程）：家长面板解锁后 1 秒内自动关页
        poll.postDelayed(pollTask, 1000L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        sResumed = true;
        takeAudio();
    }

    @Override
    protected void onPause() {
        sResumed = false;
        releaseAudio();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        poll.removeCallbacks(pollTask);
        releaseAudio();
        EventBus.getDefault().unregister(this);
        super.onDestroy();
    }

    /** 门开：抢音频焦点（多数播放器自暂停）+ 静音兜底（StudyOnTV 同款：静音必须由可见的门背书） */
    private void takeAudio() {
        if (audioTaken) return;
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            am.setStreamMute(AudioManager.STREAM_MUSIC, true);
            audioTaken = true;
        } catch (Throwable ignored) { }
    }

    /** 门关：恢复音量、放手焦点 */
    private void releaseAudio() {
        if (!audioTaken) return;
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.setStreamMute(AudioManager.STREAM_MUSIC, false);
                am.abandonAudioFocus(null);
            }
        } catch (Throwable ignored) { }
        audioTaken = false;
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onLock(RefreshEvent event) {
        if (event.type != RefreshEvent.TYPE_STUDY_LOCK_CHANGED) return;
        Object s = event.obj;
        if ("unlocked".equals(s) || "disabled".equals(s)) {
            finish();
        } else if ("locked".equals(s)) {
            if (sub != null) sub.setText("先完成学习任务，或请家长解锁");
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            return true; // 锁定期间禁止返回
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        // 锁定期间忽略返回
    }
}