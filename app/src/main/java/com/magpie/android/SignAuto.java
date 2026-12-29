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

    private static boolean running;
    private static long lastTry;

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
        if (today.equals(p.getString("auto_done_day", ""))) {
            return;
        }
        long now = System.currentTimeMillis();
        long last = Math.max(lastTry, p.getLong("auto_last_try", 0));
        if (now - last < 30 * 60 * 1000L) {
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
                return;
            }
            act.runOnUiThread(() -> XhxClaim.claimSilent(act, (ok, msg) -> {
                running = false;
                if (ok) {
                    p.edit().putString("auto_done_day", today).apply();
                }
                SignCenter.log(act, ok ? "ok" : "fail",
                        "商汤小浣熊 · 自动领取" + (ok ? "成功" : "失败"), -1);
                SignCenter.log(act, "info", "本次签到完成", -1);
            }));
        }, "magpie-sign-auto").start();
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
                org.json.JSONObject c = row.optJSONObject("checkin");
                if (c == null || !today.equals(
                        NativeData.str(c, "day", ""))) {
                    return false;
                }
            }
            return any;
        } catch (Throwable e) {
            return false;
        }
    }
}
