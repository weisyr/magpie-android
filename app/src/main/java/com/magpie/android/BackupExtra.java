package com.magpie.android;

import android.content.Context;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 备份文件里「内核看不到的那部分」。
 *
 * <p>为什么需要它：magpie 的备份接口只打包 {@code $HOME/.config/magpie}；
 * 而插件登录态（WorkBuddy 等）在 {@code filesDir/magpie/data/plugin-auth.json}，
 * 位于 HOME 之外，内核备份里根本没有它。于是换手机导入后插件和别的账号都在，
 * 唯独插件登录没了。
 *
 * <p>做法：内核备份是一个 JSON 封套（{@code {"format":"magpie-backup",...}}），
 * 电脑端 {@code backup.Open} 用 {@code json.Unmarshal} 读整个文件：**末尾多一个字节
 * 都会解析失败**，再因为开头像备份而返回 ErrCorrupt（界面就是
 * "not a magpie backup"）。所以壳侧数据必须写成封套里的一个字段
 * {@code "magpieShell"}，放在顶层 {@code }} 之前；Go 的 json 解码忽略未知字段，
 * 电脑端照样导入，安卓端导出/导入由这里负责写入和取下。
 *
 * <pre>
 * {"format":"magpie-backup",...,"data":"...","magpieShell":{...壳侧密文...}}
 * </pre>
 *
 * <p>老版本（1.8.x 及更早）在文件末尾追加 {@code <<MAGPIE-SHELL-EXTRA-V1>>} 段，
 * 这正是电脑端报 "not a magpie backup" 的原因；{@code split} 仍能读这种老文件，
 * 也能读电脑端重新导出后丢掉的字段（那就没有壳侧数据）。
 *
 * <p>壳侧数据自己再加密一次（PBKDF2-HMAC-SHA256 + AES-GCM，口令与内核那个相同），
 * 因为里面是 refresh token，不能明文躺在用户以为「已加密」的文件里。
 */
final class BackupExtra {

    /** 老版本的追加段标记，只用于读旧文件。 */
    private static final byte[] MARKER =
            "<<MAGPIE-SHELL-EXTRA-V1>>".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    /** 封套里的壳侧字段名；内核解码忽略未知字段，电脑端能正常导入。 */
    private static final String SHELL_KEY = "magpieShell";
    private static final byte[] SHELL_KEY_BYTES =
            ("\"" + SHELL_KEY + "\":").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final java.nio.charset.Charset UTF8 = java.nio.charset.StandardCharsets.UTF_8;

    private static final int ITER = 200_000;
    private static final int SALT_LEN = 16;
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;

    /** 只收这些壳侧文件（相对 dataDir 的路径）。 */
    private static final String[] FILES = {"plugin-auth.json"};

    private BackupExtra() {
    }

    /** 切分结果：{@code kernel} 是原样交给内核的字节，{@code extra} 可能为 null。 */
    static final class Split {
        final byte[] kernel;
        final byte[] extra;

        Split(byte[] kernel, byte[] extra) {
            this.kernel = kernel;
            this.extra = extra;
        }
    }

    /**
     * 从备份里取下壳侧数据：先认新格式（封套里的 {@code magpieShell} 字段），
     * 再认老格式（文件末尾的追加段）。都没有就当普通备份原样交给内核。
     */
    static Split split(byte[] all) {
        Split embedded = splitEmbedded(all);
        if (embedded.extra != null) {
            return embedded;
        }
        return splitAppended(all);
    }

