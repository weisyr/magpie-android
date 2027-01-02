package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 签到日志页（签屿式）：导出/复制/清除、保留 7/30 天、列表最多 200 条，
 * 每账号一行结果（成功/失败原因/耗时）。
 *
 * <p>签到状态本身打在主页账号卡上（已签到标签与已签到2/3 进度），
 * 这里只留日志。小浣熊自动领取与启动静默签到的结果都记到这里。
 */
final class SignCenter {

    private SignCenter() {
    }

    private static final String PREF = "sign_center";
    private static final String KEY_LOG = "log_v2";
    private static final String KEY_KEEP_DAYS = "keep_days";
    private static final int MAX_KEEP = 5000;
    /** 日志读-归并-写全程串行：同步线程与签到回调并发时防丢更新。 */
    private static final Object LOG_LOCK = new Object();
    private static final int MAX_SHOW = 200;

    private static Activity act;
    private static Ui ui;
    private static LinearLayout body;
    private static int tab; // 0 token使用 1 签到记录
    private static final java.util.List<TextView> tagViews =
            new java.util.ArrayList<>();
    private static TextView subView;
    private static LinearLayout toolsBox;

    static void show(final Activity activity, final Ui uiKit) {
        act = activity;
        ui = uiKit;
        final Dialog dlg = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.pageBg());
        int statusH = MainActivity.barHeightOf(act, "status_bar_height");
        root.setPadding(ui.dp(14), ui.dp(10) + statusH, ui.dp(14), ui.dp(14));

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = ui.text("‹", 26, M3.ON_SURFACE, false);
        back.setGravity(Gravity.CENTER);
        back.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(36), ui.dp(40)));
        back.setOnClickListener(v -> dlg.dismiss());
        head.addView(back);
        TextView title = ui.text("账号日志", 24, M3.ON_SURFACE, true);
        head.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView gear = ui.text("⚙", 20, M3.ON_SURFACE_VARIANT, false);
        gear.setGravity(Gravity.CENTER);
        gear.setLayoutParams(new LinearLayout.LayoutParams(
                ui.dp(40), ui.dp(40)));
        gear.setOnClickListener(v -> showSettings());
        head.addView(gear);
        root.addView(head);
        final TextView sub = ui.text("", 12, M3.ON_SURFACE_VARIANT, false);
        sub.setPadding(ui.dp(36), ui.dp(2), 0, ui.dp(12));
        root.addView(sub);
        subView = sub;
        tab = 0;
        // 顶部标签：token使用 / 签到记录
        LinearLayout tags = ui.row();
        tags.setBackground(ui.card(999));
        tags.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        LinearLayout.LayoutParams tlp0 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp0.setMargins(0, 0, 0, ui.dp(12));
        tags.setLayoutParams(tlp0);
        tagViews.clear();
        String[] names = {"token使用", "签到记录"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = ui.text(names[i], 13,
                    tab == i ? M3.ON_PRIMARY : M3.ON_SURFACE_VARIANT,
                    tab == i);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, ui.dp(7), 0, ui.dp(7));
            if (tab == i) {
                t.setBackground(ui.round(ui.col(M3.PRIMARY), 999));
            }
            tagViews.add(t);
            t.setOnClickListener(v -> {
                tab = idx;
                paintTags();
                renderAll();
            });
            tags.addView(t, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(tags);

        SheetPanel.DragScrollView scroll = new SheetPanel.DragScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        SwipePager pager = new SwipePager(act, ui);
        pager.addView(scroll, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        pager.setOnSwipe(new SwipePager.OnSwipe() {
            @Override
            public void onDrag(float dx, float width) {
                int next = tab + (dx < 0 ? 1 : -1);
                body.setTranslationX(next < 0 || next >= 2 ? dx * 0.35f : dx);
            }

            @Override
            public void onRelease(boolean cut, int dir) {
                int next = tab + dir;
                if (cut && next >= 0 && next < 2) {
                    float w = body.getWidth();
                    body.animate().translationX(dir > 0 ? -w : w)
                            .setDuration(160)
                            .withEndAction(() -> {
                                tab = next;
                                paintTags();
                                renderAll();
                                body.setTranslationX(dir > 0 ? w : -w);
                                body.animate().translationX(0)
                                        .setDuration(200).start();
                            }).start();
                } else {
                    body.animate().translationX(0).setDuration(180).start();
                }
            }
        });
        root.addView(pager, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dlg.setContentView(root);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            try {
                w.setBackgroundDrawableResource(android.R.color.transparent);
                w.addFlags(android.view.WindowManager.LayoutParams
                        .FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
                if (android.os.Build.VERSION.SDK_INT
                        >= android.os.Build.VERSION_CODES.Q) {
                    w.setNavigationBarContrastEnforced(false);
                    w.setStatusBarContrastEnforced(false);
                }
                int vis = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
                if (!MainActivity.darkColor(ui.col(M3.SURFACE))) {
                    vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
                w.getDecorView().setSystemUiVisibility(vis);
            } catch (Throwable ignored) {
            }
        }
        try {
            normalizeCheckinLogs(act);
        } catch (Throwable ignored) {
        }
        dlg.show();
        renderAll();
        // 打开日志页先扫一遍核心状态，把核心自己签的其它供应商也补进签到记录
        new Thread(() -> {
            Checkins.syncCheckinLogs(act);
            try {
                act.runOnUiThread(() -> {
                    if (tab == 1) {
                        render(subView);
                    }
                });
            } catch (Throwable ignored) {
            }
        }, "magpie-sign-log-sync").start();
    }

    /** 设置弹窗：清除记录 + 保留 7/30 天，对积分消耗和签到记录全部生效。 */
    private static void showSettings() {
        final Dialog dlg = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(ui.card(20));
        box.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(14));
        box.addView(ui.text("日志设置", 17, M3.ON_SURFACE, true));
        TextView desc = ui.text("保留时长对积分消耗和签到记录全部生效，"
                + "到期自动滚动清除。", 12, M3.ON_SURFACE_VARIANT, false);
        desc.setPadding(0, ui.dp(4), 0, ui.dp(12));
        box.addView(desc);
        box.addView(ui.text("保留时长", 13, M3.ON_SURFACE, true));
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(8), 0, ui.dp(14));
        TextView k7 = opBtn("7 天", keepDays() == 7);
        TextView k30 = opBtn("30 天", keepDays() == 30);
        k7.setOnClickListener(v -> {
            prefs().edit().putInt(KEY_KEEP_DAYS, 7).apply();
            prune();
            dlg.dismiss();
            renderAll();
        });
        k30.setOnClickListener(v -> {
            prefs().edit().putInt(KEY_KEEP_DAYS, 30).apply();
            prune();
            dlg.dismiss();
            renderAll();
        });
        row.addView(k7, weightLp(0));
        row.addView(k30, weightLp(10));
        box.addView(row);
        TextView clear = opBtn("清除记录", false);
        clear.setTextColor(ui.col(M3.ERROR));
        clear.setOnClickListener(v -> {
            prefs().edit().remove(KEY_LOG).apply();
            dlg.dismiss();
            renderAll();
            Toast.makeText(act, "记录已清除", Toast.LENGTH_SHORT).show();
        });
        box.addView(clear);
        TextView cancel = ui.text("取消", 13.5f,
                M3.ON_SURFACE_VARIANT, true);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, ui.dp(12), 0, ui.dp(2));
        cancel.setOnClickListener(v -> dlg.dismiss());
        box.addView(cancel);
        dlg.setContentView(box);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            int width = (int) (act.getResources().getDisplayMetrics()
                    .widthPixels * 0.84);
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
            // 不抢焦点/不改软键盘模式，弹窗出现页面不抖动
            w.setSoftInputMode(android.view.WindowManager.LayoutParams
                    .SOFT_INPUT_STATE_UNCHANGED);
        }
        dlg.show();
    }

    private static TextView opBtn(String s, boolean primary) {
        TextView b = ui.text(s, 13.5f,
                primary ? M3.ON_PRIMARY : M3.ON_SURFACE, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(ui.round(ui.col(primary
                ? M3.PRIMARY : M3.SURFACE_CONTAINER), 14));
        b.setPadding(0, ui.dp(12), 0, ui.dp(12));
        return b;
    }

    private static LinearLayout.LayoutParams weightLp(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = ui.dp(leftDp);
        return lp;
    }

    private static void paintTags() {
        for (int i = 0; i < tagViews.size(); i++) {
            TextView t = tagViews.get(i);
            boolean sel = tab == i;
            t.setTextColor(ui.col(sel ? M3.ON_PRIMARY
                    : M3.ON_SURFACE_VARIANT));
            t.setBackground(sel ? ui.round(ui.col(M3.PRIMARY), 999) : null);
        }
    }

    private static void renderAll() {
        if (tab == 0) {
            renderPoints();
        } else {
            render(subView);
        }
    }

    /** token使用：读核心请求账本，按账号真实记录消耗。 */
    private static void renderPoints() {
        subView.setText("读自 Magpie 核心请求账本 · 今日");
        body.removeAllViews();
        body.addView(ui.text("正在读取 token 使用记录…", 12.5f,
                M3.ON_SURFACE_VARIANT, false));
        new Thread(() -> {
            // 账号名跟随核心 alias：quotas 里 user/alias 对照
            final java.util.Map<String, String> aliasMap =
                    new java.util.HashMap<>();
            try {
                MagpieApi.Result q = MagpieApi.get(act, "/api/usage/quotas",
                        MagpieApi.READ_MS, MagpieApi.READ_SLOW_MS);
                if (q.ok() && q.array() != null) {
                    for (int i = 0; i < q.array().length(); i++) {
                        JSONObject row = NativeData.at(q.array(), i);
                        String alias = NativeData.str(row, "alias", "");
                        if (alias.isEmpty()) {
                            continue;
                        }
                        String user = NativeData.str(row, "user", "");
                        if (!user.isEmpty()) {
                            aliasMap.put(user, alias);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            MagpieApi.Result r = MagpieApi.requests(act, "today", 200);
            act.runOnUiThread(() -> {
                if (tab != 0) {
                    return;
                }
                body.removeAllViews();
                if (!r.ok() || r.json() == null) {
                    body.addView(ui.text("网关未运行或账本读不到。",
                            12.5f, M3.ON_SURFACE_VARIANT, false));
                    return;
                }
                JSONArray rows = NativeData.arr(r.json(), "rows");
                // 按账号汇总消耗
                java.util.Map<String, long[]> byAcct =
                        new java.util.LinkedHashMap<>();
                java.util.Map<String, Double> costAcct =
                        new java.util.LinkedHashMap<>();
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = NativeData.at(rows, i);
                    if (row == null) {
                        continue;
                    }
                    String acct = NativeData.str(row, "providerAccount", "");
                    if (acct.isEmpty()) {
                        acct = NativeData.str(row, "providerKeyName", "");
                    }
                    String prov = NativeData.str(row, "providerName",
                            NativeData.str(row, "provider", ""));
                    String shown = aliasMap.getOrDefault(acct, acct);
                    String key = NativeData.pretty(prov)
                            + (shown.isEmpty() ? "" : " · " + shown);
                    long[] a = byAcct.computeIfAbsent(key, k -> new long[2]);
                    a[0]++;
                    a[1] += NativeData.num(row, "in")
                            + NativeData.num(row, "out");
                    costAcct.merge(key, NativeData.dec(row, "cost"),
                            Double::sum);
                }
                LinearLayout sum = SheetKit.whiteCard(act, ui);
                sum.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(13));
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.bottomMargin = ui.dp(10);
                sum.setLayoutParams(slp);
                sum.addView(ui.text("今日账号消耗", 15, M3.ON_SURFACE, true));
                if (byAcct.isEmpty()) {
                    TextView e = ui.text("今日暂无请求记录。", 12,
                            M3.ON_SURFACE_VARIANT, false);
                    e.setPadding(0, ui.dp(6), 0, 0);
                    sum.addView(e);
                }
                // 隔行双底色（方案 A：中性灰白交替），强化每一行可读性
                boolean dark = isDark(ui);
                int band = dark ? 0xFF232830 : 0xFFF1F3F7;
                int rowIdx = 0;
                for (java.util.Map.Entry<String, long[]> en
                        : byAcct.entrySet()) {
                    LinearLayout row = ui.row();
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(ui.dp(8), ui.dp(7), ui.dp(8), ui.dp(7));
                    if (rowIdx % 2 == 1) {
                        android.graphics.drawable.GradientDrawable bg =
                                new android.graphics.drawable.GradientDrawable();
                        bg.setColor(band);
                        bg.setCornerRadius(ui.dp(8));
                        row.setBackground(bg);
                    }
                    rowIdx++;
                    TextView nm = ui.text(en.getKey(), 13,
                            M3.ON_SURFACE, false);
                    row.addView(nm, new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    String txt = en.getValue()[0] + " 次 · "
                            + NativeData.tokens(en.getValue()[1]) + " token";
                    double c = costAcct.getOrDefault(en.getKey(), 0.0);
                    if (c > 0) {
                        txt += " · " + NativeData.cost(c,
                                NativeData.cnyRate(act));
                    }
                    row.addView(ui.text(txt, 12,
                            M3.ON_SURFACE_VARIANT, false));
                    sum.addView(row);
                }
                body.addView(sum);
                if (rows.length() == 0) {
                    // 没记录时明细白卡片不显示（只剩一条空卡片很难看）
                    return;
                }
                // 明细
                LinearLayout card = SheetKit.whiteCard(act, ui);
                card.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6));
                int show = Math.min(rows.length(), MAX_SHOW);
                for (int i = 0; i < show; i++) {
                    JSONObject row = NativeData.at(rows, i);
                    if (row == null) {
                        continue;
                    }
                    LinearLayout line = ui.row();
                    line.setGravity(Gravity.CENTER_VERTICAL);
                    line.setPadding(0, ui.dp(9), 0, ui.dp(9));
                    line.addView(ui.text(NativeData.clock(
                            NativeData.str(row, "t", "")), 12,
                            M3.ON_SURFACE_VARIANT, false));
                    String acct = NativeData.str(row, "providerAccount", "");
                    String prov = NativeData.str(row, "providerName",
                            NativeData.str(row, "provider", ""));
                    String shown = aliasMap.getOrDefault(acct, acct);
                    String name = NativeData.pretty(prov)
                            + (shown.isEmpty() ? "" : " · " + shown);
                    TextView nm = ui.text(name, 12.5f, M3.ON_SURFACE, false);
                    nm.setSingleLine(true);
                    nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams nlp =
                            new LinearLayout.LayoutParams(0,
                                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    nlp.leftMargin = ui.dp(10);
                    line.addView(nm, nlp);
                    long tok = NativeData.num(row, "in")
                            + NativeData.num(row, "out");
                    line.addView(ui.text(NativeData.tokens(tok) + " token",
                            12, M3.ON_SURFACE_VARIANT, false));
                    card.addView(line);
                    // 第二行：完整模型名，不截断
                    String model = NativeData.str(row, "model", "");
                    if (!model.isEmpty()) {
                        TextView mv = ui.text(model, 11.5f,
                                M3.ON_SURFACE_VARIANT, false);
                        mv.setPadding(ui.dp(52), 0, 0, ui.dp(9));
                        card.addView(mv);
                    }
                    if (i < show - 1) {
                        View div = new View(act);
                        div.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
                        card.addView(div, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, 1));
                    }
                }
                body.addView(card);
            });
        }, "magpie-points-log").start();
    }

    private static void render(TextView sub) {
        JSONArray log = readLog();
        sub.setText(log.length() + " 条日志 · 保留 " + keepDays() + " 天");
        body.removeAllViews();
        if (log.length() == 0) {
            body.addView(ui.text("暂无日志。启动壳子静默签到后结果记在这里。",
                    12.5f, M3.ON_SURFACE_VARIANT, false));
            return;
        }
        // 按时间倒序（最新的在最上面）
        java.util.List<JSONObject> sorted = new java.util.ArrayList<>();
        for (int i = 0; i < log.length(); i++) {
            JSONObject e = log.optJSONObject(i);
            if (e != null) {
                sorted.add(e);
            }
        }
        java.util.Collections.sort(sorted, (a, b) ->
                Long.compare(b.optLong("ts"), a.optLong("ts")));
        LinearLayout card = SheetKit.whiteCard(act, ui);
        card.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6));
        int show = Math.min(sorted.size(), MAX_SHOW);
        for (int i = 0; i < show; i++) {
            JSONObject e = sorted.get(i);
            if (e == null) {
                continue;
            }
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, ui.dp(9), 0, ui.dp(9));
            row.addView(ui.text(fmtTime(e.optLong("ts")), 12,
                    M3.ON_SURFACE_VARIANT, false));
            String kind = e.optString("kind", "");
            String entryText = e.optString("text", "");
            // 成功带积分：前面「供应商 · 账号 · 」正常黑色，
            // 「[成功+N积分]」浅绿加粗；旧格式（签到成功，+N 积分 /
            // 已签到，+N 积分）也按同一格式拆开上色。失败等其它记录
            // 保持原来的整行配色（失败整行淡红）。
            boolean creditEntry = "credit".equals(kind)
                    || entryText.matches("(?s).*\\+\\s*\\d.*(?:积分|token).*");
            String[] creditParts = creditEntry
                    ? splitCredit(entryText, e.optString("msg", ""),
                            e.optString("unit", "")) : null;
            TextView text;
            if (creditParts != null) {
                SpannableString ss = new SpannableString(
                        creditParts[0] + creditParts[1]);
                int cut = creditParts[0].length();
                ss.setSpan(new ForegroundColorSpan(
                                ui.col(M3.ON_SURFACE)), 0, cut,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ss.setSpan(new ForegroundColorSpan(
                                Pastel.fg(act, Pastel.MINT)), cut, ss.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                // 「+」不加粗，后面的数额保持原样加粗
                int boldFrom = cut;
                if (boldFrom < ss.length()
                        && ss.charAt(boldFrom) == '+') {
                    boldFrom++;
                }
                if (boldFrom < ss.length()) {
                    ss.setSpan(new StyleSpan(Typeface.BOLD), boldFrom,
                            ss.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                text = ui.text("", 13, M3.ON_SURFACE, false);
                text.setText(ss);
            } else {
                int color = creditEntry ? M3.TERTIARY
                        : "ok".equals(kind) ? M3.ON_SURFACE
                        : "fail".equals(kind) ? M3.ERROR : M3.PRIMARY;
                text = ui.text(entryText, 13, color, false);
            }
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = ui.dp(10);
            row.addView(text, tlp);
            long ms = e.optLong("ms", -1);
            if (ms >= 0) {
                row.addView(ui.text(ms + "ms", 12,
                        M3.ON_SURFACE_VARIANT, false));
            }
            card.addView(row);
            if (i < show - 1) {
                View div = new View(act);
                div.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
                card.addView(div, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }
        }
        body.addView(card);
    }

    private static SharedPreferences prefs() {
        return act.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static int keepDays() {
        return act.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getInt(KEY_KEEP_DAYS, 7);
    }

    private static JSONArray readLog() {
        try {
            String raw = act.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getString(KEY_LOG, "[]");
            return new JSONArray(raw == null ? "[]" : raw);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static String numPoints(double v) {
        if (v == Math.rint(v)) {
            return String.valueOf((long) v);
        }
        return String.valueOf(v);
    }

    /** vendorKey → 日志里显示的供应商名。 */
    static String providerTitle(String vendorKey) {
        String v = vendorKey == null ? "" : vendorKey;
        if (v.startsWith("plugin:")) {
            v = v.substring("plugin:".length());
        }
        // 一个插件承载多个供应商时显示具体供应商，不显示插件名：
        // workbuddy-ai 是 WorkBuddy AI，不是 WorkBuddy。
        switch (v.toLowerCase(Locale.US)) {
            case "workbuddy":
                return "WorkBuddy";
            case "workbuddy-ai":
                return "WorkBuddy AI";
            case "trae":
                return "Trae";
            case "trae-cn":
                return "Trae CN";
            case "minimax":
            case "minimax-code":
                return "MiniMax Code";
            case "minimax-code-global":
                return "MiniMax Code Global";
            case "qoder":
                return "Qoder";
            case "qoder-cn":
                return "Qoder CN";
            case "raccoon":
            case "xiaohuanxiong":
            case "sensenova":
                return "商汤小浣熊";
            case "doubao":
                return "豆包工作";
            default:
                return NativeData.pretty(v);
        }
    }

    static void account(Context ctx, String vendorKey, String user,
                        String outcome, double credit, String msg) {
        account(ctx, vendorKey, providerTitle(vendorKey), user, user,
                outcome, credit, msg);
    }

    /**
     * 账号级签到记录：一天一个账号只留一条最终状态，
     * 「供应商名 · 账号名 · 动作/状态」，例：「商汤小浣熊 · 蚊子 ·
     * 签到成功，+300 积分」。
     *
     * <p>归并规则见 CheckinMerge：等级高的胜出（claimed/done &gt;
     * captcha 等待处理 &gt; failed &gt; inactive/ineligible），
     * 低等级不降级，积分取最大值不丢失。以前去重键带 outcome 分桶，
     * 同一账号「需要验证码」和「签到成功 +300」两条并存，后同步的
     * done 还会把 +300 覆盖成黑字「已签到」；旧分桶条目在归并时
     * 一并清掉，只留胜出的那条。
     *
     * <p>账号名由调用方按「人为重命名（alias）优先」解析好再传进来；
     * 身份键（accountKey）不变时改名只修正显示名，不降级状态/积分。
     *
     * @param credit 领取到的积分（不知道传 0，绝不编数）
     * @param atMs   这条结果的真实发生时间（核心记录的 at），&lt;=0 用现在
     */
    static void account(Context ctx, String vendorKey, String providerName,
                        String accountKey, String user,
                        String outcome, double credit, String msg) {
        account(ctx, vendorKey, providerName, accountKey, user,
                outcome, credit, msg, 0);
    }

    static void account(Context ctx, String vendorKey, String providerName,
                        String accountKey, String user,
                        String outcome, double credit, String msg,
                        long atMs) {
        account(ctx, vendorKey, providerName, accountKey, user,
                outcome, credit, msg, atMs, "");
    }

    /**
     * unit 是到账单位的真实来源：核心记录的 unit 字段（插件在领取时
     * 读站点响应就知道 quota_awarded 是 token、points 是积分），
     * 没有就传空，显示时再从 msg 文案里读；都读不到就不标单位，
     * 绝不按供应商名或量级猜。
     */
    static void account(Context ctx, String vendorKey, String providerName,
                        String accountKey, String user,
                        String outcome, double credit, String msg,
                        long atMs, String unit) {
        synchronized (LOG_LOCK) {
            accountLocked(ctx, vendorKey, providerName, accountKey,
                    user, outcome, credit, msg, atMs, unit);
        }
    }

    private static void addLower(java.util.Set<String> out, String v) {
        if (v != null && !v.trim().isEmpty()) {
            out.add(v.trim().toLowerCase(Locale.US));
        }
    }

    private static void collectIds(Context ctx, String fam,
                                   java.util.Set<String> out,
                                   String... vals) {
        if (vals == null) {
            return;
        }
        for (String v : vals) {
            addLower(out, v);
        }
        if (ctx == null) {
            return;
        }
        try {
            for (String v : vals) {
                if (v == null || v.trim().isEmpty()) {
                    continue;
                }
                java.util.List<String> one = new java.util.ArrayList<>();
                one.add(v);
                String canon = AccountRename.lookupNames(ctx, fam, one);
                if (canon != null) {
                    addLower(out, canon);
                    java.util.Set<String> nv =
                            AccountRename.nameVariants(ctx, fam, canon);
                    if (nv != null) {
                        for (String x : nv) {
                            addLower(out, x);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** key 的 vendor 段归一（兼容 plugin:/relay: 前缀与内置名，大小写不敏感）。 */
    private static String vendorSegNorm(String seg) {
        if (seg == null) {
            return "";
        }
        String s = seg.trim();
        if (s.startsWith("plugin:") || s.startsWith("relay:")) {
            s = s.substring(s.indexOf(':') + 1);
        }
        return Checkins.vendorOf(s).toLowerCase(Locale.US);
    }

    private static boolean sameAccountToday(JSONObject e,
                                            String vendorNorm,
                                            java.util.Set<String> idsLower,
                                            String today) {
        if (e == null) {
            return false;
        }
        String[] parts = e.optString("key", "").split("\\|", -1);
        if (parts.length >= 3) {
            if (!today.equals(parts[0])
                    || !vendorNorm.equals(vendorSegNorm(parts[1]))) {
                return false;
            }
            if (idsLower.contains(parts[2].toLowerCase(Locale.US))) {
                return true;
            }
            String eid = e.optString("id", "").trim();
            return !eid.isEmpty()
                    && idsLower.contains(eid.toLowerCase(Locale.US));
        }
        String eid = e.optString("id", "").trim();
        return !eid.isEmpty()
                && idsLower.contains(eid.toLowerCase(Locale.US));
    }

    private static double entryCredit(JSONObject e, String outcome) {
        double c = e.optDouble("credit", 0);
        double a = Math.max(CheckinMerge.parseAmount(e.optString("text", "")),
                CheckinMerge.parseAmount(e.optString("msg", "")));
        c = Math.max(c, a);
        return CheckinMerge.isDoneGroup(outcome)
                ? CheckinMerge.trustedCredit("claimed", c) : 0;
    }

    private static String unitHint(String unit, String msg, String text) {
        if (unit != null && !unit.trim().isEmpty()) {
            return unit.trim();
        }
        String s = (msg == null ? "" : msg) + " "
                + (text == null ? "" : text);
        if (s.toLowerCase(Locale.US).contains("token")) {
            return "token";
        }
        if (s.contains("额度")) {
            return "额度";
        }
        if (s.contains("积分")) {
            return "积分";
        }
        return "";
    }

    private static String prefixFor(String prov, String who, String oldText) {
        if (prov != null && !prov.trim().isEmpty()) {
            String p = prov.trim();
            String w = who == null ? "" : who.trim();
            boolean dupWho = w.isEmpty() || w.equalsIgnoreCase(p);
            return dupWho ? p + "  " : p + " · " + w + "  ";
        }
        String t = oldText == null ? "" : oldText;
        String[] marks = {"签到失败", "签到成功", "已签到", "需要验证码",
                "需要手动处理", "需在官方", "不满足签到条件", "今日无签到活动", "+"};
        int at = -1;
        for (String m : marks) {
            int i = t.indexOf(m);
            if (i >= 0 && (at < 0 || i < at)) {
                at = i;
            }
        }
        if (at > 0) {
            return t.substring(0, at).replaceAll("[\\s·，,]+$", "") + "  ";
        }
        return null;
    }

    private static String buildLogText(String prov, String who, String oldText,
                                       String outcome, double credit,
                                       String msg, String unit) {
        // 旧失败记录 msg 为空、原因只在 text 里：保留原文本只补后缀，不吞原因
        if ("failed".equals(outcome)
                && (msg == null || msg.isEmpty()) && oldText != null
                && oldText.contains("签到失败")) {
            String t = oldText;
            int cut = t.indexOf("(等待重试)");
            String base = (cut >= 0 ? t.substring(0, cut) : t)
                    .replaceAll("\\s+$", "");
            return base + "(等待重试)";
        }
        String prefix = prefixFor(prov, who, oldText);
        String body = outcomeText(outcome, credit, msg, unit);
        if (prefix == null) {
            return body;
        }
        return prefix + body;
    }

    private static void accountLocked(Context ctx, String vendorKey,
                                      String providerName,
                                      String accountKey, String user,
                                      String outcome, double credit,
                                      String msg, long atMs,
                                      String unit) {
        if (ctx == null || outcome == null || outcome.isEmpty()) {
            return;
        }
        String who = user == null ? "" : user.trim();
        if (who.isEmpty()) {
            who = "账号";
        }
        String prov = providerName == null || providerName.trim().isEmpty()
                ? providerTitle(vendorKey) : providerName.trim();
        String identity = accountKey == null || accountKey.trim().isEmpty()
                ? who : accountKey.trim();
        String fam = Checkins.familyOf(vendorKey);
        java.util.List<String> nameVars = new java.util.ArrayList<>();
        nameVars.add(identity);
        nameVars.add(who);
        identity = AccountRename.harvestNames(ctx, fam, identity,
                nameVars, accountKey != null && !accountKey.trim().isEmpty());
        String vendorId = vendorKey == null ? ""
                : (vendorKey.startsWith("plugin:")
                        ? vendorKey.substring("plugin:".length())
                        : vendorKey.startsWith("relay:")
                                ? vendorKey.substring("relay:".length())
                                : vendorKey);
        String vendorNorm = vendorSegNorm(vendorId);
        String key = Checkins.todayBeijing() + "|"
                + Checkins.vendorOf(vendorId).toLowerCase(Locale.US)
                + "|" + identity.toLowerCase(Locale.US);
        java.util.Set<String> idsLower = new java.util.HashSet<>();
        collectIds(ctx, fam, idsLower, identity, who, accountKey);

        long now = System.currentTimeMillis();
        long inTs = atMs > 0 && atMs <= now + 5 * 60 * 1000L ? atMs : now;
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF,
                    Context.MODE_PRIVATE);
            JSONArray log = new JSONArray(p.getString(KEY_LOG, "[]"));
            String today = Checkins.todayBeijing();
            java.util.List<JSONObject> mine =
                    new java.util.ArrayList<>();
            JSONArray rest = new JSONArray();
            int insertAt = -1;
            for (int i = 0; i < log.length(); i++) {
                JSONObject e = log.optJSONObject(i);
                if (e == null) {
                    continue;
                }
                if (isEntryOf(e, key, prov, identity, who, today)
                        || isVariantEntryOf(ctx, e, vendorKey, identity, today)
                        || sameAccountToday(e, vendorNorm, idsLower, today)) {
                    if (insertAt < 0) {
                        insertAt = rest.length();
                    }
                    mine.add(e);
                } else {
                    rest.put(e);
                }
            }
            if ("inactive".equals(outcome)) {
                boolean keepClaimed = false;
                for (JSONObject e : mine) {
                    String eo = e.optString("outcome", "");
                    if (CheckinMerge.isDoneGroup(eo)
                            && entryCredit(e, eo) > 0) {
                        keepClaimed = true;
                        break;
                    }
                }
                if (keepClaimed) {
                    return;
                }
                if (!mine.isEmpty()) {
                    long cutoff = now - p.getInt(KEY_KEEP_DAYS, 7)
                            * 24L * 3600 * 1000;
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < rest.length()
                            && out.length() < MAX_KEEP; i++) {
                        JSONObject o = rest.optJSONObject(i);
                        if (o != null && o.optLong("ts") >= cutoff) {
                            out.put(o);
                        }
                    }
                    p.edit().putString(KEY_LOG, out.toString()).apply();
                }
                return;
            }
            mine.sort((a, b) -> Long.compare(a.optLong("ts"),
                    b.optLong("ts")));
            String curOutcome = null;
            double curCredit = 0;
            String curMsg = "";
            String curUnit = "";
            long curTs = inTs;
            for (JSONObject e : mine) {
                String eo = e.optString("outcome", "");
                if (eo.isEmpty()) {
                    eo = inferOutcome(e.optString("text", ""));
                }
                if (eo.isEmpty()) {
                    continue;
                }
                double ec = entryCredit(e, eo);
                CheckinMerge.Result r = CheckinMerge.merge(
                        curOutcome, curCredit, eo, ec);
                String eu = e.optString("unit", "");
                if (r.useNewMsg) {
                    String em = e.optString("msg", "");
                    if (!em.isEmpty() || !curMsg.isEmpty()) {
                        curMsg = em;
                    }
                    curUnit = unitHint(eu, em, e.optString("text", ""));
                } else if (curUnit.isEmpty()) {
                    curUnit = unitHint(eu, e.optString("msg", ""),
                            e.optString("text", ""));
                }
                if (r.updateTime) {
                    curTs = e.optLong("ts", inTs);
                }
                curOutcome = r.outcome;
                curCredit = r.credit;
            }
            double inCredit = credit;
            if (CheckinMerge.isDoneGroup(outcome) && inCredit <= 0) {
                inCredit = CheckinMerge.parseAmount(msg);
            }
            CheckinMerge.Result r = CheckinMerge.merge(
                    curOutcome, curCredit, outcome, inCredit);
            if (r.useNewMsg) {
                if (msg != null) {
                    curMsg = msg;
                }
                curUnit = unitHint(unit, msg, null);
            } else if (curUnit.isEmpty()) {
                curUnit = unitHint(unit, msg, null);
            }
            if (r.updateTime) {
                curTs = inTs;
            }
            // 成功记录若这次没带到账数但以前记到过，保底显示真实到账数
            if (CheckinMerge.isDoneGroup(r.outcome) && r.credit <= 0) {
                double known = knownTodayCreditLocked(ctx, vendorNorm, idsLower,
                        today, p);
                if (known > 0) {
                    r = new CheckinMerge.Result(r.outcome, known,
                            true, false, false);
                }
            }
            JSONObject entry = new JSONObject();
            entry.put("ts", curTs);
            entry.put("kind", CheckinMerge.kindOf(r.outcome, r.credit));
            entry.put("text", buildLogText(prov, who, null, r.outcome,
                    r.credit, curMsg, curUnit));
            entry.put("ms", -1);
            entry.put("key", key);
            entry.put("outcome", r.outcome);
            entry.put("credit", r.credit);
            entry.put("msg", curMsg);
            entry.put("unit", curUnit);
            entry.put("prov", prov);
            entry.put("id", identity);
            entry.put("who", who);

            JSONArray out = new JSONArray();
            long cutoff = now - p.getInt(KEY_KEEP_DAYS, 7)
                    * 24L * 3600 * 1000;
            boolean isSuccess = CheckinMerge.isDoneGroup(r.outcome);
            boolean inserted = false;
            for (int i = 0; i < rest.length()
                    && out.length() < MAX_KEEP; i++) {
                JSONObject o = rest.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                // 签到成功后，同账号的任何失败过程条目一律清掉；
                // 其它残余的重复成功条目也一并收掉，只留这一条。
                if (sameAccountToday(o, vendorNorm, idsLower, today)) {
                    if (insertAt <= i) {
                        // 位置已在 mine 合并时记录，不重复插
                    }
                    continue;
                }
                if (isSuccess && !CheckinMerge.isDoneGroup(
                        o.optString("outcome", ""))
                        && sameAccountTextHint(o, prov, who, today)) {
                    continue;
                }
                if (!inserted && insertAt >= 0 && i == insertAt
                        && out.length() < MAX_KEEP) {
                    out.put(entry);
                    inserted = true;
                }
                if (o.optLong("ts") >= cutoff) {
                    out.put(o);
                }
            }
            if (!inserted) {
                // 保持按时间倒序（新→旧），与列表渲染一致
                JSONArray sorted = new JSONArray();
                boolean placed = false;
                for (int i = 0; i < out.length(); i++) {
                    JSONObject o = out.optJSONObject(i);
                    if (!placed && o != null
                            && o.optLong("ts") < curTs) {
                        sorted.put(entry);
                        placed = true;
                    }
                    if (o != null) {
                        sorted.put(o);
                    }
                }
                if (!placed && sorted.length() < MAX_KEEP) {
                    sorted.put(entry);
                }
                out = sorted;
            }
            p.edit().putString(KEY_LOG, out.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private static boolean sameAccountTextHint(JSONObject e, String prov,
                                               String who, String today) {
        if (e == null || prov == null || prov.isEmpty()
                || who == null || who.length() < 2) {
            return false;
        }
        String t = e.optString("text", "");
        return t.startsWith(prov + " · " + who)
                || t.startsWith(prov + "  " + who);
    }

    private static double knownTodayCreditLocked(Context ctx,
                                                 String vendorNorm,
                                                 java.util.Set<String> idsLower,
                                                 String today,
                                                 SharedPreferences p) {
        double best = 0;
        try {
            JSONArray log = new JSONArray(p.getString(KEY_LOG, "[]"));
            for (int i = 0; i < log.length(); i++) {
                JSONObject e = log.optJSONObject(i);
                if (e == null || !sameAccountToday(e, vendorNorm, idsLower, today)) {
                    continue;
                }
                String eo = e.optString("outcome", "");
                if (eo.isEmpty()) {
                    eo = inferOutcome(e.optString("text", ""));
                }
                best = Math.max(best, entryCredit(e, eo));
            }
        } catch (Exception ignored) {
        }
        return best;
    }

    /** 查询该账号今天在本地日志里已知的最大真实到账数（供 already 领取复用）。 */
    static double knownTodayCredit(Context ctx, String vendorKey,
                                   String identity, String who) {
        if (ctx == null) {
            return 0;
        }
        synchronized (LOG_LOCK) {
            try {
                String fam = Checkins.familyOf(vendorKey);
                java.util.Set<String> idsLower = new java.util.HashSet<>();
                collectIds(ctx, fam, idsLower, identity, who);
                String vendorNorm = vendorSegNorm(vendorKey);
                SharedPreferences p = ctx.getSharedPreferences(PREF,
                        Context.MODE_PRIVATE);
                return knownTodayCreditLocked(ctx, vendorNorm, idsLower,
                        Checkins.todayBeijing(), p);
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    /**
     * 打开日志页 / 每次同步后幂等整理今日日志：
     * - 成功记录补上从 text/msg 漏存的 credit，保证金额文案不丢；
     * - failed 记录统一带 (等待重试)；
     * - 同一账号今天多条记录归并为一条：已有成功（done 组）时只留成功，
     *   失败过程记录全部删除；同组多次失败也只留最新一条。
     */
    static void normalizeCheckinLogs(Context ctx) {
        if (ctx == null) {
            return;
        }
        synchronized (LOG_LOCK) {
            try {
                SharedPreferences p = ctx.getSharedPreferences(PREF,
                        Context.MODE_PRIVATE);
                String before = p.getString(KEY_LOG, "[]");
                JSONArray log = new JSONArray(before);
                String today = Checkins.todayBeijing();
                java.util.List<JSONObject> outList =
                        new java.util.ArrayList<>();
                java.util.Map<String, Integer> idxByGroup =
                        new java.util.HashMap<>();
                for (int i = 0; i < log.length(); i++) {
                    JSONObject e = log.optJSONObject(i);
                    if (e == null) {
                        continue;
                    }
                    JSONObject u = normalizeStoredEntry(e);
                    String[] parts = u.optString("key", "").split("\\|", -1);
                    boolean isToday = parts.length >= 3
                            && today.equals(parts[0]);
                    String gkey = null;
                    if (isToday) {
                        String fam = Checkins.familyOf(parts[1]);
                        String idPart = parts[2];
                        try {
                            String canon = AccountRename.lookupNames(ctx,
                                    fam, java.util.Collections.singleton(idPart));
                            if (canon != null) {
                                idPart = canon;
                            } else if (!u.optString("id", "").isEmpty()) {
                                idPart = u.optString("id", "");
                            }
                        } catch (Throwable ignored) {
                        }
                        gkey = vendorSegNorm(parts[1]) + "|"
                                + idPart.toLowerCase(Locale.US);
                    }
                    Integer oldIdx = gkey == null ? null : idxByGroup.get(gkey);
                    if (oldIdx == null) {
                        if (gkey != null) {
                            idxByGroup.put(gkey, outList.size());
                        }
                        outList.add(u);
                    } else {
                        outList.set(oldIdx, mergeTwoStored(outList.get(oldIdx), u));
                    }
                }
                JSONArray arr = new JSONArray();
                for (JSONObject o : outList) {
                    arr.put(o);
                }
                String after = arr.toString();
                if (!after.equals(before)) {
                    p.edit().putString(KEY_LOG, after).apply();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static JSONObject normalizeStoredEntry(JSONObject e) throws Exception {
        JSONObject u = new JSONObject(e.toString());
        String eo = u.optString("outcome", "");
        if (eo.isEmpty()) {
            eo = inferOutcome(u.optString("text", ""));
        }
        if (eo.isEmpty()) {
            return u;
        }
        double ec = entryCredit(u, eo);
        String msg = u.optString("msg", "");
        String unit = unitHint(u.optString("unit", ""), msg,
                u.optString("text", ""));
        u.put("outcome", eo);
        u.put("credit", ec);
        u.put("unit", unit);
        u.put("kind", CheckinMerge.kindOf(eo, ec));
        String prov = u.optString("prov", "");
        String who = u.optString("who", "");
        if (!prov.isEmpty() || !u.optString("text", "").isEmpty()) {
            u.put("text", buildLogText(prov, who, u.optString("text", ""),
                    eo, ec, msg, unit));
        }
        return u;
    }

    private static JSONObject mergeTwoStored(JSONObject a, JSONObject b) {
        try {
            String oa = a.optString("outcome", "");
            if (oa.isEmpty()) {
                oa = inferOutcome(a.optString("text", ""));
            }
            String ob = b.optString("outcome", "");
            if (ob.isEmpty()) {
                ob = inferOutcome(b.optString("text", ""));
            }
            double ca = entryCredit(a, oa), cb = entryCredit(b, ob);
            CheckinMerge.Result r = CheckinMerge.merge(oa, ca, ob, cb);
            JSONObject src = r.useNewMsg ? b : a;
            String msg = r.useNewMsg ? b.optString("msg", "")
                    : a.optString("msg", "");
            if (msg.isEmpty()) {
                msg = src.optString("msg", "");
            }
            String unit = unitHint(r.useNewMsg
                            ? b.optString("unit", "") : a.optString("unit", ""),
                    msg, src.optString("text", ""));
            String prov = !src.optString("prov", "").isEmpty()
                    ? src.optString("prov", "") : b.optString("prov", "");
            String who = !src.optString("who", "").isEmpty()
                    ? src.optString("who", "") : b.optString("who", "");
            JSONObject out = new JSONObject(b.toString());
            long ts = r.updateTime ? b.optLong("ts") : a.optLong("ts");
            if (CheckinMerge.isDoneGroup(r.outcome)
                    && a.optLong("ts") > 0 && b.optLong("ts") > 0) {
                // 成功时间取当天最早一次，不被后续同步覆盖
                ts = Math.min(a.optLong("ts"), b.optLong("ts"));
            }
            out.put("ts", ts > 0 ? ts : b.optLong("ts"));
            out.put("outcome", r.outcome);
            out.put("credit", r.credit);
            out.put("msg", msg);
            out.put("unit", unit);
            out.put("kind", CheckinMerge.kindOf(r.outcome, r.credit));
            out.put("text", buildLogText(prov, who,
                    src.optString("text", ""), r.outcome, r.credit, msg, unit));
            if (!prov.isEmpty()) {
                out.put("prov", prov);
            }
            if (!who.isEmpty()) {
                out.put("who", who);
            }
            if (!out.has("id") || out.optString("id").isEmpty()) {
                String id = b.optString("id", "");
                if (!id.isEmpty()) {
                    out.put("id", id);
                }
            }
            return out;
        } catch (Exception e) {
            return b;
        }
    }

    /**
     * 这个账号今天在签到日志里的最终 outcome（没有返回 null）。
     * 自动签到队列执行前查：日志里已经 claimed/done 的账号
     * 当天不再触发。
     */
    static String todayOutcome(Context ctx, String vendorKey,
                               String identity) {
        if (ctx == null || identity == null || identity.isEmpty()) {
            return null;
        }
        String vendorId = vendorKey == null ? ""
                : (vendorKey.startsWith("plugin:")
                        ? vendorKey.substring("plugin:".length())
                        : vendorKey.startsWith("relay:")
                                ? vendorKey.substring("relay:".length())
                                : vendorKey);
        String prefix = Checkins.todayBeijing() + "|"
                + Checkins.vendorOf(vendorId).toLowerCase(Locale.US)
                + "|";
        // 这个账号的全部名字变体都查：日志键里存的是哪种读法
        // 都能对上（alias/hash/手机号不对称不漏判已签）。
        java.util.List<String> probe = new java.util.ArrayList<>();
        probe.add(identity);
        String canonical = AccountRename.lookupNames(ctx,
                Checkins.familyOf(vendorKey), probe);
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        ids.add(identity.toLowerCase(Locale.US));
        if (canonical != null) {
            ids.add(canonical.toLowerCase(Locale.US));
            ids.addAll(AccountRename.nameVariants(ctx,
                    Checkins.familyOf(vendorKey), canonical));
        }
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF,
                    Context.MODE_PRIVATE);
            JSONArray log = new JSONArray(p.getString(KEY_LOG, "[]"));
            for (int i = 0; i < log.length(); i++) {
                JSONObject e = log.optJSONObject(i);
                if (e == null) {
                    continue;
                }
                String ek = e.optString("key", "");
                for (String id : ids) {
                    String key = prefix + id;
                    if (key.equals(ek) || ek.startsWith(key + "|")) {
                        String o = e.optString("outcome", "");
                        return o.isEmpty()
                                ? inferOutcome(e.optString("text", ""))
                                : o;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * 旧条目键里存的是这个账号的另一个名字变体（alias/hash/
     * 手机号）时也算同一账号，归并时一起收掉不留两条。
     */
    private static boolean isVariantEntryOf(Context ctx, JSONObject e,
                                            String vendorKey,
                                            String identity,
                                            String today) {
        String ek = e.optString("key", "");
        if (ek.isEmpty()) {
            return false;
        }
        String[] parts = ek.split("\\|", -1);
        if (parts.length < 3 || !today.equals(parts[0])) {
            return false;
        }
        java.util.List<String> probe = new java.util.ArrayList<>();
        probe.add(parts[2]);
        String canonical = AccountRename.lookupNames(ctx,
                Checkins.familyOf(vendorKey), probe);
        return canonical != null
                && canonical.equalsIgnoreCase(identity);
    }

    /** 这条日志是不是这个账号今天的签到条目（含旧版分桶键/无键旧条目）。 */
    private static boolean isEntryOf(JSONObject e, String key, String prov,
                                     String identity, String who,
                                     String today) {
        String ek = e.optString("key", "");
        if (key.equals(ek) || ek.startsWith(key + "|")) {
            return true;
        }
        if (!ek.isEmpty()) {
            return false;
        }
        // 没存键的旧条目：今天的、同供应商、文本里带身份键或账号名
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                "yyyy-MM-dd", Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        if (!today.equals(f.format(new java.util.Date(e.optLong("ts"))))) {
            return false;
        }
        String et = e.optString("text", "");
        return et.startsWith(prov + " · ")
                && ((identity.length() >= 3 && et.contains(identity))
                        || et.contains(" · " + who + " · ")
                        || et.contains(" · " + who + "  "));
    }

    /** 条目是否属于壳子代签的供应商（豆包/小浣熊），看日志键的 vendor 段。 */
    private static boolean shellVendorEntry(JSONObject e) {
        String k = e.optString("key", "");
        String[] parts = k.split("\\|", -1);
        if (parts.length < 3) {
            return false;
        }
        String v = parts[1].toLowerCase(Locale.US);
        return v.contains("doubao") || v.contains("raccoon")
                || v.contains("sensenova") || v.contains("xiaohuanxiong");
    }

    /** 旧条目没存 outcome 时从文本反推（只用于归并旧分桶条目）。 */
    private static String inferOutcome(String text) {
        if (text.contains("签到成功")) {
            return "claimed";
        }
        if (text.contains("已签到")) {
            return "done";
        }
        if (text.contains("需要验证码")) {
            return "captcha";
        }
        if (text.contains("需要手动处理")) {
            return "action_required";
        }
        if (text.contains("需在官方 App 签到")) {
            return "own-app";
        }
        if (text.contains("签到失败")) {
            return "failed";
        }
        if (text.contains("今日无签到活动")) {
            return "inactive";
        }
        if (text.contains("不满足签到条件")) {
            return "ineligible";
        }
        return "";
    }

    private static double inferCredit(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\+\\s*(\\d+(?:\\.\\d+)?)\\s*(亿token|万token|token|积分|额度)")
                .matcher(text);
        if (m.find()) {
            try {
                double v = Double.parseDouble(m.group(1));
                if ("亿token".equals(m.group(2))) {
                    v *= 100000000;
                } else if ("万token".equals(m.group(2))) {
                    v *= 10000;
                }
                return v;
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    /** 当前主题是不是深色（按 surface 亮度判）。 */
    private static boolean isDark(Ui ui) {
        int s = ui.col(M3.SURFACE);
        int lum = (int) (0.299 * ((s >> 16) & 255)
                + 0.587 * ((s >> 8) & 255) + 0.114 * (s & 255));
        return lum < 128;
    }

    /**
     * 到账单位，只认真实来源，不猜：先看核心记录的 unit 字段，
     * 再看插件领取文案 msg 里明写的单位（「获得 1亿token」/
     * 「+100积分」/「获得 50 额度」）。都读不到返回空，显示时
     * 只写数字不标单位——按供应商名或量级猜单位迟早猜错。
     */
    private static String unitOf(String msg, String unit) {
        String u = unit == null ? "" : unit.trim().toLowerCase(Locale.US);
        if (u.contains("token")) {
            return "token";
        }
        if (u.contains("积分") || u.equals("points") || u.equals("point")
                || u.equals("credits") || u.equals("credit")) {
            return "积分";
        }
        if (u.contains("额度") || u.equals("usd") || u.equals("$")
                || u.contains("美元")) {
            return "额度";
        }
        if (!u.isEmpty()) {
            return unit.trim();
        }
        String m = msg == null ? "" : msg.toLowerCase(Locale.US);
        if (m.contains("token")) {
            return "token";
        }
        if (m.contains("积分") || m.contains("points")
                || m.contains("credits")) {
            return "积分";
        }
        if (m.contains("额度") || m.contains("美元") || m.contains("usd")
                || m.contains("$")) {
            return "额度";
        }
        return "";
    }

    /** token 数按中文量级显示：100000000 → 1亿token，1000000 → 100万token。 */
    private static String tokenText(double credit) {
        if (credit >= 100000000) {
            return trimNum(credit / 100000000) + "亿token";
        }
        if (credit >= 10000) {
            return trimNum(credit / 10000) + "万token";
        }
        return numPoints(credit) + "token";
    }

    private static String trimNum(double v) {
        double r = Math.round(v * 100) / 100.0;
        if (r == Math.rint(r)) {
            return String.valueOf((long) r);
        }
        return String.valueOf(r);
    }

    /** 有到账明细就直接显示「+N积分」/「+1亿token」，不再带「成功」二字。 */
    private static String successTag(double credit, String msg,
                                     String unit) {
        String u = unitOf(msg, unit);
        if ("token".equals(u)) {
            return "+" + tokenText(credit);
        }
        if (u.isEmpty()) {
            u = "积分";
        }
        return "+" + numPoints(credit) + u;
    }

    /**
     * 成功带积分的日志文案拆成 {黑色前缀, 绿色「+N积分」}（有积分就不写「成功」）：
     * 新格式「X · Y · 成功+N积分」、旧格式「X · Y · 签到成功，+N 积分 /
     * 已签到，+N 积分」及带方括号的过渡格式都归一。认不出返回 null。
     */
    private static String[] splitCredit(String text, String msg,
                                        String unit) {
        if (text == null) {
            return null;
        }
        java.util.regex.Matcher m = CREDIT_RE.matcher(text);
        if (!m.find()) {
            return null;
        }
        double n;
        try {
            n = Double.parseDouble(m.group(1));
        } catch (Exception e) {
            return null;
        }
        String prefix = text.substring(0, m.start());
        // 过渡格式在「成功」前有 '[', 把它从前缀里去掉
        prefix = prefix.replaceAll("\\s*[\\[【]\\s*$", "");
        // 账号名跟绿色数额之间统一留两个空格（兼容旧的「·」分隔）
        prefix = prefix.replaceAll("\\s*·\\s*$", "");
        prefix = prefix.replaceAll("\\s+$", "");
        prefix = prefix + "  ";
        String shownUnit = m.group(2) == null ? "" : m.group(2);
        if (shownUnit.contains("token") && !shownUnit.equals("token")) {
            // 新文案已是「+1亿token」量级格式，原样显示
            return new String[]{prefix, "+" + numPoints(n) + shownUnit};
        }
        // 存量条目单位以记录里存的 msg/unit 为准：旧版本无条件拼
        // 「积分」，但条目 msg 里插件文案写了 token 的，渲染时纠正
        // 成「+1亿token」；msg 也没写单位的，按原文显示，不猜。
        String realUnit = unitOf(msg, unit);
        if ("token".equals(realUnit)) {
            return new String[]{prefix, "+" + tokenText(n)};
        }
        if (!realUnit.isEmpty()) {
            return new String[]{prefix, "+" + numPoints(n) + realUnit};
        }
        if (shownUnit.isEmpty()) {
            shownUnit = "积分";
        }
        return new String[]{prefix, "+" + numPoints(n) + shownUnit};
    }

    // 关键词可有可无：新文案只有「+N积分」/「+1亿token」，旧文案带
    // 「签到成功/已签到/已签过/成功」；token 量级文案（亿/万）原样保留
    private static final java.util.regex.Pattern CREDIT_RE =
            java.util.regex.Pattern.compile(
                    "(?:签到成功|已签到|已签过|成功)?\\s*[，,]?\\s*"
                            + "(?:\\[|【)?\\s*\\+\\s*([0-9]+(?:\\.[0-9]+)?)"
                            + "(?:\\s*(亿token|万token|token|积分|额度))?\\s*"
                            + "(?:\\]|】)?\\s*$");

    private static String outcomeText(String outcome, double credit,
                                      String msg, String unit) {
        switch (outcome) {
            case "claimed":
                return credit > 0 ? successTag(credit, msg, unit) : "签到成功";
            case "done":
                return credit > 0 ? successTag(credit, msg, unit) : "已签到";
            case "captcha":
                return "需要验证码，未领取";
            case "action_required":
                return "需要手动处理" + (msg == null || msg.isEmpty()
                        ? "" : "：" + brief(msg));
            case "own-app":
                return "需在官方 App 签到";
            case "failed":
                return "签到失败" + (msg == null || msg.isEmpty()
                        ? "" : "：" + brief(msg)) + "(等待重试)";
            case "inactive":
                return "今日无签到活动";
            case "ineligible":
                return "不满足签到条件";
            default:
                return "签到状态：" + outcome;
        }
    }

    /**
     * 删掉今天误记的条目（插件根本没提供签到能力却被记了成功/无活动）。
     * 按供应商显示名前缀匹配，只删今天的。
     */
    static void purgeTodayByProvider(Context ctx,
                                     java.util.Set<String> provNames) {
        synchronized (LOG_LOCK) {
            purgeTodayByProviderLocked(ctx, provNames);
        }
    }

    /** 判定一条今日日志是否保留：vendorPart 为条目 key 里的供应商段（如 plugin:muse-ai / workbuddy）。 */
    interface EntryKeeper {
        boolean keep(String vendorPart, JSONObject e);
    }

    /**
     * 按条目 key 的 vendor 段清掉今天不该有的条目。返回不保留才删；过滤条件由
     * 调用方（Checkins）按能力表判定，Shell 原生存储只负责安全读写。
     */
    static void purgeTodayByFilter(Context ctx, EntryKeeper keeper) {
        if (ctx == null || keeper == null) {
            return;
        }
        synchronized (LOG_LOCK) {
            try {
                SharedPreferences p = ctx.getSharedPreferences(PREF,
                        Context.MODE_PRIVATE);
                JSONArray log = new JSONArray(p.getString(KEY_LOG, "[]"));
                JSONArray out = new JSONArray();
                String today = Checkins.todayBeijing();
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd", Locale.US);
                f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
                boolean changed = false;
                for (int i = 0; i < log.length(); i++) {
                    JSONObject e = log.optJSONObject(i);
                    if (e == null) {
                        continue;
                    }
                    boolean isToday = today.equals(
                            f.format(new java.util.Date(e.optLong("ts"))));
                    if (isToday) {
                        String[] parts = e.optString("key", "").split("\\|", -1);
                        String vp = parts.length >= 2 ? parts[1] : "";
                        if (!keeper.keep(vp, e)) {
                            changed = true;
                            continue;
                        }
                    }
                    out.put(e);
                }
                if (changed) {
                    p.edit().putString(KEY_LOG, out.toString()).apply();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void purgeTodayByProviderLocked(
            Context ctx, java.util.Set<String> provNames) {
        if (ctx == null || provNames == null || provNames.isEmpty()) {
            return;
        }
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF,
                    Context.MODE_PRIVATE);
            JSONArray log = new JSONArray(p.getString(KEY_LOG, "[]"));
            JSONArray out = new JSONArray();
            String today = Checkins.todayBeijing();
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                    "yyyy-MM-dd", Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
            boolean changed = false;
            for (int i = 0; i < log.length(); i++) {
                JSONObject e = log.optJSONObject(i);
                if (e == null) {
                    continue;
                }
                boolean isToday = today.equals(
                        f.format(new java.util.Date(e.optLong("ts"))));
                String et = e.optString("text", "");
                boolean drop = false;
                // 壳子代签（豆包/小浣熊）真签到带到账数的条目
                // 永不 purge：能力门控误判（id 写法对不上）也不能
                // 把 +N 抹成「已签到」。普通插件没签到能力时，
                // 误记的「+N」该删就删（如旧版 CloudBase +100）。
                boolean keepClaimed = CheckinMerge.isDoneGroup(
                        e.optString("outcome", ""))
                        && CheckinMerge.trustedCredit(
                        e.optString("outcome", ""),
                        e.optDouble("credit", 0)) > 0
                        && shellVendorEntry(e);
                if (isToday && !keepClaimed) {
                    for (String name : provNames) {
                        if (!name.isEmpty()
                                && (et.startsWith(name + " · ")
                                        || et.startsWith(name + "  "))) {
                            drop = true;
                            break;
                        }
                    }
                }
                if (drop) {
                    changed = true;
                } else {
                    out.put(e);
                }
            }
            if (changed) {
                p.edit().putString(KEY_LOG, out.toString()).apply();
            }
        } catch (Exception ignored) {
        }
    }

    private static String brief(String s) {
        String m = s == null ? "" : s.replace('\n', ' ').replace('\r', ' ')
                .replaceAll("\\s+", " ").trim();
        return m.length() > 80 ? m.substring(0, 80) + "…" : m;
    }

    static void log(Context ctx, String kind, String text, long ms) {
        log(ctx, kind, text, ms, null);
    }

    /** 记一条日志。kind: ok/fail/info/credit，key 为签到去重键（可空）。 */
    static void log(Context ctx, String kind, String text, long ms,
                    String key) {
        synchronized (LOG_LOCK) {
            logLocked(ctx, kind, text, ms, key);
        }
    }

    private static void logLocked(Context ctx, String kind, String text,
                                  long ms, String key) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF,
                    Context.MODE_PRIVATE);
            JSONArray old = new JSONArray(p.getString(KEY_LOG, "[]"));
            JSONArray out = new JSONArray();
            JSONObject e = new JSONObject();
            e.put("ts", System.currentTimeMillis());
            e.put("kind", kind);
            e.put("text", text);
            e.put("ms", ms);
            if (key != null) {
                e.put("key", key);
            }
            out.put(e);
            long cutoff = System.currentTimeMillis()
                    - p.getInt(KEY_KEEP_DAYS, 7) * 24L * 3600 * 1000;
            for (int i = 0; i < old.length() && out.length() < MAX_KEEP; i++) {
                JSONObject o = old.optJSONObject(i);
                if (o != null && o.optLong("ts") >= cutoff) {
                    out.put(o);
                }
            }
            p.edit().putString(KEY_LOG, out.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private static void prune() {
        JSONArray log = readLog();
        long cutoff = System.currentTimeMillis()
                - keepDays() * 24L * 3600 * 1000;
        JSONArray out = new JSONArray();
        for (int i = 0; i < log.length(); i++) {
            JSONObject o = log.optJSONObject(i);
            if (o != null && o.optLong("ts") >= cutoff) {
                out.put(o);
            }
        }
        prefs().edit().putString(KEY_LOG, out.toString()).apply();
    }

    private static String fmtTime(long ts) {
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new Date(ts));
    }

    private static String logText() {
        StringBuilder sb = new StringBuilder();
        JSONArray log = readLog();
        for (int i = 0; i < log.length(); i++) {
            JSONObject e = log.optJSONObject(i);
            if (e == null) {
                continue;
            }
            sb.append(fmtTime(e.optLong("ts"))).append(' ')
                    .append(e.optString("text", ""));
            long ms = e.optLong("ms", -1);
            if (ms >= 0) {
                sb.append(' ').append(ms).append("ms");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static void exportLog() {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, "签到日志");
        i.putExtra(Intent.EXTRA_TEXT, logText());
        act.startActivity(Intent.createChooser(i, "导出日志"));
    }
}
