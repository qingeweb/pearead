import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';

import 'legado_source_io.dart';
import 'legado_source_store.dart';

/// 一条开源阅读书源订阅（对应阅读 App 的「书源订阅」）。
///
/// 订阅地址可以是 `yuedu://rsssource/importonline?src=...`、`yuedu://booksource/importonline?src=...`
/// 或直接返回 Legado 书源 JSON 的 http/https 链接。
@immutable
class LegadoSubscription {
  const LegadoSubscription({
    required this.url,
    required this.title,
    this.catalogUrl = '',
    this.selectedLinks = const [],
    this.lastUpdatedAt = 0,
    this.lastSourceCount = 0,
    this.lastError = '',
    this.enabled = true,
  });

  final String url;
  final String title;

  /// 开源阅读订阅源规则指向的书源目录页地址；为空表示直链 JSON 订阅。
  final String catalogUrl;

  /// 用户勾选的目录链接（`src` 地址）；更新订阅时只拉取这些链接。
  final List<String> selectedLinks;

  final int lastUpdatedAt;
  final int lastSourceCount;
  final String lastError;
  final bool enabled;

  bool get isRuleSubscription => catalogUrl.isNotEmpty;

  Map<String, dynamic> toJson() => {
        'url': url,
        'title': title,
        if (catalogUrl.isNotEmpty) 'catalogUrl': catalogUrl,
        if (selectedLinks.isNotEmpty) 'selectedLinks': selectedLinks,
        'lastUpdatedAt': lastUpdatedAt,
        'lastSourceCount': lastSourceCount,
        'lastError': lastError,
        'enabled': enabled,
      };

  factory LegadoSubscription.fromJson(Map raw) {
    final selected = raw['selectedLinks'];
    return LegadoSubscription(
      url: raw['url']?.toString() ?? '',
      title: raw['title']?.toString() ?? '',
      catalogUrl: raw['catalogUrl']?.toString() ?? '',
      selectedLinks: selected is List
          ? selected.map((e) => e.toString()).where((e) => e.isNotEmpty).toList(growable: false)
          : const [],
      lastUpdatedAt: (raw['lastUpdatedAt'] as num?)?.toInt() ?? 0,
      lastSourceCount: (raw['lastSourceCount'] as num?)?.toInt() ?? 0,
      lastError: raw['lastError']?.toString() ?? '',
      enabled: raw['enabled'] != false,
    );
  }

  LegadoSubscription copyWith({
    String? title,
    String? catalogUrl,
    List<String>? selectedLinks,
    int? lastUpdatedAt,
    int? lastSourceCount,
    String? lastError,
    bool? enabled,
  }) =>
      LegadoSubscription(
        url: url,
        title: title ?? this.title,
        catalogUrl: catalogUrl ?? this.catalogUrl,
        selectedLinks: selectedLinks ?? this.selectedLinks,
        lastUpdatedAt: lastUpdatedAt ?? this.lastUpdatedAt,
        lastSourceCount: lastSourceCount ?? this.lastSourceCount,
        lastError: lastError ?? this.lastError,
        enabled: enabled ?? this.enabled,
      );
}

/// 持久化保存书源订阅链接，并支持一键拉取/更新对应书源。
class LegadoSubscriptionStore extends ChangeNotifier {
  LegadoSubscriptionStore._();

  static final LegadoSubscriptionStore instance =
      LegadoSubscriptionStore._();

  static const _prefsKey = 'fq_legado_subscriptions_v1';

  final List<LegadoSubscription> _items = [];
  bool _initialized = false;
  bool _importing = false;

  List<LegadoSubscription> get items => List.unmodifiable(_items);
  bool get importing => _importing;

  Future<void> init() async {
    if (_initialized) return;
    _initialized = true;
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getString(_prefsKey);
    if (raw != null && raw.isNotEmpty) {
      try {
        final decoded = jsonDecode(raw);
        if (decoded is List) {
          for (final entry in decoded) {
            if (entry is Map) {
              final sub = LegadoSubscription.fromJson(entry);
              if (sub.url.isNotEmpty) _items.add(sub);
            }
          }
        }
      } catch (_) {
        // 损坏的订阅列表直接视为空，不影响书源导入。
      }
    }
    notifyListeners();
  }

