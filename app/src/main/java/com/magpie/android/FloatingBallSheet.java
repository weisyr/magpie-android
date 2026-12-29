package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 悬浮球 / 保活窗口设置面板（菜单 → 网关 → 悬浮球保活）。
 *
 * <p>设计：不再是一堆「标签 + 修改按钮」的表格，改成卡片式分组——
 * 每个能力一张卡（悬浮球 / 保活窗口），卡内是该能力的开关和参数，
 * 参数行用「图标 + 标题 + 说明 + 右侧值胶囊」的结构，点一下就能改。
 */
final class FloatingBallSheet {

    private static final int REQ_PICK_ICON = 0x8B01;

    private FloatingBallSheet() {
    }

    static void show(final Activity act, final Ui ui) {
        final ToggleSwitch[] ballSwRef = new ToggleSwitch[1];
        final ToggleSwitch[] keepSwRef = new ToggleSwitch[1];
        final TextView[] iconValueRef = new TextView[1];
        final TextView[] sizeValueRef = new TextView[1];
        final TextView[] keepValueRef = new TextView[1];

        SheetPanel.show(act, ui, "悬浮球保活",
                (list, dlg) -> {
                    // ================= 卡片 1：悬浮球 =================
                    LinearLayout ballCard = SheetKit.whiteCard(act, ui);
                    ballCard.addView(cardHead(act, ui, R.drawable.ic_aperture,
                            "悬浮球", "屏幕上一个小圆球，可拖动、点击进 App"));

                    ballSwRef[0] = switchRow(act, ui, ballCard, "显示悬浮球",
                            Prefs.ballEnabled(act));
                    ballCard.addView(padDivider(act, ui));

                    iconValueRef[0] = valueText(act, ui,
                            Prefs.ballIconMode(act) == Prefs.BALL_ICON_DEFAULT ? "自身图标"
                                    : Prefs.ballIconMode(act) == Prefs.BALL_ICON_CUSTOM ? "自定义" : "透明");
                    ballCard.addView(paramRow(act, ui, "图标",
                            "自身 logo / 相册图片 / 透明", iconValueRef[0],
                            v -> pickIcon(act, ui, iconValueRef[0])));
                    ballCard.addView(padDivider(act, ui));

                    sizeValueRef[0] = valueText(act, ui, Prefs.ballSizeDp(act) + " dp");
                    ballCard.addView(paramRow(act, ui, "大小",
                            "24 – 96 dp", sizeValueRef[0], v -> editInt(act, ui, "悬浮球直径（dp）",
                            Prefs.ballSizeDp(act), 24, 96, n -> {
                                Prefs.setBallSizeDp(act, n);
                                sizeValueRef[0].setText(n + " dp");
                                FloatingBall.refresh(act);
                            })));
                    ballCard.addView(padDivider(act, ui));

                    // 复位位置：球拖到屏幕外（比如状态栏里）够不着时用这个拉回来
                    TextView resetValue = valueText(act, ui, "复位");
                    ballCard.addView(paramRow(act, ui, "位置",
                            "拖到屏幕外够不着了？点这里拉回默认位置",
                            resetValue, v -> {
                                Prefs.resetBallPos(act);
                                FloatingBall.refresh(act);
                                toast(act, "已复位到默认位置");
                            }));
                    list.addView(ballCard);

                    // ================= 卡片 2：保活窗口 =================
                    LinearLayout keepCard = SheetKit.whiteCard(act, ui);
                    keepCard.addView(cardHead(act, ui, R.drawable.ic_shield_check,
                            "保活窗口", "一个几乎看不见的小窗口，专门用来防冻结"));

                    keepSwRef[0] = switchRow(act, ui, keepCard, "启用保活窗口",
                            Prefs.keepAliveEnabled(act));
                    keepCard.addView(padDivider(act, ui));

                    keepValueRef[0] = valueText(act, ui, Prefs.ballKeepAliveDp(act) + " dp");
                    keepCard.addView(paramRow(act, ui, "窗口大小",
                            "1 dp 几乎隐形；个别系统会冻结超小窗口",
                            keepValueRef[0], v -> editInt(act, ui, "保活窗口（dp）",
                            Prefs.ballKeepAliveDp(act), 1, 16, n -> {
                                Prefs.setBallKeepAliveDp(act, n);
                                keepValueRef[0].setText(n + " dp");
                                FloatingBall.refresh(act);
                            })));
                    list.addView(keepCard, ui.matchWrap(10));
                });

        // ================= 行为 =================
        final ToggleSwitch ballSw = ballSwRef[0];
        final ToggleSwitch keepSw = keepSwRef[0];
        ballSw.setOnCheckedChangeListener((b, checked) -> {
            Prefs.setBallEnabled(act, checked);
            if (checked && !ensurePermission(act, ui, () -> ballSw.setChecked(false))) {
                return;
            }
            if (checked) {
                // 每次打开都回到默认位置：球被拖到屏幕外（状态栏里）够不着时，
                // 关掉再打开就能拉回来——比让用户去找坐标靠谱
                Prefs.resetBallPos(act);
                String err = FloatingBall.showBall(act);
                if (err != null) {
                    toast(act, "开启失败：" + err);
                    Prefs.setBallEnabled(act, false);
                    ballSw.setChecked(false);
                }
            } else {
                FloatingBall.hideBall();
            }
        });

        keepSw.setOnCheckedChangeListener((b, checked) -> {
            Prefs.setKeepAliveEnabled(act, checked);
            if (checked && !ensurePermission(act, ui, () -> keepSw.setChecked(false))) {
                return;
            }
            if (checked) {
                String err = FloatingBall.showKeepAlive(act);
                if (err != null) {
                    toast(act, "开启失败：" + err);
                    Prefs.setKeepAliveEnabled(act, false);
                    keepSw.setChecked(false);
                }
            } else {
                FloatingBall.hideKeepAlive();
            }
        });
    }

