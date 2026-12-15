package com.magpie.android;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.Html;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BulletSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 账号页「添加供应商」全屏页「供应商管理」：顶部三个总 tag
 * （供应商 / 插件 / 已安装），左右滑动与主页同一套 {@link SwipePager}
 * 跟手切页，点击 tag 同动画切换。
 *
 * <p>内容是 0.4.3 添加供应商完整功能的 Java 融合：预设目录搜索、订阅直登、
 * 插件订阅登录、Key 粘贴识别、自定义兼容端点、连通测试 / API 类型检测 /
 * 拉模型、已添加供应商管理；插件侧发现（货架 / GitHub / npm 搜索）、
 * 安装进度、启停 / 更新 / 卸载、装完进登录、内置插件、镜像与注册表。
 * 每项功能都落到核心真实接口（见交付说明盘点表），不造数据、不假成功。
 *
 * <p>图层契约（一次定死）：页面内容 &lt; 子页（表单 / 登录 / 详情，
 * 从右推入）&lt; 系统对话框。底栏不在本页出现，不存在遮挡问题；
 * 键盘由 adjustResize 顶起内容，子页与主页同规则。
 */
public class AddProviderActivity extends Activity {

    private Ui ui;
    private int tab; // 0 供应商 / 1 插件 / 2 已安装，唯一导航状态
    private SwipePager pager;
    private LinearLayout strip;
    private final ScrollView[] pageScroll = new ScrollView[3];
    private final LinearLayout[] pageList = new LinearLayout[3];
    // 聚合搜索：一条悬浮固定在 tag 下方，跨供应商/插件/已安装三类；
    // 已安装真实数量 <6 时在已安装页隐藏且不占位（主页筛选条同款动画）。
    private LinearLayout searchHost;
    private EditText searchBox;
    private ScrollView searchResultsScroll;
    private LinearLayout searchResults;
    private View tagPill;
    private final TextView[] tagLabels = new TextView[3];
    private final Set<String> loginExpanded = new HashSet<>();
    private String pendingLoginKey;
    private int pendingLoginAccounts = -1;
    private JSONArray quotas;
    private String pluginKindPick = "";
    private String pluginSrcPick = "";
    private String pluginSortPick = "hot";
    private boolean pluginOnlyNew;
    private int pageWidth;
    private FrameLayout overlay;
    private final List<Runnable> overlayStack = new ArrayList<>();
    private volatile boolean destroyed;

    // 供应商数据（GET /api/providers 原始 JSON，字段口径同 0.4.3 CatalogParsing）
    private JSONObject catalog;
    private String catalogError;
    private boolean catalogLoading;
    // 插件数据
    private JSONObject pluginsState;
    private JSONArray listings;
    private JSONArray githubRepos;
    private JSONArray builtins;
    private JSONArray waitingUpdates;
    private String pluginError;
    private boolean pluginLoading;
    private final Set<String> installing = new HashSet<>();
    private final Map<String, String> installNote = new HashMap<>();
    private final Set<String> expanded = new HashSet<>();
    /** 「已停用的订阅」折叠栏是否展开 */
    private boolean disabledFoldOpen;
    /** 「登录」按钮与 ON/OFF 开关统一外框尺寸（dp）。 */
    private static final int TOGGLE_W_DP = 60;
    private static final int TOGGLE_H_DP = 40;
    // 聚焦卡：全页只允许一个展开，展开项从分组卡里独立出来
    private boolean focusAnimating;
    private View focusCardRef;
    private View expansionRef;
    private boolean quotasLoading;
    private long quotasAt;
    private final Set<String> seenExpandKeys = new HashSet<>();
    private JSONArray npmHits;
    private String npmQuery = "";

    private static final String[][] SUBS = {
            // agent, 名称, 套餐, 直登(1/0), 方式, 风险(1/0)
            {"claude", "Claude", "Pro · Max · Team", "1", "浏览器授权（核心经 Claude Code 登录）或粘贴 setup-token", "1"},
            {"codex", "ChatGPT", "Plus · Pro · Business", "1", "设备码（推荐）或浏览器 OAuth 回调", "0"},
            {"chatgpt-api", "ChatGPT API", "Plus · Pro · Business", "1", "浏览器 OAuth（Sign in with ChatGPT）", "0"},
            {"cursor", "Cursor", "Pro · Ultra · Teams", "0", "插件登录", "0"},
            {"grok", "Grok", "SuperGrok · X Premium+", "0", "插件登录", "0"},
            {"copilot", "Copilot", "Free · Education · Pro · Pro+ · Max · Business · Enterprise", "1", "GitHub 设备码", "0"},
            {"zcode", "ZCode (GLM Coding Plan)", "Lite · Pro · Max · Team", "0", "插件登录", "0"},
            {"workbuddy", "WorkBuddy (CodeBuddy)", "Free · Pro", "0", "插件登录", "1"},
            {"workbuddy-ai", "WorkBuddy AI（国际版）", "Free · Pro", "0", "插件登录", "1"},
            {"commandcode-plan", "Command Code", "Go · Pro · GOAT · Max · Ultra", "0", "插件登录（也可粘贴 API Key）", "1"},
            {"qoder", "Qoder（国际版）", "Pro", "0", "插件登录", "1"},
            {"qoder-cn", "Qoder CN", "Pro", "0", "插件登录", "1"},
            {"devin", "Devin", "Pro · Enterprise", "0", "插件登录", "0"},
            {"zed", "Zed", "Pro · Student · Business", "0", "插件登录", "1"},
            {"factory", "Factory", "Pro · Plus · Max", "0", "插件登录（也可批量粘贴 fk- Key）", "1"},
            {"mimo-app", "Xiaomi MiMo", "Free · Starter · Plus · Pro · Ultra", "0", "插件登录", "1"},
            {"kiro", "Kiro", "Free · Pro · Pro+ · Power", "0", "插件登录", "0"},
            {"gemini", "Gemini CLI", "Code Assist Standard · Enterprise", "1", "浏览器 OAuth（Google）", "0"},
            {"antigravity", "Antigravity", "Google AI Pro · Ultra · 免费", "0", "内置已退役，插件对新用户撤下", "1"},
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        Ui.setupImmersive(this, ui);
        if (savedInstanceState != null) {
            tab = savedInstanceState.getInt("tab", 0);
        }
        buildShell();
        loadCatalog();
        loadPlugins();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从浏览器登录回来：回读核心确认账号真的增加了才提示已登录成功
        if (pendingLoginKey != null) {
            final String key = pendingLoginKey;
            final int before = pendingLoginAccounts;
            bg(() -> {
                MagpieApi.Result r = MagpieApi.providersFull(this);
                onUi(() -> {
                    if (r.ok() && r.json() != null) {
                        catalog = r.json();
                        int now = totalAccounts();
                        if (before >= 0 && now > before) {
                            onLoginConfirmed(key);
                            return;
                        }
                    }
                    renderAll();
                });
            });
        }
    }

    private int totalAccounts() {
        int n = 0;
        for (JSONObject p : addedProviders()) n += accountsOf(p);
        return n;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (!overlayStack.isEmpty()) {
            popOverlay();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // 本地插件导入（菜单里同一条）：结果在本页接住，不用回主页
        if (requestCode == PluginTools.REQ_PLUGIN_DIR && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            PluginTools.onFolderPicked(this, data.getData(), dlg -> Ui.style(this, dlg));
            // 导入是异步落盘的，稍后回读插件列表
            pageList[1].postDelayed(this::loadPlugins, 1500);
        }
    }

    // ------------------------------------------------------------------
    // 外壳：标题 + 双 tag + SwipePager
    // ------------------------------------------------------------------

    private void buildShell() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(ui.pageBg());

        LinearLayout shell = ui.column();
        shell.setPadding(0, Ui.statusBarHeight(this), 0, 0);

        // 标题行：返回 + 「供应商管理」21sp，无右上角刷新（下拉/重进刷新数据）
        LinearLayout titleRow = ui.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(ui.dp(8), ui.dp(10), ui.dp(12), ui.dp(4));
        TextView back = ui.text("‹", 26, M3.ON_SURFACE, false);
        back.setGravity(Gravity.CENTER);
        back.setContentDescription("返回账号页");
        back.setMinWidth(ui.dp(48));
        back.setMinHeight(ui.dp(48));
        ui.clickable(back, ui.round(0, 24));
        back.setOnClickListener(v -> onBackPressed());
        titleRow.addView(back);
        TextView title = ui.text("供应商管理", 21, M3.ON_SURFACE, true);
        title.setContentDescription("供应商管理标题");
        titleRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        shell.addView(titleRow);

        shell.addView(buildTags());
        shell.addView(buildSearchHost());

        FrameLayout pagerHost = new FrameLayout(this);
        pager = new SwipePager(this, ui);
        strip = ui.row();
        strip.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 3; i++) {
            pageScroll[i] = new ScrollView(this);
            pageScroll[i].setFillViewport(true);
            LinearLayout page = ui.column();
            page.setPadding(ui.dp(14), ui.dp(6), ui.dp(14),
                    ui.dp(24) + Ui.navBarHeight(this));
            pageList[i] = ui.column();
            page.addView(pageList[i]);
            pageScroll[i].addView(page, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            strip.addView(pageScroll[i], new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        pager.addView(strip, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        pager.setOnSwipe(new SwipePager.OnSwipe() {
            @Override
            public void onDrag(float dx, float width) {
                strip.animate().cancel();
                // 跟主页同一手感：内容 0.9 倍跟手，tag 药丸同步滑动；
                // 首尾页往外拖加阻尼。搜索条显隐与主页用量↔账号的
                // 筛选条一致：滑向不需要它的页时跟着手指走。
                float eff = dx;
                if ((tab == 0 && dx > 0) || (tab == 2 && dx < 0)) {
                    eff = dx * 0.35f;
                }
                strip.setTranslationX(-tab * pageWidth + eff * 0.9f);
                moveTagPill(tab - eff / Math.max(1f, width));
                int target = tab + (dx < 0 ? 1 : -1);
                if (searchHost != null
                        && searchHost.getVisibility() == View.VISIBLE) {
                    if (Math.abs(dx) > 0 && !tabHasSearch(target)) {
                        searchHost.setTranslationX(dx * 0.9f);
                    } else if (tabHasSearch(target)) {
                        searchHost.setTranslationX(0f);
                    }
                }
            }

            @Override
            public void onRelease(boolean cut, int dir) {
                int next = tab + dir;
                if (cut && next >= 0 && next <= 2 && dir != 0) {
                    selectTab(next, true, dir);
                } else {
                    selectTab(tab, true, 0);
                }
            }
        });
        pager.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l;
            if (w > 0 && w != pageWidth) {
                pageWidth = w;
                FrameLayout.LayoutParams slp =
                        (FrameLayout.LayoutParams) strip.getLayoutParams();
                slp.width = w * 3;
                strip.setLayoutParams(slp);
                for (ScrollView sv : pageScroll) {
                    LinearLayout.LayoutParams lp =
                            (LinearLayout.LayoutParams) sv.getLayoutParams();
                    lp.width = w;
                    sv.setLayoutParams(lp);
                }
                strip.setTranslationX(-tab * pageWidth);
                moveTagPill(tab);
            }
        });
        pagerHost.addView(pager, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // 聚合搜索结果层：盖在 pager 上、搜索条下，分组列三类命中
        searchResultsScroll = new ScrollView(this);
        searchResultsScroll.setFillViewport(true);
        searchResultsScroll.setBackgroundColor(ui.pageBg());
        searchResultsScroll.setVisibility(View.GONE);
        searchResults = ui.column();
        searchResults.setPadding(ui.dp(14), ui.dp(6), ui.dp(14),
                ui.dp(24) + Ui.navBarHeight(this));
        searchResultsScroll.addView(searchResults, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        pagerHost.addView(searchResultsScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        shell.addView(pagerHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        overlay = new FrameLayout(this);
        overlay.setBackgroundColor(ui.pageBg());
        overlay.setVisibility(View.GONE);
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        updateSearchVisibility(false, 0);
        renderAll();
    }

    private void renderAll() {
        renderProviders();
        renderPlugins();
        renderInstalledPage();
        if (searchResultsScroll != null
                && searchResultsScroll.getVisibility() == View.VISIBLE) {
            renderSearchResults();
        }
        updateSearchVisibility(false, 0);
    }

    /**
     * 三 tag 低高度圆角卡：左右边与内容卡片同为 14dp 边距对齐；
     * 选中药丸反色为灰度更高的灰、未选中无底色；药丸四周与大卡
     * 内边留 4dp 间距（卡内 padding），不贴边。
     */
    private View buildTags() {
        FrameLayout track = new FrameLayout(this);
        track.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_LOWEST), 16));
        int p = ui.dp(4);
        track.setPadding(p, p, p, p);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
        tlp.setMargins(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(2));
        track.setLayoutParams(tlp);
        track.setContentDescription("供应商插件已安装标签卡");

        tagPill = new View(this);
        // 灰度更高的选中药丸：比卡面深两档的灰，不用主色
        tagPill.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12));
        track.addView(tagPill, new FrameLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout labels = ui.row();
        String[] names = {"供应商", "插件", "已安装"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = ui.text(names[i], 14, M3.ON_SURFACE, true);
            t.setGravity(Gravity.CENTER);
            t.setContentDescription(names[i] + "标签");
            t.setOnClickListener(v -> selectTab(idx, true,
                    idx > tab ? 1 : idx < tab ? -1 : 0));
            tagLabels[i] = t;
            labels.addView(t, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        track.addView(labels, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        track.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int inner = (r - l) - track.getPaddingLeft() - track.getPaddingRight();
            if (inner > 0) {
                FrameLayout.LayoutParams lp =
                        (FrameLayout.LayoutParams) tagPill.getLayoutParams();
                if (lp.width != inner / 3) {
                    lp.width = inner / 3;
                    tagPill.setLayoutParams(lp);
                }
                moveTagPill(tab);
            }
        });
        return track;
    }

    /** tag 药丸位置：pos 0/1/2，拖动时取小数跟手。 */
    private void moveTagPill(float pos) {
        if (tagPill == null) return;
        int w = tagPill.getWidth();
        float clamped = Math.max(0f, Math.min(2f, pos));
        tagPill.setTranslationX(clamped * w);
        for (int i = 0; i < 3; i++) {
            boolean on = Math.round(clamped) == i;
            tagLabels[i].setTextColor(ui.col(on ? M3.ON_SURFACE
                    : M3.ON_SURFACE_VARIANT));
        }
    }

    /**
     * 从插件页跳到供应商页并展开对应订阅账号（相当于在供应商页点了它）。
     * key 用供应商页约定的前缀：psub:<pid>（插件订阅）/ acct:<id>（已登录账号）。
     */
    private void jumpToSupplier(String supplierKey) {
        selectTab(0, true);
        if (supplierKey != null && !supplierKey.isEmpty()) {
            setExpandedSingle(supplierKey);
        }
        renderProviders();
        pageScroll[0].post(this::animateFocusIn);
    }

    /** 插件列表统一按钮（5 态）：安装 / 更新 / 已登录 / 登录 / 工具已安装。尺寸统一 60×31。 */
    private TextView pluginActionButton(int kind, Runnable onClick) {
        // kind: 0 安装(20%黑底) 1 更新(浅绿底) 2 已登录(绿粗字无底)
        //       3 登录(20%黑底) 4 工具已安装(绿粗字无底，点击不响应)
        String text;
        int fg;
        int bg;
        switch (kind) {
            case 1:
                text = "↑更新"; fg = 0xFF1B7A4B; bg = 0xFFE3F4EA; break;
            case 2:
                text = "✓已登录"; fg = 0xFF1B7A4B; bg = 0; break;
            case 3:
                text = "登录"; fg = ui.col(M3.ON_SURFACE); bg = 0x33000000; break;
            case 4:
                text = "✓已安装"; fg = 0xFF1B7A4B; bg = 0; break;
            case 0:
            default:
                text = "↓安装"; fg = ui.col(M3.ON_SURFACE); bg = 0x33000000; break;
        }
        TextView b = ui.textColor(text, 12, fg, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, 0, 0, 0);
        if (bg != 0) b.setBackground(ui.round(bg, 999));
        b.setContentDescription(text);
        if (kind != 4 && onClick != null) b.setOnClickListener(v -> onClick.run());
        b.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(60), ui.dp(31)));
        return b;
    }

    private void selectTab(int next, boolean animate) {
        selectTab(next, animate, next > tab ? 1 : next < tab ? -1 : 0);
    }

    private void selectTab(int next, boolean animate, int slideDir) {
        int prev = tab;
        tab = Math.max(0, Math.min(2, next));
        float targetX = -tab * pageWidth;
        if (animate && pageWidth > 0) {
            strip.animate().translationX(targetX).setDuration(240)
                    .setInterpolator(Motion.fastOutSlowIn()).start();
            final float from = tagPill.getWidth() > 0
                    ? tagPill.getTranslationX() / tagPill.getWidth() : prev;
            android.animation.ValueAnimator va =
                    android.animation.ValueAnimator.ofFloat(from, tab);
            va.setDuration(240);
            va.setInterpolator(Motion.fastOutSlowIn());
            va.addUpdateListener(a -> moveTagPill((Float) a.getAnimatedValue()));
            va.start();
        } else {
            strip.setTranslationX(targetX);
            moveTagPill(tab);
        }
        // 搜索条显隐：与主页用量↔账号筛选条同一套——横滑进出 +
        // 高度 240ms 同步收放，布局连续变化不跳。
        updateSearchVisibility(animate, slideDir);
    }

    /** 已安装真实数量：只算已安装插件（插件页安装 + 手动/本地安装）。 */
    private int installedCount() {
        return installedPlugins().size();
    }

    private boolean tabHasSearch(int which) {
        if (which < 0 || which > 2) return true;
        return which != 2 || installedCount() >= 6;
    }

    private void updateSearchVisibility(boolean animate, int slideDir) {
        if (searchHost == null) return;
        boolean show = tabHasSearch(tab);
        boolean visible = searchHost.getVisibility() == View.VISIBLE
                && searchHost.getHeight() > 0;
        if (show == visible && searchHost.getTranslationX() == 0f) {
            if (!show) {
                searchHost.setVisibility(View.GONE);
                ViewGroup.LayoutParams lp = searchHost.getLayoutParams();
                lp.height = 0;
                searchHost.setLayoutParams(lp);
            }
            return;
        }
        if (!animate || pageWidth <= 0) {
            searchHost.animate().cancel();
            searchHost.setTranslationX(0f);
            ViewGroup.LayoutParams lp = searchHost.getLayoutParams();
            lp.height = show ? ViewGroup.LayoutParams.WRAP_CONTENT : 0;
            searchHost.setLayoutParams(lp);
            searchHost.setVisibility(show ? View.VISIBLE : View.GONE);
            return;
        }
        searchHost.animate().cancel();
        if (show) {
            searchHost.setVisibility(View.VISIBLE);
            if (slideDir != 0) {
                searchHost.setTranslationX(slideDir * pageWidth);
                searchHost.animate().translationX(0f).setDuration(240)
                        .setInterpolator(Motion.fastOutSlowIn()).start();
            } else {
                searchHost.setTranslationX(0f);
            }
            animateSearchHeight(true);
        } else {
            if (slideDir != 0) {
                final View host = searchHost;
                searchHost.animate().translationX(-slideDir * pageWidth)
                        .setDuration(240)
                        .setInterpolator(Motion.fastOutSlowIn())
                        .withEndAction(() -> host.setTranslationX(0f))
                        .start();
            }
            animateSearchHeight(false);
        }
    }

