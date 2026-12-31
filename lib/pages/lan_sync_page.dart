import 'dart:async';

import 'package:flutter/services.dart' show Clipboard, ClipboardData;
import 'package:flutter_lucide/flutter_lucide.dart';
import 'package:material_ui/material_ui.dart';

import '../services/lan_sync_server.dart';
import '../services/sync/multi_device_sync_service.dart';
import '../services/sync/sync_transport.dart';
import '../widgets/settings/settings_widgets.dart';

class LanSyncPage extends StatefulWidget {
  const LanSyncPage({super.key});

  @override
  State<LanSyncPage> createState() => _LanSyncPageState();
}

class _LanSyncPageState extends State<LanSyncPage> {
  LanSyncStatus _status = LanSyncServer.instance.status;
  final List<LanPeerInfo> _peers = [];
  bool _discovering = false;
  bool _syncing = false;
  String? _message;

  @override
  void initState() {
    super.initState();
    LanSyncServer.instance.onStatus = (next) {
      if (mounted) setState(() => _status = next);
    };
    unawaited(_discover());
  }

  @override
  void dispose() {
    LanSyncServer.instance.onStatus = null;
    super.dispose();
  }

  Future<void> _toggle(bool enabled) async {
    if (enabled) {
      await LanSyncServer.instance.start();
    } else {
      await LanSyncServer.instance.stop();
    }
  }

  Future<void> _discover() async {
    setState(() => _discovering = true);
    final peers = await discoverLanPeers();
    if (!mounted) return;
    setState(() {
      _discovering = false;
      _peers
        ..clear()
        ..addAll(peers);
    });
  }

  Future<void> _connect(LanPeerInfo peer) async {
    final ctrl = TextEditingController();
    final code = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(peer.label),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          keyboardType: TextInputType.number,
          maxLength: 6,
          decoration: const InputDecoration(
            labelText: '配对码',
            border: OutlineInputBorder(),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, ctrl.text.trim()),
            child: const Text('连接同步'),
          ),
        ],
      ),
    );
    ctrl.dispose();
    if (code == null || code.isEmpty || !mounted) return;
    await _syncEndpoint(peer.endpoint, code);
  }

  Future<void> _manualConnect() async {
    final hostCtrl = TextEditingController();
    final codeCtrl = TextEditingController();
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('连接局域网设备'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              controller: hostCtrl,
              autofocus: true,
              decoration: const InputDecoration(
                labelText: '地址',
                hintText: 'http://192.168.1.2:47620/pearead/',
                border: OutlineInputBorder(),
              ),
            ),
            const SizedBox(height: 12),
            TextField(
              controller: codeCtrl,
              keyboardType: TextInputType.number,
              maxLength: 6,
              decoration: const InputDecoration(
                labelText: '配对码',
                border: OutlineInputBorder(),
              ),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('连接同步'),
          ),
        ],
      ),
    );
    final host = hostCtrl.text.trim();
    final code = codeCtrl.text.trim();
    hostCtrl.dispose();
    codeCtrl.dispose();
    if (ok != true || host.isEmpty || code.isEmpty || !mounted) return;
    await _syncEndpoint(host, code);
  }

  Future<void> _syncEndpoint(String endpoint, String code) async {
    if (_syncing) return;
    setState(() {
      _syncing = true;
      _message = '正在同步…';
    });
    try {
      final transport = WebDavSyncTransport(endpoint, 'pearead', code);
      await MultiDeviceSyncService.instance.syncWithTransport(transport);
      if (!mounted) return;
      setState(() => _message = MultiDeviceSyncService.instance.status);
    } catch (e) {
      if (!mounted) return;
      setState(() => _message = '同步失败：$e');
    } finally {
      if (mounted) setState(() => _syncing = false);
    }
  }

  @override
  Widget build(BuildContext context) => SettingsScaffold(
        title: '局域网同步',
        body: ListView(
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
          children: [
            SettingsGroupCard(
              children: [
                SettingsRow(
                  title: '本机服务',
                  icon: LucideIcons.radio,
                  iconTile: true,
                  subtitle: _status.running ? _status.endpoint : _status.error,
                  trailing: SettingsSwitch(
                    value: _status.running,
                    semanticLabel: '本机服务',
                    onChanged: _toggle,
                  ),
                ),
                if (_status.running && _status.code != null)
                  SettingsRow(
                    title: '配对码',
                    icon: LucideIcons.key_round,
                    iconTile: true,
                    value: _status.code,
                  ),
                if (_status.running && _status.code != null)
                  SettingsRow(
                    title: '只读日志地址',
                    icon: LucideIcons.file_text,
                    iconTile: true,
                    subtitle: '${_status.endpoint}logs',
                    onTap: () async {
                      await Clipboard.setData(
                        ClipboardData(text: '${_status.endpoint}logs'),
                      );
                      if (!context.mounted) return;
                      ScaffoldMessenger.of(context).showSnackBar(
                        const SnackBar(content: Text('已复制只读日志地址')),
                      );
                    },
                  ),
              ],
            ),
            const SizedBox(height: 16),
            SettingsGroupCard(
              children: [
                SettingsRow(
                  title: _discovering ? '正在发现设备…' : '发现设备',
                  icon: LucideIcons.refresh_cw,
                  iconTile: true,
                  onTap: _discovering ? null : _discover,
                ),
                for (final peer in _peers)
                  SettingsRow(
                    title: peer.label,
                    icon: LucideIcons.monitor,
                    iconTile: true,
                    value: peer.address,
                    onTap: _syncing ? null : () => _connect(peer),
                  ),
                SettingsRow(
                  title: '手动连接',
                  icon: LucideIcons.link,
                  iconTile: true,
                  onTap: _syncing ? null : _manualConnect,
                ),
              ],
            ),
            if (_message != null)
              Padding(
                padding: const EdgeInsets.all(16),
                child: Text(
                  _message!,
                  textAlign: TextAlign.center,
                  style: Theme.of(context).textTheme.bodyMedium,
                ),
              ),
          ],
        ),
      );
}
