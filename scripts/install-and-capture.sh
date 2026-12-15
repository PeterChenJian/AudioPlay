#!/usr/bin/env bash
# scripts/install-and-capture.sh v1.5.1 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-13T15:00+08:00
# updated: 2026-12-15T10:06:17+08:00
# desc: 从版本目录安装调试包，并在对应目录留存设备截图。
# 安装最新 APK 到已运行的模拟器/真机，启动并抓一张截图。
# 用法: ./scripts/install-and-capture.sh [apk 路径]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_NAME="$(sed -n 's/^app\.name=//p' "$ROOT/version.properties")"
APP_VERSION="$(sed -n 's/^app\.version=//p' "$ROOT/version.properties")"
APK="${1:-$ROOT/app/build-manual/$APP_VERSION/$APP_NAME-debug-$APP_VERSION.apk}"
ADB="${ANDROID_HOME:-$HOME/android-sdk}/platform-tools/adb"
PKG="$(sed -n 's/^app\.applicationId=//p' "$ROOT/version.properties")"
OUT="${APK%.apk}-device-preview.png"

[[ -x "$ADB" ]] || { echo "找不到 adb: $ADB"; exit 1; }
[[ -f "$APK" ]] || { echo "找不到 APK: $APK"; exit 1; }

echo "==> 设备列表"
"$ADB" devices
dev="$("$ADB" devices | awk 'NR>1 && $2=="device"{print $1; exit}')"
[[ -n "$dev" ]] || { echo "没有已连接的设备（模拟器先起来）"; exit 1; }

echo "==> 安装 $(basename "$APK") ($(stat -c%s "$APK") 字节)"
"$ADB" -s "$dev" install -r -g "$APK"

# 证明装的是刚构建的包：比对设备上的 apk 与本地大小
remote_size="$("$ADB" -s "$dev" shell stat -c%s "$("$ADB" -s "$dev" shell dumpsys package "$PKG" | awk '/codePath=/{for(i=1;i<=NF;i++) if($i ~ /^codePath=/){sub("codePath=","",$i); print $i; exit}}' | tr -d '\r')" 2>/dev/null || echo unknown)"
echo "==> 设备上 codePath 大小: $remote_size（本地 $(stat -c%s "$APK")）"

echo "==> 启动"
"$ADB" -s "$dev" shell am force-stop "$PKG"
"$ADB" -s "$dev" shell am start -n "$PKG/.MainActivity"
sleep 3

echo "==> 播放中截图（先点一下播放，让唱臂落盘）"
"$ADB" -s "$dev" shell input keyevent KEYCODE_MEDIA_PLAY 2>/dev/null || true
sleep 2
"$ADB" -s "$dev" exec-out screencap -p > "$OUT"
echo "截图: $OUT ($(stat -c%s "$OUT") 字节)"
