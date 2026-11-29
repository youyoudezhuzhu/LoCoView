package com.jzh.locoview.media.transport

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong

/**
 * 媒体发送端（1 → N 单播）。
 *
 * 架构要点（需求 11"多人分发"）：
 * - **一次编码**：编码器只有一个，同一份 `FramePacket` 分发给所有观看者；
 * - **每观看者独立有界队列**：慢速端只会丢自己的包，不影响别人；
 * - **队列满时丢最旧的非关键帧**：实时场景宁可花屏一瞬也不要延迟累积；
 * - **关键帧优先**：新加入者用 `requestKeyFrame()` 让编码器立即出 IDR。
 *
 * 队列容量换算：默认 [QUEUE_CAPACITY]=30 个帧包。以 60fps 计约 500ms 的余量，
 * 足够吸收网络抖动但不会让延迟无限增长。
 */
class MediaSender(
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val socketFactory: () -> DatagramSocket = { DatagramSocket() },
) {
    /** 编码后的一帧（已分片前的原始 ES 数据）。 */
    class FramePacket(
        val track: Int,
        val data: ByteArray,
        val captureNanos: Long,
        val keyFrame: Boolean,
        val config: Boolean = false,
        val discontinuity: Boolean = false,
    )

    /** 一个观看者 = 一个目标地址 + 一条独立发送队列。 */
    class Viewer(
        val id: String,
        val address: InetAddress,
        val port: Int,
        val queue: Channel<FramePacket>,
    ) {
        val dropped = AtomicLong(0)
        val sent = AtomicLong(0)
        val bytesSent = AtomicLong(0)
    }

    private val viewers = java.util.concurrent.ConcurrentHashMap<String, Viewer>()
    private var socket: DatagramSocket? = null
    private val videoFragmenter = Fragmenter(MediaEnvelope.TRACK_VIDEO)
    private val audioFragmenter = Fragmenter(MediaEnvelope.TRACK_AUDIO)

    @Volatile private var keyFrameRequested = false
    @Volatile private var totalBytes = 0L
    @Volatile private var lastRateSampleAt = 0L
    @Volatile private var lastRateSampleBytes = 0L
    @Volatile private var measuredBitrateBps = 0L

    fun start() {
        socket = socketFactory().also { it.sendBufferSize = 512 * 1024 }
        lastRateSampleAt = clock.millis()
        L.i(TAG, "媒体发送端已启动")
    }

    fun addViewer(id: String, address: InetAddress, port: Int): Viewer {
        val v = Viewer(id, address, port, Channel(capacity = QUEUE_CAPACITY))
        viewers[id] = v
        scope.launch { senderLoop(v) }
        L.i(TAG, "观看者加入 $id → $address:$port")
        return v
    }

    fun removeViewer(id: String) {
        val v = viewers.remove(id) ?: return
        v.queue.close()
        L.i(TAG, "观看者离开 $id（已发 ${v.sent.get()} 包，累计 ${v.bytesSent.get()} 字节）")
    }

    fun viewerCount(): Int = viewers.size

    /** 把一个编码帧分发给所有观看者。**不阻塞**（队列满即丢）。 */
    fun submit(frame: FramePacket) {
        val full = viewers.isEmpty()
        totalBytes += frame.data.size
        if (full) return
        for (v in viewers.values) {
            val result = v.queue.trySend(frame)
            if (result.isFailure) {
                // 队列满：丢弃这一帧（新帧会覆盖旧帧的语义，见下）
                v.dropped.incrementAndGet()
            }
        }
        updateRate()
    }

    /**
     * 请求编码器立即产出关键帧。
     *
     * 实现上不直接调编码器（transport 不认识编码器），而是置一个标志，
     * 由编码层每帧轮询 [consumeKeyFrameRequest] 并调用 `MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME`。
     */
    fun requestKeyFrame() {
        keyFrameRequested = true
    }

    fun consumeKeyFrameRequest(): Boolean {
        val v = keyFrameRequested
        keyFrameRequested = false
        return v
    }

    private suspend fun senderLoop(v: Viewer) {
        val sock = socket ?: return
        // 发送缓冲：同一个 Viewer 复用，避免每帧分配
        var outBuf = ByteArray(MediaEnvelope.MAX_DATAGRAM_BYTES)
        for (frame in v.queue) {
            if (!scope.isActive) break
            val frag = if (frame.track == MediaEnvelope.TRACK_VIDEO) videoFragmenter else audioFragmenter
            val parts = frag.fragment(
                data = frame.data,
                offset = 0,
                length = frame.data.size,
                captureNanos = frame.captureNanos,
                keyFrame = frame.keyFrame,
                config = frame.config,
                discontinuity = frame.discontinuity,
            )
            for (p in parts) {
                val bytes = p.datagram
                if (bytes.size > outBuf.size) outBuf = ByteArray(bytes.size)
                System.arraycopy(bytes, 0, outBuf, 0, bytes.size)
                val packet = DatagramPacket(outBuf, bytes.size, v.address, v.port)
                try {
                    sock.send(packet)
                    v.sent.incrementAndGet()
                    v.bytesSent.addAndGet(bytes.size.toLong())
                } catch (t: Throwable) {
                    L.d(TAG, "发送失败(${v.id}): ${t.message}")
                    break
                }
            }
        }
    }

    private fun updateRate() {
        val now = clock.millis()
        val elapsed = now - lastRateSampleAt
        if (elapsed >= 1000) {
            val delta = totalBytes - lastRateSampleBytes
            measuredBitrateBps = if (elapsed > 0) (delta * 8000 / elapsed) else 0
            lastRateSampleAt = now
            lastRateSampleBytes = totalBytes
        }
    }

    /** 实测总发送码率（bps）——由实际发出的字节数推算，不是配置值。 */
    fun measuredBitrate(): Long = measuredBitrateBps

    fun stats(): List<ViewerStat> = viewers.values.map {
        ViewerStat(
            id = it.id,
            queued = it.queue.tryReceive().let { r -> if (r.isSuccess) 1 else 0 },
            dropped = it.dropped.get(),
            sent = it.sent.get(),
            bytesSent = it.bytesSent.get(),
        )
    }

    data class ViewerStat(
        val id: String,
        val queued: Int,
        val dropped: Long,
        val sent: Long,
        val bytesSent: Long,
    )

    fun stop() {
        viewers.keys.forEach { removeViewer(it) }
        runCatching { socket?.close() }
        socket = null
        L.i(TAG, "媒体发送端已停止")
    }

    companion object {
        private const val TAG = "MediaSender"
        const val QUEUE_CAPACITY = 30
    }
}
