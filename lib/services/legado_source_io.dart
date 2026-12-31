import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:charset/charset.dart';
import 'package:http/http.dart' as http;
import 'package:image/image.dart' as img;
import 'package:zxing2/qrcode.dart';

import '../models/legado_book_source.dart';

/// Import/export helpers for Legado JSON book sources across all four channels:
/// file, clipboard text, remote URL, and QR code (encode payload / decode PNG/JPG).
class LegadoSourceIo {
  LegadoSourceIo._();

  /// Maximum QR code byte payload (Version 40 Low EC ~ 2953 bytes).
  static const int maxQrPayloadBytes = 2400;

  /// Decode UTF-8 (or fallback GBK) bytes from a file or HTTP response into
  /// a list of [LegadoBookSource] objects.
  static List<LegadoBookSource> parseBytes(Uint8List bytes) {
    String text;
    try {
      text = utf8.decode(bytes);
    } catch (_) {
      text = gbk.decode(bytes);
    }
    if (text.startsWith('\uFEFF')) {
      text = text.substring(1);
    }
    return LegadoBookSource.parseJsonText(text);
  }

  /// Read and parse a local JSON file containing one or more Legado sources.
  static Future<List<LegadoBookSource>> importFromFile(String path) async {
    final file = File(path);
    final bytes = await file.readAsBytes();
    final parsed = parseBytes(bytes);
    if (parsed.isEmpty) {
      throw const FormatException('文件中未解析到有效的 Legado 书源 JSON');
    }
    return parsed;
  }

  /// 是否为开源阅读（Legado）一键导入链接。
  static bool isYueduImportLink(String raw) {
    final uri = Uri.tryParse(raw.trim());
    return uri != null && uri.scheme == 'yuedu' && uri.host.isNotEmpty;
  }

  static const Map<String, String> _fetchHeaders = {
    'User-Agent':
        'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36',
    'Accept': 'application/json, text/plain, */*',
  };

  static Future<Uint8List> _fetchBytes(
    Uri uri,
    http.Client client, {
    Duration timeout = const Duration(seconds: 20),
  }) async {
    final resp = await client
        .get(uri, headers: _fetchHeaders)
        .timeout(timeout);
    if (resp.statusCode < 200 || resp.statusCode >= 300) {
      throw HttpException('拉取失败（HTTP ${resp.statusCode}）', uri: uri);
    }
    return resp.bodyBytes;
  }

  static Uri? _srcUri(Uri yueduUri) {
    final src = yueduUri.queryParameters['src']?.trim();
    if (src == null || src.isEmpty) return null;
    return Uri.tryParse(src);
  }

