import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';

import 'package:flutter/services.dart';
import 'package:path_provider/path_provider.dart';

import 'app_log.dart';
import 'lan_web_transfer_service.dart';
import 'logging/log_export.dart';
import 'sync/local_folder_transport.dart';
import 'sync/multi_device_sync_service.dart';

/// 局域网设备间同步端口与 UDP 发现端口（双端共用同一协议）。
const int lanSyncPort = 47620;
const int lanDiscoveryPort = 47621;
const String lanSyncWebDavPath = '/pearead/';

String? _cachedLanDeviceName;

/// 已知机型代号到常见设备名的映射；其余设备直接使用系统型号名，
/// 保证任意安装后打开局域网同步都能显示对端设备名称。
String friendlyLanDeviceName(String raw) {
  final trimmed = raw.trim();
  final withoutBrand = trimmed.replaceFirst(
    RegExp(
      r'^(Xiaomi|Redmi|Onyx|HUAWEI|OPPO|vivo|samsung)\s+',
      caseSensitive: false,
    ),
    '',
  );
  final lower = trimmed.toLowerCase();
  if (lower.contains('23054ra19c') || lower.contains('note 12t pro')) {
    return 'Redmi Note 12T Pro';
  }
  if (lower.contains('24031pn0dc') ||
      lower.contains('14 ultra') ||
      lower.contains('14ultra')) {
    return '小米14Ultra';
  }
  if (lower.contains('jdread')) return 'JDRead';
  final display = withoutBrand.isEmpty ? trimmed : withoutBrand;
  return display.isEmpty ? '梨子阅读' : display;
}

Future<String> lanDeviceName() async {
  final cached = _cachedLanDeviceName;
  if (cached != null) return cached;
  String raw = '';
  try {
    final env = await const MethodChannel('pearead/native_player')
        .invokeMapMethod<String, dynamic>('getDiagnosticEnvironment');
    final model = env?['model'];
    if (model is String) raw = model;
  } catch (_) {}
  final name = friendlyLanDeviceName(raw);
  _cachedLanDeviceName = name;
  return name;
}

class LanSyncStatus {
  const LanSyncStatus({
    required this.running,
    this.address,
    this.port,
    this.code,
    this.directory,
    this.error,
  });

  final bool running;
  final String? address;
  final int? port;
  final String? code;
  final String? directory;
  final String? error;

  String get endpoint => running && address != null
      ? 'http://$address:$port$lanSyncWebDavPath'
      : '';

  LanSyncStatus copyWith({
    bool? running,
    String? address,
    int? port,
    String? code,
    String? directory,
    String? error,
  }) =>
      LanSyncStatus(
        running: running ?? this.running,
        address: address ?? this.address,
        port: port ?? this.port,
        code: code ?? this.code,
        directory: directory ?? this.directory,
        error: error ?? this.error,
      );
}

class LanPeerInfo {
  const LanPeerInfo({
    required this.name,
    required this.address,
    required this.port,
    this.id = '',
    this.kind = 'pearead',
    this.model = '',
  });

  final String name;
  final String address;
  final int port;
  /// 对端 8 位同步设备码；界面只用短码区分设备，不展示具体型号。
  final String id;
  final String kind;
  /// 仅用于内部识别与诊断，不展示在界面。
  final String model;

  /// 界面显示名：优先展示对端设备名称；旧版未广播名称时才回退短码。
  String get label {
    final base = name == '局域网设备' ? '梨子阅读' : name;
    return base == '梨子阅读' && id.isNotEmpty ? '$base · $id' : base;
  }

  String get endpoint => 'http://$address:$port$lanSyncWebDavPath';

  factory LanPeerInfo.fromJson(Map<String, dynamic> json) {
    final id = (json['id'] ?? '').toString();
    final rawName = (json['name'] ?? '局域网设备').toString();
    return LanPeerInfo(
      name: rawName,
      address: (json['address'] ?? '').toString(),
      port: (json['port'] is num ? (json['port'] as num).toInt() : lanSyncPort),
      id: id,
      kind: (json['kind'] ?? 'pearead').toString(),
      model: (json['model'] ?? '').toString(),
    );
  }
}

