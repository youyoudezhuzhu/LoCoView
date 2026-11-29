package com.jzh.locoview

import android.view.Surface
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.diagnostics.DiagnosticsCollector
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.media.decoder.VideoDecoder
import com.jzh.locoview.media.renderer.AudioPlayer
import com.jzh.locoview.media.transport.MediaEnvelope
import com.jzh.locoview.media.transport.MediaReceiver
import com.jzh.locoview.media.transport.MediaSender
import com.jzh.locoview.media.transport.Reassembler
import com.jzh.locoview.sync.audio.AudioClock
import com.jzh.locoview.sync.multidevice.RoomClock
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.sync.multidevice.SyncProfile
import com.jzh.locoview.sync.video.VideoScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * 接收侧媒体会话：把「网络 → 重组 → 解码/播放 → 同步调度」串起来。
 *
 * 数据流：
 * ```
 * MediaReceiver ──video frame──▶ VideoDecoder ──▶ Surface（由 PlayerScreen 提供）
 *               └─audio frame──▶ AudioPlayer ──▶ AudioClock（主时钟）
 *                                     │
 *                          VideoScheduler 用它决定 等待/渲染/丢弃/重锚
 * ```
 *
 * 关键设计：
 * - **音频先行**：收到音频就写 AudioTrack，AudioClock 立刻有锚点；
 * - **视频等解码器就绪**：Surface 还没到时先缓存关键帧之前的数据（丢弃非关键帧），
 *   因为解码器必须从 IDR 开始；
 * - **调度器只做判断不做阻塞**：`WAIT` 的等待在解码输出回调里用 `delay` 实现，
 *   避免占住解码线程。
 */
