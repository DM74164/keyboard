package com.bg5jum.dualkeyboard.transport

import android.content.Context
import com.bg5jum.dualkeyboard.bt.BleHidTransport
import com.bg5jum.dualkeyboard.bt.BluetoothHidTransport
import com.bg5jum.dualkeyboard.hid.HidTransport
import com.bg5jum.dualkeyboard.net.NetTransport
import com.bg5jum.dualkeyboard.usb.UsbHidTransport

/**
 * 统一连接模式，取代分散的 NetMode / WiredMode / HidMode 布尔开关。
 * 选择会持久化到 SharedPreferences，下次启动沿用，并兼容旧版设置迁移。
 */
enum class TransportMode(val label: String, val desc: String) {
    BT_CLASSIC("经典蓝牙", "系统蓝牙 HID（免电脑端软件）"),
    BT_BLE("低功耗蓝牙", "BLE HOGP 后备模式（免电脑端软件）"),
    PC_RECEIVER("电脑接收程序", "Wi-Fi / USB 线（adb），通用最稳定"),
    USB_GADGET("有线 USB", "configfs USB HID（需 root）");

    val isBluetooth: Boolean get() = this == BT_CLASSIC || this == BT_BLE

    fun transport(): HidTransport = when (this) {
        BT_CLASSIC -> BluetoothHidTransport
        BT_BLE -> BleHidTransport
        PC_RECEIVER -> NetTransport
        USB_GADGET -> UsbHidTransport
    }

    companion object {
        private const val PREFS = "settings"
        private const val KEY = "transport_mode"
        private const val LEGACY_NET = "net_mode"
        private const val LEGACY_WIRED = "wired_mode"
        private const val LEGACY_BLE = "ble_mode"

        @Volatile
        var current: TransportMode = BT_CLASSIC
            private set

        fun load(ctx: Context): TransportMode {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY, null)
            val mode = if (saved != null) {
                entries.firstOrNull { it.name == saved } ?: BT_CLASSIC
            } else {
                when {
                    prefs.getBoolean(LEGACY_NET, false) -> PC_RECEIVER
                    prefs.getBoolean(LEGACY_WIRED, false) -> USB_GADGET
                    prefs.getBoolean(LEGACY_BLE, false) -> BT_BLE
                    else -> BT_CLASSIC
                }
            }
            current = mode
            return mode
        }

        fun set(ctx: Context, mode: TransportMode) {
            current = mode
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY, mode.name)
                .apply()
        }
    }
}
