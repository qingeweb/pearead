#!/usr/bin/env bash
# 若已通过 ADB 连接 JDRead，自动安装最新 4.4 精简版 APK。
# 用法：bash scripts/install_lite_to_jdread.sh [apk路径]
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"

if [ -n "${1:-}" ]; then
  APK="$1"
else
  APK="$(ls -t "$ROOT"/android44-lite/build/梨子阅读-*-lite.apk 2>/dev/null | head -1)"
  if [ -z "$APK" ]; then
    APK="$(ls -t "$ROOT"/releases/梨子阅读-*-lite.apk 2>/dev/null | head -1)"
  fi
fi

if [ -z "$APK" ] || [ ! -f "$APK" ]; then
  echo "[install-lite] 未找到精简版 APK，跳过自动安装"
  exit 0
fi

if ! command -v adb >/dev/null 2>&1; then
  echo "[install-lite] 未找到 adb，跳过自动安装"
  exit 0
fi

DEV="$(adb devices -l 2>/dev/null | awk '$2 == "device" && ($0 ~ /product:JDRead/ || $0 ~ /model:JDRead/) {print $1; exit}')"
if [ -z "$DEV" ]; then
  echo "[install-lite] 未连接 JDRead，跳过自动安装"
  exit 0
fi

echo "[install-lite] 检测到 JDRead ($DEV)，安装 $(basename "$APK")"

# JDRead 上的 root 管理组件会拦截静默安装并弹确认框（超时自动拒绝）；
# 安装前先停止该组件，避免 pm install 被挂起或拒绝。
MSYS_NO_PATHCONV=1 adb -s "$DEV" shell am force-stop com.kingroot.kinguser >/dev/null 2>&1 || true

if command -v cygpath >/dev/null 2>&1; then
  LOCAL_APK="$(cygpath -w "$APK")"
else
  LOCAL_APK="$APK"
fi

MSYS_NO_PATHCONV=1 adb -s "$DEV" push "$LOCAL_APK" /data/local/tmp/pearead-lite.apk >/dev/null || {
  echo "[install-lite] 推送 APK 失败" >&2
  exit 1
}

install_once() {
  MSYS_NO_PATHCONV=1 timeout 90 adb -s "$DEV" shell pm install -r /data/local/tmp/pearead-lite.apk
}

if ! install_once; then
  echo "[install-lite] 首次安装被拦截，重试一次"
  MSYS_NO_PATHCONV=1 adb -s "$DEV" shell am force-stop com.kingroot.kinguser >/dev/null 2>&1 || true
  if ! install_once; then
    echo "[install-lite] 自动安装失败，请检查设备弹窗或手动安装" >&2
    exit 1
  fi
fi

MSYS_NO_PATHCONV=1 adb -s "$DEV" shell dumpsys package com.pearead.lite | grep -E "versionName|versionCode" || true
echo "[install-lite] 安装完成"
