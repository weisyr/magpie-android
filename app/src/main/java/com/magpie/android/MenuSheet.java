package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;

/**
 * 原生菜单面板（原生首页与网页宿主共用）：底部弹层 + 折叠分组 + 单行紧凑行。
 *
 * <p>第三版（2026-12-12，用户已确认原型）：逻辑是折叠分组、一次只开一组、无搜索；
 * 视觉是浅色白卡 + 语义分色图标 + 展开 stagger。功能一个没少、一个没改——
 * 27 项全在，只是换了位置和样子。
 *
 * <p>关键约束，别手滑改掉：
 * <ul>
 *   <li>宿主按旧下标分发动作（{@code NativeHome.runMenuAction(group, index)}），
 *       所以这里只做「新位置 → 旧 (group, index)」的映射，绝不改旧数组的顺序和下标。
 *       {@code titles} 仍是唯一的标题来源，新分组只存旧下标。</li>
 *   <li>「隐藏最近任务」的开关挂在旧下标 (1, 6) 上，不是 (1, 7) 的自定义顶栏——
 *       之前挂错过行，开关跑到顶栏那行上去了。关闭态用中性灰，不用红色（红=错误）。</li>
 *   <li>图标按项去重：每个 drawable 在菜单里只出现一次（组头可复用组内图标），
 *       颜色走 {@code Pastel.hueFor(title)} 的语义分色，不再全紫。</li>
 *   <li>只用现有 drawable / M3 令牌 / Pastel 色相，不新增资源，不引新依赖，
 *       深色主题和五套观感都走令牌，不硬编码浅色。</li>
 * </ul>
 */
public final class MenuSheet {

    /**
     * 菜单项点击回调：由宿主分发到具体动作。
     *
     * <p>返回值 = 这次动作是不是打开了一个页面（抽屉页 / 弹窗 / 独立 Activity）：
     * true 菜单留着不关，等那页回来时用户直接回到菜单；false 是即时动作
     * （重启网关、复制链接），菜单按老样子关掉。开关行（隐藏最近任务）也返回 true，
     * 它是菜单里的控件，拨完开关菜单不该自己关掉。
     */
    public interface Host {
        boolean onMenuAction(int group, int index, String title);
    }

    /** 一项在新分组里的位置：旧下标 + 新图标 + 右侧小字（hint 为 null = 不加）。 */
    private static final class Item {
        final int oldG, oldI, icon;
        final String hint;
        /** hint 是小标签（「实验」「约 65MB」）而不是普通小字时为 true。 */
        final boolean tag;

        Item(int oldG, int oldI, int icon) {
            this(oldG, oldI, icon, null, false);
        }

        Item(int oldG, int oldI, int icon, String hint, boolean tag) {
            this.oldG = oldG;
            this.oldI = oldI;
            this.icon = icon;
            this.hint = hint;
            this.tag = tag;
        }
    }

    /** 一个折叠分组：标题 + 组头图标/色相 + 里面的项。 */
    private static final class Group {
        final String title;
        final int icon, hue;
        final Item[] items;

        Group(String title, int icon, int hue, Item[] items) {
            this.title = title;
            this.icon = icon;
            this.hue = hue;
            this.items = items;
        }
    }

    private MenuSheet() {
    }

    /**
     * 菜单单例：同一时间只允许一个菜单抽屉。原来 show() 每次都 new 一个 Dialog，
     * 连点 / 延迟回调重复进来就会滑进来第二个，盖在第一个上面（bug 1 里
     * 「抽屉从屏幕下方往上滑」的另一半原因）。
     */
    private static java.lang.ref.WeakReference<Dialog> sMenu;
    private static java.lang.ref.WeakReference<Activity> sMenuOwner;
    private static Host sHost;
    /** 顶部控制台圆形里的箭头字形（↗），用来做开合时绕圆心旋转的动画。 */
    private static TextView sArrowText;
    /** 关闭状态下箭头相对展开态旋转的角度：把 ↗ 转到正下方 ↓。 */
    private static final float ARROW_CLOSED_ROTATION = 135f;

    private static Ui sUi;
    private static BuiltMenu sBuilt;
    /** 「隐藏最近任务」那只开关：菜单是单例，复开时靠它把开关拨回 Prefs 的值。 */
    private static java.lang.ref.WeakReference<ToggleSwitch> sHideRecentsSw;

    /** 菜单复开时把隐藏最近任务开关拨回 Prefs 的有效值。 */
    private static void refreshHideRecentsSwitch(Activity act) {
        ToggleSwitch sw = sHideRecentsSw == null ? null : sHideRecentsSw.get();
        if (sw != null) {
            sw.setChecked(Prefs.hideFromRecents(act));
        }
    }

