package com.bg5jum.dualkeyboard.hid

/**
 * 输入发送通道。蓝牙（BluetoothHidDevice）和有线（root 写 /dev/hidg0）
 * 分别实现这个接口，上层键盘/触控板界面只依赖它。
 */
interface HidTransport {
    val isConnected: Boolean

    /** 发送一条报告；payload 不含 Report ID。 */
    fun send(reportId: Byte, payload: ByteArray): Boolean

    fun close()
}
