import 'package:flutter_test/flutter_test.dart';
import 'package:pearead/models/backup_extras.dart';
import 'package:pearead/services/sync/sync_document.dart';
import 'package:pearead/services/sync/sync_snapshot.dart';

void main() {
  test('sync excludes themes and short-drama entry, keeps reader layout', () {
    expect(portableSettingsAllowlist.contains('drama_feature_enabled'), isFalse);

    final doc = SyncDocument();
    const actor = '0123456789abcdef0123456789abcdef';
    doc.change('th|meta', {'themeMode': 'dark'}, actor: actor, wall: 1);
    doc.change(
      'thp|pkg-1',
      {'id': 'pkg-1', 'name': '自定义书斋'},
      actor: actor,
      wall: 2,
    );
    doc.change('st|drama_feature_enabled', {'v': false}, actor: actor, wall: 3);
    doc.change('st|reader_font_size', {'v': 22.0}, actor: actor, wall: 4);

    final snap = SyncSnapshot.fromDocument(doc);
    expect(snap.values.containsKey('th|meta'), isFalse);
    expect(snap.values.containsKey('thp|pkg-1'), isFalse);
    expect(snap.values.containsKey('st|drama_feature_enabled'), isFalse);
    expect(snap.values['st|reader_font_size']?['v'], 22.0);

    final backup = snap.toBackup();
    expect(backup.themes, isNull);
    expect(
      backup.settings?.values.containsKey('drama_feature_enabled'),
      isFalse,
    );
    expect(backup.settings?.values['reader_font_size'], 22.0);
  });
}
