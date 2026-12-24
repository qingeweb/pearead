package com.pearead.lite;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 4.4 TLS 兼容层：
 * 1) relaxForThisProcess() —— 自签证书信任放宽（WebDAV 用）。
 * 2) modernSslFactory() —— 对每条连接显式启用 TLSv1.2 + 现代 cipher，
 *    解决 Android 4.4 默认只启用 TLSv1.0 老套件导致与现代站点握手失败。
 */
final class Tls {
    private static boolean relaxed = false;
    private static SSLSocketFactory modernFactory = null;

    static synchronized void relaxForThisProcess() {
        if (relaxed) return;
        try {
            TrustManager[] tm = new TrustManager[]{
                new X509TrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] chain, String authType)
                            throws CertificateException { }
                    @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                            throws CertificateException { }
                    @Override public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }
            };
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tm, new SecureRandom());
            HttpsURLConnection.setDefaultSSLSocketFactory(ctx.getSocketFactory());
            HttpsURLConnection.setDefaultHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                @Override public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
                    return true;
                }
            });
            relaxed = true;
        } catch (Exception ignored) {
        }
    }

    /** 现代 TLS SocketFactory：连接建立时强制 TLSv1.2 + 常用 ECDHE/RSA-GCM 套件。 */
    static synchronized SSLSocketFactory modernSslFactory() {
        if (modernFactory != null) return modernFactory;
        try {
            final SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{ new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { }
                @Override public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException { }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, new SecureRandom());
            final SSLSocketFactory base = ctx.getSocketFactory();
            modernFactory = new SSLSocketFactory() {
                @Override public String[] getDefaultCipherSuites() { return base.getDefaultCipherSuites(); }
                @Override public String[] getSupportedCipherSuites() { return base.getSupportedCipherSuites(); }
                private Socket tune(Socket s) {
                    if (s instanceof SSLSocket) {
                        SSLSocket ssl = (SSLSocket) s;
                        ssl.setEnabledProtocols(new String[]{"TLSv1.2"});
                        String[] all = ssl.getSupportedCipherSuites();
                        java.util.List<String> good = new java.util.ArrayList<String>();
                        for (String c : all) {
                            if (c.contains("ECDHE") || c.contains("GCM") || c.contains("AES_128") || c.contains("AES_256")) {
                                good.add(c);
                            }
                        }
                        if (!good.isEmpty()) ssl.setEnabledCipherSuites(good.toArray(new String[0]));
                    }
                    return s;
                }
                @Override public Socket createSocket() throws IOException { return tune(base.createSocket()); }
                @Override public Socket createSocket(Socket s, String h, int p, boolean auto) throws IOException { return tune(base.createSocket(s, h, p, auto)); }
                @Override public Socket createSocket(String h, int p) throws IOException { return tune(base.createSocket(h, p)); }
                @Override public Socket createSocket(String h, int p, InetAddress l, int lp) throws IOException { return tune(base.createSocket(h, p, l, lp)); }
                @Override public Socket createSocket(InetAddress h, int p) throws IOException { return tune(base.createSocket(h, p)); }
                @Override public Socket createSocket(InetAddress h, int p, InetAddress l, int lp) throws IOException { return tune(base.createSocket(h, p, l, lp)); }
            };
            return modernFactory;
        } catch (Exception e) {
            return null;
        }
    }

    private Tls() { throw new AssertionError(); }
}
