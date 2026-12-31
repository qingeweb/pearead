import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:pearead/services/sync/sync_document.dart';
import 'package:pearead/services/sync/sync_transport.dart';

class _MemoryTransport implements SyncTransport {
  _MemoryTransport(this.slots, this.hashes, {this.times = const {}});
  final Map<String, Uint8List> slots;
  final Map<String, String> hashes;
  final Map<String, DateTime> times;
  final List<String> reads = [];
  final List<String> phases = [];
  int corruptReads = 0;
  final Uint8List corruptBytes = Uint8List.fromList([0x1f, 0x8b, 0x00, 0x01]);

  @override
  Future<void> prepare() async => phases.add('prepare');
  @override
  Future<List<String>> list() async => slots.keys.toList();
  @override
  Future<Uint8List?> read(String name) async {
    reads.add(name);
    if (corruptReads > 0) {
      corruptReads--;
      return corruptBytes;
    }
    return slots[name];
  }

  @override
  Future<void> write(String name, Uint8List bytes) async {
    slots[name] = bytes;
  }

  @override
  Future<Map<String, String>> fingerprints() async => hashes;
  @override
  Future<Map<String, DateTime>> updatedAt() async => times;
  @override
  Future<bool> confirmedWrite(String name, Uint8List bytes) async => false;
  @override
  Future<void> delete(String name) async => slots.remove(name);
  @override
  void close() {}
}

