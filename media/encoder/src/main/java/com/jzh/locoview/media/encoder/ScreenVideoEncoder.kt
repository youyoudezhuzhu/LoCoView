package com.jzh.locoview.media.encoder

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

/**
 * 屏幕编码器（MediaCodec 硬编 + InputSurface 直通）。
 *
 * 链路：VirtualDisplay →（编码器 InputSurface）→ 硬编 → 本类的输出回调。
 *
 * 关键设计决策（每条都有原因，别随便改）：
 *
 * 1. **用 Callback 而不是轮询 dequeueOutputBuffer**：回调在编码器专属线程上，
 *    不需要额外的 drain 循环线程，也避免了轮询带来的 1 帧级额外延迟。
 * 2. **时间戳来自本类打点，不信任 codec 的 presentationTimeUs**：
 *    调研结论是各厂商编码器对 Surface 输入的 PTS 处理不一致
 *    （有的用 SurfaceTexture 时间、有的用排队时刻、有的补零）。
 *    我们在 `onOutputBufferAvailable` 里用 `elapsedRealtimeNanos()` 打点，
 *    误差 = 编码器流水线深度（约 1–3 帧），但对**同步一致性**无害。
 * 3. **编码线程必须 Looper.prepare()**：部分 MTK/魅族机型在无 Looper 的线程
 *    创建编码器会死锁（scrcpy 踩过的坑）。
 * 4. **SPS/PPS 单独抽出**：新观看者加入时必须先发配置帧才能解码。
 *    这里从第一个带 BUFFER_FLAG_CODEC_CONFIG 的 buffer 里取，并缓存备用。
 */
