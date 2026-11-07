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
import android.text.InputType
import android.widget.Button
import android.widget.EditText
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
import com.bg5jum.dualkeyboard.net.NetDiscovery
import com.bg5jum.dualkeyboard.net.NetMode
import com.bg5jum.dualkeyboard.net.NetTransport
import com.bg5jum.dualkeyboard.net.Pc
import com.bg5jum.dualkeyboard.net.PcStore
import com.bg5jum.dualkeyboard.ui.KeyboardView
import com.bg5jum.dualkeyboard.ui.TouchpadView

class MainActivity : AppCompatActivity() {

    private val bt = BluetoothHidTransport
    private val input = InputController { if (NetMode.enabled) NetTransport else bt }

    private lateinit var status: TextView
    private lateinit var pointerArea: View
    private lateinit var keyboard: View
    private var viewMode = 0 // 0 两者，1 仅键盘，2 仅触控板

    private val stateListener: (State) -> Unit = { updateStatus(it) }
    private val netListener: (NetTransport.Status) -> Unit = { updateNetStatus(it) }
    private var codeDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NetMode.load(this)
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

    override fun onStart() { super.onStart(); bt.addListener(stateListener); NetTransport.addListener(netListener) }
    override fun onStop() { bt.removeListener(stateListener); NetTransport.removeListener(netListener); super.onStop() }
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
        if (NetMode.enabled) return
        status.text = when (s) {
            State.IDLE -> "蓝牙未就绪（请打开蓝牙）"
            State.UNSUPPORTED -> "本机系统不支持蓝牙 HID，点“连接”改用电脑接收程序"
            State.REGISTERING -> "正在初始化蓝牙…"
            State.READY -> "未连接，点“连接”选择电脑"
            State.CONNECTING -> "正在连接…"
            State.CONNECTED -> "已连接：${bt.hostName()}"
        }
    }

    // ---------- 蓝牙 ----------

    private fun ensurePermissionsThenStart() {
        if (NetMode.enabled) { autoConnectNet(); return }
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
        if (NetMode.enabled) { showNetDialog(); return }
        if (bt.state == State.IDLE) HidService.start(this)
        if (bt.state == State.UNSUPPORTED) {
            AlertDialog.Builder(this)
                .setTitle("本机不支持蓝牙 HID")
                .setMessage("可以改用“电脑接收程序”：在电脑上运行接收程序，手机通过 Wi-Fi 或 USB 线连接。")
                .setPositiveButton("改用电脑接收程序") { _, _ -> setNetMode(true) }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        val devices = bt.bondedDevices()
        val items = mutableListOf("➕ 配对新电脑（让电脑搜索到本机）")
        if (bt.isConnected) items += "✖ 断开 ${bt.hostName()}"
        items += "🖥 改用电脑接收程序（Wi-Fi / USB 线）"
        items += devices.map { "💻 ${it.name ?: it.address}" }
        val offset = items.size - devices.size

        AlertDialog.Builder(this)
            .setTitle("连接电脑")
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    i == 0 -> makeDiscoverable()
                    i == offset - 1 -> setNetMode(true)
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

    // ---------- 电脑接收程序（Wi-Fi / USB adb） ----------

    private fun setNetMode(on: Boolean) {
        input.releaseAll()
        NetMode.set(this, on)
        if (on) {
            startService(Intent(this, HidService::class.java).setAction(HidService.ACTION_STOP))
            updateNetStatus(NetTransport.status)
            if (!autoConnectNet()) showNetDialog()
        } else {
            NetTransport.disconnect()
            ensurePermissionsThenStart()
            updateStatus(bt.state)
        }
    }

    /** 自动连接上次用过的电脑，没有则返回 false。 */
    private fun autoConnectNet(): Boolean {
        if (NetTransport.isConnected || NetTransport.status is NetTransport.Status.Connecting) return true
        val last = PcStore.last(this) ?: return false
        NetTransport.connect(this, last)
        return true
    }

    private fun updateNetStatus(s: NetTransport.Status) {
        if (!NetMode.enabled) return
        status.text = when (s) {
            NetTransport.Status.Idle -> "电脑接收程序：未连接，点“连接”"
            is NetTransport.Status.Connecting -> "正在连接 ${s.pc.name}（${s.pc.host}）…"
            is NetTransport.Status.Connected -> "已连接：${s.pc.name}（${if (s.pc.host == USB_HOST) "USB" else "Wi-Fi"}）"
            is NetTransport.Status.NeedCode -> "等待输入配对码"
            is NetTransport.Status.Failed -> "连接失败：${s.reason}"
        }
        codeDialog?.dismiss(); codeDialog = null
        if (s is NetTransport.Status.NeedCode) askPairCode(s.pc, s.error)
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
        actions += "📶 改回蓝牙模式" to { setNetMode(false) }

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
                dlg.dismiss()
                if (isFinishing) return@runOnUiThread
                if (found.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("没有找到电脑")
                        .setMessage("请确认：\n1. 电脑上已打开接收程序\n2. 手机和电脑在同一个 Wi-Fi / 局域网\n" +
                            "3. Windows 防火墙已允许接收程序（专用网络）\n\n部分路由器会拦截广播，可以手动输入电脑窗口里显示的 IP。")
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
                val text = edit.text.toString().trim()
                val host = text.substringBeforeLast(':', text)
                val port = text.substringAfterLast(':', "").toIntOrNull() ?: PcStore.DEFAULT_PORT
                if (host.isEmpty()) toast("请输入地址") else NetTransport.connect(this, Pc(host, host, port))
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
                val cur = NetTransport.status
                if (cur is NetTransport.Status.Connected && cur.pc.fp == pc.fp) NetTransport.disconnect()
                PcStore.remove(this, pc.fp)
                toast("已忘记 ${pc.name}。电脑端如需删除配对，运行接收程序时加参数 -unpair-all")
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
        private const val USB_HOST = "127.0.0.1"
        private val BTN = Color.parseColor("#3A3B3F")
        private val BTN_DOWN = Color.parseColor("#5A5C63")
    }
}
