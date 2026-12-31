import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import '../pages/legado_subscription_catalog_page.dart';
import 'legado_source_io.dart';
import 'legado_source_store.dart';
import 'legado_subscription_store.dart';

/// 接收 Android `yuedu://rsssource/importonline?src=...` 与
/// `yuedu://booksource/importonline?src=...` 点击打开事件。
class LegadoDeeplinkService {
  LegadoDeeplinkService._();

  static final instance = LegadoDeeplinkService._();

  final ValueNotifier<String?> incoming = ValueNotifier<String?>(null);
  bool _started = false;

  void start() {
    if (_started || defaultTargetPlatform != TargetPlatform.android) return;
    _started = true;
    const channel = MethodChannel('pearead/deeplink');
    channel.setMethodCallHandler((call) async {
      if (call.method == 'onLink' && call.arguments is String) {
        incoming.value = call.arguments as String;
      }
    });
    channel.invokeMethod<String>('takeInitialLink').then((link) {
      if (link != null && link.isNotEmpty) incoming.value = link;
    }).catchError((_) {});
  }
}

/// 处理点击 yuedu:// 链接：订阅源规则先保存并打开分类选择页，
/// 书源单链直接导入并合并到书源库。
Future<void> handleLegadoDeeplink(BuildContext context, String link) async {
  void snack(String msg) {
    if (!context.mounted) return;
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(SnackBar(content: Text(msg)));
  }

  try {
    if (LegadoSourceIo.isRssSubscriptionLink(link)) {
      final sub = await LegadoSubscriptionStore.instance.add(link);
      if (!context.mounted) return;
      await Navigator.push<void>(
        context,
        MaterialPageRoute<void>(
          builder: (_) => LegadoSubscriptionCatalogPage(sub: sub),
        ),
      );
      return;
    }
    if (LegadoSourceIo.isYueduImportLink(link)) {
      final sources = await LegadoSourceIo.importFromYueduLink(link);
      final res = await LegadoSourceStore.instance.upsertAll(sources);
      snack('已导入书源：新增 ${res.added} 个，更新 ${res.updated} 个');
    }
  } catch (e) {
    snack('导入链接失败：$e');
  }
}
