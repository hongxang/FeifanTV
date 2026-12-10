package com.github.tvbox.osc.study;

import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;

import org.json.JSONArray;

import java.util.HashSet;
import java.util.List;
import java.util.Random;

/**
 * v2.1.148（Phase 3 题库）：电视答题页（挂 :watch 进程，锁页/学习频道可进）。
 * 玩法参考 StudyOnTV（题了个题，仅限个人家庭使用）的「按组闯关」，代码为本地重写：
 * - 每组 groupSize 题、答对比例 ≥ passRate% 过关，过关解锁 unlockMin 分钟（TimeKeeper.unlock）；
 * - 每题答完显示对错+正确答案+解析，按「继续」走下一题；
 * - 遥控方向键选题、数字键 1-4 快捷选；答题期间抑制锁页顶门（QuizPrefs 时间戳）；
 * - 答题不扣观看时间（锁态下 TimeKeeper/DeviceWatch 均不计）。
 */
public class QuizActivity extends BaseActivity {
    private static final int ST_QUESTION = 0;
    private static final int ST_FEEDBACK = 1;
    private static final int ST_DONE = 2;

    private TextView progress, question, result, tip, doneTxt, doneSub;
    private LinearLayout options, panel, done;
    private Button[] opts;
    private Button cont, retry, exit;

