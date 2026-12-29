package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 小浣熊每日积分自动领取（签屿同款机制，壳内实现）。
 *
 * <p>官网领积分要过阿里云滑块，纯接口过不了。做法：壳内 WebView 打开
 * 小浣熊积分页（登录态在 WebView Cookie 里，首次需手动登录一次），注入
 * 脚本调 daily-claim/prepare 拿 claim_token，把滑块组件嵌进页面，
 * 然后程序模拟滑动过验证，脚本再调 daily-claim 领积分，结果回传壳子。
 * 打开签到站时可依次自动领取，不需要手动滑。
 */
final class XhxClaim {

    private XhxClaim() {
    }

    interface Done {
        void onDone(boolean ok, String message);
    }

    private static final String POINTS_URL = "https://xiaohuanxiong.com/work/points";

    // 注入脚本：prepare -> 嵌滑块 -> 验证回调里 claim，结果经桥回传。
    private static final String SCRIPT =
            "(function(){try{"
            + "var H={'Content-Type':'application/json'};"
            + "function r2(stage,code,body){try{MagpieXhx.result(stage,code,String(body||''));}catch(e){}}"
            + "fetch('https://xiaohuanxiong.com/api/web/points/v2/daily-claim/prepare',"
            + "{method:'POST',headers:H,body:'{}',credentials:'include'})"
            + ".then(function(r){return r.text().then(function(t){"
            + "var j=null;try{j=JSON.parse(t);}catch(e){}"
            + "var ct=j&&j.data&&j.data.claim_token;"
            + "if(!ct){r2('nocap',r.status,t.slice(0,200));return;}"
            + "start(ct);});})"
            + ".catch(function(e){r2('prepareErr',0,String(e));});"
            + "function start(ct){"
            + "var d=document.createElement('div');d.id='captcha-element';"
            + "d.style.cssText='position:fixed;left:0;top:0;width:360px;height:40px;"
            + "z-index:2147483000;background:#fff;';"
            + "document.body.appendChild(d);"
            + "var b=document.createElement('button');b.id='sendCodeButton';"
            + "b.style.cssText='position:fixed;left:0;top:60px;z-index:2147483000;';"
            + "b.textContent='v';document.body.appendChild(b);"
            + "function claim(param){if(window._pd)return;window._pd=true;"
            + "fetch('https://xiaohuanxiong.com/api/web/points/v2/daily-claim',"
            + "{method:'POST',headers:H,body:JSON.stringify("
            + "{claim_token:ct,captcha_param:param}),credentials:'include'})"
            + ".then(function(r){return r.text().then(function(t){"
            + "r2('claim',r.status,t.slice(0,300));});})"
            + ".catch(function(e){r2('claimErr',0,String(e));});}"
            + "function run(){window.initAliyunCaptcha({SceneId:'1pkmy0x3',"
            + "prefix:'hk1r5l',mode:'embed',element:'#captcha-element',"
            + "button:'#sendCodeButton',language:'cn',"
            + "slideStyle:{width:360,height:40},"
            + "getInstance:function(){return null;},"
            + "onBizResultCallback:function(){return null;},"
            + "captchaVerifyCallback:function(param){try{claim(param);}catch(e){}"
            + "return {captchaResult:true,bizResult:true};}});"
            + "setTimeout(function(){try{b.tabIndex=0;b.focus();b.click();}catch(e){}},400);"
            + "r2('ready',0,'');}"
            + "if(window.initAliyunCaptcha){run();}else{"
            + "var s=document.createElement('script');"
            + "s.src='https://o.alicdn.com/captcha-frontend/aliyunCaptcha/AliyunCaptcha.js';"
            + "s.onload=run;s.onerror=function(){r2('sdkErr',0,'loadfail');};"
            + "document.head.appendChild(s);}"
            + "setTimeout(function(){r2('timeout',0,'');},45000);"
            + "}"
            + "}catch(e){try{MagpieXhx.result('err',0,String(e));}catch(_){}}})();";

