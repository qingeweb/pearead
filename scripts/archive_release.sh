#!/usr/bin/env bash
# 归档编译产物：releases/ 根目录只保留每条版本线（lite / arm64 / 其他）最新一份 APK，
# 其余历史 APK 自动移入 releases/history/，并同步更新 releases/SHA256SUMS。
# 用法：bash scripts/archive_release.sh <新编译的apk路径> [更多apk路径 ...]
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
python - "$ROOT" "$@" <<'PY'
import glob, hashlib, os, shutil, sys

root = os.path.abspath(sys.argv[1])
new_apks = [os.path.abspath(p) for p in sys.argv[2:]]
if not new_apks:
    print('usage: archive_release.sh <apk> [apk ...]', file=sys.stderr)
    sys.exit(1)
releases = os.path.join(root, 'releases')
history = os.path.join(releases, 'history')
os.makedirs(history, exist_ok=True)


def channel(name):
    low = name.lower()
    if low.endswith('-lite.apk') or 'lite' in low:
        return 'lite'
    if 'arm64' in low:
        return 'arm64'
    if 'armv7' in low:
        return 'armv7'
    return 'other'


for src in new_apks:
    if not os.path.isfile(src):
        print('APK not found: ' + src, file=sys.stderr)
        sys.exit(1)
    name = os.path.basename(src)
    dst = os.path.join(releases, name)
    if src != dst:
        shutil.copy2(src, dst)
    ch = channel(name)
    for old in sorted(glob.glob(os.path.join(releases, '*.apk'))):
        old_name = os.path.basename(old)
        if old_name == name or channel(old_name) != ch:
            continue
        target = os.path.join(history, old_name)
        if os.path.exists(target):
            os.remove(target)
        shutil.move(old, target)
        print('archived: ' + old_name + ' -> history/')

with open(os.path.join(releases, 'SHA256SUMS'), 'w', encoding='utf-8', newline='\n') as f:
    for p in sorted(glob.glob(os.path.join(releases, '*.apk'))):
        h = hashlib.sha256(open(p, 'rb').read()).hexdigest()
        f.write('%s *%s\n' % (h, os.path.basename(p)))

print('current:')
for p in sorted(glob.glob(os.path.join(releases, '*.apk'))):
    print('  ' + os.path.basename(p))
PY
