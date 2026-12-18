# scripts/ci/android.sh v1.9.13 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-18T15:21:58+08:00
# updated: 2026-12-18T15:21:58+08:00
# desc: 校验 Maven 依赖后生成未签名正式配置 APK，避免向云端提供生产密钥。

set -euo pipefail
cache="$HOME/.gradle/caches/modules-2/files-2.1/pplayer"
mkdir -p "$cache"
while read -r digest group module revision; do
  name="$module-$revision.jar"
  curl --retry 3 -fsSL "https://repo.maven.apache.org/maven2/$group/$module/$revision/$name" -o "$cache/$name"
  echo "$digest  $cache/$name" | sha256sum -c -
done <<'JARS'
ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478 org/jetbrains annotations 13.0
c5fd725bffab51846bf3c77db1383c60aaaebfe1b7fe2f00d23fe1b7df0a439d org/jetbrains/intellij/deps trove4j 1.0.20200330
177bc8b2a4076dcce7878ad0d8fd07163af3178e3fa90ee63d4f733bb47bfdc9 org/jetbrains/kotlin kotlin-daemon-embeddable 1.9.24
858b902696da9cf585ab9d98ffc1c2712269828354dfe9107e3711b084a36468 org/jetbrains/kotlin kotlin-stdlib 1.9.24
314c7d308fe750654365bac6144780613c9169cf3d9e1dafbab91cf80bdc357c org/jetbrains/kotlin kotlin-script-runtime 1.9.24
e71ff19e6b141ab85a9328fd010941531a302543026bd4244c95adc208d501f6 org/jetbrains/kotlin kotlin-compiler-embeddable 1.9.24
JARS
bt="$ANDROID_HOME/build-tools/34.0.0"
if [[ ! -f "$ANDROID_HOME/platforms/android-34/android.jar" || ! -x "$bt/aapt2" ]]; then
  "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" 'platforms;android-34' 'build-tools;34.0.0'
fi
BUILD_TYPE=unsigned ./scripts/build-manual.sh
version=$(sed -n 's/^app.version=//p' version.properties)
apk="app/build-manual/$version/PPlayer-unsigned-$version.apk"
"$bt/zipalign" -c 4 "$apk"
"$bt/aapt2" dump badging "$apk" > build-badging.txt
grep -F "versionName='$version'" build-badging.txt
! grep -E 'application-debuggable|android.permission.INTERNET' build-badging.txt || exit 1
unzip -tq "$apk"
