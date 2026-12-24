package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 新手引导：气泡式（coach mark）逐步高亮界面元素。
 *
 * <p>用户反馈「长按左上角图标可自定义顶栏」「打开控制后台」这两个入口藏得太深，
 * 所以用指向式的气泡引导，第一次打开 App 时各走一遍。看过一次后不再自动弹，
 * 之后可以从「菜单 → 其他 → 新手引导」重新查看。
 */
final class FeatureGuide {

    /** 每一步：目标控件 + 标题 + 说明 + 指向方向（1=气泡在目标下方，-1=上方）。 */
    private static final int N = 4;

    private FeatureGuide() {
    }

    /** 启动时调用：没看过就自动弹（延后一点，等界面画好拿到控件坐标）。 */
    static void maybeShowOnLaunch(final NativeHome host) {
        if (Prefs.featureGuideSeen(host)) {
            return;
        }
        host.uiHandlerPostDelayed(new Runnable() {
            @Override
            public void run() {
                show(host, host.ui, 0);
            }
        }, 300);
    }

    /** 从菜单进入时调用：永远从头展示。 */
    static void showManually(final NativeHome host) {
        show(host, host.ui, 0);
    }

    private static View targetOf(NativeHome host, int idx) {
        if (idx == 0) {
            return host.guideAvatar();
        }
        if (idx == 2) {
            return host.guideTabBar();
        }
        return host.guideMenu();
    }

    private static String titleOf(int idx) {
        if (idx == 0) {
            return "长按这里，自定义顶栏";
        }
        if (idx == 1) {
            return "点这里，打开控制后台";
        }
        if (idx == 2) {
            return "从这里上滑，唤出菜单";
        }
        return "省电策略：别让系统冻结网关";
    }

    private static String descOf(int idx) {
        if (idx == 0) {
            return "长按左上角的喜鹊图标，可以勾选顶栏显示哪些东西："
                    + "网关地址 / 插件 / 局域网 / 控制后台，还能把地址缩成「网关」两个字。";
        }
        if (idx == 1) {
            return "点右上角的 ⋮，选「打开控制后台」，进入 magpie 完整网页控制台："
                    + "装插件、加供应商、改模型、看用量都在里面。";
        }
        if (idx == 2) {
            return "在底部这五个按钮那一行往上滑，就能唤出功能菜单；"
                    + "里面所有抽屉卡片也都支持手势：往下滑关闭、从按钮行往上滑打开。";
        }
        return "小米等系统会在后台冻结 App，AI 会一直卡在「正在思考」。"
                + "在 ⋮ → 网关 → 保活策略实验室 里可以一键设成「无限制」。点下面直接带你过去。";
    }

