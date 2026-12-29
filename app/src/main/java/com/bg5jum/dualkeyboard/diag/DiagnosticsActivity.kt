package com.bg5jum.dualkeyboard.diag

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.bg5jum.dualkeyboard.R

/** 设备检测页：经典蓝牙 HID、BLE 外设、root 与 USB gadget 支持情况及运行日志。 */
class DiagnosticsActivity : AppCompatActivity() {

    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_diag)
        output = findViewById(R.id.output)

        // targetSdk 35 在 Android 15+ 上强制全面屏（edge-to-edge），
        // 内容会延伸到状态栏和刘海下面，这里按系统栏尺寸加内边距。
        val root = findViewById<android.view.View>(R.id.root)
        val pad = root.paddingLeft
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }
        findViewById<Button>(R.id.runCheck).setOnClickListener { startCheck() }
        findViewById<Button>(R.id.showLog).setOnClickListener {
            output.text = com.bg5jum.dualkeyboard.bt.BtLog.dump()
        }
    }

    private fun startCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
            return
        }
        output.text = "检测中…\n"
        DeviceCheck(this).run { line ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) output.append(line + "\n")
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == REQ_BT) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCheck()
            else output.text = "未授予“附近设备”权限，无法检测蓝牙。"
        }
    }

    companion object { private const val REQ_BT = 1 }
}
