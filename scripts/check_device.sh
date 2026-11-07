#!/usr/bin/env bash
# 通过 adb 在电脑上检测已连接的安卓设备（与 App 内检测相同的内容，适合没装 App 时用）。
# 用法：./scripts/check_device.sh  [-s 设备序列号]
set -u
ADB=(adb "$@")
echo "== 设备 =="
"${ADB[@]}" shell 'echo "$(getprop ro.product.manufacturer) $(getprop ro.product.model) Android $(getprop ro.build.version.release)"; uname -r'
echo "== 蓝牙 HID Device 服务 =="
"${ADB[@]}" shell 'dumpsys bluetooth_manager 2>/dev/null | grep -iE "HidDevice|HID_DEVICE" | head -5 || echo "未找到"'
echo "== root / USB gadget =="
"${ADB[@]}" shell 'su -c "id; ls /sys/class/udc; (zcat /proc/config.gz 2>/dev/null|grep -E \"F_HID\") ; ls /config/usb_gadget 2>/dev/null; getprop sys.usb.config"' 2>&1 || echo "没有 root"
