#!/usr/bin/env python3
# tools/gen_viewbinding.py v1.0.1 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-13T15:00+08:00
# updated: 2026-12-14T14:52:46+08:00
# desc: 离线生成 ViewBinding 等价类（无 AGP 时的替代）；统一 AudioPlay 命名。
"""为离线构建路径生成 ViewBinding 等价类。

AGP 的 viewBinding 由 Gradle 插件生成，脱离 Gradle 时需要自己产出同名类，
否则 `com.example.audioplay.databinding.ActivityMainBinding` 无法解析。

规则（与 AGP 一致的部分）：
  - 零依赖模式：不 implements androidx.viewbinding.ViewBinding、不加 @NonNull，
    以便离线链路（无 AndroidX classpath）也能编译；AGP 构建仍走原生 viewBinding。
  - 类名 = layout 文件名的 CamelCase，包名 = <namespace>.databinding
  - 每个带 @+id/ 的视图 -> 一个 public final 字段，类型取 XML 标签名
  - inflate(LayoutInflater) / bind(View) / getRoot()
不支持 <include>、viewBinding.ignoreDataBindingFlags 等高级特性（本项目未用到）。
"""
import argparse
import os
import re
import xml.etree.ElementTree as ET

ANDROID_NS = "http://schemas.android.com/apk/res/android"

# XML 标签 -> Java 类型。自定义 View 用全限定名，框架控件按常见包补全。
BUILTIN = {
    "View": "android.view.View",
    "TextView": "android.widget.TextView",
    "EditText": "android.widget.EditText",
    "ImageView": "android.widget.ImageView",
    "ImageButton": "android.widget.ImageButton",
    "SeekBar": "android.widget.SeekBar",
    "Space": "android.widget.Space",
    "FrameLayout": "android.widget.FrameLayout",
    "LinearLayout": "android.widget.LinearLayout",
    "RelativeLayout": "android.widget.RelativeLayout",
    "ScrollView": "android.widget.ScrollView",
    "Button": "android.widget.Button",
    "ListView": "android.widget.ListView",
    "CheckBox": "android.widget.CheckBox",
    "RadioButton": "android.widget.RadioButton",
    "HorizontalScrollView": "android.widget.HorizontalScrollView",
}


def camel(snake: str) -> str:
    return "".join(part.capitalize() for part in snake.split("_") if part)


def type_of(tag: str) -> str:
    if "." in tag:  # 自定义 View，XML 里已是全限定名
        return tag
    return BUILTIN.get(tag, "android.view.View")


def collect(node, out):
    """深度优先收集带 id 的视图（跳过 merge 根节点本身）。"""
    tag = node.tag.split("}")[-1]
    if not tag.startswith("layout") and not tag.startswith("merge"):
        res_id = node.get(f"{{{ANDROID_NS}}}id")
        if res_id and res_id.startswith("@+id/"):
            out.append((res_id[len("@+id/"):], type_of(tag), tag))
    for child in list(node):
        collect(child, out)


def render(layout_path: str, namespace: str) -> str:
    tree = ET.parse(layout_path)
    root = tree.getroot()
    fields = []
    collect(root, fields)

    class_name = camel(os.path.splitext(os.path.basename(layout_path))[0]) + "Binding"
    root_type = type_of(root.tag.split("}")[-1]) if not root.tag.startswith("merge") else "android.view.View"

    lines = [
        "package %s.databinding;" % namespace,
        "",
        "// 由 tools/gen_viewbinding.py 生成（离线构建路径），请勿手工修改。",
        "",
        "import %s.R;" % namespace,
        "",
        "public final class %s {" % class_name,
        "    private final %s rootView;" % root_type,
    ]
    for name, fqcn, _ in fields:
        lines.append("    public final %s %s;" % (fqcn, name))

    lines += ["", "    private %s(%s rootView) {" % (class_name, root_type),
              "        this.rootView = rootView;"]
    for name, _, _ in fields:
        lines.append("        this.%s = (%s) rootView.findViewById(R.id.%s);"
                     % (name, type_of_tag(fields, name), name))
    lines += ["    }", "",
              "    public %s getRoot() {" % root_type, "        return rootView;", "    }", "",
              "    public static %s inflate(android.view.LayoutInflater inflater) {" % class_name,
              "        return bind(inflater.inflate(R.layout.%s, null, false));"
              % os.path.splitext(os.path.basename(layout_path))[0],
              "    }", "",
              "    public static %s bind(android.view.View view) {" % class_name,
              "        return new %s((%s) view);" % (class_name, root_type),
              "    }", "}"]
    return "\n".join(lines) + "\n"


def type_of_tag(fields, name):
    for n, fqcn, _ in fields:
        if n == name:
            return fqcn
    return "android.view.View"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--res", required=True, help="res 目录")
    ap.add_argument("--out", required=True, help="生成源码输出根目录")
    ap.add_argument("--namespace", required=True)
    args = ap.parse_args()

    pkg_dir = os.path.join(args.out, *args.namespace.split("."), "databinding")
    os.makedirs(pkg_dir, exist_ok=True)
    generated = []
    for f in sorted(os.listdir(os.path.join(args.res, "layout"))):
        if not f.endswith(".xml"):
            continue
        src = render(os.path.join(args.res, "layout", f), args.namespace)
        class_name = camel(f[:-4]) + "Binding"
        path = os.path.join(pkg_dir, class_name + ".java")
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(src)
        generated.append(path)
    print("生成 ViewBinding: " + ", ".join(generated))


if __name__ == "__main__":
    main()
