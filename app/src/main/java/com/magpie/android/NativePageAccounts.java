package com.magpie.android;

import android.content.ClipData;
import android.graphics.Canvas;
import android.graphics.Point;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 账号页：按供应商分组，两级折叠。
 *
 * <pre>
 * ▼ 天枢                    5 个账号 · 余额 $4.18
 *     ▸ 账号1                          $4.18
 *     ▸ 账号2                          $4.18
 * ▼ WorkBuddy               2 个账号 · Total credits 692 / 5342
 *     ▾ 个人1                Credits 0 / 500 · 最紧 61.6% 剩余
 *         [展开后的额度窗口、重置倒计时、读取时间]
 * </pre>
 *
 * <p>阶梯靠左内边距做：一级卡片左右各 14dp，二级缩进到 34dp，视觉上像树。
 * 供应商那一行写这家**合计**（余额去重相加、额度窗口按名字累加），
 * 不用点开就大致知道这家还有多少 —— 算法在 {@link QuotaAgg}。
 */
final class NativePageAccounts extends NativePage {

    /** 一级（供应商）缩进。 */
    private static final int INDENT_L1 = 14;
    /** 二级（账号）缩进。 */
    private static final int INDENT_L2 = 30;

    private final Map<String, String> offProviders = new LinkedHashMap<>();
    /** 最近一份 /api/providers 的 provider 对象（accountRests / logins / keyList 要用）。 */
    private final Map<String, JSONObject> providersById = new LinkedHashMap<>();
    private JSONObject checkinProvSnapshot;
    private boolean checkinSheetLoading;
    /** 最近一次渲染用的额度卡数组（设置首选后要立即按新顺序重画）。 */
    private JSONArray lastQuotas;

    /** 签到的 /api/state 快照（开关+今日状态），签到动作后刷新。 */
    private volatile org.json.JSONObject checkinState;
    /** 账号级「今日缓存命中率」映射：key = provider + "|" + account，value = 0-100。 */
    private volatile java.util.Map<String, Double> cacheHitMap = java.util.Collections.emptyMap();
    private volatile boolean netArrived = false;
    /** 正在签到中的供应商（防止重复点）。 */
    private final java.util.Set<String> checkinBusy = new java.util.HashSet<>();

    /** 本次 render 读一次 plugin-checkin.json，供所有卡片共用（避免每张卡读一次盘）。 */
    private org.json.JSONObject diskCheckinRecs;

    /** 本次 render 的 provider→额度条目，签到弹窗要用它拿真实 checkinKey。 */
    private Map<String, List<JSONObject>> quotaByProvider = new LinkedHashMap<>();

    /** 最近一次渲染时的全部 provider key 和账号 key，用于「再点一次 tab 全部收起」。 */
    private final List<String> lastProviderKeys = new ArrayList<>();
    private final List<String> lastAccountKeys = new ArrayList<>();
    /**
     * 本次渲染的折叠单元登记表（key → Unit）。拖动排序收起/恢复展开
     * 直接操作 Unit，不再按视图层级猜 body 在第几个子 view——供应商卡
     * 结构改成 wrap>header>body 后旧猜法失效，拖动时根本没收起。
     */
    private final Map<String, Collapse.Unit> collapseUnits =
            new LinkedHashMap<>();

    NativePageAccounts(NativeHome host) {
        super(host);
    }

    /**
     * 再点一次底栏「账号」：收起所有展开的供应商/账号卡片，并回到页面顶部。
     */
    @Override
    void collapseAndScrollTop() {
        boolean changed = false;
        for (String k : lastProviderKeys) {
            if (Collapse.expanded(host, k, false)) {
                Collapse.setExpanded(host, k, false);
                changed = true;
            }
        }
        for (String k : lastAccountKeys) {
            if (Collapse.expanded(host, k, false)) {
                Collapse.setExpanded(host, k, false);
                changed = true;
            }
        }
        if (changed) {
            // 收起后重画一次（refresh 走 rebuildKeepingScroll 会保留旧 scrollY）
            refresh(true);
        }
        // 无论是否重建，最后都显式回顶：否则「收起并回顶」只收起、不回顶。
        // 放在下一帧执行，兼容重建前/后两种时序，最终 scrollY 都是 0。
        scroll.post(() -> scroll.scrollTo(0, 0));
    }

    @Override
    String name() {
        return "账号";
    }

