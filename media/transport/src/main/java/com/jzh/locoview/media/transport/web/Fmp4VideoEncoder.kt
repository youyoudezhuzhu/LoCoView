package com.jzh.locoview.media.transport.web

import com.jzh.locoview.core.common.L

/**
 * 把 H.264 Annex-B 编码帧转换成浏览器 MSE 可播放的 fMP4。
 *
 * 这是浏览器观看的公共内核：既服务于共享者本机（采集→编码→浏览器），
 * 也服务于应用级 Web 门户（远程房间→UDP 接收→浏览器）。
 *
 * 设计约束：
 * - **只支持 H.264**：MSE 对 H.265 的支持基本为零；收到 HEVC 配置帧时
 *   通过 [onUnsupported] 明确告知上层，而不是静默黑屏；
 * - 必须以 IDR 开始：还没有配置帧/首个关键帧之前的 P 帧直接丢弃；
 * - 3–6 帧打成一个媒体段，兼顾延迟与 moof 开销；
 * - 静态画面时由上层定时调用 [flushPending]，避免段落一直攒着。
 */
class Fmp4VideoEncoder(
    /** 初始化段（SPS/PPS 变化时重建）。 */
    private val onInit: (ByteArray) -> Unit = {},
    /** 媒体段（每 3–6 帧一段）。 */
    private val onSegment: (ByteArray) -> Unit = {},
    /** 收到 H.265 配置帧时回调一次。 */
    private val onUnsupported: (String) -> Unit = {},
    /** 与音频共用的时间轴原点；默认独立原点（不影响旧调用方）。 */
    private val timeline: MediaTimeline = MediaTimeline(),
    /**
     * 原始样本模式：只把 SPS/PPS 和 AVCC 样本交给上层，由上层做音视频合流。
     * 设置后不再生成独立视频 fMP4。
     */
    private val onRawConfig: ((sps: ByteArray, pps: ByteArray) -> Unit)? = null,
    private val onRawSample: ((avcc: ByteArray, captureMs: Long, keyFrame: Boolean) -> Unit)? = null,
) {
    private var width = 0
    private var height = 0
    private var fps = 30
    private var muxer: FragmentedMp4Muxer? = null
    private var pending = ArrayList<FragmentedMp4Muxer.Frame>(8)
    private var lastSps: ByteArray? = null
    private var lastPps: ByteArray? = null
    private var batchStartMs = 0L
    private var framesPushed = 0L
    private var unsupportedWarned = false
    private var axisLogged = false
    private var rawConfigured = false
    /** 参考链断裂后，必须等下一个 IDR 才能继续出样本。 */
    private var awaitingKeyFrame = false

    private val rawMode: Boolean
        get() = onRawConfig != null && onRawSample != null

    @Synchronized
    fun setVideoSize(width: Int, height: Int, fps: Int) {
        if (width <= 0 || height <= 0) return
        val changed = width != this.width || height != this.height
        this.width = width
        this.height = height
        if (fps in 1..240) this.fps = fps
        if (changed) {
            // 分辨率变化时必须重建 muxer；旧样本的尺寸与新初始化段不匹配。
            pending.clear()
            lastSps = null
            lastPps = null
            muxer = null
            rawConfigured = false
        }
    }

    val isConfigured: Boolean
        @Synchronized get() = muxer != null

    /**
     * 处理编码器配置帧（Annex-B）。
     * @return true 表示是有效的 H.264 SPS/PPS，已重建初始化段。
     */
    @Synchronized
    fun onConfig(config: ByteArray): Boolean {
        val nals = splitAnnexB(config)
        val sps = nals.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 7 }
        val pps = nals.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 8 }
        if (sps != null && pps != null && rawMode) {
            if (rawConfigured &&
                lastSps?.contentEquals(sps) == true && lastPps?.contentEquals(pps) == true
            ) return true
            if (width <= 0 || height <= 0) return false
            lastSps = sps
            lastPps = pps
            rawConfigured = true
            onRawConfig?.invoke(sps, pps)
            return true
        }
        if (sps != null && pps != null && muxer != null &&
            lastSps?.contentEquals(sps) == true && lastPps?.contentEquals(pps) == true
        ) {
            // 共享者会周期性重发同一组 SPS/PPS（例如每次关键帧）。
            // 参数没变就不要重建 muxer，否则会清掉待发送帧并重复下发初始化段。
            return true
        }
        if (sps == null || pps == null) {
            val hevc = nals.any {
                it.isNotEmpty() && ((it[0].toInt() and 0x7E) ushr 1) in 32..34
            }
            if (hevc && !unsupportedWarned) {
                unsupportedWarned = true
                onUnsupported("共享者使用 H.265，浏览器无法播放。请让共享者改用 H.264 后重新开始共享。")
            }
            return false
        }
        if (width <= 0 || height <= 0) return false
        pending.clear()
        lastSps = sps
        lastPps = pps
        val m = FragmentedMp4Muxer(width, height, fps, sps, pps)
        muxer = m
        onInit(m.buildInitSegment())
        L.i(TAG, "fMP4 初始化段 ${width}x$height fps=$fps SPS=${sps.size}B PPS=${pps.size}B")
        return true
    }

    /**
     * 处理一帧编码视频（Annex-B）。
     * 配置帧请走 [onConfig]；这里收到带 SPS/PPS 的帧也兼容处理。
     */
    @Synchronized
    fun onFrame(data: ByteArray, captureMs: Long, keyFrame: Boolean) {
        if (rawMode) {
            // 部分机型编码器开启 prepend-sps-pps-to-idr-frames 后不会单独发送 BUFFER_FLAG_CODEC_CONFIG，
            // 而是将 SPS/PPS 直接内嵌在 IDR 帧头部；未就绪时自动从中提取配置，避免浏览器永久卡在 connecting。
            if (!rawConfigured) {
                if (!onConfig(data)) return
            }
            // 必须从 IDR 开始；断流重连后同样要等到新的 IDR。
            if (!keyFrame && (framesPushed == 0L || awaitingKeyFrame)) return
            if (keyFrame) awaitingKeyFrame = false
            val raw = annexBToAvcc(data) ?: return
            framesPushed++
            onRawSample?.invoke(raw, captureMs, keyFrame)
            return
        }
        if (muxer == null) {
            if (!onConfig(data)) return
        }
        val m = muxer ?: return
        if (!keyFrame && (framesPushed == 0L || awaitingKeyFrame)) return // 必须从 IDR 开始
        if (keyFrame) awaitingKeyFrame = false
        val avcc = annexBToAvcc(data) ?: return
        if (pending.isEmpty()) batchStartMs = captureMs
        pending.add(FragmentedMp4Muxer.Frame(avcc, captureMs, keyFrame))
        framesPushed++
        if (pending.size >= FRAMES_PER_SEGMENT) flushLocked()
    }

    /**
     * 标记参考链已断（丢帧、重订阅、解码器重置）。
     *
     * 之后的 P 帧一律丢弃，直到下一个 IDR。否则浏览器会拿到引用不存在的 P 帧，
     * 表现为持续花屏/拖影，而且这种错误会一直传到下一个关键帧。
     */
    @Synchronized
    fun markDiscontinuity() {
        awaitingKeyFrame = true
        pending.clear()
    }

    /** 把不足一批的帧刷出去（静态画面时由定时器调用）。 */
    @Synchronized
    fun flushPending() {
        if (pending.isNotEmpty()) flushLocked()
    }

    @Synchronized
    fun reset() {
        pending.clear()
        lastSps = null
        lastPps = null
        muxer = null
        framesPushed = 0
        unsupportedWarned = false
        rawConfigured = false
        awaitingKeyFrame = false
    }

    private fun flushLocked() {
        val m = muxer ?: return
        if (pending.isEmpty()) return
        val batch = pending
        pending = ArrayList(8)
        try {
            val origin = timeline.originFor(batch.first().captureTimeMs)
            if (!axisLogged) {
                axisLogged = true
                L.i(TAG, "视频时间轴 capture=${batch.first().captureTimeMs} origin=$origin")
            }
            val decodeMs = (batch.first().captureTimeMs - origin).coerceAtLeast(0)
            onSegment(m.buildMediaSegment(batch, batchStartMs, decodeMs))
        } catch (t: Throwable) {
            L.w(TAG, "生成媒体段失败: ${t.message}", t)
        }
    }

    /**
     * Annex-B（起始码分隔）→ AVCC（每个 NAL 前加 4 字节长度）。
     */
    private fun annexBToAvcc(data: ByteArray): ByteArray? {
        val nals = splitAnnexB(data)
        if (nals.isEmpty()) return null
        var total = 0
        nals.forEach { total += 4 + it.size }
        val out = ByteArray(total)
        var off = 0
        for (nal in nals) {
            if (nal.isEmpty()) continue
            val len = nal.size
            out[off] = (len ushr 24).toByte()
            out[off + 1] = (len ushr 16).toByte()
            out[off + 2] = (len ushr 8).toByte()
            out[off + 3] = len.toByte()
            off += 4
            System.arraycopy(nal, 0, out, off, len)
            off += len
        }
        return if (off == 0) null else out
    }

    /**
     * 按 Annex-B 起始码切分 NAL，返回不含起始码的 NAL 列表。
     * 同时兼容 3 字节与 4 字节起始码，并吃掉上一段末尾多出的 0x00。
     */
    fun splitAnnexB(data: ByteArray): List<ByteArray> {
        val starts = ArrayList<Pair<Int, Int>>(4)
        var i = 0
        while (i + 3 <= data.size) {
            if (i + 4 <= data.size &&
                data[i].toInt() == 0 && data[i + 1].toInt() == 0 &&
                data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1
            ) {
                starts.add(i to (i + 4))
                i += 4
                continue
            }
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                starts.add(i to (i + 3))
                i += 3
                continue
            }
            i++
        }
        if (starts.isEmpty()) return emptyList()
        val out = ArrayList<ByteArray>(starts.size)
        starts.forEachIndexed { idx, (start, payloadStart) ->
            val end = if (idx + 1 < starts.size) starts[idx + 1].first else data.size
            var e = end
            while (e > payloadStart && data[e - 1].toInt() == 0) e--
            if (e > payloadStart) out.add(data.copyOfRange(payloadStart, e))
        }
        // 最后一个 NAL 的尾部 0 也可能只是填充；上面的循环已去掉。
        return out
    }

    private companion object {
        const val TAG = "Fmp4VideoEncoder"
        const val FRAMES_PER_SEGMENT = 4
    }
}
