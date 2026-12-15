#!/usr/bin/env bash
# scripts/sync-version.sh v1.0.0 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-14T13:30+08:00
# updated: 2026-12-14T13:26:40+08:00
# desc: 把 version.properties（唯一版本源）同步进 gradle.properties 的注入段，并刷新受影响
#       文件头的 updated 时间戳。改版本号后先跑这个，再构建——避免共识 2.1 的「手抄漂移」。
set -euo pipefail
REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
META="$REPO_ROOT/version.properties"
GP="$REPO_ROOT/gradle.properties"
[ -f "$META" ] || { echo "缺少版本源: $META"; exit 1; }

NOW="$(date +%Y-%m-%dT%H:%M:%S%:z)"
VERSION="$(sed -n 's|^app.version=||p' "$META" | head -1)"

python3 - "$META" "$GP" <<'PY'
import sys
meta_path, gp_path = sys.argv[1], sys.argv[2]
d = {}
for line in open(meta_path, encoding='utf-8'):
    line = line.rstrip('\n')
    if '=' in line and not line.startswith('#'):
        k, v = line.split('=', 1)
        d[k] = v
text = open(gp_path, encoding='utf-8').read()
marker = '# --- injected from version.properties (single source of truth) ---'
head = text.split(marker)[0].rstrip('\n') + '\n\n'
body = marker + '\n' + ''.join(f"appMeta.{k}={v}\n" for k, v in d.items())
open(gp_path, 'w', encoding='utf-8').write(head + body)
print(f"gradle.properties 注入 {len(d)} 项（version={d.get('app.version')}）")
PY

# 刷新带标记文件的 updated 头 + 首行版本号（只改已有头部，不替缺头文件补写）
python3 "$REPO_ROOT/tools/sync_headers.py" "$REPO_ROOT" "$NOW" "$VERSION"
