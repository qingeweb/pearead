package com.pearead.lite;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/** 局域网设备间同步设置（墨水屏黑白样式，显示对端设备名称，不放说明性文字）。 */
public final class LanSyncActivity extends Activity {
    private LanSyncServer server;
    private TextView statusView;
    private TextView codeView;
    private LinearLayout peersBox;
    private CheckBox serviceSwitch;
    private boolean syncing = false;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("");
        server = LanSyncServer.of(this);
        server.setListener(new LanSyncServer.Listener() {
            @Override public void onStatus(boolean running, String address, int port,
                                           String code, String error) {
                runOnUiThread(new Runnable() {
                    @Override public void run() { refresh(); }
                });
            }
        });
        int pad = dp(16);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(pad, dp(6), pad, dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        root.addView(InkUI.pageHeader(this, "局域网同步", new Runnable() {
            @Override public void run() { finish(); }
        }), rowParams(0));

        serviceSwitch = new CheckBox(this);
        serviceSwitch.setText("本机服务");
        serviceSwitch.setBackgroundDrawable(null);
        serviceSwitch.setPadding(dp(2), dp(6), dp(2), dp(6));
        serviceSwitch.setGravity(Gravity.CENTER_VERTICAL);
        serviceSwitch.setCompoundDrawablePadding(dp(8));
        InkUI.check(serviceSwitch);
        serviceSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                if (isChecked) server.start(); else server.stop();
            }
        });
        root.addView(serviceSwitch, rowParams(dp(16)));

        statusView = new TextView(this);
        statusView.setTextColor(Theme.TEXT[0]);
        InkUI.setSp(statusView, 14);
        root.addView(statusView, rowParams(dp(10)));

        codeView = new TextView(this);
        codeView.setTextColor(Theme.TEXT[0]);
        InkUI.setSp(codeView, 20);
        codeView.setGravity(Gravity.CENTER);
        root.addView(codeView, rowParams(dp(14)));

        actionButton(root, "发现设备", new View.OnClickListener() {
            @Override public void onClick(View v) { discover(); }
        });
        peersBox = new LinearLayout(this);
        peersBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(peersBox, rowParams(dp(12)));
        actionButton(root, "手动连接", new View.OnClickListener() {
            @Override public void onClick(View v) { manualConnect(); }
        });

        InkUI.apply(root);
        refresh();
    }

    @Override protected void onResume() {
        super.onResume();
        if (server != null) refresh();
    }

    @Override protected void onDestroy() {
        if (server != null) server.setListener(null);
        super.onDestroy();
    }

    private void refresh() {
        boolean on = server != null && server.isRunning();
        serviceSwitch.setChecked(on);
        statusView.setText(on ? server.endpoint() : "未开启");
        codeView.setText(on ? server.code() : "");
        InkUI.fullRefresh(this, codeView);
    }

    private void discover() {
        new AsyncTask<Void, Void, List<String[]>>() {
            @Override protected List<String[]> doInBackground(Void... ignored) {
                return LanSyncServer.discover(1200);
            }
            @Override protected void onPostExecute(List<String[]> peers) {
                peersBox.removeAllViews();
                if (peers == null || peers.isEmpty()) {
                    TextView empty = new TextView(LanSyncActivity.this);
                    empty.setText("无");
                    empty.setTextColor(Theme.TEXT[0]);
                    InkUI.setSp(empty, 14);
                    peersBox.addView(empty, rowParams(0));
                    return;
                }
                for (final String[] p : peers) {
                    Button b = new Button(LanSyncActivity.this);
                    b.setText(p[0] + " · " + p[1]);
                    InkUI.button(b);
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            connect("http://" + p[1] + ":" + p[2] + LanSyncServer.PATH);
                        }
                    });
                    peersBox.addView(b, rowParams(dp(10)));
                }
                InkUI.apply(peersBox);
            }
        }.execute();
    }

    private void manualConnect() {
        final EditText host = new EditText(this);
        host.setHint("http://192.168.1.2:47620/pearead/");
        InkUI.edit(host);
        final EditText code = new EditText(this);
        code.setHint("配对码");
        InkUI.edit(code);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(host);
        box.addView(code);
        new InkDialog(this)
                .setTitle("连接设备")
                .setView(box)
                .setPositiveButton("连接同步", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        connect(host.getText().toString().trim(), code.getText().toString().trim());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void connect(String endpoint) {
        final EditText code = new EditText(this);
        code.setHint("配对码");
        InkUI.edit(code);
        new InkDialog(this)
                .setTitle("配对码")
                .setView(code)
                .setPositiveButton("连接同步", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        connect(endpoint, code.getText().toString().trim());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void connect(String endpoint, String code) {
        if (syncing || endpoint.length() == 0 || code.length() == 0) return;
        syncing = true;
        final Dialog pd = InkProgress.show(this, "同步中", "", true, false);
        new AsyncTask<Void, Void, String>() {
            @Override protected String doInBackground(Void... ignored) {
                try {
                    Map<String, String> cfg = new LinkedHashMap<String, String>();
                    cfg.put("endpoint", endpoint);
                    cfg.put("user", "pearead");
                    cfg.put("password", code);
                    SyncService.SyncResult r = new SyncService(LanSyncActivity.this)
                            .sync(new WebDavTransport(cfg, false),
                                    new LiteShelf(LanSyncActivity.this),
                                    new OnlineLibrary(LanSyncActivity.this));
                    return r.message;
                } catch (Exception e) {
                    return "同步失败：" + CloudNet.safeError(e);
                }
            }
            @Override protected void onPostExecute(String msg) {
                syncing = false;
                try { pd.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(LanSyncActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        }.execute();
    }

    private LinearLayout.LayoutParams rowParams() {
        return rowParams(dp(10));
    }

    private LinearLayout.LayoutParams rowParams(int topMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = topMargin;
        return p;
    }

    private void actionButton(LinearLayout parent, String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        InkUI.button(b);
        b.setOnClickListener(l);
        parent.addView(b, rowParams());
    }

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
