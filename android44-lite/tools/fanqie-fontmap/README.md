# 番茄小说字体映射表生成工具

番茄正文用私用区（PUA）字符显示，靠动态下发的 `@font-face` 字体渲染成正确汉字。
原生存 TXT 必须先把 PUA 还原成真实 Unicode。这套工具用**字形位图比对**生成映射表。

## 原理

番茄混淆字体是**思源黑体（SourceHanSansSC）的子集**：同一汉字的字形轮廓与标准思源黑体一致，
只是码点被换成了 PUA。用 Java AWT 把混淆字体的每个 PUA 字形和思源黑体的 CJK 字形
分别渲染成归一化二值位图，按 IoU + 位移容差取最相似者，得到 `PUA -> 汉字`。

## 当前字体

- 字体 URL：`https://lf6-awef.bytetos.com/obj/awesome-font/c/dc027189e0ba4cd.otf`
- hash：`dc027189e0ba4cd`（已观察跨书、跨章节固定）
- 映射表：`fontmap.txt`（314 条，格式 `PUA\tUnicode\t汉字\tscore=.. conf=..`）

## 重新生成流程（番茄换字体时）

1. 下载混淆字体 `dc027189e0ba4cd.otf` 和标准思源黑体 `SourceHanSansSC-Regular.otf`
   （`https://cdn.jsdelivr.net/gh/adobe-fonts/source-han-sans@release/OTF/SimplifiedChinese/SourceHanSansSC-Regular.otf`）。
2. `javac ExtractPua.java CffGlyph.java FuzzyMatch.java`
3. `java ExtractPua <混淆字体.otf> pua_all.txt`  —— 提取全部 PUA 码点写成 `\uXXXX` 串。
4. `java -Djava.awt.headless=true FuzzyMatch <混淆字体.otf> <思源黑体.otf> fontmap.txt pua_all.txt`
5. 人工校对低频/低置信度项（少笔画字如「一」可能被渲染成空字形，需手动补：`E4DE -> 4E00 一`）。
6. 用 `fontmap.txt` 重新生成 `src/com/pearead/lite/FanqieFontMap.java`（两列 char 数组，KEYS/VALS）。

## 已知限制

- 字形被轻微变形，少数低置信度字会误判；实测 314 字映射下正文 95%+ 可读，不影响阅读。
- 若番茄更换字体 hash，映射表失效，需按上面流程重生。
- `CffGlyph.java` 是早期 charstring 字节比对尝试（子集优化后字节不同，未采用），保留作参考。
