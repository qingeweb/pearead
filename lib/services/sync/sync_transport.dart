import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:xml/xml.dart';
import '../app_log.dart';
import '../platform_channel.dart';
import '../webdav_http_client.dart';
import 'cloud_sync_transport.dart';
import 'sync_document.dart';
import 'sync_worker.dart';

/// Storage only. Merge semantics are independent of the hosting service.
abstract interface class SyncTransport {
  Future<void> prepare();
  Future<List<String>> list();
  Future<Uint8List?> read(String name);
  Future<void> write(String name, Uint8List bytes);
  /// 槽位文件名 -> 最后修改时间（UTC）。不支持的服务返回空 Map，不触发清理。
  Future<Map<String, DateTime>> updatedAt() async => const {};
  /// 槽位文件名 -> 内容指纹（云盘哈希或 ETag）。用于跳过未变化槽位的下载。
  Future<Map<String, String>> fingerprints() async => const {};
  /// 删除指定历史槽位；仅在 updatedAt 提供时间且策略判定安全后调用。
  Future<void> delete(String name) => throw const SyncFailure('当前同步方式不支持清理');
  /// 传输层在 write 返回时已确认远端内容完整，可跳过回读校验。
  /// 默认走保守的逐字节回读；支持原子提交确认的服务可覆写省去往返。
  Future<bool> confirmedWrite(String name, Uint8List bytes) async => false;
  void close();
}

class SyncFailure implements Exception {
  const SyncFailure(this.message);
  final String message;
  @override
  String toString() => message;
}

void checkSlotName(String name) {
  if (!syncSlotPattern.hasMatch(name)) throw const SyncFailure('同步文件名无效');
}

class WebDavSyncTransport implements SyncTransport {
  WebDavSyncTransport(
    String endpoint,
    String username,
    String password, {
    this.allowInsecureTls = false,
  }) : root = Uri.parse(endpoint.endsWith('/') ? endpoint : '$endpoint/'),
       authorization =
           'Basic ${base64Encode(utf8.encode('$username:$password'))}' {
    if (!{'https', 'http'}.contains(root.scheme) ||
        root.host.isEmpty ||
        root.userInfo.isNotEmpty ||
        root.hasQuery ||
        root.hasFragment) {
      throw const SyncFailure('请输入完整的 WebDAV 文件夹地址');
    }
    client = createWebDavHttpClient(root, allowInsecureTls: allowInsecureTls);
  }
  final Uri root;
  final String authorization;
  final bool allowInsecureTls;
  late final HttpClient client;
  /// 一次 PROPFIND 同时取回 ETag 与最后修改时间，供 list/fingerprints/updatedAt 复用。
  Map<String, ({String? etag, DateTime? modified})>? _probeCache;
  Future<({int status, Uint8List bytes})> request(
    String method,
    Uri uri, {
    Uint8List? bytes,
    Map<String, String> headers = const {},
  }) async {
    try {
      final req = await client
          .openUrl(method, uri)
          .timeout(const Duration(seconds: 30));
      // Redirects must never forward a password to a different service.
      req.followRedirects = false;
      req.headers.set(HttpHeaders.authorizationHeader, authorization);
      headers.forEach(req.headers.set);
      if (bytes != null) {
        req.contentLength = bytes.length;
        req.add(bytes);
      }
      final response = await req.close().timeout(const Duration(seconds: 45));
      final data = BytesBuilder(copy: false);
      await for (final chunk in response.timeout(const Duration(seconds: 45))) {
        data.add(chunk);
        if (data.length > syncMaxBytes) throw const SyncFailure('远程文件超过同步大小限制');
      }
      return (status: response.statusCode, bytes: data.takeBytes());
    } on SyncFailure {
      rethrow;
    } on TlsException {
      throw const SyncFailure(
        'WebDAV HTTPS 证书验证失败；如使用内网自签证书，可在同步设置中开启“跳过 HTTPS 证书验证”',
      );
    } catch (_) {
      throw const SyncFailure('WebDAV 连接失败，请检查地址、网络和证书');
    }
  }

  @override
  Future<void> prepare() async {
    // Only create the folder explicitly configured by the user. Do not create
    // arbitrary missing parent paths or touch files outside that folder.
    final r = await request('MKCOL', root);
    if (![200, 201, 204, 405].contains(r.status)) {
      throw SyncFailure('WebDAV 文件夹不可用（HTTP ${r.status}）');
    }
  }

