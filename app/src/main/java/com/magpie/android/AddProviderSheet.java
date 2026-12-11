package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 账号页的「添加供应商」。
 *
 * <p>入口放在账号页顶部（用户要求：不要塞进 ⋮ 菜单，那条路径太深）。流程：
 * <ol>
 *   <li>读 {@code /api/providers} 的 {@code presets}（magpie 自带 70+ 家），
 *       去掉已经加过的</li>
 *   <li>卡片列表里挑一家 —— 每张卡带厂商 logo（{@link ProviderIcons}）</li>
 *   <li>填 API key（名字可选）</li>
 *   <li>{@code POST /api/provider/save}，body
 *       {@code {id, name, preset, key, new:true}}：magpie 按 preset 把地址、
 *       模型表、catalog 全部铺好，key 一存就能用</li>
 * </ol>
 */
final class AddProviderSheet {

    private AddProviderSheet() {
    }

    /** 打开供应商选择面板。 */
    static void open(final Activity act, final Ui ui, final Runnable onAdded) {
        new Thread(() -> {
            MagpieApi.Result r = MagpieApi.providersLast(act);
            if (!r.ok()) {
                final String why = r.why();
                act.runOnUiThread(() -> toast(act, "读不到供应商列表：" + why));
                return;
            }
            JSONObject o = r.json();
            JSONArray presets = NativeData.arr(o, "presets");
            final List<JSONObject> list = new ArrayList<>();
            for (int i = 0; i < presets.length(); i++) {
                JSONObject p = presets.optJSONObject(i);
                if (p == null || NativeData.flag(p, "added")) {
                    continue;
                }
                if (NativeData.str(p, "id", "").isEmpty()) {
                    continue;
                }
                list.add(p);
            }
            act.runOnUiThread(() -> show(act, ui, list, onAdded));
        }, "magpie-presets").start();
    }

    // ------------------------------------------------------------------

    private static void show(final Activity act, final Ui ui,
                             final List<JSONObject> presets, final Runnable onAdded) {
        if (presets.isEmpty()) {
            toast(act, "没有可添加的供应商（都加过了？）");
            return;
        }

        SheetPanel.show(act, ui, "添加供应商",
                "选一家，填上它的 API key。地址和模型表 magpie 会自己铺好。",
                (list, dialog) -> {
                    LinearLayout card = SheetKit.whiteCard(act, ui);
                    for (int i = 0; i < presets.size(); i++) {
                        final JSONObject p = presets.get(i);
                        final String id = NativeData.str(p, "id", "");
                        final String name = NativeData.str(p, "name", id);
                        String note = NativeData.str(p, "note", "");
                        if (note.isEmpty()) {
                            note = NativeData.str(p, "short", "");
                        }
                        if (note.isEmpty()) {
                            note = id;
                        }
                        if (i > 0) {
                            card.addView(SheetKit.divider(act, ui));
                        }
                        card.addView(row(act, ui, p, name, note, () -> {
                            dialog.dismiss();
                            askKey(act, ui, id, name, p, onAdded);
                        }));
                    }
                    list.addView(card);
                });
    }

    /** 一行：厂商 logo + 名字 + 一行说明（白卡里的行，几何同 SheetKit.iconRow）。 */
    private static View row(Activity act, Ui ui, JSONObject preset,
                            String name, String note, Runnable action) {
        LinearLayout box = ui.row();
        ui.clickable(box, ui.round(0x00000000, 12));
        box.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        box.setLayoutParams(lp);

        // 厂商 logo（没有就首字母）
        int res = ProviderIcons.ofPreset(act, preset);
        if (res != 0) {
            ImageView iv = new ImageView(act);
            iv.setImageResource(res);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            box.addView(iv, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));
        } else {
            TextView t = ui.text(ProviderIcons.initial(name), 15,
                    M3.ON_PRIMARY_CONTAINER, true);
            t.setGravity(Gravity.CENTER);
            t.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 10));
            box.addView(t, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));
        }

        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(12);
        box.addView(texts, tlp);

        TextView t = ui.text(name, 14.5f, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        texts.addView(t);

        TextView s = ui.text(note, 12f, M3.ON_SURFACE_VARIANT, false);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(s);

        box.setOnClickListener(v -> action.run());
        return box;
    }

    /** 填 key（名字可选），然后保存。 */
    private static void askKey(final Activity act, final Ui ui,
                               final String presetId, final String presetName,
                               final JSONObject preset, final Runnable onAdded) {
        final EditText key = new EditText(act);
        key.setHint("sk-…");
        key.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13));
        key.setTypeface(android.graphics.Typeface.MONOSPACE);
        key.setGravity(Gravity.TOP | Gravity.START);
        key.setMinLines(2);
        key.setMaxLines(4);
        GradientDrawable field = ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1);
        key.setBackground(field);
        key.setTextColor(ui.col(M3.ON_SURFACE));
        key.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        int p = ui.dp(12);
        key.setPadding(p, p, p, p);

        final EditText nameInput = new EditText(act);
        nameInput.setHint("名字（可留空，默认 " + presetName + "）");
        nameInput.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13));
        nameInput.setBackground(field);
        nameInput.setTextColor(ui.col(M3.ON_SURFACE));
        nameInput.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        nameInput.setPadding(p, p, p, p);

        Dlg.show(act, ui, "添加 " + presetName,
                "把 " + presetName + " 的 API key 贴进来。",
                body -> {
                    body.addView(key, ui.matchWrap(0));
                    LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    nlp.topMargin = ui.dp(8);
                    body.addView(nameInput, nlp);
                    TextView hint = ui.text("key 只存在手机的 magpie 数据目录里，不会上传。",
                            12, M3.ON_SURFACE_VARIANT, false);
                    hint.setLayoutParams(ui.matchWrap(8));
                    body.addView(hint);
                },
                "保存", () -> {
                    String k = key.getText().toString().trim();
                    if (k.isEmpty()) {
                        toast(act, "没填 key，取消添加");
                        return;
                    }
                    save(act, ui, presetId, k, nameInput.getText().toString().trim(),
                            preset, onAdded);
                },
                new String[]{"取消"}, new Runnable[]{null});
    }

    /** POST /api/provider/save：new + preset + key。 */
    private static void save(final Activity act, final Ui ui,
                             final String presetId, final String apiKey,
                             final String name, final JSONObject preset,
                             final Runnable onAdded) {
        toast(act, "正在保存并拉模型表…");
        new Thread(() -> {
            JSONObject body = new JSONObject();
            try {
                body.put("id", presetId);
                body.put("name", name.isEmpty() ? NativeData.str(preset, "name", "") : name);
                body.put("preset", presetId);
                body.put("key", apiKey);
                body.put("new", true);
            } catch (Exception e) {
                final String msg = e.getMessage();
                act.runOnUiThread(() -> toast(act, "拼请求失败：" + msg));
                return;
            }
            MagpieApi.Result r = MagpieApi.post(act, "/api/provider/save",
                    body.toString(), MagpieApi.WRITE_MS);
            act.runOnUiThread(() -> {
                if (!r.ok()) {
                    toast(act, "保存失败：" + r.why());
                    return;
                }
                toast(act, "已添加，正在刷新额度…");
                QuotaCache.reset();
                if (onAdded != null) {
                    onAdded.run();
                }
            });
        }, "magpie-add-provider").start();
    }

    private static void toast(Activity act, String s) {
        Toast.makeText(act, s, Toast.LENGTH_SHORT).show();
    }
}
