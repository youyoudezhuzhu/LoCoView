package com.jzh.locoview.media.decoder

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.UserFacingException

/**
 * 硬件视频解码器封装。
 *
 * 关键点（来自 R02/R03 调研）：
 * - **必须用 output Surface**，不要用 ByteBuffer 输出（否则要自己做 YUV→RGB，违背"禁止 CPU 像素拷贝"）；
 * - 解码器输入是 Annex-B ES（带起始码），MediaCodec 两种格式都吃，
 *   但如果编码端输出 AVCC（长度前缀），必须先转成 Annex-B——这里统一假设 Annex-B；
 * - `queueInputBuffer` 的 `presentationTimeUs` 用我们自己的 `captureNanos/1000`，
 *   **不要用编码器给的 PTS**（不可信，见 TECHNICAL_RESEARCH V26）；
 * - 解码器有内部重排缓冲，`dequeueOutputBuffer` 出来的帧时间戳可能与输入不同——
 *   这是解码器行为，我们靠 Surface 渲染时机控制，不依赖它。
 */
class VideoDecoder(
    private val onOutputAvailable: (presentationTimeUs: Long) -> Unit,
    private val onFrameDropped: () -> Unit = {},
    /** SurfaceFlinger 真正完成 VSync 上屏时的回调（区分“提交解码”与“真实显示”）。 */
    private val onFramePresented: ((presentationTimeUs: Long, renderedNanoTime: Long) -> Unit)? = null,
) {
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var renderedCallbackThread: HandlerThread? = null
    @Volatile private var active = false
    private var width = 0
    private var height = 0
    @Volatile private var decodedFrames = 0L
    @Volatile private var presentedFrames = 0L
    @Volatile private var errorCount = 0L
    @Volatile var activeCodecName: String = ""
        private set

    /**
     * 渲染时刻决策器（System.nanoTime 基准）。
     *
     * - 返回正常时间戳：用 `releaseOutputBuffer(index, timestamp)` 让 SurfaceFlinger 定时呈现；
     * - 返回 [DROP_FRAME]：丢弃该帧（已解码，但已经落后音频太多）；
     * - 未设置：立即渲染。
     *
     * 这是真正实现"音频主时钟"的地方——之前的实现无论调度结果如何都立刻渲染，
     * 等于三种同步模式没有任何区别。
     */
    /**
     * 即时直出模式（排查/兼容老旧电视芯片或激进 MEMC 补帧时使用）：
     * - `false`（默认）：使用带 VSync 相位修正时间戳的 `releaseOutputBuffer(index, timestampNs)`；
     * - `true`：直接 `releaseOutputBuffer(index, true)` 由 HWComposer 在下一 VSync 呈现，避免旧驱动时间戳冲突。
     */
    @Volatile
    var useImmediateRender: Boolean = false

    var renderAtProvider: ((presentationTimeUs: Long) -> Long)? = null

    val isConfigured: Boolean get() = codec != null

    /**
     * 初始化解码器。
     *
     * @param mime 编码格式（video/avc 或 video/hevc）
     * @param csd 解码器配置数据（SPS/PPS/VPS）。**必须提供**，否则部分设备无法解码。
     */
    @Synchronized
    fun configure(mime: String, width: Int, height: Int, csd: List<ByteArray>) {
        release()
        val safeW = maxOf(width, 16)
        val safeH = maxOf(height, 16)
        val name = findDecoder(mime, safeW, safeH)
            ?: throw UserFacingException("设备不支持该视频格式的解码")
        val fmt = MediaFormat.createVideoFormat(mime, safeW, safeH).apply {
            if (csd.isNotEmpty()) {
                runCatching {
                    val parts = if (mime == MediaFormat.MIMETYPE_VIDEO_AVC && csd.size == 1) {
                        splitAvcCsd(csd.first())
                    } else {
                        csd
                    }
                    if (parts.isNotEmpty()) {
                        setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(parts[0]))
                    }
                    if (parts.size > 1) {
                        setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(parts[1]))
                    }
                }
            }
            // 低延迟：允许解码器输出可丢弃的帧标记
            runCatching { setInteger(MediaFormat.KEY_LOW_LATENCY, 1) }
            runCatching { setInteger(MediaFormat.KEY_PRIORITY, 0) }
        }
        val surfaceHolder = SurfaceProvider.current()
            ?: throw UserFacingException("视频显示还没有准备好")
        if (!surfaceHolder.isValid) {
            throw UserFacingException("视频显示表面已失效")
        }
        val c = try {
            MediaCodec.createByCodecName(name)
        } catch (t: Throwable) {
            MediaCodec.createDecoderByType(mime)
        }
        try {
            c.configure(fmt, surfaceHolder, null, 0)
            val presentedCb = onFramePresented
            if (presentedCb != null) {
                val ht = HandlerThread("locoview-frame-rendered").apply { start() }
                renderedCallbackThread = ht
                runCatching {
                    c.setOnFrameRenderedListener({ _, presentationTimeUs, nanoTime ->
                        presentedFrames++
                        presentedCb.invoke(presentationTimeUs, nanoTime)
                    }, Handler(ht.looper))
                }
            }
            c.start()
        } catch (t: Throwable) {
            runCatching { c.release() }
            runCatching { renderedCallbackThread?.quitSafely() }
            renderedCallbackThread = null
            throw t
        }
        codec = c
        surface = surfaceHolder
        active = true
        this.width = safeW
        this.height = safeH
        decodedFrames = 0
        presentedFrames = 0
        activeCodecName = name
        L.i(TAG, "解码器就绪 $name ${safeW}x$safeH")
    }

    /**
     * 送入一帧 ES 数据（阻塞直到送入成功或超时）。
     * @param presentationNanos 本地呈现时刻（纳秒），会转成 µs 作为 PTS
     * @param config 是否为 SPS/PPS/VPS 配置帧（需携带 BUFFER_FLAG_CODEC_CONFIG）
     */
    @Synchronized
    fun submitFrame(
        data: ByteArray,
        presentationNanos: Long,
        keyFrame: Boolean,
        config: Boolean = false,
    ): Boolean {
        val c = codec ?: return false
        // 入队前先排空已解码输出，释放解码器内部槽位；若输入队列仍暂时满，再排空重试一次，
        // 避免误判失败触发 waitingForKeyFrame 定格与关键帧风暴。
        drain()
        var idx = try {
            c.dequeueInputBuffer(INPUT_TIMEOUT_US)
        } catch (t: Throwable) {
            errorCount++
            return false
        }
        if (idx < 0) {
            drain()
            idx = try {
                c.dequeueInputBuffer(INPUT_TIMEOUT_US)
            } catch (t: Throwable) {
                errorCount++
                return false
            }
        }
        if (idx < 0) return false
        val buf = c.getInputBuffer(idx)
        if (buf == null) {
            runCatching { c.queueInputBuffer(idx, 0, 0, 0L, 0) }
            errorCount++
            return false
        }
        val ptsUs = if (config) 0L else presentationNanos / 1_000
        val flags = if (config) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
        if (data.size > buf.capacity()) {
            L.w(TAG, "编码帧(${data.size}B)超出解码器输入缓冲(${buf.capacity()}B)，跳过该帧")
            runCatching { c.queueInputBuffer(idx, 0, 0, ptsUs, 0) }
            errorCount++
            return false
        }
        buf.clear()
        try {
            buf.put(data)
            c.queueInputBuffer(idx, 0, data.size, ptsUs, flags)
        } catch (t: Throwable) {
            L.w(TAG, "queueInputBuffer 失败: ${t.message}")
            runCatching { c.queueInputBuffer(idx, 0, 0, ptsUs, 0) }
            errorCount++
            return false
        }
        drain()
        return true
    }

    /** 排空解码器输出（驱动 Surface 渲染）。 */
    @Synchronized
    fun drain() {
        val c = codec ?: return
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIdx = try {
                c.dequeueOutputBuffer(info, DRAIN_TIMEOUT_US)
            } catch (t: Throwable) {
                errorCount++
                return
            }
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val fmt = c.outputFormat
                    L.d(TAG, "输出格式变化: ${fmt.getString(MediaFormat.KEY_MIME)}")
                }
                outIdx >= 0 -> {
                    if (info.size <= 0) {
                        runCatching { c.releaseOutputBuffer(outIdx, false) }
                    } else {
                        val scheduled = renderAtProvider?.invoke(info.presentationTimeUs)
                        if (scheduled == DROP_FRAME) {
                            runCatching { c.releaseOutputBuffer(outIdx, false) }
                            onFrameDropped()
                        } else {
                            // 零阻塞上屏：抖动缓冲已前置到压缩帧队列（videoQueue），
                            // 这里绝不能在持锁状态 parkNanos（会饿死解码输入队列并引发锯齿状卡顿）。
                            if (useImmediateRender) {
                                runCatching { c.releaseOutputBuffer(outIdx, true) }
                            } else {
                                val at = scheduled ?: System.nanoTime()
                                val safeAt = maxOf(at, System.nanoTime() + 1_000_000L)
                                runCatching { c.releaseOutputBuffer(outIdx, safeAt) }
                            }
                            decodedFrames++
                            onOutputAvailable(info.presentationTimeUs)
                        }
                    }
                }
            }
        }
    }

    /** 请求关键帧（仅解码器支持时有效）。 */
    @Synchronized
    fun requestKeyFrame() {
        val c = codec ?: return
        runCatching {
            val params = android.os.Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            c.setParameters(params)
        }
    }

    /**
     * 清空解码器（严重失步 / 参考链断裂时）。
     *
     * 同步模式下 `flush()` 后编解码器自动保持 Running 状态，**不得再调 `start()`**
     * （仅异步 Callback 模式才需要 `start()`；同步模式调 `start()` 会抛 IllegalStateException）。
     */
    @Synchronized
    fun reset() {
        val c = codec ?: return
        runCatching { c.flush() }
            .onFailure { L.w(TAG, "flush 失败: ${it.message}") }
        errorCount++
    }

    @Synchronized
    fun release() {
        active = false
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        surface = null
        runCatching { renderedCallbackThread?.quitSafely() }
        renderedCallbackThread = null
        L.d(TAG, "解码器已释放")
    }

    fun stats(): Stats = Stats(decodedFrames, errorCount, width, height, presentedFrames)

    data class Stats(
        val decodedFrames: Long,
        val errors: Long,
        val width: Int,
        val height: Int,
        val presentedFrames: Long = decodedFrames,
    )

    private fun findDecoder(mime: String, width: Int, height: Int): String? {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val candidates = list.codecInfos.filter { info ->
            !info.isEncoder &&
                !info.name.endsWith(".secure", ignoreCase = true) &&
                info.supportedTypes.any { it.equals(mime, true) }
        }
        // 严格硬件优先（Android 10+ 原生 isHardwareAccelerated && !isSoftwareOnly），
        // 避免部分电视盒子把 DRM .secure 或非 OMX.google 命名的软解器排在前面导致卡顿。
        return candidates.firstOrNull { info ->
            info.isHardwareAccelerated &&
                !info.isSoftwareOnly &&
                !info.name.startsWith("OMX.google", ignoreCase = true) &&
                !info.name.startsWith("c2.android", ignoreCase = true)
        }?.name
            ?: candidates.firstOrNull { info ->
                !info.isSoftwareOnly &&
                    !info.name.startsWith("OMX.google", ignoreCase = true) &&
                    !info.name.startsWith("c2.android", ignoreCase = true)
            }?.name
            ?: candidates.firstOrNull()?.name
    }

    /** 把合并在一起的 Annex-B H.264 CSD 拆成 [SPS, PPS]（含起始码），适配高通 Codec2 csd-0/csd-1 要求。 */
    private fun splitAvcCsd(raw: ByteArray): List<ByteArray> {
        val starts = ArrayList<Int>(4)
        var i = 0
        while (i + 3 <= raw.size) {
            if (i + 4 <= raw.size && raw[i] == 0.toByte() && raw[i + 1] == 0.toByte() &&
                raw[i + 2] == 0.toByte() && raw[i + 3] == 1.toByte()
            ) {
                starts.add(i); i += 4; continue
            }
            if (raw[i] == 0.toByte() && raw[i + 1] == 0.toByte() && raw[i + 2] == 1.toByte()) {
                starts.add(i); i += 3; continue
            }
            i++
        }
        if (starts.size < 2) return listOf(raw)
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (idx in starts.indices) {
            val s = starts[idx]
            val e = if (idx + 1 < starts.size) starts[idx + 1] else raw.size
            val hdrLen = if (s + 3 < e && raw[s + 2] == 0.toByte() && raw[s + 3] == 1.toByte()) 4 else 3
            if (s + hdrLen >= e) continue
            val nalType = raw[s + hdrLen].toInt() and 0x1F
            if (nalType == 7 && sps == null) sps = raw.copyOfRange(s, e)
            else if (nalType == 8 && pps == null) pps = raw.copyOfRange(s, e)
        }
        return if (sps != null && pps != null) listOf(sps, pps) else listOf(raw)
    }

    /**
     * Surface 提供者：解码器需要输出到当前 UI 的 Surface。
     * 用可替换的持有者而不是构造函数注入，因为 Surface 在配置/旋转时会变。
     */
    object SurfaceProvider {
        @Volatile
        private var current: Surface? = null
        fun set(surface: Surface?) { current = surface }
        fun current(): Surface? = current
    }

    companion object {
        /** [renderAtProvider] 返回该值表示丢弃。 */
        const val DROP_FRAME = Long.MIN_VALUE

        /**
         * 向 SurfaceFlinger 与电视 HWComposer / MEMC 补帧引擎声明源视频帧率（API 30+）。
         * 使用 `FRAME_RATE_COMPATIBILITY_FIXED_SOURCE` 避免系统误判帧率导致补帧抽搐或 3:2 pulldown 抖动。
         */
        fun applySurfaceFrameRate(surface: Surface?, fps: Int) {
            if (surface == null || !surface.isValid || fps !in 15..240) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    surface.setFrameRate(
                        fps.toFloat(),
                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                    )
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    surface.setFrameRate(
                        fps.toFloat(),
                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    )
                }
            }
        }

        private const val TAG = "VideoDecoder"
        private const val INPUT_TIMEOUT_US = 10_000L
        private const val DRAIN_TIMEOUT_US = 0L
    }
}