  /// 单次 PROPFIND 同时取回槽位名、ETag 与最后修改时间，避免多轮目录往返。
  Future<Map<String, ({String? etag, DateTime? modified})>> _probe() async {
    final cached = _probeCache;
    if (cached != null) return cached;
    final r = await request(
      'PROPFIND',
      root,
      headers: {'Depth': '1', 'Content-Type': 'application/xml; charset=utf-8'},
      bytes: Uint8List.fromList(
        utf8.encode(
          '<?xml version="1.0"?>'
          '<d:propfind xmlns:d="DAV:"><d:prop>'
          '<d:resourcetype/><d:getetag/><d:getlastmodified/>'
          '</d:prop></d:propfind>',
        ),
      ),
    );
    if (r.status != 207) throw SyncFailure('WebDAV 列表失败（HTTP ${r.status}）');
    final out = <String, ({String? etag, DateTime? modified})>{};
    try {
      final xml = XmlDocument.parse(utf8.decode(r.bytes));
      for (final e in xml.descendants.whereType<XmlElement>().where(
        (e) => e.name.local == 'response' && e.name.namespaceUri == 'DAV:',
      )) {
        String? href, etag, modified;
        for (final child in e.childElements) {
          if (child.name.namespaceUri != 'DAV:') continue;
          if (child.name.local == 'href') {
            href = child.innerText;
          } else if (child.name.local == 'propstat') {
            for (final prop in child.childElements.where(
              (c) => c.name.local == 'prop',
            )) {
              for (final p in prop.childElements) {
                if (p.name.local == 'getetag') etag = p.innerText.trim();
                if (p.name.local == 'getlastmodified') {
                  modified = p.innerText.trim();
                }
              }
            }
          }
        }
        if (href == null) continue;
        final target = root.resolve(href);
        if (target.origin != root.origin) continue;
        final segments = target.pathSegments;
        final name = segments.isEmpty ? '' : segments.last;
        if (!syncSlotPattern.hasMatch(name) ||
            root.resolve(name).path != target.path) {
          continue;
        }
        DateTime? time;
        if (modified != null && modified.isNotEmpty) {
          try {
            time = HttpDate.parse(modified).toUtc();
          } catch (_) {}
        }
        out[name] = (etag: etag, modified: time);
      }
    } catch (_) {
      throw const SyncFailure('WebDAV 返回了无效的文件列表');
    }
    _probeCache = out;
    return out;
  }

  @override
  Future<List<String>> list() async => (await _probe()).keys.toList();

  @override
  Future<Uint8List?> read(String name) async {
    checkSlotName(name);
    final r = await request('GET', root.resolve(name));
    if (r.status == 404) return null;
    if (r.status != 200) throw SyncFailure('WebDAV 读取失败（HTTP ${r.status}）');
    return r.bytes;
  }

  @override
  Future<void> write(String name, Uint8List bytes) async {
    checkSlotName(name);
    final r = await request(
      'PUT',
      root.resolve(name),
      bytes: bytes,
      headers: {'Content-Type': 'application/json; charset=utf-8'},
    );
    if (![200, 201, 204].contains(r.status)) {
      throw SyncFailure('WebDAV 写入失败（HTTP ${r.status}）');
    }
    _probeCache = null;
  }

  @override
  Future<Map<String, String>> fingerprints() async {
    final out = <String, String>{};
    for (final entry in (await _probe()).entries) {
      final fp = entry.value.etag?.isNotEmpty == true
          ? entry.value.etag!
          : entry.value.modified?.toIso8601String();
      if (fp != null && fp.isNotEmpty) out[entry.key] = fp;
    }
    return out;
  }

  @override
  Future<Map<String, DateTime>> updatedAt() async {
    final out = <String, DateTime>{};
    for (final entry in (await _probe()).entries) {
      final time = entry.value.modified;
      if (time != null) out[entry.key] = time;
    }
    return out;
  }

  @override
  Future<void> delete(String name) async {
    checkSlotName(name);
    final r = await request('DELETE', root.resolve(name));
    if (![200, 204].contains(r.status)) {
      throw SyncFailure('WebDAV 删除失败（HTTP ${r.status}）');
    }
    _probeCache = null;
  }

  @override
  Future<bool> confirmedWrite(String name, Uint8List bytes) async => false;

