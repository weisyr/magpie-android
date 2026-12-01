package com.magpie.android;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * 签到站自动执行：App 一启动就检查一遍，缺什么补什么；有失败 3 分钟后再试。
 *
 * <p>只在「自动」模式（Prefs.wbAuto）下运行。顺序按依赖来：
 * 签到 → 领/派旅行（含 Buddy 领养）→ 开盲盒 → 抽奖。
 * 每项结果写进 {@link WbLog}，供「任务积分明细」查看。
 */
final class WbAuto {

    /** 第一次重试延迟。 */
    private static final long RETRY_MS = 3 * 60 * 1000L;
    /** 最多重试次数（不含首次）。 */
    private static final int MAX_RETRY = 3;

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static int retryCount = 0;
    private static boolean running = false;

    private WbAuto() {
    }

    /** App 启动时调用。 */
    static void onLaunch(final Context ctx) {
        if (!Prefs.wbAuto(ctx)) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (!runOnce(app)) {
                    scheduleRetry(app);
                } else {
                    retryCount = 0;
                }
            }
        }, "wb-auto-launch").start();
    }

    private static void scheduleRetry(final Context ctx) {
        if (retryCount >= MAX_RETRY) {
            AppTrace.add("wb", "自动执行已重试 " + MAX_RETRY + " 次，放弃本轮");
            return;
        }
        retryCount++;
        AppTrace.add("wb", "自动执行有失败，3 分钟后第 " + retryCount + " 次重试");
        H.postDelayed(new Runnable() {
            @Override
            public void run() {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        if (!runOnce(ctx)) {
                            scheduleRetry(ctx);
                        } else {
                            retryCount = 0;
                        }
                    }
                }, "wb-auto-retry").start();
            }
        }, RETRY_MS);
    }

    /**
     * 跑一轮。
     *
     * @return true 表示所有「该做的」都成功，不需要重试
     */
    static boolean runOnce(Context ctx) {
        synchronized (WbAuto.class) {
            if (running) {
                return true;
            }
            running = true;
        }
        try {
            List<String> keys = WbApi.activeKeys(ctx);
            if (keys.isEmpty()) {
                return true;
            }
            boolean allOk = true;
            for (String k : keys) {
                String name = WbApi.nameFor(ctx, k);
                try {
                    JSONObject sign = WbApi.postFor(ctx, k,
                            "/v2/billing/meter/checkin-activity-status", new JSONObject());
                    boolean signed = "true".equals(WbApi.pick(sign, "data", "today_checked_in"));
                    if (!signed) {
                        JSONObject r = WbApi.postFor(ctx, k,
                                "/v2/billing/meter/daily-checkin", new JSONObject());
                        boolean good = r != null && r.optInt("code", -1) == 0;
                        int rw = good ? num(WbApi.pick(r, "data", "credit")) : 0;
                        WbLog.add(ctx, name, "每日签到", good, rw);
                        if (!good) {
                            allOk = false;
                        }
                    }

                    JSONObject travel = WbApi.getFor(ctx, k,
                            "/v2/activity/growth/buddy/travel/status");
                    String st = WbApi.pick(travel, "data", "state");
                    if ("arrived".equals(st)) {
                        JSONObject b = new JSONObject();
                        b.put("record_id", WbApi.pick(travel, "data", "record_id"));
                        JSONObject r = WbApi.postFor(ctx, k,
                                "/v2/activity/growth/buddy/travel/claim", b);
                        boolean good = r != null && r.optInt("code", -1) == 0;
                        int rw = good ? num(WbApi.pick(r, "data", "reward_credit")) : 0;
                        WbLog.add(ctx, name, "领取旅行礼物", good, rw);
                        if (!good) {
                            allOk = false;
                        }
                    } else if ("idle".equals(st)
                            && !"true".equals(WbApi.pick(travel, "data", "daily_limit_reached"))) {
                        String bud = ensureBuddy(ctx, k);
                        if (bud.isEmpty()) {
                            JSONObject cfg = WbApi.getFor(ctx, k,
                                    "/v2/activity/growth/buddy/travel/config");
                            int locId = 0;
                            try {
                                JSONArray a = cfg.optJSONObject("data")
                                        .optJSONArray("locations");
                                if (a != null && a.length() > 0) {
                                    locId = a.getJSONObject(0).optInt("id", 0);
                                }
                            } catch (Throwable ignored) {
                            }
                            if (locId > 0) {
                                JSONObject b = new JSONObject();
                                b.put("location_id", locId);
                                JSONObject r = WbApi.postFor(ctx, k,
                                        "/v2/activity/growth/buddy/travel/depart", b);
                                boolean good = r != null && r.optInt("code", -1) == 0;
                                WbLog.add(ctx, name, "派遣猫猫旅行", good, 0);
                                if (!good) {
                                    allOk = false;
                                }
                            }
                        }
                    }

                    JSONObject quota = WbApi.getFor(ctx, k,
                            "/v2/activity/growth/buddy/quota");
                    String aff = WbApi.pick(quota, "data", "affordable");
                    if (!aff.isEmpty() && !"0".equals(aff)) {
                        JSONObject b = new JSONObject();
                        b.put("count", 1);
                        JSONObject r = WbApi.postFor(ctx, k,
                                "/v2/activity/growth/buddy/open", b);
                        boolean good = r != null && r.optInt("code", -1) == 0;
                        WbLog.add(ctx, name, "开启能量盲盒", good, 0);
                        if (!good) {
                            allOk = false;
                        }
                    }

                    JSONObject lot = WbApi.getFor(ctx, k,
                            "/v2/activity/growth/lottery/chances");
                    String lb = WbApi.pick(lot, "data", "balance");
                    if (!lb.isEmpty() && !"0".equals(lb)) {
                        JSONObject b = new JSONObject();
                        b.put("client_token", "draw-" + java.util.UUID.randomUUID());
                        JSONObject r = WbApi.postFor(ctx, k,
                                "/v2/activity/growth/lottery/draw", b);
                        boolean good = r != null && r.optInt("code", -1) == 0;
                        WbLog.add(ctx, name, "限时抽奖", good, 0);
                        if (!good) {
                            allOk = false;
                        }
                    }
                } catch (Throwable t) {
                    allOk = false;
                    AppTrace.add("wb", "auto " + name + " " + t.getClass().getSimpleName());
                }
            }
            AppTrace.add("wb", "自动执行一轮结束 allOk=" + allOk);
            return allOk;
        } finally {
            synchronized (WbAuto.class) {
                running = false;
            }
        }
    }

    /** 没 Buddy 就先领养（agreement → first → 轮询 has_buddy）。 */
    private static String ensureBuddy(Context ctx, String key) {
        try {
            JSONObject vis = WbApi.getFor(ctx, key, "/v2/activity/growth/buddy/visible");
            if ("true".equals(WbApi.pick(vis, "data", "has_buddy"))) {
                return "";
            }
            JSONObject ag = new JSONObject();
            ag.put("agree", true);
            WbApi.postFor(ctx, key, "/v2/activity/growth/buddy/agreement", ag);
            Thread.sleep(600);
            JSONObject r = WbApi.postFor(ctx, key, "/v2/activity/growth/buddy/first",
                    new JSONObject());
            if (r != null && r.optInt("code", -1) == 0) {
                for (int i = 0; i < 4; i++) {
                    Thread.sleep(1500);
                    JSONObject v2 = WbApi.getFor(ctx, key,
                            "/v2/activity/growth/buddy/visible");
                    if ("true".equals(WbApi.pick(v2, "data", "has_buddy"))) {
                        return "";
                    }
                }
            }
            return "无 Buddy";
        } catch (Throwable t) {
            return t.getClass().getSimpleName();
        }
    }

    private static int num(String v) {
        try {
            return (int) Double.parseDouble(v);
        } catch (Throwable t) {
            return 0;
        }
    }
}
