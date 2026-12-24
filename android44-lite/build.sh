#!/usr/bin/env bash
# 手工构建原生 4.4 精简版 APK：aapt2 -> javac -> d8 -> zipalign -> apksigner
# 完全绕开 Gradle/Flutter，产出不依赖 GLES2 的纯原生包。
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROJ="$ROOT/android44-lite"
TOOL="D:/fqapp-toolchain"
JDK="$TOOL/jdk-17.0.21.1+2"
SDK="$TOOL/android-sdk"
BT="$SDK/build-tools/36.0.0"
AJAR="$SDK/platforms/android-34/android.jar"
JDKBIN="$JDK/bin"
export JAVA_HOME="$JDK"
export PATH="$JDKBIN:$PATH"

cd "$PROJ"
python - <<'PYCLR'
import shutil, os
for d in ('gen', 'obj', 'dex', 'build'):
    if os.path.isdir(d):
        shutil.rmtree(d, ignore_errors=False)
os.makedirs('gen', exist_ok=True)
os.makedirs('obj', exist_ok=True)
os.makedirs('dex', exist_ok=True)
os.makedirs('build/gen', exist_ok=True)
PYCLR

echo "[0/6] build armv7 CENC native library (API19 compatible)"
NDK="$TOOL/android-sdk/ndk/28.2.13676358"
CLANG="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe"
if [ -f "$CLANG" ]; then
  mkdir -p "$PROJ/libs/lib/armeabi"
  "$CLANG" --target=armv7a-none-linux-android21 -fPIC -shared -O2 -std=c11 \
    -Wl,--no-undefined -I"$PROJ/jni" -I"$ROOT/native/crypto_core" -I"$JDK/include" \
    -o "$PROJ/libs/lib/armeabi/libc44cenc.so" \
    "$PROJ/jni/cenc_jni.c" \
    "$ROOT/native/crypto_core/sp_aes.c" \
    "$ROOT/native/crypto_core/sp_error.c" \
    "$ROOT/native/crypto_core/mp4_cenc.c" \
    "$ROOT/native/crypto_core/sp_stream.c" \
    "$ROOT/native/third_party/tiny_aes/aes.c"
fi

echo "[1/6] aapt2 compile resources"
"$BT/aapt2.exe" compile --dir res -o build/res.zip

echo "[2/6] aapt2 link + generate R.java"
"$BT/aapt2.exe" link -o build/base.apk \
  -I "$AJAR" \
  --manifest AndroidManifest.xml \
  --java gen \
  --min-sdk-version 19 \
  --target-sdk-version 19 \
  build/res.zip

echo "[2.5/6] generate SyncSecrets.java from local_sync_config.properties (not committed)"
python - <<'PYGEN'
from pathlib import Path
cfg = {}
f = Path('local_sync_config.properties')
if f.is_file():
    for line in f.read_text(encoding='utf-8').splitlines():
        line = line.strip()
        if line and not line.startswith('#') and '=' in line:
            k, v = line.split('=', 1)
            cfg[k.strip()] = v.strip()
def j(s):
    return '"' + s.replace('\\', '\\\\').replace('"', '\\"') + '"'
out = Path('gen/com/pearead/lite')
out.mkdir(parents=True, exist_ok=True)
(out / 'SyncSecrets.java').write_text(
    'package com.pearead.lite;\n'
    '/** 构建期注入的本机 WebDAV 配置；仓库不含明文凭据。 */\n'
    'final class SyncSecrets {\n'
    '    static final String ENDPOINT = ' + j(cfg.get('endpoint', '')) + ';\n'
    '    static final String USER = ' + j(cfg.get('user', '')) + ';\n'
    '    static final String PASSWORD = ' + j(cfg.get('password', '')) + ';\n'
    '    private SyncSecrets() {}\n'
    '}\n',
    encoding='utf-8',
)
PYGEN

echo "[3/6] javac (source/target 8)"
find src gen -name '*.java' > build/sources.list
CP=""
if [ -f libs/rhino-1.7.13.jar ]; then CP="libs/rhino-1.7.13.jar"; fi
if [ -f libs/jsoup-1.7.3.jar ]; then CP="$CP;libs/jsoup-1.7.3.jar"; fi
if [ -d libs/ext ]; then CP="$CP;libs/ext/*"; fi
"$JDKBIN/javac.exe" -source 8 -target 8 -bootclasspath "$AJAR" \
  -encoding UTF-8 -cp "$CP" -d obj @build/sources.list

