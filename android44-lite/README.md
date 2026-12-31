# 梨子阅读（精简版 · 原生）

面向 JDRead（Onyx / i.MX 6SoloLite，Android 4.4.2 / API 19）墨水屏阅读器的**原生**小说阅读器。

> 术语：正常版 Flutter 程序称「主程序」；本目录的 4.4 原生程序称「精简版」。
> 两者版本号独立：精简版从 0 起（当前 v0.26.0 / versionCode 26）。

## 为什么需要它

主程序基于 Flutter 3.x，Skia/Impeller 硬性要求 OpenGL ES 2.0；JDRead 的 GPU 只有
PixelFlinger 1.4（仅 GLES 1.x），主程序即便装上也黑屏。本精简版用纯原生 View + Canvas 2D
绘制，Manifest 关闭硬件加速（`hardwareAccelerated=false`），完全绕开 GLES2。

## 与主程序的数据互通（完整 CRDT 兼容）

精简版直接读写主程序的 WebDAV 多端同步目录，协议逐字节一致：

- `Crdt.java` 复刻 `sync_document.dart`：确定性 JSON（键排序）、sha256 校验、
  vector/records、多值寄存器合并（并发删除优先、按业务时间 wall 裁决）、
  `{32位设备码}.a/b.json` 双槽。**JVM 单测用主程序 Dart 生成的真实 slot 作 golden
  vector，解码与再编码均字节一致**。
- 启动联网时自动同步一次，也可在「设置 → 立即同步备份」手动触发：
  1. PROPFIND 列出所有设备快照，逐个 GET + sha256 校验 + 解码；
  2. merge 成一台设备文档，抽取书架（`s|book|*`）与进度（`h|book|*`）合并到书架；
  3. 把本机有进度的书写成 change（wall=业务时间），PUT 自己的 slot。
- **阅读统计同构双向（v0.17.0 起默认）**：统计按「书×天」记录，CRDT key `rt|bookId =
  {days:{天:秒}, kind}`，与主程序 `ReadingStatsBackup` 同模型；bookId 命名空间对齐
  （番茄书纯数字）。写回值是「远端全量 + 本地」逐天 max 的完整 days，主程序再按
  per-(book,day) max 合并后结果不变（幂等、不丢数据、不污染已有记录）。「设置 → WebDAV」
  可勾选「仅单向导入」切回只读模式。
- 同时读取主程序可能放入的 `pearead-lite-shelf-v1.json` 作为书名/文件名匹配补充。
- WebDAV 目录里会多出 `梨子阅读-设备与备份时间.txt`（人类可读清单，仅展示，不参与合并）。
- 配置：设置页填写地址 / 账号 / 密码 / 是否跳过 HTTPS 证书校验，与主程序同一目录。

## 功能

- 书架：扫描本机 TXT（`/sdcard/Books`、`Download`、`novel`、根目录）+ 导入条目
- 阅读：自绘分页、中文排版、段首缩进、页码；音量键 / 左右点按翻页
- 设置：字号 +/-、日夜间、正文字体、WebDAV 同步
- 在线搜书：直连番茄（榜单/目录/正文/字体还原）与开源阅读 Legado 3.0 书源（Rhino JS +
  jsoup，支持 CSS/XPath/JSONPath/正则/JS 规则），搜索→抓目录正文→章节缓存→导出 TXT。
- 多免费源补全：内置 7 个通用书源（开箱即用），番茄锁定章按书名匹配多个免费源逐个兜底补全文，
  补到的章节在页脚标注来源；书源管理页可一键导入社区订阅（XIU2/YCK/Yiove）更新源。
  映射缓存落盘 `/sdcard/Books/.pearead_lite/fallback/`。独家书匹配不到时仍显示试读提示。
- **书城首页（v0.12.0）**：顶部分类切换（番茄App / 开源阅读书源）+ 频道切换（男频/女频），
  番茄 App 走签名接口拉多榜单分组 + 3 列真实封面网格（书名/作者），点书加入书架并在线阅读。
  排版按钮样式参照主程序，保持墨水屏纯黑白。
- **番茄 App 签名引擎（v0.12.0）**：`FanqieSign.java` 纯 Java 复刻 SM3 + protobuf + Simon +
  x-argus/x-ladon/xGorgon + DH 密钥交换，正文走 App DH 通道，付费锁章也返回全文（实测
  `pay_status.status=2` 的章节解密出 2900+ 字全文），失败回落 Web 试读接口。移植自 FQWeb
  （其实现源自主程序 Rust core）。无需 Root、无需第二台设备。
- **三页签同页切换（v0.13.0）**：底部首页(书城)/书架/我的三个带图标按钮，点击同页切换不跳二级；
  再点首页刷新。默认页可在「我的→默认打开页面」设为首页或书架。导入/同步/书源/缓存/统计入口
  移到"我的"页。
- **书架布局切换（v0.13.0）**：右上角"布局"支持宫格 2/3/4/5 列与列表视图。
- **无物理返回键适配（v0.13.0）**：各页面左上角"‹ 返回"，阅读页另有右上角"菜单"键。
- **番茄进度双向同步（v0.13.0）**：番茄书进度经 WebDAV 与主程序互通（CRDT key `s|book|<纯数字bookId>`），
  精简版 `fanqie:<数字>` 内部 id 在同步层做映射；JVM 单测 `TestFanqieSync` 验证。
- **墨水屏 UI 美化（v0.14.0）**：底部三按钮改主程序 ClassicShellDock 胶囊样式（大圆角、
  选中黑底反白）；书城 4-5 列等比封面 + 10 分钟内存缓存提速；全局去掉系统标题栏；
  阅读页顶部无框"‹ 返回 / ☰ 菜单"，不遮挡页眉。
- **我的页重构（v0.14.0）**：顶部今日阅读（今日/本周/累计/连续）+ 功能入口行（带自绘小图标）
  + 12 周阅读热力图 + 读得最多 Top5 + 关于，右上角设置齿轮进入所有设置。
