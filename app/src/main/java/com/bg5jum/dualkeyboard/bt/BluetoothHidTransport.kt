package com.bg5jum.dualkeyboard.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.bg5jum.dualkeyboard.hid.HidDescriptor
import com.bg5jum.dualkeyboard.hid.HidTransport

/**
 * 蓝牙 HID 外设：向系统注册为“键盘 + 鼠标”组合设备，电脑配对后即可接收输入。
 * 全局单例，生命周期跟随进程，避免旋转屏幕等情况重复注册。
 *
 * 调用方必须已获得 BLUETOOTH_CONNECT 权限（Android 12+）。
 */
@SuppressLint("MissingPermission")
object BluetoothHidTransport : HidTransport {

    enum class State { IDLE, UNSUPPORTED, REGISTERING, READY, CONNECTING, CONNECTED }

    private const val TAG = "BtHid"
    private val main = Handler(Looper.getMainLooper())

    private var adapter: BluetoothAdapter? = null
    private var hid: BluetoothHidDevice? = null
    var host: BluetoothDevice? = null; private set
    var state = State.IDLE; private set

    private val listeners = mutableSetOf<(State) -> Unit>()

    fun addListener(l: (State) -> Unit) { listeners += l; l(state) }
    fun removeListener(l: (State) -> Unit) { listeners -= l }

    private fun setState(s: State) {
        state = s
        main.post { listeners.toList().forEach { it(s) } }
    }

    override val isConnected get() = state == State.CONNECTED && host != null

    fun hostName(): String? = host?.let { it.name ?: it.address }

    /** 获取 HID Device 代理并注册。可重复调用。 */
    fun start(context: Context) {
        if (hid != null || state == State.REGISTERING) return
        val ctx = context.applicationContext
        val a = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (a == null) { setState(State.UNSUPPORTED); return }
        adapter = a
        setState(State.REGISTERING)
        val ok = a.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                hid = proxy as BluetoothHidDevice
                register(ctx)
            }
            override fun onServiceDisconnected(profile: Int) {
                hid = null; host = null
                setState(State.IDLE)
            }
        }, BluetoothProfile.HID_DEVICE)
        if (!ok) { setState(State.UNSUPPORTED); return }
        // 魅族等 ROM 会不响应，超时后判定为不支持
        main.postDelayed({ if (hid == null && state == State.REGISTERING) setState(State.UNSUPPORTED) }, 6000)
    }

    private fun register(ctx: Context) {
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "双模键盘", "Keyboard & Touchpad", "DualModeKeyboard",
            BluetoothHidDevice.SUBCLASS1_COMBO, HidDescriptor.DESCRIPTOR,
        )
        val ok = hid?.registerApp(sdp, null, null, ContextCompat.getMainExecutor(ctx), callback) ?: false
        Log.i(TAG, "registerApp -> $ok")
        if (!ok) setState(State.UNSUPPORTED)
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            Log.i(TAG, "appStatus registered=$registered plugged=$pluggedDevice")
            if (!registered) { host = null; setState(State.IDLE); return }
            if (state != State.CONNECTED) setState(State.READY)
            // 之前配对过的电脑，注册后自动回连
            pluggedDevice?.let { connect(it) }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, s: Int) {
            Log.i(TAG, "connection ${device.address} state=$s")
            when (s) {
                BluetoothProfile.STATE_CONNECTED -> { host = device; setState(State.CONNECTED) }
                BluetoothProfile.STATE_CONNECTING -> setState(State.CONNECTING)
                BluetoothProfile.STATE_DISCONNECTED -> if (host == null || host == device) {
                    host = null
                    setState(if (hid != null) State.READY else State.IDLE)
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val len = when (id) {
                HidDescriptor.ID_KEYBOARD -> HidDescriptor.KEYBOARD_LEN
                HidDescriptor.ID_MOUSE -> HidDescriptor.MOUSE_LEN
                HidDescriptor.ID_CONSUMER -> HidDescriptor.CONSUMER_LEN
                else -> { hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID); return }
            }
            hid?.replyReport(device, type, id, ByteArray(len))
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            // 电脑下发的 LED 状态（大写锁定等），目前只需确认
            hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice) {
            if (host == device) { host = null; setState(State.READY) }
        }
    }

    /** 已配对的设备列表（电脑需要先在系统设置里与本机配对一次）。 */
    fun bondedDevices(): List<BluetoothDevice> = adapter?.bondedDevices?.toList().orEmpty()

    fun connect(device: BluetoothDevice): Boolean {
        val h = hid ?: return false
        host?.takeIf { it != device }?.let { h.disconnect(it) }
        setState(State.CONNECTING)
        return h.connect(device).also { if (!it) setState(State.READY) }
    }

    fun disconnect() {
        host?.let { hid?.disconnect(it) }
    }

    override fun send(reportId: Byte, payload: ByteArray): Boolean {
        val d = host ?: return false
        return hid?.sendReport(d, reportId.toInt(), payload) ?: false
    }

    override fun close() {
        disconnect()
        hid?.unregisterApp()
        hid?.let { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it) }
        hid = null; host = null
        setState(State.IDLE)
    }
}
