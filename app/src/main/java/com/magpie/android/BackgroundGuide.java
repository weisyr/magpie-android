package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 首次安装后的后台保活引导：通知权限 → 电池优化 →（小米）手动步骤。
 *
 * <p>每一步都能跳到对应的系统设置页；允许「以后再说」与「不再提示」。
 * 引导只是减少系统限制后台的概率，**不承诺**网关永不被杀。
 */
public final class BackgroundGuide {

    private BackgroundGuide() {
    }

    /** @param entry true=从设置页进入（底部按钮是“完成”）；false=首次启动（含以后再说/不再提示）。 */
    public static void show(Activity activity, boolean entry) {
        final Ui ui = new Ui(activity);
        Dlg.show(activity, ui,
                activity.getString(R.string.background_guide_title),
                activity.getString(R.string.background_guide_intro),
                body -> {
                    LinearLayout card = SheetKit.whiteCard(activity, ui);
                    card.addView(step(activity, ui,
                            R.drawable.ic_bell,
                            activity.getString(R.string.background_guide_notifications),
                            activity.getString(R.string.background_guide_notifications_hint),
                            activity.getString(R.string.background_guide_open),
                            () -> openNotificationSettings(activity)));
                    card.addView(SheetKit.divider(activity, ui));
                    card.addView(step(activity, ui,
                            R.drawable.ic_battery,
                            activity.getString(R.string.background_guide_battery),
                            activity.getString(R.string.background_guide_battery_hint),
                            activity.getString(R.string.background_guide_open),
                            () -> openBatterySettings(activity)));
                    card.addView(SheetKit.divider(activity, ui));
                    card.addView(step(activity, ui,
                            R.drawable.ic_settings,
                            activity.getString(R.string.background_guide_xiaomi),
                            activity.getString(R.string.background_guide_xiaomi_hint),
                            null, null));
                    body.addView(card);

                    TextView note = ui.text(activity.getString(R.string.lan_security),
                            12, M3.ON_SURFACE_VARIANT, false);
                    note.setLineSpacing(ui.dp(2), 1f);
                    LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    nlp.topMargin = ui.dp(12);
                    body.addView(note, nlp);
                },
                // 主按钮：首次是「不再提示」，设置页是「确定」
                entry ? activity.getString(android.R.string.ok)
                        : activity.getString(R.string.background_guide_never),
                () -> Prefs.setBackgroundGuideSeen(activity, true),
                // 次按钮：首次是「以后再说」，设置页是「完成」
                new String[]{entry
                        ? activity.getString(R.string.background_guide_done)
                        : activity.getString(R.string.background_guide_later)},
                new Runnable[]{() -> {
                    if (!entry) {
                        Prefs.setBackgroundGuideSeen(activity, true);
                    }
                }});
    }

    /** 首次打开 App 时使用：只有一次，之后被“以后再说/不再提示”关掉。 */
    static void maybeShowOnLaunch(Activity activity) {
        if (!Prefs.backgroundGuideSeen(activity)) {
            show(activity, false);
        }
    }

    /** 白卡里的一步：语义图标块 + 标题 + 一行说明 + 右侧「去设置」小药丸。 */
    private static LinearLayout step(Activity activity, Ui ui, int iconRes,
                                     String title, String hint, String action,
                                     Runnable onAction) {
        TextView go = null;
        if (action != null && onAction != null) {
            go = ui.textColor(action, 12, ui.col(M3.ON_PRIMARY_CONTAINER), true);
            go.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 999));
            go.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
            go.setClickable(true);
            go.setOnClickListener(v -> onAction.run());
        }
        LinearLayout row = SheetKit.iconRow(activity, ui, iconRes,
                Pastel.hueFor(title), title, hint, go);
        // 图标行默认只留一行副标题；电池那条说明较长，允许两行
        return row;
    }

    private static void openNotificationSettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, ctx.getPackageName());
            ctx.startActivity(i);
        } catch (Exception e) {
            ctx.startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private static void openBatterySettings(Context ctx) {
        try {
            ctx.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + ctx.getPackageName())));
        } catch (Exception e) {
            ctx.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }
}
