#!/usr/bin/env python3
"""Patch a Flutter release APK for Android 4.4 compatibility.

Two things are needed:

1. Flutter 3.x / NDK 28 ships libflutter.so and libfq_plugin_host.so with only
   DT_GNU_HASH.  Android 4.4's linker requires SysV DT_HASH, so we inject one
   (see patch_elf_sysv_hash.py).

2. Injecting changes the APK entries, so the APK must be re-zipaligned and
   re-signed with v1 + v2 schemes (4.4 only understands v1/JAR signing).

Usage:
  python patch_android44_apk.py <input.apk> -o <output.apk> \
      --build-tools <dir> --keystore <jks> --store-pass <pw> \
      --key-alias <alias> --key-pass <pw>
"""

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from patch_elf_sysv_hash import patch as patch_elf, verify as verify_elf  # noqa: E402
from add_dt_needed import add_needed  # noqa: E402
from convert_android_rel import patch as convert_rel, verify as verify_rel  # noqa: E402
from patch_dex_code_cache import patch as patch_dex  # noqa: E402

TARGET_SOS = ("lib/armeabi-v7a/libflutter.so", "lib/armeabi-v7a/libfq_plugin_host.so")

# Dart's bundled libc++ uses std::locale during static initialization. On
# Android 4.4 the `locale::id::__get()` helper can hand out __id_ - 1 == -1
# for a facet whose call_once has not published its id yet; install() then
# indexes facets_[-1] and jumps to garbage. Neutralising the decrement keeps
# every id unique and non-negative (the values are only ever used as facet
# array indices, so shifting them by one is harmless).
LOCALE_ID_GET_VA = 0x2F692A
LOCALE_ID_GET_OLD = b"\x01\x38"  # subs r0, #1
LOCALE_ID_GET_NEW = b"\x00\xbf"  # nop


def va_to_file_offset(data, va):
    import struct
    e_phoff = struct.unpack_from("<I", data, 28)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 42)
    for i in range(e_phnum):
        o = e_phoff + i * e_phentsize
        p_type, p_offset, p_vaddr, _pa, p_filesz, _ms, _fl, _al = struct.unpack_from(
            "<IIIIIIII", data, o
        )
        if p_type == 1 and p_vaddr <= va < p_vaddr + p_filesz:
            return p_offset + (va - p_vaddr)
    return None


def patch_locale_id(data):
    off = va_to_file_offset(data, LOCALE_ID_GET_VA)
    if off is None:
        return "locale-id: VA not mapped (skipped)"
    if data[off:off + 2] == LOCALE_ID_GET_NEW:
        return "locale-id: already patched"
    if data[off:off + 2] != LOCALE_ID_GET_OLD:
        return "locale-id: unexpected bytes (skipped)"
    data[off:off + 2] = LOCALE_ID_GET_NEW
    return "locale-id: nop'd decrement"


