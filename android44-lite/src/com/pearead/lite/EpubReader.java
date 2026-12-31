package com.pearead.lite;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 低内存 EPUB 阅读器（API 19 兼容，只用 java.util.zip + XmlPullParser）。
 *
 * 不把整本 ZIP 解压到内存：open() 只读 container.xml / OPF 建立章节目录，
 * readChapter() 按需读取单个 XHTML 并提取纯文本，因此 1GB 运存设备上也能
 * 按章翻阅由多端同步带进来的 EPUB 书，不会把二进制正文塞进 TXT 分页器。
 */
final class EpubReader {
    static final class Chapter {
        final String title;
        final String path;

        Chapter(String title, String path) {
            this.title = title;
            this.path = path;
        }
    }

    static final class Book {
        final List<Chapter> chapters = new ArrayList<Chapter>();
        String title = "";
    }

    private EpubReader() {
    }

    static Book open(File file) throws Exception {
        final Book book = new Book();
        ZipFile zip = new ZipFile(file);
        try {
            String opf = findOpf(zip);
            if (opf == null || opf.length() == 0) {
                throw new IllegalArgumentException("EPUB 缺少目录描述文件");
            }
            String base = "";
            int slash = opf.lastIndexOf('/');
            if (slash >= 0) base = opf.substring(0, slash + 1);
            byte[] opfBytes = readEntry(zip, opf);
            if (opfBytes == null) throw new IllegalArgumentException("EPUB 目录描述文件不可读");
            String content = new String(opfBytes, "UTF-8");
            String title = substringBetween(content, "<dc:title", "</dc:title>");
            if (title != null) {
                int gt = title.indexOf('>');
                if (gt >= 0) book.title = decodeEntities(title.substring(gt + 1).trim());
            }
            Map<String, String> manifest = new HashMap<String, String>();
            MatcherLoops.parseManifest(content, manifest);
            String spine = substringBetween(content, "<spine", "</spine>");
            if (spine == null) spine = content;
            List<String> ids = new ArrayList<String>();
            MatcherLoops.parseItemRefs(spine, ids);
            int index = 0;
            for (String id : ids) {
                String href = manifest.get(id);
                if (href == null || href.length() == 0) continue;
                String path = resolve(base, href);
                if (zip.getEntry(path) == null) continue;
                index++;
                book.chapters.add(new Chapter("第 " + index + " 章", path));
            }
            if (book.chapters.isEmpty()) {
                throw new IllegalArgumentException("EPUB 没有可阅读章节");
            }
            return book;
        } finally {
            zip.close();
        }
    }

    static String readChapter(File file, Book book, int index) throws Exception {
        if (book == null || index < 0 || index >= book.chapters.size()) return "";
        ZipFile zip = new ZipFile(file);
        try {
            byte[] raw = readEntry(zip, book.chapters.get(index).path);
            if (raw == null) return "";
            return extractText(raw);
        } finally {
            zip.close();
        }
    }

