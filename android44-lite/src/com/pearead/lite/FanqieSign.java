package com.pearead.lite;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 番茄 App 渠道签名引擎（纯 Java 复刻 pearead Rust core / FQWeb appchannel.py）。
 *
 * 提供两条链路：
 *  1) xGorgon 签名 —— 搜索/详情/目录/榜单等元数据接口（reading.snssdk.com）。
 *  2) x-argus + x-ladon + DH 密钥交换 —— 正文接口（novel.snssdk.com），
 *     锁章也返回整章明文。
 *
 * 只依赖 Java 标准库（JCE 的 AES / BigInteger / MessageDigest），Android 4.4(API19) 兼容。
 * 无 android.util.Base64（API26 才有），自带 Base64 实现。
 */
final class FanqieSign {

    // ------------------------------------------------------------------
    // Base64（自带，API19 兼容）
    // ------------------------------------------------------------------
    private static final char[] B64C =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final byte[] B64D = new byte[128];
    static {
        for (int i = 0; i < 128; i++) B64D[i] = -1;
        for (int i = 0; i < B64C.length; i++) B64D[B64C[i]] = (byte) i;
    }

    static String b64(byte[] data) {
        StringBuilder sb = new StringBuilder((data.length + 2) / 3 * 4);
        int i = 0;
        while (i + 3 <= data.length) {
            int v = ((data[i] & 0xff) << 16) | ((data[i + 1] & 0xff) << 8) | (data[i + 2] & 0xff);
            sb.append(B64C[(v >> 18) & 63]).append(B64C[(v >> 12) & 63])
              .append(B64C[(v >> 6) & 63]).append(B64C[v & 63]);
            i += 3;
        }
        int rem = data.length - i;
        if (rem == 1) {
            int v = (data[i] & 0xff) << 16;
            sb.append(B64C[(v >> 18) & 63]).append(B64C[(v >> 12) & 63]).append("==");
        } else if (rem == 2) {
            int v = ((data[i] & 0xff) << 16) | ((data[i + 1] & 0xff) << 8);
            sb.append(B64C[(v >> 18) & 63]).append(B64C[(v >> 12) & 63])
              .append(B64C[(v >> 6) & 63]).append('=');
        }
        return sb.toString();
    }

