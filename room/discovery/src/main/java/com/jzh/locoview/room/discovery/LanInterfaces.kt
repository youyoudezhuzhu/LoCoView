package com.jzh.locoview.room.discovery

import com.jzh.locoview.core.common.L
import java.net.DatagramPacket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/**
 * 局域网接口与 IPv6 链路本地多播的公共工具。
 *
 * 只关心 Wi-Fi / 热点 / 以太网 / USB 网络共享这几类接口，避免把蜂窝、
 * VPN 或虚拟网卡也算进去（会向运营商网络发多播，既不礼貌也没用）。
 */
internal object LanInterfaces {
    private const val TAG = "LanInterfaces"
    private val PREFIXES = listOf("wlan", "ap", "swlan", "softap", "eth", "rndis", "p2p", "bt-pan", "usb")

    fun all(): List<NetworkInterface> =
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { nif ->
                runCatching { nif.isUp && !nif.isLoopback }.getOrDefault(false) &&
                    PREFIXES.any { nif.name.orEmpty().startsWith(it) }
            }
        }.getOrDefault(emptyList())

    fun hasIpv6(nif: NetworkInterface): Boolean =
        runCatching {
            nif.inetAddresses.toList().any { it is Inet6Address && !it.isLoopbackAddress }
        }.getOrDefault(false)

    /** 构造绑定到 [nif] 的 `ff02::1` 地址；失败返回 null。 */
    fun allNodesGroup(nif: NetworkInterface): Inet6Address? =
        runCatching {
            Inet6Address.getByAddress(
                null,
                InetAddress.getByName(RoomBeacon.IPV6_ALL_NODES).address,
                nif,
            )
        }.getOrNull()

    /** 通过每个支持 IPv6 的局域网接口向 `ff02::1` 发一包。返回成功发送的接口数。 */
    fun sendAllNodes(packet: ByteArray, port: Int): Int {
        var sent = 0
        for (nif in all()) {
            if (!hasIpv6(nif)) continue
            val group = allNodesGroup(nif) ?: continue
            val ok = runCatching {
                MulticastSocket(0).use { s ->
                    s.networkInterface = nif
                    s.timeToLive = 1
                    s.send(DatagramPacket(packet, packet.size, group, port))
                }
            }.onFailure { L.d(TAG, "IPv6 多播发送失败(${nif.name}): ${it.message}") }.isSuccess
            if (ok) sent++
        }
        return sent
    }

    /** 尽量加入每个接口的 `ff02::1` 组；all-nodes 组通常已被内核默认加入，失败可忽略。 */
    fun joinAllNodes(socket: MulticastSocket, port: Int) {
        for (nif in all()) {
            val group = allNodesGroup(nif) ?: continue
            runCatching {
                socket.joinGroup(InetSocketAddress(group, port), nif)
            }.onFailure { L.d(TAG, "加入 IPv6 多播组失败(${nif.name}): ${it.message}") }
        }
    }
}
