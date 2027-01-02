package com.magpie.android;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * 签到：上游各家「每日签到」在壳里的入口。
 *
 * <p>上游没有总开关——每家供应商一个（WorkBuddy / Trae CN / MiniMax Code /
 * Qoder 四家内置 + 插件型若干），各走各的 API。这里把开关与手动签到
 * 收拢成一个模块，账号页与弹层共用。
 *
 * <p>API 对照（上游 v0.1.4738）：
 * <ul>
 *   <li>开关：POST /api/settings/&lt;vendor&gt;-checkin {on}；插件型
 *       POST /api/settings/plugin-checkin {provider, on}</li>
 *   <li>立即签：POST /api/usage/&lt;vendor&gt;-checkin；插件型
 *       POST /api/usage/plugin-checkin {provider}，返回 WorkBuddyCheckin[]</li>
 *   <li>今日状态：GET /api/settings 顶层的 workbuddyCheckins /
 *       traeCheckins / minimaxCheckins / qoderCheckins（outcome
 *       claimed|done=已签）与 checkinPlugins[i].checkins；
 *       /api/state 里没有这些数组（见 fetchState）</li>
 * </ul>
 *
 * <p>「今天」按北京时间算（上游的 Beijing day）：供应商的签到日以
 * Asia/Shanghai 为准，不跟手机时区走。
 */
final class Checkins {

    private static final String TAG = "MagpieCheckin";

    /** 内置四家的 API 名与 state 字段名。 */
    static final String[][] BUILTIN = {
            {"workbuddy", "workbuddyCheckins"},
            {"trae", "traeCheckins"},
            {"minimax", "minimaxCheckins"},
            {"qoder", "qoderCheckins"},
    };

    static final String[] VENDOR_TITLES = {
            "WorkBuddy", "Trae CN", "MiniMax Code", "Qoder",
    };

    private Checkins() {
    }

    /**
     * 签到声明数组只在 GET /api/settings 的响应里（settingsJSON 顶层），
     * /api/state 里没有：stateJSON 只有 settings（文件设置，含
     * pluginCheckins 开关），checkinPlugins / checkinRelays /
     * checkinAccounts 与内置四家的 *Checkins 都不在其中。壳以前只读
     * /api/state 又按顶层找这些数组，恒读空——普通插件（声明了
     * auth.checkin 的，如明珠Ai）永远进不了自动签到抽屉，只有内置
     * 四家、小浣熊、继承变体靠特判进来（2026-12-31 真机实测）。
     * 所以凡是读签到状态，一律走 fetchState：state 打底（settings
     * 嵌套形状不变），再把 /api/settings 的声明数组并到顶层。
     */
    private static final String[] CHECKIN_DECL_FIELDS = {
            "checkinPlugins", "checkinRelays", "checkinAccounts",
            "workbuddyCheckins", "traeCheckins",
            "minimaxCheckins", "qoderCheckins",
    };

    /** 把 /api/settings 响应里的签到声明数组并进一份 state（原地改，返回它）。 */
    static JSONObject mergeCheckinDecl(JSONObject state,
                                       JSONObject settingsJson) {
        if (state == null || settingsJson == null) {
            return state;
        }
        try {
            for (String f : CHECKIN_DECL_FIELDS) {
                JSONArray a = settingsJson.optJSONArray(f);
                if (a != null) {
                    state.put(f, a);
                }
            }
            // settingsJSON 把文件设置摊平在顶层（pluginCheckins 等）；
            // state.settings 缺失/缺键时用它补齐，已有的不覆盖。
            JSONObject st = state.optJSONObject("settings");
            for (String f : new String[]{"pluginCheckins", "relayCheckins",
                    "checkinOff", "workbuddyCheckin", "traeCheckin",
                    "minimaxCheckin", "qoderCheckin"}) {
                if (!settingsJson.has(f)) {
                    continue;
                }
                if (st == null) {
                    st = new JSONObject();
                    state.put("settings", st);
                }
                if (!st.has(f)) {
                    st.put(f, settingsJson.opt(f));
                }
            }
        } catch (Throwable ignored) {
        }
        return state;
    }

    /** 现算的签到状态：/api/state + /api/settings 声明数组合并。读不到 state 返回 null。 */
    static JSONObject fetchState(Context ctx) {
        return fetchState(ctx, MagpieApi.READ_MS);
    }

    static JSONObject fetchState(Context ctx, int readMs) {
        MagpieApi.Result s = MagpieApi.stateFull(ctx, readMs);
        if (!s.ok() || s.json() == null) {
            return null;
        }
        JSONObject state = s.json();
        MagpieApi.Result g = MagpieApi.get(ctx, "/api/settings",
                MagpieApi.CONNECT_MS, readMs);
        if (g.ok()) {
            mergeCheckinDecl(state, g.json());
        }
        return state;
    }

    /** 快照版（?last=1 秒回）+ 声明数组合并，开关写后重读/诊断用。 */
    static JSONObject fetchStateLast(Context ctx) {
        MagpieApi.Result s = MagpieApi.stateLast(ctx);
        if (!s.ok() || s.json() == null) {
            return null;
        }
        JSONObject state = s.json();
        MagpieApi.Result g = MagpieApi.get(ctx, "/api/settings",
                MagpieApi.CONNECT_MS, MagpieApi.READ_MS);
        if (g.ok()) {
            mergeCheckinDecl(state, g.json());
        }
        return state;
    }

    /** 供应商 id（provider id 或 by）→ 它属于哪家签到（内置 vendor 名或 "plugin:<id>"）。 */
    static String vendorOf(String providerId) {
        String p = providerId == null ? "" : providerId.toLowerCase(Locale.US);
        // 内置四家 & 它们的变体 id（上游 PLUGIN_CHECKIN_INHERITS 同款映射）
        switch (p) {
            case "workbuddy":
            case "workbuddy-ai":
                return "workbuddy";
            case "trae":
            case "trae-cn":
                return "trae";
            case "minimax-code":
            case "minimax-code-global":
            case "minimax":
                return "minimax";
            case "qoder":
            case "qoder-cn":
                return "qoder";
            default:
                return "plugin:" + providerId;
        }
    }