class MediaSession(
    private val scope: CoroutineScope,
    private val clock: com.jzh.locoview.core.common.MonotonicClock,
    private val diagnostics: DiagnosticsCollector,
    private val profile: SyncProfile,
    private val onNeedKeyFrame: () -> Unit,
) {
    private var subscriber: com.jzh.locoview.media.transport.MediaSubscriber? = null
    private var receiver: MediaReceiver? = null
    private var decoder: VideoDecoder? = null
    private var audio: AudioPlayer? = null
    private var scheduler: VideoScheduler? = null
    private var roomClock: RoomClock? = null
    private val metrics = SyncMetrics()

    @Volatile private var audioSampleRate = 48_000
    @Volatile private var audioChannels = 2
    @Volatile private var videoWidth = 0
    @Volatile private var videoHeight = 0
    @Volatile private var videoMime = "video/avc"
    @Volatile private var waitingForKeyFrame = true

    private val audioFramesWritten = AtomicLong(0)
    private var renderLoopJob: Job? = null

    /** 最近一次解码输出的 PTS（纳秒），供调度循环读取。 */
    @Volatile private var lastDecodedPtsNanos = -1L

    val selfMetrics: SyncMetrics get() = metrics
    val currentVideoSize: Pair<Int, Int> get() = videoWidth to videoHeight

    /**
     * 启动接收。
     *
     * @param port 媒体端口（来自房间票据响应）
     * @param sharing 当前共享参数（决定解码器格式与音频参数）
     */
    fun start(port: Int, sharing: SharingState, clockSync: com.jzh.locoview.sync.clock.ClockSync) {
        start(port, sharing, clockSync, host = null, ticket = null, userId = null)
    }

    /**
     * 完整版启动：先向共享者订阅，再用订阅用的同一个本地端口接收。
     *
     * 为什么必须用同一个端口：共享者把媒体包发回"订阅包的源端口"，
     * 换端口收不到（而且在 NAT/防火墙下还要重新放行）。
     */
    fun start(
        port: Int,
        sharing: SharingState,
        clockSync: com.jzh.locoview.sync.clock.ClockSync,
        host: String?,
        ticket: String?,
        userId: String?,
    ) {
        stop()
        audioSampleRate = if (sharing.audioSampleRate > 0) sharing.audioSampleRate else 48_000
        audioChannels = if (sharing.audioChannels > 0) sharing.audioChannels else 2
        videoMime = sharing.codecMime.ifBlank { "video/avc" }
        videoWidth = sharing.captureWidth
        videoHeight = sharing.captureHeight

        val rc = RoomClock(clock, clockSync, profile)
        rc.refresh()
        roomClock = rc
        val sched = VideoScheduler(
            clock,
            maxLateMs = profile.videoLateDropMs.toLong(),
            resyncThresholdMs = profile.videoResyncMs.toLong(),
        )
        scheduler = sched

        // 1) 订阅（拿到本地接收端口）
        var localPort = port
        if (host != null && ticket != null && userId != null) {
            val sub = com.jzh.locoview.media.transport.MediaSubscriber(host, port, ticket)
            try {
                localPort = sub.subscribe(userId)
                subscriber = sub
            } catch (t: Throwable) {
                L.e(TAG, "订阅媒体流失败: ${t.message}", t)
                onError(t.message ?: "订阅媒体流失败")
                return
            }
        }

        val recv = MediaReceiver(
            scope = scope,
            clock = clock,
            listener = object : MediaReceiver.Listener {
                override fun onVideoFrame(frame: Reassembler.Frame) = handleVideoFrame(frame)
                override fun onAudioFrame(frame: Reassembler.Frame, receivedNanos: Long) =
                    handleAudioFrame(frame)
                override fun onNeedKeyFrame() {
                    diagnostics.inc(DiagnosticsCollector.Names.KEYFRAME_REQUESTS)
                    onNeedKeyFrame()
                }
            },
            port = localPort,
        )
        receiver = recv
        recv.start()

        // 每 2 秒刷新一次房间时钟（时钟本身在控制通道里持续采样）
        scope.launch {
            while (isActive) {
                delay(2_000)
                rc.refresh()
                metrics.clockRttNanos = rc.mapping().rttNanos
                metrics.clockOffsetNanos = rc.mapping().offsetNanos
                metrics.driftPpm = rc.mapping().driftPpm
                metrics.clockTrusted = rc.mapping().trusted
                metrics.profile = profile
                val st = recv.stats()
                metrics.packetLossRate = st.lossRate
                diagnostics.record(DiagnosticsCollector.Names.CLOCK_RTT_MS, rc.mapping().rttNanos / 1e6)
                diagnostics.record(DiagnosticsCollector.Names.CLOCK_OFFSET_MS, rc.mapping().offsetNanos / 1e6)
                diagnostics.record(DiagnosticsCollector.Names.DRIFT_PPM, rc.mapping().driftPpm)
                diagnostics.record(DiagnosticsCollector.Names.LOSS_PCT, st.lossRate * 100)
            }
        }
        L.i(TAG, "媒体接收已启动 :$port mime=$videoMime ${videoWidth}x$videoHeight audio=${audioSampleRate}Hz")
    }

    /** 用户 Surface 就绪后调用；解码器在此初始化。 */
    fun attachSurface(surface: Surface) {
        VideoDecoder.SurfaceProvider.set(surface)
        if (videoWidth <= 0 || videoHeight <= 0) {
            L.w(TAG, "还不知道视频尺寸，等首帧后再初始化解码器")
            return
        }
        initDecoder()
    }

    private fun initDecoder() {
        val w = videoWidth
        val h = videoHeight
        if (w <= 0 || h <= 0) return
        decoder?.release()
        val dec = VideoDecoder { ptsUs ->
            lastDecodedPtsNanos = ptsUs * 1_000
            diagnostics.record(DiagnosticsCollector.Names.RENDER_FPS, 1.0)
            metrics.framesRendered = metrics.framesRendered + 1
        }
        try {
            dec.configure(videoMime, w, h, csd = emptyList())
            decoder = dec
            waitingForKeyFrame = true
            onNeedKeyFrame()
            L.i(TAG, "解码器就绪 ${w}x$h $videoMime")
        } catch (t: Throwable) {
            L.e(TAG, "解码器初始化失败: ${t.message}", t)
        }
    }

    private fun handleAudioFrame(frame: Reassembler.Frame) {
        if (audio == null) {
            audio = AudioPlayer(clock, audioSampleRate, audioChannels).also {
                runCatching { it.start() }
            }
            metrics.profile = profile
        }
        val player = audio ?: return
        if (!player.isReady) return
        val written = player.write(frame.payload, 0, frame.payload.size)
        if (written > 0) {
            audioFramesWritten.incrementAndGet()
        } else {
            metrics.audioBufferMs = player.bufferDepthMs()
        }
    }

    private fun handleVideoFrame(frame: Reassembler.Frame) {
        val dec = decoder
        if (dec == null) {
            // 尺寸未知但收到了首帧：从帧里估计不了尺寸（需解 SPS），
            // 所以依赖房间状态里的 captureWidth/Height。若仍为 0，请求关键帧等下次。
            if (videoWidth <= 0) onNeedKeyFrame()
            return
        }
        if (waitingForKeyFrame && !frame.keyFrame && !frame.config) {
            // 解码器必须从 IDR 开始，非关键帧先丢
            return
        }
        if (frame.config) {
            dec.submitFrame(frame.payload, frame.captureNanos, keyFrame = true)
            return
        }
        if (frame.keyFrame) waitingForKeyFrame = false

        // 同步判断：目标呈现时刻 vs 音频时钟
        val rc = roomClock
        val sched = scheduler ?: return
        val targetLocal = rc?.toLocalPresentationNanos(frame.captureNanos) ?: clock.nanos()
        val audioNow = audio?.audioClock?.mediaTimeNanos() ?: 0L
        val decision = if (audioNow > 0) {
            sched.decide(frameMediaNs = targetLocal, audioMediaNs = clock.nanos())
        } else {
            // 无音频（用户关闭/采集失败）：视频自走，不做音画对齐
            VideoScheduler.Result(VideoScheduler.Decision.RENDER_NOW, 0, 0, 0)
        }
        metrics.onAvSkew((targetLocal - clock.nanos()) / 1000)
        when (decision.decision) {
            VideoScheduler.Decision.WAIT -> {
                // 交给调度循环：这里直接送解码（解码本身有延迟），等 → 采用"提前送、按需渲染"
                dec.submitFrame(frame.payload, frame.captureNanos, frame.keyFrame)
            }
            VideoScheduler.Decision.RENDER_NOW -> {
                dec.submitFrame(frame.payload, frame.captureNanos, frame.keyFrame)
            }
            VideoScheduler.Decision.DROP -> {
                metrics.framesDropped = metrics.framesDropped + 1
                diagnostics.inc(DiagnosticsCollector.Names.DROPPED_FRAMES)
            }
            VideoScheduler.Decision.RESYNC -> {
                metrics.resyncCount = metrics.resyncCount + 1
                diagnostics.inc(DiagnosticsCollector.Names.RESYNCS)
                waitingForKeyFrame = true
                dec.reset()
                onNeedKeyFrame()
            }
        }
    }

    /** 请求关键帧：优先走订阅通道（UDP 直达共享者），不行再等房间侧。 */
    fun requestKeyFrameViaSubscriber() {
        subscriber?.requestKeyFrame()
    }

    fun setVolume(v: Float) = audio?.setVolume(v)
    fun setMuted(m: Boolean) = audio?.setMuted(m)
    fun audioBufferMs(): Double = audio?.bufferDepthMs() ?: 0.0

    fun statsText(): String {
        val st = receiver?.stats()
        return buildString {
            append("解码 ${metrics.framesRendered} 帧")
            if (st != null) {
                append(" · 丢包 ${"%.1f".format(st.lossRate * 100)}%")
                append(" · 重组丢帧 ${st.videoDroppedIncomplete}")
            }
            append(" · 时钟 RTT ${"%.1f".format(metrics.clockRttNanos / 1e6)}ms")
            append(" · 音画偏差 P95 ${"%.1f".format(metrics.avSkewP95Ms())}ms")
        }
    }

    /** 订阅/解码失败回调（由调用方决定是否提示用户）。 */
    var onError: (String) -> Unit = {}

    fun stop() {
        runCatching { subscriber?.close() }
        subscriber = null
        runCatching { receiver?.stop() }
        receiver = null
        runCatching { decoder?.release() }
        decoder = null
        runCatching { audio?.release() }
        audio = null
        scheduler = null
        roomClock = null
        renderLoopJob?.cancel()
        renderLoopJob = null
        waitingForKeyFrame = true
        lastDecodedPtsNanos = -1
        L.i(TAG, "媒体接收已停止")
    }

    private companion object { const val TAG = "MediaSession" }
}
