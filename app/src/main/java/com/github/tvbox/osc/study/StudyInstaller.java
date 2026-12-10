package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * v2.1.142：传输频道一键装 APK。
 * 优先走 PackageInstaller 会话（API 21+ 自带结果回调），失败退系统安装器 ACTION_VIEW+FileProvider。
 * 思路参考 StudyOnTV 的 ApkInstaller（仅限个人家庭使用），代码为本地重写。
 */
public class StudyInstaller {

    public static void install(Context ctx, File file, String displayName) {
        if (file == null || !file.exists()) {
            toast(ctx, "安装包不存在");
            return;
        }
        if (!canInstall(ctx)) {
            toast(ctx, "系统未允许本应用安装未知应用，请到系统设置开启");
            return;
        }
        if (installSession(ctx, file)) return;
        fallbackToView(ctx, file);
    }

    private static boolean canInstall(Context ctx) {
        try {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.getPackageManager().canRequestPackageInstalls();
        } catch (Exception e) {
            return true;
        }
    }

    private static boolean installSession(Context ctx, File file) {
        try {
            PackageInstaller installer = ctx.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            int id = installer.createSession(params);
            PackageInstaller.Session session = installer.openSession(id);
            OutputStream out = session.openWrite("base.apk", 0, file.length());
            InputStream in = new java.io.FileInputStream(file);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            session.fsync(out);
            out.close();
            Intent intent = new Intent(ctx, StudyInstallReceiver.class).setAction(StudyInstallReceiver.ACTION);
            int flags = Build.VERSION.SDK_INT >= 31
                    ? android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_MUTABLE
                    : android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, id, intent, flags);
            session.commit(pi.getIntentSender());
            session.close();
            toast(ctx, "正在安装…");
            return true;
        } catch (Exception e) {
            android.util.Log.w("StudyInstaller", "session install failed, fallback ACTION_VIEW", e);
            return false;
        }
    }

    private static void fallbackToView(Context ctx, File file) {
        try {
            Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", file);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(intent);
        } catch (Exception e) {
            android.util.Log.w("StudyInstaller", "no installer activity", e);
            toast(ctx, "这台电视没有可用的安装器，请用后台手动安装");
        }
    }

    private static void toast(final Context ctx, final String msg) {
        try {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.post(() -> Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show());
        } catch (Exception ignored) { }
    }
}