package com.magpie.android;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * 导入 WorkBuddy 账号备份（第三方导出的账号数据），合并进 magpie 的
 * {@code data/plugin-auth.json}。
 *
 * <p>为什么单独做：这类备份不是 magpie 自己导出的 {@code .magpie-backup}，
 * 里面只是一份账号/token 数组。用户换机时手里往往只有它，以前只能手动一个个重新登录。
 *
 * <p>支持的三种形态（都实测过）：
 * <ol>
 *   <li><b>数组</b>：{@code [ {region, auth{accessToken,refreshToken,domain,expiresAt}, account{uid,nickname}}, … ]}</li>
 *   <li><b>单条</b>：{@code {region, auth{…}, account{…}}}</li>
 *   <li><b>扁平</b>：{@code {uid, accessToken, refreshToken, tokenType, domain, nickname, expiresAt}}</li>
 * </ol>
 * 带不带 UTF-8 BOM 都认。
 *
 * <p>写入前会先确认 magpie 里装了 workbuddy 插件；没装就先调
 * {@code POST /api/plugins/add} 装上，否则恢复完账号也没有东西去用它。
 */
final class WbAccountImport {

    private static final String TAG = "MagpieWbImport";

    /** magpie 插件市场里 WorkBuddy 登录插件的 spec。 */
    private static final String PLUGIN_SPEC = "@magpie-community/opencode-workbuddy-auth@latest";
    /** 判「已安装」用的特征串（spec 里出现它就认为装了）。 */
    private static final String PLUGIN_KEY = "opencode-workbuddy-auth";

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private WbAccountImport() {
    }

    // ------------------------------------------------------------------
    // 识别
    // ------------------------------------------------------------------

    /**
     * 这份字节看起来是 WorkBuddy 账号备份吗？
     *
     * <p>判定很宽松但要求「必须能解析出至少一个带 token 的账号」，避免把
     * magpie 自己的加密备份（二进制）误判成它。
     */
    static boolean looksLike(byte[] raw) {
        List<JSONObject> accts = parse(raw);
        return !accts.isEmpty();
    }

