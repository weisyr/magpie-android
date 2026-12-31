package com.magpie.android;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 豆包工作每日签到（壳子静默代签，手机端）。
 *
 * <p>为什么不用核心/插件那条路：插件 0.5.9 起的代签是开无头
 * Chrome/Edge 点活动页卡片，手机上没有可启动的浏览器，核心调
 * auth.checkin 只会失败。所以壳子自己来，做法和小浣熊同款：
 * 隐藏 WebView 打开活动页，点页面自己的签到按钮，签名
 * （a_bogus / msToken）由页面生成。
 *
 * <p>登录态来源：用户在插件里粘贴 cookie 登录，cookie 存在插件
 * 保管库里（非 Windows：$HOME/.config/magpie-doubao-work-auth/
 * vault/&lt;uid&gt;.bin，AES-256-GCM，格式 DBWK1\0 | iv(12) |
 * tag(16) | 密文；vault.key 在保管库父目录，32 字节）。壳子给
 * 核心的 HOME 是 filesDir/home（GatewayService.homeDir），且没
 * 设 XDG_CONFIG_HOME，所以保管库就在 homeDir/.config 下；定位
 * 不到时在 app 私有目录里按相对路径搜。解密后把 cookie 灌进
 * WebView 静默签，不用用户再登录一次。这是读上游私有存储
 * 格式，上游改格式会断——解密/定位失败绝不乱点、绝不拼接口
 * 重试，只报错并降级到壳内可见登录兜底。
 *
 * <p>红线：绝不能自己拼 POST /alice/ug/campaign/landing/checkin。
 * 上游实测直接调会被拒（710010702）且吃掉当天额度、不可回滚。
 * 只能点页面按钮；点之前落「今天已点」记录，当天只点一次。
 *
 * <p>cookie 回写：活动页正常加载过后，把 WebView 里服务端
 * 换的新 cookie 合并回写保管库对应 .bin（只更新已有项的值、
 * 新增项补入，不删 WebView 里没有的项；加密格式与上游一致，
 * 原子写）。不回写的话新票只活在 WebView 里，清掉就没了，
 * 保管库还是旧票——和插件侧不回写是同一个「很快失效」的锅。
 * 被踢回登录页时不回写，免得把访客 cookie 写进保管库。
 * 回写失败只记日志，不影响签到结果，cookie 值绝不进日志。
 *
 * <p>多账号：保管库里一个 .bin 一个账号。CookieManager 是单罐，
 * 逐个账号清掉上一个的豆包 cookie、灌这个的、签、再下一个。
 * 账号与核心队列项的对应靠 plugin-auth.json 里 doubao 条目的
 * uid（绑定 JSON / metadata 里都有）；对不上且只有一个保管库
 * 账号时就用它。
 */
final class DoubaoClaim {

    private DoubaoClaim() {
    }

    interface Done {
        /** outcome: claimed/done/failed/inactive/action_required/ineligible */
        void onDone(String outcome, String message);
    }

    private static boolean busy;

    private static final String EXPLORE_URL =
            "https://www.doubao.com/pc/agent-explore";
    private static final String CARD_SELECTOR =
            "[data-reward-code=\"daily_signin\"]";
    // 活动页只对「电脑版」渲染签到卡片：UA 必须带 SamanthaDoubao
    // 标记（上游 lib/checkin-browser.mjs 同款判据，版本取保管库
    // 里的 clientVersion，没有就用已知能过的兜底版本）。
    private static final String UA_BASE = "Mozilla/5.0 (Windows NT 10.0; "
            + "Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/147.0.0.0 Safari/537.36";
    private static final String DEFAULT_CLIENT_VERSION = "2.33.3";
    private static final String PREF = "doubao_claim";
    /** 失败后自动重试的最小间隔（手动补签不受限，但当天只点一次）。 */
    private static final long RETRY_GAP_MS = 30L * 60 * 1000;

    /** 保管库里的一个豆包账号。cookies 为 null 表示走 WebView 现有登录态。 */
    static final class Acct {
        String uid = "";
        String name = "";
        String clientVersion = "";
        JSONArray cookies;
        /** plugin-auth.json 里的登录键（doubao / doubao#xxxx），对上才有。 */
        String loginKey = "";
        /** 保管库文件与整份 payload（回写时保留其他字段）。 */
        File binFile;
        byte[] vaultKey;
        JSONObject payload;
        /** 活动页正常渲染过（非登录页）才允许回写。 */
        boolean pageSeen;
        String identity = "";
        String who = "";
        String provName = "豆包工作";

        String throttleKey() {
            return !uid.isEmpty() ? uid
                    : (!identity.isEmpty() ? identity : "webview");
        }
    }

    // ------------------------------------------------------------------
    // 入口
    // ------------------------------------------------------------------

    /**
     * 自动队列签一个账号。identity 是队列项身份（plugin-auth 登录键），
     * who/provName 是 quotas 行的显示名。失败 30 分钟内不重开
     * WebView，节流期返回 ineligible 让本轮队列停手（回前台/重开
     * 重新组队时过了节流会再试）；日志只记真实尝试那一次。
     */
    static boolean claimAuto(final Activity act, String identity,
                             String who, String provName, final Done done) {
        return claimOne(act, identity, who, provName, false, done);
    }

    /** 手动补签一个账号（不受 30 分钟节流，当天仍只点一次）。 */
    static boolean claimManualOne(final Activity act, String identity,
                                  String who, String provName,
                                  final Done done) {
        return claimOne(act, identity, who, provName, true, done);
    }

    /**
     * 手动补签全部保管库账号（签到状态检查/账号页的「补签」）。
     * 保管库读不到时降级用 WebView 现有登录态试一次；还是不行
     * 返回 action_required，调用方打开可见登录页兜底。
     */
    static void claimManualAll(final Activity act, final Done done) {
        if (busy) {
            done.onDone("failed", "正在签到中…");
            return;
        }
        busy = true;
        new Thread(() -> {
            final List<Acct> accts = loadVaultAccounts(act);
            act.runOnUiThread(() -> {
                try {
                    if (accts.isEmpty()) {
                        Acct fallback = webviewAcct(act, "", "", "");
                        claimAcct(act, fallback, (outcome, msg) -> {
                            busy = false;
                            done.onDone(outcome, msg);
                        });
                        return;
                    }
                    for (Acct a : accts) {
                        resolveNames(act, a, "", "", "");
                    }
                    claimAllAt(act, accts, 0,
                            new ArrayList<String>(),
                            new ArrayList<String>(), done);
                } catch (Throwable t) {
                    busy = false;
                    done.onDone("failed", String.valueOf(t));
                }
            });
        }, "magpie-doubao-vault").start();
    }

