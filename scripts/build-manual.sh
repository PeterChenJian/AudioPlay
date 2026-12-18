#!/usr/bin/env bash
# scripts/build-manual.sh v1.9.13 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-13T15:00+08:00
# updated: 2026-12-18T15:21:58+08:00
# desc: 为无密钥运行器提供未签名构建，生产签名仍由本机验证。
# 不依赖 Gradle daemon 的离线构建路径：aapt2 + kotlinc(embeddable) + d8 + apksigner。
# 用途：受限环境（禁止本地套接字，Gradle daemon 起不来）时仍能产出可安装 APK。
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
# 工具链按全局共识第 1 节交给 mise；mise 不可用时退回显式环境变量，最后才是本机兜底路径。
if [ -z "${JAVA_HOME:-}" ] && command -v mise >/dev/null 2>&1; then
  _mise_java="$(mise which java 2>/dev/null || true)"
  [ -n "$_mise_java" ] && JAVA_HOME="$(dirname "$(dirname "$_mise_java")")"
fi
JDK="${JAVA_HOME:-$HOME/tools/jdk-17}"
GRADLE_CACHE="$HOME/.gradle/caches/modules-2/files-2.1"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
BUILD_ROOT="$PROJECT_DIR/app/build-manual"
WORK="$BUILD_ROOT/work"

export JAVA_HOME="$JDK"
export PATH="$JDK/bin:$PATH"

info() { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }

# ---- 版本元数据：唯一来源 version.properties（全局共识 2.1）----
META_FILE="$PROJECT_DIR/version.properties"
[ -f "$META_FILE" ] || { echo "缺少版本源: $META_FILE"; exit 1; }
meta_get() { sed -n "s|^$1=||p" "$META_FILE" | head -1; }
APP_NAME="$(meta_get app.name)"
APP_ID="$(meta_get app.applicationId)"
[[ "$APP_ID" =~ ^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$ ]] || { echo "无效的 app.applicationId"; exit 1; }
PACKAGE_PATH="${APP_ID//./\/}"
APP_VERSION="$(meta_get app.version)"
APP_VERSION_CODE="$(meta_get app.versionCode)"
APP_AUTHOR="$(meta_get app.author)"
APP_COPYRIGHT="$(meta_get app.copyright)"
APP_DESCRIPTION="$(meta_get app.description)"
APP_UPDATED="$(meta_get app.updated)"
[ -n "$APP_VERSION" ] || { echo "version.properties 缺少 app.version"; exit 1; }
OUT="$BUILD_ROOT/$APP_VERSION"
BUILD_TYPE="${BUILD_TYPE:-debug}"
BUILD_TIME="$(date +%Y-%m-%dT%H:%M:%S%:z)"
info "0/7 版本 $APP_NAME v$APP_VERSION (code $APP_VERSION_CODE) · $BUILD_TIME"

[ -x "$BT/aapt2" ] || { echo "缺少 aapt2: $BT"; exit 1; }
[ -f "$PLATFORM" ] || { echo "缺少 android.jar: $PLATFORM"; exit 1; }

rm -rf "$WORK"
mkdir -p "$OUT" "$WORK"/{compiled,aars,classes,dex}

WORK_ID="$(meta_get app.workId)"
node "$PROJECT_DIR/tools/fingerprint.mjs" > "$OUT/source-fingerprint.json"
SOURCE_SHA256="$(node -p 'require(process.argv[1]).sourceSha256' "$OUT/source-fingerprint.json")"
[[ "$SOURCE_SHA256" =~ ^[a-f0-9]{64}$ ]] || exit 1

info "1/7 收集依赖（零 AndroidX 模式：仅 android.jar）"
# 本项目刻意不依赖 AndroidX/Material：SDK build-tools 34 内嵌 R8 在 dex appcompat 1.7.0
# 时会抛 NPE。离线链路只依赖 android.jar + kotlin-stdlib（后者可正常 dex）。
dep_jars=()
KOTLIN_STDLIB="$(find "$GRADLE_CACHE" -name 'kotlin-stdlib-1.9.24.jar' | head -1)"
ANNOT_JVM="$(find "$GRADLE_CACHE" -name 'annotations-13.0.jar' | head -1)"
[ -n "$KOTLIN_STDLIB" ] || { echo "缺少 kotlin-stdlib"; exit 1; }
dep_jars+=("$KOTLIN_STDLIB")
[ -n "$ANNOT_JVM" ] && dep_jars+=("$ANNOT_JVM")
echo "依赖 jar: ${#dep_jars[@]} 个（kotlin-stdlib + jetbrains annotations）"

