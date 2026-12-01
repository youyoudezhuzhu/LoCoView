package com.jzh.locoview.media.transport.web

/**
 * 把视频/音频原始样本攒成**同一个** fMP4 媒体段。
 *
 * 视频与音频按各自节奏到达；这里按约 100ms 的窗口切段，段内可以只有
 * 一条轨（纯音频段/纯视频段）。两条轨的 `tfdt` 都减去同一个
 * [MediaTimeline] 原点，浏览器因此能把它们放进同一条时间线。
 */
class FragmentedMp4AvSegmenter(
    private val muxer: FragmentedMp4AvMuxer,
    private val timeline: MediaTimeline,
    private val onSegment: (ByteArray) -> Unit,
    private val flushSpanMs: Long = 100L,
) {
    private val video = ArrayList<FragmentedMp4AvMuxer.VideoSample>(8)
    private val audio = ArrayList<FragmentedMp4AvMuxer.AudioSample>(8)
    private var firstCaptureMs = -1L

    @Synchronized
    fun addVideo(data: ByteArray, captureMs: Long, keyFrame: Boolean) {
        if (data.isEmpty()) return
        if (firstCaptureMs < 0) firstCaptureMs = captureMs
        video.add(FragmentedMp4AvMuxer.VideoSample(data, captureMs, keyFrame))
        maybeFlushLocked(captureMs)
    }

    @Synchronized
    fun addAudio(data: ByteArray, captureMs: Long) {
        if (data.isEmpty()) return
        if (firstCaptureMs < 0) firstCaptureMs = captureMs
        audio.add(FragmentedMp4AvMuxer.AudioSample(data, captureMs))
        maybeFlushLocked(captureMs)
    }

    /** 参考链断裂：丢掉还没发出的视频样本（音频与它无关，照常发）。 */
    @Synchronized
    fun dropPendingVideo() {
        video.clear()
        firstCaptureMs = audio.firstOrNull()?.captureTimeMs ?: -1L
    }

    /** 定时器调用：即使画面/声音静止也要把已攒的样本发出去。 */
    @Synchronized
    fun flush() {
        flushLocked()
    }

    private fun maybeFlushLocked(latestCaptureMs: Long) {
        if (video.isEmpty() && audio.isEmpty()) return
        if (latestCaptureMs - firstCaptureMs >= flushSpanMs) flushLocked()
    }

    private fun flushLocked() {
        if (video.isEmpty() && audio.isEmpty()) return
        val v = video.toList()
        val a = audio.toList()
        video.clear()
        audio.clear()
        firstCaptureMs = -1L

        val earliest = minOf(
            v.firstOrNull()?.captureTimeMs ?: Long.MAX_VALUE,
            a.firstOrNull()?.captureTimeMs ?: Long.MAX_VALUE,
        )
        val origin = timeline.originFor(earliest)
        val vBase = if (v.isEmpty()) 0L else (v.first().captureTimeMs - origin).coerceAtLeast(0)
        val aBase = if (a.isEmpty()) 0L else (a.first().captureTimeMs - origin).coerceAtLeast(0)
        val segment = muxer.buildMediaSegment(v, vBase, a, aBase)
        onSegment(segment)
    }
}
