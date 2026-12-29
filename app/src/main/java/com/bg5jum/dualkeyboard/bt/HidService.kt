package com.bg5jum.dualkeyboard.bt

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bg5jum.dualkeyboard.MainActivity
import com.bg5jum.dualkeyboard.transport.TransportMode

/**
 * 蓝牙前台服务。Android 的 HID Device / BLE 外设服务会在注册它的 App 不再处于前台
 * 时被系统收回（例如弹出“允许被发现”对话框、切换到其他 App）。
 * 保持一个 connectedDevice 类型的前台服务即可维持注册与广播。
 */
class HidService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            BluetoothHidTransport.close()
            BleHidTransport.close()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val mode = TransportMode.load(this)
        if (!mode.isBluetooth || !hasRequiredBluetoothPermissions(this)) {
            BtLog.i("前台服务取消启动（mode=$mode，权限不足或非蓝牙模式）")
            stopSelf()
            return START_NOT_STICKY
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(mode), type)
        } catch (e: SecurityException) {
            BtLog.i("启动前台服务失败（权限被撤销）：${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        BtLog.i("前台服务已启动（${mode.label}）")
        if (mode == TransportMode.BT_BLE) {
            BluetoothHidTransport.close()
            BleHidTransport.start(this)
        } else {
            BleHidTransport.close()
            BluetoothHidTransport.keepRegistered = true
            BluetoothHidTransport.start(this)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        BluetoothHidTransport.close()
        BleHidTransport.close()
        super.onDestroy()
    }

    private fun buildNotification(mode: TransportMode): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "蓝牙键盘连接", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, HidService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("双模键盘运行中")
            .setContentText("保持${mode.label}可用")
            .setContentIntent(open)
            .addAction(0, "退出", stop)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "hid"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.bg5jum.dualkeyboard.STOP"

        fun hasRequiredBluetoothPermissions(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
            val required = listOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            )
            return required.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        }

        fun start(context: Context): Boolean {
            if (!hasRequiredBluetoothPermissions(context)) return false
            ContextCompat.startForegroundService(context, Intent(context, HidService::class.java))
            return true
        }

        fun stop(context: Context) {
            BluetoothHidTransport.close()
            BleHidTransport.close()
            context.stopService(Intent(context, HidService::class.java))
        }
    }
}
