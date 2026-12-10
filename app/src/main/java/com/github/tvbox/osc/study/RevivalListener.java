package com.github.tvbox.osc.study;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.notification.NotificationListenerService;

/**
 * v2.1.173（对齐题了个题 RevivalListener，本地重写）：通知监听复活通道。
 *
 * 系统保留"通知使用权"授权，并在进程被强停后约 0.5s 重新绑定本服务——
 * 借这次绑定把 DeviceWatchService 拉活，让计时和拦截继续（题了个题实测
 * 小米待机清理 / 部分固件按 Home 强停都会走这条复活链）。
 * 不读取、不保存、不上传任何通知内容，只使用绑定生命周期本身。
 * 参考 StudyOnTV（题了个题，个人家庭使用）机制，代码为本地实现。
 *
 * 授权（TCL 5.1 设置里无入口，adb 授权）：
 *   adb shell cmd notification allow_listener com.laohong.tv/com.github.tvbox.osc.study.RevivalListener
 *   （5.1 无 cmd 子命令时等效 settings put secure enabled_notification_listeners）
 */
public class RevivalListener extends NotificationListenerService {
    @Override
    public void onCreate() {
        super.onCreate();
        try { DeviceWatchService.ensureRunning(this, "revival"); } catch (Throwable ignored) { }
    }

    @Override
    public android.os.IBinder onBind(Intent intent) {
        try { DeviceWatchService.ensureRunning(this, "revival_bind"); } catch (Throwable ignored) { }
        return super.onBind(intent);
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        try { DeviceWatchService.ensureRunning(this, "revival_connected"); } catch (Throwable ignored) { }
    }
}