    private static void claimAllAt(final Activity act,
                                   final List<Acct> accts, final int idx,
                                   final List<String> oks,
                                   final List<String> fails,
                                   final Done done) {
        if (idx >= accts.size()) {
            busy = false;
            if (fails.isEmpty()) {
                done.onDone("claimed",
                        accts.size() + " 个账号全部已签到");
            } else if (oks.isEmpty()) {
                done.onDone("action_required",
                        String.join("；", fails));
            } else {
                done.onDone("failed", oks.size() + "/" + accts.size()
                        + " 成功；" + String.join("；", fails));
            }
            return;
        }
        claimAcct(act, accts.get(idx), (outcome, msg) -> {
            if ("claimed".equals(outcome) || "done".equals(outcome)) {
                oks.add(accts.get(idx).who);
            } else {
                fails.add(accts.get(idx).who + "：" + msg);
            }
            claimAllAt(act, accts, idx + 1, oks, fails, done);
        });
    }

    private static boolean claimOne(final Activity act, final String identity,
                                    final String who, final String provName,
                                    final boolean manual, final Done done) {
        if (busy) {
            return false;
        }
        busy = true;
        final String id = identity == null ? "" : identity;
        final String user = who == null ? "" : who;
        final String prov = provName == null ? "" : provName;
        // 保管库定位/解密/兜底扫描是文件 IO，放后台线程，别卡 UI。
        new Thread(() -> {
            final List<Acct> accts = loadVaultAccounts(act);
            final int coreRows = accts.size() <= 1
                    ? doubaoAccountCount(act) : 0;
            act.runOnUiThread(() -> {
                try {
                    claimOneUi(act, accts, coreRows, id, user, prov,
                            manual, done);
                } catch (Throwable t) {
                    busy = false;
                    done.onDone("failed", String.valueOf(t));
                }
            });
        }, "magpie-doubao-vault").start();
        return true;
    }

    private static void claimOneUi(final Activity act,
                                   final List<Acct> accts, int coreRows,
                                   final String identity, final String who,
                                   final String provName, boolean manual,
                                   final Done done) {
        Acct target = null;
        for (Acct a : accts) {
            if ((!identity.isEmpty() && identity.equals(a.loginKey))
                    || (!identity.isEmpty()
                    && identity.equals(a.uid))) {
                target = a;
                break;
            }
        }
        if (target == null && accts.size() == 1 && coreRows <= 1) {
            target = accts.get(0);
        }
        if (target == null && (accts.size() > 1 || coreRows > 1)) {
            // 多账号又对不上 uid：宁可不签，也不能拿 A 的 cookie
            // 给 B 记成功。手动「补签」走 claimManualAll 逐个签。
            String msg;
            if (accts.isEmpty()) {
                msg = "保管库没有豆包账号，核心有 " + coreRows
                        + " 个豆包账号，无法对号，为免签错账号已停手；"
                        + "请在插件里粘贴 Cookie 登录或手动补签";
            } else if (accts.size() > 1) {
                msg = "保管库有 " + accts.size()
                        + " 个豆包账号，但对不上这个账号的 uid，"
                        + "为免签错账号已停手；请在签到状态检查里手动补签";
            } else {
                msg = "保管库只有 1 个豆包账号，但核心有 " + coreRows
                        + " 个豆包账号，对不上这个账号的 uid，"
                        + "为免签错账号已停手；请在签到状态检查里手动补签";
            }
            busy = false;
            SignCenter.account(act, "plugin:doubao",
                    provName.isEmpty() ? "豆包工作" : provName,
                    identity, who.isEmpty() ? identity : who,
                    "action_required", 0, msg);
            done.onDone("action_required", msg);
            return;
        }
        if (target == null) {
            target = webviewAcct(act, identity, who, provName);
        } else {
            resolveNames(act, target, identity, who, provName);
        }
        if (!manual) {
            String throttled = throttledOutcome(act, target);
            if (throttled != null) {
                busy = false;
                done.onDone(throttled,
                        "30 分钟内已试过，本轮不再重试");
                return;
            }
        }
        claimAcct(act, target, (outcome, msg) -> {
            busy = false;
            done.onDone(outcome, msg);
        });
    }

