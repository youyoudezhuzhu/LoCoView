package com.jzh.locoview.sync.audio

import com.jzh.locoview.core.common.MonotonicClock

/**
 * 音频主时钟（单端音画同步的核心）。
 *
 * 为什么以音频为主时钟：
 * - 人耳对音频的"空隙/跳变"极其敏感（几十毫秒的 underrun 就能听出来），
 *   而视频丢一两帧几乎不可见；
 * - 硬件的音频输出时钟（AudioTrack / DAC）是**匀速且不可加速**的，
 *   视频可以等、可以丢，音频不行；
 * - 这是所有专业播放器的通用做法（ffplay/mpv/ExoPlayer 都以音频为基准）。
 *
 * 这个类不直接持有 AudioTrack，而是维护"媒体时间 ↔ 单调时钟"的映射：
 * ```
 * mediaTimeNs = anchorMediaNs + (nowNs - anchorMonoNs)
 * ```
 * 其中 [anchorMonoNs] 由 [onFramesWritten]（写入 PCM 时）或
 * [onTimestamp]（AudioRecord.getTimestamp / AudioTrack timestamp）校准。
 *
 * 关键陷阱（都在注释里写清，避免后人踩）：
 * 1. **不能只用写入时刻当播放时刻**：AudioTrack 有 buffer，写进去 ≠ 出声；
 *    必须用 AudioTimestamp（含 framePosition → 已播放帧数）来锚定。
 * 2. **锚点会漂**：硬件时钟与系统单调钟有 ppm 级偏差，长期会积累；
 *    所以要允许 [reanchor] 并统计漂移。
 * 3. **设备切换（拔耳机/蓝牙）会重置 AudioTrack**：必须能整体重置并重新锚定，
 *    而不是继续用旧锚点。
 */
class AudioClock(
    private val clock: MonotonicClock,
    private val sampleRate: Int,
) {
    /** 上游写入的累计帧数（用于媒体时间计算）。 */
    private var framesWritten: Long = 0

    /** 已确认播放到的帧位置（来自 AudioTimestamp）。 */
    @Volatile
    private var playedFrames: Long = -1
    @Volatile
    private var playedAtMonoNs: Long = 0

    /** 锚点：mediaNs 与 monoNs 的对应关系。 */
    @Volatile
    private var anchorMediaNs: Long = 0
    @Volatile
    private var anchorMonoNs: Long = 0
    @Volatile
    private var anchored: Boolean = false

    /** 播放速率（1.0 = 原速）。软同步时可能微调，但音频通常保持 1.0。 */
    @Volatile
    var playbackRate: Double = 1.0
        private set

    @Volatile
    private var underruns: Long = 0
    @Volatile
    private var reanchors: Long = 0

    /** 用于诊断的抖动/漂移估算。 */
    @Volatile
    private var driftPpm: Double = 0.0
    private var lastAnchorSampleAtMs: Long = 0
    private var hasTimestampAnchor: Boolean = false

    val isAnchored: Boolean get() = anchored

    /** 已写入 AudioTrack 的累计 PCM 帧数（线程安全读）。 */
    @Synchronized
    fun writtenFrames(): Long = framesWritten

    /**
     * 用 AudioTimestamp 锚定。`framePosition` 是"已呈现"的帧位置。
     *
     * 注意 [nanoTime] 必须与构造传入的 [clock] 处于同一时基（例如都是 CLOCK_BOOTTIME）；
     * `AudioTrack.getTimestamp()` 返回的是 `CLOCK_MONOTONIC`，调用方需先做时基换算。
     */
    @Synchronized
    fun onTimestamp(framePosition: Long, nanoTime: Long) {
        if (framePosition < 0) return
        playedFrames = framePosition
        playedAtMonoNs = nanoTime
        val mediaNs = frameToNanos(framePosition)
        // 仅在已有真实硬件时间戳锚点后才估算漂移，避免把首次写入→出声的缓冲深度当成时钟漂移
        if (hasTimestampAnchor) {
            val predicted = anchorMediaNs + ((nanoTime - anchorMonoNs) * playbackRate).toLong()
            val errNs = mediaNs - predicted
            val elapsedMs = (clock.millis() - lastAnchorSampleAtMs).coerceAtLeast(1)
            val ppm = errNs.toDouble() / elapsedMs.toDouble()
            // 一阶低通，避免单次抖动污染
            driftPpm = driftPpm * 0.8 + ppm * 0.2
        }
        lastAnchorSampleAtMs = clock.millis()
        anchorMediaNs = mediaNs
        anchorMonoNs = nanoTime
        anchored = true
        hasTimestampAnchor = true
        reanchors++
    }

    /** 记录一次写入（PCM 送进 AudioTrack）。 */
    @Synchronized
    fun onFramesWritten(frameCount: Int) {
        framesWritten += frameCount
        if (!anchored) {
            // 还没拿到 timestamp：先用"写入即播放"的乐观假设锚定，
            // 这样首帧渲染不会卡住；等 timestamp 来了会纠正。
            anchorMediaNs = frameToNanos(framesWritten - frameCount)
            anchorMonoNs = clock.nanos()
            anchored = true
        }
    }

    fun onUnderrun() { underruns++ }

    /** 当前音频播放到的媒体时间（纳秒）。未锚定时返回 0。 */
    @Synchronized
    fun mediaTimeNanos(): Long {
        if (!anchored) return 0
        val now = clock.nanos()
        val elapsed = ((now - anchorMonoNs) * playbackRate).toLong().coerceAtLeast(0L)
        val predicted = anchorMediaNs + elapsed
        // 上限保护：不超过已写入的量（否则会"超前"，导致视频等音频永远等不到）
        val maxMedia = frameToNanos(framesWritten)
        return minOf(predicted, maxMedia)
    }

    /** 已写入但尚未播放的时长（≈ 音频缓冲），毫秒。 */
    @Synchronized
    fun bufferDepthMs(): Double {
        val written = framesWritten
        val played = if (playedFrames >= 0) playedFrames else 0
        return (written - played).toDouble() / sampleRate * 1000.0
    }

    /**
     * 重新锚定（设备切换、seek、从暂停恢复时调用）。
     * @param mediaTimeNanos 期望的媒体时间
     */
    @Synchronized
    fun reanchor(mediaTimeNanos: Long, atNanos: Long = clock.nanos()) {
        anchorMediaNs = mediaTimeNanos
        anchorMonoNs = atNanos
        anchored = true
        hasTimestampAnchor = false
        playedFrames = -1
    }

    @Synchronized
    fun setPlaybackRate(rate: Double) {
        playbackRate = rate.coerceIn(0.5, 2.0)
    }

    /** seek 后重置帧计数（音频位置跳变）。 */
    @Synchronized
    fun resetFrames() {
        framesWritten = 0
        playedFrames = -1
        anchored = false
        hasTimestampAnchor = false
        lastAnchorSampleAtMs = 0
        driftPpm = 0.0
    }

    fun diagnostics(): Diagnostics = Diagnostics(
        framesWritten = framesWritten,
        playedFrames = playedFrames,
        bufferDepthMs = bufferDepthMs(),
        driftPpm = driftPpm,
        underruns = underruns,
        reanchors = reanchors,
        anchored = anchored,
    )

    data class Diagnostics(
        val framesWritten: Long,
        val playedFrames: Long,
        val bufferDepthMs: Double,
        val driftPpm: Double,
        val underruns: Long,
        val reanchors: Long,
        val anchored: Boolean,
    )

    private fun frameToNanos(frames: Long): Long =
        frames * 1_000_000_000L / sampleRate
}
