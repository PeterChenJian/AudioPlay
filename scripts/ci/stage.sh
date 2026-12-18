# scripts/ci/stage.sh v1.9.13 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-18T15:25:42+08:00
# updated: 2026-12-18T15:25:42+08:00
# desc: 本机保管生产密钥，先验签并准备发布草稿，再由版本标签触发云端构建。

set -euo pipefail
repo=PeterChenJian/PPlayer
version=$(sed -n 's/^app.version=//p' version.properties)
tag="v$version"
commit=$(git rev-parse HEAD)
test -z "$(git status --porcelain)"
test "$(gh api "repos/$repo/commits/main" --jq .sha)" = "$commit"
test "$(git remote get-url github)" = "https://github.com/$repo.git"
test -s "$1"
BUILD_TYPE=release mise run build
base="app/build-manual/$version/PPlayer-release-$version"
mise exec -- ./scripts/verify-apk.sh "$base.apk"
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
cp "$base.apk" "$dir/PPlayer.apk"
cp "$base-build-info.json" "$dir/android-release.json"
gh release create "$tag" --repo "$repo" --target "$commit" --draft --title "PPlayer 纯听 $tag" --notes-file "$1" "$dir/PPlayer.apk" "$dir/android-release.json"
git -c credential.helper= -c 'credential.helper=!gh auth git-credential' push github "$commit:refs/tags/$tag"
