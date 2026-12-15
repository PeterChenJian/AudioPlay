#!/usr/bin/env bash
# scripts/setup-emulator.sh v1.8.0 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-13T15:00+08:00
# updated: 2026-12-15T16:10:04+08:00
# desc: 为 PPlayer 初始化测试设备，按版本源的应用标识启动安装包。
# 一键：JDK17 -> Gradle 8.7 -> Android SDK -> AVD -> 启模拟器 -> 构建并安装 APK。
# 幂等，可反复执行。工具链默认落在 $HOME/tools，不污染系统包。
set -uo pipefail

SDK_ROOT="${SDK_ROOT:-$HOME/android-sdk}"
TOOLS_ROOT="${TOOLS_ROOT:-$HOME/tools}"
AVD_NAME="${AVD_NAME:-pplayer_api34}"
API_LEVEL="${API_LEVEL:-34}"
DEVICE_PROFILE="${DEVICE_PROFILE:-pixel_6}"
GRADLE_VERSION="${GRADLE_VERSION:-8.7}"
PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"

log()  { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }
fail() { printf '\033[31mERROR: %s\033[0m\n' "$*" >&2; exit 1; }

fetch() { # fetch <url> <dest>
  local url="$1" dest="$2"
  if [ -s "$dest" ]; then echo "已存在，跳过下载: $(basename "$dest")"; return 0; fi
  curl -fL --retry 3 --connect-timeout 15 -o "$dest.part" "$url" || return 1
  mv "$dest.part" "$dest"
}

die_offline() {
  cat >&2 <<'MSG'
下载失败。当前多半在受限沙箱里（无法创建套接字）。请在普通终端里执行本脚本，
或先设置代理：export HTTPS_PROXY=http://127.0.0.1:10808
MSG
  exit 1
}

# ---------------------------------------------------------------- 0. KVM
if [ ! -e /dev/kvm ]; then
  echo "提示：/dev/kvm 不存在，模拟器将退回软件模拟（极慢）。修复方法见 docs/emulator.md。"
elif [ ! -w /dev/kvm ]; then
  echo "提示：/dev/kvm 存在但当前用户不可写 → sudo usermod -aG kvm \"$USER\" 后重新登录。"
fi

mkdir -p "$TOOLS_ROOT"

# --------------------------------------------------------------- 1. JDK 17
export JAVA_HOME="${JAVA_HOME:-}"
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  log "1/7 JDK 已就绪: $JAVA_HOME"
else
  found="$(find /usr/lib/jvm /opt "$TOOLS_ROOT/jdk-17" -maxdepth 3 -type f -name java 2>/dev/null | head -1)"
  if [ -n "$found" ]; then
    export JAVA_HOME="$(dirname "$(dirname "$found")")"
    log "1/7 找到 JDK: $JAVA_HOME"
  else
    log "1/7 下载 Temurin JDK 17 到 $TOOLS_ROOT"
    echo "（也可以自己装：sudo apt install -y openjdk-17-jdk）"
    fetch "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse" \
      "$TOOLS_ROOT/jdk17.tar.gz" || die_offline
    mkdir -p "$TOOLS_ROOT/jdk-17"
    tar -xzf "$TOOLS_ROOT/jdk17.tar.gz" -C "$TOOLS_ROOT/jdk-17" --strip-components=1 || fail "JDK 解压失败"
    export JAVA_HOME="$TOOLS_ROOT/jdk-17"
  fi
fi
export PATH="$JAVA_HOME/bin:$PATH"
java -version 2>&1 | head -1

# ------------------------------------------------------------- 2. Gradle
if command -v gradle >/dev/null 2>&1; then
  GRADLE_BIN="$(command -v gradle)"
  log "2/7 使用系统 gradle: $GRADLE_BIN"
