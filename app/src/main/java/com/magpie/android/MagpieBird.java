package com.magpie.android;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;

/**
 * 核心那只喜鹊：和 magpie 网页左上角是同一份矢量（index.html 的 #bird），
 * 拆成身体 / 尾巴 / 翅膀三片，各自绕自己的支点转。
 *
 * 为什么自己画而不是放张图：核心的喜鹊会动——开场扇翅、摆尾、点头
 * （app.css 的 wing-flap / tail-flick / bird-bob），页面还在加载时翅膀
 * 一直扇（sk-flap，160ms 一个来回）。位图放不了这套动作。
 *
 * 三片的切法照抄核心：整只鸟画三遍，分别用 bird-body / bird-tail /
 * bird-wing 三个 clipPath 裁，只有尾巴和翅膀那两片带旋转。接缝和核心
 * 一模一样，静止时看不出被切开过。
 */
public class MagpieBird extends View {

    // ---------------------------------------------------------------- 路径
    // 全是 44x44 的 viewBox 坐标，直接从核心取，不要手改。

    static final String BIRD =
            "M1.5 5.5C1.3 5.7 1.2 6.5 1.2 6.9C1.2 6.9 1.2 7 1.2 7.1C1.1 7.4 1.3 8 1.4 8.3C1.4 8.4 1.5 8.5 " +
            "1.5 8.7C1.5 8.9 1.7 9 1.8 9.3C2.2 9.9 2.2 10 2.3 10.1C2.4 10.2 2.5 10.3 2.6 10.5C2.8 10.8 3 " +
            "11.1 3.2 11.3C3.3 11.3 3.4 11.6 3.6 11.8C3.8 12 4.1 12.4 4.2 12.5C4.7 13 5.2 13.7 5.4 13.9C6 " +
            "14.5 6.5 15.1 6.7 15.3C6.7 15.4 6.9 15.5 6.9 15.7C7.3 15.9 7.7 16.5 7.9 16.8C7.9 16.8 8 16.9 8 " +
            "16.9C8.1 16.9 8.2 17.2 8.2 17.3C8.2 17.3 8.1 17.2 8.1 17.1C7.9 16.9 7.9 16.9 7.6 16.6C7.5 16.5 " +
            "7.4 16.5 7.4 16.3C7.2 16.2 6.7 15.7 6.3 15.2C6.1 15.1 6 14.9 6 14.9C5.9 14.8 5.7 14.7 5.7 " +
            "14.6C5.6 14.5 5.4 14.3 5.3 14.2C5.1 14.1 4.9 13.8 4.7 13.5C4.5 13.3 4.2 13.1 4.1 12.9C4.1 12.9 " +
            "3.8 12.7 3.8 12.5C3.5 12.3 3 11.8 2.8 11.4C1.8 10.5 0.9 9.6 0.7 9.6C0.6 9.7 0.6 9.8 0.5 10C0.5 " +
            "10.1 0.6 10.2 0.5 10.3C0.5 10.4 0.6 10.5 0.6 10.6C0.5 10.7 0.5 10.9 0.6 11C0.5 11.1 0.6 11.4 " +
            "0.6 11.5C0.9 12.9 1.3 13.8 2.8 14.9C2.9 15.1 3.3 15.3 3.4 15.4C3.4 15.5 3.6 15.6 3.7 15.7C4.2 " +
            "16 6.4 17.8 7 18.4C7.4 18.8 7.4 18.8 7.5 18.9C7.6 19 7.7 19 7.7 19.1C7.7 19.2 7.8 19.2 7.9 " +
            "19.2C7.9 19.3 8.1 19.4 8.1 19.5C8.2 19.6 8.2 19.7 8.3 19.7C8.3 19.7 8.3 19.7 8.2 19.7C8.2 19.6 " +
            "8.1 19.6 8 19.6C7.9 19.5 7.9 19.4 7.8 19.4C7.7 19.3 7.6 19.2 7.6 19.2C7.6 19.1 7.5 19 7.3 " +
            "18.9C7.2 18.9 6.9 18.6 6.7 18.4C6.1 17.8 4.5 16.6 3.5 16C3.4 15.8 3 15.6 2.9 15.5C2.6 15.3 1.5 " +
            "14.6 0.9 14.3C0.7 14.1 0.6 14.1 0.6 14.2C0.5 14.5 0.8 15.9 0.9 16.1C0.9 16.2 1 16.2 0.9 " +
            "16.3C1.2 16.8 1.9 17.6 2.7 18.3C2.8 18.5 4 19.2 4.7 19.5C6.2 20.5 6.6 20.7 7.4 21.5C8.2 22.2 " +
            "8.7 22.7 9.3 23.6C9.5 24.1 9.9 24.4 10.3 25.3C10.4 25.5 10.5 25.8 10.5 25.8C10.7 25.8 10.8 25.7 " +
            "11 25.4C11.6 25 11.9 24.6 12.3 24.3C12.8 24 13 23.8 13 23.7C13.1 23.7 13.1 23.8 13 24C12 24.8 " +
            "11 26 10.2 26.9C10.1 27.1 9.9 27.5 9.7 27.7C9.5 27.8 9.4 28 9.4 28C9.4 28 9.3 28.3 9.1 28.5C8.6 " +
            "29.2 7.7 30.8 7.7 30.9C7.7 31 7.8 31 8.3 30.8C9 30.4 9.5 30.2 10.4 30C11.7 29.6 12.5 29.6 11.6 " +
            "30C10.5 30.2 9.7 30.6 9.2 31.2C8.8 31.7 8.8 31.7 9.3 31.7C10.1 31.8 10.9 31.9 11.6 32.2C12.8 " +
            "32.7 13.5 33.1 15.5 34.8C16.4 35.5 17.3 36.2 17.8 36.4C17.9 36.5 18.1 36.7 18.2 36.8C19.1 37.3 " +
            "21.2 38.1 22.3 38.3C22.4 38.3 22.7 38.3 22.8 38.3C22.8 38.5 23 38.5 23 38.5C23.1 38.5 23.2 38.5 " +
            "23.3 38.5C23.6 38.6 25.9 38.6 26.1 38.5C26.2 38.5 26.3 38.5 26.4 38.5C26.5 38.5 26.6 38.5 26.7 " +
            "38.3C26.7 38.3 27 38.3 27.1 38.3C28.3 38.1 30.2 37.3 31.4 36.7C31.5 36.7 31.7 36.4 31.8 " +
            "36.4C32.2 36.2 33.2 35.4 33.4 35.2C34.2 34.5 35.5 33 35.8 32.6C35.8 32.5 36 32.2 36.1 32C36.4 " +
            "31.8 36.6 31.4 36.6 31.2C36.7 31.1 36.8 30.9 36.9 30.8C37.2 30.4 37.5 29.6 37.7 29.2C37.7 29.1 " +
            "37.8 28.7 37.9 28.7C38.1 28.5 38.4 27.1 38.5 26.8C39 25.2 39.1 23.7 39 22.4C39 22.2 38.9 21.9 " +
            "38.9 21.8C38.9 21.7 38.9 21.6 38.9 21.4C38.6 20.5 38.5 19.9 38.2 19C37.9 18.5 37.5 17.5 37.3 " +
            "17.2C37 16.8 36.8 15.8 36.8 15.2C36.8 13.8 37.7 12.7 39.6 12.2C40.1 12.1 41.3 11.8 42.1 " +
            "11.7C43.5 11.5 43.5 11.5 43.4 11.3C42.9 10.7 40.9 9.9 39.2 9.7C37.9 9.5 38.1 9.5 37.6 9C37 8.6 " +
            "36.4 8 36 7.9C36 7.8 35.8 7.8 35.7 7.7C35.1 7.3 34.2 7 33.1 6.9C32.6 6.7 31.6 6.9 31 7C29.6 7.3 " +
            "28.3 8 27.3 9.2C26.7 9.8 26.2 10.8 25.7 11.7C25.5 12.1 24.8 13.4 24.7 13.7C24.6 13.9 24.5 14.1 " +
            "24.1 14.7C23.5 15.7 22.1 16.9 20.6 17.8C20.5 18 20.3 18.2 20.1 18.3C19.7 18.5 19.4 18.8 19.1 " +
            "19C18.9 19.1 18.7 19.3 18.5 19.4C18 19.8 17.2 20.3 17 20.5C16.9 20.5 16.8 20.6 16.7 20.7C16.3 " +
            "20.8 16.1 20.9 16 20.9C15.5 20.8 14.9 20.5 14.2 20.2C13.7 19.8 12.7 18.9 12.4 18.6C12.3 18.5 " +
            "12.2 18.4 12.1 18.2C11.9 18 11.2 17.1 11 16.6C10.9 16.5 10.8 16.4 10.7 16.3C10.7 16.2 10.6 16.1 " +
            "10.6 15.9C10.5 15.9 10.4 15.7 10.4 15.6C10.3 15.5 10.2 15.2 10.1 15C10 14.8 9.8 14.4 9.7 " +
            "14.2C9.6 14 9.5 13.7 9.4 13.6C9.4 13.4 9.3 13.2 9.2 13C9.2 12.8 9 12.6 9 12.5C8.9 12.3 8.7 12.1 " +
            "8.7 12C8.7 12 8.5 11.7 8.5 11.7C8.3 11.2 8.2 10.9 7.5 10C6.4 8.3 4.2 6.4 2.7 5.8C2 5.5 1.6 5.4 " +
            "1.5 5.5ZM28.4 16.7C29.2 16.9 29.7 17.2 29.9 17.7C30.1 18.2 30 18.9 29.6 19.4C29.2 19.9 28.2 " +
            "20.9 27.6 21.2C26.8 21.7 25.3 22.4 24.2 22.7C23.9 22.8 23.6 22.9 23.5 22.9C22.8 23.2 20.7 23.7 " +
            "19.6 24C19 24.2 18.4 24.3 18.1 24.4C17.9 24.4 16.1 24.9 15.3 25.1C14.6 25.2 14.7 25.1 15.7 " +
            "23.6C16.4 22.7 18.5 20.6 19.4 19.9C20.8 18.8 21.4 18.4 23.2 17.6C23.8 17.4 25.6 16.8 25.9 " +
            "16.8C25.9 16.8 26.3 16.8 26.6 16.7C26.8 16.7 28.2 16.7 28.4 16.7ZM30.4 20.2C30.5 20.3 30.6 20.6 " +
            "30.6 20.7C31.7 23.1 33.4 24.6 35.6 25.3C36.1 25.5 36.7 25.7 37.2 25.8C37.7 25.8 37.8 25.9 37.8 " +
            "26.1C37.7 26.2 37.7 26.3 37.7 26.5C37.7 26.6 37.7 26.8 37.6 27C37.4 28.5 36.8 29.9 36.1 31C36.1 " +
            "31.2 35.9 31.4 35.9 31.6C35.7 31.9 35.2 32.6 34.7 33.3C32.6 35.6 29.7 37.3 26.6 37.8C26.5 37.8 " +
            "26.3 37.9 26.2 37.9C25.8 37.9 23.7 37.9 23.3 37.9C23.2 37.9 23 37.8 22.9 37.8C21.1 37.6 19.3 " +
            "36.8 18 35.7C17.7 35.4 17 34.7 16.8 34.5C16.3 33.8 16.1 33 16.3 32.5C16.5 31.8 16.8 31.6 17.9 " +
            "31.1C19.1 30.5 19.4 30.4 20.2 30C21.4 29.4 23.2 28.4 23.9 27.9C23.9 27.8 24.2 27.7 24.5 " +
            "27.6C26.3 26.3 28 24.6 28.9 22.9C29.5 22.2 29.7 21.6 29.9 20.7C30.1 20 30.2 19.9 30.4 20.2Z";

