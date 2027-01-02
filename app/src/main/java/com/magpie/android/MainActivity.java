package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.util.Log;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebChromeClient.FileChooserParams;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.PopupMenu;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * magpie's window on a phone: a WebView pointed at the Web UI the gateway
 * process serves on its own loopback port, with the page's API, the model
 * picker and the agent keys all behind it.

 * Nothing in here knows anything about magpie's internals — the Activity
 * only polls a TCP port and loads an URL, so a newer magpie needs no change
 * to the wrapper.
 */
public class MainActivity extends Activity implements MenuSheet.Host {

    private static final String TAG = "MagpieActivity";

    /** 打开时直接落到哪一页（"plugins" / "providers" / "usage" …）。 */
    static final String EXTRA_VIEW = "view";

    /** 落到资源库后继续点「MCP 服务器」→「发现」（MCP 管理页添加按钮）。 */
    static final String EXTRA_LIBRARY_DISCOVER = "library_discover";
    /** 从网页界面退出/切走时的时间戳：原生首页据此判断「从网页返回」要强刷。 */
    public static volatile long webReturnAt = 0;
    private static final int REQ_SETTINGS = 1;
    private static final int REQ_FILE = 2;
    private static final int REQ_UPDATE = 3;
    /** 导入本地插件：SAF 选文件夹。 */
    /** 自动查更新的间隔：一天问一次就够了，别每次开 App 都跑流量。 */
    private static final long AUTO_CHECK_EVERY = 24L * 60 * 60 * 1000;

    private WebView web;
    /** 当前页面是否内部页（magpie 网页），用于 JS 桥只对内部页开放。 */
    private volatile boolean lastInternal = false;
    private View overlay;
    private TextView statusTitle;
    private TextView statusBody;
    private Button retry;
    private Button showLog;
    private Button statusSettings;
    private ScrollView overlayScroll;

    // 顶栏卡片
    private View webCard;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Set<String> internalHosts = new HashSet<>();

    private volatile boolean loaded;
    private volatile boolean polling;
    private volatile ValueCallback<Uri[]> fileCallback;
    /** 文件选择器是否已经在前台：防止同时弹出两个 chooser 抢同一个回调。 */
    private volatile boolean fileChooserActive;

    /** 重建 WebView 期间挡住重复回调，别一次死两个进程建出三个页面。 */
    private volatile boolean webRebuilding;
    /** 上次看到的 MagpieApi 自愈时间戳：变了就重载 WebView。 */
    private long lastSeenHealAt;
    /** 已为「登录页」自动重载过几次；最多两次，避免死循环。 */
    private int signInRetries;
    /** 手势返回正在问网页有没有弹窗：答复回来前挡住连划，别重复关层或误退。 */
    private boolean backAsking;
    /** 每次询问的序号：超时作废后，迟到的答复不再算数。 */
    private int backAskSeq;
    /** Activity 不可见后，按设置延迟释放 WebView；不碰 GatewayService。 */
    private boolean appInBackground;
    private boolean webReleased;
    private final Runnable releaseWebTask = this::releaseWebForBackground;

    // ------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DiagServer.currentActivity = this; // 供诊断端口 /views 抓视图树
        Prefs.webKey(this);
        setContentView(R.layout.activity_main);
        // 按设置决定是否从系统「最近任务」隐藏（防手滑划掉）
        NativeHome.applyHideFromRecents(this, Prefs.hideFromRecents(this));

        web = findViewById(R.id.web);
        overlay = findViewById(R.id.overlay);
        overlayScroll = findViewById(R.id.overlay);
        statusTitle = findViewById(R.id.status_title);
        statusBody = findViewById(R.id.status_body);
        retry = findViewById(R.id.status_retry);
        showLog = findViewById(R.id.status_show_log);
        statusSettings = findViewById(R.id.status_settings);
        webCard = findViewById(R.id.web_card);

        statusBody.setMovementMethod(new ScrollingMovementMethod());

        setupImmersive();
        applyTheme();

        setupWebView(savedInstanceState);

        retry.setOnClickListener(v -> startGatewayAndWait());
        showLog.setOnClickListener(v -> showLog());
        statusSettings.setOnClickListener(v -> openSettings());