  /// 支持开源阅读一键导入链接：
  /// - `yuedu://booksource/importonline?src=<书源 JSON 地址>`
  /// - `yuedu://rsssource/importonline?src=<订阅源 JSON 地址>`：
  ///   订阅源 JSON 描述的是书源目录页（如喵公子书源管理），先取目录页地址，
  ///   再提取目录页中的全部 booksource 一键导入链接并逐个拉取书源 JSON 合并导入。
  static Future<List<LegadoBookSource>> importFromYueduLink(
    String rawUrl, {
    http.Client? client,
    void Function(String)? onProgress,
  }) async {
    final uri = Uri.tryParse(rawUrl.trim());
    if (uri == null || uri.scheme != 'yuedu') {
      throw const FormatException('请输入有效的 yuedu:// 导入链接');
    }
    final src = _srcUri(uri);
    if (src == null || !(src.scheme == 'http' || src.scheme == 'https')) {
      throw const FormatException('yuedu 链接缺少有效的 src 地址');
    }
    final ownsClient = client == null;
    final c = client ?? http.Client();
    try {
      if (uri.host.toLowerCase() == 'booksource') {
        final parsed = parseBytes(await _fetchBytes(src, c));
        if (parsed.isEmpty) {
          throw const FormatException('链接内容中未找到有效的 Legado 书源 JSON');
        }
        return parsed;
      }
      if (uri.host.toLowerCase() != 'rsssource') {
        throw FormatException('暂不支持的 yuedu 导入类型：${uri.host}');
      }

      onProgress?.call('正在读取开源阅读订阅源...');
      final rssBytes = await _fetchBytes(src, c);
      String catalogUrl = '';
      try {
        final decoded = jsonDecode(utf8.decode(rssBytes));
        final first = decoded is List ? (decoded.isEmpty ? null : decoded.first) : decoded;
        if (first is Map) {
          final raw = (first['sourceUrl'] ?? first['sortUrl'] ?? '').toString().trim();
          if (raw.contains('::')) {
            catalogUrl = raw.split('::').last.trim();
          } else {
            catalogUrl = raw;
          }
        }
      } catch (_) {
        // 订阅源 JSON 解析失败时回退用 src 自身作为目录页地址。
      }
      if (catalogUrl.isEmpty) {
        throw const FormatException('订阅源中未找到书源目录页地址');
      }
      final catalogUri = Uri.tryParse(catalogUrl);
      if (catalogUri == null ||
          !(catalogUri.scheme == 'http' || catalogUri.scheme == 'https')) {
        throw FormatException('订阅源目录地址无效：$catalogUrl');
      }

      onProgress?.call('正在解析书源目录...');
      final html = utf8.decode(await _fetchBytes(catalogUri, c));
      final links = _extractBookSourceLinks(html);
      if (links.isEmpty) {
        throw const FormatException('书源目录页中没有找到可导入的开源阅读书源链接');
      }

      final merged = <LegadoBookSource>[];
      final seen = <String>{};
      var failed = 0;
      const maxLinks = 20;
      for (var i = 0; i < links.length && i < maxLinks; i++) {
        final link = links[i];
        try {
          onProgress?.call('正在导入书源（${i + 1}/${links.length > maxLinks ? maxLinks : links.length}）...');
          final srcUri = _srcUri(link);
          if (srcUri == null) continue;
          final parsed = parseBytes(await _fetchBytes(srcUri, c));
          for (final s in parsed) {
            final key = '${s.bookSourceName}|${s.bookSourceUrl}';
            if (seen.add(key)) merged.add(s);
          }
        } catch (_) {
          failed++;
        }
      }
      if (merged.isEmpty) {
        throw FormatException('目录中的 ${links.length} 个书源均拉取失败，请稍后重试');
      }
      if (failed > 0) {
        onProgress?.call('部分书源拉取失败（$failed 个），已导入 ${merged.length} 个');
      }
      return merged;
    } finally {
      if (ownsClient) c.close();
    }
  }

  static List<Uri> _extractBookSourceLinks(String html) {
    final pattern = RegExp(
      r'''(?:href|src)\s*=\s*["'](yuedu://booksource/importonline\?[^"']+)["']''',
      caseSensitive: false,
    );
    final out = <Uri>[];
    final seen = <String>{};
    for (final m in pattern.allMatches(html)) {
      final raw = m.group(1)?.replaceAll('&amp;', '&').trim();
      if (raw == null || raw.isEmpty) continue;
      final uri = Uri.tryParse(raw);
      if (uri == null || uri.host.toLowerCase() != 'booksource') continue;
      final src = _srcUri(uri);
      if (src == null) continue;
      if (seen.add(src.toString())) out.add(uri);
    }
    return out;
  }

  /// 是否为开源阅读「订阅源规则」一键导入链接（如喵公子订阅源）。
  static bool isRssSubscriptionLink(String raw) {
    final uri = Uri.tryParse(raw.trim());
    return uri != null &&
        uri.scheme == 'yuedu' &&
        uri.host.toLowerCase() == 'rsssource';
  }

  /// 从任意 HTML 页面提取 `yuedu://rsssource/importonline?src=...` 订阅规则链接。
  static List<String> extractSubscriptionRuleLinks(String html) {
    final pattern = RegExp(
      r'''(?:href|src)\s*=\s*["'](yuedu://rsssource/importonline\?[^"']+)["']''',
      caseSensitive: false,
    );
    final out = <String>[];
    for (final m in pattern.allMatches(html)) {
      final raw = m.group(1)?.replaceAll('&amp;', '&').trim();
      if (raw != null && raw.isNotEmpty && !out.contains(raw)) out.add(raw);
    }
    return out;
  }

