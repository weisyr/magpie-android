package com.magpie.android;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 首次安装自动准备 Bun 运行时（壳子包不含 bun）。
 *
 * <p>magpie 内核自己也会在插件首次运行时下载 bun，但直连 GitHub 常被拒（403），
 * 新用户会卡在「插件运行时未就绪」。这里在内核就位后先把官方 Android arm64
 * bun 拉下来、用 SHASUMS256.txt 的 SHA-256 校验，再放到
 * {@code filesDir/magpie/bun/magpie-bun}，由 {@link GatewayService} 通过
 * {@code MAGPIE_BUN} 传给内核（与内置 bun 变体同一条通道）。
 *
 * <p>下载约 49 MB（解压后约 108 MB），支持断点续传与镜像回退；已装过 bun
 * （内置版 / 内核缓存 / 本类下载）时直接跳过，不影响老用户。
 *
 * <p>版本号不写死：先静默请求 GitHub Releases 的 latest 与对应 SHASUMS256.txt，
 * 跟随内核同一份远程最新版；网络不通时才回退到内置兜底版本 / 校验值。
 */
public final class BunInstaller {

    private static final String TAG = "MagpieBun";

    /** 网络全断时的兜底版本（与下方 SHA256 成对；正常走远程 latest 解析）。 */
    static final String VERSION = "1.5.0";
    static final String ASSET = "bun-linux-aarch64-android.zip";
    static final String ENTRY = "bun-linux-aarch64-android/bun";
    /** 兜底版本在官方 SHASUMS256.txt 中的校验值。 */
    static final String SHA256 =
            "9610f78e357d65578f6ce79f0737c8b7ac9e4f0388df43f9986da330b58552df";

    /** 直连优先，失败后依次尝试常用 GitHub 加速前缀。 */
    private static final String[] PREFIXES = {
            "",
            "https://ghfast.top/",
            "https://gh-proxy.com/",
    };

    private static final int NOTIF_ID = GatewayService.NOTIF_ID + 8;
    private static volatile boolean running;
    /** 启动页读取的实时下载/安装进度（running=false 时为 null）。 */
    private static volatile String stage = "";
    private static volatile String stageDetail = "";
    private static volatile int stagePct = -1;
    /** 本进程已做过一次静默版本核对，避免 GatewayService.start 回调形成循环。 */
    static volatile boolean checkedThisProcess;
    /** 最近一次 installOrUpgrade 是否真的改了磁盘上的 bun（升级或迁移），需要重启网关生效。 */
    private static volatile boolean lastChanged;

    /** 启动页展示用状态：title / detail / pct（-1 表示不确定进度）。 */
    static final class Status {
        final String title;
        final String detail;
        final int pct;

        Status(String title, String detail, int pct) {
            this.title = title;
            this.detail = detail;
            this.pct = pct;
        }
    }

    static Status status() {
        if (!running && stage.isEmpty()) {
            return null;
        }
        return new Status(stage, stageDetail, running ? stagePct : -1);
    }

    private static void setStage(String title, String detail, int pct) {
        stage = title;
        stageDetail = detail;
        stagePct = pct;
    }

    private BunInstaller() {
    }

    /**
     * 实际给内核用的 bun 路径：优先内核缓存里的「版本号目录」（与内核自管缓存同一套），
     * 老用户若还留着早期壳侧平铺文件则继续兼容。
     */
    static File bun(Context ctx) {
        File root = cacheRoot(ctx);
        String cur = current(root);
        if (cur.length() > 0) {
            File f = new File(root, cur + "/magpie-bun");
            if (isBun(f)) {
                return f;
            }
        }
        return legacyBun(ctx);
    }

    /**
     * 内核自管 bun 缓存目录：优先 files/magpie/data/cache/bun（文件管理可见、非隐藏），
     * 若内核已在 HOME/.cache/magpie/runtimes/bun 建过状态则跟随旧址。
     */
    private static File cacheRoot(Context ctx) {
        File visible = new File(GatewayService.dataDir(ctx), "cache/bun");
        File home = new File(GatewayService.homeDir(ctx), ".cache/magpie/runtimes/bun");
        if (!new File(visible, "state.json").isFile()
                && new File(home, "state.json").isFile()) {
            return home;
        }
        return visible;
    }

