import 'package:flutter/foundation.dart';

class WebDavSyncPreview {
  const WebDavSyncPreview({
    required this.revision,
    required this.cloudShelf,
    required this.cloudHistory,
    required this.cloudEpisodes,
    required this.localShelf,
    required this.localHistory,
    required this.localEpisodes,
    required this.mergedShelf,
    required this.mergedHistory,
    required this.mergedEpisodes,
    required this.localRemovals,
  });

  final String revision;
  final int cloudShelf, cloudHistory, cloudEpisodes;
  final int localShelf, localHistory, localEpisodes;
  final int mergedShelf, mergedHistory, mergedEpisodes;
  final int localRemovals;
}

abstract interface class WebDavSyncSettings {
  bool get needsWebDavReview;
  Future<WebDavSyncPreview> previewWebDav(Map<String, String> config);
}

/// 定时自动备份间隔。0 表示关闭定时备份（仅手动同步）。
const Map<int, String> autoSyncIntervalLabels = {
  0: '关闭定时备份',
  15: '每 15 分钟',
  30: '每 30 分钟',
  60: '每 1 小时',
  360: '每 6 小时',
};

const int defaultAutoSyncIntervalMinutes = 30;

/// 设置页展示顺序（升序，0=关闭）。
const List<int> autoSyncIntervalChoices = [0, 15, 30, 60, 360];

abstract interface class SyncSettingsStore implements Listenable {
  Map<String, String> get config;
  Map<String, String> configFor(String provider);
  bool get enabled;
  bool get busy;
  String get status;
  DateTime? get lastSuccess;

  /// 联网状态下定时自动同步的间隔（分钟）。
  int get autoSyncIntervalMinutes;

  Future<void> configure(Map<String, String> config);
  Future<void> setAutoSync(bool enabled);
  Future<void> setAutoSyncInterval(int minutes);
  Future<void> sync();
}
