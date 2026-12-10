package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.pm.PackageInfo;

/**
 * 取应用版本号（不依赖 BuildConfig，规避多 flavor 包名差异）。
 */
public class AppVersion {
    public static String versionName() {
        try {
            Context c = com.github.tvbox.osc.base.App.getInstance();
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName;
        } catch (Exception e) {
            return "unknown";
        }
    }
}