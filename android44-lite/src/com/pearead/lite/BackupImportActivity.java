package com.pearead.lite;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 备份导入（统一入口）：本地备份/恢复 + WebDAV 多端同步已合并到本页。
 * - 书架随心走：导出备份 / 从备份文件恢复
 * - 云端同步（WebDAV）：服务器配置、单向/双向、保存、立即同步/导入
 * 设置页「备份导入」与「我的」页入口都直达本页，不再单独跳 WebDAV 设置页。
 */
public class BackupImportActivity extends Activity {

    private SyncService sync;
    private LinearLayout root;
    private EditText endpoint;
    private EditText user;
    private EditText password;
    private CheckBox importOnly;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("备份导入");
        sync = new SyncService(this);

        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(16), dp(8), dp(16), dp(28));

        LinearLayout header = InkUI.pageHeader(this, "备份导入");
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        section("书架随心走", "备份本机收藏与进度，或从备份文件恢复，保留本机已有记录。");
        cardRow(NavIcons.get(NavIcons.DOWNLOAD, false), "导出备份", "保存收藏、进度、统计到本地 JSON 文件", new Runnable() {
            @Override public void run() { exportBackup(); }
        });
        cardRow(MineIcons.get(MineIcons.BACKUP), "从备份文件恢复", "扫描 /sdcard/Books 中的备份 JSON 并合并", new Runnable() {
            @Override public void run() { restoreBackup(); }
        });

        // WebDAV 作为二级入口：本页只放卡片，点进去才是配置与同步（密码不明文）
        section("多端同步", "书架、阅读进度与统计，与主程序使用同一快照协议。");
        cardRow(NavIcons.get(NavIcons.CLOUD, false), "多端同步", "10 种存储服务 · 单向/双向", new Runnable() {
            @Override public void run() {
                startActivity(new Intent(BackupImportActivity.this, WebDavActivity.class));
            }
        });

        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        InkUI.apply(this);
    }

    private void saveConfig() {
        sync.configure(endpoint.getText().toString().trim(),
                user.getText().toString().trim(),
                password.getText().toString(), false);
        sync.setImportOnly(importOnly.isChecked());
    }

    private LinearLayout field(String label, EditText input) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        InkUI.setSp(t, 13);
        t.setText(label);
        t.setTextColor(Theme.TEXT[0]);
        box.addView(t);
        input.setTextColor(Theme.TEXT[0]);
        input.setBackgroundDrawable(InkUI.border());
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        box.setLayoutParams(lp);
        return box;
    }

    private void actionButton(String label, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(Theme.TEXT[0]);
        b.setBackgroundDrawable(InkUI.outlinePill());
        b.setGravity(Gravity.CENTER);
        InkUI.setSp(b, 16);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        b.setFocusable(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        root.addView(b);
    }

    private void section(String title, String subtitle) {
        TextView t = new TextView(this);
        t.setText(title);
        InkUI.setSp(t, 18);
        t.setTextColor(Theme.TEXT[0]);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(dp(2), dp(18), dp(2), dp(2));
        root.addView(t);
        if (subtitle != null && subtitle.length() > 0) {
            TextView s = new TextView(this);
            s.setText(subtitle);
            InkUI.setSp(s, 13);
            s.setTextColor(Theme.TEXT[0]);
            s.setPadding(dp(2), dp(2), dp(2), dp(6));
            root.addView(s);
        }
    }

    private void cardRow(Drawable icon, String title, String subtitle, final Runnable onClick) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackgroundDrawable(InkUI.border());
        box.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        box.setLayoutParams(lp);

        ImageView ic = new ImageView(this);
        ic.setImageDrawable(icon);
        ic.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ic.setFocusable(false);
        ic.setPadding(dp(8), dp(8), dp(8), dp(8));
        box.addView(ic, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(12), 0, dp(8), 0);
        TextView t = new TextView(this);
        t.setText(title);
        InkUI.setSp(t, 16);
        t.setTextColor(Theme.TEXT[0]);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        info.addView(t);
        TextView s = new TextView(this);
        s.setText(subtitle);
        InkUI.setSp(s, 12);
        s.setTextColor(Theme.TEXT[0]);
        s.setMaxLines(2);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(s);
        box.addView(info, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(this);
        arrow.setText("›");
        InkUI.setSp(arrow, 22);
        arrow.setTextColor(Theme.TEXT[0]);
        box.addView(arrow);

        box.setFocusable(false);
        box.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onClick.run(); }
        });
        root.addView(box);
    }

    private void exportBackup() {
        String path = new LiteShelf(this).exportBackup();
        if (path != null) {
            Toast.makeText(this, "已导出：" + path, Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "导出失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void restoreBackup() {
        int n = new LiteShelf(this).scanAndImport();
        Toast.makeText(this, n > 0 ? "已恢复 " + n + " 本" : "未发现可恢复的备份文件",
                Toast.LENGTH_SHORT).show();
    }

    private void doSync() {
        final android.app.Dialog pd = InkProgress.show(this, "同步中", "连接 WebDAV 并合并…", true, false);
        new AsyncTask<Void, Void, String>() {
            @Override protected String doInBackground(Void... params) {
                try {
                    SyncService.SyncResult r = sync.sync(new LiteShelf(BackupImportActivity.this),
                            new OnlineLibrary(BackupImportActivity.this));
                    return r.message + (r.shelfAutoCleaned > 0 ? "，自动清理 " + r.shelfAutoCleaned + " 本" : "");
                } catch (Exception e) { return "同步失败：" + e.getMessage(); }
            }
            @Override protected void onPostExecute(String msg) {
                try { pd.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(BackupImportActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        }.execute();
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