    private final Random random = new Random();
    private final HashSet<String> usedKeys = new HashSet<>();
    private List<QuizBank.Item> group;
    private int idx, correctCount;
    private int state = ST_QUESTION;
    private int picked = -1;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_quiz;
    }

    @Override
    protected void init() {
        // v2.1.191：touchActive 提前到 init 首行（原在 onResume）——onCreate 构建
        // 题面几百 ms 里 DeviceWatchService.tick 可能先跑并弹门盖页（老洪实案：
        // 点答题 1 秒又被锁）；锁门与答题页同在 :watch 进程，写入同 SP 实例
        // 立即可见，竞窗归零。
        QuizPrefs.touchActive();
        progress = findViewById(R.id.quizProgress);
        question = findViewById(R.id.quizQuestion);
        result = findViewById(R.id.quizResult);
        tip = findViewById(R.id.quizTip);
        options = findViewById(R.id.quizOptions);
        panel = findViewById(R.id.quizPanel);
        done = findViewById(R.id.quizDone);
        doneTxt = findViewById(R.id.quizDoneTxt);
        doneSub = findViewById(R.id.quizDoneSub);
        cont = findViewById(R.id.quizContinue);
        retry = findViewById(R.id.quizRetry);
        exit = findViewById(R.id.quizExit);
        opts = new Button[]{findViewById(R.id.quizOpt1), findViewById(R.id.quizOpt2),
                findViewById(R.id.quizOpt3), findViewById(R.id.quizOpt4)};
        for (int i = 0; i < opts.length; i++) {
            final int at = i;
            opts[i].setOnClickListener(v -> pick(at));
        }
        cont.setOnClickListener(v -> next());
        retry.setOnClickListener(v -> startGroup());
        exit.setOnClickListener(v -> finish());
        startGroup();
    }

    @Override
    protected void onResume() {
        super.onResume();
        QuizPrefs.touchActive();
    }

    @Override
    protected void onPause() {
        // v2.1.191：仅用户主动退出（isFinishing）才清豁免——被锁门盖住
        // 时不清，防豁免自杀（旧版 onResume 写完立刻被盖再被清，
        // 下秒锁门循环续锁成死循环）；中间态靠 5 分钟窗口自然过期兑底。
        if (isFinishing()) QuizPrefs.clearActive();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) QuizPrefs.clearActive();
        super.onDestroy();
    }

    // ---- 组流程 ----
    private void startGroup() {
        QuizPrefs.touchActive();
        JSONArray custom = QuizStore.get().list();
        int size = Math.max(3, QuizPrefs.groupSize());
        group = QuizBank.buildGroup(size, custom, random, usedKeys);
        idx = 0;
        correctCount = 0;
        done.setVisibility(View.GONE);
        showQuestion();
    }

    private void showQuestion() {
        if (group == null || idx >= group.size()) { showDone(); return; }
        state = ST_QUESTION;
        picked = -1;
        QuizPrefs.touchActive();
        QuizBank.Item it = group.get(idx);
        progress.setText("第 " + (idx + 1) + " / " + group.size() + " 题　·　已答对 " + correctCount + "　·　答对 " + passNeed() + " 题过关");
        question.setText(it.q);
        panel.setVisibility(View.GONE);
        for (int i = 0; i < 4; i++) {
            if (i < it.opts.length) {
                opts[i].setVisibility(View.VISIBLE);
                opts[i].setText("①②③④".charAt(i) + "  " + it.opts[i]);
                opts[i].setTextColor(0xFFEAF4FF);
                opts[i].setFocusable(true);
            } else {
                opts[i].setVisibility(View.GONE);
            }
        }
        options.setVisibility(View.VISIBLE);
        opts[0].post(new Runnable() { @Override public void run() { opts[0].requestFocus(); } });
    }

    /** 过关题数：按实际组题数算（防止生成器异常导致组残缺时变成无解局） */
    private int passNeed() {
        int n = group == null ? 0 : group.size();
        int need = (int) Math.ceil(n * QuizPrefs.passRate() / 100.0);
        return Math.max(1, Math.min(need, n));
    }

    private void pick(int at) {
        if (state != ST_QUESTION || group == null || idx >= group.size()) return;
        QuizBank.Item it = group.get(idx);
        if (at >= it.opts.length) return;
        picked = at;
        boolean right = at == it.correct;
        if (right) correctCount++;
        state = ST_FEEDBACK;
        QuizPrefs.touchActive();

        // 选项着色：正确绿、误选红
        for (int i = 0; i < it.opts.length; i++) {
            opts[i].setTextColor(i == it.correct ? 0xFF2EE6A8 : (i == at ? 0xFFFF7B72 : 0xFF7F95A8));
            opts[i].setFocusable(false);
        }
        result.setText(right ? "✓ 答对了！" : "✗ 答错了");
        result.setTextColor(right ? 0xFF2EE6A8 : 0xFFFF7B72);
        if (!right) {
            result.setText("✗ 答错了，正确答案：" + it.opts[it.correct]);
        }
        tip.setText(it.tip == null || it.tip.isEmpty() ? "" : it.tip);
        tip.setVisibility(it.tip == null || it.tip.isEmpty() ? View.GONE : View.VISIBLE);
        panel.setVisibility(View.VISIBLE);
        cont.post(new Runnable() { @Override public void run() { cont.requestFocus(); } });
    }

    private void next() {
        if (state != ST_FEEDBACK) return;
        idx++;
        if (idx >= group.size()) showDone();
        else showQuestion();
    }

    private void showDone() {
        state = ST_DONE;
        QuizPrefs.touchActive();
        options.setVisibility(View.GONE);
        panel.setVisibility(View.GONE);
        done.setVisibility(View.VISIBLE);
        int pass = passNeed();
        boolean win = correctCount >= pass;
        if (win) {
            int min = QuizPrefs.unlockMin();
            TimeKeeper.get().unlock(min);
            doneTxt.setText("太棒了！");
            doneTxt.setTextColor(0xFF2EE6A8);
            doneSub.setText("答对 " + correctCount + " / " + group.size() + " 题\n已解锁 " + min + " 分钟观看时间");
            retry.setText("再来一组");
        } else {
            doneTxt.setText("差一点点！");
            doneTxt.setTextColor(0xFFF2B45C);
            doneSub.setText("答对 " + correctCount + " / " + group.size() + " 题（需答对 " + pass + " 题）\n再来一组就能过关啦");
            retry.setText("再来一组");
        }
        retry.setVisibility(View.VISIBLE);
        retry.post(new Runnable() { @Override public void run() { retry.requestFocus(); } });
    }

    // ---- 遥控按键 ----
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        QuizPrefs.touchActive();
        if (state == ST_QUESTION) {
            if (keyCode >= KeyEvent.KEYCODE_1 && keyCode <= KeyEvent.KEYCODE_4) {
                pick(keyCode - KeyEvent.KEYCODE_1);
                return true;
            }
        } else if (state == ST_FEEDBACK) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_SPACE) {
                next();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }
}
