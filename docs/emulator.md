<!-- docs/emulator.md v1.0.1 | author: Peter | copyright (c) 2026 Peter
     created: 2026-12-13T15:00+08:00
     updated: 2026-12-14T14:52:46+08:00
     desc: 模拟器搭建与操作记录（含 /dev/kvm 排障）；统一 AudioPlay 命名。 -->

# 在模拟器里看到这个 APK

## 本机为什么跑不起来（已实测）

| 检查项 | 结果 |
| --- | --- |
| `java` / `gradle` / Android SDK | 均不存在 |
| `/dev/kvm` | 不存在（CPU 有 vmx 标志，但内核未暴露 KVM） |
| 出网 | 沙箱禁止创建套接字：`Operation not permitted`（含本机代理 127.0.0.1:10808） |

结论：当前环境既无法下载工具链，也无法运行模拟器。需要在有网络 + KVM 的机器上执行下面步骤。

## 一条命令搞定（推荐）

```bash
./scripts/setup-emulator.sh                # 默认 Material3 风味
FLAVOR=framework ./scripts/setup-emulator.sh   # 零依赖朴素版
```

脚本做 6 件事，可重复执行：装 SDK cmdline-tools → 接受许可并装 platform/build-tools/emulator/system-image → 建 AVD → `assembleDebug` → 启模拟器并等 `sys.boot_completed` → `adb install -r` 后拉起 App。

可用环境变量覆盖：`SDK_ROOT`、`AVD_NAME`、`API_LEVEL`、`DEVICE_PROFILE`。
前置只有一个：**在能上网的普通终端里执行**（受限沙箱内无法建套接字，下载会失败并给出提示）。
JDK 17 与 Gradle 8.7 缺失时脚本会自动下载到 `~/tools`，无需 apt、无需 Android Studio。

先体检（只读，不装任何东西）：

```bash
./scripts/preflight.sh
```

## 修复 /dev/kvm（你这台机器的具体情况）

实测：`kvm_intel` 模块**已加载**、CPU 有 VT-x，但 `/dev/kvm` 设备节点缺失。
这属于设备节点没被 udev 建出来，不用重装内核，任选一种：

```bash
# A. 临时（重启失效），MAJOR 由系统自动取
sudo mknod /dev/kvm c "$(awk '/^MAJOR/{print $2}' /sys/dev/char/*/uevent 2>/dev/null | grep -m1 . || cat /proc/devices | awk '$2=="kvm"{print $1}')" 0
sudo chmod 666 /dev/kvm

# B. 重启后仍在（推荐）：开机自动加载模块
echo -e 'kvm_intel\nkvm' | sudo tee /etc/modules-load.d/kvm.conf
sudo modprobe -r kvm_intel 2>/dev/null; sudo modprobe kvm_intel

# C. 若 A/B 之后仍无节点，说明内核没编进 KVM 设备支持，重启并检查 BIOS 的 Virtualization
sudo reboot
```

验证：`ls -l /dev/kvm && egrep -c 'vmx|svm' /proc/cpuinfo`
权限建议：`sudo usermod -aG kvm "$USER"` 后**重新登录**（否则 emulator 报权限不足）。

## 包名勘误

之前给的 `openjdk-17-qemu-kvm` 是我把两个包粘一起了，不存在。正确写法：

```bash
sudo apt install -y openjdk-17-jdk qemu-kvm    # 两个独立包
```

不过 `scripts/setup-emulator.sh` 已不再依赖 apt：它会自己下载 Temurin JDK 17 与
Gradle 8.7 到 `~/tools`，只用到系统里已有的 curl / unzip / tar。

## 手动步骤