    static void show(final NativeHome host, final Ui ui, final int idx) {
        final Activity act = host;
        // 打开引导时先关掉菜单抽屉：引导是全屏遮罩，菜单留着会盖在下面/透出来。
        MenuSheet.closeMenu();
        final View target = targetOf(host, idx);
        if (target == null || target.getWidth() == 0) {
            // 控件还没布局好，等一下再试
            if (!host.isFinishing()) {
                host.uiHandlerPostDelayed(new Runnable() {
                    @Override
                    public void run() {
                        show(host, ui, idx);
                    }
                }, 200);
            }
            return;
        }

        final Dialog dlg = new Dialog(act,
                android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(act);
        root.setBackgroundColor(0xB3000000); // 半透明遮罩

        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        int tw = target.getWidth();
        int th = target.getHeight();
        int cx = loc[0] + tw / 2;

        int screenW = act.getResources().getDisplayMetrics().widthPixels;
        int screenH = act.getResources().getDisplayMetrics().heightPixels;

        // ---- 目标高亮圈 ----
        View ring = new View(act);
        GradientDrawable rg = new GradientDrawable();
        rg.setColor(Color.TRANSPARENT);
        rg.setCornerRadius(ui.dp(12));
        rg.setStroke(ui.dp(2), ui.col(M3.PRIMARY));
        ring.setBackground(rg);
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(tw + ui.dp(12), th + ui.dp(12));
        rlp.leftMargin = loc[0] - ui.dp(6);
        rlp.topMargin = loc[1] - ui.dp(6);
        root.addView(ring, rlp);

        // ---- 气泡 ----
        final int triH = ui.dp(10);
        LinearLayout bubble = new LinearLayout(act);
        bubble.setOrientation(LinearLayout.VERTICAL);

        TextView t = ui.text(titleOf(idx), 16, M3.ON_SURFACE, true);
        bubble.addView(t);
        TextView d = ui.text(descOf(idx), 13, M3.ON_SURFACE_VARIANT, false);
        d.setLineSpacing(ui.dp(3), 1f);
        d.setLayoutParams(ui.matchWrap(10));
        bubble.addView(d);

        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView stepTxt = ui.text((idx + 1) + " / " + N, 11.5f,
                M3.ON_SURFACE_VARIANT, false);
        row.addView(stepTxt);
        row.addView(new View(act), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));

        TextView skip = ui.text("跳过", 13, M3.ON_SURFACE, true);
        ui.noWrap(skip);
        skip.setGravity(Gravity.CENTER);
        skip.setBackground(ui.card(14));
        skip.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        skip.setClickable(true);
        skip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setFeatureGuideSeen(act, true);
                dlg.dismiss();
            }
        });
        row.addView(skip);

        final boolean last = idx == N - 1;
        TextView next = ui.text(last ? "去看看" : "下一步",
                13, M3.ON_PRIMARY, true);
        ui.noWrap(next);
        next.setGravity(Gravity.CENTER);
        next.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(10));
        next.setBackground(Dlg.primaryGradient(ui, 999));
        next.setClickable(true);
        LinearLayout.LayoutParams nlp = ui.wrap();
        nlp.leftMargin = ui.dp(8);
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
                if (!last) {
                    show(host, ui, idx + 1);
                } else {
                    Prefs.setFeatureGuideSeen(act, true);
                    // 最后一条是省电策略：直接跳到保活策略实验室
                    try {
                        host.openPowerLabGuide();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        row.addView(next, nlp);
        bubble.addView(row);

        // 气泡宽度：屏幕左右各留 20dp
        int bubbleW = screenW - ui.dp(40);
        final FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                bubbleW, ViewGroup.LayoutParams.WRAP_CONTENT);

        // 默认放目标下方
        int below = loc[1] + th + ui.dp(16);
        boolean putBelow = below + ui.dp(180) < screenH;
        int left = Math.max(ui.dp(20), Math.min(cx - bubbleW / 2, screenW - bubbleW - ui.dp(20)));
        blp.leftMargin = left;
        // 三角朝上（气泡在目标下方）时，View 整体再上移 triH，让圆角矩形顶边仍在 below；
        // 三角朝下时 View 顶边不动，三角占底部 padding。
        int bubbleTop = putBelow ? below : Math.max(ui.dp(40),
                loc[1] - ui.dp(16) - ui.dp(170));
        blp.topMargin = putBelow ? bubbleTop - triH : bubbleTop;
        // 顶部/底部多留 triH，Drawable 才有区域画伸出的三角；内容位置不受影响。
        bubble.setPadding(ui.dp(18),
                ui.dp(16) + (putBelow ? triH : 0),
                ui.dp(18),
                ui.dp(14) + (putBelow ? 0 : triH));
        // 三角和圆角矩形画在同一条 Path：圆角矩形避开 triH 那条，三角占住它，
        // 两者共边一次填充——既伸出气泡外可见，又不会露缝。
        bubble.setBackground(new BubbleDrawable(
                ui.col(M3.SURFACE), ui.dp(18), putBelow,
                cx - left, ui.dp(9), triH));
        root.addView(bubble, blp);

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        // 引导期间只允许点卡片上的按钮（跳过/下一步/去看看）；点外面、返回键都不打断。
        dlg.setCanceledOnTouchOutside(false);
        dlg.setCancelable(false);
        dlg.show();
    }

    /**
     * 气泡背景：圆角矩形 + 指向三角画在同一条 Path 里，一次填充，
     * 三角和气泡是一体的——不像独立 View 那样会因坐标取整/抗锯齿露出缝或漏点。
     */
    private static final class BubbleDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int radius, triHalf, triH;
        private final boolean pointUp;
        private final float triCx;   // 三角中心相对气泡左边

        BubbleDrawable(int color, int radius, boolean pointUp,
                       float triCx, int triHalf, int triH) {
            this.radius = radius;
            this.pointUp = pointUp;
            this.triCx = triCx;
            this.triHalf = triHalf;
            this.triH = triH;
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        public void onBoundsChange(Rect b) {
            path.reset();
            float cx = b.left + triCx;
            float lo = b.left + radius + triHalf;
            float hi = b.right - radius - triHalf;
            cx = hi > lo ? Math.max(lo, Math.min(cx, hi)) : b.left + b.width() / 2f;
            if (pointUp) {
                // 圆角矩形从 triH 以下开始；三角占住顶部 triH，尖朝上
                path.addRoundRect(new RectF(b.left, b.top + triH, b.right, b.bottom),
                        radius, radius, Path.Direction.CW);
                path.moveTo(cx, b.top);
                path.lineTo(cx + triHalf, b.top + triH);
                path.lineTo(cx - triHalf, b.top + triH);
            } else {
                // 圆角矩形到 bottom-triH 为止；三角占住底部 triH，尖朝下
                path.addRoundRect(new RectF(b.left, b.top, b.right, b.bottom - triH),
                        radius, radius, Path.Direction.CW);
                path.moveTo(cx - triHalf, b.bottom - triH);
                path.lineTo(cx + triHalf, b.bottom - triH);
                path.lineTo(cx, b.bottom);
            }
            path.close();
        }

        @Override
        public void draw(Canvas canvas) {
            canvas.drawPath(path, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
            paint.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }
}
