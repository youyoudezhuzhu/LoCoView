package com.jzh.locoview.tv

import android.view.Surface
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.media.decoder.VideoDecoder
import com.jzh.locoview.media.renderer.AudioPlayer
import com.jzh.locoview.media.transport.MediaReceiver
import com.jzh.locoview.media.transport.MediaSubscriber
import com.jzh.locoview.media.transport.Reassembler
import com.jzh.locoview.sync.clock.ClockSync
import com.jzh.locoview.sync.multidevice.RoomClock
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.sync.multidevice.SyncProfile
import com.jzh.locoview.sync.video.VideoScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * TV 端超轻量媒体接收会话：仅包含「UDP 收流 → 硬解上屏（SurfaceView）+ 音画同步 + 断联看门狗」，
 * 不做逐帧诊断打点与内存统计，把 TV 端 CPU / 内存占用压到最低。
 */
class TvMediaSession(
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val profile: SyncProfile,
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
    @Volatile private var activeUserId: String? = null
    private var watchdogJob: Job? = null

    @Volatile private var lastSubmittedPtsNanos = 0L
    @Volatile private var pendingResync = false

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

        val rc = RoomClock(clock, clockSync, profile)
        rc.refresh()
        roomClock = rc
        scheduler = VideoScheduler(
            clock,
            maxLateMs = profile.videoLateDropMs.toLong(),
            resyncThresholdMs = profile.videoResyncMs.toLong(),
        )

        activeUserId = userId
        lastMediaPacketAtMs.set(clock.millis())
        lastResubscribeAtMs.set(0L)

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
                    handleVideoFrame(frame)
                }

                override fun onAudioFrame(frame: Reassembler.Frame, receivedNanos: Long) {
                    lastMediaPacketAtMs.set(clock.millis())
                    handleAudioFrame(frame)
                }

                override fun onNeedKeyFrame() = requestKeyFrameViaSubscriber()

                override fun onVideoStreamBroken() {
                    synchronized(decoderLock) {
                        waitingForKeyFrame = true
                        pendingResync = false
                        lastSubmittedPtsNanos = 0
                        decoder?.reset()
                    }
                    requestKeyFrameViaSubscriber()
                }
            },
            port = localPort,
            sharedSocket = createdSub?.receiveSocket,
        )
        receiver = recv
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
            VideoDecoder.SurfaceProvider.set(surface)
            if (videoWidth > 0 && videoHeight > 0) initDecoderLocked()
        }
    }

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

    private fun initDecoderLocked() {
        val w = videoWidth
        val h = videoHeight
        if (w <= 0 || h <= 0) return
        val surf = VideoDecoder.SurfaceProvider.current()
        if (surf == null || !surf.isValid) return
        runCatching { decoder?.release() }
        decoder = null
        val dec = VideoDecoder(
            onOutputAvailable = { _ -> metrics.framesRendered = metrics.framesRendered + 1 },
            onFrameDropped = { metrics.framesDropped = metrics.framesDropped + 1 },
        )
        dec.renderAtProvider = ::renderTimestampFor
        try {
            dec.configure(videoMime, w, h, csd = csd)
            decoder = dec
            waitingForKeyFrame = true
            pendingResync = false
            lastSubmittedPtsNanos = 0
            requestKeyFrameViaSubscriber()
        } catch (t: Throwable) {
            runCatching { dec.release() }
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
        player.write(frame.payload, 0, frame.payload.size)
    }

    private fun handleVideoFrame(frame: Reassembler.Frame) {
        val rc = roomClock
        val targetLocal = rc?.toLocalPresentationNanos(frame.captureNanos) ?: clock.nanos()
        if (rc != null) {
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
                requestKeyFrameViaSubscriber()
            }
            if (frame.config) {
                val firstCsd = csd.isEmpty()
                csd = listOf(frame.payload)
                if (firstCsd && metrics.framesRendered == 0L) {
                    initDecoderLocked()
                    if (decoder !== dec) return
                }
                decoder?.submitFrame(frame.payload, 0L, keyFrame = true, config = true)
                return
            }
            if (waitingForKeyFrame && !frame.keyFrame) return
            if (frame.keyFrame) waitingForKeyFrame = false

            val submitted = dec.submitFrame(frame.payload, monotonicPts(targetLocal), frame.keyFrame, config = false)
            if (!submitted) {
                waitingForKeyFrame = true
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
        val targetLocalNs = presentationTimeUs * 1_000
        val player = audio ?: return System.nanoTime()
        val anchorLocal = audioAnchorLocalNs
        if (anchorLocal == 0L || !player.audioClock.isAnchored || roomClock?.isTrusted != true) {
            return System.nanoTime()
        }
        val audioLocalNs = anchorLocal + (player.audioClock.mediaTimeNanos() - audioAnchorMediaNs)
        val sched = scheduler ?: return System.nanoTime()
        val decision = sched.decide(frameMediaNs = targetLocalNs, audioMediaNs = audioLocalNs)
        return when (decision.decision) {
            VideoScheduler.Decision.WAIT -> {
                val aheadNs = targetLocalNs - audioLocalNs
                if (aheadNs > 1_500_000_000L) System.nanoTime()
                else System.nanoTime() + aheadNs.coerceAtMost(500_000_000L)
            }
            VideoScheduler.Decision.RENDER_NOW -> System.nanoTime()
            VideoScheduler.Decision.RESYNC -> {
                pendingResync = true
                VideoDecoder.DROP_FRAME
            }
            VideoScheduler.Decision.DROP -> VideoDecoder.DROP_FRAME
        }
    }

    fun requestKeyFrameViaSubscriber() {
        val sub = subscriber ?: return
        scope.launch(Dispatchers.IO) { sub.requestKeyFrame() }
    }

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
        watchdogJob?.cancel()
        watchdogJob = null
        val sub = subscriber
        subscriber = null
        val recv = receiver
        receiver = null
        runCatching { recv?.stop() }
        runCatching { sub?.close() }
        synchronized(decoderLock) {
            runCatching { decoder?.release() }
            decoder = null
            waitingForKeyFrame = true
            pendingResync = false
            lastSubmittedPtsNanos = 0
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
        lastAudioUnderrunsForAnchor = 0L
    }

    private companion object { const val TAG = "TvMediaSession" }
}