    /** 从 providers(?last=1) 结果解析出「关掉的供应商」和账号/Key 开关状态。 */
    private void parseProvidersInto(MagpieApi.Result prov, Map<String, String> off,
                                    Map<String, Boolean> state,
                                    Map<String, JSONObject> into) {
        if (prov == null || !prov.ok()) {
            return;
        }
        JSONObject o = prov.json();
        JSONArray arr = NativeData.arr(o, "providers");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = NativeData.at(arr, i);
            if (p == null) {
                continue;
            }
            String id = NativeData.str(p, "id", "");
            if (into != null) {
                into.put(id, p);
            }
            if (NativeData.flag(p, "off")) {
                off.put(id, NativeData.str(p, "name", ""));
            }
            JSONObject acct = NativeData.obj(p, "account");
            if (acct != null) {
                JSONArray logins = NativeData.arr(acct, "logins");
                for (int j = 0; j < logins.length(); j++) {
                    JSONObject l = NativeData.at(logins, j);
                    if (l != null) {
                        state.put(id + "|" + NativeData.str(l, "user", ""),
                                NativeData.flag(l, "on"));
                    }
                }
            }
            JSONArray keys = NativeData.arr(p, "keyList");
            for (int j = 0; j < keys.length(); j++) {
                JSONObject k = NativeData.at(keys, j);
                if (k != null) {
                    boolean on = NativeData.flag(k, "on");
                    String masked = NativeData.str(k, "masked", "");
                    String keyName = NativeData.str(k, "name", "");
                    if (!masked.isEmpty()) {
                        state.put(id + "|key|" + masked, on);
                    }
                    if (!keyName.isEmpty() && !keyName.equals(masked)) {
                        state.put(id + "|key|" + keyName, on);
                    }
                }
            }
        }
    }

    @Override
    void load() {
        netArrived = false;
        // 并行拉一次「今日 usage」的账号级缓存命中率（失败静默跳过，不影响额度展示）
        final java.util.concurrent.atomic.AtomicReference<java.util.Map<String, Double>> hitRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread hitThread = new Thread(() -> {
            try {
                MagpieApi.Result u = MagpieApi.get(host, "/api/usage?period=today", 6000, 15000);
                if (u.ok() && u.json() != null) {
                    org.json.JSONArray accs = NativeData.arr(u.json(), "accounts");
                    java.util.Map<String, Double> m = new java.util.HashMap<>();
                    for (int i = 0; i < accs.length(); i++) {
                        org.json.JSONObject it = NativeData.at(accs, i);
                        if (it == null) {
                            continue;
                        }
                        String prov = NativeData.str(it, "provider", "");
                        String acc = NativeData.str(it, "account", "");
                        if (acc.isEmpty()) {
                            acc = NativeData.str(it, "user", "");
                        }
                        if (prov.isEmpty() && acc.isEmpty()) {
                            continue;
                        }
                        double h = CacheHit.pct(it);
                        if (h >= 0) {
                            m.put(prov + "|" + acc, h);
                        }
                    }
                    hitRef.set(m);
                }
            } catch (Throwable ignored) {
                // 静默：缓存拿不到就只是不显示
            }
        }, "magpie-usage-hit");
        hitThread.setDaemon(true);
        hitThread.start();

        // 缓存：只要 PageCache 有额度缓存就算「有缓存」（用于快超时/失败提示），
        // 但只在首绘(!painted)才铺缓存画面，避免每次刷新重画跳动。
        // 注意：即使是回前台/切页强刷(forcedVisible)也先用磁盘缓存铺出首屏，
        // 再以核心最新数据替换——否则一进账号页就是空页「正在读取 magpie…」，
        // 要等网络全回来才出内容（真机反馈明显变慢）。
        final boolean useCache = true;
        boolean acctHasCache = false;
        MagpieApi.Result cq = null;
        try {
            cq = MagpieApi.cached(host, "/api/usage/quotas");
        } catch (Throwable ignored) {
        }
        if (useCache && cq != null && cq.array() != null && !netArrived) {
            acctHasCache = true;
            if (!painted) {
                final JSONArray cqArr = QuotaCache.merge(cq.array());
                final Map<String, String> coff = new LinkedHashMap<>();
                final Map<String, Boolean> cstate = new LinkedHashMap<>();
                final Map<String, JSONObject> cprov = new LinkedHashMap<>();
                MagpieApi.Result cp = MagpieApi.cached(host, "/api/providers?last=1");
                if (cp != null) {
                    parseProvidersInto(cp, coff, cstate, cprov);
                }
                MagpieApi.Result ccs = MagpieApi.cached(host, "/api/state?last=1");
                final JSONObject cCheck = (ccs != null) ? ccs.json() : null;
                if (cCheck != null) {
                    // 签到声明数组不在 /api/state 里（见 Checkins.fetchState），
                    // 缓存的 /api/settings 有就并进来，首绘抽屉才不缺插件型
                    MagpieApi.Result cgs = MagpieApi.cached(host, "/api/settings");
                    if (cgs != null) {
                        Checkins.mergeCheckinDecl(cCheck, cgs.json());
                    }
                }
                host.post(() -> {
                    if (netArrived) {
                        return;
                    }
                    onState.clear();
                    onState.putAll(cstate);
                    offProviders.clear();
                    offProviders.putAll(coff);
                    providersById.clear();
                    providersById.putAll(cprov);
                    if (cCheck != null) {
                        checkinState = cCheck;
                    }
                    render(cqArr);
                    cacheHint = ui.text("缓存 · 更新中…", 12f, M3.ON_SURFACE_VARIANT, false);
                    cacheHint.setPadding(ui.dp(14), ui.dp(4), ui.dp(14), 0);
                    content.addView(cacheHint, 0);
                });
            }
        }
        final boolean hasCache = acctHasCache && useCache;

        // 网络阶段：有缓存则超时缩短；providers/state 与额度并行，避免串行干等
        final int qTimeout = hasCache ? 9000 : MagpieApi.READ_SLOW_MS;
        final int psTimeout = hasCache ? 6000 : MagpieApi.READ_MS;
        final MagpieApi.Result[] provRef = new MagpieApi.Result[1];
        final JSONObject[] stateRef = new JSONObject[1];
        Thread psThread = new Thread(() -> {
            try {
                // 先用 ?last=1（内核内存快照，秒回）：账号卡片由 asked=1 的额度接口
                // 刷新，providers 只用来标开关状态。以前强刷时改走 providersFull
                // （全量模型表，可能十几秒），导致整页要等它，明显变慢。
                MagpieApi.Result pr = MagpieApi.providersLast(host, psTimeout);
                // ?last=1 没快照时核心返回 HTTP 200 + "null"（全新启动，或
                // 内核升级后缓存里有旧版本的 providers-state.json），pr.ok()
                // 仍是 true。以前只在 !ok() 时回退全量，导致 providersById
                // 一直为空：账号卡片拿不到 logins/keyList，展开里的
                // 「设为首选」、首选角标、停用/启用、掉线提醒全部消失。
                // 快照为空就回退全量，不再依赖 forcedVisible。
                if (pr == null || !pr.ok() || pr.json() == null) {
                    MagpieApi.Result full = MagpieApi.providersFull(host);
                    if (full != null && full.ok() && full.json() != null) {
                        pr = full;
                    }
                }
                provRef[0] = pr;
                // 现算状态：?last=1 的签到结果是旧快照，签到后看不到今天的结果
                stateRef[0] = Checkins.fetchState(host, psTimeout);
            } catch (Throwable ignored) {
            }
        }, "magpie-acct-ps");
        psThread.setDaemon(true);
        psThread.start();

        boolean asked = askQuotaNext;
        askQuotaNext = false;
        MagpieApi.Result quota = MagpieApi.quotas(host, qTimeout, asked);
        try {
            // 不再干等全量；?last=1 本来秒回，最多等 6 秒
            psThread.join(Math.min(psTimeout + 2500, 6000));
        } catch (InterruptedException ignored) {
        }

        // 有缓存时：第一次超时不报错，先改「更新较慢」，再用长超时静默重试一次
        if (!quota.ok() && acctHasCache) {
            final String why1 = quota.why();
            AppTrace.add("ui", "accounts quotas 超时重试 " + why1);
            host.post(() -> setCacheHintText("缓存 · 更新较慢，仍在刷新…"));
            MagpieApi.Result retry = MagpieApi.quotas(host, 20000, asked);
            if (retry.ok()) {
                quota = retry;
                AppTrace.add("ui", "accounts quotas 重试成功");
            } else {
                AppTrace.add("ui", "accounts quotas 重试仍失败 " + retry.why());
            }
        }

        if (!quota.ok()) {
            final String why = quota.why();
            host.post(() -> {
                if (hasCache) {
                    clearCacheHint();
                    host.toastPublic("更新超时/失败，显示缓存");
                } else {
                    failed(why);
                }
                done();
            });
            return;
        }
        // 供应商列表只是用来标「关掉的」，读不到不影响这一页
        MagpieApi.Result prov = provRef[0] != null ? provRef[0] : new MagpieApi.Result();
        Map<String, String> off = new LinkedHashMap<>();
        Map<String, JSONObject> provMap = new LinkedHashMap<>();
        if (prov.ok()) {
            JSONObject o = prov.json();
            JSONArray arr = NativeData.arr(o, "providers");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = NativeData.at(arr, i);
                if (p == null) {
                    continue;
                }
                provMap.put(NativeData.str(p, "id", ""), p);
                if (NativeData.flag(p, "off")) {
                    off.put(NativeData.str(p, "id", ""),
                            NativeData.str(p, "name", ""));
                }
            }
        }
        JSONArray q = QuotaCache.merge(quota.array());
        try {
            StringBuilder kb = new StringBuilder();
            int lim = Math.min(q.length(), 8);
            for (int i = 0; i < lim; i++) {
                JSONObject it = NativeData.at(q, i);
                if (it == null) continue;
                kb.append(NativeData.str(it, "provider", "?")).append('/')
                  .append(NativeData.str(it, "user", "")).append(';');
            }
            GatewayService.appendLog("[ui] accounts 拉取 ok=" + quota.ok()
                    + " reading=" + quota.reading + " provOk=" + prov.ok()
                    + " 合并后卡片=" + q.length() + " [" + kb + "]");
        } catch (Throwable ignored) {
        }
        // 开关状态在 /api/providers 里；顺手读回来，跟额度一起画
        Map<String, Boolean> state = new LinkedHashMap<>();
        if (prov.ok()) {
            JSONObject o = prov.json();
            JSONArray arr = NativeData.arr(o, "providers");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = NativeData.at(arr, i);
                if (p == null) {
                    continue;
                }
                String id = NativeData.str(p, "id", "");
                JSONObject acct = NativeData.obj(p, "account");
                if (acct != null) {
                    JSONArray logins = NativeData.arr(acct, "logins");
                    for (int j = 0; j < logins.length(); j++) {
                        JSONObject l = NativeData.at(logins, j);
                        if (l != null) {
                            state.put(id + "|" + NativeData.str(l, "user", ""),
                                    NativeData.flag(l, "on"));
                        }
                    }
                }
                JSONArray keys = NativeData.arr(p, "keyList");
                for (int j = 0; j < keys.length(); j++) {
                    JSONObject k = NativeData.at(keys, j);
                    if (k != null) {
                        // key 型卡片的 user 可能是 key 的 name（用户自己起的名，
                        // 如「国模」「福利」），也可能是 masked key。两个都当键存，
                        // 否则按 name 来的卡片会查不到开关状态（误显示「停用」）。
                        boolean on = NativeData.flag(k, "on");
                        String masked = NativeData.str(k, "masked", "");
                        String keyName = NativeData.str(k, "name", "");
                        if (!masked.isEmpty()) {
                            state.put(id + "|key|" + masked, on);
                        }
                        if (!keyName.isEmpty() && !keyName.equals(masked)) {
                            state.put(id + "|key|" + keyName, on);
                        }
                    }
                }
            }
        }

        // 签到状态：读不到不影响本页（额度照画，签到按钮不出现）
        JSONObject cs = stateRef[0];
        if (cs != null) {
            checkinState = cs;
        }
        // 把今日签到结果补进签到日志：quotas 每账号 checkin 是正主
        // （state 的签到数组内核不下发，只扫 state 插件成功记录会漏），
        // state + 落盘记录兜底；同账号同结果一天只记一次。
        Checkins.logQuotas(host, q, checkinState);
        Checkins.logState(host, checkinState);
        Checkins.logDisk(host, Checkins.diskRecords(host), q, checkinState);
        // 额度读取失败的账号真停自动签到（写核心账号级开关，恢复自动开回）。
        // 只认网络新数据且额度已读完、state 在手时同步，缓存/半成品不算。
        if (cs != null && !quota.reading) {
            Checkins.syncQuotaFailCheckinOff(host, q, cs);
        }

        // 等并行 usage 命中率最多 3s（已和额度/供应商请求重叠，基本不额外拖慢）
        try {
            hitThread.join(3000);
        } catch (InterruptedException ignored) {
        }
        java.util.Map<String, Double> hm = hitRef.get();
        cacheHitMap = hm == null ? java.util.Collections.<String, Double>emptyMap() : hm;

        netArrived = true;
        final boolean reading = quota.reading;
        host.post(() -> {
            // 开关状态先落地，accountRow 建卡片时要用
            onState.clear();
            onState.putAll(state);
            offProviders.clear();
            offProviders.putAll(off);
            providersById.clear();
            providersById.putAll(provMap);
            if (reading) {
                Log.i("MagpieNative", "额度还在读，稍后再问");
            }
            render(q);
            done();
            if (reading) {
                recheckLater();
            } else {
                rechecksDone();
            }
        });
    }

    // ------------------------------------------------------------------

    /** 把「缓存 · 更新中…」这类提示改成别的文案；没有提示就忽略（只改文本，不重建）。 */
    private void setCacheHintText(String s) {
        try {
            if (cacheHint != null) {
                cacheHint.setText(s);
            }
        } catch (Throwable t) {
            AppTrace.add("ui", "accounts hint !! " + t.getClass().getSimpleName());
        }
    }

    /** 安全分段构建：一段抛异常只记 AppTrace，不拖累其它（R4）。 */
    private void addSafe(LinearLayout into, String tag, java.util.concurrent.Callable<View> f) {
        try {
            View v = f.call();
            if (v != null) {
                // 强制覆盖宽高：权重 0、高度 WRAP，杜绝任何 builder 自带的 height=0+weight 生效。
                // 但**必须保留 margin**：二级账号卡靠左右缩进体现层级，之前这里把 margin
                // 一起丢掉，账号卡就铺满整行、看起来比父卡片还宽。
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        0f);
                if (v.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams old = (LinearLayout.LayoutParams) v.getLayoutParams();
                    lp.leftMargin = old.leftMargin;
                    lp.rightMargin = old.rightMargin;
                    lp.topMargin = old.topMargin;
                    lp.bottomMargin = old.bottomMargin;
                }
                into.addView(v, lp);
                AppTrace.add("ui", tag + " lp=" + lp.width + "x" + lp.height + " w=" + lp.weight);
            }
        } catch (Throwable t) {
            AppTrace.add("ui", tag + " !! " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private void render(JSONArray quotas) {
        lastQuotas = quotas;
        // 签到记录只落盘不进程内缓存，每轮渲染读一次即可
        diskCheckinRecs = Checkins.diskRecords(host);
        rebuildKeepingScroll(() -> {
            content.setOrientation(LinearLayout.VERTICAL);
            try {
                ViewGroup.LayoutParams clp = content.getLayoutParams();
                AppTrace.add("ui", "accounts content lp=" + (clp == null ? "-" : clp.width + "x" + clp.height)
                        + ((clp instanceof LinearLayout.LayoutParams)
                        ? " w=" + ((LinearLayout.LayoutParams) clp).weight : ""));
            } catch (Throwable ignored) {
            }
            content.removeAllViews();
            collapseUnits.clear();

            if (quotas == null || quotas.length() == 0) {
                addSafe(content, "accounts-empty", () -> {
                    LinearLayout b = ui.column();
                    b.setLayoutParams(new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    b.addView(emptyState());
                    b.addView(howToAdd());
                    return b;
                });
                return;
            }

            Map<String, List<JSONObject>> byProvider = new LinkedHashMap<>();
            java.util.Set<String> seenAcct = new java.util.HashSet<>();
            // 掉线（登录失效，核心明说需重新登录）的账号不再隐藏：整行保留，
            // 供应商卡变淡红并在签到状态位提醒「有账号掉线」，展开后掉线账号
            // 收起成一行「已掉线，添加同账号重登」，点它去供应商页重新登录。
            // 其它额度读取失败（超时/限流/网络）仍按原口径隐藏，不冒充掉线。
            int hiddenFailed = 0;
            JSONArray shownQuotas = new JSONArray();
            for (int i = 0; i < quotas.length(); i++) {
                JSONObject q = NativeData.at(quotas, i);
                if (q == null) {
                    continue;
                }
                String ck = NativeData.str(q, "checkinKey", "");
                String acctKey = NativeData.str(q, "provider", "") + "|"
                        + (!ck.isEmpty() ? ck
                                : NativeData.str(q, "user", "") + "|"
                                        + NativeData.str(q, "seat", "")
                                        + "|" + NativeData.str(q, "balance", "")
                                        + "|" + NativeData.arr(q, "windows")
                                                .toString());
                // 只按账号身份去重。以前还按「余额+窗口签名」去重，
                // 多账号同余额同窗口（小浣熊每号都是 300/天）时第二个
                // 账号整行被丢，签到计数和状态跟着漏。
                if (!seenAcct.add(acctKey)) {
                    continue;
                }
                if (Checkins.quotaFailed(q)
                        && !Checkins.offline(q, providersById.get(
                                NativeData.str(q, "provider", "")))) {
                    hiddenFailed++;
                    continue;
                }
                shownQuotas.put(q);
                String p = NativeData.str(q, "provider", "?");
                List<JSONObject> list = byProvider.get(p);
                if (list == null) {
                    list = new ArrayList<>();
                    byProvider.put(p, list);
                }
                list.add(q);
            }

            // 按用户长按拖动保存的顺序重排（没保存过的按接口原序排在后面）
            Map<String, List<JSONObject>> providerOrdered = applyProviderOrder(byProvider);
            // 供应商内账号按 providers 快照的账号顺序（与供应商管理页一致）
            final Map<String, List<JSONObject>> ordered = new LinkedHashMap<>();
            for (Map.Entry<String, List<JSONObject>> en : providerOrdered.entrySet()) {
                ordered.put(en.getKey(),
                        sortAccountsByProviderOrder(en.getKey(), en.getValue()));
            }
            quotaByProvider = ordered;
            // 长按卡片可拖动换位置
            content.setOnDragListener(new CardDragListener());

            final JSONArray shownFinal = shownQuotas;
            addSafe(content, "accounts-summary",
                    () -> summaryBar(shownFinal, ordered.size()));
            addSafe(content, "accounts-tools", () -> expandAllBar());
            for (Map.Entry<String, List<JSONObject>> e : ordered.entrySet()) {
                final String pid = e.getKey();
                final List<JSONObject> list = e.getValue();
                if (!hasUsageData(list) && !hasCheckinSignal(list)
                        && !checkinCapableFromState(pid)
                        && !hasOfflineAccount(list, pid)
                        && Checkins.diskCounts(diskCheckinRecs, pid)[0] == 0) {
                    continue;
                }
                addSafe(content, "accounts-pg " + pid, () -> providerGroup(pid, list));
            }

            lastProviderKeys.clear();
            lastAccountKeys.clear();
            for (Map.Entry<String, List<JSONObject>> e : ordered.entrySet()) {
                lastProviderKeys.add("prov:" + e.getKey());
                for (JSONObject q : e.getValue()) {
                    lastAccountKeys.add(accountKey(q));
                }
            }

            // 页脚提示：居中、自动换行、50% 透明度的黑（#80000000）。
            // 注意 ui.text 的第三个参数是令牌下标，直接传 ARGB 要用 ui.textColor。
            TextView foot = ui.text(
                    hiddenFailed > 0
                            ? "仅展示提供用量的供应商 · 已隐藏 " + hiddenFailed
                                    + " 个额度读取失败的账号"
                            : "仅展示提供用量的供应商",
                    12, M3.ON_SURFACE_VARIANT, false);
            foot.setGravity(Gravity.CENTER_HORIZONTAL);
            foot.setSingleLine(false);
            foot.setMaxLines(Integer.MAX_VALUE);
            foot.setPadding(ui.dp(24), ui.dp(16), ui.dp(24), 0);
            foot.setLineSpacing(ui.dp(2), 1f);
            content.addView(foot, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f));

            // R5：布局快照，便于自证
            final LinearLayout target = content;
            target.post(() -> {
                StringBuilder sb = new StringBuilder("accounts 布局: children=" + target.getChildCount()
                        + " contentH=" + target.getHeight() + " scrollY=" + scroll.getScrollY());
                for (int i = 0; i < target.getChildCount(); i++) {
                    View c = target.getChildAt(i);
                    sb.append(" #").append(i).append("=").append(c.getClass().getSimpleName())
                            .append("(").append(c.getWidth()).append("x").append(c.getHeight())
                            .append(" y=").append(c.getTop()).append("..").append(c.getBottom());
                    ViewGroup.LayoutParams lp = c.getLayoutParams();
                    if (lp != null) {
                        sb.append(" lp=").append(lp.width).append("x").append(lp.height);
                        if (lp instanceof LinearLayout.LayoutParams) {
                            sb.append(" wg=").append(((LinearLayout.LayoutParams) lp).weight);
                        }
                    }
                    sb.append(")");
                }
                AppTrace.add("ui", sb.toString());
            });
        });
    }

    private View summaryBar(JSONArray accounts, int providers) {
        // 宽度必须和下面的供应商卡一致（用户实测「上宽下小不好看」）。
        //
        // 之前用 cardWithMargin()，它把 16dp 边距设在**卡片自己**身上 —— 但
        // addSafe() 加子 view 时会用新的 MATCH_PARENT/边距 0 的 LayoutParams 覆盖掉，
        // 于是顶部卡实际是全宽贴边，而供应商卡是「外层 wrap + 内层 header 带 14dp 边距」，
        // 内层边距能活下来。所以这里照供应商卡的做法：外层容器 + 内层卡片带边距。
        LinearLayout wrap = ui.column();
        LinearLayout card = ui.card();
        card.setBackground(ui.card(18));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(ui.dp(INDENT_L1), ui.dp(5), ui.dp(INDENT_L1), ui.dp(3));
        card.setLayoutParams(clp);
        wrap.addView(card);
        LinearLayout row = ui.row();

        // 上面三格：纯读数，结构一致（大数字 + 小标签）
        row.addView(ui.stat(String.valueOf(accounts.length()), "个账号", M3.ON_SURFACE, 1f));
        row.addView(ui.stat(String.valueOf(providers), "家供应商", M3.ON_SURFACE, 1f));

        // 第三格：总积分。比原来的「0 家已关闭」有用得多——那个值几乎恒为 0，
        // 白占三分之一栏位；积分是每天都会看的数。
        QuotaAgg.Total tot = QuotaAgg.total(accounts);
        row.addView(ui.stat(tot.value, "总积分", M3.ON_SURFACE, 1f));

        card.addView(row);

        // 总积分的「剩余：xxx」单独一行，跟在三格下面。
        // 为什么不塞进 stat 的小标签：那行只有 11sp 一截宽度，写不下「剩余 1710 / 10903 积分」，
        // 单独一行反而能写全，也不会把 15/8 那两个数字的基线拉歪。
        if (!tot.note.isEmpty()) {
            TextView note = ui.text(tot.note, 12, M3.ON_SURFACE_VARIANT, false);
            note.setSingleLine(true);
            note.setEllipsize(android.text.TextUtils.TruncateAt.END);
            note.setLayoutParams(ui.matchWrap(6));
            card.addView(note);
        }

        // 下面一条状态行：状态点 + 文案 + 右对齐入口。
        // 和上面的「读数」在物理上分开，一类信息一件事。
        boolean anyOn = checkinState != null && anyCheckinOn(checkinState);
        LinearLayout bar = ui.row();
        // 右内边距比左多 9dp：整组往左挪一点，让「签到站 ›」和上面第三列
        // 「总积分」数字的左端对齐（实测截图：数字起于 693px，原按钮起于 718px）。
        bar.setPadding(ui.dp(4), ui.dp(12), ui.dp(13), ui.dp(0));

        LinearLayout autoPill = ui.row();
        autoPill.setGravity(Gravity.CENTER_VERTICAL);
        autoPill.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 999));
        autoPill.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        autoPill.setOnClickListener(v -> showCheckinSheet());
        autoPill.addView(ui.dot(anyOn ? M3.TERTIARY : M3.OUTLINE_VARIANT, 6));
        bar.addView(autoPill);
        // 状态只留左边那个点：文案去掉「已开启 / 未开启」，改成可点的「自动签到 ›」，
        // 点开就是各家供应商在核心里的自动签到开关（Checkins.setSwitch）。
        TextView sub = ui.text("自动签到", 13, M3.ON_SURFACE, false);
        LinearLayout.LayoutParams slp = ui.wrap();
        slp.leftMargin = ui.dp(6);
        autoPill.addView(sub, slp);
        bar.addView(new View(host), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));

        // ☰ 日志入口（账号日志：积分使用/签到记录）
        TextView logEntry = ui.text("日志", 13, M3.ON_SURFACE, false);
        logEntry.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 999));
        logEntry.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        LinearLayout.LayoutParams llp = ui.wrap();
        llp.leftMargin = ui.dp(14);
        logEntry.setLayoutParams(llp);
        logEntry.setOnClickListener(v -> SignCenter.show(host, ui));
        bar.addView(logEntry);

        card.addView(bar);
        return wrap;
    }

    /**
     * 自动签到弹层：每家供应商一个开关行。
     *
     * <p>上游没有总开关，每家各自一个（内置四家 + 插件型）。这里列出的
     * 是「有账号可签」的：内置四家恒列（开关本来就要有地方放），插件型
     * 只列 checkinPlugins 里报上来的。
     */
    private void showCheckinSheet() {
        if (checkinState == null) {
            host.toastPublic("读不到签到状态，稍后再试");
            return;
        }
        if (checkinSheetLoading) {
            return;
        }
        checkinSheetLoading = true;
        // 打开抽屉前重读一次 state 与供应商列表：确保用户在核心网页刚关掉的
        // 供应商绝不会因旧 providers 快照混进名单；开关显示也读核心最新值。
        host.bg(() -> {
            JSONObject st = Checkins.fetchState(host, 8000);
            JSONObject provRoot = null;
            try {
                MagpieApi.Result pr = MagpieApi.providersLast(host, 6000);
                if (pr != null && pr.ok() && pr.json() != null
                        && pr.json().optJSONArray("providers") != null) {
                    provRoot = pr.json();
                }
                if (provRoot == null) {
                    MagpieApi.Result full = MagpieApi.providersFull(host);
                    if (full != null && full.ok() && full.json() != null) {
                        provRoot = full.json();
                    }
                }
            } catch (Throwable ignored) {
            }
            final JSONObject fst = st;
            final JSONObject fpr = provRoot;
            host.post(() -> {
                checkinSheetLoading = false;
                if (fst != null) {
                    checkinState = fst;
                }
                if (fpr != null) {
                    checkinProvSnapshot = fpr;
                    JSONArray arr = fpr.optJSONArray("providers");
                    if (arr != null) {
                        Map<String, JSONObject> fresh = new LinkedHashMap<>();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject p = NativeData.at(arr, i);
                            if (p != null) {
                                fresh.put(NativeData.str(p, "id", ""), p);
                            }
                        }
                        providersById.clear();
                        providersById.putAll(fresh);
                    }
                }
                openCheckinSheetDialog();
            });
        });
    }

    private void openCheckinSheetDialog() {
        if (checkinState == null) {
            host.toastPublic("读不到签到状态，稍后再试");
            return;
        }
        Map<String, Boolean> sw = Checkins.switches(checkinState);
        java.util.List<String> order = checkinSheetVendors(sw);
        final java.util.Set<String> autoOff = shellAutoOffKeys();
        final Map<String, ToggleSwitch> live = new LinkedHashMap<>();
        SheetPanel.show(host, ui, "自动签到",
                (list, dlg) -> {
                    LinearLayout card = SheetKit.whiteCard(host, ui);
                    boolean first = true;
                    for (String vendor : order) {
                        Boolean on = switchOf(sw, vendor);
                        final String vendorKey = vendor;
                        int offN = Checkins.offAccountCount(checkinState, vendorKey,
                                quotasFor(vendorKey), autoOff);

                        if (!first) {
                            card.addView(SheetKit.divider(host, ui));
                        }
                        first = false;
                        final ToggleSwitch swv = SheetKit.tintedSwitch(host, ui,
                                on != null && on);
                        swv.setTag(offN);
                        live.put(vendor, swv);
                        LinearLayout row = SheetKit.iconRow(host, ui,
                                checkinIcon(vendor, checkinDisplayName(vendor)),
                                checkinDisplayName(vendor), null, swv);
                        row.setOnClickListener(v -> swv.setChecked(!swv.isChecked()));
                        swv.setOnCheckedChangeListener((b, checked) -> {
                            swv.setEnabled(false);
                            host.bg(() -> {
                                JSONObject[] out = {checkinState};
                                // setSwitch 直接写核心 settings.pluginCheckins（或内置两层开关），
                                // 写的就是核心 KeepPluginsCheckedIn 循环查的那个键。
                                String err = Checkins.setSwitch(host, vendor, checked, out);
                                host.post(() -> {
                                    swv.setEnabled(true);
                                    if (err != null) {
                                        swv.setChecked(!checked);
                                        host.toastPublic("设不上：" + err);
                                    } else {
                                        checkinState = out[0];
                                        host.toastPublic(nameOfVendor(vendor)
                                                + " 自动签到已" + (checked ? "开启" : "关闭"));
                                        refresh(true);
                                    }
                                });
                            });
                        });
                        card.addView(row);
                        if (offN > 0) {
                            TextView offTip = ui.text(offN + " 个账号已单独关闭（在网页供应商详情里改）",
                                    12, M3.TERTIARY, false);
                            offTip.setPadding(ui.dp(53), 0, ui.dp(12), ui.dp(8));
                            card.addView(offTip);
                        }
                    }
                    list.addView(card);
                }, SheetPanel.Opts.responsive());
    }

    private static Boolean switchOf(Map<String, Boolean> sw, String vendor) {
        if (sw == null || vendor == null) {
            return null;
        }
        if (sw.containsKey(vendor)) {
            return sw.get(vendor);
        }
        for (Map.Entry<String, Boolean> e : sw.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(vendor)) {
                return e.getValue();
            }
        }
        return null;
    }

    private String nameOfVendor(String vendor) {
        return checkinDisplayName(vendor);
    }

    /**
     * 自动签到是否「已开启」：**全部**都开着才算（爸爸定的口径）——
     * 供应商级开关（内置四家 + 插件型）和账号级开关（checkinAccounts）
     * 任何一个没开，就是「未开启自动签到」。
     * <p>为什么账号级也要算：网页后台能单独把某个账号设为「不参与每日
     * 自动签到」（settings/checkin-account），那也是一种"没开"。
     */
    private boolean anyCheckinOn(JSONObject state) {
        // 状态点只跟自动签到抽屉里显示的供应商，不检测核心全部插件
        // （有的插件已停用，不该把状态点拖灰）。
        Map<String, Boolean> sw = Checkins.switches(state);
        java.util.List<String> vendors = checkinSheetVendors(sw);
        if (vendors.isEmpty()) {
            return false;
        }
        for (String v : vendors) {
            Boolean on = sw.get(v);
            if (on == null || !on) {
                return false;
            }
            if (Checkins.offAccountCount(state, v, quotasFor(v)) > 0) {
                return false;
            }
        }
        return true;
    }

    /** 壳因额度失败自动关掉自动签到的账号 key 集合。 */
    private java.util.Set<String> shellAutoOffKeys() {
        java.util.Set<String> out = new java.util.HashSet<>();
        String pref = Prefs.quotaFailCheckinOff(host);
        if (pref != null) {
            for (String k : pref.split("\n")) {
                if (!k.trim().isEmpty()) {
                    out.add(k.trim());
                }
            }
        }
        return out;
    }

    /** 自动签到抽屉显示的供应商清单（能签 + 有已登录账号）。 */
    private java.util.List<String> checkinSheetVendors(
            Map<String, Boolean> sw) {
        java.util.List<String> order = new java.util.ArrayList<>();
        for (int i = 0; i < Checkins.BUILTIN.length; i++) {
            order.add(Checkins.BUILTIN[i][0]);
        }
        // 只列核心声明了签到能力的：checkinPlugins + checkinRelays。
        // 以前按 settings.pluginCheckins 的键列，没声明签到的插件
        // （CloudBase、Muse）也混进自动签到抽屉。
        java.util.List<String> pluginOnly = new java.util.ArrayList<>();
        for (String[] src : new String[][]{
                {"checkinPlugins", "plugin:"},
                {"checkinRelays", "relay:"}}) {
            JSONArray arr = checkinState.optJSONArray(src[0]);
            if (arr == null) {
                continue;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = NativeData.at(arr, i);
                if (o == null) {
                    continue;
                }
                String id = NativeData.str(o, "id", "");
                String key = src[1] + id;
                // 内置四家对应的插件层 id 不重复列（供应商级那行代表）
                if (!id.isEmpty() && !isInheritedPluginId(id)
                        && !order.contains(key)
                        && !pluginOnly.contains(key)) {
                    pluginOnly.add(key);
                }
            }
        }
        // 核心 checkinPlugins 数组里没出现、但 pluginCheckins 里有开关且
        // 真有签到能力的插件也列出来：小浣熊（壳滑块领取，核心不声明
        // auth.checkin）、WorkBuddy AI（继承 workbuddy 能力）。Muse /
        // CloudBase 没签到能力（isCapable=false），不会混进来。
        JSONObject st = checkinState.optJSONObject("settings");
        JSONObject pc = st == null ? null : st.optJSONObject("pluginCheckins");
        if (pc != null) {
            java.util.Iterator<String> it = pc.keys();
            while (it.hasNext()) {
                String id = it.next();
                String key = "plugin:" + id;
                if (!id.isEmpty() && !isInheritedPluginId(id)
                        && !order.contains(key)
                        && !pluginOnly.contains(key)
                        && Checkins.isCapable(checkinState, id, null)) {
                    pluginOnly.add(key);
                }
            }
        }
        order.addAll(pluginOnly);
        // 大小写归一去重：OmniAi / plugin:omniai 不重复成行
        java.util.Set<String> seenOrder = new java.util.HashSet<>();
        order.removeIf(v -> !seenOrder.add(
                Checkins.normalizeCheckinId(v).toLowerCase(java.util.Locale.US)));
        // 只显示具备自动签到且有有效账号登录的供应商
        order.removeIf(v -> !checkinHasLoggedAccount(v));
        // 用户在网页关掉的供应商（已关闭）不进自动签到名单
        order.removeIf(this::checkinProviderOff);
        // 全部账号额度读取失败的供应商不进自动签到名单
        java.util.Set<String> failedOnly =
                Checkins.quotaFailedOnlyVendors(lastQuotas);
        if (!failedOnly.isEmpty()) {
            order.removeIf(v -> failedOnly.contains(Checkins.vendorOf(
                    Checkins.normalizeCheckinId(v))));
        }
        return order;
    }

    /** 核心供应商列表里这家是否已关闭（off）：关掉的不进签到名单。 */
    private boolean checkinProviderOff(String vendor) {
        if (checkinProvSnapshot != null) {
            return Checkins.providerOff(checkinProvSnapshot, vendor);
        }
        boolean any = false;
        String[] want = Checkins.providerIdsOf(vendor);
        for (JSONObject p : providersById.values()) {
            if (p == null) {
                continue;
            }
            String pid = Checkins.normalizeCheckinId(NativeData.str(p, "id", ""));
            boolean hit = false;
            for (String w : want) {
                if (w.equalsIgnoreCase(pid)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                continue;
            }
            any = true;
            if (!NativeData.flag(p, "off")) {
                return false;
            }
        }
        return any;
    }

    /** 这家有没有有效已登录账号（checkinAccounts 或 quotas 签到行）。 */
    private boolean checkinHasLoggedAccount(String vendorKey) {
        List<JSONObject> rows = quotasFor(vendorKey);
        if (rows == null || rows.isEmpty()) {
            // 内置家 vendor 名与 provider id 不同（trae→trae-cn 等）
            String[] variants;
            switch (vendorKey) {
                case "trae": variants = new String[]{"trae-cn", "trae"}; break;
                case "minimax": variants = new String[]{"minimax-code", "minimax-code-global"}; break;
                case "qoder": variants = new String[]{"qoder", "qoder-cn"}; break;
                case "workbuddy": variants = new String[]{"workbuddy", "workbuddy-ai"}; break;
                default: variants = new String[0];
            }
            for (String v : variants) {
                rows = quotaByProvider.get(v);
                if (rows != null && !rows.isEmpty()) {
                    break;
                }
            }
        }
        if (rows != null) {
            for (JSONObject q : rows) {
                if (q != null && (q.optJSONObject("checkin") != null
                        || !NativeData.str(q, "checkinBy", "").isEmpty()
                        || !NativeData.str(q, "checkinKey", "").isEmpty())) {
                    return true;
                }
            }
        }
        JSONArray arr = checkinState.optJSONArray("checkinAccounts");
        if (arr == null) {
            return false;
        }
        String vendor = Checkins.normalizeCheckinId(vendorKey);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject a = NativeData.at(arr, i);
            if (a == null) {
                continue;
            }
            String by = NativeData.str(a, "by", "");
            if ("workbuddy".equals(vendor)) {
                if (by.isEmpty() || "workbuddy".equals(by)) {
                    return true;
                }
            } else if (vendor.equalsIgnoreCase(
                    Checkins.normalizeCheckinId(by))) {
                return true;
            }
        }
        return false;
    }

    /** 显示名与供应商名字对应（providers 快照/额度行 name 优先）。 */
    private String checkinDisplayName(String vendorKey) {
        String pid = Checkins.normalizeCheckinId(vendorKey);
        JSONObject p = providersById.get(pid);
        if (p != null) {
            String n = NativeData.str(p, "name", "");
            if (!n.isEmpty()) {
                return n;
            }
        }
        List<JSONObject> rows = quotasFor(vendorKey);
        if (rows != null) {
            for (JSONObject q : rows) {
                String n = NativeData.str(q, "name", "");
                if (!n.isEmpty()) {
                    return n;
                }
            }
        }
        return vendorKey.startsWith("plugin:")
                || vendorKey.startsWith("relay:")
                ? NativeData.pretty(pid) : vendorTitle(vendorKey);
    }

    private List<JSONObject> quotasFor(String vendorKey) {
        if (vendorKey == null || quotaByProvider.isEmpty()) {
            return null;
        }
        List<JSONObject> l = quotaByProvider.get(vendorKey);
        if (l != null) {
            return l;
        }
        if (vendorKey.startsWith("plugin:")
                || vendorKey.startsWith("relay:")) {
            return quotaByProvider.get(
                    Checkins.normalizeCheckinId(vendorKey));
        }
        return null;
    }

    /**
     * 签到弹层一行的供应商图标：和主页账号卡/供应商管理页同一套
     * （{@link #providerIcon} 走内核 icon 字段），不再是通用人像占位。
     *
     * <p>vendor key 不是 provider id：内置四家是 vendor 名，要试它的
     * 变体 id（与 {@link Checkins#vendorOf} 的映射反过来）；插件型剥掉
     * {@code plugin:} 前缀就是 provider id。优先选 providers 快照/额度
     * 条目里真有数据的那个 id；都没有就用显示名首字母兜底。
     * 行是逐行新建、无复用，图标异步加载不会串到别的行。
     */
    private View checkinIcon(String vendor, String name) {
        String[] candidates;
        if (vendor.startsWith("plugin:") || vendor.startsWith("relay:")) {
            candidates = new String[]{Checkins.normalizeCheckinId(vendor)};
        } else {
            switch (vendor) {
                case "workbuddy":
                    candidates = new String[]{"workbuddy", "workbuddy-ai"};
                    break;
                case "trae":
                    candidates = new String[]{"trae-cn", "trae"};
                    break;
                case "minimax":
                    candidates = new String[]{"minimax-code", "minimax-code-global", "minimax"};
                    break;
                case "qoder":
                    candidates = new String[]{"qoder", "qoder-cn"};
                    break;
                default:
                    candidates = new String[]{vendor};
                    break;
            }
        }
        for (String id : candidates) {
            List<JSONObject> list = quotaByProvider.get(id);
            if (providersById.containsKey(id) || (list != null && !list.isEmpty())) {
                return providerIcon(id, list == null
                        ? java.util.Collections.emptyList() : list, 30);
            }
        }
        // 快照里没有这家（比如还没登录的内置家）：内核兜底图标名有就用，
        // 没有就首字母圆底，名字用行标题保证首字母对。
        return KernelIcons.tile(host, ui,
                KernelIcons.agentFallbackIcon(candidates[0]), name, 30);
    }

    /**
     * 这个 outcome 是不是「不可签」（不是「未签」）。
     *
     * <p>对齐上游 app.js 的 checkinRow 分支：
     * <ul>
     *   <li>{@code inactive} —— 现在没有签到活动（ZCode 免费计划就报这个）</li>
     *   <li>{@code ineligible} —— 账号不符合条件</li>
     *   <li>{@code captcha} —— 要验证码，magpie 不解</li>
     *   <li>{@code own-app} —— 得去厂商自己的 App 里签</li>
     * </ul>
     */
    private static boolean isNotCheckinable(String outcome) {
        return "inactive".equals(outcome) || "ineligible".equals(outcome)
                || "captcha".equals(outcome) || "own-app".equals(outcome);
    }

    /** 这个插件 provider id 是不是内置四家某个变体（弹层里不重复列）。 */
    private static boolean isInheritedPluginId(String id) {
        for (String[] m : new String[][]{
                {"workbuddy", "workbuddy"}, {"trae", "trae-cn"},
                {"minimax", "minimax-code"}, {"minimax", "minimax-code-global"},
                {"qoder", "qoder"}, {"qoder", "qoder-cn"}}) {
            if (m[1].equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static String vendorTitle(String vendor) {
        for (int i = 0; i < Checkins.BUILTIN.length; i++) {
            if (Checkins.BUILTIN[i][0].equals(vendor)) {
                return Checkins.VENDOR_TITLES[i];
            }
        }
        return vendor;
    }

    /** 把胶囊里那颗图标按比例缩小（账号页顶部三枚按 0.6）。 */
    /** 把胶囊里所有文字改成统一灰（图标也跟着走，避免一深一浅）。 */
    private void tintActionText(LinearLayout pill, int color) {
        if (pill == null) {
            return;
        }
        for (int i = 0; i < pill.getChildCount(); i++) {
            View v = pill.getChildAt(i);
            if (v instanceof TextView) {
                ((TextView) v).setTextColor(color);
            } else if (v instanceof android.widget.ImageView) {
                ((android.widget.ImageView) v).setColorFilter(color);
            }
        }
    }

    /**
     * 胶囊里的图标按比例缩小，并让它更靠左。
     *
     * <p>账号页顶部三枚按钮字数不同（刷新模型 4 / 全部模型 4 / 添加供应商 5），
     * 图标离左边太远时，最宽的第三枚会显得和另外两枚错位；把图标缩小并收紧
     * 左内边距和图标-文字间距，三枚的左端起点看起来就齐了。
     */
    private void scaleActionIcon(LinearLayout pill, int iconDp) {
        if (pill == null) {
            return;
        }
        // 左内边距收一点、图标-文字间距收一点
        pill.setPadding(Math.round(pill.getPaddingLeft() * 0.68f),
                pill.getPaddingTop(), pill.getPaddingRight(), pill.getPaddingBottom());
        for (int i = 0; i < pill.getChildCount(); i++) {
            View v = pill.getChildAt(i);
            if (!(v instanceof android.widget.ImageView)) {
                continue;
            }
            // 注意：actionButton 给图标设的是 WRAP_CONTENT（不是固定值），
            // 所以不能「按原宽度乘比例」——那样 width=-2 算不出结果，等于没改。
            // 这里直接按基准 15dp 乘比例写死宽高。
            int target = Math.max(1, ui.dp(iconDp));
            android.view.ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp == null) {
                lp = new LinearLayout.LayoutParams(target, target);
            }
            lp.width = target;
            lp.height = target;
            if (lp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) lp;
                llp.rightMargin = Math.round(llp.rightMargin * 0.55f);
            }
            v.setLayoutParams(lp);
            return;
        }
    }

    /** 工具栏一行：刷新模型 / 全部模型 / 添加供应商（横向可滑动）。 */
    private View expandAllBar() {
        // 天光这类「只有一个亮蓝作强调」的主题：三颗马卡龙色胶囊会跳出去，
        // 改成和概览页筛选条同一套语言——一条白条、三格、竖分割线。
        if (ui.style.segTrack) {
            return trackToolBar();
        }
        LinearLayout row = ui.row();
        // 水平也居中：三枚按钮总宽不到一屏时，整体落在屏幕正中（不是靠左）
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, ui.dp(8), 0, ui.dp(2));
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 统一精致的胶囊：主操作(刷新模型)用强调色，次操作(全部模型/展开)用描边款
        // 统一成「浅灰底 + 主色文字」的描边款（variant=1, hue=-1）：
        // 三枚不再各用一套马卡龙色，安静也一致。
        LinearLayout refreshModels = ui.actionButton(R.drawable.ic_plug, "MCP管理", 1, false, -1);
        scaleActionIcon(refreshModels, 12);
        tintActionText(refreshModels, ui.col(M3.ON_SURFACE_VARIANT));
        // 入口沿用第一次修改：MCP管理，点击进 MCP 管理页；
        // 原来的刷新模型改成长按触发，功能不丢。
        refreshModels.setOnClickListener(v -> host.startActivity(
                new android.content.Intent(host, McpManageActivity.class)));
        refreshModels.setOnLongClickListener(v -> {
            refreshModels();
            return true;
        });
        row.addView(refreshModels);

        LinearLayout allModels = ui.actionButton(R.drawable.ic_layout_dashboard, "全部模型", 1, false, -1);
        scaleActionIcon(allModels, 12);
        tintActionText(allModels, ui.col(M3.ON_SURFACE_VARIANT));
        LinearLayout.LayoutParams mlp = ui.wrap();
        mlp.leftMargin = ui.dp(8);
        allModels.setOnClickListener(v -> showAllModels());
        row.addView(allModels, mlp);

        // 添加供应商：全屏原生页（供应商/插件双标签，AddProviderActivity）
        LinearLayout addProvider = ui.actionButton(R.drawable.ic_link, "供应商", 1, false, -1);
        scaleActionIcon(addProvider, 12);
        tintActionText(addProvider, ui.col(M3.ON_SURFACE_VARIANT));
        LinearLayout.LayoutParams alp = ui.wrap();
        alp.leftMargin = ui.dp(8);
        addProvider.setOnClickListener(v -> host.startActivity(
                new android.content.Intent(host, AddProviderActivity.class)));
        row.addView(addProvider, alp);

        // 「全部展开 / 全部收起」那颗切换胶囊已按用户要求去掉：
        // 每家供应商卡片自己就有展开箭头，整页一键展开用得少，还占掉一行右侧的位置。
        // 想一键收起仍然可以再点一次底部「账号」tab（见 collapseAllOnRetap）。
        return ui.hScrollFill(row);
    }

    /**
     * 天光主题的工具栏：一条白色圆角条，三格平分，中间两根竖分割线。
     *
     * <p>和概览页的「全部供应商 | 全部模型」沿用同一套视觉（白底 + 6% 发丝边
     * + 16dp 圆角 + 22dp 圆角图标块），所以两页放一起看不出是两套东西。
     * 图标块里用中性色而不是各自的色相——这个主题里颜色只留给状态。
     */
    private View trackToolBar() {
        LinearLayout wrap = ui.column();

        LinearLayout strip = ui.row();
        strip.setGravity(Gravity.CENTER_VERTICAL);
        int p = ui.dp(4);
        strip.setPadding(p, p, p, p);
        int hair = (ui.col(M3.ON_SURFACE) & 0x00FFFFFF) | 0x0F000000;   // ≈6%
        strip.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 16f, hair, 1f));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // 和上下卡片同一条竖线
        slp.setMargins(ui.dp(INDENT_L1), ui.dp(6), ui.dp(INDENT_L1), ui.dp(2));
        strip.setLayoutParams(slp);

        // 同胶囊版：MCP管理入口，点击进页，长按仍是原刷新。
        LinearLayout refreshCell = trackAction(R.drawable.ic_plug, "MCP管理",
                v -> host.startActivity(
                        new android.content.Intent(host, McpManageActivity.class)));
        refreshCell.setOnLongClickListener(v -> {
            refreshModels();
            return true;
        });
        strip.addView(refreshCell, weight());
        strip.addView(trackSplit());
        strip.addView(trackAction(R.drawable.ic_layout_dashboard, "全部模型",
                v -> showAllModels()), weight());
        strip.addView(trackSplit());
        strip.addView(trackAction(R.drawable.ic_link, "供应商",
                v -> host.startActivity(
                        new android.content.Intent(host, AddProviderActivity.class))), weight());

        wrap.addView(strip);
        return wrap;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private View trackSplit() {
        View v = new View(host);
        v.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        // 必须显式给尺寸：裸 View 没有内容，WRAP_CONTENT 下宽高都是 0，线就看不见了
        v.setLayoutParams(new LinearLayout.LayoutParams(
                Math.max(1, ui.dp(1)), ui.dp(18)));
        return v;
    }

    /** 白条里的一格：22dp 圆角图标块 + 中性文字。 */
    private LinearLayout trackAction(int iconRes, String text, View.OnClickListener onClick) {
        LinearLayout btn = ui.row();
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8));
        btn.setClickable(true);
        btn.setFocusable(true);

        android.widget.FrameLayout chip = new android.widget.FrameLayout(host);
        chip.setBackground(ui.round(ui.col(M3.SECONDARY_CONTAINER), 8f));
        android.widget.ImageView ic = ui.icon(iconRes, M3.SECONDARY, 13f);
        chip.addView(ic, new android.widget.FrameLayout.LayoutParams(
                ui.dp(13), ui.dp(13), Gravity.CENTER));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22));
        clp.rightMargin = ui.dp(5);
        btn.addView(chip, clp);

        TextView t = ui.text(text, 12f, M3.ON_SURFACE_VARIANT, false);
        t.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btn.addView(t, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btn.setOnClickListener(onClick);
        return btn;
    }

    /**
     * 手动拉取一次各家供应商的模型表（工具栏第一枚按钮长按触发；点击
     * 进 MCP 管理页，按钮外观保持原样）。
     *
     * <p>走 {@code /api/providers?wait}：magpie 会真去问供应商（最多 8 秒），
     * 而不是只给上次缓存。完事后重读本页。
     */
    private void refreshModels() {
        host.bg(() -> {
            MagpieApi.Result r = MagpieApi.providersWait(host);
            host.post(() -> {
                if (!r.ok()) {
                    toast("刷新模型失败：" + r.why());
                    return;
                }
                toast("模型表已刷新，正在重读…");
                QuotaCache.reset();
                refresh(true);
            });
        });
    }

    /**
     * 弹出「全部模型」：按供应商分组，列出当前每个模型的显示名、
     * provider id、模型 id，以及该供应商的全收写法 {@code id/*}。
     */
    private void showAllModels() {
        host.bg(() -> {
            MagpieApi.Result r = MagpieApi.providersFull(host);
            final MagpieApi.Result res = r;
            final boolean ok = res.ok();
            final String why = ok ? null : res.why();
            // 大 JSON 在后台解析：70+ 供应商的模型表在主线程 parse 会卡顿/ANR。
            final JSONObject parsed = ok ? res.json() : null;
            host.post(() -> {
                if (!ok) {
                    toast("读不到模型列表：" + why);
                    return;
                }
                if (parsed == null) {
                    toast("模型列表解析失败");
                    return;
                }
                buildAllModelsSheet(parsed);
            });
        });
    }

    /** 全部模型弹窗（数据已在 res 里，直接建 UI）。 */
    private void buildAllModelsSheet(JSONObject o) {
        SheetPanel.show(host, ui, "全部模型",
                (list, dlg) -> {
                    JSONArray providers = NativeData.arr(o, "providers");
                    for (int i = 0; i < providers.length(); i++) {
                        JSONObject p = NativeData.at(providers, i);
                        if (p == null) {
                            continue;
                        }
                        String pid = NativeData.str(p, "id", "");
                        String pname = NativeData.str(p, "name", pid);
                        JSONArray models = NativeData.arr(p, "models");
                        list.addView(providerBlock(pid, pname, models));
                    }
                });
    }

    /** 一家供应商的模型块：标题行（显示名 + provider id + 全收写法）+ 模型行。 */
    private View providerBlock(String pid, String pname, JSONArray models) {
        LinearLayout card = SheetKit.whiteCard(host, ui);
        int pad = ui.dp(12);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = ui.matchWrap(8);
        lp.leftMargin = ui.dp(2);
        lp.rightMargin = ui.dp(2);
        card.setLayoutParams(lp);

        LinearLayout head = ui.row();
        TextView t = ui.text(pname, 15.5f, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView wild = ui.mono(pid + "/*", 12, M3.PRIMARY);
        ui.noWrap(wild);
        wild.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    host.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("magpie", pid + "/*"));
            }
            toast("已复制 " + pid + "/*");
        });
        head.addView(wild);
        card.addView(head);

        TextView pidLine = ui.mono("provider id: " + pid, 12, M3.ON_SURFACE_VARIANT);
        pidLine.setLayoutParams(ui.matchWrap(3));
        card.addView(pidLine);

        if (models.length() == 0) {
            TextView none = ui.text("（没有模型）", 12, M3.ON_SURFACE_VARIANT, false);
            none.setLayoutParams(ui.matchWrap(6));
            card.addView(none);
            return card;
        }

        boolean firstModel = true;
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = NativeData.at(models, i);
            if (m == null) {
                continue;
            }
            String mid = NativeData.str(m, "id", "?");
            String mname = NativeData.str(m, "name", "");
            if (mname.isEmpty()) {
                mname = mid;
            }
            if (!firstModel) {
                card.addView(SheetKit.divider(host, ui));
            }
            firstModel = false;
            card.addView(modelRow(pid, mname, mid, m));
        }
        return card;
    }

    /**
     * 一个模型行：上行 显示名 + 倍率 + 能力胶囊，下行 模型 id。
     * 长按复制完整引用 {@code pid/mid}。
     */
    private View modelRow(final String pid, String mname, final String mid, JSONObject m) {
        LinearLayout row = ui.column();
        row.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        row.setLayoutParams(ui.matchWrap(3));

        LinearLayout top = ui.row();

        TextView mn = ui.text(mname, 14.5f, M3.ON_SURFACE, true);
        mn.setSingleLine(true);
        mn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(mn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 倍率：rate 是「一个请求消耗套餐多少倍」；0 = 没给
        double rate = NativeData.dec(m, "rate");
        if (rate > 0) {
            TextView r = ui.mono(rateText(rate) + "×", 12, M3.PRIMARY);
            LinearLayout.LayoutParams rlp = ui.wrap();
            rlp.leftMargin = ui.dp(6);
            top.addView(r, rlp);
        }

        // 能力胶囊：免费 / 视觉 / 推理 / 生图 / 生视频
        if (NativeData.flag(m, "free")) {
            top.addView(capPill("免费", M3.TERTIARY_CONTAINER, M3.ON_TERTIARY_CONTAINER));
        }
        if (NativeData.flag(m, "images")) {
            top.addView(capPill("视觉", M3.SECONDARY_CONTAINER, M3.ON_SECONDARY_CONTAINER));
        }
        JSONArray efforts = NativeData.arr(m, "efforts");
        if (efforts.length() > 0) {
            top.addView(capPill("推理", M3.PRIMARY_CONTAINER, M3.ON_PRIMARY_CONTAINER));
        }
        String kind = NativeData.str(m, "kind", "");
        if ("image".equalsIgnoreCase(kind)) {
            top.addView(capPill("生图", M3.ERROR_CONTAINER, M3.ON_ERROR_CONTAINER));
        } else if ("video".equalsIgnoreCase(kind)) {
            top.addView(capPill("生视频", M3.ERROR_CONTAINER, M3.ON_ERROR_CONTAINER));
        }

        row.addView(top);

        TextView mi = ui.mono(mid, 12, M3.ON_SURFACE_VARIANT);
        mi.setSingleLine(true);
        mi.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mi.setLayoutParams(ui.matchWrap(2));
        row.addView(mi);

        row.setOnLongClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    host.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("magpie", pid + "/" + mid));
            }
            toast("已复制 " + pid + "/" + mid);
            return true;
        });
        return row;
    }

    private View capPill(String s, int bg, int fg) {
        TextView t = ui.text(s, 9.5f, fg, true);
        t.setBackground(ui.round(ui.col(bg), 999));
        ui.noWrap(t);
        int px = ui.dp(6), py = ui.dp(2);
        t.setPadding(px, py, px, py);
        LinearLayout.LayoutParams lp = ui.wrap();
        lp.leftMargin = ui.dp(4);
        t.setLayoutParams(lp);
        return t;
    }

    private String rateText(double rate) {
        if (rate >= 100) {
            return String.valueOf(Math.round(rate));
        }
        String s = String.format(java.util.Locale.US, "%.2f", rate);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private void toast(String s) {
        android.widget.Toast.makeText(host, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    private String accountKey(JSONObject q) {
        return "acct:" + NativeData.str(q, "provider", "") + "|"
                + NativeData.str(q, "user", "") + "|"
                + NativeData.str(q, "alias", "");
    }

    // ------------------------------------------------------------------
    // 一级：供应商
    // ------------------------------------------------------------------

    /** 按 Prefs 里保存的顺序重排；保存里没有的保持接口原序排在后面。 */
    private Map<String, List<JSONObject>> applyProviderOrder(
            Map<String, List<JSONObject>> in) {
        String saved = Prefs.providerOrder(host);
        if (saved == null || saved.trim().isEmpty()) {
            return in;
        }
        java.util.List<String> order = new java.util.ArrayList<>();
        for (String x : saved.split(",")) {
            String k = x.trim();
            if (!k.isEmpty()) {
                order.add(k);
            }
        }
        Map<String, List<JSONObject>> out = new LinkedHashMap<>();
        for (String pid : order) {
            List<JSONObject> l = in.get(pid);
            if (l != null) {
                out.put(pid, l);
            }
        }
        for (Map.Entry<String, List<JSONObject>> e : in.entrySet()) {
            if (!out.containsKey(e.getKey())) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /** 拖动排序手柄：竖排三条短线，28dp 方形触摸区。 */
    private View dragHandle(final String id) {
        LinearLayout h = new LinearLayout(host);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setGravity(Gravity.CENTER);
        for (int i = 0; i < 3; i++) {
            View line = new View(host);
            GradientDrawable g = new GradientDrawable();
            g.setColor(ui.col(M3.ON_SURFACE_VARIANT));
            g.setCornerRadius(ui.dp(1));
            line.setBackground(g);
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(ui.dp(13), ui.dp(2));
            if (i > 0) {
                lp.topMargin = ui.dp(3);
            }
            h.addView(line, lp);
        }
        h.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                v.setPressed(true);
                beginDrag(v, id);
            }
            return true;   // 消费：手柄不参与滚动，也不触发卡片折叠
        });
        return h;
    }

    private LinearLayout.LayoutParams handleLp() {
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(ui.dp(28), ui.dp(34));
        lp.leftMargin = ui.dp(4);
        lp.gravity = Gravity.CENTER_VERTICAL;
        return lp;
    }

    /** 真正开始拖动：先收起所有展开卡片并记住状态，再用「缩小到 50% 的卡片」当跟手影子。 */
    private void beginDrag(View v, String id) {
        View card = cardById(id);
        if (card == null) {
            return;
        }
        draggingProvider = id;
        v.setPressed(false);
        saveAndCollapseAll();                 // 记住展开状态并就地全部收起
        // 收起后立刻按新高度量一次，影子才是收起态的卡片（不是展开态大卡）
        try {
            int w = card.getWidth();
            if (w > 0) {
                card.measure(
                        View.MeasureSpec.makeMeasureSpec(w,
                                View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0,
                                View.MeasureSpec.UNSPECIFIED));
            }
        } catch (Throwable ignored) {
        }
        card.setAlpha(0.28f);                 // 原位留一个浅色占位，表示「这张被提起来了」
        card.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        try {
            android.content.ClipData data =
                    android.content.ClipData.newPlainText("prov", id);
            // 自定义影子：卡片画成 50%，触摸点落在影子底部 → 卡片显示在手指上方
            View.DragShadowBuilder shadow = new HalfCardShadow(card);
            card.startDragAndDrop(data, shadow, null, 0);
        } catch (Throwable t) {
            draggingProvider = null;
            card.setAlpha(1f);
            card.setLayerType(View.LAYER_TYPE_NONE, null);
            restoreExpand();
        }
    }

    /**
     * 拖动影子：把来源卡片按 50% 画出来，触摸点定在影子底边中点，
     * 于是卡片整体浮在手指上方一点，跟手且不会挡住指尖。
     */
    private static final class HalfCardShadow extends View.DragShadowBuilder {
        private final View src;
        private final int w, h;
        HalfCardShadow(View v) {
            super(v);
            src = v;
            int vw = v.getMeasuredWidth() > 0
                    ? v.getMeasuredWidth() : v.getWidth();
            int vh = v.getMeasuredHeight() > 0
                    ? v.getMeasuredHeight() : v.getHeight();
            w = Math.max(1, Math.round(vw * 0.5f));
            h = Math.max(1, Math.round(vh * 0.5f));
        }
        @Override
        public void onProvideShadowMetrics(Point shadowSize, Point shadowTouchPoint) {
            shadowSize.set(w, h);
            // 手指在影子底部中央 → 卡片在手指上方
            shadowTouchPoint.set(w / 2, h);
        }
        @Override
        public void onDrawShadow(Canvas canvas) {
            // 原位占位把卡片设成了半透明；影子要清晰，画的时候临时恢复不透明。
            float oldAlpha = src.getAlpha();
            src.setAlpha(1f);
            canvas.save();
            canvas.scale(0.5f, 0.5f);
            src.draw(canvas);
            canvas.restore();
            src.setAlpha(oldAlpha);
        }
    }

    /**
     * 拖动前记住所有展开状态，然后就地收起所有 provider / 账号卡。
     * 直接操作渲染时登记的 Collapse.Unit（箭头+body+teaser 一起切），
     * 不按视图层级猜结构；Prefs 里的展开状态不动，松手恢复。
     */
    private void saveAndCollapseAll() {
        dragSavedExpand.clear();
        for (java.util.Map.Entry<String, Collapse.Unit> e
                : collapseUnits.entrySet()) {
            boolean on = e.getValue().expanded;
            dragSavedExpand.put(e.getKey(), on);
            if (on) {
                e.getValue().set(false);
            }
        }
        // 登记表之外的 key（理论上没有）也按 Prefs 记一份，恢复时写回
        for (String k : lastProviderKeys) {
            if (!dragSavedExpand.containsKey(k)) {
                dragSavedExpand.put(k, Collapse.expanded(host, k, false));
            }
        }
        for (String k : lastAccountKeys) {
            if (!dragSavedExpand.containsKey(k)) {
                dragSavedExpand.put(k, Collapse.expanded(host, k, false));
            }
        }
        content.requestLayout();
    }

    /** 松手后把拖动前展开的卡片全部恢复展开（就地展开 + 写回 Prefs）。 */
    private void restoreExpand() {
        for (java.util.Map.Entry<String, Boolean> e
                : dragSavedExpand.entrySet()) {
            if (!e.getValue()) {
                continue;
            }
            Collapse.Unit unit = collapseUnits.get(e.getKey());
            if (unit != null) {
                unit.set(true);
            }
            Collapse.setExpanded(host, e.getKey(), true);
        }
        dragSavedExpand.clear();
        content.requestLayout();
    }

    /** 拖动中被提起的那张卡片（provider id）。 */
    private String draggingProvider;

    /** 拖动前所有 provider / 账号卡片的展开状态（key → 是否展开），松手后恢复。 */
    private final java.util.Map<String, Boolean> dragSavedExpand = new java.util.LinkedHashMap<>();
    /** 换位动画进行中：避免一次拖动叠多个动画。 */
    private boolean swapAnimating;
    private ValueAnimator swapAnim;
    private View swapA, swapB;
    /** 手指在 content 坐标系里的 Y（DragEvent.getY），边缘滚动要用。 */
    private float lastDragY;
    private boolean dragEdgeRunning;
    /**
     * 边缘自动滚动：手指拖到屏幕上/下沿时列表自己滚，手指不动也
     * 继续把上面的卡片逐个挤下来。以前没有这个，下面的卡最多只能
     * 拖到当前屏幕最上面那张的位置，再往上就没卡可换了。
     */
    private final Runnable dragEdgeTick = new Runnable() {
        @Override
        public void run() {
            if (draggingProvider == null) {
                dragEdgeRunning = false;
                return;
            }
            int viewportH = scroll.getHeight();
            if (viewportH > 0) {
                float fingerViewport = lastDragY - scroll.getScrollY();
                int edge = ui.dp(84);
                // 底栏是悬浮胶囊盖在内容上，scroll 视口铺到屏幕底边：
                // 手指能到的可见下沿在底栏上方约 bottomInset 处，
                // 下边缘区必须把这段算进去，否则往下拖永远触发不了
                // 自动滚动（往上拖没这个问题）。真机反馈：下拖遗漏。
                int edgeBottom = edge + NativeHome.bottomInset(ui);
                int dy = 0;
                if (fingerViewport < edge && scroll.getScrollY() > 0) {
                    float f = Math.max(0f,
                            Math.min(1f, (edge - fingerViewport) / edge));
                    dy = -Math.max(ui.dp(4), Math.round(ui.dp(16) * f));
                } else if (fingerViewport > viewportH - edgeBottom) {
                    float f = Math.max(0f, Math.min(1f,
                            (fingerViewport - (viewportH - edgeBottom))
                                    / edgeBottom));
                    dy = Math.max(ui.dp(4), Math.round(ui.dp(16) * f));
                }
                if (dy != 0) {
                    int before = scroll.getScrollY();
                    scroll.scrollBy(0, dy);
                    // 手指屏幕位置没变，content 坐标随滚动量平移
                    lastDragY += scroll.getScrollY() - before;
                }
            }
            trySwapAt(lastDragY);
            scroll.postDelayed(this, 16);
        }
    };

    private void startDragEdge() {
        if (!dragEdgeRunning) {
            dragEdgeRunning = true;
            scroll.postDelayed(dragEdgeTick, 16);
        }
    }

    private void stopDragEdge() {
        dragEdgeRunning = false;
        scroll.removeCallbacks(dragEdgeTick);
    }

    /**
     * 手指在 y 处时该不该换位：只和相邻那张卡换（逐个挤），
     * 且手指要越过相邻卡的中线才换，避免来回抖。换完动画结束
     * 会再拿 lastDragY 评估一次，手指停在上沿也能一张张往上走。
     */
    private void trySwapAt(float y) {
        if (draggingProvider == null || swapAnimating) {
            return;
        }
        View mine = cardById(draggingProvider);
        if (mine == null) {
            return;
        }
        int mineIdx = content.indexOfChild(mine);
        View hit = cardAt(y);
        int dir;
        if (hit != null && hit != mine) {
            dir = content.indexOfChild(hit) > mineIdx ? 1 : -1;
        } else if (hit == mine) {
            return;
        } else {
            float center = (mine.getTop() + mine.getBottom()) / 2f;
            if (y == center) {
                return;
            }
            dir = y > center ? 1 : -1;
        }
        View target = null;
        for (int i = mineIdx + dir; i >= 0
                && i < content.getChildCount(); i += dir) {
            Object tag = content.getChildAt(i).getTag();
            if (tag instanceof String
                    && ((String) tag).startsWith("prov:")) {
                target = content.getChildAt(i);
                break;
            }
        }
        if (target == null) {
            return;
        }
        float targetCenter = (target.getTop() + target.getBottom()) / 2f;
        if (dir < 0 && y > targetCenter) {
            return;
        }
        if (dir > 0 && y < targetCenter) {
            return;
        }
        swapViewsAnimated(mine, target);
    }

    /**
     * 按住拖动手柄 → 拖着换位置。
     *
     * <p>只交换「供应商卡片」彼此的位置，summary / 工具条 / 页脚不动。
     * 松手后把当前顺序存进 Prefs，并恢复拖动前的展开状态。
     */
    private final class CardDragListener implements View.OnDragListener {
        @Override
        public boolean onDrag(View v, android.view.DragEvent e) {
            switch (e.getAction()) {
                case android.view.DragEvent.ACTION_DRAG_STARTED:
                    return true;
                case android.view.DragEvent.ACTION_DRAG_LOCATION: {
                    if (draggingProvider == null) {
                        return true;
                    }
                    lastDragY = e.getY();
                    startDragEdge();
                    trySwapAt(lastDragY);
                    return true;
                }
                case android.view.DragEvent.ACTION_DRAG_ENDED: {
                    stopDragEdge();
                    View mine = draggingProvider == null
                            ? null : cardById(draggingProvider);
                    if (mine != null) {
                        mine.setAlpha(1f);
                        mine.setLayerType(View.LAYER_TYPE_NONE, null);
                    }
                    draggingProvider = null;
                    // 收尾正在进行的换位动画：立刻落定，顺序与视觉一致
                    commitSwap();
                    restoreExpand();
                    saveCurrentOrder();
                    return true;
                }
                default:
                    return true;
            }
        }
    }

    /** 拖动位置 y 落在哪张供应商卡片上。 */
    private View cardAt(float y) {
        for (int i = 0; i < content.getChildCount(); i++) {
            View c = content.getChildAt(i);
            Object tag = c.getTag();
            if (!(tag instanceof String) || !((String) tag).startsWith("prov:")) {
                continue;
            }
            float top = c.getTop();
            float bottom = c.getBottom();
            if (y >= top && y <= bottom) {
                return c;
            }
        }
        return null;
    }

    private View cardById(String pid) {
        for (int i = 0; i < content.getChildCount(); i++) {
            View c = content.getChildAt(i);
            if (("prov:" + pid).equals(c.getTag())) {
                return c;
            }
        }
        return null;
    }

    /**
     * 带动画的换位：其它卡片用 translationY 平滑「让位」，动画结束才真正交换
     * 并清零位移。这样就不是 remove/add 的跳帧，而是看得见的让步动画。
     */
    private void swapViewsAnimated(View a, View b) {
        if (swapAnimating || a == null || b == null) {
            return;
        }
        int ia = content.indexOfChild(a);
        int ib = content.indexOfChild(b);
        if (ia < 0 || ib < 0 || ia == ib) {
            return;
        }
        final float da = b.getTop() - a.getTop();
        final float db = a.getTop() - b.getTop();
        swapA = a;
        swapB = b;
        swapAnimating = true;
        // 被提起的卡片保持半透明浮动，让位动画由下方这两张真实 view 完成
        swapAnim = ValueAnimator.ofFloat(0f, 1f).setDuration(150);
        swapAnim.addUpdateListener(an -> {
            float f = (float) an.getAnimatedValue();
            a.setTranslationY(da * f);
            b.setTranslationY(db * f);
        });
        swapAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator an) {
                commitSwap();
            }

            @Override
            public void onAnimationCancel(android.animation.Animator an) {
                commitSwap();
            }
        });
        swapAnim.start();
    }

    /** 落定换位：真正交换位置并清掉位移（动画结束或拖动结束时调用，幂等）。 */
    private void commitSwap() {
        if (swapAnim != null) {
            swapAnim.removeAllUpdateListeners();
            swapAnim.removeAllListeners();
            swapAnim.cancel();
            swapAnim = null;
        }
        if (swapA != null && swapB != null) {
            swapViews(swapA, swapB);
            swapA.setTranslationY(0f);
            swapB.setTranslationY(0f);
            swapA = null;
            swapB = null;
        }
        swapAnimating = false;
        // 还在拖：拿手指当前位置再评估一次，逐个把卡片挤下去/顶上来
        if (draggingProvider != null) {
            content.post(() -> trySwapAt(lastDragY));
        }
    }

    /** 交换两个 view 在父容器里的位置（ViewGroup 没有现成的 swap）。 */
    private void swapViews(View a, View b) {
        int ia = content.indexOfChild(a);
        int ib = content.indexOfChild(b);
        if (ia < 0 || ib < 0 || ia == ib) {
            return;
        }
        content.removeViewAt(Math.max(ia, ib));
        content.removeViewAt(Math.min(ia, ib));
        int first = Math.min(ia, ib);
        content.addView(ia < ib ? b : a, first);
        content.addView(ia < ib ? a : b, first + 1);
    }

    /** 把当前卡片顺序写进 Prefs（只记 provider id）。 */
    private void saveCurrentOrder() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < content.getChildCount(); i++) {
            Object tag = content.getChildAt(i).getTag();
            if (tag instanceof String && ((String) tag).startsWith("prov:")) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(((String) tag).substring(5));
            }
        }
        if (sb.length() > 0) {
            Prefs.setProviderOrder(host, sb.toString());
        }
    }

    /** 这家有没有签到信号（checkin 记录 / checkinBy / checkinKey）。 */
    private static boolean hasCheckinSignal(List<JSONObject> list) {
        if (list == null) {
            return false;
        }
        for (JSONObject q : list) {
            if (q != null && (q.optJSONObject("checkin") != null
                    || !NativeData.str(q, "checkinBy", "").isEmpty()
                    || !NativeData.str(q, "checkinKey", "").isEmpty())) {
                return true;
            }
        }
        return false;
    }

    /** 插件提供用量接口（有 balance 或 windows）才在壳子上显示。 */
    private static boolean hasUsageData(List<JSONObject> list) {
        if (list == null) {
            return false;
        }
        for (JSONObject q : list) {
            if (q == null) {
                continue;
            }
            if (!NativeData.str(q, "balance", "").isEmpty()
                    || NativeData.arr(q, "windows").length() > 0) {
                return true;
            }
        }
        return false;
    }

    /** 这家掉线（登录失效，需要重新登录）的账号数。 */
    private int offlineCount(List<JSONObject> list, String providerId) {
        int n = 0;
        JSONObject pobj = providersById.get(providerId);
        if (list != null) {
            for (JSONObject q : list) {
                if (q != null && Checkins.offline(q, pobj)) {
                    n++;
                }
            }
        }
        return n;
    }

    private boolean hasOfflineAccount(List<JSONObject> list, String providerId) {
        return offlineCount(list, providerId) > 0;
    }

    private View providerGroup(String providerId, List<JSONObject> list) {
        LinearLayout wrap = ui.column();
        // 供长按拖动识别（CardDragListener 只搬带这个 tag 的子 view）
        wrap.setTag("prov:" + providerId);
        String key = "prov:" + providerId;
        boolean expanded = Collapse.expanded(host, key, false);

        String name = NativeData.pretty(providerId);
        for (JSONObject q : list) {
            String n = NativeData.str(q, "name", "");
            if (!n.isEmpty()) {
                name = n;
                break;
            }
        }

        // ---- 供应商标题卡（一级卡片：标题行 + 底部总使用进度条）----
        // 外层用 column：进度条要贴在卡片底部（和概览页「账号额度」一致），
        // 标题行本身仍是横向 row，结构不变，折叠/点击都挂在 header 上。
        LinearLayout header = ui.column();
        int offlineN = offlineCount(list, providerId);
        GradientDrawable hbg;
        if (offlineN > 0) {
            // 有账号掉线：卡片底色淡红（ERROR_CONTAINER），细红描边
            hbg = ui.roundStroke(ui.col(M3.ERROR_CONTAINER), 18f,
                    (ui.col(M3.ERROR) & 0x00FFFFFF) | 0x66000000, 1f);
        } else {
            hbg = ui.card(18);
        }
        ui.clickable(header, hbg);
        if (ui.style.elevationDp > 0) {
            header.setElevation(ui.dp(ui.style.elevationDp));
        } else {
            header.setElevation(0);
        }
        LinearLayout headerRow = ui.row();
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(ui.dp(6), ui.dp(13), ui.dp(12), ui.dp(13));
        header.addView(headerRow, ui.matchWrap(0));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(ui.dp(INDENT_L1), ui.dp(5), ui.dp(INDENT_L1), ui.dp(3));
        header.setLayoutParams(hlp);

        TextView arrow = ui.text("", 13, M3.ON_SURFACE_VARIANT, false);
        arrow.setGravity(Gravity.CENTER);
        headerRow.addView(arrow, new LinearLayout.LayoutParams(ui.dp(16), ui.dp(22)));

        // 供应商图标：magpie 那套 logo（打包成 PNG），没有就画首字母圆底
        headerRow.addView(providerIcon(providerId, list, 34), iconLp(34, 2, 0));

        LinearLayout titleBox = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(8);
        headerRow.addView(titleBox, tlp);

        TextView title = ui.text(name, 15.5f, M3.ON_SURFACE, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleBox.addView(title);

        // 这一家合计**不放在标题列里**：标题列被签到胶囊和拖动手柄挤窄，
        // 单行 + ellipsize 会把「2 个账号 · 总积分 2046.51 / 9995 积分」
        // 截成「2 个账号 · 总积分 2046.…」。改成下面独占一整行的 quotaLine。

        if (offProviders.containsKey(providerId)) {
            LinearLayout.LayoutParams olp = ui.wrap();
            olp.rightMargin = ui.dp(4);
            headerRow.addView(ui.pill("已关闭", M3.ERROR_CONTAINER, M3.ON_ERROR_CONTAINER), olp);
        }

        // 签到按钮：这家有可签账号时出现。今天未签=主色「签到」，已签=灰「已签到」。
        // 有账号掉线时，这个位置改成红色提醒「有账号掉线」（掉线账号单独显示在展开区）。
        if (offlineN > 0) {
            TextView offPill = shrinkCheckinPill(ui.pillColor("有账号掉线",
                    Pastel.fill(host, Pastel.ROSE, 0x40), ui.col(M3.ERROR)));
            LinearLayout.LayoutParams olp = ui.wrap();
            olp.rightMargin = ui.dp(4);
            headerRow.addView(offPill, olp);
        } else {
            addCheckinButton(headerRow, providerId, list);
        }

        // ---- 二级：账号列表（缩进，一眼能看出是这家的子项）----
        LinearLayout body = ui.column();
        for (final JSONObject q : list) {
            final boolean onlyOne = list.size() == 1;
            addSafe(body, "accounts-row " + accountKey(q), () -> accountRow(q, onlyOne));
        }

        Collapse.Unit provUnit = new Collapse.Unit(arrow, body, null,
                draggingProvider != null ? false : expanded);
        collapseUnits.put(key, provUnit);
        Collapse.wire(host, headerRow, provUnit, key);

        // 拖动手柄（右侧 ≡）：只有按住它才能拖动卡片排序。
        //
        // 为什么不做「长按卡片 2 秒」：ScrollView 会在判定滚动后抢走事件，
        // 子 View 再也收不到 MOVE/UP。于是「手指按住卡片下滑、但列表已经到顶
        // 滚不动」这种情形无法和「真要长按」区分——scrollY 不变、isPressed
        // 还是 true，2 秒后照样误触发。手柄是一个独立的 28dp 触摸区，
        // 滑动列表时手指不会落在它上面，从根上消除误触。
        final String dragId = providerId;
        headerRow.addView(dragHandle(dragId), handleLp());

        // 总使用进度条：**条走剩余**（剩余越多越满），颜色按剩余分四档，
        // 耗尽时缩成一个红点。和概览页「账号额度」卡同一个 ui.quotaBar(remaining)。
        // 这家合计独占一行（可换行到两行），用标题下方的空白，不再被挤掉
        // 先算「有没有进度条」：无上限的供应商（只有「余额 400 积分」这种）返回 -1，
        // 那时不画条，卡片底部就只剩这行字——所以要自己留出和进度条一样的下边距，
        // 否则文字会贴到卡片边缘（用户实测 OmniAI 那张）。
        double leftPct = QuotaAgg.headlineLeft(list);

        LinearLayout quotaBox = ui.column();
        // 注意 matchWrap(int) 设的是**上边距**，要贴底留白必须显式设 bottomMargin。
        LinearLayout.LayoutParams qlp = ui.matchWrap(0);
        if (leftPct < 0) {
            qlp.bottomMargin = ui.dp(11);   // 和进度条离底边的距离一致
        }
        qlp.leftMargin = ui.dp(14);
        qlp.rightMargin = ui.dp(14);
        quotaBox.setLayoutParams(qlp);
        TextView total = ui.text(QuotaAgg.totalLine(list), 12,
                M3.ON_SURFACE_VARIANT, false);
        total.setMaxLines(2);
        total.setLineSpacing(ui.dp(1), 1f);
        total.setEllipsize(android.text.TextUtils.TruncateAt.END);
        quotaBox.addView(total);
        header.addView(quotaBox);

        // 有进度条时才画（leftPct 上面已经算过）
        if (leftPct >= 0) {
            LinearLayout barBox = ui.column();
            LinearLayout.LayoutParams blp = ui.matchWrap(0);
            blp.leftMargin = ui.dp(14);
            blp.rightMargin = ui.dp(14);
            blp.bottomMargin = ui.dp(11);
            barBox.setLayoutParams(blp);
            barBox.addView(ui.quotaBar(leftPct, leftPct, Ui.PROVIDER_BAR_DP));
            header.addView(barBox);
        }

        // 账号列表收进供应商卡内部，不脱离卡片；每个账号自己的小卡保留
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp2.leftMargin = ui.dp(8);
        blp2.rightMargin = ui.dp(8);
        blp2.bottomMargin = ui.dp(8);
        body.setLayoutParams(blp2);
        header.addView(body);
        wrap.addView(header);
        return wrap;
    }

    /**
     * 供应商卡右侧的签到按钮。
     *
     * <p>判定链：没读到签到状态 / 这家没有可签账号（checkinAccounts 无记录）→
     * 不出现；今天已签（outcome claimed/done 且 day=北京时间今天）→ 灰胶囊
     * 「已签到」；否则主色胶囊「签到」，点了即调 POST /api/usage/&lt;vendor&gt;-checkin
     * （插件型 /api/usage/plugin-checkin）。结果 toast：成功带签到结果条数，
     * 失败带原因（captcha/own-app 这些特殊情况上游在 msg 里说）。
     */
    /** JSONObject 里有没有这个键（大小写不敏感：ZCode/zcode 是同一家）。 */
    /**
     * 这家有没有签到能力：只认核心声明（checkinPlugins/checkinRelays）
     * + 内置四家 + 小浣熊，与日志侧 isCapable 同一口径。以前还拿
     * pluginCheckins 开关键、checkinAccounts 清单当证据，没声明签到
     * 的插件也混进来，主页和日志两边对不上。
     */
    private boolean checkinCapableFromState(String providerId) {
        return checkinState != null
                && Checkins.isCapable(checkinState, providerId, null);
    }

    /**
     * 待签到标签带上今天的失败状态：需验证码/失败要让用户一眼看到，
     * 不能只显示「待签到」装作什么都没发生（2026-12-31 实测：
     * 徐姐 captcha 后 timeout，卡上只有待签到）。
     */
    private static String pendingLabel(String outcome, boolean today) {
        if (today && "captcha".equals(outcome)) {
            return "待签到·需验证码";
        }
        if (today && "failed".equals(outcome)) {
            return "待签到·失败";
        }
        if (today && "action_required".equals(outcome)) {
            return "待签到·需手动";
        }
        return "待签到";
    }

    /** 不可签状态的人话标签（供应商卡胶囊与账号卡标签共用）。 */
    private static String naLabel(String outcome) {
        if ("inactive".equals(outcome)) {
            return "今日无活动";
        }
        if ("ineligible".equals(outcome)) {
            return "不满足条件";
        }
        if ("own-app".equals(outcome)) {
            return "需官方App签到";
        }
        return "今日无签到";
    }

    /** 卡片头签到胶囊比通用 pill 小一号：字 13→11.5、内边距 16/8→11/5。 */
    private TextView shrinkCheckinPill(TextView pill) {
        pill.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                ui.spPx(11.5f));
        pill.setPadding(ui.dp(11), ui.dp(5), ui.dp(11), ui.dp(5));
        return pill;
    }

    /** 「今日无活动」这类无事状态胶囊再小一号：字 10.5、内边距 8/3、去字体内边距。 */
    private TextView tinyNaPill(TextView pill) {
        pill.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                ui.spPx(10.5f));
        pill.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
        pill.setIncludeFontPadding(false);
        return pill;
    }

    private void addCheckinButton(LinearLayout header, String providerId,
                                  List<JSONObject> list) {
        // 签到状态的正主：/api/usage/quotas 每个账号的 checkin 字段。
        // checkinState 没读到（慢/失败）时也不能整排胶囊消失——以前
        // 这里直接 return，state 一慢所有供应商的签到状态全漏。
        // 能力判定四路任一命中就算能签：quotas 行信号、state 插件
        // 声明/账号清单、落盘 plugin-checkin.json 记录。
        String today = Checkins.todayBeijing();
        int total = 0;
        int doneCount = 0;
        int notApplicable = 0;
        String naOutcome = "";
        boolean capable = checkinCapableFromState(providerId);
        if (list != null) {
            for (JSONObject q : list) {
                if (q == null) {
                    continue;
                }
                JSONObject c = q.optJSONObject("checkin");
                boolean signal = c != null
                        || !NativeData.str(q, "checkinBy", "").isEmpty()
                        || !NativeData.str(q, "checkinKey", "").isEmpty();
                if (!signal) {
                    continue;
                }
                capable = true;
                total++;
                String outcome = c == null ? ""
                        : NativeData.str(c, "outcome", "");
                String day = c == null ? ""
                        : NativeData.str(c, "day", "");
                if (!today.equals(day)) {
                    // quotas 行是昨天的记录/还没记录：落盘里今天的结果补上
                    Checkins.harvestQuota(host, q);
                    String diskOutcome = Checkins.diskOutcomeFor(host,
                            diskCheckinRecs, providerId,
                            NativeData.str(q, "checkinKey", ""),
                            NativeData.str(q, "user", ""),
                            Checkins.quotaVariants(q));
                    if (diskOutcome != null) {
                        outcome = diskOutcome;
                        day = today;
                    }
                }
                if (today.equals(day) && isNotCheckinable(outcome)
                        && !"captcha".equals(outcome)) {
                    notApplicable++;
                    if (naOutcome.isEmpty()) {
                        naOutcome = outcome;
                    }
                    continue;
                }
                // 已签判定：day 是今天 且 outcome claimed/done，不看 again。
                // captcha 不是已签，要显示「签到」让用户点。
                if (today.equals(day) && Checkins.isDoneOutcome(outcome)) {
                    doneCount++;
                }
            }
        }
        int[] disk = Checkins.diskCounts(diskCheckinRecs, providerId);
        if (disk[0] > 0) {
            capable = true;
        }
        // state 已读到且这家没声明签到能力（CloudBase/Muse 这类）：
        // quotas 行带 checkin 字段也不显示签到状态。
        if (checkinState != null
                && !Checkins.isCapable(checkinState, providerId, null)) {
            return;
        }
        if (!capable) {
            return;
        }
        if (total == 0) {
            // 能签但 quotas 行还没带 checkin 字段（插件今天还没跑过）：
            // 以落盘计数为准，没有落盘就按账号数显示「签到」待办，
            // 不能因为没记录就把状态藏起来。
            if (disk[0] > 0) {
                total = disk[0];
                doneCount = disk[1];
                notApplicable = disk[2];
            } else {
                total = list == null ? 0 : list.size();
            }
        }
        int need = total - notApplicable;
        if (need <= 0) {
            // 全部账号今日无签到活动/不满足条件：不给可点按钮，
            // 但状态胶囊要显示——藏起来就是「签到状态遗漏」。
            if (total <= 0) {
                return;
            }
            // 「今日无活动」是无事状态，字色再淡一档（OUTLINE），整体再小一号，不抢眼
            TextView na = tinyNaPill(ui.pill(naLabel(naOutcome),
                    M3.SURFACE_CONTAINER_HIGH,
                    "inactive".equals(naOutcome)
                            ? M3.OUTLINE : M3.ON_SURFACE_VARIANT));
            LinearLayout.LayoutParams nlp = ui.wrap();
            nlp.rightMargin = ui.dp(4);
            header.addView(na, nlp);
            return;
        }
        String status = doneCount >= need ? "done" : "due";
        final int fTotal = need;
        final int fDone = Math.min(doneCount, need);
        if (checkinBusy.contains(providerId)) {
            TextView busy = shrinkCheckinPill(ui.pill("签到中…",
                    M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE_VARIANT));
            LinearLayout.LayoutParams blp = ui.wrap();
            blp.rightMargin = ui.dp(4);
            header.addView(busy, blp);
            return;
        }
        if ("done".equals(status)) {
            // 已签到：灰胶囊
            String doneLabel = fTotal > 0
                    ? ("已签到" + fDone + "/" + fTotal) : "已签到";
            TextView done = shrinkCheckinPill(ui.pillColor(doneLabel,
                    Pastel.fill(host, Pastel.MINT, 0x1E),
                    Pastel.fg(host, Pastel.MINT)));
            done.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams dlp = ui.wrap();
            dlp.rightMargin = ui.dp(4);
            header.addView(done, dlp);
            return;
        }
        // 签到＝待完成的动作，用薄荷绿（和「更新/安装」同一语义），
        // 不再用主色蓝——现在全站是粉彩体系，一块蓝色很突兀。
        String signLabel = (fTotal > 0 && fDone > 0)
                ? ("已签到" + fDone + "/" + fTotal + " · 签到") : "签到";
        TextView btn = shrinkCheckinPill(ui.pillColor(signLabel,
                Pastel.fill(host, Pastel.MINT, 0x4A),
                Pastel.fg(host, Pastel.MINT)));
        LinearLayout.LayoutParams lp = ui.wrap();
        lp.rightMargin = ui.dp(4);
        btn.setOnClickListener(v -> {
            if (checkinBusy.contains(providerId)) {
                return;
            }
            if (Checkins.isDoubao(providerId)) {
                // 手动也静默签：读保管库 cookie 灌隐藏 WebView 点
                // 活动页卡片；保管库读不到/cookie 失效才开壳内登录。
                checkinBusy.add(providerId);
                refresh(true);
                DoubaoClaim.claimManualAll(host, (outcome, msg) -> {
                    checkinBusy.remove(providerId);
                    if ("claimed".equals(outcome)
                            || "done".equals(outcome)) {
                        host.toastPublic("豆包签到成功");
                    } else if ("action_required".equals(outcome)) {
                        host.toastPublic(msg);
                        DoubaoClaim.openLogin(host);
                    } else {
                        host.toastPublic("签到未成功：" + msg);
                    }
                    invalidate();
                    refresh(true);
                });
                return;
            }
            if (Checkins.isRaccoon(providerId)) {
                // 手动也静默领取（不弹网页界面）：隐藏 WebView 跑完直接把
                // 每个账号的结果记进签到日志；核心状态由 XhxClaim 刷新。
                checkinBusy.add(providerId);
                refresh(true);
                XhxClaim.claimSilent(host, (ok, msg) -> {
                    checkinBusy.remove(providerId);
                    host.toastPublic(ok ? "小浣熊领取成功" : "领取未成功：" + msg);
                    invalidate();
                    refresh(true);
                });
                return;
            }
            checkinBusy.add(providerId);
            host.toastPublic("正在签到 " + providerId + " …");
            host.bg(() -> {
                JSONObject[] out = {checkinState};
                String err = Checkins.checkinNow(host, providerId, out);
                host.post(() -> {
                    checkinBusy.remove(providerId);
                    if (err != null) {
                        host.toastPublic("签到失败：" + err);
                    } else {
                        checkinState = out[0];
                        host.toastPublic("签到完成");
                        refresh(true);
                    }
                });
            });
        });
        header.addView(btn, lp);
    }

    /** 图标在标题行里的布局参数。 */
    private LinearLayout.LayoutParams iconLp(int sizeDp, int leftDp, int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.dp(sizeDp), ui.dp(sizeDp));
        lp.leftMargin = ui.dp(leftDp);
        lp.rightMargin = ui.dp(rightDp);
        return lp;
    }

    /**
     * 一个供应商的 logo：与供应商管理页/订阅一致，走内核 icon 字段（KernelIcons），
     * 加载期间用首字母圆底垫底。
     */
    private View providerIcon(String providerId, List<JSONObject> list, int sizeDp) {
        String icon = "";
        String name = NativeData.pretty(providerId);
        for (JSONObject q : list) {
            String i = NativeData.str(q, "icon", "");
            if (!i.isEmpty() && icon.isEmpty()) icon = i;
            String n = NativeData.str(q, "name", "");
            if (!n.isEmpty()) name = n;
        }
        // providers 快照里的 icon / name（和供应商管理页同一份数据）
        JSONObject p = providersById.get(providerId);
        if (p != null) {
            if (icon.isEmpty()) icon = NativeData.str(p, "icon", "");
            String n = NativeData.str(p, "name", "");
            if (!n.isEmpty()) name = n;
        }
        if (icon.isEmpty()) {
            icon = KernelIcons.agentFallbackIcon(providerId);
        }
        return KernelIcons.tile(host, ui, icon, name, sizeDp);
    }

    // ------------------------------------------------------------------
    // 二级：账号
    // ------------------------------------------------------------------

    /**
     * 一个账号一行（缩进 + 更瘦的卡片）。
     *
     * <p>收起时两行：账号名 + 关键数字；展开后在里面摆额度窗口、重置倒计时。
     */
    /**
     * 掉线（登录失效）账号卡：收起成一行，小标题红色「已掉线，添加同账号重登」，
     * 点整行跳供应商管理页，展开对应供应商的登录面板重新登录。
     */
    private View offlineAccountRow(JSONObject q) {
        String providerId = NativeData.str(q, "provider", "");
        String user = NativeData.str(q, "user", "");
        String alias = NativeData.str(q, "alias", "");
        String seat = NativeData.str(q, "seat", "");
        String local = AccountRename.localName(providerId, user);
        String title = local != null ? local
                : !alias.isEmpty() ? alias : !user.isEmpty() ? user
                : !seat.isEmpty() ? seat : NativeData.pretty(providerId);
        LinearLayout card = ui.column();
        GradientDrawable bg = ui.roundStroke(ui.col(M3.SURFACE_CONTAINER), 18f,
                (ui.col(M3.ERROR) & 0x00FFFFFF) | 0x66000000, 1f);
        card.setBackground(bg);
        card.setElevation(0);
        card.setPadding(ui.dp(8), ui.dp(10), ui.dp(10), ui.dp(10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        card.setLayoutParams(clp);

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleBox = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(2);
        head.addView(titleBox, tlp);
        TextView name = ui.text(title, 14.5f, M3.ON_SURFACE, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleBox.addView(name);
        TextView sub = ui.text("已掉线，添加同账号重登", 12, M3.ERROR, false);
        sub.setLayoutParams(ui.matchWrap(2));
        titleBox.addView(sub);
        TextView chev = ui.text("›", 22, M3.ERROR, false);
        chev.setPadding(ui.dp(6), 0, ui.dp(2), 0);
        head.addView(chev);
        card.addView(head);
        ui.clickable(card, bg);
        card.setContentDescription(title + " 已掉线，添加同账号重登");
        final String pid = providerId;
        final String acct = user;
        card.setOnClickListener(v -> AddProviderActivity.openForRelogin(
                host, pid, acct));
        return card;
    }

    private View accountRow(JSONObject q, boolean onlyAccount) {
        if (Checkins.offline(q, providersById.get(
                NativeData.str(q, "provider", "")))) {
            return offlineAccountRow(q);
        }
        String key = accountKey(q);
        boolean expanded = Collapse.expanded(host, key, false);

        LinearLayout card = ui.column();
        // 二级卡片：左边缩进更多，右边留短一点，视觉上是「台阶」
        // 二级卡只靠底色比一级深一档 + 缩进区分层级。
        // 再加发光描边和 6dp 阴影，会和外层一级卡的阴影叠一起糊成一片。
        GradientDrawable bg = ui.roundStroke(ui.col(M3.SURFACE_CONTAINER), 18f,
                ui.col(M3.OUTLINE_VARIANT), 1f);
        card.setBackground(bg);
        card.setElevation(0);
        // 左内边距比原来少 4dp：折叠箭头和文字整体往左靠
        card.setPadding(ui.dp(8), ui.dp(10), ui.dp(10), ui.dp(10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // 左右缩进 18dp：比一级卡（INDENT_L1=14）再往里一点，层级看得出、也不至于太窄
        clp.setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        card.setLayoutParams(clp);

        String providerId = NativeData.str(q, "provider", "");
        String user = NativeData.str(q, "user", "");
        String alias = NativeData.str(q, "alias", "");
        String seat = NativeData.str(q, "seat", "");
        String kind = NativeData.str(q, "kind", "");
        String local = AccountRename.localName(providerId, user);
        String title = local != null ? local
                : !alias.isEmpty() ? alias : !user.isEmpty() ? user
                : !seat.isEmpty() ? seat : NativeData.pretty(providerId);
        boolean providerOff = offProviders.containsKey(providerId);

        // provider 快照里的账号对象（accountRests / active / on 都在这里）
        JSONObject providerObj = providersById.get(providerId);
        JSONObject accountEntry = null;
        boolean entryIsKey = false;
        if (providerObj != null) {
            accountEntry = findLoginEntry(providerObj, user);
            if (accountEntry == null) {
                accountEntry = findKeyEntry(providerObj, user);
                entryIsKey = accountEntry != null;
            }
        }
        // 只有一个账号时不显示「首选」（它必然是首选，标出来没意义）
        int acctCount = providerAccountCount(providerObj);
        boolean multiAccount = acctCount > 1;
        boolean preferred = multiAccount && preferredAccount(providerObj, accountEntry);

        // 关闭的账号整体置灰：卡片降不透明度，名字用次要色
        if (providerOff || !accountIsOn(q)) {
            card.setAlpha(0.45f);
        }

        // ---- 标题行：箭头 + 名字 + 摘要 + 刷新 ----
        LinearLayout head = ui.row();

        TextView arrow = ui.text("", 11, M3.ON_SURFACE_VARIANT, false);
        arrow.setGravity(Gravity.CENTER);
        head.addView(arrow, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));

        LinearLayout titleBox = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(2);
        head.addView(titleBox, tlp);

        TextView name = ui.text(title, 14.5f,
                providerOff ? M3.ON_SURFACE_VARIANT : M3.ON_SURFACE, true);
        name.setSingleLine(true);
        // END 比 MIDDLE 好读：中间省略后只剩首尾几个字，认不出是谁
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout nameRow = ui.row();
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        // 名字占剩余宽度：过长先省略，不把「首选」标签挤出去
        nameRow.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String local2 = AccountRename.localName(providerId,
                accountEntry != null
                        ? NativeData.str(accountEntry, "user", "") : user);
        if (local2 != null) {
            name.setText(local2);
        }
        final String coreRef = accountEntry != null
                && !NativeData.str(accountEntry, "user", "").isEmpty()
                ? NativeData.str(accountEntry, "user", "") : user;
        // 标题整行点击展开/收起：名字点击转发给标题行，长按改名
        name.setOnClickListener(v -> head.performClick());
        name.setOnLongClickListener(v -> {
            AccountRename.show(host, ui, providerId, coreRef, alias,
                    newName -> name.setText(newName.isEmpty()
                            ? user : newName));
            return true;
        });

        titleBox.addView(nameRow);

        // 签到状态标签：已签到 / 待签到。quotas 行缺 checkin 字段时
        // 查落盘记录补，不让带签到的插件账号在卡上没状态。
        JSONObject ck = q.optJSONObject("checkin");
        boolean signSignal = ck != null
                || !NativeData.str(q, "checkinBy", "").isEmpty()
                || !NativeData.str(q, "checkinKey", "").isEmpty();
        String signOutcome = ck == null ? ""
                : NativeData.str(ck, "outcome", "");
        boolean signToday = ck != null && Checkins.todayBeijing()
                .equals(NativeData.str(ck, "day", ""));
        // 落盘记录和 quotas 行都可能有今天的结果（核心记 captcha、
        // 壳子领取后补 done 这类），按最终状态等级取胜出的那个，
        // 和签到日志同一口径，不让卡上停在旧状态。
        {
            Checkins.harvestQuota(host, q);
            String diskOutcome = Checkins.diskOutcomeFor(host,
                    diskCheckinRecs, providerId,
                    NativeData.str(q, "checkinKey", ""), user,
                    Checkins.quotaVariants(q));
            if (diskOutcome != null && (!signToday
                    || CheckinMerge.rank(diskOutcome)
                            > CheckinMerge.rank(signOutcome))) {
                signSignal = true;
                signOutcome = diskOutcome;
                signToday = true;
            }
        }
        boolean signDone = signToday
                && Checkins.isDoneOutcome(signOutcome);
        boolean signNa = signToday && isNotCheckinable(signOutcome)
                && !"captcha".equals(signOutcome);
        // 这家能签（state/落盘有证据）但这行 quotas 没带 checkin 字段的
        // 账号也要有标签，不能只标带信号的那几行。
        if (!signSignal && (checkinCapableFromState(providerId)
                || Checkins.diskCounts(diskCheckinRecs, providerId)[0] > 0)) {
            signSignal = true;
        }
        if (checkinState != null
                && !Checkins.isCapable(checkinState, providerId, null)) {
            signSignal = false;
        }
        // 「今日无活动」只在供应商卡头显示，账号标题下不再重复一枚
        if (signSignal && !(signNa && "inactive".equals(signOutcome))) {
            LinearLayout tagRow = ui.row();
            TextView tag = signDone
                    ? ui.pillColor("已签到",
                            Pastel.fill(host, Pastel.MINT, 0x1E),
                            Pastel.fg(host, Pastel.MINT))
                    : ui.pill(signNa ? naLabel(signOutcome)
                            : pendingLabel(signOutcome, signToday),
                            M3.SURFACE_CONTAINER_HIGH,
                            M3.ON_SURFACE_VARIANT);
            tag.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                    ui.spPx(10.5f));
            tag.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
            tagRow.addView(tag);
            tagRow.setLayoutParams(ui.matchWrap(3));
            titleBox.addView(tagRow);
        }

        TextView teaser = ui.text(cardTeaser(q), 12, M3.ON_SURFACE_VARIANT, false);
        teaser.setSingleLine(true);
        teaser.setEllipsize(android.text.TextUtils.TruncateAt.END);
        teaser.setLayoutParams(ui.matchWrap(2));
        titleBox.addView(teaser);

        // 收起态只留「停用/启用」一个胶囊 —— 它是唯一改变系统状态的操作。
        // 但**登录账号只有一个**时，内核不允许暂停那唯一的账号（会 400），
        // 所以这种卡片干脆不显示停用，改把「刷新额度」提上来占这个位置。
        boolean on = accountIsOn(q);
        boolean hideToggle = onlyAccount && isLoginAccount(q);
        if (hideToggle) {
            TextView refreshTop = ui.pill("刷新额度", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
            refreshTop.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
            refreshTop.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(12f));
            refreshTop.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            LinearLayout.LayoutParams rlp = ui.wrap();
            rlp.leftMargin = ui.dp(6);
            refreshTop.setOnClickListener(v -> refreshOne(providerId, user, refreshTop));
            head.addView(refreshTop, rlp);
        } else {
            TextView toggle = AccountUi.togglePill(ui, on);
            LinearLayout.LayoutParams glp = ui.wrap();
            glp.leftMargin = ui.dp(6);
            toggle.setOnClickListener(v -> toggleAccount(providerId, user, q, toggle));
            head.addView(toggle, glp);
        }
        card.addView(head);

        // 账号/模型限额警报（同核心网页端 accountRests 的 restLineOf）：
        // 一行自适应文本，缩起和展开都显示（放在 detail 外面）。
        if (providerObj != null) {
            for (JSONObject rest : RestAlert.shown(providerObj, user)) {
                card.addView(RestAlert.chip(host, ui, rest),
                        RestAlert.lp(ui, 22, 4));
            }
        }

        // ---- 展开的明细：顶部先放 kind 标签 + 设为首选 + 刷新额度 ----
        LinearLayout detail = ui.column();
        TextView firstBtn = null;
        // 已是首选但核心仍是默认额度优先（routing 为空）时，也给一键切按顺序入口
        boolean switchPreferredToOrder = preferred && !entryIsKey
                && NativeData.str(providerObj, "routing", "").isEmpty();
        if (accountEntry != null && (!preferred || switchPreferredToOrder)
                && accountIsOn(q) && multiAccount) {
            final JSONObject fe = accountEntry;
            final boolean fKey = entryIsKey;
            firstBtn = ui.pill(switchPreferredToOrder ? "切到按顺序" : "设为首选",
                    M3.SURFACE_CONTAINER_HIGH, M3.PRIMARY);
            firstBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(12f));
            firstBtn.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            firstBtn.setOnClickListener(v -> makeAccountFirst(providerId, user, fKey, fe));
        }
        detail.addView(detailActionBar(providerId, user, q, kind, !hideToggle, firstBtn));
        buildDetail(q, detail);

        Collapse.Unit acctUnit = new Collapse.Unit(arrow, detail, teaser,
                draggingProvider != null ? false : expanded);
        collapseUnits.put(key, acctUnit);
        Collapse.wire(host, head, acctUnit, key);
        card.addView(detail);
        return AccountUi.wrapPreferred(host, ui, card, preferred);
    }

    /**
     * 展开后明细顶部的一条操作行：kind 标签在左，刷新额度在右。
     *
     * <p>为什么把「刷新」挪进来：收起态一屏能看到十几家供应商，多一颗胶囊
     * 就多一次视觉干扰；而刷新是深度操作，用户展开了才想刷。
     */
    private View detailActionBar(String providerId, String user, JSONObject q, String kind,
                                 boolean withRefresh, View firstBtn) {
        LinearLayout bar = ui.row();
        bar.setPadding(0, ui.dp(10), 0, ui.dp(2));

        if (kind != null && !kind.isEmpty()) {
            TextView k = ui.pill(kindName(kind), kindBg(kind), kindFg(kind));
            k.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(11.5f));
            k.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
            bar.addView(k);
        }

        bar.addView(new View(host), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));

        // 「设为首选」和「刷新额度」同行，在刷新额度左边，间隔 5dp
        if (firstBtn != null) {
            bar.addView(firstBtn, ui.wrap());
        }
        if (!withRefresh) {
            // 刷新已经提到收起态的头部了，这里留白即可
            return bar;
        }
        // 文字用和三枚按钮、签到站/设置 一样的统一灰
        TextView refresh = ui.pill("刷新额度", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
        refresh.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        refresh.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(12f));
        refresh.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        refresh.setOnClickListener(v -> refreshOne(providerId, user, refresh));
        LinearLayout.LayoutParams rlp = ui.wrap();
        if (firstBtn != null) rlp.leftMargin = ui.dp(5);
        bar.addView(refresh, rlp);
        return bar;
    }

    /** 收起时那一行：余额优先，没有余额就报最紧的额度窗口。 */
    private String cardTeaser(JSONObject q) {
        String err = NativeData.str(q, "error", "");
        if (!err.isEmpty()) {
            return "读不到：" + (err.length() > 34 ? err.substring(0, 34) + "…" : err);
        }
        String balance = NativeData.str(q, "balance", "");
        QuotaAgg.Money money = QuotaAgg.parseBalance(balance);
        StringBuilder sb = new StringBuilder();
        if (money.ok) {
            sb.append(balance);
        }
        JSONArray windows = NativeData.arr(q, "windows");
        double worst = 101;
        String worstName = "";
        for (int i = 0; i < windows.length(); i++) {
            JSONObject w = NativeData.at(windows, i);
            if (w == null || NativeData.flag(w, "unlimited")) {
                continue;
            }
            double left = 100 - Math.max(0, Math.min(100, NativeData.dec(w, "used")));
            if (left < worst) {
                worst = left;
                worstName = Zh.of(NativeData.str(w, "name", ""));
            }
        }
        if (worst <= 100) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            if (!worstName.isEmpty()) {
                sb.append(worstName).append(' ');
            }
            sb.append(NativeData.percent(worst)).append(" 剩余");
        }
        // 已用/总额：额度窗口给了 amount/limit 就直接展示
        String usedTotal = usedTotalLine(windows);
        if (!usedTotal.isEmpty()) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append("已用 ").append(usedTotal);
        }
        if (sb.length() == 0) {
            String plan = Zh.of(NativeData.str(q, "plan", ""));
            sb.append(plan.isEmpty() ? "点开看详情" : plan);
        }
        // 额度/已用行末尾追加今日缓存命中率（有数据才显示，绝不显示 0% 误导）
        double cacheHit = cacheHitFor(q);
        if (cacheHit >= 0) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append("缓存 ").append(NativeData.percent(cacheHit));
        }
        return sb.toString();
    }

    /** 按 provider+账号 查今日缓存命中率；没映射返回 -1（调用方不显示）。 */
    private double cacheHitFor(JSONObject q) {
        java.util.Map<String, Double> m = cacheHitMap;
        if (m == null || m.isEmpty()) {
            return -1;
        }
        String prov = NativeData.str(q, "provider", "");
        String[] cands = {NativeData.str(q, "user", ""), NativeData.str(q, "alias", ""),
                NativeData.str(q, "seat", ""), NativeData.str(q, "name", "")};
        for (String c : cands) {
            if (c == null || c.isEmpty()) {
                continue;
            }
            Double v = m.get(prov + "|" + c);
            if (v != null) {
                return v;
            }
        }
        return -1;
    }

    /** 已用/总额：取第一个给 amount/limit 的额度窗口，拼 "x / y 单位"。 */
    private String usedTotalLine(JSONArray windows) {
        for (int i = 0; i < windows.length(); i++) {
            JSONObject w = NativeData.at(windows, i);
            if (w == null || NativeData.flag(w, "unlimited")) {
                continue;
            }
            double amount = NativeData.dec(w, "amount");
            double limit = NativeData.dec(w, "limit");
            if (limit <= 0) {
                continue;
            }
            String unit = Zh.of(NativeData.str(w, "unit", ""));
            boolean showUnit = !unit.isEmpty();
            return shortCount(Math.max(0, amount)) + " / " + shortCount(limit)
                    + (showUnit ? " " + unit : "");
        }
        return "";
    }

    private void buildDetail(JSONObject q, LinearLayout body) {
        body.setPadding(ui.dp(22), ui.dp(8), 0, 0);

        // 副标题：套餐名 / 到期 / 来自
        StringBuilder sub = new StringBuilder();
        String plan = Zh.of(NativeData.str(q, "plan", ""));
        if (!plan.isEmpty()) {
            sub.append(plan);
        }
        String until = NativeData.str(q, "until", "");
        if (!until.isEmpty()) {
            if (sub.length() > 0) {
                sub.append(" · ");
            }
            sub.append("到期 ").append(NativeData.stamp(until));
        }
        String from = NativeData.str(q, "from", "");
        if (!from.isEmpty()) {
            if (sub.length() > 0) {
                sub.append(" · ");
            }
            sub.append("来自 ").append(from);
        }
        String shared = NativeData.str(q, "sharedBalance", "");
        if (!shared.isEmpty()) {
            if (sub.length() > 0) {
                sub.append(" · ");
            }
            sub.append("共享余额 ").append(shared);
        }
        if (sub.length() > 0) {
            TextView s = ui.text(sub.toString(), 12, M3.ON_SURFACE_VARIANT, false);
            s.setLayoutParams(ui.matchWrap(4));
            s.setLineSpacing(ui.dp(1), 1f);
            body.addView(s);
        }

        String err = NativeData.str(q, "error", "");
        if (!err.isEmpty()) {
            TextView e = ui.text(err, 12, M3.ERROR, false);
            e.setLayoutParams(ui.matchWrap(8));
            e.setLineSpacing(ui.dp(2), 1f);
            body.addView(e);
            if (NativeData.flag(q, "readDeferred")) {
                TextView d = ui.text("这次没有去请求供应商，用的是上次读到的值。",
                        12, M3.ON_SURFACE_VARIANT, false);
                d.setLayoutParams(ui.matchWrap(4));
                body.addView(d);
            }
            body.addView(readAtLine(q));
            return;
        }

        JSONArray windows = NativeData.arr(q, "windows");

        // 额度区的小标题：先说清下面每行那两个数字是什么。
        // 用户要的是「余额 / 总额度」，所以把余额和总量先摆一行，
        // 下面的窗口行再写「剩余 / 总额度」。
        String balance = NativeData.str(q, "balance", "");
        double totalLimit = 0;
        String totalUnit = "";
        for (int i = 0; i < windows.length(); i++) {
            JSONObject w = NativeData.at(windows, i);
            if (w == null || NativeData.flag(w, "unlimited") || NativeData.flag(w, "text")) {
                continue;
            }
            double lim = NativeData.dec(w, "limit");
            if (lim > 0) {
                totalLimit += lim;
                if (totalUnit.isEmpty()) {
                    totalUnit = Zh.of(NativeData.str(w, "unit", ""));
                }
            }
        }
        if (!balance.isEmpty() || totalLimit > 0) {
            // 有些供应商（WorkBuddy 这类）根本不报 balance，只有额度窗口。
            // 以前写成「余额 / 总额度　— / 10550 积分」，那个破折号看着像读失败；
            // 没有余额就只写总额度。
            StringBuilder cap = new StringBuilder();
            if (!balance.isEmpty()) {
                cap.append("余额 / 总额度　").append(balance);
                if (totalLimit > 0) {
                    cap.append(" / ").append(shortCount(totalLimit));
                    if (!totalUnit.isEmpty()) {
                        cap.append(' ').append(totalUnit);
                    }
                }
            } else {
                cap.append("总额度　").append(shortCount(totalLimit));
                if (!totalUnit.isEmpty()) {
                    cap.append(' ').append(totalUnit);
                }
            }
            TextView t = ui.text(cap.toString(), 12, M3.ON_SURFACE_VARIANT, false);
            t.setLayoutParams(ui.matchWrap(6));
            body.addView(t);
        }

        for (int i = 0; i < windows.length(); i++) {
            JSONObject win = NativeData.at(windows, i);
            if (win == null) {
                continue;
            }
            body.addView(windowRow(win, i == 0));
        }

        if (windows.length() == 0) {
            TextView t = ui.text("这个账号没有可读的额度窗口（可能只是登录态，也可能是"
                    + "供应商暂时不给数据）。", 12, M3.ON_SURFACE_VARIANT, false);
            t.setLayoutParams(ui.matchWrap(8));
            t.setLineSpacing(ui.dp(2), 1f);
            body.addView(t);
        }

        // Codex 的重置次数：resets.count 是还剩几次，until 是它们什么时候作废
        JSONObject resets = NativeData.obj(q, "resets");
        if (resets != null) {
            int left = NativeData.num(resets, "count");
            if (left > 0) {
                String untilR = NativeData.str(resets, "until", "");
                String line = "还有 " + left + " 次手动重置可用";
                String u2 = NativeData.until(untilR);
                if (!u2.isEmpty()) {
                    line += "（" + u2 + "过期）";
                }
                TextView t = ui.text(line, 12, M3.ON_TERTIARY_CONTAINER, false);
                ui.noWrap(t);
                t.setBackground(ui.round(ui.col(M3.TERTIARY_CONTAINER), 10));
                int p = ui.dp(8);
                t.setPadding(p, p / 2, p, p / 2);
                t.setLayoutParams(ui.matchWrap(8));
                body.addView(t);
            }
        }

        body.addView(readAtLine(q));
    }

    // ------------------------------------------------------------------
    // 账号启停
    // ------------------------------------------------------------------

    /**
     * 这个账号现在是开着的吗。
     *
     * <p>magpie 的额度卡本身不带「开/关」字段，状态在 {@code /api/providers}
     * 里：订阅账号是 {@code account.logins[].on}，key 是 {@code keyList[].on}。
     * 这两处都没读到（比如 providers 读失败）就当作开着 —— 宁可让用户点一下
     * 「停用」，也不要凭空把账号标成关闭。
     */
    /** 这个账号是不是「登录型」（订阅账号）：onState 的键是 provider|user。 */
    private boolean isLoginAccount(JSONObject q) {
        String provider = NativeData.str(q, "provider", "");
        String user = NativeData.str(q, "user", "");
        String loginKey = provider + "|" + user;
        for (Map.Entry<String, Boolean> e : onState.entrySet()) {
            if (e.getKey().equals(loginKey)) {
                return true;
            }
        }
        return false;
    }

    private boolean accountIsOn(JSONObject q) {
        String provider = NativeData.str(q, "provider", "");
        String user = NativeData.str(q, "user", "");
        for (Map.Entry<String, Boolean> e : onState.entrySet()) {
            if (e.getKey().equals(provider + "|" + user)) {
                return e.getValue();
            }
        }
        // key 型：user 是掩码过的 key（sk-1…6199），按 provider 找同名的
        for (Map.Entry<String, Boolean> e : onState.entrySet()) {
            if (e.getKey().equals(provider + "|key|" + user)) {
                return e.getValue();
            }
        }
        return true;
    }

    /** provider|user → 开关状态，从 /api/providers 读回来。 */
    private final Map<String, Boolean> onState = new LinkedHashMap<>();

    /**
     * 打开 / 关掉一个账号。
     *
     * <p>看这张卡是什么类型：
     * <ul>
     *   <li>{@code user} 出现在某个 provider 的 {@code account.logins[].user}
     *       里 → 订阅账号，{@code POST /api/login/on|off} body {agent,user}</li>
     *   <li>否则当成 key，{@code POST /api/keys/on|off} body {id,ref}</li>
     * </ul>
     */
    /**
     * 把内核的错误翻成人话。
     *
     * <p>最常见的两种：
     * <ul>
     *   <li>只有一个账号在用，还要暂停它 —— 内核不让，得先启用另一个；</li>
     *   <li>magpie 里没有这个账号的登录记录（没签过 / 已在网页里删了）。</li>
     * </ul>
     */
    private static String friendlyToggleError(MagpieApi.Result r) {
        String d = r.detail();
        String low = d.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("account in use") && low.contains("only")) {
            return "这是当前唯一在用的账号，先启用另一个账号，再暂停它";
        }
        if (low.contains("no saved")) {
            return "magpie 里没有这个账号的登录记录，去网页控制后台看看";
        }
        return d;
    }

    /** 该供应商的账号总数（订阅登录 + Key）。 */
    private static int providerAccountCount(JSONObject p) {
        if (p == null) {
            return 0;
        }
        int n = 0;
        JSONObject acct = NativeData.obj(p, "account");
        n += NativeData.arr(acct, "logins").length();
        n += NativeData.arr(p, "keyList").length();
        if (n == 0 && acct != null) {
            n = 1;
        }
        return n;
    }

    /** provider 快照里按 user 找订阅账号对象（account.logins[]）。 */
    private static JSONObject findLoginEntry(JSONObject p, String user) {
        JSONObject acct = NativeData.obj(p, "account");
        JSONArray logins = NativeData.arr(acct, "logins");
        for (int i = 0; i < logins.length(); i++) {
            JSONObject l = NativeData.at(logins, i);
            if (l != null && user.equals(NativeData.str(l, "user", ""))) {
                return l;
            }
        }
        return null;
    }

    /** provider 快照里按 user 找 key 项（与 resolveRef 同一套匹配规则）。 */
    private static JSONObject findKeyEntry(JSONObject p, String user) {
        JSONArray keys = NativeData.arr(p, "keyList");
        for (int i = 0; i < keys.length(); i++) {
            JSONObject k = NativeData.at(keys, i);
            if (k == null) {
                continue;
            }
            String masked = NativeData.str(k, "masked", "");
            String name = NativeData.str(k, "name", "");
            String id = NativeData.str(k, "id", "");
            if (user.equals(masked) || user.equals(name) || user.equals(id)) {
                return k;
            }
        }
        if (user.length() >= 4) {
            String tail = user.substring(user.length() - 4);
            for (int i = 0; i < keys.length(); i++) {
                JSONObject k = NativeData.at(keys, i);
                if (k == null) {
                    continue;
                }
                String masked = NativeData.str(k, "masked", "");
                if (masked.length() >= 4 && masked.endsWith(tail)) {
                    return k;
                }
            }
        }
        if (keys.length() == 1) {
            return NativeData.at(keys, 0);
        }
        return null;
    }

    /** 是否首选：与供应商管理页 accountCard 的 preferred 口径一致。 */
    private boolean preferredAccount(JSONObject p, JSONObject entry) {
        if (p == null || entry == null) {
            return false;
        }
        List<JSONObject> all = new ArrayList<>();
        JSONObject acct = NativeData.obj(p, "account");
        JSONArray logins = NativeData.arr(acct, "logins");
        for (int i = 0; i < logins.length(); i++) {
            JSONObject l = NativeData.at(logins, i);
            if (l != null) {
                all.add(l);
            }
        }
        JSONArray keys = NativeData.arr(p, "keyList");
        for (int i = 0; i < keys.length(); i++) {
            JSONObject k = NativeData.at(keys, i);
            if (k != null) {
                all.add(k);
            }
        }
        boolean hasActive = false;
        for (JSONObject e : all) {
            if (e.optBoolean("active")) {
                hasActive = true;
                break;
            }
        }
        if (hasActive) {
            return entry.optBoolean("active");
        }
        boolean firstOn = false;
        for (JSONObject e : all) {
            if (e == entry) {
                return entry.optBoolean("on") && !firstOn;
            }
            if (e.optBoolean("on")) {
                firstOn = true;
            }
        }
        return false;
    }

    /** 设为首选：登录账号走 provider/arrange（带 first:true），Key 走 keys/use（同管理页）。 */
    private void makeAccountFirst(final String provider, final String user,
                                  final boolean isKey, final JSONObject entry) {
        JSONObject providerObj = providersById.get(provider);
        JSONObject body = new JSONObject();
        String path;
        try {
            if (isKey) {
                path = "/api/keys/use";
                body.put("id", provider);
                String ref = NativeData.str(entry, "id", "");
                if (ref.isEmpty()) {
                    ref = NativeData.str(entry, "masked", "");
                }
                body.put("ref", ref);
            } else {
                path = "/api/provider/arrange";
                body.put("id", provider);
                JSONArray order = new JSONArray();
                order.put(user);
                JSONObject acct = providerObj == null ? null
                        : NativeData.obj(providerObj, "account");
                JSONArray logins = NativeData.arr(acct, "logins");
                for (int i = 0; i < logins.length(); i++) {
                    JSONObject l = NativeData.at(logins, i);
                    if (l != null) {
                        String u = NativeData.str(l, "user", "");
                        if (!u.isEmpty() && !u.equals(user)) {
                            order.put(u);
                        }
                    }
                }
                body.put("accountOrder", order);
                // 只发 accountOrder 时核心不改默认「额度优先」路由，账号仍按窗口
                // 重置时间被重排；first:true 才会触发 MadeFirst 切到按顺序。
                body.put("first", true);
            }
        } catch (Throwable t) {
            return;
        }
        final String fpath = path;
        final String fbody = body.toString();
        JSONObject provBefore = providersById.get(provider);
        final boolean fromDefaultRouting = !isKey && provBefore != null
                && NativeData.str(provBefore, "routing", "").isEmpty();
        host.bg(() -> {
            MagpieApi.Result r = MagpieApi.post(host, fpath, fbody, 30_000);
            host.post(() -> {
                if (!r.ok()) {
                    toast("设置首选失败：" + r.detail());
                    return;
                }
                toast(fromDefaultRouting ? "已设为首选并切到按顺序" : "已设为首选");
                // ?last=1 快照在 arrange 之后还是旧顺序，拉一份完整 providers
                // 立刻重画当前额度卡，账号顺序马上跟供应商管理页一致；
                // 之后再静默刷新额度数字。
                host.bg(() -> {
                    MagpieApi.Result full = MagpieApi.providersFull(host);
                    host.post(() -> {
                        if (full.ok() && full.json() != null) {
                            applyProvidersSnapshot(full.json());
                        }
                        if (lastQuotas != null) {
                            render(lastQuotas);
                        }
                        QuotaCache.reset();
                        refresh(true);
                    });
                });
            });
        });
    }

    /** 用一份完整的 /api/providers 响应更新本地快照（顺序/开关/停用）。 */
    private void applyProvidersSnapshot(JSONObject o) {
        if (o == null) return;
        Map<String, JSONObject> pm = new LinkedHashMap<>();
        Map<String, Boolean> st = new LinkedHashMap<>();
        Map<String, String> off = new LinkedHashMap<>();
        JSONArray arr = NativeData.arr(o, "providers");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = NativeData.at(arr, i);
            if (p == null) continue;
            String id = NativeData.str(p, "id", "");
            pm.put(id, p);
            if (NativeData.flag(p, "off")) {
                off.put(id, NativeData.str(p, "name", ""));
            }
            JSONObject acct = NativeData.obj(p, "account");
            if (acct != null) {
                JSONArray logins = NativeData.arr(acct, "logins");
                for (int j = 0; j < logins.length(); j++) {
                    JSONObject l = NativeData.at(logins, j);
                    if (l != null) {
                        st.put(id + "|" + NativeData.str(l, "user", ""),
                                NativeData.flag(l, "on"));
                    }
                }
            }
            JSONArray keys = NativeData.arr(p, "keyList");
            for (int j = 0; j < keys.length(); j++) {
                JSONObject k = NativeData.at(keys, j);
                if (k == null) continue;
                boolean on = NativeData.flag(k, "on");
                String masked = NativeData.str(k, "masked", "");
                String keyName = NativeData.str(k, "name", "");
                if (!masked.isEmpty()) st.put(id + "|key|" + masked, on);
                if (!keyName.isEmpty() && !keyName.equals(masked)) {
                    st.put(id + "|key|" + keyName, on);
                }
            }
        }
        providersById.clear();
        providersById.putAll(pm);
        onState.clear();
        onState.putAll(st);
        offProviders.clear();
        offProviders.putAll(off);
    }

    /**
     * 按 providers 快照里的账号顺序（account.logins / keyList）重排该供应商的
     * 额度卡：核心的额度接口顺序不一定跟账号顺序一致（缓存/读取顺序），
     * 以 providers 的账号顺序为准，和供应商管理页保持一致。
     */
    private List<JSONObject> sortAccountsByProviderOrder(String providerId,
                                                         List<JSONObject> list) {
        if (list == null || list.size() <= 1) return list;
        JSONObject p = providersById.get(providerId);
        if (p == null) return list;
        Map<String, Integer> index = new LinkedHashMap<>();
        JSONObject acct = NativeData.obj(p, "account");
        JSONArray logins = NativeData.arr(acct, "logins");
        for (int i = 0; i < logins.length(); i++) {
            JSONObject l = NativeData.at(logins, i);
            if (l == null) continue;
            String u = NativeData.str(l, "user", "");
            if (!u.isEmpty() && !index.containsKey("u:" + u.toLowerCase(java.util.Locale.US))) {
                index.put("u:" + u.toLowerCase(java.util.Locale.US), index.size());
            }
        }
        JSONArray keys = NativeData.arr(p, "keyList");
        for (int i = 0; i < keys.length(); i++) {
            JSONObject k = NativeData.at(keys, i);
            if (k == null) continue;
            String id = NativeData.str(k, "id", "");
            String masked = NativeData.str(k, "masked", "");
            String name = NativeData.str(k, "name", "");
            for (String key : new String[]{"k:" + id, "k:" + masked, "k:" + name}) {
                if (key.length() > 2 && !index.containsKey(key)) {
                    index.put(key, index.size());
                }
            }
        }
        if (index.isEmpty()) return list;
        final Map<String, Integer> idx = index;
        List<JSONObject> out = new ArrayList<>(list);
        out.sort((a, b) -> Integer.compare(orderIndexOf(idx, a), orderIndexOf(idx, b)));
        return out;
    }

    private static int orderIndexOf(Map<String, Integer> idx, JSONObject q) {
        String user = NativeData.str(q, "user", "");
        String alias = NativeData.str(q, "alias", "");
        String seat = NativeData.str(q, "seat", "");
        for (String key : new String[]{
                "u:" + user.toLowerCase(java.util.Locale.US),
                "k:" + user,
                "u:" + alias.toLowerCase(java.util.Locale.US),
                "k:" + alias,
                "u:" + seat.toLowerCase(java.util.Locale.US),
                "k:" + seat}) {
            if (key.length() > 2) {
                Integer v = idx.get(key);
                if (v != null) return v;
            }
        }
        return Integer.MAX_VALUE;
    }

    private void toggleAccount(final String provider, final String user,
                               JSONObject card, final TextView button) {
        final boolean nowOn = accountIsOn(card);
        final boolean wantOn = !nowOn;
        button.setEnabled(false);
        button.setText("…");

        host.bg(() -> {
            // 先判断这是订阅账号还是 key
            boolean isLogin = false;
            String refFound = null;

            // 第一轮：?last=1（秒回，但可能是 null —— 从没打开过网页的供应商页时）
            MagpieApi.Result pr = MagpieApi.providersLast(host);
            if (pr.ok()) {
                String[] hit = resolveRef(pr.json(), provider, user);
                isLogin = "login".equals(hit[0]);
                refFound = hit[1];
            }
            // 第二轮：还找不到就拉全量。否则「?last=1 返回 null」会让所有 key 型
            // 供应商都启停不了（点了只弹「没在供应商列表里找到」）。
            if (!isLogin && (refFound == null || refFound.isEmpty())) {
                MagpieApi.Result full = MagpieApi.providersFull(host);
                if (full.ok()) {
                    String[] hit = resolveRef(full.json(), provider, user);
                    if ("login".equals(hit[0])) {
                        isLogin = true;
                    }
                    refFound = hit[1];
                }
            }

            String path;
            String body;
            if (isLogin) {
                // agent 优先用 account.agent（resolveRef 带回），没有才退回 provider id
                String agentId = (refFound != null && !refFound.isEmpty()) ? refFound : provider;
                path = "/api/login/" + (wantOn ? "on" : "off");
                body = "{\"agent\":\"" + esc(agentId) + "\",\"user\":\""
                        + esc(user) + "\",\"hours\":0}";
            } else {
                if (refFound == null || refFound.isEmpty()) {
                    host.post(() -> {
                        button.setEnabled(true);
                        button.setText(nowOn ? "停用" : "启用");
                        toast("这个账号没在供应商列表里找到，先去网页界面看看");
                    });
                    return;
                }
                path = "/api/keys/" + (wantOn ? "on" : "off");
                body = "{\"id\":\"" + esc(provider) + "\",\"ref\":\""
                        + esc(refFound) + "\"}";
            }
            final boolean fLogin = isLogin;
            final String fUser = user;
            final String fProvider = provider;
            MagpieApi.Result r = MagpieApi.post(host, path, body, 30_000);
            host.post(() -> {
                button.setEnabled(true);
                button.setText(wantOn ? "停用" : "启用");
                if (!r.ok()) {
                    toast("操作失败：" + friendlyToggleError(r));
                    return;
                }
                // 本地状态先改：/api/providers 是缓存版，刷新时可能还没转过来，
                // 会让按钮看起来「点了没反应」。账本一定要立刻反映刚做的操作。
                onState.put(fLogin ? fProvider + "|" + fUser
                                : fProvider + "|key|" + fUser,
                        wantOn);
                button.setText(wantOn ? "停用" : "启用");
                button.setBackground(ui.round(
                        ui.col(wantOn ? M3.ERROR_CONTAINER : M3.TERTIARY_CONTAINER), 999));
                button.setTextColor(ui.col(wantOn
                        ? M3.ON_ERROR_CONTAINER : M3.ON_TERTIARY_CONTAINER));
                toast(wantOn ? "已启用" : "已停用，网关不再往它发请求");
                QuotaCache.reset();
                refresh(true);
            });
        });
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /**
     * 在一份 {@code /api/providers} 响应里认出这张额度卡对应哪个账号。
     *
     * <p>返回 {@code [类型, ref]}：类型是 {@code login}（订阅账号，传 agent+user）
     * 或 {@code key}（API key，传 id+ref），ref 是 key 的指纹 id；认不出来就是
     * {@code ["", ""]}。
     *
     * <p>为什么不能只按 {@code masked} 匹配：key 型额度卡的 {@code user} 字段
     * 在 magpie 里取的是 {@code KeyName}（用户自己起的名，如「国模」「福利」），
     * 没有名字才是 {@code Mask(key)}。只认 masked 的话，带名字的 key 永远找不到，
     * 表现就是点了「停用」弹「这个账号没在供应商列表里找到」。
     */
    private static String[] resolveRef(JSONObject o, String provider, String user) {
        JSONArray arr = NativeData.arr(o, "providers");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = NativeData.at(arr, i);
            if (p == null || !provider.equals(NativeData.str(p, "id", ""))) {
                continue;
            }
            // 1) 订阅账号：account.logins[].user
            JSONObject acct = NativeData.obj(p, "account");
            if (acct != null) {
                JSONArray logins = NativeData.arr(acct, "logins");
                for (int j = 0; j < logins.length(); j++) {
                    JSONObject l = NativeData.at(logins, j);
                    if (l != null && user.equals(NativeData.str(l, "user", ""))) {
                        // 第二个位置必须回传 **agent**（account.agent），
                        // /api/login/off 要的是 agent，不是 provider id。
                        // 插件型供应商（如 OmniAI）两者并不相同，传错就 400。
                        String agent = NativeData.str(acct, "agent", "");
                        return new String[]{"login", agent};
                    }
                }
            }
            // 2) key：先按 name / masked 精确匹配
            JSONArray keys = NativeData.arr(p, "keyList");
            for (int j = 0; j < keys.length(); j++) {
                JSONObject k = NativeData.at(keys, j);
                if (k == null) {
                    continue;
                }
                String masked = NativeData.str(k, "masked", "");
                String kName = NativeData.str(k, "name", "");
                if (user.equals(masked) || user.equals(kName)) {
                    return new String[]{"key", NativeData.str(k, "id", "")};
                }
            }
            // 3) 兜底：比末尾四位（掩码是「前4…后4」，名字可能被别名/seat 覆盖）
            if (user.length() >= 4) {
                String tail = user.substring(user.length() - 4);
                for (int j = 0; j < keys.length(); j++) {
                    JSONObject k = NativeData.at(keys, j);
                    if (k == null) {
                        continue;
                    }
                    String masked = NativeData.str(k, "masked", "");
                    if (masked.length() >= 4 && masked.endsWith(tail)) {
                        return new String[]{"key", NativeData.str(k, "id", "")};
                    }
                }
            }
            // 4) 只有一个 key 的供应商：卡片没名字时直接认它
            if (keys.length() == 1) {
                JSONObject k = NativeData.at(keys, 0);
                String id = k == null ? "" : NativeData.str(k, "id", "");
                if (!id.isEmpty()) {
                    return new String[]{"key", id};
                }
            }
            break;
        }
        return new String[]{"", ""};
    }

    /** 一个额度窗口：名字 + 剩余条 + 重置倒计时。 */
    private View windowRow(JSONObject win, boolean first) {
        LinearLayout box = ui.column();
        box.setLayoutParams(ui.matchWrap(first ? 8 : 10));

        String name = Zh.of(NativeData.str(win, "name", "额度"));
        boolean unlimited = NativeData.flag(win, "unlimited");
        boolean textOnly = NativeData.flag(win, "text");
        String display = NativeData.str(win, "display", "");
        double used = NativeData.dec(win, "used");
        // remaining 字段多数卡片不填，真正的口径是 used 百分比
        double remaining = 100 - Math.max(0, Math.min(100, used));
        String reset = NativeData.str(win, "resetsAt", "");
        String runsOut = NativeData.str(win, "runsOutAt", "");
        double amount = NativeData.dec(win, "amount");
        double limit = NativeData.dec(win, "limit");
        String unit = Zh.of(NativeData.str(win, "unit", ""));

        LinearLayout head = ui.row();
        // 名字里带（）/() 时，括号和里面的内容不加粗、用常规小描述字号
        TextView nameView = ui.text("", 14.5f, M3.ON_SURFACE, false);
        nameView.setText(quotaNameSpan(name, 14.5f, 12f));
        head.addView(nameView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String right;
        int color;
        if (unlimited) {
            right = "无限";
            color = ui.col(M3.TERTIARY);
        } else if (textOnly && !display.isEmpty()) {
            right = display;
            color = ui.col(M3.ON_SURFACE);
        } else if (limit > 0) {
            // 写「剩余 / 总额度」：用户要看的是还剩多少，不是已经花了多少。
            // 单位在窗口名里已经写过了（"积分" 配 "积分"）就别再挂一遍。
            boolean showUnit = !unit.isEmpty() && !name.contains(unit);
            right = shortCount(Math.max(0, limit - amount)) + " / " + shortCount(limit)
                    + (showUnit ? " " + unit : "");
            color = ui.quotaColor(remaining);
        } else {
            right = NativeData.percent(remaining) + " 剩余";
            color = ui.quotaColor(remaining);
        }
        TextView rightView = ui.textColor(right, 12.5f, color, true);
        rightView.setSingleLine(true);
        rightView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(rightView);
        box.addView(head);

        if (!unlimited) {
            // 条走剩余：剩余越多越满，0 时缩成红点
            double usedPct = limit > 0
                    ? Math.max(0, Math.min(100, amount * 100.0 / limit))
                    : Math.max(0, Math.min(100, used));
            // 明细里的条比主卡更细（原来的 0.5），圆角按高度算，两端依旧是圆的
            box.addView(ui.quotaBar(remaining, remaining, 4.5f));
        }

        StringBuilder sub = new StringBuilder();
        String u = NativeData.until(reset);
        if (!u.isEmpty()) {
            sub.append(u).append("重置");
        }
        if (!runsOut.isEmpty()) {
            String ru = NativeData.until(runsOut);
            if (!ru.isEmpty()) {
                if (sub.length() > 0) {
                    sub.append(" · ");
                }
                sub.append("额度 ").append(ru).append("过期");
            }
        }
        if (sub.length() > 0) {
            TextView s = ui.text(sub.toString(), 12, M3.ON_SURFACE_VARIANT, false);
            s.setLayoutParams(ui.matchWrap(4));
            box.addView(s);
        }
        return box;
    }

    /**
     * 额度窗口名：常规部分加粗；带（）/() 时括号和里面内容不加粗、
     * 字号缩小到小描述字号。
     */
    private static CharSequence quotaNameSpan(String name,
                                                            float baseSp,
                                                            float smallSp) {
        if (name == null) {
            return "";
        }
        int open = name.indexOf('（');
        int half = name.indexOf('(');
        if (half >= 0 && (open < 0 || half < open)) {
            open = half;
        }
        android.text.SpannableString ss =
                new android.text.SpannableString(name);
        if (open < 0) {
            // 没括号：整段保持原来的加粗
            ss.setSpan(new android.text.style.StyleSpan(
                            android.graphics.Typeface.BOLD), 0, name.length(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return ss;
        }
        if (open > 0) {
            ss.setSpan(new android.text.style.StyleSpan(
                            android.graphics.Typeface.BOLD), 0, open,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        ss.setSpan(new android.text.style.RelativeSizeSpan(
                        smallSp / baseSp), open, name.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ss;
    }

    /** 大数缩写：200000000 → 200M（窄卡里必须缩，否则数字把标题顶没）。 */
    private String shortCount(double v) {
        long n = Math.round(v);
        if (n < 100_000) {
            if (v == Math.rint(v)) {
                return String.valueOf((long) v);
            }
            String s = String.format(java.util.Locale.US, "%.2f", v);
            while (s.endsWith("0")) {
                s = s.substring(0, s.length() - 1);
            }
            if (s.endsWith(".")) {
                s = s.substring(0, s.length() - 1);
            }
            return s;
        }
        return NativeData.tokens(n);
    }

    private View readAtLine(JSONObject q) {
        String readAt = NativeData.str(q, "readAt", "");
        String asOf = NativeData.str(q, "asOf", "");
        StringBuilder sb = new StringBuilder();
        boolean last = NativeData.flag(q, "last");
        if (!readAt.isEmpty()) {
            sb.append("读取于 ").append(NativeData.stamp(readAt));
        } else if (!asOf.isEmpty()) {
            sb.append("缓存于 ").append(NativeData.stamp(asOf));
        }
        if (sb.length() == 0) {
            sb.append("供应商没有给出读取时间");
        }
        if (last) {
            sb.append(" · 最近一次被调用");
        }
        TextView t = ui.text(sb.toString(), 12, M3.ON_SURFACE_VARIANT, false);
        t.setLayoutParams(ui.matchWrap(8));
        return t;
    }

    // ------------------------------------------------------------------
    // 操作：刷新单个账号
    // ------------------------------------------------------------------

    private void refreshOne(String provider, String user, TextView button) {
        button.setText("刷新中…");
        button.setEnabled(false);
        host.bg(() -> {
            String path = "/api/usage/quotas/refresh?provider="
                    + android.net.Uri.encode(provider);
            if (user != null && !user.isEmpty()) {
                path += "&user=" + android.net.Uri.encode(user);
            }
            MagpieApi.Result r = MagpieApi.post(host, path, "{}", 30000);
            host.post(() -> {
                button.setText("刷新额度");
                button.setEnabled(true);
                if (!r.ok()) {
                    android.widget.Toast.makeText(host, "刷新失败：" + r.why(),
                            android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                android.widget.Toast.makeText(host, "已重新读取，正在重画…",
                        android.widget.Toast.LENGTH_SHORT).show();
                refresh(true);
            });
        });
    }

    // ------------------------------------------------------------------
    // 空态
    // ------------------------------------------------------------------

    private View emptyState() {
        LinearLayout card = pageCard();
        card.addView(ui.text("还没有账号", 16, M3.ON_SURFACE, true));
        TextView t = ui.text("magpie 的账号是「登录态」：Codex、Claude Code 这些客户端登录过，"
                        + "magpie 会接手它们已经登好的那份，所以这里通常直接就有东西。"
                        + "如果真的是空的，先去网页界面里加一个供应商或登录一个客户端。",
                12.5f, M3.ON_SURFACE_VARIANT, false);
        t.setLayoutParams(ui.matchWrap(10));
        t.setLineSpacing(ui.dp(3), 1f);
        card.addView(t);

        // 主操作满宽渐变按钮（v3；原来是 PRIMARY_CONTAINER 软底胶囊）
        TextView go = primaryButton("打开网页界面");
        go.setLayoutParams(ui.matchWrap(14));
        go.setOnClickListener(v -> host.startActivity(
                new android.content.Intent(host, MainActivity.class)));
        card.addView(go);
        return card;
    }

    private View howToAdd() {
        LinearLayout card = pageCard();
        card.addView(ui.text("原生界面的边界", 15.5f, M3.ON_SURFACE, true));
        TextView t = ui.text("这一页只负责「看」和「重读额度」。加供应商、登录账号、改额度上限"
                        + "这些动作在网页界面里更完整，也更好操作。",
                12, M3.ON_SURFACE_VARIANT, false);
        t.setLayoutParams(ui.matchWrap(8));
        t.setLineSpacing(ui.dp(2), 1f);
        card.addView(t);
        return card;
    }

    private String kindName(String kind) {
        switch (kind) {
            case "plan":
                return "套餐";
            case "balance":
                return "余额";
            default:
                return "订阅";
        }
    }

    private int kindBg(String kind) {
        switch (kind) {
            case "plan":
                return M3.SECONDARY_CONTAINER;
            case "balance":
                return M3.TERTIARY_CONTAINER;
            default:
                return M3.PRIMARY_CONTAINER;
        }
    }

    private int kindFg(String kind) {
        switch (kind) {
            case "plan":
                return M3.ON_SECONDARY_CONTAINER;
            case "balance":
                return M3.ON_TERTIARY_CONTAINER;
            default:
                return M3.ON_PRIMARY_CONTAINER;
        }
    }
}
