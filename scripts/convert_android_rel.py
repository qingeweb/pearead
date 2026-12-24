#!/usr/bin/env python3
"""Convert Android APS2 packed relocations (DT_ANDROID_REL) into standard
ELF32 DT_REL entries so Android 4.4's linker can apply them.

Android 4.4 (API 19) has no knowledge of DT_ANDROID_REL (0x6000000f). Modern
Flutter's libflutter.so stores all of its non-PLT relocations in that packed
format, so on 4.4 every R_ARM_RELATIVE pointer (including DT_INIT_ARRAY
entries) is left at its link-time value. Calling one jumps to an unmapped
address and the process dies with SIGSEGV inside the linker's CallFunction.

The APS2 format is:
    "APS2"
    SLEB128 total_count
    SLEB128 initial_r_offset
    repeat until total_count:
        SLEB128 group_size
        SLEB128 group_flags
        [flags&2] SLEB128 shared_offset_delta
        [flags&1] SLEB128 shared_r_info
        [flags&8 && flags&4] SLEB128 shared_addend_delta
        group_size times:
            [!flags&2] SLEB128 offset_delta   (running offset)
            [!flags&1] SLEB128 r_info
            [flags&8 && !flags&4] SLEB128 addend_delta

Flags: 1 grouped-by-info, 2 grouped-by-offset-delta, 4 grouped-by-addend,
       8 group-has-addend. DT_ANDROID_REL (ELF32) never carries addends.

We append a plain Elf32_Rel table at the end of the file, extend the last
PT_LOAD to cover it, and rewrite the dynamic tags in place:
    DT_ANDROID_REL  -> DT_REL
    DT_ANDROID_RELSZ -> DT_RELSZ
    DT_RELENT = 8   (added if absent)

Run this BEFORE add_dt_needed.py (which relocates PT_DYNAMIC to the end) is
fine too: we always read/write the dynamic table via PT_DYNAMIC's current
p_offset, so whichever table is live gets patched.
"""

import argparse
import struct
import sys

DT_ANDROID_REL = 0x6000000F
DT_ANDROID_RELSZ = 0x60000010
DT_REL = 17
DT_RELSZ = 18
DT_RELENT = 19
DT_NULL = 0
PT_LOAD = 1
PT_DYNAMIC = 2


def sleb128(data, pos):
    result = 0
    shift = 0
    while True:
        if pos >= len(data):
            raise ValueError("truncated SLEB128")
        b = data[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        shift += 7
        if not (b & 0x80):
            if b & 0x40:
                result -= 1 << shift
            return result, pos


def parse_header(data):
    if data[:4] != b"\x7fELF" or data[4] != 1 or data[5] != 1:
        raise ValueError("not a little-endian ELF32 file")
    e_phoff = struct.unpack_from("<I", data, 28)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 42)
    phdrs = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if off + 32 > len(data):
            raise ValueError("truncated program headers")
        p_type, p_offset, p_vaddr, _p_paddr, p_filesz, p_memsz, _fl, _al = (
            struct.unpack_from("<IIIIIIII", data, off)
        )
        phdrs.append(
            dict(type=p_type, o=p_offset, va=p_vaddr,
                 filesz=p_filesz, memsz=p_memsz, hdr=off)
        )
    return phdrs


def dynamic_entries(data, phdr):
    out = []
    pos = phdr["o"]
    end = phdr["o"] + phdr["filesz"]
    while pos + 8 <= end:
        tag, val = struct.unpack_from("<Ii", data, pos)
        if tag == DT_NULL:
            break
        out.append((tag, val, pos))
        pos += 8
    return out


def decode_aps2(data, off, size):
    if data[off:off + 4] != b"APS2":
        raise ValueError("missing APS2 magic")
    pos = off + 4
    end = off + size
    total, pos = sleb128(data, pos)
    offset, pos = sleb128(data, pos)
    relocs = []
    seen = 0
    while seen < total:
        group_size, pos = sleb128(data, pos)
        flags, pos = sleb128(data, pos)
        shared_delta = 0
        shared_info = 0
        if flags & 2:
            shared_delta, pos = sleb128(data, pos)
        if flags & 1:
            shared_info, pos = sleb128(data, pos)
        if (flags & 8) and (flags & 4):
            _addend, pos = sleb128(data, pos)  # ELF32 REL has no addend
        if group_size > total - seen:
            raise ValueError("bad group size")
        for _ in range(group_size):
            if flags & 2:
                offset += shared_delta
            else:
                delta, pos = sleb128(data, pos)
                offset += delta
            if flags & 1:
                info = shared_info
            else:
                info, pos = sleb128(data, pos)
            if (flags & 8) and not (flags & 4):
                _addend, pos = sleb128(data, pos)
            relocs.append((offset & 0xFFFFFFFF, info & 0xFFFFFFFF))
            seen += 1
    if pos != end:
        raise ValueError(f"APS2 stream ended at 0x{pos:x}, expected 0x{end:x}")
    return relocs


