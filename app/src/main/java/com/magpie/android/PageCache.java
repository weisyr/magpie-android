package com.magpie.android;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 页面级 GET 响应缓存：key = 对 path（含 query）做 MD5，存在 getCacheDir()/page-cache/。
 * 由 {@link MagpieApi#get} 成功后自动写入，{@link MagpieApi#cached} 供页面「先缓存后刷新」读取。
 * 「概览/用量」那份缓存结构完全相同，只是目录名和体积上限不同，统一复用这里的读写。
 */
final class PageCache {

    private static final String PAGE_DIR = "page-cache";
    private static final String USAGE_DIR = "usage-cache";
    private static final int PAGE_MAX = 8 * 1024 * 1024;
    private static final int USAGE_MAX = 4 * 1024 * 1024;

    private PageCache() {
    }

    private static File dir(Context ctx, String name) {
        File d = new File(ctx.getCacheDir(), name);
        if (!d.isDirectory()) {
            d.mkdirs();
        }
        return d;
    }

    private static String fileName(String key) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] b = md.digest((key == null ? "" : key).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(b.length * 2);
            for (byte x : b) {
                sb.append(Character.forDigit((x >> 4) & 0xf, 16));
                sb.append(Character.forDigit(x & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return "k" + Integer.toHexString((key == null ? "" : key).hashCode());
        }
    }

    static String get(Context ctx, String key) {
        return get(ctx, PAGE_DIR, key, PAGE_MAX);
    }

    /** 概览/用量页缓存（原 UsageCache，目录与上限保持原样）。 */
    static String usageGet(Context ctx, String key) {
        return get(ctx, USAGE_DIR, key, USAGE_MAX);
    }

    static void put(Context ctx, String key, String json) {
        put(ctx, PAGE_DIR, key, json);
    }

    /** 概览/用量页缓存写入（原 UsageCache）。 */
    static void usagePut(Context ctx, String key, String json) {
        put(ctx, USAGE_DIR, key, json);
    }

    private static String get(Context ctx, String dirName, String key, int maxBytes) {
        try {
            File f = new File(dir(ctx, dirName), fileName(key));
            if (!f.isFile() || f.length() <= 0 || f.length() > maxBytes) {
                return null;
            }
            InputStream in = new FileInputStream(f);
            try {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                return out.toString("UTF-8");
            } finally {
                in.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static void put(Context ctx, String dirName, String key, String json) {
        if (json == null) {
            return;
        }
        try {
            File f = new File(dir(ctx, dirName), fileName(key));
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            OutputStream out = new FileOutputStream(tmp);
            try {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }
}
