import 'dart:convert';
import 'dart:io' as io;
import 'dart:typed_data';

import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:pearead/services/sync/sync_compute.dart';
import 'package:pearead/services/sync/sync_document.dart';
import 'package:pearead/services/sync/sync_snapshot.dart';

Object? _sorted(Object? value) {
  if (value is Map) {
    final keys = value.keys.map((e) => e.toString()).toList()..sort();
    return {for (final key in keys) key: _sorted(value[key])};
  }
  if (value is List) return value.map(_sorted).toList();
  return value;
}

String _actor(int n) => n.toRadixString(16).padLeft(32, '0');

void main() {
  test('syncJson 与旧版 jsonEncode(_sorted) 逐字节一致', () {
    final cases = <Object?>[
      null,
      true,
      false,
      0,
      -42,
      3.14159,
      '',
      '梨子阅读 / Redmi Note 12T Pro',
      '引号"反斜杠\\换行\n制表\t退格\b换页\f回车\r',
      '控制字符\u0001\u001f与 Unicode \u2028\u2029 中文',
      [],
      {},
      [
        {'b': 2, 'a': [1, null, {'z': '最后', 'A': '最前'}]},
        {'中': '文', 'emoji': '📖', 'empty': {}},
      ],
      for (var i = 0; i < 40; i++)
        {'k$i': {'time': 1700000000000 + i, 'title': '第$i章 "测试"'}},
    ];
    for (final value in cases) {
      expect(syncJson(value), jsonEncode(_sorted(value)));
    }
  });

  test('SyncSlot.encode 与旧版规范 body 及 sha256 兼容', () {
    final doc = SyncDocument()
      ..change('h|book|1', {'time': 123, 'title': '梨子'}, actor: _actor(1), wall: 123)
      ..change('s|1', {'addedAt': 456}, actor: _actor(1), wall: 456);
    final slot = SyncSlot(_actor(1), 3, doc);

    final body = {
      'format': 'pearead.multi-device-sync',
      'version': 1,
      'device': slot.device,
      'sequence': slot.sequence,
      'document': doc.toJson(),
    };
    final expectedJson = jsonEncode(_sorted(body));
    expect(slot.canonicalBodyJson(), expectedJson);

    final bytes = slot.encode();
    final plain = (bytes[0] == 0x1f && bytes[1] == 0x8b)
        ? Uint8List.fromList(io.gzip.decode(bytes))
        : bytes;
    final outer = jsonDecode(utf8.decode(plain)) as Map;
    expect(outer['sha256'], sha256.convert(utf8.encode(expectedJson)).toString());
    expect(syncJson(outer['body']), expectedJson);

    final decoded = SyncSlot.decode(bytes, slot.filename);
    expect(decoded.documentVersionForTest(), syncJson(doc.toJson()));
  });

  test('syncDocumentJson 与 syncJson(document.toJson()) 逐字节一致', () {
    final a = _actor(1), b = _actor(2);
    final doc = SyncDocument(vector: {a: 3, b: 2});
    doc.records['h|book|1'] = [
      SyncVersion(a, 3, 1700000000123, {a: 2, b: 1}, {
        'title': '梨子"阅读\\测试\n',
        'emoji': '📖',
        'time': 1700000000123,
      }),
      SyncVersion(b, 2, 1700000000456, {a: 1, b: 1}, null),
    ];
    doc.records['s|2'] = [
      SyncVersion(a, 1, 10, {}, {'addedAt': 10, 'z': 1, 'a': [null, true]}),
    ];
    expect(syncDocumentJson(doc), syncJson(doc.toJson()));
  });

  test('SyncSlot.decode 直接从原文校验 sha256 且兼容旧版排布与损坏槽', () {
    final doc = SyncDocument()
      ..change('h|book|1', {'title': '引号"与\\与\n换行', 'time': 999},
          actor: _actor(1), wall: 999);
    final slot = SyncSlot(_actor(1), 7, doc);
    final bytes = slot.encode();
    final decoded = SyncSlot.decode(bytes, slot.filename);
    expect(decoded.sequence, 7);
    expect(decoded.document.visible, doc.visible);

    // 旧版明文槽（非 gzip，外层键顺序仍为 body -> sha256）
    final plain = Uint8List.fromList(io.gzip.decode(bytes));
    expect(SyncSlot.decode(plain, slot.filename).document.visible, doc.visible);

    // 任意外层键排布也须回退兼容
    final bodyJson = slot.canonicalBodyJson();
    final digest = sha256.convert(utf8.encode(bodyJson)).toString();
    final legacy = utf8.encode('{"sha256":"$digest","body":$bodyJson}');
    expect(SyncSlot.decode(legacy, slot.filename).document.visible, doc.visible);

    // 篡改正文必须被 sha256 拦下
    final tampered = utf8.decode(plain).replaceFirst('引号', '梨子');
    expect(
      () => SyncSlot.decode(utf8.encode(tampered), slot.filename),
      throwsFormatException,
    );
  });

  test('encodePreparedProfile 与旧版 jsonEncode 字段一致', () {
    final doc = SyncDocument()
      ..change('h|book|1', {'title': '测试', 'time': 1}, actor: _actor(1), wall: 1);
    final prepared = (
      actor: _actor(1),
      document: doc,
      baseline: SyncSnapshot({}),
      sequence: 2,
      published: 'abc',
      lastSuccess: DateTime.fromMillisecondsSinceEpoch(1700000000000),
      upstreamEstablished: true,
      pending: null,
      slotFingerprints: <String, String>{'a.json': 'hash'},
    );
    final expected = jsonEncode({
      'actor': prepared.actor,
      'sequence': prepared.sequence,
      'published': prepared.published,
      'document': doc.toJson(),
      'baseline': prepared.baseline.values,
      'lastSuccess': prepared.lastSuccess.millisecondsSinceEpoch,
      'upstreamEstablished': true,
      'slotFingerprints': prepared.slotFingerprints,
    });
    final encoded = encodePreparedProfile(prepared, includeUpstream: true);
    expect(jsonDecode(encoded), jsonDecode(expected));
    expect(encoded.contains('"document":{"records":{'), isTrue);
  });

  test('prepareSyncPublish 复用序列化且指纹、快照、编码全部正确', () {
    final local = SyncDocument()
      ..change('h|book|1', {'kind': 'book', 'id': '1', 'time': 100, 'title': '本机'},
          actor: _actor(1), wall: 100);
    final remote = SyncDocument()
      ..change('h|book|2', {'kind': 'book', 'id': '2', 'time': 200, 'title': '远端'},
          actor: _actor(2), wall: 200);
    final slot = SyncSlot(_actor(2), 1, remote);

    final prepared = prepareSyncPublish(local, [slot], _actor(1), 4);
    expect(prepared.sequence, 4);
    expect(prepared.outgoing.sequence, 5);
    expect(
      prepared.fingerprint,
      sha256
          .convert(utf8.encode(syncJson(prepared.outgoing.document.toJson())))
          .toString(),
    );
    // SyncSnapshot.fromDocument 会为 h|book| 记录补齐默认展示字段。
    expect(prepared.snapshot.values['h|book|2']?['title'], '远端');
    expect(prepared.snapshot.values['h|book|1']?['title'], '本机');
    expect(SyncSlot.decode(prepared.bytes, prepared.outgoing.filename).document.visible,
        prepared.merged.visible);
    expect(sameSyncDocument(prepared.merged, prepared.outgoing.document), isTrue);
    expect(sameSyncDocument(local, prepared.merged), isFalse);
  });

  test('decodeMergePublish 与分步解码+合并结果一致', () {
    final local = SyncDocument()
      ..change('h|book|1', {'kind': 'book', 'id': '1', 'title': '本机', 'time': 100},
          actor: _actor(1), wall: 100);
    final a = SyncDocument()
      ..change('h|book|2', {'kind': 'book', 'id': '2', 'title': 'A', 'time': 200},
          actor: _actor(2), wall: 200);
    final b = SyncDocument()
      ..change('h|book|3', {'kind': 'book', 'id': '3', 'title': 'B', 'time': 300},
          actor: _actor(3), wall: 300);
    final slotA = SyncSlot(_actor(2), 1, a);
    final slotB = SyncSlot(_actor(3), 2, b);
    final ordered = [slotA.filename, slotB.filename];
    final raw = {slotA.filename: slotA.encode(), slotB.filename: slotB.encode()};

    final fused = decodeMergePublish(local, ordered, raw, _actor(1), 4);
    final stepwise = prepareSyncPublish(
      local,
      [SyncSlot.decode(raw[slotA.filename]!, slotA.filename),
       SyncSlot.decode(raw[slotB.filename]!, slotB.filename)],
      _actor(1),
      4,
    );

    expect(fused.reasons, isEmpty);
    expect(fused.fingerprint, stepwise.fingerprint);
    expect(fused.sequence, stepwise.sequence);
    expect(fused.outgoing.filename, stepwise.outgoing.filename);
    expect(fused.bytes, stepwise.bytes);
    expect(syncDocumentJson(fused.merged), syncDocumentJson(stepwise.merged));
    expect(fused.snapshot.values, stepwise.snapshot.values);

    // 单槽损坏时保留其余槽结果并报告原因
    final bad = {...raw, slotB.filename: Uint8List.fromList([1, 2, 3])};
    final partial = decodeMergePublish(local, ordered, bad, _actor(1), 4);
    expect(partial.reasons.containsKey(slotB.filename), isTrue);
    expect(partial.snapshot.values.containsKey('h|book|2'), isTrue);
    expect(partial.snapshot.values.containsKey('h|book|3'), isFalse);
  });

  test('encodePreparedProfile 复用预序列化 JSON 与常规结果一致', () {
    final doc = SyncDocument()
      ..change('h|book|1', {'kind': 'book', 'id': '1', 'time': 1, 'title': '梨子'}, actor: _actor(1), wall: 1);
    final baseline = SyncSnapshot({'h|book|1': {'kind': 'book', 'id': '1', 'time': 1, 'title': '梨子'}});
    final prepared = (
      actor: _actor(1),
      document: doc,
      baseline: baseline,
      sequence: 3,
      published: 'abc',
      lastSuccess: null,
      upstreamEstablished: false,
      pending: null,
      slotFingerprints: <String, String>{},
    );
    final normal = encodePreparedProfile(prepared, includeUpstream: false);
    final fast = encodePreparedProfile(
      prepared,
      includeUpstream: false,
      documentJson: syncDocumentJson(doc),
      baselineJson: encodeBaselineValues(baseline.values),
    );
    expect(fast, normal);
    expect(
      encodeProfileStrings(prepared, needDocument: false, needBaseline: false),
      (documentJson: null, baselineJson: null),
    );
  });

  test('mergeAdditionalSlots 增量融合与全量融合结果一致', () {
    final local = SyncDocument()
      ..change('h|book|1', {'kind': 'book', 'id': '1', 'time': 100, 'title': '本机'}, actor: _actor(1), wall: 100);
    final a = SyncDocument()
      ..change('h|book|2', {'kind': 'book', 'id': '2', 'time': 200, 'title': 'A'}, actor: _actor(2), wall: 200);
    final b = SyncDocument()
      ..change('h|book|3', {'kind': 'book', 'id': '3', 'time': 300, 'title': 'B'}, actor: _actor(3), wall: 300);
    final slotA = SyncSlot(_actor(2), 1, a);
    final slotB = SyncSlot(_actor(3), 2, b);
    final ordered = [slotA.filename, slotB.filename];
    final raw = {slotA.filename: slotA.encode(), slotB.filename: slotB.encode()};
    final baseline = {'h|book|1': {'kind': 'book', 'id': '1', 'time': 100, 'title': '本机'}};

    // 首轮只拿到了 A 的槽，B 下载失败
    final first = decodeMergePublish(
      local, ordered, {slotA.filename: raw[slotA.filename], slotB.filename: null},
      _actor(1), 4, baselineValues: baseline,
    );
    expect(first.reasons[slotB.filename], 'empty');
    expect(first.baselineJson, encodeBaselineValues(baseline));
    // 补下 B 后增量融合
    final incremental = mergeAdditionalSlots(
      first.merged, [slotB.filename], raw, _actor(1), first.sequence,
      baselineValues: baseline,
    );
    final full = decodeMergePublish(local, ordered, raw, _actor(1), 4);
    expect(incremental.fingerprint, full.fingerprint);
    expect(incremental.bytes, full.bytes);
    expect(incremental.snapshot.values, full.snapshot.values);
    expect(incremental.documentJson, full.documentJson);
    expect(incremental.reasons, isEmpty);
  });

  test('历史设备超过 64 个仍可合并且过期 actor 会被清理', () {
    final actors = List.generate(80, (i) => _actor(i + 1));
    final doc = SyncDocument();
    for (var i = 0; i < 80; i++) {
      doc.change('s|empty|$i', null, actor: actors[i], wall: i + 1);
    }
    final remote = SyncDocument(vector: {actors[0]: 1})
      ..change('h|book|1', {'kind': 'book', 'id': '1', 'time': 100, 'title': '远端'},
          actor: actors[0], wall: 100);
    final merged = doc.copy()..merge(remote, lenient: true);
    expect(merged.vector.length, greaterThan(64));
    // 只有仍被记录引用的 actor 与本机 actor 需要保留
    merged.change('h|book|2', {'kind': 'book', 'id': '2', 'time': 200, 'title': '本机'},
        actor: _actor(200), wall: 200);
    merged.vector['ffffffffffffffffffffffffffffffff'] = 9;
    merged.pruneStaleActors(_actor(200));
    expect(merged.vector.containsKey(_actor(200)), isTrue);
    expect(merged.vector.containsKey('ffffffffffffffffffffffffffffffff'), isFalse);
    expect(syncDocumentJson(merged).contains('h|book|1'), isTrue);
  });

  test('merge 的 frontier 计算与旧版 O(N²) 完全一致', () {
    final a = _actor(1), b = _actor(2), c = _actor(3);
    final doc = SyncDocument(vector: {a: 1, b: 1, c: 1});
    doc.records['k'] = [
      SyncVersion(a, 1, 10, {}, {'v': 'a'}),
      SyncVersion(b, 1, 20, {}, {'v': 'b'}),
      SyncVersion(c, 1, 30, {a: 1, b: 1}, {'v': 'c'}),
    ];
    final other = SyncDocument(vector: {a: 2});
    other.records['k'] = [SyncVersion(a, 2, 40, {a: 1}, {'v': 'a2'})];
    doc.merge(other, lenient: true);
    // a:2 只观察到 a:1，与 c:1 并发，因此两者都留在前沿；b:1 被 c:1 与 a:2 观察而剔除。
    final frontier = doc.records['k']!;
    expect(frontier.length, 2);
    expect(frontier.map((v) => v.dot), containsAll(['$a:2', '$c:1']));
    expect(frontier.any((v) => v.dot == '$b:1'), isFalse);

    // 两个互不观察的并发版本都必须保留
    final concurrent = SyncDocument(vector: {a: 1, b: 1});
    concurrent.records['k'] = [
      SyncVersion(a, 1, 10, {}, {'v': 'a'}),
      SyncVersion(b, 1, 20, {}, {'v': 'b'}),
    ];
    expect(concurrent.records['k']!.length, 2);
  });
}

extension on SyncSlot {
  String documentVersionForTest() => syncJson(document.toJson());
}