    private static String findOpf(ZipFile zip) throws Exception {
        byte[] container = readEntry(zip, "META-INF/container.xml");
        if (container != null) {
            String xml = new String(container, "UTF-8");
            String path = pickAttr(xml, "rootfile", "full-path=\"", "\"");
            if (path != null && path.length() > 0) return path;
        }
        // 少量 EPUB 省略 container.xml，回退扫描 .opf
        java.util.Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            String name = en.nextElement().getName();
            if (name.toLowerCase(Locale.US).endsWith(".opf")) return name;
        }
        return null;
    }

    private static byte[] readEntry(ZipFile zip, String name) throws Exception {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) return null;
        InputStream in = zip.getInputStream(entry);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 8 * 1024 * 1024) throw new IllegalArgumentException("单章内容过大");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static String resolve(String base, String href) {
        String path = href;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        int h = path.indexOf('#');
        if (h >= 0) path = path.substring(0, h);
        try {
            path = URLDecoder.decode(path, "UTF-8");
        } catch (Exception ignored) {
        }
        if (path.startsWith("/")) return path.substring(1);
        return base + path;
    }

    private static String substringBetween(String s, String start, String end) {
        int a = s.indexOf(start);
        if (a < 0) return null;
        int b = s.indexOf(end, a + start.length());
        return b < 0 ? s.substring(a) : s.substring(a, b + end.length());
    }

    private static String pickAttr(String haystack, String tag, String before, String after) {
        int a = haystack.indexOf(before);
        if (a < 0) return "";
        a += before.length();
        int b = haystack.indexOf(after, a);
        return b < 0 ? "" : haystack.substring(a, b).trim();
    }

    private static String pickAttr(String haystack, String before, String after) {
        return pickAttr(haystack, "", before, after);
    }

    private static String extractText(byte[] xhtml) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setInput(new ByteArrayInputStream(xhtml), "UTF-8");
        StringBuilder out = new StringBuilder();
        int event = p.getEventType();
        boolean skip = false;
        int depth = 0;
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                depth++;
                String name = p.getName() == null ? "" : p.getName().toLowerCase(Locale.US);
                if ("script".equals(name) || "style".equals(name) || "head".equals(name)) {
                    skip = true;
                } else if (!skip && ("p".equals(name) || "div".equals(name) || "br".equals(name)
                        || "li".equals(name) || "tr".equals(name) || "h1".equals(name)
                        || "h2".equals(name) || "h3".equals(name) || "h4".equals(name)
                        || "blockquote".equals(name))) {
                    if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') out.append('\n');
                }
            } else if (event == XmlPullParser.END_TAG) {
                String name = p.getName() == null ? "" : p.getName().toLowerCase(Locale.US);
                if ("script".equals(name) || "style".equals(name) || "head".equals(name)) {
                    skip = false;
                } else if (!skip && ("p".equals(name) || "div".equals(name) || "li".equals(name)
                        || "h1".equals(name) || "h2".equals(name) || "h3".equals(name)
                        || "h4".equals(name) || "blockquote".equals(name))) {
                    out.append('\n');
                }
                depth--;
            } else if ((event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT) && !skip) {
                String t = p.getText();
                if (t != null) out.append(decodeEntities(t));
            }
            event = p.next();
        }
        String result = out.toString().replace("\r\n", "\n").replace('\r', '\n');
        // 折叠空行与行内多余空白，保留段落结构
        StringBuilder clean = new StringBuilder(result.length());
        boolean lastNewline = true;
        for (int i = 0; i < result.length(); i++) {
            char c = result.charAt(i);
            if (c == '\n') {
                if (!lastNewline) {
                    clean.append('\n');
                    lastNewline = true;
                }
            } else if (c == ' ' || c == '\t' || c == '\u3000') {
                if (!lastNewline && clean.charAt(clean.length() - 1) != ' ') clean.append(' ');
            } else {
                clean.append(c);
                lastNewline = false;
            }
        }
        return clean.toString().trim();
    }

    private static String decodeEntities(String s) {
        if (s.indexOf('&') < 0) return s;
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '&') {
                out.append(c);
                continue;
            }
            int semi = s.indexOf(';', i + 1);
            if (semi < 0 || semi - i > 12) {
                out.append(c);
                continue;
            }
            String entity = s.substring(i + 1, semi);
            String decoded = decodeEntity(entity);
            if (decoded == null) {
                out.append(c);
            } else {
                out.append(decoded);
                i = semi;
            }
        }
        return out.toString();
    }

    private static String decodeEntity(String e) {
        if ("amp".equals(e)) return "&";
        if ("lt".equals(e)) return "<";
        if ("gt".equals(e)) return ">";
        if ("quot".equals(e)) return "\"";
        if ("apos".equals(e)) return "'";
        if ("nbsp".equals(e)) return " ";
        if ("mdash".equals(e)) return "—";
        if ("ndash".equals(e)) return "–";
        if ("hellip".equals(e)) return "…";
        if ("ldquo".equals(e)) return "“";
        if ("rdquo".equals(e)) return "”";
        if ("lsquo".equals(e)) return "‘";
        if ("rsquo".equals(e)) return "’";
        if (e.startsWith("#x") || e.startsWith("#X")) {
            try {
                return String.valueOf((char) Integer.parseInt(e.substring(2), 16));
            } catch (Exception ignored) {
                return null;
            }
        }
        if (e.startsWith("#")) {
            try {
                return String.valueOf((char) Integer.parseInt(e.substring(1)));
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    /** 轻量正则解析 OPF manifest / spine，避免依赖额外 XML 库。 */
    private static final class MatcherLoops {
        static void parseManifest(String opf, Map<String, String> out) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<item\\b([^>]*)>", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(opf);
            while (m.find()) {
                String attrs = m.group(1);
                String id = pickAttr(attrs, "item", "id=\"", "\"");
                String href = pickAttr(attrs, "item", "href=\"", "\"");
                String type = pickAttr(attrs, "item", "media-type=\"", "\"").toLowerCase(Locale.US);
                if (id.length() == 0 || href.length() == 0) continue;
                if (type.contains("xhtml") || type.contains("html") || type.length() == 0) {
                    out.put(id, href);
                }
            }
        }

        static void parseItemRefs(String spine, List<String> out) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<itemref\\b([^>]*)>", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(spine);
            while (m.find()) {
                String id = pickAttr(m.group(1), "itemref", "idref=\"", "\"");
                if (id.length() > 0) out.add(id);
            }
        }
    }
}