- **字体全局应用（v0.14.0）**：阅读设置里选字体后，所有页面 TextView 统一套用（`InkUI`）。
- **键盘交互（v0.14.0）**：搜索框获焦时隐藏底部导航，键盘不再顶起底栏。
- **阅读统计 G-Counter 单向导入（v0.15.0）**：WebDAV 内置坚果云配置，打开即可同步；
  默认「仅单向导入」只读主程序各设备的 `rt|` 统计，按「设备×天」取 max 再求和叠加到本机，
  重复同步幂等，绝不写回主程序、不影响其阅读记录。本机阅读时长作为独立分量累加。
- **阅读页字体修复（v0.15.0）**：去掉两端对齐的 `setTextScaleX` 字形拉伸（曾导致部分行
  压扁/粗细不一），改为逐字均匀字距；正文与页眉页脚统一字体。
- **阅读页顶栏（v0.15.0）**：章节名置左、书名置右，返回/菜单改自绘大图标。
- **首页改造（v0.15.0）**：顶部搜索框 + 分类按钮、书源下拉切换、频道行（推荐/小说/
  漫画/听书/短篇）；书架工具栏布局/排序/多选改胶囊按钮。
- **设置改一级页面（v0.15.0）**：右上角齿轮与「全部设置」进入独立设置页，不再弹窗罗列。
- **修复（v0.15.0）**：阅读页返回后底部导航不再消失。
- **我的页改造（v0.16.0）**：功能按钮横排、热力图横向 7×12、读得最多加小封面缩略图、关于显示版本号+简介并可点进详情。
- **首页排行榜（v0.16.0）**：排行榜含推荐榜/完本榜/巅峰榜/口碑榜，点 tab 当页切换无跳转（数据源于番茄官方首页榜单 cell，TOP 封面横排）；为你推荐按最近读过的书做关键词走官方搜索接口分页，无限下滑。
- **书架分类（v0.16.0）**：分类胶囊行（全部·N/已看完·N/未分类·N/具名分组）+ 书籍分类弹窗（全部/未分类/已看完/按作者/新建分类/管理分组），长按书可归类（参考主程序 ShelfGroupStore）。
- **底部按钮（v0.16.0）**：未选中态去掉框线。
- **修复（v0.16.0）**：自绘图标（NavIcons）补 `getIntrinsicWidth/Height`，解决阅读页返回/菜单图标在 WRAP_CONTENT 下不显示。
- **统计模型对齐主程序 + 受控双向同步（v0.17.0）**：阅读时长从「全局按天」重构为与主程序同构的「书×天」模型（本地 `lrt_<bookId>@<day>`、远端 `rrt_`，CRDT key `rt|bookId = {days:{天:秒}, kind}`）；bookId 命名空间对齐主程序（番茄书用纯数字）；写回的是「远端全量 + 本地」逐天 max 的完整值（主程序再按 per-(book,day) max 合并幂等、不丢数据、不污染）。同步默认双向，可在 WebDAV 设置切回单向导入。已用 6 个真实坚果云 slot 验证解析/不丢数据/幂等全通过。
- **阅读页顶栏（v0.17.0）**：返回/章节名/书名字号放大、返回键 44dp 触控区、顶栏下移留白（凹屏友好）。
- **首页（v0.17.0）**：分类按钮改细描边胶囊（去掉粗黑块）；「默认书源」可点击弹出切换面板（内置默认番茄/官方全媒体/短剧发现/导入 Legado JSON）。
- **书籍详情页（v0.18.0 更新）**：整体按主程序重排——顶部标题栏、信息卡（封面+书名+三栏指标：评分/在读/完结状态+标签胶囊）、简介卡（展开全部）、目录卡（真实前3章+全部目录可点章节）、底部固定栏（下载真缓存/开始阅读，不再放不支持的听书入口）。`creation_status` 兼容字符串/数字，完本榜显示「已完结」，在读书显示「连载中」。
- **底部导航（v0.17.0）**：外围大胶囊恢复细黑框，三个按钮自身无框线（选中黑底反白）。
- **书架页（v0.17.0）**：顶部「书架/浏览历史/已缓」标签 + 搜索图标 + 三点菜单（导入图书/离线缓存/宫格·双列·列表切换/排序筛选/分类分组/清除筛选/编辑书架/清空历史）；「全部书籍▾ + 今日已读」统计行；分类弹窗对齐主程序。
- **我的页（v0.18.0 更新）**：今日阅读压缩为紧凑无框（大字+本周/累计/连续一行）；功能区横排胶囊（离线缓存/备份导入/全部设置）；热力图按屏宽自适应列数（8~20 周）+ 月份标签 + 图例，点热力图看最近 14 天明细；「读得最多」只显示 3 本、每本可点开阅读，「全部 ›」可看完整列表并点条目打开。
- **设置页（v0.17.0）**：按主程序重排为分组卡片（图标框+标题+副标题+箭头）+ 搜索设置项 + 居中「应用设置」标题。
- 进度按文件记忆；导入进度只在无本地进度时按章节标题（失败回退比例）定位一次。
- 不含短剧。

## v0.18.0 变更（精简版）

- **番茄书源与同步核对**：主程序与精简版使用同一番茄官方接口与纯数字 bookId；进度写 `h|book|id`（episode 为章节 index），阅读统计写 `rt|bookId = {days:{天:秒}, kind}`（逐天 max、双向同构写回）。在线阅读与先缓存后联网都走同一条 CRDT/WebDAV 链路；用 6 个真实坚果云 slot 验证写回不污染、幂等（StatsModelVerify PASS）。
- **详情页**：去掉写死的假榜单胶囊和假章节预览，目录改为官方真实章节（前 3 章 + 全部目录可点跳章）；第三栏改为真实「已完结/连载中/停更」状态（兼容上游 `creation_status` 字符串与数字），字数移到副标题行；「开始阅读」黑底白字修复；「下载」改为真缓存前 30 章，不再导出 TXT。
- **不可点控件清理**：删掉无功能的「听书」入口；详情页分类胶囊可点进搜索；设置页搜索框改真实过滤（含无结果提示）；书架「已缓存」标签进入离线缓存页；离线缓存页分类改为全部/番茄/开源书源且条目可点开阅读；备份导入页「多端同步」直达 WebDAV 设置；我的页热力图与读得最多书行均可点。
- **书架**：多选改圆圈对号 + 底部「置顶/编辑信息/移至分类/移出书架」；分类按钮去重并加宽；本地书可从书架移除（不删 TXT）。
- **其它**：关于页精简；设置图标改齿轮；书城列数按 dp 宽度自适应（窄屏 3/常规 4/平板 5）；RSS 订阅改为「全部设置」，避免为不用的子系统增加资源占用。
- **版本/发布**：Manifest versionCode=18 / versionName=0.18.0；产物 `releases/梨子阅读-v0.18.0-android4.4-lite.apk`，SHA256 `957b7c825e87865335d1d80e079a5020034e5a1a96914022bad570062eaf1b24`。JDRead 真机逐页验证通过。

