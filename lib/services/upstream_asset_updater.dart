import 'dart:convert';
import 'dart:ffi' as ffi;
import 'dart:io';

import 'package:archive/archive.dart';
import 'package:crypto/crypto.dart';
import 'package:file_selector/file_selector.dart';
import 'package:http/http.dart' as http;
import 'package:path_provider/path_provider.dart';

import 'core_library_binary.dart';
import 'core_library_manager.dart';
import 'plugin_manager.dart';

/// 当前 APK 内置的核心库版本（对应上游 ui70/novel-core 的 core-v 标签）。
const kBundledCoreVersion = '1.0.209+225';
const kCoreReleasesApi =
    'https://api.github.com/repos/ui70/novel-core/releases?per_page=10';
const kPluginDirectoryApi =
    'https://api.github.com/repos/ch6vip/novel-sound/contents/assets/plugins';

/// 国内访问 GitHub 的镜像通道；按顺序尝试，失败自动切换。
class UpstreamMirror {
  const UpstreamMirror(this.label, this.prefix);

  final String label;
  final String prefix;

  String rewrite(String url) {
    if (prefix.isEmpty) return url;
    final isGithub = url.startsWith('https://github.com/') ||
        url.startsWith('https://raw.githubusercontent.com/') ||
        url.startsWith('https://api.github.com/');
    return isGithub ? '$prefix$url' : url;
  }
}

const List<UpstreamMirror> kDefaultUpstreamMirrors = [
  UpstreamMirror('gh-proxy.com', 'https://gh-proxy.com/'),
  UpstreamMirror('ghproxy.cn', 'https://ghproxy.cn/'),
  UpstreamMirror('直连 GitHub', ''),
];

enum UpstreamAssetKind { core, plugin }

class UpstreamAssetCandidate {
  const UpstreamAssetCandidate({
    required this.kind,
    required this.id,
    required this.name,
    required this.version,
    required this.currentVersion,
    required this.url,
    this.sha256,
    this.mirrorLabel = '',
  });

  final UpstreamAssetKind kind;
  final String id;
  final String name;
  final String version;
  final String currentVersion;
  final String url;
  final String? sha256;
  final String mirrorLabel;

  String get summary => '$name  v$currentVersion → v$version';
}

class UpstreamUpdateCheck {
  const UpstreamUpdateCheck({
    required this.candidates,
    required this.mirrorLabel,
    this.note = '',
  });

  final List<UpstreamAssetCandidate> candidates;
  final String mirrorLabel;
  final String note;

  bool get isEmpty => candidates.isEmpty;
}

class UpstreamAssetInstallResult {
  const UpstreamAssetInstallResult({
    required this.candidate,
    required this.mirrorLabel,
    required this.requiresRestart,
  });

  final UpstreamAssetCandidate candidate;
  final String mirrorLabel;
  final bool requiresRestart;
}

/// 检查并更新内置核心库与官方 WASM 插件；网络请求走镜像优先 + SHA-256 校验。
class UpstreamAssetUpdater {
  UpstreamAssetUpdater({
    List<UpstreamMirror>? mirrors,
    http.Client? httpClient,
  }) : _mirrors = mirrors ?? kDefaultUpstreamMirrors,
       _client = httpClient ?? http.Client();

  final List<UpstreamMirror> _mirrors;
  final http.Client _client;

  static String sha256Hex(List<int> bytes) =>
      sha256.convert(bytes).toString();

  /// 解析上游 release 列表，返回最新 core-v 版本与其 SHA256SUMS 映射。
  static Map<String, String> parseSha256Sums(String text) {
    final result = <String, String>{};
    for (final line in const LineSplitter().convert(text)) {
      final m = RegExp(r'^([0-9a-fA-F]{64})\s+\*?(\S+)$').firstMatch(line.trim());
      if (m != null) result[m.group(2)!] = m.group(1)!.toLowerCase();
    }
    return result;
  }

  static String? coreAssetName(CoreLibraryTarget target, String version) {
    final abi = switch (target) {
      CoreLibraryTarget.androidArmv7 => 'android-armv7',
      CoreLibraryTarget.androidArm64 => 'android-arm64',
      _ => null,
    };
    if (abi == null) return null;
    return 'fqapi_core-$version-$abi.so';
  }

  /// 读取上游插件 ZIP 内的 manifest.json 版本（不安装）。
  static String? pluginVersionFromZip(List<int> bytes) {
    try {
      final archive = ZipDecoder().decodeBytes(bytes);
      final entry = archive.findFile('manifest.json');
      if (entry == null) return null;
      final map = jsonDecode(utf8.decode(entry.content as List<int>))
          as Map<String, dynamic>;
      return map['version']?.toString();
    } catch (_) {
      return null;
    }
  }

