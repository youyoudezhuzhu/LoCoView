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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 媒体发送端（1 → N 单播）。
 *
 * 架构要点（需求 11"多人分发"）：
 * - **一次编码**：编码器只有一个，同一份 `FramePacket` 分发给所有观看者；
 * - **每观看者独立有界队列**：慢速端只会丢自己的包，不影响别人；
 * - **队列满时丢最旧的帧**（丢掉任何视频帧都会补一个 IDR 请求并标记断层）：实时场景宁可花屏一瞬
 *   也不要延迟累积；
 * - **关键帧优先**：新加入者用 `requestKeyFrame()` 让编码器立即出 IDR。
 *
 * 队列容量换算：默认 [DEFAULT_QUEUE_CAPACITY]=12 个帧包。以 30fps 计约 400ms、
 * 60fps 计约 200ms：够吸收 Wi-Fi 抖动，又不会在慢链路上攒出半秒以上的延迟。
 * 队列满时丢最旧的帧而不是最新的——后者会让延迟永久停在队列深度上。
 */
class MediaSender(
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val socketFactory: () -> DatagramSocket = { DatagramSocket() },
    /** 每个观看者的发送队列容量（帧）；见类注释。 */
    private val queueCapacity: Int = DEFAULT_QUEUE_CAPACITY,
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

    /** 一个观看者 = 一个目标地址 + 一条独立发送队列 + 独立的分片序号器。 */
    class Viewer(
        val id: String,
        val address: InetAddress,
        val port: Int,
        val queue: Channel<FramePacket>,
    ) {
        /**
         * 每个观看者各自持有独立分片器：如果多个观看者共用同一实例，
         * frameId 与 seq 会交替分给不同观看者，导致每端 FrameOrderer 每帧都报空洞。
         */
        internal val videoFragmenter = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        internal val audioFragmenter = Fragmenter(MediaEnvelope.TRACK_AUDIO)
        /** 队列丢过视频帧后置位：下一帧非关键视频帧会带上 discontinuity 标志通知接收端停解等 IDR。 */
        internal val videoDiscontinuity = AtomicBoolean(false)
        val dropped = AtomicLong(0)
        /** 已发送的 UDP 分片包数（不是帧数）。 */
        val sent = AtomicLong(0)
        /** 已发送的完整帧数（与 dropped 同量纲，供 ABR 计算丢帧率）。 */
        val framesSent = AtomicLong(0)
        val bytesSent = AtomicLong(0)
        /** 队列中待发帧数；用计数维护，避免读队列时把帧取出来。 */
        val queued = java.util.concurrent.atomic.AtomicInteger(0)
    }

    private val viewers = java.util.concurrent.ConcurrentHashMap<String, Viewer>()
    private var socket: DatagramSocket? = null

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
        val v = Viewer(id, address, port, Channel(capacity = queueCapacity))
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

    /** 把一个编码帧分发给所有观看者。**不阻塞**（队列满时丢最旧的帧）。 */
    fun submit(frame: FramePacket) {
        totalBytes += frame.data.size
        if (viewers.isNotEmpty()) viewers.values.forEach { enqueue(it, frame) }
        updateRate()
    }

    private fun enqueue(v: Viewer, frame: FramePacket) {
        if (v.queue.trySend(frame).isSuccess) {
            v.queued.incrementAndGet()
            return
        }
        // 队列满：丢掉最旧的一帧给新帧腾位置。实时场景里旧帧已经没有价值，
        // 而丢掉新帧会让队列一直保持满的状态——延迟永远下不来。
        val old = v.queue.tryReceive()
        if (old.isSuccess) {
            v.queued.decrementAndGet()
            v.dropped.incrementAndGet()
            // 丢掉任意非配置视频帧（I 帧或 P 帧）都会破坏参考链，必须请求 IDR 并标记断层；
            // 音频包每帧 keyFrame=true，不应触发视频关键帧风暴。
            val droppedPacket = old.getOrNull()
            if (droppedPacket?.track == MediaEnvelope.TRACK_VIDEO && !droppedPacket.config) {
                keyFrameRequested = true
                v.videoDiscontinuity.set(true)
            }
        }
        if (v.queue.trySend(frame).isSuccess) {
            v.queued.incrementAndGet()
        } else {
            v.dropped.incrementAndGet()
            if (frame.track == MediaEnvelope.TRACK_VIDEO && !frame.config) {
                keyFrameRequested = true
                v.videoDiscontinuity.set(true)
            }
        }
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
            v.queued.decrementAndGet()
            if (!scope.isActive) break
            val frag = if (frame.track == MediaEnvelope.TRACK_VIDEO) v.videoFragmenter else v.audioFragmenter
            val wasDiscontinuous = if (frame.track == MediaEnvelope.TRACK_VIDEO && !frame.config) {
                v.videoDiscontinuity.compareAndSet(true, false)
            } else {
                false
            }
            val discontinuity = frame.discontinuity || (wasDiscontinuous && !frame.keyFrame)
            val parts = frag.fragment(
                data = frame.data,
                offset = 0,
                length = frame.data.size,
                captureNanos = frame.captureNanos,
                keyFrame = frame.keyFrame,
                config = frame.config,
                discontinuity = discontinuity,
            )
            val paceBurst = parts.size > BURST_PACING_THRESHOLD
            var allSent = true
            for (i in parts.indices) {
                val bytes = parts[i].datagram
                if (bytes.size > outBuf.size) outBuf = ByteArray(bytes.size)
                System.arraycopy(bytes, 0, outBuf, 0, bytes.size)
                val packet = DatagramPacket(outBuf, bytes.size, v.address, v.port)
                try {
                    sock.send(packet)
                    v.sent.incrementAndGet()
                    v.bytesSent.addAndGet(bytes.size.toLong())
                } catch (t: Throwable) {
                    L.d(TAG, "发送失败(${v.id}): ${t.message}")
                    allSent = false
                    break
                }
                // 中大型视频帧（>16 分片）采用 350µs 微间隔发送（每 16 片约 19KB），
                // 平滑 Wi-Fi 瞬时突刺丢包（保护 8 片一组的 XOR FEC），避免 delay(1) 的定时器抖动卡顿。
                if (paceBurst && (i + 1) % BURST_PACING_CHUNK == 0 && i + 1 < parts.size) {
                    java.util.concurrent.locks.LockSupport.parkNanos(BURST_PACING_NS)
                }
            }
            if (allSent) {
                v.framesSent.incrementAndGet()
            } else {
                v.dropped.incrementAndGet()
                if (frame.track == MediaEnvelope.TRACK_VIDEO && !frame.config) {
                    keyFrameRequested = true
                    v.videoDiscontinuity.set(true)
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
            queued = it.queued.get(),
            dropped = it.dropped.get(),
            sent = it.sent.get(),
            bytesSent = it.bytesSent.get(),
            framesSent = it.framesSent.get(),
        )
    }

    data class ViewerStat(
        val id: String,
        val queued: Int,
        val dropped: Long,
        val sent: Long,
        val bytesSent: Long,
        val framesSent: Long = sent,
    )

    fun stop() {
        viewers.keys.forEach { removeViewer(it) }
        runCatching { socket?.close() }
        socket = null
        L.i(TAG, "媒体发送端已停止")
    }

    companion object {
        private const val TAG = "MediaSender"
        /** 视频 60fps + 音频 ~47fps 合计约 107 帧/秒；24 帧约 220ms 缓冲。 */
        const val DEFAULT_QUEUE_CAPACITY = 24
        // 中大型视频帧每 16 分片（~19KB）微停 350µs：既打散 Wi-Fi 突刺避免连丢 2 包击穿 XOR FEC，
        // 又不叠加 delay(1) 导致的 30-45ms GOP 调度抖动。
        private const val BURST_PACING_THRESHOLD = 16
        private const val BURST_PACING_CHUNK = 16
        private const val BURST_PACING_NS = 350_000L
    }
}