else
  if [ ! -x "$TOOLS_ROOT/gradle-$GRADLE_VERSION/bin/gradle" ]; then
    log "2/7 下载 Gradle $GRADLE_VERSION 到 $TOOLS_ROOT"
    fetch "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" \
      "$TOOLS_ROOT/gradle.zip" || die_offline
    unzip -q "$TOOLS_ROOT/gradle.zip" -d "$TOOLS_ROOT" || fail "Gradle 解压失败"
  else
    log "2/7 Gradle 已存在: $TOOLS_ROOT/gradle-$GRADLE_VERSION"
  fi
  GRADLE_BIN="$TOOLS_ROOT/gradle-$GRADLE_VERSION/bin/gradle"
fi

# ------------------------------------------------------- 3. SDK tools
log "3/7 Android SDK command-line tools"
if [ ! -x "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]; then
  TMP="$(mktemp -d)"
  fetch "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" \
    "$TMP/clt.zip" || die_offline
  unzip -q "$TMP/clt.zip" -d "$TMP/unpacked" || fail "cmdline-tools 解压失败"
  mkdir -p "$SDK_ROOT/cmdline-tools/latest"
  cp -a "$TMP/unpacked/cmdline-tools/." "$SDK_ROOT/cmdline-tools/latest/"
  rm -rf "$TMP"
fi
export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
export PATH="$SDK_ROOT/cmdline-tools/latest/bin:$SDK_ROOT/platform-tools:$SDK_ROOT/emulator:$PATH"

log "4/7 接受许可证并安装 platform / build-tools / emulator / system image"
yes | sdkmanager --licenses >/dev/null 2>&1 || true
sdkmanager "platform-tools" "platforms;android-${API_LEVEL}" "build-tools;${API_LEVEL}.0.0" \
  "emulator" "system-images;android-${API_LEVEL};google_apis;x86_64" || fail "sdkmanager 安装失败"

log "5/7 创建 AVD（若不存在）"
if [ ! -d "$HOME/.android/avd/${AVD_NAME}.avd" ]; then
  printf 'no\n' | avdmanager create avd -n "$AVD_NAME" \
    -k "system-images;android-${API_LEVEL};google_apis;x86_64" -d "$DEVICE_PROFILE" || fail "AVD 创建失败"
fi

log "6/7 构建 APK"
cd "$PROJECT_DIR" || fail "无法进入项目目录"

# app/build.gradle.kts 带 ui dimension（framework / material），任务名与产物路径都含风味。
# 默认装 Material3 观感；设 FLAVOR=framework 可出零依赖版本。
FLAVOR="${FLAVOR:-material}"
"$GRADLE_BIN" "assemble${FLAVOR^}Debug" || fail "Gradle 构建失败（看上方报错）"

# 产物路径按风味命名：apk/<flavor>Debug/app-<flavor>-debug.apk
APK="$(find app/build/outputs/apk -name '*-debug.apk' 2>/dev/null \
       | grep -i "/${FLAVOR}" | head -1)"
if [ -z "$APK" ]; then
  # 兜底：任何 debug apk（例如未启用 flavor 的旧结构）
  APK="$(find app/build/outputs/apk -name '*-debug.apk' 2>/dev/null | head -1)"
fi
[ -n "$APK" ] && [ -f "$APK" ] || fail "构建产物缺失（flavor=$FLAVOR，查 app/build/outputs/apk）"
echo "APK: $APK"

log "7/7 启动模拟器 -> 安装 -> 拉起 App"
if ! adb devices 2>/dev/null | grep -q 'emulator-.*device$'; then
  nohup emulator -avd "$AVD_NAME" -no-snapshot-save >/tmp/emulator.log 2>&1 &
fi
adb wait-for-device
for _ in $(seq 1 120); do
  [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
  sleep 2
done
echo "设备: $(adb devices | sed -n '2p')"
adb install -r "$APK" || fail "安装失败"
APP_ID="$(sed -n 's/^app\.applicationId=//p' "$PROJECT_DIR/version.properties")"
adb shell monkey -p "$APP_ID" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
echo
echo "完成。模拟器窗口应显示「声音播放器」。截图核对："
echo "  adb exec-out screencap -p > /tmp/pplayer.png"
