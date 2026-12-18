<!-- ports/README.md v1.9.13 | author: Peter | copyright (c) 2026 Peter
     created: 2026-12-15T19:20:51+08:00
     updated: 2026-12-18T15:25:42+08:00
     desc: 说明标准运行器的手动构建、标签发布与本机签名边界。 -->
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

导入时可以直接播放已加入的曲目。扫描结束后会显示进度和预计剩余时间。取消会保留已加入的曲目。再次添加同一目录只补充当前播放列表中缺少的文件，不会删除旧记录。不同目录中的同名文件可以分别添加。


桌面右上角的小窗口按钮打开置顶五键播放器，可拖动背景，点击标题回到主窗口。主窗口最小化后仍可使用迷你播放器。桌面版保存所选文件的路径，移动源文件后需要重新导入。iOS 会把经用户选择的音频复制到应用私有目录。移除列表项只修改播放列表。音频格式支持范围取决于系统和解码器。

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

在允许 Chromium 沙箱运行的图形桌面环境中执行以下命令。测试使用独立临时配置和本地音频。

```bash
mise exec -- node ports/tools/prepare.mjs --test
mise exec -- node ports/node_modules/electron/install.js
PPLAYER_TEST_DIR="$(mktemp -d)" mise exec -- ports/node_modules/.bin/electron build/ports-work/desktop
```

测试覆盖内置与导入音频、重复导入、频谱、暂停回落、迷你窗口、跳转、断点、七种语言、旧版状态恢复及拒绝网络地址。测试后打包请重新运行 `mise run ports-build`，打包器会拒绝携带测试入口的目录。

### iPhone 和 iPad

[提交核对表](../docs/apple/submission.md) · [商店文案](../docs/apple/store.md) · [隐私政策](../docs/apple/privacy.md) · [技术支持](../docs/apple/support.md)

运行 mise run ports-apple 后，用 mise exec python@3.12.16 -- python ports/tools/verify.py --apple-only 单独检查 Apple 工程及上架资料。版本目录中的 AppStore.zip 提供结构化字段、文案、审核说明以及可托管的 privacy.html 和 support.html。两个 HTML 文件应放在同一路径下，发布前用未登录的浏览器核对链接。主程序和组件分别打包 PrivacyInfo.xcprivacy，构建脚本会核对两份用途代码。开发者账号和签名材料由 Mac 的 Xcode 和钥匙串管理。

部署目标为 iOS 16.0 和 iPadOS 16.0。iPhone X 需要使用签名后的设备构建验证。可单独执行 `mise run ports-apple` 生成工程压缩包。解压后在有 Xcode 和对应 SDK 的 Mac 上进入 `PPlayer-Apple`，执行 `./build-unsigned.sh`。两个构建目标的产物分别位于 `build/iphonesimulator/Build/Products/Release-iphonesimulator/` 和 `build/iphoneos/Build/Products/Release-iphoneos/`。前者用于模拟器，后者仍需开发者签名才能在设备上安装。也可在 Xcode 中打开 PPlayer.xcodeproj，选择 PPlayer 方案及模拟器机型。

真机签名时需为两个目标设置开发团队，注册主应用与扩展标识，并为二者开通工程声明的同一 App Group。小组件使用系统链接打开播放器并执行对应命令。iOS 组件刷新频率由系统调度。可读的本地音频使用 PCM 频段分析，流媒体及无法取得样本时使用装饰动画。

### 验证边界

`ports-verify` 检查 Windows 可执行文件和 macOS 二进制架构、包内版本、资源一致性、Debian 包字段、Xcode 工程结构及校验值。跨平台静态检查不能证明程序在目标系统上运行成功。Windows、macOS、iPhone 和 iPad 仍需分别验证安装、导入、后台续播、媒体按钮与组件。

## GitHub Actions

在 GitHub 的 Actions → PPlayer builds 中选择 Run workflow 验证当前分支。公开仓库使用标准 Ubuntu 和 macOS 运行器。临时产物保留一天。Android 的 unsigned 包与 iOS 的未签名设备构建均不能直接用于正式安装。iPhone 和 iPad 共用工程，模拟器和设备分别编译。macOS 的应用为临时签名，PKG 未公证，Windows 安装包未签名。

正式发布前将版本与代码一并提交至 GitHub main，准备好仓库外的 Markdown 发布说明。仅在要发布该版本时，在保管生产密钥的本机运行以下命令。

    mise exec gh@2.83.2 -- bash scripts/ci/stage.sh /path/to/release-notes.md

命令会生成生产 APK，验签后创建 GitHub 草稿并推送版本标签。所有平台成功后工作流自动发布为 Latest。密钥留在本机。没有匹配草稿、生产证书或提交时，发布会停止。失败时保留草稿，检查 Actions 日志，避免覆盖已公开版本。生产签名和 Apple 开发者凭据均不需要配置到 GitHub。
