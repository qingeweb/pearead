package com.pearead.lite;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.IBinder;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * lite版听书后台播放服务（Android 4.4 纯 Java）。
 *
 * 功能与主程序 AudioPage 播放控制对齐：播放/暂停、上一段/下一段、倍速、
 * 定时关闭（听完本章 / 15 / 30 / 60 分钟）、跳过片头片尾、跟读字幕状态广播。
 * 低配约束：系统 TextToSpeech + 单 Handler 定时，无常驻解码线程，内存占用极小。
 */
public class AudioPlayService extends Service {

    static final String ACTION_STATE = "com.pearead.lite.audio.STATE";
    static final String EXTRA_ACTION = "action";
    static final String ACTION_PLAY = "play";
    static final String ACTION_PAUSE = "pause";
    static final String ACTION_TOGGLE = "toggle";
    static final String ACTION_NEXT = "next";
    static final String ACTION_PREV = "prev";
    static final String ACTION_SEEK = "seek";
    static final String ACTION_RATE = "rate";
    static final String ACTION_TIMER = "timer";
    static final String ACTION_SETUP = "setup";
    static final String ACTION_STOP = "stop";
    static final String ACTION_QUERY = "query";

    static final String EXTRA_TITLE = "title";
    static final String EXTRA_CHAPTER = "chapter";
    static final String EXTRA_POS = "pos";
    static final String EXTRA_VALUE = "value";
    static final String EXTRA_STATE = "state";
    static final String EXTRA_PROGRESS = "progress";

    static final String STATE_PLAYING = "playing";
    static final String STATE_PAUSED = "paused";
    static final String STATE_IDLE = "idle";

    /** 章节文本可能几十 KB，用静态字段传，避免 Intent extra 大小限制。 */
    static List<String> paragraphs = new ArrayList<String>();
    static int chapterIndex = 0;
    static int chapterCount = 0;
    static String bookTitle = "";
    static String chapterTitle = "";
    static String mediaId = "";
    static String engine = "system";
    static int skipHead = 0;
    static int skipTail = 0;
    static boolean realAudio = false;
    static String mediaPath = "";

