package com.pearead.lite;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 同一 WiFi 下设备互相同步的轻量 WebDAV 兼容服务端（API19 兼容）。
 *
 * 只绑定私有 IPv4 地址，使用 6 位配对码做 Basic 认证；对端可直接复用现有
 * WebDAV 客户端与 CRDT 槽位格式，因此 lite↔lite、lite↔主程序、主程序↔主程序
 * 均使用同一套合并逻辑，不改动云盘配置。
 *
 * 进程内单例：避免反复打开设置页时启动多个服务实例，造成端口递增、
 * 发现广播仍指向旧实例、界面配对码与实际服务不一致。
 */
final class LanSyncServer {
    static final int PORT = 47620;
    static final int DISCOVERY_PORT = 47621;
    static final String PATH = "/pearead/";
    private static final String DISCOVER_MAGIC = "PEAREAD_LAN_DISCOVER_V1";
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_.-]+\\.(json|bin)$");
    private static final String TAG = "LanSync";
    private static LanSyncServer instance;

    interface Listener {
        void onStatus(boolean running, String address, int port, String code, String error);
    }

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket server;
    private DatagramSocket discovery;
    private Thread acceptThread;
    private Thread discoverThread;
    private File dir;
    private String code;
    private String address;
    private int port = PORT;
    private Listener listener;
    private final Runnable mergeRunnable = new Runnable() {
        @Override public void run() { mergeFromLanFolder(); }
    };
    private final Runnable periodicMerge = new Runnable() {
        @Override public void run() {
            if (!running.get()) return;
            mergeFromLanFolder();
            handler.postDelayed(this, 20000);
        }
    };
    private volatile boolean merging = false;

    private LanSyncServer(Context context) {
        this.context = context.getApplicationContext();
    }

    static synchronized LanSyncServer of(Context context) {
        if (instance == null) instance = new LanSyncServer(context);
        return instance;
    }

    void setListener(Listener l) { this.listener = l; }

    boolean isRunning() { return running.get(); }
    String address() { return address; }
    int port() { return port; }
    String code() { return code; }
    String endpoint() { return isRunning() ? "http://" + address + ":" + port + PATH : ""; }
    String directory() { return dir == null ? "" : dir.getAbsolutePath(); }

    private void emit(String error) {
        final boolean on = running.get();
        final String addr = address;
        final int p = port;
        final String c = code;
        handler.post(new Runnable() {
            @Override public void run() {
                if (listener != null) listener.onStatus(on, addr, p, c, error);
            }
        });
    }

    void start() {
        if (running.get()) return;
        String ip = findLanIp();
        if (ip == null) {
            emit("未找到可用的局域网接口");
            return;
        }
        File base = context.getFilesDir();
        File folder = new File(base, "lan_sync");
        if (!folder.exists()) folder.mkdirs();
        dir = folder;
        address = ip;
        code = String.valueOf(100000 + new Random().nextInt(900000));
        try {
            int boundPort = PORT;
            ServerSocket ss = null;
            for (int attempt = 0; attempt < 5; attempt++) {
                try {
                    ss = new ServerSocket();
                    ss.setReuseAddress(false);
                    ss.bind(new java.net.InetSocketAddress(ip, boundPort));
                    break;
                } catch (Exception e) {
                    if (ss != null) try { ss.close(); } catch (Exception ignored) {}
                    ss = null;
                    boundPort++;
                }
            }
            if (ss == null) throw new IllegalStateException("端口不可用");
            server = ss;
            port = boundPort;
            running.set(true);
            acceptThread = new Thread(new Runnable() {
                @Override public void run() { acceptLoop(); }
            }, "lan-sync-http");
            acceptThread.setDaemon(true);
            acceptThread.start();
            try {
                discovery = new DatagramSocket(DISCOVERY_PORT);
                discovery.setBroadcast(true);
                discoverThread = new Thread(new Runnable() {
                    @Override public void run() { discoverLoop(); }
                }, "lan-sync-discover");
                discoverThread.setDaemon(true);
                discoverThread.start();
            } catch (Exception ignored) {}
            emit(null);
            handler.postDelayed(periodicMerge, 20000);
            mergeFromLanFolder();
        } catch (Exception e) {
            stop();
            emit("无法启动本机服务：" + e.getMessage());
        }
    }

    void stop() {
        running.set(false);
        handler.removeCallbacks(mergeRunnable);
        handler.removeCallbacks(periodicMerge);
        ServerSocket ss = server;
        server = null;
        if (ss != null) try { ss.close(); } catch (Exception ignored) {}
        DatagramSocket ds = discovery;
        discovery = null;
        if (ds != null) try { ds.close(); } catch (Exception ignored) {}
        emit(null);
    }

    /** 找出当前 WiFi 的私有 IPv4 地址，不绑定回环/移动数据地址。 */
    private static String findLanIp() {
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                String name = ni.getName().toLowerCase(Locale.US);
                if (name.startsWith("rmnet") || name.startsWith("ccmn") || name.startsWith("wwan")) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    String s = a.getHostAddress();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()
                            && (s.startsWith("192.168.") || s.startsWith("10.")
                            || (s.startsWith("172.") && isPrivate172(s)))) {
                        return s;
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static boolean isPrivate172(String ip) {
        try {
            int second = Integer.parseInt(ip.split("\\.")[1]);
            return second >= 16 && second <= 31;
        } catch (Exception e) { return false; }
    }

    private void acceptLoop() {
        while (running.get() && server != null) {
            try {
                final Socket s = server.accept();
                s.setSoTimeout(30000);
                Thread t = new Thread(new Runnable() {
                    @Override public void run() { handle(s); }
                }, "lan-sync-req");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (!running.get()) break;
            }
        }
    }

    static String deviceName(android.content.Context ctx) {
        String raw = Build.MODEL == null ? "" : Build.MODEL.trim();
        String brand = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String lower = raw.toLowerCase(java.util.Locale.ROOT);
        String display = raw;
        if (!brand.isEmpty() && lower.startsWith(brand.toLowerCase(java.util.Locale.ROOT))) {
            String rest = raw.substring(brand.length()).trim();
            if (!rest.isEmpty()) display = rest;
        }
        if (lower.contains("23054ra19c") || lower.contains("note 12t pro")) return "Redmi Note 12T Pro";
        if (lower.contains("24031pn0dc") || lower.contains("14 ultra") || lower.contains("14ultra")) return "小米14Ultra";
        if (lower.contains("jdread")) return "JDRead";
        return display.isEmpty() ? "梨子阅读" : display;
    }

    private String discoveryReply() {
        String id = SyncService.deviceCode(context);
        String name = deviceName(context).replace("\\", "").replace("\"", "");
        String model = Build.MODEL == null ? "" : Build.MODEL.replace("\\", "").replace("\"", "");
        return "{\"magic\":\"PEAREAD_LAN_REPLY_V1\",\"name\":\"" + name + "\","
                + "\"id\":\"" + id + "\",\"kind\":\"lite\",\"model\":\"" + model + "\","
                + "\"address\":\"" + address + "\",\"port\":" + port + "}";
    }

    private void discoverLoop() {
        byte[] buf = new byte[512];
        while (running.get() && discovery != null) {
            try {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                discovery.receive(packet);
                String text = new String(packet.getData(), 0, packet.getLength(), "UTF-8");
                if (text.indexOf(DISCOVER_MAGIC) < 0) continue;
                byte[] out = discoveryReply().getBytes("UTF-8");
                discovery.send(new DatagramPacket(out, out.length, packet.getSocketAddress()));
            } catch (Exception e) {
                if (!running.get()) break;
            }
        }
    }

    private static byte[] base64Decode(String s) {
        return android.util.Base64.decode(s, android.util.Base64.DEFAULT);
    }

    private boolean authorized(String auth) {
        if (auth == null || !auth.startsWith("Basic ")) return false;
        try {
            String raw = new String(base64Decode(auth.substring(6).trim()), "UTF-8");
            int sep = raw.indexOf(':');
            return sep >= 0 && "pearead".equals(raw.substring(0, sep))
                    && code.equals(raw.substring(sep + 1));
        } catch (Exception e) { return false; }
    }

    /**
     * 逐字节读取一行，绝不预读请求体。
     * 之前用 BufferedReader 读请求头会把 PUT 的前几 KB 数据缓冲进 Reader，
     * 随后从 socket.getInputStream() 读取数据就会丢失开头并卡到 30s 超时，
     * 导致主程序向 lite 写入快照失败。
     */
    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(256);
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') line.write(c);
            if (line.size() > 8192) throw new IOException("请求头过长");
        }
        if (c == -1 && line.size() == 0) return null;
        return new String(line.toByteArray(), "ISO-8859-1");
    }

    private static void drainBody(InputStream in, int length) {
        if (length <= 0) return;
        byte[] buf = new byte[8192];
        int left = length;
        try {
            while (left > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, left));
                if (n < 0) break;
                left -= n;
            }
        } catch (Exception ignored) {}
    }

    private void handle(Socket socket) {
        try {
            InputStream in = socket.getInputStream();
            String line = readHeaderLine(in);
            if (line == null || line.trim().length() == 0) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.US);
            String path = parts[1];
            String auth = null;
            int contentLength = 0;
            String header;
            while ((header = readHeaderLine(in)) != null && header.length() > 0) {
                int colon = header.indexOf(':');
                if (colon < 0) continue;
                String k = header.substring(0, colon).trim().toLowerCase(Locale.US);
                String v = header.substring(colon + 1).trim();
                if ("authorization".equals(k)) auth = v;
                else if ("content-length".equals(k)) {
                    try { contentLength = Integer.parseInt(v); } catch (Exception ignored) {}
                }
            }
            OutputStream out = socket.getOutputStream();
            if (!authorized(auth)) {
                drainBody(in, contentLength);
                writeResponse(out, 401, "Unauthorized",
                        "WWW-Authenticate: Basic realm=\"pearead\"\r\n",
                        "{\"error\":\"配对码不正确\"}".getBytes("UTF-8"));
                return;
            }
            if (PATH.equals(path) || (PATH.substring(0, PATH.length() - 1)).equals(path)
                    || "/".equals(path)) {
                drainBody(in, contentLength);
                if ("MKCOL".equals(method)) {
                    dir.mkdirs();
                    writeResponse(out, 201, "Created", "", null);
                } else if ("PROPFIND".equals(method)) {
                    propfind(out);
                } else {
                    writeResponse(out, 405, "Method Not Allowed", "", null);
                }
                return;
            }
            if (!path.startsWith(PATH)) {
                drainBody(in, contentLength);
                writeResponse(out, 404, "Not Found", "", null);
                return;
            }
            String name = path.substring(PATH.length());
            int cut = name.indexOf('?');
            if (cut >= 0) name = name.substring(0, cut);
            if (!NAME.matcher(name).matches() || name.contains("..")) {
                drainBody(in, contentLength);
                writeResponse(out, 404, "Not Found", "", null);
                return;
            }
            File f = new File(dir, name);
            if ("GET".equals(method) || "HEAD".equals(method)) {
                drainBody(in, contentLength);
                if (!f.isFile()) {
                    writeResponse(out, 404, "Not Found", "", null);
                    return;
                }
                String etag = etag(f);
                String headers = "ETag: " + etag + "\r\n"
                        + "Content-Type: application/octet-stream\r\n"
                        + "DA-Last-Modified: " + httpDate(f.lastModified()) + "\r\n";
                if ("HEAD".equals(method)) {
                    writeResponse(out, 200, "OK", headers + "Content-Length: " + f.length() + "\r\n", null);
                } else {
                    byte[] body = readAll(f);
                    writeResponse(out, 200, "OK", headers + "Content-Length: " + body.length + "\r\n", body);
                }
                return;
            }
            if ("PUT".equals(method)) {
                if (contentLength < 0 || contentLength > 32 * 1024 * 1024) {
                    writeResponse(out, 413, "Payload Too Large", "", null);
                    return;
                }
                byte[] body = new byte[contentLength];
                int off = 0;
                while (off < body.length) {
                    int n = in.read(body, off, body.length - off);
                    if (n < 0) break;
                    off += n;
                }
                if (off != body.length) {
                    writeResponse(out, 400, "Bad Request", "", null);
                    return;
                }
                dir.mkdirs();
                File tmp = new File(dir, name + ".tmp");
                FileOutputStream fos = new FileOutputStream(tmp);
                try { fos.write(body); } finally { fos.close(); }
                if (f.exists()) f.delete();
                tmp.renameTo(f);
                writeResponse(out, 201, "Created", "ETag: " + etag(f) + "\r\n", null);
                handler.removeCallbacks(mergeRunnable);
                handler.postDelayed(mergeRunnable, 800);
                return;
            }
            if ("DELETE".equals(method)) {
                drainBody(in, contentLength);
                if (f.exists()) f.delete();
                writeResponse(out, 204, "No Content", "", null);
                return;
            }
            drainBody(in, contentLength);
            writeResponse(out, 405, "Method Not Allowed", "", null);
        } catch (Exception e) {
            Log.w(TAG, "handle: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " " + e.getMessage()));
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private static String httpDate(long millis) {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new java.util.Date(millis));
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
            return b;
        } finally { in.close(); }
    }

    private static String etag(File f) {
        return "\"" + Long.toHexString(f.length()) + "-" + Long.toHexString(f.lastModified()) + "\"";
    }

    private void propfind(OutputStream out) throws Exception {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<d:multistatus xmlns:d=\"DAV:\">");
        b.append("<d:response><d:href>").append(PATH).append("</d:href><d:propstat><d:prop>"
                + "<d:resourcetype><d:collection/></d:resourcetype></d:prop>"
                + "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>");
        File[] files = dir == null ? null : dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.isFile() || !NAME.matcher(f.getName()).matches()) continue;
                b.append("<d:response><d:href>").append(PATH).append(f.getName())
                        .append("</d:href><d:propstat><d:prop><d:resourcetype/>"
                                + "<d:getetag>").append(etag(f))
                        .append("</d:getetag><d:getlastmodified>")
                        .append(httpDate(f.lastModified())).append("</d:getlastmodified>"
                                + "<d:getcontentlength>").append(f.length())
                        .append("</d:getcontentlength></d:prop>"
                                + "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>");
            }
        }
        b.append("</d:multistatus>");
        byte[] body = b.toString().getBytes("UTF-8");
        writeResponse(out, 207, "Multi-Status",
                "Content-Type: application/xml; charset=utf-8\r\n"
                        + "Content-Length: " + body.length + "\r\n", body);
    }

    private static void writeResponse(OutputStream out, int status, String reason,
                                      String extraHeaders, byte[] body) throws Exception {
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(status).append(' ')
                .append(reason).append("\r\nConnection: close\r\n");
        head.append(extraHeaders);
        if (body == null) head.append("Content-Length: 0\r\n");
        head.append("\r\n");
        out.write(head.toString().getBytes("UTF-8"));
        if (body != null && body.length > 0) out.write(body);
        out.flush();
    }

    /** 把局域网目录里的 CRDT 槽位合并进本机数据，并把本机槽位写回该目录。 */
    void mergeFromLanFolder() {
        if (!running.get() || dir == null || merging) return;
        merging = true;
        try {
            final String folder = dir.getAbsolutePath();
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        new SyncService(context).sync(
                                new LocalFolderTransport(folder),
                                new LiteShelf(context), new OnlineLibrary(context));
                    } catch (Exception ignored) {
                    } finally {
                        merging = false;
                    }
                }
            }, "lan-sync-merge");
            t.setDaemon(true);
            t.start();
        } catch (Exception e) {
            merging = false;
        }
    }

    /** 发现同一局域网内开启同步服务的设备。 */
    static List<String[]> discover(int timeoutMs) {
        List<String[]> found = new ArrayList<String[]>();
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket(0);
            socket.setBroadcast(true);
            socket.setSoTimeout(timeoutMs);
            byte[] packet = DISCOVER_MAGIC.getBytes("UTF-8");
            java.util.LinkedHashSet<InetAddress> targets = new java.util.LinkedHashSet<InetAddress>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof java.net.Inet4Address)) continue;
                    byte[] ip = a.getAddress();
                    int prefix = ni.getInterfaceAddresses().isEmpty() ? 24 : 0;
                    for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        if (ia.getAddress().equals(a)) prefix = ia.getNetworkPrefixLength();
                    }
                    if (prefix < 8 || prefix > 30) continue;
                    byte[] bc = ip.clone();
                    for (int bit = prefix; bit < 32; bit++) {
                        bc[bit / 8] |= (byte) (1 << (7 - bit % 8));
                    }
                    try { targets.add(InetAddress.getByAddress(bc)); } catch (Exception ignored) {}
                }
            }
            for (InetAddress target : targets) {
                try {
                    socket.send(new DatagramPacket(packet, packet.length, target, DISCOVERY_PORT));
                } catch (Exception ignored) {}
            }
            long deadline = System.currentTimeMillis() + timeoutMs;
            byte[] buf = new byte[512];
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket dp = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(dp);
                } catch (java.net.SocketTimeoutException e) { break; }
                String text = new String(dp.getData(), 0, dp.getLength(), "UTF-8");
                if (text.indexOf("PEAREAD_LAN_REPLY_V1") < 0) continue;
                try {
                    org.json.JSONObject o = new org.json.JSONObject(text);
                    String addr = o.optString("address", "");
                    int p = o.optInt("port", PORT);
                    String id = o.optString("id", "");
                    if (addr.length() > 0) {
                        boolean dup = false;
                        for (String[] item : found) if (item[1].equals(addr)) dup = true;
                        if (!dup) {
                            String label = o.optString("name", "");
                            if (label.length() == 0) label = o.optString("model", "");
                            if (label.length() == 0) label = id.length() > 0 ? "梨子阅读 · " + id : "梨子阅读";
                            found.add(new String[] { label, addr, String.valueOf(p) });
                        }
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        } finally {
            if (socket != null) socket.close();
        }
        return found;
    }
}
