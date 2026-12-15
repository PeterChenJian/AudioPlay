<!-- docs/offline-build.md v1.7.0 | author: Peter | copyright (c) 2026 Peter
     created: 2026-12-13T15:00+08:00
     updated: 2026-12-15T15:43:26+08:00
     desc: 说明纯听安装包路径和沿用的签名身份，防止改名影响覆盖安装。 -->

# 离线构建链路（不依赖 Gradle）

## 为什么需要它

本机 `gradle assembleDebug` 无法运行：沙箱禁止创建套接字，Gradle daemon 起不来
（`java.net.SocketException: Operation not permitted`），且 `--no-daemon` 仍需本地端口。
因此提供 `scripts/build-manual.sh`：aapt2 + kotlinc + d8 + apksigner 直接出包。

## 用法

```bash
./scripts/build-manual.sh
# 产物 app/build-manual/<version>/PPlayer-debug-<version>.apk（已 v1/v2/v3 签名）
```

前置：`mise install` 管理的 JDK 17、`~/android-sdk`（build-tools 34.0.0 + platforms;android-34）、
`~/.gradle/caches` 里有 kotlin-stdlib 1.9.24。全部命中时约 20 秒。

## 生产签名与查询

PPlayer（纯听）沿用 AudioPlay 的 Android 包名和生产签名。下方密钥库路径、密钥环名称和别名保留原值，以支持原用户覆盖升级。

在已解锁的桌面登录会话中，从项目根目录执行以下命令。系统需要 Python 的 PyGObject 与 libsecret 绑定。

```bash
mise install
# 查看密钥库路径、密钥环条目、别名和证书指纹，并验证口令可用性
mise exec -- python3 scripts/release-key.py

# 使用登录密钥环自动签名并执行验收
BUILD_TYPE=release mise exec -- ./scripts/build-manual.sh
mise exec -- ./scripts/verify-apk.sh
```

生产包和两份清单位于 `app/build-manual/<version>/`，安装包名为 `PPlayer-release-<version>.apk`。
构建中间文件放在 `work/`，不要从该目录分发安装包。

| 查询项 | 保存位置或用途 |
|---|---|
| 加密密钥库 | `~/.local/share/AudioPlay/signing/production-v2.p12`，PKCS12，权限 0600 |
| 密钥别名 | `audioplay` |
| 口令 | 系统“密码和密钥”应用的“登录”密钥环，搜索 `AudioPlay Production v2`。密钥库和私钥使用同一口令 |
| libsecret 标识 | schema 为 `com.example.audioplay.Signing`，identity 为 `audioplay-production-v2` |
| 公开证书 SHA-256 | `docs/release-cert.sha256`。发布前会校验签名，发布后可与构建清单的 `certSha256` 比对 |
| 旧密钥库 | `keystore/audioplay-release.jks`，保留原件，仅用于历史版本 |

新证书从 2026 年 12 月 15 日的首个生产构建开始使用。旧证书版或调试版不能直接覆盖安装新证书版。先保留需要的本地数据，卸载会清除应用私有数据。

### 备份与换机

登录密钥环和加密密钥库都保存在本机。换机或重装前，把加密的 `.p12` 备份到受控的独立存储，并通过系统密钥环的安全备份或密码管理器单独保存对应条目。不要将口令、私钥或备份写入仓库、日志、聊天或临时目录。

恢复时保留同一个私钥和别名。恢复登录密钥环条目及密钥库后，运行上面的查询命令核对公开证书。如果构建机使用已有的保密配置，可通过环境变量 `ANDROID_KEYSTORE_PATH`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEYSTORE_ALIAS` 和 `ANDROID_KEY_PASSWORD` 提供同一身份。缺失签名材料时应停止发布并恢复备份。

## 步骤与产物

| 步骤 | 工具 | 产物 |
| --- | --- | --- |
| 资源编译 | `aapt2 compile` | `work/compiled/res.zip` |
| manifest 注入 package | sed | `work/AndroidManifest.xml` |
| 链接 | `aapt2 link --java` | `base.apk` + `gen/**/R.java` |
| ViewBinding | `tools/gen_viewbinding.py` | `gen/**/ActivityMainBinding.java` |
| 编译顺序 | javac(R) → kotlinc(VinylView) → javac(Binding) → kotlinc(源码) | `work/classes` |
| dex | `d8` | `classes.dex`（1047 类） |
| 打包签名 | zip + keytool + `apksigner` | `PPlayer-debug-<version>.apk` |

## 关键坑（都已踩过并修）

- `<manifest>` 必须带 `package`：AGP 用 namespace 注入，直连 aapt2 要自己补。
- 依赖 AAR 的 res 必须先 `aapt2 compile` 成 flat，再 `-R` 叠加；直接传目录报
  `failed to read magic`。多库 attr 互相引用需拓扑排序，否则 `attr not found`。
- kotlinc 需要把 kotlin-stdlib / reflect / **annotations-13.0** 放进自己的 `-cp`，
  否则代码生成阶段 `NoClassDefFoundError: org/jetbrains/annotations/NotNull`。
- JDK17 禁止 target≥12 使用 `-bootclasspath`，javac 用 `--release 17`。
- `d8` 的 `--output` 必须是已存在目录；输入要用 jar（散 `.class` 会丢包结构）。
- **R8 NPE**：build-tools 34.0.0 内嵌 R8 8.2.2 在 dex appcompat 1.7.0 时抛
  `NullPointerException: Cannot invoke "String.length()" because "<parameter1>" is null`。
  受影响的是 `Toolbar$1`、`VectorEnabledTintResources`、`DrawableContainerCompat$1` 等，
  与 min-api / classpath / --lib 组合无关；剔除类会破坏运行时，不可接受。
  → 解决：本项目改为**零 AndroidX 依赖**（framework Activity + Theme.Material），
     dex 只含应用类 + kotlin-stdlib，绕开该缺陷。

## 编译顺序为什么分四步

Binding(Java) 引用 `VinylView`(Kotlin)，而 Kotlin 源码又引用 Binding —— 环。
拆成 `R → VinylView → Binding → 全部源码` 即可用两个编译器交替解开。

## 与 Gradle 路径的关系

`./gradlew assembleDebug`（在有 socket 的机器上）仍是首选，产出
`app/build/outputs/apk/debug/app-debug.apk`，并会用 AGP 原生 viewBinding。
两条链路共用同一份 `app/src/main`。
