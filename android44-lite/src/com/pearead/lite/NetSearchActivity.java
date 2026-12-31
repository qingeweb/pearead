package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 书城：番茄榜单/书号、通用 HTML 源、开源阅读 JS 书源 → 在线阅读 + 逐章缓存 + TXT 导出。 */
public class NetSearchActivity extends Activity {

    private EditText keyword;
    private ListView resultList;
    private Button sourceBtn;
    private final List<NetSource.SearchHit> hits = new ArrayList<NetSource.SearchHit>();
    private ArrayAdapter<String> adapter;
    private NetSource.Rule rule;
    private OnlineLibrary onlineLib;
    private LegadoStore legadoStore;
    private LegadoService legadoService;
    private LegadoSource activeSource;
    private boolean comicMode; // 漫画频道进入：JS 书源结果直接打开漫画阅读器
    private Button importComicBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        comicMode = getIntent().getBooleanExtra("comicMode", false);
        setTitle(comicMode ? "书城 · 漫画" : "书城 · 在线小说");
        rule = NetSource.builtInRules().get(0);
        onlineLib = new OnlineLibrary(this);
        legadoStore = new LegadoStore(this);
        legadoService = new LegadoService(legadoStore);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = 16;
        root.setPadding(p, p, p, p);
        root.addView(InkUI.pageHeader(this, comicMode ? "漫画搜索" : "书城搜索"),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        sourceBtn = new Button(this);
        sourceBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { chooseSource(); }
        });
        addSpaced(root, sourceBtn);

        keyword = new EditText(this);
        keyword.setHint(comicMode ? "漫画名 / 作者" : "书名 / 番茄书号");
        addSpaced(root, keyword);

        Button searchBtn = new Button(this);
        searchBtn.setText(comicMode ? "搜索漫画" : "搜索（当前书源）");
        searchBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doSearch(); }
        });
        addSpaced(root, searchBtn);

        if (comicMode) {
            importComicBtn = new Button(this);
            importComicBtn.setText("一键导入漫画图源（58 条）");
            importComicBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { importComicSources(); }
            });
            addSpaced(root, importComicBtn);
        }

        Button manageBtn = new Button(this);
        manageBtn.setText(comicMode ? "开源阅读漫画源管理" : "开源阅读 JS 书源管理");
        manageBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(NetSearchActivity.this, LegadoSourceActivity.class));
            }
        });
        addSpaced(root, manageBtn);

        Button discoverBtn = new Button(this);
        discoverBtn.setText(comicMode ? "发现（漫画源频道）" : "发现（当前 JS 书源频道）");
        discoverBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doDiscover(); }
        });
        addSpaced(root, discoverBtn);

        Button aggregateBtn = new Button(this);
        aggregateBtn.setText(comicMode ? "跨源聚合搜索（全部漫画源）" : "跨源聚合搜索（全部启用书源）");
        aggregateBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doAggregateSearch(); }
        });
        addSpaced(root, aggregateBtn);

        if (!comicMode) {
            Button idBtn = new Button(this);
            idBtn.setText("按番茄书号加入");
            idBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { addByBookId(); }
            });
            addSpaced(root, idBtn);

            Button rankBtn = new Button(this);
            rankBtn.setText("番茄榜单（免搜索）");
            rankBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { doFanqieRank(); }
            });
            addSpaced(root, rankBtn);
        }

        resultList = new ListView(this);
        adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, new ArrayList<String>());
        resultList.setAdapter(adapter);
        resultList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                if (pos >= 0 && pos < hits.size()) confirm(hits.get(pos));
            }
        });
        root.addView(resultList, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        InkUI.apply(this);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        if (getCurrentFocus() != null) getCurrentFocus().clearFocus();
        if (comicMode && activeSource == null) {
            activeSource = pickDefaultComic(comicSources());
        }
        updateSourceButton();
        // 书城「开源阅读书源」入口：带入初始关键词与书源 key，自动搜索
        String initQuery = getIntent().getStringExtra("query");
        String initKey = getIntent().getStringExtra("sourceKey");
        if (initQuery != null && initQuery.length() > 0) {
            keyword.setText(initQuery);
            if (initKey != null && initKey.length() > 0) {
                LegadoSource s = legadoStore.find(initKey);
                if (s != null) { activeSource = s; rule = null; }
            }
            doSearch();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (legadoStore == null) return;
        legadoStore = new LegadoStore(this);
        legadoService = new LegadoService(legadoStore);
        if (activeSource != null && legadoStore.find(activeSource.key()) == null) activeSource = null;
        if (comicMode && activeSource == null) {
            activeSource = pickDefaultComic(comicSources());
        }
        updateSourceButton();
    }

    /** 统一间距：书城搜索页各按钮之间留出空隙，避免挤在一起。 */
    private void addSpaced(LinearLayout root, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        root.addView(v, lp);
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }

    /** 漫画频道只列 type=2（Legado 漫画图源），避免误选小说文字源。 */
    private List<LegadoSource> comicSources() {
        List<LegadoSource> out = new ArrayList<LegadoSource>();
        for (LegadoSource s : legadoStore.enabled()) if (s.type == 2) out.add(s);
        return out;
    }

    /** 默认优先选实测可用的漫画源，避免落到空结果源。 */
    private LegadoSource pickDefaultComic(List<LegadoSource> cs) {
        for (LegadoSource s : cs) if (s.name.contains("内置")) return s;
        for (LegadoSource s : cs) if (s.name.contains("看漫画网")) return s;
        for (LegadoSource s : cs) if (s.name.contains("腾讯漫画")) return s;
        return cs.isEmpty() ? null : cs.get(0);
    }

    private void updateSourceButton() {
        if (comicMode) {
            sourceBtn.setText("当前漫画源：" + (activeSource == null ? "未选择（点击导入）" : activeSource.name)
                    + "（点击切换）");
        } else {
            sourceBtn.setText("当前书源：" + (activeSource == null ? "通用 HTML 源" : activeSource.name) + "（点击切换）");
        }
    }

    private void chooseSource() {
        if (comicMode) {
            final List<LegadoSource> srcs = comicSources();
            if (srcs.isEmpty()) {
                Toast.makeText(this, "还没有漫画图源，正在导入漫画源订阅", Toast.LENGTH_SHORT).show();
                importComicSources();
                return;
            }
            CharSequence[] names = new CharSequence[srcs.size() + 1];
            names[0] = "一键导入更多漫画图源…";
            for (int i = 0; i < srcs.size(); i++) names[i + 1] = srcs.get(i).name;
            new InkDialog(this).setTitle("选择漫画图源")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) { importComicSources(); return; }
                        activeSource = srcs.get(which - 1);
                        updateSourceButton();
                    }
                })
                .setNegativeButton("取消", null).show();
            return;
        }
        final List<LegadoSource> srcs = legadoStore.enabled();
        CharSequence[] names = new CharSequence[srcs.size() + 1];
        names[0] = "通用 HTML 源";
        for (int i = 0; i < srcs.size(); i++) names[i + 1] = srcs.get(i).name;
        new InkDialog(this).setTitle("选择搜索书源")
            .setItems(names, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    activeSource = which == 0 ? null : srcs.get(which - 1);
                    updateSourceButton();
                }
            })
            .setNegativeButton("取消", null).show();
    }

    /** 墨水屏清理书源名里的 emoji/装饰符号，避免彩块与 4.4 uiautomator 代理对异常。 */
    private static String cleanSourceName(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            boolean ok = (cp >= 0x4E00 && cp <= 0x9FFF)
                    || (cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z')
                    || (cp >= '0' && cp <= '9')
                    || cp == ' ' || cp == '·' || cp == '-' || cp == '_'
                    || cp == '(' || cp == ')' || cp == '（' || cp == '）'
                    || cp == '#' || cp == '.';
            if (ok) b.appendCodePoint(cp);
        }
        return b.toString().replaceAll("\\s+", " ").trim();
    }

    /** 一键拉取社区漫画图源订阅，只保留 Legado type=2 漫画源，适配低配机。 */
    private void importComicSources() {
        final android.app.Dialog pd = InkProgress.show(this, "导入漫画源", "下载漫画图源订阅…", true, false);
        new AsyncTask<Void, Void, String>() {
            @Override protected String doInBackground(Void... params) {
                try {
                    LegadoHttp.Request r = new LegadoHttp.Request();
                    r.url = BuiltinSources.RECOMMENDED[BuiltinSources.RECOMMENDED.length - 1][1];
                    String body = new LegadoHttp(legadoStore).send(r, null).body;
                    List<LegadoSource> all = new ArrayList<LegadoSource>();
                    String builtin = BuiltinSources.builtinComicSourceJson(NetSearchActivity.this);
                    if (builtin.length() > 0) all.addAll(LegadoSource.parseList(builtin));
                    all.addAll(LegadoSource.parseList(body));
                    List<LegadoSource> comics = new ArrayList<LegadoSource>();
                    for (LegadoSource s : all) {
                        if (s.type == 2) {
                            s.rename(cleanSourceName(s.name));
                            comics.add(s);
                        }
                    }
                    if (comics.isEmpty()) return "订阅里没有漫画图源，请检查网络";
                    int[] res = legadoStore.addAll(comics);
                    return "已导入 " + comics.size() + " 条漫画图源（新增 "
                            + res[0] + "，更新 " + res[1] + "）";
                } catch (Exception e) {
                    return "导入失败：" + e.getMessage();
                }
            }
            @Override protected void onPostExecute(String msg) {
                pd.dismiss();
                Toast.makeText(NetSearchActivity.this, msg, Toast.LENGTH_LONG).show();
                legadoStore = new LegadoStore(NetSearchActivity.this);
                legadoService = new LegadoService(legadoStore);
                if (comicMode && activeSource == null) activeSource = pickDefaultComic(comicSources());
                updateSourceButton();
            }
        }.execute();
    }

    private void doFanqieRank() {
        final android.app.Dialog pd = InkProgress.show(this, "加载榜单", "连接番茄小说…", true, false);
        new AsyncTask<Void, Void, String>() {
            private List<NetSource.SearchHit> found;
            @Override protected String doInBackground(Void... params) {
                try {
                    found = NetSource.fanqieRank();
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                if (err != null) {
                    Toast.makeText(NetSearchActivity.this, "加载失败：" + err, Toast.LENGTH_LONG).show();
                    return;
                }
                showHits(found);
            }
        }.execute();
    }

    private void addByBookId() {
        final String id = keyword.getText().toString().trim();
        if (!id.matches("\\d{10,}")) {
            Toast.makeText(this, "请输入番茄书号（10 位以上数字）", Toast.LENGTH_SHORT).show();
            return;
        }
        NetSource.SearchHit h = new NetSource.SearchHit();
        h.title = "番茄书 " + id;
        h.author = "番茄";
        h.url = "https://fanqienovel.com/page/" + id;
        confirm(h);
    }

    private void doSearch() {
        final String q = keyword.getText().toString().trim();
        if (q.length() == 0) {
            Toast.makeText(this, "请输入书名或书号", Toast.LENGTH_SHORT).show();
            return;
        }
        if (comicMode) {
            if (activeSource == null || activeSource.type != 2) {
                List<LegadoSource> comics = comicSources();
                if (comics.isEmpty()) {
                    Toast.makeText(this, "请先点「一键导入漫画图源」", Toast.LENGTH_LONG).show();
                    return;
                }
                activeSource = comics.get(0);
                updateSourceButton();
            }
            doLegadoSearch(q);
            return;
        }
        if (activeSource != null) { doLegadoSearch(q); return; }
        if (rule.searchUrl.length() == 0) {
            Toast.makeText(this,
                    "通用 HTML 源未配置搜索地址；番茄小说请用榜单或书号加入。",
                    Toast.LENGTH_LONG).show();
            return;
        }
        final android.app.Dialog pd = InkProgress.show(this, "搜索中", "连接书源…", true, false);
        new AsyncTask<Void, Void, String>() {
            private List<NetSource.SearchHit> found;
            @Override protected String doInBackground(Void... params) {
                try {
                    found = NetSource.search(rule, q);
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                if (err != null) {
                    Toast.makeText(NetSearchActivity.this, "搜索失败：" + err, Toast.LENGTH_LONG).show();
                    return;
                }
                showHits(found);
            }
        }.execute();
    }

    private void doLegadoSearch(final String q) {
        final LegadoSource selected = activeSource;
        final android.app.Dialog pd = InkProgress.show(this, "搜索中", "执行 JS 书源规则…", true, false);
        new AsyncTask<Void, Void, String>() {
            private List<NetSource.SearchHit> found = new ArrayList<NetSource.SearchHit>();
            @Override protected String doInBackground(Void... params) {
                try {
                    List<LegadoService.Book> books = legadoService.search(selected, q, 1);
                    for (LegadoService.Book b : books) {
                        NetSource.SearchHit h = new NetSource.SearchHit();
                        h.title = b.name;
                        h.author = b.author;
                        h.url = b.url;
                        h.sourceName = b.sourceName;
                        h.sourceKey = b.sourceKey;
                        h.intro = b.intro;
                        h.coverUrl = b.coverUrl;
                        h.legado = true;
                        found.add(h);
                    }
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                if (err != null) Toast.makeText(NetSearchActivity.this, "搜索失败：" + err, Toast.LENGTH_LONG).show();
                else showHits(found);
            }
        }.execute();
    }

    private static NetSource.SearchHit toHit(LegadoService.Book b) {
        NetSource.SearchHit h = new NetSource.SearchHit();
        h.title = b.name;
        h.author = b.author;
        h.url = b.url;
        h.sourceName = b.sourceName;
        h.sourceKey = b.sourceKey;
        h.intro = b.intro;
        h.coverUrl = b.coverUrl;
        h.legado = true;
        return h;
    }

    private void doDiscover() {
        final LegadoSource selected = comicMode && (activeSource == null || activeSource.type != 2)
                ? (comicSources().isEmpty() ? null : comicSources().get(0)) : activeSource;
        if (comicMode && selected != null) activeSource = selected;
        if (selected == null) {
            Toast.makeText(this, comicMode ? "请先导入漫画图源" : "请先在书源切换中选择一个 JS 书源",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        updateSourceButton();
        final android.app.Dialog pd = InkProgress.show(this, "发现", "读取频道…", true, false);
        new AsyncTask<Void, Void, String>() {
            private List<LegadoService.Book> channels = new ArrayList<LegadoService.Book>();
            @Override protected String doInBackground(Void... params) {
                try {
                    channels = legadoService.channels(selected);
                    return null;
                } catch (Exception e) { return e.getMessage(); }
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                if (err != null) { Toast.makeText(NetSearchActivity.this, "发现失败：" + err, Toast.LENGTH_LONG).show(); return; }
                if (channels.isEmpty()) { Toast.makeText(NetSearchActivity.this, "该书源未配置发现频道", Toast.LENGTH_SHORT).show(); return; }
                CharSequence[] names = new CharSequence[channels.size()];
                for (int i = 0; i < channels.size(); i++) names[i] = channels.get(i).name;
                new InkDialog(NetSearchActivity.this).setTitle("发现频道")
                    .setItems(names, new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            exploreChannel(selected, channels.get(which).url);
                        }
                    }).setNegativeButton("取消", null).show();
            }
        }.execute();
    }

    private void exploreChannel(final LegadoSource src, final String url) {
        final android.app.Dialog pd = InkProgress.show(this, "发现", "加载书籍…", true, false);
        new AsyncTask<Void, Void, String>() {
            private List<NetSource.SearchHit> found = new ArrayList<NetSource.SearchHit>();
            @Override protected String doInBackground(Void... params) {
                try {
                    for (LegadoService.Book b : legadoService.explore(src, url, 1)) found.add(toHit(b));
                    return null;
                } catch (Exception e) { return e.getMessage(); }
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                if (err != null) Toast.makeText(NetSearchActivity.this, "加载失败：" + err, Toast.LENGTH_LONG).show();
                else showHits(found);
            }
        }.execute();
    }

    private void doAggregateSearch() {
        final String q = keyword.getText().toString().trim();
        if (q.isEmpty()) { Toast.makeText(this, "请输入书名", Toast.LENGTH_SHORT).show(); return; }
        final List<LegadoSource> sources = comicMode ? comicSources() : legadoStore.enabled();
        if (sources.isEmpty()) {
            Toast.makeText(this, comicMode ? "请先导入漫画图源" : "请先导入并启用 JS 书源",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final android.app.Dialog pd = InkProgress.show(this, "聚合搜索", "搜索全部书源…", true, false);
        new AsyncTask<Void, Void, String>() {
            private final List<NetSource.SearchHit> found = new ArrayList<NetSource.SearchHit>();
            @Override protected String doInBackground(Void... params) {
                int limit = Math.min(sources.size(), 8);
                for (int i = 0; i < limit; i++) {
                    LegadoSource src = sources.get(i);
                    try {
                        for (LegadoService.Book b : legadoService.search(src, q, 1)) {
                            boolean dup = false;
                            for (NetSource.SearchHit h : found) if (h.title.equals(b.name)) { dup = true; break; }
                            if (!dup) found.add(toHit(b));
                        }
                    } catch (Exception ignored) {}
                }
                return null;
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                showHits(found);
            }
        }.execute();
    }

    private void showHits(List<NetSource.SearchHit> found) {
        hits.clear();
        if (found != null) hits.addAll(found);
        adapter.clear();
        for (NetSource.SearchHit h : hits) {
            String label = h.title + (h.author.length() > 0 ? " · " + h.author : "");
            if (h.legado) label += " [" + h.sourceName + "]";
            adapter.add(label);
        }
        adapter.notifyDataSetChanged();
        if (hits.isEmpty()) Toast.makeText(this, "没有找到书籍", Toast.LENGTH_SHORT).show();
    }

    private void confirm(final NetSource.SearchHit hit) {
        // 漫画频道：JS 书源结果直接进漫画阅读器，不走小说详情/缓存 TXT 流程。
        if (comicMode) {
            if (hit.legado) {
                Intent i = new Intent(NetSearchActivity.this, ComicReaderActivity.class);
                i.putExtra("sourceKey", hit.sourceKey);
                i.putExtra("url", hit.url);
                i.putExtra("title", hit.title);
                i.putExtra("author", hit.author);
                i.putExtra("cover", hit.coverUrl);
                Matcher bid = Pattern.compile("[?&]comic_id=(\\d+)").matcher(hit.url == null ? "" : hit.url);
                if (bid.find()) i.putExtra("bid", bid.group(1));
                startActivity(i);
            } else {
                Toast.makeText(this, "请用漫画图源搜索后再打开", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        final boolean fanqie = "番茄".equals(hit.author) || hit.url.contains("fanqienovel.com");
        String[] items;
        if (hit.legado) {
            items = new String[]{"在线阅读（边看边缓存）", "缓存前 30 章并导出 TXT", "仅加入书架"};
        } else if (fanqie) {
            items = new String[]{"在线阅读（边看边缓存）", "缓存前 30 章为 TXT", "仅加入书架"};
        } else {
            items = new String[]{"下载为 TXT（通用源）"};
        }
        new InkDialog(this).setTitle(hit.title)
            .setItems(items, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    if (hit.legado) {
                        Intent i = new Intent(NetSearchActivity.this, BookDetailActivity.class);
                        i.putExtra("sourceKey", hit.sourceKey);
                        i.putExtra("url", hit.url);
                        i.putExtra("title", hit.title);
                        i.putExtra("author", hit.author);
                        i.putExtra("intro", hit.intro);
                        i.putExtra("cover", hit.coverUrl);
                        startActivity(i);
                    } else if (fanqie) addFanqie(hit, which);
                    else downloadGeneric(hit);
                }
            }).show();
    }

    private void addLegado(final NetSource.SearchHit hit, final int action) {
        final android.app.Dialog pd = InkProgress.show(this, "加入书架", "读取目录（JS 书源）…", true, false);
        new AsyncTask<Void, Void, String>() {
            private String onlineId;
            private OnlineLibrary.OnlineBook cachedBook;
            private List<NetSource.Chapter> cachedChapters;
            private String cachedName;
            @Override protected String doInBackground(Void... params) {
                try {
                    LegadoSource src = legadoStore.find(hit.sourceKey);
                    if (src == null) return "书源不存在，请重新导入";
                    LegadoService.Book b = new LegadoService.Book();
                    b.sourceKey = src.key();
                    b.sourceName = src.name;
                    b.url = hit.url;
                    b.tocUrl = hit.url;
                    b.name = hit.title;
                    b.author = hit.author;
                    b.intro = hit.intro;
                    b.coverUrl = hit.coverUrl;
                    try { legadoService.fillBookInfo(src, b); } catch (Exception ignored) {}
                    OnlineLibrary.OnlineBook book = onlineLib.addLegado(b, action != 0);
                    onlineId = book.id;
                    List<NetSource.Chapter> chapters = onlineLib.loadChapters(onlineId);
                    if (chapters.isEmpty()) {
                        chapters = legadoService.toc(src, b);
                        onlineLib.saveChapters(onlineId, chapters);
                    }
                    onlineLib.setChapterTotal(onlineId, chapters.size());
                    cachedBook = book;
                    cachedChapters = chapters;
                    cachedName = b.name;
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                if (err != null) {
                    Toast.makeText(NetSearchActivity.this, "加入失败：" + err, Toast.LENGTH_LONG).show();
                    return;
                }
                if (action == 0) {
                    Intent i = new Intent(NetSearchActivity.this, ReaderActivity.class);
                    i.putExtra("onlineId", onlineId);
                    i.putExtra("title", hit.title);
                    startActivity(i);
                } else if (action == 1) {
                    final int n = Math.min(30, cachedChapters.size());
                    final List<NetSource.Chapter> cs = cachedChapters;
                    final String name = cachedName;
                    final String oid = onlineId;
                    if (CacheManager.start(NetSearchActivity.this, hit.title, onlineLib,
                            cachedBook, cs, 0, n, new Runnable() {
                                @Override public void run() {
                                    new Thread(new Runnable() {
                                        @Override public void run() {
                                            try {
                                                File dir = new File("/sdcard/Books");
                                                if (!dir.exists()) dir.mkdirs();
                                                onlineLib.exportTxt(oid, cs, 0, n,
                                                        new File(dir, safe(name) + ".txt"));
                                                runOnUiThread(new Runnable() {
                                                    @Override public void run() {
                                                        Toast.makeText(NetSearchActivity.this,
                                                                "已缓存并导出 TXT 到 /sdcard/Books",
                                                                Toast.LENGTH_LONG).show();
                                                    }
                                                });
                                            } catch (Throwable ignored) {}
                                        }
                                    }, "pearead-export").start();
                                }
                            })) {
                        CacheManager.showProgressDialog(NetSearchActivity.this);
                    }
                } else {
                    Toast.makeText(NetSearchActivity.this, "已加入书架", Toast.LENGTH_SHORT).show();
                }
            }
        }.execute();
    }

    private void addFanqie(final NetSource.SearchHit hit, final int action) {
        final android.app.Dialog pd = InkProgress.show(this, "加入书架", "读取书籍信息与完整目录…", true, false);
        new AsyncTask<Void, Void, String>() {
            private String onlineId;
            private OnlineLibrary.OnlineBook cachedBook;
            private List<NetSource.Chapter> cachedChapters;
            private String cachedName;
            @Override protected String doInBackground(Void... params) {
                try {
                    String bookId = NetSource.bookIdFromUrl(hit.url);
                    NetSource.BookInfo info = NetSource.fanqieBookInfo(bookId);
                    if (info.title.length() == 0) {
                        info.title = hit.title;
                        info.author = hit.author;
                    }
                    OnlineLibrary.OnlineBook book = onlineLib.add(
                            info, OnlineLibrary.SOURCE_FANQIE, action != 0);
                    onlineId = book.id;
                    List<NetSource.Chapter> chapters = onlineLib.loadChapters(onlineId);
                    if (chapters.isEmpty()) {
                        chapters = NetSource.fanqieDirectory(bookId, hit.url);
                        onlineLib.saveChapters(onlineId, chapters);
                    }
                    onlineLib.setChapterTotal(onlineId, chapters.size());
                    cachedBook = book;
                    cachedChapters = chapters;
                    cachedName = info.title;
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                if (err != null) {
                    Toast.makeText(NetSearchActivity.this, "加入失败：" + err, Toast.LENGTH_LONG).show();
                    return;
                }
                if (action == 0) {
                    Intent i = new Intent(NetSearchActivity.this, ReaderActivity.class);
                    i.putExtra("onlineId", onlineId);
                    i.putExtra("title", hit.title);
                    startActivity(i);
                } else if (action == 1) {
                    final int n = Math.min(30, cachedChapters.size());
                    final List<NetSource.Chapter> cs = cachedChapters;
                    final String name = cachedName;
                    final String oid = onlineId;
                    if (CacheManager.start(NetSearchActivity.this, hit.title, onlineLib,
                            cachedBook, cs, 0, n, new Runnable() {
                                @Override public void run() {
                                    new Thread(new Runnable() {
                                        @Override public void run() {
                                            try {
                                                File dir = new File("/sdcard/Books");
                                                if (!dir.exists()) dir.mkdirs();
                                                onlineLib.exportTxt(oid, cs, 0, n,
                                                        new File(dir, safe(name) + ".txt"));
                                                runOnUiThread(new Runnable() {
                                                    @Override public void run() {
                                                        Toast.makeText(NetSearchActivity.this,
                                                                "已缓存并导出 TXT 到 /sdcard/Books",
                                                                Toast.LENGTH_LONG).show();
                                                    }
                                                });
                                            } catch (Throwable ignored) {}
                                        }
                                    }, "pearead-export").start();
                                }
                            })) {
                        CacheManager.showProgressDialog(NetSearchActivity.this);
                    }
                } else {
                    Toast.makeText(NetSearchActivity.this, "已加入书架", Toast.LENGTH_SHORT).show();
                }
            }
        }.execute();
    }

    private void downloadGeneric(final NetSource.SearchHit hit) {
        final android.app.Dialog pd = InkProgress.show(this, "下载中", "抓取章节…", true, false);
        new AsyncTask<Void, Integer, String>() {
            @Override protected String doInBackground(Void... params) {
                try {
                    List<NetSource.Chapter> chapters = NetSource.toc(rule, hit.url);
                    if (chapters.isEmpty()) return "未找到章节目录";
                    int limit = Math.min(chapters.size(), 30);
                    StringBuilder text = new StringBuilder();
                    text.append(hit.title).append('\n')
                        .append(hit.author).append('\n').append('\n');
                    for (int i = 0; i < limit; i++) {
                        NetSource.Chapter ch = chapters.get(i);
                        try {
                            text.append(ch.title).append('\n')
                                .append(NetSource.content(rule, ch.url)).append("\n\n");
                        } catch (Exception e) {
                            text.append(ch.title).append('\n')
                                .append("（本章抓取失败：").append(e.getMessage()).append("）\n\n");
                        }
                        publishProgress(i + 1, limit);
                        if (text.length() > 6 * 1024 * 1024) break;
                    }
                    File dir = new File("/sdcard/Books");
                    if (!dir.exists()) dir.mkdirs();
                    File out = new File(dir, safe(hit.title) + ".txt");
                    FileOutputStream fos = new FileOutputStream(out);
                    try { fos.write(Crdt.utf8(text.toString())); }
                    finally { fos.close(); }
                    return "已保存 " + limit + " 章：" + out.getAbsolutePath();
                } catch (Exception e) {
                    return "下载失败：" + e.getMessage();
                }
            }
            @Override protected void onProgressUpdate(Integer... vals) {
                InkProgress.message(pd, "抓取 " + vals[0] + " / " + vals[1] + " 章");
            }
            @Override protected void onPostExecute(String msg) {
                pd.dismiss();
                Toast.makeText(NetSearchActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        }.execute();
    }

    private static String safe(String name) {
        return name == null ? "book" : name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }
}
