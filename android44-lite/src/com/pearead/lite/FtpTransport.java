package com.pearead.lite;

import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;
import org.apache.commons.net.ftp.FTPSClient;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/** FTP / FTPS 同步传输（对齐主程序 SyncStoragePlugin.ftp，兼容 API19）。 */
final class FtpTransport implements SyncTransport {
    private static final int MAX = 32 * 1024 * 1024;
    private final Map<String, String> cfg;
    private final boolean tls;

    FtpTransport(Map<String, String> cfg, boolean tls) {
        this.cfg = cfg;
        this.tls = tls;
    }

    private URI address() throws Exception {
        String endpoint = SyncBackend.get(cfg, "endpoint", "");
        URI uri = new URI(endpoint);
        if (!(tls ? "ftps" : "ftp").equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getPath().contains("..") || uri.getPath().contains("\r")
                || uri.getPath().contains("\n")) {
            throw new IOException("服务器地址无效");
        }
        return uri;
    }

    private FTPClient connect(URI uri) throws Exception {
        return open(uri, true);
    }

    private FTPClient open(URI uri, boolean requirePath) throws Exception {
        boolean implicit = "1".equals(SyncBackend.get(cfg, "implicit", "0"));
        FTPClient client = tls ? new FTPSClient(implicit) : new FTPClient();
        client.setConnectTimeout(20000);
        client.setDefaultTimeout(30000);
        client.setDataTimeout(40000);
        client.setControlEncoding("UTF-8");
        if (tls) {
            FTPSClient secure = (FTPSClient) client;
            TrustManagerFactory factory =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init((java.security.KeyStore) null);
            for (TrustManager trust : factory.getTrustManagers()) {
                if (trust instanceof X509TrustManager) {
                    secure.setTrustManager((X509TrustManager) trust);
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 20) secure.setEndpointCheckingEnabled(true);
        }
        client.connect(uri.getHost(), uri.getPort() > 0 ? uri.getPort() : (tls && implicit ? 990 : 21));
        if (!FTPReply.isPositiveCompletion(client.getReplyCode())
                || !client.login(SyncBackend.get(cfg, "user", ""),
                        SyncBackend.get(cfg, "password", ""))) {
            throw new IOException("FTP 登录失败");
        }
        if (tls) {
            ((FTPSClient) client).execPBSZ(0);
            ((FTPSClient) client).execPROT("P");
        }
        client.enterLocalPassiveMode();
        if (!client.setFileType(FTP.BINARY_FILE_TYPE)) throw new IOException("FTP 二进制模式失败");
        String path = uri.getPath();
        if (path == null || path.length() == 0) path = "/";
        if (requirePath) {
            if ("/".equals(path)) throw new IOException("请填写 FTP 同步目录");
            if (!client.changeWorkingDirectory(path)) {
                throw new IOException("FTP 目录不可用或不存在：" + path);
            }
        }
        return client;
    }

    private void disconnect(FTPClient client) {
        if (client != null && client.isConnected()) {
            try { client.disconnect(); } catch (Exception ignored) {}
        }
    }

    /** 列出目录下可用子目录（供目录选择使用）。 */
    static java.util.List<String> folders(Map<String, String> cfg, boolean tls, String parent)
            throws Exception {
        FtpTransport t = new FtpTransport(cfg, tls);
        URI uri = t.address();
        FTPClient client = t.open(uri, false);
        try {
            if (parent != null && parent.length() > 0 && !"/".equals(parent)) {
                if (!client.changeWorkingDirectory(parent)) throw new IOException("目录不存在");
            }
            java.util.List<String> out = new ArrayList<String>();
            for (FTPFile f : client.listFiles()) {
                if (f.isDirectory() && !".".equals(f.getName()) && !"..".equals(f.getName())) {
                    out.add(f.getName());
                }
            }
            if (!FTPReply.isPositiveCompletion(client.getReplyCode())) throw new IOException("列表失败");
            return out;
        } finally {
            t.disconnect(client);
        }
    }

    static void createFolder(Map<String, String> cfg, boolean tls, String path) throws Exception {
        FtpTransport t = new FtpTransport(cfg, tls);
        URI uri = t.address();
        FTPClient client = new FTPClient();
        client.setConnectTimeout(20000);
        client.setDefaultTimeout(30000);
        client.setControlEncoding("UTF-8");
        try {
            boolean implicit = "1".equals(SyncBackend.get(cfg, "implicit", "0"));
            if (tls) {
                client = new FTPSClient(implicit);
                client.setConnectTimeout(20000);
                client.setDefaultTimeout(30000);
                client.setControlEncoding("UTF-8");
                FTPSClient secure = (FTPSClient) client;
                TrustManagerFactory factory =
                        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                factory.init((java.security.KeyStore) null);
                for (TrustManager trust : factory.getTrustManagers()) {
                    if (trust instanceof X509TrustManager) secure.setTrustManager((X509TrustManager) trust);
                }
                if (android.os.Build.VERSION.SDK_INT >= 20) secure.setEndpointCheckingEnabled(true);
            }
            client.connect(uri.getHost(), uri.getPort() > 0 ? uri.getPort() : (tls && implicit ? 990 : 21));
            if (!FTPReply.isPositiveCompletion(client.getReplyCode())
                    || !client.login(SyncBackend.get(cfg, "user", ""),
                            SyncBackend.get(cfg, "password", ""))) throw new IOException("FTP 登录失败");
            if (tls) {
                ((FTPSClient) client).execPBSZ(0);
                ((FTPSClient) client).execPROT("P");
            }
            client.enterLocalPassiveMode();
            if (!client.makeDirectory(path)) throw new IOException("创建目录失败");
        } finally {
            t.disconnect(client);
        }
    }

    @Override public Map<String, String> listWithEtags() throws Exception {
        FTPClient client = connect(address());
        try {
            FTPFile[] files = client.listFiles();
            if (!FTPReply.isPositiveCompletion(client.getReplyCode())) throw new IOException("FTP 列表失败");
            Map<String, String> out = new LinkedHashMap<String, String>();
            for (FTPFile f : files) {
                if (f.isFile() && Crdt.isSlot(f.getName())) out.put(f.getName(), "");
            }
            return out;
        } finally {
            disconnect(client);
        }
    }

    @Override public byte[] readBytes(String name) throws Exception {
        if (!Crdt.isSlot(name)) throw new IOException("文件名非法");
        FTPClient client = connect(address());
        try {
            InputStream in = client.retrieveFileStream(name);
            if (in == null) {
                if (client.getReplyCode() == 550) return null;
                throw new IOException("FTP 读取失败 " + client.getReplyCode());
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (bos.size() + n > MAX) throw new IOException("快照超过大小限制");
                    bos.write(buf, 0, n);
                }
            } finally {
                try { in.close(); } catch (Exception ignored) {}
            }
            if (!client.completePendingCommand()) throw new IOException("FTP 传输未正常结束");
            return bos.toByteArray();
        } finally {
            disconnect(client);
        }
    }

