package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 壳（APK）自更新流程：查最新 tag → 确认 → 下载 APK → 拉起系统安装器。
 *
 * <p>抽出来是为了让两个入口共用：原生主界面（{@link NativeHome}）和旧的
 * 网页壳（{@link MainActivity}）。两边逻辑一样，只有对话框配色不一样。
 */
final class ShellUpdateFlow {

    private static final String TAG = "MagpieShellUpdate";

    private ShellUpdateFlow() {
    }

    /**
     * 检查「多久去问一次 GitHub」。
     *
     * <p>以前是 24 小时，而且**只要这次检查成功（哪怕没发现新版）就把时间戳刷新**，
     * 于是「今天查过一次、明天才发新版」这种最常见的情况会整整一天都不再查，
     * 用户就一直看不到更新提醒。改成 1 小时：一天最多 24 次匿名请求，
     * 对 GitHub 的限额（每小时 60 次）毫无压力，发版后一小时内就能提醒到。
     */
    private static final long CHECK_INTERVAL_MS = 60L * 60 * 1000;

    /** 同一个版本提醒过一次后，多久内不再重复弹（用户点了「取消」就别一直烦）。 */
    private static final long PROMPT_INTERVAL_MS = 24L * 60 * 60 * 1000;

    /**
     * 静默检查：看到新版就问一句要不要装。
     *
     * @param onStyle 给对话框上色的回调，可以是 null
     */
    static void autoCheck(final Activity act, final Style onStyle) {
        if (!Prefs.shellAutoCheck(act)) {
            return;
        }
        final long now = System.currentTimeMillis();
        // 换了版本（刚装了新包）就无视间隔立刻查一次：否则「装完新版本来想看看
        // 有没有更新」会被上一次的时间戳挡住，最长还要等满一个间隔。
        boolean versionChanged =
                !ShellUpdater.localVersion(act).equals(Prefs.shellCheckedVersion(act));
        if (!versionChanged && now - Prefs.shellLastCheck(act) < CHECK_INTERVAL_MS) {
            return;
        }
        ShellUpdater.check(act, r -> {
            if (!r.ok()) {
                return; // 网络失败这次不算，下次再试
            }
            Prefs.noteShellChecked(act, r.latestTag);
            if (!ShellUpdater.newer(r.latestTag, ShellUpdater.localVersion(act))) {
                return;
            }
            // 同一个版本 24 小时内只提醒一次：用户可能是有意先不更新的
            if (r.latestTag.equals(Prefs.shellPromptedVersion(act))
                    && now - Prefs.shellPromptedAt(act) < PROMPT_INTERVAL_MS) {
                return;
            }
            Prefs.noteShellPrompted(act, r.latestTag);
            final String mirror = Prefs.shellMirror(act);
            final Ui ui = new Ui(act);
            Dlg.buttonsOnly(Dlg.show(act, ui, act.getString(R.string.shell_update_title),
                    act.getString(R.string.shell_update_auto_found, r.latestTag)
                            + pkgNote(r),
                    body -> notesBlock(act, ui, body, r.notes, r.latestTag),
                    act.getString(R.string.shell_download_install),
                    () -> {
                        if (r.hasApk()) {
                            downloadAndInstall(act, ShellUpdater.mirrored(mirror, r.downloadUrl),
                                    onStyle);
                        } else {
                            openPage(act, r.page);
                        }
                    },
                    new String[]{act.getString(R.string.shell_open_page),
                            act.getString(android.R.string.cancel)},
                    new Runnable[]{() -> openPage(act, r.page), null}));
        });
    }

    /**
     * 把发布说明铺到对话框正文里：可滚动的等宽小字块，最多占屏高约 1/3。
     * 没有说明时什么都不加（老 Release 的 body 可能是空的）。
     */
    /**
     * 把发布说明铺到对话框正文里：一个可滚动的说明块。
     *
     * <p>{@code notes} 为空时不当场放弃——列表接口被限流、或者走了 atom 兜底时
     * Release 的 body 常常是空的，只显示「发现新版本 X」等于什么都没说。这时候
     * 按 tag 再问一次，拿到了就填进同一个容器里。
     */
    private static void notesBlock(final android.app.Activity act, final Ui ui,
                                   final android.widget.LinearLayout body, String notes,
                                   final String tag) {
        // 容器先占位，异步拿到正文后往里塞，不改变弹窗高度节奏
        final android.widget.LinearLayout slot = new android.widget.LinearLayout(act);
        slot.setOrientation(android.widget.LinearLayout.VERTICAL);
        body.addView(slot);
        String cleaned = cleanNotes(notes);
        if (!cleaned.isEmpty()) {
            fillNotes(act, ui, slot, cleaned);
            return;
        }
        new Thread(() -> {
            final String fetched = cleanNotes(ShellUpdater.notesFor(act, tag));
            if (fetched.isEmpty()) {
                return;
            }
            act.runOnUiThread(() -> {
                if (act.isFinishing() || slot.getChildCount() > 0) {
                    return;
                }
                fillNotes(act, ui, slot, fetched);
            });
        }, "magpie-notes").start();
    }