    /** 早期壳侧平铺安装路径（兼容老用户，不主动删除）。 */
    private static File legacyBun(Context ctx) {
        return new File(GatewayService.rootDir(ctx), "bun/magpie-bun");
    }

    private static File downloadDir(Context ctx) {
        return new File(GatewayService.rootDir(ctx), "bun");
    }

    /** 是否已有可用的 bun（内置版 / 内核缓存 / 壳侧下载）。 */
    static boolean hasBun(Context ctx) {
        if (GatewayService.nativeLib(ctx, "libmagpiebun.so") != null) {
            return true;
        }
        if (isBun(bun(ctx))) {
            return true;
        }
        // 内核自己管理的 bun 缓存（两个历史路径都认，避免重复下载 87 MB）
        File[] roots = {
                new File(GatewayService.dataDir(ctx), "cache/bun"),
                new File(GatewayService.homeDir(ctx), ".cache/magpie/runtimes/bun"),
        };
        for (File root : roots) {
            String cur = current(root);
            if (cur.length() > 0 && isBun(new File(root, cur + "/magpie-bun"))) {
                return true;
            }
        }
        return false;
    }

    private static String current(File bunRoot) {
        File st = new File(bunRoot, "state.json");
        if (!st.isFile()) {
            return "";
        }
        try {
            String s = new String(readAll(st), StandardCharsets.UTF_8);
            int i = s.indexOf("\"current\"");
            if (i < 0) {
                return "";
            }
            int q1 = s.indexOf('"', s.indexOf(':', i));
            if (q1 < 0) {
                return "";
            }
            int q2 = s.indexOf('"', q1 + 1);
            return q2 > q1 ? s.substring(q1 + 1, q2) : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean isBun(File f) {
        return f != null && f.isFile() && f.length() > 1_000_000
                && GatewayService.looksLikeElf(f);
    }

    /**
     * 静默跟随远程最新版：后台比对当前 bun 版本与远程 latest，
     * 不同则下载新版写入内核缓存并更新 state.json；无论成功与否都回调 {@code onReady}。
     * 内置 bun 变体（libmagpiebun.so）由 APK 决定，不在此处处理。
     */
    static void ensureAsync(Context ctx, Runnable onReady) {
        checkedThisProcess = true;
        if (GatewayService.nativeLib(ctx, "libmagpiebun.so") != null) {
            if (onReady != null) onReady.run();
            return;
        }
        synchronized (BunInstaller.class) {
            if (running) {
                return;
            }
            running = true;
        }
        new Thread(() -> {
            try {
                String ver = installOrUpgrade(ctx);
                notify(ctx, "Bun 运行时已就绪", "Bun " + ver + " 正在启动 magpie…", -1);
            } catch (Exception e) {
                Log.e(TAG, "bun 自动安装失败", e);
                notify(ctx, "Bun 运行时安装失败",
                        e.getMessage() + "（可检查网络后重启 App 重试）", -1);
            } finally {
                running = false;
                setStage("", "", -1);
                if (onReady != null) onReady.run();
            }
        }, "magpie-bun-install").start();
    }

    /**
     * 已有 bun 时的后台静默核对：不阻塞网关启动，发现新版才下载；
     * 装好后若磁盘版本变了，重启网关让内核用上新 bun。
     */
    static void checkUpdateAsync(Context ctx) {
        if (checkedThisProcess) {
            return;
        }
        checkedThisProcess = true;
        if (GatewayService.nativeLib(ctx, "libmagpiebun.so") != null) {
            return;
        }
        synchronized (BunInstaller.class) {
            if (running) {
                return;
            }
            running = true;
        }
        new Thread(() -> {
            boolean changed = false;
            String ver = "";
            try {
                ver = installOrUpgrade(ctx);
                changed = lastChanged;
            } catch (Exception e) {
                Log.w(TAG, "bun 后台核对失败（不影响本次启动）: " + e.getMessage());
            } finally {
                running = false;
                setStage("", "", -1);
            }
            if (changed) {
                notify(ctx, "Bun 运行时已更新", "Bun " + ver + " 已就绪，正在重启网关生效…", -1);
                NativeHome.onGatewayRestarting();
                GatewayService.restart(ctx);
            }
        }, "magpie-bun-update").start();
    }

    private static String installOrUpgrade(Context ctx) throws IOException {
        lastChanged = false;
        setStage("正在核对 Bun 最新版…", "", -1);
        Release rel = resolveRelease(ctx);
        File root = cacheRoot(ctx);
        String cur = current(root);
        File curFile = new File(root, cur + "/magpie-bun");
        boolean upToDate = rel.version.equals(cur) && isBun(curFile);
        if (upToDate) {
            // 早期平铺副本会盖过缓存版本，清掉以免继续用旧 bun
            File legacy = legacyBun(ctx);
            if (legacy.isFile() && legacy.delete()) {
                Log.i(TAG, "已移除早期平铺 bun 副本 " + legacy);
                lastChanged = true;
            }
            return cur;
        }
        Log.i(TAG, "Bun 静默升级：" + (cur.isEmpty() ? "未安装" : cur) + " → " + rel.version);
        setStage("正在准备下载 Bun " + rel.version + "…", "", -1);
        File dir = downloadDir(ctx);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("无法创建目录 " + dir);
        }
        android.os.StatFs fs = new android.os.StatFs(dir.getAbsolutePath());
        if (fs.getAvailableBytes() < 200L * 1024 * 1024) {
            throw new IOException("存储空间不足：自动安装 Bun 需要约 200 MB 可用空间");
        }
        File part = new File(dir, ASSET + ".part");
        IOException last = null;
        boolean ok = false;
        for (String prefix : PREFIXES) {
            String url = prefix + "https://github.com/oven-sh/bun/releases/download/bun-v"
                    + rel.version + "/" + ASSET;
            try {
                setStage("正在下载 Bun " + rel.version + "…",
                        prefix.isEmpty() ? "官方源" : "镜像加速", 0);
                notify(ctx, "首次安装：正在下载 Bun 运行时",
                        "Bun " + rel.version + "，约 49 MB（" + (prefix.isEmpty() ? "官方源" : "镜像") + "）", 0);
                download(url, part, ctx);
                String sum = Updater.sha256(part);
                if (!rel.sha256.equalsIgnoreCase(sum)) {
                    part.delete();
                    throw new IOException("Bun 包 SHA-256 校验不一致，已删除重下");
                }
                ok = true;
                break;
            } catch (IOException e) {
                Log.w(TAG, "bun 下载失败（" + url + "）: " + e.getMessage());
                last = e;
            }
        }
        if (!ok) {
            throw last != null ? last : new IOException("所有 bun 下载源均失败");
        }

        File tmp = new File(dir, "magpie-bun.new");
        try (ZipInputStream zin = new ZipInputStream(new FileInputStream(part))) {
            ZipEntry e;
            boolean found = false;
            while ((e = zin.getNextEntry()) != null) {
                if (ENTRY.equals(e.getName())) {
                    try (FileOutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = zin.read(buf)) > 0) {
                            out.write(buf, 0, n);
                        }
                        out.flush();
                    }
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw new IOException("Bun 压缩包里没有 " + ENTRY);
            }
        }
        if (!isBun(tmp)) {
            tmp.delete();
            throw new IOException("解出的 Bun 不是有效的 arm64 可执行文件");
        }
        setStage("正在解压安装 Bun " + rel.version + "…", "", -1);
        Updater.chmod0755(tmp);
        File verDir = new File(root, rel.version);
        if (!verDir.isDirectory() && !verDir.mkdirs()) {
            throw new IOException("无法创建 bun 缓存目录 " + verDir);
        }
        File dest = new File(verDir, "magpie-bun");
        if (!tmp.renameTo(dest)) {
            Updater.copy(tmp, dest);
            tmp.delete();
            Updater.chmod0755(dest);
        }
        File st = new File(root, "state.json");
        try (FileOutputStream out = new FileOutputStream(st)) {
            out.write(("{\"current\":\"" + rel.version + "\"}")
                    .getBytes(StandardCharsets.UTF_8));
        }
        File legacy = legacyBun(ctx);
        if (legacy.isFile() && legacy.delete()) {
            Log.i(TAG, "已移除早期平铺 bun 副本 " + legacy);
        }
        part.delete();
        lastChanged = true;
        notify(ctx, "Bun 运行时已就绪", "Bun " + rel.version + " 安装完成", 100);
        return rel.version;
    }

