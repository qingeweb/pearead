#!/usr/bin/env python3
"""Inject a SysV DT_HASH table into ELF32 shared objects that only have DT_GNU_HASH.

Android 4.4 (API 19)'s bionic linker does not understand DT_GNU_HASH and
requires DT_HASH.  Modern NDK toolchains emit GNU hash only, so libraries
built with them fail to load on 4.4 with:

    dlopen failed: empty/missing DT_HASH in "libxxx.so" (built with --hash-style=gnu?)

This tool builds a SysV hash table from the existing .dynsym, appends it to
the file, extends the last PT_LOAD segment so the linker can map it, and
replaces the DT_GNU_HASH dynamic entry with DT_HASH pointing to the new table.

SysV hash is understood by every Android version, so the patched library
keeps working on modern devices too.
"""

import argparse
import struct
import sys


PT_LOAD = 1
PT_DYNAMIC = 2
DT_NULL = 0
DT_HASH = 4
DT_GNU_HASH = 0x6FFFFEF5
DT_SYMTAB = 6
DT_SYMENT = 11
DT_STRTAB = 5
DT_STRSZ = 10


def elf_hash(name: bytes) -> int:
    """The classic System V ELF hash function."""
    h = 0
    for c in name:
        h = ((h << 4) + c) & 0xFFFFFFFF
        g = h & 0xF0000000
        if g:
            h ^= g >> 24
        h &= ~g & 0xFFFFFFFF
    return h & 0xFFFFFFFF


def is_prime(n: int) -> bool:
    if n < 2:
        return False
    if n % 2 == 0:
        return n == 2
    i = 3
    while i * i <= n:
        if n % i == 0:
            return False
        i += 2
    return True


