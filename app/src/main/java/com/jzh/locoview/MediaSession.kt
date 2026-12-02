package com.jzh.locoview

import android.view.Surface
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.diagnostics.DiagnosticsCollector
import com.jzh.locoview.core.diagnostics.PcmWavRecorder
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
import java.io.File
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
    /** 接收音频录音目录；为 null 时「录制接收音频」开关不生效。 */
    private val recordingsDir: File? = null,
    recordReceivedAudio: Boolean = false,
) {
    @Volatile private var recordReceivedAudio = recordReceivedAudio
    @Volatile private var recorder: PcmWavRecorder? = null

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

    private val audioFramesWritten = AtomicLong(0)
    private var renderLoopJob: Job? = null
    private var clockRefreshJob: Job? = null
    private var statsSampleJob: Job? = null

    /** 最近一次解码输出的 PTS（纳秒），供调度循环读取。 */
    @Volatile private var lastDecodedPtsNanos = -1L
    /** 最近一次送进解码器的 PTS；用于把时钟估计抖动造成的回退抹平。 */
    private var lastSubmittedPtsNanos = 0L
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
        var createdSub: com.jzh.locoview.media.transport.MediaSubscriber? = null
        if (host != null && ticket != null && userId != null) {
            val sub = com.jzh.locoview.media.transport.MediaSubscriber(host, port, ticket)
            try {
                localPort = sub.subscribe(userId)
                createdSub = sub
            } catch (t: Throwable) {
                runCatching { sub.close() }
                if (generation.get() != myGen) return
                L.e(TAG, "订阅媒体流失败: ${t.message}", t)
                onError(t.message ?: "订阅媒体流失败")
                return
            }
        }
        // subscribe() 最多阻塞 1.5s，若期间 stop() 已调用则立即释放，避免产生僵尸会话。
        if (generation.get() != myGen) {
            runCatching { createdSub?.close() }
            return
        }
        subscriber = createdSub

        val recv = MediaReceiver(
            scope = scope,
            clock = clock,
            listener = object : MediaReceiver.Listener {
                override fun onVideoFrame(frame: Reassembler.Frame) = handleVideoFrame(frame)
                override fun onAudioFrame(frame: Reassembler.Frame, receivedNanos: Long) =
                    handleAudioFrame(frame)
                override fun onNeedKeyFrame() {
                    diagnostics.inc(DiagnosticsCollector.Names.KEYFRAME_REQUESTS)
                    requestKeyFrameInternal()
                }

                override fun onVideoStreamBroken() {
                    // 参考链断了：必须停解，继续喂 P 帧只会让花屏/拖影越过下一个 IDR。
                    diagnostics.inc(DiagnosticsCollector.Names.KEYFRAME_REQUESTS)
                    // 与"3 秒没关键帧"的超时请求分开计数：报告里两者比例能区分
                    // 「丢包打断参考链」和「关键帧迟迟不到」。
                    diagnostics.inc(DiagnosticsCollector.Names.STREAM_BROKEN)
                    synchronized(decoderLock) {
                        waitingForKeyFrame = true
                        pendingResync = false
                        lastSubmittedPtsNanos = 0
                        decoder?.reset()
                    }
                    requestKeyFrameInternal()
                }
            },
            port = localPort,
            // 与订阅共用同一个 socket：媒体回包发往订阅包的源端口。
            sharedSocket = createdSub?.receiveSocket,
        )
        receiver = recv
        if (recordReceivedAudio) startRecorder()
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
            var lastWavDropped = 0L
            var wavCapLogged = false
            var wavErrorLogged = false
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
                // 录音是否忠实：写入字节数持续增长，且丢块计数不增长。
                recorder?.let { r ->
                    diagnostics.record(DiagnosticsCollector.Names.WAV_BYTES, r.bytesWritten.toDouble())
                    val dropped = r.droppedBytes
                    if (dropped > lastWavDropped) {
                        diagnostics.inc(DiagnosticsCollector.Names.WAV_DROPPED, dropped - lastWavDropped)
                    }
                    lastWavDropped = dropped
                    if (r.capReached && !wavCapLogged) {
                        wavCapLogged = true
                        L.w(TAG, "接收音频录音达到 5 分钟上限，已停止写入 ${r.output.name}")
                    }
                    val err = r.writeError
                    if (err != null && !wavErrorLogged) {
                        wavErrorLogged = true
                        L.w(TAG, "接收音频录音写盘失败: ${err.message}")
                    }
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
            if (videoWidth <= 0 || videoHeight <= 0) {
                L.w(TAG, "还不知道视频尺寸，等首帧后再初始化解码器")
                return
            }
            initDecoderLocked()
        }
    }

    /** Surface 销毁时立即解绑并释放解码器，避免后续向失效 Surface 配置或渲染崩溃。 */
    fun detachSurface() {
        synchronized(decoderLock) {
            VideoDecoder.SurfaceProvider.set(null)
            runCatching { decoder?.release() }
            decoder = null
            waitingForKeyFrame = true
            pendingResync = false
            lastSubmittedPtsNanos = 0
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
        try {
            dec.configure(videoMime, w, h, csd = csd)
            decoder = dec
            waitingForKeyFrame = true
            pendingResync = false
            lastSubmittedPtsNanos = 0
            requestKeyFrameInternal()
            L.i(TAG, "解码器就绪 ${w}x$h $videoMime")
        } catch (t: Throwable) {
            runCatching { dec.release() }
            L.e(TAG, "解码器初始化失败: ${t.message}", t)
        }
    }

    private fun handleAudioFrame(frame: Reassembler.Frame) {
        // 调试录音记录的是「网络上实际收到的 PCM」——在送入 AudioTrack 之前取样，
        // 这样 WAV 里的断点/跳变就能直接归因到网络/重组，而不是播放链路。
        recorder?.write(frame.payload, 0, frame.payload.size)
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
        val needAnchor = audioAnchorLocalNs == 0L ||
            (!audioAnchorTrusted && trusted) ||
            droppedNow != lastAudioDroppedForAnchor
        if (needAnchor) {
            val captureLocalNs = if (rc != null && frame.captureNanos > 0L) {
                rc.toLocalPresentationNanos(frame.captureNanos)
            } else {
                clock.nanos()
            }
            val nextFramePos = player.nextTrackFramePosition()
            audioAnchorMediaNs = nextFramePos * 1_000_000_000L / audioSampleRate
            audioAnchorLocalNs = captureLocalNs
            audioAnchorTrusted = trusted
            lastAudioDroppedForAnchor = droppedNow
        }
        val written = player.write(frame.payload, 0, frame.payload.size)
        if (written > 0) {
            audioFramesWritten.incrementAndGet()
        } else {
            metrics.audioBufferMs = player.bufferDepthMs()
        }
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
                // 解码器内部积压了过多旧帧（落后超过重锚阈值）：清空重来。
                // 只丢输出帧是没用的——积压还在，画面会一直卡住。
                pendingResync = false
                L.w(TAG, "视频严重落后，重置解码器并等待关键帧")
                dec.reset()
                waitingForKeyFrame = true
                lastSubmittedPtsNanos = 0
                requestKeyFrameInternal()
            }

            if (frame.config) {
                val firstCsd = csd.isEmpty()
                csd = listOf(frame.payload)
                // 解码器若在拿到 SPS/PPS 之前就初始化了，且还没输出过画面，则用真实 CSD 重建。
                if (firstCsd && metrics.framesRendered == 0L) {
                    initDecoderLocked()
                    if (decoder !== dec) return
                }
                decoder?.submitFrame(frame.payload, monotonicPts(targetLocal), keyFrame = true)
                return
            }

            if (waitingForKeyFrame && !frame.keyFrame) {
                // 解码器必须从 IDR 开始，非关键帧先丢。
                return
            }
            if (frame.keyFrame) waitingForKeyFrame = false

            // 所有编码帧都送入解码器（丢 P 帧会破坏参考链）；
            // 真正的"等待/渲染/丢弃"在解码输出时按音频时钟决定。
            dec.submitFrame(frame.payload, monotonicPts(targetLocal), frame.keyFrame)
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
        val targetLocalNs = presentationTimeUs * 1_000
        val audioLocalNs = audioPresentationLocalNanos()
        if (audioLocalNs <= 0L || roomClock?.isTrusted != true) return System.nanoTime()
        val sched = scheduler ?: return System.nanoTime()
        val decision = sched.decide(frameMediaNs = targetLocalNs, audioMediaNs = audioLocalNs)
        metrics.onAvSkew((targetLocalNs - audioLocalNs) / 1000)
        diagnostics.record(
            DiagnosticsCollector.Names.AV_SKEW_MS,
            (targetLocalNs - audioLocalNs) / 1e6,
        )
        return when (decision.decision) {
            VideoScheduler.Decision.WAIT -> {
                diagnostics.record(
                    DiagnosticsCollector.Names.SCHED_WAIT_MS,
                    decision.waitMs.toDouble(),
                )
                val aheadNs = targetLocalNs - audioLocalNs
                // 映射异常（例如首次校准）时不要冻结画面。
                if (aheadNs > 1_500_000_000L) System.nanoTime()
                else System.nanoTime() + aheadNs.coerceAtMost(500_000_000L)
            }
            VideoScheduler.Decision.RENDER_NOW -> System.nanoTime()
            VideoScheduler.Decision.RESYNC -> {
                // 记下来，下一帧到来时真正重置解码器；在这里直接 reset 会动到
                // 正在执行的 drain()。
                pendingResync = true
                VideoDecoder.DROP_FRAME
            }
            VideoScheduler.Decision.DROP -> VideoDecoder.DROP_FRAME
        }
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
        requestKeyFrameViaSubscriber()
        onNeedKeyFrame()
    }

    /** 请求关键帧：走订阅通道（IO 线程发 UDP 直达共享者），避免主线程 NetworkOnMainThreadException。 */
    fun requestKeyFrameViaSubscriber() {
        val sub = subscriber ?: return
        scope.launch(Dispatchers.IO) { sub.requestKeyFrame() }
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

    /**
     * 运行时开关「录制接收音频」。
     *
     * 开始观看之后再打开也能立即生效（从下一帧音频开始录）；
     * 关闭时把已收到的数据写完并回填 WAV 长度。
     */
    fun setRecordingEnabled(enabled: Boolean) {
        recordReceivedAudio = enabled
        if (enabled) {
            // 会话还没启动时只记住开关，start() 会按最新值开始录。
            if (receiver != null) startRecorder()
        } else {
            stopRecorder()
        }
    }

    private fun startRecorder() {
        if (recorder != null) return
        val dir = recordingsDir ?: return
        runCatching {
            val rec = PcmWavRecorder.create(dir, audioSampleRate, audioChannels)
            rec.start()
            recorder = rec
            L.i(TAG, "开始录制接收音频 ${rec.output.absolutePath}")
        }.onFailure { L.w(TAG, "无法开始录制接收音频: ${it.message}") }
    }

    private fun stopRecorder() {
        val rec = recorder ?: return
        recorder = null
        runCatching { rec.stop() }
        L.i(
            TAG,
            "接收音频录制结束 ${rec.output.absolutePath} " +
                "${rec.bytesWritten / 1024}KB 丢弃 ${rec.droppedBytes}B",
        )
    }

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
        stopRecorder()
        synchronized(decoderLock) {
            runCatching { decoder?.release() }
            decoder = null
            waitingForKeyFrame = true
            pendingResync = false
            lastSubmittedPtsNanos = 0
            lastDecodedPtsNanos = -1
            csd = emptyList()
        }
        runCatching { audio?.release() }
        audio = null
        scheduler = null
        roomClock = null
        audioAnchorLocalNs = 0L
        audioAnchorMediaNs = 0L
        audioAnchorTrusted = false
        lastAudioDroppedForAnchor = 0L
        audioFramesWritten.set(0)
        L.i(TAG, "媒体接收已停止")
    }

    private companion object { const val TAG = "MediaSession" }
}