## v0.19.0 变更（精简版）

- **WebDAV 同步修复（关键）**：Android 4.4 的 `HttpURLConnection` 底层是 OkHttp，`PROPFIND`/`MKCOL` 落在方法白名单外，反射改 `java.net.HttpURLConnection.method` 改不到 OkHttp 实现类的字段 → 实际发出 GET、坚果云回 **HTTP 501**。改为用 `Socket`/`SSLSocket` 手写 HTTP/1.1（复用 `Tls.modernSslFactory()` 强制 TLSv1.2），方法字符串原样送出，零额外依赖。真机验证：PROPFIND 返回 207、统计同构导入成功、本机 slot 与可读索引文件均写回坚果云，端到端双向同步跑通。中文索引文件名改 UTF-8 percent 编码，消除 HTTP 400。
- **WebDAV 独立页**：改为独立 `WebDavActivity`，解决进入同步页后仍显示设置主页其他项的串页/墨水屏残影问题。
- **书籍详情页**：三栏指标（评分/在读/字数）文字居中、竖线位置对齐；第三栏上方字数、下方「完结/连载中/停更」状态；整页黑色框线改圆角矩形（含开始阅读按钮）；底部听书/下载加自绘耳机与下载箭头图标。
- **书架页**：顶栏「书架/浏览历史/已缓存」全部可点且本页切换内容；「已缓」改名「已缓存」；搜索框上移缩小；宫格按钮移到「今日已读」右侧；右上三横杠改竖向三点（功能不变）；在线书封面角标由「在线书」改为真实章节进度。
- **书架多选**：选中时保留封面下文字信息；底部操作栏加背景 + 置顶/编辑/分类/删除真实图标；修复滑动时封面错乱。
- **关于页**：修复点击「关于梨子阅读」闪退（API19 无六参数 `drawRoundRect`），入口精简为一行「关于」。
- **设置页**：功能项改用自绘图形图标（云同步/主页/Aa/柱状图/书/放大镜）对齐主程序 Lucide 风格；删除「番茄试读章用书源补全全文」；「清除字体缓存并应用全局字体」移到排版页；字体列表过滤不存在的 CJK 字体文件。
- **版本/发布**：Manifest versionCode=19 / versionName=0.19.0；产物 `releases/梨子阅读-v0.19.0-android4.4-lite.apk`，SHA256 `354d37b04022abd22ca58411ad7316ad64629a4e569504edc89be2f2a3984e14`。JDRead 真机逐项验证通过。

## v0.20.0 变更（精简版）

- **快照不可读根治（关键）**：`Crdt.dartDouble()` 原用 Java `Double.toString()`，对 `progress` 这类极小浮点输出科学计数法 `2.27e-4`；主程序 Dart `jsonEncode` 用定点 `0.000227...`，两边 body 字节不同 → sha256 校验失败 → 主程序报「有设备的两个快照均不可读，已保留本地数据」。改用 `BigDecimal(Double.toString(d)).toPlainString()` 输出定点小数，与主程序字节完全一致。真机验证：新 slot 指数浮点=0、sha256 按主程序重序列化规则匹配，主程序可正常读取。
- **重复书籍根治**：`SyncService` 原先把纯数字 bookId 的番茄书直接入 LiteShelf，又以 `fanqie:` 前缀再入一次 → 同一本两条（400+ 本）。改为番茄书只走 `fanqie:` 前缀一次；`LiteShelf.cleanupTestResidue()` 增加一次性清理旧版纯数字残留。真机验证书架从 409 本降到 205 本（204 在线书 + 本地书）。
- **同步提速**：`WebDav` 改为 keep-alive 连接复用（一次同步多次 GET/PUT 复用同一 TCP/TLS 连接，不再每次重新握手）；`SyncService` 缓存 slot 文本供统计导入复用，不再二次 GET；去掉多余的 MKCOL 往返。真机同步耗时从约 100 秒降到约 78 秒。
- **试读章重试**：`OnlineLibrary.getContent()` 对标记试读的缓存不再直接返回，改用签名引擎重试全文，成功后覆盖缓存并清除试读标记（番茄风控导致部分章节仍只能试读，为外部限制）。
- **首页**：搜索框与「分类」按钮间距拉开；排行榜标题行加「更多 ›」入口，弹出当前榜单全部书籍（点条目进详情），榜单取书上限放宽。
- **我的页**：「关于」去重为一行大字入口；关于页左上角加返回图标可返回。
- **阅读页**：顶部栏（返回/章节名/书名/菜单）上移贴顶，正文 paddingTop 同步减小，消除顶部大片留白。
- **书架**：右上三点改横向三个实心圆点。
- **阅读计时对齐主程序**：改为翻页驱动计时——每次真实翻页结算距上次翻页间隔、超过 60 秒只计 60 秒，挂机不翻页不累加（主程序 `_settleReadTime` 规则）。
- **读得最多**：无封面的书只显示一个「书」字占位，修复「书字占位 + 空白描边封面」两个缩略图并存。
- **离线缓存规则**：`cachedCount` 只统计主动缓存（`.pin` 标记）的章节，在线阅读临时落盘不算缓存。
- **封面加载**：内存缓存 24→96 张，加磁盘命中同步回填与 in-flight 去重，修复首页停留时封面反复重新加载。
- **版本/发布**：Manifest versionCode=20 / versionName=0.20.0；产物 `releases/梨子阅读-v0.20.0-android4.4-lite.apk`，SHA256 `bab05e9bfd7630c0a768be691c9078fc02630de8f68b89564f6f26d4abb80965`。JDRead 真机验证通过。

