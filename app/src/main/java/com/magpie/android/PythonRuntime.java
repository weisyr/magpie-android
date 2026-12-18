package com.magpie.android;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Python 运行时：让 magpie 的插件能在 Bun 里 {@code spawn("python3")} 起来子进程。
 *
 * <p>为什么需要它：有的 provider 插件把 HTTP 传输交给 python 子进程——典型是
 * magpie-duckai：duck.ai 的 chat 端点校验 TLS/H2 指纹，Node/Bun 的 fetch 一律
 * 被判 418/断流，只有 curl_cffi 的 Chrome 指纹能过。插件按
 * {@code python3 → python → py -3} 探测解释器，用的是 <b>magpie 进程的 PATH</b>；
 * 壳子拉起 magpie 时只把 {@code files/magpie} 和 Android 的 {@code /system/bin}
 * 放进 PATH，里面没有 python，插件就报「找不到可用的 python 解释器」。
 *
 * <p>Android 10+ 的 W^X 限制：App 私有目录里的文件<b>不能 exec</b>，只有
 * {@code nativeLibraryDir} 可以。所以解释器本体必须走 nativeLibraryDir
 * （{@code lib/arm64-v8a/libmagpiepython.so}，构建时 {@code BUNDLE_PYTHON=1}），
 * 而标准库可以留在 {@code files/magpie/python}（只读不 exec），
 * 用 {@code PYTHONHOME} 指过去。
 *
 * <p>找到解释器后：把它的目录前置进 magpie 的 {@code PATH}，并设
 * {@code MAGPIE_PYTHON}（绝对路径，插件可跳过探测）。
 */
final class PythonRuntime {

    private static final String TAG = "MagpiePython";

    /** 内置解释器在 nativeLibraryDir 里的名字。APK 里是 lib/arm64-v8a/libmagpiepython.so。 */
    private static final String NATIVE_LIB = "libmagpiepython.so";

    /** 运行时目录（标准库 / 用户自备解释器）：files/magpie/python。 */
    static final String DIR_NAME = "python";

    /** assets 里可选的预打包标准库。 */
    private static final String ASSET_TAR = "python/python-arm64.tar.gz";

    private PythonRuntime() {
    }

    static File runtimeDir(Context ctx) {
        return new File(GatewayService.rootDir(ctx), DIR_NAME);
    }

    /**
     * 找可用的 python 解释器，按优先级：
     * <ol>
     *   <li>{@code nativeLibraryDir/libmagpiepython.so}（内置变体，Android 10+ 唯一可 exec 的位置）</li>
     *   <li>{@code files/magpie/python/bin/python3}（解包目录，或用户自备；老系统可 exec）</li>
     *   <li>系统 PATH / {@code /system/bin} 里已有的 python3（Termux、ROM 自带）</li>
     * </ol>
     *
     * @return 解释器；都没有时 {@code null}
     */
    static File find(Context ctx) {
        File lib = GatewayService.nativeLib(ctx, NATIVE_LIB);
        if (lib != null) {
            return lib;
        }
        File dir = runtimeDir(ctx);
        for (String rel : new String[]{"bin/python3", "python3", "bin/python"}) {
            File f = new File(dir, rel);
            if (isExecutableElf(f)) {
                return f;
            }
        }
        for (String d : searchDirs()) {
            for (String name : new String[]{"python3", "python"}) {
                File f = new File(d, name);
                if (isExecutableElf(f)) {
                    return f;
                }
            }
        }
        return null;
    }

    private static List<String> searchDirs() {
        List<String> dirs = new ArrayList<>();
        String path = System.getenv("PATH");
        if (path != null) {
            for (String p : path.split(":")) {
                if (p.length() > 0) {
                    dirs.add(p);
                }
            }
        }
        dirs.add("/system/bin");
        dirs.add("/system/xbin");
        dirs.add("/vendor/bin");
        dirs.add("/data/local/bin");
        return dirs;
    }

    /**
     * 确保 python 就绪：找不到就尝试从 assets 解出标准库（解释器本体必须在
     * nativeLibraryDir，assets 解不出可 exec 的二进制）。
     *
     * <p>失败不抛异常——少一个 python 只影响依赖它的插件，不该把 magpie 启动堵死。
     *
     * @return 可用的解释器，或 {@code null}
     */
    static File ensure(Context ctx) {
        bind(ctx);
        try {
            extractStdlibIfNeeded(ctx);
        } catch (Throwable t) {
            Log.w(TAG, "解包 python 标准库失败", t);
            GatewayService.appendLog("python 标准库解包失败（不影响 magpie）：" + t);
        }
        return find(ctx);
    }