info "2/7 aapt2 compile 资源（main + framework 风味主题）"
"$BT/aapt2" compile --dir "$PROJECT_DIR/app/src/main/res" -o "$WORK/compiled/res.zip"
"$BT/aapt2" compile --dir "$PROJECT_DIR/app/src/framework/res" -o "$WORK/compiled/flavor-res.zip"

info "3/7 准备 manifest（注入 package，等价 AGP 的 namespace）"
sed "s|<manifest |<manifest package=\"$APP_ID\" |" \
  "$PROJECT_DIR/app/src/main/AndroidManifest.xml" > "$WORK/AndroidManifest.xml"
grep -Fq "package=\"$APP_ID\"" "$WORK/AndroidManifest.xml" || { echo "manifest package 注入失败"; exit 1; }

# debuggable 标志：release 包必须关掉，否则系统按可调试点亮状态栏钥匙、且允许被调试附加。
if [ "$BUILD_TYPE" != "debug" ]; then
  sed -i 's|<application|<application android:debuggable="false"|' "$WORK/AndroidManifest.xml"
fi

info "3b/7 aapt2 link -> 基础 APK + R.java"
mkdir -p "$WORK/gen"
"$BT/aapt2" link \
  -o "$WORK/base.apk" \
  --manifest "$WORK/AndroidManifest.xml" \
  -I "$PLATFORM" \
  --auto-add-overlay \
  --java "$WORK/gen" \
  --min-sdk-version 21 --target-sdk-version 34 \
  --version-code "$APP_VERSION_CODE" --version-name "$APP_VERSION" \
  "$WORK/compiled/res.zip" \
  "$WORK/compiled/flavor-res.zip"

info "3c/7 生成 BuildConfig（运行时可查的版本元数据）"
mkdir -p "$WORK/gen/$PACKAGE_PATH"
cat > "$WORK/gen/$PACKAGE_PATH/BuildConfig.java" <<JAVAF
package $APP_ID;

/** 构建期注入的版本元数据来源见仓库根 version.properties。 */
public final class BuildConfig {
    public static final String APPLICATION_ID = "$APP_ID";
    public static final String VERSION_NAME = "$APP_VERSION";
    public static final int VERSION_CODE = $APP_VERSION_CODE;
    public static final String WORK_ID = "$WORK_ID";
    public static final String SOURCE_SHA256 = "$SOURCE_SHA256";
    public static final String APP_AUTHOR = "$APP_AUTHOR";
    public static final String APP_COPYRIGHT = "$APP_COPYRIGHT";
    public static final String APP_DESCRIPTION = "$APP_DESCRIPTION";
    public static final String APP_UPDATED = "$APP_UPDATED";

    private BuildConfig() { }
}
JAVAF

info "4/7 生成 ViewBinding，再 javac(R/Binding) -> kotlinc(源码)"
KOTLIN_JAR="$(find "$GRADLE_CACHE" -name 'kotlin-compiler-embeddable-1.9.24.jar' | head -1)"
[ -n "$KOTLIN_JAR" ] || { echo "缺少 kotlin-compiler-embeddable"; exit 1; }

python3 "$PROJECT_DIR/tools/gen_viewbinding.py" \
  --res "$PROJECT_DIR/app/src/main/res" --out "$WORK/gen" --namespace "$APP_ID"

RJAVA="$WORK/gen/$PACKAGE_PATH/R.java"
[ -f "$RJAVA" ] || { echo "R.java 未生成，检查 aapt2 link"; exit 1; }

# 编译顺序存在环：Binding(Java) 引用 VinylView(Kotlin)，源码又引用 Binding。
# 拆成三步解开：R -> VinylView -> 其余 Binding，最后一次性编 Kotlin 源码。
javac -nowarn --release 17 \
  -classpath "$PLATFORM" -d "$WORK/classes" "$RJAVA" "$WORK/gen/$PACKAGE_PATH/BuildConfig.java"