    @Override public String read(String name) throws Exception {
        byte[] bytes = readBytes(name);
        return bytes == null ? null : new String(bytes, "UTF-8");
    }

    @Override public void writeBytes(String name, byte[] bytes) throws Exception {
        if (!Crdt.isSlot(name)) throw new IOException("文件名非法");
        if (bytes.length > MAX) throw new IOException("快照超过大小限制");
        FTPClient client = connect(address());
        try {
            if (!client.storeFile(name, new ByteArrayInputStream(bytes))) {
                throw new IOException("FTP 写入失败 " + client.getReplyCode());
            }
        } finally {
            disconnect(client);
        }
    }

    @Override public void write(String name, String text) throws Exception {
        writeBytes(name, Crdt.utf8(text));
    }

    @Override public String etag(String name) { return null; }
    @Override public void writeText(String name, String text) throws Exception {
        // 可读清单是附加信息，写入失败不影响同步。
        try {
            FTPClient client = connect(address());
            try {
                client.storeFile(name, new ByteArrayInputStream(Crdt.utf8(text)));
            } finally {
                disconnect(client);
            }
        } catch (Exception ignored) {}
    }
    @Override public boolean parallel() { return false; }
    @Override public SyncTransport fork() { throw new UnsupportedOperationException(); }
    @Override public Map<String, Long> updatedAt() {
        return new java.util.LinkedHashMap<String, Long>();
    }
    @Override public void delete(String name) {}
    @Override public void close() {}
}
