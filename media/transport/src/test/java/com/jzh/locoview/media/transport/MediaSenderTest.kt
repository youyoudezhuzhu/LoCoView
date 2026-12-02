package com.jzh.locoview.media.transport

import com.jzh.locoview.core.common.FakeMonotonicClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MediaSender 多观看者隔离与队列丢帧策略单元测试。
 *
 * 覆盖此前在双观看者场景下会触发的严重缺陷：
 * 1. 所有观看者共用同一个 Fragmenter 导致 frameId/seq 交替串号，FrameOrderer 每帧报 gap；
 * 2. 音频帧（keyFrame=true）在队列满被丢弃时误触发视频关键帧请求。
 */
class MediaSenderTest {

    @Test
    fun `多观看者各自收到连续独立的 frameId 与 seq，FrameOrderer 零空洞`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val clock = FakeMonotonicClock()
        val rx1 = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 2_000 }
        val rx2 = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 2_000 }
        val sender = MediaSender(scope, clock)
        try {
            sender.start()
            val loopback = InetAddress.getByName("127.0.0.1")
            sender.addViewer("viewer-1", loopback, rx1.localPort)
            sender.addViewer("viewer-2", loopback, rx2.localPort)

            val frameCount = 20
            for (i in 0 until frameCount) {
                sender.submit(
                    MediaSender.FramePacket(
                        track = MediaEnvelope.TRACK_VIDEO,
                        data = ByteArray(200) { i.toByte() },
                        captureNanos = i * 16_000_000L,
                        keyFrame = i == 0,
                    ),
                )
            }

            fun verifyViewer(sock: DatagramSocket, label: String) {
                val re = Reassembler()
                val orderer = FrameOrderer()
                val buf = ByteArray(MediaEnvelope.MAX_DATAGRAM_BYTES + 64)
                val frameIds = ArrayList<Long>(frameCount)
                val seqs = ArrayList<Int>(frameCount)
                var gaps = 0
                while (frameIds.size < frameCount) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val parsed = MediaEnvelope.parse(buf, pkt.length) ?: continue
                    seqs.add(parsed.header.seq)
                    val frame = re.onPacket(parsed, nowNanos = parsed.header.captureNanos) ?: continue
                    val out = orderer.push(frame, nowMs = parsed.header.captureNanos / 1_000_000L)
                    if (out.gap) gaps++
                    out.frames.forEach { frameIds.add(it.frameId) }
                }
                assertEquals((1L..frameCount.toLong()).toList(), frameIds, "$label 的 frameId 必须连续从 1 递增")
                assertEquals((0 until frameCount).toList(), seqs, "$label 的 seq 必须连续从 0 递增")
                assertEquals(0, gaps, "$label 不应出现 FrameOrderer 空洞")
            }

            verifyViewer(rx1, "viewer-1")
            verifyViewer(rx2, "viewer-2")
        } finally {
            sender.stop()
            rx1.close()
            rx2.close()
            scope.cancel()
        }
    }

    @Test
    fun `音频帧溢出丢弃不触发视频关键帧请求，视频关键帧溢出才会触发`() {
        // 不启动 senderLoop（scope 已暂停/不启动 socket），直接测队列溢出逻辑。
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sender = MediaSender(scope, FakeMonotonicClock(), queueCapacity = 2)
        try {
            val loopback = InetAddress.getByName("127.0.0.1")
            sender.addViewer("slow", loopback, 59999)

            // 连续塞入 4 帧音频（Audio 的 FramePacket.keyFrame 恒为 true）
            repeat(4) { i ->
                sender.submit(
                    MediaSender.FramePacket(
                        track = MediaEnvelope.TRACK_AUDIO,
                        data = ByteArray(32),
                        captureNanos = i * 20_000_000L,
                        keyFrame = true,
                    ),
                )
            }
            assertFalse(sender.consumeKeyFrameRequest(), "丢弃音频帧绝不应触发视频关键帧请求")

            // 塞入 1 帧视频关键帧，再用 3 帧 P 帧把它挤出容量为 2 的队列
            sender.submit(
                MediaSender.FramePacket(
                    track = MediaEnvelope.TRACK_VIDEO,
                    data = ByteArray(64),
                    captureNanos = 100_000_000L,
                    keyFrame = true,
                ),
            )
            repeat(3) { i ->
                sender.submit(
                    MediaSender.FramePacket(
                        track = MediaEnvelope.TRACK_VIDEO,
                        data = ByteArray(32),
                        captureNanos = (120 + i * 16) * 1_000_000L,
                        keyFrame = false,
                    ),
                )
            }
            assertTrue(sender.consumeKeyFrameRequest(), "视频关键帧被挤出队列时必须触发关键帧请求")
        } finally {
            sender.stop()
            scope.cancel()
        }
    }

    @Test
    fun `视频 P 帧溢出丢弃也必须触发 IDR 请求且 framesSent 按完整帧统计`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val clock = FakeMonotonicClock()
        val sender = MediaSender(scope, clock, queueCapacity = 2)
        try {
            val loopback = InetAddress.getByName("127.0.0.1")
            sender.addViewer("slow-p", loopback, 59998)
            // 连续塞入 3 个视频 P 帧把最旧的 P 帧挤出队列
            repeat(3) { i ->
                sender.submit(
                    MediaSender.FramePacket(
                        track = MediaEnvelope.TRACK_VIDEO,
                        data = ByteArray(40),
                        captureNanos = i * 16_000_000L,
                        keyFrame = false,
                    ),
                )
            }
            assertTrue(sender.consumeKeyFrameRequest(), "丢弃视频 P 帧会破坏参考链，也必须请求 IDR")
        } finally {
            sender.stop()
            scope.cancel()
        }

        // 验证多片大帧发送时 framesSent 按帧计数而 sent 按 UDP 包计数
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rx = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 2_000 }
        val sender2 = MediaSender(scope2, FakeMonotonicClock())
        try {
            sender2.start()
            sender2.addViewer("v1", InetAddress.getByName("127.0.0.1"), rx.localPort)
            sender2.submit(
                MediaSender.FramePacket(
                    track = MediaEnvelope.TRACK_VIDEO,
                    data = ByteArray(3_500) { 7 },
                    captureNanos = 1_000_000L,
                    keyFrame = true,
                ),
            )
            val re = Reassembler()
            val buf = ByteArray(MediaEnvelope.MAX_DATAGRAM_BYTES + 64)
            var assembled: Reassembler.Frame? = null
            while (assembled == null) {
                val pkt = DatagramPacket(buf, buf.size)
                rx.receive(pkt)
                val parsed = MediaEnvelope.parse(buf, pkt.length) ?: continue
                assembled = re.onPacket(parsed, 1_000_000L)
            }
            val deadline = System.currentTimeMillis() + 500
            while (sender2.stats().first().framesSent < 1 && System.currentTimeMillis() < deadline) {
                Thread.sleep(5)
            }
            val st = sender2.stats().first()
            assertTrue(st.sent >= 3, "3500B 帧应拆为 >=3 个 UDP 包，实际 ${st.sent}")
            assertEquals(1L, st.framesSent, "framesSent 必须按完整帧计数为 1，而不是包数")
        } finally {
            sender2.stop()
            rx.close()
            scope2.cancel()
        }
    }

    @Test
    fun `MediaHub 同一 userId 换端口重订会顶替旧订阅，不会残留幽灵观众`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val hub = MediaHub(
            scope = scope,
            clock = FakeMonotonicClock(),
            port = 0,
            validateTicket = { it == "secret-ticket" },
            onNeedKeyFrame = {},
        )
        try {
            val hubPort = hub.start()
            val sub1 = MediaSubscriber("127.0.0.1", hubPort, "secret-ticket")
            val sub2 = MediaSubscriber("127.0.0.1", hubPort, "secret-ticket")
            try {
                sub1.subscribe("viewer-uuid-1")
                assertEquals(1, hub.viewerCount())
                // 同一 userId 从新的本地端口重连订阅：旧端口必须被移除
                sub2.subscribe("viewer-uuid-1")
                assertEquals(1, hub.viewerCount(), "同一 userId 换端口重订不应残留幽灵观众")
                // 取消订阅应能通过反向索引正常移除
                sub2.close()
                val deadline = System.currentTimeMillis() + 500
                while (hub.viewerCount() > 0 && System.currentTimeMillis() < deadline) {
                    Thread.sleep(10)
                }
                assertEquals(0, hub.viewerCount(), "UNSUBSCRIBE 后应清空该观看者")
            } finally {
                sub1.close()
                sub2.close()
            }
        } finally {
            hub.stop()
            scope.cancel()
        }
    }

    @Test
    fun `MediaReceiver 乱序迟到包不误记为丢包，真丢包正常累计`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val recv = MediaReceiver(
            scope = scope,
            clock = FakeMonotonicClock(),
            listener = object : MediaReceiver.Listener {
                override fun onVideoFrame(frame: Reassembler.Frame) = Unit
                override fun onAudioFrame(frame: Reassembler.Frame, receivedNanos: Long) = Unit
                override fun onNeedKeyFrame() = Unit
            },
            port = 0,
        )
        try {
            // 0, 2, 1, 3：1 只是乱序迟到，最终真实丢包数应为 0
            recv.detectLoss(0)
            recv.detectLoss(2)
            assertEquals(1L, recv.stats().packetsLost)
            recv.detectLoss(1)
            assertEquals(0L, recv.stats().packetsLost, "乱序迟到包到达后应回退误记的丢包")
            recv.detectLoss(3)
            assertEquals(0L, recv.stats().packetsLost)
            // 真实丢失 4、5 两包
            recv.detectLoss(6)
            assertEquals(2L, recv.stats().packetsLost)
        } finally {
            scope.cancel()
        }
    }
}