    static final String BODY_CLIP =
            "M16 0H44V44H0V26.4H10.6L13 24.2L16 19Z M29.8 18.3L26 19L22 21L17 23.5L14.6 24.7L10.6 26.4L6 " +
            "29V32L9 31.5L12.5 32L16.4 31.8L19 31.4L24 28.8L28.5 24L30.6 21.4Z";

    static final String TAIL_CLIP =
            "M0 0H17L17.2 19.6L14 25L10.6 26.4H0Z";

    static final String WING_CLIP =
            "M29.8 18.3L26 19L22 21L17 23.5L14.6 24.7L10.6 26.4L6 29V32L9 31.5L12.5 32L16.4 31.8L19 31.4L24 " +
            "28.8L28.5 24L30.6 21.4Z";

    private static final float VIEW = 44f;

    // ------------------------------------------------------------ 关键帧
    // 照抄 app.css：t 是进度，v 是角度（度）。

    private static final float[] WING_T = {0f, .12f, .26f, .40f, .56f, .72f, 1f};
    private static final float[] WING_V = {0f, 10f, -3f, 8f, -2f, 3f, 0f};
    private static final float[] TAIL_T = {0f, .18f, .36f, .54f, .72f, 1f};
    private static final float[] TAIL_V = {0f, 16f, -7f, 9f, -3f, 0f};
    private static final float[] BOB_T = {0f, .18f, .40f, .62f, 1f};
    private static final float[] BOB_V = {0f, -4f, 2f, -1f, 0f};

