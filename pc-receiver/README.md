# 电脑接收程序（pc-receiver）

手机 App 选择“电脑接收程序”模式时，电脑上需要运行这个程序。它接收手机发来的键盘、鼠标/触控板、
多媒体键，并模拟成本机输入。适用于不能用蓝牙 HID 的手机（例如魅族 Flyme），任何手机都能用，不需要 root。

单个可执行文件，免安装。GitHub Actions 每次构建都会产出（artifact `pc-receiver`）：

| 文件 | 系统 |
|---|---|
| `dualkeyboard-receiver-windows-amd64.exe` | Windows 10/11（x64） |
| `dualkeyboard-receiver-windows-arm64.exe` | Windows on ARM |
| `dualkeyboard-receiver-macos` | macOS 11+（Intel 和 Apple 芯片通用） |
| `dualkeyboard-receiver-linux-amd64` / `-arm64` | Linux（X11 / Wayland） |

## 使用

1. 运行程序，窗口里会显示**本机地址**、**证书指纹**和 6 位**配对码**。
2. 手机 App：点“连接” →“改用电脑接收程序”→“搜索局域网中的电脑”（或手动输入 IP）。
3. 首次连接时输入电脑上的配对码，并核对证书指纹一致。之后手机会自动连接，不用再输码。

### 用 USB 线连接（不需要 Wi-Fi）

手机打开 USB 调试，电脑上执行：

```
adb reverse tcp:39500 tcp:39500
```

然后在 App 里选“USB 线连接”。每次重新插线后都需要再执行一次。

### 各平台注意事项

- **Windows**：第一次运行时防火墙会询问，勾选“专用网络”并允许。Windows 不允许普通程序向“以管理员身份运行”的窗口输入，需要时请右键本程序 → 以管理员身份运行。
- **macOS**：首次运行在“系统设置 → 隐私与安全性 → 辅助功能”中允许本程序（从终端运行时允许“终端”）。下载的文件被系统拦截时执行 `xattr -d com.apple.quarantine dualkeyboard-receiver-macos && chmod +x dualkeyboard-receiver-macos`。
- **Linux**：需要 `/dev/uinput` 的写权限。可以临时用 `sudo` 运行，或者添加 udev 规则后重新登录：

  ```
  echo 'KERNEL=="uinput", GROUP="input", MODE="0660", OPTIONS+="static_node=uinput"' | sudo tee /etc/udev/rules.d/60-dualkeyboard.rules
  sudo usermod -aG input $USER
  sudo modprobe uinput && sudo udevadm control --reload && sudo udevadm trigger
  ```

### 参数

```
-port 39500          监听端口（TCP 连接 + UDP 局域网发现）
-listen 127.0.0.1    监听网卡地址（默认全部网卡；仅用 USB 线时可限定本机）
-name 我的电脑        在手机上显示的名称（默认主机名）
-unpair-all          删除所有已配对的手机
```

配置保存在用户配置目录下的 `DualKeyboard/`（Windows 为 `%AppData%\DualKeyboard`）：证书 `cert.pem`/`key.pem`、已配对手机 `paired.json`。删除证书会让所有手机需要重新配对。

## 协议与安全

- TCP 39500，全程 TLS。电脑首次运行生成自签名证书，手机配对后固定该证书指纹。
- 首次配对用电脑显示的 6 位配对码（用一次即换，连错 5 次也会换），成功后电脑发给手机一个 256 位长期令牌，电脑只保存它的哈希。
- 握手后是二进制帧 `[类型][长度][负载]`，类型即 HID Report ID（1 键盘、2 鼠标、3 多媒体，0 心跳），负载与蓝牙/USB 模式的 HID 报告完全相同。
- 手机每 2 秒发心跳，电脑 8 秒收不到数据就断开，并松开所有按键，防止卡键。
- 局域网发现：手机向 UDP 39500 广播 `DMKB?1`，电脑回复名称、端口和证书指纹。

## 开发

```
cd pc-receiver
go test ./...
GOOS=windows go build -o receiver.exe .
```

macOS 版本使用 cgo（CoreGraphics），需要在 macOS 上编译。
