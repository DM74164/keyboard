package com.bg5jum.dualkeyboard.net

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.bg5jum.dualkeyboard.hid.HidTransport
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * “电脑接收程序”模式：通过 TLS/TCP 把 HID 报告发给电脑上的接收程序。
 * 报告内容与蓝牙/USB 模式完全相同，协议见 pc-receiver/server.go。
 *
 * 安全：电脑使用自签名证书，首次配对输入电脑上显示的 6 位配对码，
 * 之后用电脑发的长期令牌登录，并固定证书指纹（证书变了会拒绝连接）。
 */
object NetTransport : HidTransport {

    sealed class Status {
        object Idle : Status()
        data class Connecting(val pc: Pc) : Status()
        data class Connected(val pc: Pc) : Status()
        /** 需要输入配对码；error 为上一次的错误（例如配对码错误）。 */
        data class NeedCode(val pc: Pc, val error: String?) : Status()
        data class Failed(val pc: Pc?, val reason: String) : Status()
    }

    private const val PING = 0
    private const val PING_INTERVAL_MS = 2000L
    private const val TIMEOUT_MS = 8000

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(Status) -> Unit>()

    @Volatile var status: Status = Status.Idle; private set

    @Volatile private var generation = 0
    @Volatile private var socket: Socket? = null
    private val queue = LinkedBlockingQueue<ByteArray>(1024)

    fun addListener(l: (Status) -> Unit) { listeners += l; l(status) }
    fun removeListener(l: (Status) -> Unit) { listeners -= l }

    private fun setStatus(gen: Int, s: Status) {
        if (gen != generation) return
        status = s
        main.post { listeners.toList().forEach { it(s) } }
    }

    override val isConnected get() = status is Status.Connected

    override fun send(reportId: Byte, payload: ByteArray): Boolean {
        if (!isConnected) return false
        val frame = ByteArray(2 + payload.size)
        frame[0] = reportId; frame[1] = payload.size.toByte()
        payload.copyInto(frame, 2)
        return queue.offer(frame)
    }

    /** 连接电脑；code 为首次配对时用户输入的配对码。意外断线会自动重连。 */
    fun connect(context: Context, pc: Pc, code: String? = null) {
        val ctx = context.applicationContext
        val gen = ++generation
        closeSocket()
        queue.clear()
        Thread({ runLoop(ctx, gen, pc, code) }, "net-hid").start()
    }

    fun disconnect() {
        generation++
        closeSocket()
        queue.clear()
        status = Status.Idle
        main.post { listeners.toList().forEach { it(Status.Idle) } }
    }

    override fun close() = disconnect()

    private fun closeSocket() {
        runCatching { socket?.close() }
        socket = null
    }

    private fun runLoop(ctx: Context, gen: Int, start: Pc, firstCode: String?) {
        var pc = start
        var code = firstCode
        var everConnected = false
        var retry = 0
        while (gen == generation) {
            setStatus(gen, Status.Connecting(pc))
            val result = runCatching { session(ctx, gen, pc, code) }
            code = null // 配对码只用一次
            if (gen != generation) return
            val r = result.getOrElse { e -> Outcome.Error(describe(e)) }
            when (r) {
                is Outcome.Ended -> { everConnected = true; pc = r.pc; retry = 0 }
                is Outcome.NeedCode -> { setStatus(gen, Status.NeedCode(r.pc, r.error)); return }
                is Outcome.Fatal -> { setStatus(gen, Status.Failed(pc, r.reason)); return }
                is Outcome.Error -> {
                    if (!everConnected) { setStatus(gen, Status.Failed(pc, r.reason)); return }
                    setStatus(gen, Status.Failed(pc, "${r.reason}，正在重连…"))
                    retry++
                }
            }
            Thread.sleep(if (retry <= 1) 500L else 2000L)
        }
    }

    private sealed class Outcome {
        /** 连接成功后断开（会自动重连）。 */
        data class Ended(val pc: Pc) : Outcome()
        data class NeedCode(val pc: Pc, val error: String?) : Outcome()
        data class Fatal(val reason: String) : Outcome()
        data class Error(val reason: String) : Outcome()
    }

