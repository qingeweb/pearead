import 'package:shared_preferences/shared_preferences.dart';

/// One-time device-type prompt shown only on the very first launch (and again
/// after uninstall/reinstall, when app data is cleared). The flag is written
/// before the dialog opens so a process killed mid-dialog never prompts twice.
class FirstRunDevicePrompt {
  FirstRunDevicePrompt._();

  static const String seenKey = 'first_run_device_prompt_seen_v1';

  static Future<bool> shouldShow() async {
    final sp = await SharedPreferences.getInstance();
    return sp.getBool(seenKey) != true;
  }

  static Future<void> markSeen() async {
    final sp = await SharedPreferences.getInstance();
    await sp.setBool(seenKey, true);
  }
}
