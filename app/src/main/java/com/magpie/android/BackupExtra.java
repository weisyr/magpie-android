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
 * <p>做法：内核备份文件是加密的不透明字节，壳不能改它内部；所以在**同一个文件末尾**
 * 追加一段壳侧数据，导入时按标记切掉、只把原始字节交给内核，互不干扰。
 *
 * <pre>
 * [内核备份原始字节][MARKER][4 字节长度(大端)][加密后的壳侧数据]
 * </pre>
 *
 * <p>壳侧数据自己再加密一次（PBKDF2-HMAC-SHA256 + AES-GCM，口令与内核那个相同），
 * 因为里面是 refresh token，不能明文躺在用户以为「已加密」的文件里。
 */
final class BackupExtra {

    /** 追加段标记。故意选一个不可能出现在 JSON/压缩流里的字符串。 */
    private static final byte[] MARKER =
            "<<MAGPIE-SHELL-EXTRA-V1>>".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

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
     * 从文件末尾找标记并切分。找不到就当普通备份（老版本导出的文件）处理。
     */
    static Split split(byte[] all) {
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

    /**
     * 把内核备份和壳侧数据拼成一个文件。
     *
     * @return 没有可附加的数据时返回 {@code kernel} 本身
     */
    static byte[] append(Context ctx, byte[] kernel, String pass) {
        byte[] payload = buildPayload(ctx, pass);
        if (payload == null) {
            return kernel;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(kernel.length + payload.length + 40);
        try {
            out.write(kernel);
            out.write(MARKER);
            int n = payload.length;
            out.write(new byte[]{(byte) (n >>> 24), (byte) (n >>> 16), (byte) (n >>> 8), (byte) n});
            out.write(payload);
        } catch (Exception e) {
            return kernel;
        }
        return out.toByteArray();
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
