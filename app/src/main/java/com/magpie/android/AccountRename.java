package com.magpie.android;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.EditText;
import android.widget.Toast;

import org.json.JSONObject;

/** 账号自定义名字：长按名称改名，映射回核心 alias（accountname）。 */
final class AccountRename {

    /** 本地乐观名字缓存：核心 quotas 慢，渲染优先用它。 */
    private static final java.util.Map<String, String> LOCAL =
            new java.util.concurrent.ConcurrentHashMap<>();

    static String localName(String providerId, String account) {
        if (providerId == null || account == null) {
            return null;
        }
        return LOCAL.get(providerId + "|" + account);
    }

    /**
     * 每次从核心 quotas 读到 alias 就回填本地缓存：壳重启后 LOCAL 是空的，
     * 靠这一轮 quotas 把「人为重命名的账号名」重新对齐回来，签到日志、
     * 账号卡都优先用这个名字，不用等用户再长按改一次。
     */
    static void remember(String providerId, String account, String alias) {
        if (providerId == null || providerId.isEmpty()
                || account == null || account.isEmpty()
                || alias == null || alias.trim().isEmpty()) {
            return;
        }
        LOCAL.put(providerId + "|" + account, alias.trim());
    }

    /** 按多个可能的 provider id / 账号标识查本地重命名，查到第一个算数。 */
    static String localNameAny(String[] providerIds, String[] accounts) {
        if (providerIds == null || accounts == null) {
            return null;
        }
        for (String p : providerIds) {
            for (String a : accounts) {
                String n = localName(p, a);
                if (n != null && !n.trim().isEmpty()) {
                    return n;
                }
            }
        }
        return null;
    }

    private AccountRename() {
    }

    // ---- 账号名变体登记表（AccountNames）持久化 ----
    // 同一个账号几种名字全部记进去：quotas 的 alias、落盘的
    // hash、plugin-auth 的手机号、state 的 name，任一命中都
    // 认同一个账号。重启后从 prefs 恢复，不靠重新读名对齐。

    private static final String NAMES_PREF = "account_names";
    private static final String NAMES_KEY = "variants_v1";
    private static boolean namesLoaded;

    private static synchronized void ensureNamesLoaded(Context ctx) {
        if (namesLoaded || ctx == null) {
            return;
        }
        namesLoaded = true;
        try {
            SharedPreferences p = ctx.getSharedPreferences(
                    NAMES_PREF, Context.MODE_PRIVATE);
            AccountNames.deserialize(p.getString(NAMES_KEY, ""));
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void saveNames(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            ctx.getSharedPreferences(NAMES_PREF,
                    Context.MODE_PRIVATE).edit()
                    .putString(NAMES_KEY, AccountNames.serialize())
                    .apply();
        } catch (Throwable ignored) {
        }
        for (String line : AccountNames.drainAmbiguityLog()) {
            AppTrace.add("names", line);
        }
    }

    /**
     * 登记一个账号的全部可读名字，返回 canonical 身份并持久化。
     * exactIsKey 表示 exact 是账号键，新键不靠共用名合并。
     */
    static String harvestNames(Context ctx, String family,
                               String exact,
                               java.util.Collection<String> variants,
                               boolean exactIsKey) {
        ensureNamesLoaded(ctx);
        String canonical = AccountNames.harvest(family, exact,
                variants, exactIsKey);
        saveNames(ctx);
        return canonical;
    }

    /** 只查：任一变体命中唯一账号返回 canonical，否则 null。 */
    static String lookupNames(Context ctx, String family,
                              java.util.Collection<String> variants) {
        ensureNamesLoaded(ctx);
        return AccountNames.lookup(family, variants);
    }

    static java.util.Set<String> nameVariants(Context ctx,
                                              String family,
                                              String canonical) {
        ensureNamesLoaded(ctx);
        return AccountNames.variantsOf(family, canonical);
    }

    static boolean sameAccount(Context ctx, String family,
                               String a, String b) {
        ensureNamesLoaded(ctx);
        return AccountNames.sameAccount(family, a, b);
    }

    static void show(Activity act, Ui ui, String providerId, String account,
                     String current,
                     java.util.function.Consumer<String> onDone) {
        if (providerId == null || providerId.isEmpty()
                || account == null || account.isEmpty()) {
            Toast.makeText(act, "这个账号读不到核心标识，不能改名",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        EditText input = new EditText(act);
        input.setText(current == null ? "" : current);
        input.setHint("留空恢复核心原名");
        input.setSingleLine(true);
        Dlg.show(act, ui, "账号名字", "名字存回 Magpie 核心，网页和壳子同步。",
                body -> body.addView(input),
                "保存", () -> {
                    String alias = input.getText().toString().trim();
                    // 乐观更新：点确认立即变，传核心后台进行
                    if (alias.isEmpty()) {
                        LOCAL.remove(providerId + "|" + account);
                    } else {
                        LOCAL.put(providerId + "|" + account, alias);
                        // 新名字记进变体表，之后哪边读到它都对得上
                        java.util.List<String> vars =
                                new java.util.ArrayList<>();
                        vars.add(account);
                        vars.add(alias);
                        harvestNames(act,
                                Checkins.familyOf(providerId),
                                account, vars, false);
                    }
                    if (onDone != null) {
                        onDone.accept(alias);
                    }
                    new Thread(() -> {
                        String err = null;
                        try {
                            JSONObject req = new JSONObject();
                            req.put("id", providerId);
                            req.put("account", account);
                            req.put("alias", alias);
                            MagpieApi.Result r = MagpieApi.post(act,
                                    "/api/provider/accountname",
                                    req.toString(), MagpieApi.WRITE_MS);
                            if (!r.ok()) {
                                err = r.body == null ? "核心没收下"
                                        : r.body.trim();
                                if (err.length() > 80) {
                                    err = err.substring(0, 80);
                                }
                            }
                        } catch (Throwable e) {
                            err = String.valueOf(e.getMessage());
                        }
                        final String fe = err;
                        if (fe != null) {
                            act.runOnUiThread(() -> {
                                Toast.makeText(act, "改名失败：" + fe,
                                        Toast.LENGTH_SHORT).show();
                                if (onDone != null) {
                                    onDone.accept(current == null
                                            ? "" : current);
                                }
                            });
                        }
                    }, "magpie-account-rename").start();
                },
                new String[]{"取消"}, new Runnable[]{() -> { }});
    }
}
