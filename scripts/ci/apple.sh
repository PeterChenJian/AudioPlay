# scripts/ci/apple.sh v1.9.13 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-18T15:23:41+08:00
# updated: 2026-12-18T15:23:41+08:00
# desc: 编译并验收模拟器和设备应用，分别归档且明确设备包未签名。

set -euo pipefail
version=$(sed -n 's/^app.version=//p' version.properties)
out="$PWD/build/ios"
mkdir -p "$out"
cd build/ports-work/Apple
xcodebuild -version
test "$(xcrun --sdk iphoneos --show-sdk-version | cut -d. -f1)" -ge 26
./build-unsigned.sh
for sdk in iphonesimulator iphoneos; do
  dir="build/$sdk/Build/Products/Release-$sdk"
  app="$dir/PPlayer.app"
  test "$(plutil -extract CFBundleShortVersionString raw "$app/Info.plist")" = "$version"
  grep -Fq "$GITHUB_SHA" "$app/web/config.js"
  if [[ "$sdk" = iphoneos ]]; then
    lipo -verify_arch arm64 "$app/PPlayer"
    test ! -f "$app/embedded.mobileprovision"
  fi
  ditto -c -k --keepParent "$app" "$out/PPlayer-$version-$sdk-unsigned.zip"
done
cp build-info.json "$out/"
xcodebuild -version > "$out/xcode-version.txt"
cd "$out"
shasum -a 256 *.zip > SHA256SUMS.txt
