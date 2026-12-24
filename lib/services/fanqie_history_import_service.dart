import 'package:flutter/services.dart';

import '../models/fanqie_history.dart';
import 'platform_channel.dart';

class FanqieHistoryImportService {
  static const _account = AppMethodChannel('pearead/fanqie_account');
  static const _files = AppMethodChannel('pearead/library_backup');

  Future<FanqieHistoryPreview?> pickFile() async {
    final bytes = await _files.invokeMethod<Uint8List>('openBackup');
    return bytes == null ? null : FanqieHistoryPreview.fromBytes(bytes);
  }

  /// 选择此前导出的番茄采集 ZIP。原生端校验 manifest/分卷并把它们写入应用
  /// 私有采集目录，返回 manifest 字节给 Dart 还原采集索引；不读取账号凭证。
  Future<Uint8List?> pickCaptureZip() =>
      _files.invokeMethod<Uint8List>('importFanqieCaptureZip');

  Future<void> clearSession() => _account.invokeMethod<void>('clearSession');

  Future<void> cancelLogin() async {
    try {
      await _account.invokeMethod<void>('cancelLogin');
    } on PlatformException {
      // Cancellation still aborts Dart/Rust; closing a missing window is best effort.
    } on MissingPluginException {
      // Non-Android hosts have no native login window.
    }
  }
}
