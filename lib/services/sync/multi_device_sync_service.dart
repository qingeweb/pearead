import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import 'dart:math';

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart'
    show TargetPlatform, defaultTargetPlatform, kIsWeb;
import 'package:flutter/widgets.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:hive_ce/hive.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../../models/backup_extras.dart';
import '../../models/library_backup.dart';
import '../../models/reader_marks_backup.dart';
import '../app_log.dart';
import '../backup_snapshot_store.dart';
import '../connectivity_status.dart';
import '../library_store.dart';
import '../portable_settings_store.dart';
import '../reader_bookmark_store.dart';
import '../reader_underline_store.dart';
import '../shelf_group_store.dart';
import '../shelf_store.dart';
import '../text_replacement_store.dart';
import '../webdav_client.dart';
import '../legacy_webdav_config_store.dart';
import 'sync_compute.dart';
import 'sync_document.dart';
import 'sync_capture_work.dart';
import 'sync_worker.dart';
import 'slot_pruner.dart';
import 'sync_snapshot.dart';
import 'sync_transport.dart';
import 'cloud_sync_transport.dart';
import 'sync_settings_store.dart';
import 'upstream_webdav_exchange.dart';

String newSyncIdentity() => List.generate(
  16,
  (_) => Random.secure().nextInt(256),
).map((v) => v.toRadixString(16).padLeft(2, '0')).join();

typedef _PreparedProfile = PreparedSyncProfile;

bool isWebDavProvider(String? provider) =>
    provider == 'webdav' || provider == 'webdav-compat';

class SyncProvider {
  const SyncProvider(this.id, this.title, this.help);
  final String id, title, help;
  bool get available =>
      isWebDavProvider(id) ||
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;
  static const values = [
    SyncProvider('webdav', 'WebDAV', '连接 WebDAV 服务并选择同步目录。'),
    SyncProvider(
      'webdav-compat',
      'WebDAV 兼容模式',
      '不提供强 ETag 的服务使用',
    ),
    SyncProvider('ali', '阿里云盘', '官方手机网页登录，使用网页授权凭据直接读写，支持刷新令牌；登录后可验证持续同步。'),
    SyncProvider(
      'quark',
      '夸克网盘',
      '官方客户端授权，无需粘贴授权码，授权后返回本应用。固定快照通过双区轮换替换；夸克回收站可能保留旧快照。',
    ),
    SyncProvider('tianyi', '天翼云盘', '官方手机网页登录，使用覆盖提交保存固定快照。'),
    SyncProvider('mobile139', '中国移动云盘', '官方手机网页登录，登录后可运行持续同步验证。'),
    SyncProvider(
      'weiyun',
      '腾讯微云',
      '支持从微云官网获取 API Key，或在官方网页用密码或扫码登录。固定快照按双区轮换，仅替换非当前分区。',
    ),
    SyncProvider('ftp', 'FTP', '使用现有 FTP 服务器；账号和文件以明文传输。'),
    SyncProvider('ftps', 'FTPS', 'FTP over TLS，验证服务器证书并加密数据连接。'),
    SyncProvider('smb', 'SMB', '连接 NAS 或电脑的共享文件夹，需要局域网、VPN 或可达网络。'),
  ];
  static SyncProvider byId(String id) =>
      values.firstWhere((v) => v.id == id, orElse: () => values.first);
}