    static byte[] b64d(String s) {
        if (s == null) return new byte[0];
        byte[] out = new byte[s.length() * 3 / 4 + 2];
        int n = 0, acc = 0, bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=') break;
            if (c >= 128 || B64D[c] < 0) continue;
            acc = (acc << 6) | B64D[c];
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out[n++] = (byte) ((acc >> bits) & 0xff);
            }
        }
        byte[] r = new byte[n];
        System.arraycopy(out, 0, r, 0, n);
        return r;
    }

    // ------------------------------------------------------------------
    // 通用工具
    // ------------------------------------------------------------------
    static byte[] hexBytes(String hex) {
        int n = hex.length() / 2;
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    private static byte[] md5(byte[] d) {
        try { return MessageDigest.getInstance("MD5").digest(d); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static String md5Hex(byte[] d) { return hex(md5(d)); }

    /** AES-CBC，不做任何自动填充（与 pycryptodome 一致，填充由调用方手动处理）。 */
    private static byte[] aesCbc(byte[] data, byte[] key, byte[] iv, boolean encrypt) {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
            c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static byte[] concat(byte[]... arrs) {
        int n = 0;
        for (byte[] a : arrs) n += a.length;
        byte[] r = new byte[n];
        int p = 0;
        for (byte[] a : arrs) { System.arraycopy(a, 0, r, p, a.length); p += a.length; }
        return r;
    }

    // ------------------------------------------------------------------
    // SM3（国密摘要，x-argus body hash 用）
    // ------------------------------------------------------------------
    private static final int[] SM3_IV = {
            0x7380166f, 0x4914b2b9, 0x172442d7, 0xda8a0600,
            0xa96f30bc, 0x163138aa, 0xe38dee4d, 0xb0fb0e4e
    };

    private static int rotl(int x, int n) { return Integer.rotateLeft(x, n); }
    private static int sm3P0(int x) { return x ^ rotl(x, 9) ^ rotl(x, 17); }
    private static int sm3P1(int x) { return x ^ rotl(x, 15) ^ rotl(x, 23); }
    private static int sm3FF(int j, int x, int y, int z) {
        return j < 16 ? (x ^ y ^ z) : ((x & y) | (x & z) | (y & z));
    }
    private static int sm3GG(int j, int x, int y, int z) {
        return j < 16 ? (x ^ y ^ z) : ((x & y) | ((~x) & z));
    }

    static byte[] sm3(byte[] msg) {
        int len = msg.length;
        long bitLen = ((long) len) * 8L;
        int pad = (56 - ((len + 1) % 64) + 64) % 64;
        byte[] m = new byte[len + 1 + pad + 8];
        System.arraycopy(msg, 0, m, 0, len);
        m[len] = (byte) 0x80;
        for (int i = 0; i < 8; i++) m[m.length - 1 - i] = (byte) ((bitLen >>> (8 * i)) & 0xff);
        int[] v = SM3_IV.clone();
        int[] w = new int[68], wp = new int[64];
        for (int off = 0; off < m.length; off += 64) {
            for (int i = 0; i < 16; i++) {
                int p = off + i * 4;
                w[i] = ((m[p] & 0xff) << 24) | ((m[p + 1] & 0xff) << 16)
                        | ((m[p + 2] & 0xff) << 8) | (m[p + 3] & 0xff);
            }
            for (int j = 16; j < 68; j++)
                w[j] = sm3P1(w[j - 16] ^ w[j - 9] ^ rotl(w[j - 3], 15)) ^ rotl(w[j - 13], 7) ^ w[j - 6];
            for (int j = 0; j < 64; j++) wp[j] = w[j] ^ w[j + 4];
            int a = v[0], b = v[1], c = v[2], d = v[3], e = v[4], f = v[5], g = v[6], h = v[7];
            for (int j = 0; j < 64; j++) {
                int tj = j < 16 ? 0x79cc4519 : 0x7a879d8a;
                int ss1 = rotl(rotl(a, 12) + e + rotl(tj, j), 7);
                int ss2 = ss1 ^ rotl(a, 12);

                int tt1 = sm3FF(j, a, b, c) + d + ss2 + wp[j];
                int tt2 = sm3GG(j, e, f, g) + h + ss1 + w[j];
                d = c; c = rotl(b, 9); b = a; a = tt1;
                h = g; g = rotl(f, 19); f = e; e = sm3P0(tt2);
            }
            v[0] ^= a; v[1] ^= b; v[2] ^= c; v[3] ^= d;
            v[4] ^= e; v[5] ^= f; v[6] ^= g; v[7] ^= h;
        }
        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) {
            out[i * 4] = (byte) (v[i] >>> 24);
            out[i * 4 + 1] = (byte) (v[i] >>> 16);
            out[i * 4 + 2] = (byte) (v[i] >>> 8);
            out[i * 4 + 3] = (byte) v[i];
        }
        return out;
    }

    private static byte[] sm3Prefix6(byte[] msg) {
        byte[] h = sm3(msg);
        byte[] r = new byte[6];
        System.arraycopy(h, 0, r, 0, 6);
        return r;
    }

    // ------------------------------------------------------------------
    // protobuf（仅编码）
    // ------------------------------------------------------------------
    private static final class Proto {
        private final List<Integer> fields = new ArrayList<Integer>(); // idx, typ, 打包成 3 个一组
        private final List<byte[]> blobs = new ArrayList<byte[]>();

        private void addField(int idx, int typ, long v, int bi) {
            fields.add(idx); fields.add(typ); fields.add(bi < 0 ? (int) v : bi);
            if (bi >= 0) fields.set(fields.size() - 1, bi);
            fields.add(bi); // 第4个槽存 bi（varint 时 -1）
        }

        void varint(int idx, long v) {
            fields.add(idx); fields.add(0); fields.add((int) v); fields.add(-1);
        }
        void blob(int idx, byte[] data) {
            blobs.add(data);
            fields.add(idx); fields.add(2); fields.add(0); fields.add(blobs.size() - 1);
        }
        void utf8(int idx, String s) { blob(idx, s.getBytes(java.nio.charset.Charset.forName("UTF-8"))); }
        void msg(int idx, Proto sub) { blob(idx, sub.buf()); }

        byte[] buf() {
            byte[] out = new byte[0];
            for (int i = 0; i < fields.size(); i += 4) {
                int idx = fields.get(i), typ = fields.get(i + 1);
                out = concat(out, vi(((idx << 3) | (typ & 7)) & 0xffffffffL));
                if (typ == 2) {
                    byte[] b = blobs.get(fields.get(i + 3));
                    out = concat(out, vi(b.length), b);
                } else {
                    out = concat(out, vi(fields.get(i + 2) & 0xffffffffL));
                }
            }
            return out;
        }
    }

    private static byte[] vi(long v) {
        v &= 0xffffffffL;
        byte[] out = new byte[5];
        int n = 0;
        while (v >= 128) { out[n++] = (byte) ((v & 127) | 128); v >>>= 7; }
        out[n++] = (byte) (v & 127);
        byte[] r = new byte[n];
        System.arraycopy(out, 0, r, 0, n);
        return r;
    }

    // ------------------------------------------------------------------
    // Simon 128-bit key / 64-bit block / 72 轮
    // ------------------------------------------------------------------
    private static final long SIMON_Z = 0x3DC94C3A046D678BL;
    private static final long M64 = 0xFFFFFFFFFFFFFFFFL;
    private static long rotr(long v, int n) { return ((v >>> n) | (v << (64 - n))) & M64; }
    private static long rotl(long v, int n) { return ((v << n) | (v >>> (64 - n))) & M64; }

    private static long[] simonEnc(long[] pt, long[] k) {
        long[] key = new long[72];
        key[0] = k[0]; key[1] = k[1]; key[2] = k[2]; key[3] = k[3];
        for (int i = 4; i < 72; i++) {
            long tmp = rotr(key[i - 1], 3) ^ key[i - 3];
            tmp ^= rotr(tmp, 1);
            long bit = (SIMON_Z >>> ((i - 4) % 62)) & 1;
            key[i] = (~key[i - 4]) ^ tmp ^ bit ^ 3;
        }
        long xi = pt[0], xi1 = pt[1];
        for (long rk : key) {
            long tmp = xi1;
            long f = rotl(xi1, 1) & rotl(xi1, 8);
            xi1 = xi ^ f ^ rotl(xi1, 2) ^ rk;
            xi = tmp;
        }
        return new long[]{xi, xi1};
    }

    private static long le64(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) v |= ((long) (b[off + i] & 0xff)) << (8 * i);
        return v;
    }
    private static void putLe64(byte[] b, int off, long v) {
        for (int i = 0; i < 8; i++) b[off + i] = (byte) (v >>> (8 * i));
    }

    // ------------------------------------------------------------------
    // x-argus（551 版）
    // ------------------------------------------------------------------
    private static final byte[] ARGUS_SIGN_KEY = hexBytes(
            "fc78e0a9657a0c748ce51559903ccf03510e51d3cff232d71343e88a321c5304");
    private static final byte[] ARGUS_AES_KEY = hexBytes("d31e3718288a1027baab59f146a09a9c");
    private static final byte[] ARGUS_AES_IV = hexBytes("ea180a0336ed352fcd24e4d50018ae54");
    private static final byte[] ARGUS_MAGIC8 = hexBytes("f2f7fcfff2f7fcff");
    private static final byte[] ARGUS_TAIL9 = hexBytes("eafb2cfe8568519154");
    private static final long[] ARGUS_KEY_LIST = new long[4];
    static {
        for (int i = 0; i < 4; i++) ARGUS_KEY_LIST[i] = le64(ARGUS_SIGN_KEY, i * 8);
    }

    private static byte[] simonPadded(byte[] pb) {
        byte[] out = new byte[pb.length];
        for (int i = 0; i < pb.length / 16; i++) {
            long[] ct = simonEnc(new long[]{le64(pb, i * 16), le64(pb, i * 16 + 8)}, ARGUS_KEY_LIST);
            putLe64(out, i * 16, ct[0]);
            putLe64(out, i * 16 + 8, ct[1]);
        }
        return out;
    }

    private static String argusEncrypt551(byte[] bean) {
        byte[] pb = pkcs7Align(bean);
        byte[] enc = simonPadded(pb);
        byte[] un = concat(ARGUS_MAGIC8, enc, ARGUS_TAIL9);
        byte[] buf = new byte[un.length];
        System.arraycopy(ARGUS_MAGIC8, 0, buf, 0, 8);
        for (int i = 8; i < un.length; i++) buf[i] = (byte) (un[i] ^ ARGUS_MAGIC8[i % 8]);
        // reverse
        for (int i = 0, j = buf.length - 1; i < j; i++, j--) {
            byte t = buf[i]; buf[i] = buf[j]; buf[j] = t;
        }
        buf = concat(buf, new byte[]{'a', 'o'});
        byte[] out = aesCbc(pkcs7Align(buf), ARGUS_AES_KEY, ARGUS_AES_IV, true);
        return b64(concat(new byte[]{(byte) 0xf2, (byte) 0x81}, out));
    }

    private static byte[] pkcs7Align(byte[] d) {
        int pad = 16 - (d.length % 16);
        byte[] r = new byte[d.length + pad];
        System.arraycopy(d, 0, r, 0, d.length);
        for (int i = d.length; i < r.length; i++) r[i] = (byte) pad;
        return r;
    }

    static String queryParam(String query, String name) {
        if (query == null) return null;
        for (String seg : query.split("&")) {
            int p = seg.indexOf('=');
            if (p < 0) continue;
            if (seg.substring(0, p).equals(name)) {
                try { return java.net.URLDecoder.decode(seg.substring(p + 1), "UTF-8"); }
                catch (Exception e) { return seg.substring(p + 1); }
            }
        }
        return null;
    }

    static final long LC_ID = 1611921764L;

    /** x-argus 签名。rnd 可为 null（用 SecureRandom）。 */
    static String argusSign(String query, long ts, long aid, long licenseId,
                            String deviceId, String installId, SecureRandom rnd) {
        if (rnd == null) rnd = new SecureRandom();
        Proto bean = new Proto();
        bean.varint(1, 1077940818L);
        bean.varint(2, 2);
        bean.varint(3, rnd.nextInt());
        bean.utf8(4, String.valueOf(aid));
        bean.utf8(5, deviceId == null ? "" : deviceId);
        bean.utf8(6, String.valueOf(licenseId));
        String versionName = queryParam(query, "version_name");
        bean.utf8(7, versionName == null ? "" : versionName);
        bean.utf8(8, "v04.04.05-ov-android");
        bean.varint(9, 134744640L);
        bean.blob(10, new byte[8]);
        bean.varint(11, 0);
        bean.varint(12, ts << 1);
        bean.blob(13, sm3Prefix6(new byte[16]));
        bean.blob(14, (query != null && query.length() > 0)
                ? sm3Prefix6(query.getBytes(java.nio.charset.Charset.forName("UTF-8"))) : sm3Prefix6(new byte[16]));
        Proto sub15 = new Proto();
        sub15.varint(1, 1); sub15.varint(2, 1); sub15.varint(3, 1);
        sub15.varint(7, 0xC792ECCCL);
        bean.msg(15, sub15);
        bean.utf8(16, installId == null ? "" : installId);
        bean.utf8(20, "none");
        bean.varint(21, 738);
        Proto sub23 = new Proto();
        sub23.utf8(1, "NX551J");
        sub23.varint(2, 8196);
        sub23.varint(4, 0x80E0D800L);
        bean.msg(23, sub23);
        bean.varint(25, 2);
        return argusEncrypt551(bean.buf());
    }

    // ------------------------------------------------------------------
    // x-ladon（34 轮 ARX）
    // ------------------------------------------------------------------
    private static byte[] ladonTable(String md5hex) {
        byte[] ht = new byte[288];
        byte[] raw = md5hex.substring(0, 32).getBytes(java.nio.charset.Charset.forName("US-ASCII"));
        System.arraycopy(raw, 0, ht, 0, raw.length);
        long[] temp = new long[4];
        for (int i = 0; i < 4; i++) temp[i] = le64(ht, i * 8);
        long b0 = temp[0], b8 = temp[1];
        // Python: temp = temp[2:] 后循环 append(x8) 再 pop(0)，是 FIFO 队列
        java.util.ArrayDeque<Long> q = new java.util.ArrayDeque<Long>();
        q.addLast(temp[2]); q.addLast(temp[3]);
        for (int i = 0; i < 34; i++) {
            long x9 = b0;
            long x8 = rotr(b8, 8);
            x8 = (x8 + x9) & M64;
            x8 ^= i;
            q.addLast(x8);
            x8 ^= rotl(x9, 3);
            putLe64(ht, (i + 1) * 8, x8);
            b0 = x8;
            b8 = q.removeFirst();
        }
        return ht;
    }

    private static byte[] ladonBlock(byte[] ht, byte[] blk) {
        long d0 = le64(blk, 0), d1 = le64(blk, 8);
        for (int i = 0; i < 34; i++) {
            long h = le64(ht, i * 8);
            d1 = h ^ ((d0 + rotr(d1, 8)) & M64);
            d0 = d1 ^ rotl(d0, 3);
        }
        byte[] out = new byte[16];
        putLe64(out, 0, d0); putLe64(out, 8, d1);
        return out;
    }

    static String ladonEncrypt(long ts, long lcId, long aid, SecureRandom rnd) {
        if (rnd == null) rnd = new SecureRandom();
        byte[] r = new byte[4];
        rnd.nextBytes(r);
        String md5hex = md5Hex(concat(r, String.valueOf(aid).getBytes(java.nio.charset.Charset.forName("US-ASCII"))));
        byte[] ht = ladonTable(md5hex);
        byte[] data = (ts + "-" + lcId + "-" + aid).getBytes(java.nio.charset.Charset.forName("US-ASCII"));
        byte[] buf = pkcs7Align(data);
        byte[] out = new byte[0];
        for (int i = 0; i < buf.length / 16; i++) out = concat(out, ladonBlock(ht, java.util.Arrays.copyOfRange(buf, i * 16, i * 16 + 16)));
        return b64(concat(r, out));
    }

    // ------------------------------------------------------------------
    // DH 密钥交换（正文解密）
    // ------------------------------------------------------------------
    private static final BigInteger DH_P = new BigInteger(
            "2410312426921032588552076022197566074856950548502459942654116941958108831682612228890093858261341614673227141477904012196503648957050582631942730706805009223062734745341073406696246014589361659774041027169249453200378729434170325843778659198143763193776859869524088940195577346119843545301547043747207749969763750084308926339295559968882457872412993810129130294592999947926365264059284647209730384947211681434464714438488520940127459844288859336526896320919633919");
    private static final BigInteger DH_Q = DH_P.subtract(BigInteger.ONE).shiftRight(1);
    private static final byte[] DH_REQ_KEY = b64d("rCXGfd2POMGzeiNIgo4iLg==");

    static final class DhResult {
        final String y;
        final byte[] a;
        DhResult(String y, byte[] a) { this.y = y; this.a = a; }
    }

    static DhResult generateY(SecureRandom rnd) {
        if (rnd == null) rnd = new SecureRandom();
        byte[] a = new byte[32];
        rnd.nextBytes(a);
        BigInteger exp = new BigInteger(1, a);
        BigInteger pub = BigInteger.valueOf(2).modPow(exp, DH_P);
        byte[] iv = new byte[16];
        rnd.nextBytes(iv);
        byte[] ct = aesCbc(pkcs7Align(pub.toByteArray()), DH_REQ_KEY, iv, true);
        return new DhResult(b64(concat(iv, ct)), a);
    }

    /** 用服务端公钥 + 私钥 a 解密正文。返回明文字符串。 */
    static String decryptDh(String serverYb64, String contentB64, byte[] a) {
        BigInteger b = new BigInteger(1, b64d(serverYb64));
        if (b.compareTo(BigInteger.valueOf(2)) < 0
                || b.compareTo(DH_P.subtract(BigInteger.valueOf(2))) > 0
                || !b.modPow(DH_Q, DH_P).equals(BigInteger.ONE))
            throw new RuntimeException("服务端 DH 公钥非法");
        BigInteger exp = new BigInteger(1, a);
        BigInteger s = b.modPow(exp, DH_P);
        byte[] sb = s.toByteArray();
        if (sb.length < 32) throw new RuntimeException("共享密钥过短: " + sb.length);
        byte[] key = new byte[32];
        System.arraycopy(sb, 0, key, 0, 32);
        byte[] raw = b64d(contentB64);
        if (raw.length < 32) throw new RuntimeException("密文过短: " + raw.length);
        byte[] iv = new byte[16], ct = new byte[raw.length - 16];
        System.arraycopy(raw, 0, iv, 0, 16);
        System.arraycopy(raw, 16, ct, 0, ct.length);
        byte[] pt = aesCbc(ct, key, iv, false);
        // 手动去 PKCS7 填充（NoPadding 模式）
        int pad = pt.length > 0 ? (pt[pt.length - 1] & 0xff) : 0;
        if (pad >= 1 && pad <= 16 && pt.length >= pad) {
            boolean ok = true;
            for (int i = pt.length - pad; i < pt.length; i++) if ((pt[i] & 0xff) != pad) { ok = false; break; }
            if (ok) pt = java.util.Arrays.copyOf(pt, pt.length - pad);
        }
        if (pt.length >= 2 && (pt[0] & 0xff) == 0x1f && (pt[1] & 0xff) == 0x8b)
            pt = gunzip(pt);
        return new String(pt, java.nio.charset.Charset.forName("UTF-8"));
    }

    private static byte[] gunzip(byte[] data) {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            java.util.zip.GZIPInputStream gis = new java.util.zip.GZIPInputStream(
                    new java.io.ByteArrayInputStream(data));
            byte[] buf = new byte[4096];
            int n;
            while ((n = gis.read(buf)) > 0) out.write(buf, 0, n);
            gis.close();
            return out.toByteArray();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    // ------------------------------------------------------------------
    // xGorgon 签名（元数据接口）
    // ------------------------------------------------------------------
    static final class GorgonResult {
        final String url;
        final String gorgon;
        final String khronos;
        GorgonResult(String url, String gorgon, String khronos) {
            this.url = url; this.gorgon = gorgon; this.khronos = khronos;
        }
    }

    private static int rhexByte(int n) {
        String s = String.format(Locale.US, "%02x", n & 0xff);
        return Integer.parseInt(new StringBuilder(s).reverse().toString(), 16);
    }
    private static int rbinByte(int n) {
        int v = n & 0xff;
        StringBuilder sb = new StringBuilder(8);
        for (int i = 7; i >= 0; i--) sb.append((v >> i) & 1);
        return Integer.parseInt(sb.reverse().toString(), 2);
    }

    static GorgonResult xGorgon(String path, String params, String deviceHeader, long ts) {
        String[] parts = {params, "aid=1967", "channel=0", "os_version=0",
                "app_name=novelapp", "version_code=99999", "device_platform=android", deviceHeader};
        List<String> flat = new ArrayList<String>();
        for (String part : parts) {
            if (part == null || part.length() == 0) continue;
            for (String seg : part.split("&")) if (seg.length() > 0) flat.add(seg);
        }
        java.util.Collections.sort(flat);
        StringBuilder qb = new StringBuilder();
        for (int i = 0; i < flat.size(); i++) { if (i > 0) qb.append('&'); qb.append(flat.get(i)); }
        String query = qb.toString();
        String url = "https://reading.snssdk.com/reading/bookapi/" + path + "/v/?" + query;

        String hexs = md5Hex(query.getBytes(java.nio.charset.Charset.forName("UTF-8"))) + "0000000000000000000000000000000000000000000000000000000000000000";
        int[] key = {0xDF, 0x77, 0xB9, 0x40, 0xB9, 0x9B, 0x84, 0x83,
                0xD1, 0xB9, 0xCB, 0xD1, 0xF7, 0xC2, 0xB9, 0x85,
                0xC3, 0xD0, 0xFB, 0xC3};
        int[] values = new int[20];
        int vi = 0;
        for (int i = 0; i < 9; i += 4) {
            String chunk = hexs.substring(i * 8, (i + 1) * 8);
            for (int j = 0; j < 4; j++) values[vi++] = Integer.parseInt(chunk.substring(j * 2, j * 2 + 2), 16);
        }
        values[12] = 0; values[13] = 6; values[14] = 11; values[15] = 28;
        values[16] = (int) ((ts >> 24) & 255);
        values[17] = (int) ((ts >> 16) & 255);
        values[18] = (int) ((ts >> 8) & 255);
        values[19] = (int) (ts & 255);
        for (int i = 0; i < 20; i++) values[i] ^= key[i % 20];
        for (int i = 0; i < 20; i++) {
            int c = rbinByte(rhexByte(values[i]) ^ values[(i + 1) % 20]);
            values[i] = ((c ^ 0xFFFFFFFF) ^ 20) & 255;
        }
        StringBuilder sig = new StringBuilder("0404b0d30000");
        for (int v : values) sig.append(String.format(Locale.US, "%02x", v & 0xff));
        return new GorgonResult(url, sig.toString(), String.valueOf(ts));
    }

    private FanqieSign() { throw new AssertionError(); }
}