    private TextToSpeech tts;
    private static MediaPlayer mp;
    private static boolean mpPrepared = false;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!realAudio || !playing || mp == null) return;
            try {
                paraIndex = mp.getCurrentPosition() / 1000;
                broadcast();
            } catch (Exception ignored) {}
            handler.postDelayed(this, 1000);
        }
    };
    private boolean ttsReady = false;
    private boolean playing = false;
    private int paraIndex = 0;
    private float rate = 1.0f;
    private int timerMinutes = 0;
    private boolean timerEndOfChapter = false;
    private long timerDeadline = 0;
    private final Handler handler = new Handler();
    private SharedPreferences sp;
    private NotificationManager nm;
    private static final int NOTIFY_ID = 20261222;

    private final BroadcastReceiver stopReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { stopSelf(); }
    };

    @Override public void onCreate() {
        super.onCreate();
        sp = getSharedPreferences("pearead_lite_audio", MODE_PRIVATE);
        rate = sp.getFloat("rate", 1.0f);
        timerMinutes = sp.getInt("timer_minutes", 0);
        timerEndOfChapter = sp.getBoolean("timer_end_chapter", false);
        engine = sp.getString("engine", "system");
        skipHead = sp.getInt("skip_head", 0);
        skipTail = sp.getInt("skip_tail", 0);
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        registerReceiver(stopReceiver, new IntentFilter(ACTION_STOP));
        tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override public void onInit(int status) {
                ttsReady = status == TextToSpeech.SUCCESS;
                if (ttsReady) {
                    int r = tts.setLanguage(Locale.CHINESE);
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        ttsReady = false;
                    } else {
                        tts.setSpeechRate(rate);
                        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                            @Override public void onStart(String u) {}
                            @Override public void onDone(String u) {
                                handler.post(new Runnable() {
                                    @Override public void run() { onUtteranceDone(); }
                                });
                            }
                            @Override public void onError(String u) {
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        playing = false;
                                        broadcast();
                                        showNotification();
                                    }
                                });
                            }
                        });
                    }
                }
                if (playing) speakCurrent();
            }
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_STICKY;
        String action = intent.getStringExtra(EXTRA_ACTION);
        if (action == null) action = ACTION_QUERY;
        if (ACTION_SETUP.equals(action)) {
            bookTitle = orEmpty(intent.getStringExtra(EXTRA_TITLE));
            chapterTitle = orEmpty(intent.getStringExtra(EXTRA_CHAPTER));
            chapterIndex = intent.getIntExtra("chapterIndex", chapterIndex);
            chapterCount = intent.getIntExtra("chapterCount", chapterCount);
            mediaId = orEmpty(intent.getStringExtra("mediaId"));
            realAudio = "1".equals(intent.getStringExtra("realAudio"));
            mediaPath = orEmpty(intent.getStringExtra("mediaPath"));
            paraIndex = intent.getIntExtra(EXTRA_POS, paraIndex);
            releasePlayer();
            if (!realAudio && paraIndex < skipHead) paraIndex = skipHead;
            broadcast();
        } else if (ACTION_PLAY.equals(action)) {
            play();
        } else if (ACTION_PAUSE.equals(action)) {
            pause();
        } else if (ACTION_TOGGLE.equals(action)) {
            if (playing) pause(); else play();
        } else if (ACTION_NEXT.equals(action)) {
            seek(paraIndex + 1);
        } else if (ACTION_PREV.equals(action)) {
            seek(paraIndex - 1);
        } else if (ACTION_SEEK.equals(action)) {
            seek(intent.getIntExtra(EXTRA_POS, 0));
        } else if (ACTION_RATE.equals(action)) {
            rate = intent.getFloatExtra(EXTRA_VALUE, rate);
            sp.edit().putFloat("rate", rate).apply();
            if (ttsReady) tts.setSpeechRate(rate);
            broadcast();
        } else if (ACTION_TIMER.equals(action)) {
            int v = intent.getIntExtra(EXTRA_VALUE, -1);
            if (v == -2) { timerEndOfChapter = true; timerMinutes = 0; timerDeadline = 0; }
            else if (v == 0) { timerEndOfChapter = false; timerMinutes = 0; timerDeadline = 0; }
            else {
                timerEndOfChapter = false;
                timerMinutes = v;
                timerDeadline = v > 0 ? System.currentTimeMillis() + v * 60 * 1000L : 0;
            }
            sp.edit().putInt("timer_minutes", timerMinutes)
                    .putBoolean("timer_end_chapter", timerEndOfChapter).apply();
            broadcast();
        } else if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_QUERY.equals(action)) {
            broadcast();
        }
        showNotification();
        return START_STICKY;
    }

    private void play() {
        if (realAudio) {
            if (mediaPath.length() == 0) {
                Toast.makeText(this, "音频未就绪", Toast.LENGTH_SHORT).show();
                return;
            }
            playing = true;
            if (timerMinutes > 0 && timerDeadline <= 0) {
                timerDeadline = System.currentTimeMillis() + timerMinutes * 60 * 1000L;
            }
            startPlayer();
            return;
        }
        if (paragraphs.isEmpty()) {
            Toast.makeText(this, "本章暂无正文", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!ttsReady) {
            Toast.makeText(this, "朗读引擎尚未就绪", Toast.LENGTH_SHORT).show();
            return;
        }
        if (paraIndex < 0) paraIndex = 0;
        if (paraIndex >= paragraphs.size()) paraIndex = 0;
        playing = true;
        if (timerMinutes > 0 && timerDeadline <= 0) {
            timerDeadline = System.currentTimeMillis() + timerMinutes * 60 * 1000L;
        }
        speakCurrent();
    }

    private void startPlayer() {
        releasePlayer();
        try {
            mp = new MediaPlayer();
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setDataSource(mediaPath);
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer player) {
                    mpPrepared = true;
                    if (paraIndex > 0 && paraIndex * 1000L < player.getDuration()) {
                        player.seekTo(paraIndex * 1000);
                    }
                    player.start();
                    handler.removeCallbacks(ticker);
                    handler.postDelayed(ticker, 1000);
                    broadcast();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer player) {
                    paraIndex = player.getDuration() / 1000;
                    onUtteranceDone();
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer player, int what, int extra) {
                    playing = false;
                    handler.removeCallbacks(ticker);
                    Toast.makeText(AudioPlayService.this, "音频解码失败", Toast.LENGTH_SHORT).show();
                    broadcast();
                    return true;
                }
            });
            mp.prepareAsync();
        } catch (Exception e) {
            playing = false;
            Toast.makeText(this, "音频打开失败", Toast.LENGTH_SHORT).show();
            broadcast();
        }
    }

    static int durationSec() {
        if (mp != null && mpPrepared) {
            try { return mp.getDuration() / 1000; } catch (Exception ignored) {}
        }
        return 0;
    }

    private void releasePlayer() {
        mpPrepared = false;
        handler.removeCallbacks(ticker);
        if (mp != null) {
            try { if (mp.isPlaying()) mp.stop(); } catch (Exception ignored) {}
            try { mp.release(); } catch (Exception ignored) {}
            mp = null;
        }
    }

    private void pause() {
        playing = false;
        if (realAudio) {
            if (mp != null) {
                try { paraIndex = mp.getCurrentPosition() / 1000; } catch (Exception ignored) {}
                try { mp.pause(); } catch (Exception ignored) {}
            }
            handler.removeCallbacks(ticker);
        } else if (ttsReady) {
            tts.stop();
        }
        broadcast();
    }

    private void seek(int pos) {
        if (realAudio) {
            if (mp != null) {
                try { mp.seekTo(pos * 1000); } catch (Exception ignored) {}
            }
            paraIndex = pos;
            broadcast();
            return;
        }
        int max = paragraphs.isEmpty() ? 0 : paragraphs.size() - 1;
        paraIndex = Math.max(0, Math.min(pos, max));
        if (playing) speakCurrent();
        else broadcast();
    }

    private void speakCurrent() {
        if (!playing || !ttsReady || paragraphs.isEmpty()) return;
        if (paraIndex >= paragraphs.size() - skipTail && paragraphs.size() > skipHead + 1) {
            paraIndex = skipHead;
        }
        String text = paragraphs.get(paraIndex);
        if (text == null || text.length() == 0) {
            onUtteranceDone();
            return;
        }
        HashMap<String, String> params = new HashMap<String, String>();
        params.put(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "pearead_" + paraIndex);
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, params);
        broadcast();
    }

    private void onUtteranceDone() {
        if (!playing) return;
        if (timerDeadline > 0 && System.currentTimeMillis() >= timerDeadline) {
            playing = false;
            timerDeadline = 0;
            broadcast();
            showNotification();
            return;
        }
        if (paraIndex >= paragraphs.size() - 1) {
            if (timerEndOfChapter) {
                playing = false;
                broadcast();
                showNotification();
                return;
            }
            // 播完自动进下一章由界面层接管（会重新 setup 并 play）
            playing = false;
            Intent i = new Intent(ACTION_STATE);
            i.putExtra(EXTRA_STATE, "chapter_end");
            i.putExtra("chapterIndex", chapterIndex);
            sendBroadcast(i);
            broadcast();
            showNotification();
            return;
        }
        paraIndex++;
        speakCurrent();
    }

    private void broadcast() {
        Intent i = new Intent(ACTION_STATE);
        i.putExtra(EXTRA_STATE, playing ? STATE_PLAYING : STATE_PAUSED);
        i.putExtra(EXTRA_POS, paraIndex);
        i.putExtra("chapterIndex", chapterIndex);
        i.putExtra("chapterCount", chapterCount);
        i.putExtra(EXTRA_TITLE, bookTitle);
        i.putExtra(EXTRA_CHAPTER, chapterTitle);
        int durSec = 0;
        if (realAudio && mp != null) {
            try { durSec = mp.getDuration() / 1000; } catch (Exception ignored) {}
        }
        i.putExtra(EXTRA_PROGRESS, realAudio
                ? (durSec > 0 ? (float) Math.min(paraIndex, durSec) / durSec : 0f)
                : (paragraphs.isEmpty() ? 0 : (float) (paraIndex + 1) / paragraphs.size()));
        i.putExtra("rate", rate);
        i.putExtra("timerMinutes", timerMinutes);
        i.putExtra("timerEnd", timerEndOfChapter);
        sendBroadcast(i);
    }

    private void showNotification() {
        if (nm == null) return;
        Intent open = new Intent(this, AudioChannelActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("梨子阅读 · 听书")
                .setContentText(bookTitle + (chapterTitle.length() > 0 ? " · " + chapterTitle : ""))
                .setContentIntent(pi)
                .setOngoing(playing)
                .build();
        nm.notify(NOTIFY_ID, n);
        startForeground(NOTIFY_ID, n);
    }

    private static String orEmpty(String s) { return s == null ? "" : s; }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        releasePlayer();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        handler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(stopReceiver); } catch (Exception ignored) {}
        if (nm != null) nm.cancel(NOTIFY_ID);
        super.onDestroy();
    }
}
