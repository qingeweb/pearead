package com.pearead.lite;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 多端同步二级页：10 种存储服务、凭据配置、登录授权与立即同步。 */
public class WebDavActivity extends Activity {
    private static final int REQ_LOGIN = 1001;

    private SyncService sync;
    private SyncBackend backend;
    private String provider = "webdav";
    private LinearLayout form;
    private TextView providerLabel;
    private EditText endpoint, user, password, folder, domain;
    private CheckBox importOnly, implicitTls;
    private Map<String, String> cfg;
    private final List<String> cloudFolderIds = new ArrayList<String>();
    private final List<String> cloudFolderNames = new ArrayList<String>();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("");
        sync = new SyncService(this);
        backend = sync.backend();
        provider = backend.provider();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);

        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(true);
        scroll.setFocusableInTouchMode(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(16), dp(6), dp(16), dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        root.addView(InkUI.pageHeader(this, "多端同步"), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 存储服务选择（对齐主程序：10 项单选）
        providerLabel = new TextView(this);
        providerLabel.setTextColor(Theme.TEXT[0]);
        providerLabel.setBackgroundDrawable(InkUI.outlinePill());
        providerLabel.setGravity(Gravity.CENTER_VERTICAL);
        InkUI.setSp(providerLabel, 16);
        providerLabel.setPadding(dp(12), dp(12), dp(12), dp(12));
        providerLabel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showProviderDialog(); }
        });
        root.addView(providerLabel, rowParams());

        form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        root.addView(form, rowParams());

        actionButton(root, "保存设置", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (collect()) Toast.makeText(WebDavActivity.this, "已保存", Toast.LENGTH_SHORT).show();
            }
        });
        actionButton(root, "立即同步 / 导入", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (collect()) doSync();
            }
        });
        actionButton(root, "局域网同步", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(WebDavActivity.this, LanSyncActivity.class));
            }
        });
        InkUI.apply(root);
        rebuildForm();
    }

    private void showProviderDialog() {
        int checked = 0;
        for (int i = 0; i < SyncBackend.IDS.length; i++) {
            if (SyncBackend.IDS[i].equals(provider)) { checked = i; break; }
        }
        new InkDialog(this)
                .setTitle("存储服务")
                .setSingleChoiceItems(SyncBackend.TITLES, checked,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int which) {
                                d.dismiss();
                                provider = SyncBackend.IDS[which];
                                backend.select(provider);
                                cfg = backend.config(provider);
                                rebuildForm();
                            }
                        })
                .show();
    }

    private void rebuildForm() {
        form.removeAllViews();
        cfg = backend.config(provider);
        providerLabel.setText("存储服务：" + SyncBackend.title(provider));
        endpoint = user = password = folder = domain = null;
        implicitTls = null;

        if (SyncBackend.isWebDav(provider) || "ftp".equals(provider)
                || "ftps".equals(provider) || "smb".equals(provider)) {
            endpoint = input("地址", SyncBackend.get(cfg, "endpoint", ""),
                    "webdav".equals(provider) ? "WebDAV 目录地址"
                            : "ftps".equals(provider) ? "ftps://主机/目录"
                            : "ftp".equals(provider) ? "ftp://主机/目录" : "smb://主机/共享/目录");
            user = input("账号", SyncBackend.get(cfg, "user", ""), "账号");
            password = password("密码", SyncBackend.get(cfg, "password", ""));
            if ("smb".equals(provider)) {
                domain = input("域（可选）", SyncBackend.get(cfg, "domain", ""), "域 / 工作组");
            }
            if ("ftps".equals(provider)) {
                implicitTls = new CheckBox(this);
                implicitTls.setText("隐式 FTPS（端口 990）");
                implicitTls.setChecked("1".equals(SyncBackend.get(cfg, "implicit", "0")));
                implicitTls.setTextColor(Theme.TEXT[0]);
                InkUI.setSp(implicitTls, 15);
                form.addView(implicitTls, rowParams());
            }
            if ("ftp".equals(provider) || "ftps".equals(provider) || "smb".equals(provider)) {
                actionButton(form, "浏览目录", new View.OnClickListener() {
                    @Override public void onClick(View v) { browseRemoteFolder(); }
                });
            }
        } else {
            String token = SyncBackend.get(cfg, "password", "");
            TextView status = new TextView(this);
            status.setText(token.length() > 0 ? "授权状态：已登录" : "授权状态：未登录");
            status.setTextColor(Theme.TEXT[0]);
            InkUI.setSp(status, 15);
            form.addView(status, rowParams());
            actionButton(form, token.length() > 0 ? "重新登录" : "登录授权",
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            startActivityForResult(
                                    new Intent(WebDavActivity.this, CloudLoginActivity.class)
                                            .putExtra("provider", provider), REQ_LOGIN);
                        }
                    });
            folder = input("同步目录名", SyncBackend.get(cfg, "endpoint", ""),
                    SyncBackend.DEFAULT_FOLDER);
            if ("quark".equals(provider) || "tianyi".equals(provider)
                    || "mobile139".equals(provider) || "ali".equals(provider)) {
                actionButton(form, "选择目录", new View.OnClickListener() {
                    @Override public void onClick(View v) { browseCloudFolder(); }
                });
            }
        }

        importOnly = new CheckBox(this);
        importOnly.setText("仅单向导入（勾选后只读云端；默认双向同步）");
        importOnly.setChecked(sync.importOnly());
        importOnly.setTextColor(Theme.TEXT[0]);
        InkUI.setSp(importOnly, 15);
        form.addView(importOnly, rowParams());
        InkUI.apply(form);
    }

    private boolean collect() {
        cfg = new LinkedHashMap<String, String>(backend.config(provider));
        if (endpoint != null) cfg.put("endpoint", endpoint.getText().toString().trim());
        if (user != null) cfg.put("user", user.getText().toString().trim());
        if (password != null) cfg.put("password", password.getText().toString());
        if (domain != null) cfg.put("domain", domain.getText().toString().trim());
        if (implicitTls != null) cfg.put("implicit", implicitTls.isChecked() ? "1" : "0");
        if (folder != null) cfg.put("endpoint", folder.getText().toString().trim());
        if (!SyncBackend.isWebDav(provider) && !cfg.containsKey("endpoint")) {
            cfg.put("endpoint", SyncBackend.DEFAULT_FOLDER);
        }
        backend.save(provider, cfg);
        backend.select(provider);
        sync.setImportOnly(importOnly.isChecked());
        return true;
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQ_LOGIN && result == RESULT_OK && data != null) {
            String token = data.getStringExtra("token");
            if (token != null && token.length() > 0) {
                backend.saveCredentials(provider, token);
                Toast.makeText(this, "登录成功", Toast.LENGTH_SHORT).show();
                rebuildForm();
            }
        }
    }

    private void browseRemoteFolder() {
        if (!collect()) return;
        String parent = "";
        try {
            java.net.URI u = new java.net.URI(SyncBackend.get(cfg, "endpoint", ""));
            String p = u.getPath() == null ? "/" : u.getPath();
            int slash = p.lastIndexOf('/');
            parent = slash > 0 ? p.substring(0, slash) : "";
            if ("smb".equals(provider)) {
                while (parent.startsWith("/")) parent = parent.substring(1);
            }
        } catch (Exception ignored) {}
        final Dialog pd = InkProgress.show(this, "读取目录", "连接服务器…", true, false);
        new AsyncTask<String, Void, Object>() {
            @Override protected Object doInBackground(String... params) {
                try {
                    if ("smb".equals(provider)) return SmbTransport.folders(cfg, params[0]);
                    return FtpTransport.folders(cfg, "ftps".equals(provider), params[0]);
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object res) {
                try { pd.dismiss(); } catch (Exception ignored) {}
                if (res instanceof Exception) {
                    Toast.makeText(WebDavActivity.this, "目录读取失败：" + CloudNet.safeError((Exception) res),
                            Toast.LENGTH_LONG).show();
                    return;
                }
                @SuppressWarnings("unchecked") final List<String> items = (List<String>) res;
                showFolderList(items);
            }
        }.execute(parent);
    }

    private String cloudPath() {
        if (cloudFolderNames.isEmpty()) return "根目录";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < cloudFolderNames.size(); i++) {
            if (i > 0) b.append('/');
            b.append(cloudFolderNames.get(i));
        }
        return b.toString();
    }

    private void browseCloudFolder() {
        cloudFolderIds.clear();
        cloudFolderNames.clear();
        browseCloudFolder("", "根目录");
    }

    private void browseCloudFolder(final String parent, final String path) {
        if (!collect()) return;
        final Dialog pd = InkProgress.show(this, "读取目录", "连接网盘…", true, false);
        new AsyncTask<String, Void, Object>() {
            @Override protected Object doInBackground(String... params) {
                try {
                    CloudSyncTransport t = new CloudSyncTransport(WebDavActivity.this, provider, cfg);
                    try {
                        return CloudFolderBrowser.folders(t.authDrive(), params[0]);
                    } finally { t.close(); }
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object res) {
                try { pd.dismiss(); } catch (Exception ignored) {}
                if (res instanceof Exception) {
                    Toast.makeText(WebDavActivity.this, "目录读取失败：" + CloudNet.safeError((Exception) res),
                            Toast.LENGTH_LONG).show();
                    return;
                }
                @SuppressWarnings("unchecked") final List<Map<String, String>> items =
                        (List<Map<String, String>>) res;
                final List<String> labels = new ArrayList<String>();
                final List<String> ids = new ArrayList<String>();
                if (parent.length() > 0) {
                    labels.add("使用此目录");
                    ids.add("");
                }
                if (!cloudFolderIds.isEmpty()) {
                    labels.add("上级目录");
                    ids.add("..");
                }
                for (Map<String, String> m : items) {
                    labels.add(m.get("name"));
                    ids.add(m.get("id"));
                }
                new InkDialog(WebDavActivity.this)
                        .setTitle(path)
                        .setItems(labels.toArray(new String[0]),
                                new android.content.DialogInterface.OnClickListener() {
                                    @Override public void onClick(android.content.DialogInterface d, int which) {
                                        String chosen = ids.get(which);
                                        if ("".equals(chosen)) {
                                            cfg.put("folderId", parent);
                                            cfg.put("folderParent", "");
                                            cfg.put("endpoint", path);
                                            backend.save(provider, cfg);
                                            rebuildForm();
                                        } else if ("..".equals(chosen)) {
                                            cloudFolderIds.remove(cloudFolderIds.size() - 1);
                                            cloudFolderNames.remove(cloudFolderNames.size() - 1);
                                            String up = cloudFolderIds.isEmpty()
                                                    ? "" : cloudFolderIds.get(cloudFolderIds.size() - 1);
                                            browseCloudFolder(up, cloudPath());
                                        } else {
                                            cloudFolderIds.add(chosen);
                                            cloudFolderNames.add(labels.get(which));
                                            browseCloudFolder(chosen, cloudPath());
                                        }
                                    }
                                })
                        .setNegativeButton("取消", null)
                        .show();
            }
        }.execute(parent);
    }

    private void showFolderList(final List<String> names) {
        new InkDialog(this)
                .setTitle("选择同步目录")
                .setItems(names.toArray(new String[0]),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int which) {
                                String picked = names.get(which);
                                try {
                                    java.net.URI u = new java.net.URI(SyncBackend.get(cfg, "endpoint", ""));
                                    String p = u.getPath() == null ? "/" : u.getPath();
                                    int slash = p.lastIndexOf('/');
                                    String dir = slash > 0 ? p.substring(0, slash) : "";
                                    if ("smb".equals(provider)) {
                                        while (dir.startsWith("/")) dir = dir.substring(1);
                                        if (dir.length() > 0) dir += "/";
                                    } else if (!dir.endsWith("/")) dir += "/";
                                    String port = u.getPort() > 0 ? ":" + u.getPort() : "";
                                    cfg.put("endpoint", u.getScheme() + "://" + u.getHost()
                                            + port + "/" + dir + picked + "/");
                                    backend.save(provider, cfg);
                                    rebuildForm();
                                } catch (Exception e) {
                                    Toast.makeText(WebDavActivity.this, "地址无效", Toast.LENGTH_SHORT).show();
                                }
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doSync() {
        final Dialog pd = InkProgress.show(this, "同步中", "连接 " + SyncBackend.title(provider) + "…", true, false);
        new AsyncTask<Void, Void, String>() {
            @Override protected String doInBackground(Void... params) {
                try {
                    SyncService.SyncResult r = sync.sync(new LiteShelf(WebDavActivity.this),
                            new OnlineLibrary(WebDavActivity.this));
                    return r.message;
                } catch (Exception e) {
                    return "同步失败：" + CloudNet.safeError(e);
                }
            }
            @Override protected void onPostExecute(String msg) {
                try { pd.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(WebDavActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        }.execute();
    }

    private EditText input(String label, String value, String hint) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        InkUI.setSp(t, 13);
        t.setText(label);
        t.setTextColor(Theme.TEXT[0]);
        box.addView(t);
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(value);
        et.setTextColor(Theme.TEXT[0]);
        et.setBackgroundDrawable(InkUI.border());
        box.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        form.addView(box, rowParams());
        return et;
    }

    private EditText password(String label, String value) {
        EditText et = input(label, value, "密码 / 授权凭据");
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        return et;
    }

    private void actionButton(LinearLayout parent, String label, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(Theme.TEXT[0]);
        b.setBackgroundDrawable(InkUI.outlinePill());
        b.setGravity(Gravity.CENTER);
        InkUI.setSp(b, 16);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        b.setFocusable(false);
        LinearLayout.LayoutParams lp = rowParams();
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        parent.addView(b);
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        return lp;
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
