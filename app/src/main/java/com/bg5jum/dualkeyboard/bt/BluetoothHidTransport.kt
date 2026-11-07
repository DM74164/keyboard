package com.bg5jum.dualkeyboard.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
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

    private val main = Handler(Looper.getMainLooper())

    private var adapter: BluetoothAdapter? = null
    private var hid: BluetoothHidDevice? = null
    var host: BluetoothDevice? = null; private set
    var state = State.IDLE; private set

    /** 用户选择的电脑；意外断开时自动重连它。 */
    private var wanted: BluetoothDevice? = null
    private var retries = 0
    private var userDisconnect = false
    private var sendFailures = 0
    private var registered = false
    private var appContext: Context? = null
    private var reRegisterCount = 0

    /** 前台服务运行期间为 true：被系统注销后自动重新注册。 */
    var keepRegistered = false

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
        val ctx = context.applicationContext
        appContext = ctx
        if (hid != null) { if (!registered) register(ctx); return }
        if (state == State.REGISTERING) return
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
        BtLog.i("getProfileProxy -> $ok")
        if (!ok) { setState(State.UNSUPPORTED); return }
        // 魅族等 ROM 会不响应，超时后判定为不支持
        main.postDelayed({ if (hid == null && state == State.REGISTERING) setState(State.UNSUPPORTED) }, 6000)
    }

    private fun register(ctx: Context) {
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "双模键盘", "Keyboard & Touchpad", "DualModeKeyboard",
            BluetoothHidDevice.SUBCLASS1_COMBO, HidDescriptor.DESCRIPTOR,
        )
        // 输出 QoS：部分电脑在没有 QoS 参数时连接不稳定
        val qos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT, 800, 9, 0, 11250,
            BluetoothHidDeviceAppQosSettings.MAX,
        )
        val ok = hid?.registerApp(sdp, null, qos, ContextCompat.getMainExecutor(ctx), callback) ?: false
        BtLog.i("registerApp -> $ok")
        if (!ok) setState(State.UNSUPPORTED)
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            BtLog.i("appStatus registered=$registered plugged=${pluggedDevice?.address}")
            this@BluetoothHidTransport.registered = registered
            if (!registered) {
                host = null; setState(State.IDLE)
                // 系统会在 App 失去前台时注销 HID；前台服务运行时立即重新注册
                if (keepRegistered && reRegisterCount < 5) {
                    reRegisterCount++
                    BtLog.i("被系统注销，第 $reRegisterCount 次重新注册")
                    main.postDelayed({ appContext?.let { if (!this@BluetoothHidTransport.registered) register(it) } }, 500)
                }
                return
            }
            reRegisterCount = 0
            if (state != State.CONNECTED) setState(State.READY)
            // 之前配对过的电脑，注册后自动回连
            pluggedDevice?.let { connect(it) }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, s: Int) {
            BtLog.i("connection ${device.address} state=${stateName(s)}")
            when (s) {
                BluetoothProfile.STATE_CONNECTED -> {
                    host = device; wanted = device; retries = 0; sendFailures = 0
                    setState(State.CONNECTED)
                }
                BluetoothProfile.STATE_CONNECTING -> setState(State.CONNECTING)
                BluetoothProfile.STATE_DISCONNECTED -> if (host == null || host == device) {
                    host = null
                    setState(if (hid != null) State.READY else State.IDLE)
                    maybeReconnect(device)
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            BtLog.i("getReport type=$type id=$id size=$bufferSize")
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
            BtLog.i("setReport type=$type id=$id data=${data.hex()}")
            hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
        }

        override fun onSetProtocol(device: BluetoothDevice, protocol: Byte) {
            BtLog.i("setProtocol ${if (protocol.toInt() == 0) "BOOT" else "REPORT"}")
        }

        override fun onInterruptData(device: BluetoothDevice, reportId: Byte, data: ByteArray) {
            BtLog.i("interruptData id=$reportId data=${data.hex()}")
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice) {
            BtLog.i("virtualCableUnplug ${device.address}")
            if (host == device) { host = null; setState(State.READY) }
        }
    }

    /** 已配对的设备列表（电脑需要先在系统设置里与本机配对一次）。 */
    fun bondedDevices(): List<BluetoothDevice> = adapter?.bondedDevices?.toList().orEmpty()

    fun connect(device: BluetoothDevice): Boolean {
        val h = hid ?: return false
        host?.takeIf { it != device }?.let { h.disconnect(it) }
        wanted = device; userDisconnect = false; retries = 0
        setState(State.CONNECTING)
        return h.connect(device).also {
            BtLog.i("connect ${device.address} -> $it")
            if (!it) setState(State.READY)
        }
    }

    fun disconnect() {
        userDisconnect = true; wanted = null
        host?.let { hid?.disconnect(it) }
    }

    /** 非用户主动断开时，最多重连 3 次（间隔 1s、2s、4s）。 */
    private fun maybeReconnect(device: BluetoothDevice) {
        if (userDisconnect || wanted != device || retries >= 3) {
            if (retries >= 3) BtLog.i("重连 3 次失败，停止")
            return
        }
        val delay = 1000L shl retries
        retries++
        BtLog.i("意外断开，${delay}ms 后第 $retries 次重连")
        main.postDelayed({
            if (host == null && wanted == device) {
                val ok = hid?.connect(device) ?: false
                BtLog.i("reconnect -> $ok")
                if (ok) setState(State.CONNECTING)
            }
        }, delay)
    }

    private fun stateName(s: Int) = when (s) {
        BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
        BluetoothProfile.STATE_CONNECTING -> "CONNECTING"
        BluetoothProfile.STATE_DISCONNECTING -> "DISCONNECTING"
        BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
        else -> s.toString()
    }

    private fun ByteArray.hex() = joinToString(" ") { "%02x".format(it) }

    override fun send(reportId: Byte, payload: ByteArray): Boolean {
        val d = host ?: return false
        val ok = hid?.sendReport(d, reportId.toInt(), payload) ?: false
        if (!ok) {
            sendFailures++
            if (sendFailures == 1 || sendFailures % 50 == 0) BtLog.i("sendReport 失败（累计 $sendFailures 次）id=$reportId")
        }
        return ok
    }

    override fun close() {
        disconnect()
        keepRegistered = false
        hid?.unregisterApp()
        hid?.let { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it) }
        hid = null; host = null; registered = false
        setState(State.IDLE)
    }
}
