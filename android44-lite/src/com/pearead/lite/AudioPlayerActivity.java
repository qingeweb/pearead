package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * lite版听书播放页（功能对齐主程序 AudioPage）。
 *
 * 封面/简介/章节目录、播放/暂停、上下章、进度拖动、语速、定时关闭、
 * 跳过片头片尾、跟读字幕、章节缓存、手动加书架；进度写入 MediaStore
 * 并通过 SyncService 以 h|audio| 与主程序双向同步。
 *
 * 播放由 AudioPlayService 托管（前台服务 + 系统 TTS），退出页面仍可继续听。
 */
public class AudioPlayerActivity extends Activity {

    private MediaStore mediaStore;
    private MediaStore.Item item;
    private String mediaId = "";
    private String bookId = "";
    private String title = "";
    private String author = "";
    private String coverUrl = "";
    private String intro = "";

    private final List<FanqieApi.Chapter> chapters = new ArrayList<FanqieApi.Chapter>();
    private int chapterIndex = 0;
    private final List<String> paragraphs = new ArrayList<String>();

    private TextView shelfBtn;
    private TextView chapterBtn;
    private TextView statusView;
    private TextView subtitleView;
    private TextView playBtn;
    private TextView rateBtn;
    private TextView timerBtn;
    private SeekBar seek;
    private boolean playing = false;
    private int paraIndex = 0;
    private float rate = 1.0f;
    private int timerMinutes = 0;
    private boolean timerEnd = false;
    private boolean official = false;
    private String audioItemId = "";
    private String audioBookId = "";   // 真人讲书专辑 abook_id；智能朗读时等于原著 bookId
    private FanqieCore.ToneSet toneSet = null;
    private TextView toneBtn;
    private boolean realAudio = false;
    private String plainPath = "";
    private int audioDurationSec = 0;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String state = i.getStringExtra(AudioPlayService.EXTRA_STATE);
            if ("chapter_end".equals(state)) {
                if (chapterIndex + 1 < chapters.size()) switchChapter(chapterIndex + 1, true);
                return;
            }
            playing = AudioPlayService.STATE_PLAYING.equals(state);
            paraIndex = i.getIntExtra(AudioPlayService.EXTRA_POS, paraIndex);
            rate = i.getFloatExtra("rate", rate);
            timerMinutes = i.getIntExtra("timerMinutes", timerMinutes);
            timerEnd = i.getBooleanExtra("timerEnd", timerEnd);
            ui();
            saveProgress();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mediaStore = new MediaStore(this);
        mediaId = orEmpty(getIntent().getStringExtra("mediaId"));
        bookId = orEmpty(getIntent().getStringExtra("bookId"));
        title = orEmpty(getIntent().getStringExtra("title"));
        author = orEmpty(getIntent().getStringExtra("author"));
        coverUrl = orEmpty(getIntent().getStringExtra("cover"));
        intro = orEmpty(getIntent().getStringExtra("intro"));
        official = "1".equals(getIntent().getStringExtra("official"));
        audioItemId = orEmpty(getIntent().getStringExtra("audioItemId"));
        if (mediaId.length() == 0) mediaId = MediaStore.safeMediaId(MediaStore.KIND_AUDIO, bookId);
        item = mediaStore.ensure(MediaStore.KIND_AUDIO, mediaId);
        mediaStore.putMeta(MediaStore.KIND_AUDIO, mediaId, title, coverUrl, author, intro,
                "fanqie", "", bookId);
        chapterIndex = getIntent().getIntExtra("chapterIndex", item.chapterIndex);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(6), dp(10), dp(4));
        // 返回键与标题尺寸统一到其他页面（44dp 触控区 + 18sp 标题）
        ImageView back = new ImageView(this);
        back.setImageDrawable(NavIcons.get(NavIcons.BACK, false));
        back.setScaleType(ImageView.ScaleType.FIT_CENTER);
        back.setFocusable(false);
        back.setPadding(dp(4), dp(6), dp(6), dp(6));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        top.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView name = new TextView(this);
        name.setText(title);
        InkUI.setSp(name, 18);
        name.setTextColor(Theme.TEXT[0]);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        shelfBtn = pill(item.inShelf ? "已在书架" : "加书架", new View.OnClickListener() {
            @Override public void onClick(View v) { toggleShelf(); }
        });
        top.addView(shelfBtn);
        root.addView(top);

        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setPadding(dp(10), dp(2), dp(10), dp(4));
        chapterBtn = pill("章节目录", new View.OnClickListener() {
            @Override public void onClick(View v) { showChapters(); }
        });
        tools.addView(chapterBtn);
        if (official) {
            toneBtn = pill("真人讲书", new View.OnClickListener() {
                @Override public void onClick(View v) { showTonePicker(); }
            });
            tools.addView(toneBtn);
        }
        tools.addView(pill("缓存", new View.OnClickListener() {
            @Override public void onClick(View v) { cacheChapter(); }
        }));
        tools.addView(pill("设置", new View.OnClickListener() {
            @Override public void onClick(View v) { showSettings(); }
        }));
        root.addView(tools);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setPadding(dp(12), dp(6), dp(12), dp(6));
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundDrawable(InkUI.coverCardBorder());
        head.addView(cover, new LinearLayout.LayoutParams(dp(78), dp(104)));
        CoverLoader.get(this).load(cover, "audio:" + coverUrl, coverUrl);
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.setPadding(dp(10), 0, 0, 0);
        TextView t = new TextView(this);
        t.setText(title);
        InkUI.setSp(t, 18);
        t.setTextColor(Theme.TEXT[0]);
        t.setMaxLines(2);
        meta.addView(t);
        TextView a = new TextView(this);
        a.setText(author.length() > 0 ? author : "有声书");
        InkUI.setSp(a, 13);
        a.setTextColor(Theme.HINT[0]);
        meta.addView(a);
        TextView d = new TextView(this);
        d.setText(intro.length() > 90 ? intro.substring(0, 90) + "…" : intro);
        InkUI.setSp(d, 12);
        d.setTextColor(Theme.HINT[0]);
        d.setMaxLines(3);
        meta.addView(d);
        head.addView(meta, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(head);

        statusView = new TextView(this);
        statusView.setGravity(Gravity.CENTER);
        InkUI.setSp(statusView, 14);
        statusView.setTextColor(Theme.TEXT[0]);
        statusView.setPadding(dp(12), dp(8), dp(12), dp(4));
        root.addView(statusView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        subtitleView = new TextView(this);
        subtitleView.setGravity(Gravity.CENTER);
        InkUI.setSp(subtitleView, 15);
        subtitleView.setTextColor(Theme.TEXT[0]);
        subtitleView.setPadding(dp(16), dp(6), dp(16), dp(6));
        subtitleView.setMinHeight(dp(80));
        root.addView(subtitleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        seek = new SeekBar(this);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) action(AudioPlayService.ACTION_SEEK, "pos", p);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(seek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout transport = new LinearLayout(this);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        transport.setGravity(Gravity.CENTER_VERTICAL);
        transport.setPadding(dp(10), dp(6), dp(10), dp(10));
        transport.addView(pill("目录", new View.OnClickListener() {
            @Override public void onClick(View v) { showChapters(); }
        }));
        transport.addView(pill("上一章", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (chapterIndex > 0) switchChapter(chapterIndex - 1, playing);
            }
        }), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        playBtn = pill("播放", new View.OnClickListener() {
            @Override public void onClick(View v) { action(AudioPlayService.ACTION_TOGGLE, null, 0); }
        });
        playBtn.setPadding(dp(22), dp(10), dp(22), dp(10));
        transport.addView(playBtn);
        transport.addView(pill("下一章", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (chapterIndex + 1 < chapters.size()) switchChapter(chapterIndex + 1, playing);
            }
        }), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        timerBtn = pill("定时", new View.OnClickListener() {
            @Override public void onClick(View v) { showTimer(); }
        });
        transport.addView(timerBtn);
        root.addView(transport);

        rateBtn = pill("语速 1.0×", new View.OnClickListener() {
            @Override public void onClick(View v) { showRates(); }
        });
        rateBtn.setGravity(Gravity.CENTER);
        root.addView(rateBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        InkUI.apply(this);
        registerReceiver(receiver, new IntentFilter(AudioPlayService.ACTION_STATE));
        rate = getSharedPreferences("pearead_lite_audio", MODE_PRIVATE).getFloat("rate", 1.0f);
        loadChapters();
        ui();
    }

    private void ui() {
        playBtn.setText(playing ? "暂停" : "播放");
        rateBtn.setText("语速 " + rate + "×（点击切换）");
        timerBtn.setText(timerEnd ? "定时：听完本章" : (timerMinutes > 0 ? "定时：" + timerMinutes + "分" : "定时"));
        statusView.setText(chapterIndex < chapters.size()
                ? chapters.get(chapterIndex).title : "暂无章节");
        if (realAudio) {
            audioDurationSec = AudioPlayService.durationSec();
            int max = Math.max(1, audioDurationSec > 0 ? audioDurationSec : 3600);
            seek.setMax(max);
            seek.setProgress(Math.max(0, Math.min(paraIndex, max)));
            subtitleView.setText("");
            return;
        }
        if (!paragraphs.isEmpty()) {
            int p = Math.max(0, Math.min(paraIndex, paragraphs.size() - 1));
            subtitleView.setText(paragraphs.get(p));
            seek.setMax(Math.max(1, paragraphs.size() - 1));
            seek.setProgress(p);
        }
    }

    private void toggleShelf() {
        boolean next = !item.inShelf;
        mediaStore.setInShelf(MediaStore.KIND_AUDIO, mediaId, next);
        item.inShelf = next;
        shelfBtn.setText(next ? "已在书架" : "加书架");
        Toast.makeText(this, next ? "已加入书架" : "已移出书架", Toast.LENGTH_SHORT).show();
    }

    private void action(String act, String key, Object value) {
        Intent i = new Intent(this, AudioPlayService.class);
        i.putExtra(AudioPlayService.EXTRA_ACTION, act);
        if (key != null) {
            if (key.equals("pos")) i.putExtra(AudioPlayService.EXTRA_POS, (Integer) value);
            else if (key.equals("rate")) i.putExtra(AudioPlayService.EXTRA_VALUE, (Float) value);
            else i.putExtra(AudioPlayService.EXTRA_VALUE, (Integer) value);
        }
        startService(i);
    }

    private void setupService() {
        Intent i = new Intent(this, AudioPlayService.class);
        i.putExtra(AudioPlayService.EXTRA_ACTION, AudioPlayService.ACTION_SETUP);
        i.putExtra(AudioPlayService.EXTRA_TITLE, title);
        i.putExtra(AudioPlayService.EXTRA_CHAPTER,
                chapterIndex < chapters.size() ? chapters.get(chapterIndex).title : "");
        i.putExtra("chapterIndex", chapterIndex);
        i.putExtra("chapterCount", chapters.size());
        i.putExtra("mediaId", mediaId);
        i.putExtra(AudioPlayService.EXTRA_POS, paraIndex);
        i.putExtra("realAudio", realAudio ? "1" : "0");
        i.putExtra("mediaPath", plainPath);
        startService(i);
        AudioPlayService.paragraphs = new ArrayList<String>(paragraphs);
        // 静态字段必须在 SETUP 之后设置：Service 的 onStartCommand 同步执行。
        AudioPlayService.paragraphs = new ArrayList<String>(paragraphs);
    }

    private void loadChapters() {
        statusView.setText("加载目录…");
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try {
                    List<FanqieApi.Chapter> got = null;
                    if (official) {
                        audioBookId = bookId;
                        try {
                            toneSet = FanqieCore.audioTones(bookId);
                            // 默认优先真人讲书（audio_tones 的 abook_id 即独立有声书专辑）。
                            if (toneSet != null && !toneSet.narrators.isEmpty()) {
                                audioBookId = toneSet.narrators.get(0).abookId;
                            }
                        } catch (Exception ignored) {}
                        try { got = FanqieCore.directory(audioBookId); } catch (Exception ignored) {}
                        if ((got == null || got.isEmpty()) && !audioBookId.equals(bookId)) {
                            audioBookId = bookId;
                            try { got = FanqieCore.directory(bookId); } catch (Exception ignored) {}
                        }
                    } else {
                        audioBookId = bookId;
                    }
                    if (got == null || got.isEmpty()) {
                        try { got = FanqieApi.directory(bookId); } catch (Exception ignored) {}
                    }
                    // 有声书搜索结果的 ID 可能没有小说目录：按书名回退到同名小说，用系统 TTS 朗读正文。
                    if (got == null || got.isEmpty()) {
                        String clean = title.replaceAll("（[^）]*）|\\([^)]*\\)|多人有声剧|主播：.*", "")
                                .replaceAll("[｜|].*$", "").trim();
                        if (clean.length() > 0) {
                            List<FanqieApi.Book> found = FanqieApi.search(clean, 0);
                            for (FanqieApi.Book b : found) {
                                if (b.id.equals(bookId)) continue;
                                try {
                                    List<FanqieApi.Chapter> alt = FanqieApi.directory(b.id);
                                    if (alt != null && !alt.isEmpty()) { got = alt; bookId = b.id; break; }
                                } catch (Exception ignored) {}
                            }
                        }
                    }
                    return got == null || got.isEmpty()
                            ? new IllegalStateException("暂无章节目录") : got;
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                if (r instanceof Throwable) {
                    statusView.setText("该书暂不支持朗读，点此朗读书架小说");
                    statusView.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            startActivity(new Intent(AudioPlayerActivity.this, TtsListenActivity.class));
                        }
                    });
                    return;
                }
                @SuppressWarnings("unchecked")
                List<FanqieApi.Chapter> got = (List<FanqieApi.Chapter>) r;
                chapters.clear();
                chapters.addAll(got);
                if (chapterIndex >= chapters.size()) chapterIndex = 0;
                updateToneLabel();
                loadChapter();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void loadChapter() {
        if (chapterIndex < 0 || chapterIndex >= chapters.size()) return;
        final FanqieApi.Chapter ch = chapters.get(chapterIndex);
        statusView.setText(official ? "加载有声书…" : "加载正文…");
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                if (official) {
                    try {
                        File plain = prepareRealAudio(ch);
                        if (plain != null) return new RealAudio(plain.getAbsolutePath());
                        return new IllegalStateException("音频文件为空");
                    } catch (Exception e) { return e; }
                }
                try {
                    FanqieApi.Content c = FanqieApi.content(ch.id);
                    List<String> ps = splitParagraphs(c.text);
                    return ps.isEmpty() ? new IllegalStateException("本章暂无正文") : ps;
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                if (r instanceof RealAudio) {
                    realAudio = true;
                    plainPath = ((RealAudio) r).path;
                    paragraphs.clear();
                    paraIndex = 0;
                    setupService();
                    ui();
                    saveProgress();
                    action(AudioPlayService.ACTION_PLAY, null, 0);
                    return;
                }
                realAudio = false;
                plainPath = "";
                if (r instanceof Throwable) {
                    statusView.setText("正文加载失败：" + ((Throwable) r).getMessage());
                    return;
                }
                @SuppressWarnings("unchecked")
                List<String> ps = (List<String>) r;
                paragraphs.clear();
                paragraphs.addAll(ps);
                paraIndex = 0;
                setupService();
                ui();
                saveProgress();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void updateToneLabel() {
        if (toneBtn == null) return;
        if (toneSet != null && toneSet.narrators.size() > 0) {
            if (audioBookId.equals(bookId)) toneBtn.setText("智能朗读");
            else {
                for (FanqieCore.Narrator n : toneSet.narrators) {
                    if (n.abookId.equals(audioBookId)) {
                        toneBtn.setText(n.title.replaceFirst("^主播：", ""));
                        break;
                    }
                }
            }
        } else toneBtn.setText("智能朗读");
    }

    /** 切换真人讲书主播 / 智能朗读。 */
    private void showTonePicker() {
        final List<String> labels = new ArrayList<String>();
        final List<String> ids = new ArrayList<String>();
        if (toneSet != null) for (FanqieCore.Narrator n : toneSet.narrators) {
            labels.add("真人 · " + n.title);
            ids.add(n.abookId);
        }
        labels.add("智能朗读");
        ids.add(bookId);
        String[] items = labels.toArray(new String[labels.size()]);
        new android.app.AlertDialog.Builder(this)
                .setTitle("音色")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        String next = ids.get(which);
                        if (next.equals(audioBookId)) return;
                        audioBookId = next;
                        chapterIndex = 0;
                        chapters.clear();
                        paragraphs.clear();
                        updateToneLabel();
                        loadChapters();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 官方真人有声书：playinfo -> 下载加密 MP4 -> CENC 解密为本地明文 MP4。 */
    private File prepareRealAudio(FanqieApi.Chapter ch) throws Exception {
        File dir = new File(getFilesDir(), "audio_cache");
        if (!dir.exists()) dir.mkdirs();
        String key = Crdt.sha256Hex(Crdt.utf8(audioBookId + "|" + ch.id));
        File plain = new File(dir, key + ".mp4");
        if (plain.exists() && plain.length() > 1024) return plain;
        File enc = new File(dir, key + ".enc.mp4");
        FanqieCore.AudioStream stream = null;
        String[] tones = audioBookId.equals(bookId)
                ? new String[]{"1", "99", "2", "0"} : new String[]{"0", "1", "2"};
        Exception last = null;
        for (String tone : tones) {
            try { stream = FanqieCore.audioPlayinfo(audioBookId, ch.id, tone); break; }
            catch (Exception e) { last = e; }
        }
        if (stream == null) throw last != null ? last : new IllegalStateException("playinfo 无音频");
        downloadToFile(stream.url, enc);
        if (stream.encrypted) {
            if (!CencJni.available()) throw new IllegalStateException("CENC 库不可用: " + CencJni.loadError());
            int rc = CencJni.decryptMp4(enc.getAbsolutePath(), plain.getAbsolutePath(),
                    FanqieSign.hexBytes(stream.keyHex));
            if (rc != 0) throw new IllegalStateException("CENC 解密失败: " + CencJni.lastError());
        } else {
            java.io.FileInputStream in = new java.io.FileInputStream(enc);
            java.io.FileOutputStream out = new java.io.FileOutputStream(plain);
            try {
                byte[] b = new byte[16384]; int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            } finally { in.close(); out.close(); }
        }
        enc.delete();
        return plain.exists() && plain.length() > 1024 ? plain : null;
    }

    private static void downloadToFile(String url, File dst) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        if (c instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.HttpsURLConnection hs = (javax.net.ssl.HttpsURLConnection) c;
            javax.net.ssl.SSLSocketFactory f = Tls.modernSslFactory();
            if (f != null) hs.setSSLSocketFactory(f);
            hs.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                @Override public boolean verify(String h, javax.net.ssl.SSLSession s) { return true; }
            });
        }
        c.setRequestMethod("GET");
        c.setConnectTimeout(20000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", "com.dragon.read");
        int code = c.getResponseCode();
        java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (code != 200 || in == null) throw new IllegalStateException("音频下载 HTTP " + code);
        java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
        try {
            byte[] b = new byte[32768]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        } finally { in.close(); out.close(); c.disconnect(); }
    }

    private static final class RealAudio {
        final String path;
        RealAudio(String p) { path = p; }
    }

    private void switchChapter(int index, final boolean resume) {
        if (index < 0 || index >= chapters.size()) return;
        action(AudioPlayService.ACTION_PAUSE, null, 0);
        chapterIndex = index;
        paraIndex = 0;
        loadChapter();
        if (resume) {
            new android.os.Handler().postDelayed(new Runnable() {
                @Override public void run() {
                    if (!paragraphs.isEmpty() || realAudio) action(AudioPlayService.ACTION_PLAY, null, 0);
                }
            }, 400);
        }
    }

    private void cacheChapter() {
        if (chapters.isEmpty()) { Toast.makeText(this, "暂无章节", Toast.LENGTH_SHORT).show(); return; }
        final android.app.Dialog pd = InkProgress.show(this, "", realAudio || official ? "缓存本章音频…" : "缓存本章正文…", true, false);
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try {
                    if (official && prepareRealAudio(chapters.get(chapterIndex)) != null) return null;
                    FanqieApi.Content c = FanqieApi.content(chapters.get(chapterIndex).id);
                    java.io.File dir = new java.io.File(getFilesDir(), "audio_cache");
                    if (!dir.exists()) dir.mkdirs();
                    java.io.File f = new java.io.File(dir, Crdt.sha256Hex(Crdt.utf8(
                            bookId + "|" + chapterIndex)) + ".txt");
                    java.io.FileOutputStream out = new java.io.FileOutputStream(f);
                    try { out.write(c.text.getBytes("UTF-8")); } finally { out.close(); }
                    return null;
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                if (pd != null && pd.isShowing()) pd.dismiss();
                Toast.makeText(AudioPlayerActivity.this,
                        r instanceof Throwable ? "缓存失败" : "本章已缓存", Toast.LENGTH_SHORT).show();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void showChapters() {
        if (chapters.isEmpty()) { Toast.makeText(this, "目录还没加载好", Toast.LENGTH_SHORT).show(); return; }
        int n = Math.min(chapters.size(), 300);
        CharSequence[] names = new CharSequence[n];
        for (int i = 0; i < n; i++) names[i] = (i + 1) + ". " + chapters.get(i).title;
        new InkDialog(this)
                .setTitle("章节目录")
                .setSingleChoiceItems(names, Math.min(chapterIndex, n - 1),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                d.dismiss();
                                switchChapter(which, playing);
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showRates() {
        final String[] labels = {"0.75×", "1.0×", "1.25×", "1.5×", "2.0×"};
        final float[] vals = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
        int sel = 1;
        for (int i = 0; i < vals.length; i++) if (Math.abs(rate - vals[i]) < 0.01f) sel = i;
        new InkDialog(this)
                .setTitle("语速")
                .setSingleChoiceItems(labels, sel, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        rate = vals[which];
                        action(AudioPlayService.ACTION_RATE, "rate", rate);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showTimer() {
        final String[] labels = {"关闭定时", "听完本章", "15 分钟后", "30 分钟后", "60 分钟后"};
        final int[] vals = {0, -2, 15, 30, 60};
        int sel = timerEnd ? 1 : (timerMinutes == 15 ? 2 : timerMinutes == 30 ? 3 : timerMinutes == 60 ? 4 : 0);
        new InkDialog(this)
                .setTitle("定时关闭")
                .setSingleChoiceItems(labels, sel, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        action(AudioPlayService.ACTION_TIMER, "value", vals[which]);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showSettings() {
        final String[] labels = {
                "语速", "定时关闭", "跳过片头片尾", "朗读引擎", "跟读字幕：开/关", "停止后台播放"
        };
        new InkDialog(this)
                .setTitle("播放设置")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) showRates();
                        else if (which == 1) showTimer();
                        else if (which == 2) showSkipPoints();
                        else if (which == 3) showEngine();
                        else if (which == 4) Toast.makeText(AudioPlayerActivity.this,
                                "正文区即为跟读字幕", Toast.LENGTH_SHORT).show();
                        else action(AudioPlayService.ACTION_STOP, null, 0);
                    }
                })
                .show();
    }

    private void showSkipPoints() {
        String[] labels = {"跳过片头 0 段", "跳过片头 1 段", "跳过片头 2 段", "跳过片尾 0 段", "跳过片尾 1 段"};
        new InkDialog(this)
                .setTitle("跳过片头片尾")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which <= 2) {
                            AudioPlayService.skipHead = which;
                            getSharedPreferences("pearead_lite_audio", MODE_PRIVATE)
                                    .edit().putInt("skip_head", which).apply();
                        } else {
                            AudioPlayService.skipTail = which - 3;
                            getSharedPreferences("pearead_lite_audio", MODE_PRIVATE)
                                    .edit().putInt("skip_tail", which - 3).apply();
                        }
                        Toast.makeText(AudioPlayerActivity.this, "已保存", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void showEngine() {
        String[] labels = {"系统朗读（离线）", "在线朗读（需联网）"};
        new InkDialog(this)
                .setTitle("朗读引擎")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        AudioPlayService.engine = which == 0 ? "system" : "online";
                        getSharedPreferences("pearead_lite_audio", MODE_PRIVATE)
                                .edit().putString("engine", AudioPlayService.engine).apply();
                        Toast.makeText(AudioPlayerActivity.this, "下次播放生效", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void saveProgress() {
        if (chapters.isEmpty()) return;
        if (realAudio) {
            audioDurationSec = AudioPlayService.durationSec();
            double frac = audioDurationSec > 0
                    ? Math.min(1.0, Math.max(0.0, paraIndex / (double) audioDurationSec)) : 0;
            double prog = (chapterIndex + frac) / chapters.size();
            if (prog > 1) prog = 1;
            mediaStore.saveProgress(MediaStore.KIND_AUDIO, mediaId, chapterIndex,
                    chapters.get(chapterIndex).id, chapters.get(chapterIndex).title,
                    chapters.size(), paraIndex, prog, "audio-second");
            item = mediaStore.get(MediaStore.KIND_AUDIO, mediaId);
            return;
        }
        if (paragraphs.isEmpty()) return;
        double prog = (chapterIndex + (double) (paraIndex + 1) / paragraphs.size()) / chapters.size();
        if (prog > 1) prog = 1;
        mediaStore.saveProgress(MediaStore.KIND_AUDIO, mediaId, chapterIndex,
                chapters.get(chapterIndex).id, chapters.get(chapterIndex).title,
                chapters.size(), paraIndex, prog, "audio-paragraph");
        item = mediaStore.get(MediaStore.KIND_AUDIO, mediaId);
    }

    private static List<String> splitParagraphs(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null || text.length() == 0) return out;
        String t = text.replace("\r", "");
        String[] lines = t.split("\\n+");
        StringBuilder buf = new StringBuilder();
        for (String line : lines) {
            String s = line.trim();
            if (s.length() == 0) continue;
            if (buf.length() + s.length() > 180) {
                out.add(buf.toString());
                buf.setLength(0);
            }
            if (buf.length() > 0) buf.append(" ");
            buf.append(s);
        }
        if (buf.length() > 0) out.add(buf.toString());
        return out;
    }

    private TextView pill(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        InkUI.setSp(t, 14);
        t.setTextColor(Theme.TEXT[0]);
        t.setBackgroundDrawable(InkUI.outlinePill());
        t.setGravity(Gravity.CENTER);
        t.setMinimumHeight(dp(40));
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        t.setFocusable(false);
        t.setOnClickListener(l);
        return t;
    }

    private static String orEmpty(String s) { return s == null ? "" : s; }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    @Override protected void onDestroy() {
        try { unregisterReceiver(receiver); } catch (Exception ignored) {}
        saveProgress();
        super.onDestroy();
    }
}
