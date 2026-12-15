# tools/sync_headers.py v1.0.0 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-14T13:30+08:00
# updated: 2026-12-14T13:26:40+08:00
# desc: 按全局共识 2.5 刷新文件头：把带标记文件的 updated 时间戳与首行版本号对齐到版本源。
"""刷新源码头部的 updated 时间戳与版本号标记。

只处理**已有头部**的文件，不会替缺头部的文件补写（补写需要人工的 desc）。
"""
import os
import re
import sys

UPDATED = re.compile(r"^([ \t]*(?://|#)[ \t]*updated:[ \t]*).*$")
HEAD_VER = re.compile(r"^(.*?[ |])v\d+\.\d+(?:\.\d+)?([ |])")
EXTRA = ("gradle.properties", "version.properties", ".gitignore")
DIRS = ("app/src", "scripts", "tools")


def candidates(root):
    """列出候选文件（已存在的）。

    @param root 仓库根目录绝对路径
    @return 待检查的文件绝对路径列表
    """
    out = [os.path.join(root, name) for name in EXTRA]
    for d in DIRS:
        base_dir = os.path.join(root, d)
        if not os.path.isdir(base_dir):
            continue
        for base, _, names in os.walk(base_dir):
            out += [os.path.join(base, n) for n in names]
    return [p for p in out if os.path.isfile(p)]


def refresh(path, now, version):
    """刷新单个文件的头部时间戳与版本号。

    @param path 文件绝对路径
    @param now ISO-8601 时间串，写入 updated 行
    @param version 版本源里的版本号（不带 v 前缀）
    @return 实际改动返回 True；无头部或未改动返回 False
    """
    try:
        with open(path, encoding="utf-8") as handle:
            lines = handle.readlines()
    except (UnicodeDecodeError, OSError):
        return False
    for i, line in enumerate(lines[:8]):
        match = UPDATED.match(line.rstrip("\n"))
        if match:
            new_line = match.group(1) + now + "\n"
            if new_line == line:
                return False
            lines[i] = new_line
            break
    else:
        return False
    if lines and HEAD_VER.match(lines[0]):
        lines[0] = HEAD_VER.sub(lambda m: m.group(1) + "v" + version + m.group(2), lines[0], count=1)
    with open(path, "w", encoding="utf-8") as handle:
        handle.writelines(lines)
    return True


def main():
    """入口：参数为 root、now、version。

    @return 进程退出码，0 表示成功
    """
    if len(sys.argv) != 4:
        print("用法: sync_headers.py <root> <iso-time> <version>")
        return 2
    root, now, version = sys.argv[1], sys.argv[2], sys.argv[3]
    changed = sum(1 for p in candidates(root) if refresh(p, now, version))
    print(f"已刷新 {changed} 个文件的头部（updated={now}, v{version}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
