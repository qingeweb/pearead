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

# 部分 JDRead 固化的 KingRoot 会 hook system_server 拦截 pm install（只输出 pkg: 而无 Success）。
# 此时改用系统安装器界面安装，KingRoot 对 packageinstaller 不拦截。
install_via_ui() {
  MSYS_NO_PATHCONV=1 timeout 30 adb -s "$DEV" shell \
    "am start -a android.intent.action.VIEW -d file:///data/local/tmp/pearead-lite.apk -t application/vnd.android.package-archive" >/dev/null
}

# 同版本号覆盖时 versionCode 不变，不能用版本号判定安装成功。
# 改为逐字节比对设备已安装 APK 与本次推送包，确保 KingRoot 拦截后不会误报成功。
apk_matches() {
  # Android 4.4 的 adb shell 不回传远端命令退出码，必须看 cmp 的输出：
  # 相同文件无输出；不同文件输出 "xxx differ byte N"。
  # 覆盖安装会在 /data/app/com.pearead.lite-1.apk 与 -2.apk 间交替，路径用 pm path 动态取。
  local installed out
  installed="$(MSYS_NO_PATHCONV=1 timeout 15 adb -s "$DEV" shell \
    "pm path com.pearead.lite" 2>/dev/null | tr -d '\r' | sed 's/^package://' | head -1)"
  [ -n "$installed" ] || return 1
  out="$(MSYS_NO_PATHCONV=1 timeout 20 adb -s "$DEV" shell \
    "cmp '$installed' /data/local/tmp/pearead-lite.apk 2>&1" 2>/dev/null || true)"
  [ -z "$(echo "$out" | tr -d '\r')" ]
}

if apk_matches; then
  echo "[install-lite] 设备已是最新包，跳过安装"
else
  OUT="$(install_once || true)"
  if ! echo "$OUT" | grep -qi "Success" && ! apk_matches; then
    echo "[install-lite] pm install 被拦截，改用系统安装器"
    MSYS_NO_PATHCONV=1 adb -s "$DEV" shell am force-stop com.kingroot.kinguser >/dev/null 2>&1 || true
    install_via_ui
    # 等待系统安装器完成 API19 覆盖安装
    for _ in 1 2 3 4 5 6 7 8 9 10; do
      if apk_matches; then break; fi
      sleep 1
    done
  fi
fi
if ! apk_matches; then
  echo "[install-lite] 自动安装失败，请检查设备弹窗或手动安装" >&2
  exit 1
fi

MSYS_NO_PATHCONV=1 adb -s "$DEV" shell dumpsys package com.pearead.lite | grep -E "versionName|versionCode" || true
echo "[install-lite] 安装完成（APK 内容已核对一致）"
