package com.bg5jum.dualkeyboard.bt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bg5jum.dualkeyboard.MainActivity

/**
 * 前台服务。Android 的 HID Device 服务会在注册它的 App 不再处于前台
 * （重要性低于前台服务）时自动注销，例如弹出“允许被发现”对话框、切换到其他 App。
 * 保持一个 connectedDevice 类型的前台服务，注册就不会被系统收回。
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
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        HidMode.load(this)
        BtLog.i("前台服务已启动（${if (HidMode.ble) "低功耗蓝牙" else "经典蓝牙"}模式）")
        if (HidMode.ble) {
            BluetoothHidTransport.close()
            BleHidTransport.start(this)
        } else {
            BleHidTransport.close()
            BluetoothHidTransport.keepRegistered = true
            BluetoothHidTransport.start(this)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        BluetoothHidTransport.keepRegistered = false
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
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
            .setContentText("保持蓝牙键盘可用")
            .setContentIntent(open)
            .addAction(0, "退出", stop)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "hid"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.bg5jum.dualkeyboard.STOP"

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, HidService::class.java))
    }
}