/// 同一 WiFi 下设备互相同步的轻量 WebDAV 兼容服务端。
///
/// 只绑定私有 IPv4 地址，使用 6 位配对码做 Basic 认证；对端可直接用现有
/// WebDAV 传输读写 CRDT 槽位，因此主程序↔主程序、lite↔主程序、lite↔lite
/// 均使用同一套格式与合并逻辑，不改动云盘配置。
class LanSyncServer {
  LanSyncServer._();
  static final instance = LanSyncServer._();

  static const _discoverMagic = 'PEAREAD_LAN_DISCOVER_V1';
  static final RegExp _slotName = RegExp(r'^[A-Za-z0-9_.-]+\.(json|bin)$');

  HttpServer? _server;
  RawDatagramSocket? _discovery;
  Timer? _mergeTimer;
  Timer? _refreshTimer;
  bool _merging = false;
  LanSyncStatus _status = const LanSyncStatus(running: false);
  int _port = lanSyncPort;
  Directory? _dir;

  LanSyncStatus get status => _status;

  void _emit(LanSyncStatus next) {
    _status = next;
    onStatus?.call(next);
  }

  void Function(LanSyncStatus)? onStatus;

  Future<void> start({String? deviceName}) async {
    if (_server != null) return;
    final interfaces = await LanWebInterface.discover();
    if (interfaces.isEmpty) {
      _emit(const LanSyncStatus(running: false, error: '未找到可用的局域网接口'));
      return;
    }
    final iface = interfaces.first;
    final docs = await getApplicationDocumentsDirectory();
    final dir = Directory('${docs.path}${Platform.pathSeparator}lan_sync');
    await dir.create(recursive: true);
    _dir = dir;
    final code = (100000 + Random().nextInt(900000)).toString();
    final name = deviceName ?? await lanDeviceName();
    try {
      HttpServer? bound;
      var port = lanSyncPort;
      for (var attempt = 0; attempt < 5; attempt++) {
        try {
          bound = await HttpServer.bind(iface.address, port);
          break;
        } catch (_) {
          port++;
        }
      }
      if (bound == null) throw const SocketException('端口不可用');
      final server = bound;
      _port = port;
      server.autoCompress = false;
      _server = server;
      server.listen((req) => _handle(req).catchError((Object e) {
        _safeJson(req.response, 500, {'error': e.toString()});
      }));
      try {
        final udp = await RawDatagramSocket.bind(InternetAddress.anyIPv4, lanDiscoveryPort);
        udp.broadcastEnabled = true;
        udp.listen((event) {
          if (event != RawSocketEvent.read) return;
          final datagram = udp.receive();
          if (datagram == null) return;
          final text = utf8.decode(datagram.data, allowMalformed: true);
          if (!text.contains(_discoverMagic)) return;
          final reply = utf8.encode(jsonEncode({
            'magic': 'PEAREAD_LAN_REPLY_V1',
            'name': name,
            'id': MultiDeviceSyncService.instance.deviceCode,
            'address': iface.address.address,
            'port': _port,
            'kind': 'main',
            'model': name,
          }));
          udp.send(reply, datagram.address, datagram.port);
        });
        _discovery = udp;
      } catch (_) {
        // UDP 发现不可用时仍可通过手动输入地址连接。
      }
      _refreshTimer = Timer.periodic(const Duration(seconds: 20), (_) {
        unawaited(mergeFromLanFolder());
      });
      _emit(LanSyncStatus(
        running: true,
        address: iface.address.address,
        port: _port,
        code: code,
        directory: dir.path,
      ));
      unawaited(mergeFromLanFolder());
    } catch (e) {
      await stop();
      _emit(LanSyncStatus(running: false, error: '无法启动局域网服务：$e'));
    }
  }

