import 'package:flutter_test/flutter_test.dart';
import 'package:pearead/services/sync/multi_device_sync_service.dart';
import 'package:pearead/services/sync/sync_document.dart';

void main() {
  SyncSlot slot(String device, int seq, int wall) {
    final doc = SyncDocument();
    doc.change(
      'h|book|b1',
      {'id': 'b1', 'kind': 'book', 'time': wall},
      actor: device,
      wall: wall,
    );
    return SyncSlot(device, seq, doc);
  }

  test('可读同步清单映射设备短标识与最近备份时间，且不改变槽位协议', () {
    const me = 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';
    const other = 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb';
    final outgoing = slot(me, 4, 1700000000000);
    final remote = slot(other, 2, 1699000000000);

    final text = MultiDeviceSyncService.buildReadableIndex([remote], outgoing);

    // 槽位文件名仍是协议格式（此处仅验证 index 不触碰它）。
    expect(outgoing.filename, 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.a.json');
    expect(readableIndexFileName, '梨子阅读-设备与备份时间.txt');
    // 清单含本机与其它设备的短标识、完整标识与备份时间。
    expect(text, contains('梨子阅读'));
    expect(text, contains('本机（aaaaaaaa）'));
    expect(text, contains(me));
    expect(text, contains('bbbbbbbb'));
    expect(text, contains(other));
    expect(text, contains('快照版本：4'));
    expect(text, contains('最近备份时间：'));
    expect(text, contains('请勿手工改名'));
  });
}