## v0.21.0 变更（精简版）

- **试读只有 1 页根治（关键 bug）**：`LiteJson.number()` 用三元 `decimal ? Double.valueOf(n) : Long.valueOf(n)`，Java 会把两个分支统一提升为 `double` 再装箱，导致**所有 JSON 整数都变成 `x.0`**——`code:0` 解析成 `0.0`。`FanqieApi.content()` 里 `"0".equals(S(code))` 恒为 false → 抛「接口 code=0.0」→ 签名通道被跳过、回落 Web 试读（只有 200 字）。修复：number() 改用 if/else 让整数返回 Long；`S()` 对 Double 整数值定点化；code 判断兼容 0/0.0。JVM 实测目标书付费章（pay=2）恢复全文 2193 字，真机打开第 493 章缓存从 431 字节试读→6243 字节全文、试读标记消失。
- **签名通道偶发乱码加重试**：番茄服务端偶发返回损坏的 DH 密文（同一章首次乱码、重试即正常，实测复现），`FanqieApi.content()` 加最多 5 次重试 + `looksGarbled()` 乱码检测（U+FFFD/控制字符占比 >10%），每次重新生成 DH 密钥对和时间戳。JVM 连续 10 次测试全部返回正常全文。
- **同步导入 200+ 本根治**：CRDT 里 `s|book|`=62（真实书架）、`h|book|`=186（阅读历史，其中 124 本从未加书架）。`booksFromVisible()` 把两者混在一起，3b 步对每条历史都 `syncShelf()` → 62 本书架被灌成 186 本。修复：`shelfBookIds()` 只取 s|book|，3b 只同步书架里真实存在的书；`historyOnlyIds()` + 一次性清理移除旧版误导入的历史书（LiteShelf/OnlineLibrary 双清，只删「仅在 h|book|、从未在 s|book|」的 id）。真机书架 205→83 本（122 条历史被清理），目标书《长生加复活》正确保留且分类为书架书。
- **版本/发布**：Manifest versionCode=21 / versionName=0.21.0；产物 `releases/梨子阅读-v0.21.0-android4.4-lite.apk`，SHA256 `f1d3f22f443f2ac97c8df4976d91283efaa2bc820f0e697520cfe385e95c7b43`，签名 CN=Lizi Reader（cdd3bc7e…，可覆盖安装）。JVM 单测（试读 10 连测 + 同步 62/124 分类）与 JDRead 真机（书架 205→83、目标书第493章全文无试读提示）均验证通过。

## v0.22.0 变更（精简版）

- **云端快照恢复权威 62 本**：v0.21 发现旧版已把主程序历史书污染写回 WebDAV——精简版 actor `b4d3f09c` 的 slot `a.json` 写了 204 条 `s|book|`、`b.json` 写了 82 条，LWW 覆盖后云端 `s|book|` 从主程序原始 62 本膨胀到 204 本。本次用项目自带 `Crdt.Slot.decode→删非权威 s|book|/h|book|→encode` 重算 sha256（保证主程序可读），把两个污染槽位都修成 62 本；主程序 3 台设备 slot 一个字节未动。修复后云端合并 `s|book|=62`，与目标书等权威 id 完全一致。
- **本地对齐清理（一次性）**：云端虽已修复，但本机残留 82 本若不清理，第 4 步写回会再次污染云端。新增 `LiteShelf/OnlineLibrary.alignToAuthoritative()`（SP 标记 `auth_shelf_align_v1`），在同步的 3d 步（写回前）把书架/在线书对齐到修复后云端 `s|book|` 集合，带 55~75 数量守卫防异常误删。真机书架 83→63 本（删 20 本历史污染番茄书，本地 TXT 不动），目标书《长生加复活》进度完整保留（第492/667章、73.9%）。
- **验证**：修复上传后从云端重新拉取，`s|book|=62 == 权威62本`；同步写回后再次拉取仍为 62 本（未再污染）；真机重启后书架 63 本、新导出校验目标书在、20 本待删书零残留。
- **备份**：`backups/lite_20261218_194700_cloudrestore/`（9 个 WebDAV slot 原始文件 + 真机书架清理前后导出 + 权威62本id + 修改前源码）。
- **版本/发布**：Manifest versionCode=22 / versionName=0.22.0；产物 `releases/梨子阅读-v0.22.0-android4.4-lite.apk`，SHA256 `800296f40cbf9109c31640e63081b428810aa9969b82b5b45b20275b7417ff09`，签名 CN=Lizi Reader，可覆盖安装。

## v0.23.0 变更（精简版）

- **常驻自动清理机制（防污染根治）**：v0.21/v0.22 的清理是一次性 SP 标记，且写回逻辑会把本机任何番茄书都写成 `s|book|`，一旦再次混入非权威书就会重新污染云端。本次改为每次同步都执行：
  - 权威基准 = 「非本机设备」写入的 `s|book|` 并集（排除本机 actor，避免旧版污染「自证」）；
  - 3b 导入只认权威书架，纯历史/污染书直接跳过（真机日志：权威62本、跳过125条）；
  - 3c/3d 改为 `pruneToAuthoritative()` 常驻清理（无一次性标记），把本机书架/在线书对齐到权威集合，带 50~800 数量守卫防云端异常误删；
  - **写回闸门**：两处写回前判定，非权威番茄书一律不写 `s|book|`/`h|book|`，从源头杜绝污染。
