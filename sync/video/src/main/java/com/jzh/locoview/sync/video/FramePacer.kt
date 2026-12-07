package com.jzh.locoview.sync.video

import kotlin.math.abs

/**
 * 基于时间轴锁相的视频帧步调器（Frame Pacer）。
 *
 * 设计原理（参考 ExoPlayer / Moonlight 低延迟模式）：
 * - 维护一条与源端 PTS 严格锁相的本地渲染时间轴：`renderNs = baseRenderNs + (ptsUs - basePtsUs) * 1000`；
 * - 初始预留 [targetLeadNs]（默认 35ms，约 2 帧）作为 Wi-Fi 到达抖动吸收窗：
 *   即使某帧在 Wi-Fi 上晚到 20ms、下一帧紧接着 1ms 后到达，两帧的渲染时间戳依然严格保持源端帧间隔
 *   （例如 16.67ms），绝不会像“到达时刻+固定偏移”那样发生回跳或撞进同一个 60Hz VSync；
 * - 仅当超前量持续偏离安全窗 `[minComfortableLeadNs, maxComfortableLeadNs]` 时，
 *   每帧以 [servoStepNs]（0.5ms）缓慢修正 `baseRenderNs`，既消除晶振漂移又保证肉眼完全无感；
 * - 只有极端断层（落后 > 40ms、超前 > 180ms 或 PTS 跨度 > 500ms）才重新锁相，
 *   且输出时刻严格单调递增，防止两帧在同一 VSync 周期发生碰撞。
 */
class FramePacer(
    private val targetLeadNs: Long = 35_000_000L,
    private val minComfortableLeadNs: Long = 18_000_000L,
    private val maxComfortableLeadNs: Long = 52_000_000L,
    private val hardBehindNs: Long = -40_000_000L,
    private val hardAheadNs: Long = 180_000_000L,
    private val servoStepNs: Long = 500_000L,
    private val minFrameSpacingNs: Long = 8_000_000L,
) {
    private var anchored = false
    private var basePtsUs = 0L
    private var baseRenderNs = 0L
    private var lastPtsUs = 0L
    private var lastRenderNs = 0L

    fun reset() {
        anchored = false
        basePtsUs = 0L
        baseRenderNs = 0L
        lastPtsUs = 0L
        lastRenderNs = 0L
    }

    /**
     * 计算当前帧应该交给 `MediaCodec.releaseOutputBuffer(index, renderNs)` 的上屏时刻（`System.nanoTime()` 基准）。
     */
    fun schedule(nowNs: Long, ptsUs: Long): Long {
        if (!anchored || ptsUs <= lastPtsUs || (ptsUs - lastPtsUs) > 500_000L) {
            return reanchor(nowNs, ptsUs)
        }
        val expected = baseRenderNs + (ptsUs - basePtsUs) * 1_000L
        val lead = expected - nowNs
        if (lead < hardBehindNs || lead > hardAheadNs) {
            return reanchor(nowNs, ptsUs)
        }
        // 温和锁相伺服：仅当超出舒适窗口时每帧微调 ±0.5ms，绝不阶跃跳变。
        if (lead < minComfortableLeadNs) {
            baseRenderNs += servoStepNs
        } else if (lead > maxComfortableLeadNs) {
            baseRenderNs -= servoStepNs
        }
        val adjusted = baseRenderNs + (ptsUs - basePtsUs) * 1_000L
        // 保证严格单调且不低于当前时刻 + 1ms，防止极短 PTS 异常引发 VSync 碰撞。
        val minAllowed = maxOf(nowNs + 1_000_000L, lastRenderNs + minFrameSpacingNs)
        val out = maxOf(adjusted, minAllowed)
        lastPtsUs = ptsUs
        lastRenderNs = out
        return out
    }

    private fun reanchor(nowNs: Long, ptsUs: Long): Long {
        val start = maxOf(nowNs + targetLeadNs, if (anchored) lastRenderNs + minFrameSpacingNs else 0L)
        anchored = true
        basePtsUs = ptsUs
        baseRenderNs = start
        lastPtsUs = ptsUs
        lastRenderNs = start
        return start
    }

    /** 检查上次调度的帧与基准的当前超前量（诊断用）。 */
    fun lastLeadMs(nowNs: Long): Double = if (anchored) (lastRenderNs - nowNs) / 1e6 else 0.0
}
