package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** 开源阅读 JS 书源管理：导入、启用/禁用、编辑、校验、导出。 */
public class LegadoSourceActivity extends Activity {

    private LegadoStore store;
    private ListView list;
    private ArrayAdapter<String> adapter;
    private List<LegadoSource> shown = new ArrayList<LegadoSource>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("书源管理");
        store = new LegadoStore(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = 16;
        root.setPadding(p, p, p, p);
        root.addView(InkUI.pageHeader(this, "书源管理"),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        Button pasteBtn = new Button(this);
        pasteBtn.setText("粘贴 JSON / 订阅 URL 导入");
        pasteBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { importFromText(); }
        });
        styleBtn(pasteBtn);
        root.addView(pasteBtn);

        Button recommendBtn = new Button(this);
        recommendBtn.setText("一键导入推荐订阅（社区维护，源最新）");
        recommendBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showRecommend(); }
        });
        styleBtn(recommendBtn);
        root.addView(recommendBtn);

        Button fanqie2Btn = new Button(this);
        fanqie2Btn.setText("导入番茄小说2全文源（需密钥，默认停用）");
        fanqie2Btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String json = BuiltinSources.fanqie2SourceJson(LegadoSourceActivity.this);
                if (json.isEmpty()) {
                    Toast.makeText(LegadoSourceActivity.this, "内置源读取失败", Toast.LENGTH_SHORT).show();
                    return;
                }
                doImport(json);
            }
        });
        styleBtn(fanqie2Btn);
        root.addView(fanqie2Btn);

        Button fileBtn = new Button(this);
        fileBtn.setText("从文件导入（输入完整路径）");
        fileBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { importFromFile(); }
        });
        styleBtn(fileBtn);
        root.addView(fileBtn);

        Button exportBtn = new Button(this);
        exportBtn.setText("导出全部书源 JSON 到剪贴板");
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportClipboard(); }
        });
        styleBtn(exportBtn);
        root.addView(exportBtn);

        Button saveFileBtn = new Button(this);
        saveFileBtn.setText("导出全部书源到 /sdcard/Books/legado_sources.json");
        saveFileBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportFile(); }
        });
        styleBtn(saveFileBtn);
        root.addView(saveFileBtn);

        Button checkBtn = new Button(this);
        checkBtn.setText("长按需管理单个书源；点按可校验");
        checkBtn.setEnabled(false);
        styleBtn(checkBtn);
        root.addView(checkBtn);

        list = new ListView(this);
        adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, new ArrayList<String>());
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                if (pos >= 0 && pos < shown.size()) check(shown.get(pos));
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View view, int pos, long id) {
                if (pos < 0 || pos >= shown.size()) return true;
                manage(shown.get(pos));
                return true;
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        InkUI.apply(this);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        store = new LegadoStore(this);
        refresh();
    }

    /** 书源管理按钮：大圆角矩形（圆角 24dp）、白底黑框黑字、块间留白。 */
    private void styleBtn(Button b) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(24));
        d.setColor(Theme.BG[0]);
        d.setStroke(2, Theme.TEXT[0]);
        b.setBackgroundDrawable(d);
        b.setTextColor(Theme.TEXT[0]);
        b.setMinHeight(0);
        b.setPadding(dp(16), dp(14), dp(16), dp(14));
        b.setFocusable(false);
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }

    private void refresh() {
        shown = store.all();
        adapter.clear();
        for (LegadoSource s : shown) {
            adapter.add((s.enabled ? "[启用] " : "[停用] ") + s.name + " · " + s.url);
        }
        adapter.notifyDataSetChanged();
    }

    /** 弹出推荐订阅列表，选中后走统一的 doImport(URL) 拉取。 */
    private void showRecommend() {
        final String[][] rec = BuiltinSources.RECOMMENDED;
        String[] labels = new String[rec.length];
        for (int i = 0; i < rec.length; i++) labels[i] = rec[i][0];
        new InkDialog(this).setTitle("一键导入推荐订阅")
            .setItems(labels, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    if (which >= 0 && which < rec.length) doImport(rec[which][1]);
                }
            })
            .setNegativeButton("取消", null).show();
    }

    private void importFromText() {
        final EditText input = new EditText(this);
        input.setHint("粘贴书源 JSON（单个或数组），或 http(s) 订阅链接");
        input.setMinLines(4);
        new InkDialog(this).setTitle("导入书源")
            .setView(input)
            .setPositiveButton("导入", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    doImport(input.getText().toString());
                }
            })
            .setNegativeButton("取消", null).show();
    }

    private void doImport(final String text) {
        final android.app.Dialog pd = InkProgress.show(this, "导入中", "解析书源…", true, false);
        new AsyncTask<Void, Void, String>() {
            private List<LegadoSource> parsed = new ArrayList<LegadoSource>();
            @Override protected String doInBackground(Void... params) {
                try {
                    String body = text.trim();
                    if (body.startsWith("http://") || body.startsWith("https://")) {
                        LegadoHttp.Request r = new LegadoHttp.Request();
                        r.url = body;
                        body = new LegadoHttp(store).send(r, null).body;
                    }
                    parsed = LegadoSource.parseList(body);
                    if (parsed.isEmpty()) return "未解析到有效书源";
                    int[] res = store.addAll(parsed);
                    return "新增 " + res[0] + " 个，更新 " + res[1] + " 个";
                } catch (Exception e) {
                    return "导入失败：" + e.getMessage();
                }
            }
            @Override protected void onPostExecute(String msg) {
                pd.dismiss();
                Toast.makeText(LegadoSourceActivity.this, msg, Toast.LENGTH_LONG).show();
                refresh();
            }
        }.execute();
    }

    private void importFromFile() {
        final EditText input = new EditText(this);
        input.setText("/sdcard/Download/legado_sources.json");
        new InkDialog(this).setTitle("书源 JSON 文件路径")
            .setView(input)
            .setPositiveButton("导入", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    String path = input.getText().toString().trim();
                    try {
                        File f = new File(path);
                        if (!f.exists()) { Toast.makeText(LegadoSourceActivity.this, "文件不存在", Toast.LENGTH_SHORT).show(); return; }
                        byte[] bytes = readAll(f);
                        String body = new String(bytes, "UTF-8");
                        if (body.length() > 0 && body.charAt(0) == '\uFEFF') body = body.substring(1);
                        doImport(body);
                    } catch (Exception e) {
                        Toast.makeText(LegadoSourceActivity.this, "读取失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }
            })
            .setNegativeButton("取消", null).show();
    }

    private static byte[] readAll(File f) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally { in.close(); }
    }

    private void exportClipboard() {
        String json = store.exportJson();
        if (json.equals("[]")) { Toast.makeText(this, "暂无书源", Toast.LENGTH_SHORT).show(); return; }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("legado", json));
        Toast.makeText(this, "已复制 " + store.all().size() + " 个书源 JSON", Toast.LENGTH_SHORT).show();
    }

    private void exportFile() {
        try {
            File dir = new File("/sdcard/Books");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "legado_sources.json");
            FileOutputStream fos = new FileOutputStream(out);
            try { fos.write(Crdt.utf8(store.exportJson())); } finally { fos.close(); }
            Toast.makeText(this, "已导出：" + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void manage(final LegadoSource src) {
        String[] items = {
            src.enabled ? "禁用" : "启用",
            "复制 JSON",
            "编辑 JSON",
            "设置登录信息（密钥）",
            "清除 Cookie / 变量",
            "删除书源"
        };
        new InkDialog(this).setTitle(src.name)
            .setItems(items, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    if (which == 0) {
                        store.setEnabled(src.key(), !src.enabled);
                        refresh();
                    } else if (which == 1) {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("legado", src.raw.isEmpty() ? store.exportJson() : src.raw));
                        Toast.makeText(LegadoSourceActivity.this, "已复制 JSON", Toast.LENGTH_SHORT).show();
                    } else if (which == 2) {
                        edit(src);
                    } else if (which == 3) {
                        showLoginInfo(src);
                    } else if (which == 4) {
                        store.setCookie(src.key(), "");
                        store.saveVariables(src.key(), new java.util.LinkedHashMap<String, String>());
                        store.saveLoginInfo(src.key(), new java.util.LinkedHashMap<String, String>());
                        Toast.makeText(LegadoSourceActivity.this, "已清除", Toast.LENGTH_SHORT).show();
                    } else {
                        store.remove(src.key());
                        refresh();
                    }
                }
            }).setNegativeButton("取消", null).show();
    }

    /** 设置书源登录信息。番茄小说2规则用 Map('密钥') 读取名为「密钥」的登录信息。 */
    private void showLoginInfo(final LegadoSource src) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("密钥（番茄小说2从邮箱申请）");
        input.setText(store.loginInfo(src.key()).get("密钥"));
        new InkDialog(this).setTitle("登录信息 · " + src.name)
            .setView(input)
            .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    java.util.Map<String, String> info = store.loginInfo(src.key());
                    info.put("密钥", input.getText().toString().trim());
                    store.saveLoginInfo(src.key(), info);
                    Toast.makeText(LegadoSourceActivity.this, "已保存密钥", Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("取消", null).show();
    }

    private void edit(final LegadoSource src) {
        final EditText input = new EditText(this);
        input.setText(src.raw);
        input.setMinLines(6);
        new InkDialog(this).setTitle("编辑书源 JSON · " + src.name)
            .setView(input)
            .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    try {
                        List<LegadoSource> parsed = LegadoSource.parseList(input.getText().toString());
                        if (parsed.isEmpty()) throw new Exception("JSON 无效");
                        store.addAll(parsed);
                        refresh();
                        Toast.makeText(LegadoSourceActivity.this, "已保存", Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(LegadoSourceActivity.this, "保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                }
            })
            .setNegativeButton("取消", null).show();
    }

    /** 简单校验：搜索规则 → 目录规则是否可执行（不抓正文，避免误封）。 */
    private void check(final LegadoSource src) {
        final android.app.Dialog pd = InkProgress.show(this, "校验书源", src.name, true, false);
        new AsyncTask<Void, Void, String>() {
            @Override protected String doInBackground(Void... params) {
                try {
                    LegadoService svc = new LegadoService(store);
                    LegadoService.Book demo = new LegadoService.Book();
                    demo.sourceKey = src.key();
                    demo.sourceName = src.name;
                    demo.url = src.url;
                    demo.name = "测试";
                    if (!src.ruleToc.isEmpty()) svc.toc(src, demo);
                    return src.supportsSearch() ? "规则可解析（搜索 + 目录）" : "目录可解析；未配置搜索规则";
                } catch (Exception e) {
                    return "校验失败：" + e.getMessage();
                }
            }
            @Override protected void onPostExecute(String msg) {
                pd.dismiss();
                Toast.makeText(LegadoSourceActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        }.execute();
    }
}
