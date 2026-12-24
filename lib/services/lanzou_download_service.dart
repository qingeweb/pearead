import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/services.dart';
import 'package:http/http.dart' as http;
import 'package:path_provider/path_provider.dart';

import 'lanzou_update_checker.dart';

/// 蓝奏云要求验证码/风控时抛出，调用方回退浏览器打开单文件页。
class LanzouDownloadBlockedException implements Exception {
  const LanzouDownloadBlockedException([this.message = '蓝奏云要求人机验证']);
  final String message;
  @override
  String toString() => message;
}

/// 直链返回了「网络异常，需要验证后下载」落地页，附带页面 HTML 供二次解析。
class LanzouVerifyPageException implements Exception {
  const LanzouVerifyPageException(this.html);
  final String html;
  @override
  String toString() => '蓝奏云返回了验证页面';
}

/// 应用内解析蓝奏云真实下载地址并一键下载安装 APK。
///
/// 先走纯 HTTP 直链解析；若触发蓝奏云风控/会员限制，再调用原生内置 WebView
/// 执行页面 JS 挑战并自动点击下载。文件落在应用自有外部目录，不需要存储权限，
/// 下载完成后由 `DownloadsPlugin` 通过 FileProvider 调起系统安装器。
abstract final class LanzouDownloadService {
  static const _channel = MethodChannel('pearead/downloads');

  /// 返回已下载并触发安装的 APK 路径。
  static Future<String> downloadAndInstall(
    LanzouFile file, {
    void Function(double progress)? onProgress,
  }) async {
    final queue = await LanzouUpdateChecker.resolveDownloadCandidates(file);
    Exception? lastError;
    if (queue.isNotEmpty) {
      final baseDir = await getExternalStorageDirectory();
      if (baseDir == null) throw Exception('无法访问应用存储目录');
      final updateDir = Directory('${baseDir.path}/updates')
        ..createSync(recursive: true);
      final safeName = file.installName.replaceAll(RegExp(r'[\\/:*?"<>|]'), '_');
      // 每次更新只保留当前安装包，避免历次 APK 在 updates/ 里长期堆积（每份约 30MB）。
      _pruneOldUpdates(updateDir, safeName);
      final out = File('${updateDir.path}/$safeName');
      if (out.existsSync()) out.deleteSync();

      for (var i = 0; i < queue.length; i++) {
        final url = queue[i];
        try {
          await _download(url, out, onProgress: onProgress);
          if (out.lengthSync() < 100 * 1024) {
            throw Exception('下载内容过小，不是有效安装包');
          }
          final installed = await _channel.invokeMethod<bool>(
            'installApk',
            {'path': out.path},
          );
          if (installed == false) {
            throw Exception('无法调起系统安装器，请检查「允许安装未知应用」权限');
          }
          return out.path;
        } on LanzouVerifyPageException catch (error) {
          lastError = error;
          queue.addAll(await LanzouUpdateChecker.resolveVerifiedUrls(
            url,
            error.html,
          ));
          if (out.existsSync()) out.deleteSync();
        } catch (error) {
          lastError = error is Exception ? error : Exception(error.toString());
          if (out.existsSync()) out.deleteSync();
        }
      }
    }

    // 纯 HTTP 触发蓝奏云风控/会员限制时，改用内置 WebView 执行页面 JS 挑战并下载。
    onProgress?.call(0);
    try {
      final path = await _channel.invokeMethod<String>('webViewDownload', {
        'url': file.url,
        'fileName': file.name,
      });
      if (path != null && path.isNotEmpty) {
        onProgress?.call(1);
        return path;
      }
    } catch (error) {
      lastError = error is Exception ? error : Exception(error.toString());
    }
    throw lastError ?? const LanzouDownloadBlockedException();
  }

  /// 清理 updates/ 中除 [keepName] 外的旧安装包（失败不影响更新）。
  static void _pruneOldUpdates(Directory dir, String keepName) {
    try {
      for (final entity in dir.listSync(followLinks: false)) {
        if (entity is! File) continue;
        final name = entity.uri.pathSegments.last;
        if (name == keepName) continue;
        if (!name.endsWith('.apk') && !name.endsWith('.zip')) continue;
        entity.deleteSync();
      }
    } catch (_) {}
  }

  static Future<void> _download(
    String url,
    File out, {
    void Function(double progress)? onProgress,
    bool allowAcwRetry = true,
  }) async {
    final request = http.Request('GET', Uri.parse(url))
      ..headers.addAll(LanzouUpdateChecker.requestHeaders)
      ..headers['Referer'] = 'https://xiuku.lanzoue.com/';
    final response = await request.send().timeout(const Duration(seconds: 30));
    if (response.statusCode != 200) {
      throw Exception('下载失败 (${response.statusCode})');
    }
    final contentType = response.headers['content-type'] ?? '';
    if (contentType.contains('text/html')) {
      final html = await response.stream
          .fold<BytesBuilder>(BytesBuilder(), (acc, chunk) => acc..add(chunk));
      final text = utf8.decode(html.takeBytes(), allowMalformed: true);
      final solved = LanzouUpdateChecker.solveAcwChallenge(text);
      if (solved != null && allowAcwRetry) {
        LanzouUpdateChecker.applyAcwCookie(solved);
        return _download(url, out,
            onProgress: onProgress, allowAcwRetry: false);
      }
      throw LanzouVerifyPageException(text);
    }
    final total = int.tryParse(response.headers['content-length'] ?? '') ?? 0;
    var received = 0;
    var checkedMagic = false;
    final sink = out.openWrite();
    try {
      await for (final chunk in response.stream.timeout(const Duration(seconds: 45))) {
        if (!checkedMagic) {
          checkedMagic = true;
          if (chunk.length < 2 || chunk[0] != 0x50 || chunk[1] != 0x4b) {
            throw const LanzouDownloadBlockedException('下载地址未返回 APK 文件');
          }
        }
        sink.add(chunk);
        received += chunk.length;
        if (total > 0) onProgress?.call((received / total).clamp(0.0, 1.0));
      }
    } finally {
      await sink.close();
    }
    if (!checkedMagic) {
      throw const LanzouDownloadBlockedException('下载内容为空');
    }
  }

  /// 打开系统「安装未知应用」设置页（MIUI/ColorOS 等常默认拒绝）。
  static Future<void> openInstallSettings() async {
    try {
      await _channel.invokeMethod<void>('openInstallSettings');
    } catch (_) {}
  }
}
