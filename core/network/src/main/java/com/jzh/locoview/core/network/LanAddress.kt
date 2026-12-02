package com.jzh.locoview.core.network

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * 局域网地址探测。
 *
 * LoCoView 没有中心服务器，房主必须把自己"可达的地址"告诉别人。
 * 这里刻意不做"最佳路径"猜测，而是**把所有可用地址都列出来**，
 * 由连接方按顺序尝试（Happy Eyeballs 的简化版）：
 *
 * 1. Wi-Fi / 热点 / 以太网接口上的非链路本地 IPv4；
 * 2. 站点本地 IPv6（fe80:: 链路本地地址需要 scope，跨设备体验差，排后）；
 * 3. 最后才是其他接口。
 *
 * 热点（SoftAP）在不同 OEM 上的接口名差异很大：`ap0`、`wlan1`、
 * `swlan0`、`softap0` 都见过，而且部分 ROM 的 `isUp` 在共享初期返回 false。
 * 因此这里不再只依赖接口名前缀：**名字只用来加分，真正的兜底是扫描
 * 所有非回环、非蜂窝接口上的私有 IPv4**。任何情况下都不会把 127.0.0.1
 * 当作局域网地址返回。
 */
object LanAddress {

    private val LAN_NAME_PREFIXES = listOf(
        "wlan", "ap", "swlan", "softap", "eth", "rndis", "p2p", "bt-pan", "usb",
    )

    /** 蜂窝 / 隧道 / 虚拟网卡：不能作为局域网地址广播。 */
    private val NON_LAN_PREFIXES = listOf(
        "rmnet", "ccmni", "pdp", "clat", "dummy", "tun", "tap", "ipsec", "ppp",
    )

    /** 返回本机局域网地址，优先级从高到低。 */
    fun localAddresses(): List<InetAddress> {
        val candidates = ArrayList<Pair<InetAddress, Int>>()
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (t: Throwable) {
            return emptyList()
        }
        for (nif in interfaces) {
            val name = nif.name.orEmpty()
            if (NON_LAN_PREFIXES.any { name.startsWith(it, ignoreCase = true) }) continue
            val isLoopback = try { nif.isLoopback } catch (t: Throwable) { true }
            if (isLoopback) continue
            val up = try { nif.isUp } catch (t: Throwable) { false }
            val named = LAN_NAME_PREFIXES.any { name.startsWith(it, ignoreCase = true) }
            // 未启动的接口偶尔也会残留地址；命名接口给一次机会，其余接口要求 up。
            if (!up && !named) continue
            for (addr in nif.inetAddresses.toList()) {
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress) continue
                when (addr) {
                    is Inet4Address -> {
                        val private = isPrivateV4(addr)
                        // 没命中命名接口时，只接受私有网段，避免把公网地址广播出去。
                        if (!named && !private) continue
                        val score = nameScore(name) + (if (up) 50 else 0) + (if (private) 10 else 0)
                        candidates.add(addr to score)
                    }
                    is Inet6Address -> {
                        // 站点本地/唯一本地 IPv6；链路本地地址跨设备需要 scope，跳过。
                        if (!named) continue
                        val score = 40 + (if (up) 20 else 0)
                        candidates.add(addr to score)
                    }
                }
            }
        }
        return candidates
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.hostAddress }
    }

    private fun nameScore(name: String): Int = when {
        name.startsWith("wlan", ignoreCase = true) -> 100
        name.startsWith("ap", ignoreCase = true) -> 95
        name.startsWith("swlan", ignoreCase = true) -> 94
        name.startsWith("softap", ignoreCase = true) -> 93
        name.startsWith("eth", ignoreCase = true) -> 85
        name.startsWith("rndis", ignoreCase = true) || name.startsWith("usb", ignoreCase = true) -> 80
        name.startsWith("p2p", ignoreCase = true) -> 60
        else -> 30
    }

    fun isPrivateV4(addr: InetAddress): Boolean {
        val b = addr.address
        if (b.size != 4) return false
        val x = b[0].toInt() and 0xFF
        val y = b[1].toInt() and 0xFF
        return x == 10 ||
            (x == 172 && y in 16..31) ||
            (x == 192 && y == 168) ||
            (x == 169 && y == 254)
    }

    /**
     * 供发现报文/二维码使用的地址字符串。
     * IPv6 必须带方括号才能与端口拼接，这里统一返回裸字面量，
     * 由 [formatHostPort] 负责加括号。
     */
    fun primaryHostAddress(): String? = localAddresses().firstOrNull()?.hostAddress

    fun formatHostPort(host: String, port: Int): String {
        val bare = host.trim().removePrefix("[").removeSuffix("]")
        return if (bare.contains(':')) "[$bare]:$port" else "$bare:$port"
    }

    /** 判断两个地址是否在同一局域网段的可能性（仅 IPv4 网段粗判，用于 UI 提示）。 */
    fun likelySameSubnet(a: InetAddress, b: InetAddress): Boolean {
        if (a is Inet4Address && b is Inet4Address) {
            val x = a.address; val y = b.address
            // 按 /24 粗判：家用路由器几乎都是 /24
            return x[0] == y[0] && x[1] == y[1] && x[2] == y[2]
        }
        return true
    }
}