  /// 拉取并解析开源阅读订阅源规则 JSON，得到书源目录页地址与标题。
  static Future<LegadoSubscriptionRule> fetchSubscriptionRule(
    String rawUrl, {
    http.Client? client,
  }) async {
    final uri = Uri.tryParse(rawUrl.trim());
    if (uri == null || uri.scheme != 'yuedu') {
      throw const FormatException('请输入有效的 yuedu:// 订阅源链接');
    }
    final src = _srcUri(uri);
    if (src == null || !(src.scheme == 'http' || src.scheme == 'https')) {
      throw const FormatException('订阅源链接缺少有效的 src 地址');
    }
    final ownsClient = client == null;
    final c = client ?? http.Client();
    try {
      final decoded = jsonDecode(utf8.decode(await _fetchBytes(src, c)));
      final first = decoded is List
          ? (decoded.isEmpty ? null : decoded.first)
          : decoded;
      if (first is! Map) {
        throw const FormatException('订阅源 JSON 内容无效');
      }
      String pick(String key) => first[key]?.toString().trim() ?? '';
      String catalogUrl = pick('sourceUrl');
      if (catalogUrl.isEmpty) {
        final sort = pick('sortUrl');
        if (sort.contains('::')) {
          catalogUrl = sort.split('::').last.trim();
        } else {
          catalogUrl = sort;
        }
      }
      if (catalogUrl.isEmpty) {
        throw const FormatException('订阅源中未找到书源目录页地址');
      }
      return LegadoSubscriptionRule(
        url: rawUrl.trim(),
        name: pick('sourceName').isEmpty ? defaultSubscriptionTitle(rawUrl) : pick('sourceName'),
        catalogUrl: catalogUrl,
        sourceGroup: pick('sourceGroup'),
        ruleArticles: pick('ruleArticles'),
        ruleLink: pick('ruleLink'),
        ruleTitle: pick('ruleTitle'),
      );
    } finally {
      if (ownsClient) c.close();
    }
  }

  static String defaultSubscriptionTitle(String url) {
    final uri = Uri.tryParse(url.trim());
    final host = uri?.host ?? '';
    if (host.isNotEmpty) return host;
    final src = _srcUri(uri ?? Uri.parse('yuedu://x'));
    final srcHost = src?.host ?? '';
    if (srcHost.isNotEmpty) return srcHost;
    return url.length > 40 ? '${url.substring(0, 40)}…' : url;
  }

  /// 从书源目录页 HTML 解析出「分类书源合辑」列表（标题 + 导入链接）。
  ///
  /// 兼容开源阅读常见页面：每个条目前有 `<h1>/<h2>/<h3>` 标题与 `<em>` 附注，
  /// 导入按钮为 `yuedu://booksource/importonline?src=...` 或直链 `.json/.txt`。
  static List<LegadoCatalogEntry> parseCatalogHtml(String html) {
    final cleaned = html
        .replaceAll(RegExp(r'<script\b[^>]*>.*?</script>', caseSensitive: false, dotAll: true), '')
        .replaceAll(RegExp(r'<style\b[^>]*>.*?</style>', caseSensitive: false, dotAll: true), '');
    final token = RegExp(
      r'''<h[1-4]\b[^>]*>(.*?)</h[1-4]>'''
      r'''|<a\b[^>]*href\s*=\s*(?:"([^"]+)"|'([^']+)')[^>]*>(.*?)</a>'''
      r'''|<em\b[^>]*>(.*?)</em>''',
      caseSensitive: false,
      dotAll: true,
    );
    String plain(String s) {
      final t = s
          .replaceAll(RegExp(r'<[^>]+>'), ' ')
          .replaceAll(RegExp(r'\s+'), ' ')
          .replaceAll('&amp;', '&')
          .replaceAll('&lt;', '<')
          .replaceAll('&gt;', '>')
          .replaceAll('&quot;', '"')
          .replaceAll('&#39;', "'")
          .replaceAll('&apos;', "'")
          .replaceAll('&nbsp;', ' ');
      return t.trim();
    }
    final out = <LegadoCatalogEntry>[];
    final seen = <String>{};
    var heading = '';
    final notes = <String>[];
    for (final m in token.allMatches(cleaned)) {
      if (m.group(1) != null) {
        final h = plain(m.group(1)!);
        if (h.isNotEmpty) {
          heading = h;
          notes.clear();
        }
      } else if (m.group(5) != null) {
        final e = plain(m.group(5)!);
        if (e.isNotEmpty && notes.length < 4) notes.add(e);
      } else {
        final rawHref =
            (m.group(2) ?? m.group(3))?.replaceAll('&amp;', '&').trim() ?? '';
        if (rawHref.isEmpty) continue;
        String? srcUrl;
        final linkUri = Uri.tryParse(rawHref);
        if (linkUri?.scheme == 'yuedu' &&
            linkUri?.host.toLowerCase() == 'booksource') {
          srcUrl = linkUri == null ? null : _srcUri(linkUri)?.toString();
        } else if (rawHref.startsWith('http://') ||
            rawHref.startsWith('https://')) {
          final linkTextRaw = plain(m.group(4) ?? '');
          final path = linkUri?.path.toLowerCase() ?? '';
          if (path.endsWith('.json') ||
              path.endsWith('.txt') ||
              linkTextRaw.contains('导入')) {
            srcUrl = rawHref;
          }
        }
        if (srcUrl == null || !seen.add(srcUrl)) continue;
        final linkText = plain(m.group(4) ?? '');
        final title = heading.isNotEmpty
            ? heading
            : (linkText.isNotEmpty ? linkText : defaultSubscriptionTitle(srcUrl));
        out.add(LegadoCatalogEntry(
          title: title,
          link: rawHref,
          srcUrl: srcUrl,
          note: notes.join(' · '),
        ));
        notes.clear();
      }
    }
    return out;
  }

