package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 界面主题：明暗模式 + 界面风格，选中立刻在抽屉里生效；
 * 整页重建推迟到菜单关掉以后再做，抽屉不关、不闪回主页。
 *
 * <p>为什么单独做一个面板而不是塞进设置页：设置页那套是
 * 「改完点保存 → 重启进程」的重流程，而主题是随点随看的，混在一起会让
 * 用户以为还得点保存。这里选完直接在抽屉里换肤、立刻看到效果。
 *
 * <p>第三版（菜单 v3 风格）：从居中 {@code AlertDialog} 改成底部
 * {@code SheetPanel}，和菜单同一套。明暗用分段选择，五套风格收进同一张
 * 白卡、行间只剩分隔线，说明只留一行。长介绍和页脚都删了，副标题一句话讲完。
 *
 * <p>风格预览是用当前主题的令牌临时画的一小块样品，不是截图 —— 所以
 * 深浅色切换时预览也跟着变，不会出现「预览是深色、界面变浅色」的错位。
 */
final class ThemeSheet {

    /** 五套风格的字块色相：和原型里每套的预览底色对应。 */
    private static final int[] THEME_HUES = {
            Pastel.VIOLET, Pastel.SAND, Pastel.TEAL, Pastel.LAVENDER, Pastel.SKY};

    private ThemeSheet() {
    }

