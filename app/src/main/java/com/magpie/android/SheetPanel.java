package com.magpie.android;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 统一的底部面板（Sheet）——所有二级弹窗都走这里。
 *
 * <p>为什么要有它：以前各处直接 {@code new AlertDialog.Builder()}，出来是系统白色方框、
 * 直角、居中悬浮，跟 App 的整体观感完全不搭。这个工具做成和「菜单」同一套：
 * 贴底、顶部大圆角、拖拽条、底部预留导航栏高度、内容可滚动。
 *
 * <p>用法：
 * <pre>
 *   Dialog d = SheetPanel.show(act, ui, "标题", (list, dlg) -&gt; {
 *       list.addView(ui.text("内容", 13, M3.ON_SURFACE, false));
 *   });
 * </pre>
 *
 * <p>大标题统一规矩（2026-12-12 用户定）：21sp 粗体、离抽屉顶 20dp、
 * 标题下面不再有副标题小字、内容从标题下方 25dp 处开始。所有抽屉都走
 * 这里，所以改这一处全站跟；主菜单是另一套铬层，不受这条管。
 */
final class SheetPanel {

    interface Body {
        void build(LinearLayout list, Dialog dlg);
    }

    private SheetPanel() {
    }

    /**
     * 抽屉统一高度：屏幕高的 88%。菜单和所有 SheetPanel 共用这一处——
     * {@link #sheetHeightPx(Activity)} 是全站唯一的取值点，改一处全站跟。
     * 内容比面板高时不裁内容，面板里的 ScrollView 自己滚。
     */
    static final float SHEET_HEIGHT_FRACTION = 0.88f;

    /** 全站抽屉高度（px）：屏幕高 × {@link #SHEET_HEIGHT_FRACTION}。 */
    static int sheetHeightPx(Activity act) {
        int hp = act.getResources().getDisplayMetrics().heightPixels;
        return (int) (hp * SHEET_HEIGHT_FRACTION);
    }

    /**
     * 大标题：21sp 粗体（全站抽屉的统一字号，以界面主题抽屉为准）。
     * 标题顶离抽屉顶 25dp = 根布局上边距 13dp + 抓手条 12dp；
     * 内容从标题下方 25dp 处开始（标题下边距 25dp）。
     * 标题下面不再有副标题小字（2026-12-12 用户定，全站抽屉统一删）。
     */
    static final float TITLE_SP = 21f;
    static final int TITLE_TOP_DP = 25;
    static final int TITLE_GAP_DP = 25;

    static Dialog show(Activity act, Ui ui, String title, Body body) {
        return show(act, ui, title, body, false);
    }

    /**
     * 抽屉的可变项，默认值就是全站标准：0.88 屏高、内容区可下拉关闭。
     *
     * <p>为什么要这一层：不同内容的抽屉对高度的诉求不一样。「选择账号」这种
     * 条目很少的，撑满 0.88 屏只剩一大片空白；条目很多的时候又必须封顶、
     * 让内层列表自己滚，而且滑动列表时不能被抽屉的下拉关闭抢走手势。
     */
    static final class Opts {
        /** 高度贴合内容，而不是撑到 0.88 屏。 */
        boolean wrapHeight;
        /** 贴内容时封顶：最高不超过菜单抽屉的高度（{@link #sheetHeightPx}）。 */
        boolean capToSheet;
        /** 内容区只负责滚列表，不接管「下拉关闭」（只有抓手/标题能拖）。 */
        boolean contentDragOff;

        /** 响应式高度 + 封顶 + 列表独占滚动。 */
        static Opts responsive() {
            Opts o = new Opts();
            o.wrapHeight = true;
            o.capToSheet = true;
            o.contentDragOff = true;
            return o;
        }
    }

    /**
     * @param wrapHeight true = 抽屉高度贴合内容（用于「布局/字体大小」这种很短的
     *                   抽屉，不要硬撑到屏高 88%）；false = 全站统一 0.88 屏高。
     */
    static Dialog show(Activity act, Ui ui, String title, Body body, boolean wrapHeight) {
        Opts o = new Opts();
        o.wrapHeight = wrapHeight;
        return show(act, ui, title, body, o);
    }

