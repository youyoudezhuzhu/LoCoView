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
 * 注意：`NetworkInterface.getNetworkInterfaces()` 在 Android 上会包含
 * `rmnet`（蜂窝）等接口，局域网场景必须过滤掉，否则会把公网/不可达地址发出去。
 */
object LanAddress {

    private val LAN_NAME_PREFIXES = listOf("wlan", "ap", "eth", "rndis", "p2p")

    /** 返回本机局域网地址，优先级从高到低。 */
    fun localAddresses(): List<InetAddress> {
        val result = mutableListOf<InetAddress>()
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (t: Throwable) {
            return emptyList()
        }
        for (nif in interfaces) {
            val up = try { nif.isUp } catch (t: Throwable) { false }
            if (!up || nif.isLoopback) continue
            val name = nif.name.orEmpty()
            if (LAN_NAME_PREFIXES.none { name.startsWith(it) }) continue
            for (addr in nif.inetAddresses.toList()) {
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress) continue
                if (addr is Inet4Address) {
                    result.add(0, addr) // IPv4 优先
                } else if (addr is Inet6Address && !addr.isLinkLocalAddress) {
                    result.add(addr)
                }
            }
        }
        return result.distinct()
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
