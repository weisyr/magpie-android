package com.magpie.android;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;

/**
 * Holds an application context for the static helpers in {@link GatewayService}
 * (the log ring, the log file) that have no Activity to ask for one.
 *
 * <p>另外维持一个「本 App 当前有几个 Activity 在启动态」的计数：
 * {@link FreezeGuard} 靠它区分「真的退到后台」和「只是在 App 内部跳了个页面」。
 * 后者进程仍在前台，系统不会冻结，不能当后台计时。
 */
public class App extends Application {

    /** 本版「后台释放页面内存」的默认值（分钟）。 */
    public static final int SHELL_DEFAULT_WEBC_RELEASE = 5;

    /** 处于 started（可见）状态的 Activity 个数。 */
    private static int started;

    private static Context ctx;

    @Override
    public void onCreate() {
        super.onCreate();
        ctx = getApplicationContext();
        installCrashDump();
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity a, Bundle b) {
            }

            @Override
            public void onActivityStarted(Activity a) {
                started++;
            }

            @Override
            public void onActivityResumed(Activity a) {
            }

            @Override
            public void onActivityPaused(Activity a) {
            }

            @Override
            public void onActivityStopped(Activity a) {
                started--;
            }

            @Override
            public void onActivitySaveInstanceState(Activity a, Bundle b) {
            }

            @Override
            public void onActivityDestroyed(Activity a) {
            }
        });
        // the Web UI's signing key is generated before anything else, so the
        // first process magpie starts already has one to carry
        Prefs.webKey(this);
        // 大数字的单位（英文 K/M/B 还是中文 万/亿）在这里读一次，
        // 之后全 App 的数字格式化都按它走
        NativeData.setUnitMode(Prefs.unitMode(this));
        // 本版把「后台释放页面内存」的默认改成 5 分钟，并对老用户强制覆盖一次
        // （只做一次，之后用户在设置里改的值照样保留）
        Prefs.migrateWebReleaseOnce(this, SHELL_DEFAULT_WEBC_RELEASE);
    }

    /**
     * 临时诊断：把未捕获异常写到公共下载目录，方便真机闪退后直接读堆栈。
     * 写完全交给系统默认处理器（照样闪退），不改变行为。
     */
    private void installCrashDump() {
        final Thread.UncaughtExceptionHandler sys =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                java.io.File dir = new java.io.File("/sdcard/Download/DSH-Go");
                if (!dir.isDirectory()) {
                    dir.mkdirs();
                }
                java.io.File f = new java.io.File(dir, "magpie-crash.txt");
                java.io.StringWriter sw = new java.io.StringWriter();
                java.io.PrintWriter pw = new java.io.PrintWriter(sw);
                e.printStackTrace(pw);
                pw.flush();
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(f, true)) {
                    o.write((new java.util.Date().toString()
                            + "  thread=" + t.getName() + "\n"
                            + sw.toString() + "\n\n").getBytes("UTF-8"));
                }
            } catch (Throwable ignored) {
            }
            if (sys != null) {
                sys.uncaughtException(t, e);
            }
        });
    }

    /**
     * 当前有几个 Activity 在 started 态。
     *
     * <p>在某个 Activity 的 {@code onStop} 里调用时，它自己也还没被减掉 ——
     * 所以返回 1 意味着「只剩我要退了，整个 App 真的要离开了」。
     */
    static int startedActivities() {
        return started;
    }

    public static Context context() {
        return ctx;
    }
}
