package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.AsyncTask;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * lite版听书（Android 4.4 系统 TTS，离线可用）。
 *
 * 不依赖主程序 Rust core 的音频接口：直接把已缓存/在线正文交给系统
 * TextToSpeech 朗读。墨水屏纯黑白、无动画、细描边按钮。
 */
public class TtsListenActivity extends Activity {

    /** 无系统 TTS 引擎时的在线中文朗读接口（合并到系统 TTS 的同一套播放逻辑）。 */
    private static final String ONLINE_TTS_URL =
            "https://fanyi.baidu.com/gettts?lan=zh&text=";

    private static final class Item {
        String key = "";
        String title = "";
        String kind = ""; // online / local
        String id = "";
        String path = "";
    }

    private final List<Item> books = new ArrayList<Item>();
    private final List<NetSource.Chapter> chapters = new ArrayList<NetSource.Chapter>();
    private final List<String> paragraphs = new ArrayList<String>();
    private Item current;
    private int chapterIndex = 0;
    private int paraIndex = 0;
    private boolean playing = false;
    private boolean ttsReady = false;
    private boolean systemAvailable = false;
    private String engineMode = "system"; // system / online
    private TextToSpeech tts;
    private android.media.MediaPlayer mediaPlayer;
    private SharedPreferences sp;
    private float rate = 1.0f;