    /** 开场动画时长，和核心的 .9s 一致。 */
    private static final long WAG_MS = 900L;
    /** 加载时扇翅一个来回，和核心 sk-flap 的 .16s 交替一致。 */
    private static final long FLAP_MS = 320L;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    // 填充规则必须照抄核心：鸟身和身体那一刀是 fill-rule/clip-rule="evenodd"，
    // 尾巴和翅膀那两刀不写（= nonzero）。弄错的话鸟肚子那块会被填实。
    private final Path bird = path(BIRD, Path.FillType.EVEN_ODD);
    private final Path bodyClip = path(BODY_CLIP, Path.FillType.EVEN_ODD);
    private final Path tailClip = path(TAIL_CLIP, Path.FillType.WINDING);
    private final Path wingClip = path(WING_CLIP, Path.FillType.WINDING);
    /** 段内缓动，CSS 那边是 cubic-bezier(.3, 0, .3, 1)。 */
    private final TimeInterpolator ease = new PathInterpolator(.3f, 0f, .3f, 1f);
    private final LinearInterpolator linear = new LinearInterpolator();

    private float wingDeg, tailDeg, bobDeg;

    private ValueAnimator wagAnim;
    private ValueAnimator flapAnim;
    private boolean flapping;

    private static Path path(String d, Path.FillType fill) {
        Path p = SvgPath.parse(d);
        p.setFillType(fill);
        return p;
    }

