package com.magpie.android;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 小浣熊每日积分自动领取（对齐签屿 qianyu 的可用做法）。
 *
 * <p>官网领积分要过阿里云滑块码。做法：壳内 WebView 打开小浣熊工作台页，
 * 注入脚本。凭据不走 WebView Cookie，而是直接取 magpie 已登录的
 * plugin-auth.json 里每个 raccoon 账号的 access token（Authorization: Bearer）——
 * 与签屿一致；脚本先 daily-claim/prepare 拿 claim_token，把滑块组件嵌进
 * 页面，然后由壳派发原生按键事件点开滑块、原生触摸事件拖动滑完，验证回调
 * 里立刻调 daily-claim 领积分，结果回传壳子。
 *
 * <p>多账号：plugin-auth.json 里第一个账号键是 {@code raccoon}，其余是
 * {@code raccoon#xxxxxx}。这里逐个 token 顺序领取，每个账号单独
 * prepare / 滑块 / claim；prepare 回 1000204（ALREADY_CLAIMED）也算成功。
 *
 * <p>为什么必须原生事件：阿里云 SDK 会丢掉 JS 合成 click（isTrusted=false），
 * 脚本里 b.click() 点了也没反应；dispatchKeyEvent / dispatchTouchEvent 发出的
 * 是受信任事件，才行。
 */
final class XhxClaim {

    private XhxClaim() {
    }

    /** 同一时间只跑一轮领取（自动和手动撞上时别重复领）。 */
    private static boolean busy;

    interface Done {
        void onDone(boolean ok, String message);
    }

    /** 一个 raccoon 登录账号（plugin-auth.json 的一条）。 */
    static final class Acct {
        final String key;
        final String name;
        final String token;
        /** 这个账号能读到的全部名字变体（键/cardName/name/
         *  user/phone/accountId），对账号时任一命中算同一个。 */
        final java.util.List<String> variants;

        Acct(String key, String name, String token) {
            this(key, name, token, new ArrayList<>());
        }

        Acct(String key, String name, String token,
             java.util.List<String> variants) {
            this.key = key;
            this.name = name;
            this.token = token;
            this.variants = variants;
        }
    }

    // 与签屿一致开工作台首页：积分页自己也会初始化阿里云验证码，容易和注入的冲突
    private static final String POINTS_URL = "https://xiaohuanxiong.com/work/home";
    private static final String UA = "Mozilla/5.0 (Linux; Android 16; MEIZU 21 Pro) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Mobile Safari/537.36";

    // 注入脚本：prepare -> 嵌滑块 -> 验证回调里 claim，结果经桥回传。
    private static String script(String token) {
        String tok = token == null ? "" : token.trim();
        String auth = tok.isEmpty() ? ""
                : ",'Authorization':'Bearer " + jsLit(tok) + "'";
        return "(function(){try{"
                + "if(window._cs)return;window._cs=true;"
                + "var H={'Content-Type':'application/json',"
                + "'X-Client-Platform':'web','X-Raccoon-Language':'zh',"
                + "'Accept':'application/json, text/plain, */*'" + auth + "};"
                + "try{window.AliyunCaptchaConfig={region:'cn',prefix:'hk1r5l'};}catch(e){}"
                + "function r2(stage,code,body){try{MagpieXhx.result(stage,code,String(body||''));}catch(e){}}"
                + "fetch('https://xiaohuanxiong.com/api/web/points/v2/daily-claim/prepare',"
                + "{method:'POST',headers:H,body:'{}',credentials:'include'})"
                + ".then(function(r){return r.text().then(function(t){"
                + "var j=null;try{j=JSON.parse(t);}catch(e){}"
                + "var ct=j&&j.data&&j.data.claim_token;"
                + "if(!ct){"
                + "if(j&&Number(j.code)===1000204){"
                + "r2('already',r.status,t.slice(0,300));return;}"
                + "r2('nocap',r.status,t.slice(0,800));return;}"
                + "start(ct);});})"
                + ".catch(function(e){r2('prepareErr',0,String(e));});"
                + "function start(ct){"
                + "var d=document.createElement('div');d.id='captcha-element';"
                + "d.style.cssText='position:fixed;left:0;top:0;width:360px;height:40px;"
                + "z-index:2147483000;background:#fff;';"
                + "document.body.appendChild(d);"
                + "var b=document.createElement('button');b.id='sendCodeButton';b.type='button';"
                + "b.style.cssText='position:fixed;left:0;top:60px;z-index:2147483000;';"
                + "b.textContent='v';document.body.appendChild(b);"
                + "function claim(param){if(window._pd)return;window._pd=true;"
                + "fetch('https://xiaohuanxiong.com/api/web/points/v2/daily-claim',"
                + "{method:'POST',headers:H,body:JSON.stringify("
                + "{claim_token:ct,captcha_param:param}),credentials:'include'})"
                + ".then(function(r){return r.text().then(function(t){"
                + "r2('claim',r.status,t);});})"
                + ".catch(function(e){r2('claimErr',0,String(e));});}"
                + "function run(){window.initAliyunCaptcha({SceneId:'1pkmy0x3',"
                + "prefix:'hk1r5l',mode:'embed',element:'#captcha-element',"
                + "button:'#sendCodeButton',language:'cn',"
                + "slideStyle:{width:360,height:40},"
                + "getInstance:function(){return null;},"
                + "onBizResultCallback:function(){return null;},"
                + "captchaVerifyCallback:function(param){try{claim(param);}catch(e){}"
                + "return {captchaResult:true,bizResult:true};}});"
                + "setTimeout(function(){try{b.tabIndex=0;b.focus();}catch(e){}},400);"
                + "r2('ready',0,'');}"
                + "if(window.initAliyunCaptcha){run();}else{"
                + "var s=document.createElement('script');"
                + "s.src='https://o.alicdn.com/captcha-frontend/aliyunCaptcha/AliyunCaptcha.js';"
                + "s.onload=run;s.onerror=function(){r2('sdkErr',0,'loadfail');};"
                + "document.head.appendChild(s);}"
                + "setTimeout(function(){r2('timeout',0,'');},45000);"
                + "}"
                + "}catch(e){try{MagpieXhx.result('err',0,String(e));}catch(_){}}})();";
    }

    /** 所有 raccoon 账号的 token：plugin-auth.json 里的 raccoon / raccoon#xxxxxx。 */
    static List<Acct> findAccounts(Activity act) {
        List<Acct> out = new ArrayList<>();
        try {
            File f = new File(GatewayService.dataDir(act), "plugin-auth.json");
            if (f.isFile() && f.length() > 0) {
                byte[] buf = new byte[(int) Math.min(f.length(), 4L * 1024 * 1024)];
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
                if (off > 0) {
                    JSONObject all = new JSONObject(new String(buf, 0, off, "UTF-8"));
                    collectAcct(all, "raccoon", out);
                    Iterator<String> it = all.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        if (k.equals("raccoon") || !k.startsWith("raccoon#")) {
                            continue;
                        }
                        collectAcct(all, k, out);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        for (Acct a : out) {
            AccountRename.harvestNames(act, "raccoon",
                    a.key.isEmpty() ? a.name : a.key, a.variants,
                    !a.key.isEmpty());
        }
        if (out.isEmpty()) {
            String ck = tokenFromCookie();
            if (!ck.isEmpty()) {
                out.add(new Acct("", "小浣熊", ck));
            }
        }
        return out;
    }

    private static void collectAcct(JSONObject all, String key, List<Acct> out) {
        JSONObject a = all.optJSONObject(key);
        if (a == null) {
            return;
        }
        String tok = a.optString("access", "").trim();
        if (tok.startsWith("Bearer ")) {
            tok = tok.substring(7).trim();
        }
        if (tok.isEmpty()) {
            return;
        }
        // 跟插件 usage 给账号起的名字一致（卡面显示 137****8179 这种手机号）：
        // cardName（手机号）优先，其次 accountId、name。
        String name = a.optString("cardName", "");
        if (name.isEmpty()) {
            name = a.optString("accountId", "");
        }
        if (name.isEmpty()) {
            name = a.optString("name", "");
        }
        if (name.isEmpty()) {
            name = "小浣熊";
        }
        // 几种名字全部记进去，读名不对称也对得上同一个账号
        java.util.List<String> vars = new ArrayList<>();
        vars.add(key);
        for (String field : new String[]{"cardName", "name",
                "user", "phone", "accountId", "account", "alias",
                "seat"}) {
            String v = a.optString(field, "").trim();
            if (!v.isEmpty() && !vars.contains(v)) {
                vars.add(v);
            }
        }
        if (!vars.contains(name)) {
            vars.add(name);
        }
        out.add(new Acct(key, name, tok, vars));
    }

    /** WebView 里登录过的话，Cookie 里也有 xhx_token / raccoon_token。 */
    private static String tokenFromCookie() {
        try {
            String c = CookieManager.getInstance()
                    .getCookie("https://xiaohuanxiong.com");
            if (c == null || c.isEmpty()) {
                return "";
            }
            for (String part : c.split(";")) {
                String p = part.trim();
                int eq = p.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String k = p.substring(0, eq).trim();
                if ("raccoon_token".equals(k) || "xhx_token".equals(k)) {
                    String v = p.substring(eq + 1).trim();
                    if (!v.isEmpty()) {
                        return v;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String jsLit(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '\'') {
                sb.append('\\').append(c);
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c == '<') {
                sb.append("\\x3c");
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String brief(String s) {
        if (s == null) {
            return "";
        }
        String m = s.replace('\n', ' ').replace('\r', ' ').trim();
        return m.length() > 160 ? m.substring(0, 160) + "…" : m;
    }

    private static String joinFails(List<String> fails) {
        StringBuilder sb = new StringBuilder();
        for (String f : fails) {
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(f);
        }
        return sb.toString();
    }

    /**
     * 静默领取：隐藏 WebView 挂在当前页上自动跑，不弹窗。
     * 逐个账号（plugin-auth.json 里的每条 raccoon token）领取。
     */
    static void claimSilent(final Activity act, final Done done) {
        final List<Acct> accts = findAccounts(act);
        if (accts.isEmpty()) {
            SignCenter.account(act, "plugin:raccoon", "小浣熊", "failed", 0,
                    "没找到登录凭据");
            if (done != null) {
                done.onDone(false, "没找到小浣熊登录凭据（plugin-auth.json 里没有 raccoon）");
            }
            return;
        }
        if (busy) {
            if (done != null) {
                done.onDone(false, "正在领取中…");
            }
            return;
        }
        busy = true;
        claimSilentAt(act, accts, 0, new int[]{0}, new ArrayList<String>(),
                new ArrayList<String>(), done);
    }

    /**
     * 只领一个账号（自动签到队列逐个执行用）。按账号键/账号名
     * 在 plugin-auth 里对上那条凭据；今天已领到的算成功跳过
     * （claimSilentAt 内部判定）。返回 false = 没启动起来
     * （正忙或没对上凭据），done 不会回调，调用方自己记失败；
     * 返回 true = 已启动，结果经 done 回调，逐账号日志照常记。
     */
    static boolean claimOne(final Activity act, String identity,
                            String nameHint, final Done done) {
        if (busy) {
            return false;
        }
        Acct target = null;
        java.util.List<String> probe = new ArrayList<>();
        if (identity != null && !identity.isEmpty()) {
            probe.add(identity);
        }
        if (nameHint != null && !nameHint.isEmpty()) {
            probe.add(nameHint);
        }
        String canonical = AccountRename.lookupNames(act,
                "raccoon", probe);
        for (Acct a : findAccounts(act)) {
            boolean hit = a.key.equals(identity)
                    || a.name.equals(identity)
                    || (nameHint != null && !nameHint.isEmpty()
                            && a.name.equals(nameHint));
            if (!hit) {
                for (String v : a.variants) {
                    if (v.equalsIgnoreCase(identity)
                            || (nameHint != null
                                    && v.equalsIgnoreCase(nameHint))) {
                        hit = true;
                        break;
                    }
                }
            }
            if (!hit && canonical != null) {
                String mine = AccountRename.lookupNames(act,
                        "raccoon", a.variants);
                hit = canonical.equals(mine);
            }
            if (hit) {
                target = a;
                break;
            }
        }
        if (target == null) {
            return false;
        }
        busy = true;
        List<Acct> one = new ArrayList<>();
        one.add(target);
        claimSilentAt(act, one, 0, new int[]{0},
                new ArrayList<String>(), new ArrayList<String>(), done);
        return true;
    }

    private static void claimSilentAt(final Activity act, final List<Acct> accts,
                                      final int idx, final int[] okCount,
                                      final List<String> fails,
                                      final List<String> okKeys, final Done done) {
        if (idx >= accts.size()) {
            busy = false;
            final boolean ok = fails.isEmpty();
            final String summary = ok ? accts.size() + " 个账号全部已领取"
                    : okCount[0] + "/" + accts.size() + " 成功；" + joinFails(fails);
            final List<String> keys = okKeys;
            new Thread(() -> {
                Checkins.markPluginCheckinDone(act, "raccoon", keys);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (done != null) {
                        done.onDone(ok, summary);
                    }
                });
            }, "magpie-xhx-state").start();
            return;
        }
        // 今天已经领到的账号直接跳过、算成功，不再跑滑块。
        // 以前整轮重试时已签账号跟着重领，跑出 timeout 还记一条
        // 失败日志（2026-12-31 实测：蚊子已 +300，20 分钟后又
        // timeout）。跳过的不写新日志、不刷新落盘时间。
        if (alreadyDoneToday(act, accts.get(idx))) {
            okCount[0]++;
            claimSilentAt(act, accts, idx + 1, okCount, fails, okKeys,
                    done);
            return;
        }
        claimSilentOne(act, accts.get(idx), (ok, msg) -> {
            if (ok) {
                okCount[0]++;
                okKeys.add(accts.get(idx).key);
            } else {
                fails.add(accts.get(idx).name + "：" + brief(msg));
            }
            claimSilentAt(act, accts, idx + 1, okCount, fails, okKeys, done);
        });
    }

    /**
     * 这个账号今天是不是已经领到了：落盘记录（核心写的或壳子领取后
     * markPluginCheckinDone 补的）或缓存 quotas 行 outcome 是
     * claimed/done 且 day 是今天，就算已签。
     */
    private static boolean alreadyDoneToday(Activity act, Acct acct) {
        try {
            String today = Checkins.todayBeijing();
            JSONObject recs = Checkins.diskRecords(act);
            if (recs != null) {
                java.util.Iterator<String> it = recs.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    int bar = k.indexOf('|');
                    if (bar <= 0
                            || !Checkins.isRaccoon(k.substring(0, bar))) {
                        continue;
                    }
                    String suffix = k.substring(bar + 1);
                    boolean hit = suffix.equals(acct.key)
                            || suffix.equals(acct.name);
                    if (!hit) {
                        for (String v : acct.variants) {
                            if (v.equalsIgnoreCase(suffix)) {
                                hit = true;
                                break;
                            }
                        }
                    }
                    if (!hit) {
                        java.util.List<String> probe =
                                new ArrayList<>();
                        probe.add(suffix);
                        String suffixCanonical =
                                AccountRename.lookupNames(act,
                                        "raccoon", probe);
                        String mine = AccountRename.lookupNames(act,
                                "raccoon", acct.variants);
                        hit = suffixCanonical != null
                                && suffixCanonical.equals(mine);
                    }
                    if (!hit) {
                        continue;
                    }
                    JSONObject r = recs.optJSONObject(k);
                    if (r != null && today.equals(
                            NativeData.str(r, "day", ""))
                            && Checkins.isDoneOutcome(
                                    NativeData.str(r, "outcome", ""))) {
                        return true;
                    }
                }
            }
            JSONObject row = Checkins.cachedQuotaRow(act, "raccoon",
                    acct.key, acct.name);
            if (row != null) {
                JSONObject c = row.optJSONObject("checkin");
                if (c != null && today.equals(
                        NativeData.str(c, "day", ""))
                        && Checkins.isDoneOutcome(
                                NativeData.str(c, "outcome", ""))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 单个账号的静默领取（一个隐藏 WebView）。 */
    private static void claimSilentOne(final Activity act, final Acct acct,
                                       final Done done) {
        try {
            final android.widget.FrameLayout decor =
                    (android.widget.FrameLayout) act.getWindow().getDecorView();
            final WebView web = new WebView(act);
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            // 让 CSS px = dp：滑块坐标按 dp 算，不设宽视口（默认 980px）会全错位
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            s.setUserAgentString(UA);
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
            float density = act.getResources().getDisplayMetrics().density;
            android.widget.FrameLayout.LayoutParams lp =
                    new android.widget.FrameLayout.LayoutParams(
                            (int) (380 * density), (int) (120 * density));
            web.setLayoutParams(lp);
            web.setAlpha(0.01f);
            // 静默层不抢触摸：左上角那块照常能点
            web.setOnTouchListener((v, e) -> false);
            decor.addView(web);
            final Handler handler = new Handler(Looper.getMainLooper());
            final boolean[] finished = {false};
            final int[] gen = {0};
            Runnable cleanup = () -> {
                try {
                    decor.removeView(web);
                    web.stopLoading();
                    web.destroy();
                } catch (Exception ignored) {
                }
            };
            web.addJavascriptInterface(new Object() {
                @JavascriptInterface
                public void result(final String stage, final int code,
                                   final String body) {
                    handler.post(() -> {
                        if (finished[0]) {
                            return;
                        }
                        if ("ready".equals(stage)) {
                            armCaptcha(handler, web, true, gen);
                        } else if ("claim".equals(stage) || "already".equals(stage)) {
                            finished[0] = true;
                            boolean ok = "already".equals(stage) || claimOk(code, body);
                            logOutcome(act, acct, stage, bodyCode(body), ok, body);
                            cleanup.run();
                            if (done != null) {
                                done.onDone(ok, body);
                            }
                        } else {
                            // nocap / prepareErr / claimErr / err / sdkErr / timeout
                            finished[0] = true;
                            logOutcome(act, acct, stage, bodyCode(body), false, body);
                            cleanup.run();
                            if (done != null) {
                                done.onDone(false, stage
                                        + (code > 0 ? " " + code : "")
                                        + (body == null || body.isEmpty()
                                        ? "" : " " + body));
                            }
                        }
                    });
                }
            }, "MagpieXhx");
            web.setWebChromeClient(new WebChromeClient());
            web.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    if (url == null || !url.contains("xiaohuanxiong.com")) {
                        return;
                    }
                    handler.postDelayed(() -> {
                        try {
                            web.evaluateJavascript(script(acct.token), null);
                        } catch (Exception ignored) {
                        }
                    }, 1200);
                }
            });
            // 兜底清理，别让隐藏 WebView 常驻
            handler.postDelayed(() -> {
                if (!finished[0]) {
                    finished[0] = true;
                    cleanup.run();
                    if (done != null) {
                        done.onDone(false, "timeout");
                    }
                }
            }, 60000);
            web.loadUrl(POINTS_URL);
        } catch (Exception e) {
            if (done != null) {
                done.onDone(false, String.valueOf(e.getMessage()));
            }
        }
    }

    /** 就绪后按签屿的节奏点按钮 + 拖滑块；gen 变了（换账号）旧的回调作废。 */
    private static void armCaptcha(Handler handler, WebView web, boolean focusFirst,
                                   final int[] gen) {
        final int g = gen[0];
        for (long d : new long[]{1800, 6500, 13000}) {
            handler.postDelayed(() -> {
                if (gen[0] == g) {
                    tapCaptcha(web, focusFirst);
                }
            }, d);
        }
        for (int i = 0; i < 6; i++) {
            handler.postDelayed(() -> {
                if (gen[0] == g) {
                    dragIfSlider(web);
                }
            }, 2500 + i * 2500L);
        }
        // 原生触摸再点几次按钮：按键有时到不了页面（隐藏 WebView 没拿到焦点时）
        for (long d : new long[]{2400, 7000, 13500}) {
            handler.postDelayed(() -> {
                if (gen[0] == g) {
                    tapButtonByTouch(web);
                }
            }, d);
        }
    }

    /** 按按钮在页面里的位置发一次原生触摸点击（JS click 会被阿里云 SDK 当合成事件丢掉）。 */
    private static void tapButtonByTouch(WebView web) {
        try {
            web.evaluateJavascript(
                    "(function(){var b=document.getElementById('sendCodeButton');"
                    + "if(!b)return '';var r=b.getBoundingClientRect();"
                    + "if(!r||!r.width||!r.height)return '';"
                    + "return [r.left,r.top,r.width,r.height,window.innerWidth].join('|');})()",
                    v -> {
                        if (v == null) {
                            return;
                        }
                        String[] parts = v.replace("\"", "").split("\\|");
                        if (parts.length < 5) {
                            return;
                        }
                        try {
                            float l = Float.parseFloat(parts[0]);
                            float t = Float.parseFloat(parts[1]);
                            float w = Float.parseFloat(parts[2]);
                            float h = Float.parseFloat(parts[3]);
                            float iw = Float.parseFloat(parts[4]);
                            if (w <= 0 || h <= 0 || iw <= 0) {
                                return;
                            }
                            int[] loc = new int[2];
                            web.getLocationOnScreen(loc);
                            float scale = web.getWidth() / iw;
                            if (scale <= 0) {
                                return;
                            }
                            float x = loc[0] + (l + w / 2f) * scale;
                            float y = loc[1] + (t + h / 2f) * scale;
                            long now = SystemClock.uptimeMillis();
                            web.dispatchTouchEvent(MotionEvent.obtain(now, now,
                                    MotionEvent.ACTION_DOWN, x, y, 0));
                            web.dispatchTouchEvent(MotionEvent.obtain(now, now + 60,
                                    MotionEvent.ACTION_UP, x, y, 0));
                        } catch (Exception ignored) {
                        }
                    });
        } catch (Exception ignored) {
        }
    }

    /** 原生按键点「验证」按钮：JS 合成 click 会被阿里云 SDK 丢弃，必须走 native 事件。 */
    private static void tapCaptcha(WebView web, boolean focusFirst) {
        try {
            if (focusFirst) {
                web.setFocusable(true);
                web.setFocusableInTouchMode(true);
                web.requestFocus();
            }
            long t = SystemClock.uptimeMillis();
            web.dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_DPAD_CENTER, 0));
            web.dispatchKeyEvent(new KeyEvent(t + 60, t + 60, KeyEvent.ACTION_UP,
                    KeyEvent.KEYCODE_DPAD_CENTER, 0));
            web.dispatchKeyEvent(new KeyEvent(t + 120, t + 120, KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_ENTER, 0));
            web.dispatchKeyEvent(new KeyEvent(t + 180, t + 180, KeyEvent.ACTION_UP,
                    KeyEvent.KEYCODE_ENTER, 0));
        } catch (Exception ignored) {
        }
    }

    /** 响应体里的业务 code（没有返回 -1）。 */
    private static int bodyCode(String body) {
        try {
            return new org.json.JSONObject(body).optInt("code", -1);
        } catch (Exception e) {
            return -1;
        }
    }

    /** 领取成功响应里的到账积分，拿不到返回 0（不编数）。 */
    private static double claimedCredit(String body) {
        try {
            org.json.JSONObject j = new org.json.JSONObject(body);
            double g = creditIn(j);
            if (g > 0) {
                return g;
            }
            org.json.JSONObject d = j.optJSONObject("data");
            if (d != null) {
                g = creditIn(d);
                if (g > 0) {
                    return g;
                }
                // 再往里一层（data.result / data.claim 之类）
                java.util.Iterator<String> it = d.keys();
                while (it.hasNext()) {
                    org.json.JSONObject inner = d.optJSONObject(it.next());
                    if (inner != null) {
                        g = creditIn(inner);
                        if (g > 0) {
                            return g;
                        }
                    }
                }
            }
            return Checkins.creditOf(j);
        } catch (Exception ignored) {
        }
        return 0;
    }

    private static double creditIn(org.json.JSONObject o) {
        for (String k : new String[]{"granted_points", "grantedPoints",
                "points", "credit", "reward_points", "reward",
                "amount", "daily_points", "claim_points"}) {
            double g = o.optDouble(k, Double.NaN);
            if (!Double.isNaN(g) && g > 0) {
                return g;
            }
        }
        return 0;
    }

    /**
     * 领完一个账号记一条账号级日志：
     * 「商汤小浣熊 · 重命名账号名 · 签到成功，+N 积分」。
     * 账号名先按 plugin-auth 键/手机号去缓存 quotas 对核心 alias，
     * 对不上才退回手机号；去重按账号键，之后 quotas 同步不重复记。
     */
    private static void logOutcome(Activity act, Acct acct, String stage,
                                   int bodyCode, boolean ok, String body) {
        String identity = acct.key == null || acct.key.isEmpty()
                ? acct.name : acct.key;
        String provName = "商汤小浣熊";
        String who = acct.name;
        org.json.JSONObject row = Checkins.cachedQuotaRow(act, "raccoon",
                identity, acct.name);
        if (row != null) {
            provName = Checkins.displayProvider(row);
            who = Checkins.displayAccount(row);
            // 全部名字变体登记后统一 canonical，与 logQuotas
            // 同一去重身份，同一成功不记两条
            java.util.List<String> vars =
                    Checkins.quotaVariants(row);
            vars.addAll(acct.variants);
            identity = AccountRename.harvestNames(act, "raccoon",
                    Checkins.identityOf(
                            NativeData.str(row, "checkinKey", ""),
                            NativeData.str(row, "user", "")),
                    vars, true);
        } else {
            identity = AccountRename.harvestNames(act, "raccoon",
                    identity, acct.variants,
                    acct.key != null && !acct.key.isEmpty());
            String local = AccountRename.localNameAny(
                    new String[]{"raccoon", "xiaohuanxiong", "sensenova"},
                    new String[]{acct.name, identity});
            if (local != null) {
                who = local;
            }
        }
        double credit = claimedCredit(body);
        if (credit <= 0) {
            // 已领过（1000204）或响应没带积分字段时，沿用本地今天已知到账数，
            // 绝不把已经记下的 +N 退成 0 分的「已签到」。
            credit = SignCenter.knownTodayCredit(act, "plugin:raccoon",
                    identity, who);
        }
        if ("already".equals(stage) || bodyCode == 1000204) {
            SignCenter.account(act, "plugin:raccoon", provName, identity,
                    who, credit > 0 ? "claimed" : "done", credit,
                    "", 0, "积分");
            return;
        }
        if (ok) {
            SignCenter.account(act, "plugin:raccoon", provName, identity,
                    who, "claimed", credit, "", 0, "积分");
            return;
        }
        String why = (stage == null ? "" : stage)
                + (body == null || body.isEmpty() ? "" : " " + brief(body));
        SignCenter.account(act, "plugin:raccoon", provName, identity,
                who, "failed", 0, why);
    }

    /**
     * 每日积分领取响应是否成功：code==0 已领到，1000204 是当天已领过。
     *
     * <p>先看响应体里的业务 code（这个接口业务错误常带非 2xx 的 HTTP 状态，
     * 比如 1000204 的 HTTP 可能是 4xx；只看 HTTP 会把「今天已经领过」误判失败）。
     */
    static boolean claimOk(int code, String body) {
        try {
            org.json.JSONObject j = new org.json.JSONObject(body);
            int c = j.optInt("code", Integer.MIN_VALUE);
            if (c == 0 || c == 1000204) {
                return true;
            }
            if (c != Integer.MIN_VALUE) {
                return false;
            }
        } catch (Exception ignored) {
        }
        return code >= 200 && code < 300;
    }

    /** 只在滑块真的出现时才拖，避免摸到页面别的元素。 */
    private static void dragIfSlider(WebView web) {
        try {
            web.evaluateJavascript(
                    "(function(){var s=document.getElementById("
                    + "'aliyunCaptcha-sliding-slider');"
                    + "return !!(s&&s.offsetWidth>0&&s.offsetHeight>0);})()",
                    v -> {
                        if ("true".equals(v)) {
                            drag(web);
                        }
                    });
        } catch (Exception ignored) {
        }
    }

    /** 程序模拟滑动：滑块在页面左上角 360x40 区域，从左拖到右。 */
    private static void drag(WebView web) {
        try {
            int[] loc = new int[2];
            web.getLocationOnScreen(loc);
            float density = web.getResources().getDisplayMetrics().density;
            float y = loc[1] + 20 * density;
            float x0 = loc[0] + 24 * density;
            float x1 = loc[0] + 336 * density;
            long t = SystemClock.uptimeMillis();
            web.dispatchTouchEvent(MotionEvent.obtain(t, t,
                    MotionEvent.ACTION_DOWN, x0, y, 0));
            int steps = 24;
            for (int i = 1; i <= steps; i++) {
                float x = x0 + (x1 - x0) * i / steps;
                // 带一点纵向抖动，更像真人滑动
                float yy = y + (float) Math.sin(i * 0.7) * 2 * density;
                web.dispatchTouchEvent(MotionEvent.obtain(t, t + i * 28L,
                        MotionEvent.ACTION_MOVE, x, yy, 0));
            }
            web.dispatchTouchEvent(MotionEvent.obtain(t, t + steps * 28L + 60,
                    MotionEvent.ACTION_UP, x1, y, 0));
        } catch (Exception ignored) {
        }
    }
}
