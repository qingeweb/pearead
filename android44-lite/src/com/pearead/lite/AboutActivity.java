package com.pearead.lite;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** 关于页：软件图标 + 名称 + 版本号 + 简介（墨水屏黑白样式，对齐主程序）。 */
public class AboutActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("关于");
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(28));

        // 统一顶栏
        LinearLayout topBar = InkUI.pageHeader(this, "关于");
        root.addView(topBar);

        ImageView logo = new ImageView(this);
        // 直接使用系统 launcher icon，保证关于页图标与实际软件图标始终一致。
        Drawable appIcon = null;
        try {
            appIcon = getPackageManager().getApplicationIcon(getPackageName());
        } catch (Exception ignored) {
        }
        if (appIcon != null) {
            logo.setImageDrawable(appIcon);
        } else {
            logo.setImageResource(R.mipmap.ic_launcher);
        }
        int sz = dp(92);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(sz, sz);
        logoLp.topMargin = dp(24);
        logo.setLayoutParams(logoLp);
        root.addView(logo);

        TextView name = new TextView(this);
        name.setText("梨子阅读");
        InkUI.setSp(name, 24);
        name.setTextColor(Theme.TEXT[0]);
        name.setTypeface(name.getTypeface(), android.graphics.Typeface.BOLD);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(18), 0, dp(4));
        root.addView(name);

        TextView ver = new TextView(this);
        ver.setText("lite版 v" + versionName());
        InkUI.setSp(ver, 14);
        ver.setTextColor(Theme.TEXT[0]);
        ver.setGravity(Gravity.CENTER);
        root.addView(ver);

        TextView intro = new TextView(this);
        intro.setText("面向 Android 4.4–6.0 墨水屏设备的轻量阅读器。\n\n"
                + "纯黑白显示，支持本地 TXT、番茄小说在线全站阅读与缓存、"
                + "开源阅读 JS 书源，以及 WebDAV 多端同步与阅读统计。");
        InkUI.setSp(intro, 14);
        intro.setTextColor(Theme.TEXT[0]);
        intro.setGravity(Gravity.CENTER);
        intro.setLineSpacing(0, 1.3f);
        intro.setPadding(dp(8), dp(28), dp(8), 0);
        root.addView(intro);

        TextView source = new TextView(this);
        source.setText("源代码  github.com/zhangqingi/pearead");
        InkUI.setSp(source, 14);
        source.setTextColor(Theme.TEXT[0]);
        source.setGravity(Gravity.CENTER);
        source.setPadding(dp(8), dp(24), dp(8), dp(8));
        source.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/zhangqingi/pearead")));
                } catch (Exception ignored) {
                    Toast.makeText(AboutActivity.this, "无法打开浏览器", Toast.LENGTH_SHORT).show();
                }
            }
        });
        root.addView(source);

        setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        InkUI.apply(this);
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) { return "0.17.0"; }
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

}
