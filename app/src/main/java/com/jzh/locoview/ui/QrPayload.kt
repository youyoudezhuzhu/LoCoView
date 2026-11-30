package com.jzh.locoview.ui

import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.network.LanAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 二维码邀请内容。
 *
 * 刻意**不把房间密码写进二维码**：二维码会被拍照、转发、投屏，
 * 密码一旦进入二维码就等同于公开。扫码后如果房间有密码，客户端再单独询问。
 *
 * 格式：`locoview://join?h=<host>&p=<port>&r=<roomId>&n=<name>&lock=1`
 *
 * 解析使用 `java.net.URI` 而非 `android.net.Uri`，这样纯 JVM 单测可以直接覆盖
 * 编解码；不依赖 Android runtime。
 */
data class QrRoomInfo(
    val host: String,
    val port: Int,
    val roomId: String = "",
    val name: String = "",
    val hasPassword: Boolean = false,
) {
    val addressLabel: String get() = LanAddress.formatHostPort(host, port)
}

object QrPayload {
    const val SCHEME = "locoview"
    const val HOST = "join"

    fun encode(summary: RoomSummary): String {
        fun enc(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        return buildString {
            append("$SCHEME://$HOST")
            append("?h=").append(enc(summary.hostAddress))
            append("&p=").append(summary.controlPort)
            append("&r=").append(enc(summary.roomId))
            append("&n=").append(enc(summary.name.take(64)))
            append("&lock=").append(if (summary.hasPassword) "1" else "0")
        }
    }

    fun decode(raw: String): QrRoomInfo? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (!HOST.equals(uri.host, ignoreCase = true)) return null

        val params = HashMap<String, String>()
        val query = uri.rawQuery.orEmpty()
        if (query.isNotEmpty()) {
            for (part in query.split('&')) {
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = runCatching {
                    URLDecoder.decode(part.substring(0, eq), "UTF-8")
                }.getOrNull() ?: continue
                val value = runCatching {
                    URLDecoder.decode(part.substring(eq + 1), "UTF-8")
                }.getOrNull() ?: continue
                params[key] = value
            }
        }

        val host = params["h"]?.trim().orEmpty()
        val port = params["p"]?.toIntOrNull() ?: 0
        if (host.isBlank() || port !in 1..65535) return null
        return QrRoomInfo(
            host = host,
            port = port,
            roomId = params["r"].orEmpty(),
            name = params["n"].orEmpty(),
            hasPassword = params["lock"] == "1",
        )
    }
}
