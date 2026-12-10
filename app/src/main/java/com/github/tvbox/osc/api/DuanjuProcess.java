package com.github.tvbox.osc.api;

// v2.1.131：照抄菲凡聚合 DuanjuProcess（:hongguo 独立进程判定）。
// 红果频道三页挂 android:process=":hongguo" → 进程内 isHongguo()=true，
// DuanjuCore 门禁装官方核 core1（判定逻辑与聚合逐字节一致，代码零改动）。

import android.app.Application;
import android.os.Build;

import java.io.RandomAccessFile;

/**
 * v10148 红果短剧独立进程（:hongguo）判定工具（minSdk 21 兼容）。
 *
 * 红果频道三件套（HongguoHome/Detail/PlayActivity）挂 android:process=":hongguo"：
 * 官方核 core1 仅本进程可装（DuanjuCore.init 门禁），主进程只装全源旧核 core2——
 * 双 Go runtime 物理隔离，根治 v10146 同进程双核符号互扰闪退。
 *
 * 判据：进程名以 ":hongguo" 结尾（形如 com.laohong.novel.release:hongguo）。
 * API 28+ 用 Application.getProcessName()；低版本读 /proc/self/cmdline（首段 NUL
 * 前即进程名），结果静态缓存。零上下文依赖（App.onCreate 早退先于此判定）。
 */
public final class DuanjuProcess {

    private DuanjuProcess() {
    }

    private static volatile String sName;

    /** 当前进程是否为红果短剧独立进程（:hongguo）。 */
    public static boolean isHongguo() {
        String name = processName();
        return name != null && name.endsWith(":hongguo");
    }

    /** v2.1.146：当前进程是否为整机守护独立进程（:watch）。 */
    public static boolean isWatch() {
        String name = processName();
        return name != null && name.endsWith(":watch");
    }

    private static String processName() {
        if (sName != null) return sName;
        String name = null;
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                name = Application.getProcessName();
            } catch (Throwable ignored) {
            }
        }
        if (name == null || name.isEmpty()) name = readCmdline();
        sName = name;
        return name;
    }

    /** /proc/self/cmdline 首段（NUL 前）= 进程名，全版本可靠。 */
    private static String readCmdline() {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile("/proc/self/cmdline", "r");
            byte[] buf = new byte[512];
            int n = raf.read(buf);
            if (n > 0) {
                int end = 0;
                while (end < n && buf[end] != 0) end++;
                return new String(buf, 0, end, "UTF-8");
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (raf != null) raf.close();
            } catch (Throwable ignored) {
            }
        }
        return "";
    }
}
