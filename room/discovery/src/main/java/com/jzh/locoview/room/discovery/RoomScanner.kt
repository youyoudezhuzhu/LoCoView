package com.jzh.locoview.room.discovery

import com.jzh.locoview.core.common.L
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
import java.net.NetworkInterface

/**
 * 客户端侧：监听 UDP 广播，维护"附近房间"列表。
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
    private val port: Int = RoomBeacon.DISCOVERY_PORT,
    private val expiryMs: Long = 6_000L,
    private val sweepIntervalMs: Long = 2_000L,
) {
    private val _rooms = MutableStateFlow<List<RoomSummary>>(emptyList())
    val rooms: StateFlow<List<RoomSummary>> = _rooms.asStateFlow()

    private val _status = MutableStateFlow(ScanStatus())
    val status: StateFlow<ScanStatus> = _status.asStateFlow()

    data class ScanStatus(
        val running: Boolean = false,
        val networkAvailable: Boolean = false,
        val lastError: String? = null,
        val lastPacketAtMs: Long = 0,
    )

    private var socket: DatagramSocket? = null
    private var listenJob: Job? = null
    private var sweepJob: Job? = null
    private val lastSeen = HashMap<String, Long>()

    fun start() {
        if (listenJob != null) return
        listenJob = scope.launch {
            val sock = try {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = false
                    bind(InetSocketAddress(port))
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
        sweepJob = scope.launch {
            while (isActive) {
                delay(sweepIntervalMs)
                sweep()
            }
        }
        // 主动发一次 QUERY，让在播房间立刻回应（不用等广播周期）
        scope.launch { sendQuery() }
    }

    fun stop() {
        listenJob?.cancel(); listenJob = null
        sweepJob?.cancel(); sweepJob = null
        runCatching { socket?.close() }
        socket = null
        lastSeen.clear()
        _rooms.value = emptyList()
        _status.value = ScanStatus()
    }

    /** 手动 IP / 二维码加入时，把已知房间塞进列表（避免"扫了码但列表里没有"）。 */
    fun upsertLocal(summary: RoomSummary) {
        lastSeen[summary.roomId] = System.nanoTime() / 1_000_000
        _rooms.value = (_rooms.value.filterNot { it.roomId == summary.roomId } + summary)
    }

    private fun sendQuery() {
        val sock = socket
        val bytes = RoomBeacon.encode(RoomBeacon.TYPE_QUERY, null)
        if (sock == null || sock.isClosed) return
        val targets = runCatching {
            val list = LinkedHashSet<InetAddress>()
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { nif ->
                if (runCatching { !nif.isUp || nif.isLoopback }.getOrDefault(true)) return@forEach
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
    }

    private fun handle(pkt: DatagramPacket, buf: ByteArray) {
        val decoded = RoomBeacon.decode(buf, pkt.length) ?: return
        val now = System.nanoTime() / 1_000_000
        _status.value = _status.value.copy(lastPacketAtMs = now)
        when (decoded.type) {
            RoomBeacon.TYPE_ANNOUNCE -> {
                val s = decoded.summary ?: return
                // 广播里的地址可能是 0.0.0.0/回环（房主没探测到），用包的来源地址纠正
                val fixed = if (s.hostAddress.isBlank() || s.hostAddress == "0.0.0.0") {
                    s.copy(hostAddress = pkt.address.hostAddress ?: s.hostAddress)
                } else s
                lastSeen[fixed.roomId] = now
                _rooms.value = (_rooms.value.filterNot { it.roomId == fixed.roomId } + fixed)
                    .sortedBy { it.name }
            }
            RoomBeacon.TYPE_BYE -> {
                val s = decoded.summary ?: return
                lastSeen.remove(s.roomId)
                _rooms.value = _rooms.value.filterNot { it.roomId == s.roomId }
            }
        }
    }

    private fun sweep() {
        val now = System.nanoTime() / 1_000_000
        val expired = lastSeen.filterValues { now - it > expiryMs }.keys.toList()
        if (expired.isEmpty()) return
        expired.forEach { lastSeen.remove(it) }
        _rooms.value = _rooms.value.filterNot { it.roomId in expired }
    }

    private companion object { const val TAG = "RoomScanner" }
}
