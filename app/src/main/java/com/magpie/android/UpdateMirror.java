package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 更新源（下载镜像）选择 + 连通性测试的共用 UI 工具。
 *
 * <p>UpdateActivity（更新页的「更换更新源」）和 UpdateSettingsActivity（更新设置里的镜像）
 * 共用同一套列表对话框与测量逻辑，避免两处分叉。选中即写 {@link Prefs#setShellMirror}，
 * 两边用同一个 key，保证一致。列表末尾有「自定义…」可输入任意 http(s) 前缀。
 */
final class UpdateMirror {

    private UpdateMirror() {
    }

    /** 弹出镜像列表：点一行=选用并写 Prefs；每行右侧「测」=后台探测并回填 HTTP码/耗时；末尾「自定义…」。 */
    static void showPicker(final Activity act, final Runnable onPicked) {
        final Ui ui = new Ui(act);
        final List<String> prefixes = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        for (int i = 0; i < ShellUpdater.MIRROR_PREFIXES.length; i++) {
            prefixes.add(ShellUpdater.MIRROR_PREFIXES[i]);
            names.add(ShellUpdater.MIRROR_NAMES[i]);
        }
        for (String p : Prefs.shellCustomMirrors(act)) {
            prefixes.add(p);
            names.add(p);
        }

        final String[] curRef = {Prefs.shellMirror(act)};
        final List<TextView> nameViews = new ArrayList<>();
        final List<String> baseNames = new ArrayList<>();
        final TextView[] customLabelRef = new TextView[1];

        SheetPanel.show(act, ui, act.getString(R.string.shell_mirror_dialog_title),
                (list, dlg) -> {
                    LinearLayout card = SheetKit.whiteCard(act, ui);
                    for (int i = 0; i < names.size(); i++) {
                        final String name = names.get(i);
                        final String prefix = prefixes.get(i);
                        if (i > 0) {
                            card.addView(SheetKit.divider(act, ui));
                        }

                        LinearLayout row = ui.row();
                        ui.clickable(row, ui.round(0x00000000, 12));
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
                        row.addView(Pastel.iconBox(act, ui, R.drawable.ic_server,
                                        Pastel.hueFor(name), 30, 15),
                                new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));

                        LinearLayout texts = ui.column();
                        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        tlp.leftMargin = ui.dp(11);
                        row.addView(texts, tlp);
                        boolean isCur = (curRef[0] == null ? "" : curRef[0]).equals(prefix);
                        TextView nameView = ui.text(isCur ? (name + "  ✓") : name,
                                14.5f, M3.ON_SURFACE, isCur);
                        nameView.setSingleLine(true);
                        nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        texts.addView(nameView);
                        nameViews.add(nameView);
                        baseNames.add(name);
                        final TextView resultView = ui.text("", 12,
                                M3.ON_SURFACE_VARIANT, false);
                        resultView.setSingleLine(true);
                        texts.addView(resultView);

                        final TextView test = ui.textColor(
                                act.getString(R.string.update_mirror_test), 12,
                                ui.col(M3.ON_PRIMARY_CONTAINER), true);
                        ui.noWrap(test);
                        test.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 999));
                        test.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
                        test.setClickable(true);
                        LinearLayout.LayoutParams testLp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                        testLp.leftMargin = ui.dp(8);
                        row.addView(test, testLp);
                        test.setOnClickListener(v -> {
                            resultView.setText(R.string.update_testing);
                            test.setEnabled(false);
                            probeAsync(act, prefix, res -> {
                                resultView.setText(res);
                                test.setEnabled(true);
                            });
                        });

                        row.setOnClickListener(v -> {
                            dlg.dismiss();
                            Prefs.setShellMirror(act, prefix);
                            Toast.makeText(act, act.getString(R.string.update_mirror_switched, name),
                                    Toast.LENGTH_SHORT).show();
                            if (onPicked != null) {
                                onPicked.run();
                            }
                        });
                        card.addView(row);
                    }

                    // ---- 自定义更新源项 ----
                    card.addView(SheetKit.divider(act, ui));
                    LinearLayout customRow = ui.row();
                    ui.clickable(customRow, ui.round(0x00000000, 12));
                    customRow.setGravity(Gravity.CENTER_VERTICAL);
                    customRow.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
                    customRow.addView(Pastel.iconBox(act, ui,
                                    R.drawable.ic_sliders_horizontal, Pastel.SAND, 30, 15),
                            new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));
                    final TextView customLabel = ui.text("自定义…", 14.5f, M3.ON_SURFACE, true);
                    customLabel.setSingleLine(true);
                    customLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    clp.leftMargin = ui.dp(11);
                    customRow.addView(customLabel, clp);
                    customRow.addView(ui.text("›", 16, M3.ON_SURFACE_VARIANT, false));
                    customLabelRef[0] = customLabel;
                    card.addView(customRow);

                    final Runnable refreshSel = () -> {
                        String cur2 = curRef[0] == null ? "" : curRef[0];
                        boolean isStd = false;
                        for (int i = 0; i < nameViews.size(); i++) {
                            String pf = prefixes.get(i);
                            boolean on = pf != null && pf.equals(cur2);
                            if (on) {
                                isStd = true;
                            }
                            nameViews.get(i).setText(on ? (baseNames.get(i) + "  ✓") : baseNames.get(i));
                        }
                        if (!cur2.isEmpty() && !isStd) {
                            customLabelRef[0].setText("自定义：" + cur2 + "  ✓");
                        } else {
                            customLabelRef[0].setText("自定义…");
                        }
                    };
                    refreshSel.run();

                    customRow.setOnClickListener(v -> showCustomInput(act, curRef[0], newPrefix -> {
                        curRef[0] = newPrefix;
                        refreshSel.run();
                    }));

                    list.addView(card);
                }, true);
    }

    /** 自定义更新源输入框：空=GitHub 官方，否则必须是 http(s):// 前缀（自动补尾 /）。 */
    /** 自定义更新源输入框：空=GitHub 官方，否则必须是 http(s):// 前缀（自动补尾 /）。 */
    private static void showCustomInput(final Activity act, final String current,
                                        final Consumer<String> onSaved) {
        final Ui ui = new Ui(act);
        final EditText input = new EditText(act);
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(current == null ? "" : current);
        input.setHint(customHint());
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13f));
        input.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        input.setTextColor(ui.col(M3.ON_SURFACE));
        input.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        int pad = ui.dp(12);
        input.setPadding(pad, pad, pad, pad);
        Dlg.show(act, ui, act.getString(R.string.update_change_source),
                "空 = GitHub 官方；否则填 http(s):// 前缀。",
                body -> body.addView(input, ui.matchWrap(0)),
                act.getString(android.R.string.ok), () -> {
                    String pfx = normalizePrefix(input.getText().toString());
                    if (pfx == null) {
                        Toast.makeText(act, "无效的更新源：需为空或 http(s):// 前缀",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Prefs.setShellMirror(act, pfx);
                    Toast.makeText(act,
                            act.getString(R.string.update_mirror_switched, "自定义"),
                            Toast.LENGTH_SHORT).show();
                    if (onSaved != null) {
                        onSaved.accept(pfx);
                    }
                },
                new String[]{act.getString(android.R.string.cancel)}, new Runnable[]{null});
    }

    /** 规范化：空=官方；必须 http(s):// 且不以 / 结尾补 /；不合法返回 null。 */
    private static String normalizePrefix(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        String low = s.toLowerCase(java.util.Locale.US);
        if (!low.startsWith("http://") && !low.startsWith("https://")) {
            return null;
        }
        if (!s.endsWith("/")) {
            s = s + "/";
        }
        return s;
    }

    /** core 若提供 ShellUpdater.CUSTOM_MIRROR_HINT 就用它，否则用本地提示。 */
    private static String customHint() {
        try {
            java.lang.reflect.Field f = ShellUpdater.class.getField("CUSTOM_MIRROR_HINT");
            Object v = f.get(null);
            if (v instanceof String) {
                return (String) v;
            }
        } catch (Throwable ignored) {
        }
        return "例如 https://gh-proxy.com/ 或自建反代前缀";
    }

    /** 测试「当前 Prefs 里的镜像」，结果回到主线程。 */
    static void testCurrentAsync(final Activity act, final Consumer<String> cb) {
        probeAsync(act, Prefs.shellMirror(act), cb);
    }

    /** 后台探测某个镜像前缀；结果形如「206 · 0.8s」/「HTTP 502 · 1.2s」/「失败：…」。 */
    static void probeAsync(final Activity act, final String prefix, final Consumer<String> cb) {
        new Thread(() -> {
            final String res = probe(prefix);
            new Handler(Looper.getMainLooper()).post(() -> {
                if (act != null && !act.isFinishing() && !act.isDestroyed() && cb != null) {
                    cb.accept(res);
                }
            });
        }, "magpie-mirror-test").start();
    }

    private static String probe(String prefix) {
        String p = prefix == null ? "" : prefix.trim();
        String core = coreTest(p);
        if (core != null) {
            return core;
        }
        String target = "https://github.com/" + ShellUpdater.owner() + "/"
                + ShellUpdater.repo() + "/releases.atom";
        String url = p + target;
        long t0 = System.currentTimeMillis();
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(6000);
            con.setReadTimeout(6000);
            con.setInstanceFollowRedirects(true);
            con.setRequestMethod("GET");
            con.setRequestProperty("User-Agent", "magpie-android");
            con.setRequestProperty("Range", "bytes=0-0");
            int code = con.getResponseCode();
            long ms = System.currentTimeMillis() - t0;
            String secs = String.format(java.util.Locale.US, "%.1fs", ms / 1000.0);
            if (code >= 200 && code < 400) {
                return code + " · " + secs;
            }
            return "HTTP " + code + " · " + secs;
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (msg.length() > 40) {
                msg = msg.substring(0, 40) + "…";
            }
            return "失败：" + msg;
        } finally {
            if (con != null) {
                con.disconnect();
            }
        }
    }

    /** core 若提供 {@code public static String testMirror(String)}，优先用它；否则 null 走本地探测。 */
    private static String coreTest(String prefix) {
        try {
            java.lang.reflect.Method m = ShellUpdater.class.getMethod("testMirror", String.class);
            if (m.getReturnType() == String.class) {
                Object r = m.invoke(null, prefix);
                return r == null ? null : String.valueOf(r);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int dp(Activity a, float v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }
}