    /** 当前正在显示的菜单（宿主已死/已关的就不算），没有则 null。 */
    private static Dialog currentMenu() {
        Dialog d = sMenu == null ? null : sMenu.get();
        if (d != null && d.isShowing()) {
            Activity owner = sMenuOwner == null ? null : sMenuOwner.get();
            if (owner != null && !owner.isFinishing() && !owner.isDestroyed()) {
                return d;
            }
        }
        return null;
    }

    /** 菜单重铺诊断：写文件（诊断包不带内存 AppTrace），我这边能直接读。 */
    static void traceMenu(String msg) {
        try {
            java.io.File f = new java.io.File(
                    "/sdcard/Download/DSH-Go/magpie-menu-trace.txt");
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date()) + " " + msg + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }

    /** 主题/字号改了以后原地重铺菜单（同一扇弹窗，不动窗口层级）。 */
    static void rebuildInPlace(android.app.Activity act) {
        BuiltMenu b = sBuilt;
        Ui ui = sUi;
        Host host = sHost;
        traceMenu("rebuildInPlace act=" + (act == null ? "null" : act.getClass().getSimpleName())
                + " b=" + (b != null) + " ui=" + (ui != null) + " host=" + (host != null)
                + " showing=" + (b != null && b.dialog != null && b.dialog.isShowing()));
        if (b == null || b.dialog == null || !b.dialog.isShowing()) {
            traceMenu("  ABORT: menu not showing");
            return;
        }
        if (ui == null || host == null) {
            traceMenu("  ABORT: ui/host null");
            return;
        }
        ui.refresh();
        int sheetBg = ui.pageBg();
        b.bg.setColor(sheetBg);
        // 弧形遮罩和内容裁剪底也是用页面底色画的，换肤后必须一起换色，
        // 否则顶部会残留一条旧主题颜色的弧带（用户报的「弧形遮罩跟随主题异常」）。
        b.maskBg.setColor(sheetBg);
        b.clipBg.setColor(sheetBg);
        // 顶部渐变遮罩也要跟着换肤：从「新底色 → 全透明」，否则切深色主题后
        // 标题下面还是一条浅色的渐变带（截图里圈出来的那块）。
        b.handle.setBackground(ui.round(ui.col(M3.OUTLINE_VARIANT), 2));
        b.list.removeAllViews();
        renderMenuRows(act, ui, host, b.dialog, b.list, b.titles, b.groups);
        b.root.requestLayout();
        b.root.invalidate();
        traceMenu("  OK rows=" + b.list.getChildCount()
                + " textScale=" + ui.textScale);
    }

    /**
     * 任一抽屉关掉时由 {@link SheetPanel} 回调：如果刚在抽屉里换过主题/字号，
     * 就把还开着（但仍是旧配色）的菜单重建一次，让它带着新主题露出来。
     * 闸门是 ThemeSwitch 的待刷新标志，没换过就什么也不做。
     */
    static void onSheetDismissed(android.app.Activity act) {
        if (!ThemeSwitch.takePendingRecreate()) {
            return;
        }
        rebuildInPlace(act);
    }

