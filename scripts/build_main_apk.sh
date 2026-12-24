#!/usr/bin/env bash
# 编译主程序 arm64 release APK 并归档：releases/ 只留最新一份，旧包自动进 releases/history/。
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TOOL="D:/fqapp-toolchain"
export JAVA_HOME="$TOOL/jdk-17.0.21.1+2"
export PATH="/d/fqapp-toolchain/flutter/bin:$JAVA_HOME/bin:$PATH"

VERSION="$(grep -m1 '^version:' "$ROOT/pubspec.yaml" | sed 's/^version:[[:space:]]*//; s/+.*//' | tr -d '\r')"
if [ -z "$VERSION" ]; then
  echo "cannot read version from pubspec.yaml" >&2
  exit 1
fi

cd "$ROOT"
# 让关于页显示的版本号始终跟随 pubspec.yaml，避免硬编码遗漏
python - "$VERSION" <<'PY'
import re, sys
from pathlib import Path
version = sys.argv[1]
p = Path('lib/services/app_build_info.dart')
text = p.read_text(encoding='utf-8')
updated = re.sub(r"static const version = '[^']*';",
                 f"static const version = '{version}';", text, count=1)
if updated != text:
    p.write_text(updated, encoding='utf-8')
PY
# 预编译核心按版本号定位：若新版本尚未复制，自动复用最新一份已有 .so
python - "$VERSION" <<'PY'
from pathlib import Path
import shutil, sys
version = sys.argv[1]
full = f'{version}+{version.rsplit(".", 1)[-1]}'
core = Path('prebuilt/core')
for abi in ('android-arm64', 'android-armv7'):
    target = core / f'fqapi_core-{full}-{abi}.so'
    if target.exists():
        continue
    candidates = sorted(core.glob(f'fqapi_core-*+*-{abi}.so'),
                        key=lambda p: p.stat().st_mtime, reverse=True)
    if candidates:
        shutil.copyfile(candidates[0], target)
        print(f'core reused: {candidates[0].name} -> {target.name}')
PY
flutter build apk --release --target-platform android-arm64

OUT="$ROOT/build/app/outputs/flutter-apk/app-release.apk"
STAGED="$ROOT/build/app/outputs/flutter-apk/梨子阅读-${VERSION}-arm64.apk"
cp "$OUT" "$STAGED"
bash "$ROOT/scripts/archive_release.sh" "$STAGED"
echo "DONE: $ROOT/releases/梨子阅读-${VERSION}-arm64.apk"
