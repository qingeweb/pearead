import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:pearead/services/reader_preferences.dart';
import 'package:pearead/widgets/reader/reader_turn_motion.dart';
import 'package:pearead/widgets/wenku/src/performance_preferences.dart';

void main() {
  testWidgets('墨水屏保留 shader 翻页特效并关闭普通动画', (tester) async {
    late ReaderPageTurnStyle einkInk;
    late ReaderPageTurnStyle einkSoftWipe;
    late ReaderPageTurnStyle einkCloud;
    late ReaderPageTurnStyle einkSlide;
    late ReaderPageTurnStyle normalInk;

    await tester.pumpWidget(
      MaterialApp(
        home: Builder(
          builder: (context) {
            einkInk = effectiveReaderTurnStyle(
              context,
              style: ReaderPageTurnStyle.ink,
              eink: true,
            );
            einkSoftWipe = effectiveReaderTurnStyle(
              context,
              style: ReaderPageTurnStyle.softWipe,
              eink: true,
            );
            einkCloud = effectiveReaderTurnStyle(
              context,
              style: ReaderPageTurnStyle.cloud,
              eink: true,
            );
            einkSlide = effectiveReaderTurnStyle(
              context,
              style: ReaderPageTurnStyle.slide,
              eink: true,
            );
            normalInk = effectiveReaderTurnStyle(
              context,
              style: ReaderPageTurnStyle.ink,
            );
            return const SizedBox.shrink();
          },
        ),
      ),
    );

    expect(einkInk, ReaderPageTurnStyle.ink);
    expect(einkSoftWipe, ReaderPageTurnStyle.softWipe);
    expect(einkCloud, ReaderPageTurnStyle.cloud);
    expect(einkSlide, ReaderPageTurnStyle.none);
    expect(normalInk, ReaderPageTurnStyle.ink);
  });

  testWidgets('阅读页的 App 级 reduceMotion 不再误关墨水屏 shader 特效',
      (tester) async {
    late ReaderPageTurnStyle shaderInEink;
    late ReaderPageTurnStyle slideInEink;
    late ReaderPageTurnStyle normalInk;

    await tester.pumpWidget(
      MaterialApp(
        home: PerformanceScope(
          preferences: const PerformancePreferences(enabled: true),
          explicitReduceMotion: true,
          child: Builder(
            builder: (context) {
              shaderInEink = effectiveReaderTurnStyle(
                context,
                style: ReaderPageTurnStyle.cloud,
                eink: true,
              );
              slideInEink = effectiveReaderTurnStyle(
                context,
                style: ReaderPageTurnStyle.slide,
                eink: true,
              );
              normalInk = effectiveReaderTurnStyle(
                context,
                style: ReaderPageTurnStyle.ink,
              );
              return const SizedBox.shrink();
            },
          ),
        ),
      ),
    );

    expect(shaderInEink, ReaderPageTurnStyle.cloud);
    expect(slideInEink, ReaderPageTurnStyle.none);
    expect(normalInk, ReaderPageTurnStyle.none);
  });
}
