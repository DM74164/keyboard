package com.bg5jum.dualkeyboard.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.bg5jum.dualkeyboard.bt.BluetoothHidTransport.State
import com.bg5jum.dualkeyboard.hid.HidDescriptor
import com.bg5jum.dualkeyboard.hid.HidTransport
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 低功耗蓝牙 HID（HID over GATT，HOGP）。
 *
 * App 自己开一个 GATT 服务器，提供 HID 服务（0x1812）、设备信息（0x180A）和电量（0x180F），
 * 并广播 0x1812。电脑在“添加蓝牙设备”里看到本机后配对，就会把它当成键盘鼠标。
 * 不依赖系统的 BluetoothHidDevice，适合系统关闭 HID Device 的 ROM 作为后备。
 */
@SuppressLint("MissingPermission")
object BleHidTransport : HidTransport {

    private val main = Handler(Looper.getMainLooper())

    private var appContext: Context? = null
    private var adapter: BluetoothAdapter? = null
    @Volatile private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertising = false
    private var advertiseWithName = true

    @Volatile var host: BluetoothDevice? = null; private set
    @Volatile var state = State.IDLE; private set

    private val listeners = mutableSetOf<(State) -> Unit>()
    fun addListener(l: (State) -> Unit) { listeners += l; l(state) }
    fun removeListener(l: (State) -> Unit) { listeners -= l }

    private fun setState(s: State) {
        state = s
        main.post { listeners.toList().forEach { it(s) } }
    }

    override val isConnected get() = state == State.CONNECTED && host != null
    fun hostName(): String? = host?.let { it.name ?: it.address }

    // ---------- GATT 数据库 ----------

    private fun uuid16(v: Int): UUID = UUID.fromString("%08x-0000-1000-8000-00805f9b34fb".format(v))

    private val SVC_HID = uuid16(0x1812)
    private val SVC_DIS = uuid16(0x180A)
    private val SVC_BATTERY = uuid16(0x180F)
    private val CH_HID_INFO = uuid16(0x2A4A)
    private val CH_REPORT_MAP = uuid16(0x2A4B)
    private val CH_HID_CONTROL = uuid16(0x2A4C)
    private val CH_REPORT = uuid16(0x2A4D)
    private val CH_PROTOCOL_MODE = uuid16(0x2A4E)
    private val CH_PNP_ID = uuid16(0x2A50)
    private val CH_MANUFACTURER = uuid16(0x2A29)
    private val CH_BATTERY_LEVEL = uuid16(0x2A19)
    private val DESC_CCCD = uuid16(0x2902)
    private val DESC_REPORT_REF = uuid16(0x2908)

    private const val REPORT_INPUT = 1
    private const val REPORT_OUTPUT = 2
    private const val MAX_CONSECUTIVE_SEND_RETRIES = 20

    /** 报告 ID -> 输入报告特征。 */
    private val inputReports = ConcurrentHashMap<Byte, BluetoothGattCharacteristic>()
    @Volatile private var batteryChar: BluetoothGattCharacteristic? = null

    /** 只读/可读写特征的值（跨 binder 与主线程访问，使用并发容器）。 */
    private val staticValues = ConcurrentHashMap<BluetoothGattCharacteristic, ByteArray>()
    private val descriptorValues = ConcurrentHashMap<BluetoothGattDescriptor, ByteArray>()
    @Volatile private var protocolMode = byteArrayOf(1) // 1 = Report Protocol

    private const val PERM_R = BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
    private const val PERM_RW = BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or
        BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED

