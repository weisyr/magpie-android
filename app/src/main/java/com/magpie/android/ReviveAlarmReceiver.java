package com.magpie.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * AlarmManager 精确唤醒（15 分钟一次）：收到后自检、必要时恢复，并排下一次。
 *
 * <p><b>为什么必须转后台线程</b>：{@code onReceive} 跑在主线程，而探测里有一次
 * 同步 HTTP（最长约 3.7s）。直接调会抛 {@code NetworkOnMainThreadException}，
 * 被 catch 吞掉后会被当成「网关没响应」，于是每 15 分钟白重启一次、日志里全是
 * 假的「拉起失败」。这里放到后台线程，并用 {@code goAsync()} 保住进程。
 *
 * <p>广播必须在 10 秒内 {@code finish()}，所以这里只做一次快速探测；真要恢复
 * 就交给前台服务（它会走清扫 + 启动，没有这个时限）。
 */
public final class ReviveAlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        final Context app = ctx.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                if (!AutoRevive.probe(app)) {
                    GatewayService.appendLog("[自动恢复] 闹钟探测不通，交给前台服务");
                    Intent i = new Intent(app, GatewayService.class);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        app.startForegroundService(i);
                    } else {
                        app.startService(i);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    AutoRevive.scheduleAlarmNext(app);
                } catch (Throwable ignored) {
                }
                try {
                    pr.finish();
                } catch (Throwable ignored) {
                }
            }
        }, "revive-alarm").start();
    }
}
