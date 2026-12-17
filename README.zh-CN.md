<!-- README.zh-CN.md v1.9.10 | author: Peter | copyright (c) 2026 Peter
     created: 2026-12-13T14:30+08:00
     updated: 2026-12-17T09:32:33+08:00
     desc: 说明作品编号、源码指纹、离线比对和证据保留方式。 -->

# PPlayer · 纯听

[English](README.md) · **简体中文**

**[仅限非商业使用 · Noncommercial use only](LICENSE)**

**[下载最新版 Android 安装包（APK）](https://github.com/PeterChenJian/PPlayer/releases/latest/download/PPlayer.apk)** · [最新版本说明与校验值](https://github.com/PeterChenJian/PPlayer/releases/latest) · [历史版本](https://github.com/PeterChenJian/PPlayer/releases)

也可以在 GitHub 的 Releases 页面打开标有 Latest 的版本，在 Assets 中选择 `PPlayer.apk`。安装前可用同页的 `SHA256SUMS.txt` 核对文件。

**PPlayer** 的 **P** 代表 **Pure**，全称 **Pure Player**。

**让聆听回归纯粹。**  
*Just Listen. Nothing Else.*

**本地音频播放器 · 永久免费 · 无广告 · 无需注册**

打开 PPlayer，选一首本地音乐，或从上次停下的地方继续听。播放时可以看黑胶唱盘缓缓转动，也可以向左滑动，切换到随音乐跳动的频谱。

PPlayer 不收取下载费、订阅费或功能解锁费。播放器只播放设备上的音频和内置演示曲目，不提供在线内容。Android 版不申请互联网访问权限。

<p>
  <img src="docs/player.png" width="30%" alt="黑胶播放界面" />
  <img src="docs/playlists.png" width="30%" alt="本地播放列表" />
  <img src="docs/languages.png" width="30%" alt="语言选择" />
</p>

## 桌面与 Apple 版本

前往 [GitHub Releases](https://github.com/PeterChenJian/PPlayer/releases/latest) 下载 Windows x64 安装程序、Ubuntu amd64 的 DEB 包或 macOS 安装包。macOS 请按芯片选择 Apple 芯片（arm64）或 Intel（x64）。iPhone 和 iPad 目前仅提供 Xcode 工程。桌面版提供双栏播放器和可置顶的迷你窗口，移动端使用自适应布局。请查看[安装、构建和验证范围](ports/README.md)。上方 APK 下载链接仅供 Android 使用。

## 从本地音乐开始

1. 点击主界面右侧的播放列表图标，选择已有列表，或点「新建」。点列表名可查看曲目，点旁边的 ▶ 会收起列表并从上次的位置直接播放。
2. 点「添加文件」或「添加目录」，通过 Android 系统选择器导入音频。播放器会提示跳过的加密文件和无法读取的文件。格式支持取决于设备解码能力。

   导入时可以直接播放已加入的曲目。扫描结束后会显示进度和预计剩余时间。取消会保留已加入的曲目。再次添加同一目录只补充当前播放列表中缺少的文件，不会删除旧记录。不同目录中的同名文件可以分别添加。

3. 点曲目开始播放。打开文件或缓冲时，播放键会显示旋转圆环，再点一次可以取消。可以拖动进度、前后跳转 5 秒、切歌，或用循环按钮切换顺序、列表循环、单曲循环与随机播放。熄屏后可使用媒体通知控制播放。
4. 每个本地列表独立保存曲目、进度、播放状态、模式和倍速。同一首歌加入多个列表也能分别记住位置。切回来或重启时，之前正在播放的列表会续播，暂停的仍暂停。新列表等待手动播放，删除列表会清除对应记录。
5. 点播放模式旁的倍速数字可以调速，范围为 0.5× 至 2×。Android 需 6.0 及以上且解码器支持。

**显示和语言**　左右滑动上方区域切换黑胶与频谱，应用会记住选择。在「播放列表 → 语言」中可选择跟随系统、简体中文、繁體中文、English、日本語、한국어、Español 或 Français。作品名称和用户创建的列表名保留原文。

**权限和数据**　播放列表和进度保存在设备上。实时频谱需要 Android 的录音权限，用于读取本应用播放会话的频谱。拒绝后仍可使用装饰动画和播放功能。卸载应用会删除应用私有数据，请提前保留重要资料。

## 桌面播放组件

<img src="docs/widget.png" width="420" alt="纯听桌面播放组件在 Android 14 模拟器上的显示效果" />

长按手机桌面空白处，在「小组件」中找到「纯听」或「PPlayer」，拖到桌面。支持快捷添加的启动器也可以在播放器底部点击版本号，选择「添加桌面组件」。

组件默认占 4 × 1 格，左侧优先显示本地音频内嵌封面，缺少封面时显示山水插画。点封面或曲名打开播放器。下方从左到右依次为上一首、后退 5 秒、播放或暂停、前进 5 秒、下一首。升级后若桌面仍保留两行空间，可长按组件缩小或重新添加。组件和应用共享同一条播放队列，重新启动后可以从上次的位置继续听。

## 安装与升级

PPlayer 的 Android 包名为 `net.tech30.pplayer`。如果原应用的包名不同，Android 会将两者视为独立应用。旧应用可以继续使用，播放列表和进度不会自动迁移。请在新应用中重新选择音频目录并添加桌面组件，确认需要的资料已保留后再考虑卸载旧包。

使用相同包名和签名覆盖升级时会保留本地播放列表和进度。上次使用在线队列的用户会回到本地列表。新版不再访问原在线书库，也不主动删除旧版手动缓存的文件。

## 软件许可

PPlayer 公开源码，个人聆听永久免费。根据 [PPlayer 非商业使用许可](LICENSE)，可为非商业目的学习、使用、修改和分享。分发时须保留版权声明和完整许可，并标明修改。

**未经权利人事先书面授权，禁止商业使用。** 限制适用于原版、修改版及其中的代码或资源，包括转售、广告变现、收费服务、营利性业务运营和商业产品集成。商业授权请联系 [peter.chen@30tech.net](mailto:peter.chen@30tech.net)。

第三方依赖、音频和封面适用各自的许可及授权条件。

## 核对作品编号与源码指纹

点击版本号进入「关于」。作品编号跨版本保持一致，源码指纹显示 SHA-256 前 16 位。两者均与用户、设备、播放记录无关。

在对应版本的可信源码目录中执行以下命令。比对对象须为有权检查的源码文件或目录。

    mise exec -- node tools/fingerprint.mjs
    mise exec -- node tools/compare-source.mjs /path/to/candidate > comparison.json

第一条命令复算构建目录中的 source-fingerprint.json。范围包括 app/src、ports/app、ports/desktop、ports/ios 下的运行源码和 XML，以及 LICENSE 和 version.properties。统一换行符后逐文件计算摘要，再对按路径排序的摘要表计算总指纹。二进制素材和依赖不在范围内。核验安装包请另行比对发布的 SHA-256 和 Android 签名证书。

第二条命令离线读取 Kotlin、Swift 和 JavaScript。exact 为 true 表示统一换行后文件一致。其他结果表示至少有 12 个不同的、可相互重叠的 40 词元片段在简化标识符和字符串后相同。按 originalLine 和 candidateLine 查看对应位置。常见代码可能误匹配，大幅改写也可能漏检。作品编号和摘要可被复制，发现疑似违规商用时请保留原始下载文件、网址、日期、销售或广告记录及对应版本许可，结合实际内容判断。

## 版权、法律责任与争议处理

请仅导入和使用有权收听的本地音频。作品、表演、录音和封面等素材的权利归各自权利人。未经许可请勿复制、传播、转售或公开播放他人作品。各方依法对自己的行为承担责任。

如有版权疑问，请联系 [peter.chen@30tech.net](mailto:peter.chen@30tech.net)，说明相关内容与权利依据。请勿发送账号密码或无关个人信息。

## 构建与验证

项目使用 Kotlin、Android 原生 View 和 MediaPlayer。最低 Android 5.0（API 21），编译及目标 SDK 为 34。开发工具版本由 mise 管理，应用版本以 [version.properties](version.properties) 为准。

准备 Android SDK 34、Build Tools 34.0.0 和 [离线构建说明](docs/offline-build.md) 中列出的编译依赖后，在项目根目录执行以下命令。

```bash
mise install
mise exec -- ./scripts/build-manual.sh
mise exec -- ./scripts/verify-apk.sh
```

安装包和构建清单按版本存放在 `app/build-manual/<version>/`。生产签名材料由维护者单独管理。安装更新前请确认新旧 APK 的包名和签名均一致。调试包无法直接覆盖生产包。

应用版本、更新日期和联系方式也可点击播放器底部的版本号查看。