    /**
     * 新格式：解析封套 JSON，取走 {@code magpieShell}，其余字段重新序列化后
     * 交给内核（字段值原样，AAD 覆盖的就是这些值，所以解密不受影响）。
     */
    private static Split splitEmbedded(byte[] all) {
        if (all == null || all.length < 64) {
            return new Split(all, null);
        }
        if (indexOf(all, SHELL_KEY_BYTES) < 0) {
            return new Split(all, null);   // 便宜的先判，绝大多数是电脑端导出的纯备份
        }
        try {
            // 内核 Open 会先 TrimBOM（Windows 工具可能写 BOM），这里也跳过再解析
            int start = all.length >= 3 && all[0] == (byte) 0xEF && all[1] == (byte) 0xBB
                    && all[2] == (byte) 0xBF ? 3 : 0;
            JSONObject o = new JSONObject(new String(all, start, all.length - start, UTF8));
            JSONObject shell = o.optJSONObject(SHELL_KEY);
            if (shell == null) {
                return new Split(all, null);
            }
            o.remove(SHELL_KEY);
            return new Split(o.toString().getBytes(UTF8), shell.toString().getBytes(UTF8));
        } catch (Throwable t) {
            AppTrace.add("backup", "壳侧字段解析失败 " + t.getClass().getSimpleName());
            return new Split(all, null);
        }
    }

    /** 老格式：文件末尾 {@code [MARKER][4 字节长度][密文]}。 */
    private static Split splitAppended(byte[] all) {
        if (all == null || all.length < MARKER.length + 4) {
            return new Split(all, null);
        }
        // 从后往前找最后一个标记位置
        for (int p = all.length - MARKER.length - 4; p >= 0; p--) {
            boolean hit = true;
            for (int i = 0; i < MARKER.length; i++) {
                if (all[p + i] != MARKER[i]) {
                    hit = false;
                    break;
                }
            }
            if (!hit) {
                continue;
            }
            int lp = p + MARKER.length;
            int len = ((all[lp] & 0xff) << 24) | ((all[lp + 1] & 0xff) << 16)
                    | ((all[lp + 2] & 0xff) << 8) | (all[lp + 3] & 0xff);
            if (len <= 0 || lp + 4 + len != all.length) {
                continue;   // 不是我们写的那一段，继续往前找
            }
            byte[] kernel = new byte[p];
            System.arraycopy(all, 0, kernel, 0, p);
            byte[] extra = new byte[len];
            System.arraycopy(all, lp + 4, extra, 0, len);
            return new Split(kernel, extra);
        }
        return new Split(all, null);
    }

    /** 在字节流里找一段 ASCII 序列，找不到返回 -1。 */
    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /**
     * 把壳侧数据写进内核备份封套的顶层字段。
     *
     * @return 没有可附加的数据时返回 {@code kernel} 本身
     */
    static byte[] append(Context ctx, byte[] kernel, String pass) {
        byte[] payload = buildPayload(ctx, pass);
        if (payload == null || kernel == null || kernel.length == 0) {
            return kernel;
        }
        // 封套以 } 结尾（MarshalIndent 不追加换行，但缩进式写法也可能带空白）；
        // 不是 JSON 对象就宁可不写，也不破坏内核文件。
        int close = kernel.length - 1;
        while (close >= 0 && isSpace(kernel[close])) {
            close--;
        }
        if (close < 0 || kernel[close] != '}') {
            AppTrace.add("backup", "内核备份不是 JSON 封套，壳侧数据未写入");
            return kernel;
        }
        int last = close - 1;
        while (last >= 0 && isSpace(kernel[last])) {
            last--;
        }
        boolean empty = last >= 0 && kernel[last] == '{';
        ByteArrayOutputStream out =
                new ByteArrayOutputStream(kernel.length + payload.length + 32);
        try {
            out.write(kernel, 0, close);
            if (!empty) {
                out.write(',');
            }
            out.write(SHELL_KEY_BYTES);
            out.write(payload);
            out.write(kernel, close, kernel.length - close);
        } catch (Exception e) {
            return kernel;
        }
        return out.toByteArray();
    }

    private static boolean isSpace(byte b) {
        return b == ' ' || b == '\t' || b == '\n' || b == '\r';
    }

