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
 *   <li>今日状态：/api/state 的 workbuddyCheckins / traeCheckins /
 *       minimaxCheckins / qoderCheckins（outcome claimed|done=已签）与
 *       checkinPlugins[i].checkins</li>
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

    /** 这家供应商有没有签到能力（内置四家，或插件层里出现过）。 */
    static boolean isCheckinVendor(JSONObject state, String providerId) {
        String vendor = vendorOf(providerId);
        if (builtinApi(vendor) != null) {
            return true;
        }
        JSONObject st = state.optJSONObject("settings");
        JSONObject pc = st == null ? null : st.optJSONObject("pluginCheckins");
        String pid = vendor.substring("plugin:".length());
        if (pc != null) {
            java.util.Iterator<String> it = pc.keys();
            while (it.hasNext()) {
                if (pid.equalsIgnoreCase(it.next())) {
                    return true;
                }
            }
        }
        JSONArray ps = state.optJSONArray("checkinPlugins");
        if (ps != null) {
            for (int i = 0; i < ps.length(); i++) {
                JSONObject p = NativeData.at(ps, i);
                if (p != null && pid.equalsIgnoreCase(
                        NativeData.str(p, "id", ""))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * state 里声明了签到能力的 id 集合（小写）：checkinPlugins 声明、
     * pluginCheckins 开关键、checkinAccounts 的 by。插件没声明签到
     * 能力（如 CloudBase、Muse），哪怕 quotas 行带 checkin 字段、
     * 落盘里有记录，也不是签到，不能记进签到日志、不能显示状态。
     */
    static java.util.Set<String> capableIds(JSONObject state) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (state == null) {
            return out;
        }
        try {
            JSONArray ps = state.optJSONArray("checkinPlugins");
            if (ps != null) {
                for (int i = 0; i < ps.length(); i++) {
                    JSONObject o = NativeData.at(ps, i);
                    String id = o == null ? ""
                            : NativeData.str(o, "id", "");
                    if (!id.isEmpty()) {
                        out.add(id.toLowerCase(Locale.US));
                    }
                }
            }
            JSONObject st = state.optJSONObject("settings");
            JSONObject pc = st == null ? null
                    : st.optJSONObject("pluginCheckins");
            if (pc != null) {
                java.util.Iterator<String> it = pc.keys();
                while (it.hasNext()) {
                    out.add(it.next().toLowerCase(Locale.US));
                }
            }
            JSONArray arr = state.optJSONArray("checkinAccounts");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject a = NativeData.at(arr, i);
                    String by = a == null ? ""
                            : NativeData.str(a, "by", "");
                    if (!by.isEmpty()) {
                        out.add(by.toLowerCase(Locale.US));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 这家到底有没有签到能力（内置四家/小浣熊壳领/state 声明）。 */
    static boolean isCapable(JSONObject state, String providerId,
                             String by) {
        if (isRaccoon(providerId) || isRaccoon(by)) {
            return true;
        }
        if (builtinApi(vendorOf(providerId)) != null
                || builtinApi(vendorOf(by)) != null) {
            return true;
        }
        if (state == null) {
            // 没读到 state 时宁可先不记插件的，也不误记没签到能力的
            return false;
        }
        java.util.Set<String> ids = capableIds(state);
        return (providerId != null
                && ids.contains(providerId.toLowerCase(Locale.US)))
                || (by != null && !by.isEmpty()
                && ids.contains(by.toLowerCase(Locale.US)));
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

    /** 从签到对象里读真实到账积分：credit/points/granted_points，或 msg 里的「+100」。 */
    static double creditOf(JSONObject c) {
        if (c == null) {
            return 0;
        }
        for (String k : new String[]{"credit", "points", "granted_points",
                "grantedPoints", "reward", "amount"}) {
            double v = c.optDouble(k, Double.NaN);
            if (!Double.isNaN(v) && v > 0) {
                return v;
            }
        }
        String msg = NativeData.str(c, "msg", "");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\+\\s*(\\d+(?:\\.\\d+)?)").matcher(msg);
        if (m.find()) {
            try {
                return Double.parseDouble(m.group(1));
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
        for (int i = 0; i < quotas.length(); i++) {
            JSONObject q = NativeData.at(quotas, i);
            if (q == null) {
                continue;
            }
            // 先对名（哪怕这行没签到信息，alias 也要回填）
            String who = displayAccount(q);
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
            String provider = NativeData.str(q, "provider", "");
            String by = NativeData.str(q, "checkinBy", "");
            if (!isCapable(state, provider, by)) {
                // 插件没提供签到能力：quotas 的 checkin 不是签到，
                // 不记；今天误记过的顺手清掉。
                if (state != null) {
                    java.util.Set<String> names =
                            new java.util.HashSet<>();
                    names.add(displayProvider(q));
                    SignCenter.purgeTodayByProvider(ctx, names);
                }
                continue;
            }
            String vendorKey = !by.isEmpty() ? by : vendorOf(provider);
            SignCenter.account(ctx, vendorKey, displayProvider(q),
                    identityOf(NativeData.str(q, "checkinKey", ""),
                            NativeData.str(q, "user", "")),
                    who, outcome, creditOf(c),
                    NativeData.str(c, "msg", ""));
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
        if (quotas != null) {
            for (int i = 0; i < quotas.length(); i++) {
                JSONObject q = NativeData.at(quotas, i);
                if (q != null) {
                    rows.add(q);
                    displayAccount(q); // alias 回填，重启后重新对名
                }
            }
        }
        java.util.Map<String, String> authNames = authNames(ctx);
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
            String identity = identityOf(k, "");
            if (!isCapable(state, prefix, identity)
                    && !isCapable(state, identity, prefix)) {
                continue;
            }
            String authName = authNames.get(identity);
            JSONObject q = matchQuotaRow(rows, prefix, identity, outcome,
                    authName, today);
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
                dedupeId = identityOf(
                        NativeData.str(q, "checkinKey", ""),
                        NativeData.str(q, "user", ""));
                if (dedupeId.isEmpty()) {
                    dedupeId = identity;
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
            }
            double credit = creditOf(r);
            if (credit <= 0 && q != null) {
                // 落盘记录没带积分时，从 quotas 行 checkin 读真实值
                credit = creditOf(q.optJSONObject("checkin"));
            }
            SignCenter.account(ctx, vendorKey, provName, dedupeId,
                    who, outcome, credit,
                    NativeData.str(r, "msg", ""));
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
    private static JSONObject matchQuotaRow(java.util.List<JSONObject> rows,
                                            String prefix, String identity,
                                            String outcome, String authName,
                                            String today) {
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

    /** 把核心返回的 WorkBuddyCheckin[] 逐账号记进签到日志。 */
    static void logResults(Context ctx, String vendorKey, JSONArray rs) {
        logResults(ctx, vendorKey, null, rs);
    }

    static void logResults(Context ctx, String vendorKey, String providerName,
                           JSONArray rs) {
        if (rs == null) {
            return;
        }
        String today = todayBeijing();
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = NativeData.at(rs, i);
            if (r == null) {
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
            String identity = identityOf(
                    NativeData.str(r, "checkinKey",
                            NativeData.str(r, "key",
                                    NativeData.str(r, "account", ""))),
                    !user.isEmpty() ? user : who);
            SignCenter.account(ctx, vendorKey,
                    providerName == null || providerName.isEmpty()
                            ? SignCenter.providerTitle(vendorKey)
                            : providerName,
                    identity, who,
                    NativeData.str(r, "outcome", ""),
                    creditOf(r),
                    NativeData.str(r, "msg", ""));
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
            MagpieApi.Result s = MagpieApi.stateFull(ctx);
            JSONObject st = s.ok() ? s.json() : null;
            JSONArray quotas = null;
            MagpieApi.Result q = MagpieApi.quotas(ctx, MagpieApi.READ_MS);
            if (q.ok() && q.array() != null) {
                quotas = q.array();
                logQuotas(ctx, quotas, st);
            }
            logState(ctx, st);
            logDisk(ctx, diskRecords(ctx), quotas, st);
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
                logResults(ctx, b[0], st.optJSONArray(b[1]));
            }
            JSONArray ps = st.optJSONArray("checkinPlugins");
            if (ps != null) {
                for (int i = 0; i < ps.length(); i++) {
                    JSONObject p = NativeData.at(ps, i);
                    if (p == null) {
                        continue;
                    }
                    String id = NativeData.str(p, "id", "");
                    if (id.isEmpty()) {
                        continue;
                    }
                    // 小浣熊也记：XhxClaim 记的是领取动作，这里补的是核心
                    // 记录，两路同一去重键，不会重复；漏记比重复严重。
                    logResults(ctx, "plugin:" + id,
                            NativeData.str(p, "name", ""),
                            p.optJSONArray("checkins"));
                }
            }
        } catch (Throwable ignored) {
        }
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
                rec.put("msg", "今日每日积分已领取");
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
        logResults(ctx, vendorOf(providerId), r.array());
        // 签完重读 state（?last=1 是旧快照，要用现算的）
        MagpieApi.Result s = MagpieApi.stateFull(ctx);
        if (s.ok() && s.json() != null) {
            stateOut[0] = s.json();
            logState(ctx, s.json());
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
            // 补：pluginCheckins 里有、但 checkinPlugins 数组里没出现过的。
            // 上游 PluginCheckins() 会跳过「没声明 auth.checkin」和「正在移动
            // （插件更新中）」的 provider，那些插件就不在数组里。可是用户在
            // 网页里明明把它的开关打开了——不补这一段，壳就只能显示成关。
            if (pc != null) {
                java.util.Iterator<String> it = pc.keys();
                while (it.hasNext()) {
                    String id = it.next();
                    String key = "plugin:" + id;
                    if (!out.containsKey(key)) {
                        out.put(key, pc.optBoolean(id, false));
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
                    if (!key.isEmpty() && offSet.contains(key)) {
                        n++;
                    }
                }
                return n;
            }
            // 没有清单：退回按前缀计数（旧行为，可能含残留）
            java.util.Set<String> pre = diskPrefixes(vendor);
            int n = 0;
            for (String k : offSet) {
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
     * 在后台线程跑，失败静默（下次刷新重试）。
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
        } catch (Throwable ignored) {
            // 写不上就下次刷新再试，不打扰用户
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
            // 以 /api/state?last=1 为准重读
            MagpieApi.Result s = MagpieApi.stateLast(ctx);
            if (s.ok() && s.json() != null) {
                stateOut[0] = s.json();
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
        // 插件型：落盘里有这家的记录 → 它确实有可签账号
        return diskHasVendor(diskRecs, vendor);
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
                if (!suffix.equals(identity)
                        && (user == null || !suffix.equals(user))) {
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