  /// 写入人类可读的同步清单文件（`梨子阅读-设备与备份时间.txt`）。
  ///
  /// 真正的同步槽位文件名 `{device}.a/b.json` 是多端 CRDT 协议的一部分，不能改；
  /// 这个文件只是方便用户在网盘里一眼看清每台设备的标识与最近备份时间，
  /// 不被 list()/SyncExchange 读取，失败也不影响同步。
  Future<void> writeReadableIndex(String text) async {
    try {
      final r = await request(
        'PUT',
        root.resolve(readableIndexFileName),
        bytes: Uint8List.fromList(utf8.encode(text)),
        headers: {'Content-Type': 'text/plain; charset=utf-8'},
      );
      if (![200, 201, 204].contains(r.status)) {
        // Readable index is cosmetic; never fail a sync because of it.
        return;
      }
    } catch (_) {
      // Ignore: the index is informational only.
    }
  }

  @override
  void close() => client.close(force: true);
}

class NativeSyncTransport implements SyncTransport {
  NativeSyncTransport(this.config);
  final Map<String, String> config;
  static const channel = AppMethodChannel('pearead/sync_storage');
  Future<T?> _call<T>(String action, [String? name, Uint8List? bytes]) async {
    if (!Platform.isAndroid) {
      throw const SyncFailure('FTP、FTPS 和 SMB 当前在 Android 端提供');
    }
    try {
      return await channel.invokeMethod<T>(action, {
        ...config,
        'name': ?name,
        'bytes': ?bytes,
      });
    } catch (_) {
      throw const SyncFailure('存储连接失败，请检查地址、账号、目录和权限');
    }
  }

  @override
  Future<void> prepare() async {
    await _call('prepare');
  }

  @override
  Future<List<String>> list() async =>
      (await _call<List>('list') ?? []).cast<String>();
  @override
  Future<Uint8List?> read(String name) {
    checkSlotName(name);
    return _call<Uint8List>('read', name);
  }

  @override
  Future<void> write(String name, Uint8List bytes) async {
    checkSlotName(name);
    await _call('write', name, bytes);
  }

  @override
  Future<Map<String, DateTime>> updatedAt() async => const {};

  @override
  Future<Map<String, String>> fingerprints() async => const {};

  @override
  Future<void> delete(String name) async {
    checkSlotName(name);
    await _call('delete', name);
  }

  @override
  Future<bool> confirmedWrite(String name, Uint8List bytes) async => false;

  @override
  void close() {}
}

/// Both slots are read; incomplete writes fall back to the last valid slot.
/// Each installation writes only its own pair, so concurrent installations
/// cannot overwrite each other even when a server ignores conditional PUT.
/// readRaw 的结果：仅含压缩原始字节，不做解压解码。
class SyncRawRead {
  const SyncRawRead(
    this.toRead,
    this.raw,
    this.unchanged,
    this.obsolete,
    this.failedDownloads,
  );
  final List<String> toRead;
  final Map<String, Uint8List?> raw;
  final Set<String> unchanged;
  final Set<String> obsolete;
  final Set<String> failedDownloads;
}

class SyncExchange {
  SyncExchange(
    this.transport, {
    this.parallelReads = 1,
    this.maxRecentActors = 2,
    this.maxDownloadSlots = 2,
    this.selfActor,
  });
  final SyncTransport transport;

  /// 网络 IO 并发路数；解码仍按序单路执行，避免低配机内存峰值过高。
  final int parallelReads;

  /// 只下载最近活跃的若干台设备（含本机）的最新槽，避免历史安装残留拖慢同步。
  final int maxRecentActors;
  /// 单轮最多下载的槽位数；为每台保留一个备用槽以防最新槽损坏。
  final int maxDownloadSlots;
  /// 本机设备码，确保本机槽始终在读取范围内。
  final String? selfActor;

  /// 本次 readAll 读取到的云端指纹，供调用方复用，避免重复列目录。
  Map<String, String> lastFingerprints = const {};
  /// 本次 readAll 读取到的槽位修改时间，供调用方复用做自动清理。
  Map<String, DateTime> lastSlotTimes = const {};
  /// 本次因指纹未变而跳过下载的槽位，供调用方避免多余写回。
  final Set<String> unchangedSlots = <String>{};
  /// 本次解码确认是旧协议/不兼容格式的槽位，供调用方自动从云端清理。
  final Set<String> obsoleteSlots = <String>{};
  /// 下载失败且重试后仍不可读的槽位；不得写入指纹缓存，下一轮需重新拉取。
  final Set<String> failedDownloads = <String>{};

