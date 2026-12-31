package com.pearead.lite;

import android.app.Activity;
import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.List;

/**
 * lite版后台章节缓存管理器（Android 4.4 兼容，零第三方依赖）。
 * 统一承接书架/详情页/阅读页发起的批量缓存：进度弹窗显示百分比与章节数、
 * 支持取消与转入后台；转入后台后由通知栏持续显示进度，完成后发通知并 Toast 提示。
 */
final class CacheManager {
    private static final int NOTIFY_PROGRESS = 0x7a1101;
    private static final int NOTIFY_DONE = 0x7a1102;
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static CacheManager current;

    private final Context app;
    private final OnlineLibrary.CancelFlag cancelFlag = new OnlineLibrary.CancelFlag();
    private final NotificationManager nm;
    private final PendingIntent statusIntent;
    private final Runnable onDone;
    private final String title;
    private final int total;

    private volatile boolean running;
    private volatile boolean cancelled;
    private volatile int done;
    private volatile int succeeded;
    private long lastNotifyMs;

    private CacheManager(Context ctx, String title, int total, Runnable onDone) {
        this.app = ctx.getApplicationContext();
        this.title = title == null ? "" : title;
        this.total = total;
        this.onDone = onDone;
        this.nm = (NotificationManager) this.app.getSystemService(Context.NOTIFICATION_SERVICE);
        this.statusIntent = PendingIntent.getActivity(this.app, 0,
                new Intent(this.app, CacheStatusActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** 发起一次后台缓存；已有任务在跑时返回 false 并提示。 */
    static synchronized boolean start(Context ctx, String title,
                                      OnlineLibrary lib, OnlineLibrary.OnlineBook book,
                                      List<NetSource.Chapter> chapters, int from, int count,
                                      Runnable onDone) {
        final int total = Math.min(count, chapters.size() - from);
        if (total <= 0 || from < 0 || book == null) return false;
        if (current != null && current.running) {
            Toast.makeText(ctx, "已有缓存任务进行中，可在后台缓存窗口查看", Toast.LENGTH_SHORT).show();
            return false;
        }
        final CacheManager m = new CacheManager(ctx, title, total, onDone);
        current = m;
        m.running = true;
        m.notifyProgress();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    m.succeeded = lib.cacheRange(book, chapters, from, total,
                            new OnlineLibrary.ProgressCallback() {
                                @Override public void onProgress(int p, int t) {
                                    m.done = p;
                                    long now = System.currentTimeMillis();
                                    if (now - m.lastNotifyMs >= 600 || p >= t) m.notifyProgress();
                                }
                            }, m.cancelFlag);
                } catch (Throwable ignored) {
                    m.succeeded = m.done;
                } finally {
                    m.running = false;
                    if (m.nm != null) m.nm.cancel(NOTIFY_PROGRESS);
                    m.notifyDone();
                    if (m.onDone != null) {
                        UI.post(new Runnable() {
                            @Override public void run() {
                                try { m.onDone.run(); } catch (Throwable ignored) {}
                            }
                        });
                    }
                }
            }
        }, "pearead-cache").start();
        return true;
    }

    static CacheManager current() { return current; }

    static void cancel(Context ctx) {
        CacheManager m = current;
        if (m == null || !m.running) return;
        m.cancelFlag.cancel();
        m.cancelled = true;
        m.notifyProgress();
        Toast.makeText(ctx, "已取消缓存（已完成的章节会保留）", Toast.LENGTH_SHORT).show();
    }

    /** 与当前后台缓存绑定的进度弹窗；取消/后台缓存按钮直接操作同一个任务。 */
    static Dialog showProgressDialog(final Activity act) {
        final CacheManager m = current;
        if (m == null || !m.running) return null;
        final Dialog[] pdRef = new Dialog[1];
        pdRef[0] = InkProgress.showDeterminate(act, "缓存章节", m.total,
                new Runnable() {
                    @Override public void run() {
                        CacheManager.cancel(act);
                        if (pdRef[0] != null) pdRef[0].dismiss();
                    }
                },
                new Runnable() {
                    @Override public void run() {
                        if (pdRef[0] != null) pdRef[0].dismiss();
                        Toast.makeText(act, "已转入后台缓存，完成后会提示", Toast.LENGTH_SHORT).show();
                    }
                });
        final Dialog pd = pdRef[0];
        final Handler tick = new Handler(Looper.getMainLooper());
        final Runnable refresh = new Runnable() {
            @Override public void run() {
                if (!m.running) {
                    pd.dismiss();
                    return;
                }
                InkProgress.update(pd, m.done, m.total);
                tick.postDelayed(this, 240L);
            }
        };
        pd.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) { tick.removeCallbacks(refresh); }
        });
        tick.postDelayed(refresh, 240L);
        return pd;
    }

    boolean isRunning() { return running; }
    boolean isCancelled() { return cancelled; }
    int done() { return done; }
    int total() { return total; }
    int succeeded() { return succeeded; }
    String title() { return title; }

    private void notifyProgress() {
        lastNotifyMs = System.currentTimeMillis();
        if (nm == null) return;
        int pct = total > 0 ? Math.min(100, done * 100 / total) : 0;
        String text = (cancelled ? "正在取消… " : "")
                + done + " / " + total + " 章 · " + pct + "%";
        Notification n = new Notification.Builder(app)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("缓存章节" + (title.length() > 0 ? " · " + title : ""))
                .setContentText(text)
                .setContentIntent(statusIntent)
                .setOngoing(true)
                .setAutoCancel(false)
                .build();
        nm.notify(NOTIFY_PROGRESS, n);
    }

    private void notifyDone() {
        if (nm == null) return;
        String text = cancelled
                ? "已取消，成功缓存 " + succeeded + " 章"
                : "已缓存 " + succeeded + " 章，可离线阅读";
        Notification n = new Notification.Builder(app)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(cancelled ? "缓存已取消" : "缓存完成")
                .setContentText(text)
                .setContentIntent(statusIntent)
                .setOngoing(false)
                .setAutoCancel(true)
                .build();
        nm.notify(NOTIFY_DONE, n);
        if (cancelled) return;
        UI.post(new Runnable() {
            @Override public void run() {
                try {
                    Toast.makeText(app,
                            "缓存完成：已缓存 " + succeeded + " 章，可离线阅读",
                            Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {}
            }
        });
    }

    private CacheManager() { throw new AssertionError(); }
}