```bash
export ANDROID_HOME=$HOME/android-sdk
sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0" \
  "emulator" "system-images;android-34;google_apis;x86_64"
avdmanager create avd -n audioplay_api34 \
  -k "system-images;android-34;google_apis;x86_64" -d pixel_6
emulator -avd audioplay_api34 &
adb wait-for-device
# 有 ui dimension，产物带风味名：
adb install -r app/build/outputs/apk/material/debug/app-material-debug.apk
adb shell am start -n com.example.audioplay/.MainActivity
```

## 没有 KVM 时的替代方案

- `emulator -no-accel`：纯软件模拟，API 34 镜像基本慢到不可用，不推荐。
- Genymotion / Waydroid：仍需虚拟化支持。
- Redroid（容器内跑 Android）：同样需要宿主内核模块。
- 云端模拟器（Firebase Test Lab、AWS Device Farm）：只需上传 APK，本机不用装 SDK。

## 界面预期与核对图

`tools/render_preview.py` 按 layout 与 `VinylView` 常量绘制（412x915dp @3x），非真机截图：

- `docs/preview-ui.png` — 播放态：唱片 + 唱针落在外圈，控制栏暂停图标高亮、循环开启
- `docs/preview-idle.png` — 暂停态：按钮为播放三角、循环灰色
- `docs/preview-needle-wobble.png` — 唱针抖动位移（放大 8x），rotation 0/30/60° 对应 0/+1.6°/0

关键常量（Kotlin 与渲染脚本保持一致）：`TURN_DURATION_MS=3600`、`BASE_ANGLE=45°`、
`WOBBLE_DEG=1.6`、`WOBBLE_PER_TURN=3`、`PIVOT_OFFSET_RATIO=1.02`、`ARM_LENGTH_RATIO=0.582`。

## 沙箱内实跑模拟器的结论（已穷尽手段）

在受限沙箱里试过全部路径，模拟器仍起不来：

| 尝试 | 结果 |
| --- | --- |
| `emulator -avd ... -no-accel` | `FATAL: A snapshot operation is pending`（AVD 目录只读，锁文件清不掉） |
| AVD 复制到 `/tmp` + `-no-snapshot` | `x86_64 emulation currently requires hardware acceleration!` |
| `-accel off` | `Software CPU emulation (-accel off) is not supported` |
| `ANDROID_I_WANT_MY_TCG=yes` | 同上，x86_64 镜像强制要求 KVM |
| 系统镜像 | 本地只有 `android-34/google_apis/x86_64`，无 arm64 可退 |

另外 `~/.android` 在沙箱内是只读文件系统，模拟器无法写 `multiinstance.lock` 等状态。

**可行的下一步（任选其一）**
1. 在你自己的终端里执行 `mknod /dev/kvm c 108 0`（模块已加载），再跑 `scripts/setup-emulator.sh`；
2. 装 arm64 系统镜像 + `-accel off`（仍需 TCG 许可，速度很慢）；
3. 用云端模拟器上传 APK（Firebase Test Lab 等），本机零安装。

## APK 静态验收（不依赖模拟器）

```bash
./scripts/verify-apk.sh          # 16 项检查：签名 / 清单 / dex 类 / 资源引用闭合
```

当前离线产物 `app/build-manual/AudioPlay-debug-1.0.1.apk` 全部 PASS。
## 验收清单

- [ ] App 图标出现在 launcher（绿色底 + 白色三角形）
- [ ] 上半为黑胶唱盘，下半为控制栏，比例与 `docs/preview-ui.png` 一致
- [ ] 点播放：唱片匀速转动，白色刻痕绕圈可见，唱针持续抖动
- [ ] 点暂停 / 退到后台：唱片停在当前角度、唱针立即静止（不回到原位）
- [ ] 三首曲目可切换，曲名与 `1/3`、`2/3`、`3/3` 同步变化，旋律各不相同
- [ ] 循环键三态：灰色关 -> 红色列表循环 -> 红色单曲循环（图标带 1）
- [ ] 循环关闭时播完最后一曲停在末尾，不回绕
- [ ] 拖动进度条可跳转，时间文本与循环模式同行显示