def bucket_count(symcount: int) -> int:
    """Pick a prime near half the symbol count (SysV convention)."""
    target = max(1, symcount // 2)
    n = target
    while n >= 1:
        if is_prime(n):
            return n
        n -= 1
    return 1


def parse_elf(data: bytearray):
    if data[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    if data[4] != 1:
        raise ValueError("only ELF32 is supported")
    if data[5] != 1:
        raise ValueError("only little-endian ELF is supported")

    e_phoff = struct.unpack_from("<I", data, 28)[0]
    e_shoff = struct.unpack_from("<I", data, 32)[0]
    e_phentsize, e_phnum, e_shentsize, e_shnum, e_shstrndx = struct.unpack_from(
        "<HHHHH", data, 42
    )

    loads = []
    dynamic = None
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type, p_offset, p_vaddr, p_paddr, p_filesz, p_memsz, p_flags, p_align = (
            struct.unpack_from("<IIIIIIII", data, off)
        )
        if p_type == PT_LOAD:
            loads.append(
                {
                    "phoff": off,
                    "offset": p_offset,
                    "vaddr": p_vaddr,
                    "filesz": p_filesz,
                    "memsz": p_memsz,
                    "align": p_align,
                }
            )
        elif p_type == PT_DYNAMIC:
            dynamic = {
                "phoff": off,
                "offset": p_offset,
                "vaddr": p_vaddr,
                "filesz": p_filesz,
                "memsz": p_memsz,
            }

    if not loads:
        raise ValueError("no PT_LOAD segment")
    if dynamic is None:
        raise ValueError("no PT_DYNAMIC segment")

    # section headers give us the exact .dynsym size; the dynamic table itself
    # does not carry a symbol count unless DT_HASH already exists.
    shstr_off = struct.unpack_from(
        "<I", data, e_shoff + e_shstrndx * e_shentsize + 16
    )[0]

    def cstr(off: int) -> str:
        end = data.index(b"\0", off)
        return data[off:end].decode("latin1")

    dynsym_off = dynsym_size = dynsym_entsize = None
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        sh_name, sh_type, sh_flags, sh_addr, sh_offset, sh_size, sh_link, sh_info, sh_addralign, sh_entsize = struct.unpack_from(
            "<IIIIIIIIII", data, off
        )
        if cstr(shstr_off + sh_name) == ".dynsym":
            dynsym_off, dynsym_size, dynsym_entsize = sh_offset, sh_size, sh_entsize

    tags = {}
    tag_offsets = {}
    for off in range(dynamic["offset"], dynamic["offset"] + dynamic["filesz"], 8):
        tag, val = struct.unpack_from("<II", data, off)
        if tag == DT_NULL:
            break
        tags[tag] = val
        tag_offsets[tag] = off

    return {
        "loads": loads,
        "dynamic": dynamic,
        "tags": tags,
        "tag_offsets": tag_offsets,
        "dynsym": (dynsym_off, dynsym_size, dynsym_entsize),
        "e_phoff": e_phoff,
        "e_phentsize": e_phentsize,
        "e_phnum": e_phnum,
    }


def build_sysv_hash(data: bytearray, info: dict) -> bytes:
    sym_off, sym_size, sym_entsize = info["dynsym"]
    strtab_off = info["tags"].get(DT_STRTAB)
    strtab_size = info["tags"].get(DT_STRSZ, 0)
    if sym_off is None or strtab_off is None:
        raise ValueError("cannot locate .dynsym / .dynstr")

    sym_entsize = sym_entsize or 16
    symcount = sym_size // sym_entsize
    if symcount == 0:
        raise ValueError("empty .dynsym")

    def offset_to_file(vaddr_or_offset: int) -> int:
        # For the segments we care about (the ones holding dynsym/dynstr),
        # the dynamic table stores虚拟地址.  Translate through PT_LOAD.
        for load in info["loads"]:
            if load["vaddr"] <= vaddr_or_offset < load["vaddr"] + load["filesz"]:
                return load["offset"] + (vaddr_or_offset - load["vaddr"])
        # A few toolchains store plain file offsets; accept that too.
        if vaddr_or_offset < len(data):
            return vaddr_or_offset
        raise ValueError(f"cannot map address {vaddr_or_offset:#x} to file offset")

    str_file_off = offset_to_file(strtab_off)

    nbucket = bucket_count(symcount)
    nchain = symcount
    buckets = [0] * nbucket
    chains = [0] * nchain

    for i in range(1, symcount):
        st_name = struct.unpack_from("<I", data, sym_off + i * sym_entsize)[0]
        name_start = str_file_off + st_name
        if name_start >= len(data):
            continue
        name_end = data.find(b"\0", name_start, min(str_file_off + strtab_size, len(data)))
        if name_end < 0:
            continue
        name = bytes(data[name_start:name_end])
        if not name:
            continue
        b = elf_hash(name) % nbucket
        chains[i] = buckets[b]
        buckets[b] = i

    blob = struct.pack("<II", nbucket, nchain)
    blob += struct.pack("<" + "I" * nbucket, *buckets)
    blob += struct.pack("<" + "I" * nchain, *chains)
    return blob, nbucket, nchain


def patch(data: bytearray) -> str:
    info = parse_elf(data)
    tags = info["tags"]

    if DT_HASH in tags:
        return "already-has-dt-hash"

    if DT_GNU_HASH not in tags:
        raise ValueError("neither DT_HASH nor DT_GNU_HASH found")

    blob, nbucket, nchain = build_sysv_hash(data, info)

    # Append the new table at the end of the file, then extend the last
    # PT_LOAD so the dynamic loader maps it.  Section headers may live at the
    # end of the file; appending after them is fine (loaders ignore them).
    last = max(info["loads"], key=lambda L: L["offset"] + L["filesz"])

    # CRITICAL: the last PT_LOAD usually has a BSS tail (memsz > filesz).
    # Bytes appended at the file end would otherwise be mapped ON TOP of that
    # BSS, overwriting zero-initialized globals with our table data. Insert a
    # zero gap of exactly the BSS size first, so the new table starts after
    # BSS; then consume the gap by setting memsz == filesz.
    bss_gap = last["memsz"] - last["filesz"]
    if bss_gap > 0:
        data.extend(b"\0" * bss_gap)

    pad = (-len(data)) % 4
    if pad:
        data.extend(b"\0" * pad)
    new_off = len(data)
    data.extend(blob)

    new_va = last["vaddr"] + (new_off - last["offset"])
    new_filesz = new_off + len(blob) - last["offset"]
    new_memsz = new_filesz

    struct.pack_into("<II", data, last["phoff"] + 16, new_filesz, new_memsz)

    # Replace DT_GNU_HASH with DT_HASH pointing at the new table.
    gnu_off = info["tag_offsets"][DT_GNU_HASH]
    struct.pack_into("<II", data, gnu_off, DT_HASH, new_va)

    return f"patched: syms={nchain} buckets={nbucket} va={new_va:#x} off={new_off:#x} size={len(blob)}"


def verify(data: bytearray) -> str:
    info = parse_elf(data)
    tags = info["tags"]
    if DT_HASH not in tags:
        raise AssertionError("DT_HASH missing after patch")
    # vaddr -> file offset for the new table
    hash_addr = tags[DT_HASH]
    file_off = None
    for load in info["loads"]:
        if load["vaddr"] <= hash_addr < load["vaddr"] + load["filesz"]:
            file_off = load["offset"] + (hash_addr - load["vaddr"])
            break
    if file_off is None:
        raise AssertionError("DT_HASH table is not inside any PT_LOAD")
    nbucket, nchain = struct.unpack_from("<II", data, file_off)
    expected = 8 + 4 * nbucket + 4 * nchain
    if file_off + expected > len(data):
        raise AssertionError("DT_HASH table truncated")
    return f"verified: buckets={nbucket} chains={nchain} at {file_off:#x}"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("input")
    ap.add_argument("-o", "--output", required=True)
    args = ap.parse_args()

    with open(args.input, "rb") as f:
        data = bytearray(f.read())

    try:
        result = patch(data)
        check = verify(data)
    except Exception as exc:
        print(f"FAIL {args.input}: {exc}", file=sys.stderr)
        return 1

    with open(args.output, "wb") as f:
        f.write(data)

    print(f"OK {args.input}: {result}; {check}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