  /// 按最近活跃时间挑选少量需要读取的槽位。
  ///
  /// 每台设备写出的都是完整合并文档，因此只需读取最近活跃设备的最新槽。
  /// 单槽损坏时由 readAll 的逐槽重试与下一个槽兜底，不再重复下载备用槽。
  /// 没有时间信息时保持原有全量读取，避免误裁无时间元数据的服务。
  List<String> _selectSlots(
    List<String> ordered,
    Map<String, DateTime> times,
  ) {
    if (times.isEmpty || ordered.length <= maxDownloadSlots) return ordered;
    final latestByActor = <String, DateTime>{};
    final slotsByActor = <String, List<String>>{};
    for (final name in ordered) {
      final actor = name.substring(0, 32);
      final time = times[name] ?? DateTime.fromMillisecondsSinceEpoch(0);
      final prev = latestByActor[actor];
      if (prev == null || time.isAfter(prev)) latestByActor[actor] = time;
      (slotsByActor[actor] ??= []).add(name);
    }
    final actors = latestByActor.keys.toList()
      ..sort((a, b) {
        final cmp = latestByActor[b]!.compareTo(latestByActor[a]!);
        return cmp != 0 ? cmp : b.compareTo(a);
      });
    final keep = <String>[];
    for (final actor in actors.take(maxRecentActors)) {
      final slots = slotsByActor[actor]!;
      slots.sort((a, b) =>
          (times[b] ?? DateTime.fromMillisecondsSinceEpoch(0))
              .compareTo(times[a] ?? DateTime.fromMillisecondsSinceEpoch(0)));
      keep.add(slots.first);
    }
    if (selfActor != null &&
        !keep.any((name) => name.startsWith(selfActor!))) {
      final own = slotsByActor[selfActor];
      if (own != null && own.isNotEmpty) {
        own.sort((a, b) =>
            (times[b] ?? DateTime.fromMillisecondsSinceEpoch(0))
                .compareTo(times[a] ?? DateTime.fromMillisecondsSinceEpoch(0)));
        keep.add(own.first);
      }
    }
    return keep.take(maxDownloadSlots).toList();
  }

  /// 只负责列目录、指纹筛选与下载原始槽位字节，不做解压解码。
  /// 主程序把它与 CRDT 合并、指纹、编码融合到一次 worker 调用中，
  /// 避免数 MB 的解码文档反复跨 isolate 深拷贝；readAll 保留旧行为供测试与
  /// 其他调用方使用。
  Future<SyncRawRead> readRaw({
    bool prepare = true,
    Map<String, String>? cachedFingerprints,
    void Function(String phase)? mark,
    void Function(String status)? onStatus,
  }) async {
    if (prepare) {
      onStatus?.call('正在连接云端目录…');
      await transport.prepare();
      mark?.call('prepare');
    }
    onStatus?.call('正在读取云端目录…');
    final names = (await transport.list())
        .where(syncSlotPattern.hasMatch)
        .toSet();
    if (names.length > 128) throw const SyncFailure('同步目录超过 64 台设备，请更换目录');
    final ordered = names.toList();
    final current = await transport.fingerprints();
    final times = await transport.updatedAt();
    lastFingerprints = current;
    lastSlotTimes = times;
    mark?.call('list');
    final selected = _selectSlots(ordered, times);
    // 逐槽比对指纹：只下载内容发生变化的槽，未变槽的内容已在本地合并文档中。
    unchangedSlots.clear();
    obsoleteSlots.clear();
    failedDownloads.clear();
    final cache = cachedFingerprints;
    if (cache != null && cache.isNotEmpty && current.isNotEmpty) {
      for (final name in ordered) {
        final now = current[name];
        if (now != null && now == cache[name]) unchangedSlots.add(name);
      }
    }
    // 选中槽位指纹与上次成功同步完全一致 → 云端快照没有变化，直接复用本地
    // 已持久化的合并文档，省掉每槽「取下载链接 + 下载 + 解压校验」。
    if (selected.isNotEmpty &&
        selected.every(unchangedSlots.contains)) {
      return SyncRawRead(const [], const {}, unchangedSlots, obsoleteSlots, failedDownloads);
    }
    final toRead = selected.where((name) => !unchangedSlots.contains(name)).toList();
    final raw = await downloadRaw(toRead, onStatus: onStatus, retry: false);
    if (toRead.isNotEmpty) {
      final total = toRead.fold<int>(0, (sum, name) => sum + (raw[name]?.length ?? 0));
      AppLog.i('sync', 'downloadSlots=${toRead.length} bytes=$total');
      mark?.call('download');
    }
    return SyncRawRead(toRead, raw, unchangedSlots, obsoleteSlots, failedDownloads);
  }

