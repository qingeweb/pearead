part of 'library_page.dart';

/// 书架页的内容区：四模式容器、立体书架头部、条目与空态。
mixin _LibraryShelfViews on _LibraryShelfChrome {
  /// 浏览历史固定纯列表（design §1.1 #1）；书架 / 收藏共用持久化版式。
  BookCollectionMode get _effectiveMode =>
      _tab == 1 ? BookCollectionMode.list : ShelfViewStore.instance.mode;

  Widget _content(BuildContext context) {
    // Register a theme dependency on the page even when collection slivers
    // reuse their cached row delegates; style changes must refresh padding.
    final style = AppStyleTokens.of(context);
    final books = _visibleEntries;
    final folders = _groupFolderCards(books);
    final mode = _effectiveMode;
    final view = ShelfViewStore.instance.state;
    // 首屏条目沿用上游的入场序列：数据/筛选批次变化时播一次，滚动重建与
    // 隐藏 tab 不重播（`LoadedContentSequence` 在 TickerMode 关闭时静态化）。
    // 分类卡片数量变化也算一次新的首屏，避免增删分类后沿用旧动画批次。
    return LoadedContentSequence(
      generation: ShelfViewStore.instance.isLoaded
          ? (
              _tab,
              mode,
              view.sort,
              view.filter,
              view.source,
              _category,
              folders.length,
            )
          : null,
      child: ShelfCollectionView(
        key: ValueKey('shelf-view-${mode.storageValue}'),
        mode: mode,
        density: view.density,
        itemCount: folders.length + books.length,
        regionToolbar: _toolbar(books.length),
        carousel: mode.hasShelf ? _carousel(books) : null,
        itemBuilder: (context, index) {
          if (index < folders.length) {
            final folder = folders[index];
            return LoadedContentItem(
              key: ValueKey('shelf-group-entrance-${folder.id}'),
              index: index,
              placeholder: mode.isGrid
                  ? const BookGridSkeleton()
                  : const BookRowSkeleton(),
              child: mode.isGrid
                  ? ShelfGroupFolderTile(
                      name: folder.name,
                      count: folder.count,
                      onTap: () => _selectCategory(folder.id),
                    )
                  : ShelfGroupFolderRow(
                      name: folder.name,
                      count: folder.count,
                      onTap: () => _selectCategory(folder.id),
                    ),
            );
          }
          return _tile(books[index - folders.length], mode, index);
        },
        emptyBuilder: (context) => _emptyState(context),
        padding: EdgeInsets.fromLTRB(
          style.pageGutter,
          isWindowsDesktop ? 12 : 0,
          style.pageGutter,
          isWindowsDesktop ? 24.0 : DockLayout.scrollPaddingOf(context),
        ),
        maxContentWidth: isWindowsDesktop || TabletLayout.activeOf(context)
            ? (mode == BookCollectionMode.list ? 1080.0 : 1680.0)
            : null,
        storageKey: PageStorageKey('shelf-$_tab'),
        onGridViewport: (viewport) => _gridViewport = viewport,
      ),
    );
  }

  /// 官方风格的分类文件夹入口：书架「全部」视图、非编辑态出现，
  /// 宫格模式画封面级卡片，列表/立体书架模式画同级列表行。
  /// 计数按当前可见书计算（搜索/筛选后仍自洽；常规书架即官方的全量计数）。
  List<({String id, String name, int count})> _groupFolderCards(
    List<_ShelfEntry> _,
  ) {
    if (_tab != 0 || _editing || _category != ShelfCategory.all) {
      return const [];
    }
    final store = ShelfGroupStore.instance;
    if (!store.isReady || store.groups.isEmpty) return const [];
    final counts = <String, int>{for (final id in store.groups.keys) id: 0};
    // Count against the full shelf: assigned books are hidden from 「全部」,
    // so the visible list can no longer supply group totals.
    for (final entry in _shelf) {
      final group = store.groupOfKey(entry.contentKey);
      if (group == ShelfCategory.unfiled) continue;
      counts[group] = (counts[group] ?? 0) + 1;
    }
    return [
      for (final entry in store.groups.entries)
        (id: entry.key, name: entry.value, count: counts[entry.key] ?? 0),
    ];
  }

  /// 立体书架头部：条目顺序与下方列表一致（followCollection 恒 true），
  /// 只取 `BookShelfPreferences.featuredCount` 本。
  Widget? _carousel(List<_ShelfEntry> entries) {
    final preferences = ShelfViewStore.instance.shelfPreferences;
    final count = preferences.featuredCount(entries.length);
    if (count <= 0) return null;
    if (!_carouselEntrancePlayed) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        _carouselEntrancePlayed = true;
      });
    }
    return ArchiveFileCarousel(
      key: const ValueKey('archive-shelf-carousel'),
      entries: [for (final entry in entries.take(count)) entry.toArchive()],
      onOpen: (entry) => _tapItem(entry.item),
      onLongPress: (entry) => _longPressItem(entry.item),
      directReading: BookOpenPreferences.instance.shelfDirectReader.value,
      reduceMotion: _reduceMotion,
      animateEntrance: !_carouselEntrancePlayed,
      repeatFill: preferences.repeatFill,
      interactive: !_editing,
      selecting: _editing,
      selected: _selected,
    );
  }

  Widget _tile(_ShelfEntry entry, BookCollectionMode mode, int index) {
    final selected = _selected.contains(entry.selectionKey);
    final tile = mode.isGrid
        ? ShelfBookGridTile(
            key: ValueKey('shelf-grid-book-${entry.contentKey}'),
            item: entry.item,
            badge: entry.badgeText,
            progress: entry.readingText,
            meta: entry.metaText,
            cached: entry.cached,
            fanqieImported: entry.fanqieImported,
            editing: _editing,
            selected: selected,
            pinned: entry.pinned,
            trailing: _itemActionButton(entry),
            onTap: () => _tap(entry),
            onLongPress: () => _longPress(entry),
          )
        : ShelfNovelRow(
            key: ValueKey('shelf-book-${entry.contentKey}'),
            item: entry.item,
            badge: entry.badgeText,
            progress: entry.readingText,
            meta: entry.metaText,
            cached: entry.cached,
            fanqieImported: entry.fanqieImported,
            editing: _editing,
            selected: selected,
            pinned: entry.pinned,
            trailing: _itemActionButton(entry),
            onTap: () => _tap(entry),
            onLongPress: () => _longPress(entry),
          );
    return LoadedContentItem(
      key: ValueKey('shelf-entrance-${entry.contentKey}'),
      index: index,
      placeholder: mode.isGrid
          ? const BookGridSkeleton()
          : const BookRowSkeleton(),
      child: tile,
    );
  }

  /// 空态按 tab 区分：书架为空给「去书城找书 + 查看离线缓存」；筛选后为空
  /// 给「清除筛选」出口；浏览历史沿用官方通用文案。
  Widget _emptyState(BuildContext context) {
    if (_tab == 0) {
      if (_shelf.isEmpty) {
        return ShelfEmptyState(
          onBrowse: widget.onBrowse,
          onCachedBooks: _openCachedBooks,
        );
      }
      return ShelfFilteredEmptyState(
        text: '没有符合筛选的书籍',
        onClearFilters: _clearFilters,
      );
    }
    if (_browseHistory.isEmpty) {
      return const ShelfEmptyHint(text: '未找到相关内容');
    }
    return ShelfFilteredEmptyState(
      text: '没有符合筛选的记录',
      onClearFilters: _clearFilters,
    );
  }
}