    /** 解析出所有账号条目；不是这种格式就返回空列表。 */
    private static List<JSONObject> parse(byte[] raw) {
        List<JSONObject> out = new ArrayList<JSONObject>();
        if (raw == null || raw.length == 0) {
            return out;
        }
        // magpie 自己的备份是加密二进制，先排除：能解析成 JSON 才继续
        String text = new String(raw, UTF8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        text = text.trim();
        if (text.isEmpty()) {
            return out;
        }
        char c0 = text.charAt(0);
        if (c0 != '{' && c0 != '[') {
            return out;   // 加密备份 / 其它文件
        }
        try {
            if (c0 == '[') {
                JSONArray arr = new JSONArray(text);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) {
                        out.add(o);
                    }
                }
            } else {
                out.add(new JSONObject(text));
            }
        } catch (Throwable t) {
            return new ArrayList<JSONObject>();
        }
        // 过滤出真的带 token 的
        List<JSONObject> real = new ArrayList<JSONObject>();
        for (JSONObject o : out) {
            if (!accessOf(o).isEmpty()) {
                real.add(o);
            }
        }
        return real;
    }

    // ------------------------------------------------------------------
    // 字段抽取（兼容三种形态）
    // ------------------------------------------------------------------

    /** 有些导出把 token 放在 auth 里，有些平铺在顶层。 */
    private static JSONObject authObj(JSONObject o) {
        JSONObject a = o.optJSONObject("auth");
        return a == null ? o : a;
    }

    private static JSONObject acctObj(JSONObject o) {
        JSONObject a = o.optJSONObject("account");
        return a == null ? o : a;
    }

    private static String accessOf(JSONObject o) {
        JSONObject a = authObj(o);
        String s = a.optString("accessToken", "");
        if (s.isEmpty()) {
            s = a.optString("access", "");
        }
        if (s.isEmpty()) {
            s = o.optString("accessToken", "");
        }
        return s == null ? "" : s;
    }

    private static String refreshOf(JSONObject o) {
        JSONObject a = authObj(o);
        String s = a.optString("refreshToken", "");
        if (s.isEmpty()) {
            s = a.optString("refresh", "");
        }
        if (s.isEmpty()) {
            s = o.optString("refreshToken", "");
        }
        return s == null ? "" : s;
    }

    private static String uidOf(JSONObject o) {
        JSONObject a = acctObj(o);
        String s = a.optString("uid", "");
        if (s.isEmpty()) {
            s = o.optString("uid", "");
        }
        return s == null ? "" : s;
    }

    /** 展示名：优先 nickname（带手机号打码），其次 name，最后 uid。 */
    private static String nameOf(JSONObject o) {
        JSONObject a = acctObj(o);
        String s = a.optString("nickname", "");
        if (s.isEmpty()) {
            s = a.optString("name", "");
        }
        if (s.isEmpty()) {
            s = o.optString("nickname", "");
        }
        if (s.isEmpty()) {
            s = o.optString("name", "");
        }
        if (s.isEmpty()) {
            s = uidOf(o);
        }
        return s == null ? "" : s;
    }

    private static String domainOf(JSONObject o) {
        JSONObject a = authObj(o);
        String s = a.optString("domain", "");
        if (s.isEmpty()) {
            s = o.optString("domain", "");
        }
        return s.isEmpty() ? "www.workbuddy.cn" : s;
    }

    /** 过期时间：导出里可能是 expiresAt（已是毫秒），也可能只有 expiresIn（秒）。 */
    private static long expiresOf(JSONObject o) {
        JSONObject a = authObj(o);
        long at = a.optLong("expiresAt", 0L);
        if (at <= 0) {
            at = o.optLong("expiresAt", 0L);
        }
        if (at > 0) {
            return at;
        }
        long in = a.optLong("expiresIn", 0L);
        if (in > 0) {
            return System.currentTimeMillis() + in * 1000L;
        }
        return 0L;
    }

    // ------------------------------------------------------------------
    // 导入
    // ------------------------------------------------------------------

    /**
     * 完整导入流程：确认插件 → 合并账号 → 写回。
     *
     * @return 给用户看的一句话结果
     */
    static String run(Context ctx, byte[] raw) {
        List<JSONObject> accts = parse(raw);
        if (accts.isEmpty()) {
            return "这个文件里没有识别到 WorkBuddy 账号";
        }

        // ① 插件没装就先装：账号恢复进去了却没有插件读它，等于白恢复
        String pluginNote = ensurePlugin(ctx);
        if (pluginNote != null && pluginNote.startsWith("!")) {
            // 网关没跑起来就装不了插件，但账号仍然可以写进去（插件下次装上就能用）
            pluginNote = "（插件安装失败：" + pluginNote.substring(1) + "，账号已先写入）";
        } else {
            pluginNote = "";
        }

        // ② 合并进 plugin-auth.json
        JSONObject all = WbApi.allAuth(ctx);
        if (all == null) {
            all = new JSONObject();
        }
        int added = 0;
        int updated = 0;
        for (JSONObject o : accts) {
            try {
                String access = accessOf(o);
                if (access.isEmpty()) {
                    continue;
                }
                String uid = uidOf(o);
                String key = keyFor(all, uid, nameOf(o));
                boolean existed = all.has(key);
                JSONObject entry = all.optJSONObject(key);
                if (entry == null) {
                    entry = new JSONObject();
                }
                entry.put("access", access);
                String refresh = refreshOf(o);
                if (!refresh.isEmpty()) {
                    entry.put("refresh", refresh);
                }
                if (!uid.isEmpty()) {
                    entry.put("uid", uid);
                }
                String nm = nameOf(o);
                if (!nm.isEmpty()) {
                    entry.put("accountId", nm);
                }
                entry.put("domain", domainOf(o));
                String tt = authObj(o).optString("tokenType", o.optString("tokenType", ""));
                if (tt.isEmpty()) {
                    tt = "Bearer";
                }
                entry.put("tokenType", tt);
                long exp = expiresOf(o);
                if (exp > 0) {
                    entry.put("expires", exp);
                }
                all.put(key, entry);
                if (existed) {
                    updated++;
                } else {
                    added++;
                }
            } catch (Throwable t) {
                Log.w(TAG, "合并一个账号失败", t);
            }
        }
        if (added == 0 && updated == 0) {
            return "WorkBuddy 账号导入失败（没有可用条目）";
        }
        if (!WbApi.saveAuth(ctx, all)) {
            return "WorkBuddy 账号写入失败（plugin-auth.json 写不进去）";
        }
        StringBuilder sb = new StringBuilder("已恢复 WorkBuddy 账号");
        if (added > 0) {
            sb.append("：新增 ").append(added).append(" 个");
        }
        if (updated > 0) {
            sb.append(added > 0 ? "，" : "：").append("更新 ").append(updated).append(" 个");
        }
        return sb.append(pluginNote).toString();
    }

    /**
     * 给一个账号挑 key：magpie 的约定是第一个叫 {@code workbuddy}，
     * 其余的 {@code workbuddy#<短后缀>}。
     *
     * <p>先按 uid 找已存在的同号条目，找到就覆盖（不重复堆）；否则新起一个。
     */
    private static String keyFor(JSONObject all, String uid, String name) {
        // 已有同 uid 的条目 → 复用
        if (!uid.isEmpty()) {
            java.util.Iterator<String> it = all.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (!k.equals("workbuddy") && !k.startsWith("workbuddy#")) {
                    continue;
                }
                JSONObject e = all.optJSONObject(k);
                if (e != null && uid.equals(e.optString("uid", ""))) {
                    return k;
                }
            }
        }
        if (!all.has("workbuddy")) {
            return "workbuddy";
        }
        // 起个短后缀：uid 前 6 位（去掉横线），重了再加序号
        String base = uid.replace("-", "");
        if (base.length() > 6) {
            base = base.substring(0, 6);
        }
        if (base.isEmpty()) {
            base = Integer.toHexString(String.valueOf(name).hashCode());
        }
        String key = "workbuddy#" + base;
        int n = 2;
        while (all.has(key)) {
            key = "workbuddy#" + base + "-" + n;
            n++;
        }
        return key;
    }

    // ------------------------------------------------------------------
    // 插件
    // ------------------------------------------------------------------

    /** workbuddy 登录插件装了吗？（查 magpie 的 /api/plugins） */
    private static boolean pluginInstalled(Context ctx) {
        try {
            MagpieApi.Result r = MagpieApi.get(ctx, "/api/plugins",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_MS);
            if (!r.ok() || r.body == null) {
                return false;
            }
            JSONObject j = r.json();
            if (j == null) {
                return false;
            }
            JSONArray arr = j.optJSONArray("plugins");
            if (arr == null) {
                return false;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = arr.optJSONObject(i);
                if (p == null) {
                    continue;
                }
                if (p.optString("spec", "").contains(PLUGIN_KEY)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 确保 workbuddy 插件已安装。
     *
     * @return null 表示已装好或本来就装着；以 {@code "!"} 开头表示失败原因
     */
    private static String ensurePlugin(Context ctx) {
        if (pluginInstalled(ctx)) {
            return null;
        }
        try {
            // 网关没起来时先拉一下，别让用户白等
            android.content.Intent it = new android.content.Intent(ctx, GatewayService.class);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                ctx.startForegroundService(it);
            } else {
                ctx.startService(it);
            }
        } catch (Throwable ignored) {
        }
        // 最多等 20 秒让网关可用
        for (int i = 0; i < 20; i++) {
            if (pluginInstalled(ctx)) {
                return null;
            }
            try {
                JSONObject body = new JSONObject();
                body.put("spec", PLUGIN_SPEC);
                MagpieApi.Result r = MagpieApi.post(ctx, "/api/plugins/add", body.toString(),
                        MagpieApi.WRITE_MS);
                if (r != null && r.ok()) {
                    return null;
                }
            } catch (Throwable t) {
                AppTrace.add("wb", "装插件失败 " + t.getClass().getSimpleName());
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return "!网关没响应";
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    static byte[] readFile(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return new byte[0];
        }
    }

    /** 测试用：把结果写到文件，方便在无 UI 环境下核对。 */
    static boolean dumpForTest(Context ctx, byte[] raw, File out) {
        try {
            List<JSONObject> accts = parse(raw);
            JSONObject summary = new JSONObject();
            summary.put("count", accts.size());
            JSONArray arr = new JSONArray();
            for (JSONObject o : accts) {
                JSONObject one = new JSONObject();
                one.put("uid", uidOf(o));
                one.put("name", nameOf(o));
                one.put("domain", domainOf(o));
                one.put("hasAccess", !accessOf(o).isEmpty());
                one.put("hasRefresh", !refreshOf(o).isEmpty());
                one.put("expires", expiresOf(o));
                arr.put(one);
            }
            summary.put("accounts", arr);
            try (FileOutputStream o = new FileOutputStream(out)) {
                o.write(summary.toString().getBytes(UTF8));
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
