package com.magpie.android;

import android.graphics.Path;

/**
 * 把 SVG 的 path data 转成 Android 的 {@link Path}。
 *
 * <p>只做核心喜鹊用得到的命令：{@code M m L l H h V v C c Z z}，也就是
 * 直线、三次贝塞尔和闭合。真需要弧线/二次曲线时再加，别提前写用不上的分支
 * ——多出来的是每次启动都要跑一遍的解析开销。
 *
 * <p>为什么不引 SVG 库：核心那只鸟的三片要靠 {@link Path} 反复裁剪、
 * 旋转着画，{@code Drawable} 那套画不了，只能拿到路径本体。
 */
final class SvgPath {

    private SvgPath() {
    }

    /** 解析一段 path data；遇到不认识的命令直接停，返回已经画好的部分。 */
    static Path parse(String d) {
        Path p = new Path();
        if (d == null || d.isEmpty()) {
            return p;
        }
        float[] n = new float[6];
        int i = 0, len = d.length();
        char cmd = 0;
        // 当前点、子路径起点
        float cx = 0, cy = 0, sx = 0, sy = 0;
        while (i < len) {
            char c = d.charAt(i);
            if (c == ' ' || c == ',' || c == '\n' || c == '\r' || c == '\t') {
                i++;
                continue;
            }
            if (Character.isLetter(c)) {
                cmd = c;
                i++;
                if (cmd == 'Z' || cmd == 'z') {
                    p.close();
                    cx = sx;
                    cy = sy;
                    continue;
                }
            }
            switch (cmd) {
                case 'M':
                case 'm': {
                    i = read(d, i, n, 2);
                    if (i < 0) {
                        return p;
                    }
                    float x = cmd == 'm' ? cx + n[0] : n[0];
                    float y = cmd == 'm' ? cy + n[1] : n[1];
                    p.moveTo(x, y);
                    cx = sx = x;
                    cy = sy = y;
                    // M 后面跟多组坐标 = 隐式 lineto
                    cmd = cmd == 'M' ? 'L' : 'l';
                    break;
                }
                case 'L':
                case 'l': {
                    i = read(d, i, n, 2);
                    if (i < 0) {
                        return p;
                    }
                    float x = cmd == 'l' ? cx + n[0] : n[0];
                    float y = cmd == 'l' ? cy + n[1] : n[1];
                    p.lineTo(x, y);
                    cx = x;
                    cy = y;
                    break;
                }
                case 'H':
                case 'h': {
                    i = read(d, i, n, 1);
                    if (i < 0) {
                        return p;
                    }
                    cx = cmd == 'h' ? cx + n[0] : n[0];
                    p.lineTo(cx, cy);
                    break;
                }
                case 'V':
                case 'v': {
                    i = read(d, i, n, 1);
                    if (i < 0) {
                        return p;
                    }
                    cy = cmd == 'v' ? cy + n[0] : n[0];
                    p.lineTo(cx, cy);
                    break;
                }
                case 'C':
                case 'c': {
                    i = read(d, i, n, 6);
                    if (i < 0) {
                        return p;
                    }
                    boolean rel = cmd == 'c';
                    float x1 = rel ? cx + n[0] : n[0];
                    float y1 = rel ? cy + n[1] : n[1];
                    float x2 = rel ? cx + n[2] : n[2];
                    float y2 = rel ? cy + n[3] : n[3];
                    float x3 = rel ? cx + n[4] : n[4];
                    float y3 = rel ? cy + n[5] : n[5];
                    p.cubicTo(x1, y1, x2, y2, x3, y3);
                    cx = x3;
                    cy = y3;
                    break;
                }
                default:
                    // 不认识的命令：收工，别把后面的数字当成坐标乱画
                    return p;
            }
        }
        return p;
    }

    /**
     * 读 {@code count} 个数，返回读完后的下标。
     *
     * <p>负数前能省分隔符（{@code 10-3} 是 10 和 -3），小数点开头的
     * （{@code .5}）也要吃。
     */
    private static int read(String d, int i, float[] out, int count) {
        int len = d.length();
        for (int k = 0; k < count; k++) {
            while (i < len) {
                char c = d.charAt(i);
                if (c == ' ' || c == ',' || c == '\n' || c == '\r' || c == '\t') {
                    i++;
                } else {
                    break;
                }
            }
            int start = i;
            if (i < len && (d.charAt(i) == '-' || d.charAt(i) == '+')) {
                i++;
            }
            boolean dot = false;
            while (i < len) {
                char c = d.charAt(i);
                if (c >= '0' && c <= '9') {
                    i++;
                } else if (c == '.' && !dot) {
                    dot = true;
                    i++;
                } else {
                    break;
                }
            }
            if (i == start) {
                return -1;
            }
            try {
                out[k] = Float.parseFloat(d.substring(start, i));
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        return i;
    }
}
