package com.pearead.lite;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;

/**
 * 漫画频道独立页（首页漫画已改为当页内嵌切换，此页保留供通知/外部入口使用）。
 * 实际 UI 与逻辑在 ComicChannelView 中。
 */
public class ComicChannelActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.addView(InkUI.pageHeader(this, "漫画", new Runnable() {
            @Override public void run() { finish(); }
        }));
        root.addView(new ComicChannelView(this), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        InkUI.apply(this);
    }
}