- **备份导入与 WebDAV 合并**：`BackupImportActivity` 内嵌完整 WebDAV 配置（地址/账号/密码/单向勾选/保存/立即同步），不再绕跳设置页；设置页「WebDAV 同步」入口替换为「备份导入」（副标题：备份恢复·WebDAV 多端同步·自动清理）；`WebDavActivity` 保留但已无入口。
- **设置页图标细化**：`NavIcons.get(type,onDark,stroke,scale)` 新重载，设置页功能图标用描边 1.4f + 内容占比 0.76（原 2.2f/1.0），图标框 dp34→dp28；底栏等其它图标不受影响。
- **验证**：JVM `AutoCleanVerify` 用 3 台主程序 slot 验证权威62本、排除任一设备结果一致、纯历史124条与书架零交集、写回闸门拦截污染 id——ALL PASS；JDRead 真机同步日志「权威书架62本、跳过125条」，重启书架63本，写回后云端本机 slot `s|book|=62`（a/b 双槽位均未膨胀），设置页/备份导入页逐屏确认。
- **备份**：`backups/lite_20261218_2010_v023/`（修改前 8 个源码 + Manifest + README）。
- **版本/发布**：Manifest versionCode=23 / versionName=0.23.0；产物 `releases/梨子阅读-v0.23.0-android4.4-lite.apk`，SHA256 `45fceb846199d2126c8d90b396008ce0bd14a6ca60ff8db1b732dd7930249cf0`，签名 CN=Lizi Reader，可覆盖安装。

## v0.24.0 变更（精简版）

- **同步后封面显示（根治）**：v0.23 及更早写回时 `s|book|`/`h|book|` 的 `cover` 写死空串，本机空 cover 记录时间戳较新，CRDT LWW 合并后覆盖了主程序真实封面，导致同步后书架所有书只剩文字占位。本次：
  - `LiteShelf.Book` 增加 `cover` 字段并纳入持久化/导出；
  - `booksFromVisible` 解析主程序 `cover`；写回 `shelfValue`/`historyValue` 带真实 cover，不再清空主程序封面；
  - 新增封面权威源 `hostCoverMap`：只从非本机 slot 取 cover，与被本机污染的空 cover 隔离。真机验证 62/62 本全部显示封面。
- **分组文件夹导入**：主程序把「已看完」等分组存在 CRDT `gp|`（定义）/`ga|`（归属）记录，旧版同步完全没读。本次 `importShelfGroups` 解析并写入 `ShelfGroups`，`ga|book:数字` 映射为精简版 `fanqie:数字`。真机验证「已看完·14」分组胶囊及分组内 14 本书正确显示。
- **全局字体百分比**：字体设置页新增「软件全局字体百分比」（80%~160%，默认 100%，与主程序 `fontScaleMultiplier` 对齐），存 Prefs，经 `InkUI.setSp` 作用于全部 UI 文字。
- **WebDAV 收敛为二级入口 + 密码隐藏**：备份导入页不再平铺 WebDAV 表单，改为「WebDAV 多端同步」卡片点击进入 WebDavActivity；密码框改 `TYPE_TEXT_VARIATION_PASSWORD` 圆点掩码，不明文。
- **同步速度优化（58秒→约10秒）**：三处瓶颈——① WebDAV slot 改为并行 GET（独立连接）；② slot JSON 只解码一次，`importReadingStats`/`authoritativeShelfIds`/`hostCoverMap` 复用已解码 slot（原各解码 174KB×6 三次，约4秒→0.26秒）；③ 番茄书导入批量落盘（`beginBatch`/`endBatch`，LiteShelf/OnlineLibrary 各一次全量写，原逐本 62 次 commit）。
- **功能页样式统一**：抽出 `InkUI.pageHeader`（46dp 返回键 + 20sp 粗体居中标题 + 右占位），应用到设置、备份导入、WebDAV、阅读设置、统计、书源、书城、关于、离线缓存全部功能页，样式与备份导入页一致。
- **设置/主题冲突验证**：主程序备份含 `st|`（51 条设置）、`th|`/`thp|`（主题），精简版写回契约仅 `s|book|`/`h|book|`/`rt|`，**完全不写** `st|`/`th|`/`gp|`/`ga|`，主程序主题/设置零冲突；进度走 `h|book|` 的 `progress`/`episode` 与主程序同构，双向互通。`test_webdav/V024Verify.java` 用真实 slot 验证封面/分组/设置隔离/进度四项不变量全过。
- **版本/发布**：Manifest versionCode=24 / versionName=0.24.0；产物 `releases/梨子阅读-v0.24.0-android4.4-lite.apk`，SHA256 `87239860b89dbc2bc4404a918642f0f9db307b6caba016f225d4fbb2c433de10`，签名 CN=Lizi Reader，可覆盖安装。主程序代码全程未改。

## v0.25.0 变更（精简版）
- **删除本地 TXT 可选删文件**：书架本地书「移除」弹窗新增勾选框「同时删除本地 TXT 文件（不可恢复）」，默认不勾只隐藏书架条目；勾选后同时删除 `/sdcard/Books` 里的文件并 Toast 区分结果。
- **备份导入页功能图标**：「导出备份」用下载箭头、「从备份文件恢复」用归档上传、「WebDAV 多端同步」用云同步图标（均矢量细描边，替换原文字符号）。
- **阅读设置多级跳转**：主页收敛为「字体 / 排版 / 外观与操作 / 墨水屏」四个入口（各带摘要值）；字体页含字体+全局字体百分比+清除缓存；自动阅读间隔从设置移除，改为正文阅读页顶栏「自动阅读」按钮即开即用（未设间隔时点一下直接弹间隔并开启）；墨水屏页含全刷跟随系统+自定义全刷间隔。二级页统一返回箭头+居中标题。
- **阅读统计页美化**：文库概览/阅读节律改为并排圆角指标卡，排行改为圆形排名徽章+圆角卡片+文字进度条，列表上限 30 本并显示省略提示。
- **WebDAV 同步失败修复（重要）**：坚果云 PUT 成功回 204 且无 Content-Length，旧代码走 `readToEnd` 在 keep-alive 连接上死等 EOF 直到 Read timed out——这是 v0.24 并行读取改造后写回一直失败的根因。修复：204/304 及 PUT/MKCOL/DELETE 的 2xx 无长度响应直接视为空 body 并复用连接；同时写回前主动 close 闲置连接；`request` 对连接类失败重建重试一次。实测写回 176KB slot 从 30 秒超时失败降到 **636ms 成功**，云端 slot sequence 递增、s|book|=63 正确。CONNECT/READ 超时 15s/30s。
- **版本/发布**：Manifest versionCode=25 / versionName=0.25.0；产物 `releases/梨子阅读-v0.25.0-android4.4-lite.apk`，SHA256 `1bf66b8b6b75188271e1859490e02c5282534c516ac8b11173e6f06c577a0472`，签名 CN=Lizi Reader，可覆盖安装。主程序代码全程未改。

