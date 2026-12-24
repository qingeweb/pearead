package com.pearead.lite;

import android.app.Activity;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * 听书（TTS 朗读）：用系统 TextToSpeech 朗读当前章节正文。
 * 无版权风险、无需联网书源；复用阅读器已加载的正文，不重复请求网络。
 * Android 4.4 (API19) 兼容：TextToSpeech.OnInitListener + speak(String,...) 老接口。
 */
public class ListenActivity extends Activity {
    // 用静态字段传正文：章节文本可能几十 KB，避免 Intent extra 大小限制。
    private static String sBookTitle = "";
    private static String sChapterTitle = "";
    private static String sText = "";

    static void start(Activity from, String bookTitle, String chapterTitle, String text) {
        sBookTitle = bookTitle == null ? "" : bookTitle;
        sChapterTitle = chapterTitle == null ? "" : chapterTitle;
        sText = text == null ? "" : text;
        from.startActivity(new android.content.Intent(from, ListenActivity.class));
    }

    private TextToSpeech tts = null;
    private boolean ttsReady = false;
    private boolean speaking = false;
    private String[] chunks = new String[0];
    private int chunkIndex = 0;
    private float speed = 1.0f;
    private TextView statusView;
    private Button playBtn;
    private Button speedBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(this, 20), dp(this, 16), dp(this, 20), dp(this, 24));

        root.addView(InkUI.pageHeader(this, "听书"));

        TextView title = new TextView(this);
        title.setText(sBookTitle);
        InkUI.setSp(title, 20);
        title.setTextColor(Theme.TEXT[0]);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(this, 12), 0, dp(this, 4));
        root.addView(title, lp());

        TextView chap = new TextView(this);
        chap.setText(sChapterTitle);
        InkUI.setSp(chap, 15);
        chap.setTextColor(Theme.TEXT[0]);
        chap.setGravity(Gravity.CENTER);
        root.addView(chap, lp());

        statusView = new TextView(this);
        statusView.setText("准备朗读…");
        InkUI.setSp(statusView, 14);
        statusView.setTextColor(Theme.TEXT[0]);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(0, dp(this, 18), 0, dp(this, 18));
        root.addView(statusView, lp());

        // 控制按钮行：上一段 / 播放暂停 / 下一段
        LinearLayout ctrl = new LinearLayout(this);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        ctrl.setGravity(Gravity.CENTER);
        ctrl.addView(button("上一段", new View.OnClickListener() {
            @Override public void onClick(View v) { prevChunk(); }
        }), btnLp());
        playBtn = button("播放", new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        ctrl.addView(playBtn, btnLp());
        ctrl.addView(button("下一段", new View.OnClickListener() {
            @Override public void onClick(View v) { nextChunk(); }
        }), btnLp());
        root.addView(ctrl, lp());

        LinearLayout ctrl2 = new LinearLayout(this);
        ctrl2.setOrientation(LinearLayout.HORIZONTAL);
        ctrl2.setGravity(Gravity.CENTER);
        ctrl2.addView(button("退出", new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }), btnLp());
        speedBtn = button("语速 1.0x", new View.OnClickListener() {
            @Override public void onClick(View v) { cycleSpeed(); }
        });
        ctrl2.addView(speedBtn, btnLp());
        root.addView(ctrl2, lp());

        TextView tip = new TextView(this);
        tip.setText("用系统朗读引擎发声，可在系统设置里更换中文语音。\n读到段尾自动继续下一段。");
        InkUI.setSp(tip, 12);
        tip.setTextColor(Theme.TEXT[0]);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, dp(this, 24), 0, 0);
        root.addView(tip, lp());

        setContentView(root);

        // 按标点切段，每段约 200 字，避免单次 speak 过长。
        chunks = splitText(sText, 200);
        chunkIndex = 0;

        tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override public void onInit(int status) {
                if (status != TextToSpeech.SUCCESS) {
                    statusView.setText("朗读引擎不可用，请检查系统 TTS 设置");
                    return;
                }
                int r = tts.setLanguage(Locale.CHINESE);
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    statusView.setText("缺少中文语音数据，请在系统设置安装");
                    return;
                }
                ttsReady = true;
                tts.setSpeechRate(speed);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String u) {}
                    @Override public void onDone(String u) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() { autoNext(); }
                        });
                    }
                    @Override public void onError(String u) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                speaking = false;
                                playBtn.setText("播放");
                                statusView.setText("朗读出错");
                            }
                        });
                    }
                });
                statusView.setText("共 " + chunks.length + " 段 · 点「播放」开始");
            }
        });
    }

    private void togglePlay() {
        if (!ttsReady) { Toast.makeText(this, "朗读引擎尚未就绪", Toast.LENGTH_SHORT).show(); return; }
        if (speaking) {
            tts.stop();
            speaking = false;
            playBtn.setText("继续");
            statusView.setText("已暂停");
        } else {
            speakCurrent();
        }
    }

    private void speakCurrent() {
        if (chunks.length == 0) { statusView.setText("本章没有正文"); return; }
        if (chunkIndex < 0) chunkIndex = 0;
        if (chunkIndex >= chunks.length) chunkIndex = 0;
        String text = chunks[chunkIndex];
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null);
        speaking = true;
        playBtn.setText("暂停");
        statusView.setText("朗读中 · 第 " + (chunkIndex + 1) + "/" + chunks.length + " 段");
    }

    private void prevChunk() {
        if (!ttsReady) return;
        if (tts.isSpeaking()) tts.stop();
        chunkIndex = Math.max(0, chunkIndex - 1);
        speakCurrent();
    }

    private void nextChunk() {
        if (!ttsReady) return;
        if (tts.isSpeaking()) tts.stop();
        chunkIndex = Math.min(chunks.length - 1, chunkIndex + 1);
        speakCurrent();
    }

    private void autoNext() {
        if (!speaking) return;
        if (chunkIndex < chunks.length - 1) {
            chunkIndex++;
            speakCurrent();
        } else {
            speaking = false;
            playBtn.setText("播放");
            statusView.setText("本章朗读完毕");
        }
    }

    private void cycleSpeed() {
        if (speed < 1.5f) speed = 1.5f;
        else if (speed < 2.0f) speed = 2.0f;
        else speed = 1.0f;
        speedBtn.setText("语速 " + speed + "x");
        if (ttsReady) tts.setSpeechRate(speed);
    }

    /** 按标点切段，每段不超过 maxLen 字。 */
    private static String[] splitText(String text, int maxLen) {
        if (text == null || text.trim().length() == 0) return new String[0];
        String t = text.replace("\r", "").replace("\n", "。");
        java.util.List<String> out = new java.util.ArrayList<String>();
        StringBuilder buf = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            buf.append(c);
            boolean boundary = (c == '。' || c == '！' || c == '？' || c == '；');
            if ((boundary && buf.length() >= maxLen / 2) || buf.length() >= maxLen) {
                String seg = buf.toString().trim();
                if (seg.length() > 0) out.add(seg);
                buf.setLength(0);
            }
        }
        if (buf.length() > 0) out.add(buf.toString().trim());
        return out.toArray(new String[0]);
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        InkUI.setSp(b, 14);
        b.setTextColor(Theme.TEXT[0]);
        b.setBackgroundDrawable(InkUI.outlinePill());
        b.setFocusable(false);
        b.setPadding(dp(this, 14), dp(this, 10), dp(this, 14), dp(this, 10));
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams lp() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams btnLp() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private static int dp(android.content.Context c, float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    @Override
    protected void onDestroy() {
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }
}