void main() {
  final a = 'a' * 32;
  final b = 'b' * 32;
  ({String filename, Uint8List bytes}) slot(String actor, int seq) {
    final s = SyncSlot(actor, seq, SyncDocument());
    return (filename: s.filename, bytes: s.encode());
  }

  test('readAll downloads only slots whose fingerprint changed', () async {
    final s1 = slot(a, 1), s2 = slot(a, 2), s3 = slot(b, 1), s4 = slot(b, 2);
    final transport = _MemoryTransport(
      {
        s1.filename: s1.bytes,
        s2.filename: s2.bytes,
        s3.filename: s3.bytes,
        s4.filename: s4.bytes,
      },
      {
        s1.filename: 'h:1',
        s2.filename: 'h:2',
        s3.filename: 'h:3',
        s4.filename: 'h:4',
      },
    );
    final exchange = SyncExchange(transport);
    final first = await exchange.readAll(prepare: false);
    expect(first.length, 2); // 按设备归并，每台取序列号最大的槽
    expect(transport.reads.length, 4);

    // 只有 b 的一个槽发生变化，另外三个槽应直接跳过。
    final s5 = slot(b, 3);
    transport.slots[s5.filename] = s5.bytes;
    transport.hashes[s5.filename] = 'h:5';
    transport.reads.clear();
    final second = await exchange.readAll(
      prepare: false,
      cachedFingerprints: {
        s1.filename: 'h:1',
        s2.filename: 'h:2',
        s3.filename: 'h:3',
        s4.filename: 'h:4',
      },
      mark: transport.phases.add,
    );
    expect(transport.reads, [s5.filename]);
    expect(second.keys, [b]);
    expect(exchange.unchangedSlots, {s1.filename, s2.filename, s4.filename});
    expect(transport.phases, ['list', 'download', 'decode']);
  });

  test('readAll reuses local document when every fingerprint is unchanged', () async {
    final s1 = slot(a, 1), s2 = slot(b, 1);
    final transport = _MemoryTransport(
      {s1.filename: s1.bytes, s2.filename: s2.bytes},
      {s1.filename: 'h:1', s2.filename: 'h:3'},
    );
    final exchange = SyncExchange(transport);
    final slots = await exchange.readAll(
      prepare: false,
      cachedFingerprints: {s1.filename: 'h:1', s2.filename: 'h:3'},
    );
    expect(slots, isEmpty);
    expect(transport.reads, isEmpty);
    expect(exchange.unchangedSlots.length, 2);
  });

  test('readAll downloads a newly added slot even when old ones are unchanged', () async {
    final s1 = slot(a, 1), s2 = slot(b, 1), s3 = slot(b, 2);
    final transport = _MemoryTransport(
      {s1.filename: s1.bytes, s2.filename: s2.bytes, s3.filename: s3.bytes},
      {s1.filename: 'h:1', s2.filename: 'h:3', s3.filename: 'h:4'},
    );
    final exchange = SyncExchange(transport);
    final slots = await exchange.readAll(
      prepare: false,
      cachedFingerprints: {s1.filename: 'h:1', s2.filename: 'h:3'},
    );
    expect(transport.reads, [s3.filename]);
    expect(slots.keys, [b]);
    expect(exchange.unchangedSlots, {s1.filename, s2.filename});
  });

  test('readAll retries a corrupted slot once before giving up', () async {
    final s1 = slot(a, 1), s2 = slot(b, 1);
    final transport = _MemoryTransport(
      {s1.filename: s1.bytes, s2.filename: s2.bytes},
      {s1.filename: 'h:1', s2.filename: 'h:3'},
    )..corruptReads = 1;
    final exchange = SyncExchange(transport);
    final slots = await exchange.readAll(
      prepare: false,
      mark: transport.phases.add,
    );
    expect(slots.keys, {a, b});
    expect(transport.reads.length, 3);
    expect(transport.phases, contains('decodeRetry'));
  });

  test('readAll keeps valid slots when one device has two unreadable slots', () async {
    final s1 = slot(a, 1), s2 = slot(b, 1), s3 = slot(b, 2);
    final transport = _MemoryTransport(
      {s1.filename: s1.bytes, s2.filename: s2.bytes, s3.filename: s3.bytes},
      const {},
    );
    transport.slots[s2.filename] = transport.corruptBytes;
    transport.slots[s3.filename] = transport.corruptBytes;
    final exchange = SyncExchange(transport);
    final slots = await exchange.readAll(prepare: false);
    expect(slots.keys, [a]);
    expect(transport.reads.length, 5); // 首轮 3 个槽 + 重试 2 个坏槽
  });

  test('readAll marks legacy-format slots obsolete without redownloading', () async {
    final s1 = slot(a, 1), s2 = slot(b, 1);
    final legacyBody =
        '{"device":"$b","document":{},"format":"fqapp.multi-device-sync",'
        '"sequence":1,"version":1}';
    final legacyOuter =
        '{"body":$legacyBody,"sha256":"${sha256.convert(utf8.encode(legacyBody))}"}';
    final legacyBytes =
        Uint8List.fromList(gzip.encode(utf8.encode(legacyOuter)));
    final transport = _MemoryTransport(
      {s1.filename: s1.bytes, s2.filename: legacyBytes},
      {s1.filename: 'h:1', s2.filename: 'h:legacy'},
    );
    final exchange = SyncExchange(transport);
    final slots = await exchange.readAll(
      prepare: false,
      mark: transport.phases.add,
    );
    expect(slots.keys, [a]);
    expect(transport.reads, [s1.filename, s2.filename]);
    expect(transport.phases, isNot(contains('decodeRetry')));
    expect(exchange.obsoleteSlots, {s2.filename});
  });

  test('readAll only downloads the newest few actors when many legacy slots exist',
      () async {
    final actors = List.generate(12, (i) => '${'0' * 31}${i.toRadixString(16)}');
    final slots = <String, Uint8List>{};
    final hashes = <String, String>{};
    final times = <String, DateTime>{};
    final base = DateTime.utc(2026, 12, 30);
    for (var i = 0; i < actors.length; i++) {
      final actor = actors[i];
      // 每台设备两个槽，越靠后越旧；前 2 台为最近活跃设备。
      for (final ab in ['a', 'b']) {
        final s = SyncSlot(actor, i + 1, SyncDocument());
        slots[s.filename] = s.encode();
        hashes[s.filename] = 'h:$actor:$ab';
        times[s.filename] =
            base.subtract(Duration(hours: i * 2) - Duration(minutes: ab == 'a' ? 1 : 0));
      }
    }
    final transport = _MemoryTransport(slots, hashes, times: times);
    final exchange = SyncExchange(transport, selfActor: actors[0]);
    final decoded = await exchange.readAll(prepare: false);
    expect(decoded.length, lessThanOrEqualTo(2));
    expect(transport.reads.length, lessThanOrEqualTo(2));
    expect(transport.reads.every((n) => n.startsWith(actors[0]) ||
        n.startsWith(actors[1])), isTrue);
    expect(exchange.lastSlotTimes.length, slots.length);
  });
}
