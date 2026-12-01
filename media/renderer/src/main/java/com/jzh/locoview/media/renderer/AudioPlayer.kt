package com.jzh.locoview.media.renderer

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.sync.audio.AudioClock

/**
 * 音频输出（AudioTrack）+ 主时钟锚定。
 *
 * 为什么音频播放要这么"重"：
 * - 音频是**主时钟**（`sync/audio/AudioClock`），视频要跟着它走；
 * - 主时钟必须锚定在**真实出声位置**，而不是"写进缓冲的位置"——
 *   `AudioTrack.getTimestamp()` 给出的 `framePosition` 才是已呈现帧数；
 * - 所以这里每个写入周期都要更新 AudioClock 的锚点。
 *
 * 关键实践：
 * - 用 `MODE_STREAM` + 合理缓冲（约 2–3 个 period），太小会 underrun，太大延迟高；
 * - `getTimestamp` 在部分机型返回失败，此时 AudioClock 退化到"写入即播放"，
 *   精度下降但不会崩（诊断里能看到 `clockAnchored=false`）；
 * - 主音量走 `setVolume`，静音走 `setVolume(0)` 而不是 stop（避免重新起播抖动）。
 */
class AudioPlayer(
    private val clock: MonotonicClock,
    private val sampleRate: Int,
    private val channelCount: Int,
    /**
     * 输出缓冲目标深度（毫秒）。
     *
     * 音频是主时钟：视频会等到"音频真正出声"的那一刻才上屏，所以这里的缓冲深度
     * 会**原封不动地加到端到端延迟上**。曾经固定成 `minBuf * 2`（约 200ms），
     * 表现为整场画面都慢半拍。取 60–120ms 既能吸收网络抖动，又不会明显拖后腿。
     */
    private val bufferMs: Int = 80,
) {
    private var track: AudioTrack? = null
    private val timestamp = AudioTimestamp()
    val audioClock = AudioClock(clock, sampleRate)

    @Volatile private var volume = 1f
    @Volatile private var muted = false
    private var underruns = 0L

    val isReady: Boolean get() = track != null

    fun start() {
        release()
        val channelMask = if (channelCount >= 2)
            AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT,
        )
        // 不能低于系统最小值，否则构造失败；目标深度由调用方按同步模式给出。
        val targetBytes = sampleRate * 2 * channelCount * bufferMs / 1000
        val bufferBytes = maxOf(minBuf, targetBytes).coerceAtLeast(sampleRate / 50 * 2 * channelCount)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (t.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { t.release() }
            throw IllegalStateException("音频输出初始化失败")
        }
        t.play()
        track = t
        audioClock.resetFrames()
        L.i(TAG, "AudioTrack 就绪 ${sampleRate}Hz x$channelCount buf=${bufferBytes}B")
    }

    /**
     * 写入 PCM。
     *
     * @return 实际写入的帧数；<0 表示失败
     */
    fun write(pcm: ByteArray, offset: Int, length: Int): Int {
        val t = track ?: return -1
        val bytesPerFrame = 2 * channelCount
        val written = try {
            @Suppress("DEPRECATION")
            t.write(pcm, offset, length)
        } catch (e: Throwable) {
            L.w(TAG, "AudioTrack.write 失败: ${e.message}")
            return -1
        }
        if (written > 0) {
            audioClock.onFramesWritten(written / bytesPerFrame)
            updateTimestamp()
        }
        return written
    }

    /** 从 AudioTrack 拉一次精确时间戳（每次写入后调，成本很低）。 */
    private fun updateTimestamp() {
        val t = track ?: return
        val ok = runCatching { t.getTimestamp(timestamp) }.getOrDefault(false)
        if (ok) {
            audioClock.onTimestamp(timestamp.framePosition, timestamp.nanoTime)
        }
    }

    /** 当前音频缓冲深度（毫秒）——诊断用。 */
    fun bufferDepthMs(): Double {
        val t = track ?: return 0.0
        val played = if (timestamp.framePosition > 0) timestamp.framePosition else 0
        val written = audioClock.diagnostics().framesWritten
        return (written - played).toDouble() / sampleRate * 1000.0
    }

    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        applyVolume()
    }

    fun setMuted(muted: Boolean) {
        this.muted = muted
        applyVolume()
    }

    private fun applyVolume() {
        val effective = if (muted) 0f else volume
        runCatching { track?.setVolume(effective) }
    }

    fun pause() = runCatching { track?.pause() }.let { }

    fun resume() = runCatching { track?.play() }.let { }

    fun release() {
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
    }

    fun stats(): Stats = Stats(
        underruns = underruns,
        bufferDepthMs = bufferDepthMs(),
        anchored = audioClock.isAnchored,
        driftPpm = audioClock.diagnostics().driftPpm,
    )

    data class Stats(
        val underruns: Long,
        val bufferDepthMs: Double,
        val anchored: Boolean,
        val driftPpm: Double,
    )

    private companion object { const val TAG = "AudioPlayer" }
}