    /** 真正画出「更新内容 + 说明块」。 */
    private static void fillNotes(android.app.Activity act, Ui ui,
                                  android.widget.LinearLayout slot, String text) {
        android.widget.TextView cap = ui.text("更新内容", 12,
                ui.col(M3.ON_SURFACE_VARIANT), true);
        cap.setPadding(ui.dp(2), 0, 0, ui.dp(6));
        slot.addView(cap);

        android.widget.TextView tv = ui.text(text, 12, ui.col(M3.ON_SURFACE), false);
        tv.setLineSpacing(ui.dp(3), 1f);
        int pad = ui.dp(12);
        tv.setPadding(pad, pad, pad, pad);
        tv.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 12));

        android.widget.ScrollView sv = new android.widget.ScrollView(act);
        sv.setVerticalScrollBarEnabled(true);
        sv.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 12));
        sv.addView(tv, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        int h = Math.min(ui.dp(240),
                Math.round(act.getResources().getDisplayMetrics().heightPixels * 0.34f));
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, h);
        slot.addView(sv, lp);
        android.widget.LinearLayout.LayoutParams slotLp =
                new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        slotLp.topMargin = ui.dp(14);
        slot.setLayoutParams(slotLp);
    }

    /**
     * 把 Release 正文理成能看的样子。
     *
     * <p>两条来路差别很大：API 给的是 Markdown，atom 给的是「HTML 再转义一层」的
     * 字符串（{@code &lt;h1&gt;…}）。所以先反转义、再去标签、最后收拾 Markdown 记号，
     * 顺序反了就会把 {@code <h1>} 当正文留给你看。
     */
    static String cleanNotes(String raw) {
        if (raw == null) {
            return "";
        }
        String t = raw.replace("\r\n", "\n").replace("\r", "\n");
        // 反转义（atom 内容是被转义过的 HTML）
        for (int i = 0; i < 2; i++) {
            t = t.replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&quot;", "\"").replace("&#39;", "'")
                    .replace("&amp;", "&");
        }
        // 结构性标签换成换行，其余标签直接去掉
        t = t.replaceAll("(?i)<br\\s*/?>", "\n");
        t = t.replaceAll("(?i)</(p|div|li|ul|ol|h[1-6]|blockquote|tr)>", "\n");
        t = t.replaceAll("(?i)<li[^>]*>", "· ");
        t = t.replaceAll("<[^>]+>", "");
        // Markdown 记号
        t = t.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
        t = t.replace("**", "").replace("__", "");
        t = t.replaceAll("(?m)^\\s*[-*+]\\s+", "· ");
        t = t.replaceAll("(?m)^\\s*>\\s?", "");
        // 收拾空行
        t = t.replaceAll("[ \\t]+\\n", "\n");
        t = t.replaceAll("\n{3,}", "\n\n").trim();
        return t;
    }

    /** 手动检查壳更新（菜单里的「检查 App 更新」）。 */
    static void checkNow(final Activity act, final Style onStyle) {
        final String local = ShellUpdater.localVersion(act);
        ShellUpdater.check(act, r -> {
            final Ui ui = new Ui(act);
            if (!r.ok()) {
                Dlg.buttonsOnly(Dlg.show(act, ui, act.getString(R.string.shell_update_title),
                        act.getString(R.string.shell_update_failed, r.error)
                                + "\n可换一个更新源（镜像）后重试。",
                        null,
                        act.getString(android.R.string.ok), null,
                        new String[]{act.getString(R.string.update_change_source)},
                        new Runnable[]{() -> UpdateMirror.showPicker(act, null)}));
                return;
            }
            if (!ShellUpdater.newer(r.latestTag, local)) {
                Dlg.buttonsOnly(Dlg.show(act, ui, act.getString(R.string.shell_update_title),
                        act.getString(R.string.shell_update_latest, local),
                        null,
                        act.getString(android.R.string.ok), null, null, null));
                return;
            }
            final String mirror = Prefs.shellMirror(act);
            if (!r.hasApk()) {
                openPage(act, r.page);
                return;
            }
            final String url = ShellUpdater.mirrored(mirror, r.downloadUrl);
            String mirrorName = mirror == null || mirror.isEmpty()
                    ? act.getString(R.string.shell_mirror_official) : mirror;
            Dlg.buttonsOnly(Dlg.show(act, ui, act.getString(R.string.shell_update_title),
                    act.getString(R.string.shell_update_available_download,
                            r.latestTag, mirrorName) + pkgNote(r),
                    body -> notesBlock(act, ui, body, r.notes, r.latestTag),
                    act.getString(R.string.shell_download_install),
                    () -> downloadAndInstall(act, url, onStyle),
                    new String[]{act.getString(R.string.shell_open_page),
                            act.getString(android.R.string.cancel)},
                    new Runnable[]{() -> openPage(act, r.page), null}));
        });
    }

    /** 提示本次下载哪种包：壳子包（不换内核）/ 完整包。没有可下 APK 时返回空串。 */
    private static String pkgNote(ShellUpdater.Result r) {
        if (r == null || !r.hasApk()) {
            return "";
        }
        return "\n\n本次下载：" + pkgKindLabel(r.downloadUrl);
    }

    private static boolean isShellApk(String url) {
        return url != null && url.toLowerCase(java.util.Locale.US).endsWith("-shell.apk");
    }

    private static String pkgKindLabel(String url) {
        return isShellApk(url) ? "壳子包（不换内核）" : "完整包";
    }

    private static void openPage(Activity act, String url) {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception ignored) {
        }
    }

    /** 下载到 cacheDir/apk/ 再拉起安装器。 */
    static void downloadAndInstall(final Activity act, final String url, final Style onStyle) {
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            final Ui ui = new Ui(act);
            Dlg.buttonsOnly(Dlg.show(act, ui, act.getString(R.string.shell_update_title),
                    act.getString(R.string.shell_need_unknown_source),
                    null,
                    act.getString(R.string.shell_go_settings),
                    () -> {
                        try {
                            act.startActivity(new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + act.getPackageName())));
                        } catch (Exception e) {
                            Toast.makeText(act, R.string.shell_install_failed,
                                    Toast.LENGTH_LONG).show();
                        }
                    },
                    new String[]{act.getString(android.R.string.cancel)},
                    new Runnable[]{null}));
            return;
        }
        // v3：Dlg.show 的不定进度弹窗（和 FileManager 打包中同一套），无按钮、不可取消。
        final android.app.Dialog pd = Dlg.show(act, new Ui(act),
                act.getString(R.string.shell_downloading), null,
                body -> {
                    android.widget.ProgressBar pb = new android.widget.ProgressBar(act);
                    pb.setIndeterminate(true);
                    body.addView(pb, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT));
                }, null, null, null, null);
        pd.setCancelable(false);
        new Thread(() -> {
            File apk = null;
            String error = null;
            try {
                File dir = new File(act.getCacheDir(), "apk");
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new IOException("无法创建下载目录");
                }
                apk = new File(dir, "magpie-update.apk");
                download(url, apk);
            } catch (IOException e) {
                error = e.getMessage();
                Log.w(TAG, "下载 APK 失败: " + e);
            }
            final File file = apk;
            final String why = error;
            act.runOnUiThread(() -> {
                if (pd.isShowing()) {
                    pd.dismiss();
                }
                if (why != null || file == null) {
                    final Ui ui = new Ui(act);
                    Dlg.buttonsOnly(Dlg.show(act, ui, act.getString(R.string.shell_update_title),
                            act.getString(R.string.shell_download_failed, why)
                                    + "\n\n可到 Release 页手动下载完整包（没装内核、或壳子包不适用时，请下完整包）。",
                            null,
                            act.getString(android.R.string.ok), null,
                            new String[]{act.getString(R.string.shell_open_page)},
                            new Runnable[]{() -> openPage(act, ShellUpdater.releasesPage())}));
                    return;
                }
                Toast.makeText(act, "已下载" + pkgKindLabel(url) + "，正在打开安装器…",
                        Toast.LENGTH_SHORT).show();
                install(act, file);
            });
        }, "magpie-apk-download").start();
    }

    private static void install(Activity act, File apk) {
        try {
            // 走 "apk/<名>" 路径分段（ApkFileProvider 按第一段分发到 cacheDir/apk）。
            Uri uri = Uri.parse("content://" + ApkFileProvider.AUTHORITY + "/apk/" + apk.getName());
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Exception e) {
            Log.w(TAG, "拉起安装器失败: " + e);
            Toast.makeText(act, R.string.shell_install_failed, Toast.LENGTH_LONG).show();
        }
    }

    private static void download(String url, File dest) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", "magpie-android-shell");
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15_000);
        c.setReadTimeout(60_000);
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            File tmp = new File(dest.getAbsolutePath() + ".tmp");
            try (InputStream in = c.getInputStream();
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                out.flush();
            }
            if (!tmp.renameTo(dest)) {
                throw new IOException("写不出目标文件");
            }
        } finally {
            c.disconnect();
        }
    }

    /**
     * 对话框上色的回调（原生界面按 M3 令牌，旧壳也按令牌）。
     *
     * <p>v3 起各弹窗改走 {@link Dlg#show}，自带同一套样式，不再经过这里；
     * 保留接口只是为了不改调用方签名。
     */
    interface Style {
        void apply(AlertDialog dlg);
    }

    /** 给原生界面用的一份现成配色。 */
    static Style m3(final Context ctx, final Ui ui) {
        return dlg -> Ui.styleAlertDialog(ui, dlg);
    }
}
