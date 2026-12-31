import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'package:pearead/models/legado_book_source.dart';
import 'package:pearead/pages/legado_book_pages.dart';
import 'package:pearead/services/legado_book_service.dart';
import 'package:pearead/services/legado_reader_bridge.dart';
import 'package:pearead/services/legado_source_store.dart';
import 'package:pearead/services/plugin_manager.dart';
import 'package:pearead/widgets/book_source_switcher.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const searchOnlyLegado = LegadoBookSource(
    bookSourceUrl: 'https://search-only.example.test',
    bookSourceName: '纯搜索社区源',
    bookSourceGroup: '精选',
    searchUrl: 'https://search-only.example.test/s?q={{key}}',
    ruleSearch: LegadoSearchRule(
      bookList: '.item',
      name: 'a@text',
      bookUrl: 'a@href',
    ),
  );

  const exploreLegado = LegadoBookSource(
    bookSourceUrl: 'https://explore.example.test',
    bookSourceName: '带发现社区源',
    exploreUrl: '男生::https://explore.example.test/man',
    searchUrl: 'https://explore.example.test/s?q={{key}}',
    ruleSearch: LegadoSearchRule(
      bookList: '.item',
      name: 'a@text',
      bookUrl: 'a@href',
    ),
  );

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    LegadoSourceStore.instance.resetForTest();
  });

  test(
    'LegadoReaderBridge remembers book metadata and produces scoped IDs',
    () async {
      const book = LegadoBookItem(
        sourceUrl: 'https://search-only.example.test',
        sourceName: '纯搜索社区源',
        bookUrl: 'https://search-only.example.test/book/42',
        name: '凡人修仙传',
        author: '忘语',
      );
      expect(LegadoReaderBridge.isLegadoBookId(book.scopedBookId), isTrue);

      await LegadoReaderBridge.rememberBook(searchOnlyLegado, book);
      final loaded = await LegadoReaderBridge.loadRememberedBook(
        book.scopedBookId,
      );
      expect(loaded, isNotNull);
      expect(loaded!.name, '凡人修仙传');
      expect(loaded.bookUrl, book.bookUrl);

      final media = LegadoReaderBridge.toShelfMediaItem(searchOnlyLegado, book);
      expect(LegadoReaderBridge.isLegadoItem(media), isTrue);
      expect(media.source, searchOnlyLegado.sourceKey);
    },
  );

  testWidgets(
    'BookSourceSwitcherChip switches between default, Legado, and WASM sources side-by-side',
    (tester) async {
      await LegadoSourceStore.instance.upsertAll([
        searchOnlyLegado,
        exploreLegado,
      ]);
      await PluginManager.instance.setActiveSource(null);
      await LegadoSourceStore.instance.setActiveSource(null);

      await tester.pumpWidget(
        const MaterialApp(
          home: Scaffold(body: Center(child: BookSourceSwitcherChip())),
        ),
      );
      expect(find.text('默认书源'), findsOneWidget);

      await tester.tap(find.text('默认书源'));
      await tester.pumpAndSettle();

      expect(find.text('内置默认（番茄）'), findsOneWidget);
      expect(find.text('Legado / 订阅书源集合'), findsOneWidget);
      expect(find.text('WASM 书源插件（并列切换）'), findsOneWidget);
      // 首页切换面板不再默认展开书源列表，统一收进「书源集合」入口。
      expect(find.text('书源集合'), findsOneWidget);
      expect(find.text('纯搜索社区源'), findsNothing);
      expect(find.text('带发现社区源'), findsNothing);

      await tester.tap(find.text('书源集合'));
      await tester.pumpAndSettle();
      expect(find.text('书源集合（2）'), findsOneWidget);
      expect(find.text('纯搜索社区源'), findsOneWidget);
      expect(find.text('带发现社区源'), findsOneWidget);

      await tester.tap(find.text('带发现社区源'));
      await tester.pumpAndSettle();

      expect(LegadoSourceStore.instance.activeSource?.bookSourceName, '带发现社区源');
      expect(PluginManager.instance.activePlugin, isNull);
    },
  );

  testWidgets(
    'LegadoSourceHomeBody shows explicit degradation when source has no exploreUrl',
    (tester) async {
      await tester.pumpWidget(
        const MaterialApp(
          home: Scaffold(body: LegadoSourceHomeBody(source: searchOnlyLegado)),
        ),
      );
      await tester.pumpAndSettle();

      expect(find.text('当前 Legado 书源未配置「发现」频道'), findsOneWidget);
      expect(find.text('搜索本书源'), findsWidgets);
      expect(find.text('切回默认书源'), findsOneWidget);
    },
  );
}