## v0.26.0 变更（精简版）
- **阅读统计文库概览数量修正**：原「藏书」= shelf.books() + onlineLib.books()，番茄书同时以 `fanqie:` 影子条目存在于 LiteShelf、又以正式条目存在于 OnlineLibrary，导致同一批 62 本被算两遍变成 124。改为与书架页 MainActivity.reload() 一致口径：在线书以 OnlineLibrary 为准，shelf 只计非 `fanqie:`/`legado:` 的本地书。真机藏书 124→62，与书架「全部·62」一致。阅读排行同样跳过在线影子条目，避免每本重复出现两次。
- **排行文字垂直居中**：排名徽章序号、书名、百分比三者改为统一固定高度（28dp）+ `CENTER_VERTICAL` + `setIncludeFontPadding(false)`，修复不同字号导致序号/百分比视觉上没上下居中的问题。
- **去掉阅读页右上角自动阅读按钮**：顶栏「自动阅读」即开即用按钮移除（菜单里「自动阅读」入口保留）。同步删除字段、按钮创建块、updateAutoBtn() 及相关调用。
- **目录弹窗居中 + 定位当前章节**：①InkDialog.show() 显式设置 window gravity=CENTER，修复 JDRead 凹屏/Holo 主题下弹窗整体贴左；②目录改用 `setSingleChoiceItems(..., currentIndex, ...)`，打开即自动滚动到并高亮当前已读章节（在线书用 chapterIndex，本地 TXT 按当前页偏移反推章节），方便从当前章上下切换。
- **版本/发布**：Manifest versionCode=26 / versionName=0.26.0；产物 `releases/梨子阅读-v0.26.0-android4.4-lite.apk`，SHA256 `a8306cba5110433003fcd4185d122f55975851b0b5344cf81eec2d02eff52b30`，签名 CN=Lizi Reader，可覆盖安装。主程序代码全程未改。JDRead 真机逐项验证通过。

## v0.26.8 变更（精简版 · 2026-12-19 13:19）
- **同步进度回退修复（双向 LWW）**：用户反馈「精简版翻一页→点同步→回书架又退回上一页；主程序多看一页→同步→精简版能正确跟上」。根因：精简版 `OnlineLibrary.importFanqieProgress()` 同步导入时无条件用云端记录覆盖本地进度，没有像主程序 `syncBusinessWall` + CRDT LWW 那样按业务时间裁决。精简版刚翻的新页在写回云端前，先被云端旧进度盖掉，再把自己改旧的进度写回，形成回退。
  - `OnlineLibrary.importFanqieProgress()`：加 LWW 判断——仅当云端 `time > 本地 updatedAt`（或同刻章/文字偏移更靠后）才覆盖进度；本地更新时保留新页，等第4步写回推上云端。元数据（书名/封面/章数）仍任意来源可补。
  - `LiteShelf.mergeIncoming()`：本地书同样按 `time` 裁决，云端较旧时只补元数据、不整条替换，避免本地新进度被旧快照盖掉。
  - 效果：任一设备读得越靠后（业务时间越晚），越优先；双向互相同步，与主程序语义一致。主程序代码未改（其 LWW 已正确）。
- **版本/发布**：Manifest versionCode=34 / versionName=0.26.8；产物 `releases_backup/梨子阅读-v0.26.8-android4.4-lite.apk`，签名 CN=Lizi Reader，SHA256 证书 `cdd3bc7e...`，可覆盖安装。JDRead 真机 root 覆盖安装成功、启动版本正确（0.26.8）、无 FATAL 崩溃。备份：`backups/lww_20261219_1315/`。

## v0.26.9 变更（精简版 · 2026-12-22 · 文学频道 7 项）
- 备份 `backups/lite_20261222_121430_v027_literature/`。主程序仅同步「短篇→文学」频道与版本号（1.0.224+224），其余优化只改精简版。
1. **文学搜索精准化**：题材从 6 个扩到 9 个（经典名著/现代文学/外国文学/散文随笔/诗歌/传记/当代文学/古典文学/戏剧），每题材配一组经典作家/作品精准查询词（与主程序 `literature_feed.dart` 严格同源），并用文学白名单 + 网文分类/标题黑名单过滤，真机实测不再混入《青衣不可敌》《长生》一类网文。
2. **题材切换竞态**：新增 `loadGen` 请求代次，切题材/切频道/刷新时作废旧请求；下滑分页按题材词表顺序轮换，HashSet 去重。
3. **书架类型联动**：`openBookDetail` 支持内容类型参数，文学频道进来的书自动打 `literature` 标签，书架「文学」分类可见。
4. **样式统一**：`BookAdapter` 封面改 `coverCardBorder()`（10dp 小圆角）；题材胶囊未选中细描边、选中黑底反白，选中项自动滚入可视区；切换时「XX 精选」标题同步更新。
5. **空态/失败提示**：空态文案「该题材暂无文学作品，可切换题材或点此重试」、失败可点重试、到底「没有更多了」。
6. **真机暴露的稳定性修复**：`CoverLoader` 增加单张封面 512KB 上限 + 后台异常兜底 + 内存缓存 96→64，解决文学频道多词并发加载封面时 OOM；`OnlineLibrary.pruneToAuthoritative` 保留 2 小时内本机新加书，避免常驻同步把刚从书城加的书秒删；`OnlineLibrary.reload()` + `MainActivity.reload()` 即时拉取磁盘最新在线书，无需重启即可看到新书。
- **版本/发布**：Manifest versionCode=35 / versionName=0.26.9；产物 `releases/梨子阅读-v0.26.9-android4.4-lite.apk`，SHA256 `445b570c80d5760cd53b60cf76fb47f44a3470cb55ec33e7f2a6ef4a8e50d220`，签名 CN=Lizi Reader。JDRead 真机 root 覆盖安装、文学频道/题材切换/加书联动/自动同步全链路验证通过。

