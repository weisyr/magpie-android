package com.magpie.android;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.Switch;
import android.content.res.ColorStateList;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Locale;

/**
 * 更新页：问一次 GitHub（其实是 magpie 的发布清单），把新版拉下来换掉旧二进制。
 *
 * <p>magpie 本体是那个 ELF，不是这个 APK，所以更新完 Web UI 也跟着变新 ——
 * 重启网关就位。APK 里的 UI 只有这一页和设置页。
 */
public class UpdateActivity extends Activity {

    private static final String TAG = "MagpieUpdate";
    /** 壳子包首次安装、手机上没有内核时自动进入并直接下载内核。 */
    public static final String EXTRA_AUTO_INSTALL = "auto_install";
    /** 结果 Intent 标记：这次是「下载并安装」成功（回滚成功不带）。宿主据此关菜单抽屉。 */
    public static final String EXTRA_INSTALLED = "installed";

    private TextView curVersion;
    private TextView latestVersion;
    private TextView status;
    private TextView notes;
    private ProgressBar progress;
    private Button check;
    private Button updateNow;
    private Button openPage;
    private Button rollback;
    private Button changeSource;
    private Button testSource;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean busy;
    private boolean autoInstall;
    /** 说明区容器与当前显示的说明 View：showRelease 反复调用时换子 View，不摘占位。 */
    private android.view.ViewGroup notesSlot;
    private View notesShown;
    private int notesIndex;
    /** v3 样式工具：白卡 / 渐变按钮都走它。 */
    private Ui uiKit;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            paint();
            if (busy || Updater.isRunning()) {
                ui.postDelayed(this, 400);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_update);
        setTitle(R.string.update_title);
        uiKit = new Ui(this);
        // 沉浸状态栏：内容铺到状态栏下面，状态栏区透出页面自己的底色，
        // 和页面连成一片，不再有断层（Ui.setupImmersive）。
        Ui.setupImmersive(this, uiKit);

        int sbId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (sbId > 0) {
            View page = findViewById(R.id.update_root);
            page.setPadding(page.getPaddingLeft(),
                    getResources().getDimensionPixelSize(sbId) + page.getPaddingTop(),
                    page.getPaddingRight(),
                    page.getPaddingBottom() + Ui.navBarHeight(this));
        }

        curVersion = findViewById(R.id.cur_version);
        latestVersion = findViewById(R.id.latest_version);
        status = findViewById(R.id.update_status);
        notes = findViewById(R.id.notes);
        notesSlot = (android.view.ViewGroup) notes.getParent();
        notesIndex = notesSlot.indexOfChild(notes);
        notesShown = notes;
        progress = findViewById(R.id.progress);
        check = findViewById(R.id.check);
        updateNow = findViewById(R.id.update_now);
        openPage = findViewById(R.id.open_page);
        rollback = findViewById(R.id.rollback);
        changeSource = findViewById(R.id.change_source);
        testSource = findViewById(R.id.test_source);

        android.widget.Button tipBtn = findViewById(R.id.toggle_tip);
        tipBtn.setText(Prefs.kernelUpdateTip(this) ? R.string.update_tip_on : R.string.update_tip_off);
        tipBtn.setOnClickListener(v -> {
            boolean now = !Prefs.kernelUpdateTip(this);
            Prefs.setKernelUpdateTip(this, now);
            tipBtn.setText(now ? R.string.update_tip_on : R.string.update_tip_off);
        });

        check.setOnClickListener(v -> checkForUpdates(true));
        updateNow.setOnClickListener(v -> installNow());
        openPage.setOnClickListener(v -> {
            String url = Updater.RELEASES_PAGE;
            Updater.Release r = Updater.lastChecked();
            if (r != null && r.page.length() > 0) {
                url = r.page;
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                Toast.makeText(this, url, Toast.LENGTH_LONG).show();
            }
        });
        rollback.setOnClickListener(v -> confirmRollback());
        changeSource.setOnClickListener(v -> UpdateMirror.showPicker(this,
                () -> checkForUpdates(true)));
        testSource.setOnClickListener(v -> {
            status.setText(R.string.update_testing);
            UpdateMirror.testCurrentAsync(this, this::showTestResult);
        });

