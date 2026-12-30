package com.magpie.android;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * MCP 管理全屏页：顶部两个 tag（MCP 管理 / 模型选择），外壳照供应商
 * 管理页（AddProviderActivity）同一套——沉浸状态栏、标题行、44dp
 * 低高度圆角 tag 卡、SwipePager 跟手滑动。入口是账号页「刷新模型」
 * 按钮的点击（按钮外观原样不动，长按仍是原刷新，用户要求主页别改）。
 *
 * <p>MCP 管理对应核心 library 接口（GET /api/library?glance=1、
 * POST /api/library/servers/*、/api/library/mcp/check|reconnect）；
 * 模型选择对应 GET/POST /api/settings 的工具默认模型（整份 prefsKeep
 * 回写，见 {@link #prefsKeep}）、模型测试与联网搜索设置。
 * 界面只展示接口真给的数据，失败回滚开关并把核心的原话翻成人话。
 *
 * <p>产物目录（本页最关键的开关，默认开）：把共享目录写进
 * magpie-image 的 toolDefaults——generate_image 的 path 默认
 * /storage/emulated/0/Pictures/Magpie/、generate_video 的 path 默认
 * /storage/emulated/0/Movies/Magpie/。生成指令里就指定了目录，产物
 * 直接落进相册，不做事后搬运。开关状态以核心里实际写的值为准。
 */
public class McpManageActivity extends Activity {

    private Ui ui;
    private int tab; // 0 MCP 管理 / 1 模型选择，唯一导航状态
    private SwipePager pager;
    private LinearLayout strip;
    private final ScrollView[] pageScroll = new ScrollView[2];
    private final LinearLayout[] pageList = new LinearLayout[2];
    private View tagPill;
    private final TextView[] tagLabels = new TextView[2];
    private int pageWidth;
    private volatile boolean destroyed;

    // MCP 数据（/api/library 的 View 部分：servers/agents/mcpHub/…）
    private JSONObject lib;
    private String libError;
    private boolean libLoading;
    private JSONArray libProblems;
    /** 服务器名 → 最近一次检查结果（/api/library/mcp/check 的 ServerHealth）。 */
    private final Map<String, JSONObject> health = new HashMap<>();
    private final Set<String> checking = new HashSet<>();

    // 模型数据（/api/settings 的 settingsJSON）
    private JSONObject settings;
    private String settingsError;
    private boolean settingsLoading;

    // 产物共享目录：写进 magpie-image toolDefaults 的两个 path 默认值。
    // 以 / 结尾=文件夹，核心 imagemcp.Target 已核实；同名自动编号不覆盖。
    static final String IMAGE_OUTPUT_DIR = "/storage/emulated/0/Pictures/Magpie/";
    static final String VIDEO_OUTPUT_DIR = "/storage/emulated/0/Movies/Magpie/";
    /** 产物开关写入进行中（防连点重复写）。 */
    private boolean outputBusy;
    /** 最近一次产物目录写入/安装的失败原因（界面明示，不藏）。 */
    private String outputError;
    /** 本次进页是否已尝试过「默认开自动写入」（只试一次，失败不连环重试）。 */
    private boolean outputAutoTried;
    /** 共享目录实测可写性：null 还没测，探针文件真写一遍才算数。 */
    private Boolean storageWritable;
    private boolean storageProbing;

    // 快速检测（跟核心网页版设置›模型同一套）：pipe kind → 核心返回的
    // 结果 JSON；testing 里的 kind 按钮变「测试中…」并禁用。
    private final Map<String, JSONObject> pipeResults = new HashMap<>();
    private final Set<String> pipeTesting = new HashSet<>();
    /** 测试按钮/结果区引用（kind → 多处 view）：测试只原地更新这些 view，不重建整页。 */
    private final Map<String, List<TextView>> pipeTestButtons = new HashMap<>();
    private final Map<String, List<LinearLayout>> pipeResultBoxes = new HashMap<>();
    private TextView allPipeTestBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        Ui.setupImmersive(this, ui);
        if (savedInstanceState != null) {
            tab = savedInstanceState.getInt("tab", 0);
        }
        buildShell();
        loadLibrary();
        loadSettings();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从系统授权页回来等场景：重测共享目录可写性，状态行跟着变
        probeStorage(false);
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

    // ------------------------------------------------------------------
    // 外壳：标题 + 双 tag + SwipePager（照供应商管理页）
    // ------------------------------------------------------------------

    private void buildShell() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(ui.pageBg());

        LinearLayout shell = ui.column();
        shell.setPadding(0, Ui.statusBarHeight(this), 0, 0);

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
        TextView title = ui.text("MCP管理", 21, M3.ON_SURFACE, true);
        title.setContentDescription("MCP管理标题");
        titleRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        shell.addView(titleRow);

        shell.addView(buildTags());

