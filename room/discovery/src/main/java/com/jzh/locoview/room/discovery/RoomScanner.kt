package com.jzh.locoview.room.discovery

import android.content.Context
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.model.PortalPeer
import com.jzh.locoview.core.model.RoomSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket

/**
 * 客户端侧：监听 UDP 广播 + IPv6 链路本地多播 + mDNS，维护"附近房间"与"在线门户节点"列表。
 *
 * 三条通道互补：
 * - IPv4 UDP 广播（最普适）；
 * - IPv6 `ff02::1` 多播（只有 IPv6 的局域网，端口 [RoomBeacon.DISCOVERY_PORT_V6]）；
 * - mDNS/NSD（路由器屏蔽广播但放行多播时仍有救）。
 *
 * 房间卡片生命周期：
 * - 收到 ANNOUNCE → 新增或更新（按 roomId 去重）；
 * - 收到 BYE → 立即移除；
 * - 超过 [expiryMs]（默认 6s = 4×广播周期）没再收到 → 标记为离线/移除。
 *
 * **不信任广播内容本身**：房主地址/端口可能被伪造，真正的加入要经过
 * 握手校验（见 room:client）。这里只用来做 UI 展示。
 */
class RoomScanner(
    private val scope: CoroutineScope,
    context: Context? = null,
    private val port: Int = RoomBeacon.DISCOVERY_PORT,
    private val portV6: Int = RoomBeacon.DISCOVERY_PORT_V6,
    private val expiryMs: Long = 6_000L,
    private val sweepIntervalMs: Long = 2_000L,
) {
    private val _rooms = MutableStateFlow<List<RoomSummary>>(emptyList())
    val rooms: StateFlow<List<RoomSummary>> = _rooms.asStateFlow()

    private val _portalPeers = MutableStateFlow<List<PortalPeer>>(emptyList())
    /** 局域网内在线的去中心化浏览器门户节点（按 nodeId 排序）。 */
    val portalPeers: StateFlow<List<PortalPeer>> = _portalPeers.asStateFlow()

    private val _status = MutableStateFlow(ScanStatus())
    val status: StateFlow<ScanStatus> = _status.asStateFlow()

    /** 收到邻居发来的 TYPE_QUERY 时的钩子（可用于立即补发本机房间/门户公告）。 */
    @Volatile
    var onQuery: (() -> Unit)? = null

    data class ScanStatus(
        val running: Boolean = false,
        val networkAvailable: Boolean = false,
        val lastError: String? = null,
        val lastPacketAtMs: Long = 0,
        /** mDNS 发现是否已启动（不代表一定能收到结果）。 */
        val mdnsRunning: Boolean = false,
        /** IPv6 多播监听是否已就绪。 */
        val ipv6Running: Boolean = false,
    )

    private var socket: DatagramSocket? = null
    private var socketV6: MulticastSocket? = null
    private var listenJob: Job? = null
    private var listenJobV6: Job? = null
    private var sweepJob: Job? = null
    private val lastSeen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val roomsById = java.util.concurrent.ConcurrentHashMap<String, RoomSummary>()
    private val byeAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val portalLastSeen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val portalsById = java.util.concurrent.ConcurrentHashMap<String, PortalPeer>()

    private val mdns: NsdRoomScanner? = context?.let { ctx ->
        NsdRoomScanner(
            context = ctx,
            onRoom = { summary -> ingest(summary, fromMdns = true) },
            onError = { message ->
                L.w(TAG, message)
                _status.value = _status.value.copy(mdnsRunning = false)
            },
        )
    }

    fun start() {
        if (listenJob != null) return
        listenJob = scope.launch {
            val sock = try {
                // 注意：不能在 apply 块里直接写 `port`——DatagramSocket 自己也有
                // `port` 属性（未绑定时为 -1），会静默盖住构造参数。
                val listenPort = port
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(listenPort))
                }
            } catch (t: Throwable) {
                // 端口被占用（例如自己也开了房间）→ 换随机端口只能收单播，
                // 这里记录错误并靠"手动 IP / 二维码"兜底。
                L.w(TAG, "发现端口绑定失败: ${t.message}")
                _status.value = _status.value.copy(running = false, lastError = "无法监听发现端口")
                return@launch
            }
            socket = sock
            _status.value = _status.value.copy(running = true, lastError = null)
            val buf = ByteArray(RoomBeacon.MAX_BEACON_BYTES)
            while (isActive) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    handle(pkt, buf)
                } catch (t: Throwable) {
                    if (!isActive) break
                    L.w(TAG, "接收发现包失败: ${t.message}")
                }
            }
        }
        listenJobV6 = scope.launch {
            val sock = try {
                MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("::"), portV6))
                }
            } catch (t: Throwable) {
                // 有些设备/ROM 不允许绑定 IPv6 通配地址，退回普通构造；
                // 仍然失败说明本机没有可用 IPv6，静默降级即可。
                runCatching { MulticastSocket(portV6) }.getOrElse { t2 ->
                    L.d(TAG, "IPv6 发现端口绑定失败: ${t.message} / ${t2.message}")
                    _status.value = _status.value.copy(ipv6Running = false)
                    return@launch
                }
            }
            socketV6 = sock
            LanInterfaces.joinAllNodes(sock, portV6)
            _status.value = _status.value.copy(ipv6Running = true)
            val buf = ByteArray(RoomBeacon.MAX_BEACON_BYTES)
            while (isActive) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    handle(pkt, buf)
                } catch (t: Throwable) {
                    if (!isActive) break
                    L.d(TAG, "接收 IPv6 发现包失败: ${t.message}")
                }
            }
        }
        mdns?.start()
        _status.value = _status.value.copy(mdnsRunning = mdns != null)
        sweepJob = scope.launch {
            while (isActive) {
                delay(sweepIntervalMs)
                sweep()
            }
        }
        // 主动发一次 QUERY，让在播房间与在线门户节点立刻回应（不用等广播周期）
        scope.launch { sendQuery() }
    }

    /** 主动发一次局域网探测，催促在线房间和门户节点立刻回复。 */
    fun requestRefresh() {
        scope.launch { sendQuery() }
    }

    fun stop() {
        listenJob?.cancel(); listenJob = null
        listenJobV6?.cancel(); listenJobV6 = null
        sweepJob?.cancel(); sweepJob = null
        mdns?.stop()
        runCatching { socket?.close() }
        runCatching { socketV6?.close() }
        socket = null
        socketV6 = null
        lastSeen.clear()
        roomsById.clear()
        byeAtMs.clear()
        portalLastSeen.clear()
        portalsById.clear()
        _rooms.value = emptyList()
        _portalPeers.value = emptyList()
        _status.value = ScanStatus()
    }

    /** 手动 IP / 二维码加入时，把已知房间塞进列表（避免"扫了码但列表里没有"）。 */
    fun upsertLocal(summary: RoomSummary) {
        byeAtMs.remove(summary.roomId)
        lastSeen[summary.roomId] = nowMs()
        roomsById[summary.roomId] = summary
        publishRooms()
    }

    private fun publishRooms() {
        _rooms.value = roomsById.values.sortedBy { it.name }
    }

    private fun publishPortals() {
        _portalPeers.value = portalsById.values.sortedBy { it.nodeId }
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000

    private fun sendQuery() {
        val bytes = RoomBeacon.encode(RoomBeacon.TYPE_QUERY, null)
        val sock = socket
        if (sock == null || sock.isClosed) {
            // IPv4 端口没绑上时仍可以问 IPv6 邻居。
            LanInterfaces.sendAllNodes(bytes, portV6)
            return
        }
        val targets = runCatching {
            val list = LinkedHashSet<InetAddress>()
            for (nif in LanInterfaces.all()) {
                nif.interfaceAddresses.forEach { ia -> ia.broadcast?.let { list += it } }
            }
            if (list.isEmpty()) list += InetAddress.getByName("255.255.255.255")
            list.toList()
        }.getOrDefault(emptyList())
        targets.forEach {
            runCatching {
                sock.send(DatagramPacket(bytes, bytes.size, InetSocketAddress(it, port)))
            }
        }
        LanInterfaces.sendAllNodes(bytes, portV6)
    }

    private fun handle(pkt: DatagramPacket, buf: ByteArray) {
        val decoded = RoomBeacon.decode(buf, pkt.length) ?: return
        _status.value = _status.value.copy(lastPacketAtMs = nowMs())
        when (decoded.type) {
            RoomBeacon.TYPE_ANNOUNCE -> {
                val s = decoded.summary ?: return
                // UDP 广播来源 IPv4 是已实测可达的真实局域网地址；
                // 优先用它覆盖房主侧可能残留的旧 IP / 副网卡 IP / 不可达 IPv6。
                val srcV4 = (pkt.address as? java.net.Inet4Address)
                    ?.takeIf { !it.isLoopbackAddress && !it.isAnyLocalAddress }
                    ?.hostAddress
                val fixed = when {
                    !srcV4.isNullOrBlank() -> s.copy(hostAddress = srcV4)
                    s.hostAddress.isBlank() || s.hostAddress == "0.0.0.0" -> {
                        val raw = pkt.address.hostAddress.orEmpty()
                        val preserved = if (pkt.address.isLinkLocalAddress) raw else raw.substringBefore('%')
                        s.copy(hostAddress = preserved.ifBlank { s.hostAddress })
                    }
                    else -> s
                }
                ingest(fixed, fromMdns = false)
            }
            RoomBeacon.TYPE_BYE -> {
                val s = decoded.summary ?: return
                byeAtMs[s.roomId] = nowMs()
                lastSeen.remove(s.roomId)
                roomsById.remove(s.roomId)
                mdns?.evictRoom(s.roomId)
                publishRooms()
            }
            RoomBeacon.TYPE_PORTAL_ANNOUNCE -> {
                val p = decoded.portal ?: return
                if (p.nodeId.isBlank() || p.portalPort !in 1..65535) return
                val srcV4 = (pkt.address as? java.net.Inet4Address)
                    ?.takeIf { !it.isLoopbackAddress && !it.isAnyLocalAddress }
                    ?.hostAddress
                val fixedHost = when {
                    !srcV4.isNullOrBlank() -> srcV4
                    p.hostAddress.isBlank() || p.hostAddress == "0.0.0.0" ->
                        pkt.address.hostAddress?.substringBefore('%').orEmpty()
                    else -> p.hostAddress.substringBefore('%')
                }
                if (fixedHost.isBlank()) return
                portalLastSeen[p.nodeId] = nowMs()
                portalsById[p.nodeId] = p.copy(hostAddress = fixedHost)
                publishPortals()
            }
            RoomBeacon.TYPE_PORTAL_BYE -> {
                val p = decoded.portal ?: return
                if (p.nodeId.isBlank()) return
                portalLastSeen.remove(p.nodeId)
                if (portalsById.remove(p.nodeId) != null) {
                    publishPortals()
                }
            }
            RoomBeacon.TYPE_QUERY -> {
                runCatching { onQuery?.invoke() }
            }
        }
    }

    /** 把任一通道发现的房间合并进列表；mDNS 结果也走这里以统一去重。 */
    private fun ingest(summary: RoomSummary, fromMdns: Boolean) {
        val now = nowMs()
        if (fromMdns) {
            val byeAt = byeAtMs[summary.roomId]
            if (byeAt != null && now - byeAt < expiryMs) return
        } else {
            byeAtMs.remove(summary.roomId)
        }
        lastSeen[summary.roomId] = now
        roomsById[summary.roomId] = summary
        publishRooms()
        if (fromMdns) {
            _status.value = _status.value.copy(
                mdnsRunning = true,
                lastPacketAtMs = now,
            )
        }
    }

    private fun sweep() {
        val now = nowMs()
        var changed = false
        // NsdManager 不会周期回调 onServiceFound，这里用已解析快照续期，
        // 但绝不覆盖已有的更新 UDP 摘要，也不复活已收到 BYE 的房间。
        mdns?.resolvedRooms()?.forEach { summary ->
            val byeAt = byeAtMs[summary.roomId]
            if (byeAt != null && now - byeAt < expiryMs) return@forEach
            lastSeen[summary.roomId] = now
            if (roomsById.putIfAbsent(summary.roomId, summary) == null) {
                changed = true
            }
        }
        val expired = lastSeen.entries.filter { now - it.value > expiryMs }.map { it.key }
        if (expired.isNotEmpty()) {
            expired.forEach { id ->
                lastSeen.remove(id)
                if (roomsById.remove(id) != null) changed = true
            }
        }
        byeAtMs.entries.removeIf { now - it.value > expiryMs * 2 }
        if (changed) publishRooms()

        var portalsChanged = false
        val expiredPortals = portalLastSeen.entries.filter { now - it.value > expiryMs }.map { it.key }
        if (expiredPortals.isNotEmpty()) {
            expiredPortals.forEach { id ->
                portalLastSeen.remove(id)
                if (portalsById.remove(id) != null) portalsChanged = true
            }
        }
        if (portalsChanged) publishPortals()
    }

    private companion object { const val TAG = "RoomScanner" }
}
