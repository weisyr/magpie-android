package com.magpie.android;

import android.view.View;
import android.graphics.drawable.GradientDrawable;
import android.view.animation.AnimationUtils;
import android.widget.ProgressBar;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 一页 tab 的公共骨架：一个竖着滚的容器 + 「正在读取 / 读不到」的兜底。
 *
 * <p>刷新的节奏固定：主线程开个圈 → 后台线程取 JSON → 回主线程重画。
 * 后台失败一律走 {@link #failed}，页面上给出原因和「重试」，而不是白屏 ——
 * magpie 的内部接口改字段时，这是唯一能保证 App 不崩的地方。
 */
abstract class NativePage {

    final NativeHome host;
    final Ui ui;
    final PullToRefresh layout;
    final ScrollView scroll;
    final LinearLayout content;

    private final TextView refreshHint;

    volatile boolean loading;
    /** 是否已绘制过真实内容（首绘后置 true，缓存优先只用于首绘）。 */
    protected boolean painted = false;
    /** 缓存态「缓存 · 更新中…」提示，网络失败/超时后要撤掉。 */
    protected TextView cacheHint;
    private boolean pendingForceRefresh = false;
    /** done() 里补刷时也要带 asked=1（否则被先行的 load 消费掉标志后拿到缓存）。 */
    private boolean pendingAskQuota = false;
    /**
     * 本次 load 是「用户回前台/切页看的强刷」：额度页据此绕过内核 last=1 缓存、
     * 用真数据（providersFull / asked=1）。后台轮询的 refresh(false) 不会置位。
     */
    protected boolean forcedVisible = false;
    /** 后台真正在跑着的加载：onDetach 不清它，避免快速回挂时并发第二份 load。 */
    private volatile boolean inFlight;
    /**
     * 下一次 load() 拉额度时带上 {@code asked=1}（真正去问供应商）。
     * 只在「用户打开/回到前台/手动下拉」这类动作里置位，后台轮询不置位，
     * 免得每 40 秒就把所有供应商问一遍。
     */
    protected boolean askQuotaNext;

    /** 全 App 共享：上一次真正带 asked=1 问供应商的时间，避免切页签时反复问。 */
    protected static long sLastQuotaAskAt;
    long lastLoadAt;

    /** 页面上现在挂的是「网关正在启动」而不是内容，刷 spinner 没意义。 */
    private boolean waiting;
    /** 等待态的实时标题/说明/进度条，由 bootStatus 每 250ms 刷新。 */
    private TextView waitTitle;
    private TextView waitSub;
    private TextView waitDetail;
    private ProgressBar waitBar;
    private Runnable waitTick;
    /** 等待态代际：重复 showWaiting 时旧轮询自动作废。 */
    private int waitGen;

    /** 已经为了「magpie 还在读」重取了几次。 */
    private int rechecks;

    /** 挂起还没跑的重试，页面被换掉时要撤掉，否则它会在后台一直请求。 */
    private Runnable pendingRecheck;

    /** 页面还挂在这个 tab 上吗；false 时不再排新的重试。 */
    private boolean attached = true;

    /** 页面现在是否挂在当前 tab 上（子页面用它决定要不要起常驻轮询）。 */
    boolean isAttached() {
        return attached;
    }

    NativePage(NativeHome host) {
        this.host = host;
        this.ui = host.ui;

        scroll = new ScrollView(host);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);

        content = new LinearLayout(host);
        content.setOrientation(LinearLayout.VERTICAL);
        // 底部留白 = 悬浮胶囊的高度 + 一点余量：内容铺到屏幕底边（胶囊
        // 下面才有东西透出来），同时最后一张卡能滚到胶囊上方不被挡住。
        content.setPadding(0, ui.dp(4), 0,
                NativeHome.bottomInset(ui) + ui.dp(16));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        refreshHint = ui.text("", 11.5f, M3.ON_SURFACE_VARIANT, false);
        refreshHint.setGravity(android.view.Gravity.CENTER);
        refreshHint.setPadding(0, ui.dp(2), 0, ui.dp(6));

        // 下拉刷新：滚到顶再往下拽就重读这一页（60 秒内节流，只转动画）
        layout = new PullToRefresh(host, scroll, ui);
        layout.setOnRefresh(() -> pullRefresh());
    }

    View view() {
        return layout;
    }

    // ------------------------------------------------------------------
    // v3 共用件（菜单第三版风格）：白卡 18 圆角、15.5sp 分区标题、
    // 54dp 左缩进分隔线、渐变主按钮 / 白底幽灵按钮。各 tab 页共用。
    // ------------------------------------------------------------------

    /** v3 页面卡：ui.card(18) 白卡 + cardWithMargin 同款外边距与内边距。 */
    protected LinearLayout pageCard() {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(ui.card(18));
        if (ui.style.elevationDp > 0) {
            box.setElevation(ui.dp(ui.style.elevationDp));
        } else {
            box.setElevation(ui.dp(1));
        }
        int p = ui.dp(ui.style.console ? 18 : 16);
        box.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(Ui.GAP_16), ui.dp(6), ui.dp(Ui.GAP_16), ui.dp(6));
        box.setLayoutParams(lp);
        return box;
    }

    /**
     * v3 分区标题：28dp 彩色圆底图标 + 15.5sp 粗标题 + 可选 12sp 尾注。
     * 和 {@link Pastel#sectionHeader} 同一套几何，只把标题从 15sp 抬到
     * 15.5sp（v3 分区标题字号）。
     */
    protected LinearLayout sectionHead(int iconRes, String title, int hue, String trailing) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);

        LinearLayout box = new LinearLayout(host);
        box.setGravity(android.view.Gravity.CENTER);
        box.setBackground(Pastel.circle(host, hue));
        android.widget.ImageView iv = new android.widget.ImageView(host);
        iv.setImageResource(iconRes);
        iv.setColorFilter(Pastel.fgFilter(host, hue));
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int s = ui.dp(15);
        box.addView(iv, new LinearLayout.LayoutParams(s, s));
        int boxDp = ui.dp(28);
        row.addView(box, new LinearLayout.LayoutParams(boxDp, boxDp));

        TextView t = ui.text(title, 15.5f, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(9);
        row.addView(t, tlp);

        if (trailing != null) {
            row.addView(ui.text(trailing, 12, M3.ON_SURFACE_VARIANT, false));
        }
        return row;
    }

    /** v3 行间分隔线：1px OUTLINE_VARIANT，左留 54dp 图标位。 */
    protected View rowDivider() {
        return SheetKit.divider(host, ui);
    }

    /**
     * 卡片里纯文字列表的行间分隔线：左右和正文对齐（不缩进），上下各留 10dp。
     *
     * <p>{@link #rowDivider()} 左边缩进 54dp 是给「图标块 + 文字」那种行留位的，
     * 用量页的模型排行 / 最近请求没有图标，用它会比文字短一截，看着像没对齐。
     * 上下空隙必须一样，否则线会贴着上面那行、离下面那行远。
     */
    protected View listDivider() {
        return SheetKit.divider(host, ui, 0, 0, 10);
    }

    /** v3 主操作：PRIMARY → TERTIARY 渐变满宽按钮（和 Dlg 主按钮同一条渐变）。 */
    protected TextView primaryButton(String label) {
        TextView b = ui.button(label, Ui.BTN_GRADIENT, 15, M3.ON_PRIMARY,
                16, 13, 0, 0, 14);
        return b;
    }

    /** v3 次操作：白底幽灵按钮（和 Dlg 次按钮同一套）。 */
    protected TextView ghostButton(String label) {
        TextView b = ui.button(label, Ui.BTN_CARD, 14, M3.ON_SURFACE,
                8, 12, 0, 0, 14);
        return b;
    }

    // ------------------------------------------------------------------
    // 顶部共享筛选条（周期胶囊 + 供应商/模型下拉）
    //
    // 概览页和用量页共用这一条：它是固定的、不随页面左右滑动的那两行。
    // 两页各自持有自己的选中值，切页后宿主把条刷新成新页的值。
    // 只有这两页返回 true，别的页（账号/脱敏/路由）没有这条。
    // ------------------------------------------------------------------

    /** 本页是否用顶部那条共享筛选条。 */
    boolean usesSharedFilter() {
        return false;
    }

    /** 共享条上要显示的当前周期。 */
    String filterPeriod() {
        return "today";
    }

    /** 共享条上要显示的当前供应商筛选（空串 = 全部）。 */
    String filterProviderFilter() {
        return "";
    }

    /** 共享条上要显示的当前模型筛选（空串 = 全部）。 */
    String filterModelFilter() {
        return "";
    }

    /** 供应商下拉的选项列表；null = 不显示这个下拉。 */
    java.util.List<String> filterProviderOptions() {
        return null;
    }

    /** 模型下拉的选项列表；null = 不显示这个下拉。 */
    java.util.List<String> filterModelOptions() {
        return null;
    }

    /** 用户在共享条上换了周期。 */
    void onFilterPeriod(String v) {
    }

    /** 用户在共享条上换了供应商。 */
    void onFilterProvider(String v) {
    }

    /** 用户在共享条上换了模型。 */
    void onFilterModel(String v) {
    }

    /** 宿主重建共享条用的回调（选项列表变了就调一次）。 */
    private Runnable filterRebuild;

    void setFilterRebuild(Runnable r) {
        filterRebuild = r;
    }

    /** 本页的筛选选项变了：告诉宿主重建那条共享条。 */
    protected void notifyFilterOptionsChanged() {
        Runnable r = filterRebuild;
        if (r != null) {
            host.post(r);
        }
    }

    /** 页面的标题名（给下拉刷新提示用）。 */
    abstract String name();

    /** 后台线程里做网络请求，拿到数据后自己 post 回主线程画。 */
    abstract void load();

    /**
     * 页面被换掉 / App 退到后台时收尾：撤掉挂起的额度重试，并标记为分离。
     *
     * <p>子类可以覆盖，但**必须先调 super**——否则 {@link #recheckLater()}
     * 排下的那几次「额度还在读，再问一次」会一直在后台打接口。
     */
    void onDetach() {
        attached = false;
        if (pendingRecheck != null) {
            host.post(() -> host.cancel(pendingRecheck));
            pendingRecheck = null;
        }
        // 注意：这里只清 loading（让下拉圈收掉），但**不清 inFlight** ——
        // onDetach 时后台 load() 可能还在跑，清掉它会让快速回挂时又起一份
        // load（并发两份、数据错乱）。让在飞的 load 走自己的 done()/failed()
        // 收尾即可（所有 load 路径都会调 done）。
        loading = false;
        if (layout != null) {
            layout.finishRefresh();
        }
    }

    /** 重新挂上（切回这个 tab 时由 {@link NativeHome#selectTab} 调）。 */
    void onAttach() {
        attached = true;
    }

    /**
     * 再点一次当前 tab 时调：收起本页展开的卡片并回到顶部。
     *
     * <p>默认只回顶部；账号页覆盖它，把展开的供应商/账号卡片全部收起。
     */
    void collapseAndScrollTop() {
        scroll.post(() -> scroll.smoothScrollTo(0, 0));
    }

    /**
     * 清空内容层并重建，**但保持滚动位置**。
     *
     * <p>直接 `removeAllViews()` 会让内容高度瞬间归零，ScrollView 就把
     * scrollY 收成 0；新内容填好后再滚不回原位。表现出来就是「自动刷新时
     * 页面突然往下跳一下」，跟手动下拉刷新一样。
     *
     * <p>做法：先记下 scrollY，重建完在下一帧恢复。
     *
     * @param rebuild 真正重建内容的动作（里面自己 addView）
     */
    void rebuildKeepingScroll(final Runnable rebuild) {
        final int y = scroll.getScrollY();
        rebuild.run();
        if (y > 0) {
            // 布局还没完成时 scrollTo 会被夹到 0，等一帧再滚
            scroll.post(() -> scroll.scrollTo(0, y));
        }
    }

    /**
     * 重画的目标容器。
     *
     * <p>默认就是整页 {@link #content}；固定表头的页面（比如用量页的周期条）
     * 覆盖成自己的内容层，这样「正在读取 / 读不到」只会换掉下面那块，表头还在。
     */
    LinearLayout renderTarget() {
        return content;
    }

    // ------------------------------------------------------------------
    // 刷新
    // ------------------------------------------------------------------

    void refresh(boolean force) {
        if (loading || inFlight) {
            GatewayService.appendLog("[ui] refresh " + name() + " 跳过（忙 loading="
                    + loading + " inFlight=" + inFlight + "）");
            return;
        }
        if (!force && System.currentTimeMillis() - lastLoadAt < 30000) {
            GatewayService.appendLog("[ui] refresh " + name() + " 跳过（TTL "
                    + (System.currentTimeMillis() - lastLoadAt) + "ms）");
            return;
        }
        GatewayService.appendLog("[ui] refresh " + name() + " force=" + force);
        loading = true;
        inFlight = true;
        lastLoadAt = System.currentTimeMillis();
        host.post(() -> {
            // 空页面直接上「正在读取」大字，不要再叠一条小提示；
            // 等待网关启动时也不叠
            if (renderTarget().getChildCount() == 0) {
                showLoading();
            } else if (!waiting) {
                headerSpinner(true);
            }
        });
        host.bg(() -> {
            try {
                load();
            } catch (Throwable t) {
                final String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                host.post(() -> {
                    inFlight = false;
                    loading = false;
                    headerSpinner(false);
                    failed("读取失败：" + msg);
                    // 异常分支也必须收掉下拉圈：否则 PullToRefresh 的
                    // refreshing 一直是 true，后续下拉全被拒，看着像卡死。
                    if (layout != null) {
                        layout.finishRefresh();
                    }
                });
            }
        });
    }

    /**
     * 下拉刷新专用：60 秒内重复下拉只转动画、不真正重新拉数据。
     *
     * <p>为什么单独一个方法：{@code refresh(true)} 还被切周期、重试、账号
     * 刷新这些按钮用，那些必须真正刷新。只有下拉这个入口要节流。
     */
    void pullRefresh() {
        if (loading) {
            layout.finishRefresh();
            return;
        }
        askQuotaNext = true;
        if (System.currentTimeMillis() - lastLoadAt < 60_000) {
            // 只转一下动画表示收到了，不发请求
            headerSpinner(true);
            host.postDelayed(() -> {
                headerSpinner(false);
                if (layout != null) {
                    layout.finishRefresh();
                }
            }, 600);
            return;
        }
        refresh(true);
    }

    /** 撤掉「缓存 · 更新中…」提示（网络失败/超时、转而显示缓存时调用）。 */
    protected void clearCacheHint() {
        if (cacheHint != null) {
            android.view.ViewParent p = cacheHint.getParent();
            if (p instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) p).removeView(cacheHint);
            }
            cacheHint = null;
        }
    }

    /** 后台任务收尾：一定要调用，否则页面会一直卡在加载态。 */
    void done() {
        host.post(() -> {
            inFlight = false;
            loading = false;
            waiting = false;
            waitGen++;
            painted = true;
            forcedVisible = false;
            headerSpinner(false);
            if (layout != null) {
                layout.finishRefresh();
            }
            if (pendingForceRefresh) {
                pendingForceRefresh = false;
                if (pendingAskQuota) {
                    pendingAskQuota = false;
                    askQuotaNext = true;   // 补刷必须带 asked=1
                }
                host.post(() -> refresh(true));
            }
        });
    }

    /**
     * 让这页的「30 秒 TTL」失效：下次 refresh 一定真的去拉数据。
     *
     * <p>回前台时把**所有**页面都标脏，这样切到任意一页都是最新数据
     * （所见即所得），而不是被上次的 lastLoadAt 挡住。
     */
    void invalidate() {
        lastLoadAt = 0;
    }

    /** 回前台/从网页返回时强刷：正在加载就记下，加载完(done)立刻再刷一次。 */
    void forceRefreshOnReturn() {
        refreshVisible();
    }

    /**
     * 「用户此刻正在看这页」式的刷新：所见即所得。
     *
     * <p>和后台轮询的 {@code refresh(false)} 严格分开：这里**一定**带
     * {@code asked=1} 让内核真的去问供应商/重读账号，而不只是回它上次缓存的
     * 那份（在 magpie 网页里增删账号后，内核的「上次缓存」还是旧的，只有
     * asked=1 才会变）。同时把内容缓存和 TTL 一起作废。
     *
     * <p>只有前台可见时会调（onResume / 切页 / 下拉），后台定时器绝不调，
     * 所以「问供应商很慢很费电」的代价只在用户真的在看时付。
     */
    void refreshVisible() {
        forcedVisible = true;
        askQuotaNext = true;
        // 注意：这里**不**更新 sLastQuotaAskAt。那个时间戳原本是给 45 秒节流
        // 用的，而节流的本意只是「后台两页间来回滑别反复问供应商」——用户
        // 回前台/切页是明确在看，不该被它挡住（旧代码在这里更新它，正好把
        // 45 秒内切到另一张额度页的 asked 给挡掉了）。
        QuotaCache.reset();
        clearQuotaCache();
        if (loading || inFlight) {
            // 竞态：正在跑的那次 load 可能已经把 askQuotaNext 消费掉了，
            // 等它 done() 再刷时 asked 就变成 false。用一个专门的重刷标志，
            // done() 里重新置位，保证那次一定带 asked=1。
            pendingForceRefresh = true;
            pendingAskQuota = true;
            return;
        }
        refresh(true);
    }

    /** 清掉本页自己的额度结果缓存；有这类缓存的页（概览/账号）覆写它。 */
    protected void clearQuotaCache() {
    }


    /**
     * magpie 说「额度还在读」时，过一会儿自己再问一次。
     *
     * <p>供应商额度是异步读的：第一次请求秒回一份旧卡，同时回一个
     * {@code X-Magpie-Reading: 1}，网页看到这个头就隔一会儿再问。这里一样，
     * 但只重提三次，不追着网关打。
     */
    void recheckLater() {
        if (rechecks >= 5 || !attached) {
            return;
        }
        rechecks++;
        pendingRecheck = () -> {
            pendingRecheck = null;
            if (attached) {
                refresh(true);
            }
        };
        host.postDelayed(pendingRecheck, 3000L * rechecks);
    }

    /** 一次真正的刷新后，重提计数清零。 */
    void rechecksDone() {
        rechecks = 0;
    }

    private void headerSpinner(boolean on) {
        // 爸爸 2026-11-24 定：读取过程不给用户看任何指示——下拉刷新有它自己的
        // 转圈（PullToRefresh 自带），页面内不再叠「正在读取」浮条。
        // 空方法占位：保留调用点，将来要恢复往这里加。
    }

    /** 顶部读取条：转圈 + 文字，浮在页面内容上方，不被内容重建清掉。惰性建（要用 host）。 */
    private LinearLayout spinnerBar;
    private android.view.animation.Animation spinnerAnim;
    private android.widget.ProgressBar spinnerView;

    private void ensureSpinner() {
        if (spinnerBar != null) {
            return;
        }
        spinnerView = new android.widget.ProgressBar(host);
        spinnerBar = makeSpinnerBar();
        spinnerAnim = makeSpinnerAnim();
        spinnerView.setAnimation(spinnerAnim);
    }

    private LinearLayout makeSpinnerBar() {
        LinearLayout bar = new LinearLayout(host);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(android.view.Gravity.CENTER);
        bar.setVisibility(android.view.View.GONE);
        // 不要灰色挡条：就一个转圈 + 文字，浮在页面顶部
        int pad = ui.dp(8);
        bar.setPadding(pad, ui.dp(4), pad, ui.dp(4));
        spinnerView.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
        bar.addView(spinnerView);
        refreshHint.setPadding(ui.dp(8), 0, 0, 0);
        bar.addView(refreshHint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return bar;
    }

    private android.view.animation.Animation makeSpinnerAnim() {
        android.view.animation.RotateAnimation a = new android.view.animation.RotateAnimation(
                0, 360, android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f,
                android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f);
        a.setDuration(900);
        a.setRepeatCount(android.view.animation.Animation.INFINITE);
        a.setInterpolator(host, android.R.anim.linear_interpolator);
        return a;
    }

    // ------------------------------------------------------------------
    // 三种兜底状态
    // ------------------------------------------------------------------

    void showLoading() {
        LinearLayout target = renderTarget();
        if (target == null) {
            return;
        }
        waiting = false;
        waitGen++;
        target.removeAllViews();
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(24), ui.dp(60), ui.dp(24), ui.dp(24));
        TextView t = ui.text("正在读取 magpie…", 14.5f, M3.ON_SURFACE_VARIANT, false);
        t.setGravity(android.view.Gravity.CENTER);
        box.addView(t);
        target.addView(box);
    }

    /** 网关还没起来时的等待态，跟「读不到」区分开。 */
    void showWaiting() {
        LinearLayout target = renderTarget();
        if (target == null) {
            return;
        }
        waiting = true;
        final int gen = ++waitGen;
        headerSpinner(false);
        target.removeAllViews();
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(24), ui.dp(56), ui.dp(24), ui.dp(24));
        box.setGravity(android.view.Gravity.CENTER_HORIZONTAL);

        waitTitle = ui.text("网关正在启动…", 22, M3.ON_SURFACE, true);
        waitTitle.setGravity(android.view.Gravity.CENTER);
        box.addView(waitTitle);

        // 三种状态分开说，别把「正在解压」误报成「装错包」：
        //   extracted=true           → 解压已完成，正在拉起进程
        //   extracted=false, inApk   → 正在从安装包解压（首次十几秒）
        //   extracted=false, 不在包内 → 真的装了壳子包
        boolean extracted = false;
        boolean inApk = false;
        try {
            java.io.File k = new java.io.File(GatewayService.rootDir(host), "magpie");
            java.io.File kb = new java.io.File(GatewayService.rootDir(host), "magpie.bak");
            extracted = k.isFile() || kb.isFile();
            if (!extracted) {
                try {
                    host.getAssets().open("bin/magpie.bin").close();
                    inApk = true;
                } catch (Throwable ignored) {
                    inApk = false;
                }
            }
        } catch (Throwable ignored) {
            extracted = true;
        }
        final boolean needKernelPkg = !extracted && !inApk;
        final String bootErr = GatewayService.bootError();

        final String fallbackSub = needKernelPkg
                        ? "这个安装包不含内核，且手机上还没有已安装的内核。"
                        : extracted
                        ? "内核已就绪，正在拉起网关进程…"
                        : "正在从安装包解压内核（首次启动通常十几秒，请稍候）。";
        waitSub = ui.text(fallbackSub, 12.5f,
                needKernelPkg ? M3.ERROR : M3.ON_SURFACE_VARIANT, false);
        waitSub.setGravity(android.view.Gravity.CENTER);
        waitSub.setLayoutParams(ui.matchWrap(8));
        waitSub.setLineSpacing(ui.dp(3), 1f);
        box.addView(waitSub);

        // 实时进度条：明确区分「下载安装 Bun」与「解压 magpie 内核」
        waitBar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        waitBar.setMax(100);
        waitBar.setIndeterminate(true);
        waitBar.setProgressTintList(android.content.res.ColorStateList.valueOf(ui.col(M3.PRIMARY)));
        waitBar.setLayoutParams(ui.matchWrap(12));
        box.addView(waitBar);
        waitDetail = ui.mono("", 10.5f, M3.ON_SURFACE_VARIANT);
        waitDetail.setGravity(android.view.Gravity.CENTER);
        waitDetail.setLayoutParams(ui.matchWrap(4));
        box.addView(waitDetail);

        // 真的启动失败时，把错误原文摆出来（以前只写进日志，用户看不到）
        if (bootErr != null && !bootErr.isEmpty()) {
            TextView e = ui.mono(bootErr, 11, M3.ERROR);
            e.setGravity(android.view.Gravity.CENTER);
            e.setLineSpacing(ui.dp(3), 1f);
            e.setLayoutParams(ui.matchWrap(10));
            box.addView(e);
        }

        TextView tip = ui.text(
                needKernelPkg
                        ? "请下载「完整包」（含内核，约 100MB）安装；壳子包（约 649KB）只能用于升级。"
                        : "如果卡在这里超过三分钟，点下面的「看日志」。",
                12.5f, needKernelPkg ? M3.ERROR : M3.ON_SURFACE_VARIANT, false);
        tip.setGravity(android.view.Gravity.CENTER);
        tip.setLineSpacing(ui.dp(4), 1f);
        tip.setLayoutParams(ui.matchWrap(10));
        box.addView(tip);

        TextView log = ui.pill("看日志", M3.SECONDARY_CONTAINER, M3.ON_SECONDARY_CONTAINER);
        log.setPadding(ui.dp(18), ui.dp(9), ui.dp(18), ui.dp(9));
        StringBuilder sb = new StringBuilder();
        String tail = GatewayService.lastLog(6);
        if (tail != null && !tail.trim().isEmpty()) {
            sb.append(tail.trim());
        }
        String last = sb.length() > 240 ? sb.substring(sb.length() - 240) : sb.toString();
        if (!last.isEmpty()) {
            TextView l = ui.mono(last, 10.5f, M3.ON_SURFACE_VARIANT);
            l.setLayoutParams(ui.matchWrap(16));
            box.addView(l);
        }
        target.addView(box);

        // 每 250ms 拉一次真实阶段与进度，直到页面离开等待态
        waitTick = () -> {
            if (gen != waitGen || !waiting || !attached || renderTarget() == null) {
                return;
            }
            GatewayService.BootStatus st = GatewayService.bootStatus();
            if (st != null && !st.title.isEmpty()) {
                waitTitle.setText(st.title);
                boolean bun = st.title.contains("Bun");
                waitSub.setText(bun
                        ? "正在安装/升级插件运行时 Bun，完成后自动启动网关。"
                        : st.title.contains("内核")
                        ? "正在从安装包释放 magpie 内核文件，首次启动通常十几秒。"
                        : "内核已就绪，正在拉起网关进程…");
                waitDetail.setText(st.detail == null ? "" : st.detail);
                waitBar.setIndeterminate(st.pct < 0);
                if (st.pct >= 0) {
                    waitBar.setProgress(st.pct);
                }
            } else {
                waitTitle.setText("网关正在启动…");
                waitSub.setText(fallbackSub);
                waitDetail.setText("");
                waitBar.setIndeterminate(true);
            }
            box.postDelayed(waitTick, 250);
        };
        waitTick.run();
    }

    /** 读不到时：原因 + 重试 + 打开网页兜底。 */
    void failed(String why) {
        inFlight = false;
        waitGen++;
        LinearLayout target = renderTarget();
        if (target == null) {
            return;
        }
        waiting = false;
        target.removeAllViews();

        LinearLayout box = pageCard();
        box.setPadding(ui.dp(18), ui.dp(20), ui.dp(18), ui.dp(20));

        TextView title = ui.text("这一页现在读不出来", 16, M3.ON_SURFACE, true);
        box.addView(title);

        TextView body = ui.text(why, 12.5f, M3.ON_SURFACE_VARIANT, false);
        body.setLineSpacing(ui.dp(3), 1f);
        body.setLayoutParams(ui.matchWrap(8));
        box.addView(body);

        // 密钥/拒绝一类的问题，多数是内核刚换代而壳里还存着旧凭据：
        // 走一次「菜单 → 控制后台」会重新对齐 key，再回来通常就好了。
        TextView fix = ui.text("请尝试去 菜单 → 控制后台，然后返回主界面重试。",
                12, M3.PRIMARY, true);
        fix.setLineSpacing(ui.dp(3), 1f);
        fix.setLayoutParams(ui.matchWrap(10));
        box.addView(fix);

        // 密钥不对时：给一颗可直接点的「重启网关并重试」，比让用户自己去翻菜单快
        if (why != null && why.contains("密钥")) {
            TextView heal = ui.pill("重启网关并重试", M3.PRIMARY_CONTAINER, M3.ON_PRIMARY_CONTAINER);
            heal.setPadding(ui.dp(16), ui.dp(9), ui.dp(16), ui.dp(9));
            LinearLayout.LayoutParams hlp = ui.wrap();
            hlp.topMargin = ui.dp(10);
            heal.setOnClickListener(v -> {
                GatewayService.restart(host);
                host.toastPublic("网关重启中，稍等几秒会自动重新读取");
                host.uiHandlerPostDelayed(() -> refresh(true), 3500);
            });
            box.addView(heal, hlp);
        }

        // 主操作满宽渐变按钮，次操作白底幽灵按钮（v3；原来是两颗并排小胶囊）
        TextView retry = primaryButton("重试");
        retry.setLayoutParams(ui.matchWrap(14));
        retry.setOnClickListener(v -> refresh(true));
        box.addView(retry);

        TextView web = ghostButton("打开网页");
        web.setLayoutParams(ui.matchWrap(8));
        web.setOnClickListener(v -> host.startActivity(
                new android.content.Intent(host, MainActivity.class)));
        box.addView(web);

        target.addView(box);

        TextView hint = ui.text("magpie 的接口是内部接口，升级后字段可能变。"
                + "网页界面永远是最全的，长按右上角地址栏也能直接进。",
                11.5f, M3.ON_SURFACE_VARIANT, false);
        hint.setPadding(ui.dp(24), ui.dp(14), ui.dp(24), 0);
        hint.setLineSpacing(ui.dp(2), 1f);
        target.addView(hint);
    }

    /** 空数据时的一句提示。 */
    View empty(String s) {
        LinearLayout box = pageCard();
        TextView t = ui.text(s, 13, M3.ON_SURFACE_VARIANT, false);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(0, ui.dp(24), 0, ui.dp(24));
        box.addView(t);
        return box;
    }
}