        pager = new SwipePager(this, ui);
        strip = ui.row();
        strip.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 2; i++) {
            pageScroll[i] = new ScrollView(this);
            pageScroll[i].setFillViewport(true);
            pageScroll[i].setVerticalScrollBarEnabled(false);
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
                // 跟供应商管理页同一手感：内容 0.9 倍跟手，tag 药丸同步滑动；
                // 首尾页往外拖加阻尼。
                float eff = dx;
                if ((tab == 0 && dx > 0) || (tab == 1 && dx < 0)) {
                    eff = dx * 0.35f;
                }
                strip.setTranslationX(-tab * pageWidth + eff * 0.9f);
                moveTagPill(tab - eff / Math.max(1f, width));
            }

            @Override
            public void onRelease(boolean cut, int dir) {
                int next = tab + dir;
                if (cut && next >= 0 && next <= 1 && dir != 0) {
                    selectTab(next, true);
                } else {
                    selectTab(tab, true);
                }
            }
        });
        pager.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l;
            if (w > 0 && w != pageWidth) {
                pageWidth = w;
                FrameLayout.LayoutParams slp =
                        (FrameLayout.LayoutParams) strip.getLayoutParams();
                slp.width = w * 2;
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
        shell.addView(pager, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        renderMcp();
        renderModels();
    }

    /** 双 tag 低高度圆角卡：与供应商管理页 buildTags 同一套尺寸和颜色。 */
    private View buildTags() {
        FrameLayout track = new FrameLayout(this);
        track.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_LOWEST), 16));
        int p = ui.dp(4);
        track.setPadding(p, p, p, p);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
        tlp.setMargins(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(2));
        track.setLayoutParams(tlp);
        track.setContentDescription("MCP管理模型选择标签卡");

        tagPill = new View(this);
        tagPill.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12));
        track.addView(tagPill, new FrameLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout labels = ui.row();
        String[] names = {"MCP管理", "模型选择"};
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            TextView t = ui.text(names[i], 14, M3.ON_SURFACE, true);
            t.setGravity(Gravity.CENTER);
            t.setContentDescription(names[i] + "标签");
            t.setOnClickListener(v -> selectTab(idx, true));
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
                if (lp.width != inner / 2) {
                    lp.width = inner / 2;
                    tagPill.setLayoutParams(lp);
                }
                moveTagPill(tab);
            }
        });
        return track;
    }

    /** tag 药丸位置：pos 0/1，拖动时取小数跟手。 */
    private void moveTagPill(float pos) {
        if (tagPill == null) {
            return;
        }
        int w = tagPill.getWidth();
        float clamped = Math.max(0f, Math.min(1f, pos));
        tagPill.setTranslationX(clamped * w);
        for (int i = 0; i < 2; i++) {
            boolean on = Math.round(clamped) == i;
            tagLabels[i].setTextColor(ui.col(on ? M3.ON_SURFACE
                    : M3.ON_SURFACE_VARIANT));
        }
    }

    private void selectTab(int next, boolean animate) {
        int prev = tab;
        tab = Math.max(0, Math.min(1, next));
        float targetX = -tab * pageWidth;
        if (animate && pageWidth > 0) {
            strip.animate().translationX(targetX).setDuration(240)
                    .setInterpolator(Motion.fastOutSlowIn()).start();
            final float from = tagPill.getWidth() > 0
                    ? tagPill.getTranslationX() / tagPill.getWidth() : prev;
            ValueAnimator va = ValueAnimator.ofFloat(from, tab);
            va.setDuration(240);
            va.setInterpolator(Motion.fastOutSlowIn());
            va.addUpdateListener(a -> moveTagPill((Float) a.getAnimatedValue()));
            va.start();
        } else {
            strip.setTranslationX(targetX);
            moveTagPill(tab);
        }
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
        }, "magpie-mcp-page");
        t.setDaemon(true);
        t.start();
    }

    private void onUi(Runnable r) {
        if (destroyed || isFinishing()) {
            return;
        }
        runOnUiThread(() -> {
            if (!destroyed && !isFinishing()) {
                r.run();
            }
        });
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    /** 核心错误原文 → 人话：类名/包名永不上界面（照供应商管理页口径）。 */
    private static String human(MagpieApi.Result r) {
        String s = r == null ? "核心未响应" : r.detail();
        if (s == null || s.trim().isEmpty()) {
            s = "操作没完成，请重试";
        }
        if (s.contains("com.magpie") || s.contains("Exception")
                || s.contains("java.")) {
            return "核心返回的数据没读懂，请重试；若反复出现，先重启网关再试。";
        }
        String low = s.toLowerCase(Locale.US);
        if (low.contains("failed to connect") || low.contains("unable to resolve")
                || low.contains("timeout") || low.contains("timed out")
                || low.contains("eof") || low.contains("reset")
                || low.contains("connection refused")) {
            return "连不上核心（网关可能没在运行），先确认网关状态再重试。";
        }
        return s;
    }

    private void confirm(String title, String msg, String ok, Runnable onOk) {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(10));
        box.addView(ui.text(title, 18, M3.ON_SURFACE, true));
        TextView m = ui.text(msg, 13, M3.ON_SURFACE_VARIANT, false);
        m.setLayoutParams(ui.matchWrap(12));
        box.addView(m);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton(ok, (d, w) -> onOk.run())
                .create();
        Dlg.showNoJump(this, ui, dlg, 0.9f);
    }

    private void copyText(String label, String text, String toastMsg) {
        ClipboardManager cm = (ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
        toast(toastMsg);
    }

    /** 小胶囊按钮（检查/重连/编辑这类行内操作）。 */
    private TextView smallButton(String s, boolean primary, Runnable onClick) {
        TextView b = ui.button(s, primary ? Ui.BTN_PRIMARY : Ui.BTN_GHOST,
                12.5f, primary ? M3.ON_PRIMARY : M3.PRIMARY, 12, 0,
                primary ? Math.round(Ui.PILL_BTN_H_DP) : 0, 0, 999);
        if (primary) {
            b.setHeight(ui.dp(Ui.PILL_BTN_H_DP));
            b.setIncludeFontPadding(false);
        }
        b.setContentDescription(s);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    /** 状态小胶囊（插件/已停用/传输方式这类标记）。 */
    private TextView chip(String s, int bgRole, int fgRole) {
        TextView t = ui.text(s, 10.5f, fgRole, true);
        t.setBackground(ui.round(ui.col(bgRole), 999));
        t.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2));
        ui.noWrap(t);
        LinearLayout.LayoutParams lp = ui.wrap();
        lp.leftMargin = ui.dp(6);
        t.setLayoutParams(lp);
        return t;
    }

    /** 输入框（照供应商管理页 field 样式）。 */
    private EditText field(String hint, boolean multiline) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(!multiline);
        if (multiline) {
            e.setMinLines(2);
            e.setGravity(Gravity.TOP | Gravity.START);
        }
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13.5f));
        e.setTextColor(ui.col(M3.ON_SURFACE));
        e.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        e.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        int p = ui.dp(12);
        e.setPadding(p, ui.dp(9), p, ui.dp(9));
        e.setMinHeight(ui.dp(multiline ? 64 : 44));
        e.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        return e;
    }

    /** 表单一行：小标签在上，输入框在下。 */
    private View fieldRow(String label, EditText input) {
        LinearLayout box = ui.column();
        box.setLayoutParams(ui.matchWrap(10));
        box.addView(ui.text(label, 12.5f, M3.ON_SURFACE_VARIANT, true));
        input.setLayoutParams(ui.matchWrap(6));
        box.addView(input);
        return box;
    }

    /**
     * 带开关的设置行。开关先不翻面：点击只把目标状态交给 action，
     * action 成功后自己 setChecked(target)，失败保持原样并 toast 原因
     * （开关状态不得在用户确认/接口成功前先变样）。
     */
    private interface SwitchAction {
        void run(boolean target, ToggleSwitch toggle);
    }

    private View switchRow(String label, String sub, boolean on,
                           SwitchAction action) {
        ToggleSwitch toggle = new ToggleSwitch(this, ui, on);
        toggle.setContentDescription(label + "开关");
        toggle.setLayoutParams(new LinearLayout.LayoutParams(
                ui.dp(60), ui.dp(40)));
        toggle.setToggleInterceptor(target -> {
            action.run(target, toggle);
            return true; // 接管点击：等 action 确认了才翻面
        });
        // 不用 ui.settingRow：它把算好的颜色值当令牌下标传给 text()，
        // 会 ArrayIndexOutOfBounds（仓库里没人用它，估计就是这个原因）。
        // 这里照它的排版自己拼一行。
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, ui.dp(10), 0, ui.dp(10));
        LinearLayout texts = ui.column();
        texts.addView(ui.text(label, 13.5f, M3.ON_SURFACE, true));
        if (sub != null && !sub.isEmpty()) {
            TextView s = ui.text(sub, 11.5f, M3.ON_SURFACE_VARIANT, false);
            s.setLineSpacing(ui.dp(1), 1f);
            s.setLayoutParams(ui.matchWrap(2));
            texts.addView(s);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(toggle);
        return row;
    }

    /** 接口型开关的统一收尾：成功翻面+刷新，失败原样+人话报错。 */
    private void finishSwitch(ToggleSwitch toggle, boolean target,
                              MagpieApi.Result r, String okMsg,
                              Runnable onOk) {
        toggle.setEnabled(true);
        toggle.setAlpha(1f);
        if (r.ok()) {
            toggle.setChecked(target);
            if (okMsg != null) {
                toast(okMsg);
            }
            if (onOk != null) {
                onOk.run();
            }
        } else {
            // 没翻过面，这里再写回原状态只是保险
            toggle.setChecked(!target);
            toast("没改成：" + human(r));
        }
    }

    private static String str(JSONObject o, String key) {
        return o == null ? "" : o.optString(key, "");
    }

    private static JSONArray arr(JSONObject o, String key) {
        JSONArray a = o == null ? null : o.optJSONArray(key);
        return a == null ? new JSONArray() : a;
    }

    private static List<String> stringList(JSONArray a) {
        List<String> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                String s = a.optString(i, "");
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // MCP 管理标签
    // ------------------------------------------------------------------

    private void loadLibrary() {
        if (libLoading) {
            return;
        }
        libLoading = true;
        bg(() -> {
            // glance=1：只读 MCP 相关部分，不扫技能目录，进页快
            MagpieApi.Result r = MagpieApi.get(this, "/api/library?glance=1",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_SLOW_MS);
            onUi(() -> {
                libLoading = false;
                if (r.ok() && r.json() != null) {
                    applyLibrary(r.json());
                    libError = null;
                    reconcileOutputDir();
                } else {
                    libError = human(r);
                }
                renderMcp();
            });
        });
    }

    /**
     * 吃下变更接口的两种返回：{part:"mcp", mcp:{…View…}, problems}
     * 或完整 libraryJSON（View 字段平铺在顶层）。problems 留着展示。
     */
    private void applyLibrary(JSONObject o) {
        if (o == null) {
            return;
        }
        JSONObject view = o.optJSONObject("mcp");
        lib = view != null ? view : o;
        JSONArray p = o.optJSONArray("problems");
        if (p == null) {
            JSONObject result = o.optJSONObject("result");
            p = result == null ? null : result.optJSONArray("problems");
        }
        libProblems = p;
    }

    /** 变更类 POST 的统一走法：成功用返回刷新列表，失败 toast 人话。 */
    private void postLibrary(String path, JSONObject body, String okMsg,
                             Runnable onOk) {
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this, path, body.toString(),
                    MagpieApi.WRITE_MS);
            onUi(() -> {
                if (r.ok() && r.json() != null) {
                    applyLibrary(r.json());
                    libError = null;
                    if (okMsg != null) {
                        toast(okMsg);
                    }
                    renderMcp();
                    if (onOk != null) {
                        onOk.run();
                    }
                } else {
                    toast("没改成：" + human(r));
                    renderMcp();
                }
            });
        });
    }

    private void renderMcp() {
        if (pageList[0] == null) {
            return;
        }
        LinearLayout list = pageList[0];
        list.removeAllViews();
        list.addView(outputDirCard());
        if (lib == null) {
            LinearLayout card = ui.card();
            card.setLayoutParams(ui.matchWrap(10));
            if (libError != null) {
                card.addView(ui.text("读不到 MCP 列表：" + libError,
                        13, M3.ERROR, false));
                TextView retry = smallButton("重试", true, this::loadLibrary);
                retry.setLayoutParams(ui.matchWrap(10));
                card.addView(retry);
            } else {
                card.addView(ui.text("正在读 MCP 服务器…",
                        13, M3.ON_SURFACE_VARIANT, false));
            }
            list.addView(card);
            return;
        }
        if (libError != null) {
            TextView e = ui.text("刚才刷新失败：" + libError + "（下面是上次读到的）",
                    12, M3.ERROR, false);
            e.setLayoutParams(ui.matchWrap(8));
            list.addView(e);
        }
        list.addView(hubCard());
        addProblems(list);
        // 服务器列表头 + 添加
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setLayoutParams(ui.matchWrap(14));
        JSONArray servers = arr(lib, "servers");
        TextView ht = ui.text("MCP 服务器（" + servers.length() + "）",
                15, M3.ON_SURFACE, true);
        head.addView(ht, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // 添加按钮与 ON/OFF 开关同尺寸（47x27dp），点击跳核心网页版
        // 资源库 › MCP 服务器 › 发现（市场里挑服务器添加）。
        TextView add = smallButton("添加", true, () -> {
            android.content.Intent i = new android.content.Intent(
                    this, MainActivity.class);
            i.putExtra(MainActivity.EXTRA_VIEW, "library");
            i.putExtra(MainActivity.EXTRA_LIBRARY_DISCOVER, true);
            startActivity(i);
        });
        add.setGravity(Gravity.CENTER);
        add.setPadding(0, 0, 0, 0);
        add.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(47), ui.dp(27)));
        head.addView(add);
        list.addView(head);
        if (servers.length() == 0) {
            TextView none = ui.text("还没有 MCP 服务器。点「添加」加一个，"
                            + "或在下面把 Agent 里已有的收进来。",
                    12.5f, M3.ON_SURFACE_VARIANT, false);
            none.setLayoutParams(ui.matchWrap(8));
            list.addView(none);
        }
        for (int i = 0; i < servers.length(); i++) {
            JSONObject s = servers.optJSONObject(i);
            if (s != null) {
                list.addView(serverCard(s));
            }
        }
        addFoundServers(list);
        TextView foot = ui.text("服务器的工具、账号、OAuth 等深度设置在网页版"
                        + "「资料库」里；这里管启停、连接和基本配置。",
                11, M3.ON_SURFACE_VARIANT, false);
        foot.setLayoutParams(ui.matchWrap(14));
        list.addView(foot);
    }

    /** 变更后核心报的问题（哪个 Agent 没给上、为什么），人话展示不藏。 */
    private void addProblems(LinearLayout list) {
        if (libProblems == null || libProblems.length() == 0) {
            return;
        }
        LinearLayout card = ui.card();
        card.setLayoutParams(ui.matchWrap(10));
        card.addView(ui.cardTitle(R.drawable.ic_circle_alert, "有几处没给上",
                "核心同步到 Agent 时遇到的问题"));
        for (int i = 0; i < libProblems.length(); i++) {
            JSONObject p = libProblems.optJSONObject(i);
            if (p == null || p.optBoolean("unfit")) {
                continue; // unfit 是「这个 Agent 本来就用不了」，不是失败
            }
            String what = str(p, "what");
            if (what.startsWith("mcp:")) {
                what = "服务器 " + what.substring(4);
            }
            String line = (str(p, "agent").isEmpty() ? "" : str(p, "agent") + " · ")
                    + what + "：" + str(p, "error");
            TextView t = ui.text(line, 12, M3.ERROR, false);
            t.setLayoutParams(ui.matchWrap(6));
            card.addView(t);
        }
        list.addView(card);
    }

    // ---- 产物生成到共享目录（本页最关键的开关，默认开） ----
    //
    // 机制：把共享目录写进 magpie-image 服务器的 toolDefaults
    // （generate_image.path / generate_video.path）。hub 和网关路由在
    // 调用没给 path 时自动填充，生成指令里就指定了目录，产物直接落
    // 进相册 Pictures/Magpie、Movies/Magpie。不是生成后再搬运。
    // 开关显示以核心里实际写的值为准，本地 Prefs 只记用户表没表过态。

    /** magpie-image 服务器（名字对上，或 args 是 [mcp, image] 的那个）。 */
    private JSONObject imageServer() {
        if (lib == null) {
            return null;
        }
        JSONArray servers = arr(lib, "servers");
        JSONObject byArgs = null;
        for (int i = 0; i < servers.length(); i++) {
            JSONObject s = servers.optJSONObject(i);
            if (s == null) {
                continue;
            }
            if ("magpie-image".equals(str(s, "name"))) {
                return s;
            }
            List<String> args = stringList(arr(s, "args"));
            if (args.size() >= 2 && "mcp".equals(args.get(0))
                    && "image".equals(args.get(1))) {
                byArgs = s;
            }
        }
        return byArgs;
    }

    /** 某个工具 path 默认值的当前值（没写返回 ""）。 */
    static String toolDefaultPath(JSONObject server, String tool) {
        if (server == null) {
            return "";
        }
        JSONObject defaults = server.optJSONObject("toolDefaults");
        JSONObject args = defaults == null ? null : defaults.optJSONObject(tool);
        return args == null ? "" : args.optString("path", "");
    }

    /** 核心里两个 path 是否都已写成共享目录（开关开的真实判据）。 */
    static boolean outputDirOn(JSONObject server) {
        return IMAGE_OUTPUT_DIR.equals(toolDefaultPath(server, "generate_image"))
                && VIDEO_OUTPUT_DIR.equals(toolDefaultPath(server, "generate_video"));
    }

    /**
     * 在服务器原始 JSON 上改 toolDefaults 的两个 path：on 写共享目录，
     * off 只移除我们写的那两个值（用户自己改过的值不动，removed 计数
     * 与 keptCustom 由调用方提示）。其它 toolDefaults 与未知字段原样保留。
     * 返回改好的 Server 对象（深拷贝，不动入参）。
     */
    static JSONObject withOutputDefaults(JSONObject server, boolean on,
                                         boolean[] keptCustom) {
        JSONObject copy;
        try {
            copy = new JSONObject(server.toString());
        } catch (Exception e) {
            return server;
        }
        try {
            JSONObject defaults = copy.optJSONObject("toolDefaults");
            if (defaults == null) {
                defaults = new JSONObject();
            }
            String[][] want = {
                    {"generate_image", IMAGE_OUTPUT_DIR},
                    {"generate_video", VIDEO_OUTPUT_DIR},
            };
            for (String[] w : want) {
                JSONObject args = defaults.optJSONObject(w[0]);
                if (args == null) {
                    args = new JSONObject();
                }
                if (on) {
                    args.put("path", w[1]);
                    defaults.put(w[0], args);
                } else {
                    String cur = args.optString("path", "");
                    if (w[1].equals(cur)) {
                        args.remove("path");
                    } else if (!cur.isEmpty() && keptCustom != null) {
                        keptCustom[0] = true; // 用户自己的目录，不动
                    }
                    if (args.length() == 0) {
                        defaults.remove(w[0]);
                    } else {
                        defaults.put(w[0], args);
                    }
                }
            }
            if (defaults.length() == 0) {
                copy.remove("toolDefaults");
            } else {
                copy.put("toolDefaults", defaults);
            }
        } catch (Exception ignored) {
            // JSONObject 内存操作不会失败；真失败就原样发回，核心会报错
        }
        return copy;
    }

    private View outputDirCard() {
        LinearLayout card = ui.card();
        card.setLayoutParams(ui.matchWrap(10));
        card.addView(ui.cardTitle(R.drawable.ic_folder_open, "产物生成到共享目录",
                "生图直接生成到 Pictures/Magpie，生视频到 Movies/Magpie"));
        JSONObject server = imageServer();
        boolean on = outputDirOn(server);
        String sub;
        if (lib == null) {
            sub = libError != null ? "读不到核心状态，开关先按上次的显示"
                    : "正在读核心状态…";
            on = Prefs.mcpOutputToSharedDir(this);
        } else if (server == null) {
            sub = "还没装 magpie-image，装上后生图/生视频才会按这个目录生成";
            on = Prefs.mcpOutputToSharedDir(this);
        } else if (on) {
            sub = "生成指令里已指定共享目录，产物直接进相册";
        } else {
            String img = toolDefaultPath(server, "generate_image");
            String vid = toolDefaultPath(server, "generate_video");
            sub = (!img.isEmpty() || !vid.isEmpty())
                    ? "现在指定的是别的目录（见下），打开开关改成共享目录"
                    : "关着：产物生成在项目目录里，相册里看不到";
        }
        card.addView(switchRow("生成到共享目录", sub, on, (target, toggle) -> {
            if (outputBusy) {
                return;
            }
            if (lib == null) {
                toast("还没读到核心状态，等列表出来再改");
                return;
            }
            if (imageServer() == null) {
                // 没装就先记下意愿，装完自动按这个意愿写目录
                Prefs.setMcpOutputToSharedDir(this, target);
                toggle.setChecked(target);
                if (target) {
                    maybeRequestStoragePermission();
                }
                renderMcp();
                return;
            }
            setOutputDir(target, toggle);
        }));
        // 两个完整路径明示，用户能去文件管理器核对
        TextView paths = ui.mono("图片  " + IMAGE_OUTPUT_DIR
                        + "\n视频  " + VIDEO_OUTPUT_DIR,
                11, M3.ON_SURFACE_VARIANT);
        paths.setLayoutParams(ui.matchWrap(2));
        card.addView(paths);
        if (server != null && !on) {
            String img = toolDefaultPath(server, "generate_image");
            String vid = toolDefaultPath(server, "generate_video");
            if (!img.isEmpty() || !vid.isEmpty()) {
                TextView cur = ui.text("当前指定："
                                + (img.isEmpty() ? "图片未指定" : "图片 " + img)
                                + "；"
                                + (vid.isEmpty() ? "视频未指定" : "视频 " + vid),
                        11.5f, M3.ON_SURFACE_VARIANT, false);
                cur.setLayoutParams(ui.matchWrap(6));
                card.addView(cur);
            }
        }
        if (lib != null && server == null) {
            TextView install = smallButton("安装 magpie-image", true,
                    this::installImageServer);
            install.setLayoutParams(ui.matchWrap(10));
            card.addView(install);
        }
        if (outputError != null) {
            TextView e = ui.text(outputError, 12, M3.ERROR, false);
            e.setLayoutParams(ui.matchWrap(8));
            card.addView(e);
        }
        // 存储权限：写文件的是核心子进程（同 uid），没授权生成会写失败。
        // 以探针实测为准，不只看权限位（各版本系统口径不一）。
        if (on && storageWritable != null && !storageWritable) {
            TextView warn = ui.text("没授权写共享目录：生图/生视频会写失败。"
                            + "点下面按钮授权后就能直接生成到相册。",
                    12, M3.ERROR, false);
            warn.setLayoutParams(ui.matchWrap(8));
            card.addView(warn);
            TextView grant = smallButton("授权写共享目录", true,
                    this::requestStoragePermission);
            grant.setLayoutParams(ui.matchWrap(8));
            card.addView(grant);
        }
        TextView note = ui.text("只管内置生图/生视频（magpie-image）的生成目录；"
                        + "调用时自己指定了 path 的以调用为准，"
                        + "外部 MCP 服务器的产物目录管不到。",
                11, M3.ON_SURFACE_VARIANT, false);
        note.setLayoutParams(ui.matchWrap(8));
        card.addView(note);
        return card;
    }

    /**
     * 开/关产物共享目录：以服务器原始 JSON 为底只改 toolDefaults 两个
     * path，走 servers/save。成功才翻开关并记 Prefs；失败开关原样、
     * 原因写进卡片。toggle 为 null 是默认开自动写入（无开关可翻）。
     */
    private void setOutputDir(boolean target, ToggleSwitch toggle) {
        JSONObject server = imageServer();
        if (server == null || outputBusy) {
            return;
        }
        outputBusy = true;
        if (toggle != null) {
            toggle.setEnabled(false);
            toggle.setAlpha(0.5f);
        }
        if (target) {
            maybeRequestStoragePermission();
        }
        boolean[] keptCustom = {false};
        JSONObject edited = withOutputDefaults(server, target, keptCustom);
        JSONObject body = new JSONObject();
        try {
            body.put("Old", str(server, "name"));
            body.put("Server", edited);
        } catch (Exception ignored) {
        }
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this,
                    "/api/library/servers/save", body.toString(),
                    MagpieApi.WRITE_MS);
            onUi(() -> {
                outputBusy = false;
                if (r.ok() && r.json() != null) {
                    applyLibrary(r.json());
                    libError = null;
                    outputError = null;
                    Prefs.setMcpOutputToSharedDir(this, target);
                    if (toggle != null) {
                        toggle.setEnabled(true);
                        toggle.setAlpha(1f);
                        toggle.setChecked(target);
                    }
                    if (target) {
                        ensureOutputDirs();
                        toast("已指定共享目录，生图/生视频直接生成到相册");
                    } else {
                        toast(keptCustom[0]
                                ? "已关；你自己指定的目录没动"
                                : "已关，产物生成回项目目录");
                    }
                } else {
                    outputError = "产物目录没改成：" + human(r);
                    if (toggle != null) {
                        toggle.setEnabled(true);
                        toggle.setAlpha(1f);
                        toggle.setChecked(!target);
                    }
                    toast(outputError);
                }
                renderMcp();
            });
        });
    }

    /**
     * 读到 library 后的对账：开关以核心实际值为准同步 Prefs；
     * 用户没表过态（默认开）且核心还没写时，自动写入一次。
     */
    private void reconcileOutputDir() {
        JSONObject server = imageServer();
        if (server == null) {
            return; // 没装：卡片上有安装按钮，不静默
        }
        boolean coreOn = outputDirOn(server);
        if (!Prefs.mcpOutputSharedDirDecided(this)) {
            if (coreOn) {
                Prefs.setMcpOutputToSharedDir(this, true);
            } else if (!outputAutoTried) {
                outputAutoTried = true;
                setOutputDir(true, null); // 默认开首次落地
                return;
            }
        } else if (Prefs.mcpOutputToSharedDir(this) != coreOn) {
            // 网页版等别处改过：以核心为准，本地跟上，不擅自改回去
            Prefs.setMcpOutputToSharedDir(this, coreOn);
        }
        if (coreOn) {
            ensureOutputDirs();
            probeStorage(false);
        }
    }

    /** 安装 magpie-image（market/server），给全部 Agent，装完写目录。 */
    private void installImageServer() {
        if (outputBusy) {
            return;
        }
        outputBusy = true;
        toast("正在安装 magpie-image…");
        JSONObject body = new JSONObject();
        try {
            body.put("ID", "magpie-image");
            // 它是 opt-in 服务器，不给 agents 就谁都用不了；给全部 Agent
            JSONArray agents = new JSONArray();
            for (JSONObject a : agentObjects()) {
                String id = str(a, "id");
                if (!id.isEmpty()) {
                    agents.put(id);
                }
            }
            body.put("agents", agents);
        } catch (Exception ignored) {
        }
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this,
                    "/api/library/market/server", body.toString(),
                    MagpieApi.WRITE_MS);
            onUi(() -> {
                outputBusy = false;
                if (r.ok() && r.json() != null) {
                    applyLibrary(r.json());
                    libError = null;
                    outputError = null;
                    toast("magpie-image 已安装");
                    renderMcp();
                    // 按开关意愿写目录（默认开）
                    if (Prefs.mcpOutputToSharedDir(this)
                            && !outputDirOn(imageServer())) {
                        setOutputDir(true, null);
                    }
                } else {
                    outputError = "magpie-image 没装上：" + human(r);
                    toast(outputError);
                    renderMcp();
                }
            });
        });
    }

    private List<JSONObject> agentObjects() {
        List<JSONObject> out = new ArrayList<>();
        if (lib != null) {
            JSONArray agents = arr(lib, "agents");
            for (int i = 0; i < agents.length(); i++) {
                JSONObject a = agents.optJSONObject(i);
                if (a != null) {
                    out.add(a);
                }
            }
        }
        return out;
    }

    /** 有权限时先把两个目录建好（核心生成时也会 MkdirAll，双保险）。 */
    private void ensureOutputDirs() {
        bg(() -> {
            //noinspection ResultOfMethodCallIgnored
            new File(IMAGE_OUTPUT_DIR).mkdirs();
            //noinspection ResultOfMethodCallIgnored
            new File(VIDEO_OUTPUT_DIR).mkdirs();
        });
    }

    /**
     * 实测共享目录能不能写：真写一个探针文件再删掉。权限位在各版本
     * 系统上口径不一（targetSdk 28 旧式存储），探针结果才是生成时
     * 核心子进程会遇到的真实情况。
     */
    private void probeStorage(boolean force) {
        if (storageProbing || (storageWritable != null && !force
                && storageWritable)) {
            return;
        }
        storageProbing = true;
        bg(() -> {
            boolean ok = probeDir(IMAGE_OUTPUT_DIR)
                    && probeDir(VIDEO_OUTPUT_DIR);
            onUi(() -> {
                storageProbing = false;
                if (storageWritable == null || storageWritable != ok) {
                    storageWritable = ok;
                    renderMcp();
                } else {
                    storageWritable = ok;
                }
            });
        });
    }

    private static boolean probeDir(String dir) {
        try {
            File d = new File(dir);
            if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory()) {
                return false;
            }
            File probe = new File(d, ".magpie-write-test");
            try (FileOutputStream out = new FileOutputStream(probe)) {
                out.write(1);
            }
            //noinspection ResultOfMethodCallIgnored
            probe.delete();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean storageGranted() {
        return checkSelfPermission(
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 开关打开/首次写入时申请存储权限；已授权或实测可写就不弹。 */
    private void maybeRequestStoragePermission() {
        if (!storageGranted()
                && (storageWritable == null || !storageWritable)) {
            requestStoragePermission();
        }
    }

    private void requestStoragePermission() {
        requestPermissions(new String[]{
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 71);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions,
                grantResults);
        if (requestCode == 71) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            toast(granted ? "已授权，生图/生视频直接生成到共享目录"
                    : "没授权：生图写共享目录会失败，卡片上有再申请入口");
            if (granted) {
                ensureOutputDirs();
            }
            probeStorage(true);
        }
    }

    // ---- MCP 路由（hub）卡 ----

    private View hubCard() {
        LinearLayout card = ui.card();
        card.setLayoutParams(ui.matchWrap(10));
        card.addView(ui.cardTitle(R.drawable.ic_route, "MCP 路由",
                "把所有服务器汇成一个入口给 Agent 用"));
        boolean hubOn = lib.optBoolean("mcpHub");
        card.addView(switchRow("路由总开关",
                hubOn ? "Agent 只连 magpie 这一个 MCP 入口"
                        : "关着：每个服务器单独写进 Agent 配置",
                hubOn, (target, toggle) ->
                        postSwitch("/api/library/servers/hub", target, toggle,
                                target ? "MCP 路由已开" : "MCP 路由已关")));
        if (!hubOn) {
            // 总开关关着：地址/工具全量/run_code/遥测全部收起，
            // 卡片只留总开关一行（用户要求）。切换成功后 postSwitch
            // 会重绘整页，按新状态展开/收起；失败不翻面也不错位。
            return card;
        }
        String hubPath = str(lib, "hubPath");
        if (!hubPath.isEmpty()) {
            // 只拼网关地址+路径，不带任何 key：地址本身不是凭据，
            // 但把 webKey/网关 key 拼进去就是把钥匙贴墙上。
            String addr = "http://" + Prefs.browserHost(this) + ":"
                    + GatewayService.gatewayPort(this) + hubPath;
            card.addView(addrBar(addr, "mcp-hub", "已复制 MCP 路由地址",
                    ui.pageBg()));
            String hubName = str(lib, "hubName");
            if (!hubName.isEmpty()) {
                TextView n = ui.text("路由自称：" + hubName
                                + (str(lib, "hubNote").isEmpty()
                                ? "" : " · " + str(lib, "hubNote")),
                        11, M3.ON_SURFACE_VARIANT, false);
                n.setLayoutParams(ui.matchWrap(4));
                card.addView(n);
            }
        }
        card.addView(ui.thinDivider());
        card.addView(switchRow("工具全量给出",
                "关着时工具按需给出，省 Agent 上下文",
                lib.optBoolean("hubAllTools"), (target, toggle) ->
                        postSwitch("/api/library/servers/hub-tools", target,
                                toggle, null)));
        card.addView(ui.thinDivider());
        card.addView(switchRow("run_code 工具",
                "路由附带一个跑代码的工具",
                lib.optBoolean("hubCode"), (target, toggle) ->
                        postSwitch("/api/library/servers/hub-code", target,
                                toggle, null)));
        card.addView(ui.thinDivider());
        card.addView(switchRow("关闭服务器遥测",
                "给服务器加上各自的遥测关闭选项",
                lib.optBoolean("mcpNoTrack"), (target, toggle) ->
                        postSwitch("/api/library/servers/no-track", target,
                                toggle, null)));
        return card;
    }

    /** {On} 型开关 POST：字段名大写照核心结构体（无 json tag）。 */
    private void postSwitch(String path, boolean target, ToggleSwitch toggle,
                            String okMsg) {
        toggle.setEnabled(false);
        toggle.setAlpha(0.5f);
        JSONObject body = new JSONObject();
        try {
            body.put("On", target);
        } catch (Exception ignored) {
        }
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this, path, body.toString(),
                    MagpieApi.WRITE_MS);
            onUi(() -> finishSwitch(toggle, target, r, okMsg, () -> {
                if (r.json() != null) {
                    applyLibrary(r.json());
                }
                renderMcp();
            }));
        });
    }

    // ---- 服务器卡 ----

    private View serverCard(JSONObject s) {
        String name = str(s, "name");
        String transport = str(s, "transport");
        boolean hidden = s.optBoolean("hidden");
        String plugin = str(s, "plugin");
        LinearLayout card = ui.card();
        card.setLayoutParams(ui.matchWrap(10));
        if (hidden) {
            card.setAlpha(0.75f);
        }

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = ui.column();
        LinearLayout nameRow = ui.row();
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView nm = ui.text(name, 15, M3.ON_SURFACE, true);
        nm.setSingleLine(true);
        nm.setEllipsize(TextUtils.TruncateAt.END);
        nameRow.addView(nm, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!plugin.isEmpty()) {
            nameRow.addView(chip("插件", M3.SECONDARY_CONTAINER,
                    M3.ON_SECONDARY_CONTAINER));
        }
        if (hidden) {
            nameRow.addView(chip("已停用", M3.SURFACE_CONTAINER_HIGHEST,
                    M3.ON_SURFACE_VARIANT));
        }
        nameRow.addView(chip(transportLabel(transport),
                M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE_VARIANT));
        texts.addView(nameRow);
        String detail = "stdio".equals(transport)
                ? commandLine(s) : str(s, "url");
        if (!detail.isEmpty()) {
            TextView d = ui.mono(detail, 11, M3.ON_SURFACE_VARIANT);
            d.setSingleLine(true);
            d.setEllipsize(TextUtils.TruncateAt.END);
            d.setLayoutParams(ui.matchWrap(3));
            texts.addView(d);
        }
        head.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ToggleSwitch toggle = new ToggleSwitch(this, ui, !hidden);
        toggle.setContentDescription(name + "启停开关");
        toggle.setLayoutParams(new LinearLayout.LayoutParams(
                ui.dp(60), ui.dp(40)));
        toggle.setToggleInterceptor(target -> {
            toggleServer(s, target, toggle);
            return true;
        });
        head.addView(toggle);
        card.addView(head);

        // 给了哪些 Agent / 登录状态 / 健康状态，一行说清
        List<String> meta = new ArrayList<>();
        List<String> agents = stringList(arr(s, "agents"));
        if (hidden) {
            List<String> paused = stringList(arr(s, "paused"));
            meta.add(paused.isEmpty() ? "已停用"
                    : "已停用（原给 " + agentNames(paused) + "）");
        } else if (agents.isEmpty()) {
            meta.add("还没分配给任何 Agent");
        } else {
            meta.add("给 " + agentNames(agents));
        }
        JSONObject signIn = s.optJSONObject("signIn");
        if (signIn != null) {
            if (signIn.optBoolean("dead")) {
                meta.add("登录已过期，去网页版重新登录");
            } else if (signIn.optBoolean("signedIn")) {
                meta.add("已登录");
            }
        }
        if (!str(s, "note").isEmpty()) {
            meta.add(str(s, "note"));
        }
        TextView metaText = ui.text(String.join(" · ", meta),
                12, M3.ON_SURFACE_VARIANT, false);
        metaText.setLayoutParams(ui.matchWrap(6));
        card.addView(metaText);

        JSONObject problems = s.optJSONObject("problems");
        if (problems != null) {
            Iterator<String> keys = problems.keys();
            while (keys.hasNext()) {
                String agent = keys.next();
                TextView p = ui.text(agentName(agent) + " 没给上："
                                + problems.optString(agent, ""),
                        12, M3.ERROR, false);
                p.setLayoutParams(ui.matchWrap(4));
                card.addView(p);
            }
        }

        JSONObject h = health.get(name);
        if (h != null) {
            TextView ht = ui.text(healthText(h), 12,
                    "ok".equals(str(h, "state")) ? M3.TERTIARY : M3.ERROR,
                    false);
            ht.setLayoutParams(ui.matchWrap(6));
            card.addView(ht);
            JSONArray tools = arr(h, "toolList");
            if (tools.length() > 0) {
                List<String> names = new ArrayList<>();
                for (int i = 0; i < tools.length() && i < 12; i++) {
                    JSONObject t = tools.optJSONObject(i);
                    if (t != null && !str(t, "name").isEmpty()) {
                        names.add(str(t, "name"));
                    }
                }
                if (!names.isEmpty()) {
                    TextView tt = ui.mono("工具：" + String.join("、", names)
                                    + (tools.length() > names.size()
                                    ? " 等 " + h.optInt("tools", tools.length()) + " 个" : ""),
                            11, M3.ON_SURFACE_VARIANT);
                    tt.setLayoutParams(ui.matchWrap(4));
                    card.addView(tt);
                }
            }
        }

        LinearLayout actions = ui.row();
        actions.setLayoutParams(ui.matchWrap(10));
        boolean busy = checking.contains(name);
        TextView check = smallButton(busy ? "检查中…" : "检查连接", false,
                () -> checkServer(name, false));
        check.setEnabled(!busy);
        check.setAlpha(busy ? 0.5f : 1f);
        actions.addView(check);
        TextView reconnect = smallButton("重连", false,
                () -> checkServer(name, true));
        reconnect.setEnabled(!busy);
        reconnect.setAlpha(busy ? 0.5f : 1f);
        LinearLayout.LayoutParams rlp = ui.wrap();
        rlp.leftMargin = ui.dp(8);
        actions.addView(reconnect, rlp);
        if (plugin.isEmpty()) {
            TextView edit = smallButton("编辑", false,
                    () -> showServerEditor(s));
            LinearLayout.LayoutParams elp = ui.wrap();
            elp.leftMargin = ui.dp(8);
            actions.addView(edit, elp);
            TextView del = smallButton("删除", false, () ->
                    confirm("删除服务器 " + name + "？",
                            "会从资料库和各 Agent 配置里移除，"
                                    + "插件的工具不受影响。",
                            "删除", () -> {
                                JSONObject body = new JSONObject();
                                try {
                                    body.put("Name", name);
                                } catch (Exception ignored) {
                                }
                                health.remove(name);
                                postLibrary("/api/library/servers/remove",
                                        body, "已删除 " + name, null);
                            }));
            LinearLayout.LayoutParams dlp = ui.wrap();
            dlp.leftMargin = ui.dp(8);
            actions.addView(del, dlp);
        }
        card.addView(actions);
        return card;
    }

    private static String transportLabel(String transport) {
        switch (transport) {
            case "stdio":
                return "本地命令";
            case "http":
                return "HTTP";
            case "sse":
                return "SSE";
            default:
                return transport.isEmpty() ? "未知" : transport;
        }
    }

    private static String commandLine(JSONObject s) {
        StringBuilder sb = new StringBuilder(str(s, "command"));
        for (String a : stringList(arr(s, "args"))) {
            sb.append(' ').append(a);
        }
        return sb.toString().trim();
    }

    private String agentName(String id) {
        JSONArray agents = arr(lib, "agents");
        for (int i = 0; i < agents.length(); i++) {
            JSONObject a = agents.optJSONObject(i);
            if (a != null && id.equals(str(a, "id"))) {
                String n = str(a, "name");
                return n.isEmpty() ? id : n;
            }
        }
        return id;
    }

    private String agentNames(List<String> ids) {
        List<String> names = new ArrayList<>();
        for (String id : ids) {
            names.add(agentName(id));
        }
        return String.join("、", names);
    }

    /** 启停一台服务器：普通服务器 servers/on，插件服务器 plugin-on（Name=插件名）。 */
    private void toggleServer(JSONObject s, boolean target, ToggleSwitch toggle) {
        String name = str(s, "name");
        String plugin = str(s, "plugin");
        toggle.setEnabled(false);
        toggle.setAlpha(0.5f);
        JSONObject body = new JSONObject();
        try {
            body.put("Name", plugin.isEmpty() ? name : plugin);
            body.put("On", target);
        } catch (Exception ignored) {
        }
        String path = plugin.isEmpty()
                ? "/api/library/servers/on" : "/api/library/servers/plugin-on";
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this, path, body.toString(),
                    MagpieApi.WRITE_MS);
            onUi(() -> finishSwitch(toggle, target, r,
                    name + (target ? " 已启用" : " 已停用"), () -> {
                        if (r.json() != null) {
                            applyLibrary(r.json());
                        }
                        renderMcp();
                    }));
        });
    }

    /** 检查连接 / 重连：结果翻成人话挂在卡片上，不甩原始 JSON。 */
    private void checkServer(String name, boolean reconnect) {
        if (checking.contains(name)) {
            return;
        }
        checking.add(name);
        renderMcp();
        bg(() -> {
            MagpieApi.Result r;
            if (reconnect) {
                JSONObject body = new JSONObject();
                try {
                    body.put("Name", name);
                } catch (Exception ignored) {
                }
                r = MagpieApi.post(this, "/api/library/mcp/reconnect",
                        body.toString(), MagpieApi.WRITE_MS);
            } else {
                JSONObject body = new JSONObject();
                try {
                    body.put("Names", new JSONArray().put(name));
                    body.put("Fresh", true);
                } catch (Exception ignored) {
                }
                r = MagpieApi.post(this, "/api/library/mcp/check",
                        body.toString(), MagpieApi.WRITE_MS);
            }
            onUi(() -> {
                checking.remove(name);
                JSONObject o = r.json();
                JSONObject servers = o == null ? null : o.optJSONObject("servers");
                JSONObject h = servers == null ? null : servers.optJSONObject(name);
                if (h != null) {
                    health.put(name, h);
                    String err = str(o, "error");
                    toast(name + "：" + healthText(h)
                            + (err.isEmpty() ? "" : "（重连提示：" + err + "）"));
                } else {
                    toast((reconnect ? "重连" : "检查") + "没完成：" + human(r));
                }
                renderMcp();
            });
        });
    }

    /** ServerHealth → 人话（state/why 口径见核心 mcp_check.go）。 */
    private static String healthText(JSONObject h) {
        String state = str(h, "state");
        int tools = h.optInt("tools", 0);
        if ("ok".equals(state)) {
            return "连接正常 · " + tools + " 个工具";
        }
        if ("auth".equals(state)) {
            List<String> signed = stringList(arr(h, "agentSignIn"));
            if (!signed.isEmpty()) {
                return "需要登录（" + String.join("、", signed)
                        + " 里已登录，其它地方还没）";
            }
            return "需要登录或填密钥" + detailSuffix(h);
        }
        String why = str(h, "why");
        String base;
        switch (why) {
            case "notfound":
                base = "找不到这个命令（没装或不在 PATH 里）";
                break;
            case "start":
                base = "启动失败";
                break;
            case "exited":
                base = "一启动就退出了"
                        + (h.optInt("code", 0) != 0
                        ? "（退出码 " + h.optInt("code") + "）" : "");
                break;
            case "timeout":
                base = "等太久没回应（超时）";
                break;
            case "http":
                base = "服务器返回了错误"
                        + (h.optInt("code", 0) != 0
                        ? "（HTTP " + h.optInt("code") + "）" : "");
                break;
            case "refused":
                base = "连接被拒绝（服务没在跑？）";
                break;
            case "unreachable":
                base = "连不上这个地址（网络或地址不对）";
                break;
            case "protocol":
                base = "对方回的话不是 MCP 协议";
                break;
            case "home":
                base = "在主目录里起不来，在项目目录里可以";
                break;
            case "novar":
                base = "缺环境变量";
                break;
            case "nobrowser":
                base = "工具能列出来，但它要的浏览器这里没有";
                break;
            case "version":
            case "version-direct":
                base = "MCP 版本对不上";
                break;
            default:
                base = "连接有问题";
                break;
        }
        return base + detailSuffix(h);
    }

    private static String detailSuffix(JSONObject h) {
        String d = str(h, "detail").trim();
        if (d.isEmpty()) {
            return "";
        }
        if (d.length() > 120) {
            d = d.substring(0, 120) + "…";
        }
        return "：" + d;
    }

    /** Agent 里发现的、还没收进资料库的服务器：只展示 + 一键收进来。 */
    private void addFoundServers(LinearLayout list) {
        JSONArray found = arr(lib, "foundServers");
        if (found.length() == 0) {
            return;
        }
        TextView head = ui.text("在 Agent 里发现的（" + found.length() + "）",
                15, M3.ON_SURFACE, true);
        head.setLayoutParams(ui.matchWrap(14));
        list.addView(head);
        TextView sub = ui.text("这些是 Agent 自己配置里的，收进资料库后"
                        + "就能在这里统一启停。",
                12, M3.ON_SURFACE_VARIANT, false);
        sub.setLayoutParams(ui.matchWrap(4));
        list.addView(sub);
        for (int i = 0; i < found.length(); i++) {
            JSONObject f = found.optJSONObject(i);
            JSONObject s = f == null ? null : f.optJSONObject("server");
            if (s == null) {
                continue;
            }
            String name = str(s, "name");
            LinearLayout card = ui.card();
            card.setLayoutParams(ui.matchWrap(10));
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout texts = ui.column();
            texts.addView(ui.text(name, 14.5f, M3.ON_SURFACE, true));
            String detail = "stdio".equals(str(s, "transport"))
                    ? commandLine(s) : str(s, "url");
            if (!detail.isEmpty()) {
                TextView d = ui.mono(detail, 11, M3.ON_SURFACE_VARIANT);
                d.setSingleLine(true);
                d.setEllipsize(TextUtils.TruncateAt.END);
                d.setLayoutParams(ui.matchWrap(3));
                texts.addView(d);
            }
            List<String> agents = stringList(arr(s, "agents"));
            if (!agents.isEmpty()) {
                TextView a = ui.text("在 " + agentNames(agents) + " 里",
                        12, M3.ON_SURFACE_VARIANT, false);
                a.setLayoutParams(ui.matchWrap(3));
                texts.addView(a);
            }
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (f.optBoolean("own")) {
                TextView own = ui.text("应用自带", 12,
                        M3.ON_SURFACE_VARIANT, false);
                row.addView(own);
            } else {
                row.addView(smallButton("收进来", true, () -> {
                    JSONObject body = new JSONObject();
                    try {
                        body.put("Name", name);
                    } catch (Exception ignored) {
                    }
                    postLibrary("/api/library/servers/import", body,
                            "已把 " + name + " 收进资料库", null);
                }));
            }
            card.addView(row);
            list.addView(card);
        }
    }

    // ------------------------------------------------------------------
    // 服务器新增 / 编辑
    // ------------------------------------------------------------------

    /**
     * 新增（orig=null）/ 编辑一台服务器。编辑时以服务器原始 JSON 为底
     * 只改已知字段，accounts/oauth/toolDefaults 等未知字段原样保留；
     * env/headers 的已有值不明文展示：只列键名，值留空=不改，
     * 填了=换新值，删掉整行=删这个键。
     */
    private void showServerEditor(JSONObject orig) {
        boolean isNew = orig == null;
        JSONObject s = isNew ? new JSONObject() : orig;
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(8));
        box.addView(ui.text(isNew ? "添加 MCP 服务器" : "编辑 " + str(s, "name"),
                18, M3.ON_SURFACE, true));

        EditText nameIn = field("名字，如 filesystem", false);
        nameIn.setText(str(s, "name"));
        box.addView(fieldRow("名字", nameIn));

        // 传输方式三选一
        final String[] transport = {isNew ? "stdio" : str(s, "transport")};
        if (transport[0].isEmpty()) {
            transport[0] = "stdio";
        }
        LinearLayout tpRow = ui.row();
        tpRow.setLayoutParams(ui.matchWrap(10));
        String[][] tpOptions = {{"stdio", "本地命令"}, {"http", "HTTP"}, {"sse", "SSE"}};
        List<TextView> tpButtons = new ArrayList<>();
        LinearLayout stdioBox = ui.column();
        LinearLayout remoteBox = ui.column();
        for (String[] opt : tpOptions) {
            TextView b = ui.button(opt[1], Ui.BTN_GHOST, 13,
                    M3.ON_SURFACE, 14, 7, 36, 0, 999);
            b.setContentDescription(opt[1]);
            LinearLayout.LayoutParams lp = ui.wrap();
            if (!tpButtons.isEmpty()) {
                lp.leftMargin = ui.dp(8);
            }
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> {
                transport[0] = opt[0];
                styleTransport(tpButtons, tpOptions, transport[0]);
                stdioBox.setVisibility("stdio".equals(transport[0])
                        ? View.VISIBLE : View.GONE);
                remoteBox.setVisibility("stdio".equals(transport[0])
                        ? View.GONE : View.VISIBLE);
            });
            tpButtons.add(b);
            tpRow.addView(b);
        }
        box.addView(tpRow);

        EditText commandIn = field("命令，如 npx", false);
        commandIn.setText(str(s, "command"));
        stdioBox.addView(fieldRow("命令", commandIn));
        EditText argsIn = field("一行一个参数，如\n-y\n@modelcontextprotocol/server-filesystem", true);
        argsIn.setText(String.join("\n", stringList(arr(s, "args"))));
        stdioBox.addView(fieldRow("参数（一行一个）", argsIn));
        EditText envIn = field("一行一个，如 API_KEY=xxxx", true);
        envIn.setText(secretLines(s.optJSONObject("env")));
        stdioBox.addView(fieldRow("环境变量（一行一个 键=值）", envIn));
        box.addView(stdioBox);

        EditText urlIn = field("https://…/mcp", false);
        urlIn.setText(str(s, "url"));
        remoteBox.addView(fieldRow("地址", urlIn));
        EditText headersIn = field("一行一个，如 Authorization=Bearer xxxx", true);
        headersIn.setText(secretLines(s.optJSONObject("headers")));
        remoteBox.addView(fieldRow("请求头（一行一个 键=值）", headersIn));
        box.addView(remoteBox);
        styleTransport(tpButtons, tpOptions, transport[0]);
        stdioBox.setVisibility("stdio".equals(transport[0])
                ? View.VISIBLE : View.GONE);
        remoteBox.setVisibility("stdio".equals(transport[0])
                ? View.GONE : View.VISIBLE);

        if (!isNew && (s.optJSONObject("env") != null
                || s.optJSONObject("headers") != null)) {
            TextView hint = ui.text("已有密钥不显示：值留空=不改，"
                            + "填新值=换掉，删掉整行=删这个键。",
                    11.5f, M3.ON_SURFACE_VARIANT, false);
            hint.setLayoutParams(ui.matchWrap(8));
            box.addView(hint);
        }

        // 分配给哪些 Agent（多选胶囊）
        JSONArray agents = arr(lib, "agents");
        Set<String> picked = new HashSet<>(stringList(arr(s, "agents")));
        if (isNew) {
            // 新服务器默认给全部 Agent，省得加完发现谁都用不了；可逐个关
            for (int i = 0; i < agents.length(); i++) {
                JSONObject a = agents.optJSONObject(i);
                if (a != null) {
                    picked.add(str(a, "id"));
                }
            }
        }
        if (agents.length() > 0) {
            TextView label = ui.text("给哪些 Agent 用", 12.5f,
                    M3.ON_SURFACE_VARIANT, true);
            label.setLayoutParams(ui.matchWrap(12));
            box.addView(label);
            LinearLayout chips = ui.row();
            chips.setLayoutParams(ui.matchWrap(6));
            // 胶囊可能一行放不下：横滚，触摸时不让整页 SwipePager 抢
            android.widget.HorizontalScrollView hsv =
                    new android.widget.HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            hsv.addView(chips);
            hsv.setLayoutParams(ui.matchWrap(2));
            for (int i = 0; i < agents.length(); i++) {
                JSONObject a = agents.optJSONObject(i);
                if (a == null) {
                    continue;
                }
                String id = str(a, "id");
                String label2 = str(a, "name").isEmpty() ? id : str(a, "name");
                TextView chipBtn = ui.button(label2, Ui.BTN_GHOST, 12.5f,
                        M3.ON_SURFACE, 12, 6, 34, 0, 999);
                LinearLayout.LayoutParams lp = ui.wrap();
                if (chips.getChildCount() > 0) {
                    lp.leftMargin = ui.dp(8);
                }
                chipBtn.setLayoutParams(lp);
                stylePick(chipBtn, picked.contains(id));
                chipBtn.setOnClickListener(v -> {
                    if (picked.contains(id)) {
                        picked.remove(id);
                    } else {
                        picked.add(id);
                    }
                    stylePick(chipBtn, picked.contains(id));
                });
                chips.addView(chipBtn);
            }
            box.addView(hsv);
        }

        EditText noteIn = field("备注（可选，自己看的）", false);
        noteIn.setText(str(s, "note"));
        box.addView(fieldRow("备注", noteIn));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton(isNew ? "添加" : "保存", null)
                .create();
        dlg.setOnShowListener(d -> {
            android.widget.Button pos =
                    dlg.getButton(AlertDialog.BUTTON_POSITIVE);
            if (pos != null) {
                // 自己接管保存：校验/接口失败时弹窗不关，填的内容不丢
                pos.setOnClickListener(v -> saveServer(orig, transport[0],
                        nameIn, commandIn, argsIn, envIn, urlIn, headersIn,
                        noteIn, picked, dlg));
            }
        });
        Dlg.showNoJump(this, ui, dlg, 0.94f);
    }

    private void styleTransport(List<TextView> buttons, String[][] options,
                                String current) {
        for (int i = 0; i < buttons.size(); i++) {
            stylePick(buttons.get(i), options[i][0].equals(current));
        }
    }

    /** 选中态主色底白字，未选中浅灰底（照供应商管理页 optionButton）。 */
    private void stylePick(TextView b, boolean selected) {
        if (selected) {
            b.setTextColor(ui.col(M3.ON_PRIMARY));
            ui.clickable(b, ui.round(ui.col(M3.PRIMARY), 999));
        } else {
            b.setTextColor(ui.col(M3.ON_SURFACE));
            ui.clickable(b, ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 999));
        }
    }

    /** 已有 env/headers 只列键名（值是密钥，不进界面），保存时留空保留原值。 */
    private static String secretLines(JSONObject map) {
        if (map == null) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        Iterator<String> keys = map.keys();
        while (keys.hasNext()) {
            lines.add(keys.next() + "=");
        }
        Collections.sort(lines);
        return String.join("\n", lines);
    }

    /**
     * 解析「键=值」多行：值留空且键原来有 → 保留原值；填了 → 新值；
     * 原来的键没出现在文本里 → 删掉。
     */
    private static JSONObject parseSecretLines(String text, JSONObject original) {
        JSONObject out = new JSONObject();
        if (text == null) {
            return out;
        }
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            int eq = line.indexOf('=');
            String key = (eq >= 0 ? line.substring(0, eq) : line).trim();
            String value = eq >= 0 ? line.substring(eq + 1).trim() : "";
            if (key.isEmpty()) {
                continue;
            }
            if (value.isEmpty() && original != null && original.has(key)) {
                value = original.optString(key, "");
            }
            try {
                out.put(key, value);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private void saveServer(JSONObject orig, String transport,
                            EditText nameIn, EditText commandIn, EditText argsIn,
                            EditText envIn, EditText urlIn, EditText headersIn,
                            EditText noteIn, Set<String> picked,
                            AlertDialog dlg) {
        String name = nameIn.getText().toString().trim();
        if (name.isEmpty()) {
            toast("先填个名字");
            return;
        }
        boolean stdio = "stdio".equals(transport);
        String command = commandIn.getText().toString().trim();
        String url = urlIn.getText().toString().trim();
        if (stdio && command.isEmpty()) {
            toast("本地命令要填命令");
            return;
        }
        if (!stdio && !url.startsWith("http://") && !url.startsWith("https://")) {
            toast("地址要以 http:// 或 https:// 开头");
            return;
        }
        JSONObject server;
        try {
            // 编辑以原始 JSON 为底，未知字段（accounts/oauth/toolDefaults…）保留
            server = orig == null ? new JSONObject()
                    : new JSONObject(orig.toString());
        } catch (Exception e) {
            server = new JSONObject();
        }
        // View 层附加字段不是 Server 本体，保存时别带回去
        server.remove("icon");
        server.remove("problems");
        server.remove("signIn");
        server.remove("dead");
        server.remove("past");
        try {
            server.put("name", name);
            server.put("transport", transport);
            if (stdio) {
                server.put("command", command);
                JSONArray args = new JSONArray();
                for (String line : argsIn.getText().toString().split("\n")) {
                    String a = line.trim();
                    if (!a.isEmpty()) {
                        args.put(a);
                    }
                }
                server.put("args", args);
                JSONObject env = parseSecretLines(envIn.getText().toString(),
                        orig == null ? null : orig.optJSONObject("env"));
                if (env.length() > 0) {
                    server.put("env", env);
                } else {
                    server.remove("env");
                }
                server.remove("url");
                server.remove("headers");
            } else {
                server.put("url", url);
                JSONObject headers = parseSecretLines(
                        headersIn.getText().toString(),
                        orig == null ? null : orig.optJSONObject("headers"));
                if (headers.length() > 0) {
                    server.put("headers", headers);
                } else {
                    server.remove("headers");
                }
                server.remove("command");
                server.remove("args");
                server.remove("env");
            }
            JSONArray agents = new JSONArray();
            for (String id : picked) {
                agents.put(id);
            }
            server.put("agents", agents);
            if (!picked.isEmpty()) {
                // 分配了 Agent 就等于启用，停用标记清掉
                server.remove("hidden");
                server.remove("paused");
            }
            String note = noteIn.getText().toString().trim();
            if (note.isEmpty()) {
                server.remove("note");
            } else {
                server.put("note", note);
            }
        } catch (Exception e) {
            toast("表单没拼好：" + e.getMessage());
            return;
        }
        JSONObject body = new JSONObject();
        try {
            body.put("Old", orig == null ? "" : str(orig, "name"));
            body.put("Server", server);
        } catch (Exception ignored) {
        }
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this,
                    "/api/library/servers/save", body.toString(),
                    MagpieApi.WRITE_MS);
            onUi(() -> {
                if (r.ok() && r.json() != null) {
                    applyLibrary(r.json());
                    dlg.dismiss();
                    toast(orig == null ? "已添加 " + name : "已保存 " + name);
                    renderMcp();
                } else {
                    toast("没保存成：" + human(r));
                }
            });
        });
    }

    // ------------------------------------------------------------------
    // 模型选择标签
    // ------------------------------------------------------------------

    private void loadSettings() {
        if (settingsLoading) {
            return;
        }
        settingsLoading = true;
        bg(() -> {
            MagpieApi.Result r = MagpieApi.get(this, "/api/settings",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_SLOW_MS);
            onUi(() -> {
                settingsLoading = false;
                if (r.ok() && r.json() != null) {
                    settings = r.json();
                    settingsError = null;
                } else {
                    settingsError = human(r);
                }
                renderModels();
            });
        });
    }

    private void renderModels() {
        if (pageList[1] == null) {
            return;
        }
        LinearLayout list = pageList[1];
        list.removeAllViews();
        pipeTestButtons.clear();
        pipeResultBoxes.clear();
        allPipeTestBtn = null;
        if (settings == null) {
            LinearLayout card = ui.card();
            card.setLayoutParams(ui.matchWrap(10));
            if (settingsError != null) {
                card.addView(ui.text("读不到模型设置：" + settingsError,
                        13, M3.ERROR, false));
                TextView retry = smallButton("重试", true, this::loadSettings);
                retry.setLayoutParams(ui.matchWrap(10));
                card.addView(retry);
            } else {
                card.addView(ui.text("正在读模型设置…",
                        13, M3.ON_SURFACE_VARIANT, false));
            }
            list.addView(card);
            return;
        }
        if (settingsError != null) {
            TextView e = ui.text("刚才刷新失败：" + settingsError
                            + "（下面是上次读到的）",
                    12, M3.ERROR, false);
            e.setLayoutParams(ui.matchWrap(8));
            list.addView(e);
        }
        list.addView(defaultModelsCard());
        list.addView(searchSettingsCard());
    }

    /**
     * 工具默认模型：前五行进「工具用的模型」卡，联网搜索一行进
     * 「联网搜索设置」卡（跟核心网页版的分组一致）。
     */
    private static final String[][] MODEL_KINDS = {
            // 设置键，行名，候选列表键，自动挑中键，失效提示键，
            // 推理档位设置键，档位候选键，当前档位键（没有档位的留空），
            // 快速检测 kind（核心 pipelines/check；视频/看图核心没有，留空），
            // 对应 MCP 工具地址路径（核心网关路由；没有的留空）
            {"vision", "看图模型", "visionModels", "visionAuto", "visionMissing",
                    "visionEffort", "visionEfforts", "visionEffortNow", "",
                    "/mcp/magpie/vision"},
            {"videoGen", "生视频模型", "videoGenModels", "videoGenAuto", "videoGenMissing", "", "", "", "", ""},
            {"imageGen", "生图模型", "imageGenModels", "imageGenAuto", "imageGenMissing", "", "", "", "image",
                    "/mcp/magpie/image"},
            {"speechToText", "语音转文字", "speechToTextModels", "speechToTextAuto", "speechToTextMissing", "", "", "", "transcription", ""},
            {"textToSpeech", "文字转语音", "textToSpeechModels", "textToSpeechAuto", "textToSpeechMissing", "", "", "", "speech", ""},
            {"searcher", "联网搜索", "searchChoices", "searchAuto", "",
                    "searcherEffort", "searchEfforts", "searchEffortNow", "search",
                    "/mcp/magpie/web-search"},
    };

    /** 测试结果颜色：通过淡绿、未通过淡红。 */
    private static final int PASS_GREEN = 0xFF4E9A6F;
    private static final int FAIL_RED = 0xFFD96C6C;

    /** 核心快速检测的四项（pipecheck.js 的 pipes），「全部测试」并行跑。 */
    private static final String[] PIPE_KINDS = {
            "image", "transcription", "speech", "search"};

    private View defaultModelsCard() {
        LinearLayout card = ui.card();
        card.setLayoutParams(ui.matchWrap(10));
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        View title = ui.cardTitle(R.drawable.ic_bot, "工具用的模型",
                "MCP 工具干活时用哪个模型\n自动=核心自己挑");
        head.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        boolean allBusy = true;
        for (String k : PIPE_KINDS) {
            if (!pipeTesting.contains(k)) {
                allBusy = false;
                break;
            }
        }
        TextView all = smallButton("全部测试", false, () -> {
            for (String k : PIPE_KINDS) {
                runPipeCheck(k);
            }
        });
        if (allBusy) {
            all.setEnabled(false);
            all.setAlpha(0.4f);
        }
        allPipeTestBtn = all;
        head.addView(all);
        card.addView(head);
        // 联网搜索不在这张卡里（在下面「联网搜索设置」卡）。
        // 前五行分三类：看图 / 生视频+生图 / 语音转文字+文字转语音。
        // 三块分组底色统一用页面底色，不再彩色区分（用户 2026-12-30）。
        int[][] groups = {{0}, {1, 2}, {3, 4}};
        for (int g = 0; g < groups.length; g++) {
            LinearLayout box = ui.column();
            box.setBackground(ui.round(ui.pageBg(), 16));
            box.setPadding(ui.dp(14), ui.dp(2), ui.dp(14), ui.dp(2));
            LinearLayout.LayoutParams blp = ui.matchWrap(12);
            box.setLayoutParams(blp);
            for (int j = 0; j < groups[g].length; j++) {
                if (j > 0) {
                    box.addView(ui.thinDivider());
                }
                // 分组块是页面底色，里面的地址框用大卡片色（白）
                box.addView(modelKindRow(MODEL_KINDS[groups[g][j]],
                        ui.cardFill()));
            }
            card.addView(box);
        }
        return card;
    }

    /**
     * MCP 地址栏：输入框样式底栏，复制图标在框内右端。
     * fill 由调用方定：分组块（页面底色）里用大卡片色，
     * 白卡上（联网搜索 / MCP 路由）用页面底色。
     */
    private View addrBar(String addr, String label, String toast,
                         int fill) {
        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(ui.roundStroke(fill, 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        bar.setPadding(ui.dp(12), ui.dp(3), ui.dp(6), ui.dp(3));
        bar.setLayoutParams(ui.matchWrap(6));
        TextView a = ui.mono(addr, 11, M3.ON_SURFACE_VARIANT);
        a.setSingleLine(true);
        a.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        bar.addView(a, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        android.widget.ImageView copy = new android.widget.ImageView(this);
        copy.setImageResource(R.drawable.ic_copy);
        copy.setColorFilter(ui.col(M3.ON_SURFACE_VARIANT));
        copy.setPadding(ui.dp(6), ui.dp(4), ui.dp(6), ui.dp(4));
        copy.setContentDescription("复制");
        copy.setOnClickListener(v -> copyText(label, addr, toast));
        bar.addView(copy, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)));
        return bar;
    }

    private View modelKindRow(String[] kind, int addrFill) {
        LinearLayout box = ui.column();
        box.setPadding(0, ui.dp(10), 0, ui.dp(10));
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = ui.column();
        texts.addView(ui.text(kind[1], 13.5f, M3.ON_SURFACE, true));
        TextView cur = ui.text(currentModelText(kind), 12,
                M3.ON_SURFACE_VARIANT, false);
        cur.setLayoutParams(ui.matchWrap(2));
        texts.addView(cur);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // 测试：核心快速检测（pipelines/check），视频/看图没有，不带按钮。
        // 没配模型也让点，核心会回 unset 说明（跟网页版一致）。
        if (!kind[8].isEmpty()) {
            boolean busy = pipeTesting.contains(kind[8]);
            TextView test = ui.text(busy ? "…" : "▶", 14,
                    M3.ON_SURFACE_VARIANT, false);
            test.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
            test.setContentDescription("测试");
            test.setOnClickListener(v -> runPipeCheck(kind[8]));
            if (busy) {
                test.setEnabled(false);
                test.setAlpha(0.4f);
            }
            row.addView(test);
            pipeTestButtons.computeIfAbsent(kind[8],
                    k -> new ArrayList<>()).add(test);
        }
        TextView pick = smallButton("选择", false,
                () -> showModelPicker(kind));
        LinearLayout.LayoutParams plp = ui.wrap();
        plp.leftMargin = ui.dp(6);
        row.addView(pick, plp);
        box.addView(row);
        if (!kind[8].isEmpty()) {
            LinearLayout rbox = pipeResultView(kind[8]);
            box.addView(rbox);
            pipeResultBoxes.computeIfAbsent(kind[8],
                    k -> new ArrayList<>()).add(rbox);
        }
        // 推理档位（看图/联网搜索有，核心给候选才显示）
        if (!kind[5].isEmpty()) {
            List<String> efforts = stringList(arr(settings, kind[6]));
            if (!efforts.isEmpty()) {
                LinearLayout erow = ui.row();
                erow.setGravity(Gravity.CENTER_VERTICAL);
                erow.setLayoutParams(ui.matchWrap(8));
                TextView label = ui.text("推理档位", 12,
                        M3.ON_SURFACE_VARIANT, false);
                erow.addView(label, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                String now = str(settings, kind[7]);
                TextView btn = smallButton(now.isEmpty() ? "自动" : now,
                        false, () -> showEffortPicker(kind, efforts));
                erow.addView(btn);
                box.addView(erow);
            }
        }
        // 对应 MCP 工具地址，排在推理档位下面
        if (!kind[9].isEmpty()) {
            String addr = "http://" + Prefs.browserHost(this) + ":"
                    + GatewayService.gatewayPort(this) + kind[9];
            box.addView(addrBar(addr, "mcp-tool", "已复制 MCP 工具地址",
                    addrFill));
        }
        return box;
    }

    /**
     * 快速检测：POST /api/pipelines/check {kind}，跟核心网页版
     * 设置›模型「快速检测」（pipecheck.js）同一条路——真调用一次：
     * 生图画一个点、转写送一秒静音、合成说一个词、搜索真搜一次。
     * 返回 {ok, model, ms, status, error, unset, searches:[...]}。
     * 生图真测可能几十秒，读超时给足 3 分钟，别假报超时。
     */
    private void runPipeCheck(String pipeKind) {
        if (pipeKind == null || pipeKind.isEmpty()
                || pipeTesting.contains(pipeKind)) {
            return;
        }
        pipeTesting.add(pipeKind);
        // 原地更新：按钮变「…」、结果区变灰「测试中…」，行数/卡片高度不变，不重建整页
        applyPipe(pipeKind);
        JSONObject body = new JSONObject();
        try {
            body.put("kind", pipeKind);
        } catch (Exception ignored) {
        }
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this,
                    "/api/pipelines/check", body.toString(), 180000);
            onUi(() -> {
                pipeTesting.remove(pipeKind);
                if (r.ok() && r.json() != null) {
                    pipeResults.put(pipeKind, r.json());
                } else {
                    // 传输层就没跑成：照 pipeSaid 的失败口径显示
                    JSONObject fail = new JSONObject();
                    try {
                        fail.put("error", human(r));
                    } catch (Exception ignored) {
                    }
                    pipeResults.put(pipeKind, fail);
                }
                // 原地把「测试中…」换成结果，不重建整页（避免收起再展开的抖动）
                applyPipe(pipeKind);
            });
        });
    }

    /** 一行的快速检测结果（搜索逐个 API 一行，失败行标红）。 */
    private LinearLayout pipeResultView(String pipeKind) {
        LinearLayout box = ui.column();
        fillPipeResult(box, pipeKind);
        return box;
    }

    /**
     * 测试进行中/结束后只原地更新按钮与这一行的结果区，不重建整页：
     * 测试中把原结果行改成灰色「测试中…」（行数保持不变，卡片不收缩），
     * 结束后换成通过/未通过（同一行）。
     */
    private void applyPipe(String pipeKind) {
        List<TextView> btns = pipeTestButtons.get(pipeKind);
        if (btns != null) {
            boolean busy = pipeTesting.contains(pipeKind);
            for (TextView b : btns) {
                b.setText(busy ? "…" : "▶");
                b.setEnabled(!busy);
                b.setAlpha(busy ? 0.4f : 1f);
            }
        }
        List<LinearLayout> boxes = pipeResultBoxes.get(pipeKind);
        if (boxes != null) {
            for (LinearLayout box : boxes) {
                fillPipeResult(box, pipeKind);
            }
        }
        boolean allBusy = true;
        for (String k : PIPE_KINDS) {
            if (!pipeTesting.contains(k)) {
                allBusy = false;
                break;
            }
        }
        if (allPipeTestBtn != null) {
            allPipeTestBtn.setEnabled(!allBusy);
            allPipeTestBtn.setAlpha(allBusy ? 0.4f : 1f);
        }
    }

    /** 按当前 pipeTesting / pipeResults 填结果区内容（测试中占住原来的行数）。 */
    private void fillPipeResult(LinearLayout box, String pipeKind) {
        box.removeAllViews();
        if (pipeTesting.contains(pipeKind)) {
            int gray = ui.col(M3.ON_SURFACE_VARIANT);
            JSONObject old = pipeResults.get(pipeKind);
            JSONArray searches = old == null ? new JSONArray()
                    : arr(old, "searches");
            if (searches.length() > 0) {
                for (int i = 0; i < searches.length(); i++) {
                    JSONObject part = searches.optJSONObject(i);
                    if (part == null) {
                        continue;
                    }
                    TextView t = ui.textColor(
                            part.optString("name", "") + " · 测试中…",
                            12, gray, false);
                    t.setLayoutParams(ui.matchWrap(4));
                    box.addView(t);
                }
            } else {
                TextView t = ui.textColor("测试中…", 12, gray, false);
                t.setLayoutParams(ui.matchWrap(6));
                box.addView(t);
            }
            return;
        }
        JSONObject c = pipeResults.get(pipeKind);
        if (c == null) {
            return;
        }
        JSONArray searches = arr(c, "searches");
        if (searches.length() > 0) {
            for (int i = 0; i < searches.length(); i++) {
                JSONObject part = searches.optJSONObject(i);
                if (part == null) {
                    continue;
                }
                TextView t = ui.textColor(pipePartSaid(part), 12,
                        part.optBoolean("ok") ? PASS_GREEN : FAIL_RED, false);
                t.setLayoutParams(ui.matchWrap(4));
                box.addView(t);
            }
            return;
        }
        String[] said = pipeSaid(c);
        if (!said[0].isEmpty()) {
            TextView t = ui.textColor(said[0], 12,
                    "1".equals(said[1]) ? FAIL_RED : PASS_GREEN, false);
            t.setLayoutParams(ui.matchWrap(6));
            box.addView(t);
        }
    }

    /**
     * 测试结果只说通没通：成功「通过 · 耗时」，失败「未通过」标红，
     * 不显示模型名和错误细节。返回 {文案, "1"=失败标红}。
     */
    static String[] pipeSaid(JSONObject c) {
        if (c == null) {
            return new String[]{"", "0"};
        }
        if (c.optBoolean("ok")) {
            return new String[]{"通过 · " + ledTook(c.optLong("ms")), "0"};
        }
        return new String[]{"未通过", "1"};
    }

    /** 每个搜索 API 一行「名字 · 通过 · 耗时」/「名字 · 未通过」。 */
    static String pipePartSaid(JSONObject part) {
        return part.optString("name", "") + " · "
                + (part.optBoolean("ok")
                        ? "通过 · " + ledTook(part.optLong("ms"))
                        : "未通过");
    }

    /** 耗时格式照核心 app.js 的 n()：<1 秒给毫秒，<10 秒一位小数。 */
    static String ledTook(long ms) {
        long v = Math.max(0, ms);
        if (v < 1000) {
            return v + " 毫秒";
        }
        if (v < 10000) {
            return String.format(Locale.US, "%.1f 秒", v / 1000.0);
        }
        return Math.round(v / 1000.0) + " 秒";
    }

    /** 推理档位选择：自动（空）+ 核心给的候选，整份回写保存。 */
    private void showEffortPicker(String[] kind, List<String> efforts) {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(8));
        box.addView(ui.text(kind[1] + "推理档位", 18, M3.ON_SURFACE, true));
        String current = str(settings, kind[5]);
        String now = str(settings, kind[7]);
        AlertDialog[] holder = new AlertDialog[1];
        box.addView(pickerRow("自动",
                now.isEmpty() ? "核心自己定" : "现在用 " + now,
                current.isEmpty(),
                () -> saveSettingKey(kind[5], "", holder[0],
                        kind[1] + "推理档位已设为自动", null, false)));
        for (String e : efforts) {
            box.addView(pickerRow(e, "", e.equals(current),
                    () -> saveSettingKey(kind[5], e, holder[0],
                            kind[1] + "推理档位已设为 " + e, null, false)));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        holder[0] = new AlertDialog.Builder(this)
                .setView(scroll)
                .setNegativeButton("取消", null)
                .create();
        Dlg.showNoJump(this, ui, holder[0], 0.94f);
    }

    private String currentModelText(String[] kind) {
        String value = str(settings, kind[0]);
        if ("off".equals(value)) {
            return "searcher".equals(kind[0]) ? "已关闭（只用搜索 API）" : "已关闭";
        }
        if (value.isEmpty()) {
            String auto = str(settings, kind[3]);
            String autoName = modelDisplayName(kind, auto);
            return auto.isEmpty()
                    ? "自动（核心还没挑到可用的）"
                    : "自动（核心挑了 " + autoName + "）";
        }
        String name = modelDisplayName(kind, value);
        String missing = kind[4].isEmpty() ? "" : str(settings, kind[4]);
        if (!missing.isEmpty()) {
            return name + "（不在候选里了，可能已失效，核心会用自动的顶上）";
        }
        return name;
    }

    /** 候选列表里 id → 显示名（名字 · 供应商）；找不到就原样给 id，不编。 */
    private String modelDisplayName(String[] kind, String id) {
        if (id == null || id.isEmpty()) {
            return "";
        }
        if ("searcher".equals(kind[0])) {
            JSONArray choices = arr(settings, "searchChoices");
            for (int i = 0; i < choices.length(); i++) {
                JSONObject c = choices.optJSONObject(i);
                if (c == null) {
                    continue;
                }
                if (id.equals(str(c, "id"))) {
                    String small = str(c, "smallName");
                    return str(c, "name") + (small.isEmpty()
                            ? "" : "（" + small + "）");
                }
                JSONArray models = arr(c, "models");
                for (int j = 0; j < models.length(); j++) {
                    JSONObject m = models.optJSONObject(j);
                    if (m != null && id.equals(str(m, "id"))) {
                        return str(m, "name") + " · " + str(c, "name");
                    }
                }
            }
            return id;
        }
        JSONArray models = arr(settings, kind[2]);
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m != null && id.equals(str(m, "id"))) {
                String pname = str(m, "providerName");
                return str(m, "name") + (pname.isEmpty() ? "" : " · " + pname);
            }
        }
        return id;
    }

    /** 选默认模型：自动 / 关闭 / 候选列表（可搜索，渲染限量）。 */
    private void showModelPicker(String[] kind) {
        String current = str(settings, kind[0]);
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(8));
        box.addView(ui.text("选择" + kind[1], 18, M3.ON_SURFACE, true));
        EditText search = field("搜索模型名或 id", false);
        search.setLayoutParams(ui.matchWrap(12));
        box.addView(search);
        LinearLayout options = ui.column();
        options.setLayoutParams(ui.matchWrap(8));
        box.addView(options);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(scroll)
                .setNegativeButton("取消", null)
                .create();
        Runnable rebuild = () -> buildPickerOptions(kind, current,
                search.getText().toString().trim().toLowerCase(Locale.US),
                options, dlg);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                rebuild.run();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        rebuild.run();
        Dlg.showNoJump(this, ui, dlg, 0.94f);
    }

    private void buildPickerOptions(String[] kind, String current, String query,
                                    LinearLayout options, AlertDialog dlg) {
        options.removeAllViews();
        // 自动 / 关闭永远在最上面（搜索时也留着，免得搜不到又想改回自动）
        String auto = str(settings, kind[3]);
        options.addView(pickerRow("自动",
                auto.isEmpty() ? "核心自己挑（还没挑到）"
                        : "核心挑了 " + modelDisplayName(kind, auto),
                current.isEmpty(),
                () -> saveSetting(kind, "", dlg)));
        options.addView(pickerRow(
                "searcher".equals(kind[0]) ? "只用搜索 API" : "关闭",
                "searcher".equals(kind[0])
                        ? "不让供应商模型联网搜索" : "这个能力不用了",
                "off".equals(current),
                () -> saveSetting(kind, "off", dlg)));

        List<String[]> candidates = new ArrayList<>(); // id, 显示名, 副行
        if ("searcher".equals(kind[0])) {
            JSONArray choices = arr(settings, "searchChoices");
            for (int i = 0; i < choices.length(); i++) {
                JSONObject c = choices.optJSONObject(i);
                if (c == null) {
                    continue;
                }
                String small = str(c, "smallName");
                candidates.add(new String[]{str(c, "id"), str(c, "name"),
                        small.isEmpty() ? "供应商自带搜索"
                                : "小模型：" + small});
                JSONArray models = arr(c, "models");
                for (int j = 0; j < models.length(); j++) {
                    JSONObject m = models.optJSONObject(j);
                    if (m != null) {
                        candidates.add(new String[]{str(m, "id"),
                                str(m, "name"), str(c, "name")});
                    }
                }
            }
        } else {
            JSONArray models = arr(settings, kind[2]);
            for (int i = 0; i < models.length(); i++) {
                JSONObject m = models.optJSONObject(i);
                if (m != null) {
                    candidates.add(new String[]{str(m, "id"), str(m, "name"),
                            str(m, "providerName")});
                }
            }
        }
        int shown = 0;
        int matched = 0;
        for (String[] c : candidates) {
            if (!query.isEmpty()
                    && !c[0].toLowerCase(Locale.US).contains(query)
                    && !c[1].toLowerCase(Locale.US).contains(query)
                    && !c[2].toLowerCase(Locale.US).contains(query)) {
                continue;
            }
            matched++;
            if (shown >= 300) {
                continue; // 渲染限量，剩下的靠搜索缩小
            }
            shown++;
            final String id = c[0];
            options.addView(pickerRow(c[1],
                    (c[2].isEmpty() ? "" : c[2] + " · ") + id,
                    id.equals(current),
                    () -> saveSetting(kind, id, dlg)));
        }
        if (matched == 0) {
            TextView none = ui.text(candidates.isEmpty()
                            ? "核心没给出候选（没有能干这个活的模型）"
                            : "没有匹配的模型",
                    12.5f, M3.ON_SURFACE_VARIANT, false);
            none.setLayoutParams(ui.matchWrap(10));
            options.addView(none);
        } else if (matched > shown) {
            TextView more = ui.text("还有 " + (matched - shown)
                            + " 个没显示，输入关键词缩小范围",
                    12, M3.ON_SURFACE_VARIANT, false);
            more.setLayoutParams(ui.matchWrap(10));
            options.addView(more);
        }
    }

    private View pickerRow(String title, String sub, boolean selected,
                           Runnable onPick) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(10), ui.dp(9), ui.dp(10), ui.dp(9));
        row.setLayoutParams(ui.matchWrap(4));
        if (selected) {
            row.setBackground(ui.round(
                    ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12));
        }
        LinearLayout texts = ui.column();
        TextView t = ui.text(title, 13.5f, M3.ON_SURFACE, selected);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = ui.mono(sub, 11, M3.ON_SURFACE_VARIANT);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setLayoutParams(ui.matchWrap(2));
            texts.addView(s);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (selected) {
            row.addView(ui.text("✓", 16, M3.PRIMARY, true));
        }
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> onPick.run());
        return row;
    }

    /**
     * 改一个默认模型：先重新 GET /api/settings 拿最新整份，按网页
     * prefsKeep 的键清单复制、只改目标键再整份 POST。绝不能只发
     * {imageGen:…}，核心会把 theme 等没发的键冲成零值。
     */
    private void saveSetting(String[] kind, String value, AlertDialog dlg) {
        saveSettingKey(kind[0], value, dlg, kind[1] + "已设为 "
                + (value.isEmpty() ? "自动"
                : "off".equals(value) ? "关闭"
                : modelDisplayName(kind, value)), null, false);
    }

    /** 整份回写改一个设置键；toggle 非空时成功才翻面、失败回滚。 */
    private void saveSettingKey(String key, String value, AlertDialog dlg,
                                String okMsg, ToggleSwitch toggle,
                                boolean target) {
        if (toggle != null) {
            toggle.setEnabled(false);
            toggle.setAlpha(0.5f);
        }
        bg(() -> {
            MagpieApi.Result fresh = MagpieApi.get(this, "/api/settings",
                    MagpieApi.CONNECT_MS, MagpieApi.READ_SLOW_MS);
            if (!fresh.ok() || fresh.json() == null) {
                onUi(() -> {
                    if (toggle != null) {
                        toggle.setEnabled(true);
                        toggle.setAlpha(1f);
                        toggle.setChecked(!target);
                    }
                    toast("没改成：读不到当前设置（" + human(fresh)
                            + "），为免冲掉其它设置先不动");
                });
                return;
            }
            JSONObject body = prefsKeep(fresh.json());
            try {
                body.put(key, value);
                // 网页 savePrefs 每次都带时区，核心靠它解释定时类设置
                body.put("clockZone", TimeZone.getDefault().getID());
            } catch (Exception ignored) {
            }
            MagpieApi.Result r = MagpieApi.post(this, "/api/settings",
                    body.toString(), MagpieApi.WRITE_MS);
            onUi(() -> {
                if (toggle != null) {
                    toggle.setEnabled(true);
                    toggle.setAlpha(1f);
                }
                if (r.ok() && r.json() != null) {
                    settings = r.json();
                    settingsError = null;
                    if (dlg != null) {
                        dlg.dismiss();
                    }
                    if (toggle != null) {
                        toggle.setChecked(target);
                    }
                    toast(okMsg);
                    renderModels();
                } else {
                    if (toggle != null) {
                        toggle.setChecked(!target);
                    }
                    toast("没改成：" + human(r));
                }
            });
        });
    }

    // ---- 联网搜索设置（搜索模型选择+测试、优先顺序、搜索 API） ----

    private View searchSettingsCard() {
        LinearLayout card = ui.card();
        card.setLayoutParams(ui.matchWrap(10));
        card.addView(ui.cardTitle(R.drawable.ic_file_search, "联网搜索设置",
                "搜索模型、优先顺序和搜索 API 都在这张卡里"));
        // 搜索模型选择行（自动/关闭/候选+推理档位）+ 快速检测，
        // 结果逐个搜索 API 一行显示（pipeResultView）
        // 联网搜索地址框在白卡上，底色用页面底色
        card.addView(modelKindRow(MODEL_KINDS[MODEL_KINDS.length - 1],
                ui.pageBg()));
        card.addView(ui.thinDivider());
        // 优先顺序 searchFirst：""=供应商模型先搜，"api"=搜索 API 先查
        String first = str(settings, "searchFirst");
        card.addView(switchRow("搜索 API 优先",
                "api".equals(first)
                        ? "先用下面的搜索 API 查，供应商模型兜底"
                        : "关着：先让供应商模型搜，搜不了再用搜索 API",
                "api".equals(first),
                (target, toggle) -> saveSettingKey("searchFirst",
                        target ? "api" : "", null,
                        target ? "已设为搜索 API 优先" : "已设为供应商模型优先",
                        toggle, target)));
        JSONArray apis = arr(settings, "searchAPIs");
        if (apis.length() == 0) {
            TextView none = ui.text("还没添加搜索 API。添加后，搜不了网的"
                            + "模型也能联网查资料。",
                    12.5f, M3.ON_SURFACE_VARIANT, false);
            none.setLayoutParams(ui.matchWrap(10));
            card.addView(none);
        }
        for (int i = 0; i < apis.length(); i++) {
            JSONObject a = apis.optJSONObject(i);
            if (a == null) {
                continue;
            }
            card.addView(ui.thinDivider());
            card.addView(searchApiRow(a));
        }
        TextView add = smallButton("＋ 添加搜索 API", true,
                this::showAddSearchApi);
        add.setLayoutParams(ui.matchWrap(12));
        card.addView(add);
        TextView note = ui.text("每个 API 的多 key 轮换、配额、混合搜索、"
                        + "排序在网页版设置里；这里管添加、启停和删除。",
                11, M3.ON_SURFACE_VARIANT, false);
        note.setLayoutParams(ui.matchWrap(8));
        card.addView(note);
        return card;
    }

    private View searchApiRow(JSONObject a) {
        String vendor = str(a, "vendor");
        String name = str(a, "name").isEmpty() ? vendor : str(a, "name");
        boolean off = a.optBoolean("off");
        LinearLayout box = ui.column();
        box.setPadding(0, ui.dp(10), 0, ui.dp(10));
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = ui.column();
        texts.addView(ui.text(name, 13.5f, M3.ON_SURFACE, true));
        int keys = a.optInt("keys");
        String masked = str(a, "key");
        StringBuilder sub = new StringBuilder();
        if (a.optBoolean("gone")) {
            sub.append("插件没开，暂时用不了");
        } else if (!a.optBoolean("ready")) {
            sub.append("还没填 key，用不了");
        } else {
            sub.append(keys > 1 ? keys + " 个 key" : "1 个 key");
            if (!masked.isEmpty()) {
                sub.append(" · ").append(masked);
            }
        }
        if (!str(a, "url").isEmpty()) {
            sub.append(" · ").append(str(a, "url"));
        }
        TextView s = ui.text(sub.toString(), 11.5f,
                M3.ON_SURFACE_VARIANT, false);
        s.setLayoutParams(ui.matchWrap(2));
        texts.addView(s);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ToggleSwitch toggle = new ToggleSwitch(this, ui, !off);
        toggle.setContentDescription(name + "开关");
        toggle.setLayoutParams(new LinearLayout.LayoutParams(
                ui.dp(60), ui.dp(40)));
        toggle.setToggleInterceptor(target -> {
            JSONObject body = new JSONObject();
            try {
                body.put("Vendor", vendor);
                body.put("On", target);
            } catch (Exception ignored) {
            }
            postSearchApi(body, toggle, target,
                    name + (target ? " 已启用" : " 已停用"));
            return true;
        });
        row.addView(toggle);
        box.addView(row);
        LinearLayout actions = ui.row();
        actions.setLayoutParams(ui.matchWrap(8));
        actions.addView(smallButton("换 key", false,
                () -> showSearchKeyEditor(a)));
        TextView del = smallButton("删除", false, () -> confirm(
                "删除 " + name + "？",
                "删掉后这个搜索 API 的 key 一并移除，不能恢复。",
                "删除", () -> {
                    JSONObject body = new JSONObject();
                    try {
                        body.put("Vendor", vendor);
                        body.put("Remove", true);
                    } catch (Exception ignored) {
                    }
                    postSearchApi(body, null, false, name + " 已删除");
                }));
        LinearLayout.LayoutParams dlp = ui.wrap();
        dlp.leftMargin = ui.dp(6);
        actions.addView(del, dlp);
        box.addView(actions);
        return box;
    }

    /** 搜索 API 变更统一走法：POST search-api，返回整份 settings。 */
    private void postSearchApi(JSONObject body, ToggleSwitch toggle,
                               boolean target, String okMsg) {
        if (toggle != null) {
            toggle.setEnabled(false);
            toggle.setAlpha(0.5f);
        }
        bg(() -> {
            MagpieApi.Result r = MagpieApi.post(this,
                    "/api/settings/search-api", body.toString(),
                    MagpieApi.WRITE_MS);
            onUi(() -> {
                if (toggle != null) {
                    toggle.setEnabled(true);
                    toggle.setAlpha(1f);
                }
                if (r.ok() && r.json() != null) {
                    settings = r.json();
                    settingsError = null;
                    if (toggle != null) {
                        toggle.setChecked(target);
                    }
                    toast(okMsg);
                    renderModels();
                } else {
                    if (toggle != null) {
                        toggle.setChecked(!target);
                    }
                    toast("没改成：" + human(r));
                }
            });
        });
    }

    /** 添加搜索 API：先选 vendor，再填 key（密码框，不回显）。 */
    private void showAddSearchApi() {
        JSONArray vendors = arr(settings, "searchVendors");
        if (vendors.length() == 0) {
            toast("核心没给出可添加的搜索 API");
            return;
        }
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(8));
        box.addView(ui.text("添加搜索 API", 18, M3.ON_SURFACE, true));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(scroll)
                .setNegativeButton("取消", null)
                .create();
        for (int i = 0; i < vendors.length(); i++) {
            JSONObject v = vendors.optJSONObject(i);
            if (v == null) {
                continue;
            }
            String sub = v.optBoolean("needURL") ? "自己部署的，要填地址"
                    : v.optBoolean("keyOptional") ? "可以不填 key"
                    : "填它家的 API key";
            JSONObject auth = v.optJSONObject("auth");
            if (auth != null) {
                sub = "用 " + str(auth, "name") + " 的登录"
                        + (auth.optBoolean("signedIn") ? "" : "（还没登录）");
            }
            box.addView(pickerRow(str(v, "name"), sub, false, () -> {
                dlg.dismiss();
                showSearchKeyEditor(v);
            }));
        }
        Dlg.showNoJump(this, ui, dlg, 0.94f);
    }

    /**
     * 填/换搜索 API 的 key。入参可以是 vendor 对象（添加）或已添加的
     * API 对象（换 key，两者都有 vendor/name；needURL 只在 vendor 上）。
     * 已有 key 不回显，留空保存=不改（换 key 时）或无 key 添加
     * （keyOptional 的 vendor）。
     */
    private void showSearchKeyEditor(JSONObject v) {
        String vendor = str(v, "vendor").isEmpty()
                ? str(v, "id") : str(v, "vendor");
        String name = str(v, "name").isEmpty() ? vendor : str(v, "name");
        boolean needUrl = v.optBoolean("needURL");
        boolean keyOptional = v.optBoolean("keyOptional");
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(8));
        box.addView(ui.text(name, 18, M3.ON_SURFACE, true));
        EditText key = field(keyOptional
                ? "API key（可不填）" : "API key", false);
        key.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(fieldRow("API key（不显示已保存的）", key));
        EditText url = null;
        if (needUrl) {
            url = field("如 http://127.0.0.1:8888", false);
            String cur = str(v, "url");
            if (!cur.isEmpty()) {
                url.setText(cur);
            }
            box.addView(fieldRow("服务地址", url));
        }
        String keysUrl = str(v, "keysURL");
        if (!keysUrl.isEmpty()) {
            TextView hint = ui.text("去哪拿 key：" + keysUrl, 11.5f,
                    M3.ON_SURFACE_VARIANT, false);
            hint.setLayoutParams(ui.matchWrap(10));
            box.addView(hint);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        final EditText urlField = url;
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String k = key.getText().toString().trim();
                    if (k.isEmpty() && !keyOptional
                            && str(v, "key").isEmpty()) {
                        toast("先填 API key");
                        return;
                    }
                    JSONObject body = new JSONObject();
                    try {
                        body.put("Vendor", vendor);
                        body.put("Key", k);
                        if (urlField != null) {
                            body.put("URL",
                                    urlField.getText().toString().trim());
                        }
                    } catch (Exception ignored) {
                    }
                    postSearchApi(body, null, false, name + " 已保存");
                })
                .create();
        Dlg.showNoJump(this, ui, dlg, 0.94f);
    }

    // ------------------------------------------------------------------
    // prefsKeep：网页 savePrefs 整份回写的键清单（app.js prefsKeep 逐键对齐）
    // ------------------------------------------------------------------

    /**
     * POST /api/settings 不是局部更新：网页每次把 prefsKeep 的全部键
     * 整份发回去再覆盖改动键。安卓照做：从 GET 到的最新 settings 里
     * 逐键复制（缺失的键用网页同款默认值），只改目标键。少发一个键，
     * 那个设置就被冲成零值（theme/lang 这类 raw 键缺失时网页发的是
     * undefined，JSON 里等于不发，这里同样省略）。
     *
     * <p>表里每行：键名、复制方式、默认值。方式对应 app.js 的写法：
     * raw=s.x，str=s.x||默认，bool=!!s.x，obj=s.x||{}，arr=s.x||[]，
     * null=s.x||null 或 ??null，num=s.x||数字，warm=warmTimes(ats, at)。
     */
    private static final String[][] PREFS_KEEP = {
            {"theme", "raw", ""},
            {"accent", "str", ""},
            {"colorblind", "bool", ""},
            {"reduceMotion", "bool", ""},
            {"noBird", "bool", ""},
            {"lang", "raw", ""},
            {"tray", "raw", ""},
            {"dock", "bool", ""},
            {"dockWindow", "bool", ""},
            {"dockNever", "bool", ""},
            {"lightweight", "raw", ""},
            {"keepAwake", "bool", ""},
            {"keepAwakeDisplay", "bool", ""},
            {"noWSLAgents", "bool", ""},
            {"quitNoAsk", "bool", ""},
            {"restoreOnQuit", "bool", ""},
            {"proxy", "str", ""},
            {"pluginProxy", "str", ""},
            {"updateProxy", "str", ""},
            {"updateSource", "str", ""},
            {"sessionTerminal", "str", ""},
            {"uiFont", "null", ""},
            {"codeFont", "null", ""},
            {"fallbackFont", "str", ""},
            {"otel", "obj", ""},
            {"trayUsages", "arr", ""},
            {"redact", "bool", ""},
            {"redactPersonal", "bool", ""},
            {"redactKinds", "obj", ""},
            {"redactWords", "arr", ""},
            {"redactWordsAnyCase", "bool", ""},
            {"redactWordsWhole", "bool", ""},
            {"redactShape", "bool", ""},
            {"redactImagesOff", "bool", ""},
            {"redactImagesStrict", "bool", ""},
            {"codexWarmup", "str", ""},
            {"claudeWarmup", "str", ""},
            {"codexWarmAt", "str", ""},
            {"claudeWarmAt", "str", ""},
            {"codexWarmAts", "warm", "codexWarmAt"},
            {"claudeWarmAts", "warm", "claudeWarmAt"},
            {"codexWarmQuiet", "str", ""},
            {"claudeWarmQuiet", "str", ""},
            {"workbuddyCheckin", "bool", ""},
            {"traeCheckin", "bool", ""},
            {"minimaxCheckin", "bool", ""},
            {"qoderCheckin", "bool", ""},
            {"checkinAt", "str", ""},
            {"noStats", "bool", ""},
            {"noUsageStats", "bool", ""},
            {"signInLinkOnly", "bool", ""},
            {"skillCheckOff", "bool", ""},
            {"replyModel", "str", ""},
            {"noLoopGuard", "bool", ""},
            {"claudeLeanPrompt", "bool", ""},
            {"claudeNoExtraUsage", "bool", ""},
            {"claudeRegionHold", "bool", ""},
            {"claudeWaysOut", "arr", ""},
            {"claudePrintMode", "bool", ""},
            {"refusalRetries", "null", ""},
            {"retryAfterCap", "null", ""},
            {"keepHeldAfter", "null", ""},
            {"retryCount", "null", ""},
            {"retryCodes", "str", ""},
            {"passCodes", "str", ""},
            {"noUpdatePill", "bool", ""},
            {"whatsNew", "str", ""},
            {"noWhatsNew", "bool", ""},
            {"noAutoUpdate", "bool", ""},
            {"updateEvery", "num", "360"},
            {"autoRestart", "bool", ""},
            {"noAutoDownload", "bool", ""},
            {"updateChannel", "str", ""},
            {"trayUsage", "str", ""},
            {"trayUsageEvery", "num", "3"},
            {"trayNoLogos", "bool", ""},
            {"trayAnthropicMark", "bool", ""},
            {"trayNoBird", "bool", ""},
            {"trayNoNumber", "bool", ""},
            {"trayNoActivity", "bool", ""},
            {"trayPace", "bool", ""},
            {"trayNoCost", "bool", ""},
            {"trayWindows", "obj", ""},
            {"vision", "str", ""},
            {"visionEffort", "str", ""},
            {"searcherEffort", "str", ""},
            {"imageGen", "str", ""},
            {"videoGen", "str", ""},
            {"speechToText", "str", ""},
            {"textToSpeech", "str", ""},
            {"imageTimeout", "num", "0"},
            {"classifyTimeout", "num", "0"},
            {"searcher", "str", ""},
            {"searchFirst", "str", ""},
            {"currency", "str", "usd"},
            {"totalCurrency", "str", ""},
            {"trayCurrency", "str", ""},
            {"chineseUnits", "bool", ""},
            {"inUncached", "bool", ""},
            {"cardHide", "arr", ""},
            {"cardColumns", "num", "0"},
            {"dayStart", "num", "0"},
            {"usageAlert", "num", "0"},
            {"balanceAlert", "num", "0"},
            {"resetReminder", "num", "0"},
            {"turnDoneAlert", "num", "0"},
            {"maskAlert", "bool", ""},
            {"checkinAlertOff", "bool", ""},
    };

    /** 按 PREFS_KEEP 表从 settings 里复制出整份回写体（纯逻辑，可单测）。 */
    static JSONObject prefsKeep(JSONObject s) {
        JSONObject out = new JSONObject();
        if (s == null) {
            s = new JSONObject();
        }
        for (String[] row : PREFS_KEEP) {
            String key = row[0];
            String kind = row[1];
            String def = row[2];
            try {
                switch (kind) {
                    case "raw":
                        // 网页 s.x 缺失时是 undefined，JSON.stringify 直接丢键
                        if (s.has(key) && !s.isNull(key)) {
                            out.put(key, s.get(key));
                        }
                        break;
                    case "str": {
                        String v = s.optString(key, "");
                        out.put(key, v.isEmpty() ? def : v);
                        break;
                    }
                    case "bool":
                        out.put(key, s.optBoolean(key, false));
                        break;
                    case "obj": {
                        JSONObject v = s.optJSONObject(key);
                        out.put(key, v == null ? new JSONObject() : v);
                        break;
                    }
                    case "arr": {
                        JSONArray v = s.optJSONArray(key);
                        out.put(key, v == null ? new JSONArray() : v);
                        break;
                    }
                    case "null":
                        out.put(key, s.has(key) && !s.isNull(key)
                                ? s.get(key) : JSONObject.NULL);
                        break;
                    case "num": {
                        // 网页 s.x || 数字：0 和缺失都落到默认值
                        double v = s.optDouble(key, 0);
                        if (v == 0) {
                            out.put(key, Integer.parseInt(def));
                        } else {
                            out.put(key, s.get(key));
                        }
                        break;
                    }
                    case "warm": {
                        // warmTimes(ats, at)：ats 是数组就用它，
                        // 否则 at 有值就 [at]，再否则 []
                        JSONArray ats = s.optJSONArray(key);
                        if (ats != null) {
                            out.put(key, ats);
                        } else {
                            String at = s.optString(def, "");
                            JSONArray a = new JSONArray();
                            if (!at.isEmpty()) {
                                a.put(at);
                            }
                            out.put(key, a);
                        }
                        break;
                    }
                    default:
                        break;
                }
            } catch (Exception ignored) {
                // 单个键复制失败不能让整份回写崩掉；缺键的风险已在表里对齐
            }
        }
        return out;
    }
}
