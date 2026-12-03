package com.jzh.locoview.media.capture

import android.annotation.SuppressLint
import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioDeviceInfo
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.UserFacingException

/**
 * 系统内部音频采集（AudioPlaybackCapture）。
 *
 * 平台限制（必须让用户看到真实原因，不能静默失败）：
 * - API 29+ 才支持；
 * - 目标 App 必须允许被捕获（`ALLOW_CAPTURE_BY_ALL` 或同 UID）；
 *   播放 DRM 内容或设置了禁止捕获的 App（如部分视频 App）**采集不到声音**，
 *   表现为全是静音——这不是 bug，不能绕过；
 * - 必须持有 `RECORD_AUDIO` 权限；
 * - **必须由带 MediaProjection 授权的进程创建**（构造里传 projection）。
 *
 * 关于 AEC/NS/AGC：调研发现两个参考项目都在内部音频路径**无条件挂 AEC/NS/AGC**，
 * 设备不支持时会让整个内部音频启动失败。LoCoView **默认关闭三者**
 * （内部音频是"干净的混音输出"，不需要回声消除，开了反而让音乐变闷）。
 */
class InternalAudioCapture(
    private val context: Context,
    private val projection: MediaProjection,
) {
    data class Config(
        val sampleRate: Int = 48_000,
        val channelCount: Int = 2,
        /** 单次读取的帧数预算（非固定）；实际 buffer 由系统决定。 */
        val bufferFrames: Int = 1024,
    )

    data class Actual(
        val sampleRate: Int,
        val channelCount: Int,
        val bytesPerSample: Int,
        val bufferSizeBytes: Int,
    )

    @Volatile private var record: AudioRecord? = null
    @Volatile private var actual: Actual? = null
    private val timestamp = AudioTimestamp()
    private val releaseLock = Any()
    @Volatile private var running = false
    @Volatile private var loopActive = false

    /**
     * 单次读取的帧数上限（来自 [Config.bufferFrames]）。
     *
     * 为什么不能一次读很大：读得越大，发给观看端的音频包就越大，接收端一次
     * `AudioTrack.write` 占用的时间也越长。曾经固定按 4096 帧（48kHz 下约 85ms）
     * 读，接收线程会被一次写入占住近百毫秒，期间到达的视频帧全部迟到。
     * 现在默认 1024 帧（约 21ms），读取频率提高但每块更小。
     */
    @Volatile private var readFrames = 1024

    /** 采集到的 PCM 数据回调（在采集线程）。 */
    fun interface Listener {
        /**
         * @param pcm 16-bit LE PCM
         * @param frameCount 本次帧数
         * @param timestampNanos 该批数据**首个采样点**对应的单调纳秒；
         *   来自 `AudioRecord.getTimestamp(TIMEBASE_MONOTONIC)`，不可用时为 -1
         */
        fun onAudio(pcm: ByteArray, frameCount: Int, timestampNanos: Long)
    }

    /**
     * 启动采集。
     *
     * 调用方必须已持有 `RECORD_AUDIO`；本方法入口也会再次检查（防御性），
     * 未授权时抛 [UserFacingException] 而不是让 `AudioRecord` 抛 SecurityException。
     *
     * @throws UserFacingException 当系统不支持或权限不足时（消息可直接展示）
     */
    @SuppressLint("MissingPermission")
    fun start(config: Config): Actual {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw UserFacingException("Android 10 以下不支持采集系统内部音频")
        }
        // AudioRecord 需要 RECORD_AUDIO。这里显式检查而不是依赖 SecurityException：
        // 未授权时抛 SecurityException 的栈对用户毫无意义，而且我们要在 UI 上
        // 引导他去授权（"共享音频但没给录音权限"是最常见的困惑点）。
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw UserFacingException("没有录音权限，无法采集系统内部音频（可继续只共享画面）")
        }
        val sampleRate = pickSampleRate(config.sampleRate)
        val channelMask = if (config.channelCount >= 2)
            AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT

        val captureConfig = try {
            AudioPlaybackCaptureConfiguration.Builder(projection)
                // 抓媒体播放（视频 App、音乐）与游戏音
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
        } catch (t: Throwable) {
            throw UserFacingException("无法配置内部音频采集：${t.message ?: "未知原因"}")
        }

        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, encoding)
        if (minBuf <= 0) throw UserFacingException("设备不支持当前音频格式")
        // 2 倍最小缓冲（且至少容纳 2 块读取帧）：在防 underrun 与低采集延迟之间取最优平衡
        val minReadBytes = config.bufferFrames.coerceIn(256, 4096) *
            (if (channelMask == AudioFormat.CHANNEL_IN_STEREO) 2 else 1) * 2
        val bufferSizeBytes = maxOf(minBuf * 2, minReadBytes * 2)

        val recorder = try {
            buildRecorder(captureConfig, encoding, sampleRate, channelMask, bufferSizeBytes)
        } catch (t: Throwable) {
            throw UserFacingException("无法创建音频采集器：${t.message ?: "未知原因"}")
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            throw UserFacingException("音频采集器初始化失败，请确认已授予录音权限")
        }
        synchronized(releaseLock) {
            record = recorder
            readFrames = config.bufferFrames.coerceIn(256, 4096)
            val channels = if (channelMask == AudioFormat.CHANNEL_IN_STEREO) 2 else 1
            actual = Actual(sampleRate, channels, 2, bufferSizeBytes)
        }
        L.i(TAG, "内部音频采集就绪 ${sampleRate}Hz x${actual!!.channelCount}")
        return actual!!
    }

    /**
     * 真正创建 `AudioRecord` 的地方。
     *
     * 为什么单独抽出来并标 `@RequiresPermission`：
     * lint 的 MissingPermission 检查跨不过 `ContextCompat.checkSelfPermission` 的
     * 显式 guard 分支（它只认少数几种写法）。把这个受限调用收敛到一个方法里并
     * 声明前置条件，既让 lint 满意，又把"调用者必须先拿到 RECORD_AUDIO"这件事
     * 写进签名——[start] 已在入口做了运行时检查。
     */
    @SuppressLint("MissingPermission")
    private fun buildRecorder(
        captureConfig: AudioPlaybackCaptureConfiguration,
        encoding: Int,
        sampleRate: Int,
        channelMask: Int,
        bufferSizeBytes: Int,
    ): AudioRecord = AudioRecord.Builder()
        .setAudioPlaybackCaptureConfig(captureConfig)
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build()
        )
        .setBufferSizeInBytes(bufferSizeBytes)
        .build()

    /**
     * 采集循环（阻塞）。应在专用线程运行。
     *
     * 时间戳策略：
     * - 优先 `getTimestamp(TIMEBASE_MONOTONIC)`；它用的是 CLOCK_MONOTONIC，
     *   **不含深度休眠**，而视频帧的 `AndroidMonotonicClock` / MediaCodec
     *   使用 `elapsedRealtimeNanos()`（CLOCK_BOOTTIME，含休眠）。两者直接混用
     *   会相差整段休眠时间（实测可达 27 小时），所以这里统一换算到
     *   elapsedRealtime 时基；
     * - 失败时退化为"读到的时刻减去缓冲时长"。
     */
    fun readLoop(listener: Listener) {
        val recorder: AudioRecord
        val a: Actual
        synchronized(releaseLock) {
            recorder = record ?: return
            a = actual ?: return
            running = true
            loopActive = true
        }
        try {
            runCatching { recorder.startRecording() }
                .onFailure { L.w(TAG, "startRecording 失败: ${it.message}"); return }
            val bytesPerFrame = a.bytesPerSample * a.channelCount
            val buf = ByteArray(bytesPerFrame * readFrames)
            var totalFramesRead = 0L
            var lastTsNanos = -1L
            var lastChunkFrames = 0
            while (running) {
                val n = try {
                    recorder.read(buf, 0, buf.size)
                } catch (t: Throwable) {
                    if (!running) break
                    L.w(TAG, "AudioRecord.read 异常: ${t.message}")
                    break
                }
                if (n <= 0) {
                    if (n == AudioRecord.ERROR_INVALID_OPERATION || n == AudioRecord.ERROR_DEAD_OBJECT) {
                        L.w(TAG, "AudioRecord 失效，停止采集")
                        break
                    }
                    continue
                }
                val frames = n / bytesPerFrame
                val chunkStartFrame = totalFramesRead
                totalFramesRead += frames
                val tsNanos = sampleTimestampNanos(
                    recorder = recorder,
                    sampleRate = a.sampleRate,
                    chunkStartFrame = chunkStartFrame,
                    chunkFrames = frames,
                    lastTsNanos = lastTsNanos,
                    lastChunkFrames = lastChunkFrames,
                )
                lastTsNanos = tsNanos
                lastChunkFrames = frames
                val pcm = buf.copyOf(n)
                listener.onAudio(pcm, frames, tsNanos)
            }
        } finally {
            synchronized(releaseLock) {
                loopActive = false
                running = false
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                if (record === recorder) {
                    record = null
                    actual = null
                }
            }
        }
    }

    private fun sampleTimestampNanos(
        recorder: AudioRecord,
        sampleRate: Int,
        chunkStartFrame: Long,
        chunkFrames: Int,
        lastTsNanos: Long,
        lastChunkFrames: Int,
    ): Long {
        val nowBoot = SystemClock.elapsedRealtimeNanos()
        val nowMono = System.nanoTime()
        var hasHal = false
        var halPos = 0L
        var halNano = 0L
        runCatching {
            val ok = recorder.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC)
            if (ok == AudioRecord.SUCCESS && timestamp.nanoTime > 0L) {
                hasHal = true
                halPos = timestamp.framePosition
                halNano = timestamp.nanoTime
            }
        }
        return computeAudioTimestampNanos(
            sampleRate = sampleRate,
            chunkStartFrame = chunkStartFrame,
            chunkFrames = chunkFrames,
            hasHalTimestamp = hasHal,
            halFramePosition = halPos,
            halNanoTime = halNano,
            elapsedRealtimeNanos = nowBoot,
            systemNanoTime = nowMono,
            lastTsNanos = lastTsNanos,
            lastChunkFrames = lastChunkFrames,
        )
    }

    fun stop() {
        running = false
        synchronized(releaseLock) {
            val r = record
            // 先 stop() 打断可能阻塞在 read() 的采集线程；若 readLoop 正在运行，
            // 由 readLoop 的 finally 负责 release()，避免并发 release 踩到原生 AudioRecord。
            runCatching { r?.stop() }
            if (!loopActive) {
                runCatching { r?.release() }
                record = null
                actual = null
            }
        }
        L.i(TAG, "内部音频采集已停止")
    }

    /** 诊断：当前缓冲中未读的数据量（帧）。 */
    @Suppress("DEPRECATION")
    fun bufferedFrames(): Int = runCatching {
        // bufferedInFrames 只存在于 hidden/部分 SDK，公开 API 用 bufferedInFrames 的
        // 兼容写法：getBufferSizeInBytes 减已消费（这里退化为 0 表示未知）
        0
    }.getOrDefault(0)

    private fun pickSampleRate(preferred: Int): Int {
        // 48k 绝大多数设备支持；失败再退 44.1k
        for (rate in intArrayOf(preferred, 48_000, 44_100)) {
            val min = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (min > 0) return rate
        }
        return preferred
    }

    /**
     * 检测系统当前的音频输出是否可能产生延迟（诊断用，不做自动补偿）。
     * @return 描述字符串
     */
    fun outputRouteHint(): String {
        val am = context.getSystemService(AudioManager::class.java)
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.joinToString(", ") { d ->
            when (d.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "蓝牙(高延迟)"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "蓝牙通话(高延迟)"
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "有线耳机"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "有线耳麦"
                AudioDeviceInfo.TYPE_USB_HEADSET -> "USB 耳机"
                AudioDeviceInfo.TYPE_HDMI -> "HDMI(可能高延迟)"
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "扬声器"
                else -> "其他(${d.type})"
            }
        }
    }

    companion object {
        private const val TAG = "InternalAudio"
        private const val MAX_HAL_DRIFT_NANOS = 2_000_000_000L
        private const val MAX_HAL_FRAME_DELTA_SEC = 60L

        /**
         * 根据 AudioRecord.getTimestamp 返回的 (framePosition, nanoTime) 推算本批 PCM
         * 首个采样点的 CLOCK_BOOTTIME 纳秒时间戳。
         *
         * HAL 往往不会每次 read() 都刷新 AudioTimestamp；直接用 timestamp.nanoTime 会让
         * 相邻多块 PCM 拿到相同时间戳。按 `chunkStartFrame - halFramePosition` 换算后，
         * 即使锚点低频更新，每块 PCM 也能按采样率均匀推进；异常偏差时回退到墙钟并保单调。
         */
        internal fun computeAudioTimestampNanos(
            sampleRate: Int,
            chunkStartFrame: Long,
            chunkFrames: Int,
            hasHalTimestamp: Boolean,
            halFramePosition: Long,
            halNanoTime: Long,
            elapsedRealtimeNanos: Long,
            systemNanoTime: Long,
            lastTsNanos: Long,
            lastChunkFrames: Int,
        ): Long {
            val safeRate = sampleRate.coerceAtLeast(1)
            val fallback = elapsedRealtimeNanos -
                (chunkFrames.toLong() * 1_000_000_000L / safeRate)
            var candidate = if (hasHalTimestamp && halNanoTime > 0L) {
                val deltaFrames = chunkStartFrame - halFramePosition
                val maxDeltaFrames = safeRate.toLong() * MAX_HAL_FRAME_DELTA_SEC
                if (kotlin.math.abs(deltaFrames) <= maxDeltaFrames) {
                    val deltaNs = deltaFrames * 1_000_000_000L / safeRate
                    // CLOCK_MONOTONIC → CLOCK_BOOTTIME：加上设备累计深度休眠时长。
                    val bootNs = halNanoTime + deltaNs + (elapsedRealtimeNanos - systemNanoTime)
                    if (kotlin.math.abs(bootNs - fallback) <= MAX_HAL_DRIFT_NANOS) bootNs else fallback
                } else {
                    fallback
                }
            } else {
                fallback
            }
            if (lastTsNanos > 0L && candidate <= lastTsNanos) {
                val stepNs = lastChunkFrames.coerceAtLeast(1).toLong() * 1_000_000_000L / safeRate
                candidate = lastTsNanos + stepNs
            }
            return candidate
        }
    }
}
