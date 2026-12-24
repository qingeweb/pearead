import 'package:flutter_test/flutter_test.dart';
import 'package:pearead/services/sync/slot_pruner.dart';

String _actor(int n) => n.toRadixString(16).padLeft(32, '0');

void main() {
  final now = DateTime.utc(2026, 12, 25, 3, 0);
  final self = _actor(0);
  final latest = _actor(1);
  final second = _actor(2);
  final old = _actor(3);
  String slot(String actor, String ab) => '$actor.$ab.json';

  test('保留本机 + 最近 2 台，只清理超过 7 天未更新的更旧设备', () {
    final updated = <String, DateTime>{
      slot(self, 'a'): now,
      slot(latest, 'a'): now.subtract(const Duration(days: 1)),
      slot(second, 'a'): now.subtract(const Duration(days: 3)),
      slot(old, 'a'): now.subtract(const Duration(days: 10)),
      slot(old, 'b'): now.subtract(const Duration(days: 10)),
    };
    final victims = staleSlotsToDelete(updated, self, now: now);
    expect(victims, [slot(old, 'a'), slot(old, 'b')]);
    expect(victims, isNot(contains(slot(latest, 'a'))));
    expect(victims, isNot(contains(slot(second, 'a'))));
    expect(victims, isNot(contains(slot(self, 'a'))));
  });

  test('最近两台设备即使超过 7 天未更新也不会被删', () {
    final updated = <String, DateTime>{
      slot(self, 'a'): now,
      slot(latest, 'a'): now.subtract(const Duration(days: 30)),
      slot(second, 'a'): now.subtract(const Duration(days: 60)),
    };
    expect(staleSlotsToDelete(updated, self, now: now), isEmpty);
  });

  test('第三台未超过 7 天时也不删', () {
    final updated = <String, DateTime>{
      slot(self, 'a'): now,
      slot(latest, 'a'): now.subtract(const Duration(days: 1)),
      slot(second, 'a'): now.subtract(const Duration(days: 2)),
      slot(old, 'a'): now.subtract(const Duration(days: 7)),
    };
    expect(staleSlotsToDelete(updated, self, now: now), isEmpty);
  });
}
