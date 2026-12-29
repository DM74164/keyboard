package com.bg5jum.dualkeyboard

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.bg5jum.dualkeyboard.bt.BleHidTransport
import com.bg5jum.dualkeyboard.bt.BluetoothHidTransport
import com.bg5jum.dualkeyboard.bt.BluetoothHidTransport.State
import com.bg5jum.dualkeyboard.bt.HidService
import com.bg5jum.dualkeyboard.diag.DiagnosticsActivity
import com.bg5jum.dualkeyboard.hid.MouseButton
import com.bg5jum.dualkeyboard.input.InputController
import com.bg5jum.dualkeyboard.input.MacroRunner
import com.bg5jum.dualkeyboard.net.NetDiscovery
import com.bg5jum.dualkeyboard.net.NetTransport
import com.bg5jum.dualkeyboard.net.Pc
import com.bg5jum.dualkeyboard.net.PcStore
import com.bg5jum.dualkeyboard.net.parseHostPort
import com.bg5jum.dualkeyboard.settings.AppSettings
import com.bg5jum.dualkeyboard.settings.MacroStore
import com.bg5jum.dualkeyboard.settings.ShortcutStore
import com.bg5jum.dualkeyboard.transport.TransportMode
import com.bg5jum.dualkeyboard.ui.KeyboardView
import com.bg5jum.dualkeyboard.ui.QuickToolbarView
import com.bg5jum.dualkeyboard.ui.SettingsActivity
import com.bg5jum.dualkeyboard.ui.TouchpadView
import com.bg5jum.dualkeyboard.usb.UsbHidTransport

class MainActivity : AppCompatActivity() {

    private val bt = BluetoothHidTransport
    private val ble = BleHidTransport
    private val input = InputController { TransportMode.current.transport() }
    private val macroRunner = MacroRunner(input)

    private lateinit var status: TextView
    private lateinit var pointerArea: View
    private lateinit var touchpadView: TouchpadView
    private lateinit var toolbarContainer: FrameLayout
    private lateinit var quickToolbar: QuickToolbarView
    private lateinit var keyboardContainer: FrameLayout
    private lateinit var keyboardView: KeyboardView
    private lateinit var viewModeButton: Button
    private val mouseButtonBackgrounds = mutableListOf<GradientDrawable>()
    private var viewMode = 0 // 0 两者，1 仅键盘，2 仅触控板

    private val classicListener: (State) -> Unit = { if (TransportMode.current == TransportMode.BT_CLASSIC) updateBtStatus(it) }
    private val bleListener: (State) -> Unit = { if (TransportMode.current == TransportMode.BT_BLE) updateBtStatus(it) }
    private val netListener: (NetTransport.Status) -> Unit = { if (TransportMode.current == TransportMode.PC_RECEIVER) updateNetStatus(it) }
    private val usbListener: (UsbHidTransport.Status) -> Unit = { if (TransportMode.current == TransportMode.USB_GADGET) updateUsbStatus(it) }

    private var codeDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TransportMode.load(this)
        setContentView(R.layout.activity_main)
        applyInsets()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        status = findViewById(R.id.status)
        pointerArea = findViewById(R.id.pointerArea)
        toolbarContainer = findViewById(R.id.toolbarContainer)
        keyboardContainer = findViewById(R.id.keyboardContainer)
        viewModeButton = findViewById(R.id.viewMode)
        buildPointerArea(findViewById(R.id.pointerArea))
        quickToolbar = QuickToolbarView(this, input, macroRunner)
        toolbarContainer.addView(
            quickToolbar,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
        )
        keyboardView = KeyboardView(this, input)
        keyboardContainer.addView(
            keyboardView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
        )
        input.onReleasedAll = {
            runOnUiThread {
                keyboardView.resetPressed()
                mouseButtonBackgrounds.forEach { it.setColor(BTN) }
            }
        }

