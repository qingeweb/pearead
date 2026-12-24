import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart' show Size, ThemeMode;
import 'package:shared_preferences/shared_preferences.dart';

import 'package:pearead/pages/settings_page.dart';
import 'package:pearead/services/app_theme.dart';
import 'package:pearead/services/app_theme_style.dart';

import 'support/app_ui_host.dart';

/// 全刷规则位于 App 设置 → 外观设置 → 主题模式下方，且只在墨水屏外观下显示。
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    einkModeNotifier.value = false;
    oledModeNotifier.value = false;
    themeModeNotifier.value = ThemeMode.light;
    einkRefreshModeNotifier.value = EinkRefreshMode.custom;
    einkRefreshIntervalNotifier.value = 10;
    AppThemeStyleStore.instance.value = AppThemeStyle.archive;
  });

  tearDown(() {
    einkModeNotifier.value = false;
    einkRefreshModeNotifier.value = EinkRefreshMode.custom;
    einkRefreshIntervalNotifier.value = 10;
    themeModeNotifier.value = ThemeMode.system;
    AppThemeStyleStore.instance.value = AppThemeStyle.archive;
  });

  Future<void> openAppearance(WidgetTester tester) async {
    tester.view.physicalSize = const Size(400, 900);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final store = AppThemeStyleStore()..value = AppThemeStyle.archive;
    addTearDown(store.dispose);
    await tester.pumpWidget(
      AppUiHost(store: store, home: const SettingsPage()),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('settings-entry-外观设置')));
    await tester.pumpAndSettle();
  }

  testWidgets('全刷规则只在墨水屏外观下出现', (tester) async {
    await openAppearance(tester);
    expect(find.text('全刷规则'), findsNothing);

    einkModeNotifier.value = true;
    await tester.pumpAndSettle();
    expect(find.text('全刷规则'), findsOneWidget);
    expect(find.text('全刷间隔'), findsOneWidget);

    einkModeNotifier.value = false;
    await tester.pumpAndSettle();
    expect(find.text('全刷规则'), findsNothing);
  });

  testWidgets('跟随系统时隐藏页数、自定义时显示', (tester) async {
    einkModeNotifier.value = true;
    await openAppearance(tester);
    expect(find.text('全刷间隔'), findsOneWidget);

    einkRefreshModeNotifier.value = EinkRefreshMode.followSystem;
    await tester.pumpAndSettle();
    expect(find.text('全刷间隔'), findsNothing);
  });
}
