package com.pearead.lite;

import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.msfscc.fileinformation.FileStandardInformation;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2CreateOptions;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.auth.NtlmAuthenticator;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.DiskShare;

import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** SMB2/3 同步传输（对齐主程序 SyncStoragePlugin.smb，强制签名，不降级 SMB1）。 */
final class SmbTransport implements SyncTransport {
    private static final int MAX = 32 * 1024 * 1024;
    private final Map<String, String> cfg;

    SmbTransport(Map<String, String> cfg) {
        this.cfg = cfg;
    }

    private static URI address(Map<String, String> cfg) throws Exception {
        URI uri = new URI(SyncBackend.get(cfg, "endpoint", ""));
        if (!"smb".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || uri.getPath().contains("..")
                || uri.getPath().contains("\r") || uri.getPath().contains("\n")) {
            throw new IOException("SMB 地址无效");
        }
        return uri;
    }

    private static String rootPath(URI uri) throws IOException {
        String[] parts = uri.getPath().split("/", 3);
        if (parts.length < 2 || parts[1].length() == 0) throw new IOException("SMB 地址需包含共享名");
        String root = parts.length > 2 ? parts[2].replace('/', '\\') : "";
        while (root.endsWith("\\")) root = root.substring(0, root.length() - 1);
        return root;
    }

    private static SmbConfig config() {
        return SmbConfig.builder()
                .withAuthenticators(new NtlmAuthenticator.Factory())
                .withTimeout(30, TimeUnit.SECONDS)
                .withSoTimeout(40, TimeUnit.SECONDS)
                .withSigningRequired(true)
                .build();
    }

    private static boolean exists(DiskShare share, String path, boolean folder) {
        try {
            return folder ? share.folderExists(path) : share.fileExists(path);
        } catch (SMBApiException e) {
            long status = e.getStatusCode();
            if (status == 0xc000000fL || status == 0xc0000034L || status == 0xc000003aL) return false;
            throw e;
        }
    }

    /** 列出共享下的目录（供目录选择使用）。 */
    static java.util.List<String> folders(Map<String, String> cfg, String parent) throws Exception {
        URI uri = address(cfg);
        String[] parts = uri.getPath().split("/", 3);
        String root = parent != null && parent.length() > 0
                ? parent.replace('/', '\\') : rootPath(uri);
        while (root.startsWith("\\")) root = root.substring(1);
        while (root.endsWith("\\")) root = root.substring(0, root.length() - 1);
        SMBClient client = new SMBClient(config());
        Connection connection = client.connect(uri.getHost(), uri.getPort() > 0 ? uri.getPort() : 445);
        try {
            Session session = connection.authenticate(auth(cfg));
            try {
                DiskShare share = (DiskShare) session.connectShare(parts[1]);
                try {
                    java.util.List<String> out = new ArrayList<String>();
                    for (FileIdBothDirectoryInformation e : share.list(root)) {
                        if ((e.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0
                                && !".".equals(e.getFileName()) && !"..".equals(e.getFileName())) {
                            out.add(e.getFileName());
                        }
                    }
                    return out;
                } finally {
                    share.close();
                }
            } finally {
                session.close();
            }
        } finally {
            connection.close();
            client.close();
        }
    }

    private static AuthenticationContext auth(Map<String, String> cfg) {
        return new AuthenticationContext(
                SyncBackend.get(cfg, "user", ""),
                SyncBackend.get(cfg, "password", "").toCharArray(),
                SyncBackend.get(cfg, "domain", ""));
    }

    @Override public Map<String, String> listWithEtags() throws Exception {
        URI uri = address(cfg);
        String[] parts = uri.getPath().split("/", 3);
        String root = rootPath(uri);
        SMBClient client = new SMBClient(config());
        Connection connection = client.connect(uri.getHost(), uri.getPort() > 0 ? uri.getPort() : 445);
        try {
            Session session = connection.authenticate(auth(cfg));
            try {
                DiskShare share = (DiskShare) session.connectShare(parts[1]);
                try {
                    if (!exists(share, root, true)) share.mkdir(root);
                    Map<String, String> out = new LinkedHashMap<String, String>();
                    for (FileIdBothDirectoryInformation e : share.list(root)) {
                        if ((e.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) == 0
                                && Crdt.isSlot(e.getFileName())) {
                            out.put(e.getFileName(), "");
                        }
                    }
                    return out;
                } finally {
                    share.close();
                }
            } finally {
                session.close();
            }
        } finally {
            connection.close();
            client.close();
        }
    }

    @Override public byte[] readBytes(String name) throws Exception {
        if (!Crdt.isSlot(name)) throw new IOException("文件名非法");
        URI uri = address(cfg);
        String[] parts = uri.getPath().split("/", 3);
        String path = rootPath(uri) + "\\" + name;
        SMBClient client = new SMBClient(config());
        Connection connection = client.connect(uri.getHost(), uri.getPort() > 0 ? uri.getPort() : 445);
        try {
            Session session = connection.authenticate(auth(cfg));
            try {
                DiskShare share = (DiskShare) session.connectShare(parts[1]);
                try {
                    if (!exists(share, path, false)) return null;
                    com.hierynomus.smbj.share.File file = share.openFile(
                            path,
                            EnumSet.of(AccessMask.GENERIC_READ),
                            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OPEN,
                            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE));
                    try {
                        long size = file.getFileInformation(FileStandardInformation.class).getEndOfFile();
                        if (size < 0 || size > MAX) throw new IOException("快照过大");
                        byte[] bytes = new byte[(int) size];
                        int off = 0;
                        while (off < bytes.length) {
                            int n = file.read(bytes, off, off, Math.min(65536, bytes.length - off));
                            if (n <= 0) throw new EOFException();
                            off += n;
                        }
                        return bytes;
                    } finally {
                        file.close();
                    }
                } finally {
                    share.close();
                }
            } finally {
                session.close();
            }
        } finally {
            connection.close();
            client.close();
        }
    }

