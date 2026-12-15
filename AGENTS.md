<!-- AGENTS.md v1.0.1 | author: Peter | copyright (c) 2026 Peter
     created: 2026-12-14T13:28+08:00
     updated: 2026-12-14T14:52:46+08:00
     desc: 项目级约定：mise 环境、版本单一来源用法、文件头格式、构建与验收命令；统一 AudioPlay 命名。 -->

# AudioPlay 项目约定

本文件细化全局共识（`~/.codex/AGENTS.md`），冲突时以就近文件为准。

## 环境：mise

工具链一律由 mise 管理，入库文件只有 `.mise.toml`（node 26.15.0 / java temurin-17）。

```bash
mise install                 # 装齐本项目工具链
eval "$(mise activate bash)" # 激活（或每条命令前加 mise exec --）
```

机器相关路径（Android SDK、AVD、adb）不写进 `.mise.toml`，放被 gitignore 的 `.mise/config.toml`。
脚本里取 JDK 用 `mise which java`，兜底才用 `${JAVA_HOME:-…}`。

## 版本元数据：单一来源

`version.properties` 是唯一权威定义（name / applicationId / version / versionCode / author / copyright / description / updated）。

改版本号的正确顺序：

```bash
vim version.properties        # 只改这里
./scripts/sync-version.sh     # -> gradle.properties 注入段 + 21 个文件头的时间戳/版本号
./scripts/build-manual.sh     # -> APK + BUILD_INFO.txt + build-info.json
./scripts/verify-apk.sh       # -> 25 项验收，含「三处一致」检查
```

禁止在 `app/build.gradle.kts`、`strings.xml`、弹窗文案里再抄一份版本号或作者。

## 文件头格式

纳入版本控制的源文件被改动后必须带（注释语法随语言）：

```
// <路径> v<版本> | author: Peter | copyright (c) 2026 Peter
// created: <首次创建，之后不变>
// updated: <每次改动刷新>
// desc: <这个文件现在负责什么 + 本轮为什么改，一句话>
```

`desc` 禁止空话。方法级的职责/参数/返回值注释按全局共识 2.3，KDoc 写法。

例外：机器每次全量重写的产物、二进制资源、`.mise/config.toml` 等本机态。

## 构建与验收

- 出包：`./scripts/build-manual.sh`（零 AndroidX 离线链路，约 30s）
- 产物：`app/build-manual/AudioPlay-debug-1.0.1.apk`（该目录已 gitignore）
- 验收：`./scripts/verify-apk.sh` → 期望 `PASS=25 FAIL=0`
- 安装：`adb install -r app/build-manual/AudioPlay-debug-1.0.1.apk`；adb 在 `/home/peter/android-sdk/platform-tools`

UI 结论一律以真机/模拟器截图为准（`adb exec-out screencap -p`），`uiautomator dump` 在软渲染下会返回滞后帧。