  Future<Map<String, Uint8List?>> downloadRaw(
    List<String> names, {
    void Function(String status)? onStatus,
    required bool retry,
  }) async {
    final raw = <String, Uint8List?>{};
    final limit = parallelReads.clamp(1, 6);
    onStatus?.call('正在下载云端记录…');
    var downloaded = 0;
    for (var start = 0; start < names.length; start += limit) {
      final batch = names.skip(start).take(limit).toList();
      final results = await Future.wait(
        batch.map((name) async {
          try {
            return await transport.read(name);
          } on CloudTransientFailure catch (e) {
            AppLog.w('sync', '${retry ? 'slotDownloadRetryFailed' : 'slotDownloadFailed'} $name: ${e.message}');
            failedDownloads.add(name);
            return null;
          }
        }),
      );
      for (var i = 0; i < batch.length; i++) {
        raw[batch[i]] = results[i];
      }
      downloaded += batch.length;
      if (names.length > limit) {
        onStatus?.call('正在下载云端记录（$downloaded/${names.length}）…');
      }
    }
    return raw;
  }

  Future<Map<String, SyncSlot>> readAll({
    bool prepare = true,
    Map<String, String>? cachedFingerprints,
    void Function(String phase)? mark,
    void Function(String status)? onStatus,
  }) async {
    final rawRead = await readRaw(
      prepare: prepare,
      cachedFingerprints: cachedFingerprints,
      mark: mark,
      onStatus: onStatus,
    );
    final toRead = rawRead.toRead;
    final raw = rawRead.raw;
    if (toRead.isEmpty) return const {};
    // 解压 + JSON 解析 + SHA-256 校验放到常驻后台 worker，避免低配机同步时界面卡死。
    onStatus?.call('正在解析云端记录…');
    final decoded = await SyncWorker.instance
        .run<({Map<String, SyncSlot> slots, Set<String> failed,
          Map<String, String> reasons})>(
      DecodeSlotsWork(toRead, raw),
    );
    mark?.call('decode');
    // 旧协议格式不兼容的槽内容完整，重下无意义，直接标记待清理。
    for (final entry in decoded.reasons.entries) {
      if (entry.value.startsWith('incompatible:')) {
        obsoleteSlots.add(entry.key);
      }
    }
    // OSS 偶发返回截断或损坏的快照时，重新取下载链接再试一轮。
    final retryNames = decoded.reasons.keys
        .where((name) => !obsoleteSlots.contains(name))
        .toList();
    if (retryNames.isNotEmpty) {
      final retryRaw = await downloadRaw(retryNames, retry: true);
      final retry = await SyncWorker.instance
          .run<({Map<String, SyncSlot> slots, Set<String> failed,
            Map<String, String> reasons})>(
        DecodeSlotsWork(retryNames, retryRaw),
      );
      for (final entry in retry.slots.entries) {
        if ((decoded.slots[entry.key]?.sequence ?? 0) < entry.value.sequence) {
          decoded.slots[entry.key] = entry.value;
        }
      }
      for (final entry in retry.reasons.entries) {
        if (entry.value.startsWith('incompatible:')) {
          obsoleteSlots.add(entry.key);
        }
      }
      decoded.reasons.removeWhere((name, _) => !retry.reasons.containsKey(name));
      mark?.call('decodeRetry');
    }
    // 重试后仍不可读的槽只记原因并跳过，不让整轮同步停摆；本机已合并的数据保留。
    if (decoded.reasons.isNotEmpty) {
      AppLog.w('sync', 'slotDecodeSkipped ${decoded.reasons}');
    }
    return decoded.slots;
  }

  Future<void> publish(SyncSlot slot, {Uint8List? encodedBytes}) async {
    final Uint8List bytes = encodedBytes ??
        await SyncWorker.instance.run<Uint8List>(EncodeSlotWork(slot));
    await transport.write(slot.filename, bytes);
    if (await transport.confirmedWrite(slot.filename, bytes)) return;
    // Some cloud lists/download links briefly expose the prior committed
    // version. Retry reads only; never resend a write or accept stale bytes.
    bool matches(Uint8List? actual) {
      if (actual == null || actual.length != bytes.length) return false;
      for (var i = 0; i < bytes.length; i++) {
        if (bytes[i] != actual[i]) return false;
      }
      return true;
    }

    for (var attempt = 0; attempt < 5; attempt++) {
      if (matches(await transport.read(slot.filename))) return;
      if (attempt < 4) {
        await Future<void>.delayed(const Duration(milliseconds: 500));
      }
    }
    throw const SyncFailure('写入后校验失败，保留待同步状态');
  }
}