  Future<void> stop({String? reason}) async {
    _mergeTimer?.cancel();
    _mergeTimer = null;
    _refreshTimer?.cancel();
    _refreshTimer = null;
    final s = _server;
    _server = null;
    if (s != null) await s.close(force: true);
    final udp = _discovery;
    _discovery = null;
    udp?.close();
    _dir = null;
    _emit(LanSyncStatus(running: false, error: reason));
  }

  bool _authorized(HttpRequest req) {
    final code = _status.code;
    if (code == null) return false;
    final header = req.headers.value(HttpHeaders.authorizationHeader) ?? '';
    if (!header.startsWith('Basic ')) return false;
    try {
      final decoded = utf8.decode(base64Decode(header.substring(6).trim()));
      final sep = decoded.indexOf(':');
      if (sep < 0) return false;
      return decoded.substring(0, sep) == 'pearead' &&
          decoded.substring(sep + 1) == code;
    } catch (_) {
      return false;
    }
  }

  Future<void> _handle(HttpRequest req) async {
    // Dart HttpServer 默认 keep-alive；PROPFIND/MKCOL 等请求可能带 XML 请求体，
    // 未排空会让残留字节被当成下一条请求头，导致同一 TCP 连接上的后续请求错位。
    if (req.method.toUpperCase() != 'PUT') {
      await _drainRequest(req);
    }
    if (!_authorized(req)) {
      req.response.headers.set(HttpHeaders.wwwAuthenticateHeader, 'Basic realm="pearead"');
      await _safeJson(req.response, 401, {'error': '配对码不正确'});
      return;
    }
    final path = req.uri.path;
    // 只读调试日志接口：复用配对码鉴权，不暴露任何写入或路径穿越能力。
    if (path == '${lanSyncWebDavPath}logs' ||
        path == '${lanSyncWebDavPath}logs/full') {
      await _serveLogs(req, full: path.endsWith('/full'));
      return;
    }
    if (!path.startsWith(lanSyncWebDavPath) &&
        path != lanSyncWebDavPath.substring(0, lanSyncWebDavPath.length - 1) &&
        path != '/') {
      await _safeJson(req.response, 404, {'error': '路径不存在'});
      return;
    }
    final method = req.method.toUpperCase();
    if (method == 'MKCOL') {
      await _dir?.create(recursive: true);
      req.response.statusCode = 201;
      await req.response.close();
      return;
    }
    if (method == 'PROPFIND') {
      await _propfind(req);
      return;
    }
    final tail = path.startsWith(lanSyncWebDavPath)
        ? path.substring(lanSyncWebDavPath.length)
        : '';
    if (tail.isEmpty || !_slotName.hasMatch(tail) || tail.contains('..')) {
      await _safeJson(req.response, 404, {'error': '文件不存在'});
      return;
    }
    final file = File('${_dir!.path}${Platform.pathSeparator}$tail');
    if (method == 'GET' || method == 'HEAD') {
      if (!await file.exists()) {
        await _safeJson(req.response, 404, {'error': '文件不存在'});
        return;
      }
      final st = await file.stat();
      final etag = _etag(st);
      req.response.statusCode = 200;
      req.response.headers.set(HttpHeaders.contentTypeHeader, 'application/octet-stream');
      req.response.headers.set(HttpHeaders.etagHeader, etag);
      req.response.headers.set(HttpHeaders.contentLengthHeader, st.size);
      req.response.headers.set('DA-Last-Modified', HttpDate.format(st.modified.toUtc()));
      if (method == 'HEAD') {
        await req.response.close();
        return;
      }
      await req.response.addStream(file.openRead());
      await req.response.close();
      return;
    }
    if (method == 'PUT') {
      final bytes = await _readBounded(req, 32 * 1024 * 1024);
      if (bytes == null) {
        await _safeJson(req.response, 413, {'error': '同步文件超过 32MB 上限'});
        return;
      }
      await _dir!.create(recursive: true);
      final tmp = File('${file.path}.tmp');
      await tmp.writeAsBytes(bytes, flush: true);
      if (await file.exists()) await file.delete();
      await tmp.rename(file.path);
      final st = await tmp.stat();
      req.response.statusCode = 201;
      req.response.headers.set(HttpHeaders.etagHeader, _etag(st));
      await req.response.close();
      _scheduleMerge();
      return;
    }
    if (method == 'DELETE') {
      if (await file.exists()) await file.delete();
      req.response.statusCode = 204;
      await req.response.close();
      return;
    }
    await _safeJson(req.response, 405, {'error': '不支持的方法'});
  }