  /// 拉取订阅源目录页并解析出可选择的书源合辑列表。
  static Future<List<LegadoCatalogEntry>> fetchCatalogEntries(
    String catalogUrl, {
    http.Client? client,
  }) async {
    final uri = Uri.tryParse(catalogUrl.trim());
    if (uri == null ||
        !(uri.scheme == 'http' || uri.scheme == 'https') ||
        uri.host.isEmpty) {
      throw const FormatException('订阅源目录地址无效');
    }
    final ownsClient = client == null;
    final c = client ?? http.Client();
    try {
      final bytes = await _fetchBytes(uri, c);
      String text;
      try {
        text = utf8.decode(bytes);
      } catch (_) {
        text = gbk.decode(bytes);
      }
      return parseCatalogHtml(text);
    } finally {
      if (ownsClient) c.close();
    }
  }

  /// 只导入用户勾选的目录条目，返回去重后的书源列表。
  static Future<List<LegadoBookSource>> importCatalogEntries(
    Iterable<LegadoCatalogEntry> entries, {
    http.Client? client,
    void Function(String)? onProgress,
  }) async {
    final ownsClient = client == null;
    final c = client ?? http.Client();
    final merged = <LegadoBookSource>[];
    final seen = <String>{};
    final list = entries.toList(growable: false);
    var failed = 0;
    try {
      for (var i = 0; i < list.length; i++) {
        final entry = list[i];
        try {
          onProgress?.call('正在导入书源（${i + 1}/${list.length}）：${entry.title}');
          final srcUri =
              Uri.tryParse(entry.srcUrl) ?? _srcUri(Uri.parse(entry.link));
          if (srcUri == null) continue;
          final parsed = parseBytes(await _fetchBytes(srcUri, c));
          for (final s in parsed) {
            final key = '${s.bookSourceName}|${s.bookSourceUrl}';
            if (seen.add(key)) merged.add(s);
          }
        } catch (_) {
          failed++;
        }
      }
      if (merged.isEmpty && failed == list.length && list.isNotEmpty) {
        throw const FormatException('所选书源链接均拉取失败，请稍后重试');
      }
      if (failed > 0) {
        onProgress?.call('其中 $failed 个链接拉取失败，已合并 ${merged.length} 个书源');
      }
      return merged;
    } finally {
      if (ownsClient) c.close();
    }
  }

  /// Fetch and parse Legado book sources from a remote HTTP/HTTPS URL or
  /// an open-source-reader `yuedu://` import link.
  static Future<List<LegadoBookSource>> importFromUrl(
    String rawUrl, {
    http.Client? client,
    void Function(String)? onProgress,
  }) async {
    final trimmed = rawUrl.trim();
    if (isYueduImportLink(trimmed)) {
      return importFromYueduLink(trimmed, client: client, onProgress: onProgress);
    }
    final uri = Uri.tryParse(trimmed);
    if (uri == null ||
        !(uri.scheme == 'http' || uri.scheme == 'https') ||
        uri.host.isEmpty) {
      throw const FormatException('请输入有效的 http/https 或 yuedu:// 书源订阅链接');
    }
    final ownsClient = client == null;
    final c = client ?? http.Client();
    try {
      final parsed = parseBytes(await _fetchBytes(uri, c));
      if (parsed.isEmpty) {
        throw const FormatException('链接内容中未找到有效的 Legado 书源 JSON');
      }
      return parsed;
    } finally {
      if (ownsClient) c.close();
    }
  }