    /** 主页 animateFilterHeight 同款：高度 240ms 收放，不占位跳变。 */
    private void animateSearchHeight(boolean show) {
        final ViewGroup.LayoutParams lp = searchHost.getLayoutParams();
        int target;
        if (show) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            searchHost.setLayoutParams(lp);
            searchHost.setVisibility(View.VISIBLE);
            searchHost.measure(View.MeasureSpec.makeMeasureSpec(
                            pageWidth > 0 ? pageWidth
                                    : getResources().getDisplayMetrics().widthPixels,
                            View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(
                            0, View.MeasureSpec.UNSPECIFIED));
            target = searchHost.getMeasuredHeight();
            lp.height = 0;
            searchHost.setLayoutParams(lp);
        } else {
            target = 0;
        }
        final int from = Math.max(0, searchHost.getHeight());
        if (from == target) {
            lp.height = show ? ViewGroup.LayoutParams.WRAP_CONTENT : 0;
            searchHost.setLayoutParams(lp);
            if (!show) searchHost.setVisibility(View.GONE);
            return;
        }
        android.animation.ValueAnimator a =
                android.animation.ValueAnimator.ofInt(from, target);
        a.setDuration(240);
        a.setInterpolator(Motion.fastOutSlowIn());
        a.addUpdateListener(an -> {
            lp.height = (Integer) an.getAnimatedValue();
            searchHost.setLayoutParams(lp);
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator an) {
                lp.height = show ? ViewGroup.LayoutParams.WRAP_CONTENT : 0;
                searchHost.setLayoutParams(lp);
                if (!show) searchHost.setVisibility(View.GONE);
            }
        });
        a.start();
    }

    /** 聚合搜索条：悬浮固定在 tag 下、列表上，低高度 40dp。 */
    private View buildSearchHost() {
        searchHost = ui.column();
        searchHost.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(2));
        searchBox = new EditText(this);
        searchBox.setHint("搜索供应商 / 插件 / 已安装，或粘贴地址 + Key");
        searchBox.setContentDescription("聚合搜索");
        searchBox.setSingleLine(true);
        searchBox.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13.5f));
        searchBox.setTextColor(ui.col(M3.ON_SURFACE));
        searchBox.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        searchBox.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 999,
                ui.col(M3.OUTLINE_VARIANT), 1));
        searchBox.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8));
        searchBox.setMinHeight(ui.dp(40));
        searchBox.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        searchBox.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override
            public void afterTextChanged(Editable s) {
                String text = s.toString();
                if (text.length() > 24) {
                    PasteParse.Draft d = PasteParse.parse(text);
                    if (d != null && (!d.baseUrl.isEmpty() || !d.key.isEmpty())) {
                        searchBox.setText("");
                        openProviderForm(null, d, null);
                        return;
                    }
                }
                boolean searching = !text.trim().isEmpty();
                searchResultsScroll.setVisibility(
                        searching ? View.VISIBLE : View.GONE);
                if (searching) renderSearchResults();
            }
        });
        searchHost.addView(searchBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(40)));
        return searchHost;
    }

    private String query() {
        return searchBox == null ? ""
                : searchBox.getText().toString().trim().toLowerCase(Locale.US);
    }

    /** 旧调用兼容：各页过滤统一走聚合搜索词。 */
    private String query(int which) {
        return query();
    }

    // ------------------------------------------------------------------
    // 子页（表单 / 登录 / 详情）：从右推入，返回逐层退
    // ------------------------------------------------------------------

    private void pushOverlay(String title, View content) {
        overlayStack.add(() -> showOverlay(title, content));
        showOverlay(title, content);
    }

    private void showOverlay(String title, View content) {
        overlay.removeAllViews();
        LinearLayout shell = ui.column();
        shell.setPadding(0, Ui.statusBarHeight(this), 0, 0);
        LinearLayout titleRow = ui.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(ui.dp(8), ui.dp(10), ui.dp(16), ui.dp(4));
        TextView back = ui.text("‹", 26, M3.ON_SURFACE, false);
        back.setGravity(Gravity.CENTER);
        back.setContentDescription("返回");
        back.setMinWidth(ui.dp(48));
        back.setMinHeight(ui.dp(48));
        ui.clickable(back, ui.round(0, 24));
        back.setOnClickListener(v -> popOverlay());
        titleRow.addView(back);
        TextView t = ui.text(title, 21, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(t, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        shell.addView(titleRow);
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout page = ui.column();
        page.setPadding(ui.dp(14), ui.dp(10), ui.dp(14),
                ui.dp(24) + Ui.navBarHeight(this));
        // 返回上一层子页时 content 还挂在旧壳上，先摘下来再挂，避免崩溃
        if (content.getParent() instanceof ViewGroup) {
            ((ViewGroup) content.getParent()).removeView(content);
        }
        page.addView(content);
        sv.addView(page, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        shell.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        overlay.addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setVisibility(View.VISIBLE);
        int w = getResources().getDisplayMetrics().widthPixels;
        overlay.setTranslationX(w * 0.35f);
        overlay.setAlpha(0.6f);
        overlay.animate().translationX(0f).alpha(1f).setDuration(220)
                .setInterpolator(Motion.fastOutSlowIn()).start();
    }

    private void popOverlay() {
        if (overlayStack.isEmpty()) return;
        overlayStack.remove(overlayStack.size() - 1);
        if (overlayStack.isEmpty()) {
            overlay.animate().translationX(
                            getResources().getDisplayMetrics().widthPixels * 0.35f)
                    .alpha(0.6f).setDuration(180)
                    .setInterpolator(Motion.fastOutSlowIn())
                    .withEndAction(() -> {
                        overlay.setVisibility(View.GONE);
                        overlay.setTranslationX(0f);
                        overlay.setAlpha(1f);
                        overlay.removeAllViews();
                    }).start();
        } else {
            overlayStack.get(overlayStack.size() - 1).run();
        }
    }

    private void closeOverlays() {
        overlayStack.clear();
        overlay.setVisibility(View.GONE);
        overlay.removeAllViews();
    }

    // ------------------------------------------------------------------
    // 通用小件
    // ------------------------------------------------------------------

    private void bg(Runnable r) {
        Thread t = new Thread(() -> {
            try {
                r.run();
            } catch (Throwable ignored) {
                // 后台任务各自处理错误；这里只兜底不崩
            }
        }, "magpie-add-page");
        t.setDaemon(true);
        t.start();
    }

    private void onUi(Runnable r) {
        if (destroyed || isFinishing()) return;
        runOnUiThread(() -> {
            if (!destroyed && !isFinishing()) r.run();
        });
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    /** 核心错误原文 → 人话：类名/包名永不上界面。 */
    private static String human(MagpieApi.Result r) {
        String s = r == null ? "核心未响应" : r.detail();
        if (s == null || s.trim().isEmpty()) s = "操作没完成，请重试";
        if (s.contains("com.magpie") || s.contains("Exception")
                || s.contains("java.")) {
            return "核心返回的数据没读懂，请重试；若反复出现，先重启网关再试。";
        }
        String low = s.toLowerCase(Locale.US);
        if (low.contains("invalid http") || low.contains("unable to resolve")
                || low.contains("failed to connect") || low.contains("connect")
                || low.contains("timeout") || low.contains("timed out")
                || low.contains("eof") || low.contains("reset")) {
            return "连不上核心（网关可能没在运行），先确认网关状态再重试。";
        }
        return s.trim();
    }

    private LinearLayout card() {
        LinearLayout c = SheetKit.whiteCard(this, ui);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(8);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView section(String s) {
        TextView t = ui.text(s, 13, M3.ON_SURFACE_VARIANT, true);
        t.setLayoutParams(ui.matchWrap(16));
        t.setPadding(ui.dp(4), 0, 0, 0);
        return t;
    }

    private TextView note(String s) {
        TextView t = ui.text(s, 12, M3.ON_SURFACE_VARIANT, false);
        t.setLayoutParams(ui.matchWrap(6));
        t.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        return t;
    }

    private View stateCard(String title, String sub, String action, Runnable onAction) {
        LinearLayout c = card();
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        box.addView(ui.text(title, 15, M3.ON_SURFACE, true));
        if (sub != null && !sub.isEmpty()) {
            TextView s = ui.text(sub, 12.5f, M3.ON_SURFACE_VARIANT, false);
            s.setLayoutParams(ui.matchWrap(4));
            box.addView(s);
        }
        if (action != null && onAction != null) {
            TextView b = primaryButton(action, onAction);
            LinearLayout.LayoutParams lp = ui.matchWrap(12);
            b.setLayoutParams(lp);
            box.addView(b);
        }
        c.addView(box);
        return c;
    }

    private View loadingCard(String s) {
        LinearLayout c = card();
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        ProgressBar pb = new ProgressBar(this);
        row.addView(pb, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
        TextView t = ui.text(s, 13.5f, M3.ON_SURFACE_VARIANT, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = ui.dp(12);
        row.addView(t, lp);
        c.addView(row);
        return c;
    }

    private TextView primaryButton(String s, Runnable onClick) {
        TextView b = ui.text(s, 15, M3.ON_PRIMARY, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(ui.dp(48));
        b.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
        ui.clickable(b, ui.round(ui.col(M3.PRIMARY), 999));
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private TextView ghostButton(String s, Runnable onClick) {
        TextView b = ui.text(s, 13.5f, M3.PRIMARY, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(ui.dp(48));
        b.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        ui.clickable(b, ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 999,
                ui.col(M3.OUTLINE_VARIANT), 1));
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private View iconTile(int res, String name) {
        return iconTile(res, name, "");
    }

    /**
     * 图标块：优先本地资源 → 内核图标接口（file:hash / http(s)）→ 首字母兜底。
     * 核心不直接下发图片，icon 字段是 `file:<hash>`（→ /api/icons/<hash>）
     * 或内置名（本地资源），原始 http(s) URL 才直接取。
     */
    private View iconTile(int res, String name, String iconField) {
        if (res != 0) {
            ImageView iv = new ImageView(this);
            iv.setImageResource(res);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(38), ui.dp(38)));
            return iv;
        }
        String icon = iconField == null ? "" : iconField.trim();
        if (!icon.isEmpty() && (icon.startsWith("file:") || icon.startsWith("http"))) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(38), ui.dp(38)));
            iv.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 11));
            loadIconInto(iv, icon, name);
            return iv;
        }
        TextView t = ui.text(ProviderIcons.initial(name), 16,
                M3.ON_PRIMARY_CONTAINER, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 11));
        t.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(38), ui.dp(38)));
        return t;
    }

    /** 从供应商列表里找某个 agent 的 icon 字段（订阅行用）。 */
    private String iconOfAgent(String agent) {
        for (JSONObject p : addedProviders()) {
            if (agent.equals(str(p, "preset")) || agent.equals(str(p, "id"))
                    || agent.equals(str(p.optJSONObject("account"), "agent"))) {
                String ic = str(p, "icon");
                if (!ic.isEmpty()) return ic;
            }
        }
        for (JSONObject p : objects(arr(catalog, "presets"))) {
            if (agent.equals(str(p, "id"))) {
                String ic = str(p, "icon");
                if (!ic.isEmpty()) return ic;
            }
        }
        return "";
    }

    /** 异步取内核图标：file:hash → /api/icons/hash；http(s) 直连。失败静默留底色。 */
    private void loadIconInto(ImageView iv, String icon, String name) {
        final String url = icon.startsWith("file:")
                ? "/api/icons/" + icon.substring(5)
                : icon.startsWith("http") ? icon : "";
        if (url.isEmpty()) return;
        bg(() -> {
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                        new java.net.URL(icon.startsWith("http") ? url
                                : MagpieApi.base(this) + url).openConnection();
                // 内核图标接口要带 web key（和 MagpieApi 其它请求一致）
                c.setRequestProperty("Cookie", MagpieApi.cookie(this));
                c.setConnectTimeout(6000);
                c.setReadTimeout(8000);
                int code = c.getResponseCode();
                if (code != 200) return;
                byte[] bytes = readAllBytes(c.getInputStream());
                final android.graphics.Bitmap bm =
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bm == null) return;
                runOnUiThread(() -> {
                    if (iv.isAttachedToWindow()) iv.setImageBitmap(bm);
                });
            } catch (Throwable ignored) {
            }
        });
    }

    private byte[] readAllBytes(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }

    /** 列表行：图标 + 标题/副标题 + 右侧动作；整行可点，最小高 56dp。 */
    /**
     * 带小标签的列表行：标题后面依次追加「已关闭 / 套餐 / 🈶封号风险」等真实标签。
     * 标签来自接口/静态表，不编造；只加有值的。
     */
    private View taggedRow(View icon, String title, String sub, View trailing,
                           Runnable onClick, String[] tags) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        row.setMinimumHeight(ui.dp(56));
        ui.clickable(row, ui.round(0, 12));
        if (icon != null) row.addView(icon);
        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(12);
        row.addView(texts, tlp);
        // 标题 + 小标签同一行
        LinearLayout titleRow = ui.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = ui.text(title, 14.5f, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(t);
        if (tags != null) {
            for (String tag : tags) {
                if (tag == null || tag.isEmpty()) continue;
                TextView chip = ui.text(tag, 10.5f, M3.ON_SURFACE_VARIANT, false);
                chip.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 999));
                chip.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
                LinearLayout.LayoutParams clp = ui.wrap();
                clp.leftMargin = ui.dp(6);
                titleRow.addView(chip, clp);
            }
        }
        texts.addView(titleRow);
        if (sub != null && !sub.isEmpty()) {
            TextView st = ui.text(sub, 12, M3.ON_SURFACE_VARIANT, false);
            st.setMaxLines(2);
            st.setEllipsize(TextUtils.TruncateAt.END);
            st.setLayoutParams(ui.matchWrap(2));
            texts.addView(st);
        }
        if (trailing != null) {
            // 保留按钮自己设的尺寸（如 loginButton 的 60×40），
            // 别用新 WRAP_CONTENT 覆盖——否则按钮被撑成又高又宽的大胶囊。
            LinearLayout.LayoutParams trlp = trailing.getLayoutParams() instanceof LinearLayout.LayoutParams
                    ? (LinearLayout.LayoutParams) trailing.getLayoutParams()
                    : new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            trlp.leftMargin = ui.dp(8);
            row.addView(trailing, trlp);
        }
        if (onClick != null) row.setOnClickListener(v -> onClick.run());
        return row;
    }

    /** 已登录供应商标题后的小标签：已关闭（off）/套餐/有封号风险。 */
    private String[] statusTags(String[] sub, List<JSONObject> mine) {
        List<String> out = new ArrayList<>();
        boolean off = false;
        for (JSONObject p : mine) {
            if (p.optBoolean("off")) { off = true; break; }
        }
        if (off) out.add("已关闭");
        if (sub != null) {
            if (!sub[2].isEmpty()) out.add("套餐");
            if ("1".equals(sub[5])) out.add("🈶封号风险");
        }
        return out.toArray(new String[0]);
    }

    /** 自定义入口的紧凑行：46dp 高、图标 30dp、标题 13.5sp、副标题 11.5sp。 */
    private View compactRow(View icon, CharSequence title, String sub, View trailing,
                            Runnable onClick) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        row.setMinimumHeight(ui.dp(46));
        ui.clickable(row, ui.round(0, 10));
        if (icon != null) row.addView(icon);
        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(10);
        row.addView(texts, tlp);
        TextView t = ui.text(title.toString(), 13.5f, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView st = ui.text(sub, 11.5f, M3.ON_SURFACE_VARIANT, false);
            st.setMaxLines(1);
            st.setEllipsize(TextUtils.TruncateAt.END);
            st.setLayoutParams(ui.matchWrap(1));
            texts.addView(st);
        }
        if (trailing != null) {
            LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            trlp.leftMargin = ui.dp(6);
            row.addView(trailing, trlp);
        }
        if (onClick != null) row.setOnClickListener(v -> onClick.run());
        return row;
    }

    /** 自定义入口的紧凑图标块（30dp）。 */
    private View compactIconTile(String label) {
        TextView t = ui.text(label, 14, M3.ON_PRIMARY_CONTAINER, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 9));
        t.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));
        return t;
    }

    private View listRow(View icon, CharSequence title, String sub, View trailing,
                         Runnable onClick) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        row.setMinimumHeight(ui.dp(56));
        ui.clickable(row, ui.round(0, 12));
        if (icon != null) row.addView(icon);
        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(12);
        row.addView(texts, tlp);
        TextView t = ui.text(title.toString(), 14.5f, M3.ON_SURFACE, true);
        t.setText(title);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = ui.text(sub, 12, M3.ON_SURFACE_VARIANT, false);
            s.setMaxLines(2);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setLayoutParams(ui.matchWrap(2));
            texts.addView(s);
        }
        if (trailing != null) {
            // 保留按钮自己设的尺寸（如 loginButton 的 60×40），
            // 别用新 WRAP_CONTENT 覆盖——否则按钮被撑成又高又宽的大胶囊。
            LinearLayout.LayoutParams trlp = trailing.getLayoutParams() instanceof LinearLayout.LayoutParams
                    ? (LinearLayout.LayoutParams) trailing.getLayoutParams()
                    : new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            trlp.leftMargin = ui.dp(8);
            row.addView(trailing, trlp);
        }
        if (onClick != null) row.setOnClickListener(v -> onClick.run());
        return row;
    }

    private TextView chevron() {
        return ui.text("›", 18, M3.ON_SURFACE_VARIANT, false);
    }

    private EditText field(String hint, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(!password);
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(14));
        e.setTextColor(ui.col(M3.ON_SURFACE));
        e.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        e.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        int p = ui.dp(12);
        e.setPadding(p, p, p, p);
        e.setMinHeight(ui.dp(48));
        e.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : 0));
        return e;
    }

    private View fieldRow(String label, EditText input) {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        TextView l = ui.text(label, 12.5f, M3.ON_SURFACE_VARIANT, true);
        box.addView(l);
        input.setLayoutParams(ui.matchWrap(6));
        box.addView(input);
        return box;
    }

    private void confirm(String title, String msg, String ok, Runnable onOk) {
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(title).setMessage(msg)
                .setPositiveButton(ok, (d, w) -> onOk.run())
                .setNegativeButton("取消", null)
                .create();
        Ui.style(this, dlg);
        dlg.show();
    }

    /**
     * 移除供应商确认（图：标题「移除 X?」+ 说明 + 红色「移除」按钮）。
     * 删除后该账号会从第一栏目/账号池一起消失。
     */
    private void confirmRemoveProvider(final String name, final String id) {
        // 图里的样子：标题 + 说明正文 + 取消/红色移除。
        // 文字用自定义 view（setMessage 在本项目主题下不显示）；按钮仍用 Builder
        // 的标准按钮（已验证点击正常），show 时把「移除」染成红色。
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(10));
        box.addView(ui.text("移除 " + name + "?", 18, M3.ON_SURFACE, true));
        TextView msg = ui.text(
                "这将删除它的已保存配置。使用它的 Agent 可能切换到其他供应商或默认模型。",
                13, M3.ON_SURFACE_VARIANT, false);
        msg.setLayoutParams(ui.matchWrap(12));
        box.addView(msg);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", (d, w) -> doRemoveProvider(id, name))
                .create();
        // 按钮染色单独放 show 回调（只动按钮、不动窗口，不会再跳）；
        // 窗口背景/宽度由 showDialogNoJump 在 show 前设好。
        dlg.setOnShowListener(d -> {
            try {
                android.widget.Button pos = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
                if (pos != null) {
                    pos.setBackground(ui.round(0xFFE57373, 10));
                    pos.setTextColor(0xFFFFFFFF);
                    pos.setMinHeight(ui.dp(44));
                }
            } catch (Throwable ignored) {
            }
        });
        dlg.setCanceledOnTouchOutside(false);
        showDialogNoJump(dlg);
    }

    /** 调核心批量删除接口 POST /api/providers/delete {ids:[...]}（正确口径）。 */
    private void doRemoveProvider(String id, String name) {
        bg(() -> {
            JSONObject body = new JSONObject();
            try { body.put("ids", new org.json.JSONArray().put(id)); }
            catch (Exception ignored) { }
            MagpieApi.Result r = MagpieApi.post(this, "/api/providers/delete",
                    body.toString(), MagpieApi.WRITE_MS);
            onUi(() -> {
                toast(r.ok() ? "已移除 " + name : "移除失败：" + human(r));
                loadCatalog();
                loadPlugins();
            });
        });
    }

    /**
     * 无跳动地弹窗：窗口背景/宽度在 show 之前设好（create() 后 window 已存在），
     * 避免 setOnShowListener 里改背景导致 show 后重新测量；同时收焦点/键盘防底层重排。
     */
    private void showDialogNoJump(AlertDialog dlg) {
        View focus = getCurrentFocus();
        if (focus != null) focus.clearFocus();
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(
                    focus == null ? dlg.getWindow() == null ? null
                            : dlg.getWindow().getDecorView().getWindowToken()
                            : focus.getWindowToken(), 0);
        } catch (Throwable ignored) { }
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(ui.dialogBg());
            dlg.getWindow().setDimAmount(0.5f);
            int w = Math.round(getResources().getDisplayMetrics().widthPixels * 0.9f);
            dlg.getWindow().setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    private void openUrl(String url) {
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            toast("链接打不开：" + url);
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toast("链接没打开，可复制到浏览器：" + url);
        }
    }

    private void copyText(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            toast("已复制");
        }
    }

    private static String str(JSONObject o, String k) {
        return o == null ? "" : o.optString(k, "").trim();
    }

    private static JSONArray arr(JSONObject o, String k) {
        JSONArray a = o == null ? null : o.optJSONArray(k);
        return a == null ? new JSONArray() : a;
    }

    private static List<JSONObject> objects(JSONArray a) {
        List<JSONObject> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(o);
            }
        }
        return out;
    }

    private static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                String s = a.optString(i, "").trim();
                if (!s.isEmpty()) out.add(s);
            }
        }
        return out;
    }

    private static boolean hit(String q, String... fields) {
        if (q.isEmpty()) return true;
        for (String f : fields) {
            if (f != null && f.toLowerCase(Locale.US).contains(q)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 统一行规范（供应商 / 插件 / 已安装三页共用）
    // ------------------------------------------------------------------

    /** 紧凑小按钮：展开区专用，不再用 48dp 大按钮撑高。 */
    /** 行尾动作按钮：和 ON/OFF 开关同尺寸（60×40dp），不再是大胶囊。 */
    private TextView toggleSizeButton(String s, boolean primary, Runnable onClick) {
        TextView b = ui.text(s, 12, primary ? M3.ON_PRIMARY : M3.PRIMARY, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, 0, 0, 0);
        ui.clickable(b, primary ? ui.round(ui.col(M3.PRIMARY), 999)
                : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 999,
                ui.col(M3.OUTLINE_VARIANT), 1));
        b.setContentDescription(s);
        b.setOnClickListener(v -> onClick.run());
        // 和开关的「实际渲染尺寸」对齐：ToggleSwitch.onMeasure 把 View 测成
        // 轨道 54×29 + 2 = 56×31dp，不是 LayoutParams 写的 60×40。
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ui.dp(56), ui.dp(31)));
        return b;
    }

    private TextView compactButton(String s, boolean primary, Runnable onClick) {
        TextView b = ui.text(s, 13, primary ? M3.ON_PRIMARY : M3.PRIMARY, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(ui.dp(36));
        b.setMinWidth(ui.dp(52));
        b.setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7));
        ui.clickable(b, primary ? ui.round(ui.col(M3.PRIMARY), 999)
                : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 999,
                ui.col(M3.OUTLINE_VARIANT), 1));
        b.setContentDescription(s);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private EditText compactField(String hint, boolean password) {
        EditText e = field(hint, password);
        e.setMinHeight(ui.dp(40));
        e.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13.5f));
        return e;
    }

    /**
     * 横滚标签行容器：触摸期间禁止父级（整页 SwipePager）拦截，
     * 触摸结束才恢复。所有页面的横滚行统一走这里（展开 chips、
     * 插件种类/来源条、模型抽屉、表单、手动安装等）。
     */
    private static final class GuardedHScroll extends HorizontalScrollView {
        GuardedHScroll(android.content.Context ctx) { super(ctx); }

        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) {
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            }
            boolean handled = super.dispatchTouchEvent(e);
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
            }
            return handled;
        }
    }

    private View guardedHScroll(View content) {
        GuardedHScroll h = new GuardedHScroll(this);
        h.setHorizontalScrollBarEnabled(false);
        h.setClipToPadding(false);
        h.setPadding(ui.dp(14), 0, ui.dp(14), 0);
        h.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        h.setFocusable(false);
        h.setContentDescription("横滚标签行");
        if (content.getParent() instanceof ViewGroup) {
            ((ViewGroup) content.getParent()).removeView(content);
        }
        h.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return h;
    }

    /** 横排小标按钮行（可滑动）：说明/添加账号/模型设置/删除插件等。 */
    private View chipRow(List<TextView> chips) {
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(2), ui.dp(12), ui.dp(8));
        for (int i = 0; i < chips.size(); i++) {
            LinearLayout.LayoutParams lp = ui.wrap();
            if (i > 0) lp.leftMargin = ui.dp(8);
            row.addView(chips.get(i), lp);
        }
        View hsv = guardedHScroll(row);
        hsv.setPadding(0, 0, ui.dp(12), 0);
        return hsv;
    }

    // ------------------------------------------------------------------
    // 聚焦卡


    // ------------------------------------------------------------------
    // 聚焦卡：单展开 + 独立成卡 + 分开/回收动画
    // ------------------------------------------------------------------

    private static final class GroupItem {
        final String key;
        final View view;
        GroupItem(String key, View view) { this.key = key; this.view = view; }
    }

    private GroupItem groupItem(String key, View view) {
        return new GroupItem(key, view);
    }

    /**
     * 一组列表项的排版：没展开时一张分组卡（分割线相连）；
     * 有展开项时它独立成聚焦卡，上下分割线隐藏、上下卡片各自闭合，
     * 聚焦卡与上下卡之间留出分离间距。
     */
    private void addGroup(LinearLayout list, List<GroupItem> items) {
        int openIdx = -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).key != null && expanded.contains(items.get(i).key)) {
                openIdx = i;
                break;
            }
        }
        if (openIdx < 0) {
            LinearLayout c = card();
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) c.addView(SheetKit.divider(this, ui));
                c.addView(items.get(i).view);
            }
            list.addView(c);
            return;
        }
        if (openIdx > 0) {
            LinearLayout before = card();
            for (int i = 0; i < openIdx; i++) {
                if (i > 0) before.addView(SheetKit.divider(this, ui));
                before.addView(items.get(i).view);
            }
            list.addView(before);
        }
        LinearLayout focus = card();
        LinearLayout.LayoutParams flp = (LinearLayout.LayoutParams) focus.getLayoutParams();
        flp.topMargin = ui.dp(14);
        flp.bottomMargin = ui.dp(6);
        focus.setLayoutParams(flp);
        focus.setElevation(ui.dp(3));
        focus.setContentDescription("聚焦卡片 " + items.get(openIdx).key);
        focus.addView(items.get(openIdx).view);
        list.addView(focus);
        focusCardRef = focus;
        if (openIdx < items.size() - 1) {
            LinearLayout after = card();
            LinearLayout.LayoutParams alp = (LinearLayout.LayoutParams) after.getLayoutParams();
            alp.topMargin = ui.dp(8);
            after.setLayoutParams(alp);
            for (int i = openIdx + 1; i < items.size(); i++) {
                if (i > openIdx + 1) after.addView(SheetKit.divider(this, ui));
                after.addView(items.get(i).view);
            }
            list.addView(after);
        }
    }

    /**
     * 点行展开/收起的唯一入口：只允许一个展开。
     * 已展开的回收（反向动画）后，新的才独立出来（分开动画）。
     */
    private void toggleExpand(String key, Runnable rerender) {
        if (focusAnimating) return;
        if (expanded.contains(key)) {
            animateCollapse(() -> {
                expanded.remove(key);
                // 点标题收起时也要清登录面板状态：否则残留的非对称登录内容
                // 会一直挂在展开区，必须再点一次右上「收起」才消失。
                loginExpanded.remove(key);
                rerender.run();
            });
        } else if (!expanded.isEmpty()) {
            animateCollapse(() -> {
                expanded.clear();
                expanded.add(key);
                // 切到另一张卡时清掉上一张的登录面板
                loginExpanded.clear();
                rerender.run();
                animateFocusIn();
                ensureQuotas(rerender);
            });
        } else {
            expanded.add(key);
            loginExpanded.clear();
            rerender.run();
            animateFocusIn();
            ensureQuotas(rerender);
        }
    }

    private void setExpandedSingle(String key) {
        expanded.clear();
        if (key != null) expanded.add(key);
    }

    private void openLogin(String key) {
        // 单选展开：先把上次展开的登录面板收掉，再展开这一个。
        // 原来这里误写成 openLogin(key) 自己调自己 → 无限递归 → 点「添加账号」必闪退。
        loginExpanded.clear();
        if (key != null && !key.isEmpty()) {
            loginExpanded.add(key);
        }
        // 只维护状态，渲染交给调用方（避免多点「登录」时同一卡片被画两遍）
    }

    /** 分开动画：聚焦卡上下间距撑开 + 展开区淡入，240ms。 */
    private void animateFocusIn() {
        final View focus = focusCardRef;
        if (focus == null) return;
        focus.post(() -> {
            if (focus.getParent() == null) return;
            final LinearLayout.LayoutParams lp =
                    (LinearLayout.LayoutParams) focus.getLayoutParams();
            final int topTo = ui.dp(14);
            final int bottomTo = ui.dp(6);
            lp.topMargin = ui.dp(8);
            lp.bottomMargin = 0;
            focus.setLayoutParams(lp);
            final View exp = expansionRef;
            if (exp != null && exp.getParent() != null) exp.setAlpha(0f);
            ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(240);
            anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                lp.topMargin = ui.dp(8) + (int) ((topTo - ui.dp(8)) * t);
                lp.bottomMargin = (int) (bottomTo * t);
                focus.setLayoutParams(lp);
                if (exp != null && exp.getParent() != null) exp.setAlpha(t);
            });
            anim.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator a) {
                    lp.topMargin = topTo;
                    lp.bottomMargin = bottomTo;
                    focus.setLayoutParams(lp);
                    if (exp != null) exp.setAlpha(1f);
                }
            });
            anim.start();
        });
    }

    /** 回收动画：间距收回 + 展开区淡出，200ms 后才真正重渲染。 */
    private void animateCollapse(Runnable done) {
        final View focus = focusCardRef;
        if (focus == null || focus.getParent() == null) {
            done.run();
            return;
        }
        focusAnimating = true;
        final LinearLayout.LayoutParams lp =
                (LinearLayout.LayoutParams) focus.getLayoutParams();
        final int topFrom = lp.topMargin;
        final int bottomFrom = lp.bottomMargin;
        final View exp = expansionRef;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(200);
        anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            lp.topMargin = topFrom + (int) ((ui.dp(8) - topFrom) * t);
            lp.bottomMargin = (int) (bottomFrom * (1f - t));
            focus.setLayoutParams(lp);
            if (exp != null && exp.getParent() != null) exp.setAlpha(1f - t);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                focusAnimating = false;
                done.run();
            }
            @Override public void onAnimationCancel(Animator a) {
                focusAnimating = false;
                done.run();
            }
        });
        anim.start();
    }

    /**
     * 展开时才读额度（慢接口不拖已安装页）：先用核心缓存秒显，
     * 再后台拉新值回来重渲染当前页。60 秒内不重复拉。
     */
    private void ensureQuotas(Runnable rerender) {
        if (quotasLoading) return;
        if (quotas != null && System.currentTimeMillis() - quotasAt < 60_000) return;
        MagpieApi.Result cached = MagpieApi.cached(this, "/api/usage/quotas");
        if (cached != null && cached.ok() && cached.array() != null && cached.array().length() > 0) {
            quotas = QuotaCache.merge(cached.array());
        }
        quotasLoading = true;
        bg(() -> {
            MagpieApi.Result r = MagpieApi.quotas(this);
            onUi(() -> {
                quotasLoading = false;
                if (r.ok() && r.array() != null) {
                    quotas = QuotaCache.merge(r.array());
                    quotasAt = System.currentTimeMillis();
                    if (!expanded.isEmpty()) rerender.run();
                }
            });
        });
    }

    private JSONObject providerById(String id) {
        for (JSONObject p : addedProviders()) {
            if (id.equals(str(p, "id"))) return p;
        }
        return null;
    }

    private List<JSONObject> providersForPreset(String presetId) {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject p : addedProviders()) {
            if (presetId.equals(str(p, "preset")) || presetId.equals(str(p, "id"))) {
                out.add(p);
            }
        }
        return out;
    }

    private List<JSONObject> providersForAgent(String agent) {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject p : addedProviders()) {
            JSONObject account = p.optJSONObject("account");
            if (account != null && agent.equals(str(account, "agent"))) out.add(p);
        }
        return out;
    }

    private static int accountsOf(JSONObject p) {
        if (p == null) return 0;
        JSONObject account = p.optJSONObject("account");
        int logins = account == null ? 0 : arr(account, "logins").length();
        int keys = arr(p, "keyList").length();
        if (account != null) return Math.max(logins, 1);
        if (keys > 0) return keys;
        JSONObject key = p.optJSONObject("key");
        return key != null && key.optBoolean("set") ? 1 : 0;
    }

    private static int modelsOf(JSONObject p) {
        if (p == null) return 0;
        int exposed = p.optInt("exposed");
        if (exposed > 0) return exposed;
        int n = 0;
        for (JSONObject m : objects(arr(p, "models"))) {
            if (m.optBoolean("on")) n++;
        }
        return n > 0 ? n : arr(p, "models").length();
    }

    /** 已登录备注小文字，统一口径：已登录n个账号 · n个模型。 */
    private static String loggedInRemark(int accounts, int models) {
        return "已登录" + accounts + "个账号 · " + models + "个模型";
    }

    /**
     * ON/OFF 开关（统一启停该供应商/插件下所有账号）。
     * 停用先弹时长弹窗、选了才翻转（拦截器接管点击，开关纹丝不动）；
     * 取消不留任何状态变化。固定 60×40dp 占位，bounds 不跳。
     */
    private ToggleSwitch providerToggle(JSONObject provider, String name) {
        boolean off = provider != null && provider.optBoolean("off");
        ToggleSwitch toggle = new ToggleSwitch(this, ui, !off);
        toggle.setContentDescription(name + "启停开关");
        toggle.setLayoutParams(new LinearLayout.LayoutParams(
                ui.dp(TOGGLE_W_DP), ui.dp(TOGGLE_H_DP)));
        final boolean[] reverting = {false};
        toggle.setToggleInterceptor(target -> {
            if (provider == null) return true;
            if (!target) {
                showDisablePopup(name, false, hours -> {
                    reverting[0] = true;
                    toggle.setChecked(false);
                    reverting[0] = false;
                    setProviderOff(provider, name, true, hours, toggle, reverting);
                });
            } else {
                reverting[0] = true;
                toggle.setChecked(true);
                reverting[0] = false;
                setProviderOff(provider, name, false, 0, toggle, reverting);
            }
            return true;
        });
        return toggle;
    }

    private void setProviderOff(JSONObject provider, String name, boolean off,
                                int hours, ToggleSwitch toggle,
                                boolean[] reverting) {
        String id = str(provider, "id");
        try { provider.put("off", off); } catch (Exception ignored) { }
        // 同步改 catalog 里那份（providerToggle 传入的可能是副本），
        // 让「已停用的订阅」折叠栏第一次就能扫到，不用手动再刷一次页面。
        for (JSONObject cp : addedProviders()) {
            if (id.equals(str(cp, "id"))) {
                try { cp.put("off", off); } catch (Exception ignored) { }
                break;
            }
        }
        JSONObject body = new JSONObject();
        try {
            body.put("id", id);
            if (off && hours > 0) body.put("hours", hours);
        } catch (Exception ignored) { }
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this,
                    "/api/provider/" + (off ? "off" : "on"),
                    body.toString(), MagpieApi.WRITE_MS);
            onUi(() -> {
                if (r.ok()) {
                    toast(off ? (hours > 0
                            ? name + " 已停用，" + durationLabel(hours) + "后自动恢复"
                            : name + " 已停用，直到重新启用")
                            : name + " 已启用");
                    // 停/启后必须重画：该供应商要在「正常订阅」与「已停用折叠栏」
                    // 之间动态移出/移入（loadCatalogQuiet 只换数据不重画）。
                    // 回读成功后重渲染：目录换成核心最新值，栏目移入/移出才准确
                    loadCatalogQuiet(() -> {
                        renderProviders();
                        renderPlugins();
                        renderInstalledPage();
                    });
                    // 先按本地状态画一次，折叠栏立刻出现（不等网络）
                    renderProviders();
                } else {
                    try { provider.put("off", !off); } catch (Exception ignored) { }
                    reverting[0] = true;
                    toggle.setChecked(!off);
                    reverting[0] = false;
                    toast("操作失败：" + human(r));
                }
            });
        });
    }

    private static String durationLabel(int hours) {
        if (hours == 1) return "1小时";
        if (hours == 24) return "1天";
        if (hours == 168) return "7天";
        if (hours == 720) return "30天";
        return hours + "小时";
    }

    /** 停用弹窗：同核心 offfor——标题 + 一排时长按钮（1小时/1天/7天/30天
     *  +直到重新启用），取消是居中的按钮样式。选之前状态不改变。 */
    private void showDisablePopup(String name, boolean plugin,
                                  java.util.function.IntConsumer onPick) {
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(18));
        content.addView(ui.text(plugin ? "停用这个插件直到重新启用"
                : "停用这个供应商直到重新启用", 16, M3.ON_SURFACE, true));
        TextView sub = ui.text(name + " 下所有账号将暂停使用，到时自动恢复。",
                12.5f, M3.ON_SURFACE_VARIANT, false);
        sub.setLayoutParams(ui.matchWrap(6));
        content.addView(sub);
        LinearLayout row = ui.row();
        row.setLayoutParams(ui.matchWrap(14));
        int[] hoursOpts = {1, 24, 168, 720};
        String[] labels = {"1小时", "1天", "7天", "30天"};
        AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < labels.length; i++) {
            final int hours = hoursOpts[i];
            TextView b = compactButton(labels[i], false, () -> {
                if (holder[0] != null) holder[0].dismiss();
                onPick.accept(hours);
            });
            b.setContentDescription("停用" + labels[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ui.dp(40), 1f);
            if (i > 0) lp.leftMargin = ui.dp(8);
            row.addView(b, lp);
        }
        content.addView(row);
        TextView until = compactButton("直到重新启用", false, () -> {
            if (holder[0] != null) holder[0].dismiss();
            onPick.accept(0);
        });
        until.setLayoutParams(ui.matchWrap(10));
        content.addView(until);
        LinearLayout cancelRow = ui.row();
        cancelRow.setGravity(Gravity.CENTER);
        cancelRow.setLayoutParams(ui.matchWrap(14));
        TextView cancel = compactButton("取消", false, () -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        cancel.setMinWidth(ui.dp(128));
        cancel.setContentDescription("取消停用");
        cancelRow.addView(cancel);
        content.addView(cancelRow);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(content)
                .create();
        holder[0] = dlg;
        // 与移除弹窗同一套防跳：show 前设好背景/固定宽度 + 收焦点键盘，
        // 不再用 Ui.style(show 后才改背景) 和 show 后才 setLayout。
        showDialogNoJump(dlg);
    }

    /** 静默回读 catalog：只换数据不整表重建（开关跳动根因修复）。 */
    private void loadCatalogQuiet() {
        loadCatalogQuiet(null);
    }

    /** 静默回读目录；成功后若有回调则重渲染（停/启后动态移栏用）。 */
    private void loadCatalogQuiet(Runnable after) {
        bg(() -> {
            MagpieApi.Result r = MagpieApi.providersFull(this);
            onUi(() -> {
                if (r.ok() && r.json() != null
                        && arr(r.json(), "presets").length() > 0) {
                    catalog = r.json();
                    catalogError = null;
                }
                if (after != null) after.run();
            });
        });
    }

    private void loadQuotasQuiet() {
        bg(() -> {
            MagpieApi.Result r = MagpieApi.quotas(this);
            onUi(() -> {
                if (r.ok() && r.array() != null) quotas = r.array();
            });
        });
    }

    private JSONObject quotaFor(String providerId, String user) {
        for (JSONObject q : objects(quotas)) {
            if (!providerId.equals(str(q, "provider"))) continue;
            if (user == null || user.isEmpty()
                    || user.equals(str(q, "user"))
                    || user.equals(str(q, "alias"))) return q;
        }
        return null;
    }

    /**
     * 展开区第三大行：账号列表容器。数据与样式照主页账号页供应商展开后
     * 的效果（实时汇总头 + 进度条 + 账号卡 + 额度窗口 + 刷新额度），
     * 标题是实时汇总文字，没有全选启用/全部停用。
     * 停用胶囊先弹时长弹窗，选了才变状态；唯一登录账号不显示停用
     * （核心不允许暂停唯一账号，同主页），改显示刷新额度。
     */
    private View accountsBlock(List<JSONObject> providers) {
        LinearLayout box = ui.column();
        box.setContentDescription("账号列表容器");
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        List<JSONObject[]> accounts = new ArrayList<>();
        for (JSONObject p : providers) {
            JSONObject account = p.optJSONObject("account");
            for (JSONObject l : objects(arr(account, "logins"))) {
                accounts.add(new JSONObject[]{p, l, null});
            }
            for (JSONObject k : objects(arr(p, "keyList"))) {
                accounts.add(new JSONObject[]{p, k, k});
            }
            if (account == null && arr(p, "keyList").length() == 0
                    && accountsOf(p) > 0) {
                accounts.add(new JSONObject[]{p, new JSONObject(), new JSONObject()});
            }
        }
        if (accounts.isEmpty()) {
            return box;
        }
        List<JSONObject> quotaCards = quotaCardsFor(providers);
        // 实时汇总头：n个账号 · 总积分 X / Y 积分 + 进度条（同主页口径）
        LinearLayout head = ui.column();
        head.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER), 14));
        head.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        head.setLayoutParams(ui.matchWrap(0));
        String summary;
        if (!quotaCards.isEmpty()) {
            summary = QuotaAgg.totalLine(quotaCards);
        } else if (quotasLoading || quotas == null) {
            summary = accounts.size() + " 个账号 · 额度读取中…";
        } else {
            summary = accounts.size() + " 个账号 · 额度没读到";
        }
        TextView summaryText = ui.text(summary, 12.5f, M3.ON_SURFACE, false);
        summaryText.setContentDescription("账号实时汇总");
        head.addView(summaryText);
        double leftPct = quotaCards.isEmpty() ? -1 : QuotaAgg.headlineLeft(quotaCards);
        if (leftPct >= 0) head.addView(ui.quotaBar(leftPct));
        box.addView(head);

        boolean hasActive = false;
        for (JSONObject[] a : accounts) {
            if (a[1].optBoolean("active")) hasActive = true;
        }
        boolean firstOnMarked = false;
        for (JSONObject[] a : accounts) {
            JSONObject p = a[0];
            JSONObject l = a[1];
            boolean isKey = a[2] != null;
            boolean on = !l.has("on") || l.optBoolean("on");
            String user = str(l, "user");
            String title = str(l, "alias");
            if (title.isEmpty()) title = user;
            if (title.isEmpty()) title = str(l, "seat");
            if (title.isEmpty()) title = str(l, "name");
            if (title.isEmpty()) title = str(l, "masked");
            if (title.isEmpty()) title = isKey ? "API Key" : str(p, "name");
            final String titleF = title;
            boolean preferred = hasActive ? l.optBoolean("active")
                    : (on && !firstOnMarked);
            if (on) firstOnMarked = true;
            JSONObject q = quotaForAccount(p, user, str(l, "alias"));
            box.addView(accountCard(p, l, isKey, titleF, on, preferred, q,
                    accounts.size() == 1, accounts));
        }
        return box;
    }

    private List<JSONObject> quotaCardsFor(List<JSONObject> providers) {
        List<JSONObject> out = new ArrayList<>();
        if (quotas == null) return out;
        Set<String> ids = new HashSet<>();
        for (JSONObject p : providers) ids.add(str(p, "id"));
        for (JSONObject q : objects(quotas)) {
            if (ids.contains(str(q, "provider"))) out.add(q);
        }
        return out;
    }

    private JSONObject quotaForAccount(JSONObject p, String user, String alias) {
        if (quotas == null) return null;
        for (JSONObject q : objects(quotas)) {
            if (!str(p, "id").equals(str(q, "provider"))) continue;
            if ((!user.isEmpty() && user.equals(str(q, "user")))
                    || (!alias.isEmpty() && alias.equals(str(q, "alias")))) return q;
        }
        return null;
    }

    private View accountCard(JSONObject p, JSONObject l, boolean isKey,
                             String title, boolean on, boolean preferred,
                             JSONObject q, boolean onlyAccount,
                             List<JSONObject[]> accounts) {
        LinearLayout card = ui.column();
        card.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER), 18,
                ui.col(M3.OUTLINE_VARIANT), 1));
        card.setPadding(ui.dp(8), ui.dp(10), ui.dp(10), ui.dp(10));
        LinearLayout.LayoutParams clp = ui.matchWrap(6);
        card.setLayoutParams(clp);
        if (!on) card.setAlpha(0.55f);

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView arrow = ui.text("▸", 11, M3.ON_SURFACE_VARIANT, false);
        arrow.setGravity(Gravity.CENTER);
        head.addView(arrow, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        LinearLayout titleBox = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(2);
        head.addView(titleBox, tlp);
        LinearLayout nameRow = ui.row();
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = ui.text(title, 14.5f, M3.ON_SURFACE, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        nameRow.addView(name);
        if (preferred) {
            TextView pref = ui.pill("首选", M3.TERTIARY_CONTAINER,
                    M3.ON_TERTIARY_CONTAINER);
            pref.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(10.5f));
            pref.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
            LinearLayout.LayoutParams plp = ui.wrap();
            plp.leftMargin = ui.dp(6);
            nameRow.addView(pref, plp);
        }
        titleBox.addView(nameRow);
        TextView teaser = ui.text(accountTeaser(q, l, on), 12,
                M3.ON_SURFACE_VARIANT, false);
        teaser.setSingleLine(true);
        teaser.setEllipsize(TextUtils.TruncateAt.END);
        teaser.setLayoutParams(ui.matchWrap(2));
        titleBox.addView(teaser);

        boolean hideToggle = onlyAccount && !isKey;
        TextView pill;
        if (hideToggle) {
            pill = ui.pill("刷新额度", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
            pill.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
            pill.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(12f));
            pill.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            pill.setOnClickListener(v -> refreshQuota(p, str(l, "user"), pill));
        } else {
            pill = accountPill(on);
            final boolean[] stateOn = {on};
            pill.setOnClickListener(v -> {
                if (stateOn[0]) {
                    // 先弹窗选时长，选之前胶囊和状态都不变
                    showDisablePopup(title, false, hours -> {
                        stateOn[0] = false;
                        styleAccountPill(pill, false);
                        card.setAlpha(0.55f);
                        setAccountOff(p, l, isKey, true, hours, () -> {
                            stateOn[0] = true;
                            styleAccountPill(pill, true);
                            card.setAlpha(1f);
                        });
                    });
                } else {
                    stateOn[0] = true;
                    styleAccountPill(pill, true);
                    card.setAlpha(1f);
                    setAccountOff(p, l, isKey, false, 0, () -> {
                        stateOn[0] = false;
                        styleAccountPill(pill, false);
                        card.setAlpha(0.55f);
                    });
                }
            });
        }
        LinearLayout.LayoutParams glp = ui.wrap();
        glp.leftMargin = ui.dp(6);
        head.addView(pill, glp);
        card.addView(head);

        LinearLayout detail = ui.column();
        detail.setVisibility(View.GONE);
        detail.setPadding(ui.dp(22), ui.dp(4), 0, 0);
        if (!hideToggle) {
            LinearLayout bar = ui.row();
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(0, ui.dp(6), 0, ui.dp(2));
            bar.addView(new View(this), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));
            TextView refresh = ui.pill("刷新额度", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
            refresh.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
            refresh.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(12f));
            refresh.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            refresh.setOnClickListener(v -> refreshQuota(p, str(l, "user"), refresh));
            bar.addView(refresh);
            detail.addView(bar);
        }
        buildAccountDetail(q, l, detail);
        if (!preferred && on) {
            TextView first = compactButton("设为首选", false,
                    () -> makeAccountFirst(p, l, isKey, accounts));
            first.setLayoutParams(ui.matchWrap(10));
            detail.addView(first);
        }
        card.addView(detail);
        ui.clickable(head, ui.round(0, 12));
        head.setOnClickListener(v -> {
            boolean open = detail.getVisibility() != View.VISIBLE;
            detail.setVisibility(open ? View.VISIBLE : View.GONE);
            arrow.setText(open ? "▾" : "▸");
            teaser.setVisibility(open ? View.GONE : View.VISIBLE);
        });
        return card;
    }

    private TextView accountPill(boolean on) {
        TextView pill = ui.pill(on ? "停用" : "启用",
                on ? M3.ERROR_CONTAINER : M3.TERTIARY_CONTAINER,
                on ? M3.ON_ERROR_CONTAINER : M3.ON_TERTIARY_CONTAINER);
        pill.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        return pill;
    }

    private void styleAccountPill(TextView pill, boolean on) {
        pill.setText(on ? "停用" : "启用");
        pill.setBackground(ui.round(ui.col(on ? M3.ERROR_CONTAINER
                : M3.TERTIARY_CONTAINER), 999));
        pill.setTextColor(ui.col(on ? M3.ON_ERROR_CONTAINER
                : M3.ON_TERTIARY_CONTAINER));
        pill.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
    }

    private String accountTeaser(JSONObject q, JSONObject l, boolean on) {
        if (!on) return "已停用";
        if (q == null) {
            if (!str(l, "plan").isEmpty()) return str(l, "plan");
            return quotas == null ? "额度读取中…" : "启用中";
        }
        String err = str(q, "error");
        if (!err.isEmpty()) return "读不到：" + (err.length() > 34 ? err.substring(0, 34) + "…" : err);
        StringBuilder sb = new StringBuilder();
        if (!str(q, "balance").isEmpty()) sb.append(str(q, "balance"));
        double worst = 101;
        String worstName = "";
        String usedTotal = "";
        for (JSONObject w : objects(arr(q, "windows"))) {
            if (w.optBoolean("unlimited")) continue;
            double left = 100 - Math.max(0, Math.min(100, NativeData.dec(w, "used")));
            if (left < worst) {
                worst = left;
                worstName = Zh.of(str(w, "name"));
            }
            if (usedTotal.isEmpty() && NativeData.dec(w, "limit") > 0) {
                String unit = Zh.of(str(w, "unit"));
                usedTotal = shortCount(Math.max(0, NativeData.dec(w, "amount")))
                        + " / " + shortCount(NativeData.dec(w, "limit"))
                        + (unit.isEmpty() ? "" : " " + unit);
            }
        }
        if (worst <= 100) {
            if (sb.length() > 0) sb.append(" · ");
            if (!worstName.isEmpty()) sb.append(worstName).append(' ');
            sb.append(NativeData.percent(worst)).append(" 剩余");
        }
        if (!usedTotal.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("已用 ").append(usedTotal);
        }
        if (sb.length() == 0) {
            sb.append(!str(q, "plan").isEmpty() ? Zh.of(str(q, "plan")) : "点开看详情");
        }
        return sb.toString();
    }

    private void buildAccountDetail(JSONObject q, JSONObject l, LinearLayout body) {
        if (q == null) {
            TextView t = ui.text(quotas == null
                    ? "额度读取中，读到后这里会显示套餐和额度窗口。"
                    : "这个账号没有可读的额度窗口（可能只是登录态，也可能是供应商暂时不给数据）。",
                    12, M3.ON_SURFACE_VARIANT, false);
            t.setLayoutParams(ui.matchWrap(8));
            body.addView(t);
            return;
        }
        StringBuilder sub = new StringBuilder();
        if (!str(q, "plan").isEmpty()) sub.append(Zh.of(str(q, "plan")));
        if (!str(q, "until").isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append("到期 ").append(NativeData.stamp(str(q, "until")));
        }
        if (!str(q, "from").isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append("来自 ").append(str(q, "from"));
        }
        if (sub.length() > 0) {
            TextView s = ui.text(sub.toString(), 12, M3.ON_SURFACE_VARIANT, false);
            s.setLayoutParams(ui.matchWrap(4));
            body.addView(s);
        }
        if (!str(q, "error").isEmpty()) {
            TextView e = ui.text(str(q, "error"), 12, M3.ERROR, false);
            e.setLayoutParams(ui.matchWrap(8));
            body.addView(e);
            body.addView(readAtLine(q));
            return;
        }
        double totalLimit = 0;
        String totalUnit = "";
        for (JSONObject w : objects(arr(q, "windows"))) {
            if (w.optBoolean("unlimited") || w.optBoolean("text")) continue;
            double lim = NativeData.dec(w, "limit");
            if (lim > 0) {
                totalLimit += lim;
                if (totalUnit.isEmpty()) totalUnit = Zh.of(str(w, "unit"));
            }
        }
        if (!str(q, "balance").isEmpty() || totalLimit > 0) {
            StringBuilder cap = new StringBuilder();
            if (!str(q, "balance").isEmpty()) {
                cap.append("余额 / 总额度　").append(str(q, "balance"));
                if (totalLimit > 0) {
                    cap.append(" / ").append(shortCount(totalLimit));
                    if (!totalUnit.isEmpty()) cap.append(' ').append(totalUnit);
                }
            } else {
                cap.append("总额度　").append(shortCount(totalLimit));
                if (!totalUnit.isEmpty()) cap.append(' ').append(totalUnit);
            }
            TextView t = ui.text(cap.toString(), 12, M3.ON_SURFACE_VARIANT, false);
            t.setLayoutParams(ui.matchWrap(6));
            body.addView(t);
        }
        List<JSONObject> windows = objects(arr(q, "windows"));
        for (int i = 0; i < windows.size(); i++) {
            body.addView(accountWindowRow(windows.get(i), i == 0));
        }
        if (windows.isEmpty()) {
            TextView t = ui.text("这个账号没有可读的额度窗口。", 12,
                    M3.ON_SURFACE_VARIANT, false);
            t.setLayoutParams(ui.matchWrap(8));
            body.addView(t);
        }
        body.addView(readAtLine(q));
    }

    private View accountWindowRow(JSONObject win, boolean first) {
        LinearLayout box = ui.column();
        box.setLayoutParams(ui.matchWrap(first ? 8 : 10));
        String name = Zh.of(str(win, "name").isEmpty() ? "额度" : str(win, "name"));
        boolean unlimited = win.optBoolean("unlimited");
        boolean textOnly = win.optBoolean("text");
        double used = NativeData.dec(win, "used");
        double remaining = 100 - Math.max(0, Math.min(100, used));
        double amount = NativeData.dec(win, "amount");
        double limit = NativeData.dec(win, "limit");
        String unit = Zh.of(str(win, "unit"));
        LinearLayout head = ui.row();
        head.addView(ui.text(name, 14.5f, M3.ON_SURFACE, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String right;
        int color;
        if (unlimited) {
            right = "无限";
            color = ui.col(M3.TERTIARY);
        } else if (textOnly && !str(win, "display").isEmpty()) {
            right = str(win, "display");
            color = ui.col(M3.ON_SURFACE);
        } else if (limit > 0) {
            boolean showUnit = !unit.isEmpty() && !name.contains(unit);
            right = shortCount(Math.max(0, limit - amount)) + " / " + shortCount(limit)
                    + (showUnit ? " " + unit : "");
            color = ui.quotaColor(remaining);
        } else {
            right = NativeData.percent(remaining) + " 剩余";
            color = ui.quotaColor(remaining);
        }
        TextView rightView = ui.textColor(right, 12.5f, color, true);
        rightView.setSingleLine(true);
        rightView.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(rightView);
        box.addView(head);
        if (!unlimited) box.addView(ui.quotaBar(remaining, remaining, 4.5f));
        StringBuilder sub = new StringBuilder();
        String u = NativeData.until(str(win, "resetsAt"));
        if (!u.isEmpty()) sub.append(u).append("重置");
        String ru = NativeData.until(str(win, "runsOutAt"));
        if (!ru.isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append("额度 ").append(ru).append("过期");
        }
        if (sub.length() > 0) {
            TextView s = ui.text(sub.toString(), 12, M3.ON_SURFACE_VARIANT, false);
            s.setLayoutParams(ui.matchWrap(4));
            box.addView(s);
        }
        return box;
    }

    private String shortCount(double v) {
        long n = Math.round(v);
        if (n < 100_000) {
            if (v == Math.rint(v)) return String.valueOf((long) v);
            String s = String.format(Locale.US, "%.2f", v);
            while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
            if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
            return s;
        }
        return NativeData.tokens(n);
    }

    private View readAtLine(JSONObject q) {
        String readAt = str(q, "readAt");
        String asOf = str(q, "asOf");
        String text = !readAt.isEmpty() ? "读取于 " + NativeData.stamp(readAt)
                : !asOf.isEmpty() ? "缓存于 " + NativeData.stamp(asOf)
                : "供应商没有给出读取时间";
        if (q.optBoolean("last")) text += " · 最近一次被调用";
        TextView t = ui.text(text, 12, M3.ON_SURFACE_VARIANT, false);
        t.setLayoutParams(ui.matchWrap(8));
        return t;
    }

    private void refreshQuota(JSONObject p, String user, TextView button) {
        button.setText("刷新中…");
        button.setEnabled(false);
        String path = "/api/usage/quotas/refresh?provider=" + Uri.encode(str(p, "id"))
                + (user == null || user.isEmpty() ? "" : "&user=" + Uri.encode(user));
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this, path, "{}", 30000);
            onUi(() -> {
                button.setText("刷新额度");
                button.setEnabled(true);
                if (!r.ok()) {
                    toast("刷新失败：" + human(r));
                    return;
                }
                quotasAt = 0;
                ensureQuotas(this::renderAll);
            });
        });
    }

    /** 首选：登录账号走 provider/arrange 把它排第一，Key 走 keys/use。 */
    private void makeAccountFirst(JSONObject p, JSONObject l, boolean isKey,
                                  List<JSONObject[]> accounts) {
        JSONObject body = new JSONObject();
        String path;
        try {
            if (isKey) {
                path = "/api/keys/use";
                body.put("id", str(p, "id"));
                String ref = str(l, "id");
                if (ref.isEmpty()) ref = str(l, "name");
                body.put("ref", ref);
            } else {
                path = "/api/provider/arrange";
                body.put("id", str(p, "id"));
                JSONArray order = new JSONArray();
                order.put(str(l, "user"));
                for (JSONObject[] a : accounts) {
                    if (a[2] == null && a[1] != l
                            && str(a[0], "id").equals(str(p, "id"))) {
                        order.put(str(a[1], "user"));
                    }
                }
                body.put("accountOrder", order);
            }
        } catch (Exception ignored) { return; }
        final String fpath = path;
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this, fpath,
                    body.toString(), MagpieApi.WRITE_MS);
            onUi(() -> {
                toast(r.ok() ? "已设为首选" : "设置失败：" + human(r));
                if (r.ok()) loadCatalog();
            });
        });
    }

    private void setAccountOff(JSONObject p, JSONObject l, boolean isKey,
                               boolean off, int hours, Runnable onRevert) {
        try { l.put("on", !off); } catch (Exception ignored) { }
        JSONObject body = new JSONObject();
        String path;
        try {
            if (isKey) {
                path = "/api/keys/" + (off ? "off" : "on");
                body.put("id", str(p, "id"));
                String ref = str(l, "id");
                if (ref.isEmpty()) ref = str(l, "name");
                if (ref.isEmpty()) ref = str(l, "masked");
                body.put("ref", ref);
            } else {
                path = "/api/login/" + (off ? "off" : "on");
                JSONObject account = p.optJSONObject("account");
                body.put("agent", account == null ? "" : str(account, "agent"));
                body.put("user", str(l, "user"));
            }
            if (off) body.put("hours", hours);
        } catch (Exception ignored) { path = "/api/login/off"; }
        final String fpath = path;
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this, fpath,
                    body.toString(), MagpieApi.WRITE_MS);
            onUi(() -> {
                if (r.ok()) {
                    toast(off ? (hours > 0
                            ? "账号已停用，" + durationLabel(hours) + "后自动恢复"
                            : "账号已停用，直到重新启用") : "账号已启用");
                    loadCatalogQuiet();
                } else {
                    try { l.put("on", off); } catch (Exception ignored) { }
                    if (onRevert != null) onRevert.run();
                    toast("操作失败：" + human(r));
                }
            });
        });
    }

    /**
     * 统一展开区：一个大容器居中装四行——
     * 1 插件版本（有更新时隔开显示「更新至xxx」；非插件无版本不编造，此行省略）
     * 2 菜单 tags（横滚 chips） 3 账号列表容器（居中） 4 添加账号。
     */
    private View expansionBlock(List<TextView> chips,
                                List<JSONObject> providers,
                                View versionRow, View addAccountRow) {
        LinearLayout box = ui.column();
        box.setContentDescription("展开容器");
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams blp = ui.matchWrap(4);
        blp.leftMargin = ui.dp(12);
        blp.rightMargin = ui.dp(12);
        blp.bottomMargin = ui.dp(12);
        box.setLayoutParams(blp);
        if (versionRow != null) box.addView(versionRow);
        // 第一行 tags 是否显示由调用方按「当前卡片」决定（传空列表即隐藏），
        // 不再全局判断，避免影响其它卡片。
        if (!chips.isEmpty()) {
            LinearLayout menu = ui.column();
            menu.setContentDescription("菜单行");
            menu.setLayoutParams(ui.matchWrap(versionRow == null ? 2 : 10));
            menu.addView(chipRow(chips));
            box.addView(menu);
        }
        if (providers != null) {
            View accounts = accountsBlock(providers);
            accounts.setLayoutParams(ui.matchWrap(10));
            box.addView(accounts);
        }
        if (addAccountRow != null) {
            LinearLayout add = ui.column();
            add.setContentDescription("添加账号行");
            add.setLayoutParams(ui.matchWrap(16));
            if (addAccountRow.getParent() instanceof ViewGroup) {
                ((ViewGroup) addAccountRow.getParent()).removeView(addAccountRow);
            }
            add.addView(addAccountRow);
            box.addView(add);
        }
        expansionRef = box;
        return box;
    }

    /** 第一行：插件版本号 +（有更新时）隔开的「更新至xxx」。 */
    private View versionRow(JSONObject entry, String latestFallback,
                            Runnable updateAction) {
        String version = entry == null ? "" : str(entry, "version");
        String latest = entry == null ? "" : str(entry, "latest");
        if (latest.isEmpty()) latest = latestFallback == null ? "" : latestFallback;
        if (entry == null && latest.isEmpty()) return null;
        LinearLayout row = ui.row();
        row.setContentDescription("版本行");
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutParams(ui.matchWrap(2));
        String label = !version.isEmpty() ? "插件版本 v" + version
                : entry != null ? "插件版本未知（核心未给出）"
                : "插件未安装";
        row.addView(ui.text(label, 12.5f, M3.ON_SURFACE_VARIANT, true));
        boolean update = !latest.isEmpty() && !latest.equals(version)
                && (entry == null || !entry.optBoolean("pinned"));
        if (update) {
            TextView up = ui.text("更新至 v" + latest, 12.5f, M3.PRIMARY, true);
            up.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            up.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 999,
                    ui.col(M3.OUTLINE_VARIANT), 1));
            if (updateAction != null) {
                ui.clickable(up, ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 999,
                        ui.col(M3.OUTLINE_VARIANT), 1));
                up.setOnClickListener(v -> updateAction.run());
            }
            LinearLayout.LayoutParams ulp = ui.wrap();
            ulp.leftMargin = ui.dp(14);
            row.addView(up, ulp);
        }
        return row;
    }

    private JSONObject entryForProviders(List<JSONObject> providers) {
        if (providers == null) return null;
        for (JSONObject e : installedPlugins()) {
            List<String> ids = strings(arr(e, "providers"));
            for (JSONObject p : providers) {
                if (ids.contains(str(p, "id")) || ids.contains(str(p, "preset"))) return e;
            }
        }
        return null;
    }

    private Runnable updateActionFor(JSONObject entry) {
        if (entry == null) return null;
        return () -> {
            JSONObject body = new JSONObject();
            try { body.put("spec", str(entry, "spec")); } catch (Exception ignored) { }
            toast("正在更新…");
            pluginOp("upgrade", body, "已更新");
        };
    }

    /** 第四行默认形态：说明文字与按钮之间留足行距，不黏在一起。 */
    private View addAccountHint(String text, String button, Runnable action) {
        LinearLayout box = ui.column();
        // 纯提示不显示
        // 之类占地方的字，登录方式直接由上方 chips 提供。
        if (button != null && action != null) {
            TextView b = compactButton(button, false, action);
            LinearLayout.LayoutParams lp = ui.wrap();
            lp.topMargin = ui.dp(12);
            lp.leftMargin = ui.dp(4);
            box.addView(b, lp);
        }
        return box;
    }

    /** 响应式弹窗装载内容（说明/添加账号等），统一干净设计。 */
    /**
     * 下拉选择弹窗：标题 + 一列选项（当前项高亮带✓），点选即回调。
     * 用 showDialogNoJump 防跳。
     */
    private void showChoiceDialog(String title, final String[] values,
                                  final String[] labels, String current,
                                  final java.util.function.IntConsumer onPick) {
        LinearLayout box = ui.column();
        // 底部留白和左右一致（16dp）
        box.setPadding(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(16));
        for (int i = 0; i < values.length; i++) {
            final int idx = i;
            String text = (values[i].equals(current) ? "✓ " : "    ") + labels[i];
            TextView item = ui.text(text, 15,
                    values[i].equals(current) ? M3.PRIMARY : M3.ON_SURFACE,
                    values[i].equals(current));
            item.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
            item.setMinHeight(ui.dp(48));
            // 选项之间拉开行距（原来黏在一起）
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) ilp.topMargin = ui.dp(8);
            item.setLayoutParams(ilp);
            // 底色加深一档（系统反色下浅底看不清）
            ui.clickable(item, ui.round(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12));
            item.setOnClickListener(v -> {
                dlgHolder[0].dismiss();
                onPick.accept(idx);
            });
            box.addView(item);
        }
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(title).setView(box).create();
        dlgHolder[0] = dlg;
        showDialogNoJump(dlg);
    }

    /** 当前下拉弹窗持有者（给选项点击后 dismiss 用）。 */
    private AlertDialog[] dlgHolder = new AlertDialog[1];

    private void showContentDialog(String title, View content) {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(10));
        box.addView(ui.text(title, 16, M3.ON_SURFACE, true));
        ScrollView sv = new ScrollView(this);
        if (content.getParent() instanceof ViewGroup) {
            ((ViewGroup) content.getParent()).removeView(content);
        }
        sv.addView(content);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(10);
        box.addView(sv, lp);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(box)
                .setNegativeButton("关闭", null)
                .create();
        Ui.style(this, dlg);
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setLayout(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 多实例供应商统一开关：一次停用/启用全部实例（时长弹窗只弹一次，
     *  选了才翻转）。 */
    private ToggleSwitch providerGroupToggle(List<JSONObject> providers,
                                             String name) {
        if (providers.size() == 1) return providerToggle(providers.get(0), name);
        boolean anyOn = false;
        for (JSONObject p : providers) if (!p.optBoolean("off")) anyOn = true;
        ToggleSwitch toggle = new ToggleSwitch(this, ui, anyOn);
        toggle.setContentDescription(name + "启停开关");
        toggle.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(60), ui.dp(40)));
        final boolean[] reverting = {false};
        toggle.setToggleInterceptor(target -> {
            if (!target) {
                showDisablePopup(name, false, hours -> {
                    reverting[0] = true;
                    toggle.setChecked(false);
                    reverting[0] = false;
                    for (JSONObject p : providers) {
                        setProviderOff(p, name, true, hours, toggle, reverting);
                    }
                });
            } else {
                reverting[0] = true;
                toggle.setChecked(true);
                reverting[0] = false;
                for (JSONObject p : providers) {
                    setProviderOff(p, name, false, 0, toggle, reverting);
                }
            }
            return true;
        });
        return toggle;
    }

    private JSONObject providerForPluginSub(JSONObject sub) {
        String pid = str(sub, "pid");
        String id = str(sub, "id");
        for (JSONObject p : addedProviders()) {
            if (pid.equals(str(p, "id")) || id.equals(str(p, "id"))
                    || pid.equals(str(p, "preset"))) return p;
            JSONObject account = p.optJSONObject("account");
            if (account != null && (pid.equals(str(account, "agent"))
                    || id.equals(str(account, "agent")))) return p;
        }
        return null;
    }

    /** 登录按钮（未登录行右侧）：点开行内展开，不拉新页面。 */
    private TextView loginButton(String key, Runnable rerender) {
        boolean open = loginExpanded.contains(key);
        TextView b = toggleSizeButton(open ? "收起" : "登录", !open, () -> {
            // 只改状态，统一由下面一次 rerender 重画：
            // 之前这里既 setExpandedSingle+openLogin(内部渲染3次)又 rerender，
            // 导致同一张卡画两遍（旧的非居中登录内容残留在展开区）。
            if (open) {
                loginExpanded.remove(key);
                expanded.remove(key);
            } else {
                expanded.clear();
                expanded.add(key);
                loginExpanded.clear();
                loginExpanded.add(key);
            }
            rerender.run();
        });
        b.setContentDescription(open ? "收起登录" : "登录");
        return b;
    }

    /** 登录成功后：回读确认、tips、展开行动态露出新账号。 */
    private void onLoginConfirmed(String expandKey) {
        if (expandKey != null) {
            setExpandedSingle(expandKey);
            loginExpanded.remove(expandKey);
        }
        pendingLoginKey = null;
        pendingLoginAccounts = -1;
        toast("已登录成功");
        loadCatalog();
        loadPlugins();
        loadQuotasQuiet();
    }

    // ------------------------------------------------------------------
    // 供应商页
    // ------------------------------------------------------------------

    private void loadCatalog() {
        if (catalogLoading) return;
        catalogLoading = true;
        renderProviders();
        bg(() -> {
            MagpieApi.Result r = MagpieApi.providersFull(this);
            onUi(() -> {
                catalogLoading = false;
                if (r.ok() && r.json() != null
                        && arr(r.json(), "presets").length() > 0) {
                    catalog = r.json();
                    catalogError = null;
                } else {
                    catalogError = r.ok()
                            ? "核心返回的预设目录是空的，请重试；若反复出现，先重启网关再试。"
                            : human(r);
                }
                renderProviders();
                renderPlugins(); // 插件订阅与 catalog 同源
                renderInstalledPage(); // 已安装插件的登录态与 catalog 同源
            });
        });
    }

    private List<JSONObject> presets() {
        return objects(arr(catalog, "presets"));
    }

    private List<JSONObject> addedProviders() {
        return objects(arr(catalog, "providers"));
    }

    private List<JSONObject> pluginSubs() {
        return objects(arr(catalog, "plugins"));
    }

    private int accountCountOf(String presetId) {
        int n = 0;
        for (JSONObject p : addedProviders()) {
            if (presetId.equals(str(p, "preset")) || presetId.equals(str(p, "id"))) {
                JSONObject account = p.optJSONObject("account");
                int logins = account == null ? 0
                        : arr(account, "logins").length();
                int keys = arr(p, "keyList").length();
                n += account != null ? Math.max(logins, 1)
                        : keys > 0 ? keys
                        : (p.optJSONObject("key") != null
                        && p.optJSONObject("key").optBoolean("set") ? 1 : 0);
            }
        }
        return n;
    }

    private boolean hasSubAccount(String agent) {
        for (JSONObject p : addedProviders()) {
            JSONObject account = p.optJSONObject("account");
            if (account != null && agent.equals(str(account, "agent"))) return true;
        }
        return false;
    }

    private void renderProviders() {
        if (pageList[0] == null) return;
        int scrollY = pageScroll[0].getScrollY();
        LinearLayout list = pageList[0];
        list.removeAllViews();
        String q = query(0);

        if (catalog == null) {
            list.addView(catalogLoading
                    ? loadingCard("正在读取供应商目录…")
                    : stateCard("目录没读到",
                    catalogError == null ? "核心未响应，先确认网关在运行再重试。" : catalogError,
                    "重试", this::loadCatalog));
            return;
        }
        if (catalogError != null) {
            list.addView(stateCard("刷新失败，已保留上次目录", catalogError,
                    "重试", this::loadCatalog));
        }
        String fileError = str(catalog, "fileError");
        if (!fileError.isEmpty()) {
            list.addView(stateCard("核心配置文件有问题", fileError, null, null));
        }

        // 自定义 / 粘贴入口（紧凑卡：高度+图标+字号同步缩小）
        LinearLayout entry = card();
        entry.addView(compactRow(compactIconTile("+"), "自定义供应商",
                "任意 OpenAI / Anthropic / Gemini 兼容地址",
                chevron(), () -> openProviderForm(null, null, null)));
        entry.addView(SheetKit.divider(this, ui));
        entry.addView(compactRow(compactIconTile("贴"), "粘贴添加",
                "把地址 + Key、curl 命令或 env 行粘到上方搜索框即可识别",
                null, () -> searchBox.requestFocus()));
        list.addView(entry);

        // 第一栏目（无标题）：所有类型已登录且未停用的账号，登录后立即出现在这里
        renderLoggedInFirst(list, q);
        renderDisabledSubscriptions(list, q);
        renderPluginSubscriptions(list, q); // 「插件订阅」：已安装插件提供的订阅
        renderSubs(list, q);
        renderRemoved(list, q);
        renderPresets(list, q);
        pageScroll[0].post(() -> pageScroll[0].scrollTo(0, scrollY));
    }

    /**
     * 已停用的订阅折叠栏（图1）：标题「已停用的订阅(N) ›」，点击展开
     * 整体灰度(0.55)的供应商列表。只收「已登录且 off=true」的供应商。
     */
    private void renderDisabledSubscriptions(LinearLayout list, String q) {
        List<JSONObject> offs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JSONObject p : addedProviders()) {
            if (!p.optBoolean("off")) continue;
            String id = str(p, "id");
            if (!id.isEmpty() && !seen.add(id)) continue;
            if (q.isEmpty() || hit(q, str(p, "name"), id, str(p, "preset"))) offs.add(p);
        }
        if (offs.isEmpty()) return;
        TextView head = ui.text("已停用的订阅(" + offs.size() + ")"
                + (disabledFoldOpen ? " ︿" : " ›"), 13, M3.ON_SURFACE_VARIANT, true);
        head.setLayoutParams(ui.matchWrap(16));
        head.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6));
        ui.clickable(head, ui.round(0, 10));
        head.setOnClickListener(v -> {
            disabledFoldOpen = !disabledFoldOpen;
            renderProviders();
        });
        list.addView(head);
        if (!disabledFoldOpen) return;
        LinearLayout c = card();
        for (int i = 0; i < offs.size(); i++) {
            if (i > 0) c.addView(SheetKit.divider(this, ui));
            JSONObject p = offs.get(i);
            int res = ProviderIcons.ofProvider(this, p);
            String name = str(p, "name");
            String sub = str(p, "host");
            if (sub.isEmpty()) sub = str(p, "preset");
            if (!sub.isEmpty()) sub += " · " + modelsOf(p) + " 个模型";
            View row = taggedRow(iconTile(res, name, str(p, "icon")), name,
                    sub, providerToggle(p, name),
                    () -> toggleExpand("off:" + str(p, "id"), this::renderProviders),
                    new String[]{"已关闭"});
            row.setAlpha(0.55f);
            c.addView(row);
        }
        list.addView(c);
    }

    private void renderSubs(LinearLayout list, String q) {
        Set<String> movable = new HashSet<>(strings(arr(catalog, "movable")));
        Set<String> noNew = new HashSet<>(strings(arr(catalog, "noNew")));
        List<String[]> visible = new ArrayList<>();
        for (String[] sub : SUBS) {
            boolean direct = "1".equals(sub[3]);
            boolean replaced = movable.contains(sub[0])
                    && pluginSubs().stream().anyMatch(p -> sub[0].equals(str(p, "pid")));
            boolean show = !replaced && (direct || hasSubAccount(sub[0])
                    || (!movable.contains(sub[0]) && !noNew.contains(sub[0])));
            if (show && hit(q, sub[1], sub[0], sub[2])) visible.add(sub);
        }
        if (visible.isEmpty()) return;
        list.addView(section("订阅登录"));
        List<GroupItem> items = new ArrayList<>();
        for (String[] sub : visible) {
            boolean direct = "1".equals(sub[3]);
            boolean withdrawn = "antigravity".equals(sub[0]);
            List<JSONObject> mine = providersForAgent(sub[0]);
            int count = 0;
            int models = 0;
            for (JSONObject p : mine) {
                count += accountsOf(p);
                models += modelsOf(p);
            }
            boolean logged = count > 0;
            String subText = logged ? loggedInRemark(count, models)
                    : sub[2] + " · " + sub[4]
                    + ("1".equals(sub[5]) ? " · 有封号风险" : "");
            int res = ProviderIcons.of(this, sub[0], sub[0], sub[0]);
            String key = "sub:" + sub[0];
            View trailing;
            if (withdrawn && !logged) {
                trailing = ui.pill("已退役", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
            } else if (logged) {
                trailing = providerGroupToggle(mine, sub[1]);
            } else if (direct) {
                trailing = loginButton(key, this::renderProviders);
            } else {
                trailing = toggleSizeButton("去插件", false, () -> {
                    selectTab(1, true);
                    toast(sub[1] + " 由插件登录，在插件页安装后登录");
                });
            }
            boolean open = expanded.contains(key);
            LinearLayout wrap = ui.column();
            wrap.addView(taggedRow(iconTile(res, sub[1], iconOfAgent(sub[0])), sub[1], subText,
                    trailing, () -> toggleExpand(key, this::renderProviders),
                    logged ? statusTags(sub, mine) : null));
            if (open) {
                List<TextView> chips = new ArrayList<>();
                chips.add(compactButton("说明", false, () -> showContentDialog(
                        sub[1], note(sub[2] + "\n" + sub[4]
                                + ("1".equals(sub[5])
                                ? "\n通过第三方客户端走订阅额度，可能被厂商封号。" : "")))));
                if (direct && !withdrawn) {
                    chips.add(compactButton("添加账号", false, () -> {
                        openLogin(key);
                        renderProviders();
                    }));
                }
                if (!mine.isEmpty() && arr(mine.get(0), "models").length() > 0) {
                    chips.add(compactButton("模型设置", false,
                            () -> openModelDrawer(mine.get(0))));
                }
                JSONObject entry = entryForProviders(mine);
                View addRow;
                if (loginExpanded.contains(key) && direct) {
                    addRow = buildDirectSignInPanel(sub, key);
                } else if (direct && !withdrawn) {
                    addRow = addAccountHint("", null, null);
                } else {
                    addRow = addAccountHint("这个订阅由插件登录，在插件页安装后登录。",
                            null, null);
                }
                if (loginExpanded.contains(key) && !logged) chips.clear();
                wrap.addView(expansionBlock(chips, mine,
                        versionRow(entry, "", updateActionFor(entry)), addRow));
            } else if (loginExpanded.contains(key) && direct && !logged) {
                wrap.addView(inlineBox(buildDirectSignInPanel(sub, key)));
            }
            items.add(groupItem(key, wrap));
        }
        addGroup(list, items);
    }

    /** 行内展开容器：紧凑内边距，与行图标对齐。 */
    private View inlineBox(View content) {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(50), ui.dp(2), ui.dp(12), ui.dp(12));
        if (content.getParent() instanceof ViewGroup) {
            ((ViewGroup) content.getParent()).removeView(content);
        }
        box.addView(content);
        return box;
    }

    /**
     * 第一栏目（无标题）：聚合**所有类型**已登录且未停用的账号——
     * 直登订阅、插件订阅、自定义/预设 Key 都在内。登录后 loadCatalog 会
     * 刷新 catalog，本页重画时该账号自动进入这里。
     */
    private void renderLoggedInFirst(LinearLayout list, String q) {
        List<GroupItem> items = new ArrayList<>();
        for (JSONObject p : addedProviders()) {
            int accounts = accountsOf(p);
            if (accounts <= 0 || p.optBoolean("off")) continue;
            String name0 = str(p, "name");
            if (name0.isEmpty()) name0 = providerDisplayName(p);
            final String name = name0;
            if (!q.isEmpty() && !hit(q, name, str(p, "id"), str(p, "preset"))) continue;
            String key = "acct:" + str(p, "id");
            JSONObject account = p.optJSONObject("account");
            String subText = loggedInRemark(Math.max(accounts, 1), modelsOf(p));
            int res = ProviderIcons.ofProvider(this, p);
            View trailing = providerToggle(p, name);
            boolean open = expanded.contains(key);
            LinearLayout wrap = ui.column();
            wrap.addView(taggedRow(iconTile(res, name, str(p, "icon")), name, subText,
                    trailing, () -> toggleExpand(key, this::renderProviders),
                    new String[]{"套餐"}));
            if (open) {
                List<TextView> chips = new ArrayList<>();
                chips.add(compactButton("说明", false, () -> showContentDialog(name,
                        note(str(p, "host") + "\n" + str(p, "preset")))));
                chips.add(compactButton("模型设置", false, () -> openModelDrawer(p)));
                chips.add(compactButton("移除", false, () ->
                        confirmRemoveProvider(name, str(p, "id"))));
                // 已登录账号：展开显示账号列表 + 模型设置，不再塞 Key 输入面板
                View addRow = addAccountHint("", null, null);
                wrap.addView(expansionBlock(chips,
                        java.util.Collections.singletonList(p),
                        versionRow(p, "", updateActionFor(p)), addRow));
            }
            items.add(groupItem(key, wrap));
        }
        if (!items.isEmpty()) addGroup(list, items);
    }

    /** 供应商显示名兜底：ownName → id → preset。 */
    private static String providerDisplayName(JSONObject p) {
        String n = str(p, "ownName");
        if (n.isEmpty()) n = str(p, "id");
        if (n.isEmpty()) n = str(p, "preset");
        return n;
    }

    private void renderPluginSubs(LinearLayout list, String q, boolean pluginTab) {
        List<JSONObject> subs = new ArrayList<>();
        for (JSONObject p : pluginSubs()) {
            if (hit(q, str(p, "name"), str(p, "pid"), str(p, "id"))) subs.add(p);
        }
        List<GroupItem> items = new ArrayList<>();
        for (JSONObject p : subs) {
            boolean signedIn = p.optBoolean("signedIn");
            JSONObject provider = providerForPluginSub(p);
            // 首栏只放「已登录且未停用」的；其余走订阅登录/已停用折叠栏
            if (!signedIn || (provider != null && provider.optBoolean("off"))) continue;
            int count = provider == null ? (signedIn ? 1 : 0) : accountsOf(provider);
            int models = p.optInt("models");
            if (models <= 0 && provider != null) models = modelsOf(provider);
            String subText = signedIn ? loggedInRemark(Math.max(count, 1), models)
                    : "未登录" + (models > 0 ? " · " + models + " 个模型" : "")
                    + (p.optBoolean("single") ? " · 单账号" : "");
            int res = ProviderIcons.of(this, str(p, "icon"), str(p, "id"), str(p, "pid"));
            String key = "psub:" + str(p, "pid");
            Runnable rerender = () -> {
                if (pluginTab) renderPlugins(); else renderProviders();
            };
            View trailing = signedIn && provider != null
                    ? providerToggle(provider, str(p, "name"))
                    : loginButton(key, rerender);
            boolean open = expanded.contains(key);
            LinearLayout wrap = ui.column();
            wrap.addView(listRow(iconTile(res, str(p, "name")), str(p, "name"),
                    subText, trailing, () -> toggleExpand(key, rerender)));
            if (open) {
                List<TextView> chips = new ArrayList<>();
                chips.add(compactButton("说明", false, () -> showContentDialog(
                        str(p, "name"), note("由插件 " + str(p, "spec")
                                + " 提供登录，凭据保存在本机核心。"
                                + (p.optBoolean("single") ? "\n单账号：新登录会替换现有账号。" : "")))));
                chips.add(compactButton("添加账号", false, () -> {
                    openLogin(key);
                    rerender.run();
                }));
                if (provider != null && arr(provider, "models").length() > 0) {
                    chips.add(compactButton("模型设置", false,
                            () -> openModelDrawer(provider)));
                }
                List<JSONObject> mine = provider == null
                        ? new ArrayList<>() : java.util.Collections.singletonList(provider);
                JSONObject entry = installedEntry(packageNameOf(str(p, "spec")),
                        str(p, "spec"));
                View addRow = loginExpanded.contains(key)
                        ? buildPluginSignInPanel(p, key)
                        : addAccountHint("", null, null);
                if (loginExpanded.contains(key) && !signedIn) chips.clear();
                wrap.addView(expansionBlock(chips, mine,
                        versionRow(entry, "", updateActionFor(entry)), addRow));
                for (JSONObject opt : objects(arr(p, "options"))) {
                    // 隐藏「仅免费模型」选项（模型侧已有独立的免费筛选，这里不重复）
                    if (isFreeOnlyOption(opt)) continue;
                    wrap.addView(SheetKit.divider(this, ui));
                    wrap.addView(declaredOptionRow(p, opt));
                }
            } else if (loginExpanded.contains(key) && !signedIn) {
                wrap.addView(inlineBox(buildPluginSignInPanel(p, key)));
            }
            items.add(groupItem(key, wrap));
        }
        addGroup(list, items);
    }

    /**
     * 供应商页「插件订阅」栏目：数据源同核心 pluginSubs()=catalog.plugins[]，
     * 只收「已安装插件」提供的订阅账号。逻辑与「订阅登录」栏目一致：
     * 图标 + 名字 + 已登录/未登录备注 + 右侧登录按钮或已登录状态开关；
     * 点名字展开说明/添加账号/模型设置，并列出插件声明的选项。
     */
    private void renderPluginSubscriptions(LinearLayout list, String q) {
        List<JSONObject> subs = new ArrayList<>();
        for (JSONObject p : pluginSubs()) {
            // catalog.plugins[] 只含「提供登录订阅」的插件（核心 pluginSubJSON：
            // 带 pid/methods/signedIn），中间件/工具/页面类插件不会在这里。
            // 再加两道保险：必须有订阅标识(pid|id) + 确实已安装。
            if (str(p, "pid").isEmpty() && str(p, "id").isEmpty()) continue;
            // 剔除已经有登录账号的订阅（它们已在第一栏目显示，不重复）
            if (p.optBoolean("signedIn")) continue;
            String spec = str(p, "spec");
            if (installedEntry(packageNameOf(spec), spec) == null) continue;
            if (!q.isEmpty() && !hit(q, str(p, "name"), str(p, "pid"), str(p, "id"))) continue;
            subs.add(p);
        }
        if (subs.isEmpty()) return;
        list.addView(section("插件订阅"));
        List<GroupItem> items = new ArrayList<>();
        for (JSONObject p : subs) {
            boolean signedIn = p.optBoolean("signedIn");
            JSONObject provider = providerForPluginSub(p);
            int count = provider == null ? (signedIn ? 1 : 0) : accountsOf(provider);
            int models = p.optInt("models");
            if (models <= 0 && provider != null) models = modelsOf(provider);
            String subText = signedIn ? loggedInRemark(Math.max(count, 1), models)
                    : "未登录" + (models > 0 ? " · " + models + " 个模型" : "")
                    + (p.optBoolean("single") ? " · 单账号" : "");
            int res = ProviderIcons.of(this, str(p, "icon"), str(p, "id"), str(p, "pid"));
            String key = "psub:" + str(p, "pid");
            View trailing = signedIn && provider != null
                    ? providerToggle(provider, str(p, "name"))
                    : loginButton(key, this::renderProviders);
            String[] tags = (provider != null && provider.optBoolean("off"))
                    ? new String[]{"已关闭"} : null;
            boolean open = expanded.contains(key);
            LinearLayout wrap = ui.column();
            wrap.addView(taggedRow(iconTile(res, str(p, "name"), str(p, "icon")),
                    str(p, "name"), subText, trailing,
                    () -> toggleExpand(key, this::renderProviders), tags));
            if (open) {
                List<TextView> chips = new ArrayList<>();
                chips.add(compactButton("说明", false, () -> showContentDialog(
                        str(p, "name"), note("由插件 " + str(p, "spec")
                                + " 提供登录，凭据保存在本机核心。"
                                + (p.optBoolean("single") ? "\n单账号：新登录会替换现有账号。" : "")))));
                chips.add(compactButton("添加账号", false, () -> {
                    openLogin(key);
                    renderProviders();
                }));
                if (provider != null && arr(provider, "models").length() > 0) {
                    chips.add(compactButton("模型设置", false,
                            () -> openModelDrawer(provider)));
                }
                List<JSONObject> mine = provider == null
                        ? new ArrayList<>() : java.util.Collections.singletonList(provider);
                JSONObject entry = installedEntry(packageNameOf(str(p, "spec")),
                        str(p, "spec"));
                View addRow = loginExpanded.contains(key)
                        ? buildPluginSignInPanel(p, key)
                        : addAccountHint("", null, null);
                if (loginExpanded.contains(key) && !signedIn) chips.clear();
                wrap.addView(expansionBlock(chips, mine,
                        versionRow(entry, "", updateActionFor(entry)), addRow));
                for (JSONObject opt : objects(arr(p, "options"))) {
                    // 隐藏「仅免费模型」选项（模型侧已有独立的免费筛选，这里不重复）
                    if (isFreeOnlyOption(opt)) continue;
                    wrap.addView(SheetKit.divider(this, ui));
                    wrap.addView(declaredOptionRow(p, opt));
                }
            } else if (loginExpanded.contains(key) && !signedIn) {
                wrap.addView(inlineBox(buildPluginSignInPanel(p, key)));
            }
            items.add(groupItem(key, wrap));
        }
        addGroup(list, items);
    }

    /** 识别插件声明里的「仅免费模型」选项（key 或文案命中即隐藏）。 */
    private static boolean isFreeOnlyOption(JSONObject opt) {
        String key = str(opt, "key").toLowerCase(Locale.US);
        if (key.equals("free") || key.equals("freeonly") || key.equals("free_only")
                || key.equals("free-only") || key.equals("freemodel")
                || key.equals("free_models")) return true;
        String lab = str(opt, "label") + str(opt.optJSONObject("labels"), "zh")
                + str(opt, "description") + str(opt.optJSONObject("descriptions"), "zh");
        return lab.contains("仅免费") || lab.contains("免费模型")
                || lab.toLowerCase(Locale.US).contains("free only");
    }

    private View declaredOptionRow(JSONObject sub, JSONObject opt) {
        String label0 = str(opt.optJSONObject("labels"), "zh");
        final String label = label0.isEmpty() ? str(opt, "label") : label0;
        String desc0 = str(opt.optJSONObject("descriptions"), "zh");
        if (desc0.isEmpty()) desc0 = str(opt, "description");
        final String desc = desc0;
        ToggleSwitch toggle = new ToggleSwitch(this, ui, opt.optBoolean("on"));
        toggle.setContentDescription(label);
        toggle.setToggleInterceptor(checked -> {
            String confirmText = str(opt.optJSONObject("confirms"), "zh");
            if (confirmText.isEmpty()) confirmText = str(opt, "confirm");
            Runnable apply = () -> {
                toggle.setChecked(checked);
                JSONObject body = new JSONObject();
                try {
                    body.put("provider", str(sub, "pid"));
                    body.put("key", str(opt, "key"));
                    body.put("on", checked);
                } catch (Exception ignored) { }
                bg(() -> {
                    MagpieApi.Result r = MagpieApi.post(this,
                            "/api/settings/plugin-option", body.toString(),
                            MagpieApi.WRITE_MS);
                    onUi(() -> {
                        if (r.ok()) {
                            toast(checked ? "已开启" : "已关闭");
                            loadCatalog();
                        } else {
                            toast("设置失败：" + human(r));
                            loadCatalog(); // 以核心回读为准，不留假状态
                        }
                    });
                });
            };
            if (checked && !confirmText.isEmpty()) {
                confirm(label, confirmText, "开启", apply);
            } else {
                apply.run();
            }
            return true;
        });
        // 点选项文字弹完整说明；开关仍走上面的二次确认
        View row = listRow(null, label, desc, toggle, null);
        row.setOnClickListener(v -> {
            if (!desc.isEmpty()) showContentDialog(label, note(desc));
        });
        return row;
    }

    private void renderRemoved(LinearLayout list, String q) {
        List<JSONObject> removed = new ArrayList<>();
        for (JSONObject x : objects(arr(catalog, "excluded"))) {
            if (!x.optBoolean("quiet") || str(x, "provider").isEmpty()) continue;
            String nameTmp = str(x, "agentName");
            if (nameTmp.isEmpty()) nameTmp = str(x, "name");
            if (nameTmp.isEmpty()) nameTmp = str(x, "agent");
            final String name = nameTmp;
            if (hit(q, name, str(x, "agent"))) removed.add(x);
        }
        if (removed.isEmpty()) return;
        list.addView(section("已移除的订阅"));
        LinearLayout c = card();
        for (int i = 0; i < removed.size(); i++) {
            JSONObject x = removed.get(i);
            if (i > 0) c.addView(SheetKit.divider(this, ui));
            String name0 = str(x, "agentName");
            if (name0.isEmpty()) name0 = str(x, "name");
            final String name = name0.isEmpty() ? str(x, "agent") : name0;
            LinearLayout actions = ui.row();
            TextView show = ghostButton("加回", () -> providerAction("show",
                    str(x, "provider"), "已加回"));
            TextView forget = ghostButton("彻底退出", () ->
                    confirm("彻底退出 " + name + "？",
                            "核心会忘掉这个订阅的账号，之后要重新登录。",
                            "彻底退出", () -> providerAction("forget",
                                    str(x, "provider"), "已退出")));
            LinearLayout.LayoutParams flp = ui.wrap();
            flp.leftMargin = ui.dp(8);
            actions.addView(show);
            actions.addView(forget, flp);
            c.addView(listRow(iconTile(0, name, ""), name, "仍保持登录，已从账号池移除",
                    null, null));
            LinearLayout wrap = ui.row();
            wrap.setPadding(ui.dp(62), 0, ui.dp(12), ui.dp(12));
            wrap.addView(actions);
            c.addView(wrap);
        }
        list.addView(c);
    }

    private void providerAction(String action, String id, String okText) {
        bg(() -> {
            JSONObject body = new JSONObject();
            try { body.put("id", id); } catch (Exception ignored) { }
            MagpieApi.Result r = MagpieApi.post(this, "/api/provider/" + action,
                    body.toString(), MagpieApi.WRITE_MS);
            onUi(() -> {
                toast(r.ok() ? okText : "操作失败：" + human(r));
                if (r.ok()) loadCatalog();
            });
        });
    }

    private void renderPresets(LinearLayout list, String q) {
        String[][] kinds = {
                {"partner", "合作伙伴"}, {"vendor", "厂商"},
                {"relay", "聚合中转"}, {"local", "本机"},
                {"remote", "另一台电脑的 Magpie"}, {"", "其他"}};
        boolean any = false;
        for (String[] kind : kinds) {
            List<JSONObject> group = new ArrayList<>();
            for (JSONObject p : presets()) {
                String k = str(p, "kind");
                boolean inGroup = kind[0].isEmpty()
                        ? !(k.equals("partner") || k.equals("vendor")
                        || k.equals("relay") || k.equals("local") || k.equals("remote"))
                        : kind[0].equals(k);
                if (!inGroup) continue;
                String host = PasteParse.hostOf(str(p, "chat"));
                if (hit(q, str(p, "name"), str(p, "short"), str(p, "id"),
                        str(p, "note"), host)) {
                    group.add(p);
                }
            }
            if (group.isEmpty()) continue;
            any = true;
            list.addView(section(kind[1] + "（" + group.size() + "）"));
            List<GroupItem> items = new ArrayList<>();
            for (JSONObject p : group) {
                String nameTmp = str(p, "short");
                if (nameTmp.isEmpty()) nameTmp = str(p, "name");
                if (nameTmp.isEmpty()) nameTmp = str(p, "id");
                final String name = nameTmp;
                String note = str(p.optJSONObject("notes"), "zh");
                if (note.isEmpty()) note = str(p, "note");
                if (note.isEmpty()) note = PasteParse.hostOf(str(p, "chat"));
                List<JSONObject> mine = providersForPreset(str(p, "id"));
                int count = 0;
                int models = 0;
                for (JSONObject x : mine) {
                    count += accountsOf(x);
                    models += modelsOf(x);
                }
                boolean logged = count > 0;
                String subText = logged ? loggedInRemark(count, models)
                        : (p.optBoolean("new") ? "新 · " : "") + note
                        + (p.optBoolean("noKey") ? " · 免 Key" : "");
                String key = "preset:" + str(p, "id");
                View trailing = logged
                        ? providerGroupToggle(mine, name)
                        : loginButton(key, this::renderProviders);
                boolean open = expanded.contains(key);
                final String fname = name;
                LinearLayout wrap = ui.column();
                wrap.addView(listRow(
                        iconTile(ProviderIcons.ofPreset(this, p), name),
                        name, subText, trailing,
                        () -> toggleExpand(key, this::renderProviders)));
                if (open) {
                    List<TextView> chips = new ArrayList<>();
                    chips.add(compactButton("说明", false, () -> showContentDialog(
                            fname, note(noteTextOf(p)))));
                    chips.add(compactButton("添加账号", false, () -> {
                        openLogin(key);
                        renderProviders();
                    }));
                    if (!mine.isEmpty() && arr(mine.get(0), "models").length() > 0) {
                        chips.add(compactButton("模型设置", false,
                                () -> openModelDrawer(mine.get(0))));
                    }
                    if (!mine.isEmpty()) {
                        chips.add(compactButton("刷新模型", false,
                                () -> refreshModels(mine.get(0))));
                        chips.add(compactButton("复制一份", false,
                                () -> openProviderForm(p, null, mine.get(0))));
                        chips.add(compactButton("删除供应商", false, () ->
                                confirm("删除 " + fname + "？",
                                        "供应商与它的 Key 配置会从核心移除，账号池里也不再出现。",
                                        "删除", () -> providerAction("delete",
                                                str(mine.get(0), "id"), "已删除"))));
                    }
                    JSONObject entry = entryForProviders(mine);
                    View addRow = loginExpanded.contains(key)
                            ? buildPresetKeyPanel(p, fname, key)
                            : addAccountHint("", null, null);
                    if (loginExpanded.contains(key) && !logged) chips.clear();
                    wrap.addView(expansionBlock(chips, mine,
                            versionRow(entry, "", updateActionFor(entry)), addRow));
                } else if (loginExpanded.contains(key) && !logged) {
                    wrap.addView(inlineBox(buildPresetKeyPanel(p, fname, key)));
                }
                items.add(groupItem(key, wrap));
            }
            addGroup(list, items);
        }
        if (!any && !q.isEmpty()) {
            list.addView(stateCard("没找到「" + q + "」",
                    "可以加为自定义供应商，或去插件页查找订阅。",
                    "加为自定义", () -> openProviderForm(null, null, null)));
        }
    }

    private String noteTextOf(JSONObject preset) {
        String note = str(preset.optJSONObject("notes"), "zh");
        if (note.isEmpty()) note = str(preset, "note");
        StringBuilder sb = new StringBuilder();
        if (!note.isEmpty()) sb.append(note).append("\n");
        if (!str(preset, "chat").isEmpty()) {
            sb.append("端点：").append(str(preset, "chat")).append("\n");
        }
        if (preset.optBoolean("noKey")) sb.append("免 Key。\n");
        if (!str(preset, "endpointHint").isEmpty()) {
            sb.append(str(preset, "endpointHint"));
        }
        return sb.toString().trim();
    }

    private void refreshModels(JSONObject provider) {
        toast("正在向厂商拉模型表…");
        JSONObject body = new JSONObject();
        try { body.put("id", str(provider, "id")); } catch (Exception ignored) { }
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this, "/api/provider/models",
                    body.toString(), MagpieApi.WRITE_MS);
            onUi(() -> {
                toast(r.ok() && r.json() != null
                        ? "模型表已更新，共 " + r.json().optInt("count") + " 个"
                        : "刷新失败：" + human(r));
                loadCatalog();
            });
        });
    }

    /** 预设行内登录：紧凑 Key 输入 + 保存/完整表单，不拉新页面。 */
    private View buildPresetKeyPanel(JSONObject preset, String name, String key) {
        LinearLayout box = ui.column();
        EditText keyIn = compactField(preset.optBoolean("noKey")
                ? "可不填（免 Key）" : "粘贴 API Key", true);
        box.addView(keyIn);
        TextView status = note("");
        box.addView(status);
        LinearLayout row = ui.row();
        row.setLayoutParams(ui.matchWrap(8));
        row.addView(compactButton("保存并添加", true, () -> {
            String k = keyIn.getText().toString().trim();
            if (k.isEmpty() && !preset.optBoolean("noKey")) {
                status.setText("需要填 API Key（这个预设不是免 Key 的）");
                return;
            }
            status.setText("正在添加…");
            JSONObject body = new JSONObject();
            try {
                body.put("name", str(preset, "name").isEmpty()
                        ? name : str(preset, "name"));
                body.put("preset", str(preset, "id"));
                body.put("key", k);
                body.put("new", true);
                String[] eps = {"chat", "responses", "anthropic", "decide"};
                for (String ep : eps) {
                    if (!str(preset, ep).isEmpty()) body.put(ep, str(preset, ep));
                }
            } catch (Exception ignored) { }
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/provider/save",
                        body.toString(), MagpieApi.WRITE_MS);
                onUi(() -> {
                    if (r.ok()) {
                        onLoginConfirmed(key);
                    } else {
                        status.setText("添加失败：" + human(r));
                    }
                });
            });
        }));
        LinearLayout.LayoutParams lp = ui.wrap();
        lp.leftMargin = ui.dp(8);
        row.addView(compactButton("完整表单", false,
                () -> openProviderForm(preset, null, null)), lp);
        String keysUrl = str(preset, "keysUrl");
        if (!keysUrl.isEmpty()) {
            LinearLayout.LayoutParams lp2 = ui.wrap();
            lp2.leftMargin = ui.dp(8);
            row.addView(compactButton("去获取 Key", false,
                    () -> openUrl(keysUrl)), lp2);
        }
        box.addView(guardedHScroll(row));
        return box;
    }

    /**
     * 模型设置抽屉：顶部粘性遮罩头（图标跨两行高 + 大标题 + 小副标题
     * 「共选择n个模型 · m个免费」+ 右侧矩形圆角保存），
     * 全部改动只进本地草稿，点保存才 POST /api/provider/save 生效，
     * 下滑/返回/点遮罩丢弃。设置项按核心 ModelPref + serves 模式：
     * 选择/全选/首选（bestInFamily）/仅免费/不对外、显示名、推理档位、
     * 可看图（核心标 images 时）、同模型 same、本地 ID、系统提示词、
     * 速度档、API、价格输入/输出。能力自适应：核心没给的字段不出现。
     */
    private android.graphics.drawable.GradientDrawable roundTopBg() {
        android.graphics.drawable.GradientDrawable d =
                new android.graphics.drawable.GradientDrawable();
        d.setColor(ui.col(M3.SURFACE));
        float r = ui.dp(28);
        d.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        return d;
    }

    /** 模型是否免费：与项目现有口径一致（核心 free 布尔字段）。 */
    private static boolean isFreeModel(JSONObject m) {
        return m != null && m.optBoolean("free");
    }

    private void openModelDrawer(JSONObject provider) {
        List<JSONObject> models = objects(arr(provider, "models"));
        if (models.isEmpty()) {
            toast("这个供应商还没有模型表，先点「刷新模型」");
            return;
        }
        // ---- 本地草稿 ----
        Set<String> picked = new LinkedHashSet<>();
        for (JSONObject m : models) {
            if (m.optBoolean("on")) picked.add(str(m, "id"));
        }
        final boolean[] best = {provider.optBoolean("bestInFamily")};
        final boolean[] freeOnly = {provider.optBoolean("freeOnly")};
        final boolean[] none = {provider.optBoolean("noModels")};
        // 列表视图筛选：all / free / paid，只影响显示，不写进保存 body
        final String[] viewFilter = {freeOnly[0] ? "free" : "all"};
        JSONObject prefs = new JSONObject(); // modelId -> ModelPref 草稿
        Map<String, EditText> nameIn = new HashMap<>();
        Map<String, EditText> sameIn = new HashMap<>();
        Map<String, EditText> localIdIn = new HashMap<>();
        Map<String, EditText> systemIn = new HashMap<>();
        Map<String, EditText> priceIn = new HashMap<>();
        Map<String, EditText> priceOut = new HashMap<>();
        Map<String, ToggleSwitch> imageToggles = new HashMap<>();
        Map<String, String> tierPick = new HashMap<>();
        Map<String, Set<String>> effortPick = new HashMap<>();
        Map<String, EditText> apiIn = new HashMap<>();
        Map<String, EditText> contextIn = new HashMap<>();
        Map<String, String> kindPick = new HashMap<>();
        Set<String> detailOpen = new HashSet<>();

        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout root = ui.column();
        root.setBackground(roundTopBg());
        // 粘性头遮罩：不随列表滚动
        LinearLayout header = ui.column();
        header.setBackground(roundTopBg());
        header.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(10));
        View handle = new View(this);
        handle.setBackground(ui.round(ui.col(M3.OUTLINE_VARIANT), 999));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ui.dp(40), ui.dp(4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = ui.dp(10);
        header.addView(handle, hlp);
        LinearLayout headRow = ui.row();
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        String pname = str(provider, "name");
        if (pname.isEmpty()) pname = str(provider, "id");
        View icon = iconTile(ProviderIcons.ofProvider(this, provider), pname);
        icon.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        headRow.addView(icon);
        LinearLayout titles = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(12);
        TextView bigTitle = ui.text(pname, 20, M3.ON_SURFACE, true);
        bigTitle.setGravity(Gravity.LEFT);
        titles.addView(bigTitle);
        TextView subTitle = ui.text("", 12.5f, M3.ON_SURFACE_VARIANT, false);
        subTitle.setGravity(Gravity.LEFT);
        titles.addView(subTitle);
        headRow.addView(titles, tlp);
        TextView saveBtn = ui.text("保存", 14, M3.ON_PRIMARY, true);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setBackground(ui.round(ui.col(M3.PRIMARY), 10));
        saveBtn.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(72), ui.dp(40)));
        saveBtn.setContentDescription("保存模型设置");
        headRow.addView(saveBtn);
        header.addView(headRow);
        root.addView(header);
        root.addView(SheetKit.divider(this, ui));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(20));
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Runnable[] refresh = new Runnable[1];
        Runnable updateSub = () -> {
            int free = 0;
            for (JSONObject m : models) {
                if (picked.contains(str(m, "id")) && isFreeModel(m)) free++;
            }
            subTitle.setText("共选择" + picked.size() + "个模型 · " + free + "个免费");
        };
        refresh[0] = () -> {
            body.removeAllViews();
            updateSub.run();
            // serves 模式 + 全选
            LinearLayout modeRow = ui.row();
            modeRow.setLayoutParams(ui.matchWrap(10));
            List<TextView> modeChips = new ArrayList<>();
            modeChips.add(compactButton("全选", false, () -> {
                for (JSONObject m : models) picked.add(str(m, "id"));
                none[0] = false;
                refresh[0].run();
            }));
            modeChips.add(compactButton("全不选", false, () -> {
                picked.clear();
                refresh[0].run();
            }));
            modeChips.add(compactButton("首选最佳", best[0], () -> {
                best[0] = !best[0];
                if (best[0]) { freeOnly[0] = false; none[0] = false; }
                refresh[0].run();
            }));
            boolean hasFree = false;
            for (JSONObject m : models) if (isFreeModel(m)) hasFree = true;
            if (hasFree) {
                modeChips.add(compactButton("仅免费", freeOnly[0], () -> {
                    freeOnly[0] = !freeOnly[0];
                    if (freeOnly[0]) { best[0] = false; none[0] = false; }
                    viewFilter[0] = freeOnly[0] ? "free" : "all";
                    refresh[0].run();
                }));
            }
            modeChips.add(compactButton("不对外", none[0], () -> {
                none[0] = !none[0];
                if (none[0]) { best[0] = false; freeOnly[0] = false; }
                refresh[0].run();
            }));
            for (int i = 0; i < modeChips.size(); i++) {
                TextView chip = modeChips.get(i);
                if ((chip.getText().toString().equals("首选最佳") && best[0])
                        || (chip.getText().toString().equals("仅免费") && freeOnly[0])
                        || (chip.getText().toString().equals("不对外") && none[0])) {
                    chip.setBackground(ui.round(
                            ui.col(M3.SURFACE_CONTAINER_HIGHEST), 999));
                    chip.setTextColor(ui.col(M3.ON_SURFACE));
                }
                LinearLayout.LayoutParams lp = ui.wrap();
                if (i > 0) lp.leftMargin = ui.dp(8);
                modeRow.addView(chip, lp);
            }
            body.addView(guardedHScroll(modeRow));
            // 筛选不再另起一行：就靠上面 modeRow 的「仅免费」等按钮真实过滤列表
            body.addView(note("改动只在点右上角「保存」后生效；下滑关闭或返回会丢弃未保存改动。"));
            LinearLayout c = card();
            boolean firstVisible = true;
            for (int i = 0; i < models.size(); i++) {
                JSONObject m = models.get(i);
                boolean free = isFreeModel(m);
                if ("free".equals(viewFilter[0]) && !free) continue;
                if ("paid".equals(viewFilter[0]) && free) continue;
                if (!firstVisible) c.addView(SheetKit.divider(this, ui));
                firstVisible = false;
                String mid = str(m, "id");
                boolean on = picked.contains(mid);
                android.widget.CheckBox box = new android.widget.CheckBox(this);
                box.setChecked(on);
                box.setContentDescription(mid + " 是否对外提供");
                box.setOnCheckedChangeListener((b, checked) -> {
                    if (checked) { picked.add(mid); none[0] = false; }
                    else picked.remove(mid);
                    updateSub.run();
                });
                String mname = str(m, "name");
                if (mname.isEmpty()) mname = mid;
                StringBuilder sub = new StringBuilder(mid);
                if (m.optBoolean("images")) sub.append(" · 可看图");
                if (free) sub.append(" · 免费");
                if (m.optInt("context") > 0) {
                    // 上下文按常用单位显示（1000→K，1e6→M），不再是一长串纯数字
                    sub.append(" · 上下文 ").append(NativeData.tokens(m.optLong("context")));
                }
                List<String> efforts = strings(arr(m, "efforts"));
                if (!efforts.isEmpty()) {
                    sub.append(" · 推理 ").append(String.join("/", efforts));
                }
                if (!str(m, "kind").isEmpty()) {
                    sub.append(" · ").append(str(m, "kind"));
                }
                c.addView(listRow(null, mname, sub.toString(), box, () -> {
                    if (detailOpen.contains(mid)) detailOpen.remove(mid);
                    else detailOpen.add(mid);
                    refresh[0].run();
                }));
                if (detailOpen.contains(mid)) {
                    View detail = modelDetail(m, prefs, nameIn, sameIn,
                            localIdIn, systemIn, priceIn, priceOut, imageToggles,
                            tierPick, effortPick, apiIn, contextIn, kindPick);
                    // 单模型设置容器绝对居中：左右等量内缩 + 水平居中 gravity
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    dlp.gravity = Gravity.CENTER_HORIZONTAL;
                    int inset = ui.dp(28);
                    dlp.leftMargin = inset;
                    dlp.rightMargin = inset;
                    c.addView(detail, dlp);
                }
            }
            if (firstVisible) {
                c.addView(note("当前筛选下没有模型，点「全部」查看所有模型。"));
            }
            body.addView(c);
        };
        refresh[0].run();

        saveBtn.setOnClickListener(v -> {
            // 收割输入框进 prefs 草稿
            harvestModelPrefs(models, prefs, nameIn, sameIn, localIdIn,
                    systemIn, priceIn, priceOut, imageToggles, tierPick,
                    effortPick, apiIn, kindPick);
            JSONObject bodyJson = saveEchoBody(provider);
            try {
                JSONArray arr = new JSONArray();
                for (String id : picked) arr.put(id);
                bodyJson.put("models", arr);
                bodyJson.put("noModels", none[0] || picked.isEmpty());
                bodyJson.put("bestInFamily", best[0]);
                bodyJson.put("freeOnly", freeOnly[0]);
                bodyJson.put("unlisted", provider.optBoolean("unlisted"));
                if (prefs.length() > 0) bodyJson.put("modelPrefs", prefs);
                JSONObject contexts = new JSONObject();
                JSONObject oldContexts = provider.optJSONObject("contexts");
                if (oldContexts != null) {
                    java.util.Iterator<String> keys = oldContexts.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        contexts.put(k, oldContexts.get(k));
                    }
                }
                boolean contextsChanged = false;
                for (Map.Entry<String, EditText> e : contextIn.entrySet()) {
                    String cv = e.getValue().getText().toString().trim();
                    if (cv.isEmpty()) {
                        if (contexts.has(e.getKey())) {
                            contexts.remove(e.getKey());
                            contextsChanged = true;
                        }
                    } else {
                        contexts.put(e.getKey(), Integer.parseInt(cv));
                        contextsChanged = true;
                    }
                }
                if (contextsChanged) bodyJson.put("contexts", contexts);
            } catch (Exception ignored) { }
            saveBtn.setText("保存中…");
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/provider/save",
                        bodyJson.toString(), MagpieApi.WRITE_MS);
                onUi(() -> {
                    if (r.ok()) {
                        toast("模型设置已保存");
                        dialog.dismiss();
                        loadCatalog();
                    } else {
                        saveBtn.setText("保存");
                        toast("保存失败：" + human(r));
                    }
                });
            });
        });

        dialog.setContentView(root);
        android.view.Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                    android.graphics.Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    (int) (getResources().getDisplayMetrics().heightPixels * 0.88f));
            w.setDimAmount(0.45f);
        }
        // 下滑关闭丢弃草稿（与 SheetPanel 同手势：下滑跟手、过阈关闭）
        final float[] downY = {0};
        header.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY[0] = ev.getRawY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dy = Math.max(0, ev.getRawY() - downY[0]);
                    root.setTranslationY(dy);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (root.getTranslationY() > ui.dp(90)) {
                        dialog.dismiss();
                    } else {
                        root.animate().translationY(0).setDuration(180).start();
                    }
                    return true;
                default:
                    return false;
            }
        });
        dialog.show();
    }

    /** 模型设置的输入框行：比通用 fieldRow 更紧凑（fieldRow 被其它表单共用，不能改）。 */
    private View compactModelFieldRow(String label, EditText input) {
        View row = fieldRow(label, input);
        if (row instanceof LinearLayout) {
            LinearLayout ll = (LinearLayout) row;
            ll.setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(2));
            if (ll.getChildCount() > 1) {
                ViewGroup.LayoutParams p = ll.getChildAt(1).getLayoutParams();
                if (p instanceof LinearLayout.LayoutParams) {
                    ((LinearLayout.LayoutParams) p).topMargin = ui.dp(2);
                }
            }
        }
        return row;
    }

    private View modelDetail(JSONObject m, JSONObject prefs,
                             Map<String, EditText> nameIn,
                             Map<String, EditText> sameIn,
                             Map<String, EditText> localIdIn,
                             Map<String, EditText> systemIn,
                             Map<String, EditText> priceIn,
                             Map<String, EditText> priceOut,
                             Map<String, ToggleSwitch> imageToggles,
                             Map<String, String> tierPick,
                             Map<String, Set<String>> effortPick,
                             Map<String, EditText> apiIn,
                             Map<String, EditText> contextIn,
                             Map<String, String> kindPick) {
        String mid = str(m, "id");
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(12));
        EditText name = compactField("显示名（空=用原名）", false);
        String savedName = m.optBoolean("default") ? str(m, "name") : "";
        name.setText(savedName);
        nameIn.put(mid, name);
        box.addView(compactModelFieldRow("显示名", name));
        EditText same = compactField("同模型 id（空=按自身）", false);
        same.setText(str(m, "same"));
        sameIn.put(mid, same);
        box.addView(compactModelFieldRow("同模型", same));
        if (m.has("ids") || !str(m, "vendor").isEmpty()) {
            EditText local = compactField("本地列出 id（空=原 id）", false);
            local.setText(str(m, "vendor").isEmpty() ? "" : mid);
            localIdIn.put(mid, local);
            box.addView(compactModelFieldRow("本地 ID", local));
        }
        EditText system = compactField("系统提示词（空=无）", false);
        system.setText(str(m, "system"));
        systemIn.put(mid, system);
        box.addView(compactModelFieldRow("系统提示词", system));
        EditText api = compactField("指定协议 api（空=自动）", false);
        api.setText(str(m, "api"));
        apiIn.put(mid, api);
        box.addView(compactModelFieldRow("协议", api));
        EditText context = compactField("上下文上限（空=厂商值）", false);
        context.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        contextIn.put(mid, context);
        box.addView(compactModelFieldRow("上下文", context));
        LinearLayout kindRow = ui.row();
        kindRow.setLayoutParams(ui.matchWrap(8));
        kindRow.addView(ui.text("类型", 13, M3.ON_SURFACE_VARIANT, false));
        String[][] kinds = {{"", "自动"}, {"image", "图片"},
                {"video", "视频"}, {"speech", "语音"},
                {"transcription", "转写"}};
        String curKind = kindPick.containsKey(mid)
                ? kindPick.get(mid) : str(m, "kind");
        for (String[] k : kinds) {
            TextView chip = compactButton(k[1], k[0].equals(curKind), () -> {
                kindPick.put(mid, k[0]);
                toast("模型类型：" + k[1] + "（保存后生效）");
            });
            LinearLayout.LayoutParams klp = ui.wrap();
            klp.leftMargin = ui.dp(14);
            kindRow.addView(chip, klp);
        }
        // tags 行间距拉开：guardedHScroll 会替换行自身 lp，边距设在外层容器
        box.addView(guardedHScroll(kindRow), ui.matchWrap(14));
        // 速度档
        LinearLayout tierRow = ui.row();
        tierRow.setLayoutParams(ui.matchWrap(8));
        tierRow.addView(ui.text("速度档", 13, M3.ON_SURFACE_VARIANT, false));
        String[][] tiers = {{"", "常规"}, {"priority", "优先"},
                {"ultrafast", "极速"}};
        String curTier = tierPick.containsKey(mid)
                ? tierPick.get(mid) : str(m, "tier");
        for (String[] t : tiers) {
            TextView chip = compactButton(t[1], t[0].equals(curTier), () -> {
                tierPick.put(mid, t[0]);
                // 局部刷新：重开详情行由抽屉 refresh 统一处理时状态已存
                toast("速度档：" + t[1] + "（保存后生效）");
            });
            LinearLayout.LayoutParams lp = ui.wrap();
            lp.leftMargin = ui.dp(14);
            tierRow.addView(chip, lp);
        }
        box.addView(guardedHScroll(tierRow), ui.matchWrap(14));
        // 推理档位（核心给了 efforts 才出现）
        List<String> efforts = strings(arr(m, "efforts"));
        if (efforts.size() > 1) {
            Set<String> kept = effortPick.get(mid);
            if (kept == null) {
                kept = new LinkedHashSet<>(strings(arr(m, "kept")));
                if (kept.isEmpty()) kept.addAll(efforts);
                effortPick.put(mid, kept);
            }
            final Set<String> keptRef = kept;
            LinearLayout lvRow = ui.row();
            lvRow.setLayoutParams(ui.matchWrap(8));
            lvRow.addView(ui.text("推理档位", 13, M3.ON_SURFACE_VARIANT, false));
            for (String lv : efforts) {
                TextView chip = compactButton(lv, keptRef.contains(lv), () -> {
                    if (keptRef.contains(lv)) keptRef.remove(lv);
                    else keptRef.add(lv);
                    toast("推理档位已调整（保存后生效）");
                });
                LinearLayout.LayoutParams lp = ui.wrap();
                lp.leftMargin = ui.dp(14);
                lvRow.addView(chip, lp);
            }
            box.addView(guardedHScroll(lvRow), ui.matchWrap(14));
        }
        // 可看图：只在核心标记 images 能力时出现（能力自适应）
        if (m.optBoolean("images") || m.optBoolean("imageSet")) {
            LinearLayout imgRow = ui.row();
            imgRow.setGravity(Gravity.CENTER_VERTICAL);
            imgRow.setLayoutParams(ui.matchWrap(8));
            TextView label = ui.text("可看图", 13, M3.ON_SURFACE, false);
            imgRow.addView(label, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            ToggleSwitch toggle = new ToggleSwitch(this, ui,
                    m.optBoolean("images"));
            toggle.setContentDescription(mid + " 可看图开关");
            toggle.setLayoutParams(new LinearLayout.LayoutParams(
                    ui.dp(60), ui.dp(40)));
            imageToggles.put(mid, toggle);
            imgRow.addView(toggle);
            box.addView(imgRow);
        }
        // 价格 $/1M（核心给了 price/list 才出现）
        JSONObject price = m.optJSONObject("price");
        JSONObject list = m.optJSONObject("list");
        if (price != null || list != null) {
            LinearLayout priceRow = ui.row();
            priceRow.setLayoutParams(ui.matchWrap(8));
            EditText pin = compactField("输入 $/1M", false);
            pin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                    | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
            if (price != null && price.has("input")) {
                pin.setText(String.valueOf(price.optDouble("input")));
            }
            EditText pout = compactField("输出 $/1M", false);
            pout.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                    | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
            if (price != null && price.has("output")) {
                pout.setText(String.valueOf(price.optDouble("output")));
            }
            priceIn.put(mid, pin);
            priceOut.put(mid, pout);
            priceRow.addView(pin, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = ui.dp(8);
            priceRow.addView(pout, lp);
            box.addView(priceRow);
        }
        return box;
    }

    private void harvestModelPrefs(List<JSONObject> models, JSONObject prefs,
                                   Map<String, EditText> nameIn,
                                   Map<String, EditText> sameIn,
                                   Map<String, EditText> localIdIn,
                                   Map<String, EditText> systemIn,
                                   Map<String, EditText> priceIn,
                                   Map<String, EditText> priceOut,
                                   Map<String, ToggleSwitch> imageToggles,
                                   Map<String, String> tierPick,
                                   Map<String, Set<String>> effortPick,
                                   Map<String, EditText> apiIn,
                                   Map<String, String> kindPick) {
        for (JSONObject m : models) {
            String mid = str(m, "id");
            JSONObject pref = new JSONObject();
            try {
                EditText name = nameIn.get(mid);
                if (name != null) {
                    String v = name.getText().toString().trim();
                    String saved = m.optBoolean("default") ? str(m, "name") : "";
                    if (!v.equals(saved)) pref.put("name", v);
                }
                EditText same = sameIn.get(mid);
                if (same != null) {
                    String v = same.getText().toString().trim();
                    if (!v.equals(str(m, "same"))) pref.put("same", v);
                }
                EditText local = localIdIn.get(mid);
                if (local != null) {
                    String v = local.getText().toString().trim();
                    String saved = str(m, "vendor").isEmpty() ? "" : mid;
                    if (!v.equals(saved)) pref.put("id", v);
                }
                EditText system = systemIn.get(mid);
                if (system != null) {
                    String v = system.getText().toString().trim();
                    if (!v.equals(str(m, "system"))) pref.put("system", v);
                }
                EditText api = apiIn.get(mid);
                if (api != null) {
                    String v = api.getText().toString().trim();
                    if (!v.equals(str(m, "api"))) pref.put("api", v);
                }
                if (kindPick.containsKey(mid)
                        && !kindPick.get(mid).equals(str(m, "kind"))) {
                    pref.put("kind", kindPick.get(mid));
                }
                ToggleSwitch img = imageToggles.get(mid);
                if (img != null && img.isChecked() != m.optBoolean("images")) {
                    pref.put("images", img.isChecked());
                }
                if (tierPick.containsKey(mid)
                        && !tierPick.get(mid).equals(str(m, "tier"))) {
                    pref.put("tier", tierPick.get(mid));
                }
                Set<String> kept = effortPick.get(mid);
                List<String> efforts = strings(arr(m, "efforts"));
                if (kept != null && efforts.size() > 1) {
                    if (kept.isEmpty()) {
                        pref.put("reasonless", true);
                    } else if (kept.size() < efforts.size()) {
                        JSONArray arr = new JSONArray();
                        for (String lv : efforts) {
                            if (kept.contains(lv)) arr.put(lv);
                        }
                        pref.put("efforts", arr);
                    }
                }
                EditText pin = priceIn.get(mid);
                EditText pout = priceOut.get(mid);
                if (pin != null && pout != null) {
                    String vi = pin.getText().toString().trim();
                    String vo = pout.getText().toString().trim();
                    JSONObject old = m.optJSONObject("price");
                    if (vi.isEmpty() && vo.isEmpty()) {
                        if (old != null) pref.put("ownPrice", true);
                    } else if (!vi.isEmpty() && !vo.isEmpty()) {
                        JSONObject price = new JSONObject();
                        price.put("input", Double.parseDouble(vi));
                        price.put("output", Double.parseDouble(vo));
                        if (old != null) {
                            for (String k : new String[]{"cache_read",
                                    "cache_write", "cache_write_1h"}) {
                                if (old.has(k)) price.put(k, old.get(k));
                            }
                        }
                        pref.put("price", price);
                    }
                }
                if (pref.length() > 0) prefs.put(mid, pref);
            } catch (Exception ignored) { }
        }
    }

    /** save 整表回填未改字段（0.4.3 buildSaveBody 同口径）。 */
    private JSONObject saveEchoBody(JSONObject provider) {
        String[] fields = {"name", "preset", "chat", "responses", "anthropic",
                "gemini", "decide", "catalog", "baseAPI", "headers", "extraBody",
                "replyHeaders", "passHeaders", "searches", "pinUpstream",
                "unredacted", "countFree", "billing", "fallback", "proxy",
                "accountProxies", "balanceURL", "balancePath", "balanceMethod",
                "modelsURL", "hiddenDrawers", "hiddenVideomakers",
                "hiddenApiModels", "contexts", "maxImages", "zhipuTeam",
                "vertex", "quotaGroups", "mediaURL", "mediaAPI"};
        JSONObject body = new JSONObject();
        try {
            for (String f : fields) {
                if (provider.has(f) && !provider.isNull(f)) {
                    body.put(f, provider.get(f));
                }
            }
            body.put("id", str(provider, "id"));
        } catch (Exception ignored) { }
        return body;
    }

    // ------------------------------------------------------------------
    // 添加表单（预设 / 自定义 / 粘贴 / 复制共用）
    // ------------------------------------------------------------------

    private void openProviderForm(JSONObject preset, PasteParse.Draft paste,
                                  JSONObject copyOf) {
        LinearLayout content = ui.column();
        boolean custom = preset == null;
        String presetName = preset == null ? "" : str(preset, "name");

        if (paste != null && !paste.note.isEmpty()) {
            content.addView(stateCard(paste.note,
                    paste.placeholderKey != null
                            ? "其中 " + paste.placeholderKey + " 只是占位符，请填自己的 Key"
                            : "已预填到下面，核对后保存。", null, null));
        }

        // 地区 / 套餐
        List<JSONObject> regions = preset == null
                ? new ArrayList<>() : objects(arr(preset, "regions"));
        final int[] regionIdx = {0};
        LinearLayout regionRow = ui.row();
        if (regions.size() > 1) {
            content.addView(section(str(preset, "regionLabel").isEmpty()
                    ? "地区 / 套餐" : str(preset, "regionLabel")));
            content.addView(regionRow);
        }

        EditText nameIn = field("供应商名称", false);
        nameIn.setText(copyOf != null ? str(copyOf, "name") + " 副本"
                : paste != null && !paste.name.isEmpty() ? paste.name : presetName);
        EditText baseIn = field("https://example.com/v1", false);
        if (paste != null) baseIn.setText(paste.baseUrl);
        if (preset != null && (!str(preset, "endpoint").isEmpty()
                || "local".equals(str(preset, "kind")))) {
            baseIn.setText("local".equals(str(preset, "kind"))
                    ? str(preset, "chat") : "");
            baseIn.setHint(str(preset, "endpoint").isEmpty()
                    ? str(preset, "chat") : str(preset, "endpoint"));
        }
        final String[] customApi = {paste != null ? paste.api : "chat"};
        EditText keyIn = field(preset != null && preset.optBoolean("noKey")
                ? "可不填（免 Key）"
                : copyOf != null ? "留空沿用原 Key" : "粘贴 API Key", true);
        if (paste != null) keyIn.setText(paste.key);
        EditText modelsIn = field("手工模型 id，逗号分隔（可选）", false);
        if (paste != null && paste.model != null) modelsIn.setText(paste.model);
        EditText vertexProject = field("Google Cloud project id", false);
        EditText vertexLocation = field("global", false);
        vertexLocation.setText("global");
        EditText accessId = field("Access Key ID（可选）", false);
        EditText accessSecret = field("Secret Access Key（可选）", true);

        content.addView(section("基本"));
        LinearLayout basic = card();
        basic.addView(fieldRow("名称", nameIn));
        if (custom) {
            basic.addView(SheetKit.divider(this, ui));
            LinearLayout apiBox = ui.column();
            apiBox.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            apiBox.addView(ui.text("API 类型", 12.5f, M3.ON_SURFACE_VARIANT, true));
            LinearLayout apiRow = ui.row();
            apiRow.setLayoutParams(ui.matchWrap(8));
            String[][] apis = {{"chat", "OpenAI 兼容"}, {"responses", "Responses"},
                    {"anthropic", "Anthropic"}, {"gemini", "Gemini"}};
            List<TextView> apiChips = new ArrayList<>();
            for (String[] a : apis) {
                TextView chip = ghostButton(a[1], () -> {
                    customApi[0] = a[0];
                    for (int i = 0; i < apiChips.size(); i++) {
                        boolean on = apis[i][0].equals(customApi[0]);
                        apiChips.get(i).setBackground(on
                                ? ui.round(ui.col(M3.PRIMARY), 999)
                                : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST),
                                999, ui.col(M3.OUTLINE_VARIANT), 1));
                        apiChips.get(i).setTextColor(
                                ui.col(on ? M3.ON_PRIMARY : M3.PRIMARY));
                    }
                });
                LinearLayout.LayoutParams clp = ui.wrap();
                clp.rightMargin = ui.dp(8);
                apiChips.add(chip);
                apiRow.addView(chip, clp);
            }
            // 初始选中态
            for (int i = 0; i < apis.length; i++) {
                if (apis[i][0].equals(customApi[0])) {
                    apiChips.get(i).setBackground(ui.round(ui.col(M3.PRIMARY), 999));
                    apiChips.get(i).setTextColor(ui.col(M3.ON_PRIMARY));
                }
            }
            apiBox.addView(guardedHScroll(apiRow));
            basic.addView(apiBox);
            basic.addView(SheetKit.divider(this, ui));
            basic.addView(fieldRow("Base URL", baseIn));
        } else if (!str(preset, "endpoint").isEmpty()
                || "local".equals(str(preset, "kind"))) {
            basic.addView(SheetKit.divider(this, ui));
            basic.addView(fieldRow("remote".equals(str(preset, "kind"))
                    ? "Magpie 地址" : "地址", baseIn));
        }
        if (preset != null && preset.optBoolean("vertex")) {
            basic.addView(SheetKit.divider(this, ui));
            basic.addView(fieldRow("项目 id", vertexProject));
            basic.addView(SheetKit.divider(this, ui));
            basic.addView(fieldRow("Location", vertexLocation));
        }
        content.addView(basic);
        if (preset != null && !str(preset, "endpointHint").isEmpty()) {
            content.addView(note(str(preset, "endpointHint")));
        } else if (preset != null && "local".equals(str(preset, "kind"))) {
            content.addView(note("本机地址在手机上指手机本身；服务跑在电脑上时填电脑的局域网地址。"));
        } else if (custom) {
            content.addView(note("OpenAI 兼容填到 /v1，Anthropic 填根地址。不确定类型可用下方「检测 API 类型」。"));
        } else if (preset != null) {
            content.addView(note("端点：" + str(preset, "chat")));
        }

        content.addView(section("API Key"));
        LinearLayout keyCard = card();
        LinearLayout keyRow = ui.row();
        keyRow.setGravity(Gravity.CENTER_VERTICAL);
        keyRow.setPadding(ui.dp(14), ui.dp(10), ui.dp(8), ui.dp(10));
        LinearLayout keyTexts = ui.column();
        keyTexts.addView(ui.text("Key", 12.5f, M3.ON_SURFACE_VARIANT, true));
        keyIn.setLayoutParams(ui.matchWrap(6));
        keyTexts.addView(keyIn);
        keyRow.addView(keyTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView eye = ui.text("显示", 13, M3.PRIMARY, true);
        eye.setGravity(Gravity.CENTER);
        eye.setMinWidth(ui.dp(48));
        eye.setMinHeight(ui.dp(48));
        eye.setContentDescription("显示或隐藏 Key");
        final boolean[] shown = {false};
        eye.setOnClickListener(v -> {
            shown[0] = !shown[0];
            keyIn.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    | (shown[0] ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            eye.setText(shown[0] ? "隐藏" : "显示");
        });
        keyRow.addView(eye);
        keyCard.addView(keyRow);
        if (preset != null && preset.optBoolean("accessKey")) {
            keyCard.addView(SheetKit.divider(this, ui));
            keyCard.addView(fieldRow("Access Key ID", accessId));
            keyCard.addView(SheetKit.divider(this, ui));
            keyCard.addView(fieldRow("Secret Access Key", accessSecret));
        }
        content.addView(keyCard);
        TextView keyHint = note("Key 只存核心，不进 App 日志。");
        content.addView(keyHint);
        keyIn.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override
            public void afterTextChanged(Editable s) {
                String hint = PasteParse.keyPrefixHint(s.toString());
                keyHint.setText(hint != null ? hint : "Key 只存核心，不进 App 日志。");
            }
        });
        String keysUrl = preset == null ? "" : str(preset, "keysUrl");
        if (!keysUrl.isEmpty()) {
            TextView getKey = ghostButton("去获取 Key", () -> openUrl(keysUrl));
            getKey.setLayoutParams(ui.matchWrap(8));
            content.addView(getKey);
        }

        content.addView(section("模型"));
        LinearLayout modelCard = card();
        modelCard.addView(fieldRow("手工模型", modelsIn));
        content.addView(modelCard);
        LinearLayout fetchedBox = ui.column();
        content.addView(fetchedBox);
        final List<String> fetched = new ArrayList<>();
        final Set<String> picked = new HashSet<>();

        TextView status = note("");
        content.addView(status);

        // 地区 chips（在表单构建后挂，回调只改下标）
        if (regions.size() > 1) {
            List<TextView> chips = new ArrayList<>();
            for (int i = 0; i < regions.size(); i++) {
                final int idx = i;
                TextView chip = ghostButton(str(regions.get(i), "name"), () -> {
                    regionIdx[0] = idx;
                    fetched.clear();
                    picked.clear();
                    fetchedBox.removeAllViews();
                    for (int j = 0; j < chips.size(); j++) {
                        boolean on = j == idx;
                        chips.get(j).setBackground(on
                                ? ui.round(ui.col(M3.PRIMARY), 999)
                                : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST),
                                999, ui.col(M3.OUTLINE_VARIANT), 1));
                        chips.get(j).setTextColor(
                                ui.col(on ? M3.ON_PRIMARY : M3.PRIMARY));
                    }
                });
                if (i == 0) {
                    chip.setBackground(ui.round(ui.col(M3.PRIMARY), 999));
                    chip.setTextColor(ui.col(M3.ON_PRIMARY));
                }
                LinearLayout.LayoutParams clp = ui.wrap();
                clp.rightMargin = ui.dp(8);
                chips.add(chip);
                regionRow.addView(chip, clp);
            }
        }

        java.util.function.Supplier<JSONObject> bodyOf = () -> {
            JSONObject b = new JSONObject();
            try {
                final String name = !(nameIn.getText().toString().trim()).isEmpty() ? (nameIn.getText().toString().trim()) : (presetName.isEmpty() ? "自定义供应商" : presetName);
                b.put("name", name);
                if (preset != null) b.put("preset", str(preset, "id"));
                b.put("key", keyIn.getText().toString().trim());
                JSONObject region = regions.isEmpty() ? null : regions.get(regionIdx[0]);
                if (custom) {
                    String base = baseIn.getText().toString().trim()
                            .replaceAll("/+$", "");
                    if (!base.isEmpty()) b.put(customApi[0], base);
                    b.put("baseAPI", customApi[0]);
                } else if (!str(preset, "endpoint").isEmpty()) {
                    String url = baseIn.getText().toString().trim();
                    if (!url.isEmpty()) b.put("chat", url);
                } else if ("local".equals(str(preset, "kind"))
                        && !baseIn.getText().toString().trim().isEmpty()
                        && !baseIn.getText().toString().trim()
                        .equals(str(preset, "chat"))) {
                    String chat = baseIn.getText().toString().trim()
                            .replaceAll("/+$", "");
                    b.put("chat", chat);
                    if (!str(preset, "anthropic").isEmpty()) {
                        b.put("anthropic", chat.replaceAll("/v1$", ""));
                    }
                } else {
                    putEndpoint(b, "chat", region, preset);
                    putEndpoint(b, "responses", region, preset);
                    putEndpoint(b, "anthropic", region, preset);
                    putEndpoint(b, "decide", region, preset);
                }
                List<String> models = new ArrayList<>(picked);
                for (String m : modelsIn.getText().toString()
                        .split("[,，\\n ]+")) {
                    if (!m.trim().isEmpty() && !models.contains(m.trim())) {
                        models.add(m.trim());
                    }
                }
                if (!models.isEmpty()) b.put("models", new JSONArray(models));
                if (preset != null && preset.optBoolean("keyPlans") && region != null) {
                    b.put("keyPlan", str(region, "id"));
                }
                if (preset != null && preset.optBoolean("vertex")
                        && !vertexProject.getText().toString().trim().isEmpty()) {
                    b.put("vertex", new JSONObject()
                            .put("project", vertexProject.getText().toString().trim())
                            .put("location", vertexLocation.getText().toString()
                                    .trim().isEmpty() ? "global"
                                    : vertexLocation.getText().toString().trim()));
                }
                if (!accessId.getText().toString().trim().isEmpty()) {
                    b.put("accessKeyID", accessId.getText().toString().trim());
                }
                if (!accessSecret.getText().toString().trim().isEmpty()) {
                    b.put("secretAccessKey", accessSecret.getText().toString().trim());
                }
                b.put("new", true);
                if (copyOf != null) b.put("copyOf", str(copyOf, "id"));
            } catch (Exception ignored) { }
            return b;
        };

        java.util.function.Function<Boolean, String> validate = forSave -> {
            if (custom && nameIn.getText().toString().trim().isEmpty()) {
                return "先给供应商起个名字";
            }
            if (preset != null && !str(preset, "endpoint").isEmpty()
                    && baseIn.getText().toString().trim().isEmpty()) {
                return str(preset, "endpointNeeded").isEmpty()
                        ? "需要填地址" : str(preset, "endpointNeeded");
            }
            if (custom && baseIn.getText().toString().trim().isEmpty()) {
                return "需要填 Base URL";
            }
            if (preset != null && preset.optBoolean("vertex")
                    && vertexProject.getText().toString().trim().isEmpty()
                    && keyIn.getText().toString().trim().isEmpty()) {
                return "Vertex 需要 Google Cloud 项目 id（或填 API Key 走 express 模式）";
            }
            boolean keyOptional = (preset != null
                    && (preset.optBoolean("noKey") || preset.optBoolean("vertex")))
                    || copyOf != null;
            if (forSave && keyIn.getText().toString().trim().isEmpty()
                    && !keyOptional) {
                return "需要填 API Key（这个预设不是免 Key 的）";
            }
            return null;
        };

        LinearLayout actions = ui.row();
        actions.setLayoutParams(ui.matchWrap(16));
        TextView testBtn = ghostButton("测试连通", () -> {
            String err = validate.apply(false);
            if (err != null) { status.setText(err); return; }
            status.setText("正在测试…");
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/provider/test",
                        bodyOf.get().toString(), MagpieApi.WRITE_MS);
                onUi(() -> status.setText(r.ok()
                        ? testResultsText(r.json()) : "测试没跑成：" + human(r)));
            });
        });
        TextView detectBtn = ghostButton("检测 API 类型", () -> {
            String err = validate.apply(false);
            if (err != null) { status.setText(err); return; }
            status.setText("正在逐个 API 类型检测…");
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/provider/detect",
                        bodyOf.get().toString(), MagpieApi.WRITE_MS);
                onUi(() -> status.setText(r.ok()
                        ? testResultsText(r.json()) : "检测没跑成：" + human(r)));
            });
        });
        TextView listBtn = ghostButton("拉模型表", () -> {
            String err = validate.apply(false);
            if (err != null) { status.setText(err); return; }
            status.setText("正在拉模型表…");
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/provider/list",
                        bodyOf.get().toString(), MagpieApi.WRITE_MS);
                onUi(() -> {
                    if (!r.ok() || r.json() == null) {
                        status.setText("拉模型失败：" + human(r) + " 也可以手工填模型 id。");
                        return;
                    }
                    fetched.clear();
                    picked.clear();
                    fetched.addAll(strings(arr(r.json(), "models")));
                    if (fetched.isEmpty()) {
                        // 核心不同版本字段兜底：results[].model
                        for (JSONObject x : objects(arr(r.json(), "results"))) {
                            if (!str(x, "model").isEmpty()) fetched.add(str(x, "model"));
                        }
                    }
                    status.setText("拉到 " + fetched.size() + " 个模型，勾选要用的（不勾则用厂商列表）。");
                    fetchedBox.removeAllViews();
                    LinearLayout c = card();
                    for (int i = 0; i < fetched.size(); i++) {
                        String mid = fetched.get(i);
                        if (i > 0) c.addView(SheetKit.divider(this, ui));
                        android.widget.CheckBox box = new android.widget.CheckBox(this);
                        box.setMinHeight(ui.dp(48));
                        box.setOnCheckedChangeListener((btn, checked) -> {
                            if (checked) picked.add(mid);
                            else picked.remove(mid);
                        });
                        c.addView(listRow(null, mid, "", box,
                                () -> box.setChecked(!box.isChecked())));
                    }
                    fetchedBox.addView(c);
                });
            });
        });
        LinearLayout.LayoutParams alp = ui.wrap();
        alp.rightMargin = ui.dp(8);
        actions.addView(testBtn, alp);
        LinearLayout.LayoutParams alp2 = ui.wrap();
        alp2.rightMargin = ui.dp(8);
        actions.addView(detectBtn, alp2);
        actions.addView(listBtn);
        content.addView(guardedHScroll(actions));

        TextView save = primaryButton(copyOf != null ? "保存副本" : "保存并添加", () -> {
            String err = validate.apply(true);
            if (err != null) { status.setText(err); return; }
            status.setText("正在保存并拉模型表…");
            JSONObject body = bodyOf.get();
            try {
                String id = preset != null ? str(preset, "id")
                        : PasteParse.slugOf(nameIn.getText().toString());
                if (id.isEmpty()) {
                    id = PasteParse.hostOf(baseIn.getText().toString());
                }
                if (!id.isEmpty()) body.put("id", id);
            } catch (Exception ignored) { }
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/provider/save",
                        body.toString(), MagpieApi.WRITE_MS);
                onUi(() -> {
                    if (r.ok()) {
                        toast("已添加，正在刷新…");
                        QuotaCache.reset();
                        closeOverlays();
                        loadCatalog();
                    } else {
                        status.setText("保存失败：" + human(r)
                                + " 改好后可直接重试，不会重复添加。");
                    }
                });
            });
        });
        save.setLayoutParams(ui.matchWrap(16));
        content.addView(save);
        content.addView(note("保存走核心 POST /api/provider/save；同 Key 同地址重复添加会被核心拒绝并说明原因。"));

        pushOverlay(copyOf != null ? "复制供应商"
                : preset != null ? "添加 " + presetName : "自定义供应商", content);
    }

    private static void putEndpoint(JSONObject b, String field,
                                    JSONObject region, JSONObject preset) {
        try {
            String v = region != null ? str(region, field) : "";
            if (v.isEmpty()) v = str(preset, field);
            if (!v.isEmpty()) b.put(field, v);
        } catch (Exception ignored) { }
    }

    private static String testResultsText(JSONObject o) {
        if (o == null) return "核心返回的数据没读懂，请重试。";
        StringBuilder sb = new StringBuilder();
        for (JSONObject r : objects(arr(o, "results"))) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(str(r, "protocol")).append("：")
                    .append(r.optBoolean("ok") ? "通" : "不通");
            if (r.optInt("status") > 0) sb.append(" · HTTP ").append(r.optInt("status"));
            if (r.optLong("ms") > 0) sb.append(" · ").append(r.optLong("ms")).append("ms");
            if (!str(r, "model").isEmpty()) sb.append(" · ").append(str(r, "model"));
            if (!str(r, "error").isEmpty()) sb.append(" · ").append(str(r, "error"));
        }
        if (sb.length() == 0) {
            String err = str(o, "error");
            return err.isEmpty() ? "测试完成，核心没给明细。" : err;
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // 内置订阅直登
    // ------------------------------------------------------------------

    private final java.util.concurrent.atomic.AtomicInteger signInGen =
            new java.util.concurrent.atomic.AtomicInteger();

    private void openDirectSignIn(String[] sub) {
        pushOverlay("登录 " + sub[1], buildDirectSignInPanel(sub, "sub:" + sub[0]));
    }

    /** 直登行内面板（紧凑）：方法按钮/输入直接展开在行下方，链接直接跳转浏览器。 */
    private View buildDirectSignInPanel(String[] sub, String expandKey) {
        String agent = sub[0];
        LinearLayout content = ui.column();
        TextView intro = ui.text("登录方式", 13, M3.ON_SURFACE, true);
        intro.setAlpha(0.8f);
        intro.setLayoutParams(ui.matchWrap(16));
        content.addView(intro);
        TextView introSub = note(sub[4] + "。凭据保存在本机核心。");
        introSub.setLayoutParams(ui.matchWrap(4));
        content.addView(introSub);
        TextView status = note("");
        final String[] signInId = {""};
        final boolean[] riskOk = {hasSubAccount(agent)};

        if ("1".equals(sub[5]) && !riskOk[0]) {
            LinearLayout risk = card();
            LinearLayout box = ui.column();
            box.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
            box.addView(ui.text("封号风险提示", 15, M3.ON_SURFACE, true));
            TextView s = ui.text("通过第三方客户端走订阅额度，可能被厂商封号。"
                    + "确认了解后再开始登录。", 12.5f, M3.ON_SURFACE_VARIANT, false);
            s.setLayoutParams(ui.matchWrap(4));
            box.addView(s);
            TextView ok = compactButton("我了解，继续", true, () -> {
                riskOk[0] = true;
                risk.setVisibility(View.GONE);
            });
            ok.setLayoutParams(ui.matchWrap(12));
            box.addView(ok);
            risk.addView(box);
            content.addView(risk);
        }

        final int[] codexWay = {0};
        EditText gheHost = compactField("GitHub Enterprise 主机（可选）", false);
        if ("codex".equals(agent)) {
            content.addView(section("登录方式"));
            LinearLayout row = ui.row();
            TextView device = compactButton("设备码（推荐）", false, () -> codexWay[0] = 0);
            TextView oauth = compactButton("浏览器 OAuth", false, () -> codexWay[0] = 1);
            LinearLayout.LayoutParams olp = ui.wrap();
            olp.leftMargin = ui.dp(8);
            row.addView(device);
            row.addView(oauth, olp);
            content.addView(row);
        }
        if ("copilot".equals(agent)) {
            LinearLayout c = card();
            c.addView(fieldRow("Enterprise 主机", gheHost));
            content.addView(c);
        }

        EditText pasteIn = compactField("粘贴浏览器最终地址或页面显示的代码", false);
        LinearLayout pasteCard = card();
        pasteCard.addView(fieldRow("粘贴回调 / 代码", pasteIn));
        pasteCard.setVisibility(View.GONE);
        content.addView(pasteCard);
        TextView pasteBtn = compactButton("提交粘贴内容", false, () -> {
            String v = pasteIn.getText().toString().trim();
            if (v.isEmpty() || signInId[0].isEmpty()) {
                toast("先开始登录，再粘贴");
                return;
            }
            JSONObject body = new JSONObject();
            try { body.put("url", v); } catch (Exception ignored) { }
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this,
                        "/api/signin/" + Uri.encode(signInId[0]) + "/callback",
                        body.toString(), MagpieApi.READ_MS);
                onUi(() -> toast(r.ok() ? "已提交，等待核心确认…"
                        : "提交失败：" + human(r)));
            });
        });
        pasteBtn.setVisibility(View.GONE);
        pasteBtn.setLayoutParams(ui.matchWrap(8));
        content.addView(pasteBtn);

        TextView start = compactButton("开始登录", true, () -> {
            if (!riskOk[0]) {
                toast("先确认封号风险提示");
                return;
            }
            status.setText("正在启动登录…");
            pendingLoginKey = expandKey;
            pendingLoginAccounts = totalAccounts();
            JSONObject body = new JSONObject();
            try {
                body.put("agent", agent);
                if ("codex".equals(agent) && codexWay[0] == 0) {
                    body.put("site", "device");
                }
                if ("copilot".equals(agent)
                        && !gheHost.getText().toString().trim().isEmpty()) {
                    body.put("site", gheHost.getText().toString().trim());
                }
            } catch (Exception ignored) { }
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/signin",
                        body.toString(), MagpieApi.READ_SLOW_MS);
                onUi(() -> {
                    if (!r.ok() || r.json() == null) {
                        status.setText("登录启动失败：" + human(r));
                        return;
                    }
                    signInId[0] = str(r.json(), "id");
                    showSignInState(r.json(), status, pasteCard, pasteBtn);
                    pollSignIn(signInId[0], status, pasteCard, pasteBtn);
                });
            });
        });
        start.setLayoutParams(ui.matchWrap(16));
        content.addView(start);

        LinearLayout row = ui.row();
        row.setLayoutParams(ui.matchWrap(8));
        TextView cancel = compactButton("取消登录", false, () -> {
            signInGen.incrementAndGet();
            if (!signInId[0].isEmpty()) {
                bg(() -> MagpieApi.post(this,
                        "/api/signin/" + Uri.encode(signInId[0]) + "/cancel",
                        "{}", MagpieApi.READ_MS));
            }
            status.setText("已取消");
        });
        row.addView(cancel);
        content.addView(row);
        content.addView(status);

        if ("claude".equals(agent)) {
            content.addView(section("或粘贴 setup-token"));
            EditText tokenIn = compactField("Claude setup-token", true);
            LinearLayout c = card();
            c.addView(fieldRow("setup-token", tokenIn));
            content.addView(c);
            TextView tokenBtn = compactButton("用 setup-token 添加", true, () -> {
                String token = tokenIn.getText().toString().trim();
                if (token.isEmpty()) { toast("先粘贴 setup-token"); return; }
                JSONObject body = new JSONObject();
                try { body.put("token", token); } catch (Exception ignored) { }
                bg(() -> {
                    MagpieApi.Result r = MagpieApi.post(this,
                            "/api/signin/claude-token", body.toString(),
                            MagpieApi.WRITE_MS);
                    onUi(() -> {
                        if (r.ok()) {
                            onLoginConfirmed(expandKey);
                        } else {
                            status.setText("添加失败：" + human(r));
                        }
                    });
                });
            });
            tokenBtn.setLayoutParams(ui.matchWrap(12));
            content.addView(tokenBtn);
        }
        return content;
    }

    private void showSignInState(JSONObject o, TextView status,
                                 View pasteCard, View pasteBtn) {
        String state = str(o, "state");
        StringBuilder sb = new StringBuilder();
        switch (state) {
            case "installing":
                sb.append("正在准备登录工具");
                if (!str(o, "installing").isEmpty()) {
                    sb.append("：").append(str(o, "installing"));
                }
                break;
            case "waiting": sb.append("等待浏览器授权完成…"); break;
            case "done":
                sb.append("登录成功");
                if (!str(o, "user").isEmpty()) sb.append("：").append(str(o, "user"));
                if (!str(o, "plan").isEmpty()) sb.append("（").append(str(o, "plan")).append("）");
                break;
            case "failed":
                sb.append("登录失败：").append(str(o, "error").isEmpty()
                        ? "请重试" : str(o, "error"));
                break;
            case "canceled": sb.append("已取消"); break;
            default: sb.append("状态：").append(state);
        }
        if (!str(o, "code").isEmpty()) {
            sb.append("\n设备码：").append(str(o, "code"));
            copyText("设备码", str(o, "code"));
        }
        if (!str(o, "instructions").isEmpty()) {
            sb.append("\n").append(str(o, "instructions"));
        }
        status.setText(sb.toString());
        boolean needsPaste = o.optBoolean("pasteCallback")
                || o.optBoolean("pasteCode") || o.optBoolean("pasteKey");
        pasteCard.setVisibility(needsPaste ? View.VISIBLE : View.GONE);
        pasteBtn.setVisibility(needsPaste ? View.VISIBLE : View.GONE);
        String url = str(o, "url");
        if (!url.isEmpty() && !o.optBoolean("opened") && !o.optBoolean("linkOnly")
                && ("waiting".equals(state) || "installing".equals(state))) {
            if (!url.equals(status.getTag())) {
                status.setTag(url);
                openUrl(url);
            }
        }
    }

    private void pollSignIn(String id, TextView status, View pasteCard, View pasteBtn) {
        int gen = signInGen.incrementAndGet();
        bg(() -> {
            int failures = 0;
            while (gen == signInGen.get() && !destroyed) {
                try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                MagpieApi.Result r = MagpieApi.get(this,
                        "/api/signin/" + Uri.encode(id),
                        MagpieApi.CONNECT_MS, MagpieApi.READ_MS);
                if (!r.ok() || r.json() == null) {
                    if (++failures >= 5) {
                        onUi(() -> status.setText(
                                "登录状态读不到了，先确认网关在运行，再重试登录。"));
                        return;
                    }
                    continue;
                }
                failures = 0;
                JSONObject o = r.json();
                String state = str(o, "state");
                onUi(() -> showSignInState(o, status, pasteCard, pasteBtn));
                if ("done".equals(state)) {
                    onUi(() -> onLoginConfirmed(pendingLoginKey));
                    return;
                }
                if ("failed".equals(state) || "canceled".equals(state)) return;
            }
        });
    }

    // ------------------------------------------------------------------
    // 插件页
    // ------------------------------------------------------------------

    private void loadPlugins() {
        if (pluginLoading) return;
        pluginLoading = true;
        renderPlugins();
        renderInstalledPage();
        // 已安装页只依赖 /api/plugins：先拉它、先渲染，不被发现页的
        // listings/github/builtin/updates 串行拖住（真机反馈加载慢/出不来）。
        bg(() -> {
            MagpieApi.Result state = MagpieApi.get(this, "/api/plugins",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_SLOW_MS);
            onUi(() -> {
                if (state.ok() && state.json() != null) {
                    pluginsState = state.json();
                    pluginError = null;
                } else if (pluginsState == null) {
                    pluginError = human(state);
                }
                renderPlugins();
                renderInstalledPage();
                updateSearchVisibility(false, 0);
            });
        });
        bg(() -> {
            MagpieApi.Result list = MagpieApi.get(this, "/api/plugins/listings",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_SLOW_MS);
            MagpieApi.Result gh = MagpieApi.get(this, "/api/plugins/github",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_SLOW_MS);
            onUi(() -> {
                if (list.ok() && list.json() != null) {
                    listings = arr(list.json(), "listings");
                }
                if (gh.ok() && gh.json() != null) {
                    githubRepos = arr(gh.json(), "repos");
                }
                renderPlugins();
            });
        });
        bg(() -> {
            MagpieApi.Result bi = MagpieApi.get(this, "/api/plugins/builtin",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_MS);
            MagpieApi.Result up = MagpieApi.get(this, "/api/plugins/updates",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_MS);
            onUi(() -> {
                pluginLoading = false;
                if (bi.ok() && bi.array() != null) builtins = bi.array();
                if (up.ok() && up.json() != null) {
                    waitingUpdates = arr(up.json(), "waiting");
                }
                renderInstalledPage();
            });
        });
    }

    private List<JSONObject> installedPlugins() {
        return objects(arr(pluginsState, "plugins"));
    }

    private boolean isInstalled(String pkg, String spec) {
        for (JSONObject p : installedPlugins()) {
            String have = str(p, "package");
            if (have.isEmpty()) have = packageNameOf(str(p, "spec"));
            if (have.equals(pkg) || str(p, "spec").equals(spec)) return true;
        }
        return false;
    }

    private static String packageNameOf(String spec) {
        String s = spec == null ? "" : spec.trim();
        if (s.startsWith("github:") || s.contains("://") || s.startsWith("/")
                || s.startsWith(".")) {
            return s;
        }
        int at = s.lastIndexOf('@');
        if (at > 0) s = s.substring(0, at);
        return s;
    }

    // ------------------------------------------------------------------
    // 插件页：严格按核心网页版「发现」数据形式
    // 一市集：listings + GitHub tagged 合并去重，种类分架
    // （订阅/中间件/Agents/工具/页面），架内按热度排序，
    // 卡片=图标+名+作者行+简介+meta chips+动作按钮。已安装不置顶。
    // ------------------------------------------------------------------

    private static String kindOf(JSONObject l) {
        switch (str(l, "kind")) {
            case "middleware": case "hooks": return "mw";
            case "agent": return "ag";
            case "tools": return "tl";
            case "page": case "panel": case "panels": return "pg";
            default: return "pv";
        }
    }

    private static String kindLabel(String kind) {
        switch (kind) {
            case "mw": return "中间件";
            case "ag": return "Agents";
            case "tl": return "工具";
            case "pg": return "页面";
            default: return "订阅";
        }
    }

    private static String shelfLabel(String kind) {
        switch (kind) {
            case "mw": return "网关中间件";
            case "ag": return "Agents";
            case "tl": return "Agent 工具";
            case "pg": return "页面";
            default: return "订阅";
        }
    }

    /** 发现全集：listings + GitHub（已在 listings 的去重），同网页 everything()。 */
    private List<JSONObject> discoverAll() {
        List<JSONObject> out = new ArrayList<>();
        Set<String> listed = new HashSet<>();
        for (JSONObject l : objects(listings)) {
            listed.add(str(l, "package"));
            out.add(l);
        }
        for (JSONObject g : objects(githubRepos)) {
            String pkg = str(g, "package");
            if (!pkg.isEmpty() && listed.contains(pkg)) continue;
            // GitHub 条目归一成 listing 形式（同网页 ghListing）
            JSONObject l = new JSONObject();
            try {
                String repo = str(g, "repo");
                String name = str(g, "name");
                if (name.isEmpty() && repo.contains("/")) {
                    name = repo.substring(repo.indexOf('/') + 1);
                }
                l.put("package", str(g, "spec").isEmpty() ? pkg : str(g, "spec"));
                l.put("name", name);
                l.put("kind", str(g, "kind"));
                l.put("icon", str(g, "icon"));
                l.put("github", g);
                JSONObject summary = g.optJSONObject("summary");
                if (summary == null && !str(g, "description").isEmpty()) {
                    summary = new JSONObject().put("en", str(g, "description"));
                }
                if (summary != null) l.put("summary", summary);
                if (g.has("providers")) l.put("providers", g.get("providers"));
            } catch (Exception ignored) { }
            out.add(l);
        }
        return out;
    }

    private static String summaryOf(JSONObject l) {
        JSONObject summary = l.optJSONObject("summary");
        String desc = str(summary, "zh");
        if (desc.isEmpty()) desc = str(summary, "en");
        if (desc.isEmpty()) desc = str(l, "description");
        return desc;
    }

    private static String bylineOf(JSONObject l) {
        if (l.optBoolean("community")) return "magpie 社区";
        JSONObject npm = l.optJSONObject("npm");
        if (!str(npm, "publisher").isEmpty()) return str(npm, "publisher");
        JSONObject gh = l.optJSONObject("github");
        if (!str(gh, "owner").isEmpty()) return str(gh, "owner") + " · 未审核";
        return str(l, "package");
    }

    private JSONObject installedEntry(String pkg, String spec) {
        for (JSONObject p : installedPlugins()) {
            String have = str(p, "package");
            if (have.isEmpty()) have = packageNameOf(str(p, "spec"));
            if (have.equals(pkg) || str(p, "spec").equals(spec)
                    || have.equals(packageNameOf(spec))) return p;
        }
        return null;
    }

    private List<JSONObject> subsForPackage(String pkg, List<String> providerIds) {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject s : pluginSubs()) {
            if (providerIds.contains(str(s, "pid"))
                    || providerIds.contains(str(s, "id"))
                    || pkg.equals(str(s, "spec"))) out.add(s);
        }
        return out;
    }

    /** 插件页第一栏目：手动安装 + npm 搜索结果（图二）。 */
    private void addManualInstallCard(LinearLayout list) {
        // 卡片外的「手动安装」标题已删：卡片内已有「手动安装」标签，不再重复
        LinearLayout manual = card();
        EditText specIn = compactField("包名、github:owner/repo 或路径", false);
        manual.addView(fieldRow("手动安装", specIn));
        LinearLayout manualBtns = ui.row();
        manualBtns.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(12));
        manualBtns.addView(compactButton("安装", true, () -> {
            String spec = specIn.getText().toString().trim();
            if (spec.isEmpty()) { toast("先填包名或 github:owner/repo"); return; }
            installPlugin(spec, packageNameOf(spec), new ArrayList<>());
        }));
        LinearLayout.LayoutParams nlp = ui.wrap();
        nlp.leftMargin = ui.dp(8);
        manualBtns.addView(compactButton("npm 搜索", false,
                () -> searchNpm(query())), nlp);
        LinearLayout.LayoutParams llp = ui.wrap();
        llp.leftMargin = ui.dp(8);
        manualBtns.addView(compactButton("导入本地插件", false,
                () -> PluginTools.pickFolder(this)), llp);
        manual.addView(guardedHScroll(manualBtns));
        list.addView(manual);
        if (npmHits != null && !npmQuery.isEmpty()) {
            list.addView(section("npm 搜索「" + npmQuery + "」"));
            List<JSONObject> hits = objects(npmHits);
            if (hits.isEmpty()) {
                LinearLayout c = card();
                c.addView(listRow(null, "没有结果", "换个关键词，或直接填包名安装",
                        null, null));
                list.addView(c);
            } else {
                List<GroupItem> items = new ArrayList<>();
                for (JSONObject h : hits) {
                    String pkg = str(h, "package");
                    JSONObject l = new JSONObject();
                    try {
                        l.put("package", pkg);
                        l.put("name", pkg);
                        l.put("icon", str(h, "icon"));
                        l.put("summary", new JSONObject()
                                .put("en", str(h, "description")));
                    } catch (Exception ignored) { }
                    items.add(groupItem("disc:" + pkg, discoverRow(l)));
                }
                addGroup(list, items);
            }
        }
    }

    private void renderPlugins() {
        if (pageList[1] == null) return;
        int scrollY = pageScroll[1].getScrollY();
        LinearLayout list = pageList[1];
        list.removeAllViews();
        seenExpandKeys.clear();
        String q = query();

        // 图二：手动安装是插件页第一栏目（从已安装页移来）
        addManualInstallCard(list);

        if (pluginsState == null && listings == null) {
            list.addView(pluginLoading
                    ? loadingCard("正在读取插件列表…")
                    : stateCard("插件列表没读到",
                    pluginError == null ? "核心未响应，先确认网关在运行再重试。" : pluginError,
                    "重试", this::loadPlugins));
            return;
        }
        if (pluginError != null) {
            list.addView(stateCard("刷新失败，已保留上次列表", pluginError,
                    "重试", this::loadPlugins));
        }

        List<JSONObject> all = new ArrayList<>();
        for (JSONObject l : discoverAll()) {
            if (hit(q, str(l, "name"), str(l, "package"), summaryOf(l),
                    bylineOf(l))) all.add(l);
        }
        // 合作方 + 本周（同网页 discover 顶部两区；counts 未拉，
        // 本周以 npm 周下载排行呈现，不编造使用数/点赞）
        if (q.isEmpty() && pluginSrcPick.isEmpty()) {
            List<JSONObject> partners = objects(arr(catalog, "pluginPartners"));
            if (!partners.isEmpty()) {
                list.addView(section("合作方"));
                List<GroupItem> partnerItems = new ArrayList<>();
                for (JSONObject partner : partners) {
                    String pkg = str(partner, "plugin");
                    JSONObject asListing = new JSONObject();
                    try {
                        asListing.put("package", pkg);
                        asListing.put("name", str(partner, "name"));
                        asListing.put("icon", str(partner, "icon"));
                        String note = str(partner.optJSONObject("notes"), "zh");
                        if (note.isEmpty()) note = str(partner, "note");
                        asListing.put("summary",
                                new JSONObject().put("zh", note));
                        asListing.put("community", true);
                    } catch (Exception ignored) { }
                    partnerItems.add(groupItem("disc:" + pkg, discoverRow(asListing)));
                }
                addGroup(list, partnerItems);
            }
            List<JSONObject> week = new ArrayList<>(all);
            sortDiscover(week);
            List<JSONObject> top = new ArrayList<>();
            for (JSONObject l : week) {
                JSONObject npm = l.optJSONObject("npm");
                if (npm != null && npm.optInt("weekly") > 0) top.add(l);
                if (top.size() >= 5) break;
            }
            if (!top.isEmpty() && pluginKindPick.isEmpty()) {
                list.addView(section("本周 · 下载最多"));
                List<GroupItem> weekItems = new ArrayList<>();
                for (JSONObject l : top) {
                    weekItems.add(groupItem("disc:" + str(l, "package"),
                            discoverRow(l)));
                }
                addGroup(list, weekItems);
            }
        }
        // 种类条（带计数）+ 来源/排序/仅未安装，同网页 browseBar
        list.addView(discoverBar(all));
        List<JSONObject> base = new ArrayList<>();
        for (JSONObject l : all) {
            String src = l.has("github") && !l.isNull("github") ? "gh"
                    : l.optBoolean("community") ? "ours" : "third";
            if (!pluginSrcPick.isEmpty() && !pluginSrcPick.equals(src)) continue;
            if (pluginOnlyNew && installedEntry(str(l, "package"),
                    str(l, "package")) != null) continue;
            base.add(l);
        }
        String[] order = {"pv", "mw", "ag", "tl", "pg"};
        boolean shown = false;
        for (String kind : order) {
            if (!pluginKindPick.isEmpty() && !pluginKindPick.equals(kind)) continue;
            List<JSONObject> shelf = new ArrayList<>();
            for (JSONObject l : base) {
                if (kind.equals(kindOf(l))) shelf.add(l);
            }
            if (shelf.isEmpty()) continue;
            sortDiscover(shelf);
            shown = true;
            int limit = pluginKindPick.isEmpty()
                    ? ("pv".equals(kind) ? 6 : 3) : shelf.size();
            LinearLayout head = ui.row();
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setLayoutParams(ui.matchWrap(16));
            head.setPadding(ui.dp(4), 0, ui.dp(4), 0);
            TextView ht = ui.text(shelfLabel(kind) + "  " + shelf.size(), 13,
                    M3.ON_SURFACE_VARIANT, true);
            head.addView(ht, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (shelf.size() > limit) {
                head.addView(compactButton("查看全部", false, () -> {
                    pluginKindPick = kind;
                    renderPlugins();
                }));
            }
            list.addView(head);
            List<GroupItem> shelfItems = new ArrayList<>();
            int n = Math.min(limit, shelf.size());
            for (int i = 0; i < n; i++) {
                shelfItems.add(groupItem("disc:" + str(shelf.get(i), "package"),
                        discoverRow(shelf.get(i))));
            }
            addGroup(list, shelfItems);
        }
        if (!shown) {
            list.addView(stateCard("没有匹配的插件",
                    "换个种类/来源，或在已安装页手动填包名安装。",
                    "显示全部", () -> {
                        pluginKindPick = "";
                        pluginSrcPick = "";
                        pluginOnlyNew = false;
                        renderPlugins();
                    }));
        }
        pageScroll[1].post(() -> pageScroll[1].scrollTo(0, scrollY));
    }

    private void sortDiscover(List<JSONObject> shelf) {
        // 网页 byHot：magpie 使用数（本页未拉 counts）→ npm 周下载 →
        // GitHub 星数 → 名称。已安装不置顶，严格按此序。
        shelf.sort((a, b) -> {
            if ("name".equals(pluginSortPick)) {
                return str(a, "name").compareToIgnoreCase(str(b, "name"));
            }
            if ("liked".equals(pluginSortPick)) {
                // 「最受好评」：以 GitHub 星数为依据（真实字段，不编造点赞数）
                int la = a.optJSONObject("github") == null ? 0
                        : a.optJSONObject("github").optInt("stars");
                int lb = b.optJSONObject("github") == null ? 0
                        : b.optJSONObject("github").optInt("stars");
                if (la != lb) return Integer.compare(lb, la);
                return str(a, "name").compareToIgnoreCase(str(b, "name"));
            }
            int wa = a.optJSONObject("npm") == null ? 0
                    : a.optJSONObject("npm").optInt("weekly");
            int wb = b.optJSONObject("npm") == null ? 0
                    : b.optJSONObject("npm").optInt("weekly");
            if (wa != wb) return Integer.compare(wb, wa);
            int sa = a.optJSONObject("github") == null ? 0
                    : a.optJSONObject("github").optInt("stars");
            int sb = b.optJSONObject("github") == null ? 0
                    : b.optJSONObject("github").optInt("stars");
            if (sa != sb) return Integer.compare(sb, sa);
            return str(a, "name").compareToIgnoreCase(str(b, "name"));
        });
    }

    private View discoverBar(List<JSONObject> all) {
        LinearLayout box = ui.column();
        box.setContentDescription("插件标签条");
        // tags 与上一行拉开距离（真机反馈贴太近）
        box.setLayoutParams(ui.matchWrap(14));
        box.setPadding(0, ui.dp(4), 0, 0);
        // 第一行种类 tags：恢复可滑动；按钮为圆角长方形（不变药丸）
        String[] kinds = {"", "pv", "mw", "ag", "tl", "pg"};
        List<TextView> chips = new ArrayList<>();
        for (String k : kinds) {
            int count = 0;
            for (JSONObject l : all) {
                if (k.isEmpty() || k.equals(kindOf(l))) count++;
            }
            if (!k.isEmpty() && count == 0) continue;
            String label = (k.isEmpty() ? "全部" : kindLabel(k)) + " " + count;
            boolean on = k.equals(pluginKindPick);
            TextView chip = ui.text(label, 13, on ? M3.PRIMARY : M3.ON_SURFACE_VARIANT, true);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(ui.dp(36));
            chip.setPadding(ui.dp(14), ui.dp(7), ui.dp(14), ui.dp(7));
            chip.setSingleLine(true);
            chip.setBackground(ui.roundStroke(
                    ui.col(on ? M3.SURFACE_CONTAINER_HIGHEST : M3.SURFACE_CONTAINER_LOWEST),
                    10, ui.col(M3.OUTLINE_VARIANT), 1));
            chip.setOnClickListener(v -> {
                pluginKindPick = k;
                renderPlugins();
            });
            chips.add(chip);
        }
        LinearLayout row = ui.row();
        for (int i = 0; i < chips.size(); i++) {
            LinearLayout.LayoutParams lp = ui.wrap();
            if (i > 0) lp.leftMargin = ui.dp(8);
            row.addView(chips.get(i), lp);
        }
        box.addView(guardedHScroll(row));
        // 第二行：来源下拉 + 排序下拉（图：来源 非官方插件·GitHub ⌄ / 排序 最受好评 ⌄）
        LinearLayout row2 = ui.row();
        row2.setGravity(Gravity.CENTER_VERTICAL);
        // 两行 tags 行距减半：12 → 6dp
        row2.setLayoutParams(ui.matchWrap(6));
        String srcLabel = "全部来源";
        if ("ours".equals(pluginSrcPick)) srcLabel = "magpie 社区";
        else if ("third".equals(pluginSrcPick)) srcLabel = "第三方";
        else if ("gh".equals(pluginSrcPick)) srcLabel = "非官方插件 · GitHub";
        TextView srcBtn = ui.text("来源  " + srcLabel + "  ⌄", 12.5f,
                M3.ON_SURFACE, true);
        srcBtn.setGravity(Gravity.CENTER);
        srcBtn.setSingleLine(true);
        srcBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        srcBtn.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        srcBtn.setMinHeight(ui.dp(36));
        srcBtn.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        ui.clickable(srcBtn, ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        srcBtn.setOnClickListener(v -> showChoiceDialog("来源",
                new String[]{"", "ours", "third", "gh"},
                new String[]{"全部来源", "magpie 社区", "第三方", "非官方插件 · GitHub"},
                pluginSrcPick, i -> { pluginSrcPick = new String[]{"", "ours", "third", "gh"}[i]; renderPlugins(); }));
        row2.addView(srcBtn, ui.wrap());

        String sortLabel = "hot".equals(pluginSortPick) ? "最热"
                : "liked".equals(pluginSortPick) ? "最受好评" : "名称";
        TextView sortBtn = ui.text("排序  " + sortLabel + "  ⌄", 12.5f,
                M3.ON_SURFACE, true);
        sortBtn.setGravity(Gravity.CENTER);
        sortBtn.setSingleLine(true);
        sortBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sortBtn.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        sortBtn.setMinHeight(ui.dp(36));
        sortBtn.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        ui.clickable(sortBtn, ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        sortBtn.setOnClickListener(v -> showChoiceDialog("排序",
                new String[]{"hot", "liked", "name"},
                new String[]{"最热", "最受好评", "名称"},
                pluginSortPick, i -> { pluginSortPick = new String[]{"hot", "liked", "name"}[i]; renderPlugins(); }));
        LinearLayout.LayoutParams slp = ui.wrap();
        slp.leftMargin = ui.dp(8);
        row2.addView(sortBtn, slp);

        // 「仅未安装」按钮已删：两个下拉各占 50% 平分整行、自适应宽度
        box.addView(row2);
        return box;
    }

    /** 发现卡一行：名+作者行、简介、meta chips，右侧动作同网页 actionFor。 */
    private View discoverRow(JSONObject l) {
        String pkg = str(l, "package");
        final String name = !(str(l, "name")).isEmpty() ? (str(l, "name")) : (pkg);
        JSONObject entry = installedEntry(pkg, pkg);
        List<String> providerIds = strings(arr(l, "providers"));
        List<JSONObject> subs = subsForPackage(pkg, providerIds);
        JSONObject signedSub = null;
        JSONObject unsignedSub = null;
        for (JSONObject s : subs) {
            if (s.optBoolean("signedIn")) signedSub = s;
            else if (unsignedSub == null) unsignedSub = s;
        }
        JSONObject provider = signedSub == null ? null
                : providerForPluginSub(signedSub);
        String desc = summaryOf(l);
        int res = ProviderIcons.of(this, str(l, "icon"), pkg, "");

        // 右边状态按钮：已登录「✓已登录」淡绿底、未登录「登录」主色，
        // 点击都跳到供应商页对应账号的展开状态。
        boolean signed = signedSub != null;
        final String supplierKey = supplierKeyForSub(signed ? signedSub : unsignedSub,
                provider, pkg);
        View trailing;
        // 更新判定：核心 latest 与已装 version 不同、非 pinned → 有可用更新
        String installedVer = entry == null ? "" : str(entry, "version");
        String latestVer = entry == null ? "" : str(entry, "latest");
        boolean hasUpdate = entry != null && !latestVer.isEmpty()
                && !latestVer.equals(installedVer) && !entry.optBoolean("pinned");
        boolean loginCapable = !subs.isEmpty();   // 有登录订阅 = 可登录类插件
        if (installing.contains(pkg)) {
            ProgressBar pb = new ProgressBar(this);
            pb.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)));
            trailing = pb;
        } else if (entry == null) {
            // 未安装：↓安装
            trailing = pluginActionButton(0, () -> installPlugin(pkg, pkg, providerIds));
        } else if (hasUpdate) {
            // 有更新：↑更新，只执行更新动作
            trailing = pluginActionButton(1, updateActionFor(entry));
        } else if (!loginCapable) {
            // 工具类型（无登录订阅）：✓已安装，点击不响应
            trailing = pluginActionButton(4, null);
        } else if (signed) {
            // 已登录订阅类：✓已登录（无底色加粗），点跳供应商
            trailing = pluginActionButton(2, () -> jumpToSupplier(supplierKey));
        } else {
            // 未登录订阅类：登录
            trailing = pluginActionButton(3, () -> jumpToSupplier(supplierKey));
        }

        StringBuilder sub = new StringBuilder();
        if (signed && provider != null) {
            sub.append(loggedInRemark(Math.max(accountsOf(provider), 1),
                    signedSub.optInt("models") > 0
                            ? signedSub.optInt("models") : modelsOf(provider)));
        } else {
            sub.append(bylineOf(l));
        }
        sub.append(" · ").append(kindLabel(kindOf(l)));
        if (entry != null && entry.optBoolean("off")) sub.append(" · 已停用");
        String fullSub = desc.isEmpty() ? sub.toString() : desc + "\n" + sub;

        // 点名字/整行 = 弹插件说明（不再展开卡片管理）
        LinearLayout wrap = ui.column();
        wrap.addView(listRow(iconTile(res, name, str(l, "icon")), name, fullSub,
                trailing, () -> openPluginDetail(name, pkg, desc, pkg, providerIds)));
        return wrap;
    }

    /** 插件订阅 → 供应商页对应的展开 key（优先 pid，其次已登录账号 id）。 */
    private String supplierKeyForSub(JSONObject sub, JSONObject provider, String pkg) {
        // 已登录账号在供应商页第一栏目用 acct:<id>，要跳那个 key 才会展开；
        // 未登录走插件订阅栏目的 psub:<pid>。
        if (sub != null && sub.optBoolean("signedIn") && provider != null
                && !str(provider, "id").isEmpty()) {
            return "acct:" + str(provider, "id");
        }
        if (sub != null && !str(sub, "pid").isEmpty()) return "psub:" + str(sub, "pid");
        if (provider != null) return "acct:" + str(provider, "id");
        return "psub:" + pkg;
    }

    /** 纯插件开关：核心 plugins/off 无时长语义，停用弹窗时长仅对账号生效时走供应商停用。
     *  同样先弹窗选了才翻转。 */
    private ToggleSwitch pluginToggle(JSONObject entry, String name) {
        boolean off = entry.optBoolean("off");
        ToggleSwitch toggle = new ToggleSwitch(this, ui, !off);
        toggle.setContentDescription(name + "启停开关");
        toggle.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(60), ui.dp(40)));
        final boolean[] reverting = {false};
        toggle.setToggleInterceptor(target -> {
            if (!target) {
                showDisablePopup(name, true, hours -> {
                    reverting[0] = true;
                    toggle.setChecked(false);
                    reverting[0] = false;
                    setPluginOff(entry, name, true, hours, toggle, reverting);
                });
            } else {
                reverting[0] = true;
                toggle.setChecked(true);
                reverting[0] = false;
                setPluginOff(entry, name, false, 0, toggle, reverting);
            }
            return true;
        });
        return toggle;
    }

    private void setPluginOff(JSONObject entry, String name, boolean off,
                              int hours, ToggleSwitch toggle,
                              boolean[] reverting) {
        try { entry.put("off", off); } catch (Exception ignored) { }
        JSONObject body = new JSONObject();
        try {
            body.put("spec", str(entry, "spec"));
            body.put("off", off);
        } catch (Exception ignored) { }
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this, "/api/plugins/off",
                    body.toString(), MagpieApi.WRITE_MS);
            onUi(() -> {
                if (r.ok()) {
                    toast(off ? (hours > 0
                            ? name + " 已停用（核心插件停用无定时恢复，到时请手动启用）"
                            : name + " 已停用，直到重新启用")
                            : name + " 已启用");
                    loadPluginsQuiet();
                    loadCatalogQuiet();
                } else {
                    try { entry.put("off", !off); } catch (Exception ignored) { }
                    reverting[0] = true;
                    toggle.setChecked(!off);
                    reverting[0] = false;
                    toast("操作失败：" + human(r));
                }
            });
        });
    }

    private void loadPluginsQuiet() {
        bg(() -> {
            MagpieApi.Result state = MagpieApi.get(this, "/api/plugins",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_SLOW_MS);
            onUi(() -> {
                if (state.ok() && state.json() != null) {
                    pluginsState = state.json();
                    pluginError = null;
                }
            });
        });
    }

    private void confirmDeletePlugin(JSONObject entry, String name) {
        confirm("删除插件 " + name + "？",
                "插件会被移除，它提供的账号将不可用。确认后立即删除。",
                "删除插件", () -> {
                    JSONObject body = new JSONObject();
                    try { body.put("spec", str(entry, "spec")); }
                    catch (Exception ignored) { }
                    // 动态剔除占位：先从本地列表移除并重渲染，失败再回读恢复
                    JSONArray arr = arr(pluginsState, "plugins");
                    JSONArray kept = new JSONArray();
                    for (JSONObject p : objects(arr)) {
                        if (!str(p, "spec").equals(str(entry, "spec"))) kept.put(p);
                    }
                    try { pluginsState.put("plugins", kept); }
                    catch (Exception ignored) { }
                    expanded.remove("disc:" + str(entry, "package"));
                    expanded.remove("plugin:" + str(entry, "spec"));
                    renderAll();
                    bg(() -> {
                        MagpieApi.Result r = MagpieApi.post(this,
                                "/api/plugins/remove", body.toString(), 600_000);
                        onUi(() -> {
                            toast(r.ok() ? "插件已删除"
                                    : "删除失败：" + human(r));
                            loadPlugins();
                            loadCatalog();
                        });
                    });
                });
    }

    // ------------------------------------------------------------------
    // 已安装页：只加载已安装插件（插件页安装 + 手动/本地安装），
    // 手动安装区保留在下方；内置/更新设置在手动安装之后。
    // ------------------------------------------------------------------

    private void renderInstalledPage() {
        if (pageList[2] == null) return;
        int scrollY = pageScroll[2].getScrollY();
        LinearLayout list = pageList[2];
        list.removeAllViews();
        seenExpandKeys.clear();
        String q = query();

        // 已安装页只加载插件：插件页安装 + 手动/本地安装的插件。
        // 不再混入已添加供应商，也不等 catalog/quotas（真机反馈慢/出不来）。
        List<JSONObject> plugins = new ArrayList<>();
        for (JSONObject p : installedPlugins()) {
            final String name = !(str(p, "ownName")).isEmpty() ? (str(p, "ownName")) : (packageNameOf(str(p, "spec")));
            if (hit(q, name, str(p, "spec"), str(p, "package"))) plugins.add(p);
        }
        if (pluginsState == null) {
            list.addView(pluginError == null
                    ? loadingCard("正在读取已安装插件…")
                    : stateCard("已安装插件没读到", pluginError,
                            "重试", this::loadPlugins));
        } else {
            list.addView(section("已安装插件（" + plugins.size() + "）"));
            if (plugins.isEmpty()) {
                list.addView(stateCard(q.isEmpty() ? "还没装插件" : "没找到已安装插件",
                        q.isEmpty() ? "在插件页发现里挑一个，或在下方手动填包名安装。" : "",
                        null, null));
            } else {
                List<GroupItem> items = new ArrayList<>();
                for (JSONObject plugin : plugins) {
                    items.add(groupItem("plugin:" + str(plugin, "spec"),
                            installedPluginRow(plugin)));
                }
                addGroup(list, items);
            }
            List<JSONObject> leftovers = objects(arr(pluginsState, "leftovers"));
            if (!leftovers.isEmpty()) {
                list.addView(section("残留文件"));
                LinearLayout lc = card();
                for (int i = 0; i < leftovers.size(); i++) {
                    JSONObject l = leftovers.get(i);
                    if (i > 0) lc.addView(SheetKit.divider(this, ui));
                    String name = str(l, "name");
                    lc.addView(listRow(null, name, "已卸载插件的残留目录",
                            compactButton("清理", false, () -> {
                                JSONObject body = new JSONObject();
                                try { body.put("spec", name); }
                                catch (Exception ignored) { }
                                pluginOp("leftover", body, "已清理");
                            }), null));
                }
                list.addView(lc);
            }
        }

        // 图一底部：检查更新 + Bun 版本（只留这两项，不混入其它数据）
        if (pluginsState != null) renderInstalledSettings(list);
        pageScroll[2].post(() -> pageScroll[2].scrollTo(0, scrollY));
    }

    /** 已安装页底部：检查更新 + Bun 版本（图一底部两项）。 */
    private void renderInstalledSettings(LinearLayout list) {
        LinearLayout c = card();
        c.addView(listRow(null, "检查更新", "向核心询问插件是否有新版本",
                ghostButton("检查", () -> {
                    toast("正在检查更新…");
                    bg(() -> {
                        MagpieApi.Result r = MagpieApi.post(this,
                                "/api/plugins/check", "{}", MagpieApi.READ_MS);
                        onUi(() -> {
                            toast(r.ok() ? "检查完成" : "检查失败：" + human(r));
                            loadPlugins();
                        });
                    });
                }), null));
        list.addView(c);
        String bun = str(pluginsState, "bunVersion");
        list.addView(note(bun.isEmpty()
                ? "插件运行在 Bun（版本由核心管理）。"
                : "插件运行在 Bun " + bun + " 上"));
    }

    /** 已安装页名称后特小字号 v版本号（核心没给版本就不显示，不编造）。 */
    private CharSequence nameWithTinyVersion(String name, String version) {
        if (version == null || version.isEmpty()) return name;
        String suffix = "  v" + version;
        SpannableString sp = new SpannableString(name + suffix);
        sp.setSpan(new RelativeSizeSpan(0.62f), name.length(), sp.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sp.setSpan(new ForegroundColorSpan(ui.col(M3.ON_SURFACE_VARIANT)),
                name.length(), sp.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
    }

    private View installedPluginRow(JSONObject p) {
        String spec = str(p, "spec");
        final String name = !(str(p, "ownName")).isEmpty() ? (str(p, "ownName")) : (packageNameOf(spec));
        String version = str(p, "version");
        String latest = str(p, "latest");
        boolean update = !p.optBoolean("off") && !version.isEmpty()
                && !latest.isEmpty() && !version.equals(latest)
                && !p.optBoolean("pinned");
        List<JSONObject> subs = subsForPackage(packageNameOf(spec),
                strings(arr(p, "providers")));
        JSONObject signedSub = null;
        JSONObject unsignedSub = null;
        for (JSONObject s : subs) {
            if (s.optBoolean("signedIn")) signedSub = s;
            else if (unsignedSub == null) unsignedSub = s;
        }
        JSONObject provider = signedSub == null ? null
                : providerForPluginSub(signedSub);
        String sub;
        View trailing;
        if (signedSub != null && provider != null) {
            sub = loggedInRemark(Math.max(accountsOf(provider), 1),
                    signedSub.optInt("models") > 0
                            ? signedSub.optInt("models") : modelsOf(provider));
            trailing = providerToggle(provider, name);
        } else if (unsignedSub != null) {
            sub = "未登录" + (update ? " · 可更新到 v" + latest : "");
            trailing = loginButton("psub:" + str(unsignedSub, "pid"),
                    this::renderInstalledPage);
        } else {
            sub = (p.optBoolean("off") ? "已停用" : "启用中")
                    + (update ? " · 可更新到 v" + latest : "")
                    + (!str(p, "error").isEmpty() ? " · " + str(p, "error") : "");
            trailing = pluginToggle(p, name);
        }
        String key = "plugin:" + spec;
        boolean open = expanded.contains(key) && seenExpandKeys.add(key);
        LinearLayout wrap = ui.column();
        int res = ProviderIcons.of(this, str(p, "icon"), str(p, "package"), "");
        wrap.addView(listRow(iconTile(res, name, str(p, "icon")), nameWithTinyVersion(name, version),
                sub, trailing, () -> toggleExpand(key, this::renderInstalledPage)));
        if (open) {
            List<TextView> chips = new ArrayList<>();
            chips.add(compactButton("说明", false, () ->
                    openPluginDetail(name, packageNameOf(spec), "", spec,
                            strings(arr(p, "providers")))));
            if (unsignedSub != null || signedSub != null) {
                JSONObject target = unsignedSub != null ? unsignedSub : signedSub;
                chips.add(compactButton("添加账号", false, () -> {
                    openLogin("psub:" + str(target, "pid"));
                    renderInstalledPage();
                }));
            }
            if (provider != null && arr(provider, "models").length() > 0) {
                chips.add(compactButton("模型设置", false,
                        () -> openModelDrawer(provider)));
            }
            if (update) {
                chips.add(compactButton("更新", false, () -> {
                    JSONObject body = new JSONObject();
                    try { body.put("spec", spec); } catch (Exception ignored) { }
                    toast("正在更新…");
                    pluginOp("upgrade", body, "已更新");
                }));
            }
            chips.add(compactButton("删除插件", false,
                    () -> confirmDeletePlugin(p, name)));
            List<JSONObject> mine = provider == null
                    ? new ArrayList<>() : java.util.Collections.singletonList(provider);
            JSONObject target = unsignedSub != null ? unsignedSub : signedSub;
            View addRow;
            if (target != null && loginExpanded.contains("psub:" + str(target, "pid"))) {
                addRow = buildPluginSignInPanel(target, "psub:" + str(target, "pid"));
            } else if (target != null) {
                addRow = addAccountHint("", null, null);
            } else {
                addRow = addAccountHint("这个插件不提供账号登录。", null, null);
            }
            if (target != null && loginExpanded.contains("psub:" + str(target, "pid"))
                    && signedSub == null) chips.clear();
            wrap.addView(expansionBlock(chips, mine,
                    versionRow(p, "", updateActionFor(p)), addRow));
            wrap.addView(installedActions(p, update));
        } else if (unsignedSub != null
                && loginExpanded.contains("psub:" + str(unsignedSub, "pid"))) {
            wrap.addView(inlineBox(buildPluginSignInPanel(unsignedSub,
                    "psub:" + str(unsignedSub, "pid"))));
        }
        return wrap;
    }

    // ------------------------------------------------------------------
    // 聚合搜索结果：三类分组，点结果跳到对应 tag 并展开该项
    // ------------------------------------------------------------------

    private void renderSearchResults() {
        if (searchResults == null) return;
        searchResults.removeAllViews();
        String q = query();
        if (q.isEmpty()) return;
        int total = 0;
        // 供应商：预设 + 订阅 + 已添加
        List<View> provRows = new ArrayList<>();
        for (JSONObject p : presets()) {
            if (!hit(q, str(p, "name"), str(p, "short"), str(p, "id"),
                    str(p, "note"))) continue;
            final String name = !(str(p, "short")).isEmpty() ? (str(p, "short")) : (str(p, "name"));
            final String fname = name;
            provRows.add(listRow(iconTile(ProviderIcons.ofPreset(this, p), name),
                    name, "供应商 · " + noteTextOf(p).replace("\n", " "),
                    chevron(), () -> jumpTo(0, "preset:" + str(p, "id"))));
        }
        for (String[] sub : SUBS) {
            if (!hit(q, sub[1], sub[0], sub[2])) continue;
            provRows.add(listRow(
                    iconTile(ProviderIcons.of(this, sub[0], sub[0], sub[0]), sub[1]),
                    sub[1], "订阅 · " + sub[2], chevron(),
                    () -> jumpTo(0, "sub:" + sub[0])));
        }
        if (!provRows.isEmpty()) {
            searchResults.addView(section("供应商（" + provRows.size() + "）"));
            LinearLayout c = card();
            for (int i = 0; i < provRows.size(); i++) {
                if (i > 0) c.addView(SheetKit.divider(this, ui));
                c.addView(provRows.get(i));
            }
            searchResults.addView(c);
            total += provRows.size();
        }
        // 插件：发现全集
        List<JSONObject> pluginHits = new ArrayList<>();
        for (JSONObject l : discoverAll()) {
            if (hit(q, str(l, "name"), str(l, "package"), summaryOf(l),
                    bylineOf(l))) pluginHits.add(l);
        }
        if (!pluginHits.isEmpty()) {
            sortDiscover(pluginHits);
            searchResults.addView(section("插件（" + pluginHits.size() + "）"));
            LinearLayout c = card();
            int n = Math.min(pluginHits.size(), 30);
            for (int i = 0; i < n; i++) {
                JSONObject l = pluginHits.get(i);
                if (i > 0) c.addView(SheetKit.divider(this, ui));
                c.addView(listRow(
                        iconTile(ProviderIcons.of(this, str(l, "icon"),
                                str(l, "package"), ""), str(l, "name")),
                        str(l, "name"),
                        "插件 · " + kindLabel(kindOf(l)) + " · " + summaryOf(l),
                        chevron(), () -> jumpTo(1, "disc:" + str(l, "package"))));
            }
            searchResults.addView(c);
            total += pluginHits.size();
        }
        // 已安装：只算已安装插件
        List<View> instRows = new ArrayList<>();
        for (JSONObject p : installedPlugins()) {
            final String name = !(str(p, "ownName")).isEmpty() ? (str(p, "ownName")) : (packageNameOf(str(p, "spec")));
            if (!hit(q, name, str(p, "spec"), str(p, "package"))) continue;
            instRows.add(listRow(
                    iconTile(ProviderIcons.of(this, str(p, "icon"),
                            str(p, "package"), ""), name),
                    nameWithTinyVersion(name, str(p, "version")),
                    "已安装插件 · " + str(p, "spec"), chevron(),
                    () -> jumpTo(2, "plugin:" + str(p, "spec"))));
        }
        if (!instRows.isEmpty()) {
            searchResults.addView(section("已安装（" + instRows.size() + "）"));
            LinearLayout c = card();
            for (int i = 0; i < instRows.size(); i++) {
                if (i > 0) c.addView(SheetKit.divider(this, ui));
                c.addView(instRows.get(i));
            }
            searchResults.addView(c);
            total += instRows.size();
        }
        if (total == 0) {
            searchResults.addView(stateCard("没找到「" + q + "」",
                    "换个关键词，或粘贴地址 + Key 直接添加。", null, null));
        }
    }

    private void jumpTo(int whichTab, String expandKey) {
        setExpandedSingle(expandKey);
        searchBox.setText("");
        searchResultsScroll.setVisibility(View.GONE);
        renderAll();
        selectTab(whichTab, true, whichTab > tab ? 1 : -1);
    }

    private void searchNpm(String q) {
        if (q.isEmpty()) {
            toast("先在上方输入关键词，再点 npm 搜索");
            return;
        }
        npmQuery = q;
        toast("正在 npm 搜索…");
        bg(() -> {
            MagpieApi.Result r = MagpieApi.get(this,
                    "/api/plugins/search?q=" + Uri.encode(q),
                    MagpieApi.CONNECT_MS, MagpieApi.READ_SLOW_MS);
            onUi(() -> {
                if (r.ok() && r.json() != null) {
                    npmHits = arr(r.json(), "hits");
                } else {
                    npmHits = new JSONArray();
                    toast("npm 搜索失败：" + human(r));
                }
                renderInstalledPage();
            });
        });
    }

    private void installPlugin(String spec, String key, List<String> providerIds) {
        if (installing.contains(key)) return;
        installing.add(key);
        installNote.remove(key);
        renderPlugins();
        bg(() -> {
            JSONObject body = new JSONObject();
            try { body.put("spec", spec); } catch (Exception ignored) { }
            MagpieApi.Result r = MagpieApi.post(this, "/api/plugins/add",
                    body.toString(), 600_000);
            onUi(() -> {
                installing.remove(key);
                if (r.ok()) {
                    installNote.put(key, "已安装");
                    toast("插件已安装");
                    // 装完只刷新列表：右边的「安装」会自动变成「登录」按钮。
                    // 不做任何自动弹窗提醒登录——是否登录由用户自己点按钮决定。
                    loadPlugins();
                    loadCatalog();
                } else {
                    installNote.put(key, "安装失败：" + human(r) + "（可重试）");
                    toast("安装失败：" + human(r));
                    renderPlugins();
                }
            });
        });
    }

    private void pluginOp(String op, JSONObject body, String okText) {
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this, "/api/plugins/" + op,
                    body.toString(), 600_000);
            onUi(() -> {
                toast(r.ok() ? okText : "操作失败：" + human(r));
                loadPlugins();
                loadCatalog();
            });
        });
    }

    private View installedActions(JSONObject p, boolean update) {
        String spec = str(p, "spec");
        String name0 = str(p, "ownName");
        final String name = name0.isEmpty() ? packageNameOf(spec) : name0;
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(12), ui.dp(2), ui.dp(12), ui.dp(12));
        LinearLayout row = ui.row();
        if (update) {
            TextView up = compactButton("更新", false, () -> {
                JSONObject body = new JSONObject();
                try { body.put("spec", spec); } catch (Exception ignored) { }
                toast("正在更新…");
                pluginOp("upgrade", body, "已更新");
            });
            LinearLayout.LayoutParams ulp = ui.wrap();
            ulp.rightMargin = ui.dp(8);
            row.addView(up, ulp);
        }
        TextView readme = compactButton("说明", false, () ->
                openPluginDetail(name, packageNameOf(spec), "", spec,
                        strings(arr(p, "providers"))));
        TextView remove = compactButton("卸载", false, () ->
                confirm("卸载 " + name + "？",
                        "插件会被移除，它提供的账号将不可用。",
                        "卸载", () -> {
                            JSONObject body = new JSONObject();
                            try { body.put("spec", spec); }
                            catch (Exception ignored) { }
                            pluginOp("remove", body, "已卸载");
                        }));
        LinearLayout.LayoutParams rlp = ui.wrap();
        rlp.leftMargin = ui.dp(8);
        row.addView(readme);
        row.addView(remove, rlp);
        box.addView(guardedHScroll(row));

        // 自动更新档位（核心 autoUpdate 字段原样回写）
        LinearLayout autoRow = ui.row();
        autoRow.setLayoutParams(ui.matchWrap(8));
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView autoLabel = ui.text("自动更新", 13, M3.ON_SURFACE_VARIANT, false);
        autoRow.addView(autoLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String current = str(p, "autoUpdate");
        String[] values = {"", "on", "off"};
        String[] labels = {"跟随默认", "开", "关"};
        for (int i = 0; i < values.length; i++) {
            final String v = values[i];
            TextView chip = compactButton(labels[i], false, () -> {
                JSONObject body = new JSONObject();
                try {
                    body.put("spec", spec);
                    body.put("value", v);
                } catch (Exception ignored) { }
                pluginOp("autoupdate", body, "自动更新已设置");
            });
            if (v.equals(current)) {
                chip.setBackground(ui.round(ui.col(M3.PRIMARY), 999));
                chip.setTextColor(ui.col(M3.ON_PRIMARY));
            }
            LinearLayout.LayoutParams clp = ui.wrap();
            clp.leftMargin = ui.dp(8);
            autoRow.addView(chip, clp);
        }
        box.addView(guardedHScroll(autoRow));

        // options JSON 编辑（核心 options 原样读写）
        TextView optionsBtn = compactButton("插件选项（JSON）", false, () -> {
            EditText input = field("{}", false);
            input.setSingleLine(false);
            input.setMinLines(4);
            JSONObject cur = p.optJSONObject("options");
            input.setText(cur == null ? "{}" : cur.toString());
            input.setTypeface(Typeface.MONOSPACE);
            AlertDialog dlg = new AlertDialog.Builder(this)
                    .setTitle(name + " 选项")
                    .setView(input)
                    .setPositiveButton("保存", (d, w) -> {
                        try {
                            JSONObject opts = new JSONObject(
                                    input.getText().toString().trim());
                            JSONObject body = new JSONObject()
                                    .put("spec", spec).put("options", opts);
                            pluginOp("options", body, "选项已保存");
                        } catch (Exception e) {
                            toast("JSON 格式不对，没保存");
                        }
                    })
                    .setNegativeButton("取消", null)
                    .create();
            Ui.style(this, dlg);
            dlg.show();
        });
        optionsBtn.setLayoutParams(ui.matchWrap(8));
        box.addView(optionsBtn);
        return box;
    }

    private void renderBuiltins(LinearLayout list, String q) {
        List<JSONObject> items = new ArrayList<>();
        for (JSONObject b : objects(builtins)) {
            if (hit(q, str(b, "name"), str(b, "id"), str(b, "sub"))) items.add(b);
        }
        if (items.isEmpty()) return;
        list.addView(section("内置插件"));
        LinearLayout c = card();
        for (int i = 0; i < items.size(); i++) {
            JSONObject b = items.get(i);
            if (i > 0) c.addView(SheetKit.divider(this, ui));
            ToggleSwitch toggle = new ToggleSwitch(this, ui, b.optBoolean("on"));
            toggle.setContentDescription(str(b, "name") + "开关");
            toggle.setOnCheckedChangeListener((btn, checked) -> {
                JSONObject body = new JSONObject();
                try {
                    body.put("id", str(b, "id"));
                    body.put("on", checked);
                } catch (Exception ignored) { }
                bg(() -> {
                    MagpieApi.Result r = MagpieApi.post(this,
                            "/api/plugins/builtin", body.toString(),
                            MagpieApi.WRITE_MS);
                    onUi(() -> {
                        toast(r.ok() ? (checked ? "已开启" : "已关闭")
                                : "设置失败：" + human(r));
                        loadPlugins();
                    });
                });
            });
            c.addView(listRow(iconTile(ProviderIcons.of(this, str(b, "icon"), str(b, "id"), ""), str(b, "name"), str(b, "icon")), str(b, "name"),
                    str(b, "sub"), toggle, null));
        }
        list.addView(c);
    }

    private void renderPluginSettings(LinearLayout list) {
        list.addView(section("更新与下载源"));
        LinearLayout c = card();
        int waiting = waitingUpdates == null ? 0 : waitingUpdates.length();
        c.addView(listRow(null, "检查更新",
                waiting > 0 ? waiting + " 个插件可更新" : "向核心查询插件新版本",
                ghostButton("检查", () -> {
                    toast("正在检查更新…");
                    bg(() -> {
                        MagpieApi.Result r = MagpieApi.post(this,
                                "/api/plugins/check", "{}",
                                MagpieApi.READ_SLOW_MS);
                        onUi(() -> {
                            toast(r.ok() ? "检查完成" : "检查失败：" + human(r));
                            loadPlugins();
                        });
                    });
                }), null));
        c.addView(SheetKit.divider(this, ui));
        c.addView(listRow(null, "全部更新", "更新所有可更新插件（核心串行执行）",
                ghostButton("更新全部", () -> {
                    toast("正在全部更新，进度以核心为准…");
                    pluginOp("update", new JSONObject(), "全部更新完成");
                }), null));
        boolean mirror = pluginsState != null && pluginsState.optBoolean("mirror");
        c.addView(SheetKit.divider(this, ui));
        ToggleSwitch mirrorToggle = new ToggleSwitch(this, ui, mirror);
        mirrorToggle.setContentDescription("国内镜像开关");
        mirrorToggle.setOnCheckedChangeListener((btn, checked) -> {
            JSONObject body = new JSONObject();
            try { body.put("on", checked); } catch (Exception ignored) { }
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/plugins/mirror",
                        body.toString(), MagpieApi.READ_MS);
                onUi(() -> {
                    toast(r.ok() ? (checked ? "镜像已开启" : "镜像已关闭")
                            : "设置失败：" + human(r));
                    loadPlugins();
                });
            });
        });
        c.addView(listRow(null, "国内镜像", "插件下载走国内镜像源", mirrorToggle, null));
        c.addView(SheetKit.divider(this, ui));
        String registry = pluginsState == null ? "" : str(pluginsState, "registry");
        c.addView(listRow(null, "npm 注册表",
                registry.isEmpty() ? "默认" : registry,
                ghostButton("修改", () -> {
                    EditText input = field("https://registry.npmjs.org（留空恢复默认）",
                            false);
                    input.setText(registry);
                    AlertDialog dlg = new AlertDialog.Builder(this)
                            .setTitle("npm 注册表")
                            .setView(input)
                            .setPositiveButton("保存", (d, w) -> {
                                JSONObject body = new JSONObject();
                                try {
                                    body.put("url", input.getText().toString().trim());
                                } catch (Exception ignored) { }
                                bg(() -> {
                                    MagpieApi.Result r = MagpieApi.post(this,
                                            "/api/plugins/registry", body.toString(),
                                            MagpieApi.READ_MS);
                                    onUi(() -> {
                                        toast(r.ok() ? "注册表已保存"
                                                : "保存失败：" + human(r));
                                        loadPlugins();
                                    });
                                });
                            })
                            .setNegativeButton("取消", null)
                            .create();
                    Ui.style(this, dlg);
                    dlg.show();
                }), null));
        list.addView(c);
        String bun = pluginsState == null ? "" : str(pluginsState, "bunVersion");
        list.addView(note(bun.isEmpty()
                ? "插件运行时（Bun）由核心管理；安装失败时错误会原样显示在这里。"
                : "插件运行时 Bun " + bun + "（核心管理）。"));
    }

    /**
     * 图3「说明」页：标题/subtitle/已登录 + 2×2 信息网格（版本·更新于·
     * 自动更新·上次检查）+ 源码↗ + README(markdown) + 底部警告与关闭。
     * 字段来源（见核心 plugins.js detail / pluginupdates.js）：
     * 版本/自动/上次检查 = /api/plugins entry；更新于+README = /api/plugins/page；
     * 已登录 = /api/providers plugins[]；源码 = npm.repository 或 gitWeb(spec)。
     */
    private void openPluginDetail(String name, String pkg, String desc,
                                  String spec, List<String> providerIds) {
        LinearLayout content = ui.column();
        JSONObject entry = installedEntry(pkg, spec);

        // ---- 顶部：名字 / subtitle / 已登录（overlay 标题已经是名字，这里放副标题行） ----
        String subtitle = spec.startsWith("github:")
                ? spec : ("magpie community · " + pkg);
        boolean signed = false;
        for (JSONObject sub : subsForPackage(pkg, providerIds)) {
            if (sub.optBoolean("signedIn")) { signed = true; break; }
        }
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView subTv = ui.text(subtitle, 12, M3.ON_SURFACE_VARIANT, false);
        subTv.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(subTv);
        if (signed) {
            TextView sig = ui.text("✓ 已登录", 13, M3.TERTIARY, true);
            head.addView(sig);
        }
        head.setLayoutParams(ui.matchWrap(6));
        content.addView(head);

        // ---- 2×2 信息网格：版本 / 更新于 / 自动更新 / 上次检查 ----
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 14,
                ui.col(M3.OUTLINE_VARIANT), 1));
        grid.setLayoutParams(ui.matchWrap(12));
        LinearLayout g1 = ui.row();
        String version = entry == null ? "" : str(entry, "version");
        g1.addView(infoCell("版本", version.isEmpty() ? "—" : "v" + version));
        g1.addView(infoCell("更新于", "读取中…"));
        grid.addView(g1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout g2 = ui.row();
        g2.addView(infoCellAuto(entry));
        g2.addView(infoCellCheck(entry));
        grid.addView(g2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        content.addView(grid);
        final TextView updatedCell = (TextView) g1.getChildAt(1).findViewWithTag("cellValue");

        // ---- 源码↗ ----
        String sourceUrl = sourceUrlOf(entry, spec);
        if (!sourceUrl.isEmpty()) {
            TextView src = compactButton("源码 ↗", false, () -> openUrl(sourceUrl));
            LinearLayout.LayoutParams slp = ui.wrap();
            slp.topMargin = ui.dp(10);
            src.setLayoutParams(slp);
            content.addView(src);
        }

        // ---- README（markdown 简化渲染） ----
        TextView readme = note("正在读取说明…");
        readme.setLayoutParams(ui.matchWrap(14));
        content.addView(readme);

        // ---- 底部警告 + 关闭 ----
        content.addView(SheetKit.divider(this, ui));
        content.addView(note("插件是他人的代码：由它登录并发出请求，或作为中间件看到请求。"));
        TextView close = ghostButton("关闭", this::popOverlay);
        close.setLayoutParams(ui.matchWrap(12));
        content.addView(close);

        // 未安装时给「获取并安装」
        if (entry == null) {
            TextView install = primaryButton("获取并安装", () -> {
                popOverlay();
                installPlugin(spec, pkg, providerIds);
            });
            install.setLayoutParams(ui.matchWrap(12));
            content.addView(install, 0);
        }

        pushOverlay(name, content);

        // ---- 异步取 page（readme + updated） ----
        bg(() -> {
            MagpieApi.Result r = MagpieApi.get(this,
                    "/api/plugins/page?name=" + Uri.encode(pkg) + "&lang=zh-CN",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_SLOW_MS);
            onUi(() -> {
                String body = "";
                if (r.ok() && r.json() != null) {
                    String md = str(r.json(), "readme");
                    String up = str(r.json(), "updated");
                    if (!up.isEmpty() && updatedCell != null) {
                        // 核心给 ISO 时间：只取日期
                        if (up.length() >= 10) updatedCell.setText(up.substring(0, 10));
                    }
                    body = md;
                }
                if (body.isEmpty()) {
                    readme.setText("这个插件没有提供说明，或说明读取失败："
                            + (body.isEmpty() && !r.ok() ? human(r) : ""));
                } else {
                    if (body.length() > 8000) body = body.substring(0, 8000) + "\n…（说明过长已截断）";
                    readme.setText(markdownText(body));
                    readme.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
                }
            });
        });
    }

    /** 2×2 网格的一格：标签 + 值。值带 tag 方便异步回填。 */
    private View infoCell(String label, String value) {
        LinearLayout cell = ui.column();
        cell.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        cell.addView(ui.text(label, 12, M3.ON_SURFACE_VARIANT, false));
        TextView v = ui.text(value, 14, M3.ON_SURFACE, true);
        v.setTag("cellValue");
        v.setLayoutParams(ui.matchWrap(4));
        cell.addView(v);
        return cell;
    }

    /** 「自动更新」格：核心 entry.auto，pinned/路径包不显示（这里显示—）。 */
    private View infoCellAuto(JSONObject entry) {
        LinearLayout cell = ui.column();
        cell.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        cell.addView(ui.text("自动更新", 12, M3.ON_SURFACE_VARIANT, false));
        if (entry == null || entry.optBoolean("pinned")) {
            cell.addView(ui.text("—", 14, M3.ON_SURFACE, true));
            return cell;
        }
        ToggleSwitch t = new ToggleSwitch(this, ui, entry.optBoolean("auto"));
        t.setLayoutParams(ui.matchWrap(4));
        t.setOnCheckedChangeListener((btn, on) -> {
            JSONObject body = new JSONObject();
            try { body.put("spec", str(entry, "spec")); body.put("value", on ? "on" : "off"); }
            catch (Exception ignored) { }
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/plugins/autoupdate",
                        body.toString(), MagpieApi.READ_MS);
                onUi(() -> toast(r.ok() ? (on ? "已开启自动更新" : "已关闭自动更新")
                        : "设置失败：" + human(r)));
            });
        });
        cell.addView(t);
        return cell;
    }

    /** 「上次检查」格：核心 entry.looked.at（当天只显示 HH:MM）+ 检查按钮。 */
    private View infoCellCheck(JSONObject entry) {
        LinearLayout cell = ui.column();
        cell.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        cell.addView(ui.text("上次检查", 12, M3.ON_SURFACE_VARIANT, false));
        String at = entry == null ? "" : str(entry.optJSONObject("looked"), "at");
        String when = at.length() >= 16 ? at.substring(11, 16) : "—";
        LinearLayout row = ui.row();
        row.addView(ui.text(when, 14, M3.ON_SURFACE, true));
        TextView check = compactButton("检查", false, () -> {
            JSONObject body = new JSONObject();
            try { if (entry != null) body.put("spec", str(entry, "spec")); }
            catch (Exception ignored) { }
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/plugins/check",
                        body.toString(), MagpieApi.READ_MS);
                onUi(() -> {
                    toast(r.ok() ? "检查完成" : "检查失败：" + human(r));
                    loadPlugins();
                });
            });
        });
        LinearLayout.LayoutParams clp = ui.wrap();
        clp.leftMargin = ui.dp(10);
        row.addView(check, clp);
        cell.addView(row);
        return cell;
    }

    /** 源码按钮 URL：npm repository 或 git spec 推导。 */
    private String sourceUrlOf(JSONObject entry, String spec) {
        if (spec.startsWith("github:")) {
            String repo = spec.substring(7);
            int at = repo.lastIndexOf('@');
            if (at > 0) repo = repo.substring(0, at);
            return "https://github.com/" + repo;
        }
        if (entry != null) {
            String u = str(entry, "repository");
            if (!u.isEmpty()) return u;
        }
        return "";
    }

    /** 极简 markdown → Spanned：标题/粗体/行内代码/列表/段落，够 README 用。 */
    private Spanned markdownText(String md) {
        String h = Html.escapeHtml(md);
        h = h.replace("&quot;", "\"");
        // 代码块按下划线近似，行内代码用等宽感
        h = h.replaceAll("(?m)^### (.*)$", "<b>$1</b>");
        h = h.replaceAll("(?m)^## (.*)$", "<b><big>$1</big></b>");
        h = h.replaceAll("(?m)^# (.*)$", "<b><big>$1</big></b>");
        h = h.replaceAll("`([^`]+)`", "<i>$1</i>");
        h = h.replaceAll("\\*\\*([^*]+)\\*\\*", "<b>$1</b>");
        h = h.replaceAll("(?m)^- (.*)$", "• $1");
        h = h.replaceAll("(?m)^\\d+\\. (.*)$", "• $1");
        h = h.replace("\n", "<br>");
        return Html.fromHtml(h, Html.FROM_HTML_MODE_COMPACT);
    }

    // ------------------------------------------------------------------
    // 插件账号登录（方法选择 → 问答 → 登录 → 轮询）
    // ------------------------------------------------------------------

    private void openPluginSignIn(JSONObject sub) {
        pushOverlay("登录 " + str(sub, "name"),
                buildPluginSignInPanel(sub, "psub:" + str(sub, "pid")));
    }

    /** 插件登录行内面板：方法小按钮直接展开，流程在同一展开区内走完。 */
    private View buildPluginSignInPanel(JSONObject sub, String expandKey) {
        List<JSONObject> methods = objects(arr(sub, "methods"));
        LinearLayout content = ui.column();
        // 顶部统一显示「登录方式」；已登录提示挪到说明里，不重复占位。
        // 拉大与下方按钮行的间距（真机反馈贴太近）。
        TextView modeTitle = ui.text("登录方式", 13, M3.ON_SURFACE, true);
        modeTitle.setAlpha(0.8f);
        modeTitle.setLayoutParams(ui.matchWrap(16));
        content.addView(modeTitle);
        LinearLayout flowBox = ui.column();
        if (methods.isEmpty()) {
            content.addView(stateCard("这个插件没声明登录方式",
                    "先确认插件已启用，或在插件页更新它。", null, null));
            return content;
        }
        LinearLayout row = ui.row();
        for (int i = 0; i < methods.size(); i++) {
            JSONObject m = methods.get(i);
            String label = str(m.optJSONObject("labels"), "zh");
            if (label.isEmpty()) label = str(m, "label");
            if (label.isEmpty()) {
                label = "api".equals(str(m, "type")) ? "API Key 登录" : "浏览器登录";
            }
            final int idx = i;
            TextView b = compactButton(label, i == 0,
                    () -> startPluginSignInFlow(sub, idx, expandKey, flowBox));
            LinearLayout.LayoutParams lp = ui.wrap();
            if (i > 0) lp.leftMargin = ui.dp(8);
            row.addView(b, lp);
        }
        // guardedHScroll 会替换子 row 的 LayoutParams，行距必须设在外层容器上
        android.view.View methodScroll = guardedHScroll(row);
        methodScroll.setLayoutParams(ui.matchWrap(16));
        content.addView(methodScroll);
        flowBox.setLayoutParams(ui.matchWrap(10));
        content.addView(flowBox);
        return content;
    }

    private void startPluginSignInFlow(JSONObject sub, int methodIndex,
                                       String expandKey, LinearLayout flowBox) {
        JSONObject method = objects(arr(sub, "methods")).get(methodIndex);
        flowBox.removeAllViews();
        TextView status = note("正在读取登录问答…");
        flowBox.addView(status);
        LinearLayout formBox = ui.column();
        flowBox.addView(formBox);
        pendingLoginKey = expandKey;
        pendingLoginAccounts = totalAccounts();
        Map<String, String> inputs = new LinkedHashMap<>();
        askPluginPrompt(sub, method, methodIndex, inputs, null, null,
                status, formBox);
    }

    private void askPluginPrompt(JSONObject sub, JSONObject method, int methodIndex,
                                 Map<String, String> inputs, String key, String value,
                                 TextView status, LinearLayout formBox) {
        bg(() -> {
            JSONObject body = new JSONObject();
            try {
                body.put("provider", str(sub, "pid"));
                body.put("method", methodIndex);
                JSONObject in = new JSONObject();
                for (Map.Entry<String, String> e : inputs.entrySet()) {
                    in.put(e.getKey(), e.getValue());
                }
                body.put("inputs", in);
                if (key != null) {
                    body.put("key", key);
                    body.put("value", value);
                }
            } catch (Exception ignored) { }
            MagpieApi.Result r = MagpieApi.post(this, "/api/plugin-signin/prompt",
                    body.toString(), MagpieApi.WRITE_MS);
            onUi(() -> {
                if (!r.ok() || r.json() == null) {
                    status.setText("登录问答读取失败：" + human(r));
                    return;
                }
                JSONObject o = r.json();
                if (!str(o, "error").isEmpty()) {
                    status.setText(str(o, "error"));
                    return;
                }
                JSONObject prompt = o.optJSONObject("prompt");
                if (prompt == null) {
                    showPluginSignInStart(sub, method, methodIndex, inputs,
                            status, formBox);
                    return;
                }
                if (key != null) inputs.put(key, value);
                renderPromptQuestion(sub, method, methodIndex, inputs, prompt,
                        status, formBox);
            });
        });
    }

    private void renderPromptQuestion(JSONObject sub, JSONObject method,
                                      int methodIndex, Map<String, String> inputs,
                                      JSONObject prompt, TextView status,
                                      LinearLayout formBox) {
        formBox.removeAllViews();
        String msg = str(prompt.optJSONObject("messages"), "zh");
        if (msg.isEmpty()) msg = str(prompt, "message");
        status.setText(msg);
        List<JSONObject> options = objects(arr(prompt, "options"));
        if (!options.isEmpty()) {
            LinearLayout c = card();
            for (int i = 0; i < options.size(); i++) {
                JSONObject opt = options.get(i);
                if (i > 0) c.addView(SheetKit.divider(this, ui));
                String label = str(opt.optJSONObject("labels"), "zh");
                if (label.isEmpty()) label = str(opt, "label");
                String hint = str(opt.optJSONObject("hints"), "zh");
                if (hint.isEmpty()) hint = str(opt, "hint");
                c.addView(listRow(null, label, hint, chevron(), () ->
                        askPluginPrompt(sub, method, methodIndex, inputs,
                                str(prompt, "key"), str(opt, "value"),
                                status, formBox)));
            }
            formBox.addView(c);
            return;
        }
        EditText input = compactField(str(prompt, "placeholder"),
                "password".equals(str(prompt, "type")));
        LinearLayout c = card();
        c.addView(fieldRow(msg, input));
        formBox.addView(c);
        TextView next = compactButton("继续", true, () ->
                askPluginPrompt(sub, method, methodIndex, inputs,
                        str(prompt, "key"), input.getText().toString().trim(),
                        status, formBox));
        next.setLayoutParams(ui.matchWrap(12));
        formBox.addView(next);
    }

    private void showPluginSignInStart(JSONObject sub, JSONObject method,
                                       int methodIndex, Map<String, String> inputs,
                                       TextView status, LinearLayout formBox) {
        formBox.removeAllViews();
        status.setText("问答完成，开始登录。");
        boolean isApi = "api".equals(str(method, "type"));
        boolean noKey = method.optBoolean("keyless") || method.optBoolean("keyAsked");
        EditText keyIn = compactField(str(method, "placeholder").isEmpty()
                ? "API Key" : str(method, "placeholder"), true);
        if (isApi && !noKey) {
            LinearLayout c = card();
            c.addView(fieldRow("API Key", keyIn));
            formBox.addView(c);
        }
        EditText pasteIn = compactField("粘贴浏览器最终地址或页面显示的代码", false);
        LinearLayout pasteCard = card();
        pasteCard.addView(fieldRow("粘贴回调 / 代码", pasteIn));
        pasteCard.setVisibility(View.GONE);
        formBox.addView(pasteCard);
        final String[] signInId = {""};
        TextView pasteBtn = compactButton("提交粘贴内容", false, () -> {
            String v = pasteIn.getText().toString().trim();
            if (v.isEmpty() || signInId[0].isEmpty()) {
                toast("先开始登录，再粘贴");
                return;
            }
            JSONObject body = new JSONObject();
            try { body.put("url", v); } catch (Exception ignored) { }
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this,
                        "/api/signin/" + Uri.encode(signInId[0]) + "/callback",
                        body.toString(), MagpieApi.READ_MS);
                onUi(() -> toast(r.ok() ? "已提交，等待核心确认…"
                        : "提交失败：" + human(r)));
            });
        });
        pasteBtn.setVisibility(View.GONE);
        pasteBtn.setLayoutParams(ui.matchWrap(8));
        formBox.addView(pasteBtn);

        TextView start = compactButton("开始登录", true, () -> {
            status.setText("正在启动登录…");
            JSONObject body = new JSONObject();
            try {
                body.put("provider", str(sub, "pid"));
                body.put("method", methodIndex);
                JSONObject in = new JSONObject();
                for (Map.Entry<String, String> e : inputs.entrySet()) {
                    in.put(e.getKey(), e.getValue());
                }
                body.put("inputs", in);
                if (isApi && !noKey) {
                    body.put("key", keyIn.getText().toString().trim());
                }
            } catch (Exception ignored) { }
            bg(() -> {
                MagpieApi.Result r = MagpieApi.post(this, "/api/plugin-signin",
                        body.toString(), MagpieApi.WRITE_MS);
                onUi(() -> {
                    if (!r.ok() || r.json() == null) {
                        status.setText("登录启动失败：" + human(r));
                        return;
                    }
                    signInId[0] = str(r.json(), "id");
                    showSignInState(r.json(), status, pasteCard, pasteBtn);
                    if ("done".equals(str(r.json(), "state"))) {
                        onLoginConfirmed(pendingLoginKey);
                    } else if (!signInId[0].isEmpty()) {
                        pollSignIn(signInId[0], status, pasteCard, pasteBtn);
                    }
                });
            });
        });
        start.setLayoutParams(ui.matchWrap(12));
        formBox.addView(start);
    }
}
