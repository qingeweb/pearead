#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
NDK_BIN="D:/fqapp-toolchain/android-sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin"
_SYSROOT="D:/fqapp-toolchain/android-sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/sysroot"
CLANG="$NDK_BIN/armv7a-linux-androideabi21-clang"
LD="$NDK_BIN/ld.lld"

OUT="$ROOT/out"
mkdir -p "$OUT"

FLAGS=(
  --target=armv7-none-linux-android21
  --sysroot="$_SYSROOT"
  -march=armv7-a
  -mfloat-abi=softfp
  -mfpu=vfpv3-d16
  -fPIC
  -Os
  -fno-builtin-strtof
  -fno-builtin-rand
  -fvisibility=default
  -DANDROID
  -I"$ROOT/src"
  -I"$_SYSROOT/usr/include"
)

echo "== compiling compat.o =="
"$CLANG" "${FLAGS[@]}" -c "$ROOT/src/compat.c" -o "$OUT/compat.o"

echo "== linking libc44compat.so (sysv + gnu hash) =="
"$CLANG" "${FLAGS[@]}" -shared \
  -o "$OUT/libc44compat.so" \
  "$OUT/compat.o" \
  -Wl,--hash-style=both \
  -Wl,-soname,libc44compat.so

ls -lh "$OUT/libc44compat.so"
echo "== exported symbols =="
python - "$OUT/libc44compat.so" <<'PY'
import struct, sys
p=sys.argv[1]; data=open(p,'rb').read(); e='<'
e_shoff=struct.unpack_from(e+'I',data,32)[0]
es,sn,si=struct.unpack_from(e+'HHH',data,46)
shstr=struct.unpack_from(e+'I',data,e_shoff+si*es+16)[0]
def cstr(o): return data[o:data.index(b'\0',o)].decode('latin1')
secs={}
for i in range(sn):
    v=struct.unpack_from(e+'IIIIIIIIII',data,e_shoff+i*es)
    secs[cstr(shstr+v[0])]=(v[4],v[5])
so,ss=secs['.dynsym']; strt=data[secs['.dynstr'][0]:secs['.dynstr'][0]+secs['.dynstr'][1]]
names=[]
for i in range(ss//16):
    st_n,st_v,st_s,st_i,st_o,st_sh=struct.unpack_from(e+'IIIBBH',data,so+i*16)
    if st_sh==0 or st_n==0: continue
    end=strt.find(b'\0',st_n)
    if end>=0: names.append(strt[st_n:end].decode('latin1'))
print(f"{len(names)} symbols:")
for n in sorted(names): print(' ',n)
PY