    private fun buildHidService(): BluetoothGattService {
        val s = BluetoothGattService(SVC_HID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        inputReports.clear()

        // HID Information：bcdHID 1.11，国家码 0，标志 0x02（可被正常连接）
        s.addCharacteristic(readOnly(CH_HID_INFO, byteArrayOf(0x11, 0x01, 0x00, 0x02)))
        s.addCharacteristic(readOnly(CH_REPORT_MAP, HidDescriptor.DESCRIPTOR))
        s.addCharacteristic(BluetoothGattCharacteristic(
            CH_HID_CONTROL, BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,
        ))
        s.addCharacteristic(BluetoothGattCharacteristic(
            CH_PROTOCOL_MODE,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            PERM_RW,
        ))

        for ((id, len) in listOf(
            HidDescriptor.ID_KEYBOARD to HidDescriptor.KEYBOARD_LEN,
            HidDescriptor.ID_MOUSE to HidDescriptor.MOUSE_LEN,
            HidDescriptor.ID_CONSUMER to HidDescriptor.CONSUMER_LEN,
        )) {
            val c = BluetoothGattCharacteristic(
                CH_REPORT,
                BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                PERM_R,
            )
            c.addDescriptor(cccd())
            c.addDescriptor(reportRef(id, REPORT_INPUT))
            staticValues[c] = ByteArray(len)
            inputReports[id] = c
            s.addCharacteristic(c)
        }

        // 键盘输出报告：电脑下发大写锁定等 LED 状态
        val led = BluetoothGattCharacteristic(
            CH_REPORT,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            PERM_RW,
        )
        led.addDescriptor(reportRef(HidDescriptor.ID_KEYBOARD, REPORT_OUTPUT))
        staticValues[led] = ByteArray(1)
        s.addCharacteristic(led)
        return s
    }

    private fun buildDisService(): BluetoothGattService {
        val s = BluetoothGattService(SVC_DIS, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        s.addCharacteristic(readOnly(CH_MANUFACTURER, "DualModeKeyboard".toByteArray(Charsets.UTF_8), encrypted = false))
        // PnP ID：来源 USB(0x02)，VID 0x1D6B，PID 0x0104，版本 0x0100（小端）
        s.addCharacteristic(readOnly(
            CH_PNP_ID, byteArrayOf(0x02, 0x6B, 0x1D, 0x04, 0x01, 0x00, 0x01), encrypted = false,
        ))
        return s
    }

    private fun buildBatteryService(): BluetoothGattService {
        val s = BluetoothGattService(SVC_BATTERY, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val c = BluetoothGattCharacteristic(
            CH_BATTERY_LEVEL,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        c.addDescriptor(cccd())
        batteryChar = c
        s.addCharacteristic(c)
        return s
    }

    private fun readOnly(uuid: UUID, value: ByteArray, encrypted: Boolean = true) =
        BluetoothGattCharacteristic(
            uuid, BluetoothGattCharacteristic.PROPERTY_READ,
            if (encrypted) PERM_R else BluetoothGattCharacteristic.PERMISSION_READ,
        ).also { staticValues[it] = value }

    private fun cccd() = BluetoothGattDescriptor(
        DESC_CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
    ).also { descriptorValues[it] = byteArrayOf(0, 0) }

    private fun reportRef(id: Byte, type: Int) =
        BluetoothGattDescriptor(DESC_REPORT_REF, BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED)
            .also { descriptorValues[it] = byteArrayOf(id, type.toByte()) }

    // ---------- 启动 / 停止 ----------

    /** 打开 GATT 服务器、添加服务并开始广播。可重复调用。 */
    fun start(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        wantRunning = true
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                ctx, btStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        }
        if (server != null) { if (host == null) startAdvertising(); return }
        val bm = ctx.getSystemService(BluetoothManager::class.java)
        val a = bm?.adapter
        if (bm == null || a == null) { setState(State.UNSUPPORTED); return }
        adapter = a
        if (!a.isEnabled) { BtLog.i("BLE: 蓝牙未打开"); setState(State.IDLE); return }
        val adv = a.bluetoothLeAdvertiser
        if (adv == null || !a.isMultipleAdvertisementSupported) {
            BtLog.i("BLE: 本机不支持 BLE 外设广播")
            setState(State.UNSUPPORTED); return
        }
        advertiser = adv
        staticValues.clear()
        descriptorValues.clear()
        setState(State.REGISTERING)
        val s = bm.openGattServer(ctx, gattCallback)
        if (s == null) { BtLog.i("BLE: openGattServer 失败"); setState(State.UNSUPPORTED); return }
        server = s
        pendingServices.clear()
        pendingServices += listOf(buildHidService(), buildDisService(), buildBatteryService())
        addNextService()
    }

    /** Android 要求一次只添加一个服务，等 onServiceAdded 后再加下一个。 */
    private val pendingServices = ArrayDeque<BluetoothGattService>()

    private fun addNextService() {
        val svc = pendingServices.removeFirstOrNull()
        if (svc == null) {
            BtLog.i("BLE: GATT 服务已就绪")
            startAdvertising()
            return
        }
        val ok = server?.addService(svc) ?: false
        if (!ok) { BtLog.i("BLE: addService ${svc.uuid} 失败"); setState(State.UNSUPPORTED) }
    }

    private fun startAdvertising() {
        val adv = advertiser ?: return
        if (advertising || host != null) return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SVC_HID))
            .build()
        // 设备名放在扫描响应里；名字太长（中文名每字 3 字节）放不下时去掉名字重试
        val scanResp = AdvertiseData.Builder().setIncludeDeviceName(advertiseWithName).build()
        advertising = true
        adv.startAdvertising(settings, data, scanResp, advertiseCallback)
    }

    private fun stopAdvertising() {
        if (!advertising) return
        advertising = false
        try { advertiser?.stopAdvertising(advertiseCallback) } catch (e: Exception) { BtLog.i("BLE: stopAdvertising $e") }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            BtLog.i("BLE: 开始广播（${if (advertiseWithName) "含设备名 ${adapter?.name}" else "不含设备名"}）")
            main.post { if (host == null && server != null) setState(State.READY) }
        }

        override fun onStartFailure(errorCode: Int) {
            BtLog.i("BLE: 广播失败 code=$errorCode")
            main.post {
                advertising = false
                if (server == null) return@post
                if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED) {
                    advertising = true; setState(State.READY); return@post
                }
                if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE && advertiseWithName) {
                    BtLog.i("BLE: 设备名太长，改为不含名字广播。可在系统设置里把蓝牙名称改短（英文 ≤ 26 个字符）")
                    advertiseWithName = false
                    startAdvertising()
                    return@post
                }
                setState(State.UNSUPPORTED)
            }
        }
    }

    // ---------- GATT 回调 ----------

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            BtLog.i("BLE: 服务 ${service.uuid.toString().substring(4, 8)} 添加 status=$status")
            main.post {
                if (server == null) return@post
                if (status == BluetoothGatt.GATT_SUCCESS) addNextService()
                else setState(State.UNSUPPORTED)
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            BtLog.i("BLE: ${device.address} status=$status state=$newState bond=${device.bondState}")
            main.post {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        if (host != null && host != device) return@post
                        host = device
                        resetQueue()
                        stopAdvertising()
                        // 让本 App 占用这条链路，否则系统可能在空闲时断开
                        BtLog.i("BLE: hold connect -> ${server?.connect(device, false)}")
                        setState(State.CONNECTED)
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> if (host == null || host == device) {
                        host = null
                        resetQueue()
                        if (server != null) { setState(State.READY); startAdvertising() } else setState(State.IDLE)
                    }
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, ch: BluetoothGattCharacteristic,
        ) {
            guard(device, requestId, "读 ${name(ch)} off=$offset") {
                val value = when {
                    ch.uuid == CH_PROTOCOL_MODE -> protocolMode
                    ch == batteryChar -> byteArrayOf(batteryLevel().toByte())
                    else -> staticValues[ch]
                }
                respondRead(device, requestId, offset, value, ch.uuid)
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, d: BluetoothGattDescriptor,
        ) {
            guard(device, requestId, "读描述符 ${d.uuid.toString().substring(4, 8)}@${name(d.characteristic)} off=$offset") {
                val value = descriptorValues[d] ?: if (d.uuid == DESC_CCCD) byteArrayOf(0, 0) else null
                respondRead(device, requestId, offset, value, d.uuid)
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, ch: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            guard(device, requestId, "写 ${name(ch)} prep=$preparedWrite resp=$responseNeeded data=${value?.hex()}") {
                val v = value ?: ByteArray(0)
                if (ch.uuid == CH_PROTOCOL_MODE && v.isNotEmpty()) protocolMode = byteArrayOf(v[0])
                else if (ch.uuid == CH_REPORT && v.isNotEmpty()) staticValues[ch] = v.copyOf()
                if (responseNeeded) ok(device, requestId, offset, v)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, d: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            guard(device, requestId, "写描述符 ${d.uuid.toString().substring(4, 8)}@${name(d.characteristic)} data=${value?.hex()}") {
                val v = value ?: ByteArray(0)
                if (d.uuid == DESC_CCCD && v.size >= 2) descriptorValues[d] = v.copyOf()
                if (responseNeeded) ok(device, requestId, offset, v)
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            main.post {
                notifyBusy = false
                consecutiveRetries = 0
                pump()
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) { BtLog.i("BLE: MTU=$mtu") }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
            guard(device, requestId, "executeWrite $execute") { ok(device, requestId, 0, null) }
        }

        override fun onPhyUpdate(device: BluetoothDevice, txPhy: Int, rxPhy: Int, status: Int) {
            BtLog.i("BLE: PHY tx=$txPhy rx=$rxPhy status=$status")
        }
    }

    /** 记录每个请求；处理中出异常也一定回复，否则电脑会等 30 秒超时后断开。 */
    private inline fun guard(device: BluetoothDevice, requestId: Int, what: String, block: () -> Unit) {
        BtLog.i("BLE: #$requestId $what")
        try { block() } catch (e: Throwable) {
            BtLog.i("BLE: #$requestId 处理异常 $e")
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null)
        }
    }

    private fun ok(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray?) {
        val r = server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
        if (r != true) BtLog.i("BLE: #$requestId sendResponse -> $r")
    }

    private fun name(c: BluetoothGattCharacteristic?): String = when {
        c == null -> "?"
        c.uuid == CH_REPORT -> descriptorValuesFor(c) + if (inputReports.containsValue(c)) "" else "(LED)"
        else -> c.uuid.toString().substring(4, 8)
    }

    private fun descriptorValuesFor(c: BluetoothGattCharacteristic?): String = when {
        c == null -> "?"
        c == batteryChar -> "电量"
        else -> inputReports.entries.firstOrNull { it.value == c }?.let { "报告${it.key}" } ?: c.uuid.toString().substring(4, 8)
    }

    private fun respondRead(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray?, uuid: UUID) {
        val s = server ?: return
        when {
            value == null -> {
                BtLog.i("BLE: 未知读请求 $uuid")
                s.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
            }
            offset > value.size -> s.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
            else -> ok(device, requestId, offset, value.copyOfRange(offset, value.size))
        }
    }

    private fun batteryLevel(): Int =
        appContext?.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } ?: 100

    // ---------- 发送队列 ----------
    // 一次只发一条通知，等 onNotificationSent 后再发下一条；连续的鼠标移动会合并，避免积压。

    private class Pending(val id: Byte, val data: ByteArray)

    private val queue = ArrayDeque<Pending>()
    private var notifyBusy = false
    private var sendFailures = 0
    private var consecutiveRetries = 0
    private val unstick = Runnable { if (notifyBusy) { notifyBusy = false; pump() } }

    private fun resetQueue() {
        queue.clear()
        notifyBusy = false
        consecutiveRetries = 0
        main.removeCallbacks(unstick)
    }

    override fun send(reportId: Byte, payload: ByteArray): Boolean {
        if (host == null) return false
        if (Looper.myLooper() != Looper.getMainLooper()) {
            val copy = payload.copyOf()
            main.post { send(reportId, copy) }
            return true
        }
        val last = queue.lastOrNull()
        if (reportId == HidDescriptor.ID_MOUSE && last != null && last.id == HidDescriptor.ID_MOUSE &&
            canMerge(last.data, payload)
        ) {
            last.data[1] = (last.data[1] + payload[1]).toByte()
            last.data[2] = (last.data[2] + payload[2]).toByte()
        } else {
            if (queue.size >= 64) queue.removeFirst()
            queue.addLast(Pending(reportId, payload.copyOf()))
        }
        pump()
        return true
    }

    /** 两帧都只有位移（按键相同、无滚动）且相加不溢出时可以合并。 */
    private fun canMerge(a: ByteArray, b: ByteArray): Boolean =
        a.size >= 5 && b.size >= 5 &&
            a[0] == b[0] && a[3].toInt() == 0 && a[4].toInt() == 0 && b[3].toInt() == 0 && b[4].toInt() == 0 &&
            (a[1] + b[1]) in -127..127 && (a[2] + b[2]) in -127..127

    @Suppress("DEPRECATION")
    private fun pump() {
        if (notifyBusy) return
        val d = host ?: return
        val s = server ?: return
        val p = queue.removeFirstOrNull() ?: return
        val ch = inputReports[p.id] ?: return pump()
        staticValues[ch] = p.data
        val ok = try {
            if (Build.VERSION.SDK_INT >= 33) {
                s.notifyCharacteristicChanged(d, ch, false, p.data) == BluetoothStatusCodes.SUCCESS
            } else {
                ch.value = p.data
                s.notifyCharacteristicChanged(d, ch, false)
            }
        } catch (e: Exception) {
            // 蓝牙被关闭或系统蓝牙进程重启时会抛 DeadObjectException
            BtLog.i("BLE: 发送异常 $e，重置")
            teardown()
            return
        }
        if (ok) {
            notifyBusy = true
            consecutiveRetries = 0
            main.removeCallbacks(unstick)
            main.postDelayed(unstick, 150)
        } else {
            sendFailures++
            consecutiveRetries++
            if (sendFailures == 1 || sendFailures % 50 == 0) BtLog.i("BLE: 通知发送失败（累计 $sendFailures 次）id=${p.id}")
            if (consecutiveRetries <= MAX_CONSECUTIVE_SEND_RETRIES) {
                // 协议栈忙：放回队首，稍后重试
                queue.addFirst(p)
                main.removeCallbacks(unstick)
                notifyBusy = true
                main.postDelayed(unstick, 10)
            } else {
                // 持续失败（如主机尚未订阅 CCCD 或链路异常），丢弃本帧避免死循环
                consecutiveRetries = 0
                if (queue.isNotEmpty()) {
                    main.removeCallbacks(unstick)
                    notifyBusy = true
                    main.postDelayed(unstick, 50)
                }
            }
        }
    }

    fun disconnect() {
        try { host?.let { server?.cancelConnection(it) } } catch (e: Exception) { BtLog.i("BLE: disconnect $e") }
    }

    override fun close() {
        wantRunning = false
        teardown()
    }

    /** 释放 GATT 服务器和广播；蓝牙关闭时也走这里，此时系统接口可能已失效，全部容错。 */
    private fun teardown() {
        try { stopAdvertising() } catch (_: Exception) { advertising = false }
        disconnect()
        resetQueue()
        try { server?.close() } catch (e: Exception) { BtLog.i("BLE: close $e") }
        server = null; host = null; advertiser = null
        advertiseWithName = true
        setState(State.IDLE)
    }

    /** 服务应当运行（前台服务已启动且处于 BLE 模式）。蓝牙重新打开时据此自动恢复。 */
    private var wantRunning = false
    private var receiverRegistered = false

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> if (server != null) {
                    BtLog.i("BLE: 蓝牙已关闭")
                    teardown()
                }
                BluetoothAdapter.STATE_ON -> if (wantRunning && server == null) {
                    BtLog.i("BLE: 蓝牙已打开，重新启动")
                    appContext?.let { start(it) }
                }
            }
        }
    }

    private fun ByteArray.hex() = joinToString(" ") { "%02x".format(it) }
}
