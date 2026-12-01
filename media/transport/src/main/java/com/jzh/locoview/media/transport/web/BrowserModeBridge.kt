package com.jzh.locoview.media.transport.web

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 浏览器模式的桥接层：把「编码后的 H.264 帧」变成「浏览器能播的东西」。
 *
 * ## 数据流
 *
 * ```
 * ScreenVideoEncoder ──ES 帧(Annex-B)──► BrowserModeBridge
 *                                         ├─ SPS/PPS 变化 → 重建 fMP4 初始化段
 *                                         ├─ 帧组(3~6 帧) ──► FragmentedMp4Muxer ──► 媒体段
 *                                         └─ push 给 BrowserStreamServer 的所有观看者
 * ```
 *
 * ## 为什么要"帧组"而不是"一帧一段"
 *
 * 每帧单独一个 moof+mdat 的开销很大：一帧 30KB 却要配 ~150 字节的 moof，
 * 且浏览器每段都要走一次 appendBuffer。3–6 帧一段在延迟（~100ms）与开销之间平衡。
 *
 * ## 必须强制 H.264
 *
 * 浏览器 MSE 对 H.265 的支持基本为零。所以浏览器模式启动时，
 * 共享者侧必须切到 H.264 编码——这个桥接层会在收到 HEVC 帧时报错并提示，
 * 而不是静默地推一个浏览器放不了的东西。
 */
