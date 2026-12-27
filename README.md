# 双模键盘（Dual-Mode Keyboard）

把安卓手机/平板变成电脑的键盘、鼠标和触控板，支持以下连接方式：

| 模式 | 原理 | 要求 |
|---|---|---|
| 蓝牙 | Android `BluetoothHidDevice`，设备以蓝牙 HID 外设身份配对 | Android 9+，ROM 未禁用 HID Device |
| 电脑接收程序 | 电脑运行 `pc-receiver`，手机通过 Wi-Fi（或 USB 线 + `adb reverse`）用 TLS 发送 HID 报告，电脑端模拟输入 | 任何 Android 9+ 手机，无需 root；电脑端见 [pc-receiver/README.md](pc-receiver/README.md) |
| 有线 | root 后通过 configfs 创建 USB HID gadget，写入 `/dev/hidg*` | root，内核支持 `CONFIG_USB_CONFIGFS_F_HID` |

两种模式共用同一份复合 HID 报告描述符（`app/src/main/java/.../hid/HidDescriptor.kt`）：
键盘（Report ID 1）、鼠标/触控板（ID 2）、多媒体键（ID 3）。电脑端 Windows / macOS / Linux 都无需安装驱动。

测试设备：魅族 21 Pro（蓝牙）、一加 Pad 2 Pro（root，蓝牙 + 有线）。

## 计划

1. **可行性检查 + 项目骨架**（完成）：App 内“设备检测”页，`scripts/check_device.sh` 通过 adb 检测
2. **蓝牙模式**（当前）：配对、全键盘、触控板手势、鼠标按键
3. 有线模式（root）：USB gadget 创建与切换
4. 自定义快捷键、多媒体键、布局与设置，打包 APK

## 构建

每次推送 GitHub Actions 会构建 debug APK（artifact `dual-mode-keyboard-debug`）和三端电脑接收程序（artifact `pc-receiver`），在 Actions 页面下载。本地构建：

```bash
./gradlew assembleDebug
```
