package com.magpie.android;

import android.app.Activity;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;

/**
 * 单独导出 WorkBuddy 账号与登录数据。
 *
 * <p>从 magpie 的 {@code data/plugin-auth.json} 里只取 {@code workbuddy} /
 * {@code workbuddy#*} 条目，写成第三方 WorkBuddy 账号备份常见的「数组 + auth/account」
 * 形态（明文 JSON，无口令）。这样：
 * <ul>
 *   <li>App 内「导入备份」口令留空即可识别并恢复（见 {@link WbAccountImport}）；</li>
 *   <li>magpie 内核导出/导入的 .magpie-backup 保持纯净，电脑版可以直接导入；</li>
 *   <li>WorkBuddy 账号跨机迁移走这个独立备份，不和内核备份混在一起。</li>
 * </ul>
 */
final class WbAccountExport {

    private WbAccountExport() {
    }

    static void start(final Activity act) {
        new Thread(() -> {
            try {
                JSONObject all = WbApi.allAuth(act);
                if (all == null) {
                    toast(act, "没有找到 WorkBuddy 账号数据（plugin-auth.json 不存在）");
                    return;
                }
                JSONArray arr = new JSONArray();
                Iterator<String> it = all.keys();
                while (it.hasNext()) {
                    String key = it.next();
                    if (!key.equals("workbuddy") && !key.startsWith("workbuddy#")) {
                        continue;
                    }
                    JSONObject e = all.optJSONObject(key);
                    if (e == null) {
                        continue;
                    }
                    JSONObject auth = new JSONObject();
                    auth.put("accessToken", e.optString("access", ""));
                    auth.put("refreshToken", e.optString("refresh", ""));
                    String tt = e.optString("tokenType", "");
                    auth.put("tokenType", tt.isEmpty() ? "Bearer" : tt);
                    String domain = e.optString("domain", "");
                    auth.put("domain", domain.isEmpty() ? "www.workbuddy.cn" : domain);
                    long exp = e.optLong("expires", 0L);
                    if (exp > 0) {
                        auth.put("expiresAt", exp);
                    }
                    JSONObject account = new JSONObject();
                    account.put("uid", e.optString("uid", ""));
                    account.put("nickname", e.optString("accountId", ""));
                    JSONObject item = new JSONObject();
                    item.put("region", "cn");
                    item.put("auth", auth);
                    item.put("account", account);
                    arr.put(item);
                }
                if (arr.length() == 0) {
                    toast(act, "没有找到 WorkBuddy 账号数据");
                    return;
                }

                String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
                        .format(new Date());
                String name = "workbuddy-backup-" + stamp + ".json";
                File tmp = new File(act.getCacheDir(), name);
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(arr.toString(2).getBytes("UTF-8"));
                    out.flush();
                }
                File saved = ExportUtil.saveToDownload(act, tmp, name, "application/json");
                if (!tmp.delete()) {
                    tmp.deleteOnExit();
                }
                final String msg = "已导出到下载目录：\n" + saved.getName()
                        + "\n共 " + arr.length() + " 个账号";
                act.runOnUiThread(() -> Toast.makeText(act, msg, Toast.LENGTH_LONG).show());
            } catch (Throwable t) {
                final String msg = "WorkBuddy 备份导出失败：" + t.getMessage();
                act.runOnUiThread(() -> Toast.makeText(act, msg, Toast.LENGTH_LONG).show());
            }
        }, "magpie-wb-export").start();
    }

    private static void toast(final Activity act, final String msg) {
        act.runOnUiThread(() -> Toast.makeText(act, msg, Toast.LENGTH_LONG).show());
    }
}
