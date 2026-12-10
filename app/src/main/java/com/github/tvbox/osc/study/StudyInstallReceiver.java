package com.github.tvbox.osc.study;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/**
 * 传输频道安装结果回调。
 */
public class StudyInstallReceiver extends BroadcastReceiver {
    public static final String ACTION = "com.laohong.tv.STUDY_INSTALL_RESULT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!ACTION.equals(intent.getAction())) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String text = status == PackageInstaller.STATUS_SUCCESS ? "安装成功"
                : "安装失败：" + (msg == null || msg.isEmpty() ? "未知原因" : msg);
        Handler h = new Handler(Looper.getMainLooper());
        h.post(() -> Toast.makeText(context, text, Toast.LENGTH_LONG).show());
    }
}