package com.magpie.android;

import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 打开壳子就自动签到，一条队列顺序执行，不用进签到站。
 *
 * <p>模型：每个供应商是一个独立的 provider id；多账号供应商
 * 下面每个账号的队列 id 是「providerId_账号」。一打开壳子就
 * 不断按条件执行：把今天还没签成功的账号排成队列（按
 * providerId、账号顺序），逐个顺序签：核心账号调单账号签到
 * 接口（POST /api/usage/checkin-account），小浣熊走壳子滑块
 * 领取，同一条队列。超时/失败的先记录、放一边，循环到最后
 * 一个再返回对失败账号继续执行，一遍又一遍，当天一直执行
 * 到成功为止。重试遍之间退避 30 秒，最多跑 10 遍；当天到上限
 * 后停到回前台或 0 点再试，不会无间隔死循环请求。
 * captcha/需手动/今日无活动是当天终局
 * （小浣熊领取失败除外，继续循环）。已经成功签到的账号
 * 当天不再入队、永不重触发。每天的成功记录到 0 点清除
 * （新的一天成功状态重新算，日志历史保留），新的一轮自动
 * 开始：进程活着跨过 0 点不用重开壳子。
 *
 * <p>边界：核心进程自己的每日签到循环还在，壳子这一轮不关它。
 * 两边都认核心的签到记录，已 claimed 的账号核心不会重复领，
 * 队列执行前也会再查一遍落盘/日志，签过了就跳过。单账号
 * 接口是「手动按一次」的语义、无视开关，所以队列组装时必须
 * 自己尊重用户关掉的开关和额度失败关停，关着的绝不入队。
 *
 * <p>全程不弹窗，结果记进签到日志（一天一账号一条最终状态）。
 */
final class SignAuto {

    private SignAuto() {
    }

    private static boolean running;
    private static Thread loopThread;
    /** 队列已空、等 0 点新一轮时为 true；回前台可唤醒重查。 */
    private static volatile boolean waitingMidnight;
    /** 最新页面（小浣熊领取要挂 WebView）；回前台时更新。 */
    private static volatile Activity currentAct;
    /** 本进程有没有同步过签到日志（重启壳子后重新对账号名+补成功记录）。 */
    private static boolean logSynced;

    static void onLaunch(final Activity act) {
        maybeRun(act);
    }

    static void onResume(final Activity act) {
        maybeRun(act);
    }

