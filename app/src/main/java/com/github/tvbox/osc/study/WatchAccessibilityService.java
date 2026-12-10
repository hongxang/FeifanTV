package com.github.tvbox.osc.study;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * v2.1.146（方案B）：无障碍前台识别。
 * 家长需开启本服务；未开启时 DeviceWatchService 降级使用情况访问→盲管。
 * v2.1.149：遥控语音键拦截（B 模式按键说话）。
 * v2.1.173（对齐题了个题 StudyOnTV 最新代码，chadyi/StudyOnTV 1878⭐ 三周 46 版实战）：
 *  - 事件驱动锁门：窗口切换事件瞬间通知 DeviceWatchService 重查（不等 1s tick），
 *    切 App 到锁门的逃逸窗口从最多 5s 压到亚秒；
 *  - 按键过滤按需开关：常开 FLAG_REQUEST_FILTER_KEY_EVENTS 会让全部按键走无障碍通路，
 *    厂商音量面板失效（题了个题 #162 海信实例），语音键模式开启时才动态打开；
 *  - 防卸载识别：读 packageinstaller 弹窗节点文本，出现"卸载+本应用名"时回 GLOBAL_ACTION_BACK
 *    自动取消（需 canRetrieveWindowContent，v2.1.173 已开）；
 *  - rootInActiveWindow 实时读前台：长驻 App 超 30 分钟不切窗时兜底，
 *    避免 TransientPrefs 缓存陈旧导致误判（题了个题 #93/#96 同款问题）；
 *  - 自身 Activity / 悬浮窗事件不算前台切换（防自己把自己记成"孩子在用的应用"）。
 * 参考 StudyOnTV（题了个题，个人家庭使用）机制重写，服务代码为本地实现。
 */
public class WatchAccessibilityService extends AccessibilityService {
    private static volatile String sForeground = null;
    private static volatile long sForegroundAt = 0L;
    private static volatile boolean sRunning = false;
    /** 缓存采信窗口：超时后 currentForeground 判陈旧（题了个题 STALE_MS 同义，30 分钟） */
    private static final long STALE_MS = 30L * 60 * 1000;

    public static String currentForeground() {
        String f = sForeground;
        if (f == null) return null;
        if (SystemClock.elapsedRealtime() - sForegroundAt > STALE_MS) return null;
        return f;
    }

    public static boolean isRunning() { return sRunning; }

    /** 系统设置层面判断本服务是否已被家长开启（跨进程准确；isRunning 仅在本进程内有效）。 */
    public static boolean isA11yEnabled(Context ctx) {
        try {
            String s = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return s != null && s.contains(ctx.getPackageName() + "/" + WatchAccessibilityService.class.getName());
        } catch (Throwable t) {
            return false;
        }
    }

