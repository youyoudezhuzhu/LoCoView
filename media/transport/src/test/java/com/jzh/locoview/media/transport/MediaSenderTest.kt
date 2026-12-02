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
}
