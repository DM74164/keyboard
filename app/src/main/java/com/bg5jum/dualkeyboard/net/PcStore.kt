package com.bg5jum.dualkeyboard.net

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 一台电脑：fp 是电脑证书的 SHA-256，作为它的身份；token 是配对后电脑发的长期令牌。 */
data class Pc(
    val name: String,
    val host: String,
    val port: Int,
    val fp: String? = null,
    val token: String? = null,
) {
    val shortFp: String? get() = fp?.let { shortFingerprint(it) }
}

fun shortFingerprint(fp: String): String {
    val head = fp.take(8).uppercase()
    return if (head.length <= 4) head else head.take(4) + "-" + head.drop(4)
}

/** 已配对电脑和本机 ID，保存在 SharedPreferences。 */
object PcStore {
    private const val PREFS = "net"
    const val DEFAULT_PORT = 39500

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun phoneId(ctx: Context): String {
        val p = prefs(ctx)
        p.getString("phone_id", null)?.let { return it }
        val id = UUID.randomUUID().toString()
        p.edit().putString("phone_id", id).apply()
        return id
    }

    fun deviceName(ctx: Context): String =
        Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER} ${Build.MODEL}"

    fun all(ctx: Context): List<Pc> {
        val arr = runCatching { JSONArray(prefs(ctx).getString("pcs", "[]")) }.getOrElse { JSONArray() }
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            Pc(
                it.optString("name"),
                it.optString("host"),
                it.optInt("port", DEFAULT_PORT),
                it.optString("fp").ifEmpty { null },
                it.optString("token").ifEmpty { null },
            )
        }
    }

    fun byFp(ctx: Context, fp: String): Pc? = all(ctx).firstOrNull { it.fp == fp }

    /** 新增或更新（按指纹去重；无指纹时按 host:port 去重），并记为最近使用。 */
    fun save(ctx: Context, pc: Pc) {
        val list = listOf(pc) + all(ctx).filterNot { sameIdentity(it, pc) }
        writeAll(ctx, list)
    }

    fun remove(ctx: Context, pc: Pc) {
        writeAll(ctx, all(ctx).filterNot { sameIdentity(it, pc) })
    }

    fun remove(ctx: Context, fp: String?) {
        if (fp == null) return
        writeAll(ctx, all(ctx).filter { it.fp != fp })
    }

    /** 最近一次成功连接的电脑。 */
    fun last(ctx: Context): Pc? = all(ctx).firstOrNull { it.token != null }

    private fun sameIdentity(a: Pc, b: Pc): Boolean =
        if (a.fp != null && b.fp != null) a.fp == b.fp
        else a.fp == null && b.fp == null && a.host == b.host && a.port == b.port

    private fun writeAll(ctx: Context, list: List<Pc>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("name", it.name)
                    .put("host", it.host)
                    .put("port", it.port)
                    .put("fp", it.fp ?: "")
                    .put("token", it.token ?: ""),
            )
        }
        prefs(ctx).edit().putString("pcs", arr.toString()).apply()
    }
}
