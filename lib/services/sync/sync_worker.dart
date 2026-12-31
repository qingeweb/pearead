import 'dart:async';
import 'dart:isolate';
import 'dart:typed_data';

import '../../models/library_backup.dart';
import 'sync_compute.dart';
import 'sync_document.dart';
import 'sync_snapshot.dart';

/// 同步计算请求。全部为不可变顶层类型，可在同一 isolate group 内直接传递。
sealed class SyncWorkRequest {}

final class DecodeSlotsWork extends SyncWorkRequest {
  DecodeSlotsWork(this.ordered, this.raw);
  final List<String> ordered;
  final Map<String, Uint8List?> raw;
}

final class PreparePublishWork extends SyncWorkRequest {
  PreparePublishWork(this.local, this.slots, this.actor, this.sequence);
  final SyncDocument local;
  final List<SyncSlot> slots;
  final String actor;
  final int sequence;
}

/// 解码 + 合并 + 发布编码融合任务：跨 isolate 只传压缩原始字节。
final class DecodeMergePublishWork extends SyncWorkRequest {
  DecodeMergePublishWork(this.local, this.ordered, this.raw, this.actor, this.sequence,
      [this.baselineValues]);
  final SyncDocument local;
  final List<String> ordered;
  final Map<String, Uint8List?> raw;
  final String actor;
  final int sequence;
  final Map<String, dynamic>? baselineValues;
}

/// 增量合并补下槽：只处理新到的槽，不重复解码已合并的旧槽。
final class MergeAdditionalSlotsWork extends SyncWorkRequest {
  MergeAdditionalSlotsWork(this.base, this.ordered, this.raw, this.actor, this.sequence,
      [this.baselineValues]);
  final SyncDocument base;
  final List<String> ordered;
  final Map<String, Uint8List?> raw;
  final String actor;
  final int sequence;
  final Map<String, dynamic>? baselineValues;
}

final class EncodeBaselineWork extends SyncWorkRequest {
  EncodeBaselineWork(this.values);
  final Map<String, dynamic> values;
}

final class EncodeProfileStringsWork extends SyncWorkRequest {
  EncodeProfileStringsWork(this.prepared, {
    required this.needDocument,
    required this.needBaseline,
  });
  final PreparedSyncProfile prepared;
  final bool needDocument;
  final bool needBaseline;
}

final class ReadProfileWork extends SyncWorkRequest {
  ReadProfileWork(this.raw, this.errorMessage);
  final Object? raw;
  final String errorMessage;
}

final class EncodeProfileWork extends SyncWorkRequest {
  EncodeProfileWork(this.prepared, this.includeUpstream,
      {this.documentJson, this.baselineJson});
  final PreparedSyncProfile prepared;
  final bool includeUpstream;
  final String? documentJson;
  final String? baselineJson;
}

final class DiffCaptureWork extends SyncWorkRequest {
  DiffCaptureWork(this.current, this.baseline, this.pending);
  final SyncSnapshot current;
  final SyncSnapshot baseline;
  final Map<String, dynamic>? pending;
}

final class SnapshotFromBackupWork extends SyncWorkRequest {
  SnapshotFromBackupWork(this.backup);
  final LibraryBackup backup;
}

final class PrepareMergedApplyWork extends SyncWorkRequest {
  PrepareMergedApplyWork(this.desired, this.baseline);
  final SyncSnapshot desired;
  final SyncSnapshot baseline;
}

final class DocumentVersionWork extends SyncWorkRequest {
  DocumentVersionWork(this.document);
  final SyncDocument document;
}

final class ReconcileWebDavWork extends SyncWorkRequest {
  ReconcileWebDavWork(this.merged, this.local);
  final SyncDocument merged;
  final SyncDocument local;
}

final class EncodeSlotWork extends SyncWorkRequest {
  EncodeSlotWork(this.slot);
  final SyncSlot slot;
}

class _SyncWorkerReady {
  _SyncWorkerReady(this.port);
  final SendPort port;
}

class _SyncWorkEnvelope {
  _SyncWorkEnvelope(this.id, this.request);
  final int id;
  final SyncWorkRequest request;
}

class _SyncWorkReply {
  _SyncWorkReply(this.id, this.result, this.error, this.stack);
  final int id;
  final Object? result;
  final Object? error;
  final String? stack;
}

Object? _runWork(SyncWorkRequest request) => switch (request) {
  DecodeSlotsWork(:final ordered, :final raw) => decodeSlots(ordered, raw),
  PreparePublishWork(:final local, :final slots, :final actor, :final sequence) =>
      prepareSyncPublish(local, slots, actor, sequence),
  DecodeMergePublishWork(:final local, :final ordered, :final raw, :final actor,
      :final sequence, :final baselineValues) =>
      decodeMergePublish(local, ordered, raw, actor, sequence,
          baselineValues: baselineValues),
  MergeAdditionalSlotsWork(:final base, :final ordered, :final raw, :final actor,
      :final sequence, :final baselineValues) =>
      mergeAdditionalSlots(base, ordered, raw, actor, sequence,
          baselineValues: baselineValues),
  EncodeBaselineWork(:final values) => encodeBaselineValues(values),
  EncodeProfileStringsWork(:final prepared, :final needDocument, :final needBaseline) =>
      encodeProfileStrings(prepared,
          needDocument: needDocument, needBaseline: needBaseline),
  ReadProfileWork(:final raw, :final errorMessage) =>
      readProfileState(raw, errorMessage),
  EncodeProfileWork(:final prepared, :final includeUpstream,
      :final documentJson, :final baselineJson) =>
      encodePreparedProfile(prepared,
          includeUpstream: includeUpstream,
          documentJson: documentJson,
          baselineJson: baselineJson),
  DiffCaptureWork(:final current, :final baseline, :final pending) =>
      diffLocalCapture(current, baseline, pending),
  SnapshotFromBackupWork(:final backup) => snapshotFromBackup(backup),
  PrepareMergedApplyWork(:final desired, :final baseline) =>
      prepareMergedApply(desired, baseline),
  DocumentVersionWork(:final document) => documentVersion(document),
  ReconcileWebDavWork(:final merged, :final local) =>
      reconcileWebDav(merged, local),
  EncodeSlotWork(:final slot) => slot.encode(),
};