    static Dialog show(Activity act, Ui ui, String title, Body body, final Opts o) {
        final Opts opt = o == null ? new Opts() : o;
        Dialog dlg = new Dialog(act, R.style.Theme_Magpie_Sheet);
        // v2：点抽屉外的空白处不给任何响应（原来样式里 windowCloseOnTouchOutside=true，
        // 点一下外面就关了）。退出只剩返回键、下滑、和页里自己的关闭按钮。
        dlg.setCanceledOnTouchOutside(false);
        // 抽屉关掉时若刚换过主题/字号，让还在下面开着的菜单重建一次，带新配色露出。
        dlg.setOnDismissListener(d -> MenuSheet.onSheetDismissed(act));

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ui.pageBg());
        float r = ui.dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        // 上边距 13dp：抓手条 12dp + 这 13dp = 标题顶离抽屉顶正好 25dp。
        root.setPadding(ui.dp(16), ui.dp(13), ui.dp(16),
                ui.dp(16) + MainActivity.barHeightOf(act, "navigation_bar_height"));

        // 拖拽条：整条可点，点一下关闭统一面板
        android.widget.FrameLayout handleWrap = new android.widget.FrameLayout(act);
        LinearLayout.LayoutParams hwlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(12));
        handleWrap.setLayoutParams(hwlp);
        View handle = new View(act);
        handle.setBackground(ui.round(ui.col(M3.OUTLINE_VARIANT), 2));
        android.widget.FrameLayout.LayoutParams hlp =
                new android.widget.FrameLayout.LayoutParams(ui.dp(32), ui.dp(4));
        hlp.gravity = Gravity.CENTER;
        handleWrap.addView(handle, hlp);
        handleWrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        root.addView(handleWrap);

        TextView titleView = null;
        if (title != null && !title.isEmpty()) {
            TextView t = ui.text(title, TITLE_SP, M3.ON_SURFACE, true);
            t.setPadding(ui.dp(4), 0, 0, ui.dp(TITLE_GAP_DP));
            root.addView(t);
            titleView = t;
        }

        DragScrollView scroll = new DragScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, opt.wrapHeight
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        try {
            body.build(list, dlg);
        } catch (Throwable t) {
            AppTrace.add("ui", "sheet !! " + t.getClass().getSimpleName());
        }

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            int hp = act.getResources().getDisplayMetrics().heightPixels;
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    opt.wrapHeight ? ViewGroup.LayoutParams.WRAP_CONTENT
                            : Math.min(sheetHeightPx(act), hp));
        }
        // 下滑关闭：抓手条和标题区直接拖；内容区只在已滚到顶且往下拉时接管，
        // 正常上下滚动不受影响。点抓手条（没拖动）还是原来的点一下关闭。
        if (titleView != null) {
            attachSwipeDismiss(dlg, root, scroll, handleWrap, titleView);
        } else {
            attachSwipeDismiss(dlg, root, scroll, handleWrap);
        }
        STATES.put(dlg, new SheetState(act, ui, body, root, bg,
                handleWrap, handle, titleView, scroll, list));
        if (opt.contentDragOff) {
            // 列表只滚自己：手指在内容区怎么拉都不关抽屉，退出只有抓手/标题下滑
            scroll.setSwipeDrag(null);
        }
        dlg.show();
        if (opt.wrapHeight && opt.capToSheet) {
            clampToSheet(act, ui, dlg, root, scroll, sheetHeightPx(act));
        }
        return dlg;
    }

    /**
     * 贴内容高度时封顶到菜单抽屉的高度。
     *
     * <p>做法：等一帧量出「除滚动区以外的固定高度」（抓手 + 标题 + 上下留白），
     * 超出就把它们减掉，剩下的给滚动区，同时把窗口高度钉在封顶值——不然
     * ScrollView 在 WRAP_CONTENT 的窗口里会一直长，列表再长也顶到屏幕边。
     */
    private static void clampToSheet(final Activity act, final Ui ui, final Dialog dlg,
                                     final View root, final ScrollView scroll, final int cap) {
        root.post(new Runnable() {
            /** 头几帧还可能没量出高度，重试几次再放弃，免得长列表顶到屏幕边。 */
            private int tries;

            @Override
            public void run() {
                int total = root.getHeight();
                if (total <= 0 && tries++ < 3) {
                    root.post(this);
                    return;
                }
                if (total <= cap || cap <= 0) {
                    return;
                }
                int fixed = Math.max(0, total - scroll.getHeight());
                int target = Math.max(ui.dp(150), cap - fixed);
                ViewGroup.LayoutParams lp = scroll.getLayoutParams();
                if (lp.height == target) {
                    return;
                }
                lp.height = target;
                scroll.setLayoutParams(lp);
                Window w = dlg.getWindow();
                if (w != null) {
                    w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, Math.min(cap, total));
                }
            }
        });
    }

    // ------------------------------------------------------------------
    // 原地重建（主题 / 布局档位抽屉里直接生效用）
    // ------------------------------------------------------------------
    /** 一扇抽屉的重建状态：主题/字号抽屉原地换肤时用（见 {@link #rebuild}）。 */
    private static final class SheetState {
        final Activity act;
        final Ui ui;
        final Body body;
        final LinearLayout root;
        final GradientDrawable bg;
        final android.widget.FrameLayout handleWrap;
        final View handle;
        final TextView titleView;
        final DragScrollView scroll;
        final LinearLayout list;

        SheetState(Activity act, Ui ui, Body body, LinearLayout root,
                   GradientDrawable bg, android.widget.FrameLayout handleWrap,
                   View handle, TextView titleView,
                   DragScrollView scroll, LinearLayout list) {
            this.act = act;
            this.ui = ui;
            this.body = body;
            this.root = root;
            this.bg = bg;
            this.handleWrap = handleWrap;
            this.handle = handle;
            this.titleView = titleView;
            this.scroll = scroll;
            this.list = list;
        }
    }

    private static final java.util.WeakHashMap<Dialog, SheetState> STATES =
            new java.util.WeakHashMap<>();

    /**
     * 原地重建一扇已经打开的抽屉：主题 / 布局档位改了之后用。
     *
     * <p>做法：先让这扇抽屉的 {@link Ui} 原地重拍快照（{@link Ui#refresh}，
     * 令牌表和缩放因子都换成新的），再把面板铬层（底色、抓手条、标题字号
     * 颜色、边距）按新 Ui 重涂一遍，最后把内容区清空、按新 Ui 重新跑一遍
     * {@link Body#build}。弹窗本身不关、窗口不重建、手势状态
     * （{@link DragScrollView} / {@link SwipeDrag}）都活在滚动区和根布局
     * 上、原样保留；滚动位置也留住。整页（Activity 背后那套）要等菜单关
     * 掉后才重建（{@link ThemeSwitch#requestRecreateOnClose}），抽屉里先
     * 看到新主题——这就是 v3「不关抽屉直接生效」的做法。
     */
    static void rebuild(Dialog dlg) {
        SheetState st = STATES.get(dlg);
        if (st == null || dlg == null || !dlg.isShowing()) {
            return;
        }
        Ui ui = st.ui;
        ui.refresh();
        st.bg.setColor(ui.pageBg());
        st.root.setPadding(ui.dp(16), ui.dp(13), ui.dp(16),
                ui.dp(16) + MainActivity.barHeightOf(st.act, "navigation_bar_height"));
        st.handleWrap.getLayoutParams().height = ui.dp(12);
        st.handleWrap.requestLayout();
        st.handle.setBackground(ui.round(ui.col(M3.OUTLINE_VARIANT), 2));
        if (st.titleView != null) {
            st.titleView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(TITLE_SP));
            st.titleView.setTextColor(ui.col(M3.ON_SURFACE));
            st.titleView.setPadding(ui.dp(4), 0, 0, ui.dp(TITLE_GAP_DP));
        }
        int sy = st.scroll.getScrollY();
        st.list.removeAllViews();
        try {
            st.body.build(st.list, dlg);
        } catch (Throwable t) {
            AppTrace.add("ui", "sheet !! " + t.getClass().getSimpleName());
        }
        st.scroll.post(new Runnable() {
            @Override
            public void run() {
                st.scroll.scrollTo(0, sy);
            }
        });
    }

    // ------------------------------------------------------------------
    // 下滑关闭（所有抽屉共用，菜单也走这里）
    // ------------------------------------------------------------------
    /**
     * 下滑关闭手势：往下拖就跟手 1:1 下移，背后遮罩跟着变淡；
     * 松手时下滑超过面板高度 25% 或向下甩得够快（&gt; 1400px/s）就滑出关闭，
     * 否则回弹归位。点抓手条（没拖动）还是点一下关闭。
     *
     * <p>v2 改成拦截式，不再是事后监听（原来那套是 bug 1 / bug 3 的根因）：
     * <ul>
     *   <li>抓手条 / 标题区：直接拖，下滑就跟手；这里把 dragView 置成可点，
     *       不然 DOWN 没人接、后面的 MOVE 根本到不了监听器。</li>
     *   <li>内容区用 {@link DragScrollView}：它在 onInterceptTouchEvent 里
     *       从 ACTION_DOWN 就开始盯手势，往下拉 + 已滚到顶时直接拦截，
     *       子 View 还没拿到手势就先收到 ACTION_CANCEL——行是可点的也抢
     *       不走手势；往上滑、横向滑、内容没到顶时一律不拦截，正常滚动。</li>
     *   <li>只响应向下的拖动，向上拖永远不接管，面板 translationY 恒 ≥ 0，
     *       所以上滑再也不会让抽屉从屏幕下方往上滑。</li>
     * </ul>
     *
     * @return 共用的手势状态机（上滑开菜单的收尾动画复用它结算）。
     */
    static SwipeDrag attachSwipeDismiss(final Dialog dlg, final View sheet,
                                        final ScrollView scroll, final View... dragViews) {
        final SwipeDrag swipe = new SwipeDrag(dlg, sheet);
        if (dragViews != null) {
            for (View v : dragViews) {
                if (v != null) {
                    // 必须是可点：不可点的 View 接不住 DOWN，整串手势就不到监听器。
                    v.setClickable(true);
                    v.setOnTouchListener(new View.OnTouchListener() {
                        @Override
                        public boolean onTouch(View view, MotionEvent e) {
                            switch (e.getActionMasked()) {
                                case MotionEvent.ACTION_DOWN:
                                    swipe.onDown(e);
                                    // 先不消费：点抓手条（没拖动）要能走到原来的点一下关闭。
                                    return false;
                                case MotionEvent.ACTION_MOVE:
                                    return swipe.onMove(e);
                                case MotionEvent.ACTION_POINTER_UP:
                                    // 正在拖的那根手指抬起：干净结算；别的手指抬起不管。
                                    if (swipe.isDragging()
                                            && e.getPointerId(e.getActionIndex())
                                                    == swipe.activePointerId()) {
                                        return swipe.onUp(e);
                                    }
                                    return false;
                                case MotionEvent.ACTION_UP:
                                case MotionEvent.ACTION_CANCEL:
                                    return swipe.onUp(e);
                                default:
                                    return false;
                            }
                        }
                    });
                }
            }
        }
        if (scroll instanceof DragScrollView) {
            ((DragScrollView) scroll).setSwipeDrag(swipe);
        }
        return swipe;
    }

    /**
     * 拦截式内容滚动区：下滑关闭的手势从这里抢，而不是等子 View 吃完再监听。
     *
     * <p>关键在分发顺序：父 View 的 onInterceptTouchEvent 每一个事件都会先过一遍，
     * 哪怕 DOWN 已经被某个可点的行接住了；一旦这里返回 true，那行立刻收到
     * ACTION_CANCEL，整串手势归我们。所以从行上起手往下拉也能关抽屉，
     * 而往上滑、横向滑、内容没到顶时一律不拦截，滚动原样。
     */
    /** 日志抽屉用：关掉「内容区下滑跟手关闭」，只留顶部抓手那一行的跟手。 */
    static void disableScrollSwipe(Dialog dlg) {
        SheetState st = STATES.get(dlg);
        if (st != null && st.scroll != null) st.scroll.setSwipeDrag(null);
    }

    static final class DragScrollView extends ScrollView {
        private SwipeDrag swipe;
        private final int touchSlop;
        private float downX;
        private float downY;
        private int downScrollY;
        private int activeId = -1;
        private boolean dragging;

        DragScrollView(android.content.Context ctx) {
            super(ctx);
            touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        }

        void setSwipeDrag(SwipeDrag swipe) {
            this.swipe = swipe;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (swipe == null) {
                return super.onInterceptTouchEvent(e);
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    downScrollY = getScrollY();
                    activeId = e.getPointerId(e.getActionIndex());
                    dragging = false;
                    // 正在跑的 fling 立刻停住：不然抓一半时内容还在自己滑，
                    // 手势要等它滑完才轮得到（「有时候失灵」的一半原因）。
                    try {
                        fling(0);
                    } catch (Exception ignored) {
                    }
                    swipe.onDown(e);
                    break;
                case MotionEvent.ACTION_MOVE: {
                    if (!dragging) {
                        int idx = e.findPointerIndex(activeId);
                        if (idx < 0) {
                            break;
                        }
                        float dx = e.getX(idx) - downX;
                        float dy = e.getY(idx) - downY;
                        // v3：4px 就认拖（原来等系统 touchSlop，前面 16~24px
                        // 手指动了面板不动）；「纵向为主」只在 4px 小窗口里
                        // 要求，超过 touchSlop 的清晰下滑直接认——内容已到
                        // 顶时往下拉本来就滚不动内容，拦截不伤滚动。
                        // 「到顶」按 scrollY <= 1 算：差 1px 没回顶就整串
                        // 手势作废，是原来「有时候失灵」的另一半原因。
                        if (dy > 0 && getScrollY() <= 1
                                && (dy > touchSlop
                                        || (dy > SwipeDrag.MIN_DRAG_PX
                                                && dy > Math.abs(dx)))) {
                            dragging = true;
                            // 内容没滚过（一下就到顶的）按 DOWN 的位置锚定，
                            // 跟手从 0 像素开始；内容先滚回顶才轮到抽屉的，
                            // 按当前手指位置锚定，不然面板会一下蹦出去。
                            swipe.beginDrag(e, getScrollY() == downScrollY);
                            return true;
                        }
                    }
                    break;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    int id = e.getPointerId(e.getActionIndex());
                    if (id == activeId) {
                        if (dragging) {
                            dragging = false;
                            swipe.onUp(e);
                            return true;
                        }
                        // 还没拖起来：把锚点换到留下的那根手指，免得
                        // 后面 MOVE 用旧坐标算出一个跳变。
                        int other = e.getActionIndex() == 0 ? 1 : 0;
                        if (e.getPointerCount() > 1 && other < e.getPointerCount()) {
                            activeId = e.getPointerId(other);
                            downX = e.getX(other);
                            downY = e.getY(other);
                            downScrollY = getScrollY();
                        }
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    activeId = -1;
                    break;
                default:
                    break;
            }
            return super.onInterceptTouchEvent(e);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (dragging && swipe != null) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_MOVE:
                        return swipe.onDragMove(e);
                    case MotionEvent.ACTION_POINTER_UP: {
                        int id = e.getPointerId(e.getActionIndex());
                        if (id == swipe.activePointerId()) {
                            dragging = false;
                            return swipe.onUp(e);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        dragging = false;
                        return swipe.onUp(e);
                    default:
                        return true;
                }
            }
            if (swipe != null && !swipe.isDragging() && getScrollY() <= 1) {
                // 内容滚回顶的半路接管：这串手势一开始内容没到顶，拦截没接上，
                // ScrollView 自己滚回顶了；手指还在往下拉，就从当前位置把
                // 抽屉接过来（锚定当前手指，不跳变），不用松手再拖一次。
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_MOVE: {
                        int idx = e.findPointerIndex(activeId);
                        if (idx >= 0) {
                            float dy = e.getY(idx) - downY;
                            float dx = e.getX(idx) - downX;
                            if (dy > 0 && (dy > touchSlop
                                    || (dy > SwipeDrag.MIN_DRAG_PX
                                            && dy > Math.abs(dx)))) {
                                dragging = true;
                                swipe.beginDrag(e, false);
                                return swipe.onDragMove(e);
                            }
                        }
                        break;
                    }
                    default:
                        break;
                }
            }
            return super.onTouchEvent(e);
        }
    }

    /** 下滑关闭的手势状态机：抓手区、内容区、上滑开菜单共用同一份。 */
    static final class SwipeDrag {

        /** 面板位置回调：{@code fraction} 0=完全展开，1=完全滑出屏下。 */
        interface Progress {
            void onProgress(float dy, float fraction);
        }

        private Progress progress;

        void setProgress(Progress p) {
            this.progress = p;
        }
        /** 松手即关的距离阈值：面板高度的 25%。 */
        private static final float DISMISS_FRACTION = 0.25f;
        /** 松手即关的速度阈值：向下 1400px/s（上滑开菜单是反向的 -1400）。 */
        private static final float FLING_VELOCITY = 1400f;
        /** 跟手从几个像素就开始认：v3 不再等系统 touchSlop（约 16~24px），
         *  前面那截手指动了、面板不动的半拍就是这么来的。 */
        static final int MIN_DRAG_PX = 4;
        /** 滑出关闭：甩得猛 120ms，一般 160ms，加速出场、不带阻尼；
         *  回弹归位 180ms，减速收尾、不带过冲。 */
        private static final int DISMISS_DURATION = 160;
        private static final int DISMISS_DURATION_FAST = 120;
        private static final int SPRING_DURATION = 180;
        /** 甩出速度超过这个就按最快那档关（见 {@link #settle}）。 */
        private static final float FAST_FLING_VELOCITY = 3000f;

        private final Dialog dlg;
        private final View sheet;

        private float downY;
        private float dragStartY;
        private float baseY;
        private float dy;
        private boolean dragging;
        private VelocityTracker vt;
        private ValueAnimator settleAnim;
        /** 结算动画是不是被新的触摸取消的：是则 onAnimationEnd 什么都不做，绝不误关/回弹。 */
        private boolean settleCancelled;
        /** 正在拖的那根手指（DOWN 时记下，第二根手指上下都不干扰它）。 */
        private int activeId = -1;
        /** 上次实际写进窗口的遮罩淡度：变化不到 0.02 就不调窗口属性，
         *  免得每个 MOVE 事件都触发一次窗口重布局、拖起来发卡。 */
        private float lastDimFactor = -1f;

        SwipeDrag(Dialog dlg, View sheet) {
            this.dlg = dlg;
            this.sheet = sheet;
        }

        /**
         * ACTION_DOWN：只停掉正在跑的结算动画（被取消的绝不误关/回弹），
         * 并记下这根手指和面板起点——v3 不再像原来那样先起一个回弹动画：
         * 那个 300ms 减速动画会在手指按下后继续把面板往上推、跟手指反着走，
         * 就是「慢半拍」的另一半原因。面板若还停在半路，松手时 onUp 自会弹回去。
         */
        void onDown(MotionEvent e) {
            cancelSettle();
            activeId = e.getPointerId(e.getActionIndex());
            downY = rawY(e);
            baseY = sheet.getTranslationY();
            dy = baseY;
            dragging = false;
            if (vt != null) {
                vt.recycle();
            }
            vt = VelocityTracker.obtain();
            vt.addMovement(e);
        }

        /** 拖动确认的那一刻：默认以 DOWN 的位置为锚点（{@code anchorAtDown}），
         * 手指从按下那一刻起动多少、面板就跟多少，前面丢的那截 touchSlop 不再
         * 欠着——那是「慢半拍」的根因。内容区晚接管时（内容先滚回顶才轮到
         * 抽屉）则以当前手指位置为锚点，不然面板会一下蹦出去
         * （{@link DragScrollView} 里那路传 false）。 */
        void beginDrag(MotionEvent e) {
            beginDrag(e, true);
        }

        void beginDrag(MotionEvent e, boolean anchorAtDown) {
            cancelSettle();
            dragging = true;
            dragStartY = anchorAtDown ? downY : rawY(e);
            if (vt == null) {
                vt = VelocityTracker.obtain();
            }
            vt.addMovement(e);
        }

        /** 正在拖的那根手指 id（-1 = 没在拖）。 */
        int activePointerId() {
            return activeId;
        }

        boolean isDragging() {
            return dragging;
        }

        /** 抓手/标题区的 MOVE：4px 就认拖（原来等系统 touchSlop，前面
         *  16~24px 手指动了面板不动）；没拖够阈值就不消费，点一下关闭照常。 */
        boolean onMove(MotionEvent e) {
            if (vt != null) {
                vt.addMovement(e);
            }
            if (!dragging) {
                if (rawY(e) - downY <= MIN_DRAG_PX) {
                    return false;
                }
                beginDrag(e);
            }
            return onDragMove(e);
        }

        /** 已确认拖动后的 MOVE：只认向下，跟手 1:1，translationY 恒 ≥ 0。
         *  用正在拖的那根手指的坐标（第二根手指上下不干扰）。 */
        boolean onDragMove(MotionEvent e) {
            if (vt != null) {
                vt.addMovement(e);
            }
            float cur = rawY(e) - dragStartY;
            dy = Math.max(0f, baseY + cur);
            applyDrag(dy);
            return true;
        }

        /**
         * 正在拖的那根手指的屏幕 Y（minSdk 24，没有 API 29 的
         * {@code getRawY(int)}，用「原始坐标 − 相对坐标」这个恒等式换算）。
         */
        private float rawY(MotionEvent e) {
            if (activeId < 0) {
                return e.getRawY();
            }
            int idx = e.findPointerIndex(activeId);
            if (idx < 0) {
                return e.getRawY();
            }
            return e.getRawY() - e.getY() + e.getY(idx);
        }

        /** UP/CANCEL/主动手指抬起：拖过就结算，没拖过不消费；面板若还停在半路就弹回去。 */
        boolean onUp(MotionEvent e) {
            if (vt != null) {
                vt.addMovement(e);
            }
            boolean wasDragging = dragging;
            dragging = false;
            activeId = -1;
            if (!wasDragging) {
                if (vt != null) {
                    vt.recycle();
                    vt = null;
                }
                float cur = sheet.getTranslationY();
                if (cur > 0) {
                    settle(false, cur, sheetHeight(), 0);
                }
                return false;
            }
            float vy = 0;
            if (vt != null) {
                try {
                    vt.computeCurrentVelocity(1000);
                    vy = vt.getYVelocity();
                } catch (Exception ignored) {
                }
                vt.recycle();
                vt = null;
            }
            int h = sheetHeight();
            boolean dismiss = e.getActionMasked() != MotionEvent.ACTION_CANCEL
                    && (dy > h * DISMISS_FRACTION || vy > FLING_VELOCITY);
            settle(dismiss, dy, h, vy);
            return true;
        }

        /** 跟手：面板下移 dy，背后遮罩按进度变淡。 */
        void applyDrag(float dy) {
            if (!dlg.isShowing()) {
                return;
            }
            sheet.setTranslationY(dy);
            float frac = clamp(dy / sheetHeight(), 0f, 1f);
            setDim(1f - frac);
            if (progress != null) {
                progress.onProgress(dy, frac);
            }
        }

        /**
         * 松手结算：关就滑出屏幕再 dismiss，留就回弹到 0。
         *
         * <p>v3 收起要干脆：关只用 160ms（甩得猛 &gt; 3000px/s 时 120ms），
         * 插值器是平实的 AccelerateInterpolator(1.0f)——原来 240ms +
         * AccelerateInterpolator(1.5f) 是个慢启动的阻尼曲线，卡片先犹豫
         * 一下才走；回弹也从 300ms 收到 180ms。两路都不带过冲、不带弹簧。
         */
        void settle(final boolean dismiss, float fromDy, final int height, float vy) {
            cancelSettle();
            settleCancelled = false;
            settleAnim = ValueAnimator.ofFloat(fromDy, dismiss ? height : 0f);
            settleAnim.setDuration(dismiss
                    ? (vy > FAST_FLING_VELOCITY ? DISMISS_DURATION_FAST : DISMISS_DURATION)
                    : SPRING_DURATION);
            settleAnim.setInterpolator(dismiss
                    ? new AccelerateInterpolator(1.0f)
                    : new DecelerateInterpolator(2f));
            settleAnim.addUpdateListener(anim -> {
                float cur = (float) anim.getAnimatedValue();
                if (!dlg.isShowing()) {
                    return;
                }
                sheet.setTranslationY(cur);
                // 遮罩淡度直接由当前位置算，和拖动时同一条公式：
                // 滑出时淡到 0，回弹时从松手那刻的淡度平滑回到满。
                float frac = clamp(cur / height, 0f, 1f);
                setDim(1f - frac);
                if (progress != null) {
                    progress.onProgress(cur, frac);
                }
            });
            settleAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    // 被新触摸取消的结算动画：什么都不做，绝不误关、绝不回弹。
                    if (settleCancelled) {
                        return;
                    }
                    if (!dlg.isShowing()) {
                        return;
                    }
                    if (dismiss) {
                        try {
                            dlg.dismiss();
                        } catch (Exception ignored) {
                        }
                    } else {
                        sheet.setTranslationY(0f);
                        setDim(1f, true);
                    }
                }
            });
            settleAnim.start();
        }

        void cancelSettle() {
            if (settleAnim != null) {
                settleCancelled = true;
                settleAnim.cancel();
                settleAnim = null;
            }
        }

        /** 面板高：跟手时用实时高，兜底用统一的 88% 屏高。 */
        int sheetHeight() {
            int h = sheet.getHeight();
            if (h > 0) {
                return h;
            }
            return sheetHeightPx((Activity) sheet.getContext());
        }

        /** 遮罩淡度：1 = 初始（跟手按进度变淡），0 = 全透。 */
        private void setDim(float factor) {
            setDim(factor, false);
        }

        /**
         * v3：淡度变化不到 0.02 就不碰窗口属性——原来每个 MOVE 都调一次
         * {@code setAttributes()}，等于每帧都走一次窗口重布局，拖起来发卡。
         * 结算收尾（{@code force=true}）一定写到底，免得停在 0.99 这种半截值。
         */
        private void setDim(float factor, boolean force) {
            factor = clamp(factor, 0f, 1f);
            if (!force && lastDimFactor >= 0f
                    && Math.abs(factor - lastDimFactor) < 0.02f) {
                return;
            }
            lastDimFactor = factor;
            try {
                Window w = dlg.getWindow();
                if (w == null) {
                    return;
                }
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.dimAmount = baseDim() * factor;
                w.setAttributes(lp);
            } catch (Exception ignored) {
            }
        }

        private float baseDim = -1f;

        /** 遮罩初始淡度：窗口属性里的 dimAmount（上滑开菜单会先把它置 0 再显式设回来）。 */
        private float baseDim() {
            if (baseDim < 0) {
                try {
                    Window w = dlg.getWindow();
                    baseDim = (w != null) ? w.getAttributes().dimAmount : 0.5f;
                } catch (Exception ignored) {
                    baseDim = 0.5f;
                }
            }
            return baseDim;
        }

        /** 显式定遮罩初始淡度（上滑开菜单：先读出来再把窗口 dim 置 0 用）。 */
        void setBaseDim(float v) {
            baseDim = v;
        }

        private static float clamp(float v, float lo, float hi) {
            return Math.max(lo, Math.min(hi, v));
        }
    }
}
