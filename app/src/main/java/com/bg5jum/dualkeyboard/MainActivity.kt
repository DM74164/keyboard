package com.bg5jum.dualkeyboard

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.bg5jum.dualkeyboard.bt.BluetoothHidTransport
import com.bg5jum.dualkeyboard.bt.BleHidTransport
import com.bg5jum.dualkeyboard.bt.BluetoothHidTransport.State
import com.bg5jum.dualkeyboard.bt.HidMode
import com.bg5jum.dualkeyboard.bt.HidService
import com.bg5jum.dualkeyboard.diag.DiagnosticsActivity
import com.bg5jum.dualkeyboard.hid.MouseButton
import com.bg5jum.dualkeyboard.input.InputController
import com.bg5jum.dualkeyboard.ui.KeyboardView
import com.bg5jum.dualkeyboard.ui.TouchpadView

class MainActivity : AppCompatActivity() {

    private val bt = BluetoothHidTransport
    private val ble = BleHidTransport
    private val input = InputController { HidMode.transport }

    private lateinit var status: TextView
    private lateinit var pointerArea: View
    private lateinit var keyboard: View
    private var viewMode = 0 // 0 两者，1 仅键盘，2 仅触控板

    private val classicListener: (State) -> Unit = { s ->
        if (!HidMode.ble) {
            updateStatus(s)
            // 系统 HID Device 不可用（如魅族 Flyme）时自动改用低功耗蓝牙
            if (s == State.UNSUPPORTED) switchMode(true, auto = true)
        }
    }
    private val bleListener: (State) -> Unit = { s -> if (HidMode.ble) updateStatus(s) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HidMode.load(this)
        setContentView(R.layout.activity_main)
        applyInsets()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        status = findViewById(R.id.status)
        pointerArea = findViewById(R.id.pointerArea)
        buildPointerArea(findViewById(R.id.pointerArea))
        keyboard = KeyboardView(this, input)
        findViewById<android.widget.FrameLayout>(R.id.keyboardContainer).addView(keyboard)

        findViewById<Button>(R.id.connect).setOnClickListener { showConnectDialog() }
        findViewById<Button>(R.id.diag).setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        findViewById<Button>(R.id.viewMode).setOnClickListener { cycleViewMode(it as Button) }

        ensurePermissionsThenStart()
    }

    override fun onStart() { super.onStart(); bt.addListener(classicListener); ble.addListener(bleListener) }
    override fun onStop() { bt.removeListener(classicListener); ble.removeListener(bleListener); super.onStop() }
    override fun onPause() { input.releaseAll(); super.onPause() }

    // ---------- 界面 ----------

