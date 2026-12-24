import 'dart:async';

import '../../models/library_backup.dart';
import 'sync_compute.dart';
import 'sync_snapshot.dart';
import 'sync_worker.dart';

typedef LocalSyncCapture = ({
  SyncSnapshot current,
  Map<String, Map<String, dynamic>?> changes,
});

/// Null means the merged records are already present in local storage.
Future<LibraryBackup?> prepareMergedSyncApply(
  SyncSnapshot desired,
  SyncSnapshot baseline,
) => SyncWorker.instance.run<LibraryBackup?>(
  PrepareMergedApplyWork(desired, baseline),
);

/// Keep full-library JSON conversion and comparison off the UI isolate.
Future<LocalSyncCapture> prepareLocalSyncCapture(
  LibraryBackup backup,
  SyncSnapshot baseline,
  Map<String, dynamic>? pending,
) => SyncWorker.instance.run<LocalSyncCapture>(
  DiffCaptureWork(
    snapshotFromBackup(backup),
    baseline,
    pending,
  ),
);

Future<LocalSyncCapture> diffLocalSyncCapture(
  SyncSnapshot current,
  SyncSnapshot baseline,
  Map<String, dynamic>? pending,
) => SyncWorker.instance.run<LocalSyncCapture>(
  DiffCaptureWork(current, baseline, pending),
);

/// At most one queued scan and one dirty flag, regardless of event volume.
/// A follow-up goes to the back of the owner's serial queue so configuration,
/// explicit sync and shutdown cannot be starved by continuous progress writes.
class CoalescedSyncWork {
  CoalescedSyncWork({required this.enqueue, required this.run});
  final Future<void> Function(Future<void> Function()) enqueue;
  final Future<void> Function() run;
  Timer? _historyIdle;
  Timer? _historyDeadline;
  bool _queued = false;
  bool _dirty = false;

  // History is already saved in Hive. Batch the more expensive sync journal
  // scan after a pause, with a cap so continuous reading still syncs.
  void requestAfterHistoryIdle() {
    _historyDeadline ??= Timer(const Duration(seconds: 30), request);
    _historyIdle?.cancel();
    _historyIdle = Timer(const Duration(seconds: 3), request);
  }

  void cancelHistoryDelay() {
    _historyIdle?.cancel();
    _historyIdle = null;
    _historyDeadline?.cancel();
    _historyDeadline = null;
  }

  void request() {
    cancelHistoryDelay();
    _dirty = true;
    if (_queued) return;
    _queued = true;
    enqueue(
      () async {
        _dirty = false;
        try {
          await run();
        } finally {
          _queued = false;
          if (_dirty) request();
        }
      },
    ).ignore(); // The owner reports capture failures; notifications have no waiter.
  }
}
