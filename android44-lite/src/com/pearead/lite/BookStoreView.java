package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.AsyncTask;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 书城首页（参考主程序书城排版）：顶部分类 Tab + 多榜单分组 + 书籍网格（真实封面）。
 * 数据走番茄 App 接口（xGorgon 签名），书源可切换（番茄 App / 开源阅读书源）。
 * 作为 View 供 MainActivity 三页签内嵌，也可由 BookStoreActivity 独立承载。
 * 配色保持墨水屏纯黑白。
 */
final class BookStoreView extends ScrollView {

    private static final String[] SOURCES = {"番茄App", "开源阅读书源"};
    // 书源切换面板条目（对齐主程序「切换书源」底部面板文案）
    private static final String[] SOURCE_SWITCH = {
            "内置默认（番茄）", "官方全媒体书源（默认官方）",
            "短剧题材发现（官方签名）", "导入社区 Legado JSON 书源"
    };
    // 顶部频道行（参考主程序 HomeTabBar）。推荐与小说内容重复，已去掉推荐；
    // 文学走番茄搜索流，漫画/听书后续接专用阅读器。
    private static final String[] CHANNELS = {"小说", "漫画", "听书", "出版"};
    private static final int CHANNEL_NOVEL = 0, CHANNEL_COMIC = 1,
            CHANNEL_AUDIO = 2, CHANNEL_LITERATURE = 3;
    // 小说频道男生/女生推荐词表（对齐主程序 discovery 的 male/female 口径），
    // 避免「为你推荐」用单一「小说」词把男生女生混在一起。
    // 覆盖主流男生/女生题材（前 4 词同时作为女生 4 个榜 tab 的检索词）；
    // 首屏只并行前 3 词保证速度，下滑按词表轮换逐步覆盖全部分类。
    private static final String[] MALE_REC_WORDS = {
            "都市", "玄幻", "系统", "历史", "仙侠", "科幻", "悬疑", "军事", "年代", "游戏"
    };
    private static final String[] FEMALE_REC_WORDS = {
            "言情", "古言", "现言", "总裁", "甜宠", "穿越", "重生", "豪门", "宫斗", "青春"
    };

    private final Activity act;
    private final Prefs prefs;
    private String novelGender;
    private int sourceIndex = 0;
    private int channelIndex = 0;

    // 排行榜 4 个榜（参考主程序：推荐榜/完本榜/巅峰榜/口碑榜，点击当页切换）
    private static final String[] RANK_TABS = {"推荐榜", "完本榜", "巅峰榜", "口碑榜"};
    private int rankTab = 0;
    private final TextView[] rankTabBtns = new TextView[RANK_TABS.length];
    private LinearLayout rankBooksRow;
    private LinearLayout rankTabRow;

