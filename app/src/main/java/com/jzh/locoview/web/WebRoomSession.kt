package com.jzh.locoview.web

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.media.transport.MediaReceiver
import com.jzh.locoview.media.transport.MediaSubscriber
import com.jzh.locoview.media.transport.Reassembler
import com.jzh.locoview.media.transport.web.Fmp4AudioEncoder
import com.jzh.locoview.media.transport.web.Fmp4VideoEncoder
import com.jzh.locoview.media.transport.web.FragmentedMp4AvMuxer
import com.jzh.locoview.media.transport.web.FragmentedMp4AvSegmenter
import com.jzh.locoview.media.transport.web.MediaTimeline
import com.jzh.locoview.room.client.RoomClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 一个浏览器观众的完整会话：控制通道 + 媒体订阅 + fMP4 转封装。
 *
 * 浏览器通过应用级 Web 门户加入房间；门户在手机侧替它建立一条真正的
 * [RoomClient] 连接（出现在成员列表里、能聊天、能改昵称头像），
 * 并在房间开始共享后向共享者订阅 H.264 流，转成 fMP4 推给浏览器。
 *
 * 浏览器**只能观看**：这里没有任何申请共享/开始共享的入口。
 */
class WebRoomSession(
    val id: String,
    private val clock: MonotonicClock,
    initialProfile: UserProfile,
    private val host: String,
    private val port: Int,
    private val password: String?,
    val browserAddress: String,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = RoomClient(clock, initialProfile, scope, isBrowser = true)

    @Volatile
    var profile: UserProfile = initialProfile
        private set

    val room: RoomState? get() = client.room.value
    val chat: List<ChatMessage> get() = client.chat.value

    @Volatile
    var videoStatus: String = "waiting" // waiting / connecting / playing / unsupported / error
        private set

    @Volatile
    var videoError: String? = null
        private set

    /** 音视频合流的初始化段（含视频轨与可选音频轨）。 */
    @Volatile
    var initSegment: ByteArray? = null
        private set

    /** waiting / playing / error / unavailable。 */
    @Volatile
    var audioStatus: String = "waiting"
        private set

    @Volatile
    var audioError: String? = null
        private set

    /** 浏览器音视频诊断计数。 */
    private val audioPcmFrames = AtomicLong()
    private val audioPcmBytes = AtomicLong()
    private val audioQueueDropped = AtomicLong()
    private val segmentsSent = AtomicLong()
    private val segmentBytesSent = AtomicLong()
    private val streamSegmentsDropped = AtomicLong()
    private val streamBrokenCount = AtomicLong()
    private val keyFrameRequests = AtomicLong()
    private val lastDropKeyFrameAtMs = AtomicLong()

    /** 端到端低延迟分阶段实测打点（单位 ms，同源 CLOCK_BOOTTIME）。 */
    private val lastVideoCaptureMs = AtomicLong(-1L)
    private val lastAudioCaptureMs = AtomicLong(-1L)
    private val videoIngestMs = AtomicLong(-1L)
    private val audioIngestMs = AtomicLong(-1L)
    private val fmp4PackMs = AtomicLong(-1L)
    private val lastSegmentAtMs = AtomicLong(-1L)
    private val segmentIntervalMs = AtomicLong(-1L)
    private val lastMediaPacketAtMs = AtomicLong(0L)
    private val lastResubscribeAtMs = AtomicLong(0L)

    @Volatile
    private var closed = false

    /** 最近一次浏览器请求的时间；用于回收关闭标签页后残留的会话。 */
    @Volatile
    var lastSeenMs: Long = System.currentTimeMillis()
        private set

    fun touch() {
        lastSeenMs = System.currentTimeMillis()
    }

    private var observerJob: Job? = null
    private var flushJob: Job? = null
    private var mediaJob: Job? = null
    private var retryJob: Job? = null
    private var audioTimeoutJob: Job? = null
    private var subscriber: MediaSubscriber? = null
    private var receiver: MediaReceiver? = null
    private var encoder: Fmp4VideoEncoder? = null
    private var audioEncoder: Fmp4AudioEncoder? = null
    private var audioWorker: AudioEncodeWorker? = null
    private var timeline: MediaTimeline? = null
    @Volatile
    private var sharingKey: String? = null
    /** 每次媒体流停止/重建自增，供浏览器识别分辨率变更或重开共享并重建 MSE。 */
    @Volatile
    var streamGeneration: Int = 0
        private set

    /** 合流封装状态；配置帧和样本可能来自不同线程，统一用这个锁保护。 */
    private val muxLock = Any()
    private var muxer: FragmentedMp4AvMuxer? = null
    private var segmenter: FragmentedMp4AvSegmenter? = null
    private var videoSps: ByteArray? = null
    private var videoPps: ByteArray? = null
    private var audioAsc: ByteArray? = null
    private var videoWidth = 0
    private var videoHeight = 0
    private var videoFps = 0
    private var audioTrackActive = false
    private var forceVideoOnly = false
    private val earlyVideo = ArrayList<FragmentedMp4AvMuxer.VideoSample>()
    private val earlyAudio = ArrayList<FragmentedMp4AvMuxer.AudioSample>()

    private class PcmChunk(val data: ByteArray, val captureMs: Long)

    /**
     * 把 AAC 编码移出 UDP 接收线程：接收线程只做 O(1) 入队，避免 MediaCodec 软编与
     * dequeueInputBuffer 等待把视频包堵在内核 UDP 缓冲里。
     */
    private class AudioEncodeWorker(
        private val encoder: Fmp4AudioEncoder,
        private val onDropped: () -> Unit,
    ) {
        private val queue = ArrayDeque<PcmChunk>(AUDIO_QUEUE_CAPACITY)
        private val lock = java.util.concurrent.locks.ReentrantLock()
        private val notEmpty = lock.newCondition()
        private val closed = AtomicBoolean(false)
        private val thread = Thread({ loop() }, "locoview-web-aac").apply {
            isDaemon = true
            start()
        }

        fun enqueue(pcm: ByteArray, captureMs: Long) {
            if (closed.get()) return
            var dropped = false
            lock.lock()
            try {
                if (closed.get()) return
                while (queue.size >= AUDIO_QUEUE_CAPACITY) {
                    queue.removeFirst()
                    dropped = true
                }
                queue.addLast(PcmChunk(pcm, captureMs))
                notEmpty.signal()
            } finally {
                lock.unlock()
            }
            if (dropped) onDropped()
        }

        private fun loop() {
            while (!closed.get()) {
                val chunk = lock.let { l ->
                    l.lock()
                    try {
                        while (!closed.get() && queue.isEmpty()) {
                            try {
                                notEmpty.await()
                            } catch (_: InterruptedException) {
                                return
                            }
                        }
                        if (closed.get()) null else queue.removeFirst()
                    } finally {
                        l.unlock()
                    }
                } ?: break
                runCatching { encoder.onPcm(chunk.data, chunk.captureMs) }
            }
        }

        fun stop() {
            if (!closed.compareAndSet(false, true)) return
            lock.lock()
            try {
                queue.clear()
                notEmpty.signalAll()
            } finally {
                lock.unlock()
            }
            thread.interrupt()
            runCatching { thread.join(300) }
        }
    }

    /**
     * 每个浏览器 HTTP 流连接独立的发送队列 + 写线程：
     * - [enqueue] 严格非阻塞，绝不拖慢 UDP 收包线程或其它浏览器；
     * - 队列满时按完整 fMP4 段丢弃最旧段，绝不截断 box 边界。
     */
    internal class StreamClient(
        val socket: Socket,
        val out: OutputStream,
        private val onSegmentDropped: () -> Unit,
        private val onClosed: (StreamClient) -> Unit,
        private val queueCapacity: Int = STREAM_QUEUE_CAPACITY,
    ) {
        private val queue = ArrayDeque<ByteArray>(queueCapacity)
        private val lock = java.util.concurrent.locks.ReentrantLock()
        private val notEmpty = lock.newCondition()
        private val closed = AtomicBoolean(false)
        private val writerThread = Thread({ writeLoop() }, "locoview-web-stream").apply {
            isDaemon = true
            start()
        }

        fun enqueue(segment: ByteArray) {
            if (closed.get()) return
            var dropped = false
            lock.lock()
            try {
                if (closed.get()) return
                while (queue.size >= queueCapacity) {
                    queue.removeFirst()
                    dropped = true
                }
                queue.addLast(segment)
                notEmpty.signal()
            } finally {
                lock.unlock()
            }
            if (dropped) onSegmentDropped()
        }

        private fun writeLoop() {
            try {
                while (!closed.get()) {
                    val seg = lock.let { l ->
                        l.lock()
                        try {
                            while (!closed.get() && queue.isEmpty()) {
                                try {
                                    notEmpty.await()
                                } catch (_: InterruptedException) {
                                    return
                                }
                            }
                            if (closed.get()) null else queue.removeFirst()
                        } finally {
                            l.unlock()
                        }
                    } ?: break
                    out.write("%x\r\n".format(seg.size).toByteArray(Charsets.US_ASCII))
                    out.write(seg)
                    out.write("\r\n".toByteArray(Charsets.US_ASCII))
                    out.flush()
                }
            } catch (_: Throwable) {
                // 浏览器断开或 TCP 写失败
            } finally {
                close()
                onClosed(this)
            }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            lock.lock()
            try {
                queue.clear()
                notEmpty.signalAll()
            } finally {
                lock.unlock()
            }
            // 先关 socket 打断可能阻塞在 out.write/flush 的写线程；
            // 不跨线程调用 out.close()（BufferedOutputStream.close 为 synchronized，
            // 会与阻塞在 write/flush 的写线程互锁导致 ANR/死锁）。
            runCatching { socket.close() }
        }
    }

    private val streams = ConcurrentHashMap.newKeySet<StreamClient>()

    suspend fun join(): JoinOutcome = client.join(host, port, password)

    fun startObserving() {
        if (observerJob != null) return
        observerJob = scope.launch {
            client.room.collect { state ->
                if (state == null) {
                    stopMedia()
                    videoStatus = "closed"
                } else {
                    reconcile(state)
                }
            }
        }
        flushJob = scope.launch {
            while (isActive && !closed) {
                delay(SEGMENT_FLUSH_POLL_MS)
                segmenter?.flush()
                val sub = subscriber
                val lastPkt = lastMediaPacketAtMs.get()
                val nowMs = clock.millis()
                if (sub != null && videoStatus == "playing" && lastPkt > 0L && nowMs - lastPkt >= 2_500L) {
                    val prev = lastResubscribeAtMs.get()
                    if (nowMs - prev >= 2_500L && lastResubscribeAtMs.compareAndSet(prev, nowMs)) {
                        sub.resubscribe(profile.id.value)
                    }
                }
            }
        }
    }

    fun sendChat(text: String): Boolean {
        val clean = ChatMessage.sanitizeText(text) ?: return false
        return client.sendChat(clean)
    }

    fun requestQuality(preset: String): Boolean {
        val clean = preset.trim().uppercase()
        if (clean !in VALID_QUALITY_PRESETS) return false
        client.requestQuality(clean)
        return true
    }

    fun updateProfile(nickname: String, avatar: String): Boolean {
        val clean = UserProfile.sanitizeNickname(nickname) ?: return false
        val safeAvatar = sanitizeAvatar(avatar, profile.avatar)
        profile = profile.copy(nickname = clean, avatar = safeAvatar)
        client.updateProfile(clean, safeAvatar)
        return true
    }

    // ---------------- 媒体 ----------------

    private fun reconcile(state: RoomState) {
        val sharing = state.summary.sharing
        if (!sharing.active) {
            stopMedia()
            videoStatus = "waiting"
            videoError = null
            return
        }
        if (!sharing.codecMime.contains("avc", ignoreCase = true)) {
            stopMedia()
            videoStatus = "unsupported"
            videoError = "共享者正在使用 H.265，浏览器无法播放。请让共享者在设置里选择 H.264 后重新开始共享。"
            return
        }
        val key = sharingKeyOf(state)
        if (key == sharingKey &&
            (mediaJob?.isActive == true || videoStatus == "playing" || videoStatus == "connecting")
        ) return
        sharingKey = key
        startMedia(state, sharing)
    }

    /** 共享参数指纹：任何一项变化才需要重新订阅，否则保持现有流。 */
    private fun sharingKeyOf(state: RoomState): String {
        val sharing = state.summary.sharing
        return buildString {
            append(sharing.sharerId?.value).append('|')
            append(sharing.mediaPort).append('|')
            append(sharing.sharerAddress).append('|')
            append(state.mediaToken).append('|')
            append(sharing.captureWidth).append('x').append(sharing.captureHeight).append('@')
            append(sharing.captureFps).append('|')
            append(sharing.hasAudio).append('|')
            append(sharing.audioSampleRate).append('|')
            append(sharing.audioChannels)
        }
    }

    private fun startMedia(state: RoomState, sharing: SharingState) {
        stopMedia(clearStatus = false)
        // stopMedia 会清空指纹；这里重新写回，避免下一轮房间状态把它当成"参数变化"
        // 而每秒重启一次订阅（会造成媒体会话抖动）。
        sharingKey = sharingKeyOf(state)
        videoStatus = "connecting"
        videoError = null
        initSegment = null
        audioStatus = if (sharing.hasAudio) "connecting" else "unavailable"
        audioError = null
        videoWidth = sharing.captureWidth
        videoHeight = sharing.captureHeight
        videoFps = sharing.captureFps
        synchronized(muxLock) {
            muxer = null
            segmenter = null
            videoSps = null
            videoPps = null
            audioAsc = null
            audioTrackActive = false
            forceVideoOnly = false
            earlyVideo.clear()
            earlyAudio.clear()
        }
        val activeTimeline = MediaTimeline()
        timeline = activeTimeline
        val key = sharingKey
        mediaJob = scope.launch {
            val mediaHost = sharing.sharerAddress.ifBlank { state.summary.hostAddress }
            if (mediaHost.isBlank() || sharing.mediaPort <= 0) {
                if (key == sharingKey) {
                    videoStatus = "error"
                    videoError = "共享者没有上报可用的媒体地址"
                    scheduleRetry(key)
                }
                return@launch
            }
            val sub = MediaSubscriber(mediaHost, sharing.mediaPort, state.mediaToken)
            val localPort = try {
                sub.subscribe(profile.id.value)
            } catch (t: Throwable) {
                L.w(TAG, "浏览器会话订阅失败: ${t.message}")
                runCatching { sub.close() }
                if (!closed && isActive && key == sharingKey) {
                    videoStatus = "error"
                    videoError = t.message ?: "无法订阅共享者的媒体流"
                    scheduleRetry(key)
                }
                return@launch
            }
            if (!isActive || closed || key != sharingKey) {
                runCatching { sub.close() }
                return@launch
            }
            subscriber = sub
            val enc = Fmp4VideoEncoder(
                onUnsupported = { msg ->
                    videoStatus = "unsupported"
                    videoError = msg
                },
                timeline = activeTimeline,
                onRawConfig = { sps, pps ->
                    synchronized(muxLock) {
                        videoSps = sps.copyOf()
                        videoPps = pps.copyOf()
                        maybeBuildMuxerLocked(sharing, activeTimeline)
                    }
                },
                onRawSample = { data, captureMs, keyFrame ->
                    acceptVideoSample(data, captureMs, keyFrame)
                },
            )
            enc.setVideoSize(sharing.captureWidth, sharing.captureHeight, sharing.captureFps)
            encoder = enc
            if (sharing.hasAudio) {
                val rate = sharing.audioSampleRate.takeIf { it > 0 } ?: 48_000
                val ch = sharing.audioChannels.takeIf { it in 1..2 } ?: 2
                val aenc = Fmp4AudioEncoder(
                    onError = { msg ->
                        audioStatus = "error"
                        audioError = msg
                        synchronized(muxLock) {
                            forceVideoOnly = true
                            maybeBuildMuxerLocked(sharing, activeTimeline)
                        }
                    },
                    timeline = activeTimeline,
                    onRawConfig = { asc ->
                        synchronized(muxLock) {
                            audioAsc = asc.copyOf()
                            maybeBuildMuxerLocked(sharing, activeTimeline)
                        }
                    },
                    onRawSample = { data, captureMs -> acceptAudioSample(data, captureMs) },
                )
                if (aenc.configure(rate, ch)) {
                    audioEncoder = aenc
                    audioWorker = AudioEncodeWorker(aenc) { audioQueueDropped.incrementAndGet() }
                } else {
                    audioStatus = "error"
                    synchronized(muxLock) {
                        forceVideoOnly = true
                        maybeBuildMuxerLocked(sharing, activeTimeline)
                    }
                }
                // 音频帧可能迟迟不来（例如共享者没有播放任何声音）；
                // 不能让视频一直等音频，超时后先发纯视频。
                audioTimeoutJob?.cancel()
                audioTimeoutJob = scope.launch {
                    delay(1_800)
                    if (!isActive || closed || key != sharingKey) return@launch
                    synchronized(muxLock) {
                        // 只有在音频配置本身仍未就绪时才降级为纯视频；
                        // 若音频已就绪而视频 SPS/PPS 尚未到达，不能误杀音轨。
                        if (muxer == null && audioAsc == null) {
                            forceVideoOnly = true
                            if (audioError == null) {
                                audioError = "没有收到可编码的音频，当前只播放画面"
                            }
                            maybeBuildMuxerLocked(sharing, activeTimeline)
                        }
                    }
                }
            }
            val recv = MediaReceiver(
                scope = scope,
                clock = clock,
                listener = object : MediaReceiver.Listener {
                    override fun onVideoFrame(frame: Reassembler.Frame) {
                        lastMediaPacketAtMs.set(clock.millis())
                        if (frame.config) {
                            if (!enc.onConfig(frame.payload)) {
                                if (videoStatus != "unsupported") {
                                    videoStatus = "unsupported"
                                    videoError = "共享者的编码格式无法在浏览器播放"
                                }
                            }
                            return
                        }
                        val capMs = frame.captureNanos / 1_000_000
                        val ingest = (clock.millis() - capMs).coerceIn(0L, 10_000L)
                        lastVideoCaptureMs.set(capMs)
                        videoIngestMs.set(ingest)
                        enc.onFrame(frame.payload, capMs, frame.keyFrame)
                    }

                    override fun onAudioFrame(frame: Reassembler.Frame, receivedNanos: Long) {
                        lastMediaPacketAtMs.set(clock.millis())
                        val n = audioPcmFrames.incrementAndGet()
                        audioPcmBytes.addAndGet(frame.payload.size.toLong())
                        val capMs = frame.captureNanos / 1_000_000
                        val ingest = (clock.millis() - capMs).coerceIn(0L, 10_000L)
                        lastAudioCaptureMs.set(capMs)
                        audioIngestMs.set(ingest)
                        if (n == 1L) {
                            L.i(TAG, "浏览器音频首帧 ${frame.payload.size}B capture=$capMs ingest=${ingest}ms")
                        }
                        audioWorker?.enqueue(frame.payload, capMs)
                    }

                    override fun onNeedKeyFrame() {
                        // 超过 3 秒没收到关键帧的保活请求：只向共享者要 IDR，
                        // 绝不中断当前完好的 P 帧参考链（否则零丢包下也会每 3 秒硬卡一次）。
                        keyFrameRequests.incrementAndGet()
                        subscriber?.requestKeyFrame()
                    }

                    override fun onVideoStreamBroken() {
                        // 参考链真正断裂（丢帧/不可恢复乱序）：先本地停发 P 帧、丢掉已缓冲的残帧，
                        // 再向共享者要 IDR；否则浏览器会先收到一批引用不存在的 P 帧（花屏/拖影）。
                        streamBrokenCount.incrementAndGet()
                        keyFrameRequests.incrementAndGet()
                        encoder?.markDiscontinuity()
                        synchronized(muxLock) {
                            segmenter?.dropPendingVideo()
                            earlyVideo.clear()
                        }
                        subscriber?.requestKeyFrame()
                    }
                },
                port = localPort,
                // 复用订阅 socket：媒体包只会回到订阅包的源端口。
                sharedSocket = sub.receiveSocket,
            )
            receiver = recv
            recv.start()
            sub.requestKeyFrame()
            L.i(TAG, "浏览器会话开始收流 $mediaHost:${sharing.mediaPort} 本地 :$localPort")
        }
    }

    /** 视频配置、音频配置都到齐（或已决定只发视频）后建立合流封装器。 */
    private fun maybeBuildMuxerLocked(sharing: SharingState, timeline: MediaTimeline) {
        if (muxer != null) return
        val sps = videoSps ?: return
        val pps = videoPps ?: return
        if (videoWidth <= 0 || videoHeight <= 0) return
        val wantAudio = sharing.hasAudio && audioAsc != null && !forceVideoOnly
        if (sharing.hasAudio && !forceVideoOnly && audioAsc == null) return
        val audioCfg = if (wantAudio) {
            FragmentedMp4AvMuxer.AudioConfig(
                sampleRate = sharing.audioSampleRate.takeIf { it > 0 } ?: 48_000,
                channels = sharing.audioChannels.takeIf { it in 1..2 } ?: 2,
                audioSpecificConfig = audioAsc!!,
            )
        } else {
            null
        }
        val m = runCatching {
            FragmentedMp4AvMuxer(videoWidth, videoHeight, videoFps, sps, pps, audioCfg)
        }.onFailure {
            videoStatus = "error"
            videoError = "浏览器封装初始化失败：${it.message}"
        }.getOrNull() ?: return
        val init = runCatching { m.buildInitSegment() }.onFailure {
            videoStatus = "error"
            videoError = "浏览器初始化段失败：${it.message}"
        }.getOrNull() ?: return
        muxer = m
        audioTrackActive = audioCfg != null
        val seg = FragmentedMp4AvSegmenter(
            muxer = m,
            timeline = timeline,
            onSegment = { pushSegment(it) },
            flushSpanMs = LOW_LATENCY_SEGMENT_MS,
            maxVideoHoldMs = LOW_LATENCY_VIDEO_HOLD_MS,
        )
        segmenter = seg
        initSegment = init
        videoStatus = "playing"
        audioStatus = if (audioTrackActive) "playing" else "unavailable"
        if (sharing.hasAudio && !audioTrackActive && audioError == null) {
            audioError = "当前版本只能播放画面：音频编码器尚未就绪"
        }
        // 先以音视频中更早的样本锁定时间轴原点，避免先刷视频后迟到的早期音频被夹到 0。
        val earliestEarly = minOf(
            earlyVideo.firstOrNull()?.captureTimeMs ?: Long.MAX_VALUE,
            if (audioTrackActive) earlyAudio.firstOrNull()?.captureTimeMs ?: Long.MAX_VALUE else Long.MAX_VALUE,
        )
        if (earliestEarly < Long.MAX_VALUE) timeline.originFor(earliestEarly)
        earlyVideo.forEach { seg.addVideo(it.data, it.captureTimeMs, it.keyFrame) }
        earlyVideo.clear()
        earlyAudio.forEach { if (audioTrackActive) seg.addAudio(it.data, it.captureTimeMs) }
        earlyAudio.clear()
        L.i(TAG, "浏览器音视频合流就绪 ${m.codecMime} audio=$audioTrackActive")
    }

    private fun acceptVideoSample(data: ByteArray, captureMs: Long, keyFrame: Boolean) {
        val seg = synchronized(muxLock) {
            if (segmenter == null) {
                if (earlyVideo.size < 240) {
                    earlyVideo.add(FragmentedMp4AvMuxer.VideoSample(data, captureMs, keyFrame))
                }
                null
            } else {
                segmenter
            }
        }
        seg?.addVideo(data, captureMs, keyFrame)
    }

    private fun acceptAudioSample(data: ByteArray, captureMs: Long) {
        val seg = synchronized(muxLock) {
            if (muxer != null && !audioTrackActive) {
                null // 已经决定只发视频，迟到的音频样本直接丢弃
            } else if (segmenter == null) {
                if (earlyAudio.size < 240) {
                    earlyAudio.add(FragmentedMp4AvMuxer.AudioSample(data, captureMs))
                }
                null
            } else {
                segmenter
            }
        }
        seg?.addAudio(data, captureMs)
    }

    private fun scheduleRetry(expectedKey: String?) {
        if (closed) return
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(5_000)
            val state = client.room.value ?: return@launch
            if (expectedKey != sharingKey) return@launch
            if (!state.summary.sharing.active) return@launch
            startMedia(state, state.summary.sharing)
        }
    }

    private fun stopMedia(clearStatus: Boolean = true) {
        streamGeneration++
        mediaJob?.cancel(); mediaJob = null
        retryJob?.cancel(); retryJob = null
        audioTimeoutJob?.cancel(); audioTimeoutJob = null
        // 先停接收循环，再发 UNSUBSCRIBE 并关闭共享 socket，避免收包线程撞上已关 fd 或把尾帧塞给正在销毁的编码器。
        L.i(TAG, "停媒体：停止接收")
        runCatching { receiver?.stop() }
        receiver = null
        L.i(TAG, "停媒体：关闭订阅")
        runCatching { subscriber?.close() }
        subscriber = null
        // 断开旧的浏览器分片 HTTP 流，避免分辨率变更或重开共享时新旧 init/moof 混流导致 MSE 报错或冻帧。
        val activeStreams = streams.toList()
        streams.clear()
        activeStreams.forEach { it.close() }
        L.i(TAG, "停媒体：完成")
        // 先停音频编码工作线程再释放 MediaCodec，避免并发访问已释放实例。
        audioWorker?.stop()
        audioWorker = null
        encoder?.reset()
        encoder = null
        audioEncoder?.reset()
        audioEncoder = null
        timeline = null
        initSegment = null
        synchronized(muxLock) {
            muxer = null
            segmenter = null
            videoSps = null
            videoPps = null
            audioAsc = null
            audioTrackActive = false
            forceVideoOnly = false
            earlyVideo.clear()
            earlyAudio.clear()
        }
        audioPcmFrames.set(0)
        audioPcmBytes.set(0)
        audioQueueDropped.set(0)
        segmentsSent.set(0)
        segmentBytesSent.set(0)
        streamSegmentsDropped.set(0)
        streamBrokenCount.set(0)
        keyFrameRequests.set(0)
        lastDropKeyFrameAtMs.set(0)
        lastVideoCaptureMs.set(-1L)
        lastAudioCaptureMs.set(-1L)
        videoIngestMs.set(-1L)
        audioIngestMs.set(-1L)
        fmp4PackMs.set(-1L)
        lastSegmentAtMs.set(-1L)
        segmentIntervalMs.set(-1L)
        lastMediaPacketAtMs.set(0L)
        lastResubscribeAtMs.set(0L)
        sharingKey = null
        if (clearStatus) {
            videoStatus = "waiting"
            videoError = null
            audioStatus = "waiting"
            audioError = null
        }
    }

    // ---------------- 浏览器视频流 ----------------

    fun registerStream(socket: Socket) {
        // 关闭 Nagle 算法，避免 Windows TCP Delayed-ACK 与分块传输叠加造成 40–200ms 间歇性卡顿。
        runCatching { socket.tcpNoDelay = true }
        val out = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: video/mp4\r\n")
            append("Transfer-Encoding: chunked\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: keep-alive\r\n")
            append("X-Accel-Buffering: no\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Headers: Content-Type, X-LV-SID\r\n")
            append("\r\n")
        }
        try {
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.flush()
        } catch (t: Throwable) {
            runCatching { socket.close() }
            return
        }
        val stream = StreamClient(
            socket = socket,
            out = out,
            onSegmentDropped = {
                streamSegmentsDropped.incrementAndGet()
                val now = clock.millis()
                val prev = lastDropKeyFrameAtMs.get()
                if (now - prev >= DROP_KEYFRAME_COOLDOWN_MS &&
                    lastDropKeyFrameAtMs.compareAndSet(prev, now)
                ) {
                    scope.launch { subscriber?.requestKeyFrame() }
                }
            },
            onClosed = { dead -> streams.remove(dead) },
        )
        streams.add(stream)
        scope.launch { subscriber?.requestKeyFrame() }
        L.i(TAG, "浏览器流接入 $browserAddress（${streams.size} 个）")
    }

    fun isStreaming(socket: Socket): Boolean = streams.any { it.socket === socket }

    private fun pushSegment(segment: ByteArray) {
        segmentsSent.incrementAndGet()
        segmentBytesSent.addAndGet(segment.size.toLong())
        val nowMs = clock.millis()
        val prevSeg = lastSegmentAtMs.getAndSet(nowMs)
        if (prevSeg > 0L) {
            segmentIntervalMs.set((nowMs - prevSeg).coerceIn(0L, 10_000L))
        }
        val latestCap = maxOf(lastVideoCaptureMs.get(), lastAudioCaptureMs.get())
        if (latestCap > 0L) {
            fmp4PackMs.set((nowMs - latestCap).coerceIn(0L, 10_000L))
        }
        if (streams.isEmpty()) return
        for (client in streams) {
            client.enqueue(segment)
        }
    }

    fun streamCount(): Int = streams.size

    // ---------------- 状态 ----------------

    fun toJson(): JSONObject {
        val state = client.room.value
        val obj = JSONObject()
        obj.put("ok", true)
        if (state == null) {
            obj.put("joined", false)
            obj.put("connection", client.connection.value.name)
            return obj
        }
        obj.put("joined", true)
        obj.put("connection", client.connection.value.name)
        obj.put("self", profileJson(profile))
        val summary = state.summary
        obj.put("room", JSONObject().apply {
            put("id", summary.roomId)
            put("name", summary.name)
            put("hostNickname", summary.hostNickname)
            put("hostAvatar", summary.hostAvatar)
            put("memberCount", state.members.size)
            put("maxMembers", summary.maxMembers)
            put("hasPassword", summary.hasPassword)
            put("sharerId", summary.sharing.sharerId?.value ?: "")
            put("syncMode", state.syncMode)
        })
        obj.put("members", JSONArray().apply {
            state.members.forEach { m ->
                put(JSONObject().apply {
                    put("id", m.userId.value)
                    put("nickname", m.nickname)
                    put("avatar", m.avatar)
                    put("role", m.role.name)
                })
            }
        })
        val sharing = summary.sharing
        obj.put("sharing", JSONObject().apply {
            put("active", sharing.active)
            put("codec", sharing.codecMime)
            put("width", sharing.captureWidth)
            put("height", sharing.captureHeight)
            put("fps", sharing.captureFps)
            put("quality", sharing.qualityLabel)
            put("hasAudio", sharing.hasAudio)
        })
        val codecMime = synchronized(muxLock) { muxer?.codecMime.orEmpty() }
        val hasAudioTrack = synchronized(muxLock) { audioTrackActive }
        obj.put("video", JSONObject().apply {
            put("status", videoStatus)
            put("error", videoError ?: "")
            put("mime", codecMime)
            put("gen", streamGeneration)
            put("streamBroken", streamBrokenCount.get())
            put("keyFrameRequests", keyFrameRequests.get())
            put("droppedSegments", streamSegmentsDropped.get())
        })
        obj.put("audio", JSONObject().apply {
            put("status", audioStatus)
            put("error", audioError ?: "")
            put("ready", hasAudioTrack)
            put("pcmFrames", audioPcmFrames.get())
            put("pcmBytes", audioPcmBytes.get())
            put("queueDropped", audioQueueDropped.get())
            put("segments", segmentsSent.get())
            put("bytes", segmentBytesSent.get())
            put("streams", streams.size)
            audioEncoder?.let { enc ->
                put("pcmCalls", enc.pcmCalls)
                put("inputsQueued", enc.inputsQueued)
                put("outputsSeen", enc.outputsSeen)
                put("droppedOld", enc.framesDroppedOld)
            }
        })
        obj.put("latency", JSONObject().apply {
            val vCap = lastVideoCaptureMs.get()
            val aCap = lastAudioCaptureMs.get()
            put("videoIngestMs", videoIngestMs.get())
            put("audioIngestMs", audioIngestMs.get())
            put("fmp4PackMs", fmp4PackMs.get())
            put("segmentIntervalMs", segmentIntervalMs.get())
            put("avSkewMs", if (vCap > 0L && aCap > 0L) vCap - aCap else 0L)
            put("segmentWindowMs", LOW_LATENCY_SEGMENT_MS)
        })
        obj.put("chat", JSONArray().apply {
            chat.takeLast(50).forEach { m -> put(chatJson(m)) }
        })
        return obj
    }

    private fun profileJson(p: UserProfile) = JSONObject().apply {
        put("id", p.id.value)
        put("nickname", p.nickname)
        put("avatar", p.avatar)
    }

    private fun chatJson(m: ChatMessage) = JSONObject().apply {
        put("id", m.id)
        put("senderId", m.senderId.value)
        put("nickname", m.senderNickname)
        put("avatar", m.senderAvatar)
        put("text", m.text)
        put("at", m.sentAtMs)
        put("reaction", m.isReaction)
    }

    suspend fun leave() {
        if (closed) return
        closed = true
        L.i(TAG, "浏览器会话 leave：停媒体")
        stopMedia()
        L.i(TAG, "浏览器会话 leave：关流")
        streams.forEach { it.close() }
        streams.clear()
        observerJob?.cancel(); observerJob = null
        flushJob?.cancel(); flushJob = null
        L.i(TAG, "浏览器会话 leave：退出房间")
        runCatching { client.leave() }
        L.i(TAG, "浏览器会话 leave：取消协程")
        scope.cancel()
        L.i(TAG, "浏览器会话 leave 完成")
    }

    fun closeNow() {
        if (closed) return
        closed = true
        stopMedia()
        streams.forEach { it.close() }
        streams.clear()
        observerJob?.cancel(); observerJob = null
        flushJob?.cancel(); flushJob = null
        runCatching { client.closeNow() }
        scope.cancel()
    }

    companion object {
        private const val TAG = "WebRoomSession"
        /** 单浏览器发送队列上限（完整 fMP4 段，约 2.4 秒）。 */
        internal const val STREAM_QUEUE_CAPACITY = 24
        /** 浏览器 AAC 编码输入队列上限（1024 采样 PCM 块，约 0.5 秒）。 */
        private const val AUDIO_QUEUE_CAPACITY = 24
        private const val DROP_KEYFRAME_COOLDOWN_MS = 1_500L
        /** 低延迟 fMP4 切段窗口（约 2 个 AAC 帧 / 2–3 个视频帧）。 */
        private const val LOW_LATENCY_SEGMENT_MS = 40L
        /** 静止画面单帧最大滞留时间。 */
        private const val LOW_LATENCY_VIDEO_HOLD_MS = 100L
        /** 定时刷出段间隔。 */
        private const val SEGMENT_FLUSH_POLL_MS = 35L
        private val VALID_QUALITY_PRESETS = setOf("SMOOTH", "HD", "UHD", "EXTREME", "ORIGINAL")

        /** 保留完整 ZWJ/肤色组合 Emoji，避免按 UTF-16 `.take(8)` 硬切产生孤代理。 */
        internal fun sanitizeAvatar(raw: String?, fallback: String): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return fallback
            com.jzh.locoview.core.model.EmojiAvatar.sanitize(trimmed)?.let { return it }
            var idx = 0
            var cps = 0
            while (idx < trimmed.length && cps < 4) {
                idx += Character.charCount(trimmed.codePointAt(idx))
                cps++
            }
            return trimmed.substring(0, idx).ifBlank { fallback }
        }

        /** 由浏览器传来的 UUID 生成稳定身份；非法值则随机生成。 */
        fun profileFrom(rawId: String?, nickname: String?, avatar: String?): UserProfile {
            val id = rawId?.takeIf { it.matches(Regex("[0-9a-fA-F-]{16,40}")) }?.let { UserId(it) }
                ?: UserId.generate()
            val nick = UserProfile.sanitizeNickname(nickname.orEmpty())
                ?: UserProfile.default().nickname
            val av = sanitizeAvatar(avatar, UserProfile.AVATAR_CHOICES.random())
            return UserProfile(id = id, nickname = nick, avatar = av)
        }
    }
}
