package com.magpie.android;

import android.app.Activity;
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
