// 验证全局字体最高优先级应用到阅读页 chrome：
// 页眉页脚曾自建 DefaultTextStyle 丢字族，回落成默认黑体。
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import 'package:pearead/services/reader_config_values.dart';
import 'package:pearead/services/reader_device.dart';
import 'package:pearead/services/reader_preferences.dart';
import 'package:pearead/services/system_font_service.dart';
import 'package:pearead/widgets/reader/reader_configurable_tips.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  tearDown(() {
    SystemFontService.instance.fontFamily.value = null;
  });

  testWidgets('页眉页脚显式继承全局字体，不回落默认黑体', (tester) async {
    SystemFontService.instance.fontFamily.value = 'TestGlobalFont';

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: ReaderConfigurableTips(
            style: const ReaderConfigValues({
              'headerMode': 1,
              'tipHeaderLeft': 7,
            }),
            header: true,
            preset: ReaderThemePreset.light,
            status: ReaderDeviceStatus(time: DateTime(2026)),
            bookTitle: '砀山酥梨',
            chapterTitle: '第一章',
            progress: .5,
            chapterIndex: 0,
            chapterCount: 3,
          ),
        ),
      ),
    );

    final bookTitle = find.text('砀山酥梨');
    expect(bookTitle, findsOneWidget);
    // Text 本身不指定字族，检查它继承到的 DefaultTextStyle。
    final defaultStyle = DefaultTextStyle.of(
      tester.element(bookTitle),
    ).style;
    expect(defaultStyle.fontFamily, 'TestGlobalFont');
  });

  testWidgets('未选择全局字体时页眉页脚继承祖先字族', (tester) async {
    SystemFontService.instance.fontFamily.value = null;

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: DefaultTextStyle(
            style: const TextStyle(fontFamily: 'InheritedFont'),
            child: ReaderConfigurableTips(
              style: const ReaderConfigValues({
                'headerMode': 1,
                'tipHeaderLeft': 7,
              }),
              header: true,
              preset: ReaderThemePreset.light,
              status: ReaderDeviceStatus(time: DateTime(2026)),
              bookTitle: '砀山酥梨',
              chapterTitle: '第一章',
              progress: .5,
              chapterIndex: 0,
              chapterCount: 3,
            ),
          ),
        ),
      ),
    );

    final bookTitle = find.text('砀山酥梨');
    expect(bookTitle, findsOneWidget);
    final defaultStyle = DefaultTextStyle.of(
      tester.element(bookTitle),
    ).style;
    expect(defaultStyle.fontFamily, 'InheritedFont');
  });
}
