package com.github.tvbox.osc.util;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;

/**
 * 电视系统自带页面（系统设置/网络设置/信号源面板），逐品牌探测链，第一个应答的赢，
 * 标准 action 兜底。v2.1.120 halo-tv 移植：整体移植自 aerial-tv lite SystemIntents.kt（MIT），
 * 各行都在对应品牌电视上验证过（aerial 注）。
 *
 * 非凡TV targetSdk 28：免 Android 11 包可见性过滤，无需 <queries> 声明。
 */
public final class SystemIntents {

    /** 电视系统设置（小米/海尔/康佳/TCL/PPTV/极米 → ACTION_SETTINGS 兜底） */
    public static Intent settings(Context context) {
        return first(context,
                new Intent("com.xiaomi.mitv.settings.SETTINGS")
                        .setComponent(new ComponentName("com.xiaomi.mitv.settings",
                                "com.xiaomi.mitv.settings.entry.MainActivity")),
                new Intent(Intent.ACTION_MAIN)
                        .setComponent(new ComponentName("com.haier.tv.menusetting",
                                "com.haier.tv.menusetting.RootActivity")),
                new Intent(Intent.ACTION_MAIN)
                        .setComponent(new ComponentName("com.konka.tvsettings",
                                "com.konka.settingcenter.settings.view.MainSettingsActivity")),
                new Intent(Settings.ACTION_SETTINGS),
                new Intent(Intent.ACTION_MAIN)
                        .setComponent(new ComponentName("com.konka.systemsetting",
                                "com.konka.systemsetting.MainActivity")),
                new Intent(Intent.ACTION_MAIN)
                        .setComponent(new ComponentName("com.tcl.settings",
                                "com.tcl.settings.ui.MainActivity")),
                new Intent(Intent.ACTION_MAIN)
                        .setComponent(new ComponentName("com.pptv.setting",
                                "com.pptv.setting.root.SettingsActivity")),
                new Intent(Intent.ACTION_VIEW, Uri.parse("Settings://com.xgimi.misckey.main/mainPage")));
    }

    /** 系统网络设置（海信 OEM 网络类目/小米有线无线/Android TV/标准 Wi-Fi 兜底）。
     *  ethernet=true 走小米有线设置（大屏多有线）。 */
    public static Intent network(Context context, boolean ethernet) {
        List<Intent> list = new ArrayList<>();
        Intent hisense = hisenseNetworkSettingsIntent(context);
        if (hisense != null) list.add(hisense);
        if (ethernet) {
            list.add(new Intent("com.xiaomi.mitv.settings.ETHERNET_SETTINGS")
                    .setPackage("com.xiaomi.mitv.settings"));
        }
        list.add(new Intent("com.xiaomi.mitv.settings.WIFI_SETTINGS")
                .setComponent(new ComponentName("com.xiaomi.mitv.settings",
                        "com.xiaomi.mitv.settings.wifi.MitvWifiActivity")));
        list.add(new Intent(Intent.ACTION_MAIN)
                .setComponent(new ComponentName("com.android.tv.settings",
                        "com.android.tv.settings.connectivity.NetworkActivity")));
        list.add(new Intent(Settings.ACTION_WIFI_SETTINGS));
        list.add(new Intent("com.pptv.intent.action.WIFI_ACTIVITY")
                .setComponent(new ComponentName("com.pptv.setting",
                        "com.pptv.setting.wifi.WifiWorkActivity")));
        list.add(new Intent(Settings.ACTION_SETTINGS));
        list.add(new Intent(Intent.ACTION_MAIN)
                .setComponent(new ComponentName("com.tcl.settings",
                        "com.tcl.settings.ui.MainActivity")));
        return first(context, list.toArray(new Intent[0]));
    }

