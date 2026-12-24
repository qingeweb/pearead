package com.pearead.lite;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** 「我的 → 读得最多 → 全部」一级页面：全部已读书，统一排行行样式（封面+序号+书名+百分比）。 */
public class TopBooksActivity extends Activity {

    private CoverLoader coverLoader;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("");
        coverLoader = CoverLoader.get(this);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(16), dp(12), dp(16), dp(28));
        root.addView(InkUI.pageHeader(this, "读得最多"),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        final List<RankBook> ranks = RankBook.collect(this);
        if (ranks.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有阅读记录");
            InkUI.setSp(empty, 15);
            empty.setTextColor(Theme.TEXT[0]);
            empty.setPadding(dp(4), dp(24), dp(4), dp(4));
            root.addView(empty);
        } else {
            for (int i = 0; i < ranks.size(); i++) {
                final RankBook r = ranks.get(i);
                root.addView(RankBook.row(this, r, i, "topbook_", coverLoader,
                        new android.view.View.OnClickListener() {
                            @Override public void onClick(android.view.View v) {
                                RankBook.open(TopBooksActivity.this, r);
                            }
                        }));
            }
        }
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        InkUI.apply(this);
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