    private static volatile WatchAccessibilityService sInstance;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sRunning = true;
        sInstance = this;
        // v2.1.173：按键过滤按需开——连接时按当前语音模式定一次（语音 B 模式常开拦截；
        // 关闭时保持 FLAG_REQUEST_FILTER_KEY_EVENTS 全关，保厂商音量面板）
        applyKeyFilter(VoicePrefs.keyEnabled());
    }

    /** v2.1.173：动态开关按键过滤（题了个题 #162 教训：常开砍废厂商音量条） */
    private void applyKeyFilter(boolean enable) {
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) return;
            int flag = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            int newFlags = enable ? (info.flags | flag) : (info.flags & ~flag);
            if (newFlags != info.flags) {
                info.flags = newFlags;
                setServiceInfo(info);
            }
        } catch (Throwable ignored) { }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();

        // v2.1.173：防卸载识别——packageinstaller 弹窗里出现"卸载 + 本应用名"→ 立即返回键取消
        if (pkg.contains("packageinstaller")) {
            if (isSelfUninstallPrompt(event)) {
                try {
                    StudyGuard.onPotentialTamper(this);
                    performGlobalAction(GLOBAL_ACTION_BACK);
                } catch (Throwable ignored) { }
                return;
            }
        }

        // v2.1.173：自家 Activity / 自己的浮层窗口不算"孩子在用的应用"
        if (pkg.equals(getPackageName())) {
            notifyWatch();
            return;
        }
        // 系统临时窗口（systemui/权限弹窗/输入法）不覆盖缓存
        if (StudyGuard.isTransient(pkg)) {
            notifyWatch();
            return;
        }
        sForeground = pkg;
        sForegroundAt = SystemClock.elapsedRealtime();
        bootBoost(pkg);
        notifyWatch();
    }

    // ---- v2.1.180（老洪：开机到非凡TV太慢——TCL桌面拉云视听跑完才轮到我们）----

    /** 开机抢跑标记：一次开机只抢一次 */
    private static volatile long sLastBootPullAt = 0L;

    /**
     * v2.1.180：开机窗口期（elapsedRealtime < 120s）内检测到第一个应用窗口
     * （桌面/云视听一出现）且「开机自动打开非凡TV」开启 → 立即拉起首页。
     * a11y 服务的系统绑定早于 BOOT_COMPLETED 广播，比 StudyBootReceiver 的
     * 延时拉起快得多（实测省 20~40s：不等桌面把云视听全流程跑完）。
     * 防循环：30s 防抖 + 自己的窗口不触发。
     */
    private void bootBoost(String pkg) {
        try {
            long now = SystemClock.elapsedRealtime();
            if (now > 120_000L) return;                       // 只在开机窗口期
            if (now - sLastBootPullAt < 30_000L) return;      // 防抖（一次开机只抢一次）
            if (!StudyStore.get().isBootLaunch()) return;     // 面板开关
            if (pkg.equals(getPackageName())) return;         // 自己的窗口不触发
            sLastBootPullAt = now;
            Intent it = new Intent();
            it.setClassName(getPackageName(), "com.github.tvbox.osc.ui.activity.HomeActivity");
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
            com.github.tvbox.osc.base.App.trace("开机抢跑：检测到 " + pkg + "，已拉起非凡TV");
        } catch (Throwable ignored) { }
    }

    /** 事件驱动：窗口切换瞬间让 DeviceWatchService 重查（不等秒 tick） */
    private void notifyWatch() {
        try {
            DeviceWatchService.onForegroundChanged(this);
        } catch (Throwable ignored) { }
    }

    /** v2.1.173：实时读当前活动窗口包名（长驻 App 无切窗事件时兜底）。
      * 滤掉输入法与非应用窗口；失败返回 null 由调用方走缓存。 */
    public static String activeWindowPackage(Context ctx) {
        WatchAccessibilityService svc = sInstance;
        if (svc == null) return null;
        try {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root == null) return null;
            String pkg = root.getPackageName() == null ? null : root.getPackageName().toString();
            try { root.recycle(); } catch (Throwable ignored) { }
            if (pkg == null || pkg.isEmpty()) return null;
            if (pkg.equals(ctx.getPackageName())) return null;
            if (StudyGuard.isTransient(pkg)) return null;
            return pkg;
        } catch (Throwable t) {
            return null;
        }
    }

    /** v2.1.173：卸载本应用弹窗识别（题了个题 isSelfUninstallPrompt 同义）——
      * 事件文本 + 根节点文本里有"卸载/uninstall"且提到本应用名/包名 */
    private boolean isSelfUninstallPrompt(AccessibilityEvent event) {
        try {
            List<String> texts = new ArrayList<>();
            if (event.getText() != null) {
                for (CharSequence cs : event.getText()) {
                    if (cs != null && cs.toString().trim().length() > 0) texts.add(cs.toString());
                }
            }
            String cls = event.getClassName() == null ? "" : event.getClassName().toString();
            // 节点文本补充（有界 BFS：最深 6 层、最多 32 节点，防深树阻塞回调）
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                collectNodeTexts(root, texts);
                try { root.recycle(); } catch (Throwable ignored) { }
            }
            String selfLabel = "非凡TV";
            boolean mentionsSelf = false;
            for (String t : texts) {
                if (t.contains(selfLabel) || t.contains(getPackageName())) { mentionsSelf = true; break; }
            }
            if (!mentionsSelf) return false;
            if (cls.contains("Uninstall") || cls.contains("Delete")) return true;
            for (String t : texts) {
                if (t.contains("卸载") || t.toLowerCase().contains("uninstall")) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 有界 BFS 收集节点文本（题了个题 collectNodeTexts 同义；API<34 需 recycle） */
    private static void collectNodeTexts(AccessibilityNodeInfo root, List<String> out) {
        ArrayDeque<Object[]> queue = new ArrayDeque<>();
        queue.add(new Object[]{root, 0});
        int visited = 0;
        final int MAX_NODES = 32, MAX_DEPTH = 6;
        while (!queue.isEmpty() && visited < MAX_NODES) {
            Object[] pair = queue.poll();
            AccessibilityNodeInfo node = (AccessibilityNodeInfo) pair[0];
            int depth = (Integer) pair[1];
            visited++;
            try {
                if (node.getText() != null && node.getText().toString().trim().length() > 0)
                    out.add(node.getText().toString());
                if (node.getContentDescription() != null && node.getContentDescription().toString().trim().length() > 0)
                    out.add(node.getContentDescription().toString());
                if (depth < MAX_DEPTH && visited < MAX_NODES) {
                    int count = node.getChildCount();
                    for (int i = 0; i < count; i++) {
                        if (visited + queue.size() >= MAX_NODES) break;
                        AccessibilityNodeInfo child = node.getChild(i);
                        if (child != null) queue.add(new Object[]{child, depth + 1});
                    }
                }
            } finally {
                try { node.recycle(); } catch (Throwable ignored) { }
            }
        }
        while (!queue.isEmpty()) {
            AccessibilityNodeInfo n = (AccessibilityNodeInfo) ((Object[]) queue.poll())[0];
            try { n.recycle(); } catch (Throwable ignored) { }
        }
    }

    /**
     * v2.1.149（B 模式）：语音键拦截。语音按键模式开启时才拦（读跨进程 prefs）；
     * 返回 true 吃掉按键不透传，并跨进程拉起主进程 VoiceService 会话。
     */
    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        try {
            if (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                    && VoicePrefs.keyEnabled()
                    && event.getKeyCode() == VoicePrefs.keyCode()) {
                VoiceService.requestTalk(this);
                return true;
            }
        } catch (Throwable ignored) { }
        return super.onKeyEvent(event);
    }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(Intent intent) {
        sRunning = false;
        sForeground = null;
        sInstance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        sForeground = null;
        sInstance = null;
        super.onDestroy();
    }
}
