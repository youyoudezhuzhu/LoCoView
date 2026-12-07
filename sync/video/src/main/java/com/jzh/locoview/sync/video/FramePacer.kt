package com.jzh.locoview.sync.video

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 统一视频播放时间轴与 VSync 对齐帧步调器（参考 ExoPlayer VideoFrameReleaseHelper + Moonlight）。
 *
 * 核心设计：
 * 1. **单一时间轴**：直接基于发送端原始单调媒体时间戳 `sourcePtsUs` 建立本地渲染时间轴
 *    `renderNs = baseRenderNs + (sourcePtsUs - basePtsUs) * 1000`，不再受 `RoomClock` 2 秒刷新跳变干扰，
 *    也不再与第二套调度器打架；
 * 2. **足够深的抗抖动缓冲**：默认 110ms（约 6–7 帧 @ 60fps），配合独立解码线程的“临近上屏前 30ms 才提交
 *    SurfaceFlinger”机制，既能吸收局域网 Wi-Fi 大抖动，又绝不撑爆 TV 端 4–8 帧的 SurfaceView BufferQueue；
 * 3. **VSync 节拍约束**：根据设备真实刷新率（`vsyncPeriodNs`，默认 60Hz = 16.667ms）将最小帧间距约束在
 *    `0.75 × vsyncPeriodNs`（60Hz 下 12.5ms），避免两帧落入同一 VSync 周期产生静默覆写丢帧；
 * 4. **极温和时钟漂移伺服**：仅当缓冲深度持续偏离舒适窗口时，每帧微调 ±0.15ms（<1% 速率变化，肉眼无感），
 *    普通网络抖动绝不触发重锚。
 */
class FramePacer(
    private val targetLeadNs: Long = 110_000_000L,
    private val minComfortableLeadNs: Long = 65_000_000L,
    private val maxComfortableLeadNs: Long = 160_000_000L,
    private val hardBehindNs: Long = -80_000_000L,
    private val hardAheadNs: Long = 350_000_000L,
    private val lateDropThresholdNs: Long = -50_000_000L,
    private val servoStepNs: Long = 150_000L,
    vsyncPeriodNs: Long = DEFAULT_VSYNC_NS,
) {
    data class Decision(
        /** 目标上屏时刻（System.nanoTime 基准）；[drop] 为 true 时无效。 */
        val renderNs: Long,
        /** 是否因严重滞后而丢弃该帧（不渲染）。 */
        val drop: Boolean = false,
        /** 本次是否触发了时间轴重锚。 */
        val reanchored: Boolean = false,
    )

    @Volatile
    private var vsyncNs: Long = vsyncPeriodNs.coerceIn(4_000_000L, 42_000_000L)

    private var anchored = false
    private var basePtsUs = 0L
    private var baseRenderNs = 0L
    private var lastPtsUs = 0L
    private var lastRenderNs = 0L
    @Volatile var reanchorCount: Long = 0L
        private set

    fun updateDisplayRefreshRate(hz: Float) {
        if (hz.isFinite() && hz in 24f..240f) {
            vsyncNs = (1_000_000_000.0 / hz).roundToLong()
        }
    }

    fun reset() {
        anchored = false
        basePtsUs = 0L
        baseRenderNs = 0L
        lastPtsUs = 0L
        lastRenderNs = 0L
    }

    /**
     * 为当前解码输出帧计算唯一的上屏决策。
     *
     * @param nowNs 当前 `System.nanoTime()`
     * @param sourcePtsUs 源端单调媒体时间戳（微秒）
     */
    fun schedule(nowNs: Long, sourcePtsUs: Long): Decision {
        if (!anchored || sourcePtsUs <= lastPtsUs || (sourcePtsUs - lastPtsUs) > 500_000L) {
            val r = reanchor(nowNs, sourcePtsUs, countAsReanchor = anchored)
            return Decision(renderNs = r, drop = false, reanchored = true)
        }

        val expected = baseRenderNs + (sourcePtsUs - basePtsUs) * 1_000L
        val lead = expected - nowNs

        if (lead < hardBehindNs || lead > hardAheadNs) {
            val r = reanchor(nowNs, sourcePtsUs, countAsReanchor = true)
            return Decision(renderNs = r, drop = false, reanchored = true)
        }

        // 真正已经晚于屏幕显示窗口太多：丢弃该帧追赶进度（但不破坏时间轴）。
        if (lead < lateDropThresholdNs) {
            lastPtsUs = sourcePtsUs
            return Decision(renderNs = expected, drop = true, reanchored = false)
        }

        // 极温和伺服：仅在缓冲持续偏低或偏高时每帧微调 0.15ms。
        if (lead < minComfortableLeadNs) {
            baseRenderNs += servoStepNs
        } else if (lead > maxComfortableLeadNs) {
            baseRenderNs -= servoStepNs
        }

        val adjusted = baseRenderNs + (sourcePtsUs - basePtsUs) * 1_000L
        val minSpacing = (vsyncNs * 3L) / 4L // 60Hz -> 12.5ms，防止两帧挤进同一 VSync
        val minAllowed = maxOf(nowNs + 1_000_000L, lastRenderNs + minSpacing)
        val out = maxOf(adjusted, minAllowed)

        lastPtsUs = sourcePtsUs
        lastRenderNs = out
        return Decision(renderNs = out, drop = false, reanchored = false)
    }

    private fun reanchor(nowNs: Long, ptsUs: Long, countAsReanchor: Boolean): Long {
        val minSpacing = (vsyncNs * 3L) / 4L
        val start = maxOf(nowNs + targetLeadNs, if (anchored) lastRenderNs + minSpacing else 0L)
        if (countAsReanchor) reanchorCount++
        anchored = true
        basePtsUs = ptsUs
        baseRenderNs = start
        lastPtsUs = ptsUs
        lastRenderNs = start
        return start
    }

    /** 当前调度时间轴相对 nowNs 的超前缓冲（毫秒，诊断用）。 */
    fun lastLeadMs(nowNs: Long): Double = if (anchored) (lastRenderNs - nowNs) / 1e6 else 0.0

    companion object {
        const val DEFAULT_VSYNC_NS = 16_666_667L

        /** 按同步模式创建合适抗抖动缓冲深度的 FramePacer。 */
        fun forTargetBufferMs(bufferMs: Long, vsyncPeriodNs: Long = DEFAULT_VSYNC_NS): FramePacer {
            val targetNs = bufferMs.coerceIn(45L, 250L) * 1_000_000L
            val minComfort = (targetNs * 6L) / 10L
            val maxComfort = (targetNs * 15L) / 10L
            return FramePacer(
                targetLeadNs = targetNs,
                minComfortableLeadNs = minComfort,
                maxComfortableLeadNs = maxComfort,
                vsyncPeriodNs = vsyncPeriodNs,
            )
        }
    }
}
