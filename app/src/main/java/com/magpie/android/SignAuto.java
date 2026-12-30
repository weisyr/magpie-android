package com.magpie.android;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 启动壳子就静默签到领取，不用进签到站。
 *
 * <p>启动/回前台时检查一遍：核心内置与插件型厂商今日未签的依次调核心
 * 签到接口；小浣熊未领的用隐藏 WebView 自动领取（程序模拟滑动）。
 * 每天只跑一轮成功的；失败下次回前台再试（间隔至少 30 分钟）。
 * 全程不弹窗，结果记进签到站日志。
 */
final class SignAuto {

    private SignAuto() {
    }

    /**
     * 领取逻辑版本号。改过 XhxClaim 就加一：新包装上后清掉旧的节流标记，
     * 立刻放行一次，不用等 30 分钟或等到明天。
     */
    private static final int CLAIM_VER = 7;
    /** 失败后多久再试。 */
    private static final long RETRY_MS = 10 * 60 * 1000L;

    private static boolean running;
    private static long lastTry;
    /** 本进程有没有同步过签到日志（重启壳子后重新对账号名+补成功记录）。 */
    private static boolean logSynced;
    /** 上次在 quotas 里匹配到的小浣熊 provider id（成功后让核心重读签到记录用）。 */
    private static String xhxProvider;

    static void onLaunch(final Activity act) {
        maybeRun(act);
    }

    static void onResume(final Activity act) {
        maybeRun(act);
    }

    private static void maybeRun(final Activity act) {
        if (running || act == null || act.isFinishing() || act.isDestroyed()) {
            return;
        }
        SharedPreferences p = act.getSharedPreferences("sign_center",
                Context.MODE_PRIVATE);
        String today = Checkins.todayBeijing();
        // 1.8.410 初版把 captcha 当已签（xhxDoneToday 只看 day），会写下
        // auto_done_day / auto_last_try 让当天再也不跑。判定语义改对后，这两个
        // 旧值不可信：看到没有 auto_done_ver 标记就清掉、放行一次。
        boolean reset = false;
        SharedPreferences.Editor ed = p.edit();
        if (p.getInt("auto_done_ver", 0) < 2) {
            ed.remove("auto_done_day").remove("auto_last_try")
                    .putInt("auto_done_ver", 2);
            reset = true;
        }
        // 壳的领取逻辑改了（新包）：旧的节流标记不能拦住这一次。
        if (p.getInt("auto_claim_ver", 0) != CLAIM_VER) {
            ed.remove("auto_last_try").putInt("auto_claim_ver", CLAIM_VER);
            reset = true;
        }
        if (reset) {
            ed.apply();
            lastTry = 0;
        } else if (today.equals(p.getString("auto_done_day", ""))) {
            // 今天不用再领，但重启壳子后仍要同步一次：把核心 alias
            // 重新对回账号名，并把各插件今天的成功记录补进日志。
            syncLogsOnce(act);
            return;
        }
        long now = System.currentTimeMillis();
        long last = Math.max(lastTry, p.getLong("auto_last_try", 0));
        if (now - last < RETRY_MS) {
            syncLogsOnce(act);
            return;
        }
        lastTry = now;
        p.edit().putLong("auto_last_try", now).apply();
        running = true;
        new Thread(() -> {
            // 核心厂商自动签到由核心循环负责，这里只补小浣熊滑块领取
            if (xhxDoneToday(act)) {
                running = false;
                p.edit().putString("auto_done_day", today).apply();
                syncLogsOnce(act);
                return;
            }
            act.runOnUiThread(() -> XhxClaim.claimSilent(act, (ok, msg) -> {
                running = false;
                if (ok) {
                    p.edit().putString("auto_done_day", today).apply();
                }
                // 每个账号的结果 XhxClaim 已经逐条写进签到日志；再把核心
                // 自己按点签的其它供应商结果扫一遍补进日志。不再记
                // 「本次签到完成」这种没供应商没账号的空条目。
                logSynced = true;
                new Thread(() -> Checkins.syncCheckinLogs(act),
                        "magpie-sign-log-sync").start();
            }));
        }, "magpie-sign-auto").start();
    }

    private static void syncLogsOnce(final Activity act) {
        if (logSynced) {
            return;
        }
        logSynced = true;
        new Thread(() -> Checkins.syncCheckinLogs(act),
                "magpie-sign-log-sync").start();
    }

    private static boolean xhxDoneToday(Activity act) {
        try {
            MagpieApi.Result q = MagpieApi.get(act, "/api/usage/quotas",
                    MagpieApi.READ_MS, MagpieApi.READ_SLOW_MS);
            if (!q.ok() || q.array() == null) {
                return false;
            }
            String today = Checkins.todayBeijing();
            org.json.JSONArray arr = q.array();
            boolean any = false;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject row = NativeData.at(arr, i);
                if (row == null) {
                    continue;
                }
                String prov = (NativeData.str(row, "provider", "") + " "
                        + NativeData.str(row, "name", ""))
                        .toLowerCase(java.util.Locale.US);
                if (!prov.contains("xiaohuanxiong")
                        && !prov.contains("sensenova")
                        && !prov.contains("raccoon")
                        && !prov.contains("小浣熊")) {
                    continue;
                }
                any = true;
                xhxProvider = NativeData.str(row, "provider", "");
                org.json.JSONObject c = row.optJSONObject("checkin");
                if (c == null) {
                    return false;
                }
                // 只有 claimed/done 才算今天已签。captcha（待验证）等 outcome
                // 不代表领到了——还要走 XhxClaim.claimSilent 的滑块领取。
                if (!today.equals(NativeData.str(c, "day", ""))
                        || !Checkins.isDoneOutcome(
                                NativeData.str(c, "outcome", ""))) {
                    return false;
                }
            }
            return any;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 失败原因截短，写进签到日志用。 */
    private static String shortMsg(String msg) {
        String m = msg.replace('\n', ' ').trim();
        return m.length() > 120 ? m.substring(0, 120) + "…" : m;
    }
}