    @Override public String read(String name) throws Exception {
        byte[] bytes = readBytes(name);
        return bytes == null ? null : new String(bytes, "UTF-8");
    }

    @Override public void writeBytes(String name, byte[] bytes) throws Exception {
        if (!Crdt.isSlot(name)) throw new IOException("文件名非法");
        writeRaw(name, bytes);
    }

    @Override public void write(String name, String text) throws Exception {
        writeBytes(name, Crdt.utf8(text));
    }

    private void writeRaw(String name, byte[] bytes) throws Exception {
        if (bytes.length > MAX) throw new IOException("快照过大");
        URI uri = address(cfg);
        String[] parts = uri.getPath().split("/", 3);
        String path = rootPath(uri) + "\\" + name;
        SMBClient client = new SMBClient(config());
        Connection connection = client.connect(uri.getHost(), uri.getPort() > 0 ? uri.getPort() : 445);
        try {
            Session session = connection.authenticate(auth(cfg));
            try {
                DiskShare share = (DiskShare) session.connectShare(parts[1]);
                try {
                    com.hierynomus.smbj.share.File file = share.openFile(
                            path,
                            EnumSet.of(AccessMask.GENERIC_WRITE),
                            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OVERWRITE_IF,
                            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE));
                    try {
                        OutputStream out = file.getOutputStream();
                        try {
                            out.write(bytes);
                            out.flush();
                        } finally {
                            out.close();
                        }
                    } finally {
                        file.close();
                    }
                } finally {
                    share.close();
                }
            } finally {
                session.close();
            }
        } finally {
            connection.close();
            client.close();
        }
    }

    @Override public String etag(String name) { return null; }
    @Override public void writeText(String name, String text) throws Exception {
        try { writeRaw(name, Crdt.utf8(text)); } catch (Exception ignored) {}
    }
    @Override public boolean parallel() { return false; }
    @Override public SyncTransport fork() { throw new UnsupportedOperationException(); }
    @Override public Map<String, Long> updatedAt() {
        return new java.util.LinkedHashMap<String, Long>();
    }
    @Override public void delete(String name) {}
    @Override public void close() {}
}