    private TextView engineBtn;
    private TextView bookBtn;
    private TextView chapterBtn;
    private TextView status;
    private TextView playBtn;
    private TextView rateBtn;
    private boolean speaking = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = getSharedPreferences("pearead_lite", MODE_PRIVATE);
        rate = sp.getFloat("tts_rate", 1.0f);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.addView(InkUI.pageHeader(this, "听书"),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        String savedMode = sp.getString("tts_mode", "");
        engineMode = savedMode.length() > 0 ? savedMode : "system";

        engineBtn = bigButton("朗读引擎：检测中…", new View.OnClickListener() {
            @Override public void onClick(View v) { cycleEngine(); }
        });
        root.addView(engineBtn, lp());

        bookBtn = bigButton("选择书籍", new View.OnClickListener() {
            @Override public void onClick(View v) { showBooks(); }
        });
        root.addView(bookBtn, lp());

        chapterBtn = bigButton("选择章节", new View.OnClickListener() {
            @Override public void onClick(View v) { showChapters(); }
        });
        root.addView(chapterBtn, lp());

        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        InkUI.setSp(status, 14);
        status.setTextColor(Theme.TEXT[0]);
        status.setText("选择一本书开始朗读");
        status.setPadding(dp(12), dp(20), dp(12), dp(20));
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView prev = navButton("上一章");
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchChapter(chapterIndex - 1); }
        });
        row.addView(prev);
        playBtn = bigButton("播放", new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        playBtn.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(playBtn);
        TextView next = navButton("下一章");
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchChapter(chapterIndex + 1); }
        });
        row.addView(next);
        root.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(this);
        hint.setText("系统 TTS 离线可用；无系统语音包时自动使用在线朗读（需联网）");
        InkUI.setSp(hint, 11);
        hint.setTextColor(Theme.TEXT[0]);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(12), dp(10), dp(12), dp(10));
        root.addView(hint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rateBtn = bigButton("语速 1.0×（点击切换）", new View.OnClickListener() {
            @Override public void onClick(View v) { cycleRate(); }
        });
        root.addView(rateBtn, lp());
        setContentView(root);
        InkUI.apply(this);

        tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override public void onInit(int statusCode) {
                List<TextToSpeech.EngineInfo> engines = tts == null ? null : tts.getEngines();
                systemAvailable = statusCode == TextToSpeech.SUCCESS
                        && engines != null && !engines.isEmpty();
                if (systemAvailable) {
                    int r = tts.setLanguage(Locale.CHINESE);
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        Toast.makeText(TtsListenActivity.this,
                                "系统缺少中文语音包，可切换「在线朗读」", Toast.LENGTH_LONG).show();
                    }
                    ttsReady = true;
                    applyRate();
                } else {
                    ttsReady = false;
                    engineMode = "online";
                }
                updateEngineLabel();
            }
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) {}
            @Override public void onDone(String utteranceId) { runOnUiThread(new Runnable() {
                @Override public void run() { speakNextParagraph(); }
            }); }
            @Override public void onError(String utteranceId) { runOnUiThread(new Runnable() {
                @Override public void run() { playing = false; speaking = false; status.setText("朗读出错，可重试"); }
            }); }
        });
        loadBooks();
        updateRateLabel();
        updateEngineLabel();
    }

    private LinearLayout.LayoutParams lp() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private TextView bigButton(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        InkUI.setSp(t, 16);
        t.setTextColor(Theme.TEXT[0]);
        t.setBackgroundDrawable(InkUI.outlinePill());
        t.setPadding(dp(12), dp(12), dp(12), dp(12));
        t.setOnClickListener(l);
        return t;
    }

    private TextView navButton(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        InkUI.setSp(t, 14);
        t.setTextColor(Theme.TEXT[0]);
        t.setBackgroundDrawable(InkUI.outlinePill());
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        return t;
    }

    private void loadBooks() {
        books.clear();
        for (OnlineLibrary.OnlineBook b : new OnlineLibrary(this).books()) {
            Item it = new Item();
            it.key = "online:" + b.id;
            it.title = b.title;
            it.kind = "online";
            it.id = b.id;
            books.add(it);
        }
        File dir = new File("/sdcard/Books");
        if (dir.exists()) {
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    String n = f.getName();
                    if (!n.toLowerCase(Locale.US).endsWith(".txt")) continue;
                    Item it = new Item();
                    it.key = "local:" + n;
                    it.title = n.substring(0, n.length() - 4);
                    it.kind = "local";
                    it.path = f.getAbsolutePath();
                    books.add(it);
                }
            }
        }
        if (books.isEmpty()) {
            status.setText("书架还没有书，先去书架加几本吧");
            return;
        }
        String saved = sp.getString("tts_book", "");
        for (Item it : books) if (it.key.equals(saved)) current = it;
        if (current == null) current = books.get(0);
        bookBtn.setText("书籍：" + current.title);
        loadChapters();
    }

    private void showBooks() {
        if (books.isEmpty()) return;
        CharSequence[] names = new CharSequence[books.size()];
        int sel = 0;
        for (int i = 0; i < books.size(); i++) {
            names[i] = books.get(i).title;
            if (books.get(i) == current) sel = i;
        }
        new InkDialog(this).setTitle("选择要朗读的书")
            .setSingleChoiceItems(names, sel, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    current = books.get(which);
                    sp.edit().putString("tts_book", current.key).apply();
                    bookBtn.setText("书籍：" + current.title);
                    d.dismiss();
                    loadChapters();
                }
            }).setNegativeButton("取消", null).show();
    }

    private void loadChapters() {
        stopSpeech();
        chapters.clear();
        paragraphs.clear();
        String savedKey = current.key;
        chapterIndex = sp.getInt("tts_ch_" + hash(savedKey), 0);
        if ("local".equals(current.kind)) {
            // 本地 TXT 按每约 3000 字虚拟分章，避免一次把整本书读进内存。
            String text = BookStore.readText(new File(current.path));
            int step = 3000;
            for (int off = 0; off < text.length(); off += step) {
                NetSource.Chapter c = new NetSource.Chapter();
                c.title = "第 " + (chapters.size() + 1) + " 段";
                c.order = chapters.size() + 1;
                chapters.add(c);
            }
        } else {
            List<NetSource.Chapter> got = new OnlineLibrary(this).loadChapters(current.id);
            if (got != null) chapters.addAll(got);
        }
        if (chapters.isEmpty()) {
            NetSource.Chapter c = new NetSource.Chapter();
            c.title = "全文";
            c.order = 1;
            chapters.add(c);
        }
        if (chapterIndex >= chapters.size()) chapterIndex = 0;
        chapterBtn.setText("章节：" + chapters.get(chapterIndex).title);
        status.setText("已选 " + chapters.size() + " 章，点「播放」开始朗读");
    }

    private void showChapters() {
        if (chapters.isEmpty()) return;
        CharSequence[] names = new CharSequence[Math.min(chapters.size(), 300)];
        for (int i = 0; i < names.length; i++) {
            names[i] = (i + 1) + ". " + chapters.get(i).title;
        }
        new InkDialog(this).setTitle("选择章节")
            .setSingleChoiceItems(names, Math.min(chapterIndex, names.length - 1),
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switchChapter(which);
                        d.dismiss();
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void switchChapter(int index) {
        if (index < 0 || index >= chapters.size()) {
            Toast.makeText(this, "没有更多章节了", Toast.LENGTH_SHORT).show();
            return;
        }
        stopSpeech();
        chapterIndex = index;
        paraIndex = 0;
        sp.edit().putInt("tts_ch_" + hash(current.key), chapterIndex).apply();
        chapterBtn.setText("章节：" + chapters.get(chapterIndex).title);
        status.setText("已切换到 " + chapters.get(chapterIndex).title);
    }

    private void togglePlay() {
        if ("system".equals(engineMode) && !ttsReady) {
            Toast.makeText(this, "朗读引擎还没准备好", Toast.LENGTH_SHORT).show();
            return;
        }
        if (playing) {
            stopSpeech();
            status.setText("已暂停");
            return;
        }
        prepareAndPlay();
    }

    private void prepareAndPlay() {
        final android.app.Dialog pd = InkProgress.show(this, "", "准备正文…", true, false);
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try {
                    paragraphs.clear();
                    String text;
                    if ("local".equals(current.kind)) {
                        String all = BookStore.readText(new File(current.path));
                        int from = chapterIndex * 3000;
                        int to = Math.min(all.length(), from + 3000);
                        text = from < to ? all.substring(from, to) : "";
                    } else {
                        OnlineLibrary lib = new OnlineLibrary(TtsListenActivity.this);
                        OnlineLibrary.OnlineBook b = lib.get(current.id);
                        NetSource.Chapter ch = chapters.get(chapterIndex);
                        text = b == null ? "" : lib.getContent(b, ch);
                    }
                    // 按常见标点切成短段；在线朗读单次不超过 120 字，避免接口截断。
                    int maxLen = "online".equals(engineMode) ? 120 : 240;
                    String[] parts = text.split("(?<=[。！？!?\\n,，;；])");
                    StringBuilder buf = new StringBuilder();
                    for (String p : parts) {
                        if (buf.length() + p.length() > maxLen && buf.length() > 0) {
                            paragraphs.add(buf.toString().trim());
                            buf.setLength(0);
                        }
                        while (p.length() > maxLen) {
                            paragraphs.add(p.substring(0, maxLen).trim());
                            p = p.substring(maxLen);
                        }
                        if (p.trim().length() > 0) buf.append(p.trim());
                    }
                    if (buf.length() > 0) paragraphs.add(buf.toString().trim());
                    return null;
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                if (pd != null && pd.isShowing()) pd.dismiss();
                if (r instanceof Throwable) {
                    Toast.makeText(TtsListenActivity.this,
                            "正文读取失败：" + ((Throwable) r).getMessage(),
                            Toast.LENGTH_LONG).show();
                    return;
                }
                if (paragraphs.isEmpty()) {
                    Toast.makeText(TtsListenActivity.this, "这一章没有可朗读的正文", Toast.LENGTH_SHORT).show();
                    return;
                }
                playing = true;
                playBtn.setText("暂停");
                speakNextParagraph();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void speakNextParagraph() {
        if (!playing) return;
        if ("online".equals(engineMode)) {
            if (paraIndex >= paragraphs.size()) {
                if (chapterIndex + 1 < chapters.size()) {
                    switchChapter(chapterIndex + 1);
                    prepareAndPlay();
                } else {
                    stopSpeech();
                    status.setText("全书朗读完毕");
                }
                return;
            }
            playOnlineParagraph(paragraphs.get(paraIndex++));
            return;
        }
        if (!ttsReady || tts == null) return;
        if (paraIndex >= paragraphs.size()) {
            if (chapterIndex + 1 < chapters.size()) {
                switchChapter(chapterIndex + 1);
                prepareAndPlay();
            } else {
                stopSpeech();
                status.setText("全书朗读完毕");
            }
            return;
        }
        String text = paragraphs.get(paraIndex++);
        status.setText("朗读中：" + text.substring(0, Math.min(18, text.length()))
                + (text.length() > 18 ? "…" : ""));
        HashMap<String, String> params = new HashMap<String, String>();
        params.put(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "tts_" + paraIndex);
        speaking = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params) == TextToSpeech.SUCCESS;
        if (!speaking) {
            playing = false;
            status.setText("朗读失败，请重试");
        }
    }

    /** 在线合成中文 MP3 → 本地缓存 → MediaPlayer 逐段播放（4.4 无系统语音包时兜底）。 */
    private void playOnlineParagraph(final String text) {
        status.setText("朗读中：" + text.substring(0, Math.min(18, text.length()))
                + (text.length() > 18 ? "…" : ""));
        final String spd = onlineSpeed();
        final android.app.Dialog pd = InkProgress.show(this, "", "合成语音…", true, false);
        new AsyncTask<Void, Void, Object>() {
            private File audio;
            @Override protected Object doInBackground(Void... v) {
                try {
                    File dir = new File("/sdcard/Books/.pearead_lite/tts");
                    if (!dir.exists()) dir.mkdirs();
                    audio = new File(dir, Crdt.sha256Hex(Crdt.utf8(text + "|" + spd)) + ".mp3");
                    if (!audio.exists() || audio.length() < 512) {
                        String url = ONLINE_TTS_URL + NetSource.enc(text, "UTF-8")
                                + "&spd=" + spd + "&source=web";
                        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                        if (c instanceof javax.net.ssl.HttpsURLConnection) {
                            javax.net.ssl.SSLSocketFactory f = Tls.modernSslFactory();
                            if (f != null) ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(f);
                        }
                        c.setConnectTimeout(12000);
                        c.setReadTimeout(20000);
                        c.setRequestProperty("User-Agent", LegadoHttp.UA);
                        c.connect();
                        InputStream in = c.getInputStream();
                        FileOutputStream out = new FileOutputStream(audio);
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        out.close();
                        in.close();
                        c.disconnect();
                    }
                    return null;
                } catch (Throwable t) { return t; }
            }
            @Override protected void onPostExecute(Object r) {
                if (pd != null && pd.isShowing()) pd.dismiss();
                if (r instanceof Throwable || !playing) {
                    playing = false;
                    playBtn.setText("播放");
                    status.setText("在线朗读失败：" + (r instanceof Throwable
                            ? ((Throwable) r).getMessage() : "已暂停"));
                    return;
                }
                startMedia(audio);
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private String onlineSpeed() {
        if (rate <= 0.9f) return "3";
        if (rate <= 1.1f) return "5";
        if (rate <= 1.35f) return "7";
        return "9";
    }

    private void startMedia(File f) {
        stopMedia();
        try {
            mediaPlayer = new android.media.MediaPlayer();
            mediaPlayer.setDataSource(f.getAbsolutePath());
            mediaPlayer.setOnPreparedListener(new android.media.MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(android.media.MediaPlayer mp) { mp.start(); }
            });
            mediaPlayer.setOnCompletionListener(new android.media.MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(android.media.MediaPlayer mp) {
                    if (playing) speakNextParagraph();
                }
            });
            mediaPlayer.setOnErrorListener(new android.media.MediaPlayer.OnErrorListener() {
                @Override public boolean onError(android.media.MediaPlayer mp, int what, int extra) {
                    playing = false;
                    playBtn.setText("播放");
                    status.setText("音频播放失败，请重试");
                    return true;
                }
            });
            mediaPlayer.prepareAsync();
        } catch (Exception e) {
            playing = false;
            playBtn.setText("播放");
            status.setText("音频初始化失败：" + e.getMessage());
        }
    }

    private void stopMedia() {
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); } catch (Exception ignored) {}
            try { mediaPlayer.release(); } catch (Exception ignored) {}
            mediaPlayer = null;
        }
    }

    private void stopSpeech() {
        playing = false;
        speaking = false;
        stopMedia();
        if (tts != null && ttsReady) tts.stop();
        if (playBtn != null) playBtn.setText("播放");
    }

    private void cycleEngine() {
        if (!systemAvailable) {
            Toast.makeText(this, "本机没有系统朗读引擎，已使用在线朗读（需联网）",
                    Toast.LENGTH_LONG).show();
            return;
        }
        stopSpeech();
        engineMode = "online".equals(engineMode) ? "system" : "online";
        sp.edit().putString("tts_mode", engineMode).apply();
        updateEngineLabel();
        status.setText("已切换为" + ("online".equals(engineMode) ? "在线朗读" : "系统 TTS")
                + "，点「播放」开始");
    }

    private void updateEngineLabel() {
        if (engineBtn == null) return;
        engineBtn.setText("朗读引擎：" + ("online".equals(engineMode) ? "在线朗读（百度语音）" : "系统 TTS")
                + (systemAvailable ? "（点击切换）" : "（本机无系统语音包）"));
    }

    private void applyRate() {
        if (tts != null && ttsReady) tts.setSpeechRate(rate);
    }

    private void cycleRate() {
        float[] rates = {0.8f, 1.0f, 1.2f, 1.5f};
        for (int i = 0; i < rates.length; i++) {
            if (rates[i] > rate + 0.01f) { rate = rates[i]; break; }
            if (i == rates.length - 1) rate = rates[0];
        }
        sp.edit().putFloat("tts_rate", rate).apply();
        applyRate();
        updateRateLabel();
    }

    private void updateRateLabel() {
        if (rateBtn != null) rateBtn.setText("语速 " + rate + "×（点击切换）");
    }

    private static String hash(String s) {
        String h = Crdt.sha256Hex(Crdt.utf8(s));
        return h.length() >= 12 ? h.substring(0, 12) : h;
    }
    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    @Override
    protected void onDestroy() {
        stopMedia();
        if (tts != null) { tts.stop(); tts.shutdown(); }
        super.onDestroy();
    }
}
