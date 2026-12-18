<!-- docs/apple/submission.md v1.9.12 | author: Peter | copyright (c) 2026 Peter
     created: 2026-12-17T10:14:16+08:00
     updated: 2026-12-18T15:14:36+08:00
     desc: 同步最低系统版本并补充旧版小组件及屏幕安全区实机检查。 -->

# PPlayer · Apple 提交核对表

[商店文案与测试说明](store.md) · [隐私政策](privacy.md) · [技术支持](support.md)

## App Store Connect 建档建议

| 字段 | 建议填写或操作 |
| --- | --- |
| 平台与设备 | iOS 通用应用，iPhone 和 iPad 共用一个条目，最低系统 16.0 |
| 主要语言 | 简体中文，增加英语（美国）本地化。首次建档前确认主要语言与名称可用性 |
| SKU | 建议 PPLAYER-IOS-001，在账号内确认唯一后填写 |
| 分类 | 主类音乐 Music，次类图书 Books |
| 定价与发布 | 免费，无内购、订阅和广告。建议手动发布，先验证 TestFlight |
| 权利与版权 | 版本、版权、Bundle ID、构建号以导出的 apple-fields.json 为准。确认版权行中的署名与实际权利主体一致 |
| 支持与反馈 | peter.chen@30tech.net。确认能收信。审核联系人的姓名、直拨电话和邮箱须由账号负责人提供 |
| 登录 | 无需登录，无演示账号，内置示例可直接试听 |
| 内容 | 播放用户自行选择的文件，无在线曲库、网页浏览、聊天、公开投稿、付费解锁或抽奖 |
| 年龄分级 | 按最终应用及示例音频逐项回答。没有相应内容时选无，结果由 Apple 问卷计算。不要将本地文件导入申报为公共内容社区 |
| 辅助功能 | 先在两类设备上实测 VoiceOver、文字放大、对比度及动态效果，符合 Apple 条件后再勾选标签 |

### 网址与上线前检查

以下是按当前 GitHub 路径拟定的公开地址。仅在文档推送后采用。提交前用未登录的浏览器逐一打开，确认无需授权、内容完整且链接有效。若使用自有网站，将两份文档部署到公开 HTTPS 页面并替换对应字段。营销网址可留空。

- 隐私政策 https://github.com/PeterChenJian/PPlayer/blob/main/docs/apple/privacy.md
- 技术支持 https://github.com/PeterChenJian/PPlayer/blob/main/docs/apple/support.md

应用内点版本号，再点隐私政策。正文离线提供，可切换中文和英文。公开文档变更时重新生成 Apple 工程。

## 隐私、权利与地区

- 当前版本不向开发者或第三方上传播放活动，不带广告或统计 SDK。按此设计，App Privacy 建议选「不收集数据」，不跟踪、不关联用户身份。提交前复核最终二进制、第三方服务及收件流程。若支持邮件用于客服之外的分析、营销或其他用途，重新评估 Apple 的可选披露条件并更新政策。
- 两个目标共用 PrivacyInfo.xcprivacy。UserDefaults 的 1C8F.1 对应同一 App Group 下应用与扩展的读写。它和商店隐私问卷分别填写。归档后在 Xcode Organizer 生成隐私报告，核对实际 API 和 SDK。
- 确认政策中的联系方式、邮件保留和删除流程可执行。核对歌曲示例、封面、图标和依赖的授权凭证。确认发布主体有权分发本项目及第三方素材。仅使用者选取的本地曲目无需上传给审核人员。
- 应用使用系统 CryptoKit 计算文件标识，未实现自有加密协议。依据最终构建、用途与发行地区完成出口合规问卷。未替权利人担保豁免或写死加密声明。
- 若在中国大陆发行，先确认适用的 App 备案及分类资质。面向欧盟发行时核实交易者身份与联系方式。由账号负责人决定首发地区、个人或组织身份及法律主体。

## 在 Mac 上验证与签名

