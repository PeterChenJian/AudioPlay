#!/usr/bin/env bash
# scripts/verify-apk.sh v1.9.10 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-13T15:00+08:00
# updated: 2026-12-17T09:29:57+08:00
# desc: 重算当前源码指纹并核对 APK、构建清单和逐文件记录。
# 产物验收：签名 / 清单 / dex 完整性 / 资源引用闭合。全部只读，不改动任何文件。
set -uo pipefail

SDK="${ANDROID_HOME:-$HOME/android-sdk}"
BT="$SDK/build-tools/34.0.0"
# dexdump 是 shell 包装脚本，内部调用 java；PATH 里必须有 JDK，
# 否则它静默失败、类检查全部误报 FAIL。
export PATH="${JAVA_HOME:-$HOME/tools/jdk-17}/bin:$BT:$PATH"
REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
META="$REPO_ROOT/version.properties"
APP_NAME="$(sed -n 's/^app\.name=//p' "$META")"
APP_ID="$(sed -n 's/^app\.applicationId=//p' "$META")"
APP_VERSION="$(sed -n 's/^app\.version=//p' "$META")"
REPO_DEFAULT="$REPO_ROOT/app/build-manual/$APP_VERSION"
# 不传参数时取该目录下最新的 APK（文件名含版本号，会随版本变化，不能写死）。
APK="${1:-$(ls -t "$REPO_DEFAULT/$APP_NAME"-*.apk 2>/dev/null | head -1)}"

pass=0; fail=0
ok()   { printf '  \033[32mPASS\033[0m %s\n' "$*"; pass=$((pass+1)); }
bad()  { printf '  \033[31mFAIL\033[0m %s\n' "$*"; fail=$((fail+1)); }

echo "== APK: $APK"
[ -f "$APK" ] || { echo "文件不存在"; exit 1; }

echo "== 签名"
if "$BT/apksigner" verify "$APK" >/dev/null 2>&1; then ok "v1/v2/v3 签名校验通过"; else bad "签名校验失败"; fi

echo "== 清单"
BADGING="$("$BT/aapt2" dump badging "$APK" 2>/dev/null)"
echo "$BADGING" | grep -Fq "package: name='$APP_ID'" && ok "包名正确" || bad "包名异常"
echo "$BADGING" | grep -Fq "launchable-activity: name='$APP_ID.MainActivity'" \
  && ok "启动 Activity 已声明" || bad "缺少 launcher Activity"
echo "$BADGING" | grep -Fq "application-label:'$APP_NAME'" && ok "应用名正确" || bad "应用名异常"

if "$BT/aapt2" dump xmltree "$APK" --file AndroidManifest.xml | grep -F 'android.appwidget.action.APPWIDGET_UPDATE' >/dev/null; then
  ok "声明桌面播放组件"
else
  bad "缺少桌面组件更新声明"
fi
echo "== 内容"
for f in classes.dex resources.arsc AndroidManifest.xml res/raw/track_one.wav; do
  unzip -l "$APK" 2>/dev/null | grep -q " $f\$" && ok "含 $f" || bad "缺 $f"
done

echo "== dex"
rm -rf /tmp/verify-dex && mkdir -p /tmp/verify-dex
unzip -o -q "$APK" classes.dex -d /tmp/verify-dex || { bad "classes.dex 解包失败"; }
# dexdump 只跑一次并落盘：多次 `dexdump | grep -q` 会让 grep 提前关闭管道，
# dexdump 收到 SIGPIPE 后输出不确定，导致类检查偶发误报 FAIL。
DEXDUMP_OUT=/tmp/verify-dex/dexdump.txt
"$BT/dexdump" /tmp/verify-dex/classes.dex > "$DEXDUMP_OUT" 2>/dev/null

DEX_CLASSES=$(grep -c "Class descriptor" "$DEXDUMP_OUT")
[ "${DEX_CLASSES:-0}" -gt 500 ] && ok "dex 类数 $DEX_CLASSES（含 kotlin-stdlib）" || bad "dex 类数异常: $DEX_CLASSES"
if grep -qE "Landroidx/|Lcom/google/android/material" "$DEXDUMP_OUT"; then
  bad "dex 内仍有 AndroidX 引用（离线链路应零依赖）"
else
  ok "零 AndroidX 引用"
fi
for c in MainActivity VinylView PPlayer RepeatMode Library Queue AudioIndex TrackAdapter PlaybackService PlaybackWidget databinding/ActivityMainBinding; do
  grep -Fq "L${APP_ID//./\/}/$c;" "$DEXDUMP_OUT" && ok "含 $c" || bad "缺 $c"
done

if [[ "$BADGING" == *android.permission.INTERNET* ]]; then bad "包含联网权限"; else ok "无联网权限"; fi
if grep -E 'Class descriptor.*(OnlinePanel|StoryAccess|ChapterCache|ListeningCache|Ting55);' "$DEXDUMP_OUT" >/dev/null; then
  bad "仍包含在线模块"
else
  ok "不含在线模块"