class BrowserModeBridge(
    private val clock: MonotonicClock,
    private val server: BrowserStreamServer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var muxer: FragmentedMp4Muxer? = null
    private var pendingFrames = ArrayList<FragmentedMp4Muxer.Frame>(8)
    private var batchStartMs = 0L
    private var groupJob: Job? = null

    @Volatile private var videoWidth = 0
    @Volatile private var videoHeight = 0
    @Volatile private var sps: ByteArray? = null
    @Volatile private var pps: ByteArray? = null
    @Volatile private var fps = 30
    @Volatile private var running = false
    @Volatile private var unsupportedCodecWarned = false

    private var framesPushed = 0L
    private var segmentsPushed = 0L

    val isRunning: Boolean get() = running

    /**
     * 启动。必须由共享者侧在开始共享**之前**调用，
     * 因为它决定了编码器要用 H.264。
     *
     * @param port 0 表示系统分配
     * @return 实际监听端口（要给用户展示"用浏览器打开 http://x.x.x.x:port"）
     */
    fun start(
        width: Int,
        height: Int,
        fps: Int,
        validateTicket: (String) -> Boolean,
        roomInfo: () -> String,
        onChat: (nickname: String, text: String) -> Unit,
        recentChat: () -> String,
        port: Int = 0,
    ): Int {
        if (running) return server.actualPort
        videoWidth = width
        videoHeight = height
        this.fps = if (fps in 1..240) fps else 30
        running = true

        val p = server.start()
        // 服务器构造参数已在外部传好（见 RoomController），这里只补关键帧请求
        server.keyFrameRequester = { keyFrameCallback?.invoke() }

        // 定期把累积不足一批的帧刷出去（低帧率/静态画面时不会一直等）
        groupJob = scope.launch {
            while (isActive && running) {
                delay(FLUSH_INTERVAL_MS)
                if (pendingFrames.isNotEmpty()) flushBatch()
            }
        }
        L.i(TAG, "浏览器模式桥接已启动 :$p ${width}x$height@${this.fps}")
        return p
    }

    /** 由管线注入：请求编码器立刻产 IDR。 */
    var keyFrameCallback: (() -> Unit)? = null

    /**
     * 动态降分辨率后同步新的画面尺寸。
     *
     * 编码器重启会先发新的 SPS/PPS，[updateCodecConfig] 据此重建初始化段；
     * 这里只是保证重建时用的是新尺寸而不是启动时的旧尺寸。
     * 已经连上的浏览器收到带新 SPS 的媒体段后通常能继续播，
     * 少数浏览器 MSE 实现会报错——刷新页面即可，不会影响 App 内观看者。
     */
    fun updateVideoSize(width: Int, height: Int, fps: Int) {
        if (width <= 0 || height <= 0) return
        videoWidth = width
        videoHeight = height
        if (fps in 1..240) this.fps = fps
        // 强制下一次配置帧重建 muxer：SPS 内容可能相同（只改变尺寸时不会），
        // 但尺寸变了必须用新尺寸。
        muxer = null
        pendingFrames.clear()
    }

    /**
     * 收到一帧编码数据（Annex-B）。
     *
     * @param isConfig 该帧是 SPS/PPS（编码器 BUFFER_FLAG_CODEC_CONFIG）
     */
    fun onEncodedFrame(data: ByteArray, captureNanos: Long, keyFrame: Boolean, isConfig: Boolean) {
        if (!running) return
        if (isConfig) {
            updateCodecConfig(data)
            return
        }
        val m = muxer ?: run {
            // 还没拿到 SPS/PPS：先缓存关键帧之前的都不行，直接丢弃并请求 IDR
            keyFrameCallback?.invoke()
            return
        }
        if (!keyFrame && pendingFrames.isEmpty() && framesPushed == 0L) {
            // 第一帧必须从 IDR 开始
            keyFrameCallback?.invoke()
            return
        }
        val captureMs = captureNanos / 1_000_000
        val avcc = annexBToAvcc(data) ?: run {
            // 解析不出 NAL：丢弃这一帧（畸形数据不能进 muxer）
            return
        }
        if (pendingFrames.isEmpty()) batchStartMs = captureMs
        pendingFrames.add(FragmentedMp4Muxer.Frame(avcc, captureMs, keyFrame))
        framesPushed++
        if (pendingFrames.size >= FRAMES_PER_SEGMENT) flushBatch()
    }

    private fun flushBatch() {
        val m = muxer ?: return
        if (pendingFrames.isEmpty()) return
        val batch = pendingFrames
        pendingFrames = ArrayList(8)
        try {
            val seg = m.buildMediaSegment(batch, batchStartMs)
            server.pushVideoSegment(seg)
            segmentsPushed++
        } catch (t: Throwable) {
            L.w(TAG, "生成媒体段失败: ${t.message}", t)
        }
    }

    /**
     * 从编码器配置帧里提取 SPS/PPS 并（重）建 muxer。
     *
     * 编码器可能在运行中重发配置（分辨率变化、码率调整），所以这里要能重建。
     * 重建时必须清空待发帧，否则新初始化段 + 旧帧会错位。
     */
    private fun updateCodecConfig(config: ByteArray) {
        val nals = splitAnnexB(config)
        val newSps = nals.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 7 } // SPS
        val newPps = nals.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 8 } // PPS
        if (newSps == null || newPps == null) {
            // H.265 的 NAL 头是 (type shl 1)：VPS=32 / SPS=33 / PPS=34。
            // MSE 基本不支持 H.265，早一点把原因说清楚，别让浏览器一直转圈。
            val looksHevc = nals.any {
                it.isNotEmpty() && ((it[0].toInt() and 0x7E) ushr 1) in 32..34
            }
            if (looksHevc && !unsupportedCodecWarned) {
                unsupportedCodecWarned = true
                L.w(TAG, "浏览器模式收到 H.265 配置帧：MSE 无法播放，需改用 H.264")
            }
            return
        }

        val spsChanged = sps?.contentEquals(newSps) != true
        val ppsChanged = pps?.contentEquals(newPps) != true
        sps = newSps
        pps = newPps
        if (videoWidth <= 0 || videoHeight <= 0) return

        if (spsChanged || ppsChanged || muxer == null) {
            pendingFrames.clear()
            val m = FragmentedMp4Muxer(videoWidth, videoHeight, fps, newSps, newPps)
            muxer = m
            val init = m.buildInitSegment()
            server.setInitSegment(init)
            L.i(TAG, "fMP4 初始化段重建 ${videoWidth}x$videoHeight（SPS ${newSps.size}B / PPS ${newPps.size}B）")
            keyFrameCallback?.invoke()
        }
    }

    /**
     * Annex-B（起始码分隔）→ AVCC（每个 NAL 前加 4 字节长度）。
     *
     * fMP4 的 avcC 声明 lengthSizeMinusOne=3，即样本里每个 NAL 必须是
     * `[4 字节大端长度][NAL 数据]`。编码器给的是 Annex-B，必须转。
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
     *
     * 起始码有两种：`00 00 01`（3 字节）与 `00 00 00 01`（4 字节）。
     * 编码器输出里两者可能混用，而且**4 字节版本的前导 00 会被误判成
     * 上一个 NAL 的结尾**——这正是本类单测抓到的 bug：
     * 之前 `00 00 00 01` 的上一个 NAL 会多带一个 `0x00`，
     * 导致 AVCC 里的长度与内容全部错位，浏览器黑屏。
     *
     * 现在的做法：先找到起始码位置（4 字节优先），
     * 再**向前吃掉紧邻的多余 00**，保证上一个 NAL 不带前导零。
     */
    fun splitAnnexB(data: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>(4)
        val starts = ArrayList<Pair<Int, Int>>(4)  // (起始码起点, 数据起点)
        var i = 0
        while (i + 3 <= data.size) {
            // 优先匹配 4 字节起始码 00 00 00 01
            if (i + 4 <= data.size &&
                data[i].toInt() == 0 && data[i + 1].toInt() == 0 &&
                data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1
            ) {
                starts.add(i to (i + 4))
                i += 4
                continue
            }
            // 再匹配 3 字节起始码 00 00 01
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                starts.add(i to (i + 3))
                i += 3
                continue
            }
            i++
        }
        if (starts.isEmpty()) return out
        for (idx in starts.indices) {
            val payloadStart = starts[idx].second
            // 当前 NAL 的结束位置 = 下一个起始码起点
            var end = if (idx + 1 < starts.size) starts[idx + 1].first else data.size
            // 关键：向前吃掉紧邻的多余 00（那是 4 字节起始码的残留）
            while (end > payloadStart && data[end - 1].toInt() == 0) end--
            if (end > payloadStart) out.add(data.copyOfRange(payloadStart, end))
        }
        return out
    }

    fun stats(): Stats = Stats(
        viewers = server.connectedViewers(),
        frames = framesPushed,
        segments = segmentsPushed,
        bytesSent = server.bytesSent(),
    )

    data class Stats(val viewers: Int, val frames: Long, val segments: Long, val bytesSent: Long)

    fun stop() {
        running = false
        groupJob?.cancel()
        groupJob = null
        pendingFrames.clear()
        muxer = null
        sps = null
        pps = null
        server.stop()
        scope.cancel()
        L.i(TAG, "浏览器模式桥接已停止")
    }

    private companion object {
        const val TAG = "BrowserBridge"
        /** 每段最多几帧（~100ms @60fps）。 */
        const val FRAMES_PER_SEGMENT = 6
        /** 不足一批时最多等多久（毫秒）。 */
        const val FLUSH_INTERVAL_MS = 120L
    }
}