class MultiDeviceSyncService extends ChangeNotifier
    with WidgetsBindingObserver
    implements SyncSettingsStore, WebDavSyncSettings {
  MultiDeviceSyncService._();
  static final instance = MultiDeviceSyncService._();

  static const _secrets = FlutterSecureStorage();
  Box<dynamic>? _box;
  bool _ready = false;
  Future<void>? _initializing;
  Map<String, String> _config = {};
  final Map<String, Map<String, String>> _providerConfigs = {};
  WebDavConfig? _legacyWebDav;
  WebDavConfig? get _originalWebDav => _legacyWebDav;
  bool get hasSelectedSyncBackend => _config['unifiedSyncConfirmed'] == 'true';

  /// 旧版把同步配置（含阿里云盘刷新令牌）写在 `fqapp.multi-device-sync.*`；
  /// 包名切到 `pearead` 后只读新键会让老用户表现为「已登录却找不到同步配置」。
  /// 新键缺失时从旧键读取并回写一份，不删除旧键，保持向前兼容。
  Future<String?> _readMigratedSecret(String key) async {
    final current = await _secrets.read(key: key);
    if (current != null && current.isNotEmpty) return current;
    final legacyKey = key.replaceFirst('pearead.', 'fqapp.');
    final legacy = await _secrets.read(key: legacyKey);
    if (legacy == null || legacy.isEmpty) return current;
    try {
      await _secrets.write(key: key, value: legacy);
    } catch (_) {
      // 回写失败不影响本次读取，下次启动再试。
    }
    return legacy;
  }
  @override
  bool get needsWebDavReview =>
      (_originalWebDav?.enabled == true && !hasSelectedSyncBackend) ||
      (isWebDavProvider(_config['provider']) &&
          Uri.tryParse(_config['endpoint'] ?? '')?.scheme != 'https');

  Map<String, String> _savedWebDav() {
    final saved = _providerConfigs['webdav'];
    if (saved != null) return Map.unmodifiable(saved);
    final legacy = _originalWebDav;
    if (legacy != null) {
      return {
        'provider': 'webdav',
        'endpoint': legacy.directory,
        'username': legacy.username,
        'password': legacy.password,
        if (legacy.allowInsecureTls) 'allowInsecureTls': 'true',
      };
    }
    return const {};
  }

  @override
  Map<String, String> get config => Map.unmodifiable(_config);
  @override
  Map<String, String> configFor(String provider) {
    if (provider == 'webdav-compat') {
      final saved = _providerConfigs[provider];
      if (saved != null) return Map.unmodifiable(saved);
      final legacy = Map.of(_savedWebDav())
        ..remove('profile')
        ..remove('allowInsecureTls');
      return Map.unmodifiable({...legacy, 'provider': provider});
    }
    if (provider == 'webdav') {
      if (_config['provider'] == 'webdav') return config;
      return _savedWebDav();
    }
    return Map.unmodifiable(
      _providerConfigs[provider] ?? {'provider': provider, 'enabled': 'false'},
    );
  }

  SyncDocument _document = SyncDocument();
  SyncSnapshot _baseline = SyncSnapshot({});
  String _actor = '', _profile = '';
  int _sequence = 0, _failures = 0;
  String _published = '';
  Map<String, String> _slotFingerprints = {};
  @override
  String status = '未配置多端同步';
  @override
  DateTime? lastSuccess;
  @override
  bool get enabled => _config['enabled'] == 'true' && !needsWebDavReview;
  bool get ready => _ready;
  @override
  bool busy = false;
  bool _configuring = false;
  Future<void> _queue = Future.value();
  Future<void>? _running;
  Timer? _timer;
  Timer? _webDavPoll;
  DateTime? _lastPrune;

  /// 定时自动备份：按用户设定的间隔、仅在网络可达时触发一次同步。
  static const _autoSyncIntervalKey = 'autoSyncIntervalMinutes';
  Timer? _autoBackupTimer;
  int _autoSyncIntervalMinutes = defaultAutoSyncIntervalMinutes;

  StreamSubscription<BoxEvent>? _historySubscription;
  DateTime? _lastAttempt;
  SyncTransport? _activeTransport;
  UpstreamWebDavExchange? _activeUpstream;
  bool _stopping = false;
  bool _journalDirty = false;
  bool _upstreamEstablished = false;

  Future<T> _serial<T>(Future<T> Function() action) {
    final result = _queue.then((_) => action());
    _queue = result.then<void>((_) {}, onError: (Object _, StackTrace _) {});
    return result;
  }

  Future<void> initialize() {
    if (_ready) return Future.value();
    final active = _initializing;
    if (active != null) return active;
    late final Future<void> task;
    task = _initialize().whenComplete(() {
      if (identical(_initializing, task)) _initializing = null;
    });
    _initializing = task;
    return task;
  }

  Future<void> _initialize() async {
    // 书架可能比同步页晚初始化；主动等待而不是直接抛错导致「同步初始化失败」。
    if (!ShelfStore.instance.isReady) {
      try {
        await ShelfStore.instance.init();
      } catch (_) {
        // 书架初始化失败也不阻塞同步配置读取，后续同步请求自会重试。
      }
    }
    _ready = false;
    _config = {};
    _providerConfigs.clear();
    _legacyWebDav = null;
    _pendingRecovery = null;
    try {
      _box ??= await Hive.openBox('multi_device_sync_v1');
      final saved = await _readMigratedSecret(
        'pearead.multi-device-sync.config.v1',
      );
      if (saved != null) {
        try {
          _config = Map<String, String>.from(jsonDecode(saved) as Map);
        } catch (_) {
          // 配置损坏：忽略坏数据，用空配置继续初始化，不让同步页打不开。
          _config = {};
        }
      }
      final profiles = await _readMigratedSecret(
        'pearead.multi-device-sync.providers.v1',
      );
      if (profiles != null) {
        try {
          final raw = jsonDecode(profiles) as Map;
          for (final entry in raw.entries) {
            _providerConfigs[entry.key as String] = Map<String, String>.from(
              entry.value as Map,
            );
          }
        } catch (_) {
          // 单个 provider 配置损坏：跳过整份，同上容错。
        }
      }
      if (_config['provider'] case final String provider) {
        final cached = _providerConfigs[provider];
        if (cached != null &&
            cached['profile'] == _config['profile'] &&
            cached['password'] != null) {
          _config = {..._config, 'password': cached['password']!};
        }
        _providerConfigs[provider] = Map.of(_config);
      }
      try {
        _legacyWebDav = await LegacyWebDavConfigStore.readSavedConfig();
      } catch (_) {
        // An unavailable legacy setting does not block an existing profile.
      }
      final savedInterval = _box!.get(_autoSyncIntervalKey);
      _autoSyncIntervalMinutes = savedInterval is int &&
              autoSyncIntervalLabels.containsKey(savedInterval)
          ? savedInterval
          : defaultAutoSyncIntervalMinutes;
      _profile = _config['profile'] ?? '';
      // 读取本地同步快照：任何字段损坏/版本不兼容都只降级为「新快照」，
      // 不再让整个同步初始化崩掉（旧逻辑会因一份坏快照导致
      // “同步初始化失败”且重试永远读同一份坏数据）。
      _PreparedProfile prepared;
      try {
        prepared = await _readProfileState(_profile) ?? _newPreparedProfile();
      } catch (_) {
        prepared = _newPreparedProfile();
      }
      _applyPreparedProfile(prepared);
      LibraryStore.instance.keepHistoryForSync = hasSelectedSyncBackend;
      _ready = true;
      if (needsWebDavReview) {
        status = '请确认 HTTPS WebDAV 配置和目录后切换到多端同步';
      }
      _historySubscription = LibraryStore.instance.historyChanges.listen(
        _historyChanged,
      );
      LibraryStore.instance.watchedListenable.addListener(_changed);
      LibraryStore.instance.readTimeListenable.addListener(_readTimeChanged);
      ShelfStore.instance.listenable.addListener(_changed);
      ShelfGroupStore.instance.listenable.addListener(_changed);
      TextReplacementStore.instance.changes.addListener(_changed);
      WidgetsBinding.instance.addObserver(this);
      notifyListeners();
      _updateAutoBackupTimer();
      _updateWebDavPolling(WidgetsBinding.instance.lifecycleState);
    } catch (error) {
      _ready = false;
      status = '同步初始化失败，本机阅读不受影响';
      notifyListeners();
      rethrow;
    }
  }

  _PreparedProfile _newPreparedProfile() => (
    actor: newSyncIdentity(),
    document: SyncDocument(),
    baseline: SyncSnapshot({}),
    sequence: 0,
    published: '',
    lastSuccess: null,
    upstreamEstablished: false,
    pending: null,
    slotFingerprints: const <String, String>{},
  );

  Future<_PreparedProfile?> _readProfileState(String profile) =>
      SyncWorker.instance.run<_PreparedProfile?>(
        ReadProfileWork(_box?.get(profile), '同步记录状态损坏'),
      );

  void _applyPreparedProfile(_PreparedProfile prepared) {
    _document = prepared.document;
    _baseline = prepared.baseline;
    _actor = prepared.actor;
    _sequence = prepared.sequence;
    _published = prepared.published;
    lastSuccess = prepared.lastSuccess;
    _journalDirty = false;
    _upstreamEstablished = prepared.upstreamEstablished;
    _pendingRecovery = prepared.pending;
    _slotFingerprints = prepared.slotFingerprints;
    status = enabled ? '等待同步' : '未启用多端同步';
  }

  Map<String, dynamic>? _pendingRecovery;
  Future<void> _persist({Map<String, dynamic>? pending}) async {
    final prepared = (
      actor: _actor,
      document: _document,
      baseline: _baseline,
      sequence: _sequence,
      published: _published,
      lastSuccess: lastSuccess,
      upstreamEstablished: _upstreamEstablished,
      pending: pending,
      slotFingerprints: _slotFingerprints,
    );
    final includeUpstream = _config['provider'] == 'webdav';
    final encoded = await SyncWorker.instance.run<String>(
      EncodeProfileWork(prepared, includeUpstream),
    );
    await _box!.put(_profile, encoded);
    await _box!.flush();
    _journalDirty = false;
  }

  @override
  Future<void> configure(Map<String, String> config) async {
    if (_configuring) throw const SyncFailure('请等待当前同步设置保存完成');
    _configuring = true;
    try {
      await _configure(config);
    } finally {
      _configuring = false;
      _updateAutoBackupTimer();
      _updateWebDavPolling(WidgetsBinding.instance.lifecycleState);
    }
  }

  Future<void> _configure(Map<String, String> config) async {
    if (!ready) throw const SyncFailure('本机同步存储尚未准备好');
    final submitted = Map<String, String>.of(config);
    final previewRevision = submitted.remove('webdavPreview');
    final key = submitted['provider']!;
    final original = Map<String, String>.of(
      key == 'webdav' ? _savedWebDav() : _providerConfigs[key] ?? {},
    );
    final followsSavedCredential =
        original['profile'] != null &&
        (submitted['password'] ?? '') == (original['password'] ?? '');
    if (_running != null) await _running;
    await _serial(() async {
      final prior = key == 'webdav'
          ? _savedWebDav()
          : _providerConfigs[key] ?? {};
      if (followsSavedCredential && prior['profile'] != original['profile']) {
        throw const SyncFailure('登录状态已变化，请重新打开同步设置后保存');
      }
      final effective = {
        ...submitted,
        if (followsSavedCredential) 'password': prior['password'] ?? '',
      };
      final changed = [
        'provider',
        'endpoint',
        'username',
        'password',
        'domain',
        'implicit',
        'folderId',
        'folderParent',
      ].any((key) => effective[key] != prior[key]);
      // Toggling certificate verification on the same server re-verifies via
      // preview without recreating the sync profile/baseline.
      final tlsChanged =
          isWebDavProvider(key) &&
          (effective['allowInsecureTls'] == 'true') !=
              (prior['allowInsecureTls'] == 'true');
      final changingWebDav =
          changed ||
          tlsChanged ||
          key != _config['provider'] ||
          needsWebDavReview;
      if (key == 'webdav' &&
          effective['enabled'] == 'true' &&
          (previewRevision != null || changingWebDav)) {
        if (previewRevision == null ||
            (await _previewWebDav(effective)).revision != previewRevision) {
          throw const SyncFailure('同步数据已变化，请重新预览后再保存');
        }
      }
      final next = {
        ...effective,
        if (effective['enabled'] == 'true') 'unifiedSyncConfirmed': 'true',
        'profile': changed || (prior['profile'] ?? '').isEmpty
            ? newSyncIdentity()
            : prior['profile']!,
      };
      final prepared = await _prepareProfile(next['profile']!);
      final providerConfigs = {..._providerConfigs, key: next};
      final providerConfig = Map<String, String>.of(next);
      // Store the inactive profile first. An interrupted settings save must
      // never point the old in-memory journal at the new destination.
      await _secrets.write(
        key: 'pearead.multi-device-sync.providers.v1',
        value: jsonEncode(providerConfigs),
      );
      await _secrets.write(
        key: 'pearead.multi-device-sync.config.v1',
        value: jsonEncode(next),
      );
      _timer?.cancel();
      _captureWork.cancelHistoryDelay();
      _config = next;
      LibraryStore.instance.keepHistoryForSync = hasSelectedSyncBackend;
      _profile = next['profile']!;
      _providerConfigs[key] = providerConfig;
      _applyPreparedProfile(prepared);
      notifyListeners();
    });
  }

  Future<_PreparedProfile> _prepareProfile(String profile) async {
    final box = _box!;
    final existing = await _readProfileState(profile);
    if (existing != null) {
      return existing;
    }

    final current = await _current();
    final actor = newSyncIdentity();
    final document = SyncDocument();
    for (final entry in current.values.entries) {
      final value = entry.value;
      final wall = value['time'] ?? value['addedAt'] ?? value['at'];
      document.change(
        entry.key,
        value,
        actor: actor,
        wall: wall is num && wall.isFinite ? wall.toInt() : 0,
      );
    }
    final prepared = (
      actor: actor,
      document: document,
      baseline: current,
      sequence: 0,
      published: '',
      lastSuccess: null,
      upstreamEstablished: false,
      pending: null,
      slotFingerprints: const <String, String>{},
    );
    await box.put(
      profile,
      await SyncWorker.instance.run<String>(
        EncodeProfileWork(prepared, true),
      ),
    );
    await box.flush();
    return (await _readProfileState(profile))!;
  }

  @override
  Future<void> setAutoSync(bool value) async {
    if (_config['provider'] == null) return;
    if (value && needsWebDavReview) {
      throw const SyncFailure('请先重新打开同步设置，确认目标后再启用');
    }
    if (!value) {
      _timer?.cancel();
      _activeTransport?.close();
      _activeUpstream?.close();
    }
    await configure({..._config, 'enabled': '$value'});
  }

  @override
  int get autoSyncIntervalMinutes => _autoSyncIntervalMinutes;

  @override
  Future<void> setAutoSyncInterval(int minutes) async {
    final normalized = minutes < 0
        ? 0
        : minutes;
    if (!autoSyncIntervalLabels.containsKey(normalized)) {
      throw const SyncFailure('不支持的自动同步间隔');
    }
    if (_autoSyncIntervalMinutes == normalized) return;
    _autoSyncIntervalMinutes = normalized;
    if (_box != null) {
      await _box!.put(_autoSyncIntervalKey, normalized);
      await _box!.flush();
    }
    _updateAutoBackupTimer();
    notifyListeners();
  }

  /// 仅在「确实离线」时跳过联网自动任务。探测不到（平台通道不可用）按在线
  /// 处理，避免测试 / 桌面环境把自动备份整个关掉；真正的请求失败会走
  /// [_sync] 内的重试退避，不会反复空跑。
  Future<bool> _isOnline() async {
    final view = await probeConnectivity();
    return view?.online ?? true;
  }

  /// 联网定时备份定时器：interval<=0 或服务未启用时不运行。
  /// 与 WebDAV 的高频上游轮询互相独立——那个负责快速感知别的设备写入，
  /// 这个负责按用户设定的节奏做完整快照同步。
  void _updateAutoBackupTimer() {
    _autoBackupTimer?.cancel();
    _autoBackupTimer = null;
    if (!enabled || _stopping || _autoSyncIntervalMinutes <= 0) return;
    _autoBackupTimer = Timer.periodic(
      Duration(minutes: _autoSyncIntervalMinutes),
      (_) => unawaited(_autoBackupTick()),
    );
  }

  Future<void> _autoBackupTick() async {
    if (!enabled || _stopping) return;
    if (!await _isOnline()) {
      status = '当前离线，联网后自动备份';
      notifyListeners();
      return;
    }
    // 定时备份走 sync() 而不是前台限定的 _autoSync()：后台联网时也应完成。
    // 多端合并本身带冲突裁决 + 同步前快照，后台合并同样安全。
    await sync();
  }

  Future<void> _saveProviderConfigs() => _secrets.write(
    key: 'pearead.multi-device-sync.providers.v1',
    value: jsonEncode(_providerConfigs),
  );

  Future<void> saveProviderCredentials(
    String provider,
    Map<String, String> updates, {
    String? profile,
  }) => _serial(() async {
    final prior = _providerConfigs[provider];
    if (prior == null) return;
    final target = profile ?? prior['profile'];
    if (prior['profile'] == target) {
      _providerConfigs[provider] = {...prior, ...updates};
      await _saveProviderConfigs();
    }
    if (_config['provider'] == provider && _config['profile'] == target) {
      _config = {..._config, ...updates};
      await _secrets.write(
        key: 'pearead.multi-device-sync.config.v1',
        value: jsonEncode(_config),
      );
    }
    notifyListeners();
  });

  SyncTransport transportFor(Map<String, String> config) {
    final provider = config['provider'];
    if (isWebDavProvider(provider)) {
      return WebDavSyncTransport(
        config['endpoint'] ?? '',
        config['username'] ?? '',
        config['password'] ?? '',
        allowInsecureTls: config['allowInsecureTls'] == 'true',
      );
    }
    if ({'ftp', 'ftps', 'smb'}.contains(provider)) {
      return NativeSyncTransport(config);
    }
    return createCloudSyncTransport(
      config,
      (updates) => saveProviderCredentials(
        provider!,
        updates,
        profile: config['profile'],
      ),
    );
  }

  late final _captureWork = CoalescedSyncWork(
    enqueue: (action) => _serial(action),
    run: () async {
      if (!enabled || !ready || _stopping) return;
      try {
        await _capture();
      } catch (_) {
        status = '本地同步日志写入失败，记录仍保存在本机';
        notifyListeners();
      }
    },
  );

  void _changed() {
    if (!enabled || !ready || _stopping) return;
    _captureWork.request();
  }

  void _readTimeChanged() {
    if (!enabled || !ready || _stopping) return;
    _captureWork.requestAfterHistoryIdle();
  }

  void _historyChanged(BoxEvent event) {
    if (!enabled || !ready || _stopping) return;
    if (event.deleted) {
      _changed();
    } else {
      _captureWork.requestAfterHistoryIdle();
    }
  }

  void _schedule() {
    if (_timer?.isActive ?? false) return;
    // Local scans coalesce independently; throttle network writes while a
    // player updates its position every few seconds.
    final elapsed = DateTime.now().difference(_lastAttempt ?? DateTime(2000));
    final wait = elapsed.inSeconds >= 30 ? 2 : 30 - elapsed.inSeconds;
    _timer = Timer(Duration(seconds: wait), () => unawaited(_autoSync()));
  }

  void _updateWebDavPolling(AppLifecycleState? state) {
    final foreground =
        state == null ||
        state == AppLifecycleState.resumed ||
        state == AppLifecycleState.inactive;
    if (!enabled ||
        !isWebDavProvider(_config['provider']) ||
        _stopping ||
        !foreground) {
      _webDavPoll?.cancel();
      _webDavPoll = null;
      return;
    }
    // 5 分钟轮询：兼顾多端感知延迟与坚果云 WebDAV 免费额度（600 次/30 分钟）
    _webDavPoll ??= Timer.periodic(
      const Duration(minutes: 5),
      (_) => unawaited(_autoSync()),
    );
  }

  Future<SyncSnapshot> _current() async {
    final library = await LibraryStore.instance.backupSnapshot();
    final shelf = ShelfStore.instance.records();
    final stats = ReadingStatsBackup.capture(
      days: LibraryStore.instance.readTimeSnapshot(),
      kinds: LibraryStore.instance.readTimeKindSnapshot(),
    );
    final groups = ShelfGroupStore.instance.isReady
        ? ShelfGroupStore.instance.backupOrganization()
        : const <String, dynamic>{};

    ReaderMarksBackup? marks;
    if (ReaderBookmarkStore.hiveReady || ReaderUnderlineStore.hiveReady) {
      var bookmarks = const <ReaderBookmark>[];
      var paragraphs = const <ReaderUnderline>[];
      var selections = const <ReaderRangeUnderline>[];
      if (ReaderBookmarkStore.hiveReady) {
        try {
          bookmarks = (await ReaderBookmarkStore.instance.backupSnapshot())
              .where((b) => !b.bookId.startsWith('local_'))
              .toList();
        } catch (_) {}
      }
      if (ReaderUnderlineStore.hiveReady) {
        try {
          final underlines = await ReaderUnderlineStore.instance
              .backupSnapshot();
          paragraphs = underlines.paragraphs
              .where((p) => !p.bookId.startsWith('local_'))
              .toList();
          selections = underlines.selections
              .where((s) => !s.bookId.startsWith('local_'))
              .toList();
        } catch (_) {}
      }
      final candidate = ReaderMarksBackup(
        bookmarks: bookmarks,
        paragraphs: paragraphs,
        selections: selections,
      );
      if (!candidate.isEmpty) marks = candidate;
    }

    TextReplacementsBackup? replacements;
    try {
      await TextReplacementStore.instance.load();
      final tr = TextReplacementStore.instance.snapshot;
      if (tr.rules.isNotEmpty) {
        replacements = TextReplacementsBackup(
          enabled: tr.enabled,
          rules: tr.rules,
        );
      }
    } catch (_) {}

    // 主题与短剧入口不参与多设备同步，各自保留设备本地设置。
    PortableSettingsBackup? settings;
    try {
      final sp = await SharedPreferences.getInstance();
      final st = PortableSettingsStore.captureSettings(sp);
      if (!st.isEmpty) settings = st;
    } catch (_) {}

    return SyncWorker.instance.run<SyncSnapshot>(
      SnapshotFromBackupWork(
        LibraryBackup.capture(
          shelf: shelf,
          history: library.history,
          watched: library.watched,
          groups: groups,
          readingMarks: marks,
          readingStats: stats.isEmpty ? null : stats,
          textReplacements: replacements,
          settings: settings,
        ),
      ),
    );
  }

  static WebDavConfig _upstreamConfig(Map<String, String> config) =>
      WebDavConfig(
        directory: config['endpoint'] ?? '',
        username: config['username'] ?? '',
        password: config['password'] ?? '',
        enabled: true,
        allowInsecureTls: config['allowInsecureTls'] == 'true',
      );

  @override
  Future<WebDavSyncPreview> previewWebDav(Map<String, String> config) async {
    if (!ready) throw const SyncFailure('本机同步存储尚未准备好');
    return _serial(() => _previewWebDav(config));
  }

  Future<WebDavSyncPreview> _previewWebDav(Map<String, String> config) async {
    final current = await _current();
    final prior = _savedWebDav();
    final sameTarget = [
      'endpoint',
      'username',
      'password',
    ].every((key) => prior[key] == config[key]);
    final saved = sameTarget ? await _readProfileState(prior['profile'] ?? '') : null;
    final baseline = saved?.baseline.values ?? const {};
    final document = saved?.document ?? SyncDocument();
    for (final key in {
      ...baseline.keys.cast<String>(),
      ...current.values.keys,
    }) {
      final value = current.values[key];
      if (syncJson(value) == syncJson(baseline[key])) continue;
      document.change(
        key,
        value,
        actor: saved?.actor ?? 'eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee',
        wall:
            (value?['time'] ?? value?['addedAt'] ?? value?['at']) as int? ?? 0,
      );
    }

    late final ({SyncDocument document, LibraryBackup? remote, String revision})
    preview;
    try {
      final upstream = UpstreamWebDavExchange.connect(_upstreamConfig(config));
      try {
        preview = await upstream.preview(
          document,
          requireJournal: saved?.upstreamEstablished == true,
        );
      } finally {
        upstream.close();
      }
    } on WebDavException catch (error) {
      throw SyncFailure(error.message);
    }

    final remote = preview.remote;
    final remoteBackup = remote == null
        ? null
        : SyncSnapshot.fromBackup(remote).toBackup();
    final desired = SyncSnapshot.fromDocument(preview.document);
    final backup = desired.toBackup();
    final localBackup = current.toBackup();
    return WebDavSyncPreview(
      revision: sha256
          .convert(
            utf8.encode(
              syncJson([
                config['endpoint'],
                config['username'],
                config['allowInsecureTls'] == 'true',
                preview.revision,
                current.values,
              ]),
            ),
          )
          .toString(),
      cloudShelf: remoteBackup?.shelf.length ?? 0,
      cloudHistory: remoteBackup?.history.length ?? 0,
      cloudEpisodes: remoteBackup?.episodeCount ?? 0,
      localShelf: localBackup.shelf.length,
      localHistory: localBackup.history.length,
      localEpisodes: localBackup.episodeCount,
      mergedShelf: backup.shelf.length,
      mergedHistory: backup.history.length,
      mergedEpisodes: backup.episodeCount,
      localRemovals: current.values.keys
          .where((key) => !desired.values.containsKey(key))
          .length,
    );
  }

  Future<bool> _capture() async {
    // Explicit sync and in-flight reconciliation already read current history.
    _captureWork.cancelHistoryDelay();
    final snapshot = await _current();
    final pending = _pendingRecovery;
    final captured = await diffLocalSyncCapture(snapshot, _baseline, pending);
    final current = captured.current;
    final firstCapture = _box!.get(_profile) == null;
    final changed = captured.changes.isNotEmpty;
    for (final key in captured.changes.keys) {
      final value = current.values[key];
      // wall 是并发冲突的裁决依据。云端合并层（UpstreamWebDavExchange._merge）
      // 用记录里的业务时间作 wall；本地必须一致，否则后点同步的设备会用
      // "此刻"的 wall 盖掉云端"较早阅读时刻"的真实进度，造成进度倒退。
      // 因此凡带 time/addedAt/at 的记录一律用业务时间，读得靠后的设备胜出。
      // 删除(tombstone)及其它无业务时间的记录没有可比较的阅读时刻，沿用
      // 原回退：首次为 0，其后为设备当前时间，保证本地改动能正常上传。
      final wall = syncBusinessWall(value) ??
          (firstCapture ? 0 : DateTime.now().millisecondsSinceEpoch);
      _document.change(
        key,
        value,
        actor: _actor,
        wall: wall,
      );
    }
    _baseline = current;
    _pendingRecovery = null;
    // Also persist recovery reconciliation when it produced no new operation.
    _journalDirty =
        _journalDirty ||
        changed ||
        pending != null ||
        _box!.get(_profile) == null;
    if (_journalDirty) {
      await _persist();
    }
    return changed;
  }

  SyncTransport _transport() {
    return transportFor(_config);
  }

  Future<void> _autoSync() {
    final state = WidgetsBinding.instance.lifecycleState;
    if (!enabled ||
        state == AppLifecycleState.paused ||
        state == AppLifecycleState.hidden ||
        state == AppLifecycleState.detached) {
      return Future.value();
    }
    return sync();
  }

  @override
  Future<void> sync() {
    if (!ready ||
        !hasSelectedSyncBackend ||
        needsWebDavReview ||
        _stopping ||
        _configuring) {
      return Future.value();
    }
    if (_running != null) return _running!;
    final future = _sync();
    _running = future;
    return future.whenComplete(() => _running = null);
  }

  Future<void> _applyMerged(SyncSnapshot desired) async {
    final backup = await prepareMergedSyncApply(desired, _baseline);
    if (backup == null) return;
    // Capture a local pre-sync snapshot before mutating local stores so the
    // user can one-tap roll back any unexpected remote merge.
    BackupSnapshotMeta? snapshot;
    try {
      snapshot = await BackupSnapshotStore.instance.capture(
        reason: '云端同步合并前自动快照',
      );
    } catch (_) {
      // Snapshot directory may be unavailable in isolated test bindings.
    }
    // Write the intent first so a process death cannot turn a downloaded
    // deletion into a fresh local add on next startup.
    await _persist(pending: desired.values);
    _pendingRecovery = desired.values;
    try {
      final shelfApplied = await ShelfStore.instance.applySyncedRecords(
        incoming: backup.shelf,
        acceptsCurrent: (shelf) => SyncSnapshot.fromBackup(
          LibraryBackup.capture(shelf: shelf, history: [], watched: {}),
        ).sameDomain(_baseline, 's|'),
      );
      if (shelfApplied) _baseline.replaceDomain(desired, 's|');
      final libraryApplied = await LibraryStore.instance.applySyncedRecords(
        history: backup.history,
        watched: backup.watched,
        acceptsCurrent: (history, watched) {
          final current = SyncSnapshot.fromBackup(
            LibraryBackup.capture(
              shelf: [],
              history: history,
              watched: watched,
            ),
          );
          return current.sameDomain(_baseline, 'h|') &&
              current.sameDomain(_baseline, 'w|');
        },
      );
      if (libraryApplied) {
        _baseline.replaceDomain(desired, 'h|');
        _baseline.replaceDomain(desired, 'w|');
      }

      // Expanded sync domains: reading stats, groups, marks, rules, themes, settings.
      if (!desired.sameDomain(_baseline, 'rt|')) {
        if (backup.readingStats case final stats? when !stats.isEmpty) {
          await LibraryStore.instance.mergeReadTimeBackup(
            days: stats.days,
            kinds: stats.kinds,
          );
        }
        _baseline.replaceDomain(desired, 'rt|');
      }
      if ((!desired.sameDomain(_baseline, 'gp|') ||
              !desired.sameDomain(_baseline, 'ga|')) &&
          ShelfGroupStore.instance.isReady) {
        if (backup.groups.isNotEmpty) {
          await ShelfGroupStore.instance.mergeBackup(backup.groups);
        }
        _baseline.replaceDomain(desired, 'gp|');
        _baseline.replaceDomain(desired, 'ga|');
      }
      if (!desired.sameDomain(_baseline, 'bm|') ||
          !desired.sameDomain(_baseline, 'up|') ||
          !desired.sameDomain(_baseline, 'ur|')) {
        if (backup.readingMarks case final marks? when !marks.isEmpty) {
          if (ReaderBookmarkStore.hiveReady && marks.bookmarks.isNotEmpty) {
            await ReaderBookmarkStore.instance.mergeBackup(marks.bookmarks);
          }
          if (ReaderUnderlineStore.hiveReady &&
              (marks.paragraphs.isNotEmpty || marks.selections.isNotEmpty)) {
            await ReaderUnderlineStore.instance.mergeBackup(
              marks.paragraphs,
              marks.selections,
            );
          }
        }
        _baseline.replaceDomain(desired, 'bm|');
        _baseline.replaceDomain(desired, 'up|');
        _baseline.replaceDomain(desired, 'ur|');
      }
      if (!desired.sameDomain(_baseline, 'tr|') ||
          !desired.sameDomain(_baseline, 'trm|')) {
        if (backup.textReplacements case final tr? when !tr.isEmpty) {
          await TextReplacementStore.instance.mergeBackup(tr);
        }
        _baseline.replaceDomain(desired, 'tr|');
        _baseline.replaceDomain(desired, 'trm|');
      }
      // 旧云端快照里的主题记录只推进基线，不再应用到本机；短剧入口同理被白名单忽略。
      if (!desired.sameDomain(_baseline, 'th|') ||
          !desired.sameDomain(_baseline, 'thp|')) {
        _baseline.replaceDomain(desired, 'th|');
        _baseline.replaceDomain(desired, 'thp|');
      }
      final settingsChanged = !desired.sameDomain(_baseline, 'st|');
      if (settingsChanged) {
        try {
          final sp = await SharedPreferences.getInstance();
          if (backup.settings != null && !backup.settings!.isEmpty) {
            await PortableSettingsStore.applySettings(sp, backup.settings!);
          }
          await PortableSettingsStore.reloadAllInMemoryStores(sp);
        } catch (_) {}
        _baseline.replaceDomain(desired, 'st|');
      }

      _pendingRecovery = null;
      await _persist();
      await _capture(); // Capture user writes that raced the conditional apply.
    } catch (_) {
      if (snapshot != null) {
        try {
          await BackupSnapshotStore.instance.rollback(snapshot.id);
        } catch (_) {}
      }
      rethrow;
    }
  }

  /// Rolls back to a local snapshot while paused inside the serial sync queue
  /// so active auto-sync records the rolled-back state with a newer version.
  Future<void> rollbackToSnapshot(String snapshotId) async {
    if (!ready) {
      await BackupSnapshotStore.instance.rollback(snapshotId);
      return;
    }
    await _serial(() async {
      await BackupSnapshotStore.instance.rollback(snapshotId);
      if (enabled) {
        await _capture();
      }
    });
  }

  Future<void> _sync() async {
    busy = true;
    status = '正在收集本机记录…';
    notifyListeners();
    _timer?.cancel();
    _lastAttempt = DateTime.now();
    final started = DateTime.now();
    final marks = <String, int>{};
    void mark(String phase) =>
        marks[phase] = DateTime.now().difference(started).inMilliseconds;
    SyncTransport? transport;
    var didPublish = false;
    var slotCount = 0;
    var skippedSlots = 0;
    try {
      await _serial(_capture);
      mark('capture1');
      status = '正在读取云端记录…';
      notifyListeners();
      if (_config['provider'] == 'webdav') {
        final upstream = UpstreamWebDavExchange.connect(
          _upstreamConfig(_config),
        );
        _activeUpstream = upstream;
        final published = await _serial(() async => _document.copy());
        final merged = await upstream
            .sync(
              published,
              requireJournal: _upstreamEstablished,
            )
            .timeout(
              const Duration(minutes: 3),
              onTimeout: () => throw const SyncFailure(
                '读取云端记录超时，已保留本机记录，将自动重试',
              ),
            );
        status = '正在合并多端记录…';
        notifyListeners();
        final serverVersion = await _documentVersion(merged);
        await _serial(() async {
          await _capture();
          final (document, snapshot) = await _reconcileWebDav(
            merged,
            _document,
          );
          _document = document;
          _upstreamEstablished = true;
          await _applyMerged(snapshot);
          lastSuccess = DateTime.now();
          await _persist();
          if (await _documentVersion(_document) != serverVersion) {
            _schedule();
          }
        });
        mark('done');
        AppLog.i('sync', 'event=done provider=webdav $marks');
        _failures = 0;
        status = '同步完成';
        return;
      }
      transport = _transport();
      _activeTransport = transport;
      // 阿里云盘每槽「取下载链接 + 下载」是两次 HTTPS 往返；3 路并发在 RK3566
      // 等低配机上比 6 路更稳，避免 TLS/DNS 争用导致超时重试。
      final exchange = SyncExchange(
        transport,
        parallelReads: transport is AliSyncTransport ? 3 : 1,
      );
      final slots = await exchange
          .readAll(
            prepare: _config['provider'] != 'webdav-compat',
            cachedFingerprints: _slotFingerprints,
            mark: mark,
            onStatus: (text) {
              status = text;
              notifyListeners();
            },
          )
          .timeout(
            const Duration(minutes: 3),
            onTimeout: () => throw const SyncFailure(
              '读取云端记录超时，已保留本机记录，将自动重试',
            ),
          );
      slotCount = slots.length;
      skippedSlots = exchange.unchangedSlots.length;
      mark('read');
      status = '正在合并多端记录…';
      notifyListeners();
      // readAll 已经取过指纹，直接复用，避免多一次目录列举。
      final currentFingerprints = exchange.lastFingerprints;
      // readAll 在指纹全命中时返回空 Map，表示复用了本地已合并文档。
      final skippedDownload = slots.isEmpty &&
          currentFingerprints.isNotEmpty &&
          _slotFingerprints.isNotEmpty;
      late SyncSlot outgoing;
      late String fingerprint;
      late Uint8List encoded;
      await _serial(() async {
        await _capture();
        final prepared = await SyncWorker.instance.run(
          PreparePublishWork(
            _document,
            slots.values.toList(),
            _actor,
            _sequence,
          ),
        );
        _document = prepared.merged;
        _sequence = prepared.sequence;
        outgoing = prepared.outgoing;
        fingerprint = prepared.fingerprint;
        encoded = prepared.bytes;
        await _applyMerged(SyncSnapshot.fromDocument(prepared.merged));
      });
      mark('merge');
      status = '正在写回云端…';
      notifyListeners();
      // 锁屏/休眠会冻结整个进程，恢复后网络常常还没重连；此时继续写回
      // 只会卡到超时并报整轮失败，直接快速失败让下一次同步接管。
      // 合并是纯本地 worker 计算，正常远低于 12s；阈值收紧以缩短冻结后的等待。
      final mergeElapsed =
          marks['merge']! - (marks['read'] ?? marks['capture1']!);
      if (mergeElapsed > 12000) {
        didPublish = false;
        AppLog.w(
          'sync',
          'stalled merge=${mergeElapsed}ms total=${marks['merge']}ms',
        );
        throw const CloudTransientFailure('云盘连接中断，请稍后重试');
      }
      // Recreate our slots if a user intentionally changed/emptied the folder.
      // 逐槽跳过时本机槽未变则不必重复写回。
      final ownSlotsCached = exchange.unchangedSlots.contains('$_actor.a.json') &&
          exchange.unchangedSlots.contains('$_actor.b.json');
      didPublish = fingerprint != _published ||
          (!skippedDownload && !slots.containsKey(_actor) && !ownSlotsCached);
      if (didPublish) {
        await exchange.publish(outgoing, encodedBytes: encoded);
      }
      mark('publish');
      if (currentFingerprints.isNotEmpty) {
        _slotFingerprints = didPublish
            ? await transport.fingerprints()
            : currentFingerprints;
      }
      await _serial(() async {
        if (didPublish) _sequence = outgoing.sequence;
        _published = fingerprint;
        lastSuccess = DateTime.now();
        await _persist();
        if (syncJson(_document.toJson()) !=
            syncJson(outgoing.document.toJson())) {
          _schedule();
        }
      });
      mark('persist');
      // 写入人类可读的设备/备份时间清单（仅展示，失败不影响同步）。
      if (!skippedDownload && transport is WebDavSyncTransport) {
        await transport.writeReadableIndex(
          buildReadableIndex(slots.values, outgoing),
        );
      }
      await _pruneObsoleteSlots(transport, exchange.obsoleteSlots);
      await _pruneStaleSlots(transport);
      mark('done');
      AppLog.i(
        'sync',
        'event=done provider=${_config['provider']} '
        'slots=$slotCount skipped=$skippedSlots published=$didPublish '
        'total=${marks['done']}ms $marks',
      );
      _failures = 0;
      status = '同步完成';
    } catch (error, stack) {
      _failures++;
      mark('failed');
      AppLog.w(
        'sync',
        'event=failed provider=${_config['provider']} '
        'slots=$slotCount skipped=$skippedSlots published=$didPublish '
        'total=${marks['failed']}ms $marks error=$error',
        error: error,
        stack: stack,
      );
      status = error is SyncFailure
          ? error.message
          : error is WebDavException
          ? error.message
          : error is FormatException
          ? error.message
          : error is StateError
          ? '同步计算异常，已保留本机记录'
          : '同步未完成，本机记录已保留';
      if (enabled && !_stopping) {
        // 锁屏唤醒后 Wi-Fi 往往稍晚才恢复，首次失败 6s 后即重试，
        // 连续失败再逐步退避，避免一次抖动让用户干等 30~300s。
        const backoff = [6, 12, 25, 60, 120];
        final delay = backoff[min(_failures - 1, backoff.length - 1)];
        _timer = Timer(
          Duration(seconds: delay),
          () => unawaited(_autoSync()),
        );
      }
    } finally {
      transport?.close();
      _activeUpstream?.close();
      _activeUpstream = null;
      _activeTransport = null;
      busy = false;
      notifyListeners();
    }
  }

  /// 同步成功后清理长期不用的历史设备槽，保留最近活跃 2 台与本机。
  /// 清理失败绝不影响同步结果。
  /// 清理云端旧协议/格式不兼容的残留槽，避免每次同步重复下载解码。
  Future<void> _pruneObsoleteSlots(
    SyncTransport transport,
    Set<String> obsolete,
  ) async {
    if (obsolete.isEmpty) return;
    final names = obsolete.where(syncSlotPattern.hasMatch).take(4).toList();
    for (final name in names) {
      try {
        await transport.delete(name);
        AppLog.i('sync', 'slotPruned $name');
      } catch (e) {
        AppLog.w('sync', 'slotPruneFailed $name $e');
      }
    }
  }

  Future<void> _pruneStaleSlots(SyncTransport transport) async {
    final last = _lastPrune;
    if (last != null && DateTime.now().difference(last) < const Duration(hours: 24)) {
      return;
    }
    try {
      final updated = await transport.updatedAt();
      if (updated.isEmpty) return;
      final victims = staleSlotsToDelete(updated, _actor);
      for (final name in victims) {
        await transport.delete(name);
      }
      if (victims.isNotEmpty) _lastPrune = DateTime.now();
    } catch (_) {}
  }

  /// 生成人类可读的同步清单：把每台设备的 32 位码映射成短标识，并给出
  /// 该设备快照里最新一条业务时间（作为"备份时间"）。仅用于网盘里查看。
  static String buildReadableIndex(Iterable<SyncSlot> slots, SyncSlot outgoing) {
    final all = <SyncSlot>[...slots, outgoing];
    final byDevice = <String, SyncSlot>{};
    for (final s in all) {
      final prev = byDevice[s.device];
      if (prev == null || s.sequence > prev.sequence) byDevice[s.device] = s;
    }
    final buf = StringBuffer()
      ..writeln('梨子阅读 · 多端同步目录')
      ..writeln('========================')
      ..writeln()
      ..writeln('下面的 {设备码}.a/b.json 是多端合并协议的快照文件（内容含校验，'
          '请勿手工改名或删除）。本清单方便你一眼看清每台设备与最近备份时间。')
      ..writeln();
    final now = DateTime.now().toLocal().toIso8601String().replaceAll(':', '-').split('.').first;
    for (final entry in byDevice.entries) {
      final device = entry.key;
      final slot = entry.value;
      final isMe = device == outgoing.device;
      final short = device.substring(0, 8);
      // 取该设备文档里最大的业务时间作为"最近阅读/备份时间"。
      var latestMs = 0;
      for (final v in slot.document.records.values.expand((e) => e)) {
        if (v.wall > latestMs) latestMs = v.wall;
      }
      final when = latestMs > 0
          ? DateTime.fromMillisecondsSinceEpoch(latestMs)
              .toLocal().toIso8601String().replaceAll(':', '-').split('.').first
          : '未知';
      buf
        ..writeln('设备：${isMe ? '本机（$short）' : short}')
        ..writeln('标识：$device')
        ..writeln('快照版本：${slot.sequence}')
        ..writeln('最近备份时间：$when')
        ..writeln();
    }
    buf.writeln('本机本次同步：$now');
    return buf.toString();
  }

  static Future<String> _documentVersion(SyncDocument document) =>
      SyncWorker.instance.run<String>(DocumentVersionWork(document));

  static Future<(SyncDocument, SyncSnapshot)> _reconcileWebDav(
    SyncDocument merged,
    SyncDocument local,
  ) => SyncWorker.instance.run<({SyncDocument document, SyncSnapshot snapshot})>(
    ReconcileWebDavWork(merged, local),
  ).then((r) => (r.document, r.snapshot));

  /// Called before closing Hive on desktop, and by integration tests. Cancels
  /// network IO but flushes the local journal; no reading records are removed.
  Future<void> shutdown() async {
    _stopping = true;
    _captureWork.cancelHistoryDelay();
    _timer?.cancel();
    _webDavPoll?.cancel();
    _autoBackupTimer?.cancel();
    _activeTransport?.close();
    _activeUpstream?.close();
    await _running;
    if (_box == null) return;
    await _historySubscription?.cancel();
    _historySubscription = null;
    LibraryStore.instance.watchedListenable.removeListener(_changed);
    LibraryStore.instance.readTimeListenable.removeListener(_readTimeChanged);
    ShelfStore.instance.listenable.removeListener(_changed);
    ShelfGroupStore.instance.listenable.removeListener(_changed);
    TextReplacementStore.instance.changes.removeListener(_changed);
    WidgetsBinding.instance.removeObserver(this);
    if (enabled) await _serial(_capture);
    _timer?.cancel();
    SyncWorker.instance.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _updateWebDavPolling(state);
    if (state == AppLifecycleState.paused) _changed();
    if (state == AppLifecycleState.resumed &&
        enabled &&
        !busy &&
        !_stopping &&
        (_failures > 0 ||
            lastSuccess == null ||
            DateTime.now().difference(lastSuccess!) >
                const Duration(seconds: 30))) {
      // 从锁屏/后台回到前台时网络已恢复，立即追平，不必等退避计时器到期。
      _timer?.cancel();
      unawaited(_autoSync());
    }
  }
}
