import 'sync_document.dart';

/// 清理策略：保留本机与最近活跃的 [keepRecent] 台设备（共 2 台、最多 4 个槽），
/// 其余历史设备槽立即清理，单次最多清理 [maxActorsPerRun] 台设备。
///
/// 每台设备写出的槽都是本机已合并的完整 CRDT 文档，因此清理长期不活跃设备的
/// 旧槽不会丢数据：该设备下次上线时仍会用本地完整文档重新发布自己的变更。
/// 云端只有 2 台或更少时不会删任何槽位。
List<String> staleSlotsToDelete(
  Map<String, DateTime> updated,
  String selfActor, {
  int keepRecent = 1,
  int maxActorsPerRun = 16,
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
  final victims = <String>{};
  for (var i = keepRecent;
      i < sorted.length && victims.length < maxActorsPerRun;
      i++) {
    victims.add(sorted[i].key);
  }
  if (victims.isEmpty) return const <String>[];
  final names = updated.keys
      .where((name) =>
          syncSlotPattern.hasMatch(name) &&
          victims.contains(name.substring(0, 32)))
      .toList()
    ..sort();
  return names;
}
