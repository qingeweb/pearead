package com.pearead.lite;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 微云上传协议所需的分段 SHA-1 链式状态与校验值（对齐主程序 weiyun_hash.dart）。 */
final class WeiyunHash {
    static final class Hashes {
        String fileSha, fileMd5, checkSha, checkData;
        List<String> blockShaList;
    }

    private static int rotl(int x, int n) {
        return (x << n) | (x >>> (32 - n));
    }

    private static void storeLittle(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xff);
        dst[off + 1] = (byte) ((v >>> 8) & 0xff);
        dst[off + 2] = (byte) ((v >>> 16) & 0xff);
        dst[off + 3] = (byte) ((v >>> 24) & 0xff);
    }

    static Hashes compute(byte[] data) throws Exception {
        int[] state = {0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476, 0xc3d2e1f0};
        Hashes h = new Hashes();
        h.blockShaList = new ArrayList<String>();
        final int CHUNK = 524288;
        int last = data.length % CHUNK == 0 ? CHUNK : data.length % CHUNK;
        int check = last % 128 == 0 ? 128 : last % 128;
        int before = data.length - check;
        int[] w = new int[80];
        for (int offset = 0; offset < before; offset += 64) {
            for (int i = 0; i < 16; i++) {
                int p = offset + i * 4;
                w[i] = ((data[p] & 0xff) << 24) | ((data[p + 1] & 0xff) << 16)
                        | ((data[p + 2] & 0xff) << 8) | (data[p + 3] & 0xff);
            }
            for (int i = 16; i < 80; i++) {
                w[i] = rotl(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
            }
            int a = state[0], b = state[1], c = state[2], d = state[3], e = state[4];
            for (int i = 0; i < 80; i++) {
                int f, k;
                if (i < 20) { f = (b & c) | ((~b) & d); k = 0x5a827999; }
                else if (i < 40) { f = b ^ c ^ d; k = 0x6ed9eba1; }
                else if (i < 60) { f = (b & c) | (b & d) | (c & d); k = 0x8f1bbcdc; }
                else { f = b ^ c ^ d; k = 0xca62c1d6; }
                int next = rotl(a, 5) + f + e + k + w[i];
                e = d;
                d = c;
                c = rotl(b, 30);
                b = a;
                a = next;
            }
            state[0] += a; state[1] += b; state[2] += c; state[3] += d; state[4] += e;
            if ((offset + 64) % CHUNK == 0) {
                h.blockShaList.add(snapshot(state));
            }
        }
        h.checkSha = snapshot(state);
        h.fileSha = CloudDrive.digest("SHA-1", data);
        h.fileMd5 = CloudDrive.digest("MD5", data);
        h.blockShaList.add(h.fileSha);
        h.checkData = base64(data, before, data.length - before);
        return h;
    }

    private static String snapshot(int[] state) {
        byte[] b = new byte[20];
        for (int i = 0; i < 5; i++) storeLittle(b, i * 4, state[i]);
        return CloudDrive.hex(b);
    }

    private static String base64(byte[] data, int off, int len) {
        return CloudDrive.base64(data, off, len);
    }
}