kotlin_cp="$KOTLIN_JAR"
for pat in kotlin-stdlib-1.9.24.jar kotlin-reflect-1.9.24.jar kotlin-script-runtime-1.9.24.jar \
           kotlin-daemon-embeddable-1.9.24.jar trove4j-*.jar annotations-13.0.jar; do
  f="$(find "$GRADLE_CACHE" -name "$pat" 2>/dev/null | head -1)"
  [ -n "$f" ] && kotlin_cp="$kotlin_cp:$f"
done

DEP_CP="$PLATFORM:$WORK/classes:$(IFS=:; echo "${dep_jars[*]}")"

# VinylView 只依赖 android.* 与 R，不依赖 Binding，可以最先编
java -Xmx1g -cp "$kotlin_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -nowarn -jdk-home "$JDK" -classpath "$DEP_CP" \
  -d "$WORK/classes" "$PROJECT_DIR/app/src/main/java/$PACKAGE_PATH/VinylView.kt"

javac -nowarn --release 17 -classpath "$DEP_CP" -d "$WORK/classes" \
  "$WORK/gen/$PACKAGE_PATH/databinding/ActivityMainBinding.java"

# 编译器自身需要 stdlib / reflect / script-runtime 在 -cp 上
kotlin_cp="$KOTLIN_JAR"
for pat in kotlin-stdlib-1.9.24.jar kotlin-reflect-1.9.24.jar kotlin-script-runtime-1.9.24.jar \
           kotlin-daemon-embeddable-1.9.24.jar trove4j-*.jar annotations-13.0.jar; do
  f="$(find "$GRADLE_CACHE" -name "$pat" 2>/dev/null | head -1)"
  [ -n "$f" ] && kotlin_cp="$kotlin_cp:$f"
done

java -Xmx1g -cp "$kotlin_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -nowarn -jdk-home "$JDK" \
  -classpath "$PLATFORM:$WORK/classes:$(IFS=:; echo "${dep_jars[*]}")" \
  -d "$WORK/classes" "$PROJECT_DIR/app/src/main/java"

info "6/7 d8 -> classes.dex"
( cd "$WORK/classes" && jar cf "$WORK/app.jar" . )
"$BT/d8" --release --min-api 21 --lib "$PLATFORM" \
  --output "$WORK/dex" "$WORK/app.jar" "${dep_jars[@]}"
ls -lh "$WORK/dex/classes.dex"

# ---- 构建类型与产物命名：文件名携带版本号（<name>-<type>-<version>.apk）----
STAGED="$WORK/$APP_NAME-$BUILD_TYPE-$APP_VERSION.apk"
cp "$WORK/base.apk" "$STAGED"
( cd "$WORK/dex" && zip -qj "$STAGED" classes.dex )
case "$BUILD_TYPE" in
  debug)
    KS="$BUILD_ROOT/debug.keystore"
    KS_PASS="pass:android"; KEY_PASS="pass:android"; KS_ALIAS="androiddebugkey"
    [ -f "$KS" ] || keytool -genkeypair -v -keystore "$KS" -storepass android \
      -keypass android -alias androiddebugkey -dname "CN=Android Debug,O=Android,C=US" \
      -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
    ;;
  release)
    KS="${ANDROID_KEYSTORE_PATH:-}"
    KS_PASS="env:ANDROID_KEYSTORE_PASSWORD"
    KEY_PASS="env:ANDROID_KEY_PASSWORD"
    KS_ALIAS="${ANDROID_KEYSTORE_ALIAS:-pplayer}"
    if [ -n "$KS" ]; then
      [ -f "$KS" ] || { echo "keystore 不存在: $KS"; exit 1; }
      export ANDROID_KEY_PASSWORD="${ANDROID_KEY_PASSWORD:-${ANDROID_KEYSTORE_PASSWORD:?缺少生产签名口令}}"
    fi
    ;;
  unsigned) ;;
  *) echo "BUILD_TYPE 只支持 debug|release|unsigned，当前: $BUILD_TYPE"; exit 1 ;;
esac

