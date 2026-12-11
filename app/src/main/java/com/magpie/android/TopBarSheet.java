package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 「自定义顶栏」——长按左上角喜鹊图标打开。
 *
 * <p>用户可以自己勾选顶栏上显示哪些胶囊：网关地址 / 插件 / 局域网 / 控制后台，
 * 以及「精简网关」（把 127.0.0.1:3425 显示成「网关」两个字）。
 *
 * <p>选完立即重建界面生效。
 *
 * <p>第三版（菜单 v3 风格）：只换样子，不改逻辑。五项开关收进白卡、行间只剩
 * 分隔线，行的样子和菜单一样（图标块 + 单行说明）；「显示/隐藏」药丸换成
 * 真正的开关，和菜单「隐藏最近任务」那只同一套 tint。互斥、最多 3 个、
 * 刷新回调、恢复默认的掩码，全都原样保留。
 */
final class TopBarSheet {

    private TopBarSheet() {
    }

    static void show(final Activity act, final Ui ui) {
        SheetPanel.show(act, ui, "自定义顶栏",
                "勾选要显示的项，选完立刻生效，最多显示 3 个。",
                new SheetPanel.Body() {
                    @Override
                    public void build(LinearLayout list, final Dialog dlg) {
                        list.addView(ui.groupTitle("显示项目"));

                        // 所有开关的「刷新开关状态」回调：切换后统一重刷，
                        // 这样面板不用关掉也能看到每行的最新状态。
                        final java.util.List<Runnable> refreshers = new java.util.ArrayList<>();

                        LinearLayout card = SheetKit.whiteCard(act, ui);
                        list.addView(card);
                        addToggle(act, ui, card, dlg, "网关地址",
                                "显示 127.0.0.1:3425",
                                "网", Pastel.SKY,
                                Prefs.TOP_ADDR, Prefs.TOP_COMPACT, refreshers);
                        card.addView(SheetKit.divider(act, ui));
                        addToggle(act, ui, card, dlg, "插件",
                                "打开 magpie 插件页",
                                "插", Pastel.VIOLET,
                                Prefs.TOP_PLUGIN, 0, refreshers);
                        card.addView(SheetKit.divider(act, ui));
                        addToggle(act, ui, card, dlg, "局域网",
                                "局域网 / 本机 切换",
                                "局", Pastel.MINT,
                                Prefs.TOP_LAN, 0, refreshers);
                        card.addView(SheetKit.divider(act, ui));
                        addToggle(act, ui, card, dlg, "控制后台",
                                "打开完整网页控制台",
                                "控", Pastel.LAVENDER,
                                Prefs.TOP_CONSOLE, 0, refreshers);

                        list.addView(ui.groupTitle("地址样式"));
                        LinearLayout styleCard = SheetKit.whiteCard(act, ui);
                        list.addView(styleCard);
                        addToggle(act, ui, styleCard, dlg, "精简网关",
                                "把地址显示成「网关」两个字",
                                "简", -1,
                                Prefs.TOP_COMPACT, Prefs.TOP_ADDR, refreshers);

                        // 文字色跟上面各行一致（ON_SURFACE），不要用主色蓝
                        TextView reset = ui.text("恢复默认（精简网关 + 插件 + 局域网）",
                                15, M3.ON_SURFACE, true);
                        reset.setBackground(ui.card(14));
                        reset.setGravity(android.view.Gravity.CENTER);
                        reset.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
                        LinearLayout.LayoutParams rlp = ui.matchWrap(16);
                        reset.setLayoutParams(rlp);
                        reset.setClickable(true);
                        reset.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                Prefs.setTopbarMask(act,
                                        Prefs.TOP_COMPACT | Prefs.TOP_PLUGIN | Prefs.TOP_LAN);
                                if (act instanceof NativeHome) {
                                    ((NativeHome) act).rebuildHeader();
                                }
                                for (Runnable r : refreshers) {
                                    r.run();
                                }
                            }
                        });
                        list.addView(reset);

                        // 底部提示：告诉用户下次怎么快速回到这个面板
                        LinearLayout tipRow = ui.row();
                        tipRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
                        tipRow.setPadding(ui.dp(4), ui.dp(18), ui.dp(4), ui.dp(4));
                        tipRow.setLayoutParams(ui.matchWrap(0));
                        tipRow.addView(ui.icon(R.drawable.ic_hand_heart,
                                M3.ON_SURFACE_VARIANT, 14),
                                new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14)));
                        TextView tip = ui.text(
                                "下次想改这里：长按左上角的喜鹊图标即可打开",
                                11.5f, M3.ON_SURFACE_VARIANT, false);
                        tip.setSingleLine(true);
                        tip.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                        tlp.leftMargin = ui.dp(6);
                        tip.setLineSpacing(ui.dp(1), 1f);
                        tipRow.addView(tip, tlp);
                        list.addView(tipRow);
                    }
                });
    }

    /**
     * 带互斥位的开关：打开自己时自动关掉 {@code exclusiveBit}，反之亦然。
     *
     * <p>「网关地址」和「精简网关」控制的是同一个胶囊的两种文案，两个都开时
     * 语义冲突（旧版本会出现「都显示」但顶栏仍是完整地址）。这里做成互斥，
     * 用户点哪个，另一个自动让位。
     *
     * <p>点开关和点整行是同一个动作：开关自己会先翻一下 checked 状态，
     * 但切换逻辑只读 Prefs，跑完再由 refreshers 把开关拨回 Prefs 的值，
     * 所以不会出现开关和实际状态对不上的情况。
     */
    private static void addToggle(final Activity act, final Ui ui, LinearLayout card,
                                  final Dialog dlg, String name, String desc,
                                  String label, int hue,
                                  final int bit, final int exclusiveBit,
                                  final java.util.List<Runnable> refreshers) {
        final android.widget.Switch sw = SheetKit.tintedSwitch(act, ui,
                Prefs.topbarOn(act, bit));
        LinearLayout row = SheetKit.charRow(act, ui, label, hue, name, desc, sw);

        // 把「按当前 Prefs 刷新这只开关」注册进去，切换任意开关时全部重刷
        Runnable refreshSwitch = () -> sw.setChecked(Prefs.topbarOn(act, bit));
        refreshers.add(refreshSwitch);

        Runnable toggle = () -> {
            boolean willTurnOn = !Prefs.topbarOn(act, bit);
            if (willTurnOn) {
                int cur = Prefs.topbarMask(act);
                boolean gatewayBit = bit == Prefs.TOP_ADDR || bit == Prefs.TOP_COMPACT;
                boolean newSlot = gatewayBit
                        ? (cur & (Prefs.TOP_ADDR | Prefs.TOP_COMPACT)) == 0
                        : (cur & bit) == 0;
                if (newSlot && Prefs.topbarVisibleCount(cur) >= 3) {
                    android.widget.Toast.makeText(act, "顶栏最多显示 3 个，请先关掉一个",
                            android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
            }
            int mask = Prefs.topbarMask(act) ^ bit;   // 翻转自己
            if (exclusiveBit != 0) {
                if (willTurnOn) {
                    mask &= ~exclusiveBit;            // 开我 → 关掉互斥那位
                } else if ((mask & (bit | exclusiveBit)) == 0) {
                    mask |= exclusiveBit;             // 关我 → 把互斥那位打开
                }
            }
            Prefs.setTopbarMask(act, mask);
            // 不关面板、不重建 Activity：只把顶栏和所有开关就地刷新。
            // 用户要求「切换后由自己手动关闭」，这样连点几项也不用反复打开。
            if (act instanceof NativeHome) {
                ((NativeHome) act).rebuildHeader();
            }
            for (Runnable r : refreshers) {
                r.run();
            }
        };
        sw.setOnClickListener(v -> toggle.run());
        row.setOnClickListener(v -> toggle.run());
        card.addView(row);
    }
}
