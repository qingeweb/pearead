import 'package:flutter_test/flutter_test.dart';

import 'package:pearead/services/font_name_reader.dart';

void main() {
  test('从 TTF name 表读取真实字体名而不是文件名', () async {
    final name = await FontNameReader.read('assets/fonts/RobotoMono-Medium.ttf');
    expect(name, isNotNull);
    expect(name!.toLowerCase(), contains('roboto'));
    expect(name.contains('.ttf'), isFalse);
  });

  test('文件不存在时安全返回 null', () async {
    expect(
      await FontNameReader.read('assets/fonts/does-not-exist.ttf'),
      isNull,
    );
  });
}
