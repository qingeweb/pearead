#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""梨子阅读 · 修改后缓存优化脚本（作用域严格限定在 pearead 项目内）。

用法：
    python cleanup_cache.py              # 清理构建缓存 + 重复历史核心库
    python cleanup_cache.py --dry-run    # 只报告，不删除
    python cleanup_cache.py --keep 3     # 每个 ABI 的核心库保留最近 N 份（默认 1）
"""
import argparse
import os
import re
import shutil
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))

# 明确可重建的缓存目录（相对项目根目录）
CACHE_DIRS = [
    "build",
    ".dart_tool",
    "android/.gradle",
    "android/.cxx",
    "android/app/build",
    "android/app/.cxx",
    "native/plugin_host/target",
    "android44-lite/gen",
    "android44-lite/obj",
    "android44-lite/dex",
    "android44-lite/build",
]


def dir_size(path):
    total = 0
    for base, _, files in os.walk(path):
        for f in files:
            try:
                total += os.path.getsize(os.path.join(base, f))
            except OSError:
                pass
    return total


def fmt(n):
    return f"{n/1048576:.2f} MB"


def core_cleanup(core_dir, keep, dry):
    """prebuilt/core 中同 ABI 只保留最近 keep 份，避免每升一版复制一份 .so。"""
    if not os.path.isdir(core_dir):
        return 0, 0
    groups = {}
    for fn in os.listdir(core_dir):
        m = re.match(r"^fqapi_core-(.+)-(android-arm64|android-armv7)\.so$", fn)
        if m:
            groups.setdefault(m.group(2), []).append((os.path.getmtime(os.path.join(core_dir, fn)), fn))
    removed, size = 0, 0
    for abi, items in groups.items():
        items.sort(reverse=True)
        for _, fn in items[keep:]:
            p = os.path.join(core_dir, fn)
            s = os.path.getsize(p)
            if dry:
                print(f"  [删除] {os.path.relpath(p, ROOT)} ({fmt(s)})")
            else:
                os.remove(p)
            removed += 1
            size += s
    return removed, size


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--keep", type=int, default=1, help="每个 Android ABI 保留最近几份核心库")
    args = ap.parse_args()

    before = dir_size(ROOT)
    freed = 0
    count = 0
    print(f"项目目录: {ROOT}")
    print(f"清理前: {fmt(before)}")
    print("--- 构建缓存 ---")
    for rel in CACHE_DIRS:
        p = os.path.join(ROOT, rel)
        if not os.path.isdir(p):
            continue
        s = dir_size(p)
        if args.dry_run:
            print(f"  [删除] {rel}/ ({fmt(s)})")
        else:
            shutil.rmtree(p, ignore_errors=True)
            print(f"  [已清] {rel}/ ({fmt(s)})")
        freed += s
        count += 1

    print("--- 历史核心库 ---")
    n, s = core_cleanup(os.path.join(ROOT, "prebuilt", "core"), args.keep, args.dry_run)
    if n:
        print(f"  {'[删除]' if args.dry_run else '[已清]'} {n} 个旧 ABI 核心库 ({fmt(s)})，每 ABI 保留 {args.keep} 份")
    freed += s
    count += n

    backups = os.path.join(ROOT, "android44-lite", "backups")
    if os.path.isdir(backups):
        bn = sum(len(f) for _, _, f in os.walk(backups))
        print(f"--- 保留项：精简版改前备份 {bn} 个文件（不自动删除） ---")
    ctx = os.path.join(ROOT, "_context_backup")
    if os.path.isdir(ctx):
        print(f"--- 保留项：上下文与安装包 {fmt(dir_size(ctx))}（不自动删除） ---")

    print(f"{'预计释放' if args.dry_run else '已释放'}: {fmt(freed)}（{count} 项）")
    if not args.dry_run:
        print(f"清理后: {fmt(dir_size(ROOT))}")


if __name__ == "__main__":
    main()

