<!-- ports/README.md v1.9.3 | author: Peter | copyright (c) 2026 Peter
     created: 2026-12-15T19:20:51+08:00
     updated: 2026-12-15T21:13:08+08:00
     desc: 记录两类设备的布局规则与窄窗口行为。 -->
# PPlayer 桌面及 Apple 客户端

桌面版通过 Electron 提供本地窗口与系统选取器。iPhone 和 iPad 使用 UIKit、WKWebView、AVPlayer 及 WidgetKit。构建脚本从项目根目录的 `version.properties` 读取版本和作者，并从 Android 资源生成七种语言、使用条款、封面及示例音频。程序启动无需连接开发服务器。

## 设备布局

Windows、Ubuntu、macOS、iPad 和 Android 平板使用深色双栏、薄荷绿播放键和单排七键。列表键收起或恢复侧栏。桌面及 iPad 在窗口不足 680 CSS 像素时改用覆盖式列表。Android 使用系统最小宽度 600 dp 作为平板布局的分界。

Android 手机与 iPhone 使用米色唱片纸标、红色播放键和两排控制。下排为后退五秒、版本和前进五秒。列表先展示播放列表卡片，进入后管理曲目。iPhone 按设备类型选择布局，横屏也保留手机控制方式。

## 安装和使用

| 系统 | 本地产物 | 使用方式 |
| --- | --- | --- |
| Ubuntu amd64 | `*-Ubuntu-amd64.deb` | 在软件安装器中打开 DEB。安装后从应用菜单启动纯听。 |
| Windows x64 | `*-Windows-x64.zip` | 将整个目录解压到可写位置，启动目录中的 PPlayer.exe。保留相邻资源和运行库。 |
| Apple 芯片 Mac | `*-macOS-arm64.zip` | 使用 arm64 版本的 PPlayer.app。 |
| Intel Mac | `*-macOS-x64.zip` | 使用 x64 版本的 PPlayer.app。 |
| iPhone 和 iPad | `*-iOS-iPadOS-Xcode.zip` | 包含 Swift 源码、内置资源、主程序和组件扩展两个 Xcode 目标。需在 macOS 编译。 |

本机测试包未使用 Windows 代码签名、Apple Developer ID 或公证。设备的应用验证策略可能限制启动。公开分发前应由发行者在对应平台签名和复验。

打开文件或目录后可在右侧列表中选择曲目，点「编辑」管理列表。点击唱盘、左右滑动或使用下方的切换按钮查看频谱。桌面版空格控制播放，左右方向键后退或前进五秒。在移动端，右上角列表按钮打开管理面板。再次启动保留上次的曲目、播放位置和样式，点击播放后才恢复出声。

桌面右上角的小窗口按钮打开置顶五键播放器，可拖动背景，点击标题回到主窗口。主窗口最小化后仍可使用迷你播放器。桌面版保存所选文件的路径，移动源文件后需要重新导入。iOS 会把经用户选择的音频复制到应用私有目录。移除列表项只修改播放列表。音频格式支持范围取决于系统和解码器。

在线故事默认关闭。每次打开必须先阅读并勾选完整条款。章节目录可单独、选中多章或整书加入队列，只有手动点击单章缓存按钮才会下载。缓存页可暂停、继续、取消及按书清理。暂停会取消本次传输，继续时重新请求该章。每次只处理一个手动下载。关闭在线开关停止在线请求和未完成的任务，已缓存章节仍保留。使用前请阅读[版权和法律说明](../README.md#版权法律责任与争议处理)。

## Ubuntu 应用菜单

旧包安装后如果搜不到 PPlayer，请覆盖安装带修订号的新 DEB。旧包的 /opt/PPlayer 目录只允许 root 访问，GNOME 因此会忽略应用入口。新包将该目录设为 0755。升级后在应用列表搜索 PPlayer，简体中文环境也可搜索“纯听”。可用 gtk-launch pplayer 验证菜单启动。

## 本机构建

在项目根目录运行以下命令。完整交叉打包在 Ubuntu 上使用系统提供的 dpkg-deb、zip 和 unzip。验收还需要 desktop-file-utils 提供的 desktop-file-validate。Debian 包修订号由 version.properties 中的 deb.revision 指定。

```bash
mise install
mise exec -- npm ci --prefix ports --ignore-scripts
mise run ports-build
mise run ports-verify
```

构建脚本按版本将产物、每份产物的 SHA-256 和 JSON 清单保存在 `build/PPlayer-<version>/`。首次打包会下载与锁文件对应的 Electron 运行时。可将 `ELECTRON_ZIP_DIR` 指向本机的官方运行时压缩包目录，脚本会按 Electron 包内 SHA-256 逐一核对。只需一个桌面版本时，可先运行 `mise exec -- node ports/tools/prepare.mjs`，然后运行 `mise exec -- node ports/tools/package.mjs linux-x64`。其他目标为 `win32-x64`、`darwin-arm64` 和 `darwin-x64`。

### 自动化测试

在允许 Chromium 沙箱运行的图形桌面环境中执行以下命令。测试使用独立临时配置和模拟的音频目录响应，测试数据不会访问真实的故事网站。

```bash
mise exec -- node ports/tools/prepare.mjs --test
mise exec -- node ports/node_modules/electron/install.js
PPLAYER_TEST_DIR="$(mktemp -d)" mise exec -- ports/node_modules/.bin/electron build/ports-work/desktop
```

测试覆盖内置与导入音频、重复导入、频谱、暂停回落、迷你窗口、跳转、断点、七种语言、同意门槛、受限章节、单章缓存及关闭在线功能。测试后打包请重新运行 `mise run ports-build`，打包器会拒绝携带测试入口的目录。

### iPhone 和 iPad

支持 iOS 17 和 iPadOS 17 起。可单独执行 `mise run ports-apple` 生成工程压缩包。解压后在有 Xcode 和对应 SDK 的 Mac 上进入 `PPlayer-Apple`，执行 `./build-unsigned.sh`。两个构建目标的产物分别位于 `build/iphonesimulator/Build/Products/Release-iphonesimulator/` 和 `build/iphoneos/Build/Products/Release-iphoneos/`。前者用于模拟器，后者仍需开发者签名才能在设备上安装。也可在 Xcode 中打开 PPlayer.xcodeproj，选择 PPlayer 方案及模拟器机型。

真机签名时需为两个目标设置开发团队，注册主应用与扩展标识，并为二者开通工程声明的同一 App Group。小组件使用系统链接打开播放器并执行对应命令。iOS 组件刷新频率由系统调度。可读的本地音频使用 PCM 频段分析，流媒体及无法取得样本时使用装饰动画。

### 验证边界

`ports-verify` 检查 Windows 可执行文件和 macOS 二进制架构、包内版本、资源一致性、Debian 包字段、Xcode 工程结构及校验值。跨平台静态检查不能证明程序在目标系统上运行成功。Windows、macOS、iPhone 和 iPad 仍需分别验证安装、导入、后台续播、媒体按钮与组件。真实在线来源还需在获得许可的使用环境中验证。
