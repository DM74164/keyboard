package com.bg5jum.dualkeyboard.usb

import android.content.Context
import com.bg5jum.dualkeyboard.hid.HidDescriptor
import java.io.File

/**
 * 通过 configfs 在系统现有的 USB gadget 上追加三个 HID 功能：
 *   hid.kbd（键盘 8 字节）、hid.mouse（鼠标 5 字节）、hid.media（多媒体 2 字节）。
 * 与系统已有的 adb 等功能共存，电脑看到的是一个复合 USB 设备，无需驱动。
 */
object UsbGadget {

    data class Fn(val name: String, val protocol: Int, val subclass: Int, val length: Int, val desc: ByteArray)

    val FUNCTIONS = listOf(
        Fn("kbd", 1, 1, HidDescriptor.KEYBOARD_LEN, HidDescriptor.USB_KEYBOARD),
        Fn("mouse", 2, 0, HidDescriptor.MOUSE_LEN, HidDescriptor.USB_MOUSE),
        Fn("media", 0, 0, HidDescriptor.CONSUMER_LEN, HidDescriptor.USB_CONSUMER),
    )

    data class SetupResult(val ok: Boolean, val devices: Map<String, String>, val udc: String?, val log: String)

    private const val FIND_GADGET = """
CFG=${'$'}(mount | grep -m1 configfs | awk '{print ${'$'}3}'); [ -z "${'$'}CFG" ] && CFG=/config
G=""
for g in ${'$'}CFG/usb_gadget/*; do [ -n "${'$'}(cat ${'$'}g/UDC 2>/dev/null)" ] && { G=${'$'}g; break; }; done
[ -z "${'$'}G" ] && G=${'$'}(ls -d ${'$'}CFG/usb_gadget/* 2>/dev/null | head -1)
[ -z "${'$'}G" ] && { echo "ERR 找不到 USB gadget"; exit 1; }
C=${'$'}(ls -d ${'$'}G/configs/* | head -1)
UDC=${'$'}(cat ${'$'}G/UDC 2>/dev/null); [ -z "${'$'}UDC" ] && UDC=${'$'}(ls /sys/class/udc | head -1)
echo "GADGET ${'$'}G"; echo "CONFIG ${'$'}C"; echo "UDC ${'$'}UDC"
"""

    /** 创建并绑定 HID 功能，返回每个功能对应的 /dev/hidgN。 */
    fun setup(context: Context): SetupResult {
        val dir = File(context.cacheDir, "hid").apply { mkdirs() }
        FUNCTIONS.forEach { File(dir, "${it.name}.bin").writeBytes(it.desc) }

        val sb = StringBuilder(FIND_GADGET)
        sb.append("echo '' > \$G/UDC 2>/dev/null; sleep 0.3\n")
        FUNCTIONS.forEach { f ->
            val fn = "\$G/functions/hid.${f.name}"
            sb.append(
                """
[ -e ${'$'}C/hid.${f.name} ] && rm ${'$'}C/hid.${f.name}
[ -d $fn ] || mkdir $fn || echo "ERR 无法创建 hid.${f.name}"
echo ${f.protocol} > $fn/protocol
echo ${f.subclass} > $fn/subclass
echo ${f.length} > $fn/report_length
cat ${dir.absolutePath}/${f.name}.bin > $fn/report_desc
ln -s $fn ${'$'}C/hid.${f.name} || echo "ERR 无法链接 hid.${f.name}"
"""
            )
        }
        sb.append("echo \$UDC > \$G/UDC || echo \"ERR 无法绑定 UDC\"\nsleep 1\n")
        FUNCTIONS.forEach { f ->
            sb.append(
                """
d=${'$'}(cat ${'$'}G/functions/hid.${f.name}/dev 2>/dev/null)
for h in /sys/class/hidg/*; do [ -e "${'$'}h/dev" ] || continue; [ "${'$'}(cat ${'$'}h/dev)" = "${'$'}d" ] && echo "DEV ${f.name} /dev/${'$'}(basename ${'$'}h)"; done
"""
            )
        }
        sb.append("echo \"STATE \$(cat /sys/class/udc/\$UDC/state 2>/dev/null)\"\n")

        val r = RootShell.run(sb.toString())
        val devices = r.out.lineSequence().filter { it.startsWith("DEV ") }
            .map { it.split(" ") }.filter { it.size == 3 }.associate { it[1] to it[2] }
        val udc = r.out.lineSequence().firstOrNull { it.startsWith("UDC ") }?.removePrefix("UDC ")?.trim()
        val ok = devices.size == FUNCTIONS.size && !r.out.contains("ERR")
        return SetupResult(ok, devices, udc, r.out.trim())
    }

    /** 移除 HID 功能，恢复系统原来的 USB 配置。 */
    fun teardown(): String {
        val sb = StringBuilder(FIND_GADGET)
        sb.append("echo '' > \$G/UDC 2>/dev/null; sleep 0.3\n")
        FUNCTIONS.forEach { f ->
            sb.append("rm \$C/hid.${f.name} 2>/dev/null; rmdir \$G/functions/hid.${f.name} 2>/dev/null\n")
        }
        sb.append("echo \$UDC > \$G/UDC\necho DONE\n")
        return RootShell.run(sb.toString()).out.trim()
    }
}
