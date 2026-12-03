package com.jzh.locoview.room.discovery

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.model.PortalPeer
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
 * 局域网去中心化门户节点广播器。
 *
 * 与 [RoomAdvertiser] 复用同一个发现端口，周期性发送 [RoomBeacon.TYPE_PORTAL_ANNOUNCE]
 * 并在退出时发送 [RoomBeacon.TYPE_PORTAL_BYE]，让局域网内所有 Android 节点能：
 * 1. 互相感知在线门户节点，完成确定性选主（由谁独占 `locoview.local` / `locoview`）；
 * 2. 将存活节点列表返回给浏览器，实现入口手机离线后的前端自动故障切换。
 */
class PortalAdvertiser(
    private val scope: CoroutineScope,
    private val announceIntervalMs: Long = 1_800L,
    private val port: Int = RoomBeacon.DISCOVERY_PORT,
    private val portV6: Int = RoomBeacon.DISCOVERY_PORT_V6,
) {
    private val mutex = Mutex()
    private var job: Job? = null
    @Volatile
    private var current: PortalPeer? = null
    @Volatile
    private var hostProvider: (() -> String)? = null
    private var socket: DatagramSocket? = null

    /** 启动或更新门户节点公告。 */
    suspend fun publish(peer: PortalPeer, hostSupplier: () -> String = { peer.hostAddress }) = mutex.withLock {
        current = peer
        hostProvider = hostSupplier
        if (job == null) {
            job = scope.launch { broadcastLoop() }
        } else {
            runCatching { sendOnce(RoomBeacon.TYPE_PORTAL_ANNOUNCE, snapshot(peer)) }
        }
    }

    /** 收到邻居的 TYPE_QUERY 时立即补发一次，缩短新节点的选主收敛时间。 */
    fun announceNow() {
        val peer = current ?: return
        scope.launch {
            runCatching { sendOnce(RoomBeacon.TYPE_PORTAL_ANNOUNCE, snapshot(peer)) }
        }
    }

    suspend fun stop() = mutex.withLock {
        val last = current
        job?.cancel()
        job = null
        current = null
        hostProvider = null
        if (last != null) {
            runCatching { sendOnce(RoomBeacon.TYPE_PORTAL_BYE, last) }
        }
        runCatching { socket?.close() }
        socket = null
    }

    private suspend fun broadcastLoop() {
        while (scope.isActive) {
            val base = current
            if (base != null) {
                runCatching { sendOnce(RoomBeacon.TYPE_PORTAL_ANNOUNCE, snapshot(base)) }
                    .onFailure { L.d(TAG, "门户公告广播失败: ${it.message}") }
            }
            delay(announceIntervalMs)
        }
    }

    private fun snapshot(base: PortalPeer): PortalPeer {
        val freshHost = runCatching { hostProvider?.invoke().orEmpty() }.getOrDefault("")
        return if (freshHost.isNotBlank() && freshHost != base.hostAddress) {
            base.copy(hostAddress = freshHost).also { current = it }
        } else {
            base
        }
    }

    private fun sendOnce(type: Byte, peer: PortalPeer) {
        val bytes = RoomBeacon.encodePortal(type, peer)
        val targets = broadcastTargets()
        val sock = runCatching { socketFor() }.getOrNull()
        if (sock != null) {
            for (target in targets) {
                runCatching {
                    sock.send(DatagramPacket(bytes, bytes.size, InetSocketAddress(target, port)))
                }.onFailure { L.d(TAG, "门户公告目标 $target 失败: ${it.message}") }
            }
        }
        LanInterfaces.sendAllNodes(bytes, portV6)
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

    private fun broadcastTargets(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        for (nif in LanInterfaces.all()) {
            for (addr in nif.interfaceAddresses) {
                addr.broadcast?.let { out += it }
            }
        }
        if (out.isEmpty()) {
            runCatching { out += InetAddress.getByName("255.255.255.255") }
        }
        return out.toList()
    }

    private companion object { const val TAG = "PortalAdvertiser" }
}
