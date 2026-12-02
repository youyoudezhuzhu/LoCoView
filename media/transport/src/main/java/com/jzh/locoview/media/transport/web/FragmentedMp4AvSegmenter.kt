package com.jzh.locoview.media.transport.web

/**
 * 把视频/音频原始样本攒成**同一个** fMP4 媒体段。
 *
 * 关键保证（面向浏览器单 SourceBuffer 合流播放）：
 * - **音视频各自独立计算切段窗口**：避免两条轨的采集/编码延迟差击穿 100ms 窗口而退化成每帧一段；
 * - **视频 1 帧前瞻 + 连续时间轴拼接**：有 ≥2 帧视频时保留最后 1 帧作为下一段起点，
 *   这样段尾帧的 duration 由真实的下一帧时刻决定，消除 VFR 屏幕采集在段间留下的空洞/重叠；
 * - **音频按采样点连续递增**：音频 `tfdt` 使用 `sampleRate` 单位、每帧严格 1024 ticks，
 *   吸收采集时间戳抖动与毫秒截断，避免 MSE 音频重同步与缓冲裂隙。
 */
class FragmentedMp4AvSegmenter(
    private val muxer: FragmentedMp4AvMuxer,
    private val timeline: MediaTimeline,
    private val onSegment: (ByteArray) -> Unit,
    private val flushSpanMs: Long = 100L,
    private val maxVideoHoldMs: Long = 250L,
    private val wallClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val video = ArrayList<FragmentedMp4AvMuxer.VideoSample>(8)
    private val audio = ArrayList<FragmentedMp4AvMuxer.AudioSample>(8)
    private var firstVideoArrivedWallMs = -1L
    private var lastVideoEndMs = -1L
    private var lastVideoFrameDurMs = muxer.defaultVideoFrameDurationMs
    private var lastAudioEndTicks = -1L

    @Synchronized
    fun addVideo(data: ByteArray, captureMs: Long, keyFrame: Boolean) {
        if (data.isEmpty()) return
        if (video.isEmpty()) firstVideoArrivedWallMs = wallClockMs()
        video.add(FragmentedMp4AvMuxer.VideoSample(data, captureMs, keyFrame))
        if (video.size >= 2 && video.last().captureTimeMs - video.first().captureTimeMs >= flushSpanMs) {
            flushLocked(forceLoneVideo = false)
        }
    }

    @Synchronized
    fun addAudio(data: ByteArray, captureMs: Long) {
        if (data.isEmpty()) return
        val lockedOrigin = timeline.current
        if (lockedOrigin >= 0L && captureMs < lockedOrigin) return
        audio.add(FragmentedMp4AvMuxer.AudioSample(data, captureMs))
        if (audio.size >= 2 && audio.last().captureTimeMs - audio.first().captureTimeMs >= flushSpanMs) {
            flushLocked(forceLoneVideo = false)
        }
    }

    /** 参考链断裂：丢掉还没发出的视频样本（音频与它无关，照常发）。 */
    @Synchronized
    fun dropPendingVideo() {
        video.clear()
        firstVideoArrivedWallMs = -1L
    }

    /**
     * 定时器调用：及时刷出音频；静止画面超过 [maxVideoHoldMs] 时也刷出滞留的单个视频帧，
     * 正常有帧到达期间不强行切出单帧 P 帧段（避免猜测 16ms 时长造成段间空洞）。
     */
    @Synchronized
    fun flush() {
        val idleLoneVideo = video.size == 1 &&
            firstVideoArrivedWallMs >= 0L &&
            (wallClockMs() - firstVideoArrivedWallMs) >= maxVideoHoldMs
        flushLocked(forceLoneVideo = idleLoneVideo)
    }

    private fun flushLocked(forceLoneVideo: Boolean) {
        val emitVideo: List<FragmentedMp4AvMuxer.VideoSample>
        var nextVideoCaptureMs: Long? = null
        var loneIdleDurMs = 0

        when {
            video.size >= 2 -> {
                emitVideo = ArrayList(video.subList(0, video.size - 1))
                val tail = video.last()
                nextVideoCaptureMs = tail.captureTimeMs
                video.clear()
                video.add(tail)
                firstVideoArrivedWallMs = wallClockMs()
            }
            video.size == 1 -> {
                val only = video[0]
                if (lastVideoEndMs < 0L || only.keyFrame || forceLoneVideo) {
                    emitVideo = listOf(only)
                    if (forceLoneVideo && firstVideoArrivedWallMs >= 0L) {
                        loneIdleDurMs = (wallClockMs() - firstVideoArrivedWallMs)
                            .coerceIn(lastVideoFrameDurMs.toLong(), 1000L).toInt()
                    }
                    video.clear()
                    firstVideoArrivedWallMs = -1L
                } else {
                    emitVideo = emptyList()
                }
            }
            else -> emitVideo = emptyList()
        }

        val rawAudio = if (audio.isEmpty()) emptyList() else audio.toList().also { audio.clear() }
        if (emitVideo.isEmpty() && rawAudio.isEmpty()) return

        val lockedOrigin = timeline.current
        val emitAudio: List<FragmentedMp4AvMuxer.AudioSample>
        val origin: Long
        if (lockedOrigin >= 0L) {
            origin = lockedOrigin
            // 异步 AAC 编码滞后到达的早于时间轴原点的音频帧直接丢弃，
            // 避免被 clamp 到 0 并推高 lastAudioEndTicks 导致后续音画永久延迟。
            emitAudio = rawAudio.filter { it.captureTimeMs >= origin }
            if (emitVideo.isEmpty() && emitAudio.isEmpty()) return
        } else {
            emitAudio = rawAudio
            val earliest = minOf(
                emitVideo.firstOrNull()?.captureTimeMs ?: Long.MAX_VALUE,
                emitAudio.firstOrNull()?.captureTimeMs ?: Long.MAX_VALUE,
            )
            origin = timeline.originFor(earliest)
        }

        var vBase = 0L
        var videoDurations: List<Int>? = null
        if (emitVideo.isNotEmpty()) {
            val rawVBase = (emitVideo.first().captureTimeMs - origin).coerceAtLeast(0L)
            vBase = when {
                lastVideoEndMs < 0L -> rawVBase
                rawVBase <= lastVideoEndMs -> lastVideoEndMs
                rawVBase - lastVideoEndMs <= MAX_VIDEO_STITCH_GAP_MS -> lastVideoEndMs
                else -> rawVBase
            }
            var cursor = vBase
            val durs = ArrayList<Int>(emitVideo.size)
            for (i in emitVideo.indices) {
                val targetEnd = when {
                    i + 1 < emitVideo.size -> (emitVideo[i + 1].captureTimeMs - origin)
                    nextVideoCaptureMs != null -> (nextVideoCaptureMs - origin)
                    loneIdleDurMs > 0 -> cursor + loneIdleDurMs
                    else -> cursor + lastVideoFrameDurMs
                }
                val dur = (targetEnd - cursor).toInt().coerceIn(1, 1000)
                durs.add(dur)
                cursor += dur
            }
            videoDurations = durs
            lastVideoFrameDurMs = durs.last()
            lastVideoEndMs = cursor
        }

        var aBaseMs = 0L
        var aBaseTicks: Long? = null
        if (emitAudio.isNotEmpty()) {
            val rate = muxer.audioSampleRate ?: 48_000
            aBaseMs = (emitAudio.first().captureTimeMs - origin).coerceAtLeast(0L)
            val rawTicks = aBaseMs * rate / FragmentedMp4AvMuxer.TIMESCALE
            val maxDriftTicks = rate.toLong() * MAX_AUDIO_DRIFT_MS / FragmentedMp4AvMuxer.TIMESCALE
            val ticks = when {
                lastAudioEndTicks < 0L -> rawTicks
                rawTicks <= lastAudioEndTicks + maxDriftTicks -> lastAudioEndTicks
                else -> rawTicks
            }
            aBaseTicks = ticks
            lastAudioEndTicks = ticks + emitAudio.size.toLong() * FragmentedMp4AvMuxer.AAC_FRAME_SAMPLES
        }

        val segment = muxer.buildMediaSegment(
            videoSamples = emitVideo,
            videoDecodeTimeMs = vBase,
            audioSamples = emitAudio,
            audioDecodeTimeMs = aBaseMs,
            videoDurationsMs = videoDurations,
            audioDecodeTimeTicks = aBaseTicks,
        )
        onSegment(segment)
    }

    private companion object {
        const val MAX_VIDEO_STITCH_GAP_MS = 500L
        const val MAX_AUDIO_DRIFT_MS = 120L
    }
}