    /** 关闭当前菜单（打开新手引导等全屏页时调用，避免菜单盖在引导下面）。 */
    static void closeMenu() {
        Dialog d = currentMenu();
        if (d != null) {
            try {
                d.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    /** 菜单是不是已经开着（上滑开菜单时用：开着就不再起新手势）。 */
    static boolean isMenuShowing() {
        return currentMenu() != null;
    }

    private static void registerMenu(Dialog d, Activity act, BuiltMenu built) {
        sMenu = new java.lang.ref.WeakReference<>(d);
        sMenuOwner = new java.lang.ref.WeakReference<>(act);
        sBuilt = built;
        d.setOnDismissListener(dlg -> {
            if (sMenu != null && sMenu.get() == dlg) {
                sMenu = null;
                sMenuOwner = null;
                sBuilt = null;
            }
            // 主题/字号现在由 NativeHome.applyThemeLive() 原地换肤，菜单/主页
            // 都当场更新；菜单关掉时不再重建 Activity。
            ThemeSwitch.takePendingRecreate();
        });
    }

    static Dialog show(final android.app.Activity act, final Ui ui, final Host host) {
        sHost = host;
        sUi = ui;
        Dialog existing = currentMenu();
        if (existing != null) {
            Activity owner = sMenuOwner == null ? null : sMenuOwner.get();
            if (owner == act) {
                refreshHideRecentsSwitch(act);
                return existing;
            }
            try {
                existing.dismiss();
            } catch (Exception ignored) {
            }
            sMenu = null;
            sMenuOwner = null;
        }
        BuiltMenu built = buildMenu(act, ui, host, false);
        registerMenu(built.dialog, act, built);
        built.dialog.show();
        // 点 ⋮ 打开时面板不做位移（translationY 一直是 0），没有拖拽进度可跟，
        // 这里单独跑一次「↓ → ↗」的逆时针旋转，时长和窗口入场接近。
        if (sArrowText != null) {
            sArrowText.setRotation(ARROW_CLOSED_ROTATION);
            sArrowText.animate().rotation(0f)
                    .setDuration(340)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(2f))
                    .start();
        }
        return built.dialog;
    }

    /** buildMenu 的产物：弹窗 + 跟着手指动的整张面板 + 共用的手势状态机。 */
    private static final class BuiltMenu {
        final Dialog dialog;
        final View root;
        final SheetPanel.SwipeDrag drag;
        final LinearLayout list;
        final String[][] titles;
        final Group[] groups;
        final GradientDrawable bg;
        final View handle;
        /** 顶部弧形遮罩的底色（随主题重铺，否则换肤后留一条旧色的弧带）。 */
        final GradientDrawable maskBg;
        /** 滚动内容区裁剪底色（同上）。 */
        final GradientDrawable clipBg;

        BuiltMenu(Dialog dialog, View root, SheetPanel.SwipeDrag drag,
                  LinearLayout list, String[][] titles, Group[] groups,
                  GradientDrawable bg, View handle,
                  GradientDrawable maskBg, GradientDrawable clipBg) {
            this.dialog = dialog;
            this.root = root;
            this.drag = drag;
            this.list = list;
            this.titles = titles;
            this.groups = groups;
            this.bg = bg;
            this.handle = handle;
            this.maskBg = maskBg;
            this.clipBg = clipBg;
        }
    }

    /**
     * 上滑开菜单的跟手会话（主页底部五个按钮那一行往上滑时用）。
     *
     * <p>面板一开始就被推到屏下、遮罩全透，手指往上带多少它就升多少；
     * 松手时带上来超过面板高度 25% 或向上甩得够快（&lt; -1400px/s，和
     * 下滑关闭的 1400 镜像）就落定打开，否则滑回屏下关掉。收尾直接复用
     * {@link SheetPanel.SwipeDrag#settle}，和下滑关闭同一套动画、同一套
     * 遮罩公式，半路被按住也不会误关。
     */
    static final class SwipeUpSession {
        private final SheetPanel.SwipeDrag drag;
        private final int height;
        private float pulled;

        SwipeUpSession(SheetPanel.SwipeDrag drag, int height) {
            this.drag = drag;
            this.height = height;
        }

        /** 手指往上带了 pulledUpPx：面板从屏下升起来，遮罩跟着变浓。 */
        void onDrag(float pulledUpPx) {
            pulled = Math.max(0f, pulledUpPx);
            drag.applyDrag(Math.max(0f, height - pulled));
        }

        /** 松手：够远或甩得够快就落定打开，否则滑回屏下关掉。 */
        void onEnd(float velocityY) {
            boolean open = pulled > height * 0.25f || velocityY < -1400f;
            drag.settle(!open, Math.max(0f, height - pulled), height, velocityY);
        }
    }

    /**
     * 上滑开菜单的入口：建一个窗口动画已关、面板预先推到屏下的菜单并显示，
     * 返回跟手会话给底栏手势驱动。菜单已开着返回 null（不要再起一个）。
     */
    static SwipeUpSession beginSwipeUp(Activity act, Ui ui, Host host) {
        if (currentMenu() != null) {
            return null;
        }
        BuiltMenu built = buildMenu(act, ui, host, true);
        registerMenu(built.dialog, act, built);
        int h = SheetPanel.sheetHeightPx(act);
        built.root.setTranslationY(h);
        if (sArrowText != null) {
            sArrowText.setRotation(ARROW_CLOSED_ROTATION);
        }
        built.dialog.show();
        try {
            Window w = built.dialog.getWindow();
            if (w != null) {
                // 先把遮罩初始淡度读出来交给状态机，再把窗口 dim 置 0：
                // 不然状态机第一次读到的就是 0，面板升起来也没有遮罩。
                float base = w.getAttributes().dimAmount;
                built.drag.setBaseDim(base);
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.dimAmount = 0f;
                w.setAttributes(lp);
            }
        } catch (Exception ignored) {
        }
        return new SwipeUpSession(built.drag, h);
    }

    private static BuiltMenu buildMenu(final android.app.Activity act, final Ui ui,
                                   final Host host, boolean forSwipeUp) {
        // 统一的菜单构建入口：两条打开路径（点 ⋮ / 底栏上滑）都经过这里，
        // 所以 sUi/sHost 必须在这里记，不能只在 show() 里记——否则上滑开的菜单
        // 后面重建时 sUi/sHost 是 null（实测日志：ui=false host=false）。
        sUi = ui;
        sHost = host;
        // 旧标题数组：唯一的标题来源，分组只存旧下标，分发下标一个都不动。
        final String[][] titles = {
                {"打开控制后台", "界面主题", "错误诊断", "AI 排查端口", "字体大小"},
                {"重启网关", "悬浮球保活", "保活策略实验室", "查看日志",
                        "安装 Antigravity CLI", "固定网关当前访问密钥（K值）", "隐藏最近任务（防误删）",
                        "自定义顶栏"},
                {"导入本地插件", "插件 Chrome 登录", "文件管理器", "存储分析", "导入 magpie 备份", "导出 magpie 备份"},
                {"检查 magpie 更新", "检查 App 更新", "更新设置"},
                {"复制网页登录链接", "用浏览器打开", "更多设置", "关于", "新手引导"},
        };

        // 新分组：1（顶部控制台大字入口）+ 3 + 3 + 6 + 6 + 3 + 4 + 1 = 27 项，一个不少。
        // 组内顺序按使用频率排：常用在前，一次性的（CLI）收到「高级」里。
        final Group[] groups = {
                new Group("外观设置", R.drawable.ic_image, Pastel.VIOLET, new Item[]{
                        new Item(0, 1, R.drawable.ic_image, "五套观感", false),
                        new Item(0, 4, R.drawable.ic_sliders_horizontal),
                        new Item(1, 7, R.drawable.ic_layout_dashboard)}),
                new Group("后台保活", R.drawable.ic_server, Pastel.SKY, new Item[]{
                        // 「重启网关」已移到「系统」组，顶部和本组都不再放它。
                        // 「查看日志」「固定网关访问密钥」已移到「诊断与连接」
                        new Item(1, 1, R.drawable.ic_aperture),
                        new Item(1, 2, R.drawable.ic_flask_conical, "实验", true),
                        new Item(1, 6, R.drawable.ic_eye)}),
                new Group("插件与数据", R.drawable.ic_plug, Pastel.VIOLET, new Item[]{
                        new Item(2, 0, R.drawable.ic_folder),
                        new Item(2, 1, R.drawable.ic_copy),
                        new Item(2, 2, R.drawable.ic_folder_open),
                        new Item(2, 3, R.drawable.ic_trash_2),
                        new Item(2, 4, R.drawable.ic_database),
                        new Item(2, 5, R.drawable.ic_download)}),
                new Group("诊断与连接", R.drawable.ic_circle_alert, Pastel.ROSE, new Item[]{
                        new Item(0, 2, R.drawable.ic_stethoscope),
                        new Item(0, 3, R.drawable.ic_bot),
                        new Item(1, 3, R.drawable.ic_file_text),          // 查看日志：第三位
                        new Item(1, 5, R.drawable.ic_shield_check),      // 固定网关访问密钥：复制到链接之上
                        new Item(4, 0, R.drawable.ic_link),
                        new Item(4, 1, R.drawable.ic_external_link)}),
                new Group("更新", R.drawable.ic_package, Pastel.MINT, new Item[]{
                        new Item(3, 0, R.drawable.ic_package),
                        new Item(3, 1, R.drawable.ic_arrow_down_to_line),
                        new Item(3, 2, R.drawable.ic_settings_2)}),
                new Group("系统", R.drawable.ic_settings, Pastel.TEAL, new Item[]{
                        // 「重启网关」从顶部搬到本组首位；旧下标 (1, 0) 不变，
                        // 全菜单只保留这一处入口。
                        new Item(1, 0, R.drawable.ic_rotate_cw),
                        new Item(4, 2, R.drawable.ic_settings),
                        new Item(4, 3, R.drawable.ic_info),
                        new Item(4, 4, R.drawable.ic_hand_heart)}),
                new Group("高级", R.drawable.ic_terminal, Pastel.VIOLET, new Item[]{
                        new Item(1, 4, R.drawable.ic_terminal, "约 65MB", true)}),
        };

        final Dialog dialog = new Dialog(act, R.style.Theme_Magpie_Sheet);
        // v2：点抽屉外的空白处不给任何响应（样式里 windowCloseOnTouchOutside=true，
        // 点一下外面就关了）。退出只剩返回键、下滑、和页里自己的关闭按钮。
        dialog.setCanceledOnTouchOutside(false);
        // 用 FrameLayout 三层叠放：内容铺满 → 抓手浮在最上面。
        // 内容铺满整扇面板，靠 root 自己的圆角背景 + clipToOutline 裁剪，
        // 这样内容滑到顶端时，露出来的上边界就是和抽屉一致的两个 28dp 圆角
        // （不再需要那条渐变遮罩）。
        FrameLayout root = new FrameLayout(act);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(ui.pageBg());
        final float r = ui.dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setClipToOutline(true);   // 内容按上面的圆角矩形剪裁

        // 层 1（底）：滚动内容，铺满整扇面板。
        // 内容起点 28dp（实测参考图：抽屉顶边→卡片顶 43dp，减去卡片自身 14dp 上边距）。
        final int handleH = ui.dp(28);
        final int handleTop = ui.dp(6);          // 抓手条比之前上提 4dp（10 → 6）
        final int contentTop = ui.dp(28);
        SheetPanel.DragScrollView scroll = new SheetPanel.DragScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        // 滚动区自己就是一块「上两角同抽屉圆角」的矩形：内容往上滚时被这块
        // 圆角形状剪裁，看上去内容上方也是圆角（而不是被一条直线切掉）。
        final GradientDrawable clipBg = new GradientDrawable();
        clipBg.setColor(ui.pageBg());
        clipBg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        scroll.setBackground(clipBg);
        scroll.setClipToOutline(true);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        // 卡片左右缩进放这里（原来在 root 的 padding 上）
        list.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        scroll.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        renderMenuRows(act, ui, host, dialog, list, titles, groups);
        // 滚动区从内容起点开始（圆心落在 contentTop，圆角才切在内容上沿）
        FrameLayout.LayoutParams scLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        scLp.topMargin = contentTop;
        root.addView(scroll, scLp);

        // 层 2（中）：真实遮罩。内容往上滚时真的被它挡住（不是只裁圆角），
        // 两端圆角取抽屉同一个半径，遮罩轮廓和抽屉顶部完全同形，不会露出方角。
        final GradientDrawable maskBg = new GradientDrawable();
        maskBg.setColor(ui.pageBg());
        maskBg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        View mask = new View(act);
        mask.setBackground(maskBg);
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, contentTop);
        mlp.gravity = Gravity.TOP;
        root.addView(mask, mlp);

        // 层 3（顶）：抓手条，浮在遮罩之上；点一下关闭。
        FrameLayout handleWrap = new FrameLayout(act);
        View handle = new View(act);
        GradientDrawable hb = ui.round(ui.col(M3.OUTLINE_VARIANT), 2);
        handle.setBackground(hb);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(ui.dp(32), ui.dp(4));
        hlp.gravity = Gravity.CENTER;
        handleWrap.addView(handle, hlp);
        handleWrap.setOnClickListener(v -> dialog.dismiss());
        FrameLayout.LayoutParams hwlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, handleH);
        hwlp.gravity = Gravity.TOP;
        hwlp.topMargin = handleTop;
        hwlp.leftMargin = ui.dp(16);
        hwlp.rightMargin = ui.dp(16);
        root.addView(handleWrap, hwlp);


        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            // 高度走全站统一口径（SheetPanel.sheetHeightPx，屏高 88%），
            // 和所有抽屉页一样高。
            int hp = act.getResources().getDisplayMetrics().heightPixels;
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.min(SheetPanel.sheetHeightPx(act), hp));
            if (forSwipeUp) {
                // 上滑开菜单：窗口自己的入场动画关掉，面板由手指带进来。
                w.setWindowAnimations(0);
            }
        }
        // 下滑关闭（和所有抽屉同一套）：抓手条直接拖；
        // 内容区滚到顶时往下拉也接管，正常滚动不受影响。
        final SheetPanel.SwipeDrag drag =
                SheetPanel.attachSwipeDismiss(dialog, root, scroll, handleWrap);
        // 箭头随抽屉位置绕圆心旋转：抽屉完全展开时指向当前方向（↗），
        // 滑出屏下时转到正下方（↓）。上滑开、下滑关、回弹都走同一条位置公式，
        // 所以开合都是跟手的，不是凭空转的。
        drag.setProgress((dyS, frac) -> {
            if (sArrowText != null) {
                sArrowText.setRotation(ARROW_CLOSED_ROTATION * frac);
            }
        });
        return new BuiltMenu(dialog, root, drag, list, titles, groups, bg, handle,
                maskBg, clipBg);
    }

    /**
     * 把菜单的行（顶部控制台大字入口 + 7 个折叠分组）铺进 {@code list}。抽出来是为了
     * 主题/字号改了以后能在同一扇弹窗里原地重铺一遍，不重建窗口、不动层级。
     */
    private static void renderMenuRows(final Activity act, final Ui ui, final Host host,
                                       final Dialog dialog, final LinearLayout list,
                                       final String[][] titles, final Group[] groups) {
        // 顶部控制台入口（旧下标 (0, 0)）：大字排版、无卡片底，整块可点，
        // 左右边和下面分组卡对齐（同一 list 宽度）。控制台是独立 Activity，
        // 宿主返回 true：菜单留着，从网页回来直接回到菜单。
        // 「重启网关」已移到「系统」组首位，顶部不再放它。
        View top = consoleHeader(act, ui, () -> {
            if (!host.onMenuAction(0, 0, titles[0][0])) {
                dialog.dismiss();
            }
        });
        list.addView(top);
        LinearLayout.LayoutParams topLp = (LinearLayout.LayoutParams) top.getLayoutParams();
        topLp.topMargin = ui.dp(14);
        topLp.bottomMargin = ui.dp(12);

        // 折叠分组：默认全收起，一次只开一组。
        final LinearLayout[] bodies = new LinearLayout[groups.length];
        final TextView[] chevrons = new TextView[groups.length];
        final ArrayList<ArrayList<View>> bodyRows = new ArrayList<>();
        final int[] open = {-1};

        for (int gi = 0; gi < groups.length; gi++) {
            final int g = gi;
            final Group grp = groups[g];

            LinearLayout wrap = ui.column();
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wlp.bottomMargin = ui.dp(10);
            wrap.setLayoutParams(wlp);
            list.addView(wrap);

            // 组头：白卡 + 图标块 + 标题 + 数量药丸 + 箭头。
            LinearLayout head = ui.row();
            GradientDrawable headBg = ui.card(18);
            ui.clickable(head, headBg);
            applyElevation(head, ui);
            head.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
            View iconBox = Pastel.iconBox(act, ui, grp.icon, grp.hue, 40, 19);
            head.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
            TextView ht = ui.text(grp.title, 15.5f, M3.ON_SURFACE, true);
            LinearLayout.LayoutParams htlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            htlp.leftMargin = ui.dp(12);
            head.addView(ht, htlp);
            TextView count = ui.text(String.valueOf(grp.items.length), 11,
                    M3.ON_SURFACE_VARIANT, true);
            count.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12));
            count.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
            head.addView(count);
            TextView chev = ui.text("›", 18, M3.ON_SURFACE_VARIANT, false);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = ui.dp(10);
            head.addView(chev, clp);
            chevrons[g] = chev;
            wrap.addView(head);

            // 组体：同一张白卡里的单行列表，行间只有一根细分隔线。默认收起。
            LinearLayout body = new LinearLayout(act);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setBackground(ui.card(18));
            applyElevation(body, ui);
            body.setPadding(0, ui.dp(4), 0, ui.dp(4));
            body.setVisibility(View.GONE);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = ui.dp(6);
            body.setLayoutParams(blp);
            bodies[g] = body;
            wrap.addView(body);

            ArrayList<View> rows = new ArrayList<>();
            bodyRows.add(rows);
            for (int ii = 0; ii < grp.items.length; ii++) {
                final Item item = grp.items[ii];
                final String itemTitle = titles[item.oldG][item.oldI];
                final int og = item.oldG, oi = item.oldI;
                // 打开页面时菜单不关：子页（抽屉/弹窗/Activity）盖在上面，
                // 它一关，底下的菜单直接露出来，就是「返回主菜单」。
                // 即时动作宿主返回 false，菜单按老样子关掉。
                // 「隐藏最近任务」开关（旧下标 (1, 6)）的根因和修复：
                // 点整行和点开关走的是同一条 run，但原来只有点开关会翻开关视图
                // （平台 Switch 点按自翻），点行只翻 Prefs 不碰视图；菜单又不关
                // （keepMenu=true），错的状态就一直摆在眼前。之后再点开关，
                // 开关自翻和 Prefs 翻的方向永远反着，越点越错。所以 run 跑完
                // 一律重读 Prefs 的有效值拨回开关——点开关时这是空操作，点行时
                // 才把开关拨到新值；开关本身也只在 buildMenu 时按 Prefs 置过
                // 一次，复开时再拨一次（见 refreshHideRecentsSwitch）。
                final ToggleSwitch[] hideSw = new ToggleSwitch[1];
                Runnable run = () -> {
                    if (!host.onMenuAction(og, oi, itemTitle)) {
                        dialog.dismiss();
                    }
                    if (hideSw[0] != null) {
                        hideSw[0].setChecked(Prefs.hideFromRecents(act));
                    }
                };
                // 「界面主题」右侧小字显示当前选中的主题名（而不是固定的「五套观感」）
                final Item shown = (og == 0 && oi == 1)
                        ? new Item(item.oldG, item.oldI, item.icon, M3.theme(act).name, false)
                        : item;
                View row;
                if (og == 1 && oi == 6) {
                    ToggleSwitch sw = SheetKit.tintedSwitch(act, ui,
                            Prefs.hideFromRecents(act));
                    hideSw[0] = sw;
                    sHideRecentsSw = new java.lang.ref.WeakReference<>(sw);
                    sw.setOnClickListener(v -> run.run());
                    row = menuRow(act, ui, shown, itemTitle, run, sw);
                } else {
                    row = menuRow(act, ui, shown, itemTitle, run, null);
                }
                body.addView(row);
                rows.add(row);
                if (ii + 1 < grp.items.length) {
                    body.addView(divider(act, ui));
                }
            }

            head.setOnClickListener(v -> {
                if (open[0] == g) {
                    bodies[g].setVisibility(View.GONE);
                    chevrons[g].animate().rotation(0).setDuration(200).start();
                    open[0] = -1;
                    return;
                }
                if (open[0] >= 0) {
                    bodies[open[0]].setVisibility(View.GONE);
                    chevrons[open[0]].animate().rotation(0).setDuration(200).start();
                }
                open[0] = g;
                bodies[g].setVisibility(View.VISIBLE);
                chevrons[g].animate().rotation(90).setDuration(200).start();
                // 展开 stagger：只动透明度 + 位移，不动 LayoutParams，不触发重测。
                ArrayList<View> rs = bodyRows.get(g);
                for (int ri = 0; ri < rs.size(); ri++) {
                    View rv = rs.get(ri);
                    rv.setAlpha(0f);
                    rv.setTranslationY(ui.dp(6));
                    rv.animate().alpha(1f).translationY(0f)
                            .setStartDelay(ri * 30L).setDuration(180)
                            .setInterpolator(new DecelerateInterpolator()).start();
                }
            });
        }

    }

    /**
     * 顶部控制台入口：大字排版、无卡片底。眉题 → 大标题 → 状态副标题，
     * 右侧一颗圆形箭头按钮；整块都是同一个点击目标，左右边和分组卡对齐。
     * 状态只读 {@link GatewayService} 的真实静态状态，不编造。
     */
    private static View consoleHeader(Activity act, Ui ui, Runnable action) {
        LinearLayout header = ui.column();
        header.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 透明底 + 涟漪：没有卡片外观，但点按反馈和菜单行同一套。
        ui.clickable(header, ui.round(0x00000000, 18));
        header.setContentDescription("控制台，Magpie核心后台");
        header.setOnClickListener(v -> action.run());

        LinearLayout row = ui.row();
        row.setGravity(Gravity.BOTTOM);
        header.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout text = ui.column();
        row.addView(text, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView eyebrow = ui.textColor("MAGPIE", 11, Pastel.fg(act, Pastel.VIOLET), true);
        eyebrow.setSingleLine(true);
        // Android 的 letterSpacing 单位是 em：2.5sp 字距 / 11sp 字号 ≈ 0.23em。
        eyebrow.setLetterSpacing(0.23f);
        text.addView(eyebrow);

        TextView title = ui.text("控制台", 27, M3.ON_SURFACE, true);
        title.setSingleLine(true);
        title.setTypeface(android.graphics.Typeface.create(
                "sans-serif-black", android.graphics.Typeface.BOLD));
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = ui.dp(4);
        text.addView(title, titleLp);

        boolean ready = GatewayService.isReady();
        boolean starting = !ready
                && (GatewayService.isAlive() || GatewayService.isStarting());
        String state = ready ? "网关运行中" : starting ? "网关启动中" : "网关未运行";
        int stateColor = ui.col(ready ? M3.TERTIARY
                : starting ? M3.QUOTA_WARN : M3.ERROR);

        LinearLayout subtitle = ui.row();
        subtitle.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams subtitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subtitleLp.topMargin = ui.dp(5);
        text.addView(subtitle, subtitleLp);
        subtitle.addView(statusDot(act, ui, stateColor),
                new LinearLayout.LayoutParams(ui.dp(13), ui.dp(13)));
        TextView subtitleText = ui.text(state + " · Magpie核心后台", 12.5f,
                M3.ON_SURFACE_VARIANT, false);
        subtitleText.setSingleLine(true);
        LinearLayout.LayoutParams subtitleTextLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subtitleTextLp.leftMargin = ui.dp(5);
        subtitle.addView(subtitleText, subtitleTextLp);

        // 圆形箭头按钮：底走 ON_SURFACE、箭头走 SURFACE，深色主题自动反转，
        // 不写死黑白。它只是整块入口的视觉锚点，不单独接点击。
        FrameLayout arrow = new FrameLayout(act);
        GradientDrawable arrowBg = new GradientDrawable();
        arrowBg.setShape(GradientDrawable.OVAL);
        arrowBg.setColor(ui.col(M3.ON_SURFACE));
        arrow.setBackground(arrowBg);
        final TextView arrowText = ui.textColor("↗", 16, ui.col(M3.SURFACE), true);
        arrowText.setGravity(Gravity.CENTER);
        arrowText.setIncludeFontPadding(false);
        sArrowText = arrowText;
        FrameLayout.LayoutParams arrowTextLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        arrowTextLp.gravity = Gravity.CENTER;
        arrow.addView(arrowText, arrowTextLp);
        // 这颗圆形箭头按钮整体 50% 不透明度（用户要求）。
        arrow.setAlpha(0.5f);
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(ui.dp(37), ui.dp(37));
        arrowLp.leftMargin = ui.dp(14);
        arrowLp.gravity = Gravity.BOTTOM;
        row.addView(arrow, arrowLp);

        View divider = new View(act);
        divider.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        LinearLayout.LayoutParams dividerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
        dividerLp.topMargin = ui.dp(14);
        header.addView(divider, dividerLp);
        return header;
    }

    /** 状态点：13dp 柔和光晕 + 居中的 7dp 实心圆点。 */
    private static View statusDot(Activity act, Ui ui, int color) {
        FrameLayout dot = new FrameLayout(act);
        GradientDrawable halo = new GradientDrawable();
        halo.setShape(GradientDrawable.OVAL);
        halo.setColor((color & 0x00FFFFFF) | 0x2E000000);
        dot.setBackground(halo);

        View core = new View(act);
        GradientDrawable coreBg = new GradientDrawable();
        coreBg.setShape(GradientDrawable.OVAL);
        coreBg.setColor(color);
        core.setBackground(coreBg);
        FrameLayout.LayoutParams coreLp = new FrameLayout.LayoutParams(ui.dp(7), ui.dp(7));
        coreLp.gravity = Gravity.CENTER;
        dot.addView(core, coreLp);
        return dot;
    }

    /**
     * 组内一行：单行标题 + 图标块 + 右侧小字/标签/箭头（或开关）。
     * 没有副标题——标题本身都是一看就懂的动作，副标题是上一版变长的元凶。
     */
    private static View menuRow(Activity act, Ui ui, Item item, String title,
                                Runnable action, View trailing) {
        LinearLayout row = ui.row();
        ui.clickable(row, ui.round(0x00000000, 12));
        row.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row.setLayoutParams(rlp);

        View iconBox = Pastel.iconBox(act, ui, item.icon, Pastel.hueFor(title), 30, 15);
        row.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));

        TextView t = ui.text(title, 14.5f, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(11);
        row.addView(t, tlp);

        if (item.hint != null) {
            if (item.tag) {
                TextView tag = ui.text(item.hint, 11, M3.ON_SURFACE_VARIANT, true);
                tag.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12));
                tag.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
                row.addView(tag);
            } else {
                TextView hint = ui.text(item.hint, 12, M3.ON_SURFACE_VARIANT, false);
                LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                hlp.leftMargin = ui.dp(8);
                row.addView(hint, hlp);
            }
        }

        if (trailing != null) {
            LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trlp.leftMargin = ui.dp(8);
            trlp.gravity = Gravity.CENTER_VERTICAL;
            row.addView(trailing, trlp);
        }
        // 小类目行右侧不再画 ›（应用户要求），开关行仍保留它自己的 trailing。

        row.setOnClickListener(v -> action.run());
        return row;
    }

    /** 行间细分隔线：只占 1px，左右留出图标位，不贴边。 */
    private static View divider(Activity act, Ui ui) {
        View v = new View(act);
        v.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
        lp.leftMargin = ui.dp(54);
        lp.rightMargin = ui.dp(12);
        v.setLayoutParams(lp);
        return v;
    }

    /** 和旧 menuCard 同一套阴影规则：有 elevation 的主题才抬起来。 */
    private static void applyElevation(View v, Ui ui) {
        if (ui.style.elevationDp > 0) {
            v.setElevation(ui.dp(ui.style.elevationDp));
        } else {
            v.setElevation(ui.dp(1));
        }
    }
}
