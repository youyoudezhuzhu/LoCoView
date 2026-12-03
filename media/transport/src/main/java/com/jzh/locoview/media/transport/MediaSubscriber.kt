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

    /**
     * 串行化 socket 的发送与关闭。
     *
     * 观看者在切换房间/关页面时，控制线程会关闭 socket，而媒体线程可能正在
     * 发关键帧请求。两者并发踩到已释放的 fd 会在部分 Android 版本上
     * 直接 SIGSEGV（而不是抛 IOException），所以必须在这里互斥。
     */
    private val ioLock = Any()

    val localPort: Int get() = socket?.localPort ?: 0
    val isSubscribed: Boolean get() = subscribed

    /**
     * 订阅成功后已经绑定好的 socket；接收端必须复用它。
     *
     * 不能再用 `DatagramSocket(localPort)` 新建一个：同一 UDP 端口不能
     * 在没有 SO_REUSEADDR 的情况下绑两次，而且订阅包的源端口就是媒体
     * 回包的目标端口——复用才能在 NAT/防火墙下正常收流。
     */
    val receiveSocket: DatagramSocket? get() = socket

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
                    // ACK 固定 10 字节：LCVS + type + flags + "OK"。
                    if (pkt.length >= 6 &&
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
        // 失败时先尽力通知共享者移除（若它其实收到了订阅），再释放 socket，
        // 避免每次重试都在共享者侧留下一个"幽灵观众"。
        runCatching {
            val p = MediaHub.buildUnsubscribe(ticket)
            sock.send(DatagramPacket(p, p.size, target, port))
        }
        runCatching { sock.close() }
        socket = null
        throw IllegalStateException("无法订阅媒体流，请确认与共享者在同一网络")
    }

    /** 请求关键帧（长时间收不到 IDR 时调用）。 */
    fun requestKeyFrame() {
        synchronized(ioLock) {
            val sock = socket ?: return
            runCatching {
                val target = InetAddress.getByName(host)
                val p = MediaHub.buildKeyFrameRequest(ticket)
                sock.send(DatagramPacket(p, p.size, target, port))
            }
        }
    }

    /** 断联/切网后用原端口重发 SUBSCRIBE，让共享者刷新客户端地址并立即下发 IDR。 */
    fun resubscribe(userId: String): Boolean {
        synchronized(ioLock) {
            val sock = socket ?: return false
            if (sock.isClosed) return false
            return runCatching {
                val target = InetAddress.getByName(host)
                val packet = MediaHub.buildSubscribe(userId, ticket)
                sock.send(DatagramPacket(packet, packet.size, target, port))
                L.i(TAG, "重发媒体订阅 → ${host}:$port 本地端口 ${sock.localPort}")
                true
            }.getOrDefault(false)
        }
    }

    fun close() {
        synchronized(ioLock) {
            runCatching {
                val target = InetAddress.getByName(host)
                val p = MediaHub.buildUnsubscribe(ticket)
                socket?.send(DatagramPacket(p, p.size, target, port))
            }
            runCatching { socket?.close() }
            socket = null
            subscribed = false
        }
    }

    private companion object { const val TAG = "MediaSubscriber" }
}