    /** 收集壳侧文件并加密；没有可导出文件时返回 null。 */
    private static byte[] buildPayload(Context ctx, String pass) {
        try {
            JSONObject files = new JSONObject();
            boolean any = false;
            for (String name : FILES) {
                File f = new File(GatewayService.dataDir(ctx), name);
                if (!f.isFile() || f.length() == 0) {
                    continue;
                }
                byte[] b = readAll(f);
                files.put(name, Base64.encodeToString(b, Base64.NO_WRAP));
                any = true;
            }
            if (!any) {
                return null;
            }
            JSONObject inner = new JSONObject();
            inner.put("v", 1);
            inner.put("files", files);

            byte[] salt = new byte[SALT_LEN];
            byte[] iv = new byte[IV_LEN];
            SecureRandom rnd = new SecureRandom();
            rnd.nextBytes(salt);
            rnd.nextBytes(iv);
            byte[] ct = aes(Cipher.ENCRYPT_MODE, pass, salt, iv,
                    inner.toString().getBytes("UTF-8"));

            JSONObject out = new JSONObject();
            out.put("v", 1);
            out.put("kdf", "pbkdf2-sha256");
            out.put("iter", ITER);
            out.put("salt", Base64.encodeToString(salt, Base64.NO_WRAP));
            out.put("iv", Base64.encodeToString(iv, Base64.NO_WRAP));
            out.put("ct", Base64.encodeToString(ct, Base64.NO_WRAP));
            return out.toString().getBytes("UTF-8");
        } catch (Throwable t) {
            AppTrace.add("backup", "壳侧数据打包失败 " + t.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 恢复壳侧数据。
     *
     * @return 恢复结果的一句话说明；{@code extra} 为空返回 null
     */
    static String restore(Context ctx, byte[] extra, String pass) {
        if (extra == null || extra.length == 0) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(new String(extra, "UTF-8"));
            byte[] salt = Base64.decode(o.getString("salt"), Base64.NO_WRAP);
            byte[] iv = Base64.decode(o.getString("iv"), Base64.NO_WRAP);
            byte[] ct = Base64.decode(o.getString("ct"), Base64.NO_WRAP);
            byte[] plain = aes(Cipher.DECRYPT_MODE, pass, salt, iv, ct);
            JSONObject inner = new JSONObject(new String(plain, "UTF-8"));
            JSONObject files = inner.optJSONObject("files");
            if (files == null) {
                return null;
            }
            int n = 0;
            java.util.Iterator<String> it = files.keys();
            while (it.hasNext()) {
                String name = it.next();
                if (!isSafeName(name)) {
                    continue;
                }
                byte[] b = Base64.decode(files.getString(name), Base64.NO_WRAP);
                File dst = new File(GatewayService.dataDir(ctx), name);
                File dir = dst.getParentFile();
                if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                    continue;
                }
                // 旧文件先留一份 .bak，恢复错了还能找回来
                if (dst.isFile()) {
                    File bak = new File(dst.getPath() + ".bak");
                    try {
                        copy(dst, bak);
                    } catch (Throwable ignored) {
                    }
                }
                File tmp = new File(dst.getPath() + ".tmp-restore");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(b);
                    out.getFD().sync();
                }
                dst.delete();
                if (!tmp.renameTo(dst)) {
                    tmp.delete();
                    continue;
                }
                n++;
            }
            return n > 0 ? "已恢复 " + n + " 份插件登录凭据" : null;
        } catch (javax.crypto.AEADBadTagException e) {
            return "插件登录凭据没能恢复（口令和导出时不一致）";
        } catch (Throwable t) {
            AppTrace.add("backup", "壳侧数据恢复失败 " + t.getClass().getSimpleName());
            return "插件登录凭据没能恢复（" + t.getClass().getSimpleName() + "）";
        }
    }

    /** 只允许 dataDir 下的扁平文件名，防路径穿越。 */
    private static boolean isSafeName(String name) {
        return name != null && !name.isEmpty()
                && !name.contains("/") && !name.contains("\\") && !name.contains("..");
    }

    private static byte[] aes(int mode, String pass, byte[] salt, byte[] iv, byte[] in)
            throws Exception {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        SecretKeySpec key = new SecretKeySpec(
                f.generateSecret(new PBEKeySpec(pass.toCharArray(), salt, ITER, 256)).getEncoded(),
                "AES");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
        return c.doFinal(in);
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static void copy(File from, File to) throws Exception {
        try (FileInputStream in = new FileInputStream(from);
             FileOutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }
}