    /**
     * 打开/回前台就确保连续执行在跑：没跑就启动；正在等 0 点
     * 新一轮的唤醒重查一遍（当天可能新加了账号/开了开关）。
     * 不按时间算：没有重试间隔，唤醒只是事件不是定时。
     */
    private static void maybeRun(final Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed()) {
            return;
        }
        currentAct = act;
        syncLogsOnce(act);
        synchronized (SignAuto.class) {
            if (running) {
                if (waitingMidnight && loopThread != null) {
                    loopThread.interrupt();
                }
                return;
            }
            running = true;
            loopThread = new Thread(() -> {
                try {
                    runLoop();
                } catch (Throwable t) {
                    AppTrace.add("checkin", "自动签到队列 !! " + t);
                } finally {
                    synchronized (SignAuto.class) {
                        running = false;
                        loopThread = null;
                        waitingMidnight = false;
                    }
                }
            }, "magpie-sign-auto");
            loopThread.start();
        }
    }

    private static void syncLogsOnce(final Activity act) {
        if (logSynced) {
            return;
        }
        logSynced = true;
        new Thread(() -> Checkins.syncCheckinLogs(act),
                "magpie-sign-log-sync").start();
    }

    // executeDay 的收尾原因
    private static final int DAY_DONE = 0;
    private static final int DAY_UNREADABLE = 1;
    private static final int DAY_DESTROYED = 2;
    private static final int DAY_CHANGED = 3;

    /** 重试遍之间的最小退避（毫秒）与当天最多遍数，防失败账号死循环请求。 */
    private static final long PASS_RETRY_GAP_MS = 30_000L;
    private static final int MAX_PASSES = 10;

    private static boolean waitPassGap() {
        try {
            Thread.sleep(PASS_RETRY_GAP_MS);
        } catch (InterruptedException e) {
            return false;
        }
        Activity cur = currentAct;
        return cur != null && !cur.isFinishing() && !cur.isDestroyed();
    }

    /**
     * 连续执行主循环：当天队列一遍又一遍执行到每个账号都成功
     * 或终局；队列空了只等 0 点（成功记录清除、新一轮开始）
     * 或回前台唤醒重查。执行中间没有任何时间等待。
     * state/quotas 读不到（核心还没起来）就退出，下次打开/
     * 回前台再触发，不设定时器。
     */
    private static void runLoop() {
        while (true) {
            Activity act = currentAct;
            if (act == null || act.isFinishing()
                    || act.isDestroyed()) {
                return;
            }
            String day = Checkins.todayBeijing();
            int end = executeDay(act, day);
            if (end == DAY_UNREADABLE || end == DAY_DESTROYED) {
                return;
            }
            if (end == DAY_CHANGED) {
                continue;
            }
            // 当天全部终局。等 0 点新一轮；回前台唤醒则重查
            // 当天（新账号/新开的开关立刻进队列）。
            if (!waitMidnight(day)) {
                return;
            }
        }
    }

    /**
     * 等到下一个北京 0 点（唯一的时间等待，只为新一轮开始，
     * 不是重试定时）。被回前台唤醒时提前返回重查当天。
     * 返回 false = 页面已关闭，循环退出。
     */
    private static boolean waitMidnight(String day) {
        java.util.Calendar cal = java.util.Calendar.getInstance(
                java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
        cal.set(java.util.Calendar.MINUTE, 0);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 200);
        cal.add(java.util.Calendar.DAY_OF_MONTH, 1);
        long ms = cal.getTimeInMillis() - System.currentTimeMillis();
        if (ms <= 0) {
            return true;
        }
        waitingMidnight = true;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            // 回前台唤醒：重查当天队列
            AppTrace.add("checkin", "自动签到队列唤醒重查");
        } finally {
            waitingMidnight = false;
        }
        Activity act = currentAct;
        return act != null && !act.isFinishing()
                && !act.isDestroyed();
    }

    /**
     * 当天队列：拉 state+quotas → 额度失败关停先同步 → 组装
     * 队列 → 顺序执行，失败置尾、一遍又一遍循环到成功或终局。
     * 每遍开始重读状态：已被核心签掉/开关关掉/额度失败的出队，
     * 新出现的账号入队。中间不等待。
     */
    private static int executeDay(Activity act, String day) {
        JSONObject state = Checkins.fetchState(act);
        MagpieApi.Result q = MagpieApi.quotas(act, MagpieApi.READ_MS);
        if (state == null || !q.ok() || q.array() == null) {
            AppTrace.add("checkin",
                    "自动签到队列跳过：state/quotas 没读到，下次打开再跑");
            return DAY_UNREADABLE;
        }
        JSONArray quotas = q.array();
        // 额度失败账号先真停（写核心账号级开关），再组队列；
        // 写完重读 state，checkinAccounts.on 才是关停后的值。
        Checkins.syncQuotaFailCheckinOff(act, quotas, state);
        JSONObject st2 = Checkins.fetchState(act);
        if (st2 != null) {
            state = st2;
        }
        List<CheckinQueue.Item> queue = buildQueue(act, state, quotas);
        if (queue == null) {
            AppTrace.add("checkin", "自动签到队列跳过：供应商开关状态没读到");
            return DAY_UNREADABLE;
        }
        AppTrace.add("checkin", "自动签到队列 " + queue.size()
                + " 个账号");
        Map<String, JSONObject> rowByQueueId = rowMap(act, quotas);
        JSONObject disk = Checkins.diskRecords(act);
        CheckinQueue.Run run = new CheckinQueue.Run(queue);
        int lastPass = run.pass();
        CheckinQueue.Item item;
        while ((item = run.next()) != null) {
            if (!day.equals(Checkins.todayBeijing())) {
                // 0 点已过：成功记录清除，旧队列作废，新一轮重组
                AppTrace.add("checkin", "自动签到新的一天，重新组队");
                return DAY_CHANGED;
            }
            Activity cur = currentAct;
            if (cur == null || cur.isFinishing()
                    || cur.isDestroyed()) {
                AppTrace.add("checkin", "自动签到队列中断：页面已关闭");
                return DAY_DESTROYED;
            }
            act = cur;
            if (run.pass() != lastPass) {
                // 新的一遍：先退避（别把一直失败的账号打成死循环
                // 请求），到上限今天先停，回前台/0 点后再试。
                lastPass = run.pass();
                if (run.pass() > MAX_PASSES) {
                    AppTrace.add("checkin", "自动签到重试到第 "
                            + run.pass()
                            + " 遍仍未成功，今天先停，回前台或 0 点后再试");
                    return DAY_DONE;
                }
                if (!waitPassGap()) {
                    AppTrace.add("checkin", "自动签到队列中断：页面已关闭");
                    return DAY_DESTROYED;
                }
                if (!day.equals(Checkins.todayBeijing())) {
                    return DAY_CHANGED;
                }
                // 重读状态，出队/入队按最新条件
                JSONObject[] stateBox = {state};
                JSONArray[] quotasBox = {quotas};
                Set<String> plannedIds = refreshPass(act, run,
                        stateBox, quotasBox, rowByQueueId);
                if (plannedIds != null) {
                    state = stateBox[0];
                    quotas = quotasBox[0];
                    disk = Checkins.diskRecords(act);
                    if (!plannedIds.contains(item.queueId)) {
                        // 当前项已被最新条件排除（签掉/关开关/
                        // 额度失败），不执行，记终局继续下一项
                        run.report(alreadyDone(act, item,
                                rowByQueueId.get(item.queueId), disk)
                                ? "done" : "ineligible");
                        continue;
                    }
                }
            }
            JSONObject row = rowByQueueId.get(item.queueId);
            // 每签一项前复核供应商总开关 off：核心的单签接口
            // （/api/usage/checkin-account）是手动按下语义，soon=true 会跳过
            // leftAlone，故意无视供应商 off；自动队列只能由壳自己拦死。
            JSONObject gateProv = loadGateProviders(act, false);
            if (gateProv == null) {
                // 瞬时读不到快照：不写日志、不记终局，只退到下一遍重试
                AppTrace.add("checkin", "执行前供应商开关状态没读到，暂缓 "
                        + item.providerId);
                run.report("failed");
                continue;
            }
            String rowProvOff = row != null
                    ? NativeData.str(row, "provider", "") : "";
            String rowByOff = row != null
                    ? NativeData.str(row, "checkinBy", "") : "";
            if (Checkins.providerOff(gateProv, item.providerId)
                    || Checkins.providerOff(gateProv, item.by)
                    || Checkins.providerOff(gateProv, rowProvOff)
                    || Checkins.providerOff(gateProv, rowByOff)) {
                AppTrace.add("checkin", "供应商已关闭，跳过自动签到 "
                        + item.providerId);
                run.report("ineligible");
                continue;
            }
            // 按下前按最新 state 复核一次能力：组队后状态可能已变，或某行的 by
            // 在组队时误借了别家能力。没声明签到能力的账号绝不签、也不记 failed。
            if (!item.raccoon && !item.doubao) {
                JSONObject stNow = state != null ? state : Checkins.fetchStateLast(act);
                String rowProv = row != null ? NativeData.str(row, "provider", "") : item.providerId;
                if (stNow == null
                        || !Checkins.isCapable(stNow, item.providerId, "")
                        || !Checkins.isCapable(stNow, rowProv, "")) {
                    run.report("ineligible");
                    continue;
                }
            }
            // 执行前再查：核心每日循环可能刚把这个账号签了。
            // 落盘记录/本地日志任一是 claimed/done 就跳过，
            // 当天成功过的永不重触发。
            if (alreadyDone(act, item, row, disk)) {
                run.report("done");
                continue;
            }
            String outcome = item.raccoon
                    ? claimRaccoon(act, item, row)
                    : item.doubao
                    ? claimDoubao(act, item, row)
                    : pressCore(act, item, row);
            run.report(outcome);
            disk = Checkins.diskRecords(act);
        }
        logSynced = true;
        Checkins.syncCheckinLogs(act);
        return day.equals(Checkins.todayBeijing())
                ? DAY_DONE : DAY_CHANGED;
    }

    /**
     * 遍间重读 state+quotas 并按最新条件调整队列：还在条件内
     * 的保留，条件外的 drop，新出现的 add。读不到就保持原
     * 队列继续执行，返回 null。
     */
    private static Set<String> refreshPass(Activity act,
                                       CheckinQueue.Run run,
                                       JSONObject[] stateBox,
                                       JSONArray[] quotasBox,
                                       Map<String, JSONObject> rows) {
        JSONObject state = Checkins.fetchState(act);
        MagpieApi.Result q = MagpieApi.quotas(act, MagpieApi.READ_MS);
        if (state == null || !q.ok() || q.array() == null) {
            return null;
        }
        JSONArray quotas = q.array();
        Checkins.syncQuotaFailCheckinOff(act, quotas, state);
        JSONObject st2 = Checkins.fetchState(act);
        if (st2 != null) {
            state = st2;
        }
        List<CheckinQueue.Item> planned =
                buildQueue(act, state, quotas);
        if (planned == null) {
            return null;
        }
        Set<String> plannedIds = new HashSet<>();
        for (CheckinQueue.Item it : planned) {
            plannedIds.add(it.queueId);
        }
        for (String id : run.remaining()) {
            if (!plannedIds.contains(id)) {
                run.drop(id, "dropped");
            }
        }
        for (CheckinQueue.Item it : planned) {
            run.add(it);
        }
        rows.clear();
        rows.putAll(rowMap(act, quotas));
        stateBox[0] = state;
        quotasBox[0] = quotas;
        return plannedIds;
    }

    private static Map<String, JSONObject> rowMap(Activity act,
                                                  JSONArray quotas) {
        Map<String, JSONObject> out = new HashMap<>();
        for (int i = 0; i < quotas.length(); i++) {
            JSONObject row = NativeData.at(quotas, i);
            if (row == null) {
                continue;
            }
            String qid = CheckinQueue.queueId(
                    NativeData.str(row, "provider", ""),
                    Checkins.harvestQuota(act, row));
            if (!out.containsKey(qid)) {
                out.put(qid, row);
            }
        }
        return out;
    }

    private static boolean alreadyDone(Activity act,
                                       CheckinQueue.Item item,
                                       JSONObject row,
                                       JSONObject disk) {
        String vendorKey = vendorKeyOf(item);
        String logged = SignCenter.todayOutcome(act, vendorKey,
                item.identity);
        if (Checkins.isDoneOutcome(logged)) {
            return true;
        }
        String diskOutcome = Checkins.diskOutcomeFor(act, disk,
                item.providerId, item.key,
                row == null ? item.identity
                        : NativeData.str(row, "user", ""),
                row == null ? null : Checkins.quotaVariants(row));
        return Checkins.isDoneOutcome(diskOutcome);
    }

    private static String vendorKeyOf(CheckinQueue.Item item) {
        return item.by != null && !item.by.isEmpty()
                ? item.by : Checkins.vendorOf(item.providerId);
    }

    /**
     * 核心账号单签：POST /api/usage/checkin-account {by,key}。
     * 返回 outcome；请求失败/无 outcome 按 failed（进下一遍）。
     * 结果记进签到日志（归并后一天一条）。
     */
    private static String pressCore(Activity act,
                                    CheckinQueue.Item item,
                                    JSONObject row) {
        String outcome = "failed";
        String msg = "";
        String unit = "";
        double credit = 0;
        long atMs = 0;
        try {
            JSONObject body = new JSONObject()
                    .put("by", item.by == null ? "" : item.by)
                    .put("key", item.key == null ? "" : item.key);
            MagpieApi.Result r = MagpieApi.post(act,
                    "/api/usage/checkin-account", body.toString(),
                    MagpieApi.WRITE_MS);
            if (r.ok() && r.json() != null) {
                JSONObject rec = r.json();
                outcome = NativeData.str(rec, "outcome", "");
                if (outcome.isEmpty()) {
                    outcome = "failed";
                    msg = "核心没回签到结果";
                } else {
                    msg = NativeData.str(rec, "msg", "");
                }
                credit = Checkins.creditOf(rec);
                unit = Checkins.unitOf(rec);
                atMs = Checkins.atMs(rec);
            } else {
                msg = r.detail();
            }
        } catch (Throwable t) {
            msg = String.valueOf(t.getMessage());
        }
        String provName = row != null
                ? Checkins.displayProvider(row)
                : SignCenter.providerTitle(vendorKeyOf(item));
        String who = row != null
                ? Checkins.displayAccount(row) : item.identity;
        SignCenter.account(act, vendorKeyOf(item), provName,
                item.identity, who, outcome, credit, msg, atMs, unit);
        return outcome;
    }

    /**
     * 小浣熊单账号滑块领取，在 UI 线程跑、队列线程等结果。
     * 领取本身逐账号记日志；没启动起来（忙/没凭据）由这里记
     * 一条 failed。成功 claimed，失败/超时 failed（进下一遍）。
     */
    private static String claimRaccoon(final Activity act,
                                       CheckinQueue.Item item,
                                       JSONObject row) {
        final String nameHint = row == null ? item.identity
                : NativeData.str(row, "user", "");
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        final String[] msg = {""};
        final boolean[] started = {false};
        act.runOnUiThread(() -> {
            started[0] = XhxClaim.claimOne(act, item.identity,
                    nameHint, (good, m) -> {
                        ok[0] = good;
                        msg[0] = m == null ? "" : m;
                        latch.countDown();
                    });
            if (!started[0]) {
                latch.countDown();
            }
        });
        boolean finished;
        try {
            finished = latch.await(90, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            finished = false;
        }
        if (finished && started[0]) {
            return ok[0] ? "claimed" : "failed";
        }
        String why = !finished ? "timeout"
                : "小浣熊领取没启动（忙或没找到登录凭据）";
        String provName = row != null
                ? Checkins.displayProvider(row) : "商汤小浣熊";
        String who = row != null
                ? Checkins.displayAccount(row) : item.identity;
        SignCenter.account(act, "plugin:raccoon", provName,
                item.identity, who, "failed", 0, why);
        return "failed";
    }

    /**
     * 豆包单账号静默签到，在 UI 线程跑、队列线程等结果。
     * 壳子读插件保管库 cookie 灌隐藏 WebView 点活动页卡片
     * （DoubaoClaim）；不走核心单签——插件代签要开无头
     * Chrome/Edge，手机上起不来，核心调了只会失败。结果日志
     * 由 DoubaoClaim 逐账号记；没启动起来（正忙）由这里记
     * 一条 failed。失败 30 分钟节流在 DoubaoClaim 里。
     */
    private static String claimDoubao(final Activity act,
                                      CheckinQueue.Item item,
                                      JSONObject row) {
        final String who = row == null ? item.identity
                : Checkins.displayAccount(row);
        final String provName = row == null ? "豆包工作"
                : Checkins.displayProvider(row);
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] outcome = {"failed"};
        final boolean[] started = {false};
        act.runOnUiThread(() -> {
            started[0] = DoubaoClaim.claimAuto(act, item.identity,
                    who, provName, (o, m) -> {
                        outcome[0] = o == null || o.isEmpty()
                                ? "failed" : o;
                        latch.countDown();
                    });
            if (!started[0]) {
                latch.countDown();
            }
        });
        boolean finished;
        try {
            finished = latch.await(120, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            finished = false;
        }
        if (finished && started[0]) {
            return outcome[0];
        }
        String why = !finished ? "timeout" : "豆包签到没启动（正忙）";
        SignCenter.account(act, "plugin:doubao", provName,
                item.identity, who, "failed", 0, why);
        return "failed";
    }

    /**
     * 组装队列候选：quotas 行（正主）+ checkinAccounts 里没
     * quotas 行的账号 + plugin-auth 里没对上 quotas 行的小浣熊
     * 账号。筛选/排序/去重在 CheckinQueue.plan。
     */
    /**
     * 读供应商开/关状态用于自动签到门控。?last=1 可能返回 HTTP 200 + null
     * （核心版本号变了、缓存还没建），必要时回退全量 /api/providers。
     * fullFallback=false 只做轻量缓存读（核心在开关切换时会刷新它），
     * 供逐项执行前快速复核。
     */
    private static JSONObject loadGateProviders(Activity act,
                                                 boolean fullFallback) {
        try {
            MagpieApi.Result pr = MagpieApi.providersLast(act);
            if (pr != null && pr.ok() && pr.json() != null
                    && pr.json().optJSONArray("providers") != null) {
                return pr.json();
            }
        } catch (Throwable ignored) {
        }
        if (fullFallback) {
            try {
                MagpieApi.Result full = MagpieApi.providersFull(act);
                if (full != null && full.ok() && full.json() != null
                        && full.json().optJSONArray("providers") != null) {
                    return full.json();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** @return null 表示供应商开关状态没读到（调用方不得按空队列处理） */
    private static List<CheckinQueue.Item> buildQueue(
            Activity act, JSONObject state, JSONArray quotas) {
        String today = Checkins.todayBeijing();
        JSONObject disk = Checkins.diskRecords(act);
        // 供应商开/关状态：已关闭的供应商不自动签到；读不到状态也不放行
        JSONObject providers = loadGateProviders(act, true);
        if (providers == null) {
            return null;
        }
        Map<String, Boolean> switches = Checkins.switches(state);
        // checkinAccounts：key → on（账号级开关，含额度失败关停）
        Map<String, Boolean> accountOn = new HashMap<>();
        JSONArray accounts = state.optJSONArray("checkinAccounts");
        if (accounts != null) {
            for (int i = 0; i < accounts.length(); i++) {
                JSONObject a = NativeData.at(accounts, i);
                if (a == null) {
                    continue;
                }
                String key = NativeData.str(a, "key", "");
                if (!key.isEmpty()) {
                    accountOn.put(key, a.optBoolean("on", false));
                }
            }
        }
        // 几种名字全部先登记：state、plugin-auth、quotas 每行，
        // 共用名先标歧义，之后组队按 canonical 认账号。
        Checkins.harvestState(act, state);
        Checkins.harvestAuth(act);
        for (int i = 0; i < quotas.length(); i++) {
            JSONObject row = NativeData.at(quotas, i);
            if (row != null) {
                Checkins.harvestQuota(act, row);
            }
        }
        // 只把主页账号列表里看得到的账号放进自动签到队列：
        // 主页列表按 quotas 行组装（额度失败的行隐形、不在 quotas
        // 里的供应商整家不出现）。被隐藏的账号哪怕核心声明了签到
        // 能力、checkinAccounts / plugin-auth 里有它，也不自动签。
        List<CheckinQueue.Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < quotas.length(); i++) {
            JSONObject row = NativeData.at(quotas, i);
            if (row == null) {
                continue;
            }
            String provider = NativeData.str(row, "provider", "");
            String by = NativeData.str(row, "checkinBy", "");
            String key = NativeData.str(row, "checkinKey", "");
            String user = NativeData.str(row, "user", "");
            boolean raccoon = Checkins.isRaccoon(provider)
                    || Checkins.isRaccoon(by);
            boolean doubao = Checkins.isDoubao(provider)
                    || Checkins.isDoubao(by);
            if (Checkins.providerOff(providers, provider)
                    || Checkins.providerOff(providers, by)) {
                // 用户关掉的供应商（已关闭）不自动签到
                continue;
            }
            if (!Checkins.isCapable(state, provider, by)) {
                continue;
            }
            if (key.isEmpty() && !raccoon && !doubao) {
                // 没账号键就没法单签这个账号，不入队
                continue;
            }
            CheckinQueue.Candidate c = new CheckinQueue.Candidate();
            c.providerId = provider;
            c.identity = Checkins.harvestQuota(act, row);
            c.by = by;
            c.key = key;
            c.raccoon = raccoon;
            c.doubao = doubao;
            c.capable = true;
            c.quotaFailed = Checkins.quotaFailed(row);
            c.switchOn = switchOn(switches, accountOn, provider, by,
                    key, raccoon);
            c.outcomeToday = outcomeToday(act, row, disk, provider,
                    key, user, today);
            candidates.add(c);
        }
        return CheckinQueue.plan(candidates);
    }

    /**
     * 开关判定：账号级（checkinAccounts.on，含用户手动关和
     * 额度失败关停）优先，其次供应商级开关。单账号接口无视
     * 开关，所以这里关着的绝不能入队。
     */
    private static boolean switchOn(Map<String, Boolean> switches,
                                    Map<String, Boolean> accountOn,
                                    String provider, String by,
                                    String key, boolean raccoon) {
        Boolean acct = key == null || key.isEmpty()
                ? null : lookupSwitch(accountOn, key);
        if (acct != null && !acct) {
            return false;
        }
        if (!vendorSwitchOn(switches, provider, by, raccoon)) {
            return false;
        }
        return acct != null || raccoon
                || lookupSwitch(switches, switchKey(provider, by)) != null;
    }

    /** 大小写不敏感的开关查表（switches 存原始 id 大小写，switchKey 有归一小写）。 */
    private static Boolean lookupSwitch(Map<String, Boolean> map, String key) {
        if (map == null || key == null) {
            return null;
        }
        if (map.containsKey(key)) {
            return map.get(key);
        }
        for (Map.Entry<String, Boolean> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String switchKey(String provider, String by) {
        if (by != null && (by.startsWith("plugin:")
                || by.startsWith("relay:"))) {
            return by;
        }
        String vendor = Checkins.vendorOf(provider);
        if (Checkins.builtinApi(vendor) != null) {
            return vendor;
        }
        return "plugin:" + Checkins.normalizeCheckinId(
                by == null || by.isEmpty() ? provider : by);
    }

    private static boolean vendorSwitchOn(
            Map<String, Boolean> switches, String provider,
            String by, boolean raccoon) {
        Boolean on = lookupSwitch(switches, switchKey(provider, by));
        if (on != null) {
            return on;
        }
        // 小浣熊是壳子领取，历史上打开壳子就领；核心没给开关
        // 条目时不拦。其它没开关条目的不自动签。
        return raccoon;
    }

    /**
     * 今天已有 outcome：quotas 行 checkin 与落盘记录取等级高的
     * （小浣熊核心记 captcha、壳子领完落盘记 done，取 done，
     * 不再入队）。
     */
    private static String outcomeToday(Activity act, JSONObject row,
                                       JSONObject disk,
                                       String provider, String key,
                                       String user, String today) {
        String outcome = "";
        JSONObject c = row.optJSONObject("checkin");
        if (c != null && today.equals(NativeData.str(c, "day", ""))) {
            outcome = NativeData.str(c, "outcome", "");
        }
        String diskOutcome = Checkins.diskOutcomeFor(act, disk,
                provider, key, user, Checkins.quotaVariants(row));
        if (diskOutcome != null
                && CheckinMerge.rank(diskOutcome)
                        > CheckinMerge.rank(outcome)) {
            outcome = diskOutcome;
        }
        return outcome;
    }
}
