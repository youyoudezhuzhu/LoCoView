package com.jzh.locoview.tv

import android.content.Context
import android.os.Debug
import android.view.Surface
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.media.decoder.DecoderReconfigurePolicy
import com.jzh.locoview.media.decoder.VideoCsdParser
import com.jzh.locoview.media.decoder.VideoDecoder
import com.jzh.locoview.media.renderer.AudioPlayer
import com.jzh.locoview.media.transport.MediaReceiver
import com.jzh.locoview.media.transport.MediaSubscriber
import com.jzh.locoview.media.transport.Reassembler
import com.jzh.locoview.sync.clock.ClockSync
import com.jzh.locoview.sync.multidevice.RoomClock
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.sync.multidevice.SyncProfile
import com.jzh.locoview.sync.video.DisplayRefreshHelper
import com.jzh.locoview.sync.video.FramePacer
import com.jzh.locoview.sync.video.VideoScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

/**
 * TV 端超轻量媒体接收会话：仅包含「UDP 收流 → 硬解上屏（SurfaceView）+ 音画同步 + 断联看门狗」，
 * 不做逐帧诊断打点与内存统计，把 TV 端 CPU / 内存占用压到最低。
 */
class TvMediaSession(
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val profile: SyncProfile,
    context: Context? = null,
    @Volatile private var immediateRender: Boolean = false,
) {
    private val decoderLock = Any()
    private val generation = AtomicLong(0)

    @Volatile private var subscriber: MediaSubscriber? = null
    @Volatile private var receiver: MediaReceiver? = null
    @Volatile private var decoder: VideoDecoder? = null
    @Volatile private var audio: AudioPlayer? = null
    @Volatile private var scheduler: VideoScheduler? = null
    @Volatile private var roomClock: RoomClock? = null
    val metrics = SyncMetrics()

    @Volatile private var volume: Float = 1f
    @Volatile private var muted: Boolean = false
    @Volatile private var audioSampleRate = 48_000
    @Volatile private var audioChannels = 2
    @Volatile private var videoWidth = 0
    @Volatile private var videoHeight = 0
    @Volatile private var videoFps = 0
    /** 房间控制通道上报的期望尺寸；解码器真正尺寸以 SPS 解析为准。 */
    @Volatile private var hintWidth = 0
    @Volatile private var hintHeight = 0
    @Volatile private var hintFps = 0
    /** 当前解码器实际配置的尺寸；与 [videoWidth]/[videoHeight] 不一致时需要在配置帧到达后重建。 */
    @Volatile private var decoderWidth = 0
    @Volatile private var decoderHeight = 0
    @Volatile private var videoMime = "video/avc"
    @Volatile private var waitingForKeyFrame = true
    @Volatile private var csd: List<ByteArray> = emptyList()

    @Volatile private var audioAnchorLocalNs = 0L
    @Volatile private var audioAnchorMediaNs = 0L
    @Volatile private var audioAnchorTrusted = false
    @Volatile private var lastAudioDroppedForAnchor = 0L
    @Volatile private var lastAudioUnderrunsForAnchor = 0L

    private val lastMediaPacketAtMs = AtomicLong(0L)
    private val lastResubscribeAtMs = AtomicLong(0L)
    private val lastKeyFrameRequestAtMs = AtomicLong(0L)
    private val keyFrameRequestScheduled = AtomicBoolean(false)
    @Volatile private var lastPerfLogAtMs = 0L
    @Volatile private var activeUserId: String? = null
    private var watchdogJob: Job? = null

    @Volatile private var lastSubmittedPtsNanos = 0L
    @Volatile private var pendingResync = false
    private val streamEpoch = AtomicLong(0L)
    @Volatile private var activeProfile: SyncProfile = profile
    private val framePacer = FramePacer.forTargetBufferMs(
        bufferMs = targetBufferMsFor(profile),
        lateDropMs = maxOf(profile.videoLateDropMs.toLong(), 120L),
        resyncMs = maxOf(profile.videoResyncMs.toLong(), 600L),
    ).also { pacer ->
        pacer.roomClockProvider = { remoteNanos ->
            val rc = roomClock
            if (rc != null && rc.isTrusted && remoteNanos > 0L) {
                // 换算 CLOCK_BOOTTIME (RoomClock) → CLOCK_MONOTONIC (FramePacer / SurfaceFlinger)。
                val deltaFromNowNs = rc.toLocalPresentationNanos(remoteNanos) - clock.nanos()
                System.nanoTime() + deltaFromNowNs
            } else null
        }
    }

    /** 运行时热更新同步/稳定性模式（由房间级 syncMode 驱动，确保 TV 与手机端蓄水池水位一致）。 */
    fun updateSyncProfile(newProfile: SyncProfile) {
        if (activeProfile.mode == newProfile.mode) return
        activeProfile = newProfile
        val bufMs = targetBufferMsFor(newProfile)
        framePacer.reconfigure(
            bufferMs = bufMs,
            lateDropMs = maxOf(newProfile.videoLateDropMs.toLong(), 120L),
            resyncMs = maxOf(newProfile.videoResyncMs.toLong(), 600L),
        )
        receiver?.updateOrdererMaxWaitMs(ordererWaitMsFor(newProfile))
        metrics.profile = newProfile
        L.i(TAG, "TV 热更新同步模式 → ${newProfile.mode.labelZh} (buffer=${bufMs}ms)")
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
    private val videoQueue = ArrayBlockingQueue<Reassembler.Frame>(VIDEO_QUEUE_CAPACITY)
    @Volatile private var decodeRunning = false
    @Volatile private var decodeThread: Thread? = null
    @Volatile private var prevPerfRenderCount = 0L
    @Volatile private var prevPerfPresentCount = 0L
    @Volatile private var prevPerfLogMs = 0L
    @Volatile private var prevRxFrameNs = 0L
    @Volatile private var prevPtsUs = 0L
    @Volatile private var prevRenderNs = 0L
    @Volatile private var prevPresentNs = 0L
    private val rxGaps = GapRing()
    private val ptsGaps = GapRing()
    private val renGaps = GapRing()
    private val presentGaps = GapRing()
    private val burstFrames = AtomicLong(0L)
    private val presentedCount = AtomicLong(0L)

    var onError: (String) -> Unit = {}

    fun start(
        port: Int,
        sharing: SharingState,
        clockSync: ClockSync,
        host: String,
        ticket: String?,
        userId: String?,
    ) {
        stop()
        val myGen = generation.incrementAndGet()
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
        // TV 端音频 HAL 缓冲通常比手机更大，放宽视频迟到容差到至少 120ms，避免误丢大量已解码帧。
        scheduler = VideoScheduler(
            clock,
            maxLateMs = maxOf(profile.videoLateDropMs.toLong(), 120L),
            resyncThresholdMs = maxOf(profile.videoResyncMs.toLong(), 600L),
        )

        activeUserId = userId
        lastMediaPacketAtMs.set(clock.millis())
        lastResubscribeAtMs.set(0L)
        lastKeyFrameRequestAtMs.set(0L)
        keyFrameRequestScheduled.set(false)
        lastPerfLogAtMs = 0L

        var localPort = port
        var createdSub: MediaSubscriber? = null
        if (ticket != null && userId != null) {
            var attempt = 0
            while (generation.get() == myGen) {
                val sub = MediaSubscriber(host, port, ticket)
                try {
                    localPort = sub.subscribe(userId)
                    createdSub = sub
                    break
                } catch (t: Throwable) {
                    runCatching { sub.close() }
                    if (generation.get() != myGen) return
                    attempt++
                    val backoffMs = minOf(4_000L, 1_000L * attempt)
                    if (attempt == 1) onError("正在连接媒体流…")
                    try {
                        Thread.sleep(backoffMs)
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
        }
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

                override fun onNeedKeyFrame() = requestKeyFrameViaSubscriber()

                override fun onVideoStreamBroken() {
                    L.w(TAG, "视频参考链断裂，重置解码器等待关键帧")
                    streamEpoch.incrementAndGet()
                    videoQueue.clear()
                    synchronized(decoderLock) {
                        waitingForKeyFrame = true
                        pendingResync = false
                        lastSubmittedPtsNanos = 0
                        framePacer.reset()
                        prevRenderNs = 0L
                        prevPtsUs = 0L
                        prevPresentNs = 0L
                        decoder?.reset()
                    }
                    requestKeyFrameViaSubscriber()
                }
            },
            port = localPort,
            sharedSocket = createdSub?.receiveSocket,
            ordererMaxWaitMs = ordererWaitMsFor(activeProfile),
        )
        receiver = recv
        startDecodeThread(myGen)
        recv.start()

        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive && generation.get() == myGen) {
                delay(2_000)
                if (generation.get() != myGen) break
                rc.refresh()
                val m = rc.mapping()
                metrics.clockTrusted = m.trusted
                metrics.clockRttNanos = m.rttNanos
                val nowMs = clock.millis()
                receiver?.stats()?.let { metrics.packetLossRate = it.lossRate }
                metrics.audioBufferMs = audio?.stats()?.bufferDepthMs ?: 0.0
                if (nowMs - lastPerfLogAtMs >= PERF_LOG_INTERVAL_MS) {
                    lastPerfLogAtMs = nowMs
                    logPerf()
                }
                val lastPkt = lastMediaPacketAtMs.get()
                if (subscriber != null && lastPkt > 0L && nowMs - lastPkt >= 2_500L) {
                    resubscribeIfNeeded(nowMs)
                }
            }
        }

        if (VideoDecoder.SurfaceProvider.current()?.isValid == true) {
            synchronized(decoderLock) { initDecoderLocked() }
        }
        L.i(TAG, "TV 媒体接收已启动 :$port $videoMime ${videoWidth}x$videoHeight")
    }

    fun attachSurface(surface: Surface) {
        synchronized(decoderLock) {
            val sameSurface = VideoDecoder.SurfaceProvider.current() === surface
            VideoDecoder.SurfaceProvider.set(surface)
            VideoDecoder.applySurfaceFrameRate(surface, effectiveFrameRate())
            // 若同一个 Surface 上解码器已就绪，跳过重复销毁重建（避免 MStar/MTK OMX 重复 configure 报错）。
            if (sameSurface && decoder != null) return
            if (videoWidth > 0 && videoHeight > 0) initDecoderLocked()
        }
    }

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

    /** 运行时切换渲染模式（VSync 相位吸附 / 即时直出，用于排查电视补帧冲突）。 */
    fun setImmediateRender(immediate: Boolean) {
        immediateRender = immediate
        decoder?.useImmediateRender = immediate
        framePacer.reset()
    }

    private fun effectiveFrameRate(): Int {
        if (videoFps in 15..240) return videoFps
        val est = framePacer.estimatedSourceFps()
        return if (est in 15f..240f) kotlin.math.round(est).toInt() else 0
    }

    /**
     * 房间共享参数更新（旋转/切画质）时调用，不重启接收会话。
     * 解码器重建由随后的配置帧驱动（SPS 里的尺寸才是权威值）。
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
            requestKeyFrameViaSubscriber()
        }
    }

    private fun initDecoderLocked() {
        val w = videoWidth
        val h = videoHeight
        if (w <= 0 || h <= 0) return
        val surf = VideoDecoder.SurfaceProvider.current()
        if (surf == null || !surf.isValid) return
        val hadPrevDecoder = decoder != null
        runCatching { decoder?.release() }
        decoder = null
        // 联发科/MStar 电视芯片（OMX.MS.AVC.Decoder）释放旧解码器后 Surface 解绑有异步延迟，
        // 紧接着 configure 新解码器可能抛 IllegalArgumentException；若首次失败等待 80ms 重试一次。
        if (hadPrevDecoder) {
            runCatching { Thread.sleep(40) }
        }
        val dec = VideoDecoder(
            onOutputAvailable = { _ -> metrics.framesRendered = metrics.framesRendered + 1 },
            onFrameDropped = { metrics.framesDropped = metrics.framesDropped + 1 },
            onFramePresented = ::onFramePresented,
        )
        dec.useImmediateRender = immediateRender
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
            prevRenderNs = 0L
            prevPtsUs = 0L
            requestKeyFrameViaSubscriber()
        } catch (t: Throwable) {
            runCatching { dec.release() }
            if (hadPrevDecoder) {
                runCatching { Thread.sleep(80) }
                val retryDec = VideoDecoder(
                    onOutputAvailable = { _ -> metrics.framesRendered = metrics.framesRendered + 1 },
                    onFrameDropped = { metrics.framesDropped = metrics.framesDropped + 1 },
                    onFramePresented = ::onFramePresented,
                ).apply {
                    useImmediateRender = immediateRender
                    renderAtProvider = ::renderTimestampFor
                }
                try {
                    retryDec.configure(videoMime, w, h, csd = csd)
                    decoder = retryDec
                    decoderWidth = w
                    decoderHeight = h
                    waitingForKeyFrame = true
                    pendingResync = false
                    lastSubmittedPtsNanos = 0
                    framePacer.reset()
                    prevRenderNs = 0L
                    prevPtsUs = 0L
                    requestKeyFrameViaSubscriber()
                    return
                } catch (t2: Throwable) {
                    runCatching { retryDec.release() }
                    L.e(TAG, "TV 解码器重试初始化仍失败: ${t2.message}", t2)
                    return
                }
            }
            L.e(TAG, "TV 解码器初始化失败: ${t.message}", t)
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
        player.write(frame.payload, 0, frame.payload.size, targetPlayMonoNs)
    }

    /** UDP 接收线程零阻塞入队：彻底解耦网络收包与硬件解码等待。 */
    private fun enqueueVideoFrame(frame: Reassembler.Frame) {
        val nowRxNs = System.nanoTime()
        if (!frame.config) {
            if (prevRxFrameNs > 0L) {
                rxGaps.add(((nowRxNs - prevRxFrameNs) / 1_000_000L).toInt())
            }
            prevRxFrameNs = nowRxNs
        }
        if (videoQueue.offer(frame)) return
        // 队列满时优先保留关键帧/配置帧，丢弃陈旧帧并请求新 IDR，绝不阻塞 UDP 线程。
        videoQueue.poll()
        if (!videoQueue.offer(frame)) {
            videoQueue.clear()
            videoQueue.offer(frame)
        }
        if (!frame.config && !frame.keyFrame) {
            requestKeyFrameViaSubscriber()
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
                if (!frame.config && !immediateRender && !(waitingForKeyFrame && !frame.keyFrame)) {
                    val epoch = streamEpoch.get()
                    val srcPtsUs = if (frame.captureNanos > 0L) frame.captureNanos / 1_000L else 0L
                    if (srcPtsUs > 0L) {
                        var waitNs = framePacer.preDecodeWaitNs(System.nanoTime(), srcPtsUs, videoQueue.size)
                        val bypassLimit = framePacer.currentBacklogBypassFrames()
                        while (waitNs > 1_000_000L && decodeRunning && generation.get() == myGen &&
                            epoch == streamEpoch.get() && !immediateRender && videoQueue.size <= bypassLimit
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
        }, "locoview-tv-vdec").apply {
            isDaemon = true
            start()
        }
        decodeThread = t
    }

    private fun onFramePresented(@Suppress("UNUSED_PARAMETER") ptsUs: Long, renderedNanoTime: Long) {
        presentedCount.incrementAndGet()
        val prev = prevPresentNs
        prevPresentNs = renderedNanoTime
        if (prev > 0L && renderedNanoTime > prev) {
            presentGaps.add(((renderedNanoTime - prev) / 1_000_000L).toInt())
        }
    }

    private fun handleVideoFrame(frame: Reassembler.Frame) {
        val rc = roomClock
        if (rc != null && frame.captureNanos > 0L) {
            val targetLocal = rc.toLocalPresentationNanos(frame.captureNanos)
            metrics.e2eLatencyMs = (clock.nanos() - targetLocal) / 1e6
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
                if (videoWidth <= 0) requestKeyFrameViaSubscriber()
                return
            }
            if (pendingResync) {
                pendingResync = false
                audioAnchorLocalNs = 0L
                dec.reset()
                waitingForKeyFrame = true
                lastSubmittedPtsNanos = 0
                framePacer.reset()
                requestKeyFrameViaSubscriber()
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
                // 把新 SPS/PPS 当作带内数据喂给按旧尺寸配置的 OMX 解码器会直接卡死。
                val rebuild = DecoderReconfigurePolicy.needsRebuild(
                    hasDecoder = active != null,
                    configuredWidth = decoderWidth,
                    configuredHeight = decoderHeight,
                    streamWidth = videoWidth,
                    streamHeight = videoHeight,
                    csdChanged = csdChanged,
                    framesRendered = metrics.framesRendered,
                    // OMX 电视解码器销毁重建代价高：首段 CSD 带内下发即可，
                    // 只有尺寸真的变了才重建。
                    rebuildOnInitialCsd = false,
                )
                if (rebuild) {
                    if (videoWidth != decoderWidth || videoHeight != decoderHeight) {
                        L.i(TAG, "视频尺寸变化 ${decoderWidth}x$decoderHeight → ${videoWidth}x$videoHeight，重建解码器")
                    } else {
                        L.i(TAG, "收到新的解码配置，重建解码器")
                    }
                    initDecoderLocked()
                    if (decoder !== active) return
                }
                // 尺寸未变时直接送入带内 SPS/PPS，避免无意义销毁重建 OMX 解码器。
                decoder?.submitFrame(frame.payload, 0L, keyFrame = true, config = true)
                return
            }
            if (waitingForKeyFrame && !frame.keyFrame) return
            if (frame.keyFrame) waitingForKeyFrame = false

            // 直接使用发送端原始单调 captureNanos 作为媒体 PTS，彻底避免 RoomClock 每 2 秒刷新破坏帧间距。
            val rawMediaNs = if (frame.captureNanos > 0L) frame.captureNanos else clock.nanos()
            val submitted = dec.submitFrame(frame.payload, monotonicPts(rawMediaNs), frame.keyFrame, config = false)
            if (!submitted) {
                waitingForKeyFrame = true
                // 连关键帧都塞不进输入队列，说明解码器内部已经卡住；flush 归还缓冲再等 IDR。
                if (frame.keyFrame) dec.reset()
                requestKeyFrameViaSubscriber()
            }
        }
    }

    private fun monotonicPts(targetLocal: Long): Long {
        val pts = if (targetLocal <= lastSubmittedPtsNanos) lastSubmittedPtsNanos + 1_000_000 else targetLocal
        lastSubmittedPtsNanos = pts
        return pts
    }

    private fun renderTimestampFor(presentationTimeUs: Long): Long {
        val nowNs = System.nanoTime()
        // 单一统一播放时间轴：由 FramePacer 唯一决策上屏时刻或迟到丢帧，不再与第二套调度器打架。
        val decision = framePacer.schedule(nowNs, presentationTimeUs)
        if (decision.drop) {
            return VideoDecoder.DROP_FRAME
        }
        val outNs = decision.renderNs
        if (prevPtsUs > 0L && presentationTimeUs > prevPtsUs) {
            ptsGaps.add(((presentationTimeUs - prevPtsUs) / 1_000L).toInt())
        }
        prevPtsUs = presentationTimeUs
        if (prevRenderNs > 0L) {
            val renDeltaMs = ((outNs - prevRenderNs) / 1_000_000L).toInt()
            renGaps.add(renDeltaMs)
            if (renDeltaMs < 8) burstFrames.incrementAndGet()
        }
        prevRenderNs = outNs
        return outNs
    }

    fun requestKeyFrameViaSubscriber() {
        val sub = subscriber ?: return
        // 解码器卡住时 submitFrame 会连续失败；不做节流会把关键帧请求刷爆共享端。
        // 被节流的请求合并成一次「尾部请求」，避免解码器重建时白等一个完整间隔。
        val now = clock.millis()
        val prev = lastKeyFrameRequestAtMs.get()
        val waitMs = prev + KEYFRAME_REQUEST_INTERVAL_MS - now
        if (waitMs > 0L) {
            if (!keyFrameRequestScheduled.compareAndSet(false, true)) return
            scope.launch(Dispatchers.IO) {
                delay(waitMs)
                keyFrameRequestScheduled.set(false)
                if (subscriber !== sub) return@launch
                lastKeyFrameRequestAtMs.set(clock.millis())
                runCatching { sub.requestKeyFrame() }
            }
            return
        }
        if (!lastKeyFrameRequestAtMs.compareAndSet(prev, now)) return
        scope.launch(Dispatchers.IO) { runCatching { sub.requestKeyFrame() } }
    }

    /**
     * 当前播放性能快照（无锁读取，不与解码线程争抢 decoderLock）。
     * UI 线程调用时传 `includeNativeHeap = false` 避免遍历 native 分配器造成 TV 掉帧。
     */
    fun diagnostics(includeNativeHeap: Boolean = false): Diagnostics {
        val rx = receiver?.stats()
        val au = audio?.stats()
        val dec = decoder?.stats()
        val rt = Runtime.getRuntime()
        return Diagnostics(
            framesRendered = metrics.framesRendered,
            framesDropped = metrics.framesDropped,
            decoderErrors = dec?.errors ?: 0L,
            packetsReceived = rx?.packetsReceived ?: 0L,
            packetsLost = rx?.packetsLost ?: 0L,
            lossRate = rx?.lossRate ?: 0.0,
            fecRecovered = rx?.fecRecovered ?: 0L,
            audioUnderruns = au?.underruns ?: 0L,
            audioBufferMs = au?.bufferDepthMs ?: 0.0,
            audioAnchored = au?.anchored ?: false,
            endToEndLatencyMs = metrics.e2eLatencyMs,
            clockTrusted = metrics.clockTrusted,
            javaHeapMb = (rt.totalMemory() - rt.freeMemory()) / MB,
            nativeHeapMb = if (includeNativeHeap) Debug.getNativeHeapAllocatedSize() / MB else 0L,
        )
    }

    private fun logPerf() {
        val d = diagnostics(includeNativeHeap = true)
        val nowMs = clock.millis()
        val dtMs = if (prevPerfLogMs > 0L) (nowMs - prevPerfLogMs).coerceAtLeast(1L) else 0L
        val fps = if (dtMs > 0L) {
            val df = (d.framesRendered - prevPerfRenderCount).coerceAtLeast(0L)
            String.format("%.1f", df * 1000.0 / dtMs)
        } else {
            "-"
        }
        val curPresented = presentedCount.get()
        val presentFps = if (dtMs > 0L) {
            val dp = (curPresented - prevPerfPresentCount).coerceAtLeast(0L)
            String.format("%.1f", dp * 1000.0 / dtMs)
        } else {
            "-"
        }
        prevPerfRenderCount = d.framesRendered
        prevPerfPresentCount = curPresented
        prevPerfLogMs = nowMs
        val burst = burstFrames.getAndSet(0L)
        val ptsSummary = ptsGaps.snapshotAndReset()
        val rxSummary = rxGaps.snapshotAndReset()
        val renSummary = renGaps.snapshotAndReset()
        val presentSummary = presentGaps.snapshotAndReset()
        val leadMs = framePacer.lastLeadMs(System.nanoTime()).toInt()
        val dispHz = String.format("%.2f", framePacer.currentRefreshRateHz())
        val mode = if (immediateRender) "imm" else "vsync"
        L.i(
            TAG_PERF,
            "codec=${decoder?.activeCodecName.orEmpty()} mode=$mode dispHz=$dispHz srcFps=$videoFps" +
                " snap=${framePacer.vsyncSnapCount} fps=$fps presFps=$presentFps burst=$burst" +
                " lead=${leadMs}ms reanchor=${framePacer.reanchorCount} decQ=${videoQueue.size}" +
                " ptsGap=$ptsSummary rxGap=$rxSummary renGap=$renSummary presGap=$presentSummary" +
                " render=${d.framesRendered} drop=${d.framesDropped} decErr=${d.decoderErrors}" +
                " rx=${d.packetsReceived} lost=${d.packetsLost} loss=${(d.lossRate * 1000).toInt() / 10.0}% fecRec=${d.fecRecovered}" +
                " audioBuf=${d.audioBufferMs.toInt()}ms underrun=${d.audioUnderruns} lat=${d.endToEndLatencyMs.toInt()}ms" +
                " java=${d.javaHeapMb}MB native=${d.nativeHeapMb}MB",
        )
    }

    data class Diagnostics(
        val framesRendered: Long,
        val framesDropped: Long,
        val decoderErrors: Long,
        val packetsReceived: Long,
        val packetsLost: Long,
        val lossRate: Double,
        val fecRecovered: Long,
        val audioUnderruns: Long,
        val audioBufferMs: Double,
        val audioAnchored: Boolean,
        val endToEndLatencyMs: Double,
        val clockTrusted: Boolean,
        val javaHeapMb: Long,
        val nativeHeapMb: Long,
    )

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
                synchronized(decoderLock) { waitingForKeyFrame = true }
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
        watchdogJob?.cancel()
        watchdogJob = null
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
        lastKeyFrameRequestAtMs.set(0L)
        keyFrameRequestScheduled.set(false)
        lastPerfLogAtMs = 0L
    }

    /** 零分配固定大小间隔采样环：用于每 10 秒输出 p50/p95/max 帧间隔分布（ms）。 */
    private class GapRing(private val capacity: Int = 256) {
        private val buf = IntArray(capacity)
        private var count = 0
        private var cursor = 0

        @Synchronized
        fun add(ms: Int) {
            buf[cursor] = ms.coerceIn(0, 9_999)
            cursor = (cursor + 1) % capacity
            if (count < capacity) count++
        }

        @Synchronized
        fun snapshotAndReset(): String {
            if (count == 0) return "-"
            val copy = buf.copyOf(count)
            count = 0
            cursor = 0
            copy.sort()
            val p50 = copy[(copy.size - 1) * 50 / 100]
            val p95 = copy[(copy.size - 1) * 95 / 100]
            val max = copy.last()
            return "$p50/$p95/$max"
        }
    }

    private companion object {
        const val TAG = "TvMediaSession"
        const val TAG_PERF = "TvPerf"
        const val KEYFRAME_REQUEST_INTERVAL_MS = 500L
        const val PERF_LOG_INTERVAL_MS = 10_000L
        const val VIDEO_QUEUE_CAPACITY = 32
        const val MB = 1024L * 1024L
    }
}