def run(cmd, **kwargs):
    print("+ " + " ".join(str(c) for c in cmd))
    subprocess.run([str(c) for c in cmd], check=True, **kwargs)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("input")
    ap.add_argument("-o", "--output", required=True)
    ap.add_argument("--build-tools", required=True)
    ap.add_argument("--keystore-properties", required=True,
                    help="android/keystore.properties (keeps passwords off the command line)")
    ap.add_argument("--java-home", default=os.environ.get("JAVA_HOME"))
    ap.add_argument("--inject-so", action="append", default=[],
                    metavar="APK_PATH=LOCAL_FILE",
                    help="replace/inject a .so before patching (repeatable)")
    args = ap.parse_args()

    injections = {}
    for spec in args.inject_so:
        if "=" not in spec:
            print(f"FAIL bad --inject-so: {spec}", file=sys.stderr)
            return 1
        apk_path, local = spec.split("=", 1)
        injections[apk_path.strip("/")] = local

    def load_properties(path):
        result = {}
        with open(path, "r", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                k, v = line.split("=", 1)
                result[k.strip()] = v.strip()
        return result

    props = load_properties(args.keystore_properties)
    keystore = props.get("storeFile")
    store_pass = props.get("storePassword")
    key_alias = props.get("keyAlias")
    key_pass = props.get("keyPassword")
    if not all([keystore, store_pass, key_alias, key_pass]):
        print("FAIL keystore.properties missing storeFile/storePassword/keyAlias/keyPassword",
              file=sys.stderr)
        return 1

    work = tempfile.mkdtemp(prefix="fq44apk-")
    try:
        raw_dir = os.path.join(work, "raw")
        os.makedirs(raw_dir)
        compress_map = {}
        with zipfile.ZipFile(args.input, "r") as zf:
            names = zf.namelist()
            for name in names:
                compress_map[name] = zf.getinfo(name).compress_type
            missing = [n for n in TARGET_SOS if n not in names]
            if missing:
                print(f"FAIL missing entries in APK: {missing}", file=sys.stderr)
                return 1
            zf.extractall(raw_dir)

        # Inject/replace extra .so files (e.g. the Android 4.4 compat shim).
        for rel, local in injections.items():
            dest = os.path.join(raw_dir, *rel.split("/"))
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            shutil.copy(local, dest)
            if rel not in names:
                names.append(rel)
                compress_map[rel] = zipfile.ZIP_STORED
            print(f"OK injected {rel} <- {local}")

        # Redirect Flutter's Context.getCodeCacheDir() calls (API 21+) to
        # Context.getCacheDir() in every DEX. Dalvik resolves invoke-virtual
        # against the declared Context type, so an Application subclass
        # override cannot fix this on API 19.
        for dexname in [n for n in names if n.endswith(".dex")]:
            dexpath = os.path.join(raw_dir, *dexname.split("/"))
            dexdata = bytearray(open(dexpath, "rb").read())
            dex_result = patch_dex(dexdata)
            if "redirected" in dex_result:
                open(dexpath, "wb").write(dexdata)
            elif "no matching" in dex_result:
                print(f"FAIL {dexname}: {dex_result}", file=sys.stderr)
                return 1
            print(f"OK {dexname}: {dex_result}")

        # Patch each target .so in place inside the extracted tree.
        for rel in TARGET_SOS:
            path = os.path.join(raw_dir, *rel.split("/"))
            with open(path, "rb") as f:
                data = bytearray(f.read())
            result = patch_elf(data)
            check = verify_elf(data)
            if os.path.basename(rel) == "libflutter.so":
                result += "; " + patch_locale_id(data)
            # Android 4.4 has no DT_ANDROID_REL support. Convert APS2 packed
            # relocations to standard DT_REL before anything else touches the
            # dynamic table, otherwise every data pointer (including the
            # DT_INIT_ARRAY entries) stays unrelocated and the linker calls a
            # raw link-time offset -> SIGSEGV.
            rel_result = convert_rel(data)
            result += "; " + rel_result
            check += "; " + verify_rel(data)
            # libflutter.so additionally needs a DT_NEEDED on the compat shim:
            # Android 4.4's linker does not backfill symbols from already-loaded
            # libraries, so the shim must be an explicit dependency.
            if os.path.basename(rel) == "libflutter.so" and "lib/armeabi-v7a/libc44compat.so" in injections:
                data = add_needed(data, "libc44compat.so", position="first")
                result += "; +DT_NEEDED libc44compat.so"
            with open(path, "wb") as f:
                f.write(data)
            print(f"OK {rel}: {result}; {check}")

        # Rebuild an unsigned, unaligned APK. Preserve compression attributes
        # where possible; .so entries are STORED in modern Flutter APKs.
        unsigned = os.path.join(work, "unsigned.apk")
        with zipfile.ZipFile(unsigned, "w") as zout:
            for rel in names:
                path = os.path.join(raw_dir, *rel.split("/"))
                if os.path.isdir(path):
                    continue
                # Preserve the original compression method for every entry.
                # resources.arsc must stay STORED (Android requires 4-byte
                # alignment), and .so entries keep whatever the build chose.
                zout.writestr(
                    rel,
                    open(path, "rb").read(),
                    compress_type=compress_map.get(rel, zipfile.ZIP_STORED),
                )

        aligned = os.path.join(work, "aligned.apk")
        zipalign = os.path.join(args.build_tools, "zipalign.exe")
        if not os.path.isfile(zipalign):
            zipalign = os.path.join(args.build_tools, "zipalign")
        run([zipalign, "-f", "-p", "4", unsigned, aligned])

        # Sign with v1 + v2 (and v3 when available; harmless on 4.4).
        apksigner = os.path.join(args.build_tools, "apksigner.bat")
        if not os.path.isfile(apksigner):
            apksigner = os.path.join(args.build_tools, "apksigner")
        env = os.environ.copy()
        if args.java_home:
            env["JAVA_HOME"] = args.java_home
            env["PATH"] = os.path.join(args.java_home, "bin") + os.pathsep + env.get("PATH", "")
        run([
            apksigner, "sign",
            "--v1-signing-enabled", "true",
            "--v2-signing-enabled", "true",
            "--ks", keystore,
            "--ks-pass", "pass:" + store_pass,
            "--ks-key-alias", key_alias,
            "--key-pass", "pass:" + key_pass,
            "--min-sdk-version", "19",
            "--out", args.output,
            aligned,
        ], env=env)

        print(f"DONE {args.output}")
        return 0
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
