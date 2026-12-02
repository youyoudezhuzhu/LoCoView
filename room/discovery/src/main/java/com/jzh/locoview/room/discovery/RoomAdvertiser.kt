package com.jzh.locoview.room.discovery

import android.content.Context
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.model.RoomSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * 房主侧：周期性 UDP 广播房间摘要。
 *
 * 广播策略：
 * - 每 [announceIntervalMs]（默认 1.5s）发一次 ANNOUNCE；
 * - 房间状态变化（成员数、共享状态、密码策略）时**立即补发一次**（需求 7"应及时更新"）；
 * - 停止时发 BYE，让对端立刻移除卡片，而不是等超时。
 *
 * 为什么用 1.5s 而不是更短：
 * - 需求要求 2 秒内发现，1.5s 周期 + 客户端缓存可以满足；
 * - 更短会显著增加待机功耗（每包都要唤醒 Wi-Fi）。
 *
 * 注意多个网络接口（Wi-Fi + 热点）：必须在**每个**局域网接口上广播，
 * 否则连着热点的设备看不到。
 */
class RoomAdvertiser(
    private val scope: CoroutineScope,
    context: Context? = null,
    private val announceIntervalMs: Long = 1_500L,
    private val port: Int = RoomBeacon.DISCOVERY_PORT,
    private val portV6: Int = RoomBeacon.DISCOVERY_PORT_V6,
) {
    private val mutex = Mutex()
    private var job: Job? = null
    private var current: RoomSummary? = null
    private var socket: DatagramSocket? = null

    /** mDNS 发布器；没有 Context（纯 JVM 测试）时为 null。 */
    private val mdns: NsdRoomPublisher? = context?.let { NsdRoomPublisher(it) }

    /** 开始/更新广播内容。重复调用等价于"内容更新 + 立即补发"。 */
    suspend fun publish(summary: RoomSummary) = mutex.withLock {
        current = summary
        runCatching { mdns?.publish(summary) }
        if (job == null) {
            job = scope.launch { broadcastLoop() }
        } else {
            // 状态变化：立刻补发一次，不等下一个周期
            runCatching { sendOnce(RoomBeacon.TYPE_ANNOUNCE, summary) }
        }
    }

    suspend fun stop() = mutex.withLock {
        val last = current
        job?.cancel()
        job = null
        current = null
        runCatching { mdns?.stop() }
        if (last != null) {
            runCatching { sendOnce(RoomBeacon.TYPE_BYE, last) }
        }
        runCatching { socket?.close() }
        socket = null
    }

    private suspend fun broadcastLoop() {
        while (scope.isActive) {
            val s = current
            if (s != null) runCatching { sendOnce(RoomBeacon.TYPE_ANNOUNCE, s) }
                .onFailure { L.w(TAG, "广播失败: ${it.message}") }
            delay(announceIntervalMs)
        }
    }

    private fun sendOnce(type: Byte, summary: RoomSummary) {
        val packetBytes = RoomBeacon.encode(type, summary)
        val targets = broadcastTargets()
        val sock = runCatching { socketFor() }.getOrNull()
        if (sock != null) {
            for (target in targets) {
                runCatching {
                    val pkt = DatagramPacket(packetBytes, packetBytes.size, InetSocketAddress(target, port))
                    sock.send(pkt)
                }.onFailure { L.d(TAG, "广播目标 $target 失败: ${it.message}") }
            }
        }
        sendIpv6(packetBytes)
    }

    /**
     * IPv6 链路本地多播。
     *
     * 只发到 `ff02::1`（all-nodes），每个局域网接口一次，scope id 绑定到该接口。
     * 不支持 IPv6 的网络会被跳过——IPv4 广播仍在工作。
     */
    private fun sendIpv6(packetBytes: ByteArray) {
        LanInterfaces.sendAllNodes(packetBytes, portV6)
    }

    private fun socketFor(): DatagramSocket {
        socket?.let { if (!it.isClosed) return it }
        val created = DatagramSocket(null).apply {
            reuseAddress = true
            broadcast = true
            bind(InetSocketAddress(0))
        }
        socket = created
        return created
    }

    /**
     * 收集所有本地"局域网"网段的广播地址。
     *
     * 局限（要在文档里写清楚）：这里用接口地址推断 /24 广播地址，
     * 对家用 Wi-Fi（/24）足够准确；如果是 /16 或非标准掩码，会漏广播——
     * 这时 fallback 到全局 255.255.255.255（仍会被同网段收到）。
     */
    private fun broadcastTargets(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        for (nif in LanInterfaces.all()) {
            for (addr in nif.interfaceAddresses) {
                val b = addr.broadcast ?: continue
                out += b
            }
        }
        if (out.isEmpty()) {
            runCatching { out += InetAddress.getByName("255.255.255.255") }
        }
        return out.toList()
    }

    private companion object { const val TAG = "RoomAdvertiser" }
}
