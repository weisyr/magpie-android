package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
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
    private static final String KEY_SEEN = "log_seen";
    private static final String KEY_KEEP_DAYS = "keep_days";
    private static final int MAX_KEEP = 5000;
    private static final int MAX_SHOW = 200;

    private static Activity act;
    private static Ui ui;
    private static LinearLayout body;
    private static int tab; // 0 积分使用 1 签到记录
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
        // 顶部标签：积分使用 / 签到记录
        LinearLayout tags = ui.row();
        tags.setBackground(ui.card(999));
        tags.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        LinearLayout.LayoutParams tlp0 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp0.setMargins(0, 0, 0, ui.dp(12));
        tags.setLayoutParams(tlp0);
        tagViews.clear();
        String[] names = {"积分使用", "签到记录"};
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

    /** 积分使用：读核心请求账本，按账号真实记录消耗。 */
    private static void renderPoints() {
        subView.setText("读自 Magpie 核心请求账本 · 今日");
        body.removeAllViews();
        body.addView(ui.text("正在读取积分使用记录…", 12.5f,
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
                for (java.util.Map.Entry<String, long[]> en
                        : byAcct.entrySet()) {
                    LinearLayout row = ui.row();
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(0, ui.dp(7), 0, ui.dp(7));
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
        LinearLayout card = SheetKit.whiteCard(act, ui);
        card.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6));
        int show = Math.min(log.length(), MAX_SHOW);
        for (int i = 0; i < show; i++) {
            JSONObject e = log.optJSONObject(i);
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
            // 有 +积分 的记录整行淡绿色（旧条目按文本识别，同样上色）
            boolean creditEntry = "credit".equals(kind)
                    || entryText.matches("(?s).*\\+\\s*\\d.*积分.*");
            int color = creditEntry ? M3.TERTIARY
                    : "ok".equals(kind) ? M3.ON_SURFACE
                    : "fail".equals(kind) ? M3.ERROR : M3.PRIMARY;
            TextView text = ui.text(entryText, 13, color, false);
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

    /** 这个 key 今天记过没有（记过 true）。顺手把过期天的记录清掉。 */
    private static boolean seenToday(Context ctx, String key) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF,
                    Context.MODE_PRIVATE);
            JSONObject seen = new JSONObject();
            String raw = p.getString(KEY_SEEN, "");
            if (raw != null && !raw.isEmpty()) {
                try {
                    seen = new JSONObject(raw);
                } catch (Exception ignored) {
                }
            }
            String today = Checkins.todayBeijing();
            JSONObject keep = new JSONObject();
            java.util.Iterator<String> it = seen.keys();
            boolean hit = false;
            while (it.hasNext()) {
                String k = it.next();
                if (!k.startsWith(today + "|")) {
                    continue;
                }
                keep.put(k, 1);
                if (k.equals(key)) {
                    hit = true;
                }
            }
            if (!hit) {
                keep.put(key, 1);
                p.edit().putString(KEY_SEEN, keep.toString()).apply();
            } else if (keep.length() != seen.length()) {
                p.edit().putString(KEY_SEEN, keep.toString()).apply();
            }
            return hit;
        } catch (Throwable t) {
            return false;
        }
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
     * 账号级签到记录：一条一行，「供应商名 · 账号名 · 动作/状态」。
     * 例：「商汤小浣熊 · 蚊子 · 签到成功，+300 积分」。
     *
     * <p>账号名由调用方按「人为重命名（alias）优先」解析好再传进来；
     * 去重按账号身份键（accountKey，如 checkinKey 后半段）而不是显示名，
     * 改名或重启后重新对名都不会把同一条成功记录记第二遍。
     * claimed 与 done 是同一件事（今天签到了），合并去重：先记到的
     * 那条（通常带 +积分）留下，后来的「已签过」不再刷一条。
     *
     * @param credit 领取到的积分（不知道传 0，绝不编数）
     */
    static void account(Context ctx, String vendorKey, String providerName,
                        String accountKey, String user,
                        String outcome, double credit, String msg) {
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
        String bucket = ("claimed".equals(outcome) || "done".equals(outcome))
                ? "done" : outcome;
        // 去重键大小写不敏感：ZCode/zcode 两种写法同一账号只记一条
        String key = Checkins.todayBeijing() + "|"
                + Checkins.vendorOf(vendorKey == null ? ""
                        : vendorKey.startsWith("plugin:")
                                ? vendorKey.substring("plugin:".length())
                                : vendorKey).toLowerCase(Locale.US)
                + "|" + identity.toLowerCase(Locale.US) + "|" + bucket;
        boolean seen = seenToday(ctx, key);
        // 账号名与供应商名/供应商 id 重复时不写两遍（omniai · omniai）
        String vendorId = vendorKey == null ? ""
                : vendorKey.startsWith("plugin:")
                        ? vendorKey.substring("plugin:".length())
                        : vendorKey;
        boolean dupWho = who.equalsIgnoreCase(prov)
                || who.equalsIgnoreCase(vendorId)
                || who.equalsIgnoreCase(
                        Checkins.vendorOf(vendorId));
        String prefix = dupWho ? prov + " · " : prov + " · " + who + " · ";
        String kind = "info";
        String text;
        switch (outcome) {
            case "claimed":
                kind = credit > 0 ? "credit" : "ok";
                text = prefix + "签到成功"
                        + (credit > 0 ? "，+" + numPoints(credit) + " 积分" : "");
                break;
            case "done":
                kind = credit > 0 ? "credit" : "ok";
                text = prefix + "已签到"
                        + (credit > 0 ? "，+" + numPoints(credit) + " 积分" : "");
                break;
            case "captcha":
                kind = "fail";
                text = prefix + "需要验证码，未领取";
                break;
            case "action_required":
                kind = "fail";
                text = prefix + "需要手动处理"
                        + (msg == null || msg.isEmpty() ? "" : "：" + brief(msg));
                break;
            case "own-app":
                kind = "fail";
                text = prefix + "需在官方 App 签到";
                break;
            case "failed":
                kind = "fail";
                text = prefix + "签到失败"
                        + (msg == null || msg.isEmpty() ? "" : "：" + brief(msg));
                break;
            case "inactive":
                text = prefix + "今日无签到活动";
                break;
            case "ineligible":
                text = prefix + "不满足签到条件";
                break;
            default:
                text = prefix + "签到状态：" + outcome;
                break;
        }
        if (seen) {
            // 今天已记过：不重复记，但把旧条目的名字原地修正
            // （内部键 → 重命名账号名、插件名 → 具体供应商名）。
            upgradeEntry(ctx, key, identity, who, kind, text);
            return;
        }
        log(ctx, kind, text, -1, key);
    }

    /**
     * 原地修正今天已有的同一条记录：按去重键找，旧条目没存键的
     * 按身份键/账号名出现在文本里找。只改文本和颜色，时间不动。
     */
    private static void upgradeEntry(Context ctx, String key,
                                     String identity, String who,
                                     String kind, String text) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF,
                    Context.MODE_PRIVATE);
            JSONArray log = new JSONArray(p.getString(KEY_LOG, "[]"));
            String today = Checkins.todayBeijing();
            for (int i = 0; i < log.length(); i++) {
                JSONObject e = log.optJSONObject(i);
                if (e == null) {
                    continue;
                }
                String ek = e.optString("key", "");
                boolean match = key.equals(ek);
                if (!match && ek.isEmpty()) {
                    // 旧条目：今天的、文本里带身份键或账号名
                    String et = e.optString("text", "");
                    java.text.SimpleDateFormat f =
                            new java.text.SimpleDateFormat(
                                    "yyyy-MM-dd", Locale.US);
                    f.setTimeZone(java.util.TimeZone
                            .getTimeZone("Asia/Shanghai"));
                    boolean isToday = today.equals(
                            f.format(new java.util.Date(e.optLong("ts"))));
                    match = isToday && ((identity.length() >= 3
                            && et.contains(identity))
                            || et.contains(" · " + who + " · "));
                }
                if (match) {
                    if (!text.equals(e.optString("text", ""))) {
                        e.put("text", text);
                        e.put("kind", kind);
                    }
                    e.put("key", key);
                    p.edit().putString(KEY_LOG, log.toString()).apply();
                    return;
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * 删掉今天误记的条目（插件根本没提供签到能力却被记了成功/无活动）。
     * 按供应商显示名前缀匹配，只删今天的。
     */
    static void purgeTodayByProvider(Context ctx,
                                     java.util.Set<String> provNames) {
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
                if (isToday) {
                    for (String name : provNames) {
                        if (!name.isEmpty()
                                && et.startsWith(name + " · ")) {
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