    /** 缓存 quotas 里豆包账号个数（防止保管库只剩 1 个时签错账号）。 */
    private static int doubaoAccountCount(Activity act) {
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (String path : new String[]{"/api/usage/quotas?asked=1",
                "/api/usage/quotas"}) {
            MagpieApi.Result r = MagpieApi.cached(act, path);
            if (r == null || r.array() == null) {
                continue;
            }
            JSONArray arr = r.array();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject q = NativeData.at(arr, i);
                if (q == null) {
                    continue;
                }
                String p = NativeData.str(q, "provider", "");
                String by = NativeData.str(q, "checkinBy", "");
                if (!Checkins.isDoubao(p) && !Checkins.isDoubao(by)) {
                    continue;
                }
                String id = Checkins.identityOf(
                        NativeData.str(q, "checkinKey", ""),
                        NativeData.str(q, "user", ""));
                if (!id.isEmpty()) {
                    ids.add(id.toLowerCase(java.util.Locale.US));
                }
            }
            if (!ids.isEmpty()) {
                break;
            }
        }
        return ids.size();
    }

    /** 打开壳内可见登录页兜底（保管库读不到/cookie 失效时）。 */
    static void openLogin(Activity act) {
        try {
            Intent it = new Intent(act, WebLoginActivity.class);
            it.putExtra(WebLoginActivity.EXTRA_PROVIDER, "doubao");
            it.putExtra(WebLoginActivity.EXTRA_URL, EXPLORE_URL);
            act.startActivity(it);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 保管库读取与解密
    // ------------------------------------------------------------------

    /**
     * 读保管库全部账号。定位：先 homeDir/.config/magpie-doubao-
     * work-auth/vault（壳子给核心的 HOME=filesDir/home、没设
     * XDG_CONFIG_HOME 时插件就落这里），没有就在 app 私有目录
     * 里按 magpie-doubao-work-auth/vault 相对路径有限深度搜索。
     * 任何一步失败返回空表，调用方降级，不在这里乱猜。
     */
    static List<Acct> loadVaultAccounts(Activity act) {
        List<Acct> out = new ArrayList<>();
        try {
            File vault = locateVault(act);
            if (vault == null) {
                AppTrace.add("checkin",
                        "豆包保管库没找到（homeDir/.config 与私有目录搜索都没有）");
                return out;
            }
            File keyFile = new File(vault.getParentFile(), "vault.key");
            byte[] key = readAll(keyFile, 1024);
            File[] bins = vault.listFiles(
                    (d, name) -> name.endsWith(".bin"));
            if (bins == null) {
                return out;
            }
            Arrays.sort(bins, Comparator.comparing(File::getName));
            Map<String, String> uidToLoginKey = loginKeyByUid(act);
            for (File bin : bins) {
                try {
                    Acct a = decryptAccount(bin, key);
                    if (a == null) {
                        continue;
                    }
                    String lk = uidToLoginKey.get(a.uid);
                    if (lk != null) {
                        a.loginKey = lk;
                    }
                    out.add(a);
                } catch (Throwable t) {
                    AppTrace.add("checkin", "豆包保管库解密失败 "
                            + bin.getName() + "：" + t);
                }
            }
        } catch (Throwable t) {
            AppTrace.add("checkin", "豆包保管库读取失败：" + t);
        }
        return out;
    }

    private static File locateVault(Activity act) {
        File primary = new File(GatewayService.homeDir(act),
                ".config/magpie-doubao-work-auth/vault");
        if (hasBins(primary)) {
            return primary;
        }
        // 兜底搜索：DOUBAO_WORK_VAULT / XDG 被改过时保管库可能
        // 不在默认处。只在 app 私有目录里找，深度和目录数都封顶。
        int[] budget = {4000};
        File found = searchVault(act.getFilesDir(), 0, budget);
        if (found != null) {
            return found;
        }
        return hasBins(primary) ? primary : null;
    }

    private static boolean hasBins(File vault) {
        if (vault == null || !vault.isDirectory()) {
            return false;
        }
        String[] names = vault.list();
        if (names == null) {
            return false;
        }
        for (String n : names) {
            if (n.endsWith(".bin")) {
                return true;
            }
        }
        return false;
    }

    private static File searchVault(File dir, int depth, int[] budget) {
        if (dir == null || depth > 6 || budget[0]-- <= 0) {
            return null;
        }
        if ("magpie-doubao-work-auth".equals(dir.getName())) {
            File vault = new File(dir, "vault");
            if (hasBins(vault)) {
                return vault;
            }
        }
        File[] kids = dir.listFiles();
        if (kids == null) {
            return null;
        }
        for (File k : kids) {
            if (k.isDirectory()) {
                File f = searchVault(k, depth + 1, budget);
                if (f != null) {
                    return f;
                }
            }
        }
        return null;
    }

    /**
     * 解一个 .bin：DBWK1\0 | iv(12) | tag(16) | 密文，AES-256-GCM。
     * Java 的 GCM 解密要把 tag 拼到密文尾部。早期版本落的是明文
     * JSON（上游 loadAccount 同样按明文认），一并兼容。
     */
    private static Acct decryptAccount(File bin, byte[] key)
            throws Exception {
        byte[] raw = readAll(bin, 4 * 1024 * 1024);
        if (raw == null || raw.length == 0) {
            return null;
        }
        byte[] plain;
        byte[] magic = {'D', 'B', 'W', 'K', '1', 0};
        if (raw.length > magic.length + 28
                && Arrays.equals(Arrays.copyOf(raw, magic.length),
                magic)) {
            if (key == null || key.length != 32) {
                throw new IllegalStateException(
                        "vault.key 不存在或不是 32 字节");
            }
            byte[] iv = Arrays.copyOfRange(raw, magic.length,
                    magic.length + 12);
            byte[] tag = Arrays.copyOfRange(raw, magic.length + 12,
                    magic.length + 28);
            byte[] body = Arrays.copyOfRange(raw, magic.length + 28,
                    raw.length);
            byte[] sealed = new byte[body.length + tag.length];
            System.arraycopy(body, 0, sealed, 0, body.length);
            System.arraycopy(tag, 0, sealed, body.length, tag.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            plain = cipher.doFinal(sealed);
        } else {
            plain = raw;
        }
        JSONObject payload = new JSONObject(new String(plain, "UTF-8"));
        Acct a = new Acct();
        a.binFile = bin;
        a.vaultKey = key;
        a.payload = payload;
        a.uid = payload.optString("uid", "").trim();
        a.name = payload.optString("name", "").trim();
        a.clientVersion = payload.optString("clientVersion", "").trim();
        a.cookies = payload.optJSONArray("cookies");
        if (a.cookies == null || a.cookies.length() == 0) {
            return null;
        }
        return a;
    }

    /**
     * plugin-auth.json 里 doubao 条目的 uid → 登录键。绑定信息在
     * 条目各字段里（key 是绑定 JSON 串、metadata 里有 uid），
     * 全部字符串值扫一遍找 uid，不写死字段名。
     */
    private static Map<String, String> loginKeyByUid(Activity act) {
        Map<String, String> out = new HashMap<>();
        try {
            File f = new File(GatewayService.dataDir(act),
                    "plugin-auth.json");
            byte[] buf = readAll(f, 4 * 1024 * 1024);
            if (buf == null || buf.length == 0) {
                return out;
            }
            JSONObject all = new JSONObject(new String(buf, "UTF-8"));
            Iterator<String> it = all.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (!k.equals("doubao") && !k.startsWith("doubao#")) {
                    continue;
                }
                JSONObject entry = all.optJSONObject(k);
                if (entry == null) {
                    continue;
                }
                String uid = findUid(entry);
                if (uid != null && !uid.isEmpty()) {
                    out.put(uid, k);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String findUid(Object node) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            Object uid = o.opt("uid");
            if (uid != null && !String.valueOf(uid).trim().isEmpty()
                    && !"null".equals(String.valueOf(uid))) {
                return String.valueOf(uid).trim();
            }
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String found = findUid(o.opt(it.next()));
                if (found != null) {
                    return found;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                String found = findUid(arr.opt(i));
                if (found != null) {
                    return found;
                }
            }
        } else if (node instanceof String) {
            String s = ((String) node).trim();
            if (s.startsWith("{")) {
                try {
                    return findUid(new JSONObject(s));
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static byte[] readAll(File f, int max) {
        try {
            if (f == null || !f.isFile() || f.length() == 0
                    || f.length() > max) {
                return null;
            }
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            try (FileInputStream in = new FileInputStream(f)) {
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n <= 0) {
                        break;
                    }
                    off += n;
                }
            }
            return off == buf.length ? buf
                    : Arrays.copyOf(buf, off);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 保管库读不到时的兜底账号：用 WebView 里现有的豆包登录态。 */
    private static Acct webviewAcct(Activity act, String identity,
                                    String who, String provName) {
        Acct a = new Acct();
        a.cookies = null;
        resolveNames(act, a, identity, who, provName);
        return a;
    }

    /** 账号显示名/身份对回 quotas 行（重命名 alias 以核心为准）。 */
    private static void resolveNames(Activity act, Acct a,
                                     String identityHint, String whoHint,
                                     String provHint) {
        String identity = identityHint == null ? "" : identityHint;
        if (identity.isEmpty()) {
            identity = !a.loginKey.isEmpty() ? a.loginKey : a.uid;
        }
        String who = whoHint == null ? "" : whoHint;
        String prov = provHint == null ? "" : provHint;
        JSONObject row = Checkins.cachedQuotaRow(act, "doubao",
                identity, who.isEmpty() ? a.name : who);
        if (row != null) {
            if (prov.isEmpty()) {
                prov = Checkins.displayProvider(row);
            }
            if (who.isEmpty()) {
                who = Checkins.displayAccount(row);
            }
            String rowIdentity = Checkins.identityOf(
                    NativeData.str(row, "checkinKey", ""),
                    NativeData.str(row, "user", ""));
            if (!rowIdentity.isEmpty()) {
                identity = rowIdentity;
                if (a.loginKey.isEmpty()
                        && (rowIdentity.equals("doubao")
                        || rowIdentity.startsWith("doubao#"))) {
                    a.loginKey = rowIdentity;
                }
            }
        }
        a.identity = identity;
        a.who = !who.isEmpty() ? who
                : (!a.name.isEmpty() ? a.name : "豆包账号");
        a.provName = !prov.isEmpty() ? prov : "豆包工作";
    }

    // ------------------------------------------------------------------
    // 节流与当天只点一次
    // ------------------------------------------------------------------

    private static SharedPreferences prefs(Activity act) {
        return act.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 节流期内返回要给队列的 outcome，否则 null（可以真试）。 */
    private static String throttledOutcome(Activity act, Acct a) {
        SharedPreferences p = prefs(act);
        long last = p.getLong("last_try_" + a.throttleKey(), 0);
        if (last <= 0
                || System.currentTimeMillis() - last >= RETRY_GAP_MS) {
            return null;
        }
        String outcome = p.getString(
                "last_outcome_" + a.throttleKey(), "");
        if ("action_required".equals(outcome)) {
            return "action_required";
        }
        if ("failed".equals(outcome)) {
            // 本轮队列停手；不记新日志，真实失败那条已在日志里
            return "ineligible";
        }
        return null;
    }

    private static void recordTry(Activity act, Acct a, String outcome) {
        prefs(act).edit()
                .putLong("last_try_" + a.throttleKey(),
                        System.currentTimeMillis())
                .putString("last_outcome_" + a.throttleKey(), outcome)
                .apply();
    }

    private static boolean clickedToday(Activity act, Acct a) {
        return Checkins.todayBeijing().equals(prefs(act).getString(
                "clicked_day_" + a.throttleKey(), ""));
    }

    /** 点之前先落盘预约：点过了今天绝不点第二次（失败也算点过）。 */
    private static void reserveClick(Activity act, Acct a) {
        prefs(act).edit().putString("clicked_day_" + a.throttleKey(),
                Checkins.todayBeijing()).commit();
    }

    // ------------------------------------------------------------------
    // 隐藏 WebView 签到
    // ------------------------------------------------------------------

    private static final String PROBE_JS =
            "(function(){try{"
            + "var host=location.hostname||'';"
            + "if(host.indexOf('accounts.')===0"
            + "||location.pathname.indexOf('login')>=0)"
            + "return JSON.stringify({state:'login'});"
            + "var card=document.querySelector('" + CARD_SELECTOR + "');"
            + "if(!card)return JSON.stringify({state:'no_card'});"
            + "var btn=card.querySelector('button');"
            + "if(!btn)return JSON.stringify({state:'card_nobtn'});"
            + "return JSON.stringify({state:'btn',text:String("
            + "btn.innerText||btn.textContent||'').trim().slice(0,30)});"
            + "}catch(e){return JSON.stringify({state:'err',"
            + "text:String(e)});}})()";

    // 抓页面自己发的签到请求回执（点击前装好，fetch/XHR 两条路都兜）
    private static final String HOOK_JS =
            "(function(){try{"
            + "if(window.__dbClaimInstalled)return;"
            + "window.__dbClaimInstalled=1;"
            + "window.__dbClaim={body:''};"
            + "var keep=function(t){try{if(t)window.__dbClaim.body="
            + "String(t);}catch(e){}};"
            + "var of=window.fetch;"
            + "if(typeof of==='function'){window.fetch=function(){"
            + "var a=arguments[0];"
            + "var u=String(a&&a.url?a.url:a);"
            + "return of.apply(this,arguments).then(function(r){"
            + "if(u.indexOf('landing/checkin')>=0){"
            + "try{r.clone().text().then(keep);}catch(e){}}"
            + "return r;});};}"
            + "var oo=XMLHttpRequest.prototype.open;"
            + "var os=XMLHttpRequest.prototype.send;"
            + "XMLHttpRequest.prototype.open=function(m,u){"
            + "this.__dbUrl=String(u);"
            + "return oo.apply(this,arguments);};"
            + "XMLHttpRequest.prototype.send=function(){"
            + "if(String(this.__dbUrl||'')"
            + ".indexOf('landing/checkin')>=0){"
            + "this.addEventListener('load',function(){"
            + "try{keep(this.responseText);}catch(e){}});}"
            + "return os.apply(this,arguments);};"
            + "}catch(e){}})()";

    private static final String RECEIPT_JS =
            "(window.__dbClaim&&window.__dbClaim.body)||''";

    private static final String CLICK_JS =
            "(function(){try{"
            + "var card=document.querySelector('" + CARD_SELECTOR + "');"
            + "if(!card)return 'no_card';"
            + "var btn=card.querySelector('button');"
            + "if(!btn)return 'card_nobtn';"
            + "try{btn.scrollIntoView({block:'center'});}catch(e){}"
            + "btn.click();return 'clicked';"
            + "}catch(e){return 'err:'+e;}})()";

    /** 单个账号的静默签到（一个隐藏 WebView，跑完销毁）。 */
    private static void claimAcct(final Activity act, final Acct acct,
                                  final Done done) {
        final Handler handler = new Handler(Looper.getMainLooper());
        // 灌 cookie（保管库账号）或用现有登录态（兜底账号）
        if (acct.cookies != null) {
            String err = injectCookies(act, acct);
            if (err != null) {
                finish(act, acct, "action_required", 0, err, done);
                return;
            }
        }
        try {
            final android.widget.FrameLayout decor =
                    (android.widget.FrameLayout) act.getWindow()
                            .getDecorView();
            final WebView web = new WebView(act);
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            String version = acct.clientVersion.isEmpty()
                    ? DEFAULT_CLIENT_VERSION : acct.clientVersion;
            s.setUserAgentString(UA_BASE + " SamanthaDoubao/" + version);
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance()
                    .setAcceptThirdPartyCookies(web, true);
            float density = act.getResources()
                    .getDisplayMetrics().density;
            web.setLayoutParams(new android.widget.FrameLayout
                    .LayoutParams((int) (800 * density),
                    (int) (600 * density)));
            web.setAlpha(0.01f);
            web.setFocusable(false);
            // 静默层不抢触摸
            web.setOnTouchListener((v, e) -> false);
            decor.addView(web);

            final boolean[] finished = {false};
            final boolean[] clicked = {false};
            final long startMs = System.currentTimeMillis();
            final Runnable cleanup = () -> {
                try {
                    decor.removeView(web);
                    web.stopLoading();
                    web.destroy();
                } catch (Exception ignored) {
                }
                // 保管库账号的 cookie 用完清掉，别把登录态留在
                // WebView 里串到下一个账号/别的页面
                if (acct.cookies != null) {
                    clearDoubaoCookies(act);
                }
            };
            final Done once = (outcome, msg) -> {
                if (finished[0]) {
                    return;
                }
                finished[0] = true;
                cleanup.run();
                done.onDone(outcome, msg);
            };

            web.setWebChromeClient(new WebChromeClient());
            web.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    try {
                        web.evaluateJavascript(HOOK_JS, null);
                    } catch (Exception ignored) {
                    }
                }
            });

            // 轮询卡片状态：等渲染最长约 28 秒；点后等回执/状态
            // 变化最长再 20 秒。判据与上游 checkin-browser 一致。
            final Runnable[] poll = new Runnable[1];
            poll[0] = () -> {
                if (finished[0]) {
                    return;
                }
                long elapsed = System.currentTimeMillis() - startMs;
                try {
                    web.evaluateJavascript(PROBE_JS, value -> {
                        if (finished[0]) {
                            return;
                        }
                        JSONObject probe = parseProbe(value);
                        String state = probe.optString("state", "");
                        if ("no_card".equals(state)
                                || "card_nobtn".equals(state)
                                || "btn".equals(state)) {
                            // 活动页正常渲染 = 登录态有效，
                            // 结束时可以把新 cookie 回写保管库
                            acct.pageSeen = true;
                        }
                        String text = probe.optString("text", "");
                        if ("login".equals(state)) {
                            finish(act, acct, "action_required", 0,
                                    acct.cookies != null
                                            ? "cookie 已失效（被踢回登录页），"
                                            + "请在插件里重新粘贴 Cookie 登录"
                                            : "壳内还没登录豆包，"
                                            + "请点「登录」在壳内登录一次",
                                    once);
                            return;
                        }
                        if ("card_nobtn".equals(state)
                                || (("btn".equals(state))
                                && text.matches(".*(已签到|已领取|已完成|明日).*"))) {
                            if (clicked[0]) {
                                // 卡片先翻成已签、回执可能还没到：
                                // 给宽限等回执拿 reward_amount，
                                // 拿不到才按 claimed 无金额收尾，
                                // 不编数。没点过就已签走 done 不变。
                                awaitReceipt(act, acct, web, handler,
                                        System.currentTimeMillis(), once);
                                return;
                            }
                            finish(act, acct, "done", 0,
                                    "今天已经签过了", once);
                            return;
                        }
                        if ("btn".equals(state)
                                && text.matches(".*(签到|领取).*")) {
                            if (clicked[0]) {
                                // 已点过、按钮还在：等回执，超时按
                                // 未落账失败，绝不点第二次
                                checkReceipt(act, acct, web, handler,
                                        elapsed, once, poll[0]);
                                return;
                            }
                            if (clickedToday(act, acct)) {
                                finish(act, acct, "failed", 0,
                                        "今天已经点过签到但还没落账，"
                                        + "不会重复点；明天再看，"
                                        + "或去豆包电脑版确认",
                                        once);
                                return;
                            }
                            reserveClick(act, acct);
                            clicked[0] = true;
                            try {
                                web.evaluateJavascript(HOOK_JS, null);
                                web.evaluateJavascript(CLICK_JS, null);
                            } catch (Exception ignored) {
                            }
                            handler.postDelayed(poll[0], 600);
                            return;
                        }
                        if ("btn".equals(state)) {
                            finish(act, acct, "inactive", 0,
                                    "签到卡片按钮是「" + text
                                            + "」，不是可签状态",
                                    once);
                            return;
                        }
                        // no_card / err：继续等渲染
                        if (elapsed > 28000 && !clicked[0]) {
                            finish(act, acct, "inactive", 0,
                                    "活动页上没有签到卡片"
                                            + "（账号没投放这个活动，"
                                            + "或页面没认成电脑版）",
                                    once);
                            return;
                        }
                        if (elapsed > 60000) {
                            finish(act, acct, "failed", 0,
                                    clicked[0]
                                            ? "点了签到但没等到回执，"
                                            + "不会重复点"
                                            : "打开活动页超时",
                                    once);
                            return;
                        }
                        handler.postDelayed(poll[0], 500);
                    });
                } catch (Exception e) {
                    finish(act, acct, "failed", 0,
                            "活动页探针失败：" + e.getMessage(), once);
                }
            };
            handler.postDelayed(poll[0], 800);
            // 兜底清理，别让隐藏 WebView 常驻
            handler.postDelayed(() -> {
                if (!finished[0]) {
                    finish(act, acct, "failed", 0, "签到超时", once);
                }
            }, 75000);
            web.loadUrl(EXPLORE_URL);
        } catch (Exception e) {
            finish(act, acct, "failed", 0,
                    String.valueOf(e.getMessage()), done);
        }
    }

    /**
     * 点后卡片已翻成已签：宽限约 5 秒等页面回执，拿到
     * reward_amount 带金额收尾；宽限内没回执（或回执没金额）
     * 按 claimed 无金额收尾——签到已由卡片状态证实，不编数。
     */
    private static void awaitReceipt(final Activity act,
                                     final Acct acct, final WebView web,
                                     final Handler handler,
                                     final long sinceMs,
                                     final Done once) {
        try {
            web.evaluateJavascript(RECEIPT_JS, value -> {
                String body = unquoteJs(value);
                if (body != null && !body.isEmpty()) {
                    try {
                        JSONObject j = new JSONObject(body);
                        JSONObject data = j.optJSONObject("data");
                        int code = j.optInt("code",
                                Integer.MIN_VALUE);
                        if (code == 0 && data != null
                                && data.optBoolean("checked_in", false)) {
                            double credit = data.optDouble(
                                    "reward_amount", 0);
                            finish(act, acct, "claimed", credit,
                                    credit > 0
                                            ? "签到成功，获得 "
                                            + (long) credit + " 额度"
                                            : "签到成功",
                                    once);
                            return;
                        }
                        if (code != Integer.MIN_VALUE && code != 0) {
                            String em = j.optString("msg",
                                    j.optString("message", ""));
                            finish(act, acct, "failed", 0,
                                    "签到回执：" + (em.isEmpty()
                                            ? "code " + code : em)
                                            + "（" + code
                                            + "），不会重复点",
                                    once);
                            return;
                        }
                    } catch (Exception ignored) {
                    }
                }
                if (System.currentTimeMillis() - sinceMs > 5000) {
                    finish(act, acct, "claimed", 0, "签到成功", once);
                    return;
                }
                handler.postDelayed(() -> awaitReceipt(act, acct, web,
                        handler, sinceMs, once), 400);
            });
        } catch (Exception e) {
            finish(act, acct, "claimed", 0, "签到成功", once);
        }
    }

    /** 点后读页面回执：checked_in=true 才算真签上，带到账额度。 */
    private static void checkReceipt(final Activity act,
                                     final Acct acct, final WebView web,
                                     final Handler handler,
                                     final long elapsed,
                                     final Done once,
                                     final Runnable poll) {
        try {
            web.evaluateJavascript(RECEIPT_JS, value -> {
                String body = unquoteJs(value);
                if (body != null && !body.isEmpty()) {
                    try {
                        JSONObject j = new JSONObject(body);
                        JSONObject data = j.optJSONObject("data");
                        int code = j.optInt("code", Integer.MIN_VALUE);
                        if (code == 0 && data != null
                                && data.optBoolean("checked_in", false)) {
                            double credit = data.optDouble(
                                    "reward_amount", 0);
                            finish(act, acct, "claimed", credit,
                                    credit > 0
                                            ? "签到成功，获得 "
                                            + (long) credit + " 额度"
                                            : "签到成功",
                                    once);
                            return;
                        }
                        if (code != Integer.MIN_VALUE) {
                            String msg = j.optString("msg",
                                    j.optString("message", ""));
                            finish(act, acct, "failed", 0,
                                    "签到回执：" + (msg.isEmpty()
                                            ? "code " + code : msg)
                                            + "（" + code
                                            + "），不会重复点",
                                    once);
                            return;
                        }
                    } catch (Exception ignored) {
                    }
                }
                if (elapsed > 60000) {
                    finish(act, acct, "failed", 0,
                            "点了签到但没等到回执，不会重复点", once);
                    return;
                }
                handler.postDelayed(poll, 600);
            });
        } catch (Exception ignored) {
            handler.postDelayed(poll, 600);
        }
    }

    /**
     * 收尾：记节流、记签到日志、成功时把核心 plugin-checkin
     * 记录补成 done（不然核心那条失败记录会卡一整天、主页不
     * 显示已签），再回调。
     */
    private static void finish(final Activity act, final Acct acct,
                               final String outcome, final double credit,
                               final String msg, final Done done) {
        // 先回写再收尾：cleanup 会清掉 WebView 里的豆包 cookie，
        // 顺序反了新票就没了。失败只记日志，不改签到结果。
        String logMsg = msg;
        if (acct.pageSeen && acct.cookies != null
                && acct.binFile != null) {
            String err = writeBackCookies(act, acct);
            if (err != null) {
                logMsg = msg + "（cookie 回写保管库失败：" + err + "）";
                AppTrace.add("checkin",
                        "豆包 cookie 回写失败：" + err);
            }
        }
        recordTry(act, acct, outcome);
        SignCenter.account(act, "plugin:doubao", acct.provName,
                acct.identity, acct.who, outcome, credit, logMsg, 0,
                "额度");
        if (("claimed".equals(outcome) || "done".equals(outcome))
                && !acct.loginKey.isEmpty()) {
            final String loginKey = acct.loginKey;
            new Thread(() -> Checkins.markPluginCheckinDone(act,
                    "doubao",
                    java.util.Collections.singletonList(loginKey),
                    "今日已签到"), "magpie-doubao-state").start();
        }
        done.onDone(outcome, logMsg);
    }

    // ------------------------------------------------------------------
    // Cookie 回写保管库
    // ------------------------------------------------------------------

    /**
     * 可见登录页登录成功后回写：壳内登录直接修复保管库，
     * 插件下次重启读到的就是新票。保管库只有一个账号就写它；
     * 多个账号时靠 sessionid 对号，对不上宁可不写（防把 A 的
     * cookie 写进 B 的 .bin）；没有保管库账号则无处可写。
     *
     * @return 结果文案（只进日志，不含 cookie 值）
     */
    static void writeBackFromWebView(final Activity act) {
        // CookieManager 读取放调用线程（UI），文件 IO 放后台。
        final Map<String, String> web = readWebViewCookies();
        if (web.isEmpty()) {
            AppTrace.add("checkin", "WebView 里没读到豆包 cookie，未回写");
            return;
        }
        new Thread(() -> AppTrace.add("checkin",
                writeBackWithWeb(act, web)),
                "magpie-doubao-vault").start();
    }

    private static String writeBackWithWeb(Activity act,
                                           Map<String, String> web) {
        try {
            List<Acct> accts = loadVaultAccounts(act);
            if (accts.isEmpty()) {
                return "保管库没有账号，壳内登录态只留 WebView";
            }
            Acct target = null;
            if (accts.size() == 1) {
                target = accts.get(0);
            } else {
                String sid = web.get("sessionid");
                if (sid == null) {
                    sid = web.get("sessionid_ss");
                }
                if (sid != null) {
                    for (Acct a : accts) {
                        if (sid.equals(cookieValue(a.cookies,
                                "sessionid"))
                                || sid.equals(cookieValue(a.cookies,
                                "sessionid_ss"))) {
                            if (target != null) {
                                target = null;
                                break;
                            }
                            target = a;
                        }
                    }
                }
            }
            if (target == null) {
                return "保管库有 " + accts.size()
                        + " 个账号且对不上登录态，未回写（防写错账号）";
            }
            String err = mergeAndWrite(act, target, web);
            return err == null
                    ? "壳内登录 cookie 已回写保管库"
                    : "壳内登录 cookie 回写失败：" + err;
        } catch (Throwable t) {
            return "壳内登录 cookie 回写失败：" + t.getMessage();
        }
    }

    private static String cookieValue(JSONArray cookies, String name) {
        if (cookies == null) {
            return null;
        }
        for (int i = 0; i < cookies.length(); i++) {
            JSONObject c = cookies.optJSONObject(i);
            if (c != null && name.equals(c.optString("name", ""))) {
                return c.optString("value", "");
            }
        }
        return null;
    }

    /** 读 WebView 里 doubao.com 的 cookie（getCookie 只有名=值）。 */
    private static Map<String, String> readWebViewCookies() {
        Map<String, String> out = new HashMap<>();
        CookieManager cm = CookieManager.getInstance();
        for (String url : new String[]{
                "https://www.doubao.com/",
                "https://accounts.doubao.com/",
                "https://doubao.com/"}) {
            String header = null;
            try {
                header = cm.getCookie(url);
            } catch (Throwable ignored) {
            }
            if (header == null || header.isEmpty()) {
                continue;
            }
            for (String pair : header.split(";")) {
                int i = pair.indexOf('=');
                if (i <= 0) {
                    continue;
                }
                String name = pair.substring(0, i).trim();
                String value = pair.substring(i + 1).trim();
                if (!name.isEmpty() && !value.isEmpty()
                        && !out.containsKey(name)) {
                    out.put(name, value);
                }
            }
        }
        return out;
    }

    /**
     * 静默签结束回写：把 WebView 最新 cookie 合并进保管库。
     *
     * @return 错误文案，null 表示成功或无变化不用写
     */
    private static String writeBackCookies(Activity act, Acct acct) {
        try {
            Map<String, String> web = readWebViewCookies();
            if (web.isEmpty()) {
                return "WebView 里没读到豆包 cookie";
            }
            return mergeAndWrite(act, acct, web);
        } catch (Throwable t) {
            return String.valueOf(t.getMessage());
        }
    }

    /**
     * 合并并原子写回 .bin：只更新已有 cookie 的值（expires 等
     * 属性 getCookie 拿不到，保留原值），WebView 里新出现的
     * 名字以 domain=doubao.com 补入（灌入时归一成
     * .doubao.com，与粘贴导入的存法一致），不删除 WebView 里
     * 没有的项。无实际变化不写盘。payload 其他字段原样保留。
     */
    private static String mergeAndWrite(Activity act, Acct acct,
                                        Map<String, String> web) {
        try {
            if (acct.binFile == null || acct.payload == null) {
                return "没有保管库文件可写";
            }
            if (acct.vaultKey == null || acct.vaultKey.length != 32) {
                return "vault.key 不存在或不是 32 字节";
            }
            JSONArray merged = mergeCookies(acct.cookies, web);
            if (merged == null) {
                return null; // 无变化
            }
            JSONObject payload = new JSONObject(
                    acct.payload.toString());
            payload.put("cookies", merged);
            payload.put("savedAt", System.currentTimeMillis());
            byte[] sealed = encryptPayload(payload, acct.vaultKey);
            File dir = acct.binFile.getParentFile();
            File tmp = new File(dir, acct.binFile.getName()
                    + ".tmp-" + Long.toHexString(
                    new SecureRandom().nextLong()));
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(sealed);
                out.flush();
            }
            if (!tmp.renameTo(acct.binFile)) {
                // rename 失败别留半成品，也别动原文件
                tmp.delete();
                return "原子写 rename 失败，原保管库未动";
            }
            acct.cookies = merged;
            acct.payload = payload;
            return null;
        } catch (Throwable t) {
            return String.valueOf(t.getMessage());
        }
    }

    /**
     * 合并 cookie：已有项更新值（同名多条一起更新，不留旧票），
     * 新名字补入。返回 null 表示和原来一模一样、不用写盘。
     */
    static JSONArray mergeCookies(JSONArray existing,
                                  Map<String, String> web) {
        try {
            JSONArray out = new JSONArray();
            java.util.Set<String> seen = new java.util.HashSet<>();
            boolean changed = false;
            if (existing != null) {
                for (int i = 0; i < existing.length(); i++) {
                    JSONObject c = existing.optJSONObject(i);
                    if (c == null) {
                        continue;
                    }
                    JSONObject copy = new JSONObject(c.toString());
                    String name = copy.optString("name", "");
                    seen.add(name);
                    String fresh = web.get(name);
                    if (fresh != null && !fresh.isEmpty()
                            && !fresh.equals(
                            copy.optString("value", ""))) {
                        copy.put("value", fresh);
                        changed = true;
                    }
                    out.put(copy);
                }
            }
            for (Map.Entry<String, String> e : web.entrySet()) {
                if (seen.contains(e.getKey())
                        || e.getValue() == null
                        || e.getValue().isEmpty()) {
                    continue;
                }
                JSONObject c = new JSONObject();
                c.put("name", e.getKey());
                c.put("value", e.getValue());
                c.put("domain", "doubao.com");
                c.put("path", "/");
                c.put("expires", 0);
                c.put("secure", true);
                c.put("httpOnly", false);
                out.put(c);
                changed = true;
            }
            return changed ? out : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 按上游格式加密：DBWK1\0 | iv(12) | tag(16) | 密文，
     * AES-256-GCM。Java Cipher 输出是密文+tag 拼在一起，
     * tag 在最后 16 字节，要拆出来放到 iv 后面。
     */
    static byte[] encryptPayload(JSONObject payload, byte[] key)
            throws Exception {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,
                new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, iv));
        byte[] sealed = cipher.doFinal(
                payload.toString().getBytes("UTF-8"));
        byte[] magic = {'D', 'B', 'W', 'K', '1', 0};
        byte[] out = new byte[magic.length + 12 + sealed.length];
        System.arraycopy(magic, 0, out, 0, magic.length);
        System.arraycopy(iv, 0, out, magic.length, 12);
        // tag（sealed 最后 16 字节）放到 iv 后，密文主体跟在后面
        System.arraycopy(sealed, sealed.length - 16, out,
                magic.length + 12, 16);
        System.arraycopy(sealed, 0, out, magic.length + 28,
                sealed.length - 16);
        return out;
    }

    // ------------------------------------------------------------------
    // Cookie 灌入 / 清理
    // ------------------------------------------------------------------

    /**
     * 把保管库 cookie 灌进 CookieManager。粘贴 cookie 存下的
     * domain 是 doubao.com（无前导点），必须归一成
     * Domain=.doubao.com，否则 accounts.doubao.com 拿不到
     * 登录态被踢登录页（上游 0.5.10 修的同款坑）。空值/过期
     * 项过滤；没有 sessionid/sessionid_ss 直接报错不打开页面。
     *
     * @return 错误文案，null 表示灌好了
     */
    private static String injectCookies(Activity act, Acct acct) {
        try {
            clearDoubaoCookies(act);
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            long nowSec = System.currentTimeMillis() / 1000;
            boolean hasSession = false;
            List<String> names = new ArrayList<>();
            for (int i = 0; i < acct.cookies.length(); i++) {
                JSONObject c = acct.cookies.optJSONObject(i);
                if (c == null) {
                    continue;
                }
                String name = c.optString("name", "").trim();
                String value = c.optString("value", "");
                if (name.isEmpty() || value.isEmpty()) {
                    continue;
                }
                double expires = c.optDouble("expires", 0);
                if (expires > 0) {
                    double expSec = expires > 1e12
                            ? expires / 1000 : expires;
                    if (expSec <= nowSec) {
                        continue;
                    }
                }
                if ("sessionid".equals(name)
                        || "sessionid_ss".equals(name)) {
                    hasSession = true;
                }
                String domain = c.optString("domain", "").trim();
                String host = domain.startsWith(".")
                        ? domain.substring(1) : domain;
                String path = c.optString("path", "/");
                if (path.isEmpty()) {
                    path = "/";
                }
                String setDomain;
                String url;
                if (host.isEmpty() || host.equals("doubao.com")) {
                    setDomain = ".doubao.com";
                    url = "https://www.doubao.com/";
                } else {
                    setDomain = host;
                    url = "https://" + host + "/";
                }
                StringBuilder sb = new StringBuilder();
                sb.append(name).append('=').append(value);
                sb.append("; Domain=").append(setDomain);
                sb.append("; Path=").append(path);
                if (c.optBoolean("secure", true)) {
                    sb.append("; Secure");
                }
                cm.setCookie(url, sb.toString());
                if (!names.contains(name)) {
                    names.add(name);
                }
            }
            cm.flush();
            // 记下灌过哪些名字，清理时只清这些，不动别的站点
            // （CookieManager 没有按域名清的 API，removeAllCookies
            // 会把小浣熊/mclaw 等 WebView 登录态一起清掉）
            prefs(act).edit().putString("injected_names",
                    String.join(",", names)).commit();
            if (!hasSession) {
                return "保管库 cookie 里没有 sessionid，"
                        + "请在插件里重新粘贴 Cookie 登录";
            }
            return null;
        } catch (Throwable t) {
            return "灌 cookie 失败：" + t.getMessage();
        }
    }

    /** 只清壳子灌过的豆包 cookie（按名字逐个过期）。 */
    private static void clearDoubaoCookies(Activity act) {
        try {
            String saved = prefs(act).getString("injected_names", "");
            if (saved.isEmpty()) {
                return;
            }
            CookieManager cm = CookieManager.getInstance();
            for (String name : saved.split(",")) {
                if (name.isEmpty()) {
                    continue;
                }
                for (String[] d : new String[][]{
                        {"https://www.doubao.com/", ".doubao.com"},
                        {"https://www.doubao.com/", "www.doubao.com"},
                        {"https://accounts.doubao.com/",
                                "accounts.doubao.com"}}) {
                    cm.setCookie(d[0], name + "=; Domain=" + d[1]
                            + "; Path=/; Max-Age=0");
                }
            }
            cm.flush();
            prefs(act).edit().remove("injected_names").commit();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // JS 返回值解析
    // ------------------------------------------------------------------

    private static JSONObject parseProbe(String value) {
        String inner = unquoteJs(value);
        try {
            return new JSONObject(inner == null ? "{}" : inner);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** evaluateJavascript 返回 JSON 编码的字符串，解一层。 */
    private static String unquoteJs(String value) {
        if (value == null || "null".equals(value)) {
            return null;
        }
        try {
            Object o = new org.json.JSONTokener(value).nextValue();
            return o instanceof String ? (String) o : value;
        } catch (Exception e) {
            return value;
        }
    }
}
