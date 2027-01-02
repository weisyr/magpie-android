package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 插件 Chrome 登录子面板：粘贴 Marvis 回调 / E2Sci / ChatExcel 三项网页登录。 */
final class ChromeLoginSheet {

    private ChromeLoginSheet() {
    }

    static void show(final Activity act, final Ui ui) {
        SheetPanel.show(act, ui, "插件 Chrome 登录",
                new SheetPanel.Body() {
                    @Override
                    public void build(LinearLayout list, final Dialog dlg) {
                        LinearLayout card = SheetKit.whiteCard(act, ui);
                        card.addView(SheetKit.iconRow(act, ui, R.drawable.ic_link,
                                Pastel.hueFor("粘贴 Marvis 登录回调"),
                                "粘贴 Marvis 登录回调",
                                "浏览器里登录完，把地址栏整条 URL 贴进来",
                                chev(act, ui)), rowLp());
                        card.addView(SheetKit.divider(act, ui));
                        card.addView(SheetKit.iconRow(act, ui, R.drawable.ic_external_link,
                                Pastel.hueFor("E2Sci 网页登录"),
                                "E2Sci 网页登录",
                                "在 App 内登录 E2Sci（无需 Chromium）",
                                chev(act, ui)), rowLp());
                        card.addView(SheetKit.divider(act, ui));
                        card.addView(SheetKit.iconRow(act, ui, R.drawable.ic_external_link,
                                Pastel.hueFor("ChatExcel 网页登录"),
                                "ChatExcel 网页登录",
                                "在 App 内登录酷表 ChatExcel",
                                chev(act, ui)), rowLp());
                        list.addView(card);
                        // 点整行 = 关面板 + 跑登录
                        for (int i = 0; i < 3; i++) {
                            final int idx = i;
                            card.getChildAt(i * 2).setOnClickListener(v -> {
                                dlg.dismiss();
                                try {
                                    if (idx == 0) {
                                        PluginTools.promptMarvisCallback(act, ui,
                                                ShellUpdateFlow.m3(act, ui));
                                    } else if (idx == 1) {
                                        act.startActivity(new android.content.Intent(
                                                act, WebLoginActivity.class)
                                                .putExtra(WebLoginActivity.EXTRA_URL,
                                                        WebLoginActivity.URL_E2SCI)
                                                .putExtra(WebLoginActivity.EXTRA_PROVIDER, "e2sci"));
                                    } else {
                                        act.startActivity(new android.content.Intent(
                                                act, WebLoginActivity.class)
                                                .putExtra(WebLoginActivity.EXTRA_URL,
                                                        WebLoginActivity.URL_CHATEXCEL)
                                                .putExtra(WebLoginActivity.EXTRA_PROVIDER, "chatexcel"));
                                    }
                                } catch (Throwable t) {
                                    AppTrace.add("ui", "chromelogin !! " + t.getClass().getSimpleName());
                                }
                            });
                        }
                    }
                });
    }

    /** 右侧小 chevron。 */
    private static View chev(Activity act, Ui ui) {
        return ui.text("›", 16, M3.ON_SURFACE_VARIANT, false);
    }

    private static LinearLayout.LayoutParams rowLp() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
