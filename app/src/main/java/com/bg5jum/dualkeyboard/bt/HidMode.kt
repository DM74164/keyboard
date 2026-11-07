package com.bg5jum.dualkeyboard.bt

import android.content.Context
import com.bg5jum.dualkeyboard.hid.HidTransport

/**
 * 当前使用的蓝牙方式：
 *  - 经典蓝牙 HID（系统 BluetoothHidDevice），默认
 *  - 低功耗蓝牙 HID（HOGP，App 自建 GATT 服务），系统 HID 不可用时的后备（如魅族 Flyme）
 * 选择会保存，下次启动沿用。
 */
object HidMode {
    private const val PREFS = "settings"
    private const val KEY = "ble_mode"

    var ble = false; private set

    fun load(ctx: Context) {
        ble = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }

    fun set(ctx: Context, useBle: Boolean) {
        ble = useBle
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, useBle).apply()
    }

    val transport: HidTransport get() = if (ble) BleHidTransport else BluetoothHidTransport
    val state: BluetoothHidTransport.State get() = if (ble) BleHidTransport.state else BluetoothHidTransport.state
    fun hostName(): String? = if (ble) BleHidTransport.hostName() else BluetoothHidTransport.hostName()
}