    /** 从 assets/python/python-arm64.tar.xz 解到 files/magpie/python（幂等，只解一次）。 */
    private static void extractStdlibIfNeeded(Context ctx) throws IOException {
        File dir = runtimeDir(ctx);
        File stamp = new File(dir, ".extracted");
        if (stamp.isFile()) {
            return;
        }
        InputStream in;
        try {
            in = ctx.getAssets().open(ASSET_TAR);
        } catch (IOException e) {
            return; // 没内置标准库，正常（壳子包 / 纯系统 python）
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("无法创建 " + dir);
        }
        GatewayService.appendLog("解包 python 标准库 → " + dir);
        File tar = new File(GatewayService.rootDir(ctx), "python-arm64.tar.gz");
        try (InputStream src = in; OutputStream dst = new FileOutputStream(tar)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = src.read(buf)) != -1) {
                dst.write(buf, 0, n);
            }
        }
        boolean ok = runTar(dir, tar);
        //noinspection ResultOfMethodCallIgnored
        tar.delete();
        if (ok) {
            try {
                GatewayService.writeFile(stamp, "ok\n");
            } catch (Throwable ignored) {
            }
        } else {
            GatewayService.appendLog("python 标准库解包未成功（依赖 python 的插件会不可用）");
        }
    }

    private static boolean runTar(File dir, File tar) {
        try {
            ProcessBuilder pb = new ProcessBuilder("tar", "-xzf", tar.getAbsolutePath(), "-C", dir.getAbsolutePath());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[4096];
                while (in.read(buf) != -1) {
                    // 丢弃
                }
            }
            return p.waitFor(120, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            Log.w(TAG, "tar 解包失败", e);
            return false;
        }
    }

    /**
     * 把 python 暴露给 magpie 的子进程：{@code PATH} 前置解释器目录、设
     * {@code MAGPIE_PYTHON}；解释器在 nativeLibraryDir 时再按需补
     * {@code PYTHONHOME}/{@code PYTHONPATH} 指向 files 里的标准库。
     *
     * @param env    magpie 进程环境（{@code ProcessBuilder.environment()}）
     * @param python 解释器
     */
    static void exposeTo(Map<String, String> env, File python) {
        if (python == null) {
            return;
        }
        File pathDir = null;
        if (python.getName().equals(NATIVE_LIB)) {
            // 解释器在 nativeLibraryDir，文件名叫 libmagpiepython.so；
            // 插件要的是 PATH 里的 python3。建一个 shim 目录放符号链接：
            // exec 跟随链接到 nativeLibraryDir，那里是 Android 10+ 唯一允许执行的目录。
            File shim = shimDir();
            if (shim != null) {
                File link = new File(shim, "python3");
                ensureSymlink(python, link);
                File link2 = new File(shim, "python");
                ensureSymlink(python, link2);
                pathDir = shim;
            }
            if (pathDir == null) {
                pathDir = python.getParentFile();
            }
        } else {
            pathDir = python.getParentFile();
        }
        if (pathDir != null) {
            String base = env.get("PATH");
            String mine = pathDir.getAbsolutePath();
            // 前置：插件按 PATH 顺序探测，python3 要第一个命中
            env.put("PATH", base == null || base.length() == 0 ? mine : mine + ":" + base);
        }
        env.put("MAGPIE_PYTHON", python.getAbsolutePath());
        applyPythonHome(env, python);
    }

    /** 放 python3/python 链接的目录：files/magpie/pybin。 */
    private static File shimDir() {
        Context ctx = _ctxHolder;
        if (ctx == null) {
            return null;
        }
        File dir = new File(GatewayService.rootDir(ctx), "pybin");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            return null;
        }
        return dir;
    }

    /** 让 link 指向 target（已正确则跳过）；失败只记日志。 */
    private static void ensureSymlink(File target, File link) {
        try {
            if (link.exists()) {
                return;
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                java.nio.file.Files.createSymbolicLink(
                        link.toPath(), target.toPath());
            } else {
                // API 24/25：没有 Files.createSymbolicLink，用 ln -s
                new ProcessBuilder("ln", "-s", target.getAbsolutePath(), link.getAbsolutePath())
                        .inheritIO().start().waitFor();
            }
        } catch (Throwable t) {
            Log.w(TAG, "建 python3 链接失败（" + target + "）", t);
            GatewayService.appendLog("建 python3 链接失败：" + t);
        }
    }

    /**
     * 标准库路径：内置解释器（.so）自己不带 stdlib，要指到 files/magpie/python。
     * 解包目录里的解释器同理（它的 stdlib 就在上两级）。
     */
    private static void applyPythonHome(Map<String, String> env, File python) {
        File home = null;
        if (python.getName().equals(NATIVE_LIB)) {
            home = runtimeDir(_ctxHolder);
        } else {
            File bin = python.getParentFile();
            File root = bin != null ? bin.getParentFile() : null;
            if (root != null && new File(root, "lib").isDirectory()) {
                home = root;
            }
        }
        if (home != null && home.isDirectory()) {
            env.put("PYTHONHOME", home.getAbsolutePath());
            File libDir = new File(home, "lib");
            if (libDir.isDirectory()) {
                // 解释器本体的 RPATH 写死在 nativeLibraryDir 里，靠不住：
                // libpython3.x.so 和各依赖库都在标准库目录的 lib/ 下，用
                // LD_LIBRARY_PATH 指过去（子进程继承 magpie 的环境）。
                String old = env.get("LD_LIBRARY_PATH");
                String mine = libDir.getAbsolutePath();
                env.put("LD_LIBRARY_PATH",
                        old == null || old.length() == 0 ? mine : mine + ":" + old);
            }
            File sp = findSitePackages(libDir);
            if (sp != null && !env.containsKey("PYTHONPATH")) {
                // 只补 site-packages；标准库由 PYTHONHOME 负责，别覆盖掉
                env.put("PYTHONPATH", sp.getAbsolutePath());
            }
        }
    }

    /** 少数情况下需要按 Context 重算标准库位置（{@link #exposeTo(Map, File)} 无 ctx 时用）。 */
    private static Context _ctxHolder;

    /** 由 {@link #ensure(Context)} 记住 ctx，供 {@link #exposeTo(Map, File)} 定位标准库。 */
    static void bind(Context ctx) {
        _ctxHolder = ctx.getApplicationContext();
    }

    private static File findSitePackages(File lib) {
        File[] children = lib.listFiles();
        if (children == null) {
            return null;
        }
        for (File c : children) {
            if (c.isDirectory() && c.getName().startsWith("python3")) {
                File sp = new File(c, "site-packages");
                if (sp.isDirectory()) {
                    return sp;
                }
            }
        }
        return null;
    }

    /**
     * 确保 {@code curl_cffi} 可导入（duckai 类插件的传输依赖）。
     * 内置包应已带；缺了才尝试 pip 补装，失败只打日志。
     */
    static void ensureCurlCffi(File python) {
        if (python == null) {
            return;
        }
        if (canImport(python, "curl_cffi")) {
            GatewayService.appendLog("curl_cffi 已就绪（" + python + "）");
            return;
        }
        GatewayService.appendLog("缺 curl_cffi，尝试 pip 补装：" + python);
        try {
            runPython(python, 120, "-m", "pip", "install", "-q", "--disable-pip-version-check", "curl_cffi");
            if (canImport(python, "curl_cffi")) {
                GatewayService.appendLog("curl_cffi 补装成功");
            } else {
                GatewayService.appendLog("curl_cffi 补装未成功（该 provider 会提示传输不可用，其它不受影响）");
            }
        } catch (Throwable t) {
            GatewayService.appendLog("curl_cffi 补装失败（不影响其它功能）：" + t);
        }
    }

    private static boolean canImport(File python, String module) {
        try {
            int code = runPython(python, 30, "-c", "import " + module);
            return code == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 跑一次 python，带上 PYTHONHOME/PYTHONPATH，返回退出码（超时 -1）。 */
    private static int runPython(File python, int seconds, String... args) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(python.getAbsolutePath());
        for (String a : args) {
            cmd.add(a);
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        applyPythonHome(env, python);
        Process p = pb.start();
        try (InputStream in = p.getInputStream()) {
            byte[] buf = new byte[4096];
            while (in.read(buf) != -1) {
                // 丢弃
            }
        }
        try {
            if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
                p.destroy();
                return -1;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroy();
            return -1;
        }
        return p.exitValue();
    }

    private static boolean isExecutableElf(File f) {
        return f != null && f.isFile() && f.length() >= 4 && GatewayService.looksLikeElf(f);
    }
}