class ScreenVideoEncoder(
    private val clock: MonotonicClock,
    private val onEncodedFrame: (data: ByteArray, captureNanos: Long, keyFrame: Boolean, config: Boolean) -> Unit,
) {
    data class Stats(
        val encodedFrames: Long = 0,
        val keyFrames: Long = 0,
        val bytes: Long = 0,
        val lastEncodeLatencyMs: Double = 0.0,
    )

    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var negotiated: VideoEncoderConfig.Negotiated? = null

    private val encodedFrames = AtomicLong(0)
    private val keyFrames = AtomicLong(0)
    private val totalBytes = AtomicLong(0)
    @Volatile private var lastPresentedUs = 0L
    @Volatile private var ptsAnchorCodecUs = 0L
    @Volatile private var ptsAnchorClockNs = 0L
    @Volatile private var lastCaptureNanos = 0L
    @Volatile private var lastLatencyMs = 0.0

    /** 缓存的 SPS/PPS（Annex-B，含起始码）。 */
    @Volatile var codecConfig: ByteArray? = null
        private set

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats.asStateFlow()

    val surface: Surface? get() = inputSurface
    val negotiatedInfo: VideoEncoderConfig.Negotiated? get() = negotiated

    /**
     * 启动编码器。
     *
     * @return 协商后的真实参数（必须回报给房间，让 UI 显示实际值而不是配置值）
     */
    fun start(config: com.jzh.locoview.core.model.SourceConfig, screenWidth: Int, screenHeight: Int): VideoEncoderConfig.Negotiated {
        stop()
        val n = VideoEncoderConfig.negotiate(config, screenWidth, screenHeight)
        val ht = HandlerThread("locoview-encoder").apply { start() }
        thread = ht
        handler = Handler(ht.looper)
        val fmt: MediaFormat = VideoEncoderConfig.buildFormat(n)
        val c = try {
            MediaCodec.createEncoderByType(n.mime)
        } catch (t: Throwable) {
            L.w(TAG, "createEncoderByType 失败，尝试按名称创建: ${t.message}")
            MediaCodec.createByCodecName(n.encoderName)
        }
        c.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                // Surface 输入模式下不会有 input buffer，这里什么都不做
            }

            override fun onOutputBufferAvailable(
                codec: MediaCodec,
                index: Int,
                info: MediaCodec.BufferInfo,
            ) {
                try {
                    val buf: ByteBuffer? = codec.getOutputBuffer(index)
                    val out = if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        ByteArray(info.size).also { buf.get(it) }
                    } else null
                    val flags = info.flags
                    val size = info.size
                    val ptsUs = info.presentationTimeUs
                    // 拷贝出 ES 字节后立刻归还硬件编码器输出缓冲，再回调下游，
                    // 避免下游发包/锁竞争反压阻塞编码器流水线。
                    codec.releaseOutputBuffer(index, false)
                    if (out != null) {
                        val isConfig = flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        val isKey = flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        if (isConfig) {
                            codecConfig = out
                        } else {
                            val nowNs = clock.nanos()
                            val captureNanos = deriveCaptureNanos(nowNs, ptsUs)
                            lastLatencyMs = if (lastPresentedUs > 0 && ptsUs > 0) {
                                ((nowNs / 1_000) - ptsUs).toDouble() / 1000.0
                            } else 0.0
                            if (ptsUs > 0) lastPresentedUs = ptsUs
                            encodedFrames.incrementAndGet()
                            if (isKey) keyFrames.incrementAndGet()
                            totalBytes.addAndGet(size.toLong())
                            if (isKey) {
                                codecConfig?.let { cfg ->
                                    onEncodedFrame(cfg, captureNanos, false, true)
                                }
                            }
                            onEncodedFrame(out, captureNanos, isKey, false)
                        }
                    }
                } catch (t: Throwable) {
                    runCatching { codec.releaseOutputBuffer(index, false) }
                    L.w(TAG, "输出处理失败: ${t.message}")
                }
                val s = Stats(
                    encodedFrames = encodedFrames.get(),
                    keyFrames = keyFrames.get(),
                    bytes = totalBytes.get(),
                    lastEncodeLatencyMs = lastLatencyMs,
                )
                _stats.value = s
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                L.e(TAG, "编码器错误: ${e.diagnosticInfo}", e)
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                L.i(TAG, "编码器输出格式: $format")
                // 部分高通/联发科编码器在 prepend-sps-pps 模式下不单独发 BUFFER_FLAG_CODEC_CONFIG，
                // 从 outputFormat 的 csd-0/csd-1 兜底缓存配置帧，确保中途加入的观众与浏览器立即可解码。
                if (codecConfig == null) {
                    val csd0 = runCatching { format.getByteBuffer("csd-0") }.getOrNull()
                    val csd1 = runCatching { format.getByteBuffer("csd-1") }.getOrNull()
                    if (csd0 != null && csd0.remaining() > 0) {
                        val b0 = ByteArray(csd0.remaining()).also { csd0.duplicate().get(it) }
                        val b1 = if (csd1 != null && csd1.remaining() > 0) {
                            ByteArray(csd1.remaining()).also { csd1.duplicate().get(it) }
                        } else ByteArray(0)
                        codecConfig = if (b1.isEmpty()) b0 else (b0 + b1)
                    }
                }
            }
        }, handler)
        configureWithFallback(c, fmt, n)
        val s = c.createInputSurface()
        c.start()
        codec = c
        inputSurface = s
        negotiated = n
        L.i(TAG, "编码器已启动 ${n.encoderName} ${n.width}x${n.height}@${n.fps} ${n.bitrate / 1_000_000}Mbps")
        return n
    }

    /**
     * 部分设备/编码器会拒绝可选 key（CBR、low-latency、operating-rate 等），
     * 表现为 `configure` 抛空消息的 IllegalArgumentException。
     * 先按协商格式配置；失败则退到"只用必需字段"的最小格式，避免整场共享无法开始。
     */
    private fun configureWithFallback(
        codec: MediaCodec,
        format: MediaFormat,
        n: VideoEncoderConfig.Negotiated,
    ) {
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            return
        } catch (t: Throwable) {
            L.w(TAG, "完整编码格式被拒绝（${t.message}），改用最小格式重试")
        }
        val minimal = MediaFormat.createVideoFormat(n.mime, n.width, n.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, n.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, n.fps)
            runCatching { setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, n.fps.toFloat()) }
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        codec.configure(minimal, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }

    /**
     * 将编码器 `info.presentationTimeUs`（SurfaceFlinger 硬件 VSync 时间戳）映射到本机 `clock.nanos()` 基准：
     * - 仅采信单调递增且偏差正常的增量；若编码器输出 0 或跳变 >500ms，则回退到 `nowNs` 重锚。
     */
    private fun deriveCaptureNanos(nowNs: Long, codecPtsUs: Long): Long {
        if (codecPtsUs <= 0L) {
            lastCaptureNanos = maxOf(nowNs, lastCaptureNanos + 1_000_000L)
            return lastCaptureNanos
        }
        val prevCodec = ptsAnchorCodecUs
        if (prevCodec <= 0L || codecPtsUs <= prevCodec) {
            ptsAnchorCodecUs = codecPtsUs
            ptsAnchorClockNs = nowNs
            lastCaptureNanos = maxOf(nowNs, lastCaptureNanos + 1_000_000L)
            return lastCaptureNanos
        }
        val mapped = ptsAnchorClockNs + (codecPtsUs - prevCodec) * 1_000L
        val driftNs = mapped - nowNs
        // 若编码器 PTS 与单调钟漂移超过 120ms（如设备不支持真实 VSync PTS 或画面久停后恢复），重新锚定。
        if (kotlin.math.abs(driftNs) > 120_000_000L) {
            ptsAnchorCodecUs = codecPtsUs
            ptsAnchorClockNs = nowNs
            lastCaptureNanos = maxOf(nowNs, lastCaptureNanos + 1_000_000L)
            return lastCaptureNanos
        }
        val out = maxOf(mapped, lastCaptureNanos + 1_000_000L)
        lastCaptureNanos = out
        return out
    }

    /** 请求立即产出关键帧（新观看者加入时调用）。 */
    fun requestKeyFrame() {
        val c = codec ?: return
        runCatching {
            val params = Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            c.setParameters(params)
        }
    }

    /** 动态调码率（不重建编码器）。 */
    fun setBitrate(bps: Int) {
        val c = codec ?: return
        runCatching {
            val params = Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps)
            c.setParameters(params)
        }
    }

    fun stop() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { inputSurface?.release() }
        codec = null
        inputSurface = null
        thread?.quitSafely()
        thread = null
        handler = null
        negotiated = null
        ptsAnchorCodecUs = 0L
        ptsAnchorClockNs = 0L
        lastCaptureNanos = 0L
        L.i(TAG, "编码器已停止")
    }

    val isRunning: Boolean get() = codec != null

    private companion object { const val TAG = "ScreenEncoder" }
}