    // 为你推荐：官方搜索接口分页，无限下滑
    // 文学频道题材胶囊：与主程序「文学」频道严格同源（同题材、同查询词、同过滤规则）。
    // 每个题材配一组精准查询词（经典作家/作品名），避免番茄搜索「名著」掺进玄幻网文。
    private static final String[] LIT_CATS = {
            "经典名著", "现代文学", "外国文学", "散文随笔", "诗歌",
            "传记", "当代文学", "古典文学", "戏剧"
    };
    private static final String[][] LIT_QUERIES = {
            {"四大名著", "世界名著", "名著", "红楼梦", "西游记", "水浒传", "三国演义"},
            {"现代文学", "鲁迅", "老舍", "茅盾", "巴金", "沈从文", "围城"},
            {"外国文学", "世界经典", "托尔斯泰", "陀思妥耶夫斯基", "加缪", "雨果", "巴尔扎克"},
            {"散文", "随笔", "汪曾祺", "史铁生", "朱自清", "梁实秋"},
            {"诗歌", "诗集", "唐诗", "宋词", "李白", "苏轼"},
            {"传记", "人物传记", "自传", "名人传"},
            {"当代文学", "余华", "莫言", "路遥", "陈忠实", "贾平凹"},
            {"古典文学", "古诗词", "文言文", "史记", "资治通鉴", "聊斋"},
            {"戏剧", "剧本", "莎士比亚", "曹禺", "茶馆"}
    };
    // 出版/文学官方 category（番茄搜索中正式出版作品均带这些分类，网文与 UGC 不会带）
    private static final java.util.regex.Pattern LIT_CATEGORY = java.util.regex.Pattern.compile(
            "文学经典|世界名著|人物传记|诗歌散文|外国文学|古典文学|现当代文学|" +
            "传记|文化历史|社会人文|古籍|文学小说");
    // 经典作家：只匹配 author 字段或书名主干，避免「四大名著历险记」这类借经典名头的网文误放行。
    private static final java.util.regex.Pattern LIT_AUTHOR = java.util.regex.Pattern.compile(
            "鲁迅|老舍|茅盾|巴金|沈从文|钱钟书|" +
            "余华|莫言|路遥|陈忠实|贾平凹|汪曾祺|史铁生|朱自清|梁实秋|张爱玲|萧红|" +
            "托尔斯泰|陀思妥耶夫斯基|加缪|雨果|巴尔扎克|屠格涅夫|契诃夫|莎士比亚|" +
            "塞万提斯|海明威|马尔克斯|川端康成|李白|杜甫|苏轼|李清照");
    // 经典书名主干（精确匹配，不做子串包含），与主程序 literature_feed.dart 同源。
    private static final java.util.Set<String> LIT_CLASSIC_TITLES =
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "四大名著", "红楼梦", "西游记", "水浒传", "三国演义",
                    "围城", "茶馆", "雷雨", "复活", "安娜·卡列尼娜", "罪与罚",
                    "基督山伯爵", "白鹿原", "平凡的世界", "我的阿勒泰", "百年孤独",
                    "局外人", "月亮与六便士", "傲慢与偏见", "简·爱",
                    "史记", "资治通鉴", "聊斋", "唐诗", "宋词", "诗经", "楚辞",
                    "儒林外史", "骆驼祥子", "四世同堂",
                    "边城", "呼兰河传", "活着", "许三观卖血记", "丰乳肥臀"));
    // 网文分类/标题特征：命中的条目不进文学频道。
    private static final java.util.regex.Pattern WEB_CAT = java.util.regex.Pattern.compile(
            "玄幻|奇幻|仙侠|武侠|都市|异能|科幻|游戏|竞技|轻小说|二次元|" +
            "历史军事|军事|悬疑|灵异|推理|言情|古言|现言|总裁|豪门|婚恋|" +
            "同人|短篇|的其他|短剧|漫剧|漫画|有声|儿童文学|童话|冒险|" +
            "教辅|励志|经管|衍生|育儿|教育学习|个人成长|哲学宗教|人文社科|纯爱|古代");
    private static final java.util.regex.Pattern WEB_TITLE = java.util.regex.Pattern.compile(
            "系统|玄幻|修仙|斗气|灵气|穿越|重生|仙尊|魔帝|赘婿|战神|总裁|" +
            "甜宠|网游|末日|丧尸|无限流|签到|金手指|无敌|封神|妖王|炼丹|" +
            "宗门|机甲|星际|快穿|宫斗|宅斗|异能|长生|青衣不可敌|历险记|奇遇记|" +
            "开局|穿书|反派|甜妻|娇妻|奶爸|神医|我给|降临|归来");
    // 小说题材词 → 允许的官方 category 子串（逗号分隔）；避免「搜都市出玄幻/出女生」串台。
    private static final String[][] NOVEL_CATEGORY_RULES = {
            {"都市", "都市"},
            {"玄幻", "玄幻,东方仙侠,玄幻仙侠"},
            {"系统", "玄幻,都市,历史脑洞,科幻,脑洞"},
            {"历史", "历史,抗战谍战,文化历史"},
            {"仙侠", "仙侠,东方仙侠,玄幻"},
            {"科幻", "科幻,末世,机甲,星际"},
            {"悬疑", "悬疑,灵异,推理"},
            {"军事", "军事,抗战谍战,历史"},
            {"年代", "年代,都市"},
            {"游戏", "游戏,竞技"},
            {"言情", "豪门总裁,青春甜宠,宫斗宅斗,古言,现言,职场婚恋,民国言情,星光璀璨,古风世情,现实情感,双男主,双女主"},
            {"古言", "宫斗宅斗,古言,古风世情,古代言情"},
            {"现言", "豪门总裁,青春甜宠,现言,职场婚恋,民国言情,星光璀璨"},
            {"总裁", "豪门总裁"},
            {"甜宠", "青春甜宠,豪门总裁,古言脑洞"},
            {"穿越", "古言脑洞,现言脑洞,宫斗宅斗"},
            {"重生", "豪门总裁,古言脑洞,现言脑洞"},
            {"豪门", "豪门总裁"},
            {"宫斗", "宫斗宅斗,古风世情"},
            {"青春", "青春甜宠,星光璀璨,校园"}
    };
    private static final java.util.regex.Pattern NOVEL_CATEGORY_BAN = java.util.regex.Pattern.compile(
            "衍生|同人|短剧|漫剧|漫画|有声|儿童|童话|教辅|育儿|教育学习|个人成长|哲学宗教|人文社科");
    // 男频/女频严格分流：女生只认女生专属分类，且排除「都市脑洞/历史脑洞」等交叉男频分类；
    // 男生排除女生专属分类。官方推荐流本身不分男女，仅靠词表并集会把男频书洗进女生流。
    private static final java.util.regex.Pattern FEMALE_CAT_ALLOW = java.util.regex.Pattern.compile(
            "豪门总裁|青春甜宠|宫斗宅斗|古言|现言|职场婚恋|民国言情|星光璀璨|" +
            "古风世情|现实情感|双男主|双女主|校园|古代言情|婚恋|言情");
    private static final java.util.regex.Pattern MALE_CAT_BAN = java.util.regex.Pattern.compile(
            "都市脑洞|历史脑洞|玄幻|仙侠|武侠|科幻|末世|机甲|星际|游戏|竞技|" +
            "悬疑|灵异|推理|军事|抗战谍战|年代|脑洞|系统");
    private int litCat = 0;                 // 当前文学题材下标
    private TextView[] litCatBtns;
    private TextView litHeadView;           // 「XX 精选」标题，随题材切换
    private android.widget.HorizontalScrollView litCatScroll;
    private final List<FanqieApi.Book> recommendBooks = new ArrayList<FanqieApi.Book>();
    private final java.util.Set<String> recommendIds = new java.util.HashSet<String>();
    private int recommendOffset = 0;
    private String officialSessionId = "";
    private String officialNextOffset = "";
    private int officialLastOffset = -1;
    private int officialPages = 0;
    private boolean recommendLoading = false;
    private boolean recommendExhausted = false;
    private String recommendKeyword = "";
    private String[] recommendKeywords = MALE_REC_WORDS; // 推荐流轮换词表（男生/女生/文学）
    private int loadGen = 0;                // 请求代次：切题材/切频道后丢弃在途旧请求结果
    private android.widget.GridView recommendGrid;
    private BookAdapter recommendAdapter;
    private TextView recommendMore;
    private TextView[] genderBtns;          // 男生/女生切换胶囊（仅小说频道）
    // 文学/推荐首屏结果缓存：同一题材或同一性别切走再回不重复发网络请求。
    private static final java.util.Map<String, List<FanqieApi.Book>> LIT_CACHE =
            new java.util.HashMap<String, List<FanqieApi.Book>>();
    private static final java.util.Map<String, List<FanqieApi.Book>> REC_CACHE =
            new java.util.HashMap<String, List<FanqieApi.Book>>();
    private static final java.util.Map<String, List<FanqieApi.Book>> RANK_CACHE =
            new java.util.HashMap<String, List<FanqieApi.Book>>();
    private int rankGen = 0;

    private LinearLayout root;
    private TextView sourceBtn;
    private final TextView[] channelBtns = new TextView[CHANNELS.length];
    private LinearLayout groupsContainer;
    private ComicChannelView comicView;
    private AudioChannelView audioView;
    private android.app.Dialog pd;
    private final CoverLoader coverLoader;

    private final List<FanqieApi.Group> groups = new ArrayList<FanqieApi.Group>();
    private final List<LegadoSource> legadoSources = new ArrayList<LegadoSource>();

    // 6 寸墨水屏 4 列更美观；列数按屏宽自适应（窄屏 4、宽屏 5）。
    private int columns = 4;
    // 书城榜单内存缓存：同一频道二次进入不再走网络（第2项加载提速）。
    private static final java.util.Map<String, List<FanqieApi.Group>> DISCOVERY_CACHE =
            new java.util.HashMap<String, List<FanqieApi.Group>>();
    private static final java.util.Map<String, Long> CACHE_AT =
            new java.util.HashMap<String, Long>();
    private static final long CACHE_TTL = 10 * 60 * 1000L; // 10 分钟

    BookStoreView(Activity act) {
        super(act);
        this.act = act;
        this.prefs = new Prefs(act);
        this.novelGender = prefs.novelGender();
        this.coverLoader = CoverLoader.get(act);
        // 与漫画/听书频道共用同一套封面网格口径（窄屏 3 列，常规 4 列，平板 5 列）。
        this.columns = InkUI.CoverGrid.columns(act);
        setBackgroundColor(Theme.BG[0]);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false); // 墨水屏隐藏滚动条残影

        root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(16), dp(10), dp(16), dp(20));

        // 顶部第一行：搜索框（点按进入搜索页）+ 分类按钮
        LinearLayout searchRow = new LinearLayout(act);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView searchBox = new TextView(act);
        searchBox.setText("搜索书名 / 作者");
        InkUI.setSp(searchBox, 15);
        searchBox.setTextColor(Theme.TEXT[0]);
        searchBox.setBackgroundDrawable(InkUI.border());
        searchBox.setPadding(dp(10), dp(10), dp(10), dp(10));
        searchBox.setFocusable(false);
        searchBox.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent it = new Intent(act, NetSearchActivity.class);
                act.startActivity(it);
            }
        });
        // 搜索框右侧留出间距，与「分类」按钮明显隔开
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        searchLp.setMargins(0, 0, dp(14), 0);
        searchRow.addView(searchBox, searchLp);
        TextView categoryBtn = new TextView(act);
        categoryBtn.setText("分类");
        InkUI.setSp(categoryBtn, 15);
        categoryBtn.setTextColor(Theme.TEXT[0]);
        categoryBtn.setBackgroundDrawable(InkUI.outlinePill()); // 细描边，避免粗黑块
        categoryBtn.setGravity(Gravity.CENTER);
        categoryBtn.setFocusable(false);
        categoryBtn.setPadding(0, dp(9), 0, dp(9)); // 左右 padding 置 0，配合固定宽度让文字真正居中
        categoryBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { chooseCategory(); }
        });
        searchRow.addView(categoryBtn, new LinearLayout.LayoutParams(dp(64), dp(44)));
        root.addView(searchRow);

        // 第二行：默认书源（可点击弹出切换面板，对齐主程序「切换书源」）
        LinearLayout sourceRow = new LinearLayout(act);
        sourceRow.setOrientation(LinearLayout.HORIZONTAL);
        sourceRow.setGravity(Gravity.CENTER_VERTICAL);
        sourceBtn = new TextView(act);
        sourceBtn.setText("默认书源（点击切换）");
        InkUI.setSp(sourceBtn, 14);
        sourceBtn.setTextColor(Theme.TEXT[0]);
        sourceBtn.setFocusable(false);
        sourceBtn.setPadding(dp(2), dp(8), dp(8), dp(4));
        sourceBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { chooseSource(); }
        });
        sourceRow.addView(sourceBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sourceRow);

        // 第三行：频道按钮 小说 / 漫画 / 听书 / 文学（胶囊样式，选中反色）
        LinearLayout channelRow = new LinearLayout(act);
        channelRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < CHANNELS.length; i++) {
            final int idx = i;
            TextView chip = new TextView(act);
            chip.setText(CHANNELS[i]);
            InkUI.setSp(chip, 13);
            chip.setGravity(Gravity.CENTER);
            chip.setFocusable(false);
            chip.setPadding(dp(4), dp(7), dp(4), dp(7));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { chooseChannel(idx); }
            });
            channelBtns[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            channelRow.addView(chip, lp);
        }
        root.addView(channelRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateChannelStyle();
        root.addView(space(dp(4)));

        groupsContainer = new LinearLayout(act);
        groupsContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(groupsContainer);

        addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        InkUI.applyFont(this);
        load();
    }

    // 从书架/我的页切回首页时 View 会 detach/attach，期间布局回调会误触发下滑加载；
    // 短暂抑制自动分页，保持原停留状态，直到用户自己滑动或主动点击刷新。
    private boolean suppressAutoLoad = false;

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        suppressAutoLoad = true;
        postDelayed(new Runnable() {
            @Override public void run() { suppressAutoLoad = false; }
        }, 260);
    }

    /** 滚到底部自动加载「为你推荐」下一页（无限下滑）。 */
    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        if (suppressAutoLoad) return;
        if (channelIndex == CHANNEL_COMIC && comicView != null) {
            comicView.loadMore();
            return;
        }
        if (channelIndex == CHANNEL_AUDIO && audioView != null) {
            audioView.loadMore();
            return;
        }
        if (recommendGrid == null || recommendLoading || recommendExhausted) return;
        View child = getChildAt(getChildCount() - 1);
        if (child == null) return;
        int bottom = child.getBottom() - getScrollY();
        if (bottom <= getHeight() + dp(60)) loadMoreRecommend();
    }

    /** 再点首页时刷新书城（主动点击才重新拉首屏，清掉推荐/文学缓存）。 */
    void refresh() {
        if (channelIndex == CHANNEL_COMIC) {
            if (comicView != null) comicView.refresh();
            return;
        }
        if (channelIndex == CHANNEL_AUDIO) {
            if (audioView != null) audioView.refresh();
            return;
        }
        LIT_CACHE.clear();
        REC_CACHE.clear();
        RANK_CACHE.clear();
        load();
    }

    private TextView tabButton(String text, View.OnClickListener l) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(Theme.TEXT[0]);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundDrawable(InkUI.border());
        t.setPadding(dp(10), dp(9), dp(10), dp(9));
        t.setFocusable(false);
        t.setOnClickListener(l);
        return t;
    }

    private void chooseSource() {
        // 面板条目带副标题说明（对齐主程序「切换书源」），用纯文本拼一行避免多布局资源。
        final String[] labels = new String[] {
                "✓ 内置默认（番茄）\n    首页 / 搜索 / 分类 / 榜单 / 详情 / 评论",
                "  官方全媒体书源（默认官方）\n    v1.2.3 · 首页 / 搜索 / 正文 / 听书 / 漫画",
                "  短剧题材发现（官方签名）\n    v1.1.0 · 首页 / 分类 / 短剧",
                "＋ 导入社区 Legado JSON 书源\n    支持文件 / 剪贴板 / URL / 二维码图片"
        };
        new InkDialog(act).setTitle("切换书源")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 3) {
                            // 导入社区书源：跳书源管理页
                            act.startActivity(new android.content.Intent(act, LegadoSourceActivity.class));
                            return;
                        }
                        if (which == 1 || which == 2) {
                            // WASM/短剧书源在 4.4 lite版不可用，仍切到开源阅读书源线
                            sourceIndex = 1;
                        } else {
                            sourceIndex = 0;
                        }
                        sourceBtn.setText(sourceIndex == 0
                                ? "默认书源（点击切换）" : "开源阅读书源（点击切换）");
                        load();
                    }
                }).show();
    }

    /** 分类入口：进入小说类型分类页（按题材浏览），不再跳书城搜索。 */
    private void chooseCategory() {
        Intent it = new Intent(act, BookCategoryActivity.class);
        act.startActivity(it);
    }

    /** 频道切换：小说/漫画/听书/出版全部在当前页内切换，不跳转新页面。 */
    private void chooseChannel(int idx) {
        channelIndex = idx;
        updateChannelStyle();
        clearFocus();
        scrollTo(0, 0);
        render();
    }

    /** 频道胶囊选中样式：选中黑底反白，未选中描边。 */
    private void updateChannelStyle() {
        for (int i = 0; i < channelBtns.length; i++) {
            if (channelBtns[i] == null) continue;
            boolean on = (i == channelIndex);
            channelBtns[i].setBackgroundDrawable(InkUI.pill(on));
            channelBtns[i].setTextColor(on ? Theme.BG[0] : Theme.TEXT[0]);
        }
    }

    private View space(int px) {
        View v = new View(act);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px));
        return v;
    }

    private void load() {
        final int gen = ++loadGen; // 切频道/刷新时作废旧请求，防止串台
        // 关键：旧分页请求在途时被作废旧代次后不会重置 recommendLoading，
        // 若不在这里复位，二次进入「为你推荐」会永远卡在「正在加载…」空白页。
        recommendLoading = false;
        if (pd != null && pd.isShowing()) { try { pd.dismiss(); } catch (Exception ignored) {} }
        // 命中缓存直接渲染，秒开；过期也先用旧缓存兜底，后台静默刷新，不再弹「正在加载书城」空白等网络。
        final String ch = novelGender;
        if (sourceIndex == 0) {
            List<FanqieApi.Group> cached = DISCOVERY_CACHE.get(ch);
            if (cached != null && !cached.isEmpty()) {
                groups.clear();
                groups.addAll(cached);
                render();
                Long at = CACHE_AT.get(ch);
                if (at == null || System.currentTimeMillis() - at >= CACHE_TTL)
                    silentRefreshDiscovery(gen, ch);
                return;
            }
        }
        pd = InkProgress.show(act, "", "正在加载书城…", true, false);
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try {
                    if (sourceIndex == 0) {
                        List<FanqieApi.Group> fresh = FanqieApi.discovery(ch);
                        DISCOVERY_CACHE.put(ch, fresh);
                        CACHE_AT.put(ch, System.currentTimeMillis());
                        groups.clear();
                        groups.addAll(fresh);
                    } else {
                        LegadoStore store = new LegadoStore(act);
                        legadoSources.clear();
                        for (LegadoSource s : store.all()) if (s.supportsExplore()) legadoSources.add(s);
                    }
                    return null;
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                if (gen != loadGen) return;
                if (pd != null && pd.isShowing()) pd.dismiss();
                if (r instanceof Throwable) {
                    Toast.makeText(act, "加载失败：" + ((Throwable) r).getMessage(),
                            Toast.LENGTH_LONG).show();
                    return;
                }
                render();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    /** 缓存过期后的后台静默刷新：不弹加载框、不打断当前页面，下次进入即用新数据。 */
    private void silentRefreshDiscovery(final int gen, final String ch) {
        new AsyncTask<Void, Void, List<FanqieApi.Group>>() {
            @Override protected List<FanqieApi.Group> doInBackground(Void... v) {
                try { return FanqieApi.discovery(ch); }
                catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(List<FanqieApi.Group> fresh) {
                if (fresh != null && !fresh.isEmpty()) {
                    DISCOVERY_CACHE.put(ch, fresh);
                    CACHE_AT.put(ch, System.currentTimeMillis());
                }
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void render() {
        // 重建内容前清焦点并归零滚动位置：GridView 默认可聚焦，
        // 若焦点落到新网格上，外层 ScrollView 会自动滚到网格顶部，
        // 造成切换频道/刷新后页面不在顶部（出版页最明显）。
        clearFocus();
        scrollTo(0, 0);
        groupsContainer.removeAllViews();
        if (comicView != null) comicView.onDetach();
        if (audioView != null) audioView.onDetach();
        if (channelIndex == CHANNEL_COMIC || channelIndex == CHANNEL_AUDIO) {
            if (channelIndex == CHANNEL_COMIC) {
                if (comicView == null) comicView = new ComicChannelView(act);
                comicView.onAttach();
                comicView.setExpanded(true);
                groupsContainer.addView(comicView, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                if (audioView == null) audioView = new AudioChannelView(act);
                audioView.onAttach();
                audioView.setExpanded(true);
                groupsContainer.addView(audioView, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            return;
        }
        if (sourceIndex == 0) {
            if (groups.isEmpty()) {
                TextView t = new TextView(act);
                t.setText("暂无推荐，请检查网络");
                t.setTextSize(15);
                t.setTextColor(Theme.TEXT[0]);
                groupsContainer.addView(t);
                return;
            }
            if (channelIndex == CHANNEL_LITERATURE) {
                // 文学频道：文学题材胶囊 + 对应题材书籍流（不是网络小说排行榜）。
                renderLiteratureSection();
            } else if (channelIndex == CHANNEL_NOVEL) {
                // 小说频道：排行榜（4榜当页切换）+ 无限下滑「为你推荐」搜索流。
                // 固定关键词拉搜索流，避免 homepage 分组每格仅 2-3 本的问题。
                renderRankSection();
                renderRecommendSection();
            } else {
                // 其他频道：沿用分组网格
                for (FanqieApi.Group g : groups) addGroup(g.name, g.books);
            }
        } else {
            if (legadoSources.isEmpty()) {
                TextView t = new TextView(act);
                t.setText("没有支持发现页的开源阅读书源，请到「我的→书源管理」导入");
                t.setTextSize(15);
                t.setTextColor(Theme.TEXT[0]);
                groupsContainer.addView(t);
                return;
            }
            for (LegadoSource s : legadoSources) addLegadoGroup(s);
        }
    }

    /** 排行榜区块：标题 + 「更多」入口 + 4 个榜单 tab + 横向 TOP 书（点 tab 当页切换，不跳转）。 */
    private void renderRankSection() {
        LinearLayout headRow = new LinearLayout(act);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.setPadding(0, dp(12), 0, dp(6));
        TextView head = new TextView(act);
        head.setText("排行榜");
        InkUI.setSp(head, 18);
        head.setTextColor(Theme.TEXT[0]);
        head.setTypeface(head.getTypeface(), android.graphics.Typeface.BOLD);
        headRow.addView(head, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView more = new TextView(act);
        more.setText("更多 ›");
        InkUI.setSp(more, 14);
        more.setTextColor(Theme.TEXT[0]);
        more.setPadding(dp(8), dp(4), dp(2), dp(4));
        more.setFocusable(false);
        more.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showRankMore(); }
        });
        headRow.addView(more, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        groupsContainer.addView(headRow);

        rankTabRow = new LinearLayout(act);
        rankTabRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < RANK_TABS.length; i++) {
            final int idx = i;
            TextView tab = new TextView(act);
            tab.setText(RANK_TABS[i]);
            InkUI.setSp(tab, 14);
            tab.setTextColor(Theme.TEXT[0]);
            tab.setGravity(Gravity.CENTER);
            tab.setFocusable(false);
            tab.setPadding(dp(10), dp(6), dp(10), dp(6));
            tab.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    rankTab = idx;
                    updateRankTabStyle();
                    renderRankBooks();
                }
            });
            rankTabBtns[i] = tab;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, dp(14), 0);
            rankTabRow.addView(tab, lp);
        }
        groupsContainer.addView(rankTabRow);
        updateRankTabStyle();

        // 横向 TOP 书容器
        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(act);
        hsv.setHorizontalScrollBarEnabled(false);
        rankBooksRow = new LinearLayout(act);
        rankBooksRow.setOrientation(LinearLayout.HORIZONTAL);
        rankBooksRow.setPadding(0, dp(8), 0, dp(6));
        hsv.addView(rankBooksRow, new android.widget.HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        groupsContainer.addView(hsv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        renderRankBooks();
    }

    private void updateRankTabStyle() {
        for (int i = 0; i < rankTabBtns.length; i++) {
            if (rankTabBtns[i] == null) continue;
            boolean on = (i == rankTab);
            rankTabBtns[i].setBackgroundDrawable(InkUI.pill(on));
            rankTabBtns[i].setTextColor(on ? Theme.BG[0] : Theme.TEXT[0]);
        }
    }

    /** 根据当前榜单 tab 取书并渲染横向 TOP 卡：男生走官方 homepage，女生走女生题材词检索。 */
    private void renderRankBooks() {
        if (rankBooksRow == null) return;
        if ("female".equals(novelGender)) {
            renderFemaleRankBooks();
            return;
        }
        renderRankBookCards(rankBooksFor(rankTab));
    }

    /** 女生排行榜：官方 discovery 无男女生参数，改为 4 个榜单 tab 分别对应 4 个女生题材词。 */
    private void renderFemaleRankBooks() {
        final String kw = FEMALE_REC_WORDS[rankTab % FEMALE_REC_WORDS.length];
        final int gen = ++rankGen;
        List<FanqieApi.Book> cached = RANK_CACHE.get(kw);
        if (cached != null) {
            renderRankBookCards(cached);
            return;
        }
        rankBooksRow.removeAllViews();
        TextView t = new TextView(act);
        t.setText("正在加载…");
        InkUI.setSp(t, 13);
        t.setTextColor(Theme.TEXT[0]);
        rankBooksRow.addView(t);
        new AsyncTask<Void, Void, List<FanqieApi.Book>>() {
            @Override protected List<FanqieApi.Book> doInBackground(Void... v) {
                try { return filterByCategory(FanqieApi.search(kw, 0), kw); }
                catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(List<FanqieApi.Book> got) {
                if (gen != rankGen || rankBooksRow == null) return;
                if (got != null && !got.isEmpty()) RANK_CACHE.put(kw, got);
                renderRankBookCards(got);
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    /** 渲染横向 TOP 卡（TOP1/2/3...）。 */
    private void renderRankBookCards(List<FanqieApi.Book> picked) {
        rankBooksRow.removeAllViews();
        int max = Math.min(12, picked == null ? 0 : picked.size());
        if (max == 0) {
            TextView t = new TextView(act);
            t.setText("暂无榜单数据");
            InkUI.setSp(t, 13);
            t.setTextColor(Theme.TEXT[0]);
            rankBooksRow.addView(t);
            return;
        }
        // 默认一屏显示 4 本（可横向滑动看更多）：屏幕约 571dp，卡片 120dp+间距，
        // 4 本约 552dp 刚好铺满，右侧露出第 5 本一角提示可滑。
        int cardW = dp(120);
        int coverH = dp(164);
        for (int i = 0; i < max; i++) {
            FanqieApi.Book b = picked.get(i);
            LinearLayout card = new LinearLayout(act);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(3), 0, dp(9), 0);
            final FanqieApi.Book fb = b;
            card.setFocusable(false);
            card.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openBook(fb); }
            });
            // TOP 角标 + 封面
            android.widget.FrameLayout coverBox = new android.widget.FrameLayout(act);
            coverBox.setLayoutParams(new LinearLayout.LayoutParams(cardW, coverH));
            ImageView cover = new InkUI.CoverImageView(act);
            cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
            cover.setBackgroundDrawable(null); // 封面自适应，不给非全幅封面加外框
            cover.setLayoutParams(new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            coverBox.addView(cover);
            TextView coverName = new TextView(act);
            coverName.setTextColor(Theme.TEXT[0]);
            coverName.setGravity(Gravity.CENTER);
            coverName.setMaxLines(6);
            coverName.setEllipsize(android.text.TextUtils.TruncateAt.END);
            coverName.setPadding(dp(4), dp(4), dp(4), dp(4));
            coverBox.addView(coverName, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            TextView badge = new TextView(act);
            badge.setText("TOP " + (i + 1));
            InkUI.setSp(badge, 12);
            badge.setTextColor(Theme.BG[0]);
            badge.setBackgroundColor(Theme.TEXT[0]);
            badge.setPadding(dp(4), dp(2), dp(4), dp(2));
            badge.setLayoutParams(new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.LEFT));
            coverBox.addView(badge);
            card.addView(coverBox);
            TextView name = new TextView(act);
            name.setText(b.title);
            InkUI.setSp(name, 12);
            name.setTextColor(Theme.TEXT[0]);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setLayoutParams(new LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT));
            card.addView(name);
            rankBooksRow.addView(card);
            bindCover(cover, coverName, b, b.id);
        }
    }

    /** 从官方 homepage 分组里按榜单语义挑书（去重）。 */
    private List<FanqieApi.Book> rankBooksFor(int tab) {
        return rankBooksOf(groups, tab);
    }

    /** 「更多」：进入一级页面展示当前榜单全部书籍（封面+书名+简介），不再弹窗。 */
    private void showRankMore() {
        if (rankBooksFor(rankTab).isEmpty()) {
            Toast.makeText(act, "暂无榜单数据", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent it = new Intent(act, FanqieRankActivity.class);
        it.putExtra("rankTab", rankTab);
        act.startActivity(it);
    }

    /** 静态取缓存中的榜单书籍，供 FanqieRankActivity 复用（不重复请求网络）。 */
    static List<FanqieApi.Book> cachedRankBooks(int tab) {
        List<FanqieApi.Group> cached = DISCOVERY_CACHE.get("male");
        return rankBooksOf(cached, tab);
    }

    /** 静态取缓存中的发现分组，供分类页复用（不重复请求网络）。 */
    static List<FanqieApi.Group> cachedGroups() {
        return DISCOVERY_CACHE.get("male");
    }

    /** 从指定分组按榜单语义挑书（去重）。 */
    private static List<FanqieApi.Book> rankBooksOf(List<FanqieApi.Group> src, int tab) {
        List<FanqieApi.Book> out = new ArrayList<FanqieApi.Book>();
        if (src == null) return out;
        java.util.Set<String> seen = new java.util.HashSet<String>();
        String[] keys;
        if (tab == 0) keys = new String[]{"正在读", "新书上架", "推荐"};
        else if (tab == 1) keys = new String[]{"完结", "完本", "已肥待宰"};
        else if (tab == 2) keys = new String[]{"热搜", "阅读时长", "男性书友"};
        else keys = new String[]{"有毒", "老书虫", "熬夜"};
        for (String k : keys) {
            for (FanqieApi.Group g : src) {
                if (g.name.contains(k)) {
                    for (FanqieApi.Book b : g.books)
                        if (FanqieApi.isFormalBook(b) && seen.add(b.id)) out.add(b);
                }
            }
        }
        // 不再把全部分组兜底混塞进榜单：那会让 4 个榜单内容雷同且夹杂无关题材。
        return out;
    }

    /** 打开书籍详情（供本页与榜单一级页共用；类型为空时保持默认「小说」）。 */
    static void openBookDetail(Activity act, FanqieApi.Book b) {
        openBookDetail(act, b, null);
    }

    /** 打开书籍详情并按需给书架条目打内容类型（文学频道进来的书归类「文学」）。 */
    static void openBookDetail(Activity act, FanqieApi.Book b, String type) {
        NetSource.BookInfo info = new NetSource.BookInfo();
        info.id = b.id;
        info.title = b.title;
        info.author = b.author;
        info.description = b.intro;
        info.cover = b.cover;
        // 点卡片只打开详情/阅读，不默认加入书架；用户在详情页点「＋书架」或阅读页手动加
        new OnlineLibrary(act).add(info, OnlineLibrary.SOURCE_FANQIE, false);
        if (type != null && type.length() > 0) {
            new ShelfGroups(act).setType(OnlineLibrary.SOURCE_FANQIE + ":" + b.id, type);
        }

        Intent it = new Intent(act, BookDetailActivity.class);
        it.putExtra("sourceKey", OnlineLibrary.SOURCE_FANQIE);
        it.putExtra("url", NetSource.FQ_ORIGIN_PUBLIC + "/page/" + b.id);
        it.putExtra("title", b.title);
        it.putExtra("author", b.author);
        it.putExtra("intro", b.intro);
        it.putExtra("cover", b.cover);
        it.putExtra("onlineId", OnlineLibrary.SOURCE_FANQIE + ":" + b.id);
        it.putExtra("bookId", b.id);
        it.putExtra("score", b.score);
        it.putExtra("readCount", b.readCount);
        it.putExtra("wordNumber", b.wordNumber);
        it.putExtra("newChapter", b.newChapter);
        it.putExtra("category", b.category);
        it.putExtra("creationStatus", b.creationStatus);
        act.startActivity(it);
    }

    /** 文学频道：题材胶囊行（经典名著/现代文学/外国文学…）+ 对应题材书籍流，不用网络小说榜。 */
    private void renderLiteratureSection() {
        TextView head = new TextView(act);
        head.setText("出版分类");
        InkUI.setSp(head, 18);
        head.setTextColor(Theme.TEXT[0]);
        head.setTypeface(head.getTypeface(), android.graphics.Typeface.BOLD);
        head.setPadding(0, dp(14), 0, dp(6));
        groupsContainer.addView(head);

        // 题材胶囊：横向可滑动，点选后按该题材的精准词表重新拉书。
        litCatScroll = new android.widget.HorizontalScrollView(act);
        litCatScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout catRow = new LinearLayout(act);
        catRow.setOrientation(LinearLayout.HORIZONTAL);
        litCatBtns = new TextView[LIT_CATS.length];
        for (int i = 0; i < LIT_CATS.length; i++) {
            final int idx = i;
            TextView c = new TextView(act);
            c.setText(LIT_CATS[i]);
            InkUI.setSp(c, 14);
            c.setGravity(Gravity.CENTER);
            c.setFocusable(false);
            c.setPadding(dp(12), dp(8), dp(12), dp(8));
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (idx == litCat) return;
                    litCat = idx;
                    clearFocus();
                    scrollTo(0, 0);
                    if (litHeadView != null) {
                        litHeadView.setText(LIT_CATS[idx] + " 精选");
                    }
                    updateLitCatStyle();
                    // 代次 +1：在途旧题材请求回来后直接丢弃，避免串台。
                    loadGen++;
                    recommendBooks.clear();
                    recommendIds.clear();
                    recommendOffset = 0;
                    recommendExhausted = false;
                    if (recommendAdapter != null) {
                        recommendAdapter.items.clear();
                        recommendAdapter.notifyDataSetChanged();
                    }
                    if (recommendMore != null) recommendMore.setText("正在加载…");
                    updateRecommendGridHeight();
                    loadLiteratureCategory();
                }
            });
            litCatBtns[i] = c;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, dp(10), 0);
            catRow.addView(c, lp);
        }
        litCatScroll.addView(catRow, new android.widget.HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        groupsContainer.addView(litCatScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateLitCatStyle();

        // 复用书籍流：标题用「XX 精选」，走文学多词精准检索 + 网文过滤。
        renderBookStream(LIT_CATS[litCat] + " 精选", LIT_QUERIES[litCat], true);
    }

    /** 文学题材胶囊选中样式：未选中细描边（与全站统一），选中黑底反白，并把选中项滚入可视区。 */
    private void updateLitCatStyle() {
        if (litCatBtns == null) return;
        for (int i = 0; i < litCatBtns.length; i++) {
            TextView c = litCatBtns[i];
            boolean on = (i == litCat);
            c.setBackgroundDrawable(on ? InkUI.pill(true) : InkUI.outlinePill());
            c.setTextColor(on ? Theme.BG[0] : Theme.TEXT[0]);
        }
        if (litCatScroll != null && litCat >= 0 && litCat < litCatBtns.length) {
            final TextView sel = litCatBtns[litCat];
            litCatScroll.post(new Runnable() {
                @Override public void run() {
                    int left = sel.getLeft() - litCatScroll.getWidth() / 2 + sel.getWidth() / 2;
                    litCatScroll.scrollTo(Math.max(0, left), 0);
                }
            });
        }
    }

    /** 为你推荐区块：男生/女生偏好切换 + 按性别分流的推荐书流（参考主程序 discovery male/female）。 */
    private void renderRecommendSection() {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(10), 0, 0);
        genderBtns = new TextView[2];
        String[] labels = {"男生", "女生"};
        for (int i = 0; i < labels.length; i++) {
            final String g = i == 0 ? "male" : "female";
            TextView b = new TextView(act);
            b.setText(labels[i]);
            InkUI.setSp(b, 13);
            b.setGravity(Gravity.CENTER);
            b.setFocusable(false);
            b.setPadding(dp(14), dp(6), dp(14), dp(6));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (g.equals(novelGender)) return;
                    novelGender = g;
                    prefs.setNovelGender(g);
                    clearFocus();
                    scrollTo(0, 0);
                    load(); // 排行榜与为你推荐一起按新性别刷新
                }
            });
            genderBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, dp(10), 0);
            bar.addView(b, lp);
        }
        updateGenderStyle();
        groupsContainer.addView(bar);

        String[] words = "female".equals(novelGender) ? FEMALE_REC_WORDS : MALE_REC_WORDS;
        renderBookStream("为你推荐", words, false);
    }

    /** 男生/女生胶囊选中样式：选中黑底反白，未选中细描边。 */
    private void updateGenderStyle() {
        if (genderBtns == null) return;
        for (int i = 0; i < genderBtns.length; i++) {
            boolean on = ("male".equals(novelGender) ? i == 0 : i == 1);
            genderBtns[i].setBackgroundDrawable(on ? InkUI.pill(true) : InkUI.outlinePill());
            genderBtns[i].setTextColor(on ? Theme.BG[0] : Theme.TEXT[0]);
        }
    }

    /** 通用书籍流区块：标题 + 关键词搜索 Grid + 下滑无限加载（推荐/小说/文学共用）。 */
    private void renderBookStream(String title, String keyword, boolean literature) {
        renderBookStream(title, new String[]{keyword}, literature);
    }

    private void renderBookStream(String title, String[] keywords, boolean literature) {
        TextView head = new TextView(act);
        head.setText(title);
        InkUI.setSp(head, 18);
        head.setTextColor(Theme.TEXT[0]);
        head.setTypeface(head.getTypeface(), android.graphics.Typeface.BOLD);
        head.setPadding(0, dp(14), 0, dp(6));
        groupsContainer.addView(head);
        litHeadView = literature ? head : null;

        recommendKeywords = keywords;
        recommendKeyword = keywords.length > 0 ? keywords[0] : "";
        recommendBooks.clear();
        recommendIds.clear();
        recommendOffset = 0;
        officialSessionId = "";
        officialNextOffset = "";
        officialLastOffset = -1;
        officialPages = 0;
        recommendExhausted = false;
        recommendLoading = false;
        loadGen++;

        recommendAdapter = new BookAdapter();
        recommendGrid = new android.widget.GridView(act);
        recommendGrid.setNumColumns(gridCols());
        recommendGrid.setVerticalSpacing(gridVSpace());
        recommendGrid.setHorizontalSpacing(gridHSpace());
        recommendGrid.setBackgroundColor(Theme.BG[0]);
        recommendGrid.setCacheColorHint(Color.TRANSPARENT);
        recommendGrid.setScrollingCacheEnabled(false);
        recommendGrid.setSelector(new ColorDrawable(Color.TRANSPARENT));
        recommendGrid.setFocusable(false);
        recommendGrid.setFocusableInTouchMode(false);
        recommendGrid.setAdapter(recommendAdapter);
        recommendGrid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (pos >= 0 && pos < recommendAdapter.items.size())
                    openBook(recommendAdapter.items.get(pos));
            }
        });
        // 翻页统一由外层 ScrollView.onScrollChanged 触发：
        // recommendGrid 高度被撑到全部行，自身永不滚动，若再挂 OnScrollListener，
        // 每次 notifyDataSetChanged 都会误报「已到底」并立刻续拉下一页，
        // 造成无限翻页 + 整个网格反复重绑 + 封面反复加载。
        groupsContainer.addView(recommendGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, recommendGridHeight(0)));

        recommendMore = new TextView(act);
        recommendMore.setText("正在加载…");
        InkUI.setSp(recommendMore, 13);
        recommendMore.setTextColor(Theme.TEXT[0]);
        recommendMore.setGravity(Gravity.CENTER);
        recommendMore.setPadding(0, dp(8), 0, dp(16));
        recommendMore.setFocusable(false);
        recommendMore.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!((TextView) v).getText().toString().contains("重试")) return;
                if (channelIndex == CHANNEL_LITERATURE) loadLiteratureCategory();
                else loadMoreRecommend();
            }
        });
        groupsContainer.addView(recommendMore);
        if (literature) loadLiteratureCategory();
        else loadRecommendFirst();
    }

    /** 书名主干：去掉「中国」前缀与括号/卷次后缀后再与经典书名精确比对。 */
    private static String litTitleStem(String title) {
        String s = title == null ? "" : title;
        if (s.startsWith("中国")) s = s.substring(2);
        int cut = s.length();
        String[] marks = {"（", "(", "【", "[", ":", "：", "·"};
        for (int i = 0; i < marks.length; i++) {
            int p = s.indexOf(marks[i]);
            if (p >= 0 && p < cut) cut = p;
        }
        return s.substring(0, cut).trim();
    }

    /**
     * 出版条目判定：与主程序 literature_feed.dart 同规则。
     * 先剔网文标题/分类/简介，再用精确经典书名主干或经典作家放行；
     * 同时要求官方出版 category，挡住番茄搜索混入的 UGC 短剧与影视解说。
     */
    private static boolean isLiteratureBook(FanqieApi.Book b) {
        if (!FanqieApi.isFormalBook(b)) return false;
        String title = b.title == null ? "" : b.title;
        String author = b.author == null ? "" : b.author;
        String cat = b.category == null ? "" : b.category;
        String intro = b.intro == null ? "" : b.intro;
        if (!LIT_CATEGORY.matcher(cat).find()) return false;
        if (WEB_CAT.matcher(cat).find()) return false;
        if (WEB_TITLE.matcher(title).find()) return false;
        String stem = litTitleStem(title);
        if (LIT_CLASSIC_TITLES.contains(stem)
                || LIT_AUTHOR.matcher(author).find()
                || LIT_AUTHOR.matcher(stem).find()) return true;
        if (WEB_TITLE.matcher(intro).find()) return false;
        return true;
    }

    /** 小说题材词对应的官方 category 规则；返回 null 表示该词不做题材限制。 */
    private static String novelAllowCategories(String keyword) {
        if (keyword == null) return null;
        for (int i = 0; i < NOVEL_CATEGORY_RULES.length; i++) {
            if (keyword.equals(NOVEL_CATEGORY_RULES[i][0])) return NOVEL_CATEGORY_RULES[i][1];
        }
        return null;
    }

    /** 小说题材一致性判定：正式分类 + 不串台 + 不进衍生/同人/短剧。 */
    static boolean matchesNovelCategory(FanqieApi.Book b, String keyword) {
        if (!FanqieApi.isFormalBook(b)) return false;
        String cat = b.category == null ? "" : b.category;
        if (NOVEL_CATEGORY_BAN.matcher(cat).find()) return false;
        boolean femaleWord = false;
        for (int i = 0; i < FEMALE_REC_WORDS.length; i++) {
            if (FEMALE_REC_WORDS[i].equals(keyword)) { femaleWord = true; break; }
        }
        if (femaleWord && !FEMALE_CAT_ALLOW.matcher(cat).find()) return false;
        if (!femaleWord && FEMALE_CAT_ALLOW.matcher(cat).find()) return false;
        String allow = novelAllowCategories(keyword);
        if (allow == null) return true;
        String[] parts = allow.split(",");
        for (int i = 0; i < parts.length; i++) {
            if (cat.contains(parts[i])) return true;
        }
        return false;
    }

    /** 供小说分类页复用：按题材词过滤搜索结果。 */
    static List<FanqieApi.Book> filterByCategory(List<FanqieApi.Book> src, String keyword) {
        List<FanqieApi.Book> out = new ArrayList<FanqieApi.Book>();
        if (src == null) return out;
        for (FanqieApi.Book b : src) {
            if (matchesNovelCategory(b, keyword)) out.add(b);
        }
        return out;
    }

    /**
     * 按词序检索并归并去重，凑满 need 本即返回。
     * JDRead 单核 Dalvik 上多路并发签名会争抢 CPU 导致请求超时，
     * 改为串行逐词检索 + 严格过滤后单词命中率仍高，首屏一页通常即可凑满。
     */
    private static List<FanqieApi.Book> fetchFirstPage(String[] queries,
                                                       int maxWords, int need,
                                                       boolean literature) {
        final int n = Math.min(maxWords, queries == null ? 0 : queries.length);
        if (n <= 0) return new ArrayList<FanqieApi.Book>();
        List<FanqieApi.Book> out = new ArrayList<FanqieApi.Book>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        // 过滤 UGC 与串台后单词命中率会下降，最多补抓第 2 页（offset=10）凑满首屏。
        for (int page = 0; page < 2 && out.size() < need; page++) {
            for (int i = 0; i < n && out.size() < need; i++) {
                final String q = queries[i];
                List<FanqieApi.Book> got = null;
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        got = FanqieApi.search(q, page * 10);
                    } catch (Exception ignored) {}
                    if (got != null && !got.isEmpty()) break;
                }
                if (got == null) continue;
                for (FanqieApi.Book b : got) {
                    if (b == null || b.id == null) continue;
                    if (literature) {
                        if (!isLiteratureBook(b)) continue;
                    } else if (!matchesNovelCategory(b, q)) {
                        continue;
                    }
                    if (seen.add(b.id)) out.add(b);
                }
            }
        }
        return out;
    }

    /** 把首屏结果应用到当前网格（代次校验 + 去重 + 高度同步）。 */
    private void applyFirstPage(List<FanqieApi.Book> got, boolean literature) {
        if (got == null || got.isEmpty()) {
            if (recommendMore != null)
                recommendMore.setText(literature
                        ? "该题材暂无出版作品，可切换题材或点此重试"
                        : "加载失败，点此重试");
            return;
        }
        for (FanqieApi.Book b : got) {
            if (recommendIds.add(b.id)) {
                recommendBooks.add(b);
                recommendAdapter.items.add(b);
            }
        }
        recommendAdapter.notifyDataSetChanged();
        recommendOffset = 30; // 首屏并行检索 3 个词各 2 页，下滑从后续词/下一页继续
        updateRecommendGridHeight();
        if (recommendMore != null) recommendMore.setText("下滑加载更多…");
    }

    /** 文学频道首屏：命中缓存秒开，否则并行检索精准词表 + 网文过滤。 */
    private void loadLiteratureCategory() {
        final int gen = ++loadGen;
        final int cat = litCat;
        final String cacheKey = "lit_" + cat;
        recommendLoading = false;
        List<FanqieApi.Book> cached = LIT_CACHE.get(cacheKey);
        if (cached != null && !cached.isEmpty()) {
            applyFirstPage(cached, true);
            return;
        }
        recommendLoading = true;
        if (recommendMore != null) recommendMore.setText("正在加载…");
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                return fetchFirstPage(LIT_QUERIES[cat], 3, 12, true);
            }
            @Override protected void onPostExecute(Object r) {
                recommendLoading = false; // 先复位，避免旧代次丢弃结果后永久卡在「正在加载」
                if (gen != loadGen || recommendAdapter == null) return;
                @SuppressWarnings("unchecked")
                List<FanqieApi.Book> got = (List<FanqieApi.Book>) r;
                if (got != null && !got.isEmpty()) LIT_CACHE.put(cacheKey, got);
                applyFirstPage(got, true);
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    /** 官方会话流过滤：正式书籍 + 男生/女生严格分流 + 去衍生/短剧污染。 */
    private boolean matchesGender(FanqieApi.Book b) {
        if (!FanqieApi.isFormalBook(b)) return false;
        String cat = b.category == null ? "" : b.category;
        if (NOVEL_CATEGORY_BAN.matcher(cat).find()) return false;
        if ("female".equals(novelGender)) {
            return FEMALE_CAT_ALLOW.matcher(cat).find()
                    && !MALE_CAT_BAN.matcher(cat).find();
        }
        if (FEMALE_CAT_ALLOW.matcher(cat).find()) return false;
        for (int i = 0; i < MALE_REC_WORDS.length; i++) {
            String allow = novelAllowCategories(MALE_REC_WORDS[i]);
            if (allow == null) continue;
            String[] parts = allow.split(",");
            for (int j = 0; j < parts.length; j++) {
                if (cat.contains(parts[j])) return true;
            }
        }
        return false;
    }

    /** 为你推荐首屏：优先番茄官方会话流（与主程序同源），失败回退男生/女生词表检索。 */
    private void loadRecommendFirst() {
        final int gen = ++loadGen;
        final String[] qs = recommendKeywords;
        final String cacheKey = "rec2_" + novelGender;
        recommendLoading = false;
        List<FanqieApi.Book> cached = REC_CACHE.get(cacheKey);
        if (cached != null && !cached.isEmpty()) {
            applyFirstPage(cached, false);
            return;
        }
        recommendLoading = true;
        if (recommendMore != null) recommendMore.setText("正在加载…");
        // 官方会话流不分男女，女生模式直接走女频题材词检索，避免从男频池里硬筛。
        final boolean female = "female".equals(novelGender);
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                if (female) return fetchFirstPage(qs, 4, 12, false);
                try {
                    FanqieCore.Feed feed = FanqieCore.homeTab(2, 0, "", 0);
                    List<FanqieApi.Book> out = new ArrayList<FanqieApi.Book>();
                    java.util.Set<String> seen = new java.util.HashSet<String>();
                    for (int round = 0; round < 3 && out.size() < 16; round++) {
                        for (FanqieApi.Book b : feed.books) {
                            if (matchesGender(b) && seen.add(b.id)) out.add(b);
                        }
                        if (out.size() >= 16 || feed.nextOffset.length() == 0) break;
                        FanqieCore.Feed more = FanqieCore.homeTab(2,
                                Integer.parseInt(feed.nextOffset), feed.sessionId, 0);
                        feed = more;
                    }
                    if (!out.isEmpty()) return new OfficialFirst(out, feed.sessionId, feed.nextOffset);
                } catch (Exception ignored) {}
                return fetchFirstPage(qs, 4, 12, false);
            }
            @Override protected void onPostExecute(Object r) {
                recommendLoading = false;
                if (gen != loadGen || recommendAdapter == null) return;
                if (r instanceof OfficialFirst) {
                    OfficialFirst of = (OfficialFirst) r;
                    officialSessionId = of.sessionId;
                    officialNextOffset = of.nextOffset;
                    officialLastOffset = 0;
                    officialPages = 1;
                    recommendOffset = 0;
                    REC_CACHE.put(cacheKey, of.books);
                    applyFirstPage(of.books, false);
                    return;
                }
                officialNextOffset = "";
                @SuppressWarnings("unchecked")
                List<FanqieApi.Book> got = (List<FanqieApi.Book>) r;
                if (got != null && !got.isEmpty()) REC_CACHE.put(cacheKey, got);
                applyFirstPage(got, false);
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    /** 官方会话流无限下滑；耗尽后无缝切到题材词轮换，不提前显示「没有更多了」。 */
    private void loadMoreOfficial(final int gen) {
        final int off;
        try { off = Integer.parseInt(officialNextOffset); }
        catch (Exception e) { officialNextOffset = ""; loadMoreRecommend(); return; }
        if (off == officialLastOffset || officialPages >= 80) {
            officialNextOffset = "";
            loadMoreRecommend();
            return;
        }
        final String sid = officialSessionId;
        recommendLoading = true;
        if (recommendMore != null) recommendMore.setText("正在加载…");
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try { return FanqieCore.homeTab(2, off, sid, 0); }
                catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                recommendLoading = false;
                if (gen != loadGen || recommendAdapter == null) return;
                if (r instanceof Throwable) {
                    officialNextOffset = "";
                    loadMoreRecommend();
                    return;
                }
                FanqieCore.Feed feed = (FanqieCore.Feed) r;
                officialSessionId = feed.sessionId.length() > 0 ? feed.sessionId : sid;
                officialNextOffset = feed.nextOffset;
                officialLastOffset = off;
                officialPages++;
                int added = 0;
                for (FanqieApi.Book b : feed.books) {
                    if (!matchesGender(b)) continue;
                    if (recommendIds.add(b.id)) {
                        recommendBooks.add(b);
                        recommendAdapter.items.add(b);
                        added++;
                    }
                }
                recommendAdapter.notifyDataSetChanged();
                updateRecommendGridHeight();
                if (recommendMore != null) recommendMore.setText("下滑加载更多…");
                if (officialNextOffset.length() == 0 || feed.books.isEmpty()) {
                    officialNextOffset = "";
                }
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    /** 加载下一页推荐（官方会话流优先；文学/小说兜底搜索分页）。 */
    private void loadMoreRecommend() {
        if (recommendLoading || recommendExhausted) return;
        if (channelIndex == CHANNEL_NOVEL && officialNextOffset.length() > 0) {
            loadMoreOfficial(loadGen);
            return;
        }
        final int gen = loadGen;
        final boolean lit = (channelIndex == CHANNEL_LITERATURE);
        recommendLoading = true;
        if (recommendMore != null) recommendMore.setText("正在加载…");
        // 文学流轮换题材精准词，小说流轮换男生/女生词表；重复项由 recommendIds 去重。
        final String[] qs = lit ? LIT_QUERIES[litCat] : recommendKeywords;
        final int step = Math.max(0, recommendOffset / 10);
        final String kw = qs.length > 0 ? qs[step % qs.length] : recommendKeyword;
        final int off = (step / Math.max(1, qs.length)) * 10;
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try {
                    return FanqieApi.search(kw, off);
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                recommendLoading = false; // 先复位，防止 gen 变化时锁死后续分页
                if (gen != loadGen || recommendAdapter == null) return;
                if (r instanceof Throwable) {
                    if (recommendMore != null) recommendMore.setText("加载失败，点此重试");
                    return;
                }
                @SuppressWarnings("unchecked")
                List<FanqieApi.Book> got = (List<FanqieApi.Book>) r;
                if (got == null || got.isEmpty()) {
                    recommendExhausted = true;
                    if (recommendMore != null) recommendMore.setText("没有更多了");
                    return;
                }
                int added = 0;
                for (FanqieApi.Book b : got) {
                    if (b == null || b.id == null) continue;
                    if (lit) {
                        if (!isLiteratureBook(b)) continue;
                    } else if (!matchesNovelCategory(b, kw)) {
                        continue;
                    }
                    if (recommendIds.add(b.id)) {
                        recommendBooks.add(b);
                        recommendAdapter.items.add(b);
                        added++;
                    }
                }
                recommendAdapter.notifyDataSetChanged();
                recommendOffset += 10;
                updateRecommendGridHeight();
                // 文学流整页都是网文时继续翻下一页，避免用户误以为没书。
                if (lit && added == 0 && recommendOffset <= 300) {
                    loadMoreRecommend();
                    return;
                }
                if (recommendMore != null) recommendMore.setText("下滑加载更多…");
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private static final class OfficialFirst {
        final List<FanqieApi.Book> books;
        final String sessionId, nextOffset;
        OfficialFirst(List<FanqieApi.Book> b, String sid, String off) {
            books = b; sessionId = sid; nextOffset = off;
        }
    }

    private void updateRecommendGridHeight() {
        if (recommendGrid == null || recommendGrid.getLayoutParams() == null) return;
        android.widget.LinearLayout.LayoutParams lp =
                (android.widget.LinearLayout.LayoutParams) recommendGrid.getLayoutParams();
        lp.height = recommendGridHeight(recommendAdapter.items.size());
        recommendGrid.setLayoutParams(lp);
    }

    /** 小说 / 出版 / 漫画 / 听书统一网格口径（列数、间距、封面比例一致）。 */
    private int gridCols() { return InkUI.CoverGrid.columns(act); }
    private int gridHSpace() { return InkUI.CoverGrid.hSpace(act); }
    private int gridVSpace() { return InkUI.CoverGrid.vSpace(act); }
    private int gridColWidth() { return InkUI.CoverGrid.colWidth(act); }
    private int gridCellHeight() { return InkUI.CoverGrid.cellHeight(act); }

    private int recommendGridHeight(int count) {
        int c = gridCols();
        int rows = (count + c - 1) / c;
        return gridCellHeight() * Math.max(1, rows)
                + gridVSpace() * Math.max(0, rows - 1);
    }

    private void addGroup(String name, final List<FanqieApi.Book> books) {
        TextView head = new TextView(act);
        head.setText(name);
        head.setTextSize(16);
        head.setTextColor(Theme.TEXT[0]);
        head.setPadding(0, dp(12), 0, dp(6));
        groupsContainer.addView(head);

        GridView grid = new GridView(act);
        grid.setNumColumns(gridCols());
        grid.setVerticalSpacing(gridVSpace());
        grid.setHorizontalSpacing(gridHSpace());
        grid.setBackgroundColor(Theme.BG[0]);
        grid.setCacheColorHint(Color.TRANSPARENT);
        grid.setScrollingCacheEnabled(false);
        grid.setSelector(new ColorDrawable(Color.TRANSPARENT));
        grid.setFocusable(false);
        grid.setFocusableInTouchMode(false);
        final BookAdapter adapter = new BookAdapter();
        for (FanqieApi.Book b : books) adapter.items.add(b);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                openBook(adapter.items.get(pos));
            }
        });
        groupsContainer.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, gridHeight(books.size())));
    }

    private void addLegadoGroup(final LegadoSource src) {
        TextView head = new TextView(act);
        head.setText(src.name + "（下方关键词搜索）");
        head.setTextSize(16);
        head.setTextColor(Theme.TEXT[0]);
        head.setPadding(0, dp(12), 0, dp(6));
        groupsContainer.addView(head);

        String[] kws = {"小说", "玄幻", "都市", "历史", "悬疑", "言情"};
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < kws.length; i++) {
            final String kw = kws[i];
            TextView chip = tabButton(kw, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Intent it = new Intent(act, NetSearchActivity.class);
                    it.putExtra("query", kw);
                    it.putExtra("sourceKey", src.key());
                    act.startActivity(it);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(0, dp(3), dp(6), dp(3));
            row.addView(chip, lp);
        }
        groupsContainer.addView(row);
    }

    private void openBook(final FanqieApi.Book b) {
        // 文学频道进来的书自动打「文学」类型，书架按类型筛选即可看到。
        openBookDetail(act, b, channelIndex == CHANNEL_LITERATURE ? ShelfGroups.TYPE_LITERATURE : null);
    }

    private int gridHeight(int count) {
        int c = gridCols();
        int rows = (count + c - 1) / c;
        return gridCellHeight() * Math.max(1, rows)
                + gridVSpace() * Math.max(0, rows - 1);
    }

    private final class BookAdapter extends BaseAdapter {
        final List<FanqieApi.Book> items = new ArrayList<FanqieApi.Book>();
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View convertView, ViewGroup parent) {
            View v = convertView;
            ViewHolder h;
            if (v == null) {
                v = new LinearLayout(act);
                ((LinearLayout) v).setOrientation(LinearLayout.VERTICAL);
                h = new ViewHolder();
                android.widget.FrameLayout coverBox = new android.widget.FrameLayout(act);
                // 不做固定外描边：部分封面不是 5:7 全幅，外框会框出难看的空白；
                // 改为 FIT_CENTER 完整显示封面本身，自适应任意封面比例。
                coverBox.setBackgroundDrawable(null);
                h.cover = new InkUI.CoverImageView(act);
                h.cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
                coverBox.addView(h.cover, new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                h.coverName = new TextView(act);
                h.coverName.setTextColor(Theme.TEXT[0]);
                h.coverName.setGravity(Gravity.CENTER);
                h.coverName.setMaxLines(6);
                h.coverName.setEllipsize(android.text.TextUtils.TruncateAt.END);
                h.coverName.setPadding(dp(4), dp(4), dp(4), dp(4));
                coverBox.addView(h.coverName, new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                h.coverBox = coverBox;
                h.title = new TextView(act);
                InkUI.setSp(h.title, columns >= 5 ? 12 : 13);
                h.title.setTextColor(Theme.TEXT[0]);
                h.title.setMaxLines(2);
                h.title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                h.author = new TextView(act);
                InkUI.setSp(h.author, columns >= 5 ? 10 : 11);
                h.author.setTextColor(Theme.TEXT[0]);
                h.author.setMaxLines(1);
                h.author.setEllipsize(android.text.TextUtils.TruncateAt.END);
                ((LinearLayout) v).addView(coverBox);
                ((LinearLayout) v).addView(h.title);
                ((LinearLayout) v).addView(h.author);
                v.setTag(h);
            } else h = (ViewHolder) v.getTag();

            int coverH = InkUI.CoverGrid.coverHeight(act);
            h.coverBox.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, coverH));

            FanqieApi.Book b = items.get(p);
            h.title.setText(b.title);
            h.author.setText(b.author);
            bindCover(h.cover, h.coverName, b, b.id);
            return v;
        }
    }

    private static final class ViewHolder {
        android.widget.FrameLayout coverBox;
        ImageView cover;
        TextView coverName; // 源无封面/下载失败时的默认封面：显示完整书名
        TextView title;
        TextView author;
    }

    /** 统一封面绑定：无封面/加载失败显示书名占位，与漫画/听书频道共用同一口径。 */
    private void bindCover(final ImageView cover, final TextView fallback,
                           FanqieApi.Book b, final String key) {
        InkUI.CoverGrid.bind(coverLoader, cover, fallback, key, b.cover, b.title);
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
