package com.pearead.lite;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * 墨水屏加载提示：替代系统 ProgressDialog 的灰色转圈 + 蓝色分隔线 + 阴影。
 * 与页面/普通弹窗共用同一套 InkUI 样式：纯白底、纯黑 1px 框、8dp 小圆角、
 * 纯黑文字、静态文字无动画（墨水屏不需要转圈刷新），资源占用极低。
 * API 与 ProgressDialog.show(ctx, title, msg, true, false) 一致，返回可 dismiss 的 AlertDialog。
 */
final class InkProgress {

    /** 与 ProgressDialog.show(context, title, message, indeterminate, cancelable) 同签名。 */
    static AlertDialog show(Context ctx, String title, String message, boolean indeterminate, boolean cancelable) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 18);
        box.setPadding(pad, pad, pad, pad);

        TextView t = new TextView(ctx);
        t.setText(title == null ? "" : title);
        InkUI.setSp(t, 16);
        t.setPadding(0, 0, 0, dp(ctx, 10));
        box.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView m = new TextView(ctx);
        m.setId(android.R.id.message); // 供 message() 动态更新进度文案
        m.setText(message == null ? "加载中…" : message);
        InkUI.setSp(m, 16);
        box.addView(m, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = new AlertDialog.Builder(ctx, R.style.InkDialog)
                .setView(box)
                .setCancelable(cancelable)
                .create();
        dialog.show();
        InkUI.styleDialog(dialog);
        return dialog;
    }

    /** 水平进度条样式弹窗（替代带进度条的 ProgressDialog）。 */
    static AlertDialog showDeterminate(Context ctx, String title, int max, boolean cancelable) {
        return showDeterminate(ctx, title, max, null, null);
    }

    /**
     * 带百分比 / 章节进度 / 取消 / 后台缓存按钮的确定进度弹窗。
     * onCancel 或 onBackground 为 null 时不显示对应按钮。
     */
    static AlertDialog showDeterminate(Context ctx, String title, int max,
                                       final Runnable onCancel, final Runnable onBackground) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 18);
        box.setPadding(pad, pad, pad, pad);

        TextView t = new TextView(ctx);
        t.setText(title == null ? "缓存章节" : title);
        InkUI.setSp(t, 16);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(0, 0, 0, dp(ctx, 10));
        box.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView m = new TextView(ctx);
        m.setId(android.R.id.message);
        InkUI.setSp(m, 14);
        m.setGravity(Gravity.CENTER_HORIZONTAL);
        m.setPadding(0, 0, 0, dp(ctx, 10));
        box.addView(m, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ProgressBar bar = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        bar.setId(android.R.id.progress);
        bar.setMax(Math.max(1, max));
        bar.setProgress(0);
        InkUI.progress(bar);
        box.addView(bar, new LinearLayout.LayoutParams(
                dp(ctx, 220), ViewGroup.LayoutParams.WRAP_CONTENT));

        if (onCancel != null || onBackground != null) {
            LinearLayout actions = new LinearLayout(ctx);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER);
            actions.setPadding(0, dp(ctx, 14), 0, 0);
            if (onCancel != null) {
                Button cancelBtn = new Button(ctx);
                cancelBtn.setText("取消");
                cancelBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { onCancel.run(); }
                });
                actions.addView(cancelBtn, new LinearLayout.LayoutParams(
                        dp(ctx, 100), ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            if (onBackground != null) {
                Button bgBtn = new Button(ctx);
                bgBtn.setText("后台缓存");
                bgBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { onBackground.run(); }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        dp(ctx, 110), ViewGroup.LayoutParams.WRAP_CONTENT);
                if (onCancel != null) lp.leftMargin = dp(ctx, 10);
                actions.addView(bgBtn, lp);
            }
            box.addView(actions, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        InkUI.apply(box);
        AlertDialog dialog = new AlertDialog.Builder(ctx, R.style.InkDialog)
                .setView(box)
                .setCancelable(false)
                .create();
        dialog.show();
        InkUI.styleDialog(dialog);
        update(dialog, 0, max);
        return dialog;
    }

    /** 动态更新加载提示文案（下载进度等场景）。 */
    static void message(Dialog dialog, String text) {
        if (dialog == null) return;
        TextView m = (TextView) dialog.findViewById(android.R.id.message);
        if (m != null) m.setText(text);
    }

    /** 动态更新水平进度条。 */
    static void progress(Dialog dialog, int value) {
        if (dialog == null) return;
        ProgressBar bar = (ProgressBar) dialog.findViewById(android.R.id.progress);
        if (bar != null) bar.setProgress(value);
    }

    /** 同时更新进度条与「x / N 章 · xx%」文案。 */
    static void update(Dialog dialog, int done, int total) {
        if (dialog == null) return;
        int max = Math.max(1, total);
        int pct = Math.max(0, Math.min(100, done * 100 / max));
        progress(dialog, Math.min(done, max));
        message(dialog, done + " / " + total + " 章 · " + pct + "%");
    }

    private static int dp(Context ctx, float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                ctx.getResources().getDisplayMetrics()));
    }

    private InkProgress() { throw new AssertionError(); }
}
