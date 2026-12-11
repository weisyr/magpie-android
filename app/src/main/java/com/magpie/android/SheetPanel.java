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
 *   Dialog d = SheetPanel.show(act, ui, "标题", "副标题", (list, dlg) -&gt; {
 *       list.addView(ui.text("内容", 13, M3.ON_SURFACE, false));
 *   });
 * </pre>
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

    static Dialog show(Activity act, Ui ui, String title, String subtitle, Body body) {
        Dialog dlg = new Dialog(act, R.style.Theme_Magpie_Sheet);

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ui.pageBg());
        float r = ui.dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(ui.dp(16), ui.dp(10), ui.dp(16),
                ui.dp(16) + MainActivity.barHeightOf(act, "navigation_bar_height"));

        // 拖拽条：整条可点，点一下关闭统一面板
        android.widget.FrameLayout handleWrap = new android.widget.FrameLayout(act);
        LinearLayout.LayoutParams hwlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(28));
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
            TextView t = ui.text(title, 21, M3.ON_SURFACE, true);
            t.setPadding(ui.dp(4), 0, 0, ui.dp(4));
            root.addView(t);
            titleView = t;
        }
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = ui.text(subtitle, 12.5f, M3.ON_SURFACE_VARIANT, false);
            s.setLineSpacing(ui.dp(2), 1f);
            s.setPadding(ui.dp(4), 0, 0, ui.dp(10));
            root.addView(s);
        }

        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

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
                    Math.min(sheetHeightPx(act), hp));
        }
        // 下滑关闭：抓手条和标题区直接拖；内容区只在已滚到顶且往下拉时接管，
        // 正常上下滚动不受影响。点抓手条（没拖动）还是原来的点一下关闭。
        if (titleView != null) {
            attachSwipeDismiss(dlg, root, scroll, handleWrap, titleView);
        } else {
            attachSwipeDismiss(dlg, root, scroll, handleWrap);
        }
        dlg.show();
        return dlg;
    }

    // ------------------------------------------------------------------
    // 下滑关闭（所有抽屉共用，菜单也走这里）
    // ------------------------------------------------------------------

    /**
     * 下滑关闭手势：往下拖就跟手 1:1 下移，背后遮罩跟着变淡；
     * 松手时下滑超过面板高度 25% 或向下甩得够快（&gt; 1400px/s）就滑出关闭，
     * 否则回弹归位。点抓手条（没拖动）还是点一下关闭。
     *
     * <p>接管规则，滚动不能坏：
     * <ul>
     *   <li>抓手条 / 标题区：直接拖，下滑就跟手。</li>
     *   <li>内容 ScrollView：只有已经滚到顶（scrollY == 0）且往下拉时才接管；
     *       内容没到顶、或往上滑时，一律交给 ScrollView 自己滚。</li>
     *   <li>只响应向下的拖动，向上拖永远不接管。</li>
     * </ul>
     *
     * @param dlg       要关的弹窗
     * @param sheet     跟着手指移动的整张面板（root）
     * @param scroll    面板里的内容滚动区（可为 null，就只有抓手/标题能拖）
     * @param dragViews 抓手条、标题这些直接能拖的区域
     */
    static void attachSwipeDismiss(final Dialog dlg, final View sheet,
                                   final ScrollView scroll, final View... dragViews) {
        final SwipeDismiss swipe = new SwipeDismiss(dlg, sheet, scroll);
        if (dragViews != null) {
            for (View v : dragViews) {
                if (v != null) {
                    v.setOnTouchListener(swipe);
                }
            }
        }
        if (scroll != null) {
            scroll.setOnTouchListener(swipe);
        }
    }

    /** 一份手势状态，供抓手区和内容区共用。 */
    private static final class SwipeDismiss implements View.OnTouchListener {
        /** 松手即关的距离阈值：面板高度的 25%。 */
        private static final float DISMISS_FRACTION = 0.25f;
        /** 松手即关的速度阈值：向下 1400px/s。 */
        private static final float FLING_VELOCITY = 1400f;
        /** 滑出关闭 240ms，加速出场；回弹归位 300ms，减速收尾。 */
        private static final int DISMISS_DURATION = 240;
        private static final int SPRING_DURATION = 300;

        private final Dialog dlg;
        private final View sheet;
        private final ScrollView scroll;
        private final int touchSlop;

        private float downY;
        private float dy;
        private boolean dragging;
        private VelocityTracker vt;
        private ValueAnimator settleAnim;

        SwipeDismiss(Dialog dlg, View sheet, ScrollView scroll) {
            this.dlg = dlg;
            this.sheet = sheet;
            this.scroll = scroll;
            this.touchSlop = ViewConfiguration.get(sheet.getContext()).getScaledTouchSlop();
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            boolean isScrollView = (scroll != null && v == scroll);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = e.getRawY();
                    dy = 0;
                    dragging = false;
                    cancelSettle();
                    if (vt != null) {
                        vt.recycle();
                    }
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    // 先不消费：点抓手条（没拖动）要能走到原来的点一下关闭；
                    // 内容区同理，小幅移动先交给 ScrollView。
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (vt != null) {
                        vt.addMovement(e);
                    }
                    float cur = e.getRawY() - downY;
                    if (!dragging) {
                        // 还没开始拖：只有「往下拉 + 超过系统触摸阈值」才接管。
                        // 内容区额外要求已经滚到顶，否则就是正常滚动。
                        if (cur <= touchSlop) {
                            return false;
                        }
                        if (isScrollView && scroll != null && scroll.getScrollY() > 0) {
                            return false;
                        }
                        dragging = true;
                        // 接管手势后把按压态清掉：回弹回来时抓手条不能还残留按下去的样子。
                        v.setPressed(false);
                    }
                    if (!dragging) {
                        return false;
                    }
                    dy = Math.max(0, cur);
                    applyDrag(dy);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (vt != null) {
                        vt.addMovement(e);
                    }
                    boolean wasDragging = dragging;
                    dragging = false;
                    if (!wasDragging) {
                        if (vt != null) {
                            vt.recycle();
                            vt = null;
                        }
                        // 没拖动过：不消费，点抓手条的点击、内容的点击都照常走。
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
                    settle(dismiss, dy, h);
                    return true;
                }
                default:
                    return false;
            }
        }

        /** 跟手：面板下移 dy，背后遮罩按进度变淡。 */
        private void applyDrag(float dy) {
            sheet.setTranslationY(dy);
            setDim(1f - clamp(dy / sheetHeight(), 0f, 1f));
        }

        /** 松手结算：关就滑出屏幕再 dismiss，留就减速回弹到 0。 */
        private void settle(final boolean dismiss, float fromDy, final int height) {
            cancelSettle();
            float target = dismiss ? height : 0f;
            settleAnim = ValueAnimator.ofFloat(fromDy, target);
            settleAnim.setDuration(dismiss ? DISMISS_DURATION : SPRING_DURATION);
            settleAnim.setInterpolator(dismiss
                    ? new AccelerateInterpolator(1.5f)
                    : new DecelerateInterpolator(2f));
            settleAnim.addUpdateListener(anim -> {
                float cur = (float) anim.getAnimatedValue();
                sheet.setTranslationY(cur);
                // 遮罩淡度直接由当前位置算，和拖动时同一条公式：
                // 滑出时淡到 0，回弹时从松手那刻的淡度平滑回到满。
                setDim(1f - clamp(cur / height, 0f, 1f));
            });
            settleAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    if (dismiss) {
                        try {
                            dlg.dismiss();
                        } catch (Exception ignored) {
                        }
                    } else {
                        sheet.setTranslationY(0f);
                        setDim(1f);
                    }
                }
            });
            settleAnim.start();
        }

        private void cancelSettle() {
            if (settleAnim != null) {
                settleAnim.cancel();
                settleAnim = null;
            }
        }

        /** 面板高：跟手时用实时高，兜底用统一的 88% 屏高。 */
        private int sheetHeight() {
            int h = sheet.getHeight();
            if (h > 0) {
                return h;
            }
            return sheetHeightPx((Activity) sheet.getContext());
        }

        /** 遮罩淡度：1 = 初始（跟手按进度变淡），0 = 全透。 */
        private void setDim(float factor) {
            try {
                Window w = dlg.getWindow();
                if (w == null) {
                    return;
                }
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.dimAmount = baseDim() * clamp(factor, 0f, 1f);
                w.setAttributes(lp);
            } catch (Exception ignored) {
            }
        }

        private float baseDim = -1f;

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

        private static float clamp(float v, float lo, float hi) {
            return Math.max(lo, Math.min(hi, v));
        }
    }
}
