package com.jzh.locoview.feature.room

/**
 * 手动输入的房间地址（`IP:端口`）。
 *
 * 为什么自己解析而不是直接 `InetSocketAddress(host, port)`：
 * - 用户会输入很多"看起来像地址"的东西（带空格、带协议前缀、IPv6 忘加方括号），
 *   每种的错误提示应该不同，否则用户只能看到一句"连接失败"；
 * - 解析**必须**是纯函数，这样它可以被单测覆盖，也不会在 Composable 里抛异常。
 *
 * 端口默认值不提供：LoCoView 的控制端口是房主动态分配的（见 RoomServer.start），
 * 猜一个默认端口只会制造"连不上但不知道错在哪"的体验，所以缺端口就直接报错。
 */
data class RoomAddress(val host: String, val port: Int) {

    /** 展示用字符串。IPv6 必须加方括号才能和端口拼在一起。 */
    val display: String get() = RoomAddresses.formatHostPort(host, port)
}

/** [RoomAddresses.parse] 的结果。UI 层负责把每种失败翻译成本地化文案。 */
sealed interface AddressParseResult {
    data class Valid(val address: RoomAddress) : AddressParseResult

    /** 输入为空（或只有空格）。 */
    data object Empty : AddressParseResult

    /** 只给了 IP，没给端口。 */
    data object MissingPort : AddressParseResult

    /** 端口不是 1–65535 的整数。 */
    data object BadPort : AddressParseResult

    /** IPv6 字面量没放进方括号（`fe80::1:8888` 到底谁是端口说不清）。 */
    data object BadIpv6 : AddressParseResult

    /** 主机名里有空白/控制字符等不可能出现在地址里的字符。 */
    data object BadHost : AddressParseResult
}

object RoomAddresses {

    const val MIN_PORT: Int = 1
    const val MAX_PORT: Int = 65535

    /**
     * 解析用户输入。
     *
     * 规则（刻意宽松，因为手机型号/路由器给的地址格式并不统一）：
     * - `192.168.1.20:8888` / `[fe80::1]:8888` / `my-nas.local:8888` 都接受；
     * - 不带方括号的多冒号输入一律判定为"IPv6 忘了加括号"——这是最常见的错法；
     * - 不校验 IP 是否合法（局域网里有主机名、有 mDNS 名），只做结构校验。
     */
    fun parse(raw: String): AddressParseResult {
        val text = raw.trim()
        if (text.isEmpty()) return AddressParseResult.Empty

        if (text.startsWith("[")) {
            val close = text.indexOf(']')
            if (close <= 1) return AddressParseResult.BadIpv6
            val host = text.substring(1, close)
            val rest = text.substring(close + 1)
            if (!rest.startsWith(":")) return AddressParseResult.MissingPort
            return finish(host, rest.substring(1))
        }

        // 没加方括号却出现多个冒号：几乎一定是裸 IPv6
        if (text.count { it == ':' } > 1) return AddressParseResult.BadIpv6

        val colon = text.lastIndexOf(':')
        if (colon < 0) {
            // 只有主机部分：如果是 IPv6（比如 fe80::1）已经被上面的分支拦掉了
            return AddressParseResult.MissingPort
        }
        return finish(text.substring(0, colon), text.substring(colon + 1))
    }

    private fun finish(hostRaw: String, portRaw: String): AddressParseResult {
        val host = hostRaw.trim()
        if (host.isEmpty()) return AddressParseResult.Empty
        if (host.any { it.isWhitespace() || it.isISOControl() }) return AddressParseResult.BadHost

        val port = portRaw.trim().toIntOrNull() ?: return AddressParseResult.BadPort
        if (port !in MIN_PORT..MAX_PORT) return AddressParseResult.BadPort
        return AddressParseResult.Valid(RoomAddress(host = host, port = port))
    }

    /** 与 [com.jzh.locoview.core.network.LanAddress.formatHostPort] 同规则，这里自带一份避免依赖细节。 */
    fun formatHostPort(host: String, port: Int): String =
        if (host.contains(':')) "[$host]:$port" else "$host:$port"
}
