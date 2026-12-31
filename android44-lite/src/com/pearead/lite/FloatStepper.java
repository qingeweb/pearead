package com.pearead.lite;

import android.app.Dialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * 浮点数值步进器（行距/段距/边距等，支持具体数值与步长，点按即时回调预览）。
 * 纯黑白墨水屏样式，无动画。
 */
final class FloatStepper {
    interface Listener {
        void onValue(float value);
    }

    private final Context ctx;
    private final String title;
    private final float min, max, step;
    private final String unit;
    private final Listener listener;
    private float value;
    private TextView valueView;
    private Button minusBtn, plusBtn;

    FloatStepper(Context ctx, String title, float value, float min, float max,
                 float step, String unit, Listener listener) {
        this.ctx = ctx;
        this.title = title;
        this.value = value;
        this.min = min;
        this.max = max;
        this.step = step;
        this.unit = unit == null ? "" : unit;
        this.listener = listener;
    }

    void show() {
        final Dialog d = new Dialog(ctx, R.style.InkDialog);
        d.setTitle(title);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(ctx, 18), dp(ctx, 22), dp(ctx, 18), dp(ctx, 22));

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
        InkUI.setSp(valueView, 24);
        valueView.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 110),
                ViewGroup.LayoutParams.WRAP_CONTENT));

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
        InkUI.apply(root);
        refresh();
        d.show();
        InkUI.styleDialog(d);
    }

    private void step(int dir) {
        float next = value + dir * step;
        if (next < min) next = min;
        if (next > max) next = max;
        next = Math.round(next * 100f) / 100f;
        if (next == value) return;
        value = next;
        refresh();
        if (listener != null) listener.onValue(value);
    }

    private void refresh() {
        String fmt = step >= 1f ? "%.0f" : "%.2f";
        valueView.setText(String.format(Locale.CHINA, fmt, value) + unit);
        minusBtn.setEnabled(value > min + 0.001f);
        plusBtn.setEnabled(value < max - 0.001f);
    }

    private static int dp(Context c, float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }
}
