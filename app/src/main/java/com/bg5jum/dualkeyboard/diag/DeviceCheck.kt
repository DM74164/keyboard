package com.bg5jum.dualkeyboard.diag

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.bg5jum.dualkeyboard.usb.RootShell
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 可行性检测：
 *  1. 系统是否提供经典蓝牙 HID Device 配置文件（部分厂商 ROM 会关闭）。
 *  2. 是否支持低功耗蓝牙（BLE）外设广播。
 *  3. 是否有 root 且内核支持 USB gadget HID（有线模式依赖它）。
 */
class DeviceCheck(context: Context) {

    private val appContext = context.applicationContext

    fun run(log: (String) -> Unit) = thread(name = "device-check", isDaemon = true) {
        log("设备：${Build.MANUFACTURER} ${Build.MODEL}，Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        log("内核：${System.getProperty("os.version")}")
        log("")
        checkBluetooth(log)
        log("")
        checkBle(log)
        log("")
        checkUsbGadget(log)
        log("")
        log("检测完成。可长按上面的文字复制，用于问题排查。")
    }

    @SuppressLint("MissingPermission")
    private fun checkBluetooth(log: (String) -> Unit) {
        log("【经典蓝牙 HID】")
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) { log("✗ 没有蓝牙适配器"); return }
        if (!adapter.isEnabled) { log("✗ 蓝牙未打开，请打开后重新检测"); return }
        log("✓ 蓝牙已打开：${adapter.name}")

        val latch = CountDownLatch(1)
        var ok = false
        val requested = adapter.getProfileProxy(appContext, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                ok = true
                adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy)
                latch.countDown()
            }
            override fun onServiceDisconnected(profile: Int) {}
        }, BluetoothProfile.HID_DEVICE)

        if (!requested) { log("✗ 系统拒绝 HID Device 配置文件请求（ROM 不支持）"); return }
        latch.await(5, TimeUnit.SECONDS)
        log(if (ok) "✓ 支持 HID Device，经典蓝牙模式可用" else "✗ 5 秒内 HID Device 服务未响应，ROM 可能禁用了该功能（可改用电脑接收程序或 BLE 模式）")
    }

    @SuppressLint("MissingPermission")
    private fun checkBle(log: (String) -> Unit) {
        log("【低功耗蓝牙 HID（BLE 后备模式）】")
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) { log("– 蓝牙未打开，跳过"); return }
        val adv = adapter.bluetoothLeAdvertiser != null
        log(
            if (adv && adapter.isMultipleAdvertisementSupported) "✓ 支持 BLE 外设广播，BLE 模式可用"
            else "✗ 不支持 BLE 外设广播（advertiser=$adv）",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            log("扩展广播：${adapter.isLeExtendedAdvertisingSupported}，2M PHY：${adapter.isLe2MPhySupported}")
        }
        val nameBytes = adapter.name?.toByteArray(Charsets.UTF_8)?.size ?: 0
        log("蓝牙名称占 $nameBytes 字节" + if (nameBytes > 29) "，超过广播上限 29，电脑上可能显示为无名设备，建议改短" else "")
    }

    private fun checkUsbGadget(log: (String) -> Unit) {
        log("【USB 有线 HID（需要 root）】")
        val id = RootShell.run("id", timeoutSec = 10)
        if (id.code != 0 || !id.out.contains("uid=0")) {
            log("– 没有 root（${id.out.trim().ifEmpty { "跳过" }}），无 root 设备可用蓝牙或电脑接收程序模式")
            return
        }
        log("✓ 已获取 root")

        val udc = RootShell.run("ls /sys/class/udc 2>/dev/null", timeoutSec = 5).out.trim()
        log(if (udc.isNotEmpty()) "✓ USB 控制器：$udc" else "✗ 找不到 /sys/class/udc")

        val cfg = RootShell.run(
            "(zcat /proc/config.gz 2>/dev/null || true) | grep -E 'CONFIG_USB_CONFIGFS_F_HID|CONFIG_USB_F_HID'",
            timeoutSec = 5,
        ).out.trim()
        log(if (cfg.isNotEmpty()) "内核配置：\n$cfg" else "– 没有 /proc/config.gz 或其中无 HID 项，改用实际创建测试")

        val gadgetRoot = RootShell.run("mount | grep -m1 configfs | awk '{print \$3}'", timeoutSec = 5).out.trim()
            .ifEmpty { "/config" }
        val gadgets = RootShell.run("ls $gadgetRoot/usb_gadget 2>/dev/null", timeoutSec = 5).out.trim()
        log("configfs：$gadgetRoot，已有 gadget：${gadgets.ifEmpty { "无" }}")

        // 在已有 gadget 下临时创建一个 hid 功能目录，成功即说明内核支持，随后立刻删除。
        val g = gadgets.lineSequence().firstOrNull()?.trim()
        if (g.isNullOrEmpty()) { log("✗ 没有可用的 USB gadget"); return }
        val probe = "$gadgetRoot/usb_gadget/$g/functions/hid.dmkprobe"
        val res = RootShell.run("mkdir $probe 2>&1 && echo OK; rmdir $probe 2>/dev/null", timeoutSec = 5).out.trim()
        log(if (res.endsWith("OK")) "✓ 内核支持 USB HID gadget，有线模式可用" else "✗ 无法创建 hid 功能：$res")
        val usbCfg = RootShell.run("getprop sys.usb.config", timeoutSec = 5).out.trim()
        if (usbCfg.isNotEmpty()) log("当前 USB 配置：$usbCfg")
    }
}