    /** 远程 latest 版本 + 对应 SHASUMS256.txt 里的校验值；拿不到就回退兜底版本。 */
    private static final class Release {
        final String version;
        final String sha256;

        Release(String version, String sha256) {
            this.version = version;
            this.sha256 = sha256;
        }
    }

    private static Release resolveRelease(Context ctx) {
        android.content.SharedPreferences sp =
                ctx.getSharedPreferences("bun-latest", Context.MODE_PRIVATE);
        String cachedV = sp.getString("version", "");
        String cachedS = sp.getString("sha256", "");
        long now = System.currentTimeMillis();
        if (now - sp.getLong("checkedAt", 0L) < 24L * 3600_000L
                && cachedV.length() > 0 && cachedS.length() == 64) {
            return new Release(cachedV, cachedS);
        }
        // GitHub API 常被限流（403 rate limit），优先用无速率限制的 releases/latest
        // 重定向 Location 和 releases.atom 拿版本号，和内核走同一条路。
        String[] redirects = {
                "https://github.com/oven-sh/bun/releases/latest",
                "https://ghfast.top/https://github.com/oven-sh/bun/releases/latest",
                "https://gh-proxy.com/https://github.com/oven-sh/bun/releases/latest",
        };
        Pattern tag = Pattern.compile("bun-v([0-9]+\\.[0-9]+\\.[0-9]+)");
        for (String u : redirects) {
            try {
                String loc = locationOf(u);
                if (loc != null) {
                    Matcher m = tag.matcher(loc);
                    if (m.find()) {
                        Release r = releaseFor(m.group(1));
                        if (r != null) {
                            saveLatest(sp, r, now);
                            return r;
                        }
                    }
                }
            } catch (IOException e) {
                Log.w(TAG, "解析 Bun 重定向失败（" + u + "）: " + e.getMessage());
            }
        }
        String[] feeds = {
                "https://github.com/oven-sh/bun/releases.atom",
                "https://ghfast.top/https://github.com/oven-sh/bun/releases.atom",
        };
        for (String u : feeds) {
            try {
                String xml = new String(readUrl(u), StandardCharsets.UTF_8);
                Matcher m = tag.matcher(xml);
                if (!m.find()) {
                    continue;
                }
                Release r = releaseFor(m.group(1));
                if (r != null) {
                    saveLatest(sp, r, now);
                    return r;
                }
            } catch (IOException e) {
                Log.w(TAG, "解析 Bun Atom 失败（" + u + "）: " + e.getMessage());
            }
        }
        if (cachedV.length() > 0 && cachedS.length() == 64) {
            Log.w(TAG, "网络不可达，沿用最近一次远程最新版 " + cachedV);
            return new Release(cachedV, cachedS);
        }
        Log.w(TAG, "使用兜底 Bun 版本 " + VERSION);
        return new Release(VERSION, SHA256);
    }

