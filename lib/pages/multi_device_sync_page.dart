import 'package:material_ui/material_ui.dart';
import 'package:flutter_lucide/flutter_lucide.dart';

import '../services/sync/multi_device_sync_service.dart';
import '../services/sync/sync_settings_store.dart';
import '../services/sync/sync_setup_session.dart';
import '../services/sync/sync_transport.dart';
import '../widgets/settings/settings_widgets.dart';
import 'backup_snapshots_page.dart';
import 'lan_sync_page.dart';
import 'sync_setup_page.dart';

class MultiDeviceSyncPage extends StatefulWidget {
  const MultiDeviceSyncPage({
    super.key,
    this.store,
    this.openSession,
    this.login,
  });
  final SyncSettingsStore? store;
  final SyncSetupFactory? openSession;
  final CloudSyncLogin? login;
  @override
  State<MultiDeviceSyncPage> createState() => _MultiDeviceSyncPageState();
}

class _MultiDeviceSyncPageState extends State<MultiDeviceSyncPage> {
  late final store = widget.store ?? MultiDeviceSyncService.instance;
  late bool expanded = store.enabled;
  late String provider = needsReview
      ? 'webdav'
      : store.config['provider'] ?? 'webdav';
  bool updating = false;
  bool initializing = false;
  bool configuring = false;
  String? initializationError;
  bool get needsReview => switch (store) {
    final WebDavSyncSettings settings => settings.needsWebDavReview,
    _ => false,
  };
  bool get showWebDavReview => provider == 'webdav' && needsReview;
  bool get configured =>
      store.config['provider'] == provider &&
      (store.configFor(provider)['endpoint']?.isNotEmpty ?? false);

  @override
  void initState() {
    super.initState();
    if (store is MultiDeviceSyncService) {
      (store as MultiDeviceSyncService).pauseAutoSync = true;
      initialize();
    }
  }

  @override
  void dispose() {
    if (store is MultiDeviceSyncService) {
      (store as MultiDeviceSyncService).pauseAutoSync = false;
    }
    super.dispose();
  }

  Future<void> initialize() async {
    setState(() {
      initializing = true;
      initializationError = null;
    });
    final service = store as MultiDeviceSyncService;
    String? failure;
    try {
      await service.initialize();
    } catch (error) {
      failure = error is StateError ? '本机数据尚未准备好，请稍后重试' : service.status;
    }
    if (!mounted) return;
    setState(() {
      initializing = false;
      if (service.ready) {
        expanded = store.enabled;
        provider = needsReview
            ? 'webdav'
            : store.config['provider'] ?? 'webdav';
      } else {
        initializationError = failure ?? service.status;
      }
    });
  }

  void notice(String message) => ScaffoldMessenger.of(
    context,
  ).showSnackBar(SnackBar(content: Text(message)));

  Future<void> toggle(bool value) async {
    setState(() {
      expanded = value;
      updating = true;
    });
    try {
      if (!value || (configured && !needsReview)) {
        await store.setAutoSync(value);
      }
    } catch (error) {
      if (mounted) {
        setState(() => expanded = store.enabled);
        notice(error is SyncFailure ? error.message : '设置未能保存，请重试');
      }
    } finally {
      if (mounted) setState(() => updating = false);
    }
  }

