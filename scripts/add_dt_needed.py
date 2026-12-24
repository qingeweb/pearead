#!/usr/bin/env python3
"""Add a DT_NEEDED entry to an ELF32 shared object.

Used to make libflutter.so depend on libc44compat.so, so Android 4.4's linker
resolves the API 21+ libc symbols from the compat library at load time.

Strategy:
  * Append the soname string to .dynstr (at end of file, mapped by the last LOAD).
  * Rewrite PT_DYNAMIC into a new location at end of file with one extra
    DT_NEEDED entry, then point PT_DYNAMIC at it.
  * Extend the last PT_LOAD so both new blobs are mapped.
"""

import argparse
import struct
import sys

PT_LOAD = 1
PT_DYNAMIC = 2
DT_NULL = 0
DT_NEEDED = 1
DT_STRTAB = 5


def add_needed(data: bytearray, needed: str, position: str = "first") -> bytearray:
    assert data[:4] == b"\x7fELF" and data[4] == 1 and data[5] == 1, "need ELF32 LE"

    e_phoff = struct.unpack_from("<I", data, 28)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 42)
    loads, dyn = [], None
    for i in range(e_phnum):
        o = e_phoff + i * e_phentsize
        (t, off, va, pa, fs, ms, fl, al) = struct.unpack_from("<IIIIIIII", data, o)
        if t == PT_LOAD:
            loads.append(dict(o=o, off=off, va=va, fs=fs, ms=ms))
        elif t == PT_DYNAMIC:
            dyn = dict(o=o, off=off, va=va, fs=fs)

    def va_to_off(va):
        for L in loads:
            if L["va"] <= va < L["va"] + L["fs"]:
                return L["off"] + (va - L["va"])
        raise ValueError(f"vaddr {va:#x} not in any PT_LOAD")

    entries = []
    strtab_va = None
    for off in range(dyn["off"], dyn["off"] + dyn["fs"], 8):
        t, v = struct.unpack_from("<II", data, off)
        if t == DT_NULL:
            break
        entries.append((t, v))
        if t == DT_STRTAB:
            strtab_va = v
    if strtab_va is None:
        raise ValueError("no DT_STRTAB")

    strtab_off = va_to_off(strtab_va)

    e_shoff = struct.unpack_from("<I", data, 32)[0]
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 46)
    shstr_off = struct.unpack_from("<I", data, e_shoff + e_shstrndx * e_shentsize + 16)[0]

    def cstr(o):
        # An already-patched library may carry a DT_NEEDED string appended
        # past the original .dynstr section; be tolerant of that case.
        if o < 0 or o >= len(data) or b"\0" not in data[o:o + 4096]:
            return ""
        end = data.index(b"\0", o)
        return data[o:end].decode("latin1")

    strtab_size = None
    for i in range(e_shnum):
        v = struct.unpack_from("<IIIIIIIIII", data, e_shoff + i * e_shentsize)
        if cstr(shstr_off + v[0]) == ".dynstr":
            strtab_size = v[5]
            break
    if strtab_size is None:
        strtab_size = 0x1000

    existing = [cstr(strtab_off + v) for (t, v) in entries if t == DT_NEEDED]
    if needed in existing:
        return data  # already present

    last = max(loads, key=lambda L: L["off"] + L["fs"])

    # Preserve the last LOAD's BSS tail: appending at the file end without
    # this gap would map our new strings/dynamic table on top of BSS globals.
    bss_gap = last["ms"] - last["fs"]
    if bss_gap > 0:
        data.extend(b"\0" * bss_gap)

    pad = (-len(data)) % 4
    if pad:
        data.extend(b"\0" * pad)
    new_str_off = len(data)
    new_str_va = last["va"] + (new_str_off - last["off"])
    new_str_idx = new_str_va - strtab_va
    data.extend(needed.encode() + b"\0")

    needed_entry = (DT_NEEDED, new_str_idx)
    if position == "first":
        idx = 1 if entries and entries[0][0] == DT_NEEDED else 0
        new_entries = entries[:idx] + [needed_entry] + entries[idx:]
    else:
        new_entries = entries + [needed_entry]
    new_entries.append((DT_NULL, 0))

    pad2 = (-len(data)) % 4
    if pad2:
        data.extend(b"\0" * pad2)
    new_dyn_off = len(data)
    for t, v in new_entries:
        data.extend(struct.pack("<II", t, v))

    new_dyn_va = last["va"] + (new_dyn_off - last["off"])
    new_end = len(data)
    new_filesz = new_end - last["off"]
    new_memsz = new_filesz
    struct.pack_into("<II", data, last["o"] + 16, new_filesz, new_memsz)
    struct.pack_into("<II", data, dyn["o"] + 4, new_dyn_off, new_dyn_va)
    struct.pack_into("<II", data, dyn["o"] + 16, len(new_entries) * 8, len(new_entries) * 8)

    for i in range(e_shnum):
        v_off = e_shoff + i * e_shentsize
        v = struct.unpack_from("<IIIIIIIIII", data, v_off)
        if cstr(shstr_off + v[0]) == ".dynstr":
            struct.pack_into("<I", data, v_off + 20, strtab_size + len(needed) + 1)
            break

    return data


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("input")
    ap.add_argument("-o", "--output", required=True)
    ap.add_argument("--needed", required=True, help="soname to add, e.g. libc44compat.so")
    ap.add_argument("--position", choices=["first", "last"], default="first")
    args = ap.parse_args()

    data = bytearray(open(args.input, "rb").read())
    result = add_needed(data, args.needed, args.position)
    open(args.output, "wb").write(result)
    print(f"OK added DT_NEEDED {args.needed}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