    static void claim(final Activity act, final Ui ui, final Done done) {
        final Dialog dlg = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.pageBg());
        int statusH = MainActivity.barHeightOf(act, "status_bar_height");
        root.setPadding(ui.dp(14), ui.dp(10) + statusH, ui.dp(14), ui.dp(14));

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(ui.text("小浣熊自动领取", 16, M3.ON_SURFACE, true),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = ui.text("关闭", 12.5f, M3.ON_SURFACE_VARIANT, true);
        close.setPadding(ui.dp(10), ui.dp(6), ui.dp(2), ui.dp(6));
        close.setOnClickListener(v -> dlg.dismiss());
        head.addView(close);
        root.addView(head);
        final TextView status = ui.text("正在打开积分页…", 12,
                M3.ON_SURFACE_VARIANT, false);
        status.setPadding(0, ui.dp(4), 0, ui.dp(8));
        root.addView(status);

        final WebView web = new WebView(act);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Handler handler = new Handler(Looper.getMainLooper());
        final boolean[] finished = {false};
        final Runnable[] dragRef = new Runnable[1];

        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void result(final String stage, final int code, final String body) {
                handler.post(() -> {
                    if (finished[0]) {
                        return;
                    }
                    switch (stage) {
                        case "ready":
                            status.setText("滑块已就绪，自动滑动中…");
                            // 等滑块渲染后模拟滑动，多试几轮
                            for (int i = 0; i < 6; i++) {
                                handler.postDelayed(() -> drag(web), 800 + i * 2500L);
                            }
                            break;
                        case "claim": {
                            finished[0] = true;
                            boolean ok = code >= 200 && code < 300
                                    && !body.contains("\"code\":-")
                                    && !body.toLowerCase().contains("fail");
                            status.setText(ok ? "领取完成" : "领取结果：" + body);
                            Toast.makeText(act, ok ? "小浣熊积分已领取"
                                    : "小浣熊领取未成功", Toast.LENGTH_LONG).show();
                            if (done != null) {
                                done.onDone(ok, body);
                            }
                            handler.postDelayed(dlg::dismiss, ok ? 800 : 4000);
                            break;
                        }
                        case "nocap":
                            finished[0] = true;
                            status.setText("没拿到领取令牌，可能未登录或今日已领。"
                                    + "请在下方页面登录后重试。");
                            if (done != null) {
                                done.onDone(false, body);
                            }
                            break;
                        case "timeout":
                            finished[0] = true;
                            status.setText("自动领取超时，可在下方页面手动滑一次。");
                            if (done != null) {
                                done.onDone(false, "timeout");
                            }
                            break;
                        default:
                            status.setText("领取出错（" + stage + "），可在下方手动操作。");
                            break;
                    }
                });
            }
        }, "MagpieXhx");

        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                status.setText("页面已打开，准备领取…");
                handler.postDelayed(() -> {
                    try {
                        web.evaluateJavascript(SCRIPT, null);
                    } catch (Exception ignored) {
                    }
                }, 1200);
            }
        });
        dlg.setOnDismissListener(d -> {
            try {
                web.stopLoading();
                web.destroy();
            } catch (Exception ignored) {
            }
        });
        dlg.setContentView(root);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
        }
        dlg.show();
        web.loadUrl(POINTS_URL);
    }

    /**
     * 静默领取：隐藏 WebView 挂在当前页上自动跑，不弹窗。
     * 首次未登录时会失败并回调 false，需进签到站手动登录一次。
     */
    static void claimSilent(final Activity act, final Done done) {
        try {
            final android.widget.FrameLayout decor =
                    (android.widget.FrameLayout) act.getWindow().getDecorView();
            final WebView web = new WebView(act);
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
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
                            for (int i = 0; i < 6; i++) {
                                handler.postDelayed(() -> drag(web),
                                        800 + i * 2500L);
                            }
                        } else if ("claim".equals(stage)) {
                            finished[0] = true;
                            boolean ok = code >= 200 && code < 300
                                    && !body.contains("\"code\":-")
                                    && !body.toLowerCase().contains("fail");
                            cleanup.run();
                            if (done != null) {
                                done.onDone(ok, body);
                            }
                        } else if ("nocap".equals(stage)
                                || "timeout".equals(stage)) {
                            finished[0] = true;
                            cleanup.run();
                            if (done != null) {
                                done.onDone(false, stage);
                            }
                        }
                    });
                }
            }, "MagpieXhx");
            web.setWebChromeClient(new WebChromeClient());
            web.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    handler.postDelayed(() -> {
                        try {
                            web.evaluateJavascript(SCRIPT, null);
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