  Future<void> _save() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(
      _prefsKey,
      jsonEncode(_items.map((e) => e.toJson()).toList(growable: false)),
    );
    notifyListeners();
  }

  static String defaultTitleOf(String url) {
    final trimmed = url.trim();
    final uri = Uri.tryParse(trimmed);
    final host = uri?.host ?? '';
    if (host.isNotEmpty) return host;
    return trimmed.length > 40 ? '${trimmed.substring(0, 40)}…' : trimmed;
  }

  /// 添加一条订阅（直接 JSON 链接或 yuedu://rsssource 订阅规则）。
  Future<LegadoSubscription> add(String rawUrl, {String? title}) async {
    final added = await addFromUrl(rawUrl, title: title);
    if (added.isEmpty) {
      throw const FormatException('未识别到可用的书源订阅规则');
    }
    return added.first;
  }

  /// 添加订阅；若入口是 HTML 页面（如 https://dy.miaogongzi.cc/），
  /// 自动提取页面中的 `yuedu://rsssource/importonline?src=...` 订阅规则。
  Future<List<LegadoSubscription>> addFromUrl(
    String rawUrl, {
    String? title,
    http.Client? client,
  }) async {
    await init();
    final url = rawUrl.trim();
    if (url.isEmpty) throw const FormatException('订阅地址不能为空');
    if (!url.startsWith('yuedu://') &&
        !url.startsWith('http://') &&
        !url.startsWith('https://')) {
      throw const FormatException('订阅地址需为 http/https 或 yuedu:// 链接');
    }
    if (LegadoSourceIo.isRssSubscriptionLink(url)) {
      final rule = await LegadoSourceIo.fetchSubscriptionRule(url, client: client);
      return [await addRule(rule, title: title)];
    }
    if (url.startsWith('http://') || url.startsWith('https://')) {
      final ownsClient = client == null;
      final c = client ?? http.Client();
      try {
        final resp = await c
            .get(Uri.parse(url), headers: const {
              'User-Agent':
                  'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36',
            })
            .timeout(const Duration(seconds: 20));
        if (resp.statusCode < 200 || resp.statusCode >= 300) {
          throw HttpException('拉取失败（HTTP ${resp.statusCode}）', uri: Uri.parse(url));
        }
        final body = utf8.decode(resp.bodyBytes, allowMalformed: true);
        if (body.trimLeft().startsWith('<')) {
          final ruleLinks = LegadoSourceIo.extractSubscriptionRuleLinks(body);
          if (ruleLinks.isEmpty) {
            throw const FormatException('页面中未找到开源阅读订阅规则链接');
          }
          final out = <LegadoSubscription>[];
          for (final link in ruleLinks) {
            out.add(await addRule(
              await LegadoSourceIo.fetchSubscriptionRule(link, client: c),
            ));
          }
          return out;
        }
      } finally {
        if (ownsClient) c.close();
      }
    }
    return [await _savePlain(url, title: title)];
  }

  Future<LegadoSubscription> addRule(
    LegadoSubscriptionRule rule, {
    String? title,
  }) async {
    await init();
    return _upsert(LegadoSubscription(
      url: rule.url,
      title: (title?.trim().isNotEmpty == true) ? title!.trim() : rule.name,
      catalogUrl: rule.catalogUrl,
    ));
  }

  Future<LegadoSubscription> _savePlain(String url, {String? title}) async {
    return _upsert(LegadoSubscription(
      url: url,
      title: (title?.trim().isNotEmpty == true)
          ? title!.trim()
          : defaultTitleOf(url),
    ));
  }

  Future<LegadoSubscription> _upsert(LegadoSubscription item) async {
    final existing = _items.indexWhere((e) => e.url == item.url);
    final merged = existing >= 0
        ? item.copyWith(
            selectedLinks: item.selectedLinks.isNotEmpty
                ? item.selectedLinks
                : _items[existing].selectedLinks,
            lastUpdatedAt: _items[existing].lastUpdatedAt,
            lastSourceCount: _items[existing].lastSourceCount,
            lastError: '',
          )
        : item;
    if (existing >= 0) {
      _items[existing] = merged;
    } else {
      _items.add(merged);
    }
    await _save();
    return merged;
  }

  Future<void> setTitle(String url, String title) async {
    await init();
    final idx = _items.indexWhere((e) => e.url == url);
    if (idx < 0) return;
    _items[idx] = _items[idx].copyWith(title: title.trim());
    await _save();
  }

  Future<void> setEnabled(String url, bool enabled) async {
    await init();
    final idx = _items.indexWhere((e) => e.url == url);
    if (idx < 0) return;
    _items[idx] = _items[idx].copyWith(enabled: enabled);
    await _save();
  }

  Future<int> removeAll(Iterable<String> urls) async {
    await init();
    final set = urls.toSet();
    final before = _items.length;
    _items.removeWhere((e) => set.contains(e.url));
    final removed = before - _items.length;
    if (removed > 0) await _save();
    return removed;
  }

  /// 读取订阅源目录页中的书源分类/合辑列表，供用户按需勾选导入。
  Future<List<LegadoCatalogEntry>> fetchEntries(
    LegadoSubscription sub, {
    http.Client? client,
  }) async {
    if (!sub.isRuleSubscription) {
      throw const FormatException('该订阅为直链书源 JSON，无需选择分类');
    }
    return LegadoSourceIo.fetchCatalogEntries(
      sub.catalogUrl,
      client: client,
    );
  }

  /// 只导入订阅中用户勾选的链接，并记住选择供后续「更新」复用。
  Future<int> importSelected(
    LegadoSubscription sub,
    Iterable<String> selectedSrcUrls, {
    void Function(String)? onProgress,
    http.Client? client,
  }) async {
    final entries = await fetchEntries(sub, client: client);
    final wanted = selectedSrcUrls.toSet();
    final chosen = entries
        .where((e) => wanted.contains(e.srcUrl) || wanted.contains(e.link))
        .toList(growable: false);
    if (chosen.isEmpty) return 0;
    _importing = true;
    notifyListeners();
    try {
      final parsed = await LegadoSourceIo.importCatalogEntries(
        chosen,
        onProgress: onProgress,
        client: client,
      );
      final res = await LegadoSourceStore.instance.upsertAll(parsed);
      final idx = _items.indexWhere((e) => e.url == sub.url);
      if (idx >= 0) {
        _items[idx] = _items[idx].copyWith(
          selectedLinks: chosen.map((e) => e.srcUrl).toList(growable: false),
          lastUpdatedAt: DateTime.now().millisecondsSinceEpoch,
          lastSourceCount: res.added + res.updated,
          lastError: '',
        );
        await _save();
      }
      return res.added + res.updated;
    } catch (e) {
      final idx = _items.indexWhere((e) => e.url == sub.url);
      if (idx >= 0) {
        _items[idx] = _items[idx].copyWith(lastError: e.toString());
        await _save();
      }
      rethrow;
    } finally {
      _importing = false;
      notifyListeners();
    }
  }

  /// 拉取一条订阅对应的书源并合并进 [LegadoSourceStore]。
  /// 规则型订阅只导入已勾选的链接；未勾选时返回 0，由界面引导用户选择分类。
  Future<int> refreshOne(
    LegadoSubscription sub, {
    void Function(String)? onProgress,
  }) async {
    if (sub.isRuleSubscription) {
      if (sub.selectedLinks.isEmpty) return 0;
      return importSelected(sub, sub.selectedLinks, onProgress: onProgress);
    }
    _importing = true;
    notifyListeners();
    try {
      final parsed = await LegadoSourceIo.importFromUrl(
        sub.url,
        onProgress: onProgress,
      );
      await LegadoSourceStore.instance.upsertAll(parsed);
      final idx = _items.indexWhere((e) => e.url == sub.url);
      if (idx >= 0) {
        _items[idx] = _items[idx].copyWith(
          lastUpdatedAt: DateTime.now().millisecondsSinceEpoch,
          lastSourceCount: parsed.length,
          lastError: '',
        );
        await _save();
      }
      return parsed.length;
    } catch (e) {
      final idx = _items.indexWhere((e) => e.url == sub.url);
      if (idx >= 0) {
        _items[idx] = _items[idx].copyWith(lastError: e.toString());
        await _save();
      }
      rethrow;
    } finally {
      _importing = false;
      notifyListeners();
    }
  }

  /// 顺序更新所有已启用的订阅，返回 `(成功条数, 书源数, 失败条数)`。
  Future<({int ok, int sources, int failed})> refreshEnabled({
    void Function(String)? onProgress,
  }) async {
    await init();
    var ok = 0, sources = 0, failed = 0;
    for (final sub in List.of(_items)) {
      if (!sub.enabled) continue;
      if (sub.isRuleSubscription && sub.selectedLinks.isEmpty) continue;
      try {
        onProgress?.call('正在更新订阅：${sub.title}');
        sources += await refreshOne(sub, onProgress: onProgress);
        ok++;
      } catch (_) {
        failed++;
      }
    }
    return (ok: ok, sources: sources, failed: failed);
  }
}
