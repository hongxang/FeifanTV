package com.github.tvbox.osc.api;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import com.github.tvbox.osc.bean.SourceBean;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.orhanobut.hawk.Hawk;

import java.lang.reflect.Type;
import java.util.HashSet;

/**
 * v2.1.128：影视频道加密源锁（移植自菲凡聚合 v10150 SiteLock，遥控器交互照 DuanjuGate 样板）。
 *
 * 需求（老洪）：聚合版上线的频道加密锁同步到非凡TV——桶上 locked:1 / 名称带 🧿❤ 前缀的源
 * 点进弹密码（默认 5822271 可自行修改），加密源永不成为默认源，上锁期间不参与搜索聚合。
 * 语义（与聚合版一致）：
 *  - 密码与短剧锁 DuanjuGate 共用存储（duanju_gate/pwd）——影视锁/短剧锁一处改密全局生效。
 *  - 解锁状态是进程内存态：本次启动输一次密码全局放行（切源/搜索共用同一标记）；
 *    进程被杀重启后清零，必须重新输密码。
 *  - 双重判定：名称 🧿/❤ 前缀（第一保险，上游改名丢前缀锁跟着丢属设计内）
 *    ‖ 桶下发锁源 api 集合（第二保险，桶同步时覆盖回写；桶版本没变时保持旧集合继续兜底）。
 *  - 拦截点：切源弹窗（首页徽章/设置页 llHomeApi）+ 搜索聚合执行过滤（SearchActivity.searchResult）
 *    + 默认源/自动选源守卫（ApiConfig.parseJson / SourceDiscover.pickFastestAvailable / appendDiscovered）。
 */
public final class SiteLock {

    private SiteLock() {
    }

    /** Hawk：桶下发锁源 api 集合（JSON 持久化） */
    private static final String KEY_APIS = "site_lock_apis";

    public static final String MARK_PRIVATE = "\uD83E\uDDFF"; // 🧿
    public static final String MARK_FAVORITE = "\u2764";       // ❤

    /** 进程内存解锁态（影视锁独立于短剧锁；进程重启自然清零） */
    private static volatile boolean unlocked = false;

    /** 锁源 api 集合进程内存缓存（Hawk 读 + Gson 解析一次；syncLockedApis 时刷新） */
    private static volatile HashSet<String> apisCache = null;

    public static boolean isUnlocked() {
        return unlocked;
    }

    public static void unlock() {
        unlocked = true;
    }

    /** 名称是否带加密前缀（🧿/❤；容忍 FE0F 变体选择符与首尾空白——桶/上游偶发带 FE0F） */
    public static boolean isMarked(String name) {
        if (name == null || name.isEmpty()) return false;
        String n = name.trim().replace("\uFE0F", "");
        return n.startsWith(MARK_PRIVATE) || n.startsWith(MARK_FAVORITE);
    }

    /** 桶下发的锁源 api 集合（Hawk 持久化；读取失败回落空集合=只剩名称前缀保险） */
    public static HashSet<String> getLockedApis() {
        HashSet<String> cached = apisCache;
        if (cached != null) return cached;
        HashSet<String> set = new HashSet<>();
        try {
            String json = Hawk.get(KEY_APIS, "[]");
            Type t = new TypeToken<HashSet<String>>() {
            }.getType();
            HashSet<String> parsed = new Gson().fromJson(json, t);
            if (parsed != null) set.addAll(parsed);
        } catch (Throwable ignored) {
        }
        apisCache = set;
        return set;
    }

    /** 桶同步后覆盖回写（apis 为空=桶无锁源，清空兜底；Hawk 失败静默——名称前缀保险仍在） */
    public static void syncLockedApis(java.util.Collection<String> apis) {
        try {
            HashSet<String> set = new HashSet<>();
            if (apis != null) {
                for (String a : apis) {
                    if (a != null && !a.trim().isEmpty()) set.add(a.trim());
                }
            }
            apisCache = set;
            Hawk.put(KEY_APIS, new Gson().toJson(set));
        } catch (Throwable ignored) {
        }
    }

    /** api 是否在桶锁源集合 */
    public static boolean isApiLocked(String api) {
        if (api == null || api.isEmpty()) return false;
        return getLockedApis().contains(api.trim());
    }

    /** 综合判定：名称前缀 ‖ api 集合 */
    public static boolean isLocked(String name, String api) {
        return isMarked(name) || isApiLocked(api);
    }

    public static boolean isLocked(SourceBean sb) {
        return sb != null && isLocked(sb.getName(), sb.getApi());
    }

    /** 进入守卫：已解锁直接回调；未解锁弹密码窗（通过 → unlock + onPass；取消 → 回列表）。 */
    public static void showUnlock(final Activity act, final Runnable onPass) {
        if (unlocked) {
            if (onPass != null) onPass.run();
            return;
        }
        showVerify(act, onPass);
    }

    /** 校验弹窗：密码输入 + 进入 / 修改密码 / 取消（照 DuanjuGate 样板，遥控器友好）。 */
    private static void showVerify(final Activity act, final Runnable onPass) {
        final EditText input = new EditText(act);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        // 不显示默认密码（v2.1.118 教训：上屏即泄密）
        input.setHint("请输入访问密码");
        int pad = (int) (16 * act.getResources().getDisplayMetrics().density + 0.5f);
        input.setPadding(pad, pad / 2, pad, 0);
        AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("\uD83D\uDD10 加密频道")
                .setMessage("该频道已设置访问密码\n本次启动输入一次即可，重启应用后需重新输入")
                .setView(input)
                .setPositiveButton("进入", null)
                .setNeutralButton("修改密码", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(d -> {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String in = input.getText().toString().trim();
                if (in.equals(DuanjuGate.password(act))) { // 密码与短剧锁共用，一处改密全局生效
                    unlocked = true;
                    dlg.dismiss();
                    if (onPass != null) onPass.run();
                } else {
                    Toast.makeText(act, "密码错误，请重试", Toast.LENGTH_SHORT).show();
                }
            });
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                dlg.dismiss();
                showChange(act, onPass);
            });
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> dlg.dismiss());
        });
        dlg.show();
        input.requestFocus();
    }

    /** 修改密码弹窗：验证当前密码 → 新密码两次一致 → 保存（保存后自动解锁继续进入）。 */
    private static void showChange(final Activity act, final Runnable onPass) {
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
                if (!oldP.equals(DuanjuGate.password(act))) {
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
                DuanjuGate.setPassword(act, np); // 影视锁/短剧锁共用密码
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