  Future<void> chooseProvider() async {
    final selected = await showDialog<String>(
      context: context,
      builder: (dialog) => SimpleDialog(
        title: const Text('存储服务'),
        children: [
          RadioGroup<String>(
            groupValue: provider,
            onChanged: (value) {
              if (value != null) Navigator.pop(dialog, value);
            },
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                for (final item in SyncProvider.values.where(
                  (item) => item.available,
                ))
                  RadioListTile<String>(
                    value: item.id,
                    title: Text(
                      item.id == 'weiyun' ? '${item.title}（操作繁琐）' : item.title,
                    ),
                  ),
              ],
            ),
          ),
        ],
      ),
    );
    if (selected == null || !mounted) return;
    setState(() {
      provider = selected;
      configuring = true;
    });
  }

  Future<void> chooseAutoSyncInterval() async {
    final minutes = autoSyncIntervalChoices.isEmpty
        ? defaultAutoSyncIntervalMinutes
        : await showDialog<int>(
            context: context,
            builder: (dialog) => SimpleDialog(
              title: const Text('定时自动备份间隔'),
              children: [
                RadioGroup<int>(
                  groupValue: store.autoSyncIntervalMinutes,
                  onChanged: (value) {
                    if (value != null) Navigator.pop(dialog, value);
                  },
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      for (final choice in autoSyncIntervalChoices)
                        RadioListTile<int>(
                          value: choice,
                          title: Text(autoSyncIntervalLabels[choice]!),
                          subtitle: choice == 0
                              ? const Text('仅手动同步')
                              : const Text('联网时按此间隔自动同步备份'),
                        ),
                    ],
                  ),
                ),
              ],
            ),
          );
    if (minutes == null || !mounted) return;
    try {
      await store.setAutoSyncInterval(minutes);
    } catch (_) {
      notice('设置未能保存，请重试');
    }
  }

  String get currentEndpoint =>
      store.configFor(provider)['endpoint'] ?? '';

  void onSetupSaved() {
    if (!mounted) return;
    setState(() {
      configuring = false;
      provider = needsReview ? 'webdav' : store.config['provider'] ?? provider;
      expanded = store.enabled;
    });
  }

  void closeSetup() {
    if (!mounted) return;
    setState(() => configuring = false);
  }

  @override
  Widget build(BuildContext context) => PopScope(
    canPop: !configuring,
    onPopInvokedWithResult: (didPop, _) {
      if (!didPop) closeSetup();
    },
    child: SettingsScaffold(
      title: configuring ? '存储服务' : '同步设置',
      actions: configuring
          ? [
              TextButton(
                onPressed: closeSetup,
                child: const Text('返回'),
              ),
            ]
          : null,
      body: ListenableBuilder(
        listenable: store,
        builder: (context, _) {
          if (initializing) {
            return const Center(child: CircularProgressIndicator());
          }
          if (initializationError case final message?) {
            return Center(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Padding(
                    padding: const EdgeInsets.all(16),
                    child: Text(message, textAlign: TextAlign.center),
                  ),
                  TextButton(onPressed: initialize, child: const Text('重试')),
                ],
              ),
            );
          }
          if (configuring) {
            return ListView(
              padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
              children: [
                SettingsGroupCard(
                  children: [
                    SyncSetupForm(
                      provider: provider,
                      store: store,
                      openSession: widget.openSession ?? openSyncSetup,
                      login: widget.login ?? loginCloudSync,
                      onSaved: onSetupSaved,
                    ),
                  ],
                ),
              ],
            );
          }
          return ListView(
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
            children: [
                SettingsGroupCard(
                  children: [
                    SettingsRow(
                      title: '局域网同步',
                      icon: LucideIcons.wifi,
                      iconTile: true,
                      onTap: () => Navigator.of(context).push(
                        MaterialPageRoute<void>(
                          builder: (_) => const LanSyncPage(),
                        ),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 16),
                SettingsGroupCard(
                  children: [
                    SettingsRow(
                      title: '启用自动同步',
                    icon: LucideIcons.refresh_cw,
                    iconTile: true,
                    subtitle:
                        '同步收藏、阅读进度、已看剧集、阅读统计、分组、书签划线、替换规则、主题与便携设置',
                    trailing: SettingsSwitch(
                      value: expanded || store.enabled,
                      semanticLabel: '启用自动同步',
                      onChanged: updating ? null : toggle,
                    ),
                  ),
                ],
              ),
              if (expanded ||
                  store.enabled ||
                  showWebDavReview ||
                  configured) ...[
                const SizedBox(height: 16),
                SettingsGroupCard(
                  children: [
                    SettingsRow(
                      title: '存储服务',
                      icon: LucideIcons.cloud,
                      iconTile: true,
                      value: SyncProvider.byId(provider).available
                          ? SyncProvider.byId(provider).title
                          : '请选择',
                      onTap: chooseProvider,
                    ),
                    SettingsRow(
                      title: '配置',
                      icon: LucideIcons.folder,
                      iconTile: true,
                      value: currentEndpoint.isEmpty ? '未配置' : currentEndpoint,
                      onTap: () => setState(() => configuring = true),
                    ),
                  ],
                ),
                if (configured && !needsReview) ...[
                  const SizedBox(height: 16),
                  SettingsGroupCard(
                    children: [
                      SettingsRow(
                        title: store.busy ? '正在同步…' : '立即同步',
                        icon: LucideIcons.refresh_cw,
                        iconTile: true,
                        subtitle: store.status,
                        onTap: store.busy ? null : store.sync,
                      ),
                      SettingsRow(
                        key: const ValueKey('auto-sync-interval'),
                        title: '定时自动备份',
                        icon: LucideIcons.clock,
                        iconTile: true,
                        value:
                            autoSyncIntervalLabels[store.autoSyncIntervalMinutes] ??
                            '每 30 分钟',
                        onTap: store.enabled ? chooseAutoSyncInterval : null,
                      ),
                      SettingsRow(
                        key: const ValueKey('sync-snapshots'),
                        title: '同步前快照与回滚',
                        icon: LucideIcons.clock,
                        iconTile: true,
                        onTap: () => Navigator.of(context).push(
                          MaterialPageRoute<void>(
                            builder: (_) => const BackupSnapshotsPage(),
                          ),
                        ),
                      ),
                    ],
                  ),
                ],
              ],
            ],
          );
        },
      ),
    ),
  );
}