    // ------------------------------------------------------------------
    // 小部件
    // ------------------------------------------------------------------

    private static View cardHead(Activity act, Ui ui, int icon, String title, String sub) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        // 卡内行的左右边距和其它卡一致（12dp）：原来这里没设 padding，
        // 图标和标题直接贴到卡边上。
        row.setPadding(ui.dp(16), ui.dp(11), ui.dp(16), ui.dp(11));
        row.setLayoutParams(ui.matchWrap(8));
        row.addView(Pastel.iconBox(act, ui, icon, Pastel.hueFor(title), 30, 15),
                new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));

        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(11);
        row.addView(texts, tlp);
        texts.addView(ui.text(title, 15.5f, M3.ON_SURFACE, true));
        TextView s = ui.text(sub, 12, M3.ON_SURFACE_VARIANT, false);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(s);
        return row;
    }

    /** 本页专用分隔线：左右都 16dp，和卡内行的内容两端对齐（不留末尾那条）。 */
    private static View padDivider(Activity act, Ui ui) {
        View v = new View(act);
        v.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
        lp.leftMargin = ui.dp(16);
        lp.rightMargin = ui.dp(16);
        v.setLayoutParams(lp);
        return v;
    }

    /** 开关行：标题 + 右侧 tintedSwitch，点整行也能切；返回开关供调用方挂监听。 */
    private static ToggleSwitch switchRow(Activity act, Ui ui,
                                          LinearLayout card, String label, boolean on) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(16), ui.dp(11), ui.dp(16), ui.dp(11));
        TextView lab = ui.text(label, 14.5f, M3.ON_SURFACE, true);
        row.addView(lab, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final ToggleSwitch sw = SheetKit.tintedSwitch(act, ui, on);
        row.addView(sw);
        row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
        card.addView(row);
        return sw;
    }

    private static TextView valueText(Activity act, Ui ui, String s) {
        TextView v = ui.pill(s, M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
        v.setPadding(ui.dp(12), ui.dp(5), ui.dp(12), ui.dp(5));
        return v;
    }

    /** 一行参数：标题 + 说明（左），值胶囊（右，点了改）。 */
    private static View paramRow(Activity act, Ui ui, String label, String sub,
                                 TextView value, View.OnClickListener onClick) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        // 左右 12dp，和卡里其它行一致：原来左右是 0，标题和值胶囊贴到卡边上。
        row.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        row.setLayoutParams(ui.matchWrap(2));

        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(texts, tlp);
        texts.addView(ui.text(label, 14.5f, M3.ON_SURFACE, true));
        TextView s = ui.text(sub, 12, M3.ON_SURFACE_VARIANT, false);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(s);

        value.setOnClickListener(onClick);
        ui.clickable(value, ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), 999,
                ui.col(M3.OUTLINE_VARIANT), 1));
        row.addView(value);

        return row;
    }

    // ------------------------------------------------------------------
    // 交互
    // ------------------------------------------------------------------

    /** 检查悬浮窗权限，没有就跳授权页。返回 true 表示已有权限。 */
    private static boolean ensurePermission(Activity act, Ui ui, Runnable onDenied) {
        if (FloatingBall.canDraw(act)) {
            return true;
        }
        toast(act, "先允许「显示在其他应用上层」，再回来打开");
        onDenied.run();
        FloatingBall.requestPermission(act);
        return false;
    }

    private static void pickIcon(final Activity act, final Ui ui, final TextView value) {
        final String[] items = {"自身图标（默认）", "从相册选图片", "透明（只剩热区）"};
        final int[] hues = {Pastel.SKY, Pastel.MINT, Pastel.SAND};
        final android.app.Dialog[] dlgRef = new android.app.Dialog[1];
        dlgRef[0] = Dlg.show(act, ui, "悬浮球图标", null,
                body -> {
                    LinearLayout card = SheetKit.whiteCard(act, ui);
                    for (int i = 0; i < items.length; i++) {
                        final int which = i;
                        if (i > 0) {
                            card.addView(padDivider(act, ui));
                        }
                        LinearLayout row = SheetKit.iconRow(act, ui,
                                R.drawable.ic_image, hues[i], items[i], null, null);
                        row.setOnClickListener(v -> {
                            dlgRef[0].dismiss();
                            if (which == 1) {
                                Prefs.setBallIconMode(act, Prefs.BALL_ICON_CUSTOM);
                                Intent intent = new Intent(Intent.ACTION_PICK);
                                intent.setType("image/*");
                                try {
                                    act.startActivityForResult(intent, REQ_PICK_ICON);
                                } catch (Exception e) {
                                    toast(act, "打不开相册");
                                }
                            } else {
                                Prefs.setBallIconMode(act, which == 2
                                        ? Prefs.BALL_ICON_TRANSPARENT : Prefs.BALL_ICON_DEFAULT);
                                value.setText(which == 2 ? "透明" : "自身图标");
                                FloatingBall.refresh(act);
                            }
                        });
                        card.addView(row);
                    }
                    body.addView(card);
                },
                null, null, new String[]{"取消"}, new Runnable[]{null});
    }

    static void onActivityResult(Activity act, int req, int result, Intent data) {
        if (req != REQ_PICK_ICON || result != Activity.RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        try {
            act.getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        String path = copyToPrivate(act, uri);
        if (path == null) {
            toast(act, "读取图片失败");
            return;
        }
        Prefs.setBallIconMode(act, Prefs.BALL_ICON_CUSTOM);
        Prefs.setBallIconPath(act, path);
        FloatingBall.refresh(act);
        toast(act, "图标已更新");
    }

    private static String copyToPrivate(Activity act, Uri uri) {
        try (java.io.InputStream in = act.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            java.io.File out = new java.io.File(act.getFilesDir(), "ball-icon.png");
            try (java.io.OutputStream os = new java.io.FileOutputStream(out)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                }
            }
            return out.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }

    private static void editInt(Activity act, Ui ui, String title, int cur,
                                int min, int max, java.util.function.IntConsumer apply) {
        final android.widget.EditText input = new android.widget.EditText(act);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(cur));
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(14f));
        input.setHint(min + " - " + max);
        input.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        input.setTextColor(ui.col(M3.ON_SURFACE));
        input.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        int p = ui.dp(12);
        input.setPadding(p, p, p, p);
        Dlg.show(act, ui, title, null,
                body -> body.addView(input, ui.matchWrap(0)),
                "保存", () -> {
                    try {
                        int n = Integer.parseInt(input.getText().toString().trim());
                        apply.accept(Math.max(min, Math.min(max, n)));
                    } catch (Exception ignored) {
                    }
                },
                new String[]{"取消"}, new Runnable[]{null});
    }

    private static void toast(Activity act, String s) {
        android.widget.Toast.makeText(act, s, android.widget.Toast.LENGTH_SHORT).show();
    }
}
