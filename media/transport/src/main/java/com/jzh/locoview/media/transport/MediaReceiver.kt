package com.jzh.locoview.media.transport

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * 媒体接收端。
 *
 * 职责：收 UDP 包 → 重组 → 回调（视频进解码器、音频进 AudioTrack）。
 *
 * 关键设计：
 * - **独立接收线程 + 小 socket 缓冲**：`receiveBufferSize` 调大（1MB）以免内核丢包，
 *   但**应用层不排队**——重组器只保留"还没到齐且未过期"的帧；
 * - **丢包检测**：按 seq 的间隙统计丢包率，用于诊断与"是否需要请求关键帧"；
 * - **关键帧请求**：连续丢包导致无法解码时，回调 [Listener.onNeedKeyFrame]，
 *   由上层通过控制通道通知房主/共享者。
 */
class MediaReceiver(
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val listener: Listener,
    private val port: Int,
    /**
     * 可选：复用订阅时已经绑定的 socket。
     *
     * 观看者的订阅包与媒体回包必须共用同一个源端口；如果这里再 bind 一次，
     * 轻则 `BindException`，重则收不到共享者发往订阅源端口的包。
     */
    private val sharedSocket: DatagramSocket? = null,
    ordererMaxWaitMs: Long = 80L,
) {
    interface Listener {
        fun onVideoFrame(frame: Reassembler.Frame)
        fun onAudioFrame(frame: Reassembler.Frame, receivedNanos: Long)
        /** 需要关键帧（连续丢包/刚加入）。 */
        fun onNeedKeyFrame()

        /**
         * 视频参考链已断（整帧丢失、顺序无法恢复）。
         *
         * 与"请求关键帧"的区别：这里必须**停止解码**，否则解码器会拿缺少参考帧的
         * P 帧继续解，花屏/拖影会一直传播到下一个 IDR。默认退化为只请求关键帧，
         * 能重置解码器的一方（App 层的 MediaSession）应覆盖它。
         */
        fun onVideoStreamBroken() {
            onNeedKeyFrame()
        }
    }

    private var socket: DatagramSocket? = null
    private var job: Job? = null
    private var sweepJob: Job? = null
    private val videoReassembler = Reassembler(maxInFlight = 32, ttlNanos = 200_000_000L)
    private val audioReassembler = Reassembler(maxInFlight = 64, ttlNanos = 120_000_000L)
    /** 关键帧分片多、后到的 P 帧可能先收齐；按 frameId 还原发送顺序。 */
    private val videoOrderer = FrameOrderer(maxWaitMs = ordererMaxWaitMs, maxBuffered = 16)

    /** 运行时热更新重排等待窗口（例如切到稳定模式放宽至 120ms，减少单包抖动误触发整链重置）。 */
    fun updateOrdererMaxWaitMs(ms: Long) {
        videoOrderer.maxWaitMs = ms.coerceIn(30L, 200L)
    }

    private val packetsReceived = AtomicLong(0)
    private val packetsLost = AtomicLong(0)
    private val bytesReceived = AtomicLong(0)
    private var highestSeq = -1
    private var lastKeyFrameAtMs = 0L
    @Volatile private var running = false

    fun start() {
        val sock = (sharedSocket ?: DatagramSocket(port)).apply {
            // 无论是否复用订阅 socket，都必须放大内核 UDP 接收缓冲（2MB），
            // 否则 1440P/28Mbps 大关键帧瞬发上百个分片会直接冲爆默认 ~200KB 缓冲导致丢包花屏。
            runCatching { receiveBufferSize = 2 * 1024 * 1024 }
            runCatching { soTimeout = 500 }
        }
        socket = sock
        running = true
        job = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(MediaEnvelope.MAX_DATAGRAM_BYTES + 64)
            while (isActive && running) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    onPacket(pkt, buf)
                } catch (t: SocketTimeoutException) {
                    // 正常：用于周期性检查退出
                } catch (t: Throwable) {
                    if (!running) break
                    L.d(TAG, "接收异常: ${t.message}")
                }
            }
        }
        sweepJob = scope.launch {
            while (isActive && running) {
                delay(100)
                val now = clock.nanos()
                videoReassembler.evictExpired(now)
                audioReassembler.evictExpired(now)
            }
        }
        L.i(TAG, "媒体接收端已启动 :$port")
    }

    private fun onPacket(pkt: DatagramPacket, buf: ByteArray) {
        val parsed = MediaEnvelope.parse(buf, pkt.length) ?: return
        packetsReceived.incrementAndGet()
        bytesReceived.addAndGet(pkt.length.toLong())
        val now = clock.nanos()
        if (parsed.header.track == MediaEnvelope.TRACK_VIDEO) {
            detectLoss(parsed.header.seq)
            val frame = videoReassembler.onPacket(parsed, now) ?: return
            val out = videoOrderer.push(frame, now / 1_000_000)
            val senderBroken = (frame.discontinuity && !frame.keyFrame && !frame.config) ||
                out.frames.any { it.discontinuity && !it.keyFrame && !it.config }
            if (out.gap || senderBroken) {
                // 丢了参考帧（本地空洞或发送端队列丢帧标记）：先让上层请求 IDR 并暂停解码，避免花屏/拖影扩散。
                L.w(TAG, "视频流断层: localGap=${out.gap} senderDiscontinuity=$senderBroken frameId=${frame.frameId} key=${frame.keyFrame}")
                lastKeyFrameAtMs = clock.millis()
                listener.onVideoStreamBroken()
            }
            out.frames.forEach(::deliverVideoFrame)
        } else {
            val frame = audioReassembler.onPacket(parsed, now) ?: return
            listener.onAudioFrame(frame, clock.nanos())
        }
    }

    private fun deliverVideoFrame(frame: Reassembler.Frame) {
        if (frame.config) {
            // 配置帧（SPS/PPS）也交给解码器，但不参与调度
            listener.onVideoFrame(frame)
            return
        }
        if (frame.keyFrame) lastKeyFrameAtMs = clock.millis()
        // 长时间没有关键帧 → 请求
        if (!frame.keyFrame && clock.millis() - lastKeyFrameAtMs > KEYFRAME_REQUEST_MS) {
            lastKeyFrameAtMs = clock.millis()
            listener.onNeedKeyFrame()
        }
        listener.onVideoFrame(frame)
    }

    internal fun detectLoss(seq: Int) {
        if (highestSeq >= 0) {
            val diff = ((seq - highestSeq) and 0xFFFF).let { d -> if (d >= 0x8000) d - 0x10000 else d }
            when {
                diff > 0 -> {
                    val gap = diff - 1
                    if (gap in 1..100) packetsLost.addAndGet(gap.toLong())
                    highestSeq = seq
                }
                diff < 0 -> {
                    // 乱序迟到的包：之前被当成丢失计入过，这里扣回（下限 0），避免误报高丢包。
                    val back = -diff
                    if (back in 1..100) {
                        packetsLost.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
                    }
                }
            }
        } else {
            highestSeq = seq
        }
    }

    fun stats(): Stats {
        val rx = packetsReceived.get()
        val lost = packetsLost.get()
        val total = rx + lost
        val st = videoReassembler.stats()
        return Stats(
            packetsReceived = rx,
            packetsLost = lost,
            lossRate = if (total > 0) lost.toDouble() / total else 0.0,
            videoFrames = st.deliveredFrames,
            videoDroppedIncomplete = st.droppedIncomplete,
            audioFrames = audioReassembler.stats().deliveredFrames,
            bytesReceived = bytesReceived.get(),
            fecRecovered = st.fecRecoveredPackets,
        )
    }

    data class Stats(
        val packetsReceived: Long,
        val packetsLost: Long,
        val lossRate: Double,
        val videoFrames: Long,
        val videoDroppedIncomplete: Long,
        val audioFrames: Long,
        val bytesReceived: Long = 0,
        val fecRecovered: Long = 0,
    )

    fun stop() {
        running = false
        job?.cancel(); sweepJob?.cancel()
        // 复用订阅 socket 时由 MediaSubscriber 负责关闭：这里再关一次会让
        // 接收线程的 recv 与关闭并发踩到同一个 fd。
        if (sharedSocket == null) runCatching { socket?.close() }
        socket = null
        highestSeq = -1
        videoReassembler.reset()
        audioReassembler.reset()
        videoOrderer.reset()
        L.i(TAG, "媒体接收端已停止")
    }

    private companion object {
        const val TAG = "MediaReceiver"
        // 健康码流兜底关键帧间隔：仅在长达 10 秒完全未见 IDR 时补请求，
        // 避免每 3 秒对正常流强插 IDR 造成码率尖峰与微卡顿（断帧时会立即走 onVideoStreamBroken）。
        const val KEYFRAME_REQUEST_MS = 10_000L
    }
}