    static void show(final Activity act, final Ui ui) {
        // 换项回调要原地重建这扇抽屉（SheetPanel.rebuild），弹窗引用先留着。
        final Dialog[] dlgHolder = new Dialog[1];
        Dialog dlg = SheetPanel.show(act, ui, "界面主题",
                (list, d) -> {
                    // ---- 一、明暗 ----
                    list.addView(ui.groupTitle("明暗"));
                    LinearLayout seg = SheetKit.segmented(act, ui,
                            new String[]{"跟随系统", "深色", "浅色"},
                            Prefs.themeMode(act), index -> {
                                if (index == Prefs.themeMode(act)) {
                                    return;
                                }
                                Prefs.setThemeMode(act, index);
                                // v3：抽屉不关、页面不重建——先在抽屉里原地换肤，
                                // 整页重建推迟到菜单关掉以后（见 ThemeSwitch）。
                                if (act instanceof NativeHome) {
                                    MenuSheet.traceMenu("ThemeSheet callback");
                                        MenuSheet.rebuildInPlace(act);
                                        ((NativeHome) act).applyThemeLive();
                                } else if (act instanceof MainActivity) {
                                    // 网页容器里只原地换壳底色/状态栏并重铺菜单，
                                    // 绝不 recreate 网页容器（会销毁 WebView）。
                                    MenuSheet.rebuildInPlace(act);
                                    ((MainActivity) act).refreshThemeFromSheet();
                                }
                                if (dlgHolder[0] != null) {
                                    SheetPanel.rebuild(dlgHolder[0]);
                                }
                                ThemeSwitch.requestRecreateOnClose();
                            });
                    seg.setLayoutParams(ui.matchWrap(12));
                    list.addView(seg);

                    // ---- 二、风格 ----
                    list.addView(ui.groupTitle("界面风格"));
                    LinearLayout card = SheetKit.whiteCard(act, ui);
                    list.addView(card);
                    final int cur = M3.themeIndex(act);
                    for (int i = 0; i < M3.THEMES.length; i++) {
                        final int index = i;
                        card.addView(themeRow(act, ui, M3.THEMES[i], cur == i,
                                THEME_HUES[i % THEME_HUES.length], () -> {
                                    if (index == M3.themeIndex(act)) {
                                        return;
                                    }
                                    M3.setThemeIndex(act, index);
                                    // v3：抽屉不关、页面不重建——先在抽屉里原地换肤，
                                    // 整页重建推迟到菜单关掉以后（见 ThemeSwitch）。
                                    if (act instanceof NativeHome) {
                                        MenuSheet.traceMenu("ThemeSheet callback");
                                        MenuSheet.rebuildInPlace(act);
                                        ((NativeHome) act).applyThemeLive();
                                    } else if (act instanceof MainActivity) {
                                        MenuSheet.rebuildInPlace(act);
                                        ((MainActivity) act).refreshThemeFromSheet();
                                    }
                                    if (dlgHolder[0] != null) {
                                        SheetPanel.rebuild(dlgHolder[0]);
                                    }
                                    ThemeSwitch.requestRecreateOnClose();
                                }));
                        if (i + 1 < M3.THEMES.length) {
                            card.addView(SheetKit.divider(act, ui));
                        }
                    }
                    // 当前主题是固定暗色时，「明暗」对它无效——提示挪到这张卡的最底下
                    // 当脚注（原来在明暗分段下面），免得用户点了没反应以为坏了。
                    if (M3.theme(act).fixedDark) {
                        card.addView(SheetKit.divider(act, ui));
                        TextView mHint = ui.text("当前「" + M3.theme(act).name
                                        + "」是固定暗色，明暗设置对它无效（切到玻璃/原版/天光才生效）",
                                11, M3.ON_SURFACE_VARIANT, false);
                        mHint.setLineSpacing(ui.dp(2), 1f);
                        mHint.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(12));
                        mHint.setLayoutParams(ui.matchWrap(0));
                        card.addView(mHint);
                    }
                });
        dlgHolder[0] = dlg;
    }

    /** 一套主题的选择行：字块 + 名称（一行说明）+ 样品 + 对勾。 */
    private static View themeRow(Activity act, Ui ui, final M3.Theme theme,
                                 boolean on, int hue, final Runnable pick) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        ui.clickable(row, ui.round(0x00000000, 12));
        row.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        row.setLayoutParams(rlp);

        // 字块：主题名的第一个字，底色是这套风格的色相。
        LinearLayout tile = new LinearLayout(act);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(Pastel.rounded(act, hue, 11, ui));
        TextView ch = new TextView(act);
        ch.setText(theme.name.substring(0, 1));
        ch.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(15f));
        ch.setTextColor(Pastel.fg(act, hue));
        ch.setTypeface(ch.getTypeface(), android.graphics.Typeface.BOLD);
        tile.addView(ch);
        row.addView(tile, new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)));

        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(11);
        row.addView(texts, tlp);

        LinearLayout titleRow = ui.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(ui.text(theme.name, 14.5f,
                on ? M3.PRIMARY : M3.ON_SURFACE, true));
        if (on) {
            TextView badge = ui.pill("使用中", M3.PRIMARY_CONTAINER, M3.ON_PRIMARY_CONTAINER);
            badge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(10f));
            badge.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
            LinearLayout.LayoutParams blp = ui.wrap();
            blp.leftMargin = ui.dp(7);
            titleRow.addView(badge, blp);
        }
        texts.addView(titleRow);

        TextView desc = ui.text(theme.desc, 12, M3.ON_SURFACE_VARIANT, false);
        desc.setSingleLine(true);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        desc.setLayoutParams(ui.matchWrap(0));
        texts.addView(desc);

        row.addView(preview(act, ui, theme));

        // 对勾：选中显示，未选中留一个同尺寸的隐形位子对齐。
        View check = ui.icon(R.drawable.ic_check, M3.PRIMARY, 18);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = ui.dp(8);
        check.setLayoutParams(clp);
        check.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        row.addView(check);

        row.setOnClickListener(v -> pick.run());
        return row;
    }

    /**
     * 一块小样品：用目标主题自己的令牌画「页面底 + 一张卡 + 一个大数字」，
     * 圆角、描边、底色三样都能一眼看出差别。
     */
    private static View preview(Activity act, Ui ui, M3.Theme theme) {
        boolean dk = theme.fixedDark || M3.dark(act);
        final int[] t = dk ? theme.dark : theme.light;
        final M3.Style st = theme.style;

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable pageBg = new GradientDrawable();
        pageBg.setColor(t[M3.SURFACE]);
        pageBg.setCornerRadius(ui.dp(st.innerRadius));
        box.setBackground(pageBg);
        box.setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5));
        LinearLayout.LayoutParams blp = ui.wrap();
        blp.leftMargin = ui.dp(10);
        box.setLayoutParams(blp);

        // 卡内一块：卡片底色 + 该主题的描边策略
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(t[M3.SURFACE_CONTAINER_LOW]);
        cardBg.setCornerRadius(ui.dp(st.cardRadius * 0.5f));
        if (st.accentBorder) {
            cardBg.setStroke(Math.max(1, ui.dp(st.borderWidth)),
                    (t[M3.PRIMARY] & 0x00FFFFFF) | 0x52000000);
        } else {
            cardBg.setStroke(Math.max(1, ui.dp(st.borderWidth)), t[M3.OUTLINE_VARIANT]);
        }
        LinearLayout card = new LinearLayout(act);
        card.setBackground(cardBg);
        card.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6));
        if (st.elevationDp > 0) {
            card.setElevation(ui.dp(st.elevationDp * 0.5f));
        }

        TextView num = new TextView(act);
        num.setText("93.6");
        num.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13f));
        num.setTextColor(t[M3.ON_SURFACE]);
        num.setIncludeFontPadding(false);
        num.setTypeface(num.getTypeface(), android.graphics.Typeface.BOLD);
        if (st.monoNum) {
            num.setFontFeatureSettings("tnum");
        }
        card.addView(num);
        box.addView(card);

        // 第二块：卡内块底色，用来体现「三档底色」的第三层
        LinearLayout chip = new LinearLayout(act);
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setColor(t[M3.SURFACE_CONTAINER_HIGH]);
        chipBg.setCornerRadius(ui.dp(st.innerRadius * 0.5f));
        chip.setBackground(chipBg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(30), ui.dp(5));
        clp.topMargin = ui.dp(4);
        box.addView(chip, clp);

        return box;
    }
}