        startGatewayAndWait();
        // 更新检查、后台保活引导、Marvis / 插件导入等壳侧动作都在原生主界面做
    }

    // ------------------------------------------------------------------
    // 沉浸：状态栏/导航栏透明，内容铺到屏幕边
    // ------------------------------------------------------------------

    private void setupImmersive() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        applySystemBars(M3.current(this)[M3.SURFACE]);

        // 没有壳顶栏了：WebView 直接让出状态栏，底部让出导航条。
        //
        // 这里必须用 WindowInsets 的真实值，不能用反射来的 status_bar_height /
        // navigation_bar_height：那些资源值是「三键导航」的固定高度（48dp = 132px），
        // 手势导航下系统条实际只有 16dp（44px），按 48dp 留就会在底栏下面多出
        // 约 32dp 的空白（用户实测「底栏和导航条离太远」）。
        // insets 由系统按当前导航方式给出，旋转/分屏/切三键也会自动更新。
        installInsetsPadding();
    }

    /** 用真实 WindowInsets 给 WebView 区域和错误页留系统栏空间。 */
    private void installInsetsPadding() {
        final View target = webCard;
        if (target == null) {
            int sb = barHeight("status_bar_height");
            int nav = barHeight("navigation_bar_height");
            overlay.setPadding(0, sb, 0, nav);
            return;
        }
        // 先按老办法铺一次兜底：万一 listener 因为窗口还没 attach 而不触发，
        // 界面至少是正确的（只是底部可能多留一点），不会压到系统条下面。
        int sbf = barHeight("status_bar_height");
        int navf = barHeight("navigation_bar_height");
        target.setPadding(0, webHandlesSafeArea ? 0 : sbf, 0, webHandlesSafeArea ? 0 : navf);
        if (overlay != null) {
            overlay.setPadding(0, sbf, 0, navf);
        }
        target.setOnApplyWindowInsetsListener((v, ins) -> {
            applyBarInsets(ins);
            return ins;
        });
        target.requestApplyInsets();
        // listener 在「窗口还没 attach」时不会回调，这里主动读一次；
        // onResume 还会再读，覆盖旋转/分屏/切导航方式的情况。
        applyInsetsNow();
    }

    /** 主动从当前窗口读一次 insets（不依赖 listener 是否触发）。 */
    private void applyInsetsNow() {
        if (webCard == null) {
            return;
        }
        try {
            android.view.WindowInsets ins =
                    getWindow().getDecorView().getRootWindowInsets();
            if (ins != null) {
                applyBarInsets(ins);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 按「WindowInsets − 网页 env」算出真正该由壳补的留白。 */
    private void applyBarInsets(android.view.WindowInsets ins) {
        if (webCard == null) {
            return;
        }
        int[] r = systemBarInsets(ins);
        // 极少数 ROM 会给 0：退回反射值，宁可多留也不要压在系统条下面。
        if (r[0] <= 0) {
            r[0] = barHeight("status_bar_height");
        }
        if (r[3] <= 0) {
            r[3] = barHeight("navigation_bar_height");
        }
        int top = r[0];
        int bottom = r[3];
        // 减去网页已经用 env() 留掉的那部分，保证「网页 + 壳」加起来只有一份。
        if (envTopCss >= 0) {
            top = Math.max(0, r[0] - Math.round(envTopCss * density()));
        }
        if (envBottomCss >= 0) {
            bottom = Math.max(0, r[3] - Math.round(envBottomCss * density()));
        }
        android.util.Log.i("MagpieInsets",
                "insets t=" + r[0] + " b=" + r[3] + " | env t=" + envTopCss + " b=" + envBottomCss
                        + " | pad t=" + top + " b=" + bottom);
        // 网页自己用 env() 处理安全区时（PR #4 协议），壳不再叠加 padding，
        // 否则就是「网页留一份 + 壳留一份」的双份留白。
        if (webHandlesSafeArea) {
            webCard.setPadding(0, 0, 0, 0);
        } else {
            webCard.setPadding(r[1], top, r[2], bottom);
        }
        if (overlay != null) {
            overlay.setPadding(r[1], r[0], r[2], r[3]);   // 错误页不认 env，用全额
        }
    }

    /**
     * 系统栏真实占位（px）：{top, left, right, bottom}。
     *
     * <p>只用 systemBars / stable inset，**不含输入法**——键盘弹出交给
     * adjustResize 缩窗口，这里再算一次 IME 高度就会双份。
     */
    private static int[] systemBarInsets(android.view.WindowInsets ins) {
        if (ins == null) {
            return new int[]{0, 0, 0, 0};
        }
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets i = ins.getInsets(
                    android.view.WindowInsets.Type.systemBars());
            return new int[]{i.top, i.left, i.right, i.bottom};
        }
        return new int[]{ins.getStableInsetTop(), ins.getStableInsetLeft(),
                ins.getStableInsetRight(), ins.getStableInsetBottom()};
    }

    /** 系统栏高度（给别的界面复用，避免各自反射一遍）。 */
    static int barHeightOf(android.content.Context ctx, String name) {
        int id = ctx.getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? ctx.getResources().getDimensionPixelSize(id)
                : Math.round(24 * ctx.getResources().getDisplayMetrics().density);
    }

    private int barHeight(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    // ------------------------------------------------------------------
    // 外观：莫奈取色 / 自定义背景色
    // ------------------------------------------------------------------

    static int mix(int a, int b, float t) {
        int ar = (a >> 16) & 0xff, ag = (a >> 8) & 0xff, ab = a & 0xff;
        int br = (b >> 16) & 0xff, bg2 = (b >> 8) & 0xff, bb = b & 0xff;
        int r = Math.round(ar + (br - ar) * t);
        int g = Math.round(ag + (bg2 - ag) * t);
        int bl = Math.round(ab + (bb - ab) * t);
        return Color.rgb(r, g, bl);
    }

    static boolean darkColor(int c) {
        double lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0;
        return lum < 0.5;
    }

    /** 一块 M3 圆角底。 */
    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    /** v3 主操作：PRIMARY → TERTIARY 渐变（和菜单主卡同一条渐变）。 */
    private void gradientButton(Button b, int[] s, Ui ui) {
        b.setBackground(Dlg.primaryGradient(ui, 20));
        b.setTextColor(s[M3.ON_SURFACE]);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setPadding(dp(24), dp(12), dp(24), dp(12));
    }

    /** v3 次操作：白底幽灵按钮（Dlg 里次按钮同款：白卡底 + 深字）。 */
    private void ghostButton(Button b, int[] s, Ui ui) {
        b.setBackground(ui.card(14));
        b.setTextColor(s[M3.ON_SURFACE]);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setPadding(dp(24), dp(12), dp(24), dp(12));
    }

    /**
     * 只给错误页上色：整个界面就是一个 WebView，magpie 自己的配色由它决定，
     * 壳不越权改。
     */
    private void applyTheme() {
        int[] s = M3.current(this);
        int surface = s[M3.SURFACE];

        // 网页已经报过主题色时用它：onResume 重跑 applyTheme 不会把状态栏跳回壳底色。
        int page = webThemeColor != 0 ? webThemeColor : surface;
        findViewById(R.id.root).setBackgroundColor(page);
        if (webCard != null) {
            webCard.setBackgroundColor(page);
        }
        overlay.setBackgroundColor(surface);   // 错误页始终用壳底色

        applySystemBars(page);

        statusTitle.setTextColor(s[M3.ON_SURFACE]);
        statusBody.setTextColor(s[M3.ON_SURFACE_VARIANT]);
        Ui ui = new Ui(this);
        gradientButton(retry, s, ui);
        ghostButton(showLog, s, ui);
        ghostButton(statusSettings, s, ui);
    }

    /** 网页最近一次上报的 --bg；0 = 还没报过（用壳主题色兜底）。 */
    private int webThemeColor = 0;

    /**
     * 网页自己用 env(safe-area-inset-*) 留了多少（CSS px，-1 = 还没报）。
     *
     * <p>这个值必须减掉：magpie 的 app.css 里
     * {@code body.web:not(.panel){--tabbar:calc(50.5px + env(safe-area-inset-bottom))}}、
     * {@code .top{padding-top:calc(6px + env(safe-area-inset-top))}}，
     * 网页已经在算系统条了。壳再按 WindowInsets 全额补一遍就是双份——
     * 用户看到的「底栏离导航条太远」正是这么来的。
     */
    private float envTopCss = -1f;
    /** 网页是否自己处理安全区（true = 壳不再补 padding，避免双份留白）。 */
    private volatile boolean webHandlesSafeArea = true;
    private float envBottomCss = -1f;

    /**
     * 网页主题色变化：同步 WebView 背后的底色 + 状态栏/导航栏图标明暗。
     *
     * <p>为什么读的是 CSS 变量 {@code --bg} 而不是 {@code getComputedStyle(body).backgroundColor}：
     * magpie 的 app.css 从不给 body 画背景（只有 body.panel 才画），body 的 computed
     * background 是 {@code rgba(0,0,0,0)}。按颜色解析会得到纯黑，把壳和状态栏全涂黑
     * ——PR #4 就栽在这里。
     */
    private void applyWebThemeColor(String cssColor) {
        int color = parseCssColor(cssColor);
        if (color == 0) {
            return;   // 透明/解析失败：保持现状，绝不拿黑顶上去
        }
        webThemeColor = color;
        findViewById(R.id.root).setBackgroundColor(color);
        if (webCard != null) {
            webCard.setBackgroundColor(color);
        }
        applySystemBars(color);
    }

    /**
     * 解析 #rgb / #rrggbb / #rrggbbaa / rgb() / rgba()；无法解析或 alpha≈0 返回 0。
     *
     * <p>alpha 这一条是刻意加的：透明色当成颜色用会把界面涂黑。
     */
    private static int parseCssColor(String s) {
        if (s == null) {
            return 0;
        }
        s = s.trim();
        if (s.isEmpty()) {
            return 0;
        }
        try {
            if (s.startsWith("#")) {
                String h = s.substring(1);
                if (h.length() == 3) {
                    h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1)
                            + h.charAt(2) + h.charAt(2);
                }
                if (h.length() == 8) {
                    int a = Integer.parseInt(h.substring(6, 8), 16);
                    if (a <= 2) {
                        return 0;
                    }
                    h = h.substring(0, 6);
                }
                return h.length() == 6
                        ? Color.rgb(Integer.parseInt(h.substring(0, 2), 16),
                                    Integer.parseInt(h.substring(2, 4), 16),
                                    Integer.parseInt(h.substring(4, 6), 16)) : 0;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)"
                            + "(?:\\s*,\\s*([0-9.]+))?")
                    .matcher(s);
            if (m.find()) {
                String a = m.group(4);
                if (a != null && Double.parseDouble(a) <= 0.01) {
                    return 0;
                }
                return Color.rgb(Integer.parseInt(m.group(1)),
                                 Integer.parseInt(m.group(2)),
                                 Integer.parseInt(m.group(3)));
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    private static String hex(int c) {
        return String.format("#%06X", 0xFFFFFF & c);
    }




    /** 状态栏/导航栏透明，图标颜色按背景深浅翻。 */
    private void applySystemBars(int pageColor) {
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        boolean light = !darkColor(pageColor);
        if (light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }


    /**
     * 认出 magpie 的 Sign in 页并自愈。
     *
     * <p>为什么要这一步：magpie 在部分内核上不采纳 {@code MAGPIE_WEB_KEY}，自己另生成
     * 一个 key。界面这边如果先用旧 key 把页面加载了，就会落到登录页；而 key 对齐之后
     * 没有任何东西叫 WebView 重载 —— 用户不切后台就永远停在登录框。
     *
     * <p>识别依据（实测）：正常页 {@code body.class} 含 {@code web}
     * （{@code window web masked}）；登录页的 body 没有 class，且有
     * {@code input[type=password]}、正文含 "Sign in"。
     *
     * <p>页面是 JS 渲染的，{@code onPageFinished} 时可能还没画完，所以隔几个时间点
     * 各查一次（0 / 400 / 1200 / 2400ms），任一次命中就处理。
     */
    private void detectSignInPage(final WebView view) {
        if (view == null) {
            return;
        }
        for (long delay : new long[]{0L, 400L, 1200L, 2400L}) {
            ui.postDelayed(() -> {
                if (view != web || appInBackground) {
                    return;
                }
                try {
                    view.evaluateJavascript(
                            "(function(){try{"
                                    + "var b=document.body;if(!b)return 'no';"
                                    + "var cls=(b.className||'')+'';"
                                    + "if(cls.indexOf('web')>=0)return 'ok';"
                                    + "var p=document.querySelector('input[type=password]');"
                                    + "var t=(b.innerText||'').slice(0,400);"
                                    + "if(p||t.indexOf('Sign in')>=0)return 'signin';"
                                    + "return 'unknown';"
                                    + "}catch(e){return 'err';}})()",
                            value -> {
                                if (value == null) {
                                    return;
                                }
                                if (value.contains("signin")) {
                                    recoverFromSignIn();
                                } else if (value.contains("ok")) {
                                    // 正常页：把重载计数清掉，下次真出问题还能自愈
                                    signInRetries = 0;
                                }
                            });
                } catch (Throwable ignored) {
                }
            }, delay);
        }
    }

    /**
     * 确认落在登录页：先把 key 从日志对齐，再用新 key 重载；最多两次。
     *
     * <p>不直接改 URL 里的 k：{@link #loadPage()} 会按当前 Prefs 里的 key 重新拼地址，
     * 所以对齐后 reload 就够了。
     */
    private void recoverFromSignIn() {
        if (signInRetries >= 2) {
            Log.i(TAG, "登录页自愈已尝试两次，不再重载");
            return;
        }
        signInRetries++;
        boolean changed = false;
        try {
            changed = GatewayService.resyncKeyFromLog(this);
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "识别到登录页，从日志对齐 key：" + (changed ? "有变化" : "无变化")
                + "，第 " + signInRetries + " 次重载");
        if (!changed && signInRetries >= 2) {
            return;   // key 本来一致、重载也没用，别再刷
        }
        ui.postDelayed(() -> {
            try {
                if (web != null) {
                    loadPage();
                }
            } catch (Throwable ignored) {
            }
        }, 300);
    }

    @Override
    protected void onResume() {
        super.onResume();
        appInBackground = false;
        ui.removeCallbacks(pauseWebTask);
        if (web != null) {
            try {
                web.onResume();
            } catch (Exception ignored) {
            }
        }
        DiagServer.currentActivity = this; // 回前台重新登记（WebView 页也能看）
        ui.removeCallbacks(releaseWebTask);
        // 回前台若页面还活着就重新起心跳（幂等：先撤再加，别叠两份）
        ui.removeCallbacks(heartbeat);
        if (loaded && web != null) {
            ui.postDelayed(heartbeat, 15000);
        }
        // 旋转、分屏、三键↔手势切换后重新量一次系统栏（listener 本身也会回调，
        // 这里只是保证从后台回来时也刷新）。
        applyInsetsNow();
        startLoginRequestWatch();
        // 回前台先查一次：后台期间插件可能已经写了请求文件
        ui.postDelayed(this::takeLoginRequestNow, 500);
        // MagpieApi 自愈成功了（web key 已对齐）→ 用新 ?k= 重新加载 WebView，别停在 Sign in 页
        if (MagpieApi.webHealAt > lastSeenHealAt) {
            lastSeenHealAt = MagpieApi.webHealAt;
            if (web != null && isInternal(web.getUrl())) {
                web.reload();
            }
        }
        if (webReleased && web == null) {
            rebuildWeb(false);
            webReleased = false;
        }
        // 从设置页回来可能换了背景/莫奈色，重画一遍
        applyTheme();
        GatewayService.syncNotification(this, GatewayService.isAlive());
        String patchNote = GatewayService.takePatchNote();
        if (patchNote != null && !patchNote.isEmpty()) {
            Toast.makeText(this, patchNote, Toast.LENGTH_LONG).show();
        }
        if (!loaded && !polling && GatewayService.isAlive()) {
            poll();
        }
    }

    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            if (!loaded) {
                return;
            }
            if (!GatewayService.isAlive()) {
                showStatus();
            } else {
                ui.postDelayed(this, 15000);
            }
        }
    };

    /**
     * 插件请求壳开网页登录：写 HOME/magpie-browser-login-request.json。
     * 以前前台每秒轮询这个文件（3600 次/小时）；现在用 FileObserver
     * 监听目录，文件一落盘立刻处理，轮询归零、响应也不用等最坏 1 秒。
     */
    /** 退后台 60 秒后暂停网页 JS 的任务；回前台取消。 */
    private final Runnable pauseWebTask = () -> {
        if (web != null) {
            try {
                web.onPause();
            } catch (Exception ignored) {
            }
        }
    };

    private android.os.FileObserver loginRequestWatch;

    private void startLoginRequestWatch() {
        if (loginRequestWatch != null) {
            return;
        }
        try {
            File home = GatewayService.homeDir(this);
            //noinspection ResultOfMethodCallIgnored
            home.mkdirs();
            loginRequestWatch = new android.os.FileObserver(home.getAbsolutePath(),
                    android.os.FileObserver.CREATE
                            | android.os.FileObserver.CLOSE_WRITE
                            | android.os.FileObserver.MOVED_TO) {
                @Override
                public void onEvent(int event, String path) {
                    if (WebLoginActivity.REQUEST_FILE.equals(path)) {
                        ui.post(MainActivity.this::takeLoginRequestNow);
                    }
                }
            };
            loginRequestWatch.startWatching();
        } catch (Exception e) {
            Log.w(TAG, "登录请求监听启动失败: " + e);
            loginRequestWatch = null;
        }
    }

    private void stopLoginRequestWatch() {
        if (loginRequestWatch != null) {
            try {
                loginRequestWatch.stopWatching();
            } catch (Exception ignored) {
            }
            loginRequestWatch = null;
        }
    }

    private void takeLoginRequestNow() {
        if (appInBackground || isFinishing() || isDestroyed()) {
            return;
        }
        String[] r = WebLoginActivity.takeLoginRequest(this);
        if (r != null) {
            startActivity(new Intent(this, WebLoginActivity.class)
                    .putExtra(WebLoginActivity.EXTRA_PROVIDER, r[0])
                    .putExtra(WebLoginActivity.EXTRA_URL, r[1]));
        }
    }

    /**
     * 通知点击在 singleTask Activity 已存在时走这里，而不是再创建一个窗口。
     * 只刷新壳状态；不重启网关、不重新 loadUrl，避免打断正在进行的页面操作。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        GatewayService.syncNotification(this, GatewayService.isAlive());
        // 已经有一扇 MainActivity 在栈上（singleTop）时，若这次带 view，按新 URL 重新加载一次
        String v = sanitizeView(intent == null ? null : intent.getStringExtra(EXTRA_VIEW));
        if (v != null && web != null) {
            loaded = false;
            loadPage();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(heartbeat);
        stopLoginRequestWatch();
        // 退后台 60 秒后才暂停网页界面的 JS 定时器省电：留出供应商
        // 唤起浏览器登录的窗口期，页面轮询照常跑。网关是独立进程、
        // 照常长驻，API/路由不受影响。回前台取消并恢复，状态不丢。
        // 不用 pauseTimers()——那是全局的，会连带停掉登录等其它 WebView。
        ui.removeCallbacks(pauseWebTask);
        ui.postDelayed(pauseWebTask, 60_000);
        webReturnAt = System.currentTimeMillis();
    }

    @Override
    protected void onStop() {
        super.onStop();
        appInBackground = true;
        // 退后台收掉文件选择回调，别让 WebView/页面挂着等结果（否则泄漏/卡死）
        clearFileCallback();
        ui.removeCallbacks(releaseWebTask);
        int minutes = Prefs.webReleaseMinutes(this);
        if (minutes > 0 && !isChangingConfigurations()) {
            long delay = minutes * 60_000L;
            Log.i(TAG, "后台页面释放计时开始：" + minutes + " 分钟");
            ui.postDelayed(releaseWebTask, delay);
        }
    }

    @Override
    protected void onDestroy() {
        webReturnAt = System.currentTimeMillis();
        ui.removeCallbacks(releaseWebTask);
        ui.removeCallbacks(heartbeat);
        stopLoginRequestWatch();
        clearFileCallback();
        destroyWeb();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            handleWebBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        // 有些系统的手势返回不走 KEYCODE_BACK、直接到这里；两条路汇到同一处。
        // onKeyDown 已消费按键时不会再进这里，不会一次返回处理两遍。
        handleWebBack();
    }

    /**
     * 网页容器里的手势返回：有弹窗/菜单/对话框开着就只关最上面那层，
     * 不回壳子；没有才退出回原生页（页面级不逐层退，保持原样）。
     * 问网页是异步的，先把这次返回吃掉，答复回来再决定退不退。
     */
    private void handleWebBack() {
        if (web == null) {
            finish();
            return;
        }
        if (!lastInternal || !isInternal(web.getUrl())) {
            if (web.canGoBack()) {
                web.goBack();
            } else {
                finish();
            }
            return;
        }
        if (backAsking) {
            return;
        }
        backAsking = true;
        final int seq = ++backAskSeq;
        try {
            web.evaluateJavascript(WebLayout.backScript(), value -> {
                if (seq != backAskSeq) {
                    return;
                }
                backAsking = false;
                if (!"true".equals(value)) {
                    finish();
                }
            });
        } catch (Exception e) {
            backAsking = false;
            finish();
            return;
        }
        // 网页卡死不答复时别把人困在容器里：超时按没弹窗处理，迟到的答复作废
        ui.postDelayed(() -> {
            if (backAsking && seq == backAskSeq) {
                backAskSeq++;
                backAsking = false;
                finish();
            }
        }, 1500);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        // 从菜单在本页发起的导入/备份选择器：结果交给对应模块自己收
        if (BackupImport.onResult(this, requestCode, resultCode, data)) {
            return;
        }
        if (requestCode == FileManager.REQ_IMPORT_FILE) {
            if (resultCode == RESULT_OK && data != null) {
                FileManager.onFilePicked(this, new Ui(this), data.getData());
            }
            return;
        }
        FloatingBallSheet.onActivityResult(this, requestCode, resultCode, data);
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SETTINGS) {
            if (resultCode == RESULT_OK) {
                // 设置页自己会在端口/局域网/更新源变化时重启网关；这里**不再**
                // 重启第二遍 —— 以前两边各重启一次，日志里就是连着两条 exec 启动，
                // 两个进程抢同一个端口，正在跑的请求也被打断。
                loaded = false;
                poll();
            }
        } else if (requestCode == REQ_UPDATE) {
            if (resultCode == RESULT_OK) {
                // 更新页换掉了二进制并重启了网关：丢掉旧页面，等新进程上线
                loaded = false;
                GatewayService.resetState();
                startGatewayAndWait();
            }
        } else if (requestCode == REQ_FILE) {
            fileChooserActive = false;
            ValueCallback<Uri[]> cb = fileCallback;
            fileCallback = null;
            if (cb != null) {
                cb.onReceiveValue(data != null && data.getData() != null
                        ? new Uri[]{data.getData()} : null);
            }
        } else if (requestCode == PluginTools.REQ_PLUGIN_DIR) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                // 不管是网页「导入」按钮还是菜单「导入本地插件」进来的，导入成功后
                // 调核心网页自己的 loadPlugins() 重读 /api/plugins 并重画已安装列表，
                // 不重载整个 WebView（保留当前页面与滚动位置）。
                PluginTools.onFolderPicked(this, data.getData(), this::styleDialog,
                        this::refreshPluginsWeb);
            }
        }
    }

    private void refreshPluginsWeb() {
        if (web == null || isFinishing() || isDestroyed() || !isInternal(web.getUrl())) {
            return;
        }
        try {
            web.evaluateJavascript(
                    "(function(){try{"
                            + "if(typeof window.loadPlugins==='function'){window.loadPlugins();return 'ok';}"
                            + "return 'missing';}catch(e){return 'err';}})()",
                    null);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // WebView
    // ------------------------------------------------------------------

    private void setupWebView(Bundle saved) {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void openE2SciLogin() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        openE2SciLoginFromWeb();
                    }
                });
            }

            /** 插件页「导入」按钮 → 调菜单同一个「导入本地插件」（选文件夹里的 zip/tgz）。 */
            @android.webkit.JavascriptInterface
            public void importPlugins() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!lastInternal || web == null || !isInternal(web.getUrl())) {
                            return;
                        }
                        try {
                            PluginTools.pickFolder(MainActivity.this);
                        } catch (Throwable t) {
                            toast("打不开导入选择器：" + t.getMessage());
                        }
                    }
                });
            }

            /**
             * 网页把 --bg 的实际值报上来，壳据此决定状态栏/导航栏图标的明暗。
             *
             * <p>只动「图标明暗 + WebView 背后的底色」，不动错误页（overlay）——
             * 错误页是原生内容，跟着壳主题走，混进网页色会出现深底深字。
             * 和安全相关的一样，只有内部页才受理。
             */
            /**
             * 网页上报它自己用 env(safe-area-inset-*) 留了多少（CSS px）。
             * 壳按「WindowInsets 减去这个值」来补，避免双份留白。
             */
            @android.webkit.JavascriptInterface
            public void setWebSafeArea(final String topCss, final String bottomCss) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            envTopCss = Float.parseFloat(topCss);
                            envBottomCss = Float.parseFloat(bottomCss);
                        } catch (Exception ignored) {
                            return;
                        }
                        android.util.Log.i("MagpieInsets",
                                "网页 env: top=" + envTopCss + "px bottom=" + envBottomCss + "px");
                        if (webCard != null) {
                            webCard.requestApplyInsets();
                        }
                    }
                });
            }

            /**
             * 网页是否自己用 env(safe-area-inset-*) 留好了安全区（PR #4 协议）。
             * true = 网页负责，壳不加 padding；false/未上报 = 壳按系统栏高度补。
             */
            @android.webkit.JavascriptInterface
            public void setWebHandlesSafeArea(final boolean handles) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!lastInternal || webCard == null) {
                            return;
                        }
                        webHandlesSafeArea = handles;
                        if (!handles) {
                            webCard.setPadding(0, barHeight("status_bar_height"),
                                    0, barHeight("navigation_bar_height"));
                        } else {
                            webCard.setPadding(0, 0, 0, 0);
                        }
                    }
                });
            }

            @android.webkit.JavascriptInterface
            public void setWebThemeColor(final String cssColor) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!lastInternal || web == null || !isInternal(web.getUrl())) {
                            return;
                        }
                        applyWebThemeColor(cssColor);
                    }
                });
            }
        }, "MagpieAndroid");
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        // 允许 content://：系统文件选择器返回的就是 content:// URI，
        // 关掉它会让网页里 file.text()/arrayBuffer() 拿不到内容（导入备份读不出来）。
        // 这不会开放 file://（下面仍是 false），也只能读用户在选择器里主动授权的那个 URI。
        s.setAllowContentAccess(true);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        // 让网页自己的 <meta name="viewport" content="width=device-width"> 生效：
        // useWideViewPort=true = 支持 viewport meta；loadWithOverviewMode=true = 按该宽度铺满屏幕。
        // **不设**这两项时 WebView 退回默认宽视口（约 980px），magpie 网页
        // @media(max-width:760px) 的手机适配不命中，就会出现「App 内是桌面版、底部 tab
        // 挤成一行，浏览器打开却正常」——正是这里必须设的原因。（旧注释把因果写反了。）
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setTextZoom(100);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.setAcceptFileSchemeCookies(true);
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                lastInternal = isInternal(url);
                if (isInternal(url)) {
                    hideOverlay();
                }
            }

            /**
             * 页面渲染进程被系统回收（内存压力、长时间后台、渲染崩溃）时，
             * 不接管的话 Android 会把整个 App 一起杀掉 —— 表现为闪退。
             * 返回 true 表示自己处理：丢掉这个 WebView，重建一个再加载。
             */
            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                    return false;
                }
                boolean crashed = detail != null && detail.didCrash();
                Log.w(TAG, "WebView 渲染进程结束（didCrash=" + crashed + "），准备重建");
                ui.post(() -> rebuildWeb(crashed));
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request.getUrl().toString();
                if (isInternal(u)) {
                    return false;
                }
                String scheme = schemeOf(u);
                if (!"http".equals(scheme) && !"https".equals(scheme) && !"intent".equals(scheme)) {
                    // javascript:/about:/data:/blob: 是页面自己的动作（复制、下载、
                    // 打开面板都靠它们），交给外部 Activity 会把页面打断；留在
                    // WebView 里由页面自己处理。
                    return false;
                }
                openExternal(u);
                return true;
            }

            /**
             * 静态资源（带 ?v=<内容哈希> 的 js/css）走壳本地缓存。
             * 核心给这类地址发 immutable，WebView 本会缓存，但系统缓存会被
             * 清理/淘汰，淘汰后每次打开都要重新拉约 1.9MB（gzip 后）并解析
             * 6.5MB JS。本地按「路径+哈希」存一份，命中直接喂，不发请求；
             * 哈希变了就是新文件，旧的按容量淘汰。未命中时正常拉取并存一份，
             * 拉取失败返回 null 让 WebView 自己走原路。
             */
            @Override
            public WebResourceResponse shouldInterceptRequest(
                    WebView view, WebResourceRequest request) {
                try {
                    return serveCachedAsset(request);
                } catch (Exception e) {
                    return null;
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()
                        && isInternal(request.getUrl().toString())) {
                    confirmGatewayDown();
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            WebResourceResponse response) {
                if (request != null && request.isForMainFrame()
                        && isInternal(request.getUrl().toString())
                        && response.getStatusCode() >= 500) {
                    confirmGatewayDown();
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (isInternal(url)) {
                    loaded = true;
                    lastInternal = true;
                    // 完整用 PR #4 的方案：一个 WebLayout 脚本搞定全部网页改造。
                    injectNativeMenuButton();
                    // 记住控制后台最后停留的完整地址（含 ?k=），供菜单「复制上次网页地址」用
                    try {
                        Prefs.setLastWebUrl(MainActivity.this,
                                view != null ? view.getUrl() : url);
                    } catch (Exception ignored) {
                    }
                    hideOverlay();
                    jumpToRequestedView();
                    // 核心网页是单页应用、切页走 replaceState，不依赖 WebView
                    // 历史栈；延迟清一次，手势返回直接退出到壳子页而不是一页页退。
                    // （延迟 800ms：慢加载时 WebView 可能还没把这次 loadUrl 提交进历史）
                    ui.postDelayed(() -> {
                        try {
                            if (web != null) {
                                web.clearHistory();
                            }
                        } catch (Exception ignored) {
                        }
                    }, 800);
                    // magpie 有时不采纳我们给的 key、自己另生成一个；页面若用旧 key
                    // 加载就会落到登录页，而 key 对齐后没有任何东西叫 WebView 重载。
                    // 这里按内容识别登录页并自愈（最多两次）。
                    detectSignInPage(view);
                    if (!GatewayService.isAlive()) {
                        confirmGatewayDown();
                    } else {
                        ui.postDelayed(heartbeat, 15000);
                    }
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                final Ui uiKit = new Ui(MainActivity.this);
                android.app.Dialog d = Dlg.show(MainActivity.this, uiKit,
                        view.getTitle(), message, null,
                        MainActivity.this.getString(android.R.string.ok),
                        () -> result.confirm(), null, null);
                d.setCancelable(false);
                d.setOnCancelListener(dlg -> result.cancel());
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                final Ui uiKit = new Ui(MainActivity.this);
                android.app.Dialog d = Dlg.show(MainActivity.this, uiKit,
                        view.getTitle(), message, null,
                        MainActivity.this.getString(android.R.string.ok),
                        () -> result.confirm(),
                        new String[]{MainActivity.this.getString(android.R.string.cancel)},
                        new Runnable[]{() -> result.cancel()});
                d.setCancelable(false);
                d.setOnCancelListener(dlg -> result.cancel());
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue,
                                      JsPromptResult result) {
                final Ui uiKit = new Ui(MainActivity.this);
                final android.widget.EditText input =
                        new android.widget.EditText(MainActivity.this);
                input.setText(defaultValue);
                input.setSingleLine(true);
                input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, uiKit.spPx(13));
                input.setTextColor(uiKit.col(M3.ON_SURFACE));
                input.setHintTextColor(uiKit.col(M3.ON_SURFACE_VARIANT));
                GradientDrawable ibg = new GradientDrawable();
                ibg.setColor(uiKit.col(M3.SURFACE_CONTAINER_HIGHEST));
                ibg.setCornerRadius(uiKit.dp(12));
                ibg.setStroke(uiKit.dp(1), uiKit.col(M3.OUTLINE_VARIANT));
                input.setBackground(ibg);
                input.setPadding(uiKit.dp(12), uiKit.dp(11), uiKit.dp(12), uiKit.dp(11));
                android.app.Dialog d = Dlg.show(MainActivity.this, uiKit,
                        view.getTitle(), message,
                        body -> body.addView(input, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT)),
                        MainActivity.this.getString(android.R.string.ok),
                        () -> result.confirm(input.getText().toString()),
                        new String[]{MainActivity.this.getString(android.R.string.cancel)},
                        new Runnable[]{() -> result.cancel()});
                d.setCancelable(false);
                d.setOnCancelListener(dlg -> result.cancel());
                return true;
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                          android.os.Message resultMsg) {
                WebView.HitTestResult hit = view.getHitTestResult();
                String extra = hit == null ? null : hit.getExtra();
                if (extra != null && !extra.isEmpty() && !isInternal(extra)) {
                    String scheme = schemeOf(extra);
                    if ("http".equals(scheme) || "https".equals(scheme) || "intent".equals(scheme)) {
                        openExternal(extra);
                        return true;
                    }
                }
                return false;
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                // magpie's page asks for the microphone and the camera for its
                // agent tools; nothing on this device is worth capturing, so
                // the request is answered so it does not sit there forever
                request.deny();
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin,
                                                           GeolocationPermissions.Callback callback) {
                callback.invoke(origin, false, false);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileChooserActive) {
                    // 已经有一个选择器在前台：拒绝这次重复请求，避免两个 chooser 抢回调
                    callback.onReceiveValue(null);
                    return true;
                }
                fileChooserActive = true;
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                // accept 写的是 MIME（"text/plain"）还是扩展名（".md,.txt"）？
                // 扩展名列表不是合法 MIME，setType 后系统选择器要么打不开、要么
                // 什么都选不了（插件页的 accept=".md,.markdown,.txt,.json,.zip"
                // 就踩的这条）。扩展名一律放 */* —— 让用户选任何文件，类型检查由
                // 网页自己的 JS 做（file.name 后缀、file.text() 解析都在页面里）。
                String type = "*/*";
                if (params != null) {
                    String[] mime = params.getAcceptTypes();
                    if (mime != null && mime.length > 0 && mime[0] != null
                            && mime[0].contains("/") && !mime[0].startsWith(".")) {
                        type = mime[0];
                    }
                }
                intent.setType(type);
                try {
                    startActivityForResult(intent, REQ_FILE);
                } catch (Exception e) {
                    Log.w(TAG, "no file picker: " + e);
                    callback.onReceiveValue(null);
                    fileCallback = null;
                    fileChooserActive = false;
                }
                return true;
            }
        });

        web.setDownloadListener((url, userAgent, contentDisposition, mimetype, rowId) -> {
            if (isInternal(url)) {
                // magpie 自己导出的备份（HTTP 下载）以前在这里被直接丢掉，点了没反应。
                // 现在接管：下载到缓存，再用 ExportUtil 落到手机「下载」目录
                // （API29+ 走 MediaStore，零权限）。
                downloadInternalToPublic(url, contentDisposition, mimetype);
                return;
            }
            // 外部链接仍交给浏览器
            openExternal(url);
        });

        web.setPadding(0, 0, 0, 0);
        // 只隐藏滚动条，不禁用网页及其嵌套列表的滚动（PR #4 的 ②，唯一直接可用的一条）。
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        WebView.setWebContentsDebuggingEnabled(true); // adb forward tcp:9222 tcp:9222, then chrome://inspect

        if (saved != null && saved.containsKey("magpie_web_state")) {
            web.restoreState(saved);
        }
    }

    /**
     * 到时只释放页面：不 stop/restart 服务、不碰 magpie ELF、不影响 3425 上的请求。
     * 回到前台时 onResume 发现 web=null，再创建新的 WebView。
     */
    private void releaseWebForBackground() {
        if (!appInBackground || web == null || webRebuilding || isChangingConfigurations()) {
            return;
        }
        Log.i(TAG, "后台超时，释放 WebView；网关继续运行");
        destroyWeb();
        webReleased = true;
    }

    /** 彻底销毁当前 WebView 并置空（后台释放与 Activity 销毁共用，避免泄漏）。 */
    private void destroyWeb() {
        WebView w = web;
        if (w == null) {
            return;
        }
        try {
            ViewGroup parent = (ViewGroup) w.getParent();
            if (parent != null) {
                parent.removeView(w);
            }
        } catch (Exception ignored) {
        }
        try {
            w.setWebViewClient(null);
            w.setWebChromeClient(null);
            w.stopLoading();
            w.destroy();
        } catch (Exception e) {
            Log.w(TAG, "销毁 WebView 失败", e);
        }
        web = null;
    }

    /** 清掉挂起的文件选择回调（退后台/销毁时调用），否则页面/WebView 挂住不释放。 */
    private void clearFileCallback() {
        fileChooserActive = false;
        ValueCallback<Uri[]> cb = fileCallback;
        fileCallback = null;
        if (cb != null) {
            try {
                cb.onReceiveValue(null);
            } catch (Exception ignored) {
            }
        }
    }


    /**
     * 渲染进程没了：旧 WebView 实例已经作废（不能复用），销毁后在同一个
     * FrameLayout 里新建一个，重新绑定客户端再加载页面。
     *
     * <p>不 restoreState —— 页面状态本来就存在那个死掉的渲染进程里，
     * 直接重新加载首页最可靠。网关的数据不受影响。
     */
    private void rebuildWeb(final boolean crashed) {
        if (webRebuilding) {
            return;
        }
        webRebuilding = true;
        try {
            ViewGroup parent = (ViewGroup) webCard;
            try {
                web.setWebViewClient(null);
            } catch (Exception ignored) {
            }
            parent.removeView(web);
            try {
                web.destroy();
            } catch (Exception ignored) {
            }

            web = new WebView(this);
            web.setLayoutParams(new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            parent.addView(web);

            setupWebView(null);
            web.setBackgroundColor(M3.current(this)[M3.SURFACE]);

            loaded = false;
            Toast.makeText(this, crashed ? R.string.web_render_crashed : R.string.web_restarted,
                    Toast.LENGTH_LONG).show();
            if (GatewayService.isAlive()) {
                loadPage();
            } else {
                showStatus();
            }
        } catch (Exception e) {
            Log.e(TAG, "重建 WebView 失败", e);
            loaded = false;
            showStatus();
        } finally {
            webRebuilding = false;
        }
    }

    /**
     * 真正的 magpie 页面 = http(s) + 本机主机 + magpie 自己的端口。
     *
     * <p>复制按钮、下载、剪贴板这些页面内动作会用到 {@code javascript:}、
     * {@code about:}、{@code blob:}、{@code data:} 之类的地址：它们既不该被当成
     * "外部链接"交给系统浏览器，也不该被当成"我们的页面出错"。以前只按 host
     * 判断（这些地址的 host 是空的就落到 else 分支），一次复制就可能把整页顶成
     * 网关错误页。这里把协议和端口都算进来。
     */
    private boolean isInternal(String url) {
        String scheme = schemeOf(url);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        String host = hostOf(url);
        if (host.isEmpty()) {
            return false;
        }
        boolean local = host.equals("127.0.0.1") || host.equals("localhost")
                || host.equals("0.0.0.0") || host.equals("::1")
                || host.equals("magpie") || host.endsWith(".magpie")
                || internalHosts.contains(host);
        if (!local) {
            return false;
        }
        int port = portOf(url);
        return port == GatewayService.webPort(this) || port == GatewayService.gatewayPort(this);
    }

    /** 本地静态资源缓存上限：超过就删最旧的（核心全套 js/css 约 7MB）。 */
    private static final long ASSET_CACHE_MAX = 64L * 1024 * 1024;

    private WebResourceResponse serveCachedAsset(WebResourceRequest request) {
        if (request == null || !"GET".equals(request.getMethod())) {
            return null;
        }
        Uri uri = request.getUrl();
        String url = uri == null ? "" : uri.toString();
        String path = uri == null ? "" : uri.getPath();
        String v = uri == null ? null : uri.getQueryParameter("v");
        if (!isInternal(url) || v == null || v.isEmpty() || path == null
                || !(path.endsWith(".js") || path.endsWith(".css"))) {
            return null;
        }
        String mime = path.endsWith(".js")
                ? "application/javascript" : "text/css";
        File dir = new File(getCacheDir(), "webassets");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String key;
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((path + "?v=" + v).getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            key = hex.toString();
        } catch (Exception e) {
            return null;
        }
        File cached = new File(dir, key);
        if (cached.isFile() && cached.length() > 0) {
            //noinspection ResultOfMethodCallIgnored
            cached.setLastModified(System.currentTimeMillis());
            try {
                return new WebResourceResponse(mime, "UTF-8",
                        new FileInputStream(cached));
            } catch (Exception e) {
                return null;
            }
        }
        // 未命中：自己拉一份存下来再喂。带上请求头里的 cookie/语言，
        // 核心静态资源只对已登录的请求发。
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            java.util.Map<String, String> headers = request.getRequestHeaders();
            if (headers != null) {
                for (java.util.Map.Entry<String, String> h : headers.entrySet()) {
                    String name = h.getKey();
                    if (name != null && (name.equalsIgnoreCase("Cookie")
                            || name.equalsIgnoreCase("Accept-Language"))) {
                        conn.setRequestProperty(name, h.getValue());
                    }
                }
            }
            if (conn.getResponseCode() != 200) {
                return null;
            }
            File tmp = new File(dir, key + ".part");
            try (InputStream in = conn.getInputStream();
                 OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            if (tmp.length() <= 0 || !tmp.renameTo(cached)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return null;
            }
            pruneAssetCache(dir);
            return new WebResourceResponse(mime, "UTF-8",
                    new FileInputStream(cached));
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private void pruneAssetCache(File dir) {
        try {
            File[] files = dir.listFiles();
            if (files == null) {
                return;
            }
            long total = 0;
            for (File f : files) {
                total += f.length();
            }
            if (total <= ASSET_CACHE_MAX) {
                return;
            }
            java.util.Arrays.sort(files,
                    (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (File f : files) {
                if (total <= ASSET_CACHE_MAX) {
                    break;
                }
                total -= f.length();
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * PR #4 的整套网页改造（{@link WebLayout}）：透明菜单层铺在 logo 上、安全区按
     * 网页 env 去重、状态栏随网页取色、隐藏滚动条、更新胶囊悬浮。只对内部页注入。
     */
    private void injectNativeMenuButton() {
        if (web == null || !lastInternal || !isInternal(web.getUrl())) {
            return;
        }
        try {
            web.evaluateJavascript(WebLayout.script(), null);
            // 固定「警告标签」提示行的位置与节点：核心异步插/删提示导致整列表上下跳闪。
            web.evaluateJavascript(WebLayout.scanHintStableScript(), null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把内部页（magpie 自己）触发的下载保存到手机公共「下载」目录。
     *
     * <p>以前 DownloadListener 对内部页直接 return，所以网页里点「导出备份」
     * 毫无反应。这里在后台线程拉取，成功后用 {@link ExportUtil#saveToDownload}
     * 落地（API 29+ 走 MediaStore，不需要存储权限；低版本直写 /sdcard/Download）。
     */
    private void downloadInternalToPublic(String url, String contentDisposition, String mimetype) {
        final String notice = "正在保存到下载目录…";
        runOnUiThread(() -> Toast.makeText(this, notice, Toast.LENGTH_SHORT).show());
        new Thread(() -> {
            File tmp = null;
            try {
                String name = guessFileName(url, contentDisposition);
                String mime = (mimetype == null || mimetype.trim().isEmpty())
                        ? "application/octet-stream" : mimetype;
                tmp = File.createTempFile("magpie-dl-", ".part", getCacheDir());
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                // 内部页的接口要带 web key 的 cookie，交给 CookieManager 即可
                String cookie = CookieManager.getInstance().getCookie(url);
                if (cookie != null && !cookie.isEmpty()) {
                    conn.setRequestProperty("Cookie", cookie);
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                try (InputStream in = conn.getInputStream();
                     OutputStream out = new java.io.FileOutputStream(tmp)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    out.flush();
                }
                if (tmp.length() <= 0) {
                    throw new IOException("下载内容为空");
                }
                final File saved = ExportUtil.saveToDownload(
                        MainActivity.this, tmp, name, mime);
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "已保存到下载目录：" + saved.getName(), Toast.LENGTH_LONG).show());
            } catch (Throwable e) {
                Log.w(TAG, "内部页下载失败: " + e);
                final String msg = String.valueOf(e.getMessage());
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "保存失败：" + msg, Toast.LENGTH_LONG).show());
            } finally {
                if (tmp != null && tmp.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
        }, "magpie-download").start();
    }

    /** 从 Content-Disposition 或 URL 推一个像样的文件名。 */
    private static String guessFileName(String url, String disposition) {
        String name = null;
        if (disposition != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("filename\\*?=(?:UTF-8''|\")?([^\";]+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(disposition);
            if (m.find()) {
                name = m.group(1);
                try {
                    name = java.net.URLDecoder.decode(name, "UTF-8");
                } catch (Throwable ignored) {
                }
            }
        }
        if (name == null || name.trim().isEmpty()) {
            String path = Uri.parse(url).getLastPathSegment();
            name = (path == null || path.trim().isEmpty()) ? "magpie-backup.json" : path;
        }
        // 去掉路径分隔符，防止写到别处
        name = name.replace('/', '_').replace('\\', '_').trim();
        if (name.isEmpty() || name.startsWith(".")) {
            name = "magpie-backup.json";
        }
        return name;
    }

    /**
     * MenuSheet.Host：菜单动作一律在网页容器自己身上执行。
     *
     * <p>以前这里是把动作交给底下压着的 {@code NativeHome.runMenuAction}，
     * 没有 NativeHome 就用 {@code FLAG_ACTIVITY_REORDER_TO_FRONT} 把它拉上来。
     * 结果是抽屉/弹窗挂在后台的 NativeHome 窗口上、子页也从 NativeHome 发起，
     * 系统把壳子主页拉到前台盖住 MainActivity：网页容器的窗口（连同开着的
     * 菜单抽屉）一起退到后台，用户看到的就是「网页被销毁、回到壳子主页」。
     *
     * <p>现在所有抽屉/弹窗/子页 Activity 都以 MainActivity 为宿主：它们叠在
     * 菜单和网页容器上面，关掉后底下的菜单和网页原样露出来，WebView 不动。
     *
     * <p>返回值约定同 {@link NativeHome#runMenuAction}：打开页面的动作返回 true，
     * 菜单留着（从那页回来直接回到菜单）；即时动作返回 false，菜单关掉。
     */
    @Override
    public boolean onMenuAction(int group, int index, String title) {
        try {
            return runMenuActionOnWeb(group, index);
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean runMenuActionOnWeb(int group, int index) {
        final Ui hui = new Ui(this);
        boolean keepMenu = true;
        switch (group) {
            case 0: // 控制台
                switch (index) {
                    case 0:
                        // 已经在网页容器里了：不重新拉 MainActivity，也不重载 WebView。
                        break;
                    case 1:
                        ThemeSheet.show(this, hui);
                        break;
                    case 2:
                        confirmAndDiagnoseOnWeb(hui);
                        break;
                    case 3:
                        showDiagPortOnWeb(hui);
                        break;
                    case 4:
                        LayoutScaleSheet.show(this, hui);
                        break;
                    default:
                        showDiagPortOnWeb(hui);
                        break;
                }
                break;
            case 1: // 网关
                switch (index) {
                    case 0:
                        keepMenu = false;
                        GatewayService.restart(this);
                        toast("正在重启网关…");
                        break;
                    case 1:
                        FloatingBallSheet.show(this, hui);
                        break;
                    case 2:
                        PowerLab.show(this, hui);
                        break;
                    case 3:
                        showLog();
                        break;
                    case 4:
                        installAntigravityOnWeb(hui);
                        break;
                    case 5:
                        pinWebKeyOnWeb(hui);
                        break;
                    case 6:
                        boolean hide = !Prefs.hideFromRecents(this);
                        Prefs.setHideFromRecents(this, hide);
                        NativeHome.applyHideFromRecents(this, hide);
                        toast(hide ? "已隐藏，最近任务里看不到 magpie 了" : "已恢复显示在最近任务");
                        break;
                    case 7:
                        TopBarSheet.show(this, hui);
                        break;
                    default:
                        PowerLab.show(this, hui);
                        break;
                }
                break;
            case 2: // 数据管理 / 插件工具
                switch (index) {
                    case 0:
                        PluginTools.pickFolder(this);
                        break;
                    case 1:
                        ChromeLoginSheet.show(this, hui);
                        break;
                    case 2:
                        FileManager.open(this, hui, FileManager.root(this));
                        break;
                    case 3:
                        startActivity(new Intent(this, StorageActivity.class));
                        break;
                    case 4:
                        BackupImport.start(this, hui);
                        break;
                    case 5:
                        BackupImport.startExport(this, hui);
                        break;
                    case 6:
                        WbAccountExport.start(this);
                        break;
                    default:
                        startActivity(new Intent(this, StorageActivity.class));
                        break;
                }
                break;
            case 3: // 更新
                switch (index) {
                    case 0:
                        openUpdate();
                        break;
                    case 1:
                        ShellUpdateFlow.checkNow(this, this::styleDialog);
                        break;
                    default:
                        startActivity(new Intent(this, UpdateSettingsActivity.class));
                        break;
                }
                break;
            default: // 链接诊断 / 系统设置 / 关于
                switch (index) {
                    case 0:
                        String link = GatewayService.webUrl(this);
                        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("magpie", link));
                        }
                        toast("已复制网页登录链接");
                        break;
                    case 1:
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW,
                                    Uri.parse(GatewayService.webUrl(this))));
                        } catch (Exception e) {
                            toast("打不开浏览器：" + e.getMessage());
                        }
                        break;
                    case 2:
                        openSettings();
                        break;
                    case 3:
                        showAboutOnWeb(hui);
                        break;
                    default:
                        showAboutOnWeb(hui);
                        break;
                }
                break;
        }
        return keepMenu;
    }

    /** 主题抽屉在网页容器上换色：只重画壳背景与系统栏，不重建 Activity/WebView。 */
    void refreshThemeFromSheet() {
        applyTheme();
    }

    private void pinWebKeyOnWeb(final Ui hui) {
        final String k = Prefs.webKey(this);
        if (Prefs.isWebKeyLocked(this)) {
            Dlg.show(this, hui, "固定访问密钥", "当前 K 值已固定为 " + k,
                    null, "知道了", null, null, null);
            return;
        }
        Dlg.show(this, hui, "固定访问密钥",
                "将把当前 K 值固定为：\n" + k
                        + "\n\n之后重启网关/App 都不会变（清除 App 数据才会重置）。确定？",
                null, getString(android.R.string.ok), () -> {
                    Prefs.lockWebKey(this);
                    GatewayService.restart(this);
                    toast("已固定，网关重启中…");
                },
                new String[]{getString(android.R.string.cancel)}, new Runnable[]{null});
    }

    private void installAntigravityOnWeb(final Ui hui) {
        Dlg.show(this, hui, "安装 Antigravity CLI",
                "给 Antigravity 供应商装 CLI。将从官方源下载 android arm64 包：\n"
                        + "下载约 65MB，约 200MB 磁盘占用。\n\n现在开始？",
                null, "开始安装", () -> runAntigravityInstallOnWeb(hui),
                new String[]{getString(android.R.string.cancel)}, new Runnable[]{null});
    }

    private void runAntigravityInstallOnWeb(final Ui hui) {
        final TextView msgView = hui.text("正在下载安装…（约 65MB，请保持前台）",
                13, M3.ON_SURFACE_VARIANT, false);
        final android.app.Dialog busy = Dlg.show(this, hui, "安装 Antigravity CLI", null,
                body -> body.addView(msgView), null, null, null, null);
        busy.setCancelable(false);
        AntigravityCli.install(this, new AntigravityCli.Progress() {
            @Override
            public void onProgress(int percent) {
                if (percent >= 0 && busy.isShowing()) {
                    msgView.setText("正在下载… " + percent + "%（约 65MB）");
                }
            }

            @Override
            public void onDone(String version, String path, long size) {
                if (busy.isShowing()) {
                    busy.dismiss();
                }
                toast("已安装 Antigravity CLI " + version + "，去供应商页点“重试”登录");
            }

            @Override
            public void onError(String reason) {
                if (busy.isShowing()) {
                    busy.dismiss();
                }
                toast("安装失败：" + reason);
            }
        });
    }

    private void showDiagPortOnWeb(final Ui hui) {
        DiagServer.ensure(this);
        int port = DiagServer.runningPort();
        String lanIp = LanInfo.localIp();
        String host = (Prefs.lan(this) && !lanIp.isEmpty()) ? lanIp : "127.0.0.1";
        final String addr = (port > 0 ? "http://" + host + ":" + port
                : "http://127.0.0.1:" + DiagServer.PORT)
                + "/pack?key=" + Prefs.webKey(this);
        Dlg.show(this, hui, "AI 排查端口",
                "把下面这个地址发给支持自定义地址的 AI 软件，它就能直接读 magpie 的现场信息：\n\n"
                        + addr + (Prefs.lan(this) ? "" : "\n\n（已含本机回环地址；开「允许局域网访问」可跨设备访问）"),
                null, "复制地址", () -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("magpie", addr));
                    }
                    toast("已复制，粘给 AI 软件就能开始排查");
                },
                new String[]{getString(android.R.string.cancel)}, new Runnable[]{null});
    }

    private void confirmAndDiagnoseOnWeb(final Ui hui) {
        Dlg.show(this, hui, "错误诊断",
                "将收集网关日志、崩溃记录、插件与供应商配置（自动脱敏）生成诊断包。"
                        + "可能耗时几十秒，是否开始？",
                null, "开始诊断", () -> runDiagnoseOnWeb(hui),
                new String[]{getString(android.R.string.cancel)}, new Runnable[]{null});
    }

    private void runDiagnoseOnWeb(final Ui hui) {
        final android.app.Dialog dlg = Dlg.show(this, hui, "正在诊断…",
                "正在收集现场信息，请稍候…", null, null, null, null, null);
        dlg.setCancelable(false);
        new Thread(() -> {
            try {
                final DiagnosticsPack.DiagResult r = DiagnosticsPack.export(this, (percent, what) -> {});
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    dlg.dismiss();
                    Dlg.show(this, hui, "诊断包已生成",
                            r.file.getName() + " · 大小 " + NativeData.bytes(r.file.length())
                                    + "\n位置：" + r.location + "\n" + r.absolutePath,
                            null, getString(android.R.string.ok), null, null, null);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    dlg.dismiss();
                    toast("诊断失败：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
                });
            }
        }, "magpie-web-diag").start();
    }

    private void showAboutOnWeb(final Ui hui) {
        String ver = "?";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        Dlg.show(this, hui, "关于",
                "Magpie for Android " + ver + "\n本外壳源码：github.com/weisyr/magpie-android\n"
                        + "分支修改版（非 yetone 官方包）",
                null, getString(android.R.string.ok), null, null, null);
    }

    /** JS 桥回调：内部页时直接打开 E2Sci 网页登录（MainActivity 不 finish，回来还在网页）。 */
    private void openE2SciLoginFromWeb() {
        try {
            if (!lastInternal || web == null || !isInternal(web.getUrl())) {
                return;
            }
            startActivity(new Intent(this, WebLoginActivity.class)
                    .putExtra(WebLoginActivity.EXTRA_URL, WebLoginActivity.URL_E2SCI));
        } catch (Throwable ignored) {
        }
    }

    private static String schemeOf(String url) {
        if (url == null) {
            return "";
        }
        int colon = url.indexOf(':');
        return colon <= 0 ? "" : url.substring(0, colon).toLowerCase(java.util.Locale.ROOT);
    }

    private static int portOf(String url) {
        String host = hostOf(url);
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return -1;
        }
        String rest = url.substring(scheme + 3);
        String hostPart = rest;
        int slash = hostPart.indexOf('/');
        if (slash >= 0) {
            hostPart = hostPart.substring(0, slash);
        }
        int at = hostPart.lastIndexOf('@');
        if (at >= 0) {
            hostPart = hostPart.substring(at + 1);
        }
        int colon = hostPart.lastIndexOf(':');
        if (colon < 0 || colon < hostPart.length() - 6) {
            return -1;
        }
        try {
            return Integer.parseInt(hostPart.substring(colon + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return "";
        }
        String rest = url.substring(scheme + 3);
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            rest = rest.substring(0, slash);
        }
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            rest = rest.substring(at + 1);
        }
        int colon = rest.indexOf(':');
        if (colon >= 0) {
            rest = rest.substring(0, colon);
        }
        return rest.toLowerCase();
    }

    private void openExternal(String url) {
        // 安全：外部链接只当普通 ACTION_VIEW「查看」处理。禁止 intent: 伪协议
        // 把任意 action/component/extras 透传给别的 App（intent-redirection）。
        try {
            Intent i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
            if (i != null && (i.getAction() == null
                    || Intent.ACTION_VIEW.equals(i.getAction()))) {
                i.setAction(Intent.ACTION_VIEW);
                i.setComponent(null);
                i.setSelector(null);
                i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            }
        } catch (Exception ignored) {
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            Log.w(TAG, "cannot open " + url + ": " + e);
        }
    }

    // ------------------------------------------------------------------
    // starting and waiting
    // ------------------------------------------------------------------

    private void startGatewayAndWait() {
        hideOverlay();
        try {
            Intent i = new Intent(this, GatewayService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Exception e) {
            Log.e(TAG, "cannot start the service", e);
        }
        poll();
    }

    private void poll() {
        if (polling) {
            return;
        }
        polling = true;
        String host = Prefs.browserHost(this);
        int port = GatewayService.webPort(this);
        ui.post(() -> statusTitle.setText(R.string.status_starting));
        new Thread(() -> {
            for (int i = 0; i < 400; i++) {
                if (GatewayService.portOpen(host, port)) {
                    ui.post(() -> {
                        polling = false;
                        loadPage();
                    });
                    return;
                }
                GatewayService.sleep(300);
            }
            ui.post(() -> {
                polling = false;
                showStatus();
            });
        }, "magpie-wait").start();
    }

    /** 只允许 [a-z0-9_-]{1,32}，其余当空（防注入 / 防拼坏 URL）。 */
    static String sanitizeView(String v) {
        if (v == null) {
            return null;
        }
        String s = v.trim();
        if (s.isEmpty() || s.length() > 32) {
            return null;
        }
        return s.matches("[a-z0-9_-]{1,32}") ? s : null;
    }

    /**
     * 把「要落的 view」拼进 magpie 网页 URL：{@code ...?k=<key>&view=<v>#view=<v>}。
     * 网页路由认 query {@code view=} + hash {@code #view=}，直接按 URL 打开即可落到目标页。
     */
    static String withView(Context ctx, String view) {
        String base = GatewayService.webUrl(ctx);
        String v = sanitizeView(view);
        if (v == null || v.isEmpty()) {
            return base;
        }
        try {
            String enc = java.net.URLEncoder.encode(v, "UTF-8");
            return base + "&view=" + enc + "#view=" + enc;
        } catch (Exception e) {
            return base;
        }
    }

    private void loadPage() {
        if (loaded) {
            return;
        }
        loaded = true;
        // 每次从壳子进网页都是一次新进入：加载完清掉 WebView 历史，
        // 手势返回直接回壳子，不逐层退之前几次进入的页面。
        // 核心网页自己切页用 replaceState、不记历史，清掉不影响页内导航。
        ui.postDelayed(() -> {
            try {
                if (web != null) {
                    web.clearHistory();
                }
            } catch (Exception ignored) {
            }
        }, 1500);
        hideOverlay();
        String view = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_VIEW);
        String url = withView(this, view);
        Log.i(TAG, "loading " + url);
        web.loadUrl(url);
    }

    /**
     * 如果是从「插件」胶囊点进来的，加载完就切到那一页。
     *
     * <p>magpie 的网页是自绘的单页应用，`show(view)` 是模块内的局部函数、
     * 不在 window 上，调不到；手机版底栏还会被它自己重新分组。所以这里
     * 分三步试：
     * <ol>
     *   <li>直接点 `#nav` 里 `data-view` 匹配的按钮</li>
     *   <li>找不到就点「更多」，展开后再点</li>
     *   <li>还没有就按按钮上的文字找（中文/英文都试）</li>
     * </ol>
     * 全都失败就留在原页，不报错。
     */
    private void jumpToRequestedView() {
        String want = sanitizeView(getIntent() == null ? null
                : getIntent().getStringExtra(EXTRA_VIEW));
        boolean discover = getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_LIBRARY_DISCOVER, false);
        if (discover) {
            getIntent().removeExtra(EXTRA_LIBRARY_DISCOVER);
        }
        if ((want == null || want.isEmpty()) && !discover) {
            return;
        }
        if (getIntent() != null) {
            getIntent().removeExtra(EXTRA_VIEW);
        }
        if (web == null) {
            return;
        }
        // 地址里已经带了目标 view（withView 会同时拼 &view= 和 #view=）：
        // 核心网页自己会按 view 打开，不用再注入点击，避免多写一次 hash。
        if (!discover && want != null && !want.isEmpty()) {
            try {
                String cur = web.getUrl();
                if (cur != null && (cur.contains("view=" + want)
                        || cur.contains("view=" + java.net.URLEncoder.encode(want, "UTF-8")))) {
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        // 一次注入、页面内观察：元素一出现立刻点，不再 6 轮重试 + 校验
        // （旧方案最多 12 次 evaluateJavascript、最坏等 4.5 秒）。
        try {
            web.evaluateJavascript(jumpObserverJs(want, discover), null);
        } catch (Exception e) {
            Log.w(TAG, "跳转注入失败(" + want + "): " + e);
        }
    }

    /**
     * 落页观察脚本：hash 切页 + data-view/文字匹配点击，discover 时再
     * 顺序点「MCP 服务器」→「发现」。MutationObserver 盯 DOM 变化，
     * 每步点中即推进，全部完成或 12 秒超时就断开观察，不留常驻开销。
     */
    private static String jumpObserverJs(String want, boolean discover) {
        String[] texts = want == null ? new String[0] : textsFor(want);
        return "(function(){"
                + "var want=" + jsStr(want == null ? "" : want) + ";"
                + "var txt=" + jsStrArray(texts) + ";"
                + "var discover=" + discover + ";"
                + "var step=want?0:1;"
                + "function clickText(list,prefix){"
                + "var all=document.querySelectorAll('button, a, [role=button]');"
                + "for(var i=0;i<all.length;i++){var t=(all[i].textContent||'').trim();"
                + "for(var k=0;k<list.length;k++){"
                + "if(prefix?t.indexOf(list[k])===0:t===list[k]){"
                + "try{all[i].click();return true;}catch(e){}}}}"
                + "return false;}"
                + "function tryStep(){"
                + "if(step===0){"
                + "try{if(location.hash!=='#view='+want"
                + "&&(location.search||'').indexOf('view='+encodeURIComponent(want))<0){"
                + "history.replaceState(null,'','#view='+want);"
                + "try{window.dispatchEvent(new HashChangeEvent('hashchange'));}catch(e){}}}catch(e){}"
                + "var bs=document.querySelectorAll('[data-view]');var done=false;"
                + "for(var i=0;i<bs.length;i++){"
                + "if(bs[i].getAttribute('data-view')===want){"
                + "var cls=String(bs[i].className||'');"
                + "if(/(^|\\s)(on|active|selected|current|is-active)(\\s|$)/.test(cls)"
                + "||bs[i].getAttribute('aria-selected')==='true'){done=true;}"
                + "else{try{bs[i].click();done=true;}catch(e){}}break;}}"
                + "if(!done){"
                + "var more=document.querySelector('#nav .nav-more')"
                + "||document.querySelector('#nav [data-more]');"
                + "if(more){try{more.click();}catch(e){}}"
                + "done=clickText(txt,false);}"
                + "if(done||location.hash.indexOf('view='+want)>=0){step=1;}"
                + "}"
                + "if(step===1){"
                + "if(!discover){return true;}"
                + "if(clickText(['MCP 服务器','MCP servers'],true)){step=2;}"
                + "}"
                + "if(step===2){"
                + "if(clickText(['发现','Discover'],false)){return true;}"
                + "}"
                + "return false;}"
                + "if(tryStep()){return true;}"
                + "var obs=new MutationObserver(function(){"
                + "if(tryStep()){obs.disconnect();}});"
                + "obs.observe(document.documentElement,"
                + "{childList:true,subtree:true});"
                + "setTimeout(function(){obs.disconnect();},12000);"
                + "return true;})();";
    }

    /** 各 view 的中/英文文案（按文字匹配按钮时用）。 */
    private static String[] textsFor(String want) {
        switch (want) {
            case "library": return new String[]{"资源库", "Library"};
            case "plugins": return new String[]{"插件", "Plugins"};
            case "providers": return new String[]{"供应商", "Providers"};
            case "usage": return new String[]{"用量", "Usage"};
            case "routing": return new String[]{"路由", "Routing"};
            case "masking": return new String[]{"脱敏", "Masking"};
            default: return new String[]{want};
        }
    }

    /** Java 字符串 → JS 字符串字面量（只用来塞 view 名，很短）。 */
    private static String jsStrArray(String[] arr) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(jsStr(arr[i]));
        }
        return sb.append(']').toString();
    }

    private static String jsStr(String s) {
        StringBuilder sb = new StringBuilder("'");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '\'') {
                sb.append('\\').append(c);
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c < 0x20) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.append('\'').toString();
    }

    private void hideOverlay() {
        if (overlay != null && overlay.getVisibility() != View.GONE) {
            overlay.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------
    // the overlay
    // ------------------------------------------------------------------

    /**
     * 页面报错不等于网关死了：子资源 404、复制动作失败、WebView 的一次空导航
     * 都会走到这里。先真的去连一次 Web UI 端口，连不上才盖错误页。
     */
    private void confirmGatewayDown() {
        final String host = Prefs.browserHost(this);
        final int port = GatewayService.webPort(this);
        new Thread(() -> {
            boolean up = false;
            for (int i = 0; i < 6 && !up; i++) {
                up = GatewayService.portOpen(host, port);
                if (!up) {
                    GatewayService.sleep(250);
                }
            }
            final boolean alive = up;
            ui.post(() -> {
                if (!alive) {
                    showStatus();
                }
            });
        }, "magpie-check").start();
    }

    private void showStatus() {
        loaded = false;
        statusTitle.setText(getString(GatewayService.isAlive()
                ? R.string.status_not_answering
                : R.string.status_not_running));
        statusBody.setText(statusText());
        overlay.setVisibility(View.VISIBLE);
        if (overlayScroll != null) {
            overlayScroll.post(() -> overlayScroll.fullScroll(View.FOCUS_UP));
        }
    }

    private String statusText() {
        StringBuilder sb = new StringBuilder();
        sb.append("网关地址  ").append(GatewayService.bindHost(this))
                .append(':').append(GatewayService.gatewayPort(this)).append('\n');
        sb.append("界面地址  http://127.0.0.1:").append(GatewayService.webPort(this))
                .append("/?k=…\n");
        if (Prefs.lan(this)) {
            sb.append("已开启局域网：同一 Wi-Fi 的电脑可用\n")
                    .append("  http://<本机IP>:").append(GatewayService.gatewayPort(this)).append('\n');
        }
        sb.append('\n');
        sb.append("数据目录  ").append(GatewayService.dataDir(this)).append('\n');
        sb.append("二进制    ").append(GatewayService.binary(this))
                .append(GatewayService.binary(this).exists() ? "" : "（尚未释放）").append('\n');
        sb.append("日志      ").append(GatewayService.logFile(this)).append('\n');
        if (GatewayService.bootError() != null && !GatewayService.bootError().isEmpty()) {
            sb.append('\n').append("启动错误  ").append(GatewayService.bootError()).append('\n');
        }
        int code = GatewayService.exitCode();
        if (code >= 0) {
            sb.append("退出码    ").append(code).append('\n');
        }
        sb.append("\n── magpie 最近输出 ──────────────\n");
        String log = GatewayService.lastLog(60);
        if (log == null || log.trim().isEmpty()) {
            sb.append("(空)\n");
        } else {
            sb.append(log).append('\n');
        }
        return sb.toString();
    }




    private TextView label(int[] c, int text, boolean bright) {
        TextView t = new TextView(this);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.spPxOf(this, 12f));
        t.setText(text);
        t.setTextColor(c[bright ? M3.ON_SURFACE : M3.ON_SURFACE_VARIANT]);
        t.setPadding(0, dp(12), 0, 0);
        return t;
    }

    /** 把回调地址交给插件：写到 magpie 子进程的 HOME 下，插件读完即删。 */
    private boolean writeMarvisCallback(String url) {
        try {
            java.io.File dir = GatewayService.homeDir(this);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return false;
            }
            java.io.File f = new java.io.File(dir, "marvis-login-url.txt");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                out.write(url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "marvis callback write failed: " + e);
            return false;
        }
    }

    private void showLog() {
        String tail = GatewayService.lastLog(0);
        if (tail == null || tail.isEmpty()) {
            tail = "(还没有输出)";
        }
        final String log = tail;
        final Ui uiKit = new Ui(this);
        // v3：标题只留「magpie 日志」，完整路径放副标题（原来全塞在标题里会换好几行）。
        Dlg.show(this, uiKit, "magpie 日志",
                GatewayService.logFile(this).getAbsolutePath(),
                body -> {
                    TextView t = uiKit.mono(log, 11.5f, M3.ON_SURFACE_VARIANT);
                    t.setTextIsSelectable(true);
                    body.addView(t);
                },
                "关闭", null,
                new String[]{"复制"},
                new Runnable[]{() -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("magpie", log));
                    }
                }});
    }

    private void openSettings() {
        Intent i = new Intent(this, SettingsActivity.class);
        startActivityForResult(i, REQ_SETTINGS);
    }

    private void openUpdate() {
        Intent i = new Intent(this, UpdateActivity.class);
        startActivityForResult(i, REQ_UPDATE);
    }


    /** 给系统 AlertDialog 换上 M3 的容器色，并把标题/正文/按钮刷成对应前景。 */
    private void styleDialog(AlertDialog dlg) {
        Dlg.styleLegacy(this, dlg);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    /**
     * 页面是 magpie 自带的 Web UI，排版全由它自己的 CSS 响应式决定：
     * 窄屏下设置 tab 行要横滑（“同步与备份”“关于”在右边外面），
     * 宽屏下就跟你截图里在电脑浏览器看到的一样全铺开。
     * 桌面模式 = 报桌面 UA + 改宽视口，页面自己就会按宽屏排。
     */
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";


    // ------------------------------------------------------------------
    // 壳（APK）自更新：方案一 —— App 内下载 + 拉起系统安装器，不跳浏览器
    // ------------------------------------------------------------------



    private String mirrorLabel(String mirror) {
        if (mirror == null || mirror.isEmpty()) {
            return getString(R.string.shell_mirror_official);
        }
        return mirror;
    }




    // ------------------------------------------------------------------
    // 导入本地插件：SAF 选文件夹 → 拷进沙箱 → 调 magpie API 加载
    // ------------------------------------------------------------------



    private String folderNameOf(Uri tree, String docId) {
        return PluginTools.folderNameOf(this, tree, docId);
    }
}