  Future<UpstreamUpdateCheck> check({
    CoreLibraryTarget? target,
    String? installedCoreVersion,
    String? customPluginManifestUrl,
  }) async {
    final coreTarget = target ?? _currentCoreTarget();
    final notes = <String>[];
    final candidates = <UpstreamAssetCandidate>[];
    String mirrorLabel = _mirrors.first.label;

    // 1) 核心库：上游 core-v* release + SHA256SUMS
    try {
      final api = await _getFirstWorking(kCoreReleasesApi);
      mirrorLabel = api.mirror;
      final releases = jsonDecode(api.body) as List<dynamic>;
      final coreReleases = releases
          .where((r) => (r['tag_name'] as String? ?? '').startsWith('core-v'))
          .toList();
      if (coreReleases.isNotEmpty) {
        coreReleases.sort(
          (a, b) => comparePluginSemver(
            (a['tag_name'] as String).replaceFirst('core-v', ''),
            (b['tag_name'] as String).replaceFirst('core-v', ''),
          ),
        );
        final latest = coreReleases.first as Map<String, dynamic>;
        final version = (latest['tag_name'] as String).replaceFirst('core-v', '');
        final current = installedCoreVersion ?? kBundledCoreVersion;
        final assetName = coreAssetName(coreTarget, version);
        final assets = (latest['assets'] as List<dynamic>?)
                ?.cast<Map<String, dynamic>>() ??
            const [];
        final asset = assets.cast<Map<String, dynamic>>().firstWhere(
              (a) => a['name'] == assetName,
              orElse: () => const <String, dynamic>{},
            );
        if (assetName == null || asset.isEmpty) {
          notes.add('上游最新核心 v$version 暂无当前设备 ABI（$coreTarget）产物');
        } else if (comparePluginSemver(version, current) > 0) {
          final sumsAsset = assets.cast<Map<String, dynamic>>().firstWhere(
                (a) => a['name'] == 'SHA256SUMS',
                orElse: () => const <String, dynamic>{},
              );
          String? expectedSha;
          if (sumsAsset.isNotEmpty) {
            try {
              final sums = await _getFirstWorking(
                sumsAsset['browser_download_url'] as String,
              );
              expectedSha = parseSha256Sums(sums.body)[assetName];
            } catch (_) {
              notes.add('SHA256SUMS 获取失败，将跳过摘要校验');
            }
          }
          candidates.add(
            UpstreamAssetCandidate(
              kind: UpstreamAssetKind.core,
              id: 'core',
              name: '内置核心库',
              version: version,
              currentVersion: current,
              url: asset['browser_download_url'] as String,
              sha256: expectedSha,
              mirrorLabel: mirrorLabel,
            ),
          );
        }
      }
    } catch (e) {
      notes.add('核心库检查失败：$e');
    }

    // 2) 官方插件：优先读可选清单，其次尝试上游仓库 assets/plugins 目录
    try {
      final plugins = await _fetchPluginCandidates(
        customPluginManifestUrl,
        mirrorLabel,
      );
      candidates.addAll(plugins);
      if (plugins.isEmpty && customPluginManifestUrl == null) {
        notes.add('上游仓库当前未单独发布官方插件 ZIP，已安装的内置插件保持随 APK 更新');
      }
    } catch (e) {
      notes.add('插件检查失败：$e');
    }

    return UpstreamUpdateCheck(
      candidates: candidates,
      mirrorLabel: mirrorLabel,
      note: notes.join('；'),
    );
  }

  Future<List<UpstreamAssetCandidate>> _fetchPluginCandidates(
    String? customManifestUrl,
    String fallbackMirror,
  ) async {
    final manager = PluginManager.instance;
    await manager.init();
    final found = <UpstreamAssetCandidate>[];

    if (customManifestUrl != null && customManifestUrl.trim().isNotEmpty) {
      final resp = await _getFirstWorking(customManifestUrl.trim());
      final decoded = jsonDecode(resp.body);
      final entries = decoded is List
          ? decoded
          : (decoded is Map && decoded['plugins'] is List
              ? decoded['plugins'] as List<dynamic>
              : const <dynamic>[]);
      for (final raw in entries) {
        if (raw is! Map) continue;
        final id = (raw['id'] ?? '').toString();
        final version = (raw['version'] ?? '').toString();
        final url = (raw['url'] ?? '').toString();
        final installed = manager.findById(id);
        if (id.isEmpty || version.isEmpty || url.isEmpty) continue;
        if (installed == null ||
            comparePluginSemver(version, installed.version) > 0) {
          found.add(
            UpstreamAssetCandidate(
              kind: UpstreamAssetKind.plugin,
              id: id,
              name: (raw['name'] ?? installed?.name ?? id).toString(),
              version: version,
              currentVersion: installed?.version ?? '未安装',
              url: url,
              sha256: (raw['sha256'] as String?)?.toLowerCase(),
              mirrorLabel: resp.mirror,
            ),
          );
        }
      }
      return found;
    }

    final resp = await _getFirstWorkingResponse(kPluginDirectoryApi);
    if (resp.response.statusCode == 404) return const [];
    final entries = jsonDecode(resp.response.body) as List<dynamic>;
    for (final raw in entries) {
      if (raw is! Map) continue;
      final name = (raw['name'] ?? '').toString();
      final url = (raw['download_url'] ?? '').toString();
      if (!name.endsWith('.zip') || url.isEmpty) continue;
      final fetched = await _getFirstWorkingResponse(url);
      final version = pluginVersionFromZip(fetched.response.bodyBytes);
      if (version == null) continue;
      final id = name.replaceFirst(RegExp(r'\.zip$'), '');
      final installed = manager.findById(id);
      if (installed != null && comparePluginSemver(version, installed.version) <= 0) {
        continue;
      }
      found.add(
        UpstreamAssetCandidate(
          kind: UpstreamAssetKind.plugin,
          id: id,
          name: installed?.name ?? name,
          version: version,
          currentVersion: installed?.version ?? '未安装',
          url: url,
          mirrorLabel: fetched.mirror,
        ),
      );
    }
    return found;
  }