        findViewById<Button>(R.id.connect).setOnClickListener { showConnectDialog() }
        findViewById<Button>(R.id.settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.diag).setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        viewModeButton.setOnClickListener {
            applyViewMode((viewMode + 1) % 3, persist = true)
        }

        startCurrentMode()
    }

    override fun onResume() {
        super.onResume()
        applyAppSettings()
    }

    override fun onStart() {
        super.onStart()
        bt.addListener(classicListener)
        ble.addListener(bleListener)
        NetTransport.addListener(netListener)
        UsbHidTransport.addListener(usbListener)
        refreshCurrentStatus()
    }

    override fun onStop() {
        bt.removeListener(classicListener)
        ble.removeListener(bleListener)
        NetTransport.removeListener(netListener)
        UsbHidTransport.removeListener(usbListener)
        dismissCodeDialog()
        super.onStop()
    }

    override fun onPause() {
        macroRunner.cancel()
        input.releaseAll()
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        input.releaseAll()
        keyboardView.onScreenConfigChanged()
    }

    override fun onDestroy() {
        macroRunner.cancel()
        dismissCodeDialog()
        super.onDestroy()
    }

    private fun dismissCodeDialog() {
        runCatching { codeDialog?.dismiss() }
        codeDialog = null
    }

    // ---------- 界面 ----------

    private fun buildPointerArea(area: LinearLayout) {
        touchpadView = TouchpadView(this, input)
        area.addView(touchpadView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("左键" to MouseButton.LEFT, "中键" to MouseButton.MIDDLE, "右键" to MouseButton.RIGHT).forEach { (label, b) ->
            buttons.addView(
                mouseButton(label, b),
                LinearLayout.LayoutParams(0, dp(52), if (b == MouseButton.MIDDLE) 0.6f else 1f).apply {
                    setMargins(dp(3), dp(6), dp(3), 0)
                },
            )
        }
        area.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /** 鼠标按键支持按住：可一指按住左键、另一指在触控板上拖动。 */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun mouseButton(label: String, button: Int) = TextView(this).apply {
        text = label; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        val bg = rounded(BTN)
        background = bg
        mouseButtonBackgrounds += bg
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { bg.setColor(BTN_DOWN); input.buttonDown(button) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { bg.setColor(BTN); input.buttonUp(button) }
            }
            true
        }
    }

    private fun applyAppSettings() {
        val s = AppSettings.load(this)
        touchpadView.sensitivity = s.touchpadSensitivity
        touchpadView.scrollSpeed = s.scrollSpeed
        touchpadView.naturalScroll = s.naturalScroll
        touchpadView.tapToClick = s.tapToClick
        keyboardView.applySettings(s.keyboardKeyHeightDp, s.hapticFeedback, s.keyboardLayoutMode)
        quickToolbar.hapticEnabled = s.hapticFeedback
        quickToolbar.render(ShortcutStore.load(this), MacroStore.load(this))
        toolbarContainer.visibility = if (s.showToolbar) View.VISIBLE else View.GONE
        if (s.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyViewMode(s.viewMode, persist = false)
    }

    private fun applyViewMode(mode: Int, persist: Boolean) {
        viewMode = mode.coerceIn(0, 2)
        if (persist) AppSettings.saveViewMode(this, viewMode)
        pointerArea.visibility = if (viewMode == 1) View.GONE else View.VISIBLE
        keyboardContainer.visibility = if (viewMode == 2) View.GONE else View.VISIBLE
        val kbParams = keyboardContainer.layoutParams as LinearLayout.LayoutParams
        if (viewMode == 1) {
            kbParams.height = 0
            kbParams.weight = 1f
            (keyboardView.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.BOTTOM
        } else {
            kbParams.height = LinearLayout.LayoutParams.WRAP_CONTENT
            kbParams.weight = 0f
            (keyboardView.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.TOP
        }
        keyboardContainer.layoutParams = kbParams
        viewModeButton.setText(arrayOf(R.string.view_both, R.string.view_keyboard, R.string.view_touchpad)[viewMode])
    }

    // ---------- 统一模式切换 ----------

    private fun startCurrentMode() {
        when (TransportMode.current) {
            TransportMode.BT_CLASSIC, TransportMode.BT_BLE -> ensureBtPermissionsThenStart()
            TransportMode.PC_RECEIVER -> autoConnectNet()
            TransportMode.USB_GADGET -> UsbHidTransport.start(this)
        }
    }

    private fun switchMode(target: TransportMode) {
        if (TransportMode.current == target) return
        val prev = TransportMode.current
        macroRunner.cancel()
        input.releaseAll()
        dismissCodeDialog()
        TransportMode.set(this, target)

        // 停止不再使用的传输通道
        if (prev.isBluetooth && !target.isBluetooth) HidService.stop(this)
        if (prev == TransportMode.PC_RECEIVER) NetTransport.disconnect()
        if (prev == TransportMode.USB_GADGET) UsbHidTransport.stop(restoreUsb = true)

        when (target) {
            TransportMode.BT_CLASSIC, TransportMode.BT_BLE -> {
                ensureBtPermissionsThenStart()
                refreshCurrentStatus()
            }
            TransportMode.PC_RECEIVER -> {
                refreshCurrentStatus()
                if (!autoConnectNet()) showNetDialog()
            }
            TransportMode.USB_GADGET -> {
                UsbHidTransport.start(this)
                refreshCurrentStatus()
            }
        }
    }

    private fun refreshCurrentStatus() {
        when (TransportMode.current) {
            TransportMode.BT_CLASSIC -> updateBtStatus(bt.state)
            TransportMode.BT_BLE -> updateBtStatus(ble.state)
            TransportMode.PC_RECEIVER -> updateNetStatus(NetTransport.status)
            TransportMode.USB_GADGET -> updateUsbStatus(UsbHidTransport.status)
        }
    }

    private fun showModePickerDialog() {
        val modes = TransportMode.entries
        val labels = modes.map { m ->
            val mark = if (m == TransportMode.current) "✓ " else "   "
            "$mark${m.label}（${m.desc}）"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择连接方式")
            .setItems(labels) { _, i -> switchMode(modes[i]) }
            .show()
    }

    private fun showConnectDialog() {
        when (TransportMode.current) {
            TransportMode.BT_CLASSIC -> showClassicBtDialog()
            TransportMode.BT_BLE -> showBleDialog()
            TransportMode.PC_RECEIVER -> showNetDialog()
            TransportMode.USB_GADGET -> showUsbDialog()
        }
    }

    // ---------- 蓝牙（经典 HID & BLE HOGP） ----------

    private fun ensureBtPermissionsThenStart(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val perms = mutableListOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms += Manifest.permission.POST_NOTIFICATIONS
            val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), REQ_BT)
                return false
            }
        }
        HidService.start(this)
        return true
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code != REQ_BT) return
        // 通知权限可以拒绝，只要求蓝牙权限
        val notifPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null
        val btOk = perms.indices.filter { perms[it] != notifPerm }
            .all { results.getOrNull(it) == PackageManager.PERMISSION_GRANTED }
        if (btOk && TransportMode.current.isBluetooth) {
            HidService.start(this)
        } else if (!btOk && TransportMode.current.isBluetooth) {
            status.text = "需要“附近设备”权限才能使用蓝牙（可点“连接”授权或切换其他模式）"
        }
    }

    private fun updateBtStatus(s: State) {
        val isBle = TransportMode.current == TransportMode.BT_BLE
        val tag = if (isBle) "[BLE] " else ""
        val host = if (isBle) ble.hostName() else bt.hostName()
        status.text = tag + when (s) {
            State.IDLE -> "蓝牙未就绪（请打开蓝牙）"
            State.UNSUPPORTED -> if (isBle) "本机不支持 BLE 外设广播，点“连接”切换模式" else "本机系统不支持蓝牙 HID，点“连接”改用电脑接收程序或 BLE"
            State.REGISTERING -> "正在初始化蓝牙…"
            State.READY -> if (isBle) "等待电脑连接（已在广播）" else "未连接，点“连接”选择电脑"
            State.CONNECTING -> "正在连接…"
            State.CONNECTED -> "已连接：$host"
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun showClassicBtDialog() {
        if (!HidService.hasRequiredBluetoothPermissions(this)) {
            AlertDialog.Builder(this)
                .setTitle("需要蓝牙权限")
                .setMessage("使用经典蓝牙模式需要授予“附近设备”权限，或切换至无需蓝牙权限的电脑接收程序模式。")
                .setPositiveButton("授权蓝牙") { _, _ -> ensureBtPermissionsThenStart() }
                .setNeutralButton("切换连接方式") { _, _ -> showModePickerDialog() }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        if (bt.state == State.IDLE) HidService.start(this)
        if (bt.state == State.UNSUPPORTED) {
            AlertDialog.Builder(this)
                .setTitle("本机不支持经典蓝牙 HID")
                .setMessage("部分厂商 ROM 禁用了系统 HID Device，建议改用“电脑接收程序”（Wi-Fi / USB 线，稳定免 root），或尝试“低功耗蓝牙（BLE）”后备模式。")
                .setPositiveButton("改用电脑接收程序") { _, _ -> switchMode(TransportMode.PC_RECEIVER) }
                .setNeutralButton("尝试低功耗蓝牙") { _, _ -> switchMode(TransportMode.BT_BLE) }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        val devices = bt.bondedDevices()
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            "➕ 配对新电脑（让电脑搜索到本机）" to { makeDiscoverable() },
        )
        if (bt.isConnected) actions += "✖ 断开 ${bt.hostName()}" to { bt.disconnect() }
        actions += "🔀 切换连接方式（当前：经典蓝牙）" to { showModePickerDialog() }
        devices.forEach { d ->
            actions += "💻 ${d.name ?: d.address}" to {
                if (!bt.connect(d)) toast("连接请求失败，请重试")
            }
        }

        AlertDialog.Builder(this)
            .setTitle("连接电脑（经典蓝牙）")
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun showBleDialog() {
        if (!HidService.hasRequiredBluetoothPermissions(this)) {
            AlertDialog.Builder(this)
                .setTitle("需要蓝牙权限")
                .setMessage("使用低功耗蓝牙模式需要授予“附近设备”权限。")
                .setPositiveButton("授权蓝牙") { _, _ -> ensureBtPermissionsThenStart() }
                .setNeutralButton("切换连接方式") { _, _ -> showModePickerDialog() }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        if (ble.state == State.IDLE) HidService.start(this)
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            "ℹ 如何配对新电脑（BLE）" to {
                AlertDialog.Builder(this)
                    .setTitle("BLE 配对说明")
                    .setMessage(
                        "本机正在广播低功耗蓝牙 HID，无需在手机上发起搜索。\n\n" +
                            "Windows：设置 → 蓝牙和其他设备 → 添加设备 → 蓝牙，选择本机名称（${bluetoothName()}）。\n" +
                            "macOS：系统设置 → 蓝牙。\nLinux：bluetoothctl 或系统蓝牙设置。\n\n" +
                            "若连接不稳定或 30 秒断开，建议切换至“电脑接收程序”模式。",
                    )
                    .setPositiveButton("知道了", null)
                    .show()
            },
        )
        if (ble.isConnected) actions += "✖ 断开 ${ble.hostName()}" to { ble.disconnect() }
        actions += "🔀 切换连接方式（当前：低功耗蓝牙）" to { showModePickerDialog() }

        AlertDialog.Builder(this)
            .setTitle("连接电脑（低功耗蓝牙）")
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun bluetoothName(): String =
        try { getSystemService(BluetoothManager::class.java)?.adapter?.name ?: "?" } catch (_: SecurityException) { "?" }

    @android.annotation.SuppressLint("MissingPermission")
    private fun makeDiscoverable() {
        if (!HidService.hasRequiredBluetoothPermissions(this)) { ensureBtPermissionsThenStart(); return }
        startActivity(
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120),
        )
        toast("现在在电脑的蓝牙设置里添加设备，选择本机名称。配对后会自动连接")
    }

    // ---------- 电脑接收程序（Wi-Fi / USB adb） ----------

    /** 自动连接上次用过的电脑，没有则返回 false。 */
    private fun autoConnectNet(): Boolean {
        if (NetTransport.isConnected || NetTransport.status is NetTransport.Status.Connecting) return true
        val last = PcStore.last(this) ?: return false
        NetTransport.connect(this, last)
        return true
    }

    private fun updateNetStatus(s: NetTransport.Status) {
        status.text = when (s) {
            NetTransport.Status.Idle -> "电脑接收程序：未连接，点“连接”"
            is NetTransport.Status.Connecting -> "正在连接 ${s.pc.name}（${s.pc.host}）…"
            is NetTransport.Status.Connected -> "已连接：${s.pc.name}（${if (s.pc.host == USB_HOST) "USB" else "Wi-Fi"}）"
            is NetTransport.Status.NeedCode -> "等待输入配对码"
            is NetTransport.Status.Failed -> "连接失败：${s.reason}"
        }
        dismissCodeDialog()
        if (s is NetTransport.Status.NeedCode && !isFinishing && !isDestroyed) askPairCode(s.pc, s.error)
    }

    private fun showNetDialog() {
        val saved = PcStore.all(this).filter { it.token != null }
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            "🔍 搜索局域网中的电脑" to { searchPcs() },
            "⌨ 手动输入电脑 IP" to { askAddress() },
            "🔌 USB 线连接（电脑先执行 adb reverse）" to {
                NetTransport.connect(this, Pc("USB", USB_HOST, PcStore.DEFAULT_PORT))
            },
        )
        if (NetTransport.status !is NetTransport.Status.Idle) actions += "✖ 断开" to { NetTransport.disconnect() }
        saved.forEach { pc -> actions += "💻 ${pc.name}（${pc.host}）" to { NetTransport.connect(this, pc) } }
        if (saved.isNotEmpty()) actions += "🗑 忘记已配对的电脑…" to { forgetPc(saved) }
        actions += "🔀 切换连接方式（当前：电脑接收程序）" to { showModePickerDialog() }

        AlertDialog.Builder(this)
            .setTitle("电脑接收程序")
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    private fun searchPcs() {
        val dlg = AlertDialog.Builder(this).setTitle("正在搜索…").setMessage("请确认电脑上的接收程序已打开").show()
        Thread {
            val found = runCatching { NetDiscovery.search() }.getOrDefault(emptyList())
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                runCatching { dlg.dismiss() }
                if (found.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("没有找到电脑")
                        .setMessage(
                            "请确认：\n1. 电脑上已打开接收程序\n2. 手机和电脑在同一个 Wi-Fi / 局域网\n" +
                                "3. Windows 防火墙已允许接收程序（专用网络）\n\n部分路由器会拦截广播，可以手动输入电脑窗口里显示的 IP。",
                        )
                        .setPositiveButton("手动输入") { _, _ -> askAddress() }
                        .setNegativeButton("取消", null)
                        .show()
                    return@runOnUiThread
                }
                val labels = found.map { pc ->
                    val paired = pc.fp?.let { PcStore.byFp(this, it)?.token } != null
                    "💻 ${pc.name}  ${pc.host}${if (paired) "（已配对）" else ""}"
                }
                AlertDialog.Builder(this)
                    .setTitle("选择电脑")
                    .setItems(labels.toTypedArray()) { _, i -> NetTransport.connect(this, found[i]) }
                    .show()
            }
        }.start()
    }

    private fun askAddress() {
        val edit = EditText(this).apply {
            hint = "例如 192.168.1.5 或 192.168.1.5:39500"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(PcStore.all(this@MainActivity).firstOrNull { it.host != USB_HOST }?.host ?: "")
        }
        AlertDialog.Builder(this)
            .setTitle("电脑 IP 地址")
            .setMessage("在电脑接收程序的窗口里可以看到“本机地址”")
            .setView(edit)
            .setPositiveButton("连接") { _, _ ->
                val parsed = parseHostPort(edit.text.toString())
                if (parsed == null) {
                    toast("地址或端口格式无效（端口范围 1–65535）")
                } else {
                    val (host, port) = parsed
                    NetTransport.connect(this, Pc(host, host, port))
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun askPairCode(pc: Pc, error: String?) {
        val edit = EditText(this).apply {
            hint = "6 位配对码"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val msg = buildString {
            if (error != null) append("❌ ").append(error).append("\n\n")
            append("首次连接 ${pc.name}（${pc.host}），请输入电脑接收程序窗口里显示的配对码。")
            pc.shortFp?.let { append("\n\n电脑证书指纹：").append(it).append("\n请核对和电脑窗口里显示的一致。") }
        }
        codeDialog = AlertDialog.Builder(this)
            .setTitle("配对电脑")
            .setMessage(msg)
            .setView(edit)
            .setPositiveButton("配对") { _, _ -> NetTransport.connect(this, pc, edit.text.toString().trim()) }
            .setNegativeButton("取消") { _, _ -> NetTransport.disconnect() }
            .setCancelable(false)
            .show()
    }

    private fun forgetPc(saved: List<Pc>) {
        AlertDialog.Builder(this)
            .setTitle("忘记哪台电脑？")
            .setItems(saved.map { "${it.name}（${it.host}）" }.toTypedArray()) { _, i ->
                val pc = saved[i]
                val curFp = when (val cur = NetTransport.status) {
                    is NetTransport.Status.Connected -> cur.pc.fp
                    is NetTransport.Status.Connecting -> cur.pc.fp
                    is NetTransport.Status.NeedCode -> cur.pc.fp
                    is NetTransport.Status.Failed -> cur.pc?.fp
                    NetTransport.Status.Idle -> null
                }
                if (curFp != null && curFp == pc.fp) NetTransport.disconnect()
                PcStore.remove(this, pc)
                toast("已忘记 ${pc.name}。电脑端如需删除配对，运行接收程序时加参数 -unpair-all")
            }
            .show()
    }

    // ---------- 有线 USB HID（root） ----------

    private fun updateUsbStatus(s: UsbHidTransport.Status) {
        status.text = when (s) {
            UsbHidTransport.Status.Off -> "有线 USB：未启动，点“连接”"
            UsbHidTransport.Status.Starting -> "正在创建 USB HID（请允许 root）…"
            is UsbHidTransport.Status.Ready -> if (s.hostConfigured) "已连接（有线 USB HID）" else "有线 USB 就绪，请用数据线连接电脑"
            is UsbHidTransport.Status.Failed -> "有线 USB 失败：${s.reason}"
        }
    }

    private fun showUsbDialog() {
        val actions = listOf<Pair<String, () -> Unit>>(
            "🔄 重新创建 USB HID" to { UsbHidTransport.stop(restoreUsb = false); UsbHidTransport.start(this) },
            "↩ 恢复系统 USB 设置（移除 HID）" to { UsbHidTransport.stop(restoreUsb = true) },
            "🔀 切换连接方式（当前：有线 USB）" to { showModePickerDialog() },
        )
        AlertDialog.Builder(this)
            .setTitle("有线连接（USB HID）")
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    // ---------- 工具 ----------

    /** Android 15+ 强制全面屏，按系统栏和刘海留出边距。 */
    private fun applyInsets() {
        val root = findViewById<View>(R.id.root)
        val pad = root.paddingLeft
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    private fun rounded(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(8).toFloat() }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_BT = 1
        private const val USB_HOST = "127.0.0.1"
        private val BTN = Color.parseColor("#3A3B3F")
        private val BTN_DOWN = Color.parseColor("#5A5C63")
    }
}