    private fun buildPointerArea(area: LinearLayout) {
        area.addView(TouchpadView(this, input), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("左键" to MouseButton.LEFT, "中键" to MouseButton.MIDDLE, "右键" to MouseButton.RIGHT).forEach { (label, b) ->
            buttons.addView(mouseButton(label, b), LinearLayout.LayoutParams(0, dp(52), if (b == MouseButton.MIDDLE) 0.6f else 1f).apply {
                setMargins(dp(3), dp(6), dp(3), 0)
            })
        }
        area.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /** 鼠标按键支持按住：可一指按住左键、另一指在触控板上拖动。 */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun mouseButton(label: String, button: Int) = TextView(this).apply {
        text = label; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        background = rounded(BTN)
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.background = rounded(BTN_DOWN); input.buttonDown(button) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.background = rounded(BTN); input.buttonUp(button) }
            }
            true
        }
    }

    private fun cycleViewMode(b: Button) {
        viewMode = (viewMode + 1) % 3
        pointerArea.visibility = if (viewMode == 1) View.GONE else View.VISIBLE
        keyboard.visibility = if (viewMode == 2) View.GONE else View.VISIBLE
        b.setText(arrayOf(R.string.view_both, R.string.view_keyboard, R.string.view_touchpad)[viewMode])
    }

    private fun updateStatus(s: State) {
        val tag = if (HidMode.ble) "[BLE] " else ""
        status.text = tag + when (s) {
            State.IDLE -> "蓝牙未就绪（请打开蓝牙）"
            State.UNSUPPORTED -> if (HidMode.ble) "本机不支持 BLE 外设广播" else "本机系统不支持蓝牙 HID"
            State.REGISTERING -> "正在初始化蓝牙…"
            State.READY -> if (HidMode.ble) "等待电脑连接（已在广播）" else "未连接，点“连接”选择电脑"
            State.CONNECTING -> "正在连接…"
            State.CONNECTED -> "已连接：${HidMode.hostName()}"
        }
    }

    /** 切换经典蓝牙 / 低功耗蓝牙，重启前台服务使之生效。 */
    private fun switchMode(useBle: Boolean, auto: Boolean = false) {
        if (HidMode.ble == useBle) return
        input.releaseAll()
        HidMode.set(this, useBle)
        HidService.start(this)
        updateStatus(HidMode.state)
        if (auto) toast("系统蓝牙 HID 不可用，已自动切换到低功耗蓝牙（BLE）模式")
    }

    // ---------- 蓝牙 ----------

    private fun ensurePermissionsThenStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val perms = mutableListOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms += Manifest.permission.POST_NOTIFICATIONS
            val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), REQ_BT); return }
        }
        HidService.start(this)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code != REQ_BT) return
        // 通知权限可以拒绝，只要求蓝牙权限
        val btOk = perms.indices.filter { perms[it] != Manifest.permission.POST_NOTIFICATIONS }
            .all { results.getOrNull(it) == PackageManager.PERMISSION_GRANTED }
        if (btOk) HidService.start(this) else status.text = "需要“附近设备”权限才能使用蓝牙"
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun showConnectDialog() {
        if (HidMode.ble) { showBleDialog(); return }
        if (bt.state == State.IDLE) HidService.start(this)
        val devices = if (bt.state == State.UNSUPPORTED) emptyList() else bt.bondedDevices()
        val items = mutableListOf("🔁 改用低功耗蓝牙（BLE）模式")
        if (bt.state != State.UNSUPPORTED) items += "➕ 配对新电脑（让电脑搜索到本机）"
        if (bt.isConnected) items += "✖ 断开 ${bt.hostName()}"
        items += devices.map { "💻 ${it.name ?: it.address}" }
        val offset = items.size - devices.size

        AlertDialog.Builder(this)
            .setTitle("连接电脑（经典蓝牙）")
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    i == 0 -> switchMode(true)
                    i == 1 && bt.state != State.UNSUPPORTED -> makeDiscoverable()
                    i < offset -> bt.disconnect()
                    else -> if (!bt.connect(devices[i - offset])) toast("连接请求失败，请重试")
                }
            }
            .show()
    }

    private fun showBleDialog() {
        if (ble.state == State.IDLE) HidService.start(this)
        val items = mutableListOf("➕ 配对新电脑（怎么做）")
        if (ble.isConnected) items += "✖ 断开 ${ble.hostName()}"
        items += "🔁 改回经典蓝牙模式"
        AlertDialog.Builder(this)
            .setTitle("连接电脑（低功耗蓝牙）")
            .setItems(items.toTypedArray()) { _, i ->
                when (items[i].first()) {
                    '➕' -> AlertDialog.Builder(this)
                        .setTitle("配对新电脑")
                        .setMessage(
                            "本机正在广播，不需要在手机上操作。\n\n" +
                                "Windows：设置 → 蓝牙和其他设备 → 添加设备 → 蓝牙，选择本机名称（${bluetoothName()}）。\n" +
                                "macOS：系统设置 → 蓝牙。\nLinux：bluetoothctl 或系统蓝牙设置。\n\n" +
                                "手机弹出配对请求时点“配对”。以后电脑会自动回连。\n" +
                                "如果电脑上找不到，先在电脑上删除旧的同名设备再试；查看“检测 → 蓝牙日志”。"
                        )
                        .setPositiveButton("知道了", null)
                        .show()
                    '✖' -> ble.disconnect()
                    else -> switchMode(false)
                }
            }
            .show()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun bluetoothName(): String =
        try { getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.name ?: "?" } catch (e: SecurityException) { "?" }

    @android.annotation.SuppressLint("MissingPermission")
    private fun makeDiscoverable() {
        startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120))
        toast("现在在电脑的蓝牙设置里添加设备，选择本机名称。配对后会自动连接")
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
        private val BTN = Color.parseColor("#3A3B3F")
        private val BTN_DOWN = Color.parseColor("#5A5C63")
    }
}