fi
echo "== 资源引用闭合"
python3 - "$APK" <<'PY'
import glob, re, subprocess, sys
import os
sdk = os.environ.get("ANDROID_HOME", os.path.expanduser("~/android-sdk"))
aapt2 = os.path.join(sdk, "build-tools", "34.0.0", "aapt2")
out = subprocess.run([aapt2, "dump", "resources", sys.argv[1]], capture_output=True, text=True).stdout
defined = set(re.findall(r"resource\s+0x[0-9a-f]+\s+([\w.-]+/[\w.]+)", out))
src = "".join(open(f, encoding="utf-8").read() for f in glob.glob("app/src/main/java/**/*.kt", recursive=True))
refs = {f"{t}/{n}" for t, n in re.findall(r"(?<!android\.)\bR\.(raw|string|drawable|layout|mipmap|color|style|plurals)\.(\w+)", src)}
missing = sorted(r for r in refs if r not in defined)
print(f"  {'\033[32mPASS\033[0m' if not missing else '\033[31mFAIL\033[0m'} 源码引用 {len(refs)} 项资源，未定义: {missing or '无'}")
sys.exit(1 if missing else 0)
PY
[ $? -eq 0 ] && pass=$((pass+1)) || fail=$((fail+1))

echo "== 版本元数据三处一致（全局共识 2.4）"
BUILDINFO="${APK%.apk}-BUILD_INFO.txt"
if [ ! -f "$META" ]; then
  bad "缺少版本源 version.properties"
elif [ ! -f "$BUILDINFO" ]; then
  bad "构件旁缺少 BUILD_INFO.txt（构建未落清单）"
else
  grep -Fxq "applicationId=$APP_ID" "$BUILDINFO" && ok "构建清单与版本源包名一致" || bad "构建清单包名缺失或错误"
  grep -Fxq "name=$APP_NAME" "$BUILDINFO" && ok "构建清单与版本源名称一致" || bad "构建清单应用名称错误"
  src_ver="$(sed -n 's|^app.version=||p' "$META" | head -1)"
  list_ver="$(sed -n 's|^version=||p' "$BUILDINFO" | head -1)"
  apk_ver="$("$BT/aapt2" dump badging "$APK" 2>/dev/null | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)"
  [ "$src_ver" = "$list_ver" ] && ok "version.properties($src_ver) == BUILD_INFO.txt($list_ver)" \
    || bad "版本源 $src_ver 与清单 $list_ver 不一致"
  [ "$src_ver" = "$apk_ver" ] && ok "APK versionName == $apk_ver" || bad "APK versionName=$apk_ver != $src_ver"
  fname="$(basename "$APK")"
  case "$fname" in
    *"$src_ver"*) ok "文件名含版本号（$fname）" ;;
    *) bad "文件名未带版本号: $fname" ;;
  esac
  list_type="$(sed -n 's|^buildType=||p' "$BUILDINFO" | head -1)"
  case "$fname" in
    *-debug-*)   [ "$list_type" = debug ] && ok "签名类型与文件名一致（debug）" || bad "文件名 debug 但清单 buildType=$list_type" ;;
    *-release-*) [ "$list_type" = release ] && ok "签名类型与文件名一致（release）" || bad "文件名 release 但清单 buildType=$list_type" ;;
    *) bad "文件名未标注 debug/release: $fname" ;;
  esac
  grep -q "^certSha256=." "$BUILDINFO" && ok "BUILD_INFO 含签名指纹" || bad "BUILD_INFO 缺签名指纹"
  expected="$(node "$REPO_ROOT/tools/fingerprint.mjs" --digest)"
  work_id="$(sed -n 's/^app\.workId=//p' "$META")"
  if [[ "$expected" =~ ^[a-f0-9]{64}$ && -n "$work_id" ]] &&
     grep -aFq "$expected" /tmp/verify-dex/classes.dex &&
     grep -aFq "$work_id" /tmp/verify-dex/classes.dex &&
     grep -Fxq "sourceSha256=$expected" "$BUILDINFO" &&
     grep -Fxq "workId=$work_id" "$BUILDINFO" &&
     node "$REPO_ROOT/tools/fingerprint.mjs" | cmp - "$(dirname "$APK")/source-fingerprint.json" &&
     node -e 'const [p, digest, id] = process.argv.slice(1)
       const m = JSON.parse(require("node:fs").readFileSync(p))
       if (m.sourceSha256 !== digest || m.workId !== id) process.exit(1)' \
       "${APK%.apk}-build-info.json" "$expected" "$work_id"; then
    ok "作品编号与源码指纹一致"
  else
    bad "作品编号、源码指纹或构建记录不一致"
  fi
  for k in author copyright built sha256; do
    grep -q "^$k=." "$BUILDINFO" && ok "BUILD_INFO 含 $k" || bad "BUILD_INFO 缺 $k"
  done
fi

echo
echo "结果: PASS=$pass FAIL=$fail"
[ "$fail" -eq 0 ] || exit 1
