# 双模键盘（Dual-Mode Keyboard）

把安卓手机/平板变成电脑的键盘、鼠标和触控板，支持以下 4 种连接方式（通过统一模式切换）：

| 模式 | 原理 | 要求 |
|---|---|---|
| 经典蓝牙 | Android `BluetoothHidDevice`，设备以蓝牙 HID 外设身份配对 | Android 9+，ROM 未禁用 HID Device |
| 低功耗蓝牙（BLE） | 自建 GATT HID 服务（HOGP `0x1812`）后备模式 | Android 9+，支持 BLE 外设广播 |
| 电脑接收程序 | 电脑运行 `pc-receiver`，手机通过 Wi-Fi（或 USB 线 + `adb reverse`）用 TLS 发送 HID 报告 | 任何 Android 9+ 手机，无需 root；电脑端见 [pc-receiver/README.md](pc-receiver/README.md) |
| 有线 USB | root 后通过 configfs 创建 USB HID gadget，写入 `/dev/hidg*` | root，内核支持 `CONFIG_USB_CONFIGFS_F_HID` |

各模式共用同一套 HID 报告集合定义（`app/src/main/java/.../hid/HidDescriptor.kt`）：
键盘（Report ID 1）、鼠标/触控板（ID 2）、多媒体键（ID 3）；USB 模式拆分为 3 个独立 HID 接口（不含 Report ID）。电脑端 Windows / macOS / Linux 均无需安装驱动。

测试设备：魅族 21 Pro（电脑接收程序 / BLE）、一加 Pad 2 Pro（root，蓝牙 + 有线 USB + 电脑接收程序）。

## 计划

1. **可行性检查 + 项目骨架**（完成）：App 内“设备检测”页，`scripts/check_device.sh` 通过 adb 检测
2. **蓝牙模式**（完成）：经典蓝牙 HID + BLE HOGP 后备、全键盘、触控板手势、鼠标按键
3. **电脑接收程序 + 有线 USB 模式（root）**（完成）：统一 4 模传输层、三端 `pc-receiver`、USB gadget 创建与恢复
4. **体验与扩展**（完成）：多媒体键区、可自定义快捷键栏、多步骤自定义宏序列、横屏分体拇指键盘、触控板与布局设置页、Release R8 混淆与可选签名打包

## 构建与 Release 签名

每次推送 GitHub Actions 会构建 Debug APK（`dual-mode-keyboard-debug`）、Release APK（`dual-mode-keyboard-release`）和三端电脑接收程序（`pc-receiver`）。本地构建：

```bash
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

如需构建**已签名** Release APK，在项目根目录创建 `keystore.properties`（已在 `.gitignore` 中忽略，不会提交）：

```properties
storeFile=release.keystore
storePassword=你的库密码
keyAlias=你的别名
keyPassword=你的密钥密码
```

或在 GitHub 仓库 Secrets 中配置 `RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`，CI 会自动产出签名版 Release APK。
