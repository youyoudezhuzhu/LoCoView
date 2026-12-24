package com.jzh.locoview.sync.video

import kotlin.math.roundToLong

/**
 * 统一视频播放时间轴与硬件 VSync 相位吸附帧步调器（参考 ExoPlayer VideoFrameReleaseHelper + Moonlight）。
 *
 * 核心设计：
 * 1. **单一时间轴**：直接基于发送端原始单调媒体时间戳 `sourcePtsUs` 建立连续本地渲染时间轴
 *    `expected = baseRenderNs + (sourcePtsUs - basePtsUs) * 1000`，不受 `RoomClock` 2 秒刷新跳变干扰；
 * 2. **前置抗抖动缓冲（零阻塞解码）**：由 [preDecodeWaitNs] 把抖动缓冲留在压缩帧队列（内存小、无硬解缓冲上限），
 *    仅在临近上屏前 [decodeLeadNs]（默认 55ms）才喂入硬解，彻底消除 `VideoDecoder.drain()` 内 sleep 持锁饿死解码器；
 * 3. **真实 VSync 相位吸附（TV 补帧/MEMC 友好）**：根据 `Choreographer` 采样的真实面板 VSync 相位
 *    `sampledVsyncNs` 与 `Display.refreshRate` 计算最近 VSync 时刻 `V`，并提前 `vsyncOffsetNs`
 *    （约半个 VSync，夹紧 2–8ms）提交给 SurfaceFlinger，确保每帧 100% 确定性地落在目标 VSync `V`，
 *    消除跨 VSync 边界引发的 1-2-1-3 节奏抖动与电视 MEMC 补帧抽搐；
 * 4. **极温和时钟漂移伺服**：仅当缓冲持续偏离舒适窗口时，每帧微调 ±0.15ms（<1% 速率变化），
 *    且 VSync 吸附只作用于输出时刻、不污染连续基准时间轴。
 */
