package com.magpie.android;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 原生「导入 / 导出 magpie 备份」。
 *
 * <p>为什么壳里要单独做：网页那边（同步与备份 → 导入…）走的是
 * {@code <input type=file>} + {@code file.arrayBuffer()}，在 WebView 里读公共文件
 * 经常拿不到内容；而 magpie 的导出又是把文件写在 {@code $HOME}（App 私有目录），
 * 用户在任何文件管理器里都看不到。两头都不通，所以由壳来做：
 * <ol>
 *   <li>系统文件选择器挑一个 {@code *.magpie-backup}</li>
 *   <li>壳自己读取字节（不受 WebView 的 content 访问限制）</li>
 *   <li>base64 后 POST 到 {@code /api/backup/import}，顺带把文件拷进 HOME 留底</li>
 * </ol>
 */
final class BackupImport {

    private static final String TAG = "MagpieBackupImport";
    private static final int REQ_PICK = 0x8B01;

    /** 记住这次的 Activity 与口令输入框，回调时用。 */
    private static Activity pendingAct;
    private static EditText pendingPass;
    private static android.app.Dialog pendingDlg;

    private BackupImport() {
    }

    /** 统一的 M3 filled 口令框：浅底 + 圆角 + 描边 + 合适内边距，浅色主题也看得清。 */
    private static EditText passField(Activity act, Ui ui, String hint) {
        EditText e = new EditText(act);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(14));
        e.setTextColor(ui.col(M3.ON_SURFACE));
        e.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ui.col(M3.SURFACE_CONTAINER_HIGHEST));
        bg.setCornerRadius(ui.dp(12));
        bg.setStroke(Math.max(1, ui.dp(1)), ui.col(M3.OUTLINE_VARIANT));
        e.setBackground(bg);
        e.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        return e;
    }

    /** 入口：弹出「选文件 + 输口令」的小面板。 */
    static void start(final Activity act, final Ui ui) {
        LinearLayout col = ui.column();
        // 左右不再加 padding：Dlg.show 的 root 已经有 20dp 内边距，
        // 这里再加会让输入框比底部按钮多缩进 20dp，两端对不齐。
        col.setPadding(0, ui.dp(8), 0, ui.dp(4));

        TextView hint = ui.text(
                "选一个magpie导出的.magpie-backup文件，输入当初设置的口令\n"
                        + "也可以直接导入WorkBuddy的账号备份.json",
                13, M3.ON_SURFACE_VARIANT, false);
        hint.setLineSpacing(ui.dp(2), 1f);
        col.addView(hint, ui.matchWrap(0));

        final EditText pass = passField(act, ui, "备份口令（导入 WorkBuddy 账号时可留空）");
        LinearLayout.LayoutParams plp = ui.matchWrap(ui.dp(4));
        plp.height = ui.dp(48);

        // 文件选择在上、口令输入在下（用户要求上下对调；功能不变）
        final android.app.Dialog[] holder = new android.app.Dialog[1];
        TextView pick = ui.textColor("选择文件…", 14,
                ui.col(M3.ON_PRIMARY_CONTAINER), true);
        ui.noWrap(pick);
        pick.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 14));
        pick.setGravity(android.view.Gravity.CENTER);
        pick.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        pick.setOnClickListener(v -> {
            if (holder[0] != null && holder[0].isShowing()) holder[0].dismiss();
            pickFile(act, pass);
        });
        // 上下 12dp / 8dp，配合口令框 4dp，视觉间距对称不空旷
        LinearLayout.LayoutParams pp = ui.matchWrap(ui.dp(12));
        pp.bottomMargin = ui.dp(8);
        col.addView(pick, pp);
        col.addView(pass, plp);

        holder[0] = Dlg.show(act, ui, "导入备份", null,
                body -> body.addView(col, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT)),
                null, null,
                new String[]{"取消"}, new Runnable[]{null});
    }

    private static void pickFile(Activity act, EditText pass) {
        pendingAct = act;
        pendingPass = pass;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        // .magpie-backup 不是注册过的 MIME，只能 */*，后缀由我们自己校验
        i.setType("*/*");
        try {
            act.startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            Toast.makeText(act, "打不开文件选择器：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 由宿主的 onActivityResult 转发过来；不是本次请求就返回 false。 */
    static boolean onResult(Activity act, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_PICK) {
            return false;
        }
        Activity target = pendingAct == null ? act : pendingAct;
        String pass = pendingPass == null ? "" : pendingPass.getText().toString();
        pendingAct = null;
        pendingPass = null;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            return true;
        }
        final Uri uri = data.getData();
        if (pass.isEmpty()) {
            // 没口令：先当 WorkBuddy 账号备份试试，不是这种文件再提示要口令
            doImportWb(target, uri);
            return true;
        }
        doImport(target, uri, pass);
        return true;
    }

    /**
     * 没输口令的导入：把所选文件当 WorkBuddy 账号备份处理。
     *
     * <p>识别不到就明确告诉用户「这不是 WorkBuddy 账号备份，恢复 magpie 备份要输口令」，
     * 而不是笼统地说「没有输入口令」。
     */
    private static void doImportWb(final Activity act, final Uri uri) {
        final android.app.Dialog dlg = Dlg.show(act, new Ui(act), "正在识别备份…", null,
                body -> {
                    android.widget.ProgressBar pb = new android.widget.ProgressBar(act);
                    pb.setIndeterminate(true);
                    body.addView(pb, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT));
                },
                null, null, null, null);
        dlg.setCancelable(false);
        pendingDlg = dlg;
        new Thread(() -> {
            String msg;
            try {
                byte[] bytes = readUri(act, uri);
                if (bytes.length == 0) {
                    msg = "所选文件是空的";
                } else if (!WbAccountImport.looksLike(bytes)) {
                    msg = "这不是 WorkBuddy 账号备份。\n恢复 magpie 备份需要输入口令。";
                } else {
                    msg = WbAccountImport.run(act, bytes);
                }
            } catch (Throwable e) {
                Log.w(TAG, "WorkBuddy 账号导入失败", e);
                msg = "导入失败：" + e.getMessage();
            }
            final String m = msg;
            act.runOnUiThread(() -> {
                if (dlg.isShowing()) {
                    dlg.dismiss();
                }
                Toast.makeText(act, m, Toast.LENGTH_LONG).show();
            });
        }, "magpie-wb-import").start();
    }

    /** 读所选文件（壳自己读，不受 WebView content 访问限制）。 */
    private static byte[] readUri(Activity act, Uri uri) throws java.io.IOException {
        try (InputStream in = act.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new java.io.IOException("读不到所选文件");
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static void doImport(final Activity act, final Uri uri, final String pass) {
        final android.app.Dialog dlg = Dlg.show(act, new Ui(act), "正在导入备份…", null,
                body -> {
                    android.widget.ProgressBar pb =
                            new android.widget.ProgressBar(act);
                    pb.setIndeterminate(true);
                    body.addView(pb, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT));
                },
                null, null, null, null);
        dlg.setCancelable(false);
        pendingDlg = dlg;
        new Thread(() -> {
            try {
                // ① 壳自己读文件（不经过 WebView，所以不受 allowContentAccess 影响）
                byte[] bytes;
                try (InputStream in = act.getContentResolver().openInputStream(uri)) {
                    if (in == null) {
                        throw new java.io.IOException("读不到所选文件");
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    bytes = bos.toByteArray();
                }
                if (bytes.length == 0) {
                    throw new java.io.IOException("所选文件是空的");
                }

                // ①.5 切掉壳侧附加段：内核只认它自己那份原始字节
                BackupExtra.Split sp = BackupExtra.split(bytes);
                byte[] kernelBytes = sp.kernel;

                // ② 顺手在 HOME 留一份（只留内核那份，和网页导出的位置一致）
                String name = guessName(uri);
                File keep = new File(GatewayService.homeDir(act), name);
                try (FileOutputStream o = new FileOutputStream(keep)) {
                    o.write(kernelBytes);
                }

                // ③ POST /api/backup/import
                String b64 = Base64.encodeToString(kernelBytes, Base64.NO_WRAP);
                JSONObject body = new JSONObject();
                body.put("data", b64);
                body.put("pass", pass);
                // 与网页默认勾选一致：模型/库/记忆/用量/登录/agent 设置都带
                body.put("agents", true);
                body.put("library", true);
                body.put("skills", true);
                body.put("mcp", true);
                body.put("memory", true);
                body.put("usage", true);
                body.put("signIns", true);
                body.put("agentFiles", true);

                MagpieApi.Result r = MagpieApi.post(act, "/api/backup/import",
                        body.toString(), 120_000);
                final String msg;
                if (r == null || !r.ok()) {
                    String said = r == null ? "无响应" : r.why();
                    msg = "导入失败：" + said;
                } else {
                    // 内核导入成功后，再把插件登录凭据写回（WorkBuddy 等）
                    String extraMsg = BackupExtra.restore(act, sp.extra, pass);
                    JSONObject j = r.json();
                    if (j == null) {
                        msg = "导入完成（内核没有返回明细）"
                                + (extraMsg == null ? "" : "\n" + extraMsg);
                    } else {
                        int added = j.optInt("Added", 0);
                        int replaced = j.optInt("Replaced", 0);
                        msg = "导入完成：新增 " + added + " 个供应商，替换 " + replaced + " 个"
                                + (j.has("Profiles") ? "，配置方案 " + j.optInt("Profiles") : "")
                                + (extraMsg == null ? "" : "\n" + extraMsg);
                    }
                }
                act.runOnUiThread(() -> {
                    if (dlg.isShowing()) {
                        dlg.dismiss();
                    }
                    Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                });
            } catch (Throwable e) {
                Log.w(TAG, "导入失败", e);
                final String m = String.valueOf(e.getMessage());
                act.runOnUiThread(() -> {
                    if (dlg.isShowing()) {
                        dlg.dismiss();
                    }
                    Toast.makeText(act, "导入失败：" + m, Toast.LENGTH_LONG).show();
                });
            } finally {
                pendingDlg = null;
            }
        }, "magpie-backup-import").start();
    }

    private static byte[] readFile(File f) throws java.io.IOException {
        try (InputStream in = new java.io.FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static String guessName(Uri uri) {
        String s = uri.getLastPathSegment();
        if (s == null || s.trim().isEmpty()) {
            return "imported.magpie-backup";
        }
        s = s.substring(s.lastIndexOf('/') + 1).trim();
        return s.isEmpty() ? "imported.magpie-backup" : s;
    }
    // ------------------------------------------------------------------
    // 导出
    // ------------------------------------------------------------------

    /**
     * 导出备份并把文件落到手机公共「下载」目录。
     *
     * <p>先把口令问出来，再调 {@code /api/backup/export}（默认全选：供应商与 API Key、
     * 资源库、技能、MCP、记忆、用量、登录账号、agent 设置）。magpie 把文件写到
     * {@code $HOME}（也就是 {@code filesDir/home}）并返回 {@code ~/xxx.magpie-backup}，
     * 用户在任何文件管理器里都看不到；所以拿到路径后由壳把它复制到公共下载目录。
     */
    static void startExport(final Activity act, final Ui ui) {
        LinearLayout col = ui.column();
        // 左右不再加 padding：Dlg.show 的 root 已经有 20dp 内边距，
        // 这里再加会让输入框比底部按钮多缩进 20dp，两端对不齐。
        col.setPadding(0, ui.dp(8), 0, ui.dp(4));

        TextView hint = ui.text(
                "将导出：供应商与 API Key、资源库插件、MCP 服务器、技能、记忆、"
                        + "用量历史、登录的账号，以及 agent 的模型设置。\n"
                        + "不含 WorkBuddy 账号数据——请用「导出 WorkBuddy 备份」单独导出，"
                        + "这样 magpie 备份可以直接导入电脑版。\n"
                        + "文件用口令加密，导入时需要同一个口令。",
                13, M3.ON_SURFACE_VARIANT, false);
        hint.setLineSpacing(ui.dp(2), 1f);
        col.addView(hint, ui.matchWrap(0));

        final EditText pass1 = passField(act, ui, "设置口令");
        LinearLayout.LayoutParams p1 = ui.matchWrap(ui.dp(12));
        p1.height = ui.dp(48);
        col.addView(pass1, p1);

        final EditText pass2 = passField(act, ui, "再输一次");
        LinearLayout.LayoutParams p2 = ui.matchWrap(ui.dp(6));
        p2.height = ui.dp(48);
        col.addView(pass2, p2);

        Dlg.show(act, ui, "导出备份", null,
                body -> body.addView(col, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT)),
                "导出", () -> {
                    String a = pass1.getText().toString();
                    String b = pass2.getText().toString();
                    if (a.isEmpty()) {
                        Toast.makeText(act, "请设置一个口令", Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (!a.equals(b)) {
                        Toast.makeText(act, "两次输入的口令不一致", Toast.LENGTH_LONG).show();
                        return;
                    }
                    doExport(act, a);
                },
                new String[]{"取消"}, new Runnable[]{null});
    }

    private static void doExport(final Activity act, final String pass) {
        final android.app.Dialog dlg = Dlg.show(act, new Ui(act), "正在导出备份…", null,
                body -> {
                    android.widget.ProgressBar pb =
                            new android.widget.ProgressBar(act);
                    pb.setIndeterminate(true);
                    body.addView(pb, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT));
                },
                null, null, null, null);
        dlg.setCancelable(false);
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("pass", pass);
                // 默认全选：key / 资源库 / 技能 / MCP / 记忆 / 用量 / 登录账号 / agent 设置
                body.put("keys", true);
                body.put("library", true);
                body.put("skills", true);
                body.put("mcp", true);
                body.put("memory", true);
                body.put("usage", true);
                body.put("signIns", true);
                body.put("agentFiles", true);

                MagpieApi.Result r = MagpieApi.post(act, "/api/backup/export",
                        body.toString(), 180_000);
                if (r == null || !r.ok()) {
                    throw new java.io.IOException(r == null ? "无响应" : r.why());
                }
                JSONObject j = r.json();
                String said = j == null ? "" : j.optString("path", "");
                if (said.isEmpty()) {
                    throw new java.io.IOException("内核没有返回备份路径");
                }

                // 返回形如 "~/magpie-2026-12-10.magpie-backup"
                String name = said;
                int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
                if (slash >= 0) {
                    name = name.substring(slash + 1);
                }
                File src = new File(GatewayService.homeDir(act), name);
                if (!src.isFile()) {
                    throw new java.io.IOException("找不到刚导出的文件：" + said);
                }

                // 只导出内核原始备份：不带 WorkBuddy 账号（plugin-auth.json），
                // 保证电脑版 magpie 能直接导入。WorkBuddy 数据走独立备份。
                final File saved = ExportUtil.saveToDownload(act, src, name,
                        "application/octet-stream");
                act.runOnUiThread(() -> {
                    if (dlg.isShowing()) {
                        dlg.dismiss();
                    }
                    Toast.makeText(act,
                            "已导出到下载目录：\n" + saved.getName(), Toast.LENGTH_LONG).show();
                });
            } catch (Throwable e) {
                Log.w(TAG, "导出失败", e);
                final String m = String.valueOf(e.getMessage());
                act.runOnUiThread(() -> {
                    if (dlg.isShowing()) {
                        dlg.dismiss();
                    }
                    Toast.makeText(act, "导出失败：" + m, Toast.LENGTH_LONG).show();
                });
            }
        }, "magpie-backup-export").start();
    }
}
