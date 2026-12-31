package com.pearead.lite;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** 后台缓存窗口（墨水屏样式）：查看进度、百分比、章节数，随时取消。 */
public class CacheStatusActivity extends Activity {
    private final Handler tick = new Handler();
    private TextView titleView, progressView, hintView;
    private ProgressBar bar;
    private Button cancelBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("后台缓存");
        InkUI.apply(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(24));
        root.setBackgroundColor(Theme.BG[0]);
        root.addView(InkUI.pageHeader(this, "后台缓存"),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        titleView = new TextView(this);
        InkUI.setSp(titleView, 16);
        titleView.setTextColor(Theme.TEXT[0]);
        titleView.setPadding(dp(4), dp(18), dp(4), dp(8));
        root.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressView = new TextView(this);
        InkUI.setSp(progressView, 15);
        progressView.setTextColor(Theme.TEXT[0]);
        progressView.setGravity(Gravity.CENTER);
        progressView.setPadding(0, 0, 0, dp(10));
        root.addView(progressView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1);
        InkUI.progress(bar);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        hintView = new TextView(this);
        InkUI.setSp(hintView, 13);
        hintView.setTextColor(Theme.TEXT[0]);
        hintView.setPadding(dp(4), dp(12), dp(4), dp(16));
        root.addView(hintView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        cancelBtn = new Button(this);
        cancelBtn.setText("取消缓存");
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                CacheManager.cancel(CacheStatusActivity.this);
                refresh();
            }
        });
        root.addView(cancelBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        InkUI.apply(root);
        refresh();
    }

    private void refresh() {
        CacheManager m = CacheManager.current();
        if (m == null) {
            titleView.setText("暂无缓存任务");
            progressView.setText("0 / 0 章 · 0%");
            bar.setProgress(0);
            hintView.setText("在书架或阅读页选择「缓存章节」即可开始");
            cancelBtn.setVisibility(View.GONE);
            return;
        }
        titleView.setText(m.title().length() > 0 ? m.title() : "章节缓存");
        int total = Math.max(1, m.total());
        int done = m.isRunning() ? m.done() : m.total();
        int pct = Math.min(100, done * 100 / total);
        progressView.setText(done + " / " + m.total() + " 章 · " + pct + "%");
        bar.setMax(total);
        bar.setProgress(Math.min(done, total));
        if (m.isRunning()) {
            hintView.setText(m.isCancelled() ? "正在取消，已完成的章节会保留…"
                    : "后台缓存进行中，完成后会提示");
            cancelBtn.setVisibility(m.isCancelled() ? View.GONE : View.VISIBLE);
            tick.postDelayed(new Runnable() {
                @Override public void run() { refresh(); }
            }, 400L);
        } else {
            hintView.setText(m.isCancelled()
                    ? "已取消，成功缓存 " + m.succeeded() + " 章"
                    : "缓存完成：已缓存 " + m.succeeded() + " 章，可离线阅读");
            cancelBtn.setVisibility(View.GONE);
        }
    }

    @Override
    protected void onDestroy() {
        tick.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }
}
