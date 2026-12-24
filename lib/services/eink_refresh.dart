import 'platform_channel.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// 墨水屏整屏刷新。
///
/// 首选厂商接口：封装原生通道 `pearead/eink-refresh`，反射调用海信私有 EPD
/// 接口 `com.hmct.epd.EpdManager.forceClear()` 压残影，只在海信设备上生效。
///
/// Android 没有通用的 EPD 全刷公开 API（文石 Boox 的刷新由系统 E INK 控制
/// 中心按应用管理，不向第三方应用提供调用接口），所以非海信设备走软件
/// 回退：[flashRequest] +1，阅读页监听到后盖一张全屏白帧再撤掉——整帧
/// 变化会迫使绝大多数 EPD 控制器做一次全量（GC16）刷新，清掉残影。
/// 白闪是墨水屏阅读器的常见做法（KOReader 的全刷也是这个原理），代价是一
/// 次可见闪烁，只在厂商接口不可用时用。
class EinkRefreshService {
  static final EinkRefreshService instance = EinkRefreshService();

  static const _channel = AppMethodChannel('pearead/eink-refresh');

  /// 设备是否提供海信 EPD 全刷接口。首次查询后缓存，避免每页翻页都过通道。
  bool? _supported;

  /// 用户设定的全刷间隔（按"内容变化次数"计：翻一页、切一章、滚动约一屏
  /// 各算一次）。<= 0 表示关闭自动全刷。
  ///
  /// 所有触发点统一在这里计数，任何一处都不能绕过用户设置。此前"每次切章
  /// 全刷"和"滚动每三屏全刷"直接调 [forceRefresh] 的旧行为，会导致小说每
  /// 7 页（一章的长度）就白闪一次，与设置里的几十页完全不符。
  int _interval = 0;
  int _counter = 0;

  /// 阅读页加载完设置、或用户修改间隔时同步。间隔变化后清零，
  /// 避免沿用旧计数导致改完设置立刻闪一次。
  void configure(int interval, {bool reset = false}) {
    if (_interval != interval || reset) {
      _interval = interval;
      _counter = 0;
    }
  }

  Future<bool> get supported async {
    if (_supported != null) return _supported!;
    try {
      _supported = await _channel.invokeMethod<bool>('isSupported') ?? false;
    } on MissingPluginException {
      _supported = false;
    } on PlatformException {
      _supported = false;
    }
    return _supported!;
  }

  /// 若设备支持则调用一次整屏全刷，返回是否真正执行。调用异常（如系统服务
  /// 短暂不可用）按未执行处理，不打断阅读。
  Future<bool> refreshIfSupported() async {
    if (!await supported) return false;
    try {
      return await _channel.invokeMethod<bool>('refresh') ?? false;
    } on MissingPluginException {
      return false;
    } on PlatformException {
      return false;
    }
  }

  /// 软件白闪请求计数：每次 +1，阅读页监听到变化就盖一次全屏白帧。
  /// 只在厂商接口不可用时由 [requestRefresh] 触发。
  final ValueNotifier<int> flashRequest = ValueNotifier(0);

  /// 记录一次"内容变化"（翻页 / 切章 / 滚动约一屏）。
  /// 只有累计到用户设定的间隔才真正全刷；间隔为 0 时一次都不刷。
  /// 所有阅读页触发点都应走这里，而不是直接调 [forceRefresh]。
  Future<void> recordContentChange() async {
    if (_interval <= 0) return;
    _counter++;
    if (_counter < _interval) return;
    _counter = 0;
    await forceRefresh();
  }

  /// 请求一次整屏刷新（兼容旧调用点）：同样受用户设定的间隔约束。
  Future<void> requestRefresh() => recordContentChange();

  /// 无条件立即全刷一次。海信设备走原生接口，其它设备走软件白闪回退。
  /// 仅用于确实必须清残影的手动操作；阅读流程不要直接调用。
  /// 任何异常都不抛，阅读流程不受影响。
  Future<void> forceRefresh() async {
    if (await supported) {
      await refreshIfSupported();
      return;
    }
    flashRequest.value++;
  }
}
