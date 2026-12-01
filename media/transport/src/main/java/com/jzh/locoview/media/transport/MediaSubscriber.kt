package com.jzh.locoview.media.transport

import com.jzh.locoview.core.common.L
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * 观看者侧：向共享者订阅媒体流。
 *
 * 流程：
 * 1. 绑定一个本地 UDP 端口（系统分配）；
 * 2. 向共享者的媒体端口发 SUBSCRIBE（带票据）；
 * 3. 等 SUBSCRIBE_ACK（500ms 内没收到就重试，最多 3 次）；
 * 4. 之后同端口的 [MediaReceiver] 就能收到媒体包。
 *
 * 为什么订阅和接收共用一个 socket：
 * 共享者把媒体包发回"订阅包的源地址:源端口"，共用 socket 才能收到；
 * 也避免了 NAT/防火墙的双向放行问题。
 */
class MediaSubscriber(
    private val host: String,
    private val port: Int,
    private val ticket: String,
) {
    private var socket: DatagramSocket? = null
    private var subscribed = false

    val localPort: Int get() = socket?.localPort ?: 0
    val isSubscribed: Boolean get() = subscribed

    /** 绑定本地端口并发送订阅，返回本地端口。失败抛异常。 */
    fun subscribe(userId: String, attempts: Int = 3): Int {
        val sock = DatagramSocket().apply {
            receiveBufferSize = 1024 * 1024
            soTimeout = 500
        }
        socket = sock
        val target = InetAddress.getByName(host)
        L.i(TAG, "订阅 → ${target.hostAddress}:$port（本地 ${sock.localPort}）")
        val packet = MediaHub.buildSubscribe(userId, ticket)
        val buf = ByteArray(64)
        repeat(attempts) { i ->
            sock.send(DatagramPacket(packet, packet.size, target, port))
            // 等 ACK
            val deadline = System.nanoTime() + 500_000_000L
            while (System.nanoTime() < deadline) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    if (pkt.length >= 11 &&
                        buf[0] == 'L'.code.toByte() && buf[1] == 'C'.code.toByte() &&
                        buf[2] == 'V'.code.toByte() && buf[3] == 'S'.code.toByte() &&
                        buf[4].toInt() == MediaHub.TYPE_SUBSCRIBE_ACK
                    ) {
                        subscribed = true
                        L.i(TAG, "订阅成功 → ${host}:$port 本地端口 ${sock.localPort}")
                        return sock.localPort
                    }
                    // 不是 ACK 的包（理论上不该有）：丢弃继续等
                } catch (t: java.net.SocketTimeoutException) {
                    break
                }
            }
            L.d(TAG, "订阅无响应，第 ${i + 1} 次重试")
        }
        throw IllegalStateException("无法订阅媒体流，请确认与共享者在同一网络")
    }

    /** 请求关键帧（长时间收不到 IDR 时调用）。 */
    fun requestKeyFrame() {
        val sock = socket ?: return
        runCatching {
            val target = InetAddress.getByName(host)
            val p = MediaHub.buildKeyFrameRequest(ticket)
            sock.send(DatagramPacket(p, p.size, target, port))
        }
    }

    fun close() {
        runCatching {
            val target = InetAddress.getByName(host)
            val p = MediaHub.buildUnsubscribe(ticket)
            socket?.send(DatagramPacket(p, p.size, target, port))
        }
        runCatching { socket?.close() }
        socket = null
        subscribed = false
    }

    private companion object { const val TAG = "MediaSubscriber" }
}