class FramePacer(
    targetLeadNs: Long = 110_000_000L,
    minComfortableLeadNs: Long = 65_000_000L,
    maxComfortableLeadNs: Long = 160_000_000L,
    hardBehindNs: Long = -80_000_000L,
    hardAheadNs: Long = 350_000_000L,
    lateDropThresholdNs: Long = -50_000_000L,
    private val servoStepNs: Long = 150_000L,
    vsyncPeriodNs: Long = DEFAULT_VSYNC_NS,
    decodeLeadNs: Long = minOf(55_000_000L, (targetLeadNs * 6L) / 10L),
) {
    private var targetLeadNs: Long = targetLeadNs
    private var minComfortableLeadNs: Long = minComfortableLeadNs
    private var maxComfortableLeadNs: Long = maxComfortableLeadNs
    private var hardBehindNs: Long = hardBehindNs
    private var hardAheadNs: Long = hardAheadNs
    private var lateDropThresholdNs: Long = lateDropThresholdNs
    private var preDecodeLeadNs: Long = decodeLeadNs.coerceIn(24_000_000L, 80_000_000L)
    private var backlogBypassFrames: Int = computeBacklogBypass(targetLeadNs)

    /**
     * 可选：将共享者单调时钟纳秒映射为本机呈现纳秒的房间时钟（PTP 类时间轴）。
     * 返回 null 表示时钟尚未收敛或 RTT 过高，此时平滑退回本地相对锚点模式。
     */
    @Volatile
    var roomClockProvider: ((remoteNanos: Long) -> Long?)? = null
    data class Decision(
        /** 目标上屏时刻（System.nanoTime 基准，已完成 VSync 相位提前量修正）；[drop] 为 true 时无效。 */
        val renderNs: Long,
        /** 是否因严重滞后而丢弃该帧（不渲染）。 */
        val drop: Boolean = false,
        /** 本次是否触发了时间轴重锚。 */
        val reanchored: Boolean = false,
        /** 本帧吸附到的目标硬件 VSync 时刻（若无采样相位则返回未吸附时刻）。 */
        val snappedVsyncNs: Long = renderNs,
    )

    @Volatile
    private var vsyncNs: Long = vsyncPeriodNs.coerceIn(4_000_000L, 42_000_000L)

    @Volatile
    private var sampledVsyncNs: Long = 0L

    @Volatile
    private var displayRefreshHz: Float = (1_000_000_000.0 / vsyncNs).toFloat()

    private var anchored = false
    private var anchoredToRoomClock = false
    private var basePtsUs = 0L
    private var baseRenderNs = 0L
    private var lastPtsUs = 0L
    private var lastRenderNs = 0L
    private var lastSnappedVsyncNs = 0L
    private var framesSinceAnchor = 0L
    private var estimatedSourcePeriodNs = DEFAULT_VSYNC_NS

    @Volatile var reanchorCount: Long = 0L
        private set

    @Volatile var vsyncSnapCount: Long = 0L
        private set

    /** 仅更新屏幕刷新率（无 Choreographer 采样相位时使用）。 */
    fun updateDisplayRefreshRate(hz: Float) {
        if (hz.isFinite() && hz in 24f..240f) {
            displayRefreshHz = hz
            vsyncNs = (1_000_000_000.0 / hz).roundToLong()
        }
    }

    /**
     * 更新来自 `Choreographer.FrameCallback` 的真实面板 VSync 采样相位与刷新率。
     * 所有时间戳均为 `System.nanoTime()`（CLOCK_MONOTONIC）基准。
     */
    fun updateVsyncSample(vsyncTimeNs: Long, refreshRateHz: Float) {
        if (refreshRateHz.isFinite() && refreshRateHz in 24f..240f) {
            displayRefreshHz = refreshRateHz
            vsyncNs = (1_000_000_000.0 / refreshRateHz).roundToLong()
        }
        if (vsyncTimeNs > 0L) {
            sampledVsyncNs = vsyncTimeNs
        }
    }

    fun currentRefreshRateHz(): Float = displayRefreshHz
    fun currentVsyncPeriodNs(): Long = vsyncNs
    fun hasVsyncPhase(): Boolean = sampledVsyncNs > 0L
    @Synchronized fun currentBacklogBypassFrames(): Int = backlogBypassFrames

    /**
     * 热更新缓冲与容差参数（保留已采样的刷新率与 VSync 相位），
     * 并重置锚点使新蓄水池水位立即在所有接收端同步生效。
     */
    @Synchronized
    fun reconfigure(
        bufferMs: Long,
        lateDropMs: Long = 50L,
        resyncMs: Long = 400L,
    ) {
        val target = bufferMs.coerceIn(45L, 250L) * 1_000_000L
        targetLeadNs = target
        minComfortableLeadNs = (target * 6L) / 10L
        maxComfortableLeadNs = (target * 15L) / 10L
        lateDropThresholdNs = -lateDropMs.coerceIn(20L, 200L) * 1_000_000L
        hardBehindNs = -resyncMs.coerceIn(80L, 1_000L) * 1_000_000L
        hardAheadNs = maxOf(350_000_000L, target * 3L)
        preDecodeLeadNs = minOf(55_000_000L, (target * 6L) / 10L).coerceIn(24_000_000L, 80_000_000L)
        backlogBypassFrames = computeBacklogBypass(target)
        reset()
    }

    /** 重置时间轴（保留已知的屏幕刷新率与 VSync 相位）。 */
    fun reset() {
        anchored = false
        anchoredToRoomClock = false
        basePtsUs = 0L
        baseRenderNs = 0L
        lastPtsUs = 0L
        lastRenderNs = 0L
        lastSnappedVsyncNs = 0L
        framesSinceAnchor = 0L
        estimatedSourcePeriodNs = DEFAULT_VSYNC_NS
    }

    /**
     * 解码前节流等待时长（纳秒，0 表示立即送入解码器）。
     *
     * 将主要的抗抖动缓冲留在廉价的压缩帧队列中，仅提前 [preDecodeLeadNs]（默认 55ms）喂入硬解，
     * 避免解码器输出端在锁内 `parkNanos` 造成输入停供与锯齿状卡顿。
     */
    @Synchronized
    fun preDecodeWaitNs(nowNs: Long, sourcePtsUs: Long, queuedFrames: Int): Long {
        if (!anchored || framesSinceAnchor < STARTUP_BYPASS_FRAMES || queuedFrames > backlogBypassFrames) {
            return 0L
        }
        if (sourcePtsUs <= basePtsUs || sourcePtsUs <= lastPtsUs || (sourcePtsUs - lastPtsUs) > 500_000L) {
            return 0L
        }
        val expectedRenderNs = baseRenderNs + (sourcePtsUs - basePtsUs) * 1_000L
        val lead = expectedRenderNs - nowNs
        if (lead < hardBehindNs || lead > hardAheadNs) return 0L
        val wait = lead - preDecodeLeadNs
        if (wait <= 1_000_000L) return 0L
        val maxWait = minOf(80_000_000L, estimatedSourcePeriodNs * 3L)
        return wait.coerceAtMost(maxWait)
    }

    /**
     * 为当前解码输出帧计算唯一的上屏决策。
     *
     * @param nowNs 当前 `System.nanoTime()`
     * @param sourcePtsUs 源端单调媒体时间戳（微秒）
     */
    @Synchronized
    fun schedule(nowNs: Long, sourcePtsUs: Long): Decision {
        // 若此前仅用本地相对锚点起播，一旦房间 PTP 时钟收敛可信，自动切换锁定到全房统一绝对时间轴。
        val roomMapped = roomClockProvider?.invoke(sourcePtsUs * 1_000L)
        if (!anchored || (!anchoredToRoomClock && roomMapped != null) ||
            sourcePtsUs <= lastPtsUs || (sourcePtsUs - lastPtsUs) > 500_000L
        ) {
            val res = reanchor(nowNs, sourcePtsUs, roomMapped, countAsReanchor = anchored)
            return Decision(
                renderNs = res.first,
                drop = false,
                reanchored = true,
                snappedVsyncNs = res.second,
            )
        }

        // 温和跟踪源帧周期（EMA），用于前置等待上限夹紧与诊断。
        val srcDeltaNs = (sourcePtsUs - lastPtsUs) * 1_000L
        if (srcDeltaNs in 6_000_000L..55_000_000L) {
            estimatedSourcePeriodNs = (estimatedSourcePeriodNs * 7L + srcDeltaNs) / 8L
        }

        val expected = baseRenderNs + (sourcePtsUs - basePtsUs) * 1_000L
        val lead = expected - nowNs

        if (lead < hardBehindNs || lead > hardAheadNs) {
            val res = reanchor(nowNs, sourcePtsUs, roomMapped, countAsReanchor = true)
            return Decision(
                renderNs = res.first,
                drop = false,
                reanchored = true,
                snappedVsyncNs = res.second,
            )
        }

        // 真正已经晚于屏幕显示窗口太多：丢弃该帧追赶进度（但不破坏时间轴）。
        if (lead < lateDropThresholdNs) {
            lastPtsUs = sourcePtsUs
            return Decision(renderNs = expected, drop = true, reanchored = false, snappedVsyncNs = expected)
        }

        // 极温和伺服：
        // - 本地相对模式：仅在缓冲偏离舒适窗口时微调；
        // - PTP 绝对时间轴模式：持续向全房统一目标时刻 `roomMapped + targetLeadNs` 微调（消除长期晶振漂移与初始测偏）。
        if (anchoredToRoomClock && roomMapped != null) {
            val ptpTarget = roomMapped + targetLeadNs
            val ptpError = ptpTarget - expected
            if (ptpError > 2_000_000L) {
                baseRenderNs += servoStepNs
            } else if (ptpError < -2_000_000L) {
                baseRenderNs -= servoStepNs
            }
        } else if (!anchoredToRoomClock) {
            if (lead < minComfortableLeadNs) {
                baseRenderNs += servoStepNs
            } else if (lead > maxComfortableLeadNs) {
                baseRenderNs -= servoStepNs
            }
        }

        val adjusted = baseRenderNs + (sourcePtsUs - basePtsUs) * 1_000L
        val minAllowed = nowNs + 1_000_000L
        val candidateNs = maxOf(adjusted, minAllowed)

        val (outNs, targetVsyncNs) = alignOutputToVsync(candidateNs, nowNs)
        lastPtsUs = sourcePtsUs
        lastRenderNs = outNs
        lastSnappedVsyncNs = targetVsyncNs
        framesSinceAnchor++
        return Decision(
            renderNs = outNs,
            drop = false,
            reanchored = false,
            snappedVsyncNs = targetVsyncNs,
        )
    }

    /**
     * 将目标上屏时刻对齐到硬件 VSync 周期，避免两帧落入同一 VSync 或在边界抖动。
     *
     * SurfaceFlinger 选择首个 `vsync >= renderTimestampNs`；
     * 因此对选定目标 VSync `V` 减去约半个 VSync（夹紧 2–8ms）作为提交值，
     * 可在 ±4ms 时钟抖动下仍 100% 稳定命中 `V`。
     */
    private fun alignOutputToVsync(candidateNs: Long, nowNs: Long): Pair<Long, Long> {
        val period = vsyncNs
        val phase = sampledVsyncNs
        if (phase > 0L && period > 0L) {
            var targetV = closestVsync(candidateNs, phase, period)
            // 绝不允许两帧挤入同一个硬件 VSync（防止后帧覆写前帧引发掉帧与 MEMC 抽搐）。
            if (lastSnappedVsyncNs > 0L && targetV <= lastSnappedVsyncNs) {
                targetV = lastSnappedVsyncNs + period
            }
            // 确保 targetV 仍在未来，不会因过早而立即跳过。
            while (targetV <= nowNs + 1_000_000L) {
                targetV += period
            }
            val offsetNs = vsyncLeadOffsetNs(period)
            val releaseNs = maxOf(nowNs + 1_000_000L, targetV - offsetNs)
            vsyncSnapCount++
            return releaseNs to targetV
        }
        // 无真实 VSync 相位采样时退回到最小 0.75×周期间距防撞。
        val minSpacing = (period * 3L) / 4L
        val out = maxOf(candidateNs, if (lastRenderNs > 0L) lastRenderNs + minSpacing else 0L)
        return out to out
    }

    private fun reanchor(
        nowNs: Long,
        ptsUs: Long,
        roomMappedLocalNs: Long?,
        countAsReanchor: Boolean,
    ): Pair<Long, Long> {
        val minSpacing = (vsyncNs * 3L) / 4L
        val ptpTarget = roomMappedLocalNs?.let { it + targetLeadNs }
        val usePtp = ptpTarget != null &&
            (ptpTarget - nowNs) in hardBehindNs..hardAheadNs
        val rawStart = if (usePtp && ptpTarget != null) {
            maxOf(ptpTarget, if (anchored) lastRenderNs + minSpacing else 0L)
        } else {
            maxOf(nowNs + targetLeadNs, if (anchored) lastRenderNs + minSpacing else 0L)
        }
        if (countAsReanchor) reanchorCount++
        anchored = true
        anchoredToRoomClock = usePtp
        framesSinceAnchor = 0L
        basePtsUs = ptsUs
        // 连续基准时间轴保持未吸附的 rawStart，使后续 PTS 增量不受一次吸附舍入影响。
        baseRenderNs = rawStart
        lastPtsUs = ptsUs
        val (outNs, targetV) = alignOutputToVsync(rawStart, nowNs)
        lastRenderNs = outNs
        lastSnappedVsyncNs = targetV
        return outNs to targetV
    }

    /** 当前调度时间轴相对 nowNs 的超前缓冲（毫秒，诊断用）。 */
    @Synchronized
    fun lastLeadMs(nowNs: Long): Double = if (anchored) (lastRenderNs - nowNs) / 1e6 else 0.0

    /** 当前估算的源帧率（Hz，诊断用）。 */
    @Synchronized
    fun estimatedSourceFps(): Float =
        if (estimatedSourcePeriodNs > 0L) (1_000_000_000.0 / estimatedSourcePeriodNs).toFloat() else 0f

    companion object {
        const val DEFAULT_VSYNC_NS = 16_666_667L
        private const val STARTUP_BYPASS_FRAMES = 4L

        /** 按目标蓄水池深度动态计算 bypass 阈值，避免 60fps 稳定模式（160ms≈10帧）在 8 帧处锯齿抖动。 */
        fun computeBacklogBypass(targetLeadNs: Long): Int {
            val ms = targetLeadNs / 1_000_000L
            return maxOf(8, (ms / 16L).toInt() + 4)
        }

        /**
         * 求距离 [targetNs] 最近的硬件 VSync 时刻。
         * 使用整数向零截断修正负数差值，确保相位差为负时同样准确。
         */
        fun closestVsync(targetNs: Long, sampledVsyncNs: Long, vsyncPeriodNs: Long): Long {
            val delta = targetNs - sampledVsyncNs
            val count = if (delta >= 0L) delta / vsyncPeriodNs else (delta - vsyncPeriodNs + 1L) / vsyncPeriodNs
            val before = sampledVsyncNs + count * vsyncPeriodNs
            val after = before + vsyncPeriodNs
            return if (after - targetNs < targetNs - before) after else before
        }

        /** 提交提前量：半个 VSync 周期，夹紧在 2ms..8ms，兼顾抗抖动与精确命中目标 VSync。 */
        fun vsyncLeadOffsetNs(vsyncPeriodNs: Long): Long =
            (vsyncPeriodNs / 2L).coerceIn(2_000_000L, 8_000_000L)

        /** 按同步模式创建合适抗抖动缓冲深度的 FramePacer。 */
        fun forTargetBufferMs(
            bufferMs: Long,
            lateDropMs: Long = 50L,
            resyncMs: Long = 400L,
            vsyncPeriodNs: Long = DEFAULT_VSYNC_NS,
        ): FramePacer {
            val targetNs = bufferMs.coerceIn(45L, 250L) * 1_000_000L
            val minComfort = (targetNs * 6L) / 10L
            val maxComfort = (targetNs * 15L) / 10L
            return FramePacer(
                targetLeadNs = targetNs,
                minComfortableLeadNs = minComfort,
                maxComfortableLeadNs = maxComfort,
                hardBehindNs = -resyncMs.coerceIn(80L, 1_000L) * 1_000_000L,
                hardAheadNs = maxOf(350_000_000L, targetNs * 3L),
                lateDropThresholdNs = -lateDropMs.coerceIn(20L, 200L) * 1_000_000L,
                vsyncPeriodNs = vsyncPeriodNs,
                decodeLeadNs = minOf(55_000_000L, (targetNs * 6L) / 10L),
            )
        }
    }
}
