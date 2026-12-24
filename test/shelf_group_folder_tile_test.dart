import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:pearead/widgets/shelf/shelf_collection_view.dart';
import 'package:pearead/widgets/shelf/shelf_group_folder_tile.dart';
import 'package:pearead/widgets/wenku/book_collection_layout.dart';
import 'package:pearead/widgets/wenku/wenku_reveal.dart';

void main() {
  testWidgets('folder tile shows name and count, and reports taps', (tester) async {
    var taps = 0;
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: Center(
            child: SizedBox(
              width: 120,
              height: 300,
              child: ShelfGroupFolderTile(
                name: '已看完',
                count: 14,
                onTap: () => taps++,
              ),
            ),
          ),
        ),
      ),
    );

    expect(find.text('已看完'), findsOneWidget);
    expect(find.textContaining('14 本'), findsWidgets);
    expect(taps, 0);

    await tester.tap(find.text('14 本'));
    await tester.pumpAndSettle();
    expect(taps, 1);
  });

  testWidgets('folder row shows the same level entry in list mode', (tester) async {
    var taps = 0;
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: ShelfGroupFolderRow(
            name: '已看完',
            count: 14,
            onTap: () => taps++,
          ),
        ),
      ),
    );

    expect(find.text('已看完'), findsOneWidget);
    expect(find.text('14 本 · 分类'), findsOneWidget);
    await tester.tap(find.text('14 本 · 分类'));
    await tester.pumpAndSettle();
    expect(taps, 1);
  });

  testWidgets('folder tile keeps a visible size inside the grid collection', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(800, 900);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: ShelfCollectionView(
            mode: BookCollectionMode.grid,
            density: const BookGridDensity.auto(),
            itemCount: 2,
            regionToolbar: const SizedBox.shrink(),
            padding: EdgeInsets.zero,
            itemBuilder: (context, index) => LoadedContentItem(
              index: index,
              child: index == 0
                  ? ShelfGroupFolderTile(
                      name: '已看完',
                      count: 14,
                      onTap: () {},
                    )
                  : const SizedBox.shrink(),
            ),
            emptyBuilder: (_) => const SizedBox.shrink(),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('已看完'), findsOneWidget);
    expect(tester.getSize(find.byType(ShelfGroupFolderTile)).height,
        greaterThan(60));
    expect(tester.takeException(), isNull);
  });
}
