import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:http/http.dart' as http;

import 'app_build_info.dart';

/// 蓝奏云文件夹中的单个文件条目。
class LanzouFile {
  const LanzouFile({
    required this.id,
    required this.name,
    required this.size,
    this.version,
  });

  final String id;
  final String name;
  final String size;

  /// 从文件名解析出的三段语义版本号（如 1.0.247），无法解析时为 null。
  final String? version;

  /// 单文件直链，不带文件夹提取码。
  String get url => 'https://xiuku.lanzoue.com/$id';

  /// 蓝奏云按 .zip 分享 APK 以绕开「非会员不支持分享 apk」限制，
  /// 二进制内容仍是 APK，客户端下载完成后按 .apk 落盘安装。
  bool get isApk => name.toLowerCase().endsWith('.apk') ||
      name.toLowerCase().endsWith('.zip');

  /// 展示与落盘使用的安装包名（把 .zip 还原为 .apk）。
  String get installName => name.replaceFirst(
        RegExp(r'\.zip$', caseSensitive: false),
        '.apk',
      );
  bool get isLite => name.toLowerCase().contains('lite');
  bool get isArm64 => name.toLowerCase().contains('arm64');
  bool get isArmv7 => name.toLowerCase().contains('armv7');

  static String? parseVersion(String name) {
    final match = RegExp(r'(\d+\.\d+\.\d+)').firstMatch(name);
    return match?.group(1);
  }
}

/// 当前安装包形态：lite版（4.4~6）、主程序 32 位、主程序 64 位。
enum UpdateVariant {
  lite('lite版', 'lite'),
  armv7('主程序 32 位', 'armv7'),
  arm64('主程序 64 位', 'arm64');

  const UpdateVariant(this.label, this.token);
  final String label;
  final String token;
}

/// 蓝奏云版本检查结果。
class LanzouUpdateResult {
  const LanzouUpdateResult({
    required this.files,
    required this.mainApk,
    required this.liteApk,
    required this.isLite,
    required this.variant,
    required this.currentVersion,
    required this.hasUpdate,
  });

  final List<LanzouFile> files;

  /// 文件夹内最新的主程序 arm64 APK（若无则取最新非lite版 APK）。
  final LanzouFile? mainApk;

  /// 文件夹内最新的lite版 APK（文件名含 lite）。
  final LanzouFile? liteApk;

  /// 兼容旧调用：true=lite版，false=主程序。
  final bool isLite;

  /// 当前客户端对应的安装包形态。
  final UpdateVariant variant;

  final String currentVersion;
  final bool hasUpdate;

  /// 与当前客户端形态一一对应的目标安装包。
  LanzouFile? get targetApk => switch (variant) {
    UpdateVariant.lite => liteApk,
    UpdateVariant.armv7 => armv7Apk,
    UpdateVariant.arm64 => mainApk,
  };

  /// 文件夹内最新的主程序 32 位 APK。
  LanzouFile? get armv7Apk {
    final candidates = files
        .where((f) => !f.isLite && f.isArmv7 && f.version != null)
        .toList()
      ..sort((a, b) => LanzouUpdateChecker.compareVersion(b.version!, a.version!));
    return candidates.isEmpty ? null : candidates.first;
  }

  String get variantLabel => variant.label;
}

/// 读取用户蓝奏云分享文件夹、按设备形态匹配最新版本，并解析应用内下载链。
///
/// 蓝奏云分享页的 `t`/`k` 变量名会随机轮换（如 `ibhlad`/`_hfxc6` 或
/// `ibjqg5`/`_hi2hy`），必须从 `'t':<var>` / `'k':<var>` 反查变量名，
/// 不能写死。列表接口需要先 GET 分享页取动态签名，再 POST 提交提取码。
abstract final class LanzouUpdateChecker {
  static const folderUrl = 'https://xiuku.lanzoue.com/b03cbndq3i';
  static const password = '6666';
  static const _base = 'https://xiuku.lanzoue.com';
  static const _ajaxBase = 'https://apifile2.woozooo.com';
  static const _apkHost = 'https://developer2oss.lanzouc.com:661';

