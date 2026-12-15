#!/usr/bin/env bash
# scripts/preflight.sh v1.0.0 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-13T15:00+08:00
# updated: 2026-12-14T13:26:40+08:00
# desc: 构建前体检：JDK/SDK/build-tools/平台包是否齐备；本轮改为可用 mise which java 定位 JDK。
# 只读体检：跑 setup-emulator.sh 之前先看一眼，缺什么一目了然。不装任何东西。
set -uo pipefail

ok()   { printf '  \033[32mOK\033[0m     %s\n' "$*"; }
warn() { printf '  \033[33mMISSING\033[0m %s\n' "$*"; }
info() { printf '  ----       %s\n' "$*"; }

echo "== 硬件虚拟化 =="
if [ -e /dev/kvm ]; then
  ok "/dev/kvm 存在（权限: $(stat -c '%A %U:%G' /dev/kvm)）"
  [ -r /dev/kvm ] && [ -w /dev/kvm ] && ok "当前用户可读写 /dev/kvm" \
    || warn "当前用户无法读写 /dev/kvm → sudo usermod -aG kvm \"$USER\" 后重新登录"
else
  if lsmod 2>/dev/null | grep -q '^kvm_intel ' || lsmod 2>/dev/null | grep -q '^kvm_amd '; then
    warn "kvm 内核模块已加载，但 /dev/kvm 设备节点缺失 → sudo mknod /dev/kvm c \"$(cat /sys/dev/char/*/uevent 2>/dev/null | sed -n 's/MAJOR=\([0-9]*\)/\1/p' | head -1)\" 0"
    info "更稳妥的做法见 docs/emulator.md「修复 /dev/kvm」一节"
  else
    warn "kvm 模块未加载 → sudo modprobe kvm_intel（Intel）或 kvm_amd（AMD）"
  fi
fi
grep -q -m1 vmx /proc/cpuinfo && info "CPU 支持 Intel VT-x (vmx)" || info "CPU 无 vmx 标志"

echo "== JDK 17+ =="
if command -v java >/dev/null 2>&1; then
  v="$(java -version 2>&1 | head -1)"
  ok "java 在 PATH: $v"
else
  found="$(find /usr/lib/jvm /opt ~/.jdks -maxdepth 3 -type f -name java 2>/dev/null | head -1)"
  if [ -n "$found" ]; then
    warn "未找到于 PATH，但磁盘上有: $found → export JAVA_HOME=$(dirname "$(dirname "$found")")"
  else
    warn "无 JDK → sudo apt install -y openjdk-17-jdk（注意是独立包名）"
  fi
fi

echo "== Gradle =="
command -v gradle >/dev/null 2>&1 && ok "gradle: $(gradle --version 2>/dev/null | awk '/^Gradle /{print $2}')" \
  || warn "无系统 gradle（脚本会自动下载 Gradle 8.7 到 ~/.jdks 同级目录，或用 Android Studio 自带 gradle）"

echo "== Android SDK =="
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
[ -d "$SDK" ] && ok "SDK 目录: $SDK" || warn "SDK 目录不存在: $SDK（脚本会自动安装）"
command -v adb >/dev/null 2>&1 && ok "adb 可用" || info "adb 未安装（脚本会装 platform-tools）"

echo "== 网络 =="
curl -fsS -o /dev/null --max-time 8 https://dl.google.com/android/repository/repository2-3.xml \
  && ok "可访问 dl.google.com" || warn "无法访问 dl.google.com（需在沙箱外执行，或配置代理）"

echo "== 磁盘 =="
df -h "$HOME" | awk 'NR==2{print "  ----       HOME 可用: "$4"（SDK+镜像约需 12G）"}'
