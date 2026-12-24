package com.pearead.lite;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 封面加载：内存 LRU + SD 卡磁盘缓存，下载失败回退文字占位。
 * 与主程序 ShelfCoverImage 管线一致：远程 URL 落 PosterCache，本地路径直接读文件。
 * 全程 java.io / BitmapFactory，API19 兼容，无 GLES 依赖。
 */
final class CoverLoader {
    private static final String TAG = "CoverLoader";
    // 1GB 运存低配机：封面内存缓存按字节限 12MB，解码上限 360px，2 个下载线程。
    private static final int MEM_MAX_BYTES = 12 * 1024 * 1024;
    // novel-pic-r 签名大图实测 1.3MB；byteimg 免签小图约 20KB。留 2MB 上限兜底。
    // 落盘前先解码压缩，缓存文件只有 360px 小图，不把原始大图堆满 SD 卡。
    private static final long MAX_COVER_BYTES = 2 * 1024 * 1024L;

    private static volatile CoverLoader INSTANCE;

    /** 全进程单例：此前每个页面各自 new CoverLoader 会开 2 个线程，低配机同时开十几个下载线程导致 GC 抖动。 */
    static CoverLoader get(Context c) {
        CoverLoader x = INSTANCE;
        if (x == null) {
            synchronized (CoverLoader.class) {
                x = INSTANCE;
                if (x == null) {
                    x = new CoverLoader(c.getApplicationContext());
                    INSTANCE = x;
                }
            }
        }
        return x;
    }

    private final Context ctx;
    private final File diskDir;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    // 冷启动头 800ms 不解码/下载封面，让首帧先完成绘制（低配机避免 GC 抢占主线程）
    private final long readyAt;
    private final Handler main = new Handler(Looper.getMainLooper());
    // 正在下载中的 key：避免同一封面被 getView 反复触发重复下载
    private final java.util.Set<String> inFlight =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    // 同一 key 在途时的等待者：之前直接 return 会让复用条目永久空白（文学频道缺封面主因之一）
    private final Map<String, List<Waiter>> waiters =
            new java.util.HashMap<String, List<Waiter>>();
    private final LinkedHashMap<String, Bitmap> mem =
            new LinkedHashMap<String, Bitmap>(32, 0.75f, true);
    private int memBytes = 0;

    CoverLoader(Context c) {
        ctx = c;
        File sd = Environment.getExternalStorageDirectory();
        diskDir = new File(sd, "Books/.pearead_lite/covers");
        if (!diskDir.exists()) diskDir.mkdirs();
        readyAt = System.currentTimeMillis() + 800L;
    }

    interface Callback {
        void onBitmap(Bitmap b);
    }

    private static final class Waiter {
        final WeakReference<ImageView> view;
        final Callback cb;
        Waiter(ImageView v, Callback c) { view = new WeakReference<ImageView>(v); cb = c; }
    }

    /** 把解码好的 Bitmap 放进字节受限 LRU。 */
    private void memPut(String key, Bitmap b) {
        if (b == null || b.isRecycled()) return;
        int bytes = b.getRowBytes() * b.getHeight();
        synchronized (mem) {
            Bitmap old = mem.remove(key);
            if (old != null) memBytes -= old.getRowBytes() * old.getHeight();
            mem.put(key, b);
            memBytes += bytes;
            while (memBytes > MEM_MAX_BYTES && mem.size() > 1) {
                String eldest = mem.keySet().iterator().next();
                Bitmap evicted = mem.remove(eldest);
                if (evicted != null) memBytes -= evicted.getRowBytes() * evicted.getHeight();
            }
        }
    }

    private Bitmap memGet(String key) {
        synchronized (mem) {
            Bitmap b = mem.get(key);
            return (b != null && !b.isRecycled()) ? b : null;
        }
    }

    /**
     * 异步加载封面到 ImageView。key 用书 id，url 为空或失败时回调 null（调用方回退文字）。
     * view 的 tag 约定为字符串 key（与调用方 setTag(b.id) 一致），用于复用校验。
     */
    void load(final ImageView view, final String key, final String url) {
        load(view, key, url, null);
    }

