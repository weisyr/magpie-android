package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 「账号管理」页：WorkBuddy 签到中心。
 *
 * <p>布局照用户给的参考图：顶部可用积分大卡 → 签到中心三列汇总 → 六行功能 →
 * 底部两个按钮。数据全部走 {@link WbApi}，凭据直接复用 magpie 已登录的账号，
 * 不需要在这里再扫码。
 */
final class WbCenter {

    private WbCenter() {
    }

    // ---- 需要在数据回来后刷新的控件 ----
    private static TextView tvCredits, tvCreditsSub, tvCreditsSide;
    private static TextView tvIn, tvUsed, tvNet;
    private static TextView tvSignVal, tvSignSub;
    private static TextView tvTravelVal, tvTravelSub;
    private static TextView tvBoxVal, tvBoxSub;
    private static TextView tvLotteryVal, tvLotterySub;
    private static TextView tvStreakVal, tvStreakSub;
    private static TextView tvChatVal, tvChatSub;
    private static TextView btnSign, btnRefresh, acctSwitchRef;
    /** 当前主题取出来的两档状态色：正向=绿，次要=灰，可操作=主色。 */
    private static int COLOR_GOOD, COLOR_MUTED, COLOR_ACTION;
    /** 重绘按钮背景要用（apply() 里没有 ui 参数）。 */
    private static Ui lastUi;

    static void show(final Activity act, final Ui ui) {
        autoRan = false;
        lastUi = ui;
        COLOR_GOOD = ui.col(M3.TERTIARY);
        COLOR_MUTED = ui.col(M3.ON_SURFACE_VARIANT);
        COLOR_ACTION = ui.col(M3.PRIMARY);
        final Dialog dlg = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.pageBg());

        // ---------- 顶栏 ----------
        LinearLayout header = ui.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        // 全屏沉浸：窗口画到状态栏底下，顶栏自己把状态栏那段让出来
        final int statusH = MainActivity.barHeightOf(act, "status_bar_height");
        header.setPadding(ui.dp(12), ui.dp(6) + statusH, ui.dp(12), ui.dp(6));

        TextView back = ui.text("‹", 26, M3.ON_SURFACE, false);
        back.setGravity(Gravity.CENTER);
        back.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        header.addView(back);