    private fun session(ctx: Context, gen: Int, target: Pc, code: String?): Outcome {
        var serverFp: String? = null
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                throw CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val fp = sha256(chain[0].encoded)
                // 用户点的是已配对电脑：证书必须一致，否则可能是别的设备冒充
                if (target.token != null && target.fp != null && target.fp != fp) {
                    serverFp = fp
                    throw CertificateException("pin")
                }
                serverFp = fp
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }

        val raw = Socket()
        socket = raw
        try {
            raw.tcpNoDelay = true
            raw.connect(InetSocketAddress(target.host, target.port), 5000)
            raw.soTimeout = TIMEOUT_MS
            val s = tls.socketFactory.createSocket(raw, target.host, target.port, true) as SSLSocket
            socket = s
            try {
                s.startHandshake()
            } catch (e: Exception) {
                if (target.fp != null && serverFp != null && serverFp != target.fp) {
                    return Outcome.Fatal("电脑证书和配对时不一致（${shortFingerprint(serverFp!!)}），" +
                        "如果重装过接收程序，请忘记这台电脑后重新配对")
                }
                throw e
            }
            val fp = serverFp ?: return Outcome.Fatal("无法读取电脑证书")
            // 按证书指纹找令牌：IP 变了、改用 USB 线（127.0.0.1）都能自动登录
            val saved = PcStore.byFp(ctx, fp)
            val pc = target.copy(fp = fp, token = saved?.token, name = saved?.name ?: target.name)

            val hello = JSONObject().put("v", 1).put("id", PcStore.phoneId(ctx)).put("device", PcStore.deviceName(ctx))
            when {
                code != null -> hello.put("code", code)
                pc.token != null -> hello.put("token", pc.token)
            }
            val out = BufferedOutputStream(s.outputStream)
            out.write((hello.toString() + "\n").toByteArray()); out.flush()
            val input = s.inputStream
            val reply = JSONObject(readLine(input))
            if (!reply.optBoolean("ok")) {
                val err = reply.optString("error", "电脑拒绝连接")
                return if (reply.optBoolean("need_code")) {
                    if (pc.token != null) PcStore.save(ctx, pc.copy(token = null)) // 电脑上删除了配对
                    Outcome.NeedCode(pc.copy(token = null), if (code != null) err else null)
                } else Outcome.Fatal(err)
            }
            val connected = pc.copy(
                name = reply.optString("name").ifEmpty { pc.name },
                token = reply.optString("token").ifEmpty { pc.token },
            )
            PcStore.save(ctx, connected)
            queue.clear()
            setStatus(gen, Status.Connected(connected))

            // 读线程：接收心跳回复，检测断线
            val reader = Thread({
                runCatching { while (true) { if (input.read() < 0) break } }
                runCatching { s.close() } // 只关闭本次连接，不影响之后的新连接
            }, "net-hid-read").apply { isDaemon = true; start() }

            try {
                while (gen == generation) {
                    val first = queue.poll(PING_INTERVAL_MS, TimeUnit.MILLISECONDS)
                    if (first == null) {
                        out.write(byteArrayOf(PING.toByte(), 0))
                    } else {
                        out.write(first)
                        while (true) out.write(queue.poll() ?: break) // 合并发送，减少延迟
                    }
                    out.flush()
                }
            } catch (_: Exception) {
            } finally {
                reader.interrupt()
            }
            return Outcome.Ended(connected)
        } finally {
            runCatching { raw.close() }
        }
    }

    private fun readLine(input: InputStream): String {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException()
            if (b == '\n'.code) break
            bytes.write(b)
            if (bytes.size() > 4096) throw EOFException()
        }
        return bytes.toString("UTF-8")
    }

    private fun describe(e: Throwable): String = when (e) {
        is java.net.ConnectException -> "连不上电脑，请确认接收程序已打开、在同一网络、防火墙已允许"
        is java.net.SocketTimeoutException -> "连接超时"
        is java.net.UnknownHostException -> "地址无效"
        is java.net.NoRouteToHostException -> "找不到电脑（网络不通）"
        is EOFException -> "连接被电脑关闭"
        is javax.net.ssl.SSLException -> "加密连接失败：${e.message}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun sha256(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
