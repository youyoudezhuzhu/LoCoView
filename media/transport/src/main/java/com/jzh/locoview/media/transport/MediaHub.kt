package com.jzh.locoview.media.transport

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 共享者侧的媒体枢纽：**接收观看者的订阅请求 + 向已订阅者分发编码帧**。
 *
 * 为什么需要"订阅"这一步（而不是从房间服务端拿观看者列表就直接推）：
 * 1. 观看者的 **UDP 接收端口**只有它自己知道（由系统分配），必须由它上报；
 * 2. 上报必须带**媒体票据**，否则同网段任何人都能被动接收（需求 12）；
 * 3. 观看者可能换网（Wi-Fi 切换），重新订阅比"追踪 IP 变化"简单可靠。
 *
 * 协议（16 字节头 + 可选票据）：
 * ```
 *  0..3  magic "LCVS"
 *  4     type: 1=SUBSCRIBE, 2=UNSUBSCRIBE, 3=KEYFRAME_REQUEST, 4=SUBSCRIBE_ACK
 *  5     reserved
 *  6..7  ticketLen (u16)
 *  8..   ticket (ascii hex)
 * ```
 * 之后所有媒体包走 [MediaEnvelope] 格式（magic "LCV1"，两者不冲突）。
 */
class MediaHub(
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val port: Int,
    private val validateTicket: (String) -> Boolean,
    private val onNeedKeyFrame: () -> Unit,
) {
    private var socket: DatagramSocket? = null
    private var job: Job? = null
    private var sender: MediaSender? = null

    /** 已订阅者：userId（或兜底 ip:port）→ viewer。 */
    private val viewers = java.util.concurrent.ConcurrentHashMap<String, MediaSender.Viewer>()
    /** 反向索引：ip:port → viewerKey，供不含 userId 的 UNSUBSCRIBE 定位观看者。 */
    private val viewerByAddr = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var running = false

    val isRunning: Boolean get() = running

    /** 实际监听端口（构造时传 0 由系统分配）。 */
    fun start(): Int {
        if (running) return socket?.localPort ?: port
        val sock = DatagramSocket(port).apply {
            receiveBufferSize = 1024 * 1024
            soTimeout = 500
            broadcast = false
        }
        socket = sock
        val s = MediaSender(scope, clock, socketFactory = { DatagramSocket() })
        s.start()
        sender = s
        running = true
        job = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(1500)
            while (isActive && running) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    handlePacket(pkt, buf)
                } catch (t: java.net.SocketTimeoutException) {
                    // 正常，用于检查退出
                } catch (t: Throwable) {
                    if (!running) break
                    L.d(TAG, "媒体枢纽接收异常: ${t.message}")
                }
            }
        }
        L.i(TAG, "媒体枢纽已启动 :${sock.localPort}")
        return sock.localPort
    }

    private fun handlePacket(pkt: DatagramPacket, buf: ByteArray) {
        val len = pkt.length
        if (len < 8) return
        // 先看是不是媒体信封（观看者不该发这个，但防御性地跳过）
        if (buf[0] == 'L'.code.toByte() && buf[1] == 'C'.code.toByte() &&
            buf[2] == 'V'.code.toByte() && buf[3] == '1'.code.toByte()
        ) return
        if (buf[0] != 'L'.code.toByte() || buf[1] != 'C'.code.toByte() ||
            buf[2] != 'V'.code.toByte() || buf[3] != 'S'.code.toByte()
        ) return

        val type = buf[4].toInt()
        val bb = ByteBuffer.wrap(buf, 0, len).order(ByteOrder.BIG_ENDIAN)
        bb.position(6)
        val ticketLen = bb.short.toInt() and 0xFFFF
        if (ticketLen <= 0 || 8 + ticketLen > len) return
        val ticket = String(buf, 8, ticketLen, Charsets.US_ASCII)
        if (!validateTicket(ticket)) {
            L.d(TAG, "非法票据订阅请求 from ${pkt.address?.hostAddress}")
            return
        }
        val addrKey = "${pkt.address?.hostAddress}:${pkt.port}"
        val trailingLen = len - (8 + ticketLen)
        val explicitUserId = if (trailingLen > 0) {
            String(buf, 8 + ticketLen, trailingLen, Charsets.UTF_8).trim()
        } else {
            ""
        }
        when (type) {
            TYPE_SUBSCRIBE -> {
                // 优先用订阅包携带的 userId，重连/换端口时能顶掉旧端口避免幽灵观众；
                // 旧版不含 userId 的包兜底使用 "ip:port"。
                val viewerKey = explicitUserId.ifBlank { addrKey }
                subscribe(viewerKey, pkt.address, pkt.port)
            }
            TYPE_UNSUBSCRIBE -> {
                val viewerKey = explicitUserId.ifBlank { viewerByAddr[addrKey] ?: addrKey }
                unsubscribe(viewerKey)
            }
            TYPE_KEYFRAME_REQUEST -> onNeedKeyFrame()
        }
    }

    private fun subscribe(userId: String, address: InetAddress, viewerPort: Int) {
        val s = sender ?: return
        val addrKey = "${address.hostAddress}:$viewerPort"
        // 同一 userId 换端口/换网重连时先移除旧订阅，避免留下幽灵观众。
        viewers.remove(userId)?.let { old ->
            viewerByAddr.remove("${old.address.hostAddress}:${old.port}", userId)
            s.removeViewer(old.id)
        }
        viewerByAddr.put(addrKey, userId)?.let { prevId ->
            if (prevId != userId) {
                viewers.remove(prevId)?.let { s.removeViewer(it.id) }
            }
        }
        val v = s.addViewer(userId, address, viewerPort)
        viewers[userId] = v
        L.i(TAG, "观看者订阅 $userId → ${address.hostAddress}:$viewerPort（共 ${viewers.size} 人）")
        // 立刻请求关键帧，让新观看者尽快出画面
        onNeedKeyFrame()
        // 回一个 ACK，让观看者知道订阅成功（失败时它会重试）
        runCatching {
            val ack = "LCVS".toByteArray(Charsets.US_ASCII) +
                byteArrayOf(TYPE_SUBSCRIBE_ACK.toByte(), 0) +
                byteArrayOf(0, 0) + "OK".toByteArray(Charsets.US_ASCII)
            socket?.send(DatagramPacket(ack, ack.size, address, viewerPort))
        }
    }

    private fun unsubscribe(userId: String) {
        val v = viewers.remove(userId) ?: return
        viewerByAddr.remove("${v.address.hostAddress}:${v.port}", userId)
        sender?.removeViewer(v.id)
        L.i(TAG, "观看者取消订阅 $userId（剩 ${viewers.size} 人）")
    }

    /** 分发一帧视频。 */
    fun submitVideo(data: ByteArray, captureNanos: Long, keyFrame: Boolean, config: Boolean) {
        sender?.submit(
            MediaSender.FramePacket(
                track = MediaEnvelope.TRACK_VIDEO,
                data = data,
                captureNanos = captureNanos,
                keyFrame = keyFrame,
                config = config,
            )
        )
        if (sender?.consumeKeyFrameRequest() == true) onNeedKeyFrame()
    }

    /** 分发一帧音频（PCM 16-bit）。 */
    fun submitAudio(data: ByteArray, captureNanos: Long) {
        sender?.submit(
            MediaSender.FramePacket(
                track = MediaEnvelope.TRACK_AUDIO,
                data = data,
                captureNanos = captureNanos,
                keyFrame = true, // 音频每帧都可独立解码
            )
        )
    }

    fun viewerCount(): Int = viewers.size
    fun measuredBitrateBps(): Long = sender?.measuredBitrate() ?: 0

    fun stats(): List<MediaSender.ViewerStat> = sender?.stats().orEmpty()

    fun stop() {
        running = false
        // 先关 socket 立刻打断阻塞在 receive() 的协程，再 cancel 与清理状态。
        runCatching { socket?.close() }
        socket = null
        job?.cancel()
        job = null
        viewers.keys.toList().forEach { unsubscribe(it) }
        viewerByAddr.clear()
        runCatching { sender?.stop() }
        sender = null
        L.i(TAG, "媒体枢纽已停止")
    }

    companion object {
        private const val TAG = "MediaHub"
        const val TYPE_SUBSCRIBE = 1
        const val TYPE_UNSUBSCRIBE = 2
        const val TYPE_KEYFRAME_REQUEST = 3
        const val TYPE_SUBSCRIBE_ACK = 4

        /** 构造订阅请求包（票据后附带可选 UTF-8 userId，供重连去重）。 */
        fun buildSubscribe(userId: String, ticket: String): ByteArray {
            val t = ticket.toByteArray(Charsets.US_ASCII)
            val u = userId.trim().toByteArray(Charsets.UTF_8)
            val head = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                .put("LCVS".toByteArray(Charsets.US_ASCII))
                .put(TYPE_SUBSCRIBE.toByte())
                .put(0)
                .putShort(t.size.toShort())
                .array()
            return head + t + u
        }

        fun buildUnsubscribe(ticket: String): ByteArray {
            val t = ticket.toByteArray(Charsets.US_ASCII)
            val head = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                .put("LCVS".toByteArray(Charsets.US_ASCII))
                .put(TYPE_UNSUBSCRIBE.toByte())
                .put(0)
                .putShort(t.size.toShort())
                .array()
            return head + t
        }

        fun buildKeyFrameRequest(ticket: String): ByteArray {
            val t = ticket.toByteArray(Charsets.US_ASCII)
            val head = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                .put("LCVS".toByteArray(Charsets.US_ASCII))
                .put(TYPE_KEYFRAME_REQUEST.toByte())
                .put(0)
                .putShort(t.size.toShort())
                .array()
            return head + t
        }
    }
}