  /// 与桌面浏览器一致的 UA；手机 UA 会触发蓝奏云「非会员不支持分享 apk」。
  static const desktopUa = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) '
      'AppleWebKit/537.36 (KHTML, like Gecko) Chrome/100.0.4896.143 Safari/537.36';
  static const browserHeaders = {
    'User-Agent': desktopUa,
    'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
    'Accept-Language': 'zh-CN,zh;q=0.9',
  };

  /// 阿里云盾 acw_sc__v2 挑战的置换位序与固定掩码。
  static const _acwPos = <int>[
    0xf, 0x23, 0x1d, 0x18, 0x21, 0x10, 0x1, 0x26, 0xa, 0x9,
    0x13, 0x1f, 0x28, 0x1b, 0x16, 0x17, 0x19, 0xd, 0x6, 0xb,
    0x27, 0x12, 0x14, 0x8, 0xe, 0x15, 0x20, 0x1a, 0x2, 0x1e,
    0x7, 0x4, 0x11, 0x5, 0x3, 0x1c, 0x22, 0x25, 0xc, 0x24,
  ];
  static const _acwMask = '3000176000856006061501533003690027800375';
  static String? _acwCookie;

  /// 下载直链触发阿里云盾挑战时写入求解结果，供后续请求复用。
  static void applyAcwCookie(String cookie) => _acwCookie = cookie;

  /// 请求头：桌面 UA + 已解出的风控 Cookie（如有）。
  static Map<String, String> get requestHeaders => {
        ...browserHeaders,
        if (_acwCookie != null) 'Cookie': 'acw_sc__v2=$_acwCookie',
      };

  /// 从阿里云盾 `var arg1='...'` 挑战页直接计算 acw_sc__v2 Cookie，无需 WebView。
  static String? solveAcwChallenge(String html) {
    final arg1 = RegExp(r"var\s+arg1\s*=\s*'([0-9A-Fa-f]+)'")
        .firstMatch(html)
        ?.group(1);
    if (arg1 == null || arg1.length < _acwPos.length) return null;
    final boxed = List<String>.filled(_acwPos.length, '0');
    for (var i = 0; i < arg1.length; i++) {
      final index = _acwPos.indexOf(i + 1);
      if (index >= 0 && index < boxed.length) boxed[index] = arg1[i];
    }
    final unboxed = boxed.join();
    final out = StringBuffer();
    final len = unboxed.length < _acwMask.length ? unboxed.length : _acwMask.length;
    for (var x = 0; x + 1 < len; x += 2) {
      final value = int.parse(unboxed.substring(x, x + 2), radix: 16) ^
          int.parse(_acwMask.substring(x, x + 2), radix: 16);
      out.write(value.toRadixString(16).padLeft(2, '0'));
    }
    return out.toString();
  }

  static Map<String, String> _headers([Map<String, String>? extra]) => {
        ...requestHeaders,
        ...?extra,
      };

  static Future<http.Response> _get(
    http.Client client,
    String url, [
    Map<String, String>? extra,
  ]) async {
    var response = await client
        .get(Uri.parse(url), headers: _headers(extra))
        .timeout(const Duration(seconds: 12));
    final solved = solveAcwChallenge(response.body);
    if (solved != null) {
      _acwCookie = solved;
      response = await client
          .get(Uri.parse(url), headers: _headers(extra))
          .timeout(const Duration(seconds: 12));
    }
    return response;
  }

  static Future<http.Response> _post(
    http.Client client,
    String url,
    Map<String, String> body, [
    Map<String, String>? extra,
  ]) async {
    var response = await client
        .post(Uri.parse(url), headers: _headers(extra), body: body)
        .timeout(const Duration(seconds: 12));
    final solved = solveAcwChallenge(response.body);
    if (solved != null) {
      _acwCookie = solved;
      response = await client
          .post(Uri.parse(url), headers: _headers(extra), body: body)
          .timeout(const Duration(seconds: 12));
    }
    return response;
  }

  /// 构建时用 `--dart-define=PEAREAD_ABI=arm64|armv7` 指定，默认 arm64。
  static const currentVariant = UpdateVariant.arm64;

  /// 运行时读取 Android 主 ABI，使一份 split APK 在各自 32/64 位设备上
  /// 精确匹配 armv7 / arm64 安装包；非 Android 或未注册通道时退回编译期形态。
  static Future<UpdateVariant> detectVariant() async {
    try {
      final abi = await const MethodChannel('pearead/downloads')
          .invokeMethod<String>('primaryAbi');
      if (abi == 'arm64-v8a') return UpdateVariant.arm64;
      if (abi == 'armeabi-v7a' || abi == 'armeabi') return UpdateVariant.armv7;
      if (abi == 'lite') return UpdateVariant.lite;
    } catch (_) {}
    return currentVariant;
  }

  static int compareVersion(String a, String b) {
    final pa = a.split('.').map(int.tryParse).toList();
    final pb = b.split('.').map(int.tryParse).toList();
    for (var i = 0; i < 3; i++) {
      final va = i < pa.length ? (pa[i] ?? 0) : 0;
      final vb = i < pb.length ? (pb[i] ?? 0) : 0;
      if (va != vb) return va.compareTo(vb);
    }
    return 0;
  }

  static String? _varValue(String html, String varName) => RegExp(
        "var\\s+${RegExp.escape(varName)}\\s*=\\s*['\"]([^'\"]+)['\"]",
      ).firstMatch(html)?.group(1);

  /// 从 JS 里解析 `'t':someVar` 与 `var someVar = '...'` 形式的动态签名。
  static ({String t, String k})? extractFolderSignatures(String html) {
    final tVar = RegExp(r"'t'\s*:\s*([A-Za-z_]\w*)").firstMatch(html)?.group(1);
    final kVar = RegExp(r"'k'\s*:\s*([A-Za-z_]\w*)").firstMatch(html)?.group(1);
    final t = tVar == null ? null : _varValue(html, tVar);
    final k = kVar == null ? null : _varValue(html, kVar);
    if (t == null || k == null) return null;
    return (t: t, k: k);
  }

  /// 拉取文件夹内文件列表（已提交提取码）。
  static Future<List<LanzouFile>> fetchFiles({
    http.Client? client,
  }) async {
    final ownClient = client == null;
    final httpClient = client ?? http.Client();
    try {
      final page = await _get(httpClient, folderUrl);
      if (page.statusCode != 200) {
        throw Exception('无法打开蓝奏云分享页 (${page.statusCode})');
      }
      final html = page.body;
      String? pick(String pattern) => RegExp(pattern).firstMatch(html)?.group(1);

      final sig = extractFolderSignatures(html);
      final t = sig?.t;
      final k = sig?.k;
      final fid = pick(r'ajaxfolder\.php\?file=(\d+)');
      final uid = pick(r"'uid'\s*:\s*'([^']+)'");
      final puid = pick(r"'puid'\s*:\s*'([^']+)'");
      if (t == null ||
          k == null ||
          fid == null ||
          uid == null ||
          puid == null) {
        throw Exception('蓝奏云分享页格式已变化');
      }

      final response = await _post(
        httpClient,
        '$_ajaxBase/ajaxfolder.php?file=$fid',
        {
          'lx': '2',
          'fid': fid,
          'uid': uid,
          'puid': puid,
          'pg': '1',
          'rep': '0',
          't': t,
          'k': k,
          'up': '1',
          'ls': '1',
          'pwd': password,
        },
        const {
          'Referer': folderUrl,
          'X-Requested-With': 'XMLHttpRequest',
        },
      );
      if (response.statusCode != 200) {
        throw Exception('蓝奏云列表请求失败 (${response.statusCode})');
      }
      final payload = jsonDecode(response.body) as Map<String, dynamic>;
      final zt = payload['zt'].toString();
      if (zt != '1') {
        throw Exception(payload['info']?.toString() ?? '蓝奏云提取码无效');
      }
      final rawList = payload['text'];
      if (rawList is! List) throw Exception('蓝奏云返回数据格式异常');

      return rawList
          .whereType<Map<String, dynamic>>()
          .map(
            (item) => LanzouFile(
              id: item['id']?.toString() ?? '',
              name: item['name_all']?.toString() ?? '',
              size: item['size']?.toString() ?? '',
              version: LanzouFile.parseVersion(
                item['name_all']?.toString() ?? '',
              ),
            ),
          )
          .where((file) => file.id.isNotEmpty && file.isApk)
          .toList(growable: false);
    } finally {
      if (ownClient) httpClient.close();
    }
  }

  /// 按版本降序挑出指定形态的最新 APK；同一版本内 arm64 优先。
  static LanzouFile? _pickLatest(
    List<LanzouFile> files, {
    required bool Function(LanzouFile) match,
  }) {
    final candidates = files.where((f) => match(f) && f.version != null).toList()
      ..sort((a, b) => compareVersion(b.version!, a.version!));
    if (candidates.isEmpty) return null;
    final top = candidates.first.version!;
    final topFiles = candidates.where((f) => f.version == top).toList();
    for (final file in topFiles) {
      if (file.isArm64) return file;
    }
    return topFiles.first;
  }

  /// 按形态严格匹配：lite 只取 lite，arm64/armv7 只取对应主程序包，不串包。
  static LanzouFile? pickForVariant(
    List<LanzouFile> files,
    UpdateVariant variant,
  ) {
    return switch (variant) {
      UpdateVariant.lite => _pickLatest(files, match: (f) => f.isLite),
      UpdateVariant.arm64 => _pickLatest(
        files,
        match: (f) => !f.isLite && f.isArm64,
      ),
      UpdateVariant.armv7 => _pickLatest(
        files,
        match: (f) => !f.isLite && f.isArmv7,
      ),
    };
  }

  /// 对比蓝奏云对应形态的最新 APK 与当前版本；只提示更高的版本。
  static Future<LanzouUpdateResult> check({
    String currentVersion = AppBuildInfo.version,
    bool isLite = false,
    UpdateVariant? variant,
    http.Client? client,
  }) async {
    final files = await fetchFiles(client: client);
    final resolvedVariant = variant ??
        (isLite ? UpdateVariant.lite : currentVariant);
    final mainApk = _pickLatest(files, match: (f) => !f.isLite && f.isArm64) ??
        _pickLatest(files, match: (f) => !f.isLite);
    final liteApk = _pickLatest(files, match: (f) => f.isLite);
    final target = pickForVariant(files, resolvedVariant) ??
        (resolvedVariant == UpdateVariant.lite ? liteApk : mainApk);
    return LanzouUpdateResult(
      files: files,
      mainApk: mainApk,
      liteApk: liteApk,
      isLite: resolvedVariant == UpdateVariant.lite,
      variant: resolvedVariant,
      currentVersion: currentVersion,
      hasUpdate:
          target != null && compareVersion(target.version!, currentVersion) > 0,
    );
  }

  /// 解析单文件页的动态签名，返回可供应用内流式下载的候选直链（按优先级）。
  ///
  /// 关键：全链路使用桌面浏览器 UA，且不再 GET 下载落地页做探测
  /// （探测会触发阿里云盾风控 SignError）。桌面浏览器点击下载按钮时直接请求
  /// `https://developer2oss.lanzouc.com:661/file/<url>&toolsdown`，
  /// 由服务端 302 到真实文件服务器返回 APK 二进制流，无需 Cookie。
  static Future<List<String>> resolveDownloadCandidates(
    LanzouFile file, {
    http.Client? client,
  }) async {
    final ownClient = client == null;
    final httpClient = client ?? http.Client();
    try {
      final page = await _get(httpClient, file.url);
      final html = page.body;
      final fid = RegExp(r'var\s+fid\s*=\s*(\d+)').firstMatch(html)?.group(1);
      final iframe = RegExp(r'<iframe[^>]*src="([^"]+)"')
          .firstMatch(html)
          ?.group(1);
      if (fid == null || iframe == null) return const [];

      final iframeUrl = Uri.parse(_base).resolve(iframe).toString();
      final frame = await _get(httpClient, iframeUrl, {'Referer': file.url});
      final frameHtml = frame.body;
      final keyVar = RegExp(r"'websignkey'\s*:\s*([A-Za-z_]\w*)")
          .firstMatch(frameHtml)
          ?.group(1);
      final signVar = RegExp(r"'sign'\s*:\s*([A-Za-z_]\w*)")
          .firstMatch(frameHtml)
          ?.group(1);
      final ajaxdata = _varValue(frameHtml, keyVar ?? 'ajaxdata');
      final wpSign = _varValue(frameHtml, signVar ?? 'wp_sign');
      if (ajaxdata == null || wpSign == null) return const [];

      final response = await _post(
        httpClient,
        '$_base/ajaxfiles.php?file=$fid',
        {
          'action': 'downprocess',
          'websignkey': ajaxdata,
          'signs': ajaxdata,
          'sign': wpSign,
          'websign': '',
          'kd': '0',
          'ves': '1',
        },
        {
          'Referer': iframeUrl,
          'X-Requested-With': 'XMLHttpRequest',
        },
      );
      final payload = jsonDecode(response.body) as Map<String, dynamic>;
      final url = payload['url']?.toString();
      if (url == null || url.isEmpty) return const [];
      final dom = payload['dom']?.toString() ?? '';
      final candidates = <String>['$_apkHost/file/$url&toolsdown'];
      if (dom.isNotEmpty && dom != _apkHost) {
        candidates.add('$dom/file/$url&toolsdown');
      }
      return candidates;
    } finally {
      if (ownClient) httpClient.close();
    }
  }

  /// 直链偶尔返回「系统发现您的网络异常，需要验证后下载」落地页时，
  /// 按页面 `ajax.php` 参数换取真实 APK 地址（仅作为直链失败后的兜底）。
  static Future<List<String>> resolveVerifiedUrls(
    String landingUrl,
    String landingHtml, {
    http.Client? client,
  }) async {
    if (!landingHtml.contains('ajax.php')) return const [];
    final verifyFile = RegExp(r"'file'\s*:\s*'([^']+)'")
        .firstMatch(landingHtml)
        ?.group(1);
    final verifySign = RegExp(r"'sign'\s*:\s*'([^']+)'")
        .firstMatch(landingHtml)
        ?.group(1);
    if (verifyFile == null || verifySign == null) return const [];
    final ownClient = client == null;
    final httpClient = client ?? http.Client();
    try {
      final ajaxUrl = Uri.parse(landingUrl).resolve('ajax.php').toString();
      final resolved = <String>[];
      for (final el in const ['1', '2', '3']) {
        final verify = await _post(
          httpClient,
          ajaxUrl,
          {'file': verifyFile, 'el': el, 'sign': verifySign},
          {
            'Referer': landingUrl,
            'X-Requested-With': 'XMLHttpRequest',
          },
        );
        try {
          final data = jsonDecode(verify.body) as Map<String, dynamic>;
          final finalUrl = data['url']?.toString();
          if (data['zt']?.toString() != '1' ||
              finalUrl == null ||
              finalUrl.contains('SignError') ||
              finalUrl.isEmpty) {
            continue;
          }
          resolved.add(Uri.parse(landingUrl).resolve(finalUrl).toString());
        } catch (_) {}
      }
      return resolved;
    } finally {
      if (ownClient) httpClient.close();
    }
  }
}