## v0.28.1 变更（精简版 · 2026-12-22 15:20 · 漫画图源 + 墨水屏图片阅读器 + 在线听书兜底）
- 备份 `backups/lite_20261222_143147_v0281_comic_tts/`。本版仅改精简版，主程序未动。
1. **漫画入口（轻量替代版，不移植主程序 Rust core）**：首页「漫画」频道进入 `NetSearchActivity(comicMode=true)`，页头/按钮/提示全部改为漫画语义，隐藏番茄书号与榜单按钮；`一键导入漫画图源` 拉取社区「漫画专享源」订阅（208 条中筛出 58 条 Legado `bookSourceType=2` 图源），书源名去掉 emoji 装饰（墨水屏不出现彩块，也避开 4.4 uiautomator 代理对异常）。内置一个按精简版引擎语法校准的「看漫画网」图源（`res/raw/builtin_comic_source.json`），保证开箱可看图。
2. **自绘墨水屏图片阅读器 `ComicReaderActivity`**：目录/上一页/下一页/音量键翻页，纯黑白细描边；单线程下载 + `/sdcard/Books/.pearead_lite/comics` 磁盘缓存 + 仅 2 张内存位图，`FIT_CENTER` 按屏宽采样；图片请求补 `Tls.modernSslFactory()`（4.4 TLS1.2）与站点 Referer；空章节（公告/试读）也能翻到相邻章节，不卡死。
3. **听书 `TtsListenActivity`**：真机 JDRead 4.4 完全没有系统 TTS 引擎/语音包，页面自动检测并切换到「在线朗读（百度语音）」；正文按标点切 ≤120 字段落，MP3 落盘缓存后由 `MediaPlayer` 顺序播放，`onCompletion` 自动续下一段/下一章；有系统 TTS 的设备仍可一键切回离线系统朗读，语速 0.8/1.0/1.2/1.5 两模式通用。
4. **书源引擎兼容性修复（同时惠及小说源）**：Rhino 资源打进 APK 并固定 `Locale.US`，`result` 由 Java String 转本地 JS 字符串（否则 `result.replace/split` 全报 TypeError）；`@js:` 前一段结果统一按字符串传给脚本；新增裸 `@get:{bid}` / `@get:bid` 变量替换；`LegadoStore.variables` 改为自动落盘的活 Map（`@put` 跨 search/toc/content 生效）；漫画正文保留原始 `<img>` 标记，不再被 `Jsoup.text()` 剥光；图片 URL 正则兼容 `1.jpg-kmh.low.webp?auth_key=...` 这类 CDN 后缀。
- **版本/发布**：Manifest versionCode=38 / versionName=0.28.1；产物 `releases/梨子阅读-v0.28.1-android4.4-lite.apk`，SHA256 `7a108e7a8d3162dfc752a1b6a929f25f9b6e7644d5d1e1dd50ffd8cde69914f3`，签名证书 `cdd3bc7e...` 与旧版一致。JDRead 4.4.2 真机验证：一键导入 58+1 条漫画源、搜索命中、目录 75 章、图片实际渲染并落盘；听书自动识别无系统语音包、连续合成播放多段正文。

## v0.28.0 变更（精简版 · 2026-12-22 14:12 · 分类图标细化 + 首页状态保持 + 男女频 + 加载提速 + 封面自适应）
- 备份 `backups/all_20261222_135835_v028_start/`。本版仅改精简版；主程序见 `DEVELOPMENT.md` v1.0.225 更新。
1. **分类文件夹图标细化**：`MainActivity` 中 `NavIcons.get(FOLDER, false, 1.8f, 0.66f)` 在 80dp 封面上等效约 4dp 粗线、52dp 大图标；改 `0.9f/0.36f` 后等效约 1dp 细线、29dp 图标，对齐主程序 Lucide folder(34dp)。
2. **切回首页保持停留状态**：`MainActivity.showPage` 保存/恢复 `homeView.scrollY`，`BookStoreView.onAttachedToWindow` 后 260ms 内抑制 `onScrollChanged`/`GridView.onScroll` 的自动分页；从书架/我的切回首页不再重新加载或跳回顶部，只有主动点击首页 tab（refresh）或频道才刷新。
3. **小说频道男频/女频偏好**：`Prefs.novelGender()` 持久化；「为你推荐」上方新增男频/女频胶囊。男频推荐词 `都市/玄幻/系统/历史/仙侠`，女频 `言情/古言/现言/总裁/甜宠`；女频排行榜按 4 个榜 tab 分别检索对应女频题材词（官方 discovery 无性别参数），榜单与推荐同步切换。
4. **文学/推荐加载提速**：首屏由串行多词改为并行前 3 词（`fetchFirstPage`，3 线程，按词序归并去重），耗时从词数×RTT 降到约 1 次 RTT；新增 `LIT_CACHE`/`REC_CACHE`/`RANK_CACHE`，切题材/切性别/切页签秒开；主动点首页刷新时清缓存。
5. **文学封面排版自适应**：文学频道 3 列（宽屏 4 列）、左右留白 16dp、列距 12dp、行距 16dp、cell 增加书名两行高度避免下排盖书名；封面去掉固定外描边，改 `FIT_CENTER` 完整显示任意比例封面，源无封面时显示完整书名占位。
- **版本/发布**：Manifest versionCode=37 / versionName=0.28.0；产物 `releases/梨子阅读-v0.28.0-android4.4-lite.apk`，SHA256 `4f0630093f5f3f77b2e19e976788c5b875408bfc438c5cffa74a95a765bfe61b`，签名 CN=Lizi Reader 证书 `cdd3bc7e...` 一致；JDRead 4.4.2 真机冷启动 2.1~2.4s、男频/女频切换、切回首页保持、文学排版均验证通过。