    public MagpieBird(Context ctx, Ui ui) {
        super(ctx);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(ui.col(M3.ON_SURFACE));
    }

    /** 换墨色：顶栏是 ON_SURFACE，换主题跟着变。 */
    public void tint(int color) {
        paint.setColor(color);
        invalidate();
    }

    /**
     * 开场那一下：扇翅 + 摆尾 + 点头，900ms 一遍。
     *
     * 正在播就不再重来——顶栏会因切页、改设置重建，每次都从头扇反而闹。
     */
    public void wag() {
        if (wagAnim != null && wagAnim.isRunning()) {
            return;
        }
        if (flapping) {
            return; // 加载中的扇翅更急，别叠上去
        }
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(WAG_MS);
        a.setInterpolator(linear);
        a.addUpdateListener(anim -> {
            float t = (float) anim.getAnimatedValue();
            wingDeg = key(WING_T, WING_V, t, ease);
            tailDeg = key(TAIL_T, TAIL_V, t, ease);
            bobDeg = key(BOB_T, BOB_V, t, ease);
            invalidate();
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                wingDeg = tailDeg = bobDeg = 0f;
                invalidate();
            }
        });
        wagAnim = a;
        a.start();
    }

    /**
     * 加载中：翅膀一直扇，像核心骨架屏上等数据的那只。
     *
     * @param on true 开始扇（网关还没起来），false 停下并回正
     */
    public void setFlapping(boolean on) {
        if (on == flapping) {
            return;
        }
        flapping = on;
        if (flapAnim != null) {
            flapAnim.cancel();
            flapAnim = null;
        }
        if (!on) {
            if (wagAnim == null || !wagAnim.isRunning()) {
                wingDeg = tailDeg = bobDeg = 0f;
            }
            invalidate();
            return;
        }
        if (wagAnim != null) {
            wagAnim.cancel();
        }
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(FLAP_MS);
        a.setRepeatCount(ValueAnimator.INFINITE);
        a.setRepeatMode(ValueAnimator.REVERSE);
        a.setInterpolator(new AccelerateDecelerateInterpolator());
        a.addUpdateListener(anim -> {
            float t = (float) anim.getAnimatedValue();
            wingDeg = -22f + 40f * t;              // sk-flap: -22deg → 18deg
            tailDeg = 4f * (float) Math.sin(t * Math.PI * 2); // 尾巴跟着轻摆
            invalidate();
        });
        flapAnim = a;
        a.start();
    }

    /** 顶栏重建/离开页面时停掉，别让动画在后台空转。 */
    public void stop() {
        if (wagAnim != null) {
            wagAnim.cancel();
            wagAnim = null;
        }
        if (flapAnim != null) {
            flapAnim.cancel();
            flapAnim = null;
        }
        flapping = false;
        wingDeg = tailDeg = bobDeg = 0f;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float s = Math.min(w, h) / VIEW;
        c.save();
        c.translate((w - VIEW * s) / 2f, (h - VIEW * s) / 2f);
        c.scale(s, s);
        c.save();
        c.rotate(bobDeg, 26f, 38f);
        // 1) 身体：不动的部分
        c.save();
        c.clipPath(bodyClip);
        c.drawPath(bird, paint);
        c.restore();
        // 2) 尾巴：绕 (14,22) 转；先转画布再裁，clip 跟着一起转
        c.save();
        c.rotate(tailDeg, 14f, 22f);
        c.clipPath(tailClip);
        c.drawPath(bird, paint);
        c.restore();
        // 3) 翅膀：绕 (30,19.8) 转
        c.save();
        c.rotate(wingDeg, 30f, 19.8f);
        c.clipPath(wingClip);
        c.drawPath(bird, paint);
        c.restore();
        c.restore();
        c.restore();
    }

    /** 在一组关键帧里取值，段内走 CSS 那条缓动。 */
    private static float key(float[] ts, float[] vs, float t, TimeInterpolator e) {
        if (t <= ts[0]) {
            return vs[0];
        }
        for (int i = 1; i < ts.length; i++) {
            if (t <= ts[i]) {
                float span = ts[i] - ts[i - 1];
                float k = span <= 0f ? 1f : (t - ts[i - 1]) / span;
                return vs[i - 1] + (vs[i] - vs[i - 1]) * e.getInterpolation(k);
            }
        }
        return vs[vs.length - 1];
    }
}
