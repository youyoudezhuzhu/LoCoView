package com.jzh.locoview

import android.content.Context
import android.view.Surface
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.diagnostics.DiagnosticsCollector
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.media.decoder.DecoderReconfigurePolicy
import com.jzh.locoview.media.decoder.VideoCsdParser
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
import com.jzh.locoview.sync.video.DisplayRefreshHelper
import com.jzh.locoview.sync.video.FramePacer
import com.jzh.locoview.sync.video.VideoScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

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
    context: Context? = null,
) {
    private val decoderLock = Any()
    private val generation = AtomicLong(0)

    @Volatile private var subscriber: com.jzh.locoview.media.transport.MediaSubscriber? = null
    @Volatile private var receiver: MediaReceiver? = null
    @Volatile private var decoder: VideoDecoder? = null
    @Volatile private var audio: AudioPlayer? = null
    @Volatile private var scheduler: VideoScheduler? = null
    @Volatile private var roomClock: RoomClock? = null
    private val metrics = SyncMetrics()

    @Volatile private var volume: Float = 1f
    @Volatile private var muted: Boolean = false

    @Volatile private var audioSampleRate = 48_000
    @Volatile private var audioChannels = 2
    @Volatile private var videoWidth = 0
    @Volatile private var videoHeight = 0
    @Volatile private var videoFps = 0
    /**
     * 房间控制通道上报的期望尺寸（旋转/切画质）。
     *
     * 只用来在 SPS 到达前先按正确方向等待关键帧；解码器真正使用的尺寸以 SPS 解析结果为准。
     * 记住最后一次上报值，避免房间状态每次因聊天/成员变化重发时把 SPS 解析出的尺寸覆盖回去。
     */
    @Volatile private var hintWidth = 0
    @Volatile private var hintHeight = 0
    @Volatile private var hintFps = 0
    /** 当前解码器实际配置的尺寸；与 [videoWidth]/[videoHeight] 不一致时需要在配置帧到达后重建。 */
    @Volatile private var decoderWidth = 0
    @Volatile private var decoderHeight = 0
    @Volatile private var videoMime = "video/avc"
    @Volatile private var waitingForKeyFrame = true
    /** 编码器下发的 SPS/PPS/VPS（Annex-B），用于正确配置解码器。 */
    @Volatile private var csd: List<ByteArray> = emptyList()
    /**
     * 音频锚点：把某帧音频的「共享者采集时刻（映射到本机时钟）」与它进入
     * AudioTrack 时的流位置（纳秒）绑定。
     *
     * 这样当 AudioTrack 真实播放到 mediaTimeNanos 时，当前听到的声音对应的
     * 本地采集时刻 = audioAnchorLocalNs + (mediaTimeNanos - audioAnchorMediaNs)，
     * 与视频的 targetLocal 完全处于同一个语义域，消除固定偏移与每 3 秒 RESYNC 循环。
     */
    @Volatile private var audioAnchorLocalNs = 0L
    @Volatile private var audioAnchorMediaNs = 0L
    @Volatile private var audioAnchorTrusted = false
    @Volatile private var lastAudioDroppedForAnchor = 0L
    @Volatile private var lastAudioUnderrunsForAnchor = 0L

    private val audioFramesWritten = AtomicLong(0)
    private val lastMediaPacketAtMs = AtomicLong(0L)
    private val lastResubscribeAtMs = AtomicLong(0L)
    /** 关键帧请求节流：解码器卡住时每帧都请求会把共享端刷爆，合并成 500ms 一次。 */
    private val lastKeyFrameRequestAtMs = AtomicLong(0L)
    private val keyFrameRequestScheduled = AtomicBoolean(false)
    @Volatile private var activeUserId: String? = null
    private var renderLoopJob: Job? = null
    private var clockRefreshJob: Job? = null
    private var statsSampleJob: Job? = null

    /** 最近一次解码输出的 PTS（纳秒），供调度循环读取。 */
    @Volatile private var lastDecodedPtsNanos = -1L
    /** 最近一次送进解码器的 PTS；用于把时钟估计抖动造成的回退抹平。 */
    private var lastSubmittedPtsNanos = 0L
    private val streamEpoch = AtomicLong(0L)
    @Volatile private var activeProfile: SyncProfile = profile
    private val framePacer = FramePacer.forTargetBufferMs(
        bufferMs = targetBufferMsFor(profile),
        lateDropMs = profile.videoLateDropMs.toLong(),
        resyncMs = profile.videoResyncMs.toLong(),
    ).also { pacer ->
        pacer.roomClockProvider = { remoteNanos ->
            val rc = roomClock
            if (rc != null && rc.isTrusted && remoteNanos > 0L) {
                // RoomClock 基于 AndroidMonotonicClock (CLOCK_BOOTTIME / elapsedRealtimeNanos)，
                // 而 FramePacer / Choreographer / SurfaceFlinger 基于 System.nanoTime() (CLOCK_MONOTONIC)。
                // 二者在手机休眠后相差数分钟至数小时，必须通过当前双钟瞬时差值换算到同一单调域。
                val deltaFromNowNs = rc.toLocalPresentationNanos(remoteNanos) - clock.nanos()
                System.nanoTime() + deltaFromNowNs
            } else null
        }
    }

    /** 运行时热更新同步/稳定性模式（由房间级 syncMode 驱动，确保全房蓄水池水位一致）。 */
    fun updateSyncProfile(newProfile: SyncProfile) {
        if (activeProfile.mode == newProfile.mode) return
        activeProfile = newProfile
        val bufMs = targetBufferMsFor(newProfile)
        framePacer.reconfigure(
            bufferMs = bufMs,
            lateDropMs = newProfile.videoLateDropMs.toLong(),
            resyncMs = newProfile.videoResyncMs.toLong(),
        )
        receiver?.updateOrdererMaxWaitMs(ordererWaitMsFor(newProfile))
        metrics.profile = newProfile
        L.i(TAG, "热更新同步模式 → ${newProfile.mode.labelZh} (buffer=${bufMs}ms, drop=${newProfile.videoLateDropMs}ms)")
    }

    private fun targetBufferMsFor(p: SyncProfile): Long = when {
        p.audioBufferMs <= 60 -> 65L
        p.audioBufferMs >= 110 -> 160L
        else -> 110L
    }

    private fun ordererWaitMsFor(p: SyncProfile): Long = when {
        p.audioBufferMs <= 60 -> 50L
        p.audioBufferMs >= 110 -> 120L
        else -> 80L
    }
    private val refreshHelper: DisplayRefreshHelper? = context?.let { ctx ->
        DisplayRefreshHelper(ctx) { vsyncNs, hz ->
            framePacer.updateVsyncSample(vsyncNs, hz)
        }
    }
    private val videoQueue = ArrayBlockingQueue<Reassembler.Frame>(32)
    @Volatile private var decodeRunning = false
    @Volatile private var decodeThread: Thread? = null
    /** 最近一帧从"共享者采集时刻"到"本机收到并送入解码"的估算延迟（ms）。 */
    @Volatile private var lastE2eMs = 0.0
    /** 调度器判定严重失步，等下一帧到来时重置解码器。 */
    @Volatile private var pendingResync = false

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
        val myGen = generation.incrementAndGet()
        // 计数器按「本次观看会话」计：上一次共享/观看留下的 count.* 混进报告会误导判断
        // （例如观众的报告里出现 count.videoFramesSent）。
        diagnostics.reset()
        audioSampleRate = if (sharing.audioSampleRate > 0) sharing.audioSampleRate else 48_000
        audioChannels = if (sharing.audioChannels > 0) sharing.audioChannels else 2
        videoMime = sharing.codecMime.ifBlank { "video/avc" }
        videoWidth = sharing.captureWidth
        videoHeight = sharing.captureHeight
        videoFps = sharing.captureFps
        hintWidth = videoWidth
        hintHeight = videoHeight
        hintFps = videoFps
        refreshHelper?.start()

        val rc = RoomClock(clock, clockSync, profile)
        rc.refresh()
        roomClock = rc
        val sched = VideoScheduler(
            clock,
            maxLateMs = profile.videoLateDropMs.toLong(),
            resyncThresholdMs = profile.videoResyncMs.toLong(),
        )
        scheduler = sched

        // 1) 订阅（拿到本地接收端口）；若断网瞬间失败，按退避自动重试直到成功或 stop()
        var localPort = port
        var createdSub: com.jzh.locoview.media.transport.MediaSubscriber? = null
        activeUserId = userId
        lastMediaPacketAtMs.set(clock.millis())
        lastResubscribeAtMs.set(0L)
        lastKeyFrameRequestAtMs.set(0L)
        keyFrameRequestScheduled.set(false)
        if (host != null && ticket != null && userId != null) {
            var attempt = 0
            while (generation.get() == myGen) {
                val sub = com.jzh.locoview.media.transport.MediaSubscriber(host, port, ticket)
                try {
                    localPort = sub.subscribe(userId)
                    createdSub = sub
                    break
                } catch (t: Throwable) {
                    runCatching { sub.close() }
                    if (generation.get() != myGen) return
                    attempt++
                    val backoffMs = minOf(4_000L, 1_000L * attempt)
                    L.w(TAG, "订阅媒体流失败(#$attempt)，${backoffMs}ms 后自动重试: ${t.message}")
                    if (attempt == 1) onError("正在重连媒体流…")
                    try {
                        Thread.sleep(backoffMs)
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
        }
        // subscribe() 可能阻塞或等待重试，若期间 stop() 已调用则立即释放，避免产生僵尸会话。
        if (generation.get() != myGen) {
            runCatching { createdSub?.close() }
            return
        }
        subscriber = createdSub

        val recv = MediaReceiver(
            scope = scope,
            clock = clock,
            listener = object : MediaReceiver.Listener {
                override fun onVideoFrame(frame: Reassembler.Frame) {
                    lastMediaPacketAtMs.set(clock.millis())
                    enqueueVideoFrame(frame)
                }

                override fun onAudioFrame(frame: Reassembler.Frame, receivedNanos: Long) {
                    lastMediaPacketAtMs.set(clock.millis())
                    handleAudioFrame(frame)
                }
                override fun onNeedKeyFrame() {
                    diagnostics.inc(DiagnosticsCollector.Names.KEYFRAME_REQUESTS)
                    requestKeyFrameInternal()
                }

                override fun onVideoStreamBroken() {
                    // 参考链断了：必须停解，继续喂 P 帧只会让花屏/拖影越过下一个 IDR。
                    diagnostics.inc(DiagnosticsCollector.Names.KEYFRAME_REQUESTS)
                    diagnostics.inc(DiagnosticsCollector.Names.STREAM_BROKEN)
                    streamEpoch.incrementAndGet()
                    videoQueue.clear()
                    synchronized(decoderLock) {
                        waitingForKeyFrame = true
                        pendingResync = false
                        lastSubmittedPtsNanos = 0
                        framePacer.reset()
                        decoder?.reset()
                    }
                    requestKeyFrameInternal()
                }
            },
            port = localPort,
            // 与订阅共用同一个 socket：媒体回包发往订阅包的源端口。
            sharedSocket = createdSub?.receiveSocket,
            ordererMaxWaitMs = ordererWaitMsFor(activeProfile),
        )
        receiver = recv
        startDecodeThread(myGen)
        recv.start()

        // 每 2 秒刷新一次房间时钟（时钟本身在控制通道里持续采样）
        clockRefreshJob?.cancel()
        clockRefreshJob = scope.launch {
            while (isActive && generation.get() == myGen) {
                delay(2_000)
                if (generation.get() != myGen) break
                rc.refresh()
                val m = rc.mapping()
                metrics.clockRttNanos = m.rttNanos
                metrics.clockOffsetNanos = m.offsetNanos
                metrics.driftPpm = m.driftPpm
                metrics.clockTrusted = m.trusted
                metrics.profile = profile
                val st = recv.stats()
                metrics.packetLossRate = st.lossRate
                diagnostics.record(DiagnosticsCollector.Names.CLOCK_RTT_MS, m.rttNanos / 1e6)
                diagnostics.record(DiagnosticsCollector.Names.CLOCK_OFFSET_MS, m.offsetNanos / 1e6)
                diagnostics.record(DiagnosticsCollector.Names.DRIFT_PPM, m.driftPpm)
                diagnostics.record(DiagnosticsCollector.Names.LOSS_PCT, st.lossRate * 100)
            }
        }
        // 每秒采样：报告里必须能同时看到「收到多少帧 / 解码多少帧 / 调度丢多少帧」，
        // 否则没法判断卡顿发生在网络、解码还是同步调度。
        statsSampleJob?.cancel()
        statsSampleJob = scope.launch {
            var lastDecoded = 0L
            var lastReceived = 0L
            var lastBytes = 0L
            var lastSchedDropped = 0L
            var lastResyncs = 0L
            var lastIncomplete = 0L
            var lastUnderruns = 0L
            var lastAudioDropped = 0L
            while (isActive && generation.get() == myGen) {
                delay(1_000)
                if (generation.get() != myGen) break
                val st = runCatching { recv.stats() }.getOrNull() ?: continue
                val decoded = metrics.framesRendered
                val sc = runCatching { sched.stats() }.getOrDefault(VideoScheduler.Stats())
                diagnostics.record(DiagnosticsCollector.Names.RENDER_FPS, (decoded - lastDecoded).toDouble())
                diagnostics.record(DiagnosticsCollector.Names.RECV_FPS, (st.videoFrames - lastReceived).toDouble())
                diagnostics.record(
                    DiagnosticsCollector.Names.RECV_BITRATE,
                    (st.bytesReceived - lastBytes) * 8.0,
                )
                metrics.measuredBitrateBps = (st.bytesReceived - lastBytes) * 8
                metrics.resyncCount = sc.resyncs
                val bufMs = audio?.bufferDepthMs() ?: 0.0
                metrics.audioBufferMs = bufMs
                diagnostics.record(DiagnosticsCollector.Names.AUDIO_BUFFER_MS, bufMs)
                // 爆音只有两种来源：AudioTrack 欠载、或我们自己的队列溢出丢块。
                // 分别计数，报告里能直接看出是哪一种。
                audio?.stats()?.let { a ->
                    if (a.underruns > lastUnderruns) {
                        diagnostics.inc(DiagnosticsCollector.Names.UNDERRUNS, a.underruns - lastUnderruns)
                    }
                    if (a.droppedFrames > lastAudioDropped) {
                        diagnostics.inc(
                            DiagnosticsCollector.Names.AUDIO_DROPPED,
                            a.droppedFrames - lastAudioDropped,
                        )
                    }
                    lastUnderruns = a.underruns
                    lastAudioDropped = a.droppedFrames
                }
                diagnostics.record(DiagnosticsCollector.Names.E2E_LATENCY_MS, lastE2eMs)
                diagnostics.record(
                    DiagnosticsCollector.Names.SCHED_DROP_FPS,
                    (sc.dropped - lastSchedDropped).coerceAtLeast(0).toDouble(),
                )
                if (st.videoDroppedIncomplete > lastIncomplete) {
                    diagnostics.inc(
                        DiagnosticsCollector.Names.RECV_INCOMPLETE,
                        st.videoDroppedIncomplete - lastIncomplete,
                    )
                }
                if (sc.resyncs > lastResyncs) {
                    diagnostics.inc(DiagnosticsCollector.Names.RESYNCS, sc.resyncs - lastResyncs)
                }
                lastDecoded = decoded
                lastReceived = st.videoFrames
                lastBytes = st.bytesReceived
                lastSchedDropped = sc.dropped
                lastResyncs = sc.resyncs
                lastIncomplete = st.videoDroppedIncomplete

                // 媒体流看门狗：超过 2.5 秒没收到任何音视频包时自动重发 SUBSCRIBE + 请求 IDR，
                // 应对 Wi-Fi 漫游、短暂断联或 NAT 映射失效，无需退出重进房间。
                val nowMs = clock.millis()
                val lastPkt = lastMediaPacketAtMs.get()
                if (subscriber != null && lastPkt > 0L && nowMs - lastPkt >= 2_500L) {
                    resubscribeIfNeeded(nowMs)
                }
            }
        }
        // 订阅是异步启动的：Surface 可能先于 start() 就绪，那时尺寸未知会被跳过，
        // 这里补一次初始化，避免画面一直黑屏。
        if (VideoDecoder.SurfaceProvider.current()?.isValid == true) initDecoder()
        L.i(TAG, "媒体接收已启动 :$port mime=$videoMime ${videoWidth}x$videoHeight audio=${audioSampleRate}Hz")
    }

    /** 用户 Surface 就绪后调用；解码器在此初始化。 */
    fun attachSurface(surface: Surface) {
        synchronized(decoderLock) {
            VideoDecoder.SurfaceProvider.set(surface)
            VideoDecoder.applySurfaceFrameRate(surface, effectiveFrameRate())
            if (videoWidth <= 0 || videoHeight <= 0) {
                L.w(TAG, "还不知道视频尺寸，等首帧后再初始化解码器")
                return
            }
            initDecoderLocked()
        }
    }

    /** Surface 销毁时立即解绑并释放解码器，避免后续向失效 Surface 配置或渲染崩溃。 */
    fun detachSurface() {
        streamEpoch.incrementAndGet()
        synchronized(decoderLock) {
            VideoDecoder.SurfaceProvider.set(null)
            runCatching { decoder?.release() }
            decoder = null
            waitingForKeyFrame = true
            pendingResync = false
            lastSubmittedPtsNanos = 0
        }
    }

    private fun effectiveFrameRate(): Int {
        if (videoFps in 15..240) return videoFps
        val est = framePacer.estimatedSourceFps()
        return if (est in 15f..240f) kotlin.math.round(est).toInt() else 0
    }

    /**
     * 房间里的共享参数更新（旋转/切画质）时调用，**不重启接收会话**。
     *
     * 真正的解码器重建由紧随其后的配置帧驱动：SPS 里带着权威尺寸，
     * 先解析再重建才能保证不会把新码流灌进旧尺寸的解码器。
     * 这里只更新期望尺寸并让旧解码器先停下等关键帧，避免两者之间解码 P 帧花屏。
     */
    fun updateVideoSize(width: Int, height: Int, fps: Int = 0) {
        if (fps in 15..240 && fps != hintFps) {
            hintFps = fps
            videoFps = fps
            VideoDecoder.applySurfaceFrameRate(VideoDecoder.SurfaceProvider.current(), fps)
        }
        if (width <= 0 || height <= 0) return
        // 房间状态会因聊天/成员变化反复重发；只有尺寸真的变了才处理。
        if (width == hintWidth && height == hintHeight) return
        hintWidth = width
        hintHeight = height
        // 先按房间上报的尺寸等待关键帧（不抢 decoderLock）；
        // 解码器重建后使用配置帧里 SPS 解析出的权威尺寸。
        videoWidth = width
        videoHeight = height
        if (decoder != null && (decoderWidth != width || decoderHeight != height)) {
            waitingForKeyFrame = true
            requestKeyFrameInternal()
        }
    }

    private fun initDecoder() {
        synchronized(decoderLock) { initDecoderLocked() }
    }

    private fun initDecoderLocked() {
        val w = videoWidth
        val h = videoHeight
        if (w <= 0 || h <= 0) return
        val surf = VideoDecoder.SurfaceProvider.current()
        if (surf == null || !surf.isValid) return
        runCatching { decoder?.release() }
        decoder = null
        val dec = VideoDecoder(
            onOutputAvailable = { ptsUs ->
                lastDecodedPtsNanos = ptsUs * 1_000
                diagnostics.inc(DiagnosticsCollector.Names.VIDEO_FRAMES_DECODED)
                metrics.framesRendered = metrics.framesRendered + 1
            },
            onFrameDropped = {
                metrics.framesDropped = metrics.framesDropped + 1
                diagnostics.inc(DiagnosticsCollector.Names.DROPPED_FRAMES)
            },
        )
        dec.renderAtProvider = ::renderTimestampFor
        VideoDecoder.applySurfaceFrameRate(surf, effectiveFrameRate())
        try {
            dec.configure(videoMime, w, h, csd = csd)
            decoder = dec
            decoderWidth = w
            decoderHeight = h
            waitingForKeyFrame = true
            pendingResync = false
            lastSubmittedPtsNanos = 0
            framePacer.reset()
            requestKeyFrameInternal()
            L.i(TAG, "解码器就绪 ${w}x$h $videoMime")
        } catch (t: Throwable) {
            runCatching { dec.release() }
            L.e(TAG, "解码器初始化失败: ${t.message}", t)
        }
    }

    private fun handleAudioFrame(frame: Reassembler.Frame) {
        if (audio == null) {
            audio = AudioPlayer(clock, audioSampleRate, audioChannels, profile.audioBufferMs).also {
                it.setVolume(volume)
                it.setMuted(muted)
                runCatching { it.start() }
            }
            metrics.profile = profile
        }
        val player = audio ?: return
        if (!player.isReady) return
        val rc = roomClock
        val trusted = rc?.isTrusted == true
        val droppedNow = player.droppedFrameCount()
        val underrunsNow = player.stats().underruns
        val captureLocalNs = if (rc != null && frame.captureNanos > 0L) {
            rc.toLocalPresentationNanos(frame.captureNanos)
        } else {
            clock.nanos()
        }
        val nextFramePos = player.nextTrackFramePosition()
        val nextMediaNs = nextFramePos * 1_000_000_000L / audioSampleRate
        val driftFromAnchorNs = if (audioAnchorLocalNs > 0L) {
            kotlin.math.abs((audioAnchorLocalNs + (nextMediaNs - audioAnchorMediaNs)) - captureLocalNs)
        } else {
            Long.MAX_VALUE
        }
        // 首次、时钟刚校准、队列丢帧、AudioTrack 欠载、或音频间隙/漂移超过 80ms 时立即重锚，
        // 避免音频锚点永久偏离导致视频调度器陷入每 4 秒一次的 RESYNC 死循环。
        val needAnchor = audioAnchorLocalNs == 0L ||
            (!audioAnchorTrusted && trusted) ||
            droppedNow != lastAudioDroppedForAnchor ||
            underrunsNow != lastAudioUnderrunsForAnchor ||
            driftFromAnchorNs > 80_000_000L
        if (needAnchor) {
            audioAnchorMediaNs = nextMediaNs
            audioAnchorLocalNs = captureLocalNs
            audioAnchorTrusted = trusted
            lastAudioDroppedForAnchor = droppedNow
            lastAudioUnderrunsForAnchor = underrunsNow
        }
        val targetPlayMonoNs = if (trusted && frame.captureNanos > 0L) {
            System.nanoTime() + (captureLocalNs - clock.nanos()) + targetBufferMsFor(activeProfile) * 1_000_000L
        } else 0L
        val written = player.write(frame.payload, 0, frame.payload.size, targetPlayMonoNs)
        if (written > 0) {
            audioFramesWritten.incrementAndGet()
        } else {
            metrics.audioBufferMs = player.bufferDepthMs()
        }
    }

    private fun enqueueVideoFrame(frame: Reassembler.Frame) {
        if (videoQueue.offer(frame)) return
        videoQueue.poll()
        if (!videoQueue.offer(frame)) {
            videoQueue.clear()
            videoQueue.offer(frame)
        }
        if (!frame.config && !frame.keyFrame) {
            requestKeyFrameInternal()
        }
    }

    private fun startDecodeThread(myGen: Long) {
        decodeRunning = true
        val t = Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
            while (decodeRunning && generation.get() == myGen) {
                val frame = try {
                    videoQueue.poll(100, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                } ?: continue
                if (!decodeRunning || generation.get() != myGen) break
                // 抖动缓冲前置在压缩帧队列（锁外等待）：不占硬解输出缓冲、不饿死 queueInputBuffer。
                if (!frame.config && !(waitingForKeyFrame && !frame.keyFrame)) {
                    val epoch = streamEpoch.get()
                    val srcPtsUs = if (frame.captureNanos > 0L) frame.captureNanos / 1_000L else 0L
                    if (srcPtsUs > 0L) {
                        var waitNs = framePacer.preDecodeWaitNs(System.nanoTime(), srcPtsUs, videoQueue.size)
                        val bypassLimit = framePacer.currentBacklogBypassFrames()
                        while (waitNs > 1_000_000L && decodeRunning && generation.get() == myGen &&
                            epoch == streamEpoch.get() && videoQueue.size <= bypassLimit
                        ) {
                            LockSupport.parkNanos(waitNs.coerceAtMost(8_000_000L))
                            waitNs = framePacer.preDecodeWaitNs(System.nanoTime(), srcPtsUs, videoQueue.size)
                        }
                        if (!decodeRunning || generation.get() != myGen) break
                        if (epoch != streamEpoch.get()) continue
                    }
                }
                handleVideoFrame(frame)
            }
        }, "locoview-vdec").apply {
            isDaemon = true
            start()
        }
        decodeThread = t
    }

    private fun handleVideoFrame(frame: Reassembler.Frame) {
        val rc = roomClock
        val targetLocal = rc?.toLocalPresentationNanos(frame.captureNanos) ?: clock.nanos()
        if (rc != null) {
            // 共享者采集时刻 → 本机收到时刻：含编码、网络与缓冲排队。
            // 误差量级 = 时钟映射误差（约 RTT/2），与百毫秒级的卡顿相比可忽略。
            lastE2eMs = (clock.nanos() - targetLocal) / 1e6
            metrics.e2eLatencyMs = lastE2eMs
        }

        synchronized(decoderLock) {
            var dec = decoder
            if (dec == null && videoWidth > 0 && videoHeight > 0 &&
                VideoDecoder.SurfaceProvider.current()?.isValid == true
            ) {
                initDecoderLocked()
                dec = decoder
            }
            if (dec == null) {
                if (videoWidth <= 0) requestKeyFrameInternal()
                return
            }

            if (pendingResync) {
                // 解码器内部积压了过多旧帧（落后超过重锚阈值）：清空重来并同步重置音频锚点，
                // 避免旧的漂移锚点在冷却期结束后再次触发 RESYNC 死循环。
                pendingResync = false
                audioAnchorLocalNs = 0L
                L.w(TAG, "视频严重落后，重置解码器与音频锚点并等待关键帧")
                dec.reset()
                waitingForKeyFrame = true
                lastSubmittedPtsNanos = 0
                requestKeyFrameInternal()
            }

            if (frame.config) {
                val previousCsd = csd
                // 共享端旋转/切画质/换片源后会下发新的 SPS/PPS；尺寸以 SPS 为准。
                val parsed = VideoCsdParser.parseSize(videoMime, frame.payload)
                if (parsed != null) {
                    videoWidth = parsed.width
                    videoHeight = parsed.height
                }
                val csdChanged = previousCsd.isEmpty() ||
                    !(previousCsd.size == 1 && previousCsd[0].contentEquals(frame.payload))
                csd = listOf(frame.payload)
                val active = decoder
                // 尺寸变了（或首次拿到真实 CSD）就必须重建解码器；
                // 把新 SPS/PPS 当作带内数据喂给按旧尺寸配置的硬件解码器会直接卡死。
                val rebuild = DecoderReconfigurePolicy.needsRebuild(
                    hasDecoder = active != null,
                    configuredWidth = decoderWidth,
                    configuredHeight = decoderHeight,
                    streamWidth = videoWidth,
                    streamHeight = videoHeight,
                    csdChanged = csdChanged,
                    framesRendered = metrics.framesRendered,
                )
                if (rebuild) {
                    if (videoWidth != decoderWidth || videoHeight != decoderHeight) {
                        L.i(TAG, "视频尺寸变化 ${decoderWidth}x$decoderHeight → ${videoWidth}x$videoHeight，重建解码器")
                    } else {
                        L.i(TAG, "收到新的解码配置，重建解码器")
                    }
                    initDecoderLocked()
                    // 新解码器已经用新 CSD 配置，等紧随其后的 IDR；不要把新 CSD 再塞给旧解码器。
                    if (decoder !== active) return
                }
                decoder?.submitFrame(frame.payload, 0L, keyFrame = true, config = true)
                return
            }

            if (waitingForKeyFrame && !frame.keyFrame) {
                // 解码器必须从 IDR 开始，非关键帧先丢。
                return
            }
            if (frame.keyFrame) waitingForKeyFrame = false

            // 所有编码帧都送入解码器（丢 P 帧会破坏参考链）；
            // 直接使用发送端原始单调 captureNanos，避免 RoomClock 每 2 秒刷新破坏帧间距。
            val rawMediaNs = if (frame.captureNanos > 0L) frame.captureNanos else clock.nanos()
            val submitted = dec.submitFrame(frame.payload, monotonicPts(rawMediaNs), frame.keyFrame, config = false)
            if (!submitted) {
                L.w(TAG, "解码器未接收该帧(key=${frame.keyFrame}, ${frame.payload.size}B)，等待下一个关键帧以避免花屏")
                waitingForKeyFrame = true
                // 连关键帧都塞不进输入队列，说明解码器内部已经卡住（缓冲全被占住）。
                // flush 一次把所有输入/输出缓冲归还，否则后续关键帧也进不去，画面永久停住。
                if (frame.keyFrame) dec.reset()
                requestKeyFrameInternal()
            }
        }
    }

    /**
     * 时间戳强制单调递增。
     *
     * 时钟偏移每 2 秒重估一次，重估会让"共享者时刻 → 本地时刻"的映射轻微回退；
     * 一旦 PTS 回退，解码器会按错误的顺序呈现，旧帧压住新帧就是肉眼可见的拖影。
     */
    private fun monotonicPts(targetLocal: Long): Long {
        val pts = if (targetLocal <= lastSubmittedPtsNanos) lastSubmittedPtsNanos + 1_000_000 else targetLocal
        lastSubmittedPtsNanos = pts
        return pts
    }

    /**
     * 解码输出 → 上屏时刻。
     *
     * 以音频主时钟为基准：
     * - 视频早了 → 用带时间戳的 releaseOutputBuffer 排到未来；
     * - 晚了但在一帧容差内 → 立即上屏；
     * - 落后超过容差 → 丢帧，避免"越看越慢"；
     * - 没有音频或时钟未校准 → 立即上屏，不做伪同步。
     */
    private fun renderTimestampFor(presentationTimeUs: Long): Long {
        val nowNs = System.nanoTime()
        // 单一统一播放时间轴：由 FramePacer 唯一决策上屏时刻或迟到丢帧，不再与第二套调度器打架。
        val decision = framePacer.schedule(nowNs, presentationTimeUs)
        if (decision.drop) {
            return VideoDecoder.DROP_FRAME
        }
        return decision.renderNs
    }

    /** 当前"能被听到"的音频对应的本地单调时刻；没有音频时返回 0。 */
    private fun audioPresentationLocalNanos(): Long {
        val player = audio ?: return 0L
        val anchorLocal = audioAnchorLocalNs
        if (anchorLocal == 0L || !player.audioClock.isAnchored) return 0L
        val mediaNs = player.audioClock.mediaTimeNanos()
        return anchorLocal + (mediaNs - audioAnchorMediaNs)
    }

    private fun requestKeyFrameInternal() {
        val now = clock.millis()
        val prev = lastKeyFrameRequestAtMs.get()
        val waitMs = prev + KEYFRAME_REQUEST_INTERVAL_MS - now
        if (waitMs > 0L) {
            // 被节流的请求合并成一次「尾部请求」：解码器刚重建时不会白等一个完整间隔。
            if (!keyFrameRequestScheduled.compareAndSet(false, true)) return
            scope.launch(Dispatchers.IO) {
                delay(waitMs)
                keyFrameRequestScheduled.set(false)
                if (!decodeRunning) return@launch
                lastKeyFrameRequestAtMs.set(clock.millis())
                deliverKeyFrameRequest()
            }
            return
        }
        if (!lastKeyFrameRequestAtMs.compareAndSet(prev, now)) return
        deliverKeyFrameRequest()
    }

    private fun deliverKeyFrameRequest() {
        requestKeyFrameViaSubscriber()
        onNeedKeyFrame()
    }

    /** 请求关键帧：走订阅通道（IO 线程发 UDP 直达共享者），避免主线程 NetworkOnMainThreadException。 */
    fun requestKeyFrameViaSubscriber() {
        val sub = subscriber ?: return
        scope.launch(Dispatchers.IO) { sub.requestKeyFrame() }
    }

    /** 控制通道重连或媒体静默超时时，主动重发 UDP 订阅并等待新关键帧。 */
    fun resubscribe() {
        resubscribeIfNeeded(clock.millis(), force = true)
    }

    private fun resubscribeIfNeeded(nowMs: Long, force: Boolean = false) {
        val uid = activeUserId ?: return
        val sub = subscriber ?: return
        val prev = lastResubscribeAtMs.get()
        if (!force && nowMs - prev < 2_500L) return
        if (!lastResubscribeAtMs.compareAndSet(prev, nowMs)) return
        scope.launch(Dispatchers.IO) {
            if (sub.resubscribe(uid)) {
                synchronized(decoderLock) {
                    waitingForKeyFrame = true
                }
            }
        }
    }

    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        audio?.setVolume(volume)
    }

    fun setMuted(m: Boolean) {
        muted = m
        audio?.setMuted(m)
    }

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
            append(" · 重锚 ${metrics.resyncCount}")
            // 估算值：时钟映射误差约 RTT/2，界面上用 ≈ 标明，不能当成实测。
            if (metrics.e2eLatencyMs > 0) {
                append(" · 端到端≈${"%.0f".format(metrics.e2eLatencyMs)}ms")
            }
        }
    }

    /** 订阅/解码失败回调（由调用方决定是否提示用户）。 */
    var onError: (String) -> Unit = {}

    /** 立刻失效当前会话代数（主线程可安全调用，阻止并发中的 start() 继续拉起资源）。 */
    fun markStopping() {
        generation.incrementAndGet()
    }

    fun stop() {
        generation.incrementAndGet()
        streamEpoch.incrementAndGet()
        refreshHelper?.stop()
        decodeRunning = false
        val dt = decodeThread
        decodeThread = null
        dt?.interrupt()
        videoQueue.clear()
        clockRefreshJob?.cancel()
        clockRefreshJob = null
        statsSampleJob?.cancel()
        statsSampleJob = null
        renderLoopJob?.cancel()
        renderLoopJob = null
        val sub = subscriber
        subscriber = null
        val recv = receiver
        receiver = null
        runCatching { recv?.stop() }
        runCatching { sub?.close() }
        runCatching { dt?.join(300) }
        synchronized(decoderLock) {
            runCatching { decoder?.release() }
            decoder = null
            waitingForKeyFrame = true
            pendingResync = false
            lastSubmittedPtsNanos = 0
            lastDecodedPtsNanos = -1
            csd = emptyList()
            decoderWidth = 0
            decoderHeight = 0
        }
        runCatching { audio?.release() }
        audio = null
        scheduler = null
        roomClock = null
        audioAnchorLocalNs = 0L
        audioAnchorMediaNs = 0L
        audioAnchorTrusted = false
        lastAudioDroppedForAnchor = 0L
        lastAudioUnderrunsForAnchor = 0L
        audioFramesWritten.set(0)
        L.i(TAG, "媒体接收已停止")
    }

    private companion object {
        const val TAG = "MediaSession"
        const val KEYFRAME_REQUEST_INTERVAL_MS = 500L
    }
}