    /** 内置 vendor 对应的插件层 provider id 列表（读有效值/写双层共用）。 */
    static String[] inheritedIdsOf(String vendor) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String[] m : INHERITED_PLUGIN_IDS) {
            if (m[0].equals(vendor)) {
                out.add(m[1]);
            }
        }
        return out.toArray(new String[0]);
    }

    /**
     * 归一签到 id：剥掉 plugin:/relay: 前缀、小写。日志侧传的 by 形如
     * plugin:&lt;id&gt;，主页传的是裸 provider id，两边归一后必须一致，
     * 不然同一家在日志里算能签、主页上没胶囊（2026-12-31 实测）。
     */
    static String normalizeCheckinId(String id) {
        String v = id == null ? "" : id.trim().toLowerCase(Locale.US);
        if (v.startsWith("plugin:")) {
            v = v.substring("plugin:".length());
        } else if (v.startsWith("relay:")) {
            v = v.substring("relay:".length());
        }
        return v;
    }

    /**
     * state 里声明了签到能力的 id 集合（归一后小写）。
     *
     * <p>唯一权威是核心的声明数组：checkinPlugins（插件声明了
     * auth.checkin 才进）+ checkinRelays（中转签到）。以前还把
     * settings.pluginCheckins 的开关键、checkinAccounts 的 by 当
     * 能力证据——那两个只是开关状态/账号清单，没声明签到的插件
     * （CloudBase、Muse）也混在里面，门控形同虚设，假签到记录
     * 照样进日志。插件没声明签到能力，哪怕 quotas 行带 checkin
     * 字段、落盘里有记录，也不是签到：不记日志、不显示状态。
     */
    static java.util.Set<String> capableIds(JSONObject state) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (state == null) {
            return out;
        }
        try {
            for (String field : new String[]{"checkinPlugins",
                    "checkinRelays"}) {
                JSONArray ps = state.optJSONArray(field);
                if (ps == null) {
                    continue;
                }
                for (int i = 0; i < ps.length(); i++) {
                    JSONObject o = NativeData.at(ps, i);
                    String id = o == null ? ""
                            : normalizeCheckinId(
                                    NativeData.str(o, "id", ""));
                    if (!id.isEmpty()) {
                        out.add(id);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 这家供应商有没有签到能力（内置四家，或核心声明数组里有它）。 */
    static boolean isCheckinVendor(JSONObject state, String providerId) {
        // 豆包与小浣熊同理：壳子代签，核心声明数组里 id 写法
        // （插件包名/provider id）对不上时也不能判成没签到能力，
        // 否则 logQuotas 会把壳子记的 claimed+额度条目 purge 掉，
        // 再由核心 done 记录以原时间戳补回黑字「已签到」。
        if (isDoubao(providerId) || isRaccoon(providerId)) {
            return true;
        }
        if (builtinApi(vendorOf(providerId)) != null) {
            return true;
        }
        if (state == null) {
            return false;
        }
        return capableIds(state).contains(
                normalizeCheckinId(providerId));
    }

    /** 这家到底有没有签到能力（内置四家/小浣熊壳领/核心声明）。 */
    static boolean isCapable(JSONObject state, String providerId,
                             String by) {
        if (isRaccoon(providerId) || isRaccoon(by)
                || isDoubao(providerId) || isDoubao(by)) {
            return true;
        }
        if (builtinApi(vendorOf(normalizeCheckinId(providerId))) != null
                || builtinApi(vendorOf(normalizeCheckinId(by))) != null) {
            return true;
        }
        if (state == null) {
            // 没读到 state 时宁可先不记插件的，也不误记没签到能力的
            return false;
        }
        java.util.Set<String> ids = capableIds(state);
        return ids.contains(normalizeCheckinId(providerId))
                || ids.contains(normalizeCheckinId(by));
    }

    /** 内置 vendor 的 API 名（workbuddy/trae/minimax/qoder → 同名；plugin 型返回 null）。 */
    static String builtinApi(String vendor) {
        for (String[] b : BUILTIN) {
            if (b[0].equals(vendor)) {
                return b[0];
            }
        }
        return null;
    }

    /** 壳自己用 WebView 领的插件账号（小浣熊）：provider id 各种写法都认。 */
    static boolean isRaccoon(String providerId) {
        String p = providerId == null ? "" : providerId.toLowerCase(Locale.US);
        return p.contains("raccoon") || p.contains("xiaohuanxiong")
                || p.contains("sensenova");
    }

    /**
     * 签到供应商 id → 核心供应商 id 的候选列表：插件/中转直接用归一 id；
     * 内置四家要带上对应插件层 id（trae → trae-cn 等）。
     */
    static String[] providerIdsOf(String vendor) {
        String id = normalizeCheckinId(vendor);
        java.util.List<String> out = new java.util.ArrayList<>();
        if (!id.isEmpty()) {
            out.add(id);
        }
        for (String v : inheritedIdsOf(vendorOf(id))) {
            if (!out.contains(v)) {
                out.add(v);
            }
        }
        return out.toArray(new String[0]);
    }

    /**
     * 这个签到供应商在核心供应商列表里是否已被用户关闭（off）。
     * 已关闭的供应商不显示在签到列表里，也不自动签到。
     */
    static boolean providerOff(JSONObject prov, String vendor) {
        if (prov == null) {
            return false;
        }
        JSONArray arr = NativeData.arr(prov, "providers");
        if (arr == null || arr.length() == 0) {
            return false;
        }
        String[] want = providerIdsOf(vendor);
        boolean any = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = NativeData.at(arr, i);
            if (p == null) {
                continue;
            }
            // p.id 保留原始大小写，而 want 已经小写归一（如 OmniAi）：
            // 不归一 pid 会让带大写字母的插件 id 永远匹配不上 off。
            String pid = normalizeCheckinId(NativeData.str(p, "id", ""));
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

    /**
     * 豆包工作：插件声明了 auth.checkin，但它的代签要开无头
     * Chrome/Edge，手机上起不来；壳子读保管库 cookie 用隐藏
     * WebView 点活动页卡片代签（DoubaoClaim），不走核心单签。
     */
    static boolean isDoubao(String providerId) {
        String p = normalizeCheckinId(providerId);
        return p.equals("doubao") || p.startsWith("doubao#")
                || p.contains("doubao-work");
    }

    /** 账号身份键：checkinKey 的后半段（形如 workbuddy#gms2eq），没有就用 user。 */
    static String identityOf(String checkinKey, String user) {
        String ck = checkinKey == null ? "" : checkinKey.trim();
        int bar = ck.lastIndexOf('|');
        if (bar >= 0 && bar + 1 < ck.length()) {
            return ck.substring(bar + 1);
        }
        if (!ck.isEmpty()) {
            return ck;
        }
        return user == null ? "" : user.trim();
    }

    /**
     * 账号名变体的家族键：同一家供应商的几种 provider id / by
     * 写法归一到一家（workbuddy-ai 与 plugin:workbuddy-ai 同
     * 家族，小浣熊各种写法同家族），变体只在家族内匹配。
     */
    static String familyOf(String providerOrBy) {
        String id = normalizeCheckinId(providerOrBy);
        if (isRaccoon(id)) {
            return "raccoon";
        }
        if (isDoubao(id)) {
            return "plugin:doubao";
        }
        return vendorOf(id).toLowerCase(Locale.US);
    }

    private static void addVariant(java.util.List<String> out,
                                   String v) {
        if (v != null && !v.trim().isEmpty()
                && !out.contains(v.trim())) {
            out.add(v.trim());
        }
    }

    /** quotas 一行能读到的全部账号名字变体。 */
    static java.util.List<String> quotaVariants(JSONObject q) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (q == null) {
            return out;
        }
        String provider = NativeData.str(q, "provider", "");
        String user = NativeData.str(q, "user", "");
        String key = NativeData.str(q, "checkinKey", "");
        addVariant(out, provider);
        addVariant(out, NativeData.str(q, "name", ""));
        addVariant(out, user);
        addVariant(out, NativeData.str(q, "alias", ""));
        addVariant(out, NativeData.str(q, "seat", ""));
        addVariant(out, key);
        addVariant(out, identityOf(key, user));
        addVariant(out, NativeData.str(q, "key", ""));
        addVariant(out, NativeData.str(q, "account", ""));
        addVariant(out, AccountRename.localName(provider, user));
        JSONObject c = q.optJSONObject("checkin");
        if (c != null) {
            addVariant(out, NativeData.str(c, "user", ""));
            addVariant(out, NativeData.str(c, "name", ""));
        }
        return out;
    }

    /**
     * 登记 quotas 一行的全部名字变体，返回 canonical 身份。
     * 队列 id、日志去重、落盘匹配都用这个身份，读名不对称
     * 也认同一个账号。
     */
    static String harvestQuota(Context ctx, JSONObject q) {
        String provider = NativeData.str(q, "provider", "");
        String by = NativeData.str(q, "checkinBy", "");
        String key = NativeData.str(q, "checkinKey", "");
        String user = NativeData.str(q, "user", "");
        String exact = identityOf(key, user);
        return AccountRename.harvestNames(ctx,
                familyOf(by.isEmpty() ? provider : by), exact,
                quotaVariants(q), !key.isEmpty());
    }

    /** 登记 state checkinAccounts 里每个账号的全部名字变体。 */
    static void harvestState(Context ctx, JSONObject state) {
        if (ctx == null || state == null) {
            return;
        }
        JSONArray accounts = state.optJSONArray("checkinAccounts");
        if (accounts == null) {
            return;
        }
        for (int i = 0; i < accounts.length(); i++) {
            JSONObject a = NativeData.at(accounts, i);
            if (a == null) {
                continue;
            }
            String by = NativeData.str(a, "by", "");
            String key = NativeData.str(a, "key", "");
            String user = NativeData.str(a, "user", "");
            java.util.List<String> vars = new java.util.ArrayList<>();
            addVariant(vars, key);
            addVariant(vars, identityOf(key, user));
            addVariant(vars, user);
            addVariant(vars, NativeData.str(a, "name", ""));
            addVariant(vars, by);
            addVariant(vars, normalizeCheckinId(by));
            AccountRename.harvestNames(ctx,
                    familyOf(by.isEmpty() ? "workbuddy" : by),
                    identityOf(key, user), vars, !key.isEmpty());
        }
    }

    /**
     * 从签到对象里读真实到账积分：credit/points/granted_points，
     * 或 msg 里的「+100积分」。
     *
     * <p>三条防误记（2026-12-31 实测 +100000000积分）：
     * <ul>
     *   <li>对象带 outcome 且不是 claimed/done 时一律 0——签到已
     *       关闭（inactive）的记录上挂的数不是到账；没带 outcome
     *       的是小浣熊领取响应原文，调用方已确认领取成功才读。</li>
     *   <li>reward/amount 只在 claimed/done 时读：关闭状态下那是
     *       活动配置金额；真领取时它可能是到账数（如明珠Ai 的
     *       一亿 token，数值是真的，只是单位不是积分）。</li>
     *   <li>msg 只认带单位的「+N积分/token/额度/credits/points」。</li>
     * </ul>
     * 数值原样保留，单位读 unit 字段/msg 文案，见 SignCenter。
     */
    static double creditOf(JSONObject c) {
        if (c == null) {
            return 0;
        }
        String outcome = NativeData.str(c, "outcome", "");
        if (!outcome.isEmpty() && !CheckinMerge.isDoneGroup(outcome)) {
            return 0;
        }
        for (String k : new String[]{"credit", "points", "granted_points",
                "grantedPoints", "reward", "amount"}) {
            double v = c.optDouble(k, Double.NaN);
            if (!Double.isNaN(v) && v > 0) {
                return CheckinMerge.trustedCredit("claimed", v);
            }
        }
        String msg = NativeData.str(c, "msg", "");
        double v = CheckinMerge.parseAmount(msg);
        if (v <= 0) {
            v = CheckinMerge.parseAmount(NativeData.str(c, "text", ""));
        }
        return v > 0 ? CheckinMerge.trustedCredit("claimed", v) : 0;
    }

    /**
     * 核心签到记录里的到账单位（unit/creditUnit/credit_unit）。
     * 插件领取时读站点响应就知道单位（quota_awarded 是 token、
     * points 是积分、amount 是额度），核心协议带上这个字段后
     * 壳子直接读；现在核心还没带时返回空，SignCenter 再从
     * msg 文案里读明写的单位，都没有就不标单位，不猜。
     */
    static String unitOf(JSONObject c) {
        if (c == null) {
            return "";
        }
        for (String k : new String[]{"unit", "creditUnit", "credit_unit"}) {
            String u = NativeData.str(c, k, "");
            if (!u.trim().isEmpty()) {
                return u.trim();
            }
        }
        return "";
    }

    /**
     * 签到记录的真实发生时间（核心 WorkBuddyCheckin.at，RFC3339）。
     * 日志时间用它，不用壳子同步到这条记录的时刻——以前一轮签到
     * 8 条全打同步那一秒，看着精确其实是假的。解析不到返回 0。
     */
    static long atMs(JSONObject c) {
        if (c == null) {
            return 0;
        }
        long epoch = c.optLong("at", 0);
        if (epoch > 0) {
            return epoch < 100000000000L ? epoch * 1000 : epoch;
        }
        String at = NativeData.str(c, "at", "");
        if (at.isEmpty()) {
            return 0;
        }
        for (String pat : new String[]{
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd HH:mm:ss"}) {
            try {
                java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat(pat, Locale.US);
                f.setTimeZone(java.util.TimeZone.getTimeZone(
                        pat.endsWith("'Z'") ? "UTC" : "Asia/Shanghai"));
                return f.parse(at).getTime();
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    /** quotas 一行的账号显示名：人为重命名（本地缓存/核心 alias）优先。 */
    static String displayAccount(JSONObject q) {
        String provider = NativeData.str(q, "provider", "");
        String user = NativeData.str(q, "user", "");
        String alias = NativeData.str(q, "alias", "");
        AccountRename.remember(provider, user, alias);
        String local = AccountRename.localName(provider, user);
        if (local != null && !local.trim().isEmpty()) {
            return local.trim();
        }
        if (!alias.isEmpty()) {
            return alias;
        }
        if (!user.isEmpty()) {
            return user;
        }
        String seat = NativeData.str(q, "seat", "");
        return seat.isEmpty() ? "账号" : seat;
    }

    /**
     * quotas 一行的供应商显示名：显示具体供应商，不显示承载它的插件名。
     * 一个插件承载多个供应商时（WorkBuddy 插件下有 workbuddy 与
     * workbuddy-ai 两家），行里 name 若只是插件名（WorkBuddy），
     * 按 provider id 显示具体那家（WorkBuddy AI）。
     */
    static String displayProvider(JSONObject q) {
        String provider = NativeData.str(q, "provider", "");
        String title = SignCenter.providerTitle(provider);
        String name = NativeData.str(q, "name", "");
        if (name.isEmpty()) {
            return title;
        }
        String base = SignCenter.providerTitle(vendorOf(provider));
        if (name.equalsIgnoreCase(base) && !title.equalsIgnoreCase(base)) {
            return title;
        }
        return name;
    }

    /**
     * 把 quotas 里每个账号今天的 checkin 结果逐条记进签到日志。
     *
     * <p>这是插件型供应商成功记录的正主：/api/state 里的
     * workbuddyCheckins / checkinPlugins[].checkins 内核并不下发（见
     * NativePageAccounts.addCheckinButton 的注释），只扫 state 的话
     * WorkBuddy / Trae / 各插件签到了、主页也显示已签到，日志里却
     * 一条成功记录都没有。quotas 每行自带 checkin{day,outcome,msg,credit}
     * + alias（重命名）+ name（供应商名），一条不漏。
     * 顺带把 alias 回填 AccountRename，重启后账号名重新对齐。
     */
    static void logQuotas(Context ctx, JSONArray quotas) {
        logQuotas(ctx, quotas, null);
    }

    static void logQuotas(Context ctx, JSONArray quotas, JSONObject state) {
        if (ctx == null || quotas == null) {
            return;
        }
        String today = todayBeijing();
        harvestState(ctx, state);
        // 先把每行能读到的几种名字全部登记，共用名先标歧义，
        // 再逐行记日志，读名不对称也认同一个账号。
        for (int i = 0; i < quotas.length(); i++) {
            JSONObject q = NativeData.at(quotas, i);
            if (q != null) {
                displayAccount(q);
                harvestQuota(ctx, q);
            }
        }
        java.util.Set<String> purgeNames = new java.util.HashSet<>();
        for (int i = 0; i < quotas.length(); i++) {
            JSONObject q = NativeData.at(quotas, i);
            if (q == null) {
                continue;
            }
            String who = displayAccount(q);
            String provider = NativeData.str(q, "provider", "");
            String by = NativeData.str(q, "checkinBy", "");
            // 核心没声明签到能力的供应商（Muse AI 这类）：不是签到，
            // 一行都不该有。不看 row 有没有 checkin 字段——旧版本按
            // 宽松口径写进去的当天日志（可能来自落盘/state 路径）
            // 也要按供应商名清掉，不能留在日志里冒充签到。
            if (!isCapable(state, provider, by)) {
                // state 读不到时 isCapable 只认内置/壳子代签，插件行
                // 一律不记（等下次 state 可读再补），不能因为读不到
                // state 就绕过能力门控把没签到能力供应商记进日志。
                if (state != null) {
                    purgeNames.add(displayProvider(q));
                }
                continue;
            }
            JSONObject c = q.optJSONObject("checkin");
            if (c == null) {
                continue;
            }
            String day = NativeData.str(c, "day", "");
            if (!today.equals(day)) {
                continue;
            }
            String outcome = NativeData.str(c, "outcome", "");
            if (outcome.isEmpty()) {
                continue;
            }
            String vendorKey = !by.isEmpty() ? by : vendorOf(provider);
            // 小浣熊壳子用 XhxClaim 隐藏 WebView 领取，它的失败已经直接写日志、
            // 从不会写进核心 checkin 存储。核心 checkin 里的 raccoon failed
            // 全部来自核心自己又跑了一遍插件浏览器签到（Android 上必败，
            // 如 Unsupported platform: android），不记进壳的签到日志。
            if ((isRaccoon(provider) || isRaccoon(by))
                    && "failed".equals(outcome)) {
                continue;
            }
            SignCenter.account(ctx, vendorKey, displayProvider(q),
                    harvestQuota(ctx, q),
                    who, outcome, creditOf(c),
                    NativeData.str(c, "msg", ""), atMs(c), unitOf(c));
        }
        if (!purgeNames.isEmpty()) {
            SignCenter.purgeTodayByProvider(ctx, purgeNames);
        }
    }

    /**
     * 把 plugin-checkin.json 落盘记录里今天的结果补进日志。
     * quotas 里没出现的插件账号（没用量行/被主页过滤）靠这条兜底，
     * 成功记录不许丢；能对上 quotas 行的用那行的供应商名+重命名账号名，
     * 对不上的也如实记供应商+账号键。去重键与 logQuotas 一致，不重复记。
     */
    static void logDisk(Context ctx, JSONObject recs, JSONArray quotas) {
        logDisk(ctx, recs, quotas, null);
    }

    static void logDisk(Context ctx, JSONObject recs, JSONArray quotas,
                        JSONObject state) {
        if (ctx == null || recs == null) {
            return;
        }
        String today = todayBeijing();
        java.util.List<JSONObject> rows = new java.util.ArrayList<>();
        harvestState(ctx, state);
        if (quotas != null) {
            for (int i = 0; i < quotas.length(); i++) {
                JSONObject q = NativeData.at(quotas, i);
                if (q != null) {
                    rows.add(q);
                    displayAccount(q); // alias 回填，重启后重新对名
                    harvestQuota(ctx, q);
                }
            }
        }
        java.util.Map<String, String> authNames = authNames(ctx);
        harvestAuth(ctx);
        // 多账号同家族配对：raccoon#hash 与 quotas 行字段对不上时，
        // 家族内落盘账号数与 quotas 行数相等就按顺序配对
        // （落盘按 plugin-auth 账号顺序，quotas 按核心账号顺序），
        // 这样能拿到人为重命名名，不再显示内部键。
        java.util.Map<String, JSONObject> pairMap =
                new java.util.HashMap<>();
        {
            java.util.Map<String, java.util.List<String>> diskByFamily =
                    new java.util.LinkedHashMap<>();
            java.util.Iterator<String> dit = recs.keys();
            while (dit.hasNext()) {
                String k = dit.next();
                JSONObject r = recs.optJSONObject(k);
                if (r == null
                        || !today.equals(NativeData.str(r, "day", ""))) {
                    continue;
                }
                int bar = k.indexOf('|');
                String prefix = bar > 0 ? k.substring(0, bar) : k;
                String fam = vendorOf(prefix).toLowerCase(Locale.US);
                diskByFamily.computeIfAbsent(fam,
                        x -> new java.util.ArrayList<>())
                        .add(identityOf(k, ""));
            }
            java.util.Map<String, java.util.List<JSONObject>> rowsByFamily =
                    new java.util.LinkedHashMap<>();
            for (JSONObject q : rows) {
                String fam = vendorOf(NativeData.str(q, "provider", ""))
                        .toLowerCase(Locale.US);
                rowsByFamily.computeIfAbsent(fam,
                        x -> new java.util.ArrayList<>()).add(q);
            }
            java.util.List<String> authOrder =
                    new java.util.ArrayList<>(authNames.keySet());
            for (java.util.Map.Entry<String, java.util.List<String>> e
                    : diskByFamily.entrySet()) {
                java.util.List<JSONObject> famRows =
                        rowsByFamily.get(e.getKey());
                if (famRows == null
                        || famRows.size() != e.getValue().size()
                        || e.getValue().size() < 2) {
                    continue;
                }
                java.util.List<String> ids =
                        new java.util.ArrayList<>(e.getValue());
                ids.sort((a, b) -> {
                    int ia = authOrder.indexOf(a);
                    int ib = authOrder.indexOf(b);
                    if (ia >= 0 && ib >= 0) {
                        return Integer.compare(ia, ib);
                    }
                    if (ia >= 0) {
                        return -1;
                    }
                    if (ib >= 0) {
                        return 1;
                    }
                    return a.compareTo(b);
                });
                for (int i = 0; i < ids.size(); i++) {
                    pairMap.put(ids.get(i), famRows.get(i));
                }
            }
        }
        java.util.Iterator<String> it = recs.keys();
        while (it.hasNext()) {
            String k = it.next();
            JSONObject r = recs.optJSONObject(k);
            if (r == null || !today.equals(NativeData.str(r, "day", ""))) {
                continue;
            }
            String outcome = NativeData.str(r, "outcome", "");
            if (outcome.isEmpty()) {
                continue;
            }
            int bar = k.indexOf('|');
            String prefix = bar > 0 ? k.substring(0, bar) : k;
            if (isRaccoon(prefix) && "failed".equals(outcome)) {
                continue;
            }
            String identity = identityOf(k, "");
            if (!isCapable(state, prefix, identity)
                    && !isCapable(state, identity, prefix)) {
                continue;
            }
            String authName = authNames.get(identity);
            java.util.List<String> diskVars =
                    new java.util.ArrayList<>();
            addVariant(diskVars, k);
            addVariant(diskVars, identity);
            addVariant(diskVars, authName);
            addVariant(diskVars, prefix);
            String diskCanonical = AccountRename.harvestNames(ctx,
                    familyOf(prefix), identity, diskVars,
                    identity.contains("#") || identity.contains("|"));
            JSONObject q = matchQuotaRow(ctx, rows, prefix, identity,
                    outcome, authName, today);
            if (q == null) {
                q = pairMap.get(identity);
            }
            String provName;
            String who;
            String dedupeId = identity;
            String vendorKey = vendorOf(prefix);
            if (q != null) {
                // 对上 quotas 行：供应商显示具体那家，账号用重命名名，
                // 去重身份与 logQuotas 一致，同一成功不记两条。
                provName = displayProvider(q);
                who = displayAccount(q);
                dedupeId = harvestQuota(ctx, q);
                if (dedupeId.isEmpty()) {
                    dedupeId = diskCanonical;
                }
                vendorKey = vendorOf(NativeData.str(q, "provider", prefix));
            } else {
                // 没对上：身份本身是供应商变体 id 时显示具体供应商
                // （workbuddy-ai → WorkBuddy AI），账号退回手机号名/身份键。
                provName = identity.contains("#")
                        ? SignCenter.providerTitle(prefix)
                        : SignCenter.providerTitle(identity);
                who = authName != null && !authName.isEmpty()
                        ? authName : identity;
                dedupeId = diskCanonical;
            }
            double credit = creditOf(r);
            if (credit <= 0 && q != null) {
                // 落盘记录没带积分时，从 quotas 行 checkin 读真实值
                credit = creditOf(q.optJSONObject("checkin"));
            }
            long at = atMs(r);
            if (at <= 0 && q != null) {
                at = atMs(q.optJSONObject("checkin"));
            }
            SignCenter.account(ctx, vendorKey, provName, dedupeId,
                    who, outcome, credit,
                    NativeData.str(r, "msg", ""), at, unitOf(r));
        }
    }

    /**
     * 落盘记录对 quotas 行：落盘键形如「插件id|账号键」，账号键常是
     * 供应商 id（workbuddy-ai/trae-cn/omniai）或 raccoon#hash，
     * 与 quotas 行的 checkinKey 身份不一定同格式，只按身份精确对
     * 会对不上，日志就只剩内部键、没有重命名账号名。多路匹配：
     * 身份/字段精确 → plugin-auth 手机号链 → 供应商单行 →
     * 同家族且 outcome 唯一。
     */
    private static JSONObject matchQuotaRow(Context ctx,
                                            java.util.List<JSONObject> rows,
                                            String prefix, String identity,
                                            String outcome, String authName,
                                            String today) {
        // 变体表先对：落盘身份/手机号名任一变体命中某行账号
        // 的 canonical，就是那一行（读名不对称也对得上）。
        java.util.List<String> probe = new java.util.ArrayList<>();
        addVariant(probe, identity);
        addVariant(probe, authName);
        String canonical = AccountRename.lookupNames(ctx,
                familyOf(prefix), probe);
        if (canonical != null) {
            for (JSONObject q : rows) {
                if (canonical.equals(harvestQuota(ctx, q))) {
                    return q;
                }
            }
        }
        for (JSONObject q : rows) {
            String[] fields = {
                    identityOf(NativeData.str(q, "checkinKey", ""),
                            NativeData.str(q, "user", "")),
                    NativeData.str(q, "user", ""),
                    NativeData.str(q, "alias", ""),
                    NativeData.str(q, "seat", ""),
                    NativeData.str(q, "key", ""),
                    NativeData.str(q, "account", ""),
            };
            for (String f : fields) {
                if (!f.isEmpty() && f.equalsIgnoreCase(identity)) {
                    return q;
                }
            }
            if (authName != null && !authName.isEmpty()) {
                for (String f : fields) {
                    if (f.equalsIgnoreCase(authName)) {
                        return q;
                    }
                }
            }
        }
        java.util.List<JSONObject> byProvider = new java.util.ArrayList<>();
        java.util.List<JSONObject> byFamily = new java.util.ArrayList<>();
        for (JSONObject q : rows) {
            String prov = NativeData.str(q, "provider", "");
            if (prov.equalsIgnoreCase(identity)
                    || prov.equalsIgnoreCase(prefix)) {
                byProvider.add(q);
            }
            if (vendorOf(prov).equalsIgnoreCase(vendorOf(prefix))
                    || vendorOf(prov).equalsIgnoreCase(vendorOf(identity))) {
                byFamily.add(q);
            }
        }
        JSONObject one = uniqueByOutcome(byProvider, outcome, today);
        if (one != null) {
            return one;
        }
        if (byProvider.size() == 1) {
            return byProvider.get(0);
        }
        one = uniqueByOutcome(byFamily, outcome, today);
        if (one != null) {
            return one;
        }
        return byFamily.size() == 1 ? byFamily.get(0) : null;
    }

    /** 候选行里今天 outcome 与落盘一致的恰好一行时返回它。 */
    private static JSONObject uniqueByOutcome(
            java.util.List<JSONObject> cands, String outcome, String today) {
        JSONObject found = null;
        for (JSONObject q : cands) {
            JSONObject c = q.optJSONObject("checkin");
            if (c != null && today.equals(NativeData.str(c, "day", ""))
                    && outcome.equals(NativeData.str(c, "outcome", ""))) {
                if (found != null) {
                    return null;
                }
                found = q;
            }
        }
        return found;
    }

    /**
     * plugin-auth.json 里账号键 → 卡面名（手机号）。只读名字对账号，
     * 不碰 token 内容。raccoon#hash 靠这条链对回 quotas 行的
     * user/alias，再显示人为重命名名。
     */
    private static java.util.Map<String, String> authNames(Context ctx) {
        java.util.Map<String, String> out =
                new java.util.LinkedHashMap<>();
        try {
            java.io.File f = new java.io.File(
                    GatewayService.dataDir(ctx), "plugin-auth.json");
            if (!f.isFile() || f.length() == 0) {
                return out;
            }
            byte[] buf = new byte[(int) Math.min(f.length(), 4L * 1024 * 1024)];
            int off = 0;
            try (java.io.FileInputStream in =
                         new java.io.FileInputStream(f)) {
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n <= 0) {
                        break;
                    }
                    off += n;
                }
            }
            JSONObject all = new JSONObject(
                    new String(buf, 0, off, "UTF-8"));
            java.util.Iterator<String> it = all.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject a = all.optJSONObject(k);
                if (a == null) {
                    continue;
                }
                String name = a.optString("cardName", "");
                if (name.isEmpty()) {
                    name = a.optString("accountId", "");
                }
                if (name.isEmpty()) {
                    name = a.optString("name", "");
                }
                if (!name.isEmpty()) {
                    out.put(k, name);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * plugin-auth.json 里每个账号能读到的全部名字变体全部登记
     * （键、cardName、name、user、phone、accountId），不碰
     * token/access 内容。之后落盘 hash、quotas alias、手机号
     * 任一读法都对得回同一个账号。
     */
    static void harvestAuth(Context ctx) {
        try {
            java.io.File f = new java.io.File(
                    GatewayService.dataDir(ctx), "plugin-auth.json");
            if (!f.isFile() || f.length() == 0) {
                return;
            }
            byte[] buf = new byte[(int) Math.min(f.length(),
                    4L * 1024 * 1024)];
            int off = 0;
            try (java.io.FileInputStream in =
                         new java.io.FileInputStream(f)) {
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n <= 0) {
                        break;
                    }
                    off += n;
                }
            }
            JSONObject all = new JSONObject(
                    new String(buf, 0, off, "UTF-8"));
            java.util.Iterator<String> it = all.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject a = all.optJSONObject(k);
                if (a == null) {
                    continue;
                }
                java.util.List<String> vars =
                        new java.util.ArrayList<>();
                addVariant(vars, k);
                for (String field : new String[]{"cardName", "name",
                        "user", "phone", "accountId", "account",
                        "alias", "seat"}) {
                    addVariant(vars, a.optString(field, ""));
                }
                int hash = k.indexOf('#');
                String fam = hash > 0 ? k.substring(0, hash) : k;
                AccountRename.harvestNames(ctx, familyOf(fam), k,
                        vars, true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把核心返回的 WorkBuddyCheckin[] 逐账号记进签到日志。 */
    static void logResults(Context ctx, String vendorKey, JSONArray rs) {
        logResults(ctx, vendorKey, null, rs, null);
    }

    static void logResults(Context ctx, String vendorKey, String providerName,
                           JSONArray rs) {
        logResults(ctx, vendorKey, providerName, rs, null);
    }

    /**
     * 记核心签到结果——按被记录供应商自身的 vendorKey 过能力门控。
     * state 为 null 时只有内置四家/豆包/小浣熊能过（isCapable 本身兜底）；
     * 插件/中转必须有核心 checkinPlugins/checkinRelays 声明才记。
     */
    static void logResults(Context ctx, String vendorKey, String providerName,
                           JSONArray rs, JSONObject state) {
        if (rs == null) {
            return;
        }
        String today = todayBeijing();
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = NativeData.at(rs, i);
            if (r == null) {
                continue;
            }
            if (!isCapable(state, vendorKey, "")) {
                continue;
            }
            if (isRaccoon(vendorKey)
                    && "failed".equals(NativeData.str(r, "outcome", ""))) {
                continue;
            }
            String day = NativeData.str(r, "day", "");
            if (!day.isEmpty() && !today.equals(day)) {
                continue;
            }
            String user = NativeData.str(r, "user", "");
            String alias = NativeData.str(r, "alias", "");
            String pid = vendorKey != null && vendorKey.startsWith("plugin:")
                    ? vendorKey.substring("plugin:".length()) : vendorKey;
            AccountRename.remember(pid, user, alias);
            String who = AccountRename.localName(pid, user);
            if (who == null || who.trim().isEmpty()) {
                who = !alias.isEmpty() ? alias
                        : NativeData.str(r, "name", "");
            }
            if (who.isEmpty()) {
                who = user;
            }
            String rawKey = NativeData.str(r, "checkinKey",
                    NativeData.str(r, "key",
                            NativeData.str(r, "account", "")));
            String identity = identityOf(rawKey,
                    !user.isEmpty() ? user : who);
            java.util.List<String> vars = new java.util.ArrayList<>();
            addVariant(vars, rawKey);
            addVariant(vars, identity);
            addVariant(vars, user);
            addVariant(vars, alias);
            addVariant(vars, NativeData.str(r, "name", ""));
            addVariant(vars, who);
            identity = AccountRename.harvestNames(ctx,
                    familyOf(vendorKey), identity, vars,
                    !rawKey.isEmpty());
            SignCenter.account(ctx, vendorKey,
                    providerName == null || providerName.isEmpty()
                            ? SignCenter.providerTitle(vendorKey)
                            : providerName,
                    identity, who,
                    NativeData.str(r, "outcome", ""),
                    creditOf(r),
                    NativeData.str(r, "msg", ""), atMs(r), unitOf(r));
        }
    }

    /**
     * 从页面缓存的 quotas 里找某个账号的行（不发网络请求）。
     * 小浣熊领取在启动早期跑，手里只有 plugin-auth 的手机号名；
     * 靠缓存 quotas 对回核心 alias（人为重命名）和供应商名再记日志。
     * 缓存没有就返回 null，调用方退回原名，之后 logQuotas 同步时
     * 同一去重键不会重复记。
     */
    static JSONObject cachedQuotaRow(Context ctx, String providerHint,
                                     String identity, String user) {
        try {
            for (String path : new String[]{"/api/usage/quotas?asked=1",
                    "/api/usage/quotas"}) {
                MagpieApi.Result r = MagpieApi.cached(ctx, path);
                if (r == null || r.array() == null) {
                    continue;
                }
                JSONArray arr = r.array();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject q = NativeData.at(arr, i);
                    if (q == null) {
                        continue;
                    }
                    String prov = NativeData.str(q, "provider", "");
                    if (providerHint != null && !providerHint.isEmpty()
                            && !vendorOf(prov).equals(vendorOf(providerHint))
                            && !(isRaccoon(providerHint) && isRaccoon(prov))) {
                        continue;
                    }
                    String id = identityOf(
                            NativeData.str(q, "checkinKey", ""),
                            NativeData.str(q, "user", ""));
                    if ((identity != null && !identity.isEmpty()
                            && identity.equals(id))
                            || (user != null && !user.isEmpty()
                            && (user.equals(NativeData.str(q, "user", ""))
                            || user.equals(NativeData.str(q, "alias", ""))))) {
                        return q;
                    }
                    // 变体表对名：identity/user 任一变体与这行
                    // 账号同 canonical，就是这行。
                    java.util.List<String> probe =
                            new java.util.ArrayList<>();
                    addVariant(probe, identity);
                    addVariant(probe, user);
                    String canonical = AccountRename.lookupNames(ctx,
                            familyOf(prov), probe);
                    if (canonical != null
                            && canonical.equals(harvestQuota(ctx, q))) {
                        return q;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 把核心状态里今天已有的签到结果补进日志——核心自己按点跑的自动签到
     * （内置四家 + 其它插件）壳不直接触发，靠这个扫一遍补上；同一账号
     * 同一结果一天只记一条（SignCenter.account 去重）。
     */
    static void syncCheckinLogs(Context ctx) {
        try {
            // quotas 是正主（每账号 checkin+alias+供应商名），state 与
            // 落盘记录兜底；三路同一去重键，谁先记到算谁的。
            JSONObject st = fetchState(ctx);
            JSONArray quotas = null;
            MagpieApi.Result q = MagpieApi.quotas(ctx, MagpieApi.READ_MS);
            if (q.ok() && q.array() != null) {
                quotas = q.array();
                logQuotas(ctx, quotas, st);
            }
            logState(ctx, st);
            logDisk(ctx, diskRecords(ctx), quotas, st);
            purgeNonCapableToday(ctx, st);
            SignCenter.normalizeCheckinLogs(ctx);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 清掉今天日志键里属于「没有签到能力的供应商」的误记条目（如 Muse AI）。
     * state 读不到时绝不清（防止把真记录误删）；豆包/小浣熊壳代签永不删。
     * 按条目 key 的 vendor 段判，不依赖显示名（重命名/同名都不会误伤）。
     */
    private static void purgeNonCapableToday(Context ctx, JSONObject st) {
        if (ctx == null || st == null) {
            return;
        }
        // 声明数组本身没读到时（例如 /api/settings 超时没合并进 state），
        // 分不清「没声明」和「没拿到」，绝不清历史记录。
        if (st.optJSONArray("checkinPlugins") == null
                && st.optJSONArray("checkinRelays") == null) {
            return;
        }
        try {
            SignCenter.purgeTodayByFilter(ctx, (vp, e) -> {
                if (vp == null || vp.isEmpty()) {
                    return true; // 无 key 的旧条目交给按供应商名的清理处理
                }
                if (isRaccoon(vp)) {
                    // 只删核心插件浏览器签到失败后误吞进来的条目（带插件失败模板
                    // 或 Unsupported platform 特征）；壳 XhxClaim 自己记的领取失败保留。
                    String o = e.optString("outcome", "");
                    String m = e.optString("msg", "") + " " + e.optString("text", "");
                    if ("failed".equals(o) && (m.contains("领取每日积分失败")
                            || m.contains("Unsupported platform"))) {
                        return false;
                    }
                    return true;
                }
                if (isDoubao(vp)) {
                    return true;
                }
                return isCapable(st, vp, "");
            });
        } catch (Throwable ignored) {
        }
    }

    /** 把一份 /api/state 里今天已有的签到结果补进日志（同结果一天只记一次）。 */
    static void logState(Context ctx, JSONObject st) {
        if (st == null) {
            return;
        }
        try {
            for (String[] b : BUILTIN) {
                logResults(ctx, b[0], null, st.optJSONArray(b[1]), st);
            }
            // 插件与中转都是核心声明的签到能力，两路都记；
            // 小浣熊也记：XhxClaim 记的是领取动作，这里补的是核心
            // 记录，归并后同一账号一天只留最终状态一条。统一过 isCapable 门控。
            for (String[] src : new String[][]{
                    {"checkinPlugins", "plugin:"},
                    {"checkinRelays", "relay:"}}) {
                JSONArray ps = st.optJSONArray(src[0]);
                if (ps == null) {
                    continue;
                }
                for (int i = 0; i < ps.length(); i++) {
                    JSONObject p = NativeData.at(ps, i);
                    if (p == null) {
                        continue;
                    }
                    String id = NativeData.str(p, "id", "");
                    if (id.isEmpty()) {
                        continue;
                    }
                    logResults(ctx, src[1] + id,
                            NativeData.str(p, "name", ""),
                            p.optJSONArray("checkins"), st);
                }
            }
        } catch (Throwable ignored) {
        }
        // 顺手清理历史已误写进来的非能力供应商条目：进账号页/同步时都会调到这里
        purgeNonCapableToday(ctx, st);
    }

    /**
     * 这个 outcome 是不是「今天真的签到了」：核心只有 claimed / done 算已签。
     *
     * <p>captcha / action_required / own-app / inactive / ineligible 都表示
     * 今天还没签到（要用户处理或没有活动）；只看 !failed 会把 captcha 当成
     * 已签到（小浣熊今日积分待领取就是这个 outcome），界面就会谎报「已签到」。
     */
    static boolean isDoneOutcome(String outcome) {
        return "claimed".equals(outcome) || "done".equals(outcome);
    }

    /** 北京时间 ISO 时间串（RFC3339），写 core 的签到记录用。 */
    private static String isoNowBeijing() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX",
                Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new Date());
    }

    /**
     * 壳替插件把积分领了之后，把核心 plugin-checkin.json 里这些账号今天的
     * 签到记录补成 done。
     *
     * <p>为什么需要：核心对非 qoder/zcode 插件当天存下的 captcha（待验证）
     * 结果按「当天已定」处理——plugin-checkin 这个立即签到入口也不会再问
     * 插件（settled），记录会卡在 captcha 一整天：账号页显示待验证、
     * 「已签到」标签/计数不刷新，即使壳已经把积分领到。这里把记录改成
     * done 并清掉旧的 until/offline，再让核心重读该供应商额度（积分）。
     *
     * @param authKeys plugin-auth.json 的账号键（raccoon / raccoon#...xyzxxxxxx）
     */
    static void markPluginCheckinDone(Context ctx, String pluginId,
                                      java.util.List<String> authKeys) {
        markPluginCheckinDone(ctx, pluginId, authKeys,
                "今日每日积分已领取");
    }

    static void markPluginCheckinDone(Context ctx, String pluginId,
                                      java.util.List<String> authKeys,
                                      String msg) {
        if (pluginId == null || pluginId.isEmpty()
                || authKeys == null || authKeys.isEmpty()) {
            return;
        }
        try {
            File dir = GatewayService.dataDir(ctx);
            File f = new File(dir, "plugin-checkin.json");
            JSONObject all = new JSONObject();
            if (f.isFile()) {
                try (FileInputStream in = new FileInputStream(f)) {
                    byte[] b = new byte[(int) Math.min(f.length(), 4L * 1024 * 1024)];
                    int off = 0, n;
                    while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) {
                        off += n;
                    }
                    String text = new String(b, 0, off, "UTF-8").trim();
                    if (!text.isEmpty()) {
                        all = new JSONObject(text);
                    }
                }
            }
            String day = todayBeijing();
            String now = isoNowBeijing();
            for (String k : authKeys) {
                if (k == null || k.isEmpty()) {
                    continue;
                }
                String recKey = pluginId + "|" + k;
                JSONObject rec = all.optJSONObject(recKey);
                if (rec == null) {
                    rec = new JSONObject();
                }
                rec.put("day", day);
                rec.put("at", now);
                rec.put("outcome", "done");
                rec.put("msg", msg);
                // 不抹掉已写入的 credit/unit：核心落盘同步 logDisk 也会读到它，
                // 避免壳写过 done 后把「+N积分」冲成「已签到」。
                if (!rec.has("credit")) {
                    double oldC = rec.optDouble("points", 0);
                    if (oldC > 0) rec.put("credit", oldC);
                }
                rec.put("claimed", now);
                rec.remove("until");
                rec.remove("offline");
                rec.remove("tries");
                all.put(recKey, rec);
            }
            File tmp = new File(dir, "plugin-checkin.json.tmp-" + System.nanoTime());
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(all.toString().getBytes("UTF-8"));
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "markPluginCheckinDone(" + pluginId + "): " + t);
            return;
        }
        try {
            // 让核心重读这家供应商的额度（积分余额/签到状态一起刷新）
            MagpieApi.post(ctx, "/api/usage/quotas/refresh?provider="
                    + android.net.Uri.encode(pluginId), null, MagpieApi.READ_SLOW_MS);
        } catch (Throwable ignored) {
        }
    }

    /** 北京时间今天，yyyy-MM-dd。 */
    static String todayBeijing() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new Date());
    }

    /**
     * 这家供应商今天的签到状态。
     *
     * @return "done"=已签（claimed/done），"due"=今天还没签，
     *         "none"=这家没有可签的账号，"off"=自动签到关着（仍可手动签）
     */
    static String statusOf(JSONObject state, String providerId) {
        String vendor = vendorOf(providerId);
        String api = builtinApi(vendor);
        String today = todayBeijing();
        try {
            JSONArray arr = null;
            if (api != null) {
                for (String[] b : BUILTIN) {
                    if (b[0].equals(api)) {
                        arr = state.optJSONArray(b[1]);
                    }
                }
            } else {
                JSONArray ps = state.optJSONArray("checkinPlugins");
                if (ps != null) {
                    String id = vendor.substring("plugin:".length());
                    for (int i = 0; i < ps.length(); i++) {
                        JSONObject pc = NativeData.at(ps, i);
                        if (pc != null && id.equalsIgnoreCase(
                                NativeData.str(pc, "id", ""))) {
                            arr = pc.optJSONArray("checkins");
                            break;
                        }
                    }
                }
            }
            if (arr == null || arr.length() == 0) {
                // 没有记录：内置四家当作「今天还没签」，插件型才判 none
                return api != null ? "due" : "none";
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject c = NativeData.at(arr, i);
                if (c == null) {
                    continue;
                }
                String day = NativeData.str(c, "day", "");
                String outcome = NativeData.str(c, "outcome", "");
                boolean again = NativeData.flag(c, "again");
                if (today.equals(day) && isDoneOutcome(outcome) && !again) {
                    return "done";
                }
            }
            return "due";
        } catch (Exception e) {
            Log.w(TAG, "statusOf: " + e.getMessage());
            return "none";
        }
    }

    /** 立即签到这家。返回 null=成功（结果已写进 state），否则错误文案。 */
    static String checkinNow(Context ctx, String providerId, JSONObject[] stateOut) {
        String vendor = vendorOf(providerId);
        String api = builtinApi(vendor);
        // 没声明签到能力的插件/中转绝不发签到请求（补签按钮/手动入口以前不判能力，
        // 直接打给核心，失败后还被下面 logResults 记成「签到失败」）。
        JSONObject before = (stateOut != null && stateOut.length > 0 && stateOut[0] != null)
                ? stateOut[0] : fetchStateLast(ctx);
        if (!isCapable(before, providerId, "")
                || (before == null && api == null && !isDoubao(providerId)
                        && !isRaccoon(providerId))) {
            return "这家没有签到能力";
        }
        String path;
        String body = null;
        if (api != null) {
            path = "/api/usage/" + api + "-checkin";
        } else {
            path = "/api/usage/plugin-checkin";
            try {
                body = new JSONObject().put("provider",
                        vendor.substring("plugin:".length())).toString();
            } catch (Exception e) {
                return e.getMessage();
            }
        }
        MagpieApi.Result r = MagpieApi.post(ctx, path, body, MagpieApi.WRITE_MS);
        if (!r.ok()) {
            return r.why();
        }
        // 逐账号记签到日志（所有供应商通用；同结果一天只记一次）
        // 签完重读 state（?last=1 是旧快照，要用现算的）
        JSONObject fresh = fetchState(ctx);
        logResults(ctx, vendorOf(providerId), null, r.array(),
                fresh != null ? fresh : before);
        if (fresh != null) {
            stateOut[0] = fresh;
            logState(ctx, fresh);
        }
        // 接口返回数组可能为空（核心只回状态），再扫 quotas+落盘兜底，
        // 保证这次签到的成功记录真实进日志（带供应商/重命名账号/+积分）。
        try {
            MagpieApi.Result q = MagpieApi.quotas(ctx, MagpieApi.READ_MS);
            JSONArray quotas = q.ok() ? q.array() : null;
            logQuotas(ctx, quotas, stateOut[0]);
            logDisk(ctx, diskRecords(ctx), quotas, stateOut[0]);
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 读自动签到开关（内置四家 + 插件型），**有效值**。
     *
     * <p>对齐上游 {@code PluginCheckinOn} 的优先级：插件层的显式值
     * （settings.pluginCheckins["trae-cn"] 这类）**优先于**供应商级
     * （settings.traeCheckin）。网页 provider 详情里那两行是两个独立开关，
     * 用户关掉下面那行（插件层）时上面那行（供应商级）不变——壳如果只读
     * 供应商级，就会「网页关了壳没反应」。所以这里按有效值读。
     */
    static Map<String, Boolean> switches(JSONObject state) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        try {
            JSONObject st = state.optJSONObject("settings");
            JSONObject pc = st == null ? null : st.optJSONObject("pluginCheckins");
            for (String[] b : BUILTIN) {
                String key = b[0] + "Checkin";
                boolean on = st != null && st.optBoolean(key, false);
                // 插件层显式值优先（内置四家对应的插件 provider id）
                if (pc != null) {
                    String[] ids = inheritedIdsOf(b[0]);
                    for (String id : ids) {
                        if (pc.has(id)) {
                            on = pc.optBoolean(id, on);
                        }
                    }
                }
                out.put(b[0], on);
            }
            JSONArray ps = state.optJSONArray("checkinPlugins");
            if (ps != null) {
                for (int i = 0; i < ps.length(); i++) {
                    JSONObject p = NativeData.at(ps, i);
                    if (p == null) {
                        continue;
                    }
                    String id = NativeData.str(p, "id", "");
                    // 上游规则：显式 false 优先，其次 checkinPlugins.on，
                    // 都没有时内置四家的插件跟内置开关走
                    boolean on;
                    if (pc != null && pc.has(id)) {
                        on = pc.optBoolean(id, false);
                    } else {
                        on = p.optBoolean("on", false);
                    }
                    out.put("plugin:" + id, on);
                }
            }
            // 补回 pluginCheckins 里有、但 checkinPlugins 数组里没出现的
            // 插件——只补确实有签到能力的（isCapable）：小浣熊由壳滑块领取、
            // 核心不声明 auth.checkin；WorkBuddy AI 这类继承内置能力的变体
            // 也只在 pluginCheckins 有开关。Muse/CloudBase 没能力，
            // isCapable=false，不会混回来。
            if (pc != null) {
                java.util.Iterator<String> it = pc.keys();
                while (it.hasNext()) {
                    String id = it.next();
                    String key = "plugin:" + id;
                    if (!out.containsKey(key) && isCapable(state, id, null)) {
                        out.put(key, pc.optBoolean(id, false));
                    }
                }
            }
            // 中转签到：只列核心声明的 checkinRelays，开关值读声明里的 on
            // （settings.relayCheckins 的有效值核心已经算好）。
            JSONArray rs = state.optJSONArray("checkinRelays");
            if (rs != null) {
                for (int i = 0; i < rs.length(); i++) {
                    JSONObject r = NativeData.at(rs, i);
                    if (r == null) {
                        continue;
                    }
                    String id = NativeData.str(r, "id", "");
                    if (!id.isEmpty()) {
                        out.put("relay:" + id, r.optBoolean("on", false));
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "switches: " + e.getMessage());
        }
        return out;
    }

    /**
     * 内置 vendor → 它在网页「供应商设置」里的插件层 id（上游
     * PLUGIN_CHECKIN_INHERITS 的反向：那些行的开关就是 pluginCheckins[id]）。
     *
     * <p>为什么要有这张表：Trae CN 这类供应商有**两层**开关——供应商级
     * （settings.traeCheckin）和插件层（settings.pluginCheckins["trae-cn"]）。
     * 上游的继承规则是「插件层没显式设置时跟供应商层」，网页 UI 里两层是
     * 两行独立开关。壳只写供应商级的话，网页里那行（如果用户曾碰过它，
     * 显式值优先）看起来完全没反应——就是爸爸碰到的「双向都不同步」。
     * 所以壳切内置四家的开关时**两层一起写**，保证任何一处看都一致。
     */
    private static final String[][] INHERITED_PLUGIN_IDS = {
            {"workbuddy", "workbuddy"},
            {"trae", "trae-cn"},
            {"minimax", "minimax-code"},
            {"minimax", "minimax-code-global"},
            {"qoder", "qoder"},
            {"qoder", "qoder-cn"},
    };

    /**
     * 这家有多少个账号被单独关掉了（settings.checkinOff 里 "vendor|account"）。
     *
     * <p>网页里每个账号自己还有一行「每日自动签到」开关，关掉就写进
     * checkinOff。壳的弹窗原来只显示供应商级开关，账号级关掉了完全看不出来。
     */
    static int offAccountCount(JSONObject state, String vendor) {
        return offAccountCount(state, vendor, null);
    }

    /**
     * 这家有多少个**当前真实存在**的账号被单独关掉了。
     *
     * <p>settings.checkinOff 是历史累积的数组，删掉的账号留下的记录**不会
     * 自动清理**。所以不能只按 vendor 前缀数条数——那会把早就删掉的账号
     * 也算成「已关闭」（WorkBuddy 一度报「10 个账号已单独关闭」，实际只有
     * 2 个账号且都开着）。正确做法是拿 quotas 里每个账号的 checkinKey
     * （形如 {@code workbuddy|workbuddy#gms2eq}）去和 checkinOff 求交集。
     *
     * @param list 这家供应商的 quota 条目；为 null 时退回按前缀计数
     */
    static int offAccountCount(JSONObject state, String vendor,
                               java.util.List<org.json.JSONObject> list) {
        return offAccountCount(state, vendor, list, null);
    }

    /**
     * 同 {@link #offAccountCount(JSONObject, String, java.util.List)}，但
     * exclude 里的 checkinKey（壳因额度失败自动关掉的）不算。
     */
    static int offAccountCount(JSONObject state, String vendor,
                               java.util.List<org.json.JSONObject> list,
                               java.util.Set<String> exclude) {
        try {
            JSONObject st = state.optJSONObject("settings");
            JSONArray off = st == null ? null : st.optJSONArray("checkinOff");
            if (off == null || off.length() == 0) {
                return 0;
            }
            java.util.Set<String> offSet = new java.util.HashSet<String>();
            for (int i = 0; i < off.length(); i++) {
                String k = off.optString(i, "");
                if (!k.isEmpty()) {
                    offSet.add(k);
                }
            }
            // 有真实账号清单：只数交集（口径最准，忽略已删账号的残留记录）
            if (list != null && !list.isEmpty()) {
                int n = 0;
                for (org.json.JSONObject q : list) {
                    String key = NativeData.str(q, "checkinKey", "");
                    if (!key.isEmpty() && offSet.contains(key)
                            && (exclude == null || !exclude.contains(key))) {
                        n++;
                    }
                }
                return n;
            }
            // 没有清单：退回按前缀计数（旧行为，可能含残留）
            java.util.Set<String> pre = diskPrefixes(vendor);
            int n = 0;
            for (String k : offSet) {
                if (exclude != null && exclude.contains(k)) {
                    continue;
                }
                int bar = k.indexOf('|');
                if (bar > 0 && prefixMatches(pre, k.substring(0, bar))) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 额度读取失败：quotas 行带 error（403/超时/读不到都算）。 */
    static boolean quotaFailed(JSONObject q) {
        return q != null && !NativeData.str(q, "error", "").isEmpty();
    }

    /**
     * 账号掉线（登录失效、需要重新登录）判定——不等于额度读取失败。
     * 只有核心明确说登录不行了才算：
     * 1) provider 快照 logins[].lapsed 非空（核心：登录失效要重登）；
     * 2) accountRests 里有生效的 why="auth"（RestAlert 口径：需要重新登录）；
     * 3) 额度行 error 文本明确是登录失效（401 / signed out / 重新登录等）。
     * 超时、限流、网络这类额度读取失败不算掉线。
     */
    static boolean offline(JSONObject q, JSONObject provider) {
        if (q == null) {
            return false;
        }
        return offlineUser(provider, NativeData.str(q, "user", ""),
                NativeData.str(q, "error", ""));
    }

    /** 按账号 user + 错误文案判掉线（供应商管理页没有 quota 行时也能用）。 */
    static boolean offlineUser(JSONObject provider, String user, String err) {
        String user0 = user == null ? "" : user;
        if (provider != null && !user0.isEmpty()) {
            JSONObject acct = provider.optJSONObject("account");
            JSONArray logins = NativeData.arr(acct, "logins");
            for (int i = 0; i < logins.length(); i++) {
                JSONObject l = NativeData.at(logins, i);
                if (l != null
                        && NativeData.str(l, "user", "").equalsIgnoreCase(user0)
                        && !NativeData.str(l, "lapsed", "").isEmpty()) {
                    return true;
                }
            }
            java.util.List<JSONObject> rests = RestAlert.shown(provider, user0);
            for (JSONObject r : rests) {
                if (r != null && "auth".equals(NativeData.str(r, "why", ""))) {
                    return true;
                }
            }
        }
        String err0 = err == null ? "" : err;
        if (!err0.isEmpty()) {
            String e = err0.toLowerCase(Locale.US);
            if (e.contains("signed out") || e.contains("sign in again")
                    || e.contains("sign-in has expired")
                    || e.contains("token expired")
                    || e.contains("invalid_grant")
                    || e.contains("unauthorized")
                    || e.matches("(?s).*\\b401\\b.*")
                    || err0.contains("重新登录") || err0.contains("登录失效")
                    || err0.contains("登录已过期") || err0.contains("未登录")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 全部账号额度都读取失败的供应商集合（vendorOf 归一 + 原 provider id）。
     * 自动签到名单用它整家排除；有一家账号读成功就不在集合里。
     */
    static java.util.Set<String> quotaFailedOnlyVendors(JSONArray quotas) {
        java.util.Map<String, Boolean> anyOk = new java.util.HashMap<>();
        if (quotas != null) {
            for (int i = 0; i < quotas.length(); i++) {
                JSONObject q = NativeData.at(quotas, i);
                if (q == null) {
                    continue;
                }
                String v = vendorOf(NativeData.str(q, "provider", ""));
                Boolean ok = anyOk.get(v);
                anyOk.put(v, Boolean.TRUE.equals(ok) || !quotaFailed(q));
            }
        }
        java.util.Set<String> out = new java.util.HashSet<>();
        for (java.util.Map.Entry<String, Boolean> e : anyOk.entrySet()) {
            if (!Boolean.TRUE.equals(e.getValue())) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    /**
     * 额度读取失败的账号真停自动签到：往核心写账号级关闭
     * （POST /api/settings/checkin-account {key,on}），额度恢复后
     * 把壳自己关的重新打开。用户手动关的（已在 checkinOff 且不是
     * 壳关的）绝不碰。state 读不到时不调用（分不清谁关的）。
     * 在后台线程跑；写失败记 AppTrace（诊断包能看到），下次同步重试。
     * 注意：这只能停掉之后的轮次，核心已经跑完的那一轮拦不回来。
     */
    static void syncQuotaFailCheckinOff(Context ctx, JSONArray quotas,
                                        JSONObject state) {
        try {
            if (quotas == null || state == null) {
                return;
            }
            java.util.Set<String> offNow = new java.util.HashSet<>();
            JSONObject st = state.optJSONObject("settings");
            JSONArray off = st == null ? null : st.optJSONArray("checkinOff");
            if (off != null) {
                for (int i = 0; i < off.length(); i++) {
                    String k = off.optString(i, "");
                    if (!k.isEmpty()) {
                        offNow.add(k);
                    }
                }
            }
            java.util.Set<String> ours = new java.util.LinkedHashSet<>();
            for (String k : Prefs.quotaFailCheckinOff(ctx).split("\n")) {
                if (!k.trim().isEmpty()) {
                    ours.add(k.trim());
                }
            }
            java.util.Set<String> failed = new java.util.HashSet<>();
            java.util.Set<String> healthy = new java.util.HashSet<>();
            for (int i = 0; i < quotas.length(); i++) {
                JSONObject q = NativeData.at(quotas, i);
                if (q == null) {
                    continue;
                }
                String key = NativeData.str(q, "checkinKey", "");
                if (key.isEmpty()) {
                    continue;
                }
                (quotaFailed(q) ? failed : healthy).add(key);
            }
            boolean changed = false;
            for (String key : failed) {
                if (offNow.contains(key)) {
                    continue;
                }
                String err = postCheckinSwitch(ctx,
                        "/api/settings/checkin-account",
                        new JSONObject().put("key", key)
                                .put("on", false).toString());
                if (err == null) {
                    ours.add(key);
                    changed = true;
                } else {
                    AppTrace.add("checkin", "额度失败关停自动签到失败 "
                            + key + ": " + err);
                }
            }
            for (String key : new java.util.ArrayList<>(ours)) {
                if (!healthy.contains(key)) {
                    continue;
                }
                String err = postCheckinSwitch(ctx,
                        "/api/settings/checkin-account",
                        new JSONObject().put("key", key)
                                .put("on", true).toString());
                if (err == null) {
                    ours.remove(key);
                    changed = true;
                } else {
                    AppTrace.add("checkin", "额度恢复重开自动签到失败 "
                            + key + ": " + err);
                }
            }
            if (changed) {
                StringBuilder sb = new StringBuilder();
                for (String k : ours) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(k);
                }
                Prefs.setQuotaFailCheckinOff(ctx, sb.toString());
            }
        } catch (Throwable t) {
            // 写不上就下次同步再试；记轨迹，不再静默吞掉
            AppTrace.add("checkin", "syncQuotaFailCheckinOff !! " + t);
        }
    }

    /** 设自动签到开关。返回 null=成功。内置四家会两层（供应商级+插件层）一起写。 */
    static String setSwitch(Context ctx, String vendor, boolean on, JSONObject[] stateOut) {
        try {
            String err = null;
            if (vendor.startsWith("plugin:")) {
                err = postCheckinSwitch(ctx, "/api/settings/plugin-checkin",
                        new JSONObject()
                                .put("provider", vendor.substring("plugin:".length()))
                                .put("on", on).toString());
            } else if (vendor.startsWith("relay:")) {
                err = postCheckinSwitch(ctx, "/api/settings/relay-checkin",
                        new JSONObject()
                                .put("provider", vendor.substring("relay:".length()))
                                .put("on", on).toString());
            } else {
                // 供应商级
                err = postCheckinSwitch(ctx, "/api/settings/" + vendor + "-checkin",
                        new JSONObject().put("on", on).toString());
                if (err == null) {
                    // 插件层一起写（存在与否都写：上游只存 map，不校验 provider）
                    for (String[] m : INHERITED_PLUGIN_IDS) {
                        if (m[0].equals(vendor)) {
                            String e2 = postCheckinSwitch(ctx, "/api/settings/plugin-checkin",
                                    new JSONObject().put("provider", m[1])
                                            .put("on", on).toString());
                            if (err == null && e2 != null) {
                                err = e2;
                            }
                        }
                    }
                }
            }
            if (err != null) {
                return err;
            }
            // 重读开关状态（声明数组在 /api/settings，见 fetchState）
            JSONObject fresh = fetchStateLast(ctx);
            if (fresh != null) {
                stateOut[0] = fresh;
            }
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    private static String postCheckinSwitch(Context ctx, String path, String body) {
        MagpieApi.Result r = MagpieApi.post(ctx, path, body, MagpieApi.WRITE_MS);
        return r.ok() ? null : r.why();
    }

    /**
     * 这家有没有能签的账号。
     *
     * <p>判定顺序：① checkinAccounts 里有它的账号（正常情况）→ 有；
     * ② 内置四家（WorkBuddy/Trae/MiniMax/Qoder）即使账号清单读空也算有
     * ——上游 checkinAccounts 要求账号已登录且供应商在线，读空时不该让
     * 整个签到按钮消失（爸爸 2026-11-24 实测：checkinAccounts 为空，
     * 卡片上就什么按钮都没有了）。
     */
    static boolean hasAccounts(JSONObject state, String providerId) {
        return hasAccounts(state, providerId, null);
    }

    /**
     * 带落盘记录的版本：插件型（dumate / loomy 这些）在 state 里没有
     * checkinAccounts 记录，但 plugin-checkin.json 里有它们的签到记录，
     * 说明确实能签 —— 这时也该给签到按钮。
     */
    static boolean hasAccounts(JSONObject state, String providerId, org.json.JSONObject diskRecs) {
        String vendor = vendorOf(providerId);
        JSONArray arr = state.optJSONArray("checkinAccounts");
        if (arr == null) {
            // checkinAccounts 读空/缺失时，内置四家照样算有账号，别让签到按钮消失
            return builtinApi(vendor) != null;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject a = NativeData.at(arr, i);
            if (a == null) {
                continue;
            }
            String by = NativeData.str(a, "by", "");
            // 上游 WorkBuddy 的 by 是空字符串（checkiner.by 注释："" for WorkBuddy），
            // 其余各家才是 workbuddy 之外的名字；两种都认
            if ("workbuddy".equals(vendor)) {
                if (by.isEmpty() || "workbuddy".equals(by)) {
                    return true;
                }
            } else if (vendor.equalsIgnoreCase(by)
                    || (vendor.startsWith("plugin:")
                    && vendor.substring(7).equalsIgnoreCase(by))) {
                return true;
            }
        }
        // 清单读空时的兜底：内置四家照样给签到按钮
        if (builtinApi(vendor) != null) {
            return true;
        }
        // 插件型：核心声明了签到能力、且落盘里有这家的记录 → 有可签账号。
        // 没声明的插件落盘里有旧记录也不算（那是误记，不是能力）。
        return isCapable(state, providerId, null)
                && diskHasVendor(diskRecs, vendor);
    }

    /** 落盘记录里有没有这家 vendor 的任意一条。 */
    private static boolean diskHasVendor(org.json.JSONObject recs, String vendor) {
        if (recs == null) {
            return false;
        }
        try {
            java.util.Set<String> pre = diskPrefixes(vendor);
            java.util.Iterator<String> it = recs.keys();
            while (it.hasNext()) {
                String k = it.next();
                int bar = k.indexOf('|');
                if (bar > 0 && prefixMatches(pre, k.substring(0, bar))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ---------- 从内核落盘的 plugin-checkin.json 判断（state 里没有签到记录数组） ----------

    /** 读 data/plugin-checkin.json，key = "vendor|account"。读不到返回 null。 */
    static org.json.JSONObject diskRecords(Context ctx) {
        try {
            java.io.File f = new java.io.File(GatewayService.dataDir(ctx), "plugin-checkin.json");
            if (!f.isFile()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            } finally {
                r.close();
            }
            return new org.json.JSONObject(sb.toString());
        } catch (Throwable t) {
            return null;
        }
    }

    /** provider 可能对应的文件前缀（Trae 落盘用的是 trae-cn）。全部小写存。 */
    static java.util.Set<String> diskPrefixes(String providerId) {
        java.util.Set<String> pre = new java.util.HashSet<String>();
        String vendor = vendorOf(providerId);
        pre.add(vendor.toLowerCase(Locale.US));
        if (vendor.startsWith("plugin:")) {
            pre.add(vendor.substring(7).toLowerCase(Locale.US));
        }
        if ("trae".equals(vendor)) {
            pre.add("trae-cn");
        }
        if ("workbuddy".equals(vendor)) {
            pre.add("workbuddy-ai");
        }
        if (providerId != null) {
            pre.add(providerId.toLowerCase(Locale.US));
        }
        return pre;
    }

    /** 落盘键前缀是否属于这家（大小写不敏感：ZCode/zcode 同一家）。 */
    static boolean prefixMatches(java.util.Set<String> pre, String prefix) {
        return prefix != null
                && pre.contains(prefix.toLowerCase(Locale.US));
    }

    /** 今天签没签：done / due / none；recs 为 null 时返回 null（无法判断）。 */
    static String diskStatus(org.json.JSONObject recs, String providerId) {
        if (recs == null) {
            return null;
        }
        try {
            String today = todayBeijing();
            java.util.Set<String> pre = diskPrefixes(providerId);
            boolean any = false;
            boolean done = false;
            java.util.Iterator<String> it = recs.keys();
            while (it.hasNext()) {
                String k = it.next();
                int bar = k.indexOf('|');
                if (bar <= 0 || !prefixMatches(pre, k.substring(0, bar))) {
                    continue;
                }
                org.json.JSONObject r = recs.optJSONObject(k);
                if (r == null) {
                    continue;
                }
                any = true;
                String day = NativeData.str(r, "day", "");
                String outcome = NativeData.str(r, "outcome", "");
                if (today.equals(day) && isDoneOutcome(outcome)) {
                    done = true;
                    break;
                }
            }
            if (done) {
                return "done";
            }
            return any ? "due" : "none";
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 落盘记录计数：{总账号数, 今天已签数, 今天不可签数}。
     * 主页卡片在 quotas 行没有 checkin 字段时用它算「已签到 x/y」，
     * 不能再用「任意一个签了就算全签」。
     */
    static int[] diskCounts(org.json.JSONObject recs, String providerId) {
        int[] out = {0, 0, 0};
        if (recs == null) {
            return out;
        }
        try {
            String today = todayBeijing();
            java.util.Set<String> pre = diskPrefixes(providerId);
            java.util.Set<String> seenId = new java.util.HashSet<>();
            java.util.Iterator<String> it = recs.keys();
            while (it.hasNext()) {
                String k = it.next();
                int bar = k.indexOf('|');
                if (bar <= 0 || !prefixMatches(pre, k.substring(0, bar))) {
                    continue;
                }
                org.json.JSONObject r = recs.optJSONObject(k);
                if (r == null) {
                    continue;
                }
                // ZCode/zcode 两种写法同一账号只算一次
                if (!seenId.add(k.substring(bar + 1)
                        .toLowerCase(Locale.US))) {
                    continue;
                }
                out[0]++;
                if (!today.equals(NativeData.str(r, "day", ""))) {
                    continue;
                }
                String outcome = NativeData.str(r, "outcome", "");
                if (isDoneOutcome(outcome)) {
                    out[1]++;
                } else if ("inactive".equals(outcome)
                        || "ineligible".equals(outcome)
                        || "own-app".equals(outcome)) {
                    out[2]++;
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 某个账号今天在落盘记录里的 outcome（没有/不是今天返回 null）。
     * 按 checkinKey 身份键对，退而按 user 对；账号卡「已签到/待签到」
     * 标签在 quotas 行缺 checkin 字段时靠它补，不漏标。
     */
    static String diskOutcomeFor(org.json.JSONObject recs, String providerId,
                                 String checkinKey, String user) {
        return diskOutcomeFor(null, recs, providerId, checkinKey,
                user, null);
    }

    /**
     * 带变体表的落盘匹配：落盘身份与账号任一名字变体同
     * canonical 就算对上，读名不对称不漏标。
     */
    static String diskOutcomeFor(Context ctx,
                                 org.json.JSONObject recs,
                                 String providerId,
                                 String checkinKey, String user,
                                 java.util.Collection<String> variants) {
        if (recs == null) {
            return null;
        }
        try {
            String today = todayBeijing();
            java.util.Set<String> pre = diskPrefixes(providerId);
            String identity = identityOf(checkinKey, user);
            java.util.Iterator<String> it = recs.keys();
            while (it.hasNext()) {
                String k = it.next();
                int bar = k.indexOf('|');
                if (bar <= 0 || !prefixMatches(pre, k.substring(0, bar))) {
                    continue;
                }
                String suffix = k.substring(bar + 1);
                boolean match = suffix.equals(identity)
                        || (user != null && suffix.equals(user));
                if (!match && ctx != null) {
                    java.util.List<String> probe =
                            new java.util.ArrayList<>();
                    addVariant(probe, identity);
                    addVariant(probe, user);
                    if (variants != null) {
                        probe.addAll(variants);
                    }
                    String canonical = AccountRename.lookupNames(ctx,
                            familyOf(providerId), probe);
                    java.util.List<String> suffixProbe =
                            new java.util.ArrayList<>();
                    addVariant(suffixProbe, suffix);
                    String suffixCanonical =
                            AccountRename.lookupNames(ctx,
                                    familyOf(k.substring(0, bar)),
                                    suffixProbe);
                    match = canonical != null
                            && canonical.equals(suffixCanonical);
                }
                if (!match) {
                    continue;
                }
                org.json.JSONObject r = recs.optJSONObject(k);
                if (r != null
                        && today.equals(NativeData.str(r, "day", ""))) {
                    String o = NativeData.str(r, "outcome", "");
                    return o.isEmpty() ? null : o;
                }
                return null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 今天这一签的时间（磁盘记录里取）。 */
    static String diskAt(org.json.JSONObject recs, String providerId) {
        if (recs == null) {
            return null;
        }
        try {
            String today = todayBeijing();
            java.util.Set<String> pre = diskPrefixes(providerId);
            java.util.Iterator<String> it = recs.keys();
            while (it.hasNext()) {
                String k = it.next();
                int bar = k.indexOf('|');
                if (bar <= 0 || !prefixMatches(pre, k.substring(0, bar))) {
                    continue;
                }
                org.json.JSONObject r = recs.optJSONObject(k);
                if (r == null) {
                    continue;
                }
                if (today.equals(NativeData.str(r, "day", ""))
                        && isDoneOutcome(NativeData.str(r, "outcome", ""))) {
                    return NativeData.str(r, "at", "");
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