1. 使用符合 [Apple 当前提交要求](https://developer.apple.com/news/upcoming-requirements/) 的 Xcode 和 SDK。项目生成时的最低提交工具要求为 Xcode 26 和 iOS 26 SDK。工程最低部署目标为 iOS 16.0。
2. 解压 Xcode 工程，进入 PPlayer-Apple。执行 ./build-unsigned.sh，检查模拟器及设备架构能否编译，并核对应用和组件内各自的隐私清单。此步骤不生成可提交的签名包。
3. 在 Apple Developer 中为 apple-fields.json 中列出的主程序和组件注册两个 App ID，并为两者启用同一 App Group。若标识被占用，先核实自有账号和现有标识，避免直接修改共用的 Android 包名。
4. 用 Xcode 打开 PPlayer.xcodeproj，分别为 PPlayer 与 PPlayerWidget 选择同一 Team，使用自动签名，在 Signing & Capabilities 核对 App Groups、主程序后台音频和组件嵌入。签名私钥保存在钥匙串中。
5. 先在 iPhone 和 iPad 模拟器运行，再在签名设备上执行下方测试。选择通用 iOS 设备，使用 Product → Archive。先 Validate App，再 Distribute App → App Store Connect。重复上传同一版本时递增构建号并重新生成工程。
6. 在 TestFlight 填写 Beta 简介、反馈邮箱和「测试内容」，先内部测试。外部测试按要求提交 Beta 审核。首版产品页可省略版本说明。选择已验证的构建后再提交 App Review。

## App Review Notes

No sign-in, purchase, server setup or reviewer credentials are required. Launch PPlayer and tap Play to hear the bundled demo tracks. Open Playlists to switch tracks. On iPad the playlist is visible alongside the player when space permits.

To test import, choose Add file or Add folder and select a supported local audio file, such as an unprotected MP3 or WAV, in Files. The app copies selected audio for offline playback. It does not provide a streaming catalog or a media download service.

Tap the playback status to change speed. Swipe the artwork to switch between vinyl and spectrum views. Background audio supports listening with the screen locked. Add the PPlayer Home Screen widget to open the app with a playback command. The app and its widget use an App Group to share the current title, cover thumbnail and control state.

Tap the version number on the player, then Privacy Policy. The policy is available in English and Simplified Chinese without a network connection.

## TestFlight 内部验收

- [ ] 两种机型冷启动、无网络试听、切换语言、关于页政策阅读与滚动，确认与公开政策一致。
- [ ] 本机及 iCloud Drive 文件导入、拒绝或取消选择、重复目录、同名不同路径、低存储空间及重新启动。
- [ ] 两个播放列表各自恢复位置、倍速、循环。锁屏越过曲目末尾、耳机跳转、断开蓝牙和来电后恢复。
- [ ] 在运行 iOS 16 的 iPhone X 上核对刘海、底部手势区、横屏和小组件背景，再对照 iOS 17 及以上设备。
- [ ] 组件五个按钮、冷启动跳转、封面更新与曲名显示。iPad 横竖屏及窄窗口不遮挡控件。
- [ ] 应用与小组件签名、隐私报告、备份策略、删除 App 后数据行为及大文件存储占用。

## 商店截图拍摄单

使用真实运行的 iOS 或 iPadOS 构建。两类设备各拍一组，简体中文与英文分别切换语言。可选 iPhone 1320 × 2868 和 iPad 2064 × 2752 竖图，提交时按 [Apple 截图规格](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/) 核对。使用无隐私信息且已获授权的示例音频。避免用 Android 或桌面预览替代。

| 顺序 | 实拍内容 | 中文标题 | English |
| --- | --- | --- | --- |
| 1 | 正在播放的唱片，iPad 同时展示列表 | 打开就听 | Press play |
| 2 | 切换不同进度的播放列表 | 每个列表都记得上次的位置 | Keep your place in every playlist |
| 3 | 导入过程中显示新增和重复数量 | 边添加，边收听 | Listen while you import |
| 4 | 显示倍速与前后五秒控件 | 重听刚才那句话 | Replay the last five seconds |
| 5 | 播放时的频谱画面 | 换个画面听音乐 | Switch to spectrum view |
