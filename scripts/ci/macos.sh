# scripts/ci/macos.sh v1.9.15 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-18T15:23:41+08:00
# updated: 2026-12-18T15:29:44+08:00
# desc: 先向 lipo 传入可执行文件再核对架构，避免把路径识别为架构名。

set -euo pipefail
version=$(sed -n 's/^app.version=//p' version.properties)
id=$(sed -n 's/^app.applicationId=//p' version.properties)
mkdir -p build/release
cd build/mac-input
shasum -a 256 -c *.sha256
for arch in arm64 x64; do
  name="PPlayer-$version-macOS-$arch"
  ditto -x -k "$name.zip" "$arch"
  app="$arch/PPlayer.app"
  cpu=$arch
  if [[ $cpu == x64 ]]; then cpu=x86_64; fi
  lipo "$app/Contents/MacOS/PPlayer" -verify_arch "$cpu"
  test "$(plutil -extract CFBundleShortVersionString raw "$app/Contents/Info.plist")" = "$version"
  grep -Fq "$GITHUB_SHA" "$app/Contents/Resources/app/config.js"
  codesign --force --deep --sign - "$app"
  codesign --verify --deep --strict "$app"
  pkg="../release/$name.pkg"
  pkgbuild --root "$arch" --install-location /Applications --version "$version" --identifier "$id" "$pkg"
  pkgutil --expand-full "$pkg" "check-$arch"
  codesign --verify --deep --strict "check-$arch/Payload/PPlayer.app"
done
