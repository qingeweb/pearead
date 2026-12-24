import 'package:flutter_test/flutter_test.dart';
import 'package:pearead/services/eink_refresh.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('间隔为 0 时完全不自动全刷', () async {
    final service = EinkRefreshService.instance;
    service.configure(0, reset: true);
    final before = service.flashRequest.value;
    // flutter test 里没有原生通道，supported 为 false。
    expect(await service.supported, isFalse);
    await service.requestRefresh();
    await service.recordContentChange();
    expect(service.flashRequest.value, before);
  });

  test('翻页/切章累计到设定间隔才白闪一次，然后归零', () async {
    final service = EinkRefreshService.instance;
    service.configure(3, reset: true);
    final before = service.flashRequest.value;
    await service.recordContentChange();
    await service.recordContentChange();
    expect(service.flashRequest.value, before);
    await service.recordContentChange();
    expect(service.flashRequest.value, before + 1);
    await service.recordContentChange();
    expect(service.flashRequest.value, before + 1);
  });

  test('forceRefresh 不受间隔约束，立即白闪', () async {
    final service = EinkRefreshService.instance;
    service.configure(100, reset: true);
    final before = service.flashRequest.value;
    await service.forceRefresh();
    expect(service.flashRequest.value, before + 1);
  });

  test('无厂商接口时 refreshIfSupported 不触发软件白闪', () async {
    final service = EinkRefreshService.instance;
    service.configure(3, reset: true);
    final before = service.flashRequest.value;
    // 弹窗关闭这类不改变正文的场景只用厂商接口，不能把正文盖白（#172）。
    expect(await service.refreshIfSupported(), isFalse);
    expect(service.flashRequest.value, before);
  });
}
