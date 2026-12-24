import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'package:pearead/services/system_font_service.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const key = 'app_font_scale_multiplier';

  setUp(() {
    SharedPreferences.setMockInitialValues({});
  });

  tearDown(() async {
    SystemFontService.instance.fontScaleMultiplier.value = 1.0;
    final prefs = await SharedPreferences.getInstance();
    await prefs.remove(key);
  });

  testWidgets('字号倍率写入偏好并限制在可阅读范围', (tester) async {
    final service = SystemFontService.instance;

    await service.setFontScaleMultiplier(1.3);
    expect(service.fontScaleMultiplier.value, 1.3);
    final prefs = await SharedPreferences.getInstance();
    expect(prefs.getDouble(key), 1.3);

    await service.setFontScaleMultiplier(4.0);
    expect(service.fontScaleMultiplier.value, 1.6);

    await service.setFontScaleMultiplier(0.2);
    expect(service.fontScaleMultiplier.value, 0.8);
  });
}
