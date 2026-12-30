package com.magpie.android;

import android.app.Activity;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 存储分析整页：原弹窗内容整段搬进来，宿主换成独立 Activity。
 *
 * <p>状态栏沉浸（页面底色铺到状态栏下面）。页眉照插件详情页的悬顶做法
 * （AddProviderActivity.pushOverlaySticky + openPluginDetail 头部）：没有
 * 卡片，页眉条就是页面底色 + 3dp 阴影 + 底部分隔线，钉在滚动区上方；
 * 左边 44dp 圆角图标块（无返回角标，图标边距/底距与插件详情一致），
 * 右边标题 + 用量副标题两行。系统返回退出本页，回到菜单抽屉
 * （菜单在 NativeHome 里留着）。
 */
public class StorageActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui ui = new Ui(this);
        Ui.setupImmersive(this, ui);

        LinearLayout page = ui.column();
        page.setBackgroundColor(ui.pageBg());
        // 沉浸后内容铺到状态栏下面，顶部自己补状态栏高度
        page.setPadding(0, Ui.statusBarHeight(this), 0, 0);

        // ---- 悬顶页眉（插件详情同款：无卡片，底色 + 阴影 + 分隔线）----
        LinearLayout stickyBox = ui.column();
        stickyBox.setBackgroundColor(ui.pageBg());
        stickyBox.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(2));
        stickyBox.setElevation(ui.dp(3));

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(ui.dp(4), ui.dp(12), ui.dp(4), ui.dp(12));

        // 图标块照插件详情 logoBox：44dp、圆角 12、浅色容器底；
        // 字形放大到 32dp 并用实色主色，不用半透明渐变，保证看得清
        FrameLayout logoBox = new FrameLayout(this);
        logoBox.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER), 12));
        logoBox.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        ImageView glyph = ui.icon(R.drawable.ic_chart_column, M3.PRIMARY, 32);
        FrameLayout.LayoutParams glyphLp = new FrameLayout.LayoutParams(
                ui.dp(32), ui.dp(32), Gravity.CENTER);
        logoBox.addView(glyph, glyphLp);
        head.addView(logoBox);

        // 标题 + 用量副标题：照插件详情名字/byline 两行
        LinearLayout who = ui.column();
        LinearLayout.LayoutParams whoLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        whoLp.leftMargin = ui.dp(12);
        who.setLayoutParams(whoLp);
        TextView title = ui.text("存储分析", 15, M3.ON_SURFACE, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        who.addView(title);
        // 用量副标题：扫描完成后由 CacheCleaner 回填（数字加粗深色）
        TextView overview = ui.text("正在统计…", 11.5f, M3.ON_SURFACE_VARIANT, false);
        overview.setSingleLine(true);
        overview.setEllipsize(TextUtils.TruncateAt.END);
        overview.setLayoutParams(ui.matchWrap(2));
        who.addView(overview);
        head.addView(who);

        stickyBox.addView(head);
        page.addView(stickyBox);
        View divider = new View(this);
        divider.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        page.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1))));

        // ---- 内容滚动区（原弹窗内容，行为不变）----
        ScrollView body = CacheCleaner.buildBody(this, ui, overview);
        page.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(page);
    }
}