APK="$OUT/${APP_NAME}-${BUILD_TYPE}-${APP_VERSION}.apk"
info "7/7 打包 APK 并签名（type=$BUILD_TYPE）"
if [ "$BUILD_TYPE" = unsigned ]; then
  CERT_SHA256=""
  "$BT/zipalign" -f 4 "$STAGED" "$STAGED.aligned"
  mv "$STAGED.aligned" "$STAGED"
else
  if [ "$BUILD_TYPE" = release ] && [ -z "$KS" ]; then
    python3 "$PROJECT_DIR/scripts/release-key.py" "$STAGED"
  else
    "$BT/apksigner" sign --ks "$KS" --ks-pass "$KS_PASS" --key-pass "$KEY_PASS" --ks-key-alias "$KS_ALIAS" \
      --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true "$STAGED"
  fi
  SIGNATURE="$("$BT/apksigner" verify --print-certs "$STAGED")"
  CERT_SHA256="$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' <<< "$SIGNATURE")"
  if [ "$BUILD_TYPE" = release ] && [ "$CERT_SHA256" != "$(cat "$PROJECT_DIR/docs/release-cert.sha256")" ]; then
    echo "生产包签名不匹配，未发布"
    exit 1
  fi
fi
mv "$STAGED" "$APK"
if [ -f "$STAGED.idsig" ]; then mv "$STAGED.idsig" "$APK.idsig"; fi

info "8/8 写构建清单（共识 2.4：构件旁留机器可读凭据）"
TOOLS="java=$("$JDK/bin/java" -version 2>&1 | head -1 | tr -d '"')"
# commit：优先取 HEAD 指向的分支 ref；packed-ref / 无 git 时留 unknown，不猜。
COMMIT="unknown"
if git -C "$PROJECT_DIR" rev-parse --verify HEAD >/dev/null 2>&1; then
  COMMIT="$(git -C "$PROJECT_DIR" rev-parse HEAD)"
elif [ -f "$PROJECT_DIR/.git/HEAD" ]; then
  head_line="$(head -1 "$PROJECT_DIR/.git/HEAD" | tr -d '\r')"
  case "$head_line" in
    ref:*) COMMIT="$(head -1 "$PROJECT_DIR/.git/${head_line#ref: }" 2>/dev/null | tr -d ' \n')" ;;
    *)     COMMIT="$(printf '%s' "$head_line" | tr -d ' \n')" ;;
  esac
  [ -n "$COMMIT" ] || COMMIT="unknown"
fi
BUILDINFO="$OUT/${APP_NAME}-${BUILD_TYPE}-${APP_VERSION}-BUILD_INFO.txt"
cat > "$BUILDINFO" <<INFO
name=$APP_NAME
applicationId=$APP_ID
buildType=$BUILD_TYPE
version=$APP_VERSION
versionCode=$APP_VERSION_CODE
workId=$WORK_ID
sourceSha256=$SOURCE_SHA256
author=$APP_AUTHOR
copyright=$APP_COPYRIGHT
description=$APP_DESCRIPTION
updated=$APP_UPDATED
built=$BUILD_TIME
commit=${COMMIT:-unknown}
apk=$APK
certSha256=$CERT_SHA256
sha256=$(sha256sum "$APK" | cut -d' ' -f1)
tools=$TOOLS
INFO
cat > "$OUT/${APP_NAME}-${BUILD_TYPE}-${APP_VERSION}-build-info.json" <<JSON
{
  "name": "$APP_NAME",
  "applicationId": "$APP_ID",
  "buildType": "$BUILD_TYPE",
  "version": "$APP_VERSION",
  "versionCode": $APP_VERSION_CODE,
  "workId": "$WORK_ID",
  "sourceSha256": "$SOURCE_SHA256",
  "author": "$APP_AUTHOR",
  "copyright": "$APP_COPYRIGHT",
  "description": "$APP_DESCRIPTION",
  "updated": "$APP_UPDATED",
  "built": "$BUILD_TIME",
  "commit": "${COMMIT:-unknown}",
  "certSha256": "$CERT_SHA256",
  "sha256": "$(sha256sum "$APK" | cut -d' ' -f1)",
  "tools": "$TOOLS"
}
JSON
cat "$BUILDINFO"

echo
echo "产物: $APK"
ls -lh "$APK"
