package com.magpie.android;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 免 root 自动恢复核心：健康检查 + 拉起，JobScheduler / AlarmManager 两种定时器共用。 */
final class AutoRevive {
    static final int JOB_ID = 9301;
    static final int ALARM_REQ = 9302;
    private static final long PERIOD = 15 * 60 * 1000L;

    private AutoRevive() {
    }

    /** 按当前 prefs 开关，调度或取消两种定时器。开关变化时调它。 */
    static void apply(Context ctx) {
        try {
            if (Prefs.autoReviveJob(ctx)) {
                scheduleJob(ctx);
            } else {
                cancelJob(ctx);
            }
        } catch (Throwable t) {
            GatewayService.appendLog("[自动恢复] Job 调度失败：" + t);
        }
        try {
            if (Prefs.autoReviveAlarm(ctx)) {
                scheduleAlarmNext(ctx);
            } else {
                cancelAlarm(ctx);
            }
        } catch (Throwable t) {
            GatewayService.appendLog("[自动恢复] Alarm 调度失败：" + t);
        }
    }

    /**
     * 一次同步健康探测（最长约 3.7s 的 HTTP）。
     *
     * <p><b>必须在后台线程调用</b>：主线程会抛
     * {@code NetworkOnMainThreadException}，被 catch 吞掉后会被当成
     * 「网关没响应」而误重启。
     */
    static boolean probe(Context ctx) {
        try {
            return GatewayService.gatewayIsOursPublic(ctx, GatewayService.webPort(ctx));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 健康检查 + 必要时拉起。JobService 和 AlarmReceiver 共用这一份。
     *
     * <p>连探两次再判定：单次慢（内核刚起、机器卡）不该算死。真拉起后再等
     * 最多 10s 确认；还是不通就发一条通知，不再静默失败。
     */
    static boolean checkAndRevive(Context ctx) {
        if (probe(ctx)) {
            return true;
        }
        quietSleep(1500);
        if (probe(ctx)) {
            return true;   // 只是慢了一次，不算死
        }
        GatewayService.appendLog("[自动恢复] 连探两次都不通，触发重启");
        startGateway(ctx);
        for (int i = 0; i < 20; i++) {
            quietSleep(500);
            if (probe(ctx)) {
                GatewayService.appendLog("[自动恢复] 重启后已恢复");
                return true;
            }
        }
        GatewayService.appendLog("[自动恢复] 重启后仍不通，发通知");
        notifyFailed(ctx);
        return false;
    }

    /**
     * 拉起网关。分两种：
     *
     * <ul>
     *   <li>内核进程还活着却不响应（被冻过 / 卡死）→ 发 {@code ACTION_RESTART}。
     *       只发普通启动意图的话，{@code boot()} 探到端口还开着就会走「已在运行、
     *       跳过重复启动」，恢复动作白做。</li>
     *   <li>内核进程已经没了 → 普通启动，会走一遍清扫 + 启动。</li>
     * </ul>
     */
    private static void startGateway(Context ctx) {
        try {
            Intent i = new Intent(ctx, GatewayService.class);
            if (GatewayService.isAlive()) {
                // 进程还在却不响应：多半被冻住过或卡死了，重启比重新拉起干净
                i.setAction(GatewayService.ACTION_RESTART);
                GatewayService.appendLog("[自动恢复] 内核还活着但不响应，改为重启内核");
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            GatewayService.appendLog("[自动恢复] 拉起失败：" + t);
        }
    }

    private static void quietSleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** 恢复失败时告诉用户，不静默：发一条可点的通知。 */
    private static void notifyFailed(Context ctx) {
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            final String chId = "magpie_revive";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && nm.getNotificationChannel(chId) == null) {
                nm.createNotificationChannel(new android.app.NotificationChannel(
                        chId, "Magpie 自动恢复",
                        android.app.NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = new Intent(ctx, NativeHome.class)
                    .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getActivity(ctx, 9303, open, flags);
            android.app.Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new android.app.Notification.Builder(ctx, chId)
                    : new android.app.Notification.Builder(ctx);
            b.setContentTitle("Magpie 自动恢复失败")
                    .setContentText("网关连续两次无响应，重启后仍不通，点开看一下")
                    .setSmallIcon(R.drawable.ic_notif_magpie)
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(9303, b.getNotification());
        } catch (Throwable ignored) {
        }
    }

    private static void scheduleJob(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) {
            return;
        }
        JobInfo.Builder b = new JobInfo.Builder(JOB_ID,
                new ComponentName(ctx, ReviveJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .setPersisted(true)
                .setPeriodic(PERIOD);
        js.schedule(b.build());
        GatewayService.appendLog("[自动恢复] JobScheduler 已调度（15 分钟）");
    }

    private static void cancelJob(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js != null) {
            js.cancel(JOB_ID);
        }
    }

    /** 排下一次精确唤醒（alarm 是一次性的，Receiver 收到后自己排下一次）。 */
    static void scheduleAlarmNext(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = alarmPi(ctx);
        long at = System.currentTimeMillis() + PERIOD;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
            }
            GatewayService.appendLog("[自动恢复] Alarm 已排下一次（15 分钟）");
        } catch (Throwable t) {
            GatewayService.appendLog("[自动恢复] Alarm 排程失败：" + t);
        }
    }

    private static void cancelAlarm(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = alarmPi(ctx);
        am.cancel(pi);
        pi.cancel();
    }

    private static PendingIntent alarmPi(Context ctx) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, ALARM_REQ,
                new Intent(ctx, ReviveAlarmReceiver.class), flags);
    }
}
