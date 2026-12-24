package com.jzh.locoview.media.renderer

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.sync.audio.AudioClock
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

/**
 * 音频输出（AudioTrack）+ 主时钟锚定。
 *
 * 为什么音频播放要这么"重"：
 * - 音频是**主时钟**（`sync/audio/AudioClock`），视频要跟着它走；
 * - 主时钟必须锚定在**真实出声位置**，而不是"写进缓冲的位置"——
 *   `AudioTrack.getTimestamp()` 给出的 `framePosition` 才是已呈现帧数；
 * - 所以这里每个写入周期都要更新 AudioClock 的锚点。
 *
 * **写入必须与网络线程解耦**（alpha.7 修复）：
 * MediaCodec/AudioTrack 的 `write()` 是阻塞的。以前它在 UDP 接收线程上直接写，
 * 屏幕采集的音频块可能长达 80ms（AudioRecord 一次读 4096 帧），一次写入就会把
 * 接收线程占住同样长的时间；这段时间里到达的视频包只能等在 socket 里，
 * 处理时按"晚于音频"被调度器丢弃——表现就是**声音流畅、画面掉帧**。
 * 现在 [write] 只入队，真正的写入在独立线程上做；队列有上限，超出时丢最旧的整块
 * 并计入诊断，绝不无限积压。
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

    /** AudioTrack 自己统计的欠载次数（爆音的直接证据，API 24+）。 */
    @Volatile private var underruns = 0L

    private class AudioChunk(val data: ByteArray, val targetPlayNanos: Long)

    private val bytesPerFrame = 2 * channelCount
    private val queue = LinkedBlockingQueue<AudioChunk>()
    private val queuedFrames = AtomicLong(0)
    private val droppedFrames = AtomicLong(0)
    @Volatile private var writerRunning = false
    @Volatile private var writer: Thread? = null

    /** 队列上限：吸收网络抖动，但不让延迟无限增长。 */
    private val maxQueuedFrames: Long = sampleRate.toLong() * MAX_QUEUE_MS / 1000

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
            // 优先走低延迟混音通道，避免 Android TV / HDMI 默认落入 400–500ms 深缓冲通道导致视频调度卡顿丢帧。
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        if (t.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { t.release() }
            throw IllegalStateException("音频输出初始化失败")
        }
        t.play()
        track = t
        applyVolume()
        audioClock.resetFrames()
        droppedFrames.set(0)
        underruns = 0
        writerRunning = true
        writer = Thread({ writeLoop(t) }, "locoview-audio-out").apply {
            isDaemon = true
            start()
        }
        L.i(TAG, "AudioTrack 就绪 ${sampleRate}Hz x$channelCount buf=${bufferBytes}B")
    }

    /**
     * 下一块即将写入的 PCM 对应的 AudioTrack 累计帧位置（已写入 + 队列中待写）。
     * 用于把首帧/重锚帧的采集时间戳精确绑定到 DAC 播放进度。
     */
    fun nextTrackFramePosition(): Long =
        audioClock.writtenFrames() + queuedFrames.get().coerceAtLeast(0L)

    /** 队列溢出丢弃的累计音频帧数。 */
    fun droppedFrameCount(): Long = droppedFrames.get()

    /**
     * 入队 PCM（**不阻塞**）。真正的 AudioTrack 写在内部线程上。
     *
     * @return 入队的帧数；<0 表示输出尚未就绪
     */
    fun write(pcm: ByteArray, offset: Int, length: Int, targetPlayNanos: Long = 0L): Int {
        if (track == null) return -1
        val copy = if (offset == 0 && length == pcm.size) pcm else pcm.copyOfRange(offset, offset + length)
        val frames = copy.size / bytesPerFrame
        queue.offer(AudioChunk(copy, targetPlayNanos))
        var total = queuedFrames.addAndGet(frames.toLong())
        // 超出上限：丢最旧的整块。宁可有一次轻微断音，也不让延迟越积越大。
        // 保留队尾刚入队的那块，避免单块超限时把新数据也丢掉。
        while (total > maxQueuedFrames && queue.size > 1) {
            val old = queue.poll() ?: break
            val f = (old.data.size / bytesPerFrame).toLong()
            total = queuedFrames.addAndGet(-f)
            droppedFrames.addAndGet(f)
        }
        return frames
    }

    private fun writeLoop(t: AudioTrack) {
        // 音频写入线程用音频优先级：被系统调度挤开就会欠载（爆音）。
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
        while (writerRunning) {
            val chunk = try {
                queue.poll(200, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                break
            } ?: continue
            queuedFrames.addAndGet(-(chunk.data.size / bytesPerFrame).toLong())
            // 若调用方传入了 PTP 对齐的目标上屏时刻（CLOCK_MONOTONIC），
            // 仅在 AudioTrack 自身缓冲尚未过高（< 180ms）且队列较浅时温和等待到 MIX_AHEAD_NS，
            // 避免 MTK/TV 深缓冲设备上过度停顿造成 underrun 爆音。
            if (chunk.targetPlayNanos > 0L && queue.size <= 3 && bufferDepthMs() < 180.0) {
                var remaining = chunk.targetPlayNanos - MIX_AHEAD_NS - System.nanoTime()
                while (remaining in 2_000_000L..MAX_HOLD_NS && writerRunning &&
                    queue.size <= 3 && bufferDepthMs() < 180.0
                ) {
                    LockSupport.parkNanos(remaining.coerceAtMost(8_000_000L))
                    remaining = chunk.targetPlayNanos - MIX_AHEAD_NS - System.nanoTime()
                }
            }
            val written = try {
                @Suppress("DEPRECATION")
                t.write(chunk.data, 0, chunk.data.size)
            } catch (e: Throwable) {
                L.w(TAG, "AudioTrack.write 失败: ${e.message}")
                -1
            }
            if (written > 0) {
                audioClock.onFramesWritten(written / bytesPerFrame)
                updateTimestamp()
            }
            @Suppress("DEPRECATION")
            val u = runCatching { t.underrunCount }.getOrDefault(0).toLong()
            if (u > underruns) underruns = u
        }
    }

    /**
     * 从 AudioTrack 拉一次精确时间戳并换算到 [clock] 同基准。
     *
     * 关键：`AudioTrack.getTimestamp()` 返回的是 `CLOCK_MONOTONIC`（`System.nanoTime()`，
     * 休眠不走），而 [clock] 使用 `CLOCK_BOOTTIME`（`elapsedRealtimeNanos()`，含深度休眠）。
     * 不做时基换算时，设备只要休眠过，差值会达到数小时，导致 AudioClock 被钉死在
     * framesWritten 上限并引发视频每 3 秒重锚卡顿。
     */
    private fun updateTimestamp() {
        val t = track ?: return
        val ok = runCatching { t.getTimestamp(timestamp) }.getOrDefault(false)
        if (!ok || timestamp.nanoTime <= 0L) return
        val clockNow = clock.nanos()
        val monoNow = System.nanoTime()
        val alignedNs = timestamp.nanoTime + (clockNow - monoNow)
        if (kotlin.math.abs(alignedNs - clockNow) <= MAX_TIMESTAMP_OFFSET_NS) {
            audioClock.onTimestamp(timestamp.framePosition, alignedNs)
        }
    }

    /** 当前音频积压（队列中未写入 + AudioTrack 中未播放），毫秒——诊断用。 */
    fun bufferDepthMs(): Double {
        val d = audioClock.diagnostics()
        val played = if (d.playedFrames > 0) d.playedFrames else 0
        val total = queuedFrames.get() + d.framesWritten - played
        return total.coerceAtLeast(0).toDouble() / sampleRate * 1000.0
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
        writerRunning = false
        writer?.interrupt()
        val w = writer
        if (w != null) {
            runCatching { w.join(500) }
            if (w.isAlive) {
                // 写线程可能正卡在阻塞的 AudioTrack.write 上：stop 让 write 返回，
                // 再等它退出，避免在 write 进行中 release 掉 track。
                runCatching { track?.stop() }
                runCatching { w.join(500) }
            }
        }
        writer = null
        queue.clear()
        queuedFrames.set(0)
        // Android AudioTrack 要求先 pause/stop 再 flush，播放中调用 flush 无效。
        runCatching { track?.pause() }
        runCatching { track?.flush() }
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
    }

    fun stats(): Stats = Stats(
        underruns = underruns,
        bufferDepthMs = bufferDepthMs(),
        anchored = audioClock.isAnchored,
        driftPpm = audioClock.diagnostics().driftPpm,
        droppedFrames = droppedFrames.get(),
    )

    data class Stats(
        val underruns: Long,
        val bufferDepthMs: Double,
        val anchored: Boolean,
        val driftPpm: Double,
        /** 队列溢出时丢弃的音频帧数（诊断用；非零通常意味着链路长期跟不上）。 */
        val droppedFrames: Long = 0,
    )

    private companion object {
        const val TAG = "AudioPlayer"
        /** 队列上限：约 0.5 秒音频。 */
        const val MAX_QUEUE_MS = 500L
        /** 过滤异常 HAL 时间戳跳变（5 秒容差）。 */
        const val MAX_TIMESTAMP_OFFSET_NS = 5_000_000_000L
        /** 提前 15ms 喂入 AudioTrack 防止 DAC 欠载爆音。 */
        const val MIX_AHEAD_NS = 15_000_000L
        /** 单块音频最大等待上限（防止异常时间戳阻塞写线程）。 */
        const val MAX_HOLD_NS = 250_000_000L
    }
}