## v0.27.0 变更（精简版 · 2026-12-22 13:20 · 低配机启动提速 + 首页精简 + 封面修复）
- 备份 `backups/lite_20261222_130345_v027_perf_ui/`。仅改精简版；主程序本次单独升 1.0.225+225。
1. **冷启动 7~8s → 约 2.0s（JDRead 4.4.2 / 1GB 实测）**：`MainActivity.onCreate` 的 `shelf.scanAndImport()` / 两次 `cleanupTestResidue()` / WebDAV `autoSync()` 全部移出主线程并延后 4s；`LiteShelf.cleanupTestResidue` 去掉每次启动同步 `commit()`；`InkUI.font` 缓存字体路径 SP；主题加纯白 `windowBackground`；书城发现缓存改为 stale-while-revalidate（过期先出旧缓存、后台静默刷新，不再弹「正在加载书城」空白等网络）。
2. **封面根因修复（API19 致命错误）**：`CoverLoader.download` 用了 API21 的 `HttpURLConnection.getContentLengthLong()`，Android 4.4 上每张封面必抛 `NoSuchMethodError`，导致文学频道大量书封面空白；改为 `getContentLength()`。`CoverLoader` 改为全进程单例 + 单下载线程（此前 9 个页面各开 2 线程，触发 Dalvik GC 抖动），内存缓存改 12MB 字节上限、解码上限 600→360px、冷启动头 800ms 延迟加载、磁盘解码移出主线程；新增 in-flight 等待队列，修复同 key 复用条目永久空白。
3. **无封面默认显示完整书名**：书城卡片与排行榜卡片新增封面文字占位层，源无封面或下载失败时显示书籍完整名称（按长度自动缩放字号），成功加载后隐藏；`FanqieApi.parseBook` 补 `detail_page_thumb_url`/`cover`/`poster` 字段，`normalizeCover` 兼容 `//` 协议相对 URL。
4. **首页去掉「推荐」**：频道由 推荐/小说/漫画/听书/文学 改为 小说/漫画/听书/文学，保留小说模块全部内容；频道下标统一改常量 `CHANNEL_NOVEL`/`CHANNEL_LITERATURE`。
5. **「为你推荐」切走再回来空白卡死**：`loadGen` 作废旧请求时未复位 `recommendLoading`，导致新分页被 `if (recommendLoading) return` 永久拦截；在 `load()`/`renderBookStream()` 与各分页 `onPostExecute` 先复位再判代次，真机切走返回验证正常加载。
- **版本/发布**：Manifest versionCode=36 / versionName=0.27.0；产物 `releases/梨子阅读-v0.27.0-android4.4-lite.apk`，SHA256 `63a16f5c28bfa7cc799bce6ea80d9a030fc8d949e04a353ef7ba7d3a949aa57d`，签名 CN=Lizi Reader 证书 `cdd3bc7e...` 一致；JDRead 真机覆盖安装、冷启动 2.0~2.2s、频道/为你推荐/文学封面/无封面书名占位均验证通过。

## 构建

依赖 JDK 17 + Android SDK（build-tools 36 / platform 34 仅用于编译链接；
minSdk/targetSdk 均为 19），不需要 Gradle / Flutter。

```bash
cd android44-lite
bash build.sh
# 产物：build/梨子阅读.apk
```

链路：`aapt2 compile/link` → `javac -source 8 -target 8` → `d8 --min-api 19` →
塞入 classes.dex → `zipalign` → `apksigner`（复用主工程签名）。

CRDT/Dart 兼容单测（JVM）：

```bash
# 见 test/com/pearead/lite/TestCrdt.java，用主程序生成的 slot 作 golden vector
```

## 真机验证（JDRead，Android 4.4.2）

- 安装、启动、书架渲染、包名/版本/图标、无 FATAL/EGL/GLES 报错。
- APK 约 99KB，DEX 零 GLES/Flutter/EGL 引用，无 native .so。

## 目录结构

```
android44-lite/
  AndroidManifest.xml        # package com.pearead.lite, min/targetSdk 19
  res/                       # mipmap 图标（沿用主程序）、Holo 主题、字符串
  src/com/pearead/lite/
    MainActivity.java        # 书架（刷新/导入/搜书/设置）
    ReaderActivity.java      # 阅读页/翻页/设置
    SettingsActivity.java    # WebDAV 配置/立即同步/关于
    NetSearchActivity.java   # 在线搜书→存 TXT
    NetSource.java           # 简单 HTML 书源引擎（正则，无 JS）
    SyncService.java         # 完整 CRDT ⇄ WebDAV 同步
    Crdt.java                # CRDT 核心（与 sync_document.dart 字节兼容）
    WebDav.java / Tls.java   # WebDAV HTTP（Basic/MKCOL/PROPFIND/GET/PUT）
    BookStoreActivity.java   # 书城首页（榜单/封面网格/书源切换）
    BookDetailActivity.java  # 在线书详情（阅读/缓存/加入书架）
    FanqieSign.java          # 番茄 App 签名引擎（SM3/Simon/argus/ladon/DH）
    FanqieApi.java           # 番茄 App 数据接口（搜索/详情/目录/榜单/正文）
    FanqieSearchMap.java     # 搜索/榜单字体映射（355 条）
    BookStore.java / LiteJson.java / LiteShelf.java / Paginator.java / PageView.java / Prefs.java
  build.sh                   # 手工构建脚本
  test/com/pearead/lite/     # JVM 单测（CRDT/内置源/番茄2源）
```

## v0.28.3（2026-12-22 17:15）：4 列自适应 + WebDAV 真增量同步
- JDRead 6 寸屏出版频道由 3 列改 4 列（列数改以 dp 宽度为主，宽高比仅辅助平板升列）。
- WebDAV 同步改为 ETag 增量：PROPFIND 带 getetag，未变槽跳过 GET/解码；合并文档本地缓存 + 容错合并 + 幂等写回 + 无变更跳过 PUT；真机稳态同步 6.8~7.1s，无 OOM。
- 移除书城内部 GridView 的误报到底自动翻页，修复封面反复解码/重绑。
- 备份导入页 WebDAV 卡片副标题去掉「（密码已隐藏）」。
- 产物 `releases/梨子阅读-0.28.3-lite.apk`，versionCode=40 / versionName=0.28.3，签名 `cdd3bc7e...`。

