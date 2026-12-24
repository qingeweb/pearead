package com.pearead.lite;

import android.app.Dialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 主程序式字号步进器：−  [数值]  + ，点按即时回调预览。
 * 范围与主程序 ReaderPreferences.fontSizes 一致（5~50）。
 * 纯黑白墨水屏样式，无动画。
 */
final class SizeStepper {
    interface Listener {
        void onValue(int value);
    }

    private final Context ctx;
    private final String title;
    private final int min, max;
    private int value;
    private final Listener listener;

    private TextView valueView;
    private Button minusBtn, plusBtn;

    SizeStepper(Context ctx, String title, int value, int min, int max, Listener listener) {
        this.ctx = ctx;
        this.title = title;
        this.value = value;
        this.min = min;
        this.max = max;
        this.listener = listener;
    }

    void show() {
        final Dialog d = new Dialog(ctx, R.style.InkDialog);
        d.setTitle(title);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(ctx, 20), dp(ctx, 24),
                dp(ctx, 20), dp(ctx, 24));

        minusBtn = new Button(ctx);
        minusBtn.setText("−");
        int btnW = dp(ctx, 64);
        minusBtn.setLayoutParams(new LinearLayout.LayoutParams(btnW,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        minusBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { step(-1); }
        });

        valueView = new TextView(ctx);
        valueView.setGravity(Gravity.CENTER);
        valueView.setTextColor(Theme.TEXT[0]);
        InkUI.setSp(valueView, 26);
        valueView.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 90),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        valueView.setText(String.valueOf(value));

        plusBtn = new Button(ctx);
        plusBtn.setText("＋");
        plusBtn.setLayoutParams(new LinearLayout.LayoutParams(btnW,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        plusBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { step(1); }
        });

        root.addView(minusBtn);
        root.addView(valueView);
        root.addView(plusBtn);
        d.setContentView(root);
        refresh();
        d.show();
        InkUI.styleDialog(d);
    }

    private void step(int delta) {
        int next = Math.max(min, Math.min(max, value + delta));
        if (next == value) return;
        value = next;
        valueView.setText(String.valueOf(value));
        refresh();
        if (listener != null) listener.onValue(value);
    }

    private void refresh() {
        minusBtn.setEnabled(value > min);
        plusBtn.setEnabled(value < max);
    }

    private static int dp(Context c, float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                c.getResources().getDisplayMetrics()));
    }
}
