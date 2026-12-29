package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 「布局/字体大小」面板：布局档位与字体档位一起调。
 *
 * <p>四个选项：小 / 适中 / 大 / 自适应。
 * 「自适应」是默认——按屏幕宽度（360dp 基准、钳 0.85~1.30）和系统字体一起算；
 * 选「小/适中/大」则用固定倍率，且不再叠加系统字体，保证选多大就是多大。
 *
 * <p>注意按钮索引与 Prefs 值不是一回事：Prefs 里 0=自适应、1=小、2=适中、3=大。
 */
final class LayoutScaleSheet {

    /** 按钮顺序：小 / 适中 / 大 / 自适应。 */
    private static final String[] NAMES = {"小", "适中", "大", "自适应"};
    /** 按钮索引 → Prefs 值。 */
    private static final int[] BTN2MODE = {1, 2, 3, 0};

    private LayoutScaleSheet() {
    }

    static void show(final Activity act, final Ui ui) {
        SheetPanel.show(act, ui, "字体大小",
                new SheetPanel.Body() {
                    @Override
                    public void build(LinearLayout list, final Dialog dlg) {
                        // 档位每次现算（原地重建时要显示新选中的那档，不能用
                        // show() 那会儿快照下来的旧值）。
                        final int curPref = Prefs.layoutMode(act);
                        int cb = 3;
                        for (int i = 0; i < BTN2MODE.length; i++) {
                            if (BTN2MODE[i] == curPref) {
                                cb = i;
                                break;
                            }
                        }
                        final int curBtn = cb;

                        // 4 个档位：分段选择（替代原来的 2×2 药丸）
                        LinearLayout seg = SheetKit.segmented(act, ui, NAMES, curBtn,
                                idx -> {
                                    int want = BTN2MODE[idx];
                                    if (want == Prefs.layoutMode(act)) {
                                        return;
                                    }
                                    Prefs.setLayoutMode(act, want);
                                    // v3：抽屉不关、页面不重建——原地重建这扇抽屉，
                                    // 整页重建推迟到菜单关掉以后。
                                    if (act instanceof NativeHome) {
                                        MenuSheet.traceMenu("LayoutScaleSheet callback");
                                        MenuSheet.rebuildInPlace(act);
                                        ((NativeHome) act).applyThemeLive();
                                    }
                                    SheetPanel.rebuild(dlg);
                                    ThemeSwitch.requestRecreateOnClose();
                                });
                        list.addView(seg);

                        // 当前生效值（一行小字）
                        TextView cur = ui.text(currentText(act, curPref), 12,
                                M3.ON_SURFACE_VARIANT, false);
                        cur.setLineSpacing(ui.dp(2), 1f);
                        cur.setLayoutParams(ui.matchWrap(12));
                        list.addView(cur);

                        TextView tip = ui.text("提示：调到「大」后如果某些地方还是挤，"
                                        + "可以再配合「界面主题」里的排版风格一起调。",
                                12, M3.ON_SURFACE_VARIANT, false);
                        tip.setLineSpacing(ui.dp(2), 1f);
                        tip.setLayoutParams(ui.matchWrap(8));
                        list.addView(tip);

                        // 恢复默认：白底幽灵按钮
                        TextView reset = ui.text("恢复默认（自适应）", 14, M3.ON_SURFACE, true);
                        ui.noWrap(reset);
                        reset.setBackground(ui.card(14));
                        reset.setGravity(android.view.Gravity.CENTER);
                        reset.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
                        reset.setLayoutParams(ui.matchWrap(8));
                        reset.setClickable(true);
                        reset.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                Prefs.setLayoutMode(act, 0);
                                Prefs.setTextScaleIndex(act, 0);
                                // v3：抽屉不关、页面不重建——原地重建这扇抽屉，
                                // 整页重建推迟到菜单关掉以后。
                                if (act instanceof NativeHome) {
                                    MenuSheet.traceMenu("LayoutScaleSheet callback");
                                        MenuSheet.rebuildInPlace(act);
                                        ((NativeHome) act).applyThemeLive();
                                }
                                SheetPanel.rebuild(dlg);
                                ThemeSwitch.requestRecreateOnClose();
                            }
                        });
                        list.addView(reset);
                    }
                }, true);   // 这扇抽屉按内容高度贴合，不撑到屏高 88%
    }

    private static String currentText(Activity act, int cur) {
        if (cur == 0) {
            float fs = 1f;
            int wDp = 360;
            try {
                android.content.res.Configuration cfg = act.getResources().getConfiguration();
                fs = cfg.fontScale;
                if (cfg.screenWidthDp > 0) {
                    wDp = cfg.screenWidthDp;
                }
            } catch (Throwable ignored) {
            }
            float u = Ui.clampScale(wDp / Ui.BASE_W_DP);
            float t = Ui.clampScale(fs);
            return "当前：自适应（屏幕 " + wDp + "dp → 布局 " + Math.round(u * 100)
                    + "%，系统字体 " + Math.round(fs * 100) + "% → 字体 "
                    + Math.round(t * 100) + "%）";
        }
        String nm = cur == 1 ? "小" : cur == 2 ? "适中" : "大";
        return "当前：" + nm + "（布局 " + Math.round(Ui.FIXED_UI[cur] * 100)
                + "%，字体 " + Math.round(Ui.FIXED_TEXT[cur] * 100) + "%）";
    }
}