        // 标题靠左跟在返回键后面：居中放时右边还挂着「账号信息」，两边宽度
        // 不一样，标题永远偏左半个字，看着像没对齐。下钻页本来就是左对齐。
        TextView title = ui.text("WorkBuddy签到站", 17, M3.ON_SURFACE, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(2);
        header.addView(title, tlp);

        // 顶上不再摆「账号信息」：它挪到积分卡里「积分明细」那一行的右端，
        // 和上面那颗「自动 / 手动」共用同一条右边线。
        root.addView(header);

        // ---------- 可滚动内容 ----------
        // v2：换成拦截式滚动区，下滑关闭和所有抽屉同一套（内容到顶往下拉就关）。
        android.widget.ScrollView scroll = new android.widget.ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(28));
        scroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- 可用积分大卡 ----
        // 标签和「自动 / 手动」放同一行：原来开关跟 40sp 大数字并排、垂直居中，
        // 数字右边永远悬着一块控件，卡片重心就散了。现在数字独占一行。
        LinearLayout creditCard = SheetKit.whiteCard(act, ui);
        creditCard.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(14));
        creditCard.setLayoutParams(cardLp(ui, 0));

        LinearLayout topRow = ui.row();
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.addView(ui.text("可用积分", 13, M3.ON_SURFACE_VARIANT, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        creditCard.addView(topRow);

        tvCredits = ui.text("—", 40, M3.ON_SURFACE, true);
        tvCredits.setIncludeFontPadding(false);
        tvCredits.setPadding(0, ui.dp(2), 0, ui.dp(4));
        // 位数多的时候自动缩字号，别把小数挤掉
        ui.noWrap(tvCredits, 24f);
        creditCard.addView(tvCredits, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout cRow = ui.row();
        cRow.setGravity(Gravity.CENTER_VERTICAL);
        tvCreditsSub = ui.text("读取中…", 12, M3.ON_SURFACE_VARIANT, false);
        tvCreditsSub.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPackages(act, ui);
            }
        });
        // 左边「账号 · 积分明细」吃掉剩余宽度、超长省略，右边「账号信息」定宽贴上
        tvCreditsSub.setSingleLine(true);
        tvCreditsSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cRow.addView(tvCreditsSub, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView infoBtn = ui.text("账号信息", 12, M3.ON_SURFACE_VARIANT, false);
        ui.noWrap(infoBtn);
        infoBtn.setPadding(ui.dp(10), ui.dp(2), 0, ui.dp(2));
        // 全部账号是聚合视图，没有「这一个账号」的信息可看
        infoBtn.setVisibility(WbApi.isAll(act) ? View.GONE : View.VISIBLE);
        infoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAccountInfo(act, ui);
            }
        });
        tvCreditsSide = infoBtn;
        cRow.addView(tvCreditsSide);
        creditCard.addView(cRow);
        body.addView(creditCard);

        // ---- 签到中心 ----
        LinearLayout secRow = ui.row();
        secRow.setGravity(Gravity.CENTER_VERTICAL);
        secRow.setPadding(ui.dp(4), ui.dp(16), ui.dp(4), ui.dp(8));
        // 20sp 跟页标题 22sp 挨太近，层次看不出来；16.5sp 才是「区块标题」
        secRow.addView(ui.text("签到中心", 16.5f, M3.ON_SURFACE, true));
        secRow.addView(new View(act), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));
        // 「全部账号 3」和它后面的小箭头分成两个控件：原来塞在一段文字里，
        // ⌄ 的字形基线偏低，看着永远比文字矮半格。
        LinearLayout acctBox = ui.row();
        acctBox.setGravity(Gravity.CENTER_VERTICAL);
        final TextView acctSwitch = ui.text("全部账号", 12.5f, M3.ON_SURFACE_VARIANT, false);
        ui.noWrap(acctSwitch);
        acctBox.addView(acctSwitch);
        ImageView caret = ui.icon(R.drawable.ic_chevron_down, M3.ON_SURFACE_VARIANT, 14);
        LinearLayout.LayoutParams caretLp = new LinearLayout.LayoutParams(
                ui.dp(14), ui.dp(14));
        caretLp.leftMargin = ui.dp(3);
        caretLp.gravity = Gravity.CENTER_VERTICAL;
        acctBox.addView(caret, caretLp);
        acctBox.setPadding(ui.dp(6), ui.dp(2), ui.dp(4), ui.dp(2));
        acctBox.setClickable(true);
        acctBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAccountPicker(act, ui, dlg);
            }
        });
        acctSwitchRef = acctSwitch;
        secRow.addView(acctBox);
        body.addView(secRow);

        // ---- 汇总 + 六行功能：合成一张卡 ----
        // 原来汇总是单独一张浮卡，跟下面的列表卡严丝合缝贴在一起，像两层被压扁；
        // 现在汇总当这张卡的表头，中间一条发丝线，读起来是「一张卡一件事」。
        LinearLayout list = SheetKit.whiteCard(act, ui);
        list.setPadding(0, 0, 0, ui.dp(4));
        list.setLayoutParams(cardLp(ui, 8));

        LinearLayout stat = ui.row();
        stat.setPadding(ui.dp(10), ui.dp(14), ui.dp(10), ui.dp(14));
        tvIn = addStat(act, ui, stat, "今日收到");
        tvUsed = addStat(act, ui, stat, "今日使用");
        tvNet = addStat(act, ui, stat, "净变动");
        list.addView(stat);
        // 汇总和列表之间是「分段」，用整卡宽的一条；行间那条 54/12 是列表分隔，
        // 两种线各管一件事，不要都用同一个缩进。
        list.addView(SheetKit.divider(act, ui, 0, 0, 0));

        // 六行放在内层容器里：row() 靠「父容器已经有子」判断要不要画线，
        // 汇总带算卡片的孩子，不能让第一行也跟着多一条线。
        LinearLayout rows = ui.column();
        list.addView(rows);

        View r1 = row(act, ui, rows, R.drawable.ic_check, "每日签到", "读取中…");
        r1.setOnClickListener(v -> doSign(act, ui));
        tvSignSub = subOf(r1);
        tvSignVal = valOf(r1);

        View r2 = row(act, ui, rows, R.drawable.ic_route, "猫猫旅行", "读取中…");
        r2.setOnClickListener(v -> doTravel(act, ui));
        tvTravelSub = subOf(r2);
        tvTravelVal = valOf(r2);

        View r3 = row(act, ui, rows, R.drawable.ic_package, "能量盲盒", "读取中…");
        r3.setOnClickListener(v -> doBox(act, ui));
        tvBoxSub = subOf(r3);
        tvBoxVal = valOf(r3);

        View r4 = row(act, ui, rows, R.drawable.ic_trophy, "限时抽奖", "读取中…");
        r4.setOnClickListener(v -> doDraw(act, ui));
        tvLotterySub = subOf(r4);
        tvLotteryVal = valOf(r4);

        View r5 = row(act, ui, rows, R.drawable.ic_rotate_cw, "连登兑换", "读取中…");
        r5.setOnClickListener(v -> doRedeem(act, ui));
        tvStreakSub = subOf(r5);
        tvStreakVal = valOf(r5);

        View r6 = row(act, ui, rows, R.drawable.ic_bot, "自动对话", "读取中…");
        r6.setOnClickListener(v -> doChat(act, ui));
        tvChatSub = subOf(r6);
        tvChatVal = valOf(r6);

        body.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---------- 底部按钮 ----------
        LinearLayout bar = ui.row();
        bar.setPadding(ui.dp(14), ui.dp(8), ui.dp(14),
                ui.dp(12) + MainActivity.barHeightOf(act, "navigation_bar_height"));
        btnSign = ui.textColor("今日已签到", 14, ui.col(M3.ON_PRIMARY), true);
        btnSign.setGravity(Gravity.CENTER);
        btnSign.setPadding(0, ui.dp(13), 0, ui.dp(13));
        btnSign.setBackground(Dlg.primaryGradient(ui, 16));
        btnSign.setClickable(true);
        btnSign.setOnClickListener(v -> doSign(act, ui));
        bar.addView(btnSign, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnRefresh = ui.text("刷新状态", 14, M3.PRIMARY, true);
        btnRefresh.setGravity(Gravity.CENTER);
        btnRefresh.setPadding(0, ui.dp(13), 0, ui.dp(13));
        btnRefresh.setBackground(ui.card(16));
        btnRefresh.setClickable(true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = ui.dp(10);
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                load(act, ui);
            }
        });
        bar.addView(btnRefresh, rlp);
        root.addView(bar);

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.TOP);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            try {
                w.addFlags(android.view.WindowManager.LayoutParams
                        .FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
                // 深色主题下不能再用深色状态栏图标，否则时钟看不见
                int vis = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
                boolean lightBg = !MainActivity.darkColor(ui.col(M3.SURFACE));
                if (lightBg) {
                    vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
                w.getDecorView().setSystemUiVisibility(vis);
            } catch (Throwable ignored) {
            }
        }
        // v2：全屏账号页也支持下滑关闭——顶栏直接拖，内容滚到顶往下拉也接管；
        // 里面的子面板（选账号/积分明细/账号设置）走 SheetPanel，本来就有。
        dlg.show();
        load(act, ui);
    }

    /** 自动 / 手动：分段选择。 */
    private static LinearLayout buildSeg(final Activity act, final Ui ui) {
        boolean auto = Prefs.wbAuto(act);
        return SheetKit.pillSegmented(act, ui, new String[]{"自动", "手动"}, auto ? 0 : 1,
                idx -> {
                    // 这里原来调 show() 重建整页：旧对话框没关，新页就叠在上面，
                    // 一按就多出一整页。开关只是偏好，就地刷状态就行。
                    if (idx == 0) {
                        if (!Prefs.wbAuto(act)) {
                            Prefs.setWbAuto(act, true);
                            // 刚切到自动：立刻跑一轮，不用等下次启动
                            WbAuto.onLaunch(act);
                            load(act, ui);
                        }
                    } else if (Prefs.wbAuto(act)) {
                        Prefs.setWbAuto(act, false);
                        load(act, ui);
                    }
                });
    }

    // ------------------------------------------------------------------
    // 行
    // ------------------------------------------------------------------

    private static View row(Activity act, Ui ui, LinearLayout parent, int iconRes,
                            String name, String subText) {
        if (parent.getChildCount() > 0) {
            parent.addView(SheetKit.divider(act, ui));
        }

        // 状态字和 › 放进同一行：原来两者是「列 / 兄弟」关系，› 按整列
        // （状态 + 副标题）居中，永远比状态字低一截。现在同一行基线对齐。
        TextView val = ui.text("", 13, M3.TERTIARY, true);
        val.setGravity(Gravity.END);
        // 去掉字体自带上下留白：文本视觉中心和控件中心才重合
        val.setIncludeFontPadding(false);
        LinearLayout valRow = ui.row();
        valRow.setGravity(Gravity.CENTER_VERTICAL);
        valRow.addView(val);
        // 箭头不再用「›」这个字符：它在大字号里本来就偏上，和 13sp 的状态字
        // 不在一条中线上。换成矢量箭头、按控件居中，两者必然同高。
        ImageView chev = ui.icon(R.drawable.ic_chevron_down, M3.ON_SURFACE_VARIANT, 15);
        chev.setRotation(-90f);
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(
                ui.dp(15), ui.dp(15));
        chlp.leftMargin = ui.dp(5);
        chlp.gravity = Gravity.CENTER_VERTICAL;
        valRow.addView(chev, chlp);

        LinearLayout right = ui.column();
        right.setGravity(Gravity.END);
        right.addView(valRow);
        TextView badge = ui.text("", 12, M3.ON_SURFACE_VARIANT, false);
        badge.setGravity(Gravity.END);
        badge.setLayoutParams(ui.matchWrap(3));
        right.addView(badge);

        LinearLayout trailing = ui.row();
        trailing.setGravity(Gravity.CENTER_VERTICAL);
        trailing.addView(right);

        LinearLayout r = SheetKit.iconRow(act, ui, iconRes, Pastel.hueFor(name),
                name, subText, trailing);
        r.setTag(name);
        parent.addView(r);
        return r;
    }

    private static TextView subOf(View rowView) {
        LinearLayout r = (LinearLayout) rowView;
        LinearLayout col = (LinearLayout) r.getChildAt(1);
        return (TextView) col.getChildAt(1);
    }

    private static TextView valOf(View rowView) {
        LinearLayout r = (LinearLayout) rowView;
        LinearLayout trailing = (LinearLayout) r.getChildAt(2);
        LinearLayout right = (LinearLayout) trailing.getChildAt(0);
        LinearLayout valRow = (LinearLayout) right.getChildAt(0);
        return (TextView) valRow.getChildAt(0);
    }

    /**
     * 底部主按钮的两副面孔：还没签是渐变主操作，已签就退成一块浅底，
     * 别让「今日已签到」还长得像可以再点一次的 CTA。
     */
    private static void paintSignBtn(boolean done) {
        if (btnSign == null || lastUi == null) {
            return;
        }
        if (done) {
            btnSign.setTextColor(lastUi.col(M3.ON_SURFACE_VARIANT));
            btnSign.setBackground(lastUi.card(16));
        } else {
            btnSign.setTextColor(lastUi.col(M3.ON_PRIMARY));
            btnSign.setBackground(Dlg.primaryGradient(lastUi, 16));
        }
    }

    /** 卡片统一的上下间距：13dp 一档，卡片之间不再忽紧忽贴。 */
    private static LinearLayout.LayoutParams cardLp(Ui ui, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(topDp);
        return lp;
    }

    private static TextView addStat(Activity act, Ui ui, LinearLayout parent, String label) {
        LinearLayout col = ui.column();
        col.setGravity(Gravity.CENTER);
        TextView l = ui.text(label, 11.5f, M3.ON_SURFACE_VARIANT, false);
        l.setGravity(Gravity.CENTER);
        col.addView(l);
        TextView v = ui.text("—", 18, M3.ON_SURFACE, true);
        v.setGravity(Gravity.CENTER);
        v.setLayoutParams(ui.matchWrap(4));
        col.addView(v);
        parent.addView(col, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return v;
    }

    private static int mix(int a, int b, float f) {
        float g = 1f - f;
        return Color.argb(
                Math.round(Color.alpha(a) * g + Color.alpha(b) * f),
                Math.round(Color.red(a) * g + Color.red(b) * f),
                Math.round(Color.green(a) * g + Color.green(b) * f),
                Math.round(Color.blue(a) * g + Color.blue(b) * f));
    }

    /** 「全部账号」下拉：多个 WorkBuddy 账号之间切换。 */
    private static void showAccountPicker(final Activity act, final Ui ui, final Dialog parent) {
        final java.util.List<String> keys = WbApi.accountKeys(act);
        final JSONObject all = WbApi.allAuth(act);
        // 全部账号模式下 activeKey 还留着上次选的那个账号，直接拿来比会出现
        // 「全部账号」和某个账号同时打勾；这种时候谁都不算当前。
        final String cur = WbApi.isAll(act) ? "" : WbApi.activeKey(act);
        // 账号一般就几个：抽屉贴合内容高度，多了封顶到菜单抽屉高度，
        // 里面的列表自己滚，手指在列表上拉不会把抽屉拖下去。
        SheetPanel.show(act, ui, "选择账号",
                new SheetPanel.Body() {
                    @Override
                    public void build(LinearLayout list, final Dialog dlg) {
                        // 「全部账号」：聚合视图，积分求和、操作对所有账号执行
                        boolean allOn = WbApi.isAll(act);
                        LinearLayout card = SheetKit.whiteCard(act, ui);
                        // 上面那条深色带从卡片顶边开始，白色内衬就不要了
                        card.setPadding(0, 0, 0, ui.dp(4));

                        // 图标：30dp 圆形，WorkBuddy 的 logo 铺满整个圆（圆形裁切），
                        // 和子账号的圆底一样大，但不用缩在中间留一圈边。
                        final FrameLayout wbIcon = new FrameLayout(act);
                        // 圆里铺满：图标画得比圆大两圈，再按圆形裁掉溢出，
                        // 这样 logo 自带的留白也被裁掉，视觉上就是「满圆」。
                        wbIcon.setClipToOutline(true);
                        wbIcon.setOutlineProvider(new android.view.ViewOutlineProvider() {
                            @Override
                            public void getOutline(View v, android.graphics.Outline o) {
                                o.setOval(0, 0, v.getWidth(), v.getHeight());
                            }
                        });
                        ImageView wbLogo = new ImageView(act);
                        wbLogo.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        // 图还没下来时垫一层同色相的圆，避免闪一下白洞
                        wbIcon.setBackground(Pastel.circle(act, Pastel.MINT));
                        FrameLayout.LayoutParams wbLp = new FrameLayout.LayoutParams(
                                ui.dp(34), ui.dp(34));
                        wbLp.gravity = Gravity.CENTER;
                        wbIcon.addView(wbLogo, wbLp);
                        KernelIcons.loadInto(act, wbLogo, "workbuddy-color", ui.dp(34),
                                ui.col(M3.ON_SURFACE_VARIANT), null);

                        LinearLayout allRow = SheetKit.iconRow(act, ui, wbIcon,
                                "全部账号（" + keys.size() + " 个）", null,
                                allOn ? ui.text("当前", 12, M3.TERTIARY, true) : null);
                        // 色带：薄荷粉彩渐变，只有上面两个角跟卡片一样圆。
                        // 不能再用 SURFACE_CONTAINER_*——抽屉底色就是页面底色，
                        // 灰对灰整条带子连卡片边一起糊掉，看不出这行是单独一块。
                        GradientDrawable allBg = Pastel.rounded(act, Pastel.MINT, 18, ui);
                        float cornerR = ui.dp(18);
                        allBg.setCornerRadii(new float[]{
                                cornerR, cornerR, cornerR, cornerR, 0, 0, 0, 0});
                        // 淡一档：整块压到四成不透明，只是「浅薄荷底」，不是色块
                        allBg.setAlpha(96);
                        // 这条带压在卡片边上，卡片本身没有描边，不画一圈的话
                        // 左右和上边会跟抽屉底色连成一片，看着像没有边界。
                        int edge = (Pastel.fg(act, Pastel.MINT) & 0x00FFFFFF) | 0x3D000000;
                        allBg.setStroke(Math.max(1, ui.dp(1)), edge);
                        ui.clickable(allRow, allBg);
                        allRow.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                WbApi.setActive(act, WbApi.ALL);
                                dlg.dismiss();
                                if (parent != null) {
                                    parent.dismiss();
                                }
                                show(act, ui);
                            }
                        });
                        card.addView(allRow);
                        // 这条是「分段线」：两端到底，不跟后面的行间线一样缩进
                        card.addView(SheetKit.divider(act, ui, 0, 0, 0));

                        for (int i = 0; i < keys.size(); i++) {
                            final String k = keys.get(i);
                            JSONObject a = all == null ? null : all.optJSONObject(k);
                            String id = a == null ? k : a.optString("accountId", k);
                            if (i > 0) {
                                card.addView(SheetKit.divider(act, ui));
                            }
                            LinearLayout r = SheetKit.iconRow(act, ui,
                                    k.equals(cur) ? R.drawable.ic_check
                                            : R.drawable.ic_circle_user_round,
                                    k.equals(cur) ? Pastel.MINT : Pastel.SKY,
                                    id, null,
                                    k.equals(cur)
                                            ? ui.text("当前", 12, M3.TERTIARY, true) : null);
                            r.setOnClickListener(new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    WbApi.setActive(act, k);
                                    dlg.dismiss();
                                    if (parent != null) {
                                        parent.dismiss();
                                    }
                                    show(act, ui);
                                }
                            });
                            card.addView(r);
                        }
                        list.addView(card);
                    }
                }, SheetPanel.Opts.responsive());
    }

    /** 任务积分明细：每个账号今天做了什么、成功没有、拿了多少奖励。 */
    static void showPackages(final Activity act, final Ui ui) {
        SheetPanel.show(act, ui, "任务积分明细",
                new SheetPanel.Body() {
                    @Override
                    public void build(LinearLayout list, Dialog dlg) {
                        java.util.List<WbLog.Item> all = WbLog.today(act);
                        if (all.isEmpty()) {
                            list.addView(ui.text("今天还没有执行过任务", 13,
                                    M3.ON_SURFACE_VARIANT, false), ui.matchWrap(10));
                            list.addView(ui.text("点上面任意一行执行，或用「自动」模式跑一轮。",
                                    12, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(6));
                            return;
                        }
                        // 按账号分组
                        java.util.LinkedHashMap<String, java.util.List<WbLog.Item>> by =
                                new java.util.LinkedHashMap<String, java.util.List<WbLog.Item>>();
                        for (WbLog.Item it : all) {
                            java.util.List<WbLog.Item> g = by.get(it.account);
                            if (g == null) {
                                g = new java.util.ArrayList<WbLog.Item>();
                                by.put(it.account, g);
                            }
                            g.add(it);
                        }
                        for (java.util.Map.Entry<String, java.util.List<WbLog.Item>> e
                                : by.entrySet()) {
                            list.addView(ui.text(e.getKey(), 15.5f, M3.ON_SURFACE, true),
                                    ui.matchWrap(10));
                            LinearLayout card = SheetKit.whiteCard(act, ui);
                            int sum = 0;
                            boolean first = true;
                            for (WbLog.Item it : e.getValue()) {
                                if (!first) {
                                    card.addView(SheetKit.divider(act, ui));
                                }
                                first = false;
                                LinearLayout r = ui.row();
                                r.setGravity(Gravity.CENTER_VERTICAL);
                                r.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
                                LinearLayout col = ui.column();
                                col.addView(ui.text(it.task, 14.5f,
                                        it.ok ? M3.ON_SURFACE : M3.ERROR, true));
                                TextView time = ui.text(it.time, 12,
                                        M3.ON_SURFACE_VARIANT, false);
                                time.setLayoutParams(ui.matchWrap(2));
                                col.addView(time);
                                r.addView(col, new LinearLayout.LayoutParams(0,
                                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                                String tail = it.ok
                                        ? (it.reward > 0 ? "+" + it.reward : "成功")
                                        : "失败";
                                r.addView(ui.text(tail, 12.5f,
                                        it.ok ? M3.TERTIARY : M3.ERROR, true));
                                card.addView(r);
                                sum += it.reward;
                            }
                            list.addView(card, ui.matchWrap(6));
                            list.addView(ui.text("合计 +" + sum + " 积分", 12,
                                    M3.ON_SURFACE_VARIANT, false), ui.matchWrap(14));
                        }
                    }
                });
    }

    private static String shortCode(String code) {
        if (code == null || code.isEmpty()) {
            return "积分包";
        }
        return code.length() > 24 ? code.substring(0, 12) + "…" + code.substring(code.length() - 6)
                : code;
    }

    /** 「账号设置」：显示当前用的凭据来源与有效期。 */
    /**
     * 账号信息：居中弹窗，不是底部抽屉。
     *
     * <p>四五条只读信息塞进一整条抽屉要滑半天，还要一个标题、一段小字提醒，
     * 内容反而被稀释。这里就一列「键 — 值」，没有标题、没有脚注，点关闭或者
     * 点空白就散。
     */
    static void showAccountInfo(final Activity act, final Ui ui) {
        final JSONObject a = WbApi.auth(act);
        Dlg.show(act, ui, null, null, new Dlg.Body() {
            @Override
            public void build(LinearLayout box) {
                if (a == null) {
                    box.addView(ui.text("没有找到 WorkBuddy 凭据", 13, M3.ERROR, false));
                    return;
                }
                addInfo(act, ui, box, "账号", a.optString("accountId", "—"), true);
                addInfo(act, ui, box, "UID", a.optString("uid", "—"), false);
                addInfo(act, ui, box, "域名", a.optString("domain", "—"), false);
                long exp = a.optLong("expires", 0);
                if (exp > 0) {
                    java.text.SimpleDateFormat f =
                            new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",
                                    java.util.Locale.getDefault());
                    addInfo(act, ui, box, "令牌有效期", f.format(new java.util.Date(exp)), false);
                }
                addInfo(act, ui, box, "数据来源", "magpie 已登录账号", false);
            }
        }, "关闭", null, null, null);
    }

    /**
     * 一行「键 — 值」。
     *
     * @param first true=第一行，不画它上面的分割线
     */
    private static void addInfo(Activity act, Ui ui, LinearLayout list, String k, String v,
                                boolean first) {
        if (!first) {
            // 弹窗正文没有额外左右内边距，0 缩进就是跟文字左右对齐
            list.addView(SheetKit.divider(act, ui, 0, 0, 0));
        }
        LinearLayout r = ui.row();
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, ui.dp(11), 0, ui.dp(11));
        r.addView(ui.text(k, 13.5f, M3.ON_SURFACE_VARIANT, false));
        r.addView(new View(act), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));
        TextView tv = ui.text(v, 13.5f, M3.ON_SURFACE, true);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        tv.setMaxWidth(ui.dp(180));
        tv.setGravity(Gravity.END);
        r.addView(tv);
        list.addView(r);
    }

    // ------------------------------------------------------------------
    // 数据
    // ------------------------------------------------------------------

    /** 单个账号的一次快照。 */
    private static final class Snap {
        String key, name;
        JSONObject credits, sign, travel, quota, lottery, streak;
    }

    private static java.util.List<Snap> snaps = new java.util.ArrayList<Snap>();
    /** 自动模式下每次进入页面只跑一轮，避免刷新触发的连环执行。 */
    private static boolean autoRan = false;

    private static void load(final Activity act, final Ui ui) {
        final java.util.List<String> keys = WbApi.activeKeys(act);
        if (keys.isEmpty()) {
            tvCredits.setText("—");
            tvCreditsSub.setText("没有找到 WorkBuddy 账号");
            return;
        }
        final boolean all = WbApi.isAll(act);
        tvCreditsSub.setText(all ? ("汇总 " + keys.size() + " 个账号，读取中…") : "读取中…");
        btnRefresh.setText("刷新中…");

        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                final java.util.ArrayList<Snap> out = new java.util.ArrayList<Snap>();
                for (String k : keys) {
                    Snap sp = new Snap();
                    sp.key = k;
                    sp.name = WbApi.nameFor(act, k);
                    sp.credits = WbApi.postFor(act, k,
                            "/billing/meter/get-user-resource-summary", new JSONObject());
                    sp.sign = WbApi.postFor(act, k,
                            "/v2/billing/meter/checkin-activity-status", new JSONObject());
                    sp.travel = WbApi.getFor(act, k,
                            "/v2/activity/growth/buddy/travel/status");
                    sp.quota = WbApi.getFor(act, k, "/v2/activity/growth/buddy/quota");
                    sp.lottery = WbApi.getFor(act, k, "/v2/activity/growth/lottery/chances");
                    sp.streak = WbApi.getFor(act, k, "/v2/activity/growth/streak");
                    out.add(sp);
                    AppTrace.add("wb", sp.name + " credits=" + brief(sp.credits)
                            + " sign=" + brief(sp.sign));
                }
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        snaps = out;
                        if (all) {
                            applyAll(act, out);
                        } else {
                            Snap sp = out.get(0);
                            apply(act, sp.credits, sp.sign, sp.travel,
                                    sp.quota, sp.lottery, sp.streak);
                        }
                        if (Prefs.wbAuto(act) && !autoRan) {
                            autoRan = true;
                            runAuto(act, ui, out);
                        }
                    }
                });
            }
        }, "wb-load").start();
    }

    /** 全部账号：数字求和，状态汇总。 */
    private static void applyAll(Activity act, java.util.List<Snap> list) {
        double sumCredits = 0;
        int signedCount = 0, travelReady = 0, boxReady = 0, drawReady = 0;
        int travelCapped = 0;
        int todayIn = 0;
        boolean anyCredit = false;

        for (Snap sp : list) {
            String c = WbApi.pick(sp.credits, "data", "TotalCredits");
            if (!c.isEmpty()) {
                try {
                    sumCredits += Double.parseDouble(c);
                    anyCredit = true;
                } catch (Throwable ignored) {
                }
            }
            if ("true".equals(WbApi.pick(sp.sign, "data", "today_checked_in"))) {
                signedCount++;
            }
            String tc = WbApi.pick(sp.sign, "data", "today_credit");
            if (!tc.isEmpty()) {
                try {
                    todayIn += (int) Double.parseDouble(tc);
                } catch (Throwable ignored) {
                }
            }
            // 可派 = 空闲 **且** 今日次数没用完。只看 idle 会把「已达上限」误报成可派，
            // 与自动任务的实际判断不一致（自动那边是查了 daily_limit_reached 的）。
            String tst = WbApi.pick(sp.travel, "data", "state");
            boolean capped = "true".equals(WbApi.pick(sp.travel, "data",
                    "daily_limit_reached"));
            if ("idle".equals(tst)) {
                if (capped) {
                    travelCapped++;
                } else {
                    travelReady++;
                }
            }
            String aff = WbApi.pick(sp.quota, "data", "affordable");
            if (!aff.isEmpty() && !"0".equals(aff)) {
                boxReady++;
            }
            String lb = WbApi.pick(sp.lottery, "data", "balance");
            if (!lb.isEmpty() && !"0".equals(lb)) {
                drawReady++;
            }
        }
        int n = list.size();
        tvCredits.setText(anyCredit ? WbApi.fmt(sumCredits) : "—");
        tvCreditsSub.setText("全部 " + n + " 个账号 · 积分明细 ›");
        if (acctSwitchRef != null) {
            acctSwitchRef.setText("全部账号 " + n);
        }

        tvSignVal.setText(signedCount + "/" + n + " 已签");
        tvSignVal.setTextColor(signedCount == n ? COLOR_GOOD : COLOR_ACTION);
        tvSignSub.setText(signedCount == n ? "今日全部完成" : "点我可一键全签");
        btnSign.setText(signedCount == n ? "今日已全签" : "一键全签");
        paintSignBtn(signedCount == n);

        tvTravelVal.setTextColor(travelReady > 0 ? COLOR_GOOD : COLOR_MUTED);
        if (travelReady > 0) {
            tvTravelVal.setText(travelReady + "/" + n + " 可派");
            tvTravelSub.setText("点我可一键全部派遣");
        } else if (travelCapped > 0) {
            tvTravelVal.setText("已达上限");
            tvTravelSub.setText(travelCapped == n
                    ? "全部账号今日已派过 · 明天 0 点重置"
                    : travelCapped + "/" + n + " 已达上限，其余旅行中或待领取");
        } else {
            tvTravelVal.setText("旅行中");
            tvTravelSub.setText("点我检查并领取");
        }

        tvBoxVal.setText(boxReady == 0 ? "不可开" : boxReady + " 个可开");
        tvBoxVal.setTextColor(boxReady == 0 ? COLOR_MUTED : COLOR_GOOD);
        tvBoxSub.setText("点我可全部开启");

        tvLotteryVal.setText(drawReady == 0 ? "暂无次数" : drawReady + " 个可抽");
        tvLotteryVal.setTextColor(drawReady == 0 ? COLOR_MUTED : COLOR_GOOD);
        tvLotterySub.setText("可通过连登兑换获得次数");

        tvStreakVal.setText("");
        tvStreakVal.setTextColor(COLOR_MUTED);
        tvStreakSub.setText("单账号时显示档位详情");

        // 自动对话：全部成功 → 已全部安排；部分 → 已安排；没有 → 未安排
        int chatted = 0;
        for (Snap sp : list) {
            if (WbLog.doneToday(act, sp.name, "自动对话")) {
                chatted++;
            }
        }
        if (chatted == 0) {
            tvChatVal.setText("未安排");
        } else if (chatted == n) {
            tvChatVal.setText("已全部安排");
        } else {
            tvChatVal.setText("已安排 " + chatted + "/" + n);
        }
        tvChatVal.setTextColor(chatted == 0 ? COLOR_MUTED : COLOR_GOOD);
        tvChatSub.setText(chatted == n ? "全部账号今日已对话"
                : "活跃热力图需要真实对话");

        tvIn.setText(todayIn == 0 ? "—" : "+" + todayIn);
        tvNet.setText(todayIn == 0 ? "—" : "+" + todayIn);
        // 今日使用：核心账本里 WorkBuddy 今日请求 token 合计
        new Thread(() -> {
            long tok = 0;
            try {
                MagpieApi.Result r = MagpieApi.requests(act, "today", 500);
                if (r.ok() && r.json() != null) {
                    org.json.JSONArray rows = NativeData.arr(r.json(), "rows");
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject row = NativeData.at(rows, i);
                        String prov = NativeData.str(row, "provider", "")
                                .toLowerCase(java.util.Locale.US);
                        if (prov.contains("workbuddy")) {
                            tok += NativeData.num(row, "in")
                                    + NativeData.num(row, "out");
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            final long ft = tok;
            act.runOnUiThread(() -> tvUsed.setText(
                    ft == 0 ? "—" : NativeData.tokens(ft)));
        }, "magpie-wb-used").start();
        btnRefresh.setText("刷新状态");
    }

    private static String brief(JSONObject o) {
        if (o == null) {
            return "null";
        }
        String s = o.toString();
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    private static void apply(Activity act, JSONObject credits, JSONObject sign,
                              JSONObject travel, JSONObject quota,
                              JSONObject lottery, JSONObject streak) {
        lastSign = sign;
        lastTravel = travel;

        // 积分：data.TotalCredits
        String total = WbApi.pick(credits, "data", "TotalCredits");
        if (total.isEmpty()) {
            total = WbApi.pick(credits, "data", "totalCredits");
        }
        tvCredits.setText(total.isEmpty() ? "—" : total);
        tvCreditsSub.setText(WbApi.accountName(act) + " · 积分明细 ›");
        if (acctSwitchRef != null) {
            int n = WbApi.accountKeys(act).size();
            acctSwitchRef.setText("全部账号 " + n);
        }

        // 签到：POST 返回 data.today_checked_in / streak_days / today_credit
        boolean signed = "true".equals(WbApi.pick(sign, "data", "today_checked_in"));
        String sdays = WbApi.pick(sign, "data", "streak_days");
        String scredit = WbApi.pick(sign, "data", "today_credit");
        tvSignVal.setText(sign == null ? "读取失败" : (signed ? "已签到" : "待签到"));
        tvSignVal.setTextColor(sign == null ? COLOR_MUTED : (signed ? COLOR_GOOD : COLOR_ACTION));
        tvSignSub.setText(sign == null ? "点一下重试"
                : (signed ? "签到连签 " + sdays + " 天" : "今日可签到 · +" + scredit));
        btnSign.setText(signed ? "今日已签到" : "立即签到");
        paintSignBtn(signed);

        // 旅行：data.state
        String tstate = WbApi.pick(travel, "data", "state");
        String reached = WbApi.pick(travel, "data", "daily_limit_reached");
        boolean reachedNow = "true".equals(reached);
        tvTravelVal.setText(reachedNow && "idle".equals(tstate)
                ? "已达上限" : stateCn(tstate));
        // 只有「能派 / 有礼物」才算好状态；上限和路上都只是说明，不该抢眼
        tvTravelVal.setTextColor(reachedNow ? COLOR_MUTED
                : ("arrived".equals(tstate) || "idle".equals(tstate)
                        ? COLOR_GOOD : COLOR_MUTED));
        tvTravelSub.setText(travel == null ? "点一下重试"
                : ("idle".equals(tstate)
                    ? ("true".equals(reached) ? "今日已达上限" : "可派遣")
                    : ("arrived".equals(tstate) ? "有礼物待领取 · 点我领取" : "点我检查")));

        // 盲盒：data.balance / affordable / cost_per_open
        String bal = WbApi.pick(quota, "data", "balance");
        String aff = WbApi.pick(quota, "data", "affordable");
        String cost = WbApi.pick(quota, "data", "cost_per_open");
        if (cost.isEmpty()) {
            cost = "10";
        }
        tvBoxSub.setText(bal.isEmpty() ? "点一下重试" : "能量 " + bal + " / " + cost);
        boolean boxOk = !aff.isEmpty() && !"0".equals(aff);
        tvBoxVal.setText(boxOk ? aff + " 次可开" : "不可开");
        tvBoxVal.setTextColor(boxOk ? COLOR_GOOD : COLOR_MUTED);

        // 抽奖：data.balance 就是次数
        String lb = WbApi.pick(lottery, "data", "balance");
        boolean drawOk = lottery != null && !("0".equals(lb) || lb.isEmpty());
        tvLotteryVal.setText(lottery == null ? "读取失败" : (drawOk ? lb + " 次" : "暂无次数"));
        tvLotteryVal.setTextColor(drawOk ? COLOR_GOOD : COLOR_MUTED);
        tvLotterySub.setText("0".equals(lb) || lb.isEmpty()
                ? "可通过连登兑换获得次数" : "点一下抽奖");

        // 连登兑换用的是「活跃连签」(growth/streak)，和「签到连签」(streak_days) 是两套指标
        lastStreak = streak;
        String days = WbApi.pick(streak, "data", "streak", "days");
        String remain = WbApi.pick(streak, "data", "streak", "next_tier_remaining");
        String tier = WbApi.pick(streak, "data", "streak", "next_tier");
        String openTier = redeemableTier(streak);
        tvStreakVal.setText(days.isEmpty() ? "" : "活跃 " + days + " 天");
        tvStreakVal.setTextColor(!days.isEmpty() && !openTier.isEmpty()
                ? COLOR_GOOD : COLOR_MUTED);
        if (days.isEmpty()) {
            tvStreakSub.setText("点一下重试");
        } else if (!openTier.isEmpty()) {
            tvStreakSub.setText("可兑换 " + openTier + " 档 · 点我领取");
        } else {
            tvStreakSub.setText("距 " + tier + " 档还差 " + remain
                    + " 天 · 签到连签 " + sdays + " 天（两者不同）");
        }

        // 自动对话：今天是否已经成功对话过
        String acct = WbApi.nameFor(act, WbApi.activeKey(act));
        boolean chatted = WbLog.doneToday(act, acct, "自动对话");
        tvChatVal.setText(chatted ? "已安排" : "未安排");
        tvChatVal.setTextColor(chatted ? COLOR_GOOD : COLOR_MUTED);
        tvChatSub.setText(chatted ? "今日已对话，活跃热力图已计分"
                : "活跃热力图需要真实对话");

        // 三列：今日收到 = 签到今日积分
        tvIn.setText(scredit.isEmpty() ? "—" : "+" + scredit);
        tvUsed.setText("—");
        tvNet.setText(scredit.isEmpty() ? "—" : "+" + scredit);

        btnRefresh.setText("刷新状态");
    }

    /**
     * 自动模式：进页面也跑一轮（启动时已经跑过的人这里会发现无事可做）。
     * 具体逻辑复用 {@link WbAuto#runOnce}，避免两套实现。
     */
    private static void runAuto(final Activity act, final Ui ui,
                                final java.util.List<Snap> list) {
        btnRefresh.setText("自动执行中…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                WbAuto.runOnce(act);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        load(act, ui);
                    }
                });
            }
        }, "wb-auto-page").start();
    }

    /** 没 Buddy 就先领养：agreement → first → 轮询 has_buddy。 */
    private static String ensureBuddy(Activity act, String key) {
        try {
            JSONObject vis = WbApi.getFor(act, key, "/v2/activity/growth/buddy/visible");
            if ("true".equals(WbApi.pick(vis, "data", "has_buddy"))) {
                return "";
            }
            JSONObject ag = new JSONObject();
            ag.put("agree", true);
            WbApi.postFor(act, key, "/v2/activity/growth/buddy/agreement", ag);
            try {
                Thread.sleep(600);
            } catch (InterruptedException ignored) {
            }
            JSONObject r = WbApi.postFor(act, key,
                    "/v2/activity/growth/buddy/first", new JSONObject());
            if (r == null) {
                return "领养请求失败";
            }
            if (r.optInt("code", -1) == 0) {
                for (int i = 0; i < 4; i++) {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException ignored) {
                    }
                    JSONObject v2 = WbApi.getFor(act, key,
                            "/v2/activity/growth/buddy/visible");
                    if ("true".equals(WbApi.pick(v2, "data", "has_buddy"))) {
                        AppTrace.add("wb", "Buddy 已就绪");
                        return "";
                    }
                }
                return "Buddy 领养已提交，稍等几秒再点";
            }
            String msg = r.optString("msg", "");
            if (msg.contains("conversation")) {
                return "需先点「自动对话」再派遣";
            }
            return msg;
        } catch (Throwable t) {
            return t.getClass().getSimpleName();
        }
    }

    private static String stateCn(String st) {
        if (st == null || st.isEmpty()) {
            return "读取失败";
        }
        if ("idle".equals(st)) {
            return "可派遣";
        }
        if ("traveling".equals(st)) {
            return "旅行中";
        }
        if ("arrived".equals(st)) {
            return "待领取";
        }
        return st;
    }

    /** 构造「跳过」结果：code 0 但不计成功，act() 会显示「跳过：原因」。 */
    private static JSONObject skip(String why) {
        try {
            JSONObject o = new JSONObject();
            o.put("code", 0);
            o.put("_skip", why);
            return o;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int numOr(JSONObject o, String... path) {
        String v = WbApi.pick(o, path);
        try {
            return (int) Double.parseDouble(v);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean ok(JSONObject r) {
        return r != null && r.optInt("code", -1) == 0;
    }

    // ------------------------------------------------------------------
    // 动作
    // ------------------------------------------------------------------

    private static JSONObject lastSign, lastTravel, lastStreak;

    /** 找出已解锁的兑换档位；全锁返回空串。 */
    private static String redeemableTier(JSONObject streak) {
        try {
            JSONObject st = streak.optJSONObject("data").optJSONObject("redemption_status");
            String[] t = {"7d", "14d", "28d"};
            for (int i = 0; i < t.length; i++) {
                String stt = st.optString("tier_" + t[i] + "_status", "locked");
                if ("available".equals(stt) || "claimable".equals(stt)
                        || "unlocked".equals(stt)) {
                    return t[i];
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void toast(Activity act, String s) {
        try {
            android.widget.Toast.makeText(act, s, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private interface KeyJob {
        JSONObject run(String key) throws Exception;
    }

    /** 对当前生效的所有账号执行同一动作（全部账号模式下逐个跑）。 */
    private static void act(final Activity act, final Ui ui, final String name, final KeyJob job) {
        btnRefresh.setText("执行中…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                java.util.List<String> keys = WbApi.activeKeys(act);
                int ok = 0, fail = 0;
                String firstErr = "";
                String firstSkip = "";
                for (String k : keys) {
                    boolean good = false;
                    int reward = 0;
                    String err = "";
                    try {
                        JSONObject r = job.run(k);
                        good = r != null && r.optInt("code", -1) == 0;
                        String skipWhy = r == null ? "" : r.optString("_skip", "");
                        if (good && !skipWhy.isEmpty()) {
                            // 跳过：既不算成功也不写记录，只告诉用户原因
                            if (firstSkip.isEmpty()) {
                                firstSkip = skipWhy;
                            }
                            continue;
                        }
                        if (good) {
                            reward = r.optInt("_reward", 0);
                            ok++;
                        } else {
                            fail++;
                            err = r == null ? "网络失败" : r.optString("msg", "错误");
                            if (firstErr.isEmpty()) {
                                firstErr = err;
                            }
                        }
                    } catch (Throwable t) {
                        fail++;
                        err = t.getMessage() == null ? t.getClass().getSimpleName()
                                : t.getMessage();
                        if (firstErr.isEmpty()) {
                            firstErr = err;
                        }
                    }
                    WbLog.add(act, WbApi.nameFor(act, k), name, good, reward);
                }
                String msg;
                if (fail == 0 && ok == 0 && !firstSkip.isEmpty()) {
                    msg = name + "：跳过（" + firstSkip + "）";
                } else if (keys.size() == 1) {
                    msg = ok == 1 ? name + "：成功" : name + "：" + firstErr;
                } else {
                    StringBuilder mb = new StringBuilder(name + "：" + ok + " 成功");
                    if (fail > 0) {
                        mb.append(" / ").append(fail).append(" 失败：").append(firstErr);
                    }
                    if (!firstSkip.isEmpty()) {
                        mb.append(" · 跳过：").append(firstSkip);
                    }
                    msg = mb.toString();
                }
                final String m = msg;
                AppTrace.add("wb", "action " + m);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        toast(act, m);
                        load(act, ui);
                    }
                });
            }
        }, "wb-act").start();
    }

    private static void doSign(final Activity act, final Ui ui) {
        if (!WbApi.isAll(act) && lastSign != null
                && "true".equals(WbApi.pick(lastSign, "data", "today_checked_in"))) {
            toast(act, "今天已经签到过了");
            return;
        }
        act(act, ui, "签到", new KeyJob() {
            @Override
            public JSONObject run(String key) throws Exception {
                JSONObject r = WbApi.postFor(act, key,
                        "/v2/billing/meter/daily-checkin", new JSONObject());
                if (r != null && r.optInt("code", -1) == 0) {
                    r.put("_reward", numOr(r, "data", "credit"));
                }
                return r;
            }
        });
    }

    /**
     * 猫猫旅行：按每个账号自己的状态决定动作。
     *
     * <p>全部账号模式下不能只看本地状态——每个账号可能 traveling / arrived / idle 各不相同，
     * 所以在 job 内部各自查一次 status 再决定领奖、派遣还是跳过。
     */
    private static void doTravel(final Activity act, final Ui ui) {
        toast(act, WbApi.isAll(act) ? "正在检查各账号旅行状态…" : "正在检查…");
        act(act, ui, "猫猫旅行", new KeyJob() {
            @Override
            public JSONObject run(String key) throws Exception {
                JSONObject st = WbApi.getFor(act, key,
                        "/v2/activity/growth/buddy/travel/status");
                String state = WbApi.pick(st, "data", "state");
                if ("arrived".equals(state)) {
                    JSONObject b = new JSONObject();
                    b.put("record_id", WbApi.pick(st, "data", "record_id"));
                    JSONObject r = WbApi.postFor(act, key,
                            "/v2/activity/growth/buddy/travel/claim", b);
                    if (r != null && r.optInt("code", -1) == 0) {
                        r.put("_reward", numOr(r, "data", "reward_credit"));
                    }
                    return r;
                }
                if (!"idle".equals(state)) {
                    // traveling 或读不到：不算失败，但也不是「成功」，用 _skip 标记
                    return skip("旅行中，跳过");
                }
                if ("true".equals(WbApi.pick(st, "data", "daily_limit_reached"))) {
                    return skip("今日已达上限");
                }
                String bud = ensureBuddy(act, key);
                if (!bud.isEmpty()) {
                    throw new Exception(bud);
                }
                JSONObject cfg = WbApi.getFor(act, key,
                        "/v2/activity/growth/buddy/travel/config");
                int locId = 0;
                try {
                    org.json.JSONArray a = cfg.optJSONObject("data")
                            .optJSONArray("locations");
                    if (a != null && a.length() > 0) {
                        locId = a.getJSONObject(0).optInt("id", 0);
                    }
                } catch (Throwable ignored) {
                }
                JSONObject b = new JSONObject();
                if (locId > 0) {
                    b.put("location_id", locId);
                }
                return WbApi.postFor(act, key,
                        "/v2/activity/growth/buddy/travel/depart", b);
            }
        });
    }

    private static void doChat(final Activity act, final Ui ui) {
        act(act, ui, "自动对话", new KeyJob() {
            @Override
            public JSONObject run(String key) throws Exception {
                String txt = WbApi.chat(act, key, "你好");
                if (txt.isEmpty()) {
                    throw new Exception("对话失败");
                }
                return new JSONObject("{\"code\":0}");
            }
        });
    }

    private static void doBox(final Activity act, final Ui ui) {
        act(act, ui, "开盲盒", new KeyJob() {
            @Override
            public JSONObject run(String key) throws Exception {
                JSONObject q = WbApi.getFor(act, key,
                        "/v2/activity/growth/buddy/quota");
                String aff = WbApi.pick(q, "data", "affordable");
                if ("0".equals(aff) || aff.isEmpty()) {
                    String bal = WbApi.pick(q, "data", "balance");
                    return skip("能量不足（" + (bal.isEmpty() ? "?" : bal) + "/10）");
                }
                JSONObject b = new JSONObject();
                b.put("count", 1);
                JSONObject r = WbApi.postFor(act, key,
                        "/v2/activity/growth/buddy/open", b);
                if (r != null && r.optInt("code", -1) == 0) {
                    r.put("_reward", 0);
                }
                return r;
            }
        });
    }

    private static void doDraw(final Activity act, final Ui ui) {
        act(act, ui, "抽奖", new KeyJob() {
            @Override
            public JSONObject run(String key) throws Exception {
                JSONObject lot = WbApi.getFor(act, key,
                        "/v2/activity/growth/lottery/chances");
                String lb = WbApi.pick(lot, "data", "balance");
                if ("0".equals(lb) || lb.isEmpty()) {
                    return skip("暂无抽奖次数");
                }
                JSONObject b = new JSONObject();
                b.put("client_token", "draw-" + java.util.UUID.randomUUID());
                return WbApi.postFor(act, key, "/v2/activity/growth/lottery/draw", b);
            }
        });
    }

    private static void doRedeem(final Activity act, final Ui ui) {
        act(act, ui, "连登兑换", new KeyJob() {
            @Override
            public JSONObject run(String key) throws Exception {
                JSONObject st = WbApi.getFor(act, key, "/v2/activity/growth/streak");
                String tier = redeemableTier(st);
                if (tier.isEmpty()) {
                    String d = WbApi.pick(st, "data", "streak", "days");
                    String r = WbApi.pick(st, "data", "streak", "next_tier_remaining");
                    return skip("档位未解锁（活跃连签 " + (d.isEmpty() ? "0" : d)
                            + " 天，还差 " + (r.isEmpty() ? "7" : r) + " 天）");
                }
                JSONObject b = new JSONObject();
                b.put("tier", tier);
                b.put("client_token", "redeem-" + tier + "-" + java.util.UUID.randomUUID());
                return WbApi.postFor(act, key, "/v2/activity/growth/redeem", b);
            }
        });
    }
}