    /** 海信的网络设置页是 OEM 网络类目（非直连 Wi-Fi 列表），resolve 校验 exported+enabled。 */
    private static Intent hisenseNetworkSettingsIntent(Context context) {
        Intent intent = new Intent("android.settings.NETWORK_SETTINGS")
                .setComponent(new ComponentName("com.android.tv.settings",
                        "com.hisense.systemsettings.MainActivity"));
        try {
            ResolveInfo info = context.getPackageManager().resolveActivity(intent, 0);
            if (info != null && info.activityInfo != null && info.activityInfo.exported
                    && info.activityInfo.enabled && info.activityInfo.applicationInfo.enabled) {
                return intent;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 电视自己的信号源面板（Android 没列信号源的那些机器全靠各家私有入口）：
     * 海信服务 → TCL 面板 → 酷开弹窗（含 C10 AI 挑选器）→ 创维广播 → 乐伏 app。
     * 都没有返回 false（调用方 toast 提示）。
     */
    public static boolean openInputPicker(Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            Intent hisense = new Intent("com.hisense.tv.start_inputs")
                    .setComponent(new ComponentName("com.hisense.tv.inputs",
                            "com.hisense.tv.InputsUIService"));
            if (pm.resolveService(hisense, 0) != null) {
                try {
                    if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(hisense);
                    else context.startService(hisense);
                    return true;
                } catch (Throwable ignored) {
                }
            }
            Intent tcl;
            if (pm.hasSystemFeature("com.tcl.software.systemui_custom_tv_source")) {
                tcl = new Intent("com.tcl.tvstatusbar.action.SHOW_WINDOW")
                        .setPackage("com.android.systemui")
                        .putExtra("TvStatusBar_Type", "Source")
                        .putExtra("TvStatusBar_StartFrom", "input");
            } else {
                tcl = new Intent("com.tcl.insrc.SHOW_WINDOW").setPackage("com.tcl.settings");
            }
            try {
                if (pm.resolveService(tcl, 0) != null && context.startService(tcl) != null) return true;
            } catch (Throwable ignored) {
            }
            Intent coocaa = new Intent("coocaa.intent.action.SOURCE_DIALOG")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                if (pm.resolveActivity(coocaa, 0) != null) {
                    context.startActivity(coocaa);
                    return true;
                }
            } catch (Throwable ignored) {
            }
            // 酷开 C10 的 AI 桌面挑选器，和更老的 SkyMovie 广播
            Intent aigc = new Intent("coocaa.intent.aigc.home.tvsource")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                if (pm.resolveActivity(aigc, 0) != null) {
                    context.startActivity(aigc);
                    return true;
                }
            } catch (Throwable ignored) {
            }
            Intent skyMovie = new Intent("com.coocaa.action.SOURCE")
                    .setComponent(new ComponentName("com.tianci.movieplatform",
                            "com.ccos.cooui.homepage.receiver.LaunchSourceReceiver"));
            try {
                List<ResolveInfo> ris = pm.queryBroadcastReceivers(skyMovie, 0);
                if (ris != null) {
                    for (ResolveInfo ri : ris) {
                        if (ri.activityInfo != null && ri.activityInfo.exported) {
                            context.sendBroadcast(skyMovie);
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // 乐伏 eUI 的信号源 app（回到最后用的信号源）
            ComponentName letv = new ComponentName("com.stv.signalsourcemanager",
                    "com.stv.signalsourcemanager.MainActivity");
            try {
                ActivityInfo ai = pm.getActivityInfo(letv, 0);
                if (ai != null && ai.exported) {
                    context.startActivity(new Intent(Intent.ACTION_MAIN).setComponent(letv)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return true;
                }
            } catch (Throwable ignored) {
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    // ═══════════ 小米设置弹层（小米设置 activity 在非小米桌面上一打开就关，aerial issue #834）═══════════

    private static final String XIAOMI_SETTINGS = "com.xiaomi.mitv.settings";
    private static volatile long settingsOpenedAt = 0L;

    /** 打开设置时调：记下是不是小米自己的设置（供回前台时判断"秒退"）。 */
    public static void noteSettingsOpened(Intent intent) {
        String pkg = intent != null && intent.getComponent() != null
                ? intent.getComponent().getPackageName() : null;
        settingsOpenedAt = XIAOMI_SETTINGS.equals(pkg) ? SystemClock.uptimeMillis() : 0L;
    }

    /** 回前台时问一次：刚开的小米设置是不是秒退了（800ms 内回来才算）。 */
    public static boolean settingsBounced(Context context) {
        long at = settingsOpenedAt;
        settingsOpenedAt = 0L;
        if (at == 0L || SystemClock.uptimeMillis() - at > 800L) return false;
        try {
            Intent popup = new Intent("com.xiaomi.intent.action.show.globalsetting")
                    .setPackage(XIAOMI_SETTINGS);
            List<ResolveInfo> ris = context.getPackageManager().queryBroadcastReceivers(popup, 0);
            if (ris != null) {
                for (ResolveInfo ri : ris) {
                    if (ri.activityInfo != null && ri.activityInfo.exported) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 弹小米的全局设置浮层（settingsBounced() 为 true 时调）。 */
    public static void showXiaomiSettingsPopup(Context context) {
        try {
            context.sendBroadcast(new Intent("com.xiaomi.intent.action.show.globalsetting")
                    .setPackage(XIAOMI_SETTINGS));
        } catch (Throwable ignored) {
        }
    }

    /** 不是 Intent.resolveActivity：那个对显式 component 不检查直接返回。 */
    private static Intent first(Context context, Intent... intents) {
        PackageManager pm = context.getPackageManager();
        for (Intent i : intents) {
            try {
                if (pm.resolveActivity(i, 0) != null) return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            } catch (Throwable ignored) {
            }
        }
        return intents[intents.length - 1].addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private SystemIntents() {
    }
}
