import 'package:flutter_test/flutter_test.dart';
import 'package:pearead/services/sync/slot_pruner.dart';

String _actor(int n) => n.toRadixString(16).padLeft(32, '0');

void main() {
  final now = DateTime.utc(2026, 12, 25, 3, 0);
  final self = _actor(0);
  final latest = _actor(1);
  final second = _actor(2);
  final old = _actor(3);
  final older = _actor(4);
  String slot(String actor, String ab) => '$actor.$ab.json';

  test('保留本机 + 最近 1 台，立即清理其余历史设备槽', () {
    final updated = <String, DateTime>{
      slot(self, 'a'): now,
      slot(latest, 'a'): now.subtract(const Duration(days: 1)),
      slot(second, 'a'): now.subtract(const Duration(days: 3)),
      slot(old, 'a'): now.subtract(const Duration(days: 10)),
      slot(old, 'b'): now.subtract(const Duration(days: 10)),
      slot(older, 'a'): now.subtract(const Duration(days: 20)),
    };
    final victims = staleSlotsToDelete(updated, self, now: now);
    expect(
      victims,
      [slot(second, 'a'), slot(old, 'a'), slot(old, 'b'), slot(older, 'a')],
    );
    expect(victims, isNot(contains(slot(latest, 'a'))));
    expect(victims, isNot(contains(slot(self, 'a'))));
  });

  test('最近一台设备即使很久未更新也不会被删', () {
    final updated = <String, DateTime>{
      slot(self, 'a'): now,
      slot(latest, 'a'): now.subtract(const Duration(days: 30)),
      slot(second, 'a'): now.subtract(const Duration(days: 60)),
    };
    expect(
      staleSlotsToDelete(updated, self, now: now),
      [slot(second, 'a')],
    );
  });

  test('单次最多清理 16 台历史设备，避免一次删除过多请求', () {
    final updated = <String, DateTime>{
      slot(self, 'a'): now,
      for (var i = 1; i <= 20; i++)
        slot(_actor(i), 'a'): now.subtract(Duration(hours: i)),
    };
    final victims = staleSlotsToDelete(updated, self, now: now);
    expect(victims.length, 16); // 最多 16 台历史设备
    expect(victims, isNot(contains(slot(_actor(1), 'a'))));
    expect(victims, contains(slot(_actor(2), 'a')));
  });
}
