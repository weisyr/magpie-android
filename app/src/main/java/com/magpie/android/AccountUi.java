package com.magpie.android;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/** 账号卡共用样式：主页与供应商管理页同一套，改一处两处生效。 */
final class AccountUi {

    private AccountUi() {
    }

    /** 停用/启用胶囊：停用灰底低透明，启用绿底。 */
    static TextView togglePill(Ui ui, boolean on) {
        TextView pill = ui.pill(on ? "停用" : "启用",
                on ? M3.SURFACE_CONTAINER_HIGH : M3.TERTIARY_CONTAINER,
                on ? M3.ON_SURFACE_VARIANT : M3.ON_TERTIARY_CONTAINER);
        pill.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        pill.setAlpha(on ? 0.55f : 1f);
        return pill;
    }

    /** 首选标识：卡片左上角内部贴边的淡绿色 ❶。 */
    static View wrapPreferred(Activity act, Ui ui, View card,
                              boolean preferred) {
        if (!preferred) {
            return card;
        }
        FrameLayout wrap = new FrameLayout(act);
        ViewGroup.LayoutParams clp = card.getLayoutParams();
        card.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(card);
        TextView badge = ui.text("❶", 15, M3.TERTIARY, true);
        badge.setTextColor(Pastel.fg(act, Pastel.MINT));
        badge.setBackground(ui.round(Pastel.fill(act, Pastel.MINT, 0x14), 8));
        badge.setAlpha(0.65f);
        badge.setGravity(Gravity.CENTER);
        badge.setPadding(ui.dp(4), ui.dp(1), ui.dp(4), ui.dp(1));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.TOP | Gravity.START;
        blp.leftMargin = ui.dp(4);
        blp.topMargin = ui.dp(4);
        wrap.addView(badge, blp);
        wrap.setLayoutParams(clp);
        return wrap;
    }

    static void styleTogglePill(Ui ui, TextView pill, boolean on) {
        pill.setText(on ? "停用" : "启用");
        pill.setBackground(ui.round(ui.col(on ? M3.SURFACE_CONTAINER_HIGH
                : M3.TERTIARY_CONTAINER), 999));
        pill.setTextColor(ui.col(on ? M3.ON_SURFACE_VARIANT
                : M3.ON_TERTIARY_CONTAINER));
        pill.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        pill.setAlpha(on ? 0.55f : 1f);
    }
}