echo "[4/6] d8 -> classes.dex (with Rhino JS engine, trimmed BouncyCastle)"
find obj -name '*.class' > build/classes.list
# 仅保留 smbj 实际引用的 BouncyCastle 类（26/3330），其余 PQC/JCE/ASN1 全不进 dex。
python tools/trim_bouncycastle.py build/bc-min.jar
RHINO_ARGS=""
if [ -f libs/rhino-1.7.13.jar ]; then
  RHINO_ARGS="libs/rhino-1.7.13.jar"
fi
if [ -f libs/jsoup-1.7.3.jar ]; then
  RHINO_ARGS="$RHINO_ARGS libs/jsoup-1.7.3.jar"
fi
if [ -d libs/ext ]; then
  for jar in libs/ext/*.jar; do
    case "$jar" in
      *bcprov-jdk15on*) continue ;;
    esac
    RHINO_ARGS="$RHINO_ARGS $jar"
  done
  RHINO_ARGS="$RHINO_ARGS build/bc-min.jar"
fi
# shellcheck disable=SC2086
"$BT/d8.bat" --lib "$AJAR" --min-api 19 --output dex @build/classes.list $RHINO_ARGS 2>/dev/null

echo "[5/6] package dex + jsoup resources into apk"
cp dex/classes.dex build/classes.dex
rm -rf build/jarres && mkdir -p build/jarres
if [ -f libs/jsoup-1.7.3.jar ]; then
  unzip -o -q libs/jsoup-1.7.3.jar 'org/jsoup/nodes/*.properties' -d build/jarres
fi
if [ -f libs/rhino-1.7.13.jar ]; then
  unzip -o -q libs/rhino-1.7.13.jar 'org/mozilla/javascript/resources/*.properties' -d build/jarres
fi
cd build
# 用 python 把 classes.dex 和 jsoup/rhino 资源表塞进 apk（zip 追加）
python - <<'PY'
import os, zipfile
z = zipfile.ZipFile('base.apk', 'a')
z.write('classes.dex', 'classes.dex')
for root, dirs, files in os.walk('jarres'):
    for name in files:
        p = os.path.join(root, name)
        z.write(p, os.path.relpath(p, 'jarres').replace(os.sep, '/'))
if os.path.isfile('../libs/lib/armeabi/libc44cenc.so'):
    zi = zipfile.ZipInfo('lib/armeabi/libc44cenc.so')
    zi.compress_type = zipfile.ZIP_STORED
    zi.external_attr = 0o644 << 16
    with open('../libs/lib/armeabi/libc44cenc.so', 'rb') as f:
        z.writestr(zi, f.read())
z.close()
PY
cd "$PROJ"

echo "[6/6] zipalign + apksigner"
VERSION="$(grep -o 'android:versionName="[^"]*"' AndroidManifest.xml | head -1 | sed 's/.*versionName="\([^"]*\)".*/\1/')"
OUT="build/梨子阅读-${VERSION}-lite.apk"
"$BT/zipalign.exe" -f -p 4 build/base.apk build/aligned.apk
if [ -f "$ROOT/android/keystore.properties" ]; then
  "$BT/apksigner.bat" sign \
    --ks "$(grep '^storeFile=' "$ROOT/android/keystore.properties" | cut -d= -f2-)" \
    --ks-key-alias "$(grep '^keyAlias=' "$ROOT/android/keystore.properties" | cut -d= -f2-)" \
    --ks-pass "pass:$(grep '^storePassword=' "$ROOT/android/keystore.properties" | cut -d= -f2-)" \
    --key-pass "pass:$(grep '^keyPassword=' "$ROOT/android/keystore.properties" | cut -d= -f2-)" \
    --out "$OUT" build/aligned.apk
else
  echo "keystore.properties not found" >&2
  exit 1
fi

echo "[7/7] archive -> releases (old apks go to releases/history)"
bash "$ROOT/scripts/archive_release.sh" "$PROJ/$OUT"

echo "[8/8] auto-install to JDRead when connected"
bash "$ROOT/scripts/install_lite_to_jdread.sh" "$PROJ/$OUT" || true

echo "DONE: $PROJ/$OUT"
ls -la "$OUT"
