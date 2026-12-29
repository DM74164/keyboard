package com.bg5jum.dualkeyboard.net

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * 局域网搜索：向 UDP 39500 广播 "DMKB?1"，电脑接收程序回复 {"app","name","port","fp"}。
 * 部分路由器开启了“AP 隔离”会拦截广播，这时需要手动输入电脑 IP。
 * 阻塞调用，请在后台线程执行。
 */
object NetDiscovery {
    private const val MAGIC = "DMKB?1"

    fun search(timeoutMs: Int = 1500): List<Pc> {
        val found = LinkedHashMap<String, Pc>()
        DatagramSocket().use { sock ->
            sock.broadcast = true
            sock.soTimeout = 300
            val data = MAGIC.toByteArray(Charsets.UTF_8)
            val targets = (broadcastAddresses() + InetAddress.getByName("255.255.255.255")).distinct()
            val deadline = System.currentTimeMillis() + timeoutMs
            var nextSend = 0L
            val buf = ByteArray(1024)
            while (System.currentTimeMillis() < deadline) {
                if (System.currentTimeMillis() >= nextSend) { // 每 500ms 重发一次，防止丢包
                    targets.forEach { runCatching { sock.send(DatagramPacket(data, data.size, it, PcStore.DEFAULT_PORT)) } }
                    nextSend = System.currentTimeMillis() + 500
                }
                val pkt = DatagramPacket(buf, buf.size)
                try { sock.receive(pkt) } catch (_: SocketTimeoutException) { continue }
                val pc = runCatching {
                    val j = JSONObject(String(pkt.data, 0, pkt.length, Charsets.UTF_8))
                    if (j.optString("app") != "dualkeyboard") null
                    else Pc(
                        j.optString("name", pkt.address.hostAddress ?: ""),
                        pkt.address.hostAddress ?: return@runCatching null,
                        j.optInt("port", PcStore.DEFAULT_PORT),
                        j.optString("fp").ifEmpty { null },
                    )
                }.getOrNull() ?: continue
                found[pc.fp ?: pc.host] = pc
            }
        }
        return found.values.toList()
    }

    private fun broadcastAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }
            .filter { it.address is Inet4Address }
            .mapNotNull { it.broadcast }
    }.getOrDefault(emptyList())
}
