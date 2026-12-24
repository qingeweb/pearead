import 'sync_document.dart';
import 'sync_transport.dart';

/// 清理策略：保留本机与最近活跃的 [keepRecent] 台设备，
/// 其余设备必须在 [minAge] 内没有任何更新才清理，单次最多清理 [maxActorsPerRun] 台。
/// 云端只有 3 台或更少时不会删任何槽位。
List<String> staleSlotsToDelete(
  Map<String, DateTime> updated,
  String selfActor, {
  int keepRecent = 2,
  Duration minAge = const Duration(days: 7),
  int maxActorsPerRun = 2,
  DateTime? now,
}) {
  final byActor = <String, DateTime>{};
  updated.forEach((name, time) {
    if (!syncSlotPattern.hasMatch(name)) return;
    final actor = name.substring(0, 32);
    final prev = byActor[actor];
    if (prev == null || time.isAfter(prev)) byActor[actor] = time.toUtc();
  });
  byActor.remove(selfActor);
  if (byActor.length <= keepRecent) return const <String>[];

  final sorted = byActor.entries.toList()
    ..sort((a, b) => b.value.compareTo(a.value));
  final localNow = (now ?? DateTime.now()).toUtc();
  // 老设备系统时间可能不准：以云端最新槽位时间作参考，偏差超过 1 天则采用云端时间。
  final reference = (localNow.difference(sorted.first.value).abs() >
          const Duration(days: 1))
      ? sorted.first.value
      : localNow;
  final cutoff = reference.subtract(minAge);

  final victims = <String>[];
  for (var i = keepRecent;
      i < sorted.length && victims.length < maxActorsPerRun;
      i++) {
    if (sorted[i].value.isBefore(cutoff)) victims.add(sorted[i].key);
  }
  if (victims.isEmpty) return const <String>[];
  final victimSet = victims.toSet();
  final names = updated.keys
      .where((name) =>
          syncSlotPattern.hasMatch(name) &&
          victimSet.contains(name.substring(0, 32)))
      .toList()
    ..sort();
  return names;
}
