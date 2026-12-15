package com.magpie.android;

import java.util.Locale;

/**
 * 图标兜底：没有图标时画一个首字母圆底。
 *
 * <p>图标本身已改为完全走内核接口（{@link KernelIcons}，对应网页端
 * {@code app.js icon()} 的口径），壳里不再打包任何厂商图标资源。
 */
final class ProviderIcons {

    private ProviderIcons() {
    }

    /** 首字母兜底：没有图标时画一个字母圆底。 */
    static String initial(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "?";
        }
        String t = name.trim();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                return String.valueOf(Character.toUpperCase(c));
            }
        }
        return t.substring(0, 1).toUpperCase(Locale.US);
    }
}