    private static void saveLatest(android.content.SharedPreferences sp, Release r, long now) {
        sp.edit().putString("version", r.version)
                .putString("sha256", r.sha256)
                .putLong("checkedAt", now).apply();
    }

    /** 从该版本官方 SHASUMS256.txt 取 Android arm64 包的校验值。 */
    private static Release releaseFor(String ver) {
        String base = "https://github.com/oven-sh/bun/releases/download/bun-v"
                + ver + "/";
        String[] urls = {base + "SHASUMS256.txt",
                "https://gh-proxy.com/" + base + "SHASUMS256.txt"};
        for (String u : urls) {
            try {
                String sums = new String(readUrl(u), StandardCharsets.UTF_8);
                for (String line : sums.split("\n")) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length >= 2 && ASSET.equals(parts[1])
                            && parts[0].matches("(?i)[0-9a-f]{64}")) {
                        Log.i(TAG, "跟随 Bun 远程最新版：" + ver);
                        return new Release(ver, parts[0]);
                    }
                }
            } catch (IOException e) {
                Log.w(TAG, "取 Bun 校验值失败（" + u + "）: " + e.getMessage());
            }
        }
        return null;
    }

    /** 只取 302 的 Location，不跟随跳转（避免 API 限流）。 */
    private static String locationOf(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12_000);
        c.setReadTimeout(15_000);
        c.setInstanceFollowRedirects(false);
        try {
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                return c.getHeaderField("Location");
            }
            if (code == 200) {
                return null;
            }
            throw new IOException("HTTP " + code);
        } finally {
            c.disconnect();
        }
    }

    private static byte[] readUrl(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12_000);
        c.setReadTimeout(15_000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = c.getInputStream();
                 java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    /** GET 到 part，支持断点续传，边下边更新通知进度。 */
    private static void download(String url, File part, Context ctx) throws IOException {
        long have = part.exists() ? part.length() : 0;
        if (have > 0 && have >= 60_000_000) {
            part.delete();
            have = 0;
        }
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20_000);
        c.setReadTimeout(45_000);
        c.setInstanceFollowRedirects(true);
        if (have > 0) {
            c.setRequestProperty("Range", "bytes=" + have + "-");
        }
        int code;
        try {
            code = c.getResponseCode();
        } catch (IOException e) {
            c.disconnect();
            throw new IOException("连不上 bun 下载地址：" + e.getMessage());
        }
        if (code == 416) {
            c.disconnect();
            part.delete();
            download(url, part, ctx);
            return;
        }
        if (code != 200 && code != 206) {
            c.disconnect();
            throw new IOException("下载失败：HTTP " + code);
        }
        boolean resuming = code == 206 && have > 0;
        if (!resuming) {
            have = 0;
            part.delete();
        }
        long total = have + c.getContentLength();
        if (total <= 0) {
            total = 48_952_305L;
        }
        long done = have;
        long lastNotify = -1;
        try (InputStream in = c.getInputStream();
             FileOutputStream out = new FileOutputStream(part, resuming)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                if (done - lastNotify >= 2_000_000) {
                    lastNotify = done;
                    int pct = (int) Math.min(99, done * 100 / total);
                    String bytes = String.format(Locale.ROOT, "%s / %s", mb(done), mb(total));
                    setStage(stage, bytes, pct);
                    notify(ctx, "首次安装：正在下载 Bun 运行时",
                            bytes, pct);
                }
            }
            out.flush();
        } finally {
            c.disconnect();
        }
        if (part.length() < 1_000_000) {
            throw new IOException("下载内容过小：" + part.length() + " 字节");
        }
    }

    private static void notify(Context ctx, String title, String body, int pct) {
        NotificationManager nm =
                (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && nm.getNotificationChannel(GatewayService.CHANNEL_ID) == null) {
            nm.createNotificationChannel(new android.app.NotificationChannel(
                    GatewayService.CHANNEL_ID, "Magpie 网关",
                    NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(ctx, GatewayService.CHANNEL_ID);
        } else {
            b = new Notification.Builder(ctx);
        }
        b.setContentTitle(title).setContentText(body)
                .setSmallIcon(R.drawable.ic_notif_magpie)
                .setOngoing(pct >= 0)
                .setWhen(System.currentTimeMillis());
        if (pct >= 0) {
            b.setProgress(100, pct, false);
        }
        nm.notify(NOTIF_ID, b.getNotification());
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String mb(long n) {
        return String.format(Locale.ROOT, "%.1f MB", n / (1024.0 * 1024.0));
    }
}
