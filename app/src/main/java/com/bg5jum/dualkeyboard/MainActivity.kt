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
import com.bg5jum.dualkeyboard.bt.BluetoothHidTransport.State
import com.bg5jum.dualkeyboard.bt.HidService
import com.bg5jum.dualkeyboard.diag.DiagnosticsActivity
import com.bg5jum.dualkeyboard.hid.MouseButton
import com.bg5jum.dualkeyboard.input.InputController
import com.bg5jum.dualkeyboard.ui.KeyboardView
import com.bg5jum.dualkeyboard.ui.TouchpadView
import com.bg5jum.dualkeyboard.usb.UsbHidTransport
import com.bg5jum.dualkeyboard.usb.WiredMode

class MainActivity : AppCompatActivity() {

    private val bt = BluetoothHidTransport
    private val input = InputController { if (WiredMode.enabled) UsbHidTransport else bt }

    private lateinit var status: TextView
    private lateinit var pointerArea: View
    private lateinit var keyboard: View
    private var viewMode = 0 // 0 两者，1 仅键盘，2 仅触控板

    private val stateListener: (State) -> Unit = { updateStatus(it) }
    private val usbListener: (UsbHidTransport.Status) -> Unit = { updateWiredStatus(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WiredMode.load(this)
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

        findViewById<Button>(R.id.wired).setOnClickListener { setWired(!WiredMode.enabled) }
        refreshWiredButton()

        ensurePermissionsThenStart()
    }

    override fun onStart() { super.onStart(); bt.addListener(stateListener); UsbHidTransport.addListener(usbListener) }
    override fun onStop() { bt.removeListener(stateListener); UsbHidTransport.removeListener(usbListener); super.onStop() }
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
        if (WiredMode.enabled) return
        status.text = when (s) {
            State.IDLE -> "蓝牙未就绪（请打开蓝牙）"
            State.UNSUPPORTED -> "本机系统不支持蓝牙 HID"
            State.REGISTERING -> "正在初始化蓝牙…"
            State.READY -> "未连接，点“连接”选择电脑"
            State.CONNECTING -> "正在连接…"
            State.CONNECTED -> "已连接：${bt.hostName()}"
        }
    }

    // ---------- 蓝牙 ----------

    private fun ensurePermissionsThenStart() {
        if (WiredMode.enabled) { UsbHidTransport.start(this); return }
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
        if (WiredMode.enabled) { showWiredDialog(); return }
        if (bt.state == State.IDLE) HidService.start(this)
        if (bt.state == State.UNSUPPORTED) {
            Toast.makeText(this, "本机不支持蓝牙 HID，请点“检测”查看详情", Toast.LENGTH_LONG).show(); return
        }
        val devices = bt.bondedDevices()
        val items = mutableListOf("➕ 配对新电脑（让电脑搜索到本机）")
        if (bt.isConnected) items += "✖ 断开 ${bt.hostName()}"
        items += devices.map { "💻 ${it.name ?: it.address}" }
        val offset = items.size - devices.size

        AlertDialog.Builder(this)
            .setTitle("连接电脑")
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    i == 0 -> makeDiscoverable()
                    i < offset -> bt.disconnect()
                    else -> if (!bt.connect(devices[i - offset])) toast("连接请求失败，请重试")
                }
            }
            .show()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun makeDiscoverable() {
        startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120))
        toast("现在在电脑的蓝牙设置里添加设备，选择本机名称。配对后会自动连接")
    }

    // ---------- 有线（USB，需要 root） ----------

    /** 切换有线模式：有线时停止蓝牙前台服务，只用 USB；切回时恢复系统 USB 配置。 */
    private fun setWired(on: Boolean) {
        input.releaseAll()
        WiredMode.set(this, on)
        refreshWiredButton()
        if (on) {
            startService(Intent(this, HidService::class.java).setAction(HidService.ACTION_STOP))
            UsbHidTransport.start(this)
            updateWiredStatus(UsbHidTransport.status)
        } else {
            UsbHidTransport.stop(restoreUsb = true)
            ensurePermissionsThenStart()
            updateStatus(bt.state)
        }
    }

    private fun refreshWiredButton() {
        findViewById<Button>(R.id.wired).text = if (WiredMode.enabled) "有线" else "蓝牙"
    }

    private fun updateWiredStatus(s: UsbHidTransport.Status) {
        if (!WiredMode.enabled) return
        status.text = when (s) {
            UsbHidTransport.Status.Off -> "有线模式未启动，点“连接”"
            UsbHidTransport.Status.Starting -> "正在创建 USB HID（请允许 root）…"
            is UsbHidTransport.Status.Ready ->
                if (s.hostConfigured) "有线已连接，可以输入" else "有线就绪，请用数据线连接电脑"
            is UsbHidTransport.Status.Failed -> "有线失败：${s.reason}"
        }
    }

    private fun showWiredDialog() {
        AlertDialog.Builder(this)
            .setTitle("有线连接（USB）")
            .setItems(arrayOf("🔄 重新创建 USB HID", "↩ 恢复系统 USB 设置（移除 HID）", "📶 改回蓝牙模式")) { _, i ->
                when (i) {
                    0 -> { UsbHidTransport.stop(restoreUsb = false); UsbHidTransport.start(this) }
                    1 -> UsbHidTransport.stop(restoreUsb = true)
                    2 -> setWired(false)
                }
            }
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
        private val BTN = Color.parseColor("#3A3B3F")
        private val BTN_DOWN = Color.parseColor("#5A5C63")
    }
}