  /// 下载、校验并安装指定更新项；核心库需要重启进程后生效。
  Future<UpstreamAssetInstallResult> install(
    UpstreamAssetCandidate candidate, {
    void Function(String mirror)? onMirrorTry,
  }) async {
    http.Response? ok;
    String usedMirror = candidate.mirrorLabel;
    Object? lastError;
    for (final mirror in _mirrors) {
      onMirrorTry?.call(mirror.label);
      try {
        final url = mirror.rewrite(candidate.url);
        final resp = await _client
            .get(Uri.parse(url))
            .timeout(const Duration(seconds: 25));
        if (resp.statusCode != 200) {
          throw HttpException('HTTP ${resp.statusCode}', uri: Uri.parse(url));
        }
        if (candidate.sha256 != null &&
            candidate.sha256!.isNotEmpty &&
            sha256Hex(resp.bodyBytes) != candidate.sha256!.toLowerCase()) {
          throw const FormatException('SHA-256 校验失败，已拒绝安装');
        }
        ok = resp;
        usedMirror = mirror.label;
        break;
      } catch (e) {
        lastError = e;
      }
    }
    if (ok == null) {
      throw StateError('所有镜像均下载失败：${candidate.name}（$lastError）');
    }

    final tempDir = await getTemporaryDirectory();
    final ext = candidate.kind == UpstreamAssetKind.plugin ? 'zip' : 'so';
    final file = File(
      '${tempDir.path}/upstream-${candidate.id}-${DateTime.now().microsecondsSinceEpoch}.$ext',
    );
    try {
      await file.writeAsBytes(ok.bodyBytes);
      if (candidate.kind == UpstreamAssetKind.plugin) {
        await PluginManager.instance.installZip(file.path);
        return UpstreamAssetInstallResult(
          candidate: candidate,
          mirrorLabel: usedMirror,
          requiresRestart: false,
        );
      }
      await CoreLibraryManager.instance.importCoreFile(XFile(file.path));
      return UpstreamAssetInstallResult(
        candidate: candidate,
        mirrorLabel: usedMirror,
        requiresRestart: true,
      );
    } finally {
      if (await file.exists()) {
        try {
          await file.delete();
        } catch (_) {}
      }
    }
  }

  Future<({String body, String mirror})> _getFirstWorking(
    String url, {
    Duration timeout = const Duration(seconds: 10),
  }) async {
    final fetched = await _getFirstWorkingResponse(url, timeout: timeout);
    return (body: fetched.response.body, mirror: fetched.mirror);
  }

  Future<({http.Response response, String mirror})> _getFirstWorkingResponse(
    String url, {
    Duration timeout = const Duration(seconds: 10),
  }) async {
    Object? lastError;
    for (final mirror in _mirrors) {
      try {
        final resolved = mirror.rewrite(url);
        final resp = await _client
            .get(Uri.parse(resolved))
            .timeout(timeout);
        // 404 是上游明确「资源不存在」，无需再试其他镜像（避免 404 等待 ×3）。
        if (resp.statusCode == 404) {
          return (response: resp, mirror: mirror.label);
        }
        if (resp.statusCode != 200) {
          throw HttpException('HTTP ${resp.statusCode}', uri: Uri.parse(resolved));
        }
        return (response: resp, mirror: mirror.label);
      } catch (e) {
        lastError = e;
      }
    }
    throw StateError('全部镜像请求失败：$url（$lastError）');
  }

  CoreLibraryTarget _currentCoreTarget() {
    if (Platform.isAndroid) {
      return switch (ffi.Abi.current()) {
        ffi.Abi.androidArm => CoreLibraryTarget.androidArmv7,
        ffi.Abi.androidArm64 => CoreLibraryTarget.androidArm64,
        _ => throw const CoreLibraryImportException(
          CoreLibraryImportFailure.unsupportedPlatform,
        ),
      };
    }
    throw const CoreLibraryImportException(
      CoreLibraryImportFailure.unsupportedPlatform,
    );
  }
}
