package com.pearead.lite;

/** 主程序同款 CENC AES-CTR 解密原生桥（Android 4.4 / armv7）。 */
final class CencJni {
    private static boolean loaded = false;
    private static String loadError = "";

    static synchronized boolean available() {
        if (loaded) return true;
        if (loadError.length() > 0) return false;
        try {
            System.loadLibrary("c44cenc");
            loaded = true;
        } catch (Throwable e) {
            loadError = String.valueOf(e.getMessage());
        }
        return loaded;
    }

    static String loadError() { return loadError; }

    /** 返回 0 表示成功，负值表示失败；用 lastError() 取原因。 */
    static int decryptMp4(String src, String dst, byte[] key16) {
        if (!available()) return -99;
        return nativeDecryptMp4(src, dst, key16);
    }

    static String lastError() {
        if (!available()) return loadError;
        return nativeLastError();
    }

    private static native int nativeDecryptMp4(String src, String dst, byte[] key16);
    private static native String nativeLastError();

    private CencJni() { throw new AssertionError(); }
}
