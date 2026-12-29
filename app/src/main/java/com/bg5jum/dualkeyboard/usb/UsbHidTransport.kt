package com.bg5jum.dualkeyboard.usb

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.bg5jum.dualkeyboard.bt.BtLog
import com.bg5jum.dualkeyboard.hid.HidDescriptor
import com.bg5jum.dualkeyboard.hid.HidTransport
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 有线 USB HID：root 下为每个 /dev/hidgN 启动一个 `dd` 进程，报告经管道写入。
 * 写入在后台线程进行，拔线时 hidg 写入会阻塞，但不会卡住界面（队列满时丢弃）。
 */
object UsbHidTransport : HidTransport {

    sealed class Status {
        object Off : Status()
        object Starting : Status()
        data class Ready(val hostConfigured: Boolean) : Status()
        data class Failed(val reason: String) : Status()
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(Status) -> Unit>()
    private val lifecycleExec = Executors.newSingleThreadExecutor { r -> Thread(r, "usb-lifecycle").apply { isDaemon = true } }

    @Volatile var status: Status = Status.Off; private set
    @Volatile private var generation = 0

    private class Writer(val dev: String, val len: Int) {
        val queue = ArrayBlockingQueue<ByteArray>(64)
        @Volatile var process: Process? = null
        var thread: Thread? = null
        @Volatile var running = true
    }

    private val writers = ConcurrentHashMap<Byte, Writer>()
    @Volatile private var udc: String? = null
    @Volatile private var poller: Thread? = null

    fun addListener(l: (Status) -> Unit) { listeners += l; l(status) }
    fun removeListener(l: (Status) -> Unit) { listeners -= l }

    private fun setStatus(gen: Int, s: Status) {
        if (gen != generation || s == status) return
        status = s
        main.post {
            if (gen == generation) listeners.toList().forEach { it(s) }
        }
    }

    override val isConnected get() = status is Status.Ready && writers.isNotEmpty()

    fun start(context: Context) {
        if (status == Status.Starting || status is Status.Ready) return
        val gen = ++generation
        setStatus(gen, Status.Starting)
        val ctx = context.applicationContext
        lifecycleExec.execute {
            if (gen != generation) return@execute
            val r = UsbGadget.setup(ctx)
            BtLog.i("[USB] setup ok=${r.ok}\n${r.log}")
            if (gen != generation) {
                return@execute
            }
            if (!r.ok) {
                setStatus(gen, Status.Failed(if (r.log.contains("su")) "需要 root 授权" else "创建 USB HID 失败，详见检测 → 日志"))
                return@execute
            }
            udc = r.udc
            val ids = mapOf(
                "kbd" to (HidDescriptor.ID_KEYBOARD to HidDescriptor.KEYBOARD_LEN),
                "mouse" to (HidDescriptor.ID_MOUSE to HidDescriptor.MOUSE_LEN),
                "media" to (HidDescriptor.ID_CONSUMER to HidDescriptor.CONSUMER_LEN),
            )
            r.devices.forEach { (name, dev) ->
                val (id, len) = ids.getValue(name)
                writers[id] = Writer(dev, len).also { startWriter(it) }
            }
            if (gen != generation) {
                stopWriters()
                return@execute
            }
            setStatus(gen, Status.Ready(hostConfigured()))
            startPoller(gen)
        }
    }

    private fun spawnDd(w: Writer, fullBlock: Boolean): Process {
        val flag = if (fullBlock) " iflag=fullblock" else ""
        return ProcessBuilder("su", "-c", "exec dd of=${w.dev} bs=${w.len}$flag 2>/dev/null").start()
    }

    private fun startWriter(w: Writer) {
        w.thread = thread(name = "hidg-${w.dev}", isDaemon = true) {
            var fullBlock = true
            try {
                while (w.running && !Thread.currentThread().isInterrupted) {
                    val p = try {
                        spawnDd(w, fullBlock)
                    } catch (e: Exception) {
                        if (!w.running) break
                        BtLog.i("[USB] 启动 dd ${w.dev} 失败：${e.message}")
                        Thread.sleep(1000)
                        continue
                    }
                    try {
                        // 不支持 iflag=fullblock 的 dd 会立即退出，改用普通模式
                        if (p.waitFor(400, TimeUnit.MILLISECONDS)) {
                            if (fullBlock) { fullBlock = false; continue }
                            if (!w.running) break
                            BtLog.i("[USB] dd ${w.dev} 退出 code=${p.exitValue()}，1 秒后重试")
                            Thread.sleep(1000); continue
                        }
                        w.process = p
                        BtLog.i("[USB] ${w.dev} 写入进程已启动（fullblock=$fullBlock）")
                        val out: OutputStream = p.outputStream
                        try {
                            while (w.running) {
                                val frame = w.queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                                out.write(frame); out.flush()
                            }
                        } catch (e: Exception) {
                            if (w.running && e !is InterruptedException) BtLog.i("[USB] ${w.dev} 写入中断：${e.message}")
                        }
                    } finally {
                        if (w.process === p) w.process = null
                        p.destroy()
                    }
                }
            } catch (_: InterruptedException) {
                // stopWriters 主动中断，安静退出
            }
        }
    }

    /** 每 2 秒读取 USB 控制器状态，configured 表示电脑已识别。 */
    private fun startPoller(gen: Int) {
        poller?.interrupt()
        poller = thread(name = "usb-poll-$gen", isDaemon = true) {
            while (gen == generation && status is Status.Ready) {
                setStatus(gen, Status.Ready(hostConfigured()))
                try {
                    Thread.sleep(2000)
                } catch (_: InterruptedException) {
                    return@thread
                }
            }
        }
    }

    private fun hostConfigured(): Boolean {
        val u = udc ?: return false
        val f = File("/sys/class/udc/$u/state")
        val s = try { f.readText().trim() } catch (_: Exception) {
            RootShell.run("cat /sys/class/udc/$u/state", 5).out.trim()
        }
        return s == "configured"
    }

    override fun send(reportId: Byte, payload: ByteArray): Boolean {
        val w = writers[reportId] ?: return false
        return w.queue.offer(payload.copyOf(w.len))
    }

    private fun stopWriters() {
        val ws = writers.values.toList()
        writers.clear()
        ws.forEach { it.running = false; it.process?.destroy(); it.thread?.interrupt() }
        poller?.interrupt()
        poller = null
    }

    /** 停止写入；restoreUsb 为 true 时移除 HID 功能，恢复原 USB 配置。 */
    fun stop(restoreUsb: Boolean) {
        val gen = ++generation
        stopWriters()
        setStatus(gen, Status.Off)
        if (restoreUsb) {
            lifecycleExec.execute {
                BtLog.i("[USB] teardown\n${UsbGadget.teardown()}")
            }
        }
    }

    override fun close() = stop(restoreUsb = true)
}
