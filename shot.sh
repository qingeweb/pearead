#!/usr/bin/env bash
# 用法: bash shot.sh <输出名>
ADB="/d/fqapp-toolchain/android-sdk/platform-tools/adb.exe"
OUT="${1:-shot}"
DIR="/c/Users/Administrator/Desktop/pearead"
"$ADB" shell screencap -p > "$DIR/${OUT}_raw.png" 2>/dev/null
python - "$DIR" "$OUT" <<'PY'
import sys
d, name = sys.argv[1], sys.argv[2]
raw = open(d + '/' + name + '_raw.png','rb').read()
fix = raw.replace(b'\r\r\r\n', b'\r\n').replace(b'\r\r\n', b'\n')
open(d + '/' + name + '.png','wb').write(fix)
print(name + '.png', len(fix))
PY