def patch(data):
    phdrs = parse_header(data)
    dyn = next((p for p in phdrs if p["type"] == PT_DYNAMIC), None)
    if dyn is None:
        raise ValueError("no PT_DYNAMIC")
    entries = dynamic_entries(data, dyn)
    tags = {t: v for t, v, _ in entries}
    if DT_ANDROID_REL not in tags or DT_ANDROID_RELSZ not in tags:
        return "no DT_ANDROID_REL (already standard or nothing to do)"

    packed_off = tags[DT_ANDROID_REL]
    packed_size = tags[DT_ANDROID_RELSZ]
    relocs = decode_aps2(data, packed_off, packed_size)

    # The appended bytes live at the tail of the last PT_LOAD. That segment
    # normally has a BSS tail (memsz > filesz); appending straight at the file
    # end would map our table on top of zero-initialized globals and corrupt
    # them. Insert an equal zero gap first so the table starts after BSS.
    last_load = max(
        (p for p in phdrs if p["type"] == PT_LOAD),
        key=lambda p: p["o"] + p["filesz"],
    )
    bss_gap = last_load["memsz"] - last_load["filesz"]
    if bss_gap > 0:
        data.extend(b"\0" * bss_gap)

    # A 4-byte aligned append keeps Elf32_Rel entries naturally aligned.
    while len(data) % 4:
        data.append(0)
    new_off = len(data)
    for r_offset, r_info in relocs:
        data.extend(struct.pack("<II", r_offset, r_info))

    # Consume the BSS gap: memsz == filesz means no zero-fill tail remains.
    new_filesz = new_off + len(relocs) * 8 - last_load["o"]
    new_memsz = new_filesz
    struct.pack_into("<II", data, last_load["hdr"] + 16, new_filesz, new_memsz)
    new_va = last_load["va"] + new_off - last_load["o"]

    # Rewrite tags in whichever dynamic table PT_DYNAMIC points at.
    found_rel = found_relsz = found_ent = False
    for tag, _val, pos in entries:
        if tag == DT_ANDROID_REL:
            struct.pack_into("<II", data, pos, DT_REL, new_va)
            found_rel = True
        elif tag == DT_ANDROID_RELSZ:
            struct.pack_into("<II", data, pos, DT_RELSZ, len(relocs) * 8)
            found_relsz = True
        elif tag == DT_RELENT:
            struct.pack_into("<II", data, pos, DT_RELENT, 8)
            found_ent = True
    if not (found_rel and found_relsz):
        raise ValueError("failed to rewrite dynamic tags")
    if not found_ent:
        # Replace the DT_NULL terminator with DT_RELENT, then a fresh DT_NULL.
        pos = dyn["o"]
        end = dyn["o"] + dyn["filesz"]
        while pos + 8 <= end:
            tag, _val = struct.unpack_from("<II", data, pos)
            if tag == DT_NULL:
                struct.pack_into("<II", data, pos, DT_RELENT, 8)
                struct.pack_into("<II", data, pos + 8, DT_NULL, 0)
                break
            pos += 8
        # Extend PT_DYNAMIC by one entry.
        struct.pack_into("<I", data, dyn["hdr"] + 16, dyn["filesz"] + 8)

    return f"APS2 -> DT_REL: {len(relocs)} relocations, {len(relocs)*8} bytes at 0x{new_va:x}"


def verify(data):
    phdrs = parse_header(data)
    dyn = next((p for p in phdrs if p["type"] == PT_DYNAMIC), None)
    entries = dynamic_entries(data, dyn)
    tags = {t: v for t, v, _ in entries}
    if DT_ANDROID_REL in tags:
        return "FAIL: DT_ANDROID_REL still present"
    if DT_REL not in tags or DT_RELSZ not in tags:
        return "FAIL: DT_REL/DT_RELSZ missing"
    n = tags[DT_RELSZ] // 8
    pos = tags[DT_REL]
    # Map VA back to file offset via PT_LOAD.
    load = next(
        p for p in phdrs
        if p["type"] == PT_LOAD and p["va"] <= pos < p["va"] + p["filesz"]
    )
    off = load["o"] + pos - load["va"]
    if off + n * 8 > len(data):
        return "FAIL: DT_REL table out of bounds"
    types = {}
    for i in range(n):
        _r_offset, r_info = struct.unpack_from("<II", data, off + i * 8)
        t = r_info & 0xFF
        types[t] = types.get(t, 0) + 1
    return f"OK: {n} relocations, types=" + ",".join(
        f"0x{t:x}:{c}" for t, c in sorted(types.items())
    )


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("input")
    ap.add_argument("-o", "--output", required=True)
    args = ap.parse_args()
    data = bytearray(open(args.input, "rb").read())
    print("+ " + patch(data))
    print("+ " + verify(data))
    open(args.output, "wb").write(data)
    print(f"DONE {args.output}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