  /// GET /pearead/logs[?lines=N] 或 /pearead/logs/full：
  /// 只读返回与「导出全部日志」一致的应用 + 核心日志文本，需配对码。
  static const int _maxLogResponseBytes = 8 * 1024 * 1024;

  Future<void> _serveLogs(HttpRequest req, {required bool full}) async {
    final method = req.method.toUpperCase();
    if (method != 'GET' && method != 'HEAD') {
      await _safeJson(req.response, 405, {'error': '只读接口，仅支持 GET'});
      return;
    }
    try {
      final rustEntries = await RustLogSource.readEntries();
      final snapshot = CombinedLogExportSnapshot(
        appEntries: AppLog.instance.entries,
        rustEntries: rustEntries,
        time: DateTime.now(),
      );
      var text = snapshot.text;
      final linesParam = req.uri.queryParameters['lines'];
      if (!full && linesParam != null) {
        final requested = int.tryParse(linesParam);
        if (requested != null && requested > 0) {
          final lines = text.split('\n');
          if (lines.length > requested) {
            text = lines.sublist(lines.length - requested).join('\n');
          }
        }
      }
      var bytes = utf8.encode(text);
      var truncated = false;
      if (bytes.length > _maxLogResponseBytes) {
        bytes = bytes.sublist(bytes.length - _maxLogResponseBytes);
        truncated = true;
      }
      req.response.statusCode = 200;
      req.response.headers.set(
        HttpHeaders.contentTypeHeader, 'text/plain; charset=utf-8',
      );
      req.response.headers.set(HttpHeaders.contentLengthHeader, bytes.length);
      req.response.headers.set('Cache-Control', 'no-store');
      if (truncated) req.response.headers.set('X-Log-Truncated', 'tail');
      if (method == 'HEAD') {
        await req.response.close();
        return;
      }
      req.response.add(bytes);
      await req.response.close();
    } catch (_) {
      await _safeJson(req.response, 500, {'error': '读取日志失败'});
    }
  }

  Future<void> _propfind(HttpRequest req) async {
    final buf = StringBuffer('<?xml version="1.0" encoding="utf-8"?>'
        '<d:multistatus xmlns:d="DAV:">');
    buf.write('<d:response><d:href>$lanSyncWebDavPath</d:href>'
        '<d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype>'
        '</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>');
    if (await _dir!.exists()) {
      await for (final entity in _dir!.list()) {
        if (entity is! File) continue;
        final name = entity.uri.pathSegments.last;
        if (!_slotName.hasMatch(name)) continue;
        final st = await entity.stat();
        final escaped = name.replaceAll('&', '&amp;');
        buf.write('<d:response><d:href>$lanSyncWebDavPath$escaped</d:href>'
            '<d:propstat><d:prop><d:resourcetype/>'
            '<d:getetag>${_etag(st)}</d:getetag>'
            '<d:getlastmodified>${HttpDate.format(st.modified.toUtc())}</d:getlastmodified>'
            '<d:getcontentlength>${st.size}</d:getcontentlength>'
            '</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>');
      }
    }
    buf.write('</d:multistatus>');
    final bytes = utf8.encode(buf.toString());
    req.response.statusCode = 207;
    req.response.headers.set(HttpHeaders.contentTypeHeader, 'application/xml; charset=utf-8');
    req.response.headers.set(HttpHeaders.contentLengthHeader, bytes.length);
    req.response.add(bytes);
    await req.response.close();
  }