void _syncWorkerEntry(SendPort mainPort) {
  final receive = ReceivePort();
  mainPort.send(_SyncWorkerReady(receive.sendPort));
  receive.listen((message) {
    if (message is! _SyncWorkEnvelope) return;
    try {
      mainPort.send(
        _SyncWorkReply(message.id, _runWork(message.request), null, null),
      );
    } catch (error, stack) {
      mainPort.send(
        _SyncWorkReply(message.id, null, error, stack.toString()),
      );
    }
  });
}

/// 常驻同步计算 isolate。
///
/// RK3566 等低配机上每次 `Isolate.run` 都要重新创建 isolate 并装载代码，
/// 一轮同步会触发十余次；复用单个常驻 worker 可省去全部重复启动开销，
/// 同时让启动时的本地快照校验也离开 UI isolate。
class SyncWorker {
  SyncWorker._();

  static final SyncWorker instance = SyncWorker._();

  SendPort? _port;
  Isolate? _isolate;
  ReceivePort? _control;
  StreamSubscription<Object?>? _subscription;
  int _nextId = 0;
  final Map<int, Completer<Object?>> _pending = {};
  Future<SendPort>? _starting;

  Future<SendPort> _ensurePort() {
    final port = _port;
    if (port != null) return Future.value(port);
    final starting = _starting;
    if (starting != null) return starting;
    final task = Completer<SendPort>();
    _starting = task.future;
    final control = ReceivePort();
    _control = control;
    _subscription = control.listen(
      (message) {
        if (message == 'exit') {
          _reset('同步计算进程已退出');
        } else if (message is _SyncWorkerReady) {
          _port = message.port;
          if (!task.isCompleted) task.complete(message.port);
        } else if (message is _SyncWorkReply) {
          final completer = _pending.remove(message.id);
          if (completer == null) return;
          if (message.error != null) {
            completer.completeError(
              message.error!,
              StackTrace.fromString(message.stack ?? ''),
            );
          } else {
            completer.complete(message.result);
          }
        }
      },
      onError: (Object error) => _reset(error),
      onDone: () => _reset('同步计算进程已退出'),
    );
    Isolate.spawn(_syncWorkerEntry, control.sendPort, debugName: 'pearead-sync')
        .then((iso) {
      _isolate = iso;
      iso.addOnExitListener(control.sendPort, response: 'exit');
    }).catchError((Object error) {
      _reset(error);
    });
    return task.future;
  }

  void _reset(Object? cause) {
    _port = null;
    _starting = null;
    _subscription?.cancel().ignore();
    _subscription = null;
    _control?.close();
    _control = null;
    _isolate?.kill(priority: Isolate.immediate);
    _isolate = null;
    final pending = Map<int, Completer<Object?>>.from(_pending);
    _pending.clear();
    for (final completer in pending.values) {
      if (!completer.isCompleted) {
        completer.completeError(
          StateError('同步计算进程异常：${cause ?? '未知原因'}'),
        );
      }
    }
  }

  /// 启动与单次计算都设超时：低内存设备（如墨水屏阅读器）上 isolate 可能被
  /// 系统回收或长时间无响应，若没有超时，等待方会永远停在「正在读取云端记录」。
  /// 超时后重建 worker，让下一次重试可以自恢复。
  static const _startTimeout = Duration(seconds: 30);
  static const _computeTimeout = Duration(seconds: 120);
  // 低配 RK3566 上合并 + 指纹 + gzip 编码整段可能明显超过 120s；
  // 若 worker 在这一步硬超时，同步会一直重试却永远无法写回。
  static const _publishComputeTimeout = Duration(seconds: 300);
  static const _decodeComputeTimeout = Duration(seconds: 180);

  Future<T> run<T>(SyncWorkRequest request, {Duration? timeout}) async {
    final port = await _ensurePort().timeout(
      _startTimeout,
      onTimeout: () {
        _reset('同步计算进程启动超时');
        throw StateError('同步计算进程启动超时，已自动重启');
      },
    );
    final id = ++_nextId;
    final completer = Completer<T>();
    _pending[id] = completer;
    port.send(_SyncWorkEnvelope(id, request));
    final limit = timeout ??
        (request is PreparePublishWork || request is DecodeMergePublishWork
            ? _publishComputeTimeout
            : request is DecodeSlotsWork
            ? _decodeComputeTimeout
            : _computeTimeout);
    return completer.future.timeout(
      limit,
      onTimeout: () {
        _reset('同步计算进程无响应');
        throw StateError('同步计算超时，已自动重启，本机记录已保留');
      },
    );
  }

  void dispose() => _reset('同步服务已关闭');
}