  /// Parse clipboard content: supports raw JSON (single object or array),
  /// an http/https URL, or a `yuedu://` import link.
  static Future<List<LegadoBookSource>> importFromTextOrUrl(
    String rawText, {
    http.Client? client,
    void Function(String)? onProgress,
  }) async {
    final trimmed = rawText.trim();
    if (trimmed.isEmpty) {
      throw const FormatException('内容为空');
    }
    if (isYueduImportLink(trimmed) ||
        trimmed.startsWith('http://') ||
        trimmed.startsWith('https://')) {
      return importFromUrl(trimmed, client: client, onProgress: onProgress);
    }
    final parsed = LegadoBookSource.parseJsonText(trimmed);
    if (parsed.isEmpty) {
      throw const FormatException('未解析到有效的 Legado 书源 JSON');
    }
    return parsed;
  }

  /// Decode a QR code image (PNG/JPEG/WebP/BMP) using pure-Dart `zxing2` and
  /// parse its payload as either raw Legado JSON or a remote subscription URL.
  static String decodeQrImageBytes(Uint8List imageBytes) {
    final decoded = img.decodeImage(imageBytes);
    if (decoded == null) {
      throw const FormatException('无法解析图片文件');
    }
    final pixels = Int32List(decoded.width * decoded.height);
    var idx = 0;
    for (var y = 0; y < decoded.height; y++) {
      for (var x = 0; x < decoded.width; x++) {
        final p = decoded.getPixel(x, y);
        final a = p.a.toInt() & 0xff;
        final r = p.r.toInt() & 0xff;
        final g = p.g.toInt() & 0xff;
        final b = p.b.toInt() & 0xff;
        pixels[idx++] = (a << 24) | (r << 16) | (g << 8) | b;
      }
    }
    final source = RGBLuminanceSource(decoded.width, decoded.height, pixels);
    final bitmap = BinaryBitmap(HybridBinarizer(source));
    final reader = QRCodeReader();
    final result = reader.decode(bitmap);
    return result.text;
  }

  /// Import Legado book sources from a local QR code image file.
  static Future<List<LegadoBookSource>> importFromQrImageFile(
    String imagePath, {
    http.Client? client,
  }) async {
    final bytes = await File(imagePath).readAsBytes();
    final payload = decodeQrImageBytes(bytes);
    return importFromTextOrUrl(payload, client: client);
  }

  /// Format book sources as pretty-printed standard Legado JSON array.
  static String exportToJsonString(
    List<LegadoBookSource> sources, {
    bool pretty = true,
  }) {
    final list = sources.map((s) => s.toJson()).toList(growable: false);
    if (pretty) {
      return const JsonEncoder.withIndent('  ').convert(list);
    }
    return jsonEncode(list);
  }

  /// Build a compact QR-safe string for a single [LegadoBookSource]. Throws
  /// [ArgumentError] if the serialized JSON exceeds QR Version 40 capacity.
  static String buildQrPayload(LegadoBookSource source) {
    final compact = jsonEncode(source.toJson());
    if (utf8.encode(compact).length > maxQrPayloadBytes) {
      throw ArgumentError(
        '该书源 JSON 体积（${utf8.encode(compact).length} B）超出二维码单码容量上限，请改用文件或剪贴板导出。',
      );
    }
    return compact;
  }

  /// Export book sources to a local file path.
  static Future<File> exportToFile(
    List<LegadoBookSource> sources,
    String outputPath,
  ) async {
    final file = File(outputPath);
    await file.parent.create(recursive: true);
    return file.writeAsString(exportToJsonString(sources), flush: true);
  }
}

/// 一条开源阅读订阅源规则（RSS source），指向一个书源目录页。
class LegadoSubscriptionRule {
  const LegadoSubscriptionRule({
    required this.url,
    required this.name,
    required this.catalogUrl,
    this.sourceGroup = '',
    this.ruleArticles = '',
    this.ruleLink = '',
    this.ruleTitle = '',
  });

  final String url;
  final String name;
  final String catalogUrl;
  final String sourceGroup;
  final String ruleArticles;
  final String ruleLink;
  final String ruleTitle;
}

/// 订阅源目录页中的一个书源合辑/分类入口。
class LegadoCatalogEntry {
  const LegadoCatalogEntry({
    required this.title,
    required this.link,
    required this.srcUrl,
    this.note = '',
  });

  final String title;
  final String link;
  final String srcUrl;
  final String note;
}