  static String _etag(FileStat st) =>
      '"${st.size.toRadixString(16)}-${st.modified.microsecondsSinceEpoch.toRadixString(16)}"';

  static Future<void> _drainRequest(HttpRequest req) async {
    try {
      await for (final _ in req) {}
    } catch (_) {
      // 连接已断开时忽略。
    }
  }

  static Future<Uint8List?> _readBounded(HttpRequest req, int limit) async {
    final out = BytesBuilder();
    var total = 0;
    await for (final chunk in req) {
      total += chunk.length;
      if (total > limit) return null;
      out.add(chunk);
    }
    return out.takeBytes();
  }

  static Future<void> _safeJson(HttpResponse res, int status, Object body) async {
    try {
      final bytes = utf8.encode(jsonEncode(body));
      res.statusCode = status;
      res.headers.set(HttpHeaders.contentTypeHeader, 'application/json; charset=utf-8');
      res.headers.set(HttpHeaders.contentLengthHeader, bytes.length);
      res.add(bytes);
      await res.close();
    } catch (_) {
      // 响应已发送时忽略重复关闭。
    }
  }

  void _scheduleMerge() {
    _mergeTimer?.cancel();
    _mergeTimer = Timer(const Duration(milliseconds: 800), () {
      unawaited(mergeFromLanFolder());
    });
  }

  /// 把局域网目录中的 CRDT 槽位合并进本机数据，并把本机最新槽位写回该目录。
  Future<void> mergeFromLanFolder() async {
    final dir = _dir;
    if (_server == null || dir == null || _merging) return;
    _merging = true;
    try {
      await MultiDeviceSyncService.instance
          .syncWithTransport(LocalFolderTransport(dir.path));
    } catch (_) {
      // 合并失败不关闭服务，下一轮或下一次写入会重试。
    } finally {
      _merging = false;
    }
  }
}

/// 发现同一局域网内开启同步服务的设备。
Future<List<LanPeerInfo>> discoverLanPeers({
  Duration timeout = const Duration(milliseconds: 1200),
}) async {
  final interfaces = await LanWebInterface.discover();
  if (interfaces.isEmpty) return const [];
  RawDatagramSocket? socket;
  try {
    socket = await RawDatagramSocket.bind(InternetAddress.anyIPv4, 0);
    socket.broadcastEnabled = true;
    final found = <String, LanPeerInfo>{};
    socket.listen((event) {
      if (event != RawSocketEvent.read) return;
      final dg = socket?.receive();
      if (dg == null) return;
      final text = utf8.decode(dg.data, allowMalformed: true);
      if (!text.contains('PEAREAD_LAN_REPLY_V1')) return;
      try {
        final peer = LanPeerInfo.fromJson(jsonDecode(text) as Map<String, dynamic>);
        if (peer.address.isNotEmpty) found[peer.address] = peer;
      } catch (_) {}
    });
    final packet = utf8.encode(LanSyncServer._discoverMagic);
    // 默认路由可能是蜂窝网络；按各局域网网段分别发送受限广播，保证同 WiFi 可达。
    final targets = <InternetAddress>{InternetAddress('255.255.255.255')};
    for (final iface in interfaces) {
      final ip = iface.address.rawAddress;
      if (ip.length != 4) continue;
      final mask = iface.prefixLength;
      if (mask < 8 || mask > 30) continue;
      final broadcast = Uint8List.fromList(ip);
      for (var bit = mask; bit < 32; bit++) {
        broadcast[bit ~/ 8] |= 1 << (7 - bit % 8);
      }
      targets.add(InternetAddress.fromRawAddress(broadcast));
    }
    for (final target in targets) {
      socket.send(packet, target, lanDiscoveryPort);
    }
    await Future<void>.delayed(timeout);
    return found.values.toList(growable: false);
  } catch (_) {
    return const [];
  } finally {
    socket?.close();
  }
}
