#!/usr/bin/env python3
"""Redirect Flutter's Context.getCodeCacheDir() calls to getCacheDir() in DEX.

Flutter 3.x's io.flutter.util.PathUtils calls:

    cacheDir = applicationContext.getCodeCacheDir();  // API 21+

On Android 4.4 Dalvik resolves invoke-virtual against the declared type
android.content.Context, so defining an override in an Application/Activity
subclass does not help -- resolution fails with NoSuchMethodError before
dispatch.

getCacheDir() has the identical descriptor ()Ljava/io/File; and exists since
API 1. We locate every invoke-virtual(...) whose method_id resolves to
Context.getCodeCacheDir and rewrite the 16-bit method index to the existing
Context.getCacheDir method_id. Method ids themselves are left untouched, so
the DEX's required sort order is preserved (rewriting names breaks dexopt).

Usage:
    python patch_dex_code_cache.py classes.dex -o classes_patched.dex
"""

import argparse
import hashlib
import struct
import sys
import zlib


def uleb128(data, pos):
    result = 0
    shift = 0
    while True:
        b = data[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, pos
        shift += 7


def parse_dex(data):
    if data[:4] not in (b"dex\n", b"dey\n"):
        raise ValueError("not a DEX file")
    h = struct.unpack_from("<20I", data, 32)
    return dict(
        endian_tag=h[2],
        string_ids_size=h[6], string_ids_off=h[7],
        type_ids_size=h[8], type_ids_off=h[9],
        method_ids_size=h[14], method_ids_off=h[15],
        data_size=h[18], data_off=h[19],
    )


def patch(data):
    info = parse_dex(data)
    if info["endian_tag"] != 0x12345678:
        raise ValueError("unexpected DEX endianness")

    strs = []
    for i in range(info["string_ids_size"]):
        off = struct.unpack_from("<I", data, info["string_ids_off"] + i * 4)[0]
        length, pos = uleb128(data, off)
        strs.append(bytes(data[pos:pos + length]).decode("utf-8", "replace"))
    tys = []
    for i in range(info["type_ids_size"]):
        tys.append(strs[struct.unpack_from("<I", data, info["type_ids_off"] + i * 4)[0]])

    def find_method(class_name, name):
        result = []
        for i in range(info["method_ids_size"]):
            off = info["method_ids_off"] + i * 8
            class_idx, proto_idx, name_idx = struct.unpack_from("<HHI", data, off)
            if tys[class_idx] == class_name and strs[name_idx] == name:
                result.append((i, proto_idx))
        return result

    # Flutter 3.x PathUtils also calls Context.getDataDir() on newer engines.
    # API 19 has neither method; both return ()Ljava/io/File; and can be safely
    # redirected to the API 1 getCacheDir().
    sources = (
        find_method("Landroid/content/Context;", "getCodeCacheDir") +
        find_method("Landroid/content/Context;", "getDataDir")
    )
    if not sources:
        return "no Context.getCodeCacheDir/getDataDir method_id"
    replacements = {
        proto: idx
        for idx, proto in find_method("Landroid/content/Context;", "getCacheDir")
    }
    changed = []
    for src_id, proto in sources:
        if proto not in replacements:
            changed.append(f"#{src_id}: no matching getCacheDir proto")
            continue
        dst_id = replacements[proto]
        count = 0
        pos = info["data_off"]
        end = min(info["data_off"] + info["data_size"], len(data) - 3)
        while pos < end - 3:
            opcode = data[pos] & 0xFF
            if opcode in (0x6E, 0x6F):  # invoke-virtual / invoke-virtual/range
                target = struct.unpack_from("<H", data, pos + 2)[0]
                if target == src_id:
                    struct.pack_into("<H", data, pos + 2, dst_id)
                    count += 1
            pos += 2
        changed.append(f"#{src_id} -> #{dst_id}: redirected {count} invoke(s)")

    # Recompute the DEX SHA-1 signature and Adler32 checksum.
    sig = hashlib.sha1(bytes(data[32:])).digest()
    data[12:32] = sig
    checksum = zlib.adler32(bytes(data[12:])) & 0xFFFFFFFF
    struct.pack_into("<I", data, 8, checksum)
    return "; ".join(changed)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("input")
    ap.add_argument("-o", "--output", required=True)
    args = ap.parse_args()
    data = bytearray(open(args.input, "rb").read())
    print("+ " + patch(data))
    open(args.output, "wb").write(data)
    return 0


if __name__ == "__main__":
    sys.exit(main())