    void load(final ImageView view, final String key, final String url, final Callback cb) {
        if (view == null) return;
        view.setTag(key);
        long wait = readyAt - System.currentTimeMillis();
        if (wait > 0) {
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    if (key.equals(view.getTag())) load(view, key, url, cb);
                }
            }, wait);
            return;
        }
        if (url == null || url.trim().length() == 0) {
            view.setImageBitmap(null);
            if (cb != null) cb.onBitmap(null);
            return;
        }
        // 1) 内存命中：直接设置（复用同一 Bitmap，不触发网络/解码）。
        Bitmap cached = memGet(key);
        if (cached != null) {
            view.setImageBitmap(cached);
            if (cb != null) cb.onBitmap(cached);
            return;
        }
        // 2) 磁盘命中也走后台解码：低配机在 getView 主线程连续解码会引发 GC 抖动与掉帧。
        //    getBitmap() 会先查内存→磁盘→网络，磁盘命中几乎瞬时返回。
        // 3) 需要联网：in-flight 去重，同一 key 只下载一次；
        //    后续同 key 的 view 挂到等待队列，下载完成后统一回填，避免永久空白。
        view.setImageBitmap(null); // 清除复用条目上一本书的封面
        synchronized (waiters) {
            if (inFlight.contains(key)) {
                List<Waiter> list = waiters.get(key);
                if (list == null) { list = new ArrayList<Waiter>(); waiters.put(key, list); }
                list.add(new Waiter(view, cb));
                return;
            }
            inFlight.add(key);
        }
        pool.execute(new Runnable() {
            @Override public void run() {
                Bitmap result = null;
                try {
                    result = getBitmap(key, url);
                } catch (Throwable t) {
                    // 后台线程吞掉 OOM 等异常，避免单张封面把整个 App 带崩。
                    Log.w(TAG, "cover load failed: " + t);
                } finally {
                    final Bitmap bmp = result;
                    synchronized (waiters) {
                        inFlight.remove(key);
                    }
                    main.post(new Runnable() {
                        @Override public void run() {
                            List<Waiter> list;
                            synchronized (waiters) { list = waiters.remove(key); }
                            // 防止 view 被复用显示到别的书：用字符串 tag 校验 key。
                            if (key.equals(view.getTag())) {
                                if (bmp != null) view.setImageBitmap(bmp);
                                if (cb != null) cb.onBitmap(bmp);
                            }
                            if (list != null) {
                                for (Waiter w : list) {
                                    ImageView iv = w.view.get();
                                    if (iv == null || !key.equals(iv.getTag())) continue;
                                    if (bmp != null) iv.setImageBitmap(bmp);
                                    if (w.cb != null) w.cb.onBitmap(bmp);
                                }
                            }
                        }
                    });
                }
            }
        });
    }

    /** 同步取封面（内存→磁盘→网络），失败返回 null。 */
    Bitmap getBitmap(String key, String url) {
        if (url == null || url.trim().length() == 0) return null;
        Bitmap b = memGet(key);
        if (b != null) return b;
        File f = diskFile(key);
        if (f.exists()) {
            b = decodeScaled(f);
            if (b != null) {
                memPut(key, b);
                return b;
            }
        }
        if (isRemote(url)) {
            try {
                byte[] bytes = download(url);
                if (bytes != null && bytes.length > 0) {
                    b = decodeScaled(bytes);
                    if (b != null) {
                        // 先解码再压缩落盘：1.3MB 原始签名大图只留约 20KB 的 360px 小图
                        FileOutputStream out = new FileOutputStream(f);
                        try { b.compress(Bitmap.CompressFormat.JPEG, 82, out); } finally { out.close(); }
                        memPut(key, b);
                        return b;
                    }
                    Log.w(TAG, "cover decode failed: " + key + " " + url);
                } else {
                    Log.w(TAG, "cover empty: " + key + " " + url);
                }
            } catch (Exception e) {
                Log.w(TAG, "cover download failed: " + e.getMessage() + " " + url);
            }
        } else {
            // 本地路径（JS 书源可能给 file:// 或绝对路径）
            try {
                String path = url.startsWith("file://") ? url.substring(7) : url;
                File local = new File(path);
                if (local.exists()) {
                    b = decodeScaled(local);
                    if (b != null) {
                        memPut(key, b);
                        return b;
                    }
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    private File diskFile(String key) {
        String name = key.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (name.length() > 100) name = name.substring(0, 100);
        return new File(diskDir, name + ".jpg");
    }

    private static boolean isRemote(String url) {
        String u = url.toLowerCase();
        return u.startsWith("http://") || u.startsWith("https://");
    }

    private static byte[] download(String url) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            if (c instanceof javax.net.ssl.HttpsURLConnection) {
                javax.net.ssl.HttpsURLConnection hs = (javax.net.ssl.HttpsURLConnection) c;
                javax.net.ssl.SSLSocketFactory f = Tls.modernSslFactory();
                if (f != null) hs.setSSLSocketFactory(f);
                hs.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                    @Override public boolean verify(String h, javax.net.ssl.SSLSession s) { return true; }
                });
            }
            c.setRequestMethod("GET");
            c.setConnectTimeout(5000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 4.4.2; JDRead) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Mobile Safari/537.36");
            c.setRequestProperty("Referer", "https://fanqienovel.com/");
            int s = c.getResponseCode();
            if (s < 200 || s >= 300) {
                Log.w(TAG, "cover http " + s + ": " + url);
                return null;
            }
            // API19 没有 getContentLengthLong()，用 getContentLength() 避免 NoSuchMethodError
            int declared = c.getContentLength();
            if (declared > MAX_COVER_BYTES) {
                Log.w(TAG, "cover too large " + declared + ": " + url);
                return null;
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(8192);
            InputStream in = c.getInputStream();
            try {
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_COVER_BYTES) return null;
                    out.write(buf, 0, n);
                }
            } finally { in.close(); }
            return out.toByteArray();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 限制解码尺寸，避免大图占用过多内存（对齐主程序 shelfCoverDecodeWidth 上限 1536）。 */
    private static Bitmap decodeScaled(File f) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            o.inSampleSize = calcSample(o.outWidth, o.outHeight);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap decodeScaled(byte[] bytes) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
            o.inSampleSize = calcSample(o.outWidth, o.outHeight);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        } catch (Exception e) {
            return null;
        }
    }

    private static int calcSample(int w, int h) {
        int max = 360; // 低配机封面显示约 130x180px，360px 足够清晰且内存降约 2.8 倍
        int sample = 1;
        while (w / sample > max || h / sample > max) sample *= 2;
        return sample;
    }
}
