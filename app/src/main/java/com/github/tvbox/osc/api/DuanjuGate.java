package com.github.tvbox.osc.api;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

/**
 * v2.1.117：短剧受保护源（黄豆/剧果）访问密码闸门。
 *
 * 需求（老洪）：短剧中的黄豆和剧果加密码设置，默认密码 5822271，点进后可在弹窗自行修改。
 * 语义：
 *  - 密码持久化于 SharedPreferences（用户修改后保留）；默认 5822271。
 *  - 解锁状态是进程内存态：应用启动后输入一次密码即全局放行（Home 切源 / 详情页 / 播放页
 *    共用同一标记）；应用进程被杀重启后解锁态清零，必须重新输入密码。
 *  - 拦截点：DuanjuHomeActivity 切换源 / DuanjuDetailActivity / DuanjuPlayActivity 进入时。
 *  - 32 位包 availableSources 只有红果，天然不涉及本闸门。
 */
public final class DuanjuGate {

    private DuanjuGate() {
    }

    private static final String PREFS = "duanju_gate";
    private static final String KEY_PWD = "pwd";
    public static final String DEFAULT_PWD = "5822271";

    /** 受保护源：黄豆（huangdou）、剧果（huangju） */
    public static boolean isProtected(String source) {
        return "huangdou".equals(source) || "huangju".equals(source);
    }

    /** 进程内存解锁态（本类 static，应用进程存活期间保持；进程重启自然清零） */
    private static volatile boolean unlocked = false;

    public static boolean unlocked() {
        return unlocked;
    }

    /** 当前密码：SharedPreferences 持久化，未设置/异常回落默认密码 */
    public static String password(Context ctx) {
        try {
            String p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_PWD, "");
            return TextUtils.isEmpty(p) ? DEFAULT_PWD : p;
        } catch (Throwable t) {
            return DEFAULT_PWD;
        }
    }

    public static void setPassword(Context ctx, String pwd) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_PWD, pwd).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 进入守卫：已解锁直接回调；未解锁弹校验窗（验证通过 → unlocked + onPass；取消 → onCancel）。 */
    public static void showUnlock(final Activity act, final Runnable onPass, final Runnable onCancel) {
        if (unlocked) {
            if (onPass != null) onPass.run();
            return;
        }
        showVerify(act, onPass, onCancel);
    }

    /** 校验弹窗：密码输入 + 进入 / 修改密码 / 取消。 */
    private static void showVerify(final Activity act, final Runnable onPass, final Runnable onCancel) {
        final EditText input = new EditText(act);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        // v2.1.118：hint 不再显示默认密码（上屏即泄密，密码锁形同虚设）
        input.setHint("请输入访问密码");
        int pad = (int) (16 * act.getResources().getDisplayMetrics().density + 0.5f);
        input.setPadding(pad, pad / 2, pad, 0);
        AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("🔐 访问密码")
                .setMessage("「黄豆 / 剧果」已设置访问密码\n本次启动输入一次即可，重启应用后需重新输入")
                .setView(input)
                .setPositiveButton("进入", null)
                .setNeutralButton("修改密码", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(d -> {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String in = input.getText().toString().trim();
                if (in.equals(password(act))) {
                    unlocked = true;
                    dlg.dismiss();
                    if (onPass != null) onPass.run();
                } else {
                    Toast.makeText(act, "密码错误，请重试", Toast.LENGTH_SHORT).show();
                }
            });
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                dlg.dismiss();
                showChange(act, onPass, onCancel);
            });
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
                dlg.dismiss();
                if (onCancel != null) onCancel.run();
            });
        });
        dlg.show();
        input.requestFocus();
    }

    /** 修改密码弹窗：验证当前密码 → 新密码两次一致 → 保存（保存后自动解锁并继续进入）。 */
    private static void showChange(final Activity act, final Runnable onPass, final Runnable onCancel) {
        int pad = (int) (16 * act.getResources().getDisplayMetrics().density + 0.5f);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        final EditText oldInput = new EditText(act);
        oldInput.setSingleLine(true);
        oldInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        oldInput.setHint("当前密码");
        final EditText newInput = new EditText(act);
        newInput.setSingleLine(true);
        newInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        newInput.setHint("新密码");
        final EditText cfInput = new EditText(act);
        cfInput.setSingleLine(true);
        cfInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        cfInput.setHint("确认新密码");
        box.addView(oldInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(newInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(cfInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("修改访问密码")
                .setView(box)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(d -> {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String oldP = oldInput.getText().toString().trim();
                String np = newInput.getText().toString().trim();
                String cf = cfInput.getText().toString().trim();
                if (!oldP.equals(password(act))) {
                    Toast.makeText(act, "当前密码不正确", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (np.isEmpty()) {
                    Toast.makeText(act, "新密码不能为空", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (!np.equals(cf)) {
                    Toast.makeText(act, "两次输入不一致", Toast.LENGTH_SHORT).show();
                    return;
                }
                setPassword(act, np);
                unlocked = true;
                dlg.dismiss();
                Toast.makeText(act, "密码已修改，下次进入请用新密码", Toast.LENGTH_SHORT).show();
                if (onPass != null) onPass.run();
            });
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> dlg.dismiss());
        });
        dlg.show();
        oldInput.requestFocus();
    }
}