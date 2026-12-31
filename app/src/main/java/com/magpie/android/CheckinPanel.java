package com.magpie.android;

import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 「签到状态检查」面板：列出能签到的供应商，今天未签的醒目显示，支持单条/全部补签。
 * 只补「今天」这一签（上游不接受补历史）。
 */
final class CheckinPanel {

    private CheckinPanel() {
    }

    static void show(final NativeHome host) {
        final Ui ui = host.ui;
        final LinearLayout summaryBox = ui.column();
        final LinearLayout listBox = ui.column();
        SheetPanel.show(host, ui, "签到状态检查",
                (list, dlg) -> {
                    list.addView(summaryBox);
                    ScrollView sc = new ScrollView(host);
                    sc.setVerticalScrollBarEnabled(false);
                    sc.addView(listBox, new ScrollView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    list.addView(sc, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(360)));
                });

        final JSONObject[] stateRef = {null};
        final JSONObject[] provRef = {null};
        final JSONArray[] quotasRef = {null};
        final Map<String, String> errs = new java.util.LinkedHashMap<>();
        final Runnable[] renderRef = new Runnable[1];

        listBox.addView(ui.text("正在读取…", 12, M3.ON_SURFACE_VARIANT, false));

        renderRef[0] = () -> {
            try {
                listBox.removeAllViews();
                summaryBox.removeAllViews();
                JSONObject state = stateRef[0];
                if (state == null) {
                    listBox.addView(ui.text("读不到签到状态。", 12, M3.ON_SURFACE_VARIANT, false));
                    return;
                }
                List<String> pids = collectPids(state, provRef[0],
                        quotasRef[0]);
                int due = 0, done = 0, off = 0;
                for (String pid : pids) {
                    String st = safeStatus(state, pid);
                    if (isOff(state, pid)) {
                        off++;
                    } else if ("done".equals(st)) {
                        done++;
                    } else if (actionable(st) && Checkins.hasAccounts(state, pid)) {
                        due++;
                    }
                }
                // 顶部汇总 + 全部补签
                LinearLayout srow = new LinearLayout(host);
                srow.setOrientation(LinearLayout.HORIZONTAL);
                srow.setGravity(Gravity.CENTER_VERTICAL);
                TextView sum = ui.text("今天未签 " + due + " 家 · 已签 " + done + " 家 · 已停用 " + off + " 家",
                        12, M3.ON_SURFACE_VARIANT, false);
                srow.addView(sum, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                final int fdue = due;
                LinearLayout allBtn = ui.actionButton(0, "全部补签", 0, true);
                allBtn.setOnClickListener(v -> {
                    if (fdue <= 0) {
                        return;
                    }
                    allBtn.setEnabled(false);
                    ui.setActionEnabled(allBtn, false);
                    new Thread(() -> {
                        int ok = 0, bad = 0;
                        List<String> duePids = new ArrayList<>();
                        JSONObject st0 = stateRef[0];
                        for (String pid : collectPids(st0, provRef[0],
                                quotasRef[0])) {
                            if (!isOff(st0, pid) && actionable(safeStatus(st0, pid))
                                    && Checkins.hasAccounts(st0, pid)) {
                                duePids.add(pid);
                            }
                        }
                        for (String pid : duePids) {
                            if (Checkins.isDoubao(pid)) {
                                // 豆包走壳的隐藏 WebView 点卡片
                                // （读保管库 cookie，不弹网页）
                                if (claimDoubaoBlocking(host)) {
                                    ok++;
                                    errs.remove(pid);
                                } else {
                                    bad++;
                                    errs.put(pid, "豆包签到未成功，详见签到记录");
                                }
                                continue;
                            }
                            if (Checkins.isRaccoon(pid)) {
                                // 小浣熊走壳的隐藏 WebView 领取（不弹网页）
                                if (claimRaccoonBlocking(host)) {
                                    ok++;
                                    errs.remove(pid);
                                } else {
                                    bad++;
                                    errs.put(pid, "小浣熊领取未成功，详见签到记录");
                                }
                                continue;
                            }
                            JSONObject[] out = {stateRef[0]};
                            String err = Checkins.checkinNow(host, pid, out);
                            if (err == null) {
                                ok++;
                                stateRef[0] = out[0];
                            } else {
                                bad++;
                                errs.put(pid, err);
                                AppTrace.add("ui", "checkin all " + pid + " !! " + err);
                            }
                        }
                        // 领完重读一次 state，别拿旧快照重画
                        JSONObject stNow = Checkins.fetchState(host);
                        if (stNow != null) {
                            stateRef[0] = stNow;
                        }
                        final int fo = ok, fb = bad;
                        host.post(() -> {
                            renderRef[0].run();
                            android.widget.Toast.makeText(host, "成功 " + fo + " 家，失败 " + fb + " 家",
                                    android.widget.Toast.LENGTH_LONG).show();
                        });
                    }, "magpie-checkin-all").start();
                });
                srow.addView(allBtn);
                summaryBox.addView(srow);

                if (pids.isEmpty()) {
                    listBox.addView(ui.text("没有可签到的供应商。", 12, M3.ON_SURFACE_VARIANT, false));
                    return;
                }

                for (final String pid : pids) {
                    try {
                        listBox.addView(buildRow(host, ui, state, provRef[0], pid, errs, renderRef,
                                stateRef));
                    } catch (Throwable t) {
                        AppTrace.add("ui", "checkin row " + pid + " !! " + t.getClass().getSimpleName());
                    }
                }
            } catch (Throwable t) {
                AppTrace.add("ui", "checkin render !! " + t.getClass().getSimpleName());
            }
        };

        host.bg(() -> {
            try {
                JSONObject st = Checkins.fetchState(host);
                if (st == null) {
                    host.post(() -> {
                        listBox.removeAllViews();
                        summaryBox.removeAllViews();
                        listBox.addView(ui.text("网关未运行，先启动网关。", 12,
                                M3.ON_SURFACE_VARIANT, false));
                    });
                    return;
                }
                MagpieApi.Result pr = MagpieApi.providersLast(host);
                // 额度全失败的供应商不进签到名单（与主页同口径）
                MagpieApi.Result qr = MagpieApi.quotas(host,
                        MagpieApi.READ_MS);
                final JSONArray quotas = qr.ok() ? qr.array() : null;
                final JSONObject state = st;
                disk = Checkins.diskRecords(host);
                Checkins.syncCheckinLogs(host);
                final JSONObject prov = pr.ok() ? pr.json() : null;
                host.post(() -> {
                    stateRef[0] = state;
                    provRef[0] = prov;
                    quotasRef[0] = quotas;
                    renderRef[0].run();
                });
            } catch (Throwable t) {
                AppTrace.add("ui", "checkin load !! " + t.getClass().getSimpleName());
                host.post(() -> {
                    listBox.removeAllViews();
                    listBox.addView(ui.text("读取失败。", 12, M3.ON_SURFACE_VARIANT, false));
                });
            }
        });
    }

    private static View buildRow(final NativeHome host, final Ui ui, JSONObject state,
                                 JSONObject prov, final String pid, final Map<String, String> errs,
                                 final Runnable[] renderRef, final JSONObject[] stateRef) {
        LinearLayout item = ui.column();
        item.setBackground(ui.card(18));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.bottomMargin = ui.dp(8);
        item.setLayoutParams(ilp);
        item.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));

        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        item.addView(row);

        String name = displayName(pid, prov);
        TextView nameView = ui.text(name, 14.5f, M3.ON_SURFACE, true);
        nameView.setSingleLine(true);
        nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(nameView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        boolean off = isOff(state, pid);
        boolean noAcct = !Checkins.hasAccounts(state, pid);
        String st = safeStatus(state, pid);
        final String[] statusText = new String[1];
        int role = M3.ON_SURFACE_VARIANT;

        if (off) {
            statusText[0] = "已停用";
        } else if (noAcct) {
            statusText[0] = "无账号";
        } else if ("done".equals(st)) {
            String at = doneAt(state, pid);
            statusText[0] = at.isEmpty() ? "已签" : "已签 " + at;
        } else if ("due".equals(st)) {
            statusText[0] = "今天未签";
            role = M3.PRIMARY;
        } else {
            statusText[0] = "无记录 · 可补签";
        }

        final TextView statusView = ui.text(statusText[0], 12, role, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.rightMargin = ui.dp(8);
        row.addView(statusView, slp);

        if (!off && !noAcct && actionable(st)) {
            final LinearLayout btn = ui.actionButton(0, "补签", 0, true);
            btn.setOnClickListener(v -> {
                ui.setActionEnabled(btn, false);
                if (Checkins.isDoubao(pid)) {
                    // 壳自己用隐藏 WebView 签（读保管库 cookie）；
                    // 保管库读不到/cookie 失效时打开壳内登录兜底
                    DoubaoClaim.claimManualAll(host, (outcome, msg) ->
                            host.bg(() -> {
                        JSONObject stNow = Checkins.fetchState(host);
                        host.post(() -> {
                            if (stNow != null) {
                                stateRef[0] = stNow;
                            }
                            if ("claimed".equals(outcome)
                                    || "done".equals(outcome)) {
                                errs.remove(pid);
                                android.widget.Toast.makeText(host,
                                        "已签到",
                                        android.widget.Toast
                                                .LENGTH_SHORT).show();
                            } else if ("action_required"
                                    .equals(outcome)) {
                                errs.put(pid, msg);
                                DoubaoClaim.openLogin(host);
                            } else {
                                errs.put(pid, "签到未成功：" + msg);
                            }
                            renderRef[0].run();
                        });
                    }));
                    return;
                }
                if (Checkins.isRaccoon(pid)) {
                    // 壳自己用隐藏 WebView 领，不弹网页界面
                    XhxClaim.claimSilent(host, (ok, msg) -> host.bg(() -> {
                        JSONObject stNow = Checkins.fetchState(host);
                        host.post(() -> {
                            if (stNow != null) {
                                stateRef[0] = stNow;
                            }
                            if (ok) {
                                errs.remove(pid);
                                android.widget.Toast.makeText(host, "已领取",
                                        android.widget.Toast.LENGTH_SHORT).show();
                            } else {
                                errs.put(pid, "领取未成功，详见签到记录");
                            }
                            renderRef[0].run();
                        });
                    }));
                    return;
                }
                host.bg(() -> {
                    JSONObject[] out = {stateRef[0]};
                    String err = Checkins.checkinNow(host, pid, out);
                    host.post(() -> {
                        if (err == null) {
                            stateRef[0] = out[0];
                            errs.remove(pid);
                            android.widget.Toast.makeText(host, "已补签",
                                    android.widget.Toast.LENGTH_SHORT).show();
                        } else {
                            errs.put(pid, err);
                            AppTrace.add("ui", "checkin " + pid + " !! " + err);
                        }
                        renderRef[0].run();
                    });
                });
            });
            row.addView(btn);
        }

        if (Checkins.isDoubao(pid) && !noAcct) {
            // 兜底入口：保管库 cookie 失效/读不到时在壳内登录一次。
            // 平时静默签读保管库，这个按钮不用点。
            final LinearLayout loginBtn =
                    ui.actionButton(0, "登录", 1, true);
            LinearLayout.LayoutParams lbp = new LinearLayout
                    .LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lbp.leftMargin = ui.dp(6);
            loginBtn.setLayoutParams(lbp);
            loginBtn.setOnClickListener(v ->
                    DoubaoClaim.openLogin(host));
            row.addView(loginBtn);
        }

        String err = errs.get(pid);
        if (err != null && !err.isEmpty()) {
            TextView e = ui.text(err, 12, M3.ERROR, false);
            e.setPadding(0, ui.dp(2), 0, 0);
            item.addView(e);
        }
        return item;
    }

    /** 在后台线程等豆包静默签到的结果（DoubaoClaim 要在主线程跑 WebView）。 */
    private static boolean claimDoubaoBlocking(final NativeHome host) {
        final boolean[] ok = {false};
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        host.post(() -> DoubaoClaim.claimManualAll(host,
                (outcome, msg) -> {
                    ok[0] = "claimed".equals(outcome)
                            || "done".equals(outcome);
                    latch.countDown();
                }));
        try {
            // 保管库多账号逐个签，每账号最长约 75 秒
            latch.await(600, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            return false;
        }
        return ok[0];
    }

    /** 在后台线程等小浣熊静默领取的结果（XhxClaim 要在主线程跑 WebView）。 */
    private static boolean claimRaccoonBlocking(final NativeHome host) {
        final boolean[] ok = {false};
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        host.post(() -> XhxClaim.claimSilent(host, (good, msg) -> {
            ok[0] = good;
            latch.countDown();
        }));
        try {
            latch.await(240, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            return false;
        }
        return ok[0];
    }

    private static List<String> collectPids(JSONObject state, JSONObject prov,
                                            JSONArray quotas) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        try {
            for (String[] b : Checkins.BUILTIN) {
                set.add(b[0]);
            }
            JSONArray ps = state.optJSONArray("checkinPlugins");
            if (ps != null) {
                for (int i = 0; i < ps.length(); i++) {
                    JSONObject p = NativeData.at(ps, i);
                    if (p != null) {
                        String id = NativeData.str(p, "id", "");
                        if (!id.isEmpty()) {
                            set.add(id);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            AppTrace.add("ui", "checkin pids !! " + t.getClass().getSimpleName());
        }
        java.util.Set<String> failedOnly =
                Checkins.quotaFailedOnlyVendors(quotas);
        List<String> out = new ArrayList<>();
        for (String pid : set) {
            try {
                if (failedOnly.contains(Checkins.vendorOf(pid))) {
                    continue;
                }
                if (Checkins.providerOff(prov, pid)) {
                    // 用户已关闭的供应商不进签到名单
                    continue;
                }
                if (Checkins.isCheckinVendor(state, pid)) {
                    out.add(pid);
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static String displayName(String pid, JSONObject prov) {
        for (int i = 0; i < Checkins.BUILTIN.length; i++) {
            if (Checkins.BUILTIN[i][0].equals(Checkins.vendorOf(pid))) {
                return Checkins.VENDOR_TITLES[i];
            }
        }
        if (prov != null) {
            JSONArray arr = NativeData.arr(prov, "providers");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = NativeData.at(arr, i);
                if (p != null && pid.equals(NativeData.str(p, "id", ""))) {
                    String n = NativeData.str(p, "name", "");
                    if (!n.isEmpty()) {
                        return n;
                    }
                }
            }
        }
        return pid;
    }

    /** 内核落盘的签到记录（plugin-checkin.json）；做成「今天谁签了」的唯一可信来源 */
    private static JSONObject disk = null;

    /** 未签或没记录都允许补一次（记录缺失时给用户自救入口） */
    private static boolean actionable(String st) {
        return "due".equals(st) || "none".equals(st);
    }

    private static String safeStatus(JSONObject state, String pid) {
        try {
            String d = Checkins.diskStatus(disk, pid);
            if (d != null) {
                return d;
            }
        } catch (Throwable ignored) {
        }

        try {
            return Checkins.statusOf(state, pid);
        } catch (Throwable t) {
            return "none";
        }
    }

    /** 今天已签的时间（尽力取；取不到返回空串）。 */
    private static String doneAt(JSONObject state, String pid) {
        try {
            String da = Checkins.diskAt(disk, pid);
            if (da != null && !da.isEmpty()) {
                return da;
            }
            String vendor = Checkins.vendorOf(pid);
            String api = Checkins.builtinApi(vendor);
            String today = Checkins.todayBeijing();
            JSONArray arr = null;
            if (api != null) {
                for (String[] b : Checkins.BUILTIN) {
                    if (b[0].equals(api)) {
                        arr = state.optJSONArray(b[1]);
                    }
                }
            } else {
                JSONArray ps = state.optJSONArray("checkinPlugins");
                if (ps != null) {
                    String id = vendor.substring("plugin:".length());
                    for (int i = 0; i < ps.length(); i++) {
                        JSONObject pc = NativeData.at(ps, i);
                        if (pc != null && id.equals(NativeData.str(pc, "id", ""))) {
                            arr = pc.optJSONArray("checkins");
                            break;
                        }
                    }
                }
            }
            if (arr == null) {
                return "";
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject c = NativeData.at(arr, i);
                if (c == null) {
                    continue;
                }
                if (today.equals(NativeData.str(c, "day", ""))
                        && Checkins.isDoneOutcome(NativeData.str(c, "outcome", ""))
                        && !NativeData.flag(c, "again")) {
                    String at = NativeData.str(c, "at", "");
                    if (at.isEmpty()) {
                        return "";
                    }
                    return at.indexOf('T') > 0 ? NativeData.clock(at) : at;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** settings.checkinOff 命中 vendor|account（JSONObject 键或数组字符串）。 */
    private static boolean isOff(JSONObject state, String pid) {
        try {
            JSONObject st = state.optJSONObject("settings");
            if (st == null) {
                return false;
            }
            String vendor = Checkins.vendorOf(pid);
            Object off = st.opt("checkinOff");
            if (off instanceof JSONObject) {
                JSONObject o = (JSONObject) off;
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (k.startsWith(vendor + "|") && o.optBoolean(k, false)) {
                        return true;
                    }
                }
            } else if (off instanceof JSONArray) {
                JSONArray a = (JSONArray) off;
                for (int i = 0; i < a.length(); i++) {
                    if (String.valueOf(a.opt(i)).startsWith(vendor + "|")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