        applyTheme();
        showLocalVersion();
        autoInstall = getIntent().getBooleanExtra(EXTRA_AUTO_INSTALL, false);
        Updater.Release known = Updater.lastChecked();
        if (known != null) {
            showRelease(known);
        }
        if (autoInstall) {
            status.setText("首次安装：正在自动获取 magpie 内核…");
            checkForUpdates(false);
        } else if (Updater.isRunning()) {
            busy = true;
            ui.post(tick);
        } else if (known == null && System.currentTimeMillis() - Prefs.lastCheck(this) > 60_000) {
            checkForUpdates(false);
        }
    }

    /** v3：白卡 + 渐变主按钮 + 白底幽灵次按钮。 */
    private void applyTheme() {
        int[] c = M3.current(this);
        findViewById(R.id.update_root).setBackgroundColor(M3.pageBg(this, c));

        ((TextView) findViewById(R.id.update_title)).setTextColor(c[M3.ON_SURFACE]);
        for (int id : new int[]{R.id.card_versions, R.id.card_notes}) {
            View card = findViewById(id);
            card.setBackground(uiKit.card(18));
            if (uiKit.style.elevationDp > 0) {
                card.setElevation(uiKit.dp(uiKit.style.elevationDp));
            } else {
                card.setElevation(uiKit.dp(1));
            }
        }

        int[][] texts = {{R.id.label_current, M3.ON_SURFACE_VARIANT},
                {R.id.label_latest, M3.ON_SURFACE_VARIANT},
                {R.id.label_notes, M3.ON_SURFACE_VARIANT},
                {R.id.cur_version, M3.ON_SURFACE},
                {R.id.latest_version, M3.ON_SURFACE},
                {R.id.update_status, M3.ON_SURFACE_VARIANT},
                {R.id.notes, M3.ON_SURFACE_VARIANT}};
        for (int[] pair : texts) {
            ((TextView) findViewById(pair[0])).setTextColor(c[pair[1]]);
        }

        filled(check, c);
        filled(updateNow, c);
        outlined(openPage, c);
        outlined(rollback, c);
        outlined(changeSource, c);
        outlined(testSource, c);
        // 新加的「内核更新提示」按钮也统一样式，否则是系统默认灰
        Button tip = findViewById(R.id.toggle_tip);
        if (tip != null) {
            outlined(tip, c);
        }

        progress.setProgressTintList(ColorStateList.valueOf(c[M3.PRIMARY]));
        progress.setProgressBackgroundTintList(
                ColorStateList.valueOf(c[M3.SURFACE_CONTAINER_HIGHEST]));
    }

    /** v3 主操作：PRIMARY → TERTIARY 渐变（和菜单主卡同一条渐变）。 */
    private void filled(Button b, int[] c) {
        b.setBackground(Dlg.primaryGradient(uiKit, 20));
        b.setTextColor(c[M3.ON_SURFACE]);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setAlpha(b.isEnabled() ? 1f : 0.45f);
    }

    /** v3 次操作：白底幽灵按钮（Dlg 里次按钮同款：白卡底 + 深字）。 */
    private void outlined(Button b, int[] c) {
        b.setBackground(uiKit.card(14));
        b.setTextColor(c[M3.ON_SURFACE]);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
    }

    /** 「下载并安装」启用态 + alpha 一起改：只 setEnabled 不改 alpha 会一直半灰。 */
    private void setUpdateEnabled(boolean on) {
        updateNow.setEnabled(on);
        updateNow.setAlpha(on ? 1f : 0.45f);
    }

    private void showTestResult(String result) {
        if (!alive()) return;
        Dlg.show(this, uiKit, getString(R.string.update_test_result), result,
                null, getString(android.R.string.ok), null, null, null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Updater.isRunning() || busy) {
            ui.post(tick);
        } else {
            paint();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(tick);
    }

    // ------------------------------------------------------------------

    private void showLocalVersion() {
        String cached = Prefs.installedVersion(this);
        if (cached.length() > 0) {
            curVersion.setText(cached);
        }
        new Thread(() -> {
            String v = Updater.localVersion(this);
            if (v.length() == 0) {
                return;
            }
            ui.post(() -> { if (alive()) curVersion.setText(v); });
        }, "magpie-version").start();
    }

    private void checkForUpdates(boolean loud) {
        if (busy || Updater.isRunning()) {
            return;
        }
        busy = true;
        status.setText(R.string.update_checking);
        setUpdateEnabled(false);
        ui.post(tick);
        new Thread(() -> {
            try {
                Updater.Release rel = Updater.latest(this);
                String local = Updater.localVersion(this);
                if (local.length() == 0) {
                    local = Prefs.installedVersion(this);
                }
                boolean newer = Updater.newer(rel.version, local);
                Prefs.noteChecked(this, newer ? rel.version : "");
                final String localFinal = local;
                ui.post(() -> {
                    busy = false;
                    if (!alive()) return;
                    showRelease(rel);
                    curVersion.setText(localFinal.length() > 0 ? localFinal : "?");
                    setUpdateEnabled(rel.hasAsset());
                    boolean localNewer = Updater.newer(localFinal, rel.version);
                    if (newer) {
                        status.setText(R.string.update_available);
                    } else if (localNewer) {
                        status.setText(getString(R.string.update_local_newer, rel.version));
                    } else {
                        status.setText(R.string.update_up_to_date);
                    }
                    if (!rel.hasAsset() && newer) {
                        status.setText("这一版没有 " + Updater.assetName());
                    }
                    if (autoInstall) {
                        autoInstall = false;
                        if (rel.hasAsset()) {
                            status.setText("首次安装：正在自动下载 magpie 内核…");
                            installNow();
                        } else {
                            status.setText("自动安装失败：这一版没有 "
                                    + Updater.assetName() + "，请更换更新源后重试");
                        }
                    }
                    paint();
                });
            } catch (IOException e) {
                final String why = e.getMessage();
                ui.post(() -> {
                    busy = false;
                    if (!alive()) return;
                    status.setText("检查失败：" + why + "\n可点「更换更新源」换镜像后重试。");
                    paint();
                    if (loud) {
                        Toast.makeText(this, why, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "magpie-check").start();
    }

    private void showRelease(Updater.Release rel) {
        latestVersion.setText(rel.version);
        // 复用供应商管理插件说明页的 Markdown 渲染器。
        // 旧写法每次都摘 notes 占位再塞渲染 View：第一次摘掉后 notes 就没父容器了，
        // 第二次检查（或进页已显示缓存版再点检查）notes.getParent() 为 null 直接崩，
        // 进程没了，更新页和底下的菜单抽屉一起销毁。改成记住容器与当前子 View 反复换。
        View next;
        if (rel.notes != null && rel.notes.trim().length() > 0) {
            next = PluginMarkdown.renderView(this, new Ui(this), rel.notes.trim());
        } else {
            notes.setText("（这一版没有说明）");
            next = notes;
        }
        if (next == notesShown) {
            return;
        }
        if (next.getParent() != null) {
            ((android.view.ViewGroup) next.getParent()).removeView(next);
        }
        int idx = notesSlot.indexOfChild(notesShown);
        if (idx < 0) {
            idx = Math.min(notesIndex, notesSlot.getChildCount());
        } else {
            notesSlot.removeViewAt(idx);
        }
        notesSlot.addView(next, idx);
        notesShown = next;
    }

    /** 异步回调回来时页面还在不在：用户已退出就别再碰 View/弹 Toast/开弹窗。 */
    private boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

    private void installNow() {
        if (busy || Updater.isRunning()) {
            Toast.makeText(this, R.string.update_working, Toast.LENGTH_SHORT).show();
            return;
        }
        Updater.Release rel = Updater.lastChecked();
        if (rel == null) {
            checkForUpdates(true);
            return;
        }
        busy = true;
        Updater.markRunning("准备下载…");
        setUpdateEnabled(false);
        check.setEnabled(false);
        check.setAlpha(0.45f);
        progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);
        ui.post(tick);

        new Thread(() -> {
            String installed = null;
            String failure = null;
            try {
                installed = Updater.install(this, rel, new Updater.Step() {
                    @Override
                    public void status(String text) {
                        Updater.setStage(text);
                    }

                    @Override
                    public void progress(long done, long total) {
                        Updater.setProgress(done, total);
                    }
                });
            } catch (IOException e) {
                failure = e.getMessage();
                Log.e(TAG, "更新失败", e);
            }
            final String ok = installed;
            final String bad = failure;
            ui.post(() -> {
                busy = false;
                if (!alive()) return;
                check.setEnabled(true);
                check.setAlpha(1f);
                if (ok != null) {
                    Updater.markDone();
                    curVersion.setText(ok);
                    latestVersion.setText(ok);
                    status.setText(R.string.update_done);
                    progress.setProgress(100);
                    // 换上的二进制要重启才跑得起来；重启完 WebView 会自己重新加载
                    GatewayService.restart(UpdateActivity.this);
                    Toast.makeText(this, "已更新到 " + ok, Toast.LENGTH_LONG).show();
                    // 安装成功：销毁本页，宿主收到标记后连菜单抽屉一起关。
                    setResult(RESULT_OK, new Intent().putExtra(EXTRA_INSTALLED, true));
                    ui.postDelayed(this::finish, 1200);
                } else {
                    Updater.markFailed(bad);
                    status.setText("更新失败：" + bad);
                    progress.setVisibility(View.GONE);
                    setUpdateEnabled(true);
                }
                paint();
            });
        }, "magpie-install").start();
    }

    private void confirmRollback() {
        if (busy || Updater.isRunning()) {
            return;
        }
        Dlg.show(this, uiKit, null, getString(R.string.update_confirm_rollback),
                null, getString(android.R.string.ok), this::doRollback,
                new String[]{getString(android.R.string.cancel)}, new Runnable[]{null});
    }

    private void doRollback() {
        busy = true;
        status.setText("回滚中…");
        new Thread(() -> {
            String failure = null;
            try {
                Updater.rollback(this);
            } catch (IOException e) {
                failure = e.getMessage();
            }
            final String bad = failure;
            ui.post(() -> {
                busy = false;
                if (!alive()) return;
                if (bad == null) {
                    showLocalVersion();
                    status.setText(R.string.update_rollback_done);
                    GatewayService.restart(UpdateActivity.this);
                    setResult(RESULT_OK);
                } else {
                    status.setText("回滚失败：" + bad);
                }
            });
        }, "magpie-rollback").start();
    }

    // ------------------------------------------------------------------

    /** 把静态状态画到界面上；下载中重进这一页也能接着看。 */
    private void paint() {
        if (Updater.isRunning()) {
            progress.setVisibility(View.VISIBLE);
            String s = Updater.stage();
            long d = Updater.done();
            long t = Updater.total();
            if (t > 0 && d >= 0) {
                int pct = (int) Math.min(100, Math.max(0, d * 100 / t));
                progress.setProgress(pct);
                status.setText(String.format(Locale.ROOT, "%s  %s / %s", s, mb(d), mb(t)));
            } else {
                status.setText(s);
            }
            setUpdateEnabled(false);
            check.setEnabled(false);
            check.setAlpha(0.45f);
            return;
        }
        // 非运行态：确保「检查更新」是可用的实色按钮（曾因 setEnabled(false) 后未复位而变灰）
        check.setEnabled(true);
        check.setAlpha(1f);
        String err = Updater.error();
        if (err != null && err.length() > 0) {
            progress.setVisibility(View.GONE);
            status.setText("失败：" + err);
        }
    }

    private static String mb(long n) {
        if (n < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.0f KB", n / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", n / (1024.0 * 1024.0));
    }
}
