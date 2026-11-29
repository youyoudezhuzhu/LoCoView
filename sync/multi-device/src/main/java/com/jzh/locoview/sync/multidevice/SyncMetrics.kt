package com.jzh.locoview.sync.multidevice

import java.util.concurrent.atomic.AtomicLong

/**
 * 同步质量指标聚合（需求 14 / 16）。
 *
 * **必须区分四种数值类型**，界面上不能混：
 * - [MEASURED] 实际测量值（如 RTT、丢包率）
 * - [ESTIMATED] 软件估算值（如漂移 ppm、音画偏差）
 * - [CONFIGURED] 配置目标值（如抖动缓冲 80ms）
 * - [SIMULATED] 模拟值（仅在测试工具里出现，线上不得使用）
 */
class SyncMetrics {
    enum class Kind { MEASURED, ESTIMATED, CONFIGURED, SIMULATED }

    data class Metric(
        val name: String,
        val value: Double,
        val unit: String,
        val kind: Kind,
    )

    private val avSkewSamplesUs = LongArray(WINDOW)
    private var avSkewIndex = 0
    private var avSkewCount = 0

    private val renderLateSamplesUs = LongArray(WINDOW)
    private var lateIndex = 0
    private var lateCount = 0

    @Volatile var clockRttNanos: Long = 0
    @Volatile var clockOffsetNanos: Long = 0
    @Volatile var driftPpm: Double = 0.0
    @Volatile var clockTrusted: Boolean = false
    @Volatile var audioBufferMs: Double = 0.0
    @Volatile var framesRendered: Long = 0
    @Volatile var framesDropped: Long = 0
    @Volatile var resyncCount: Long = 0
    @Volatile var packetLossRate: Double = 0.0
    @Volatile var measuredBitrateBps: Long = 0
    @Volatile var e2eLatencyMs: Double = 0.0   // 估算
    @Volatile var profile: SyncProfile? = null

    fun onAvSkew(micros: Long) {
        synchronized(avSkewSamplesUs) {
            avSkewSamplesUs[avSkewIndex] = micros
            avSkewIndex = (avSkewIndex + 1) % WINDOW
            if (avSkewCount < WINDOW) avSkewCount++
        }
    }

    fun onRenderLate(micros: Long) {
        synchronized(renderLateSamplesUs) {
            renderLateSamplesUs[lateIndex] = micros
            lateIndex = (lateIndex + 1) % WINDOW
            if (lateCount < WINDOW) lateCount++
        }
    }

    private fun percentile(values: LongArray, count: Int, p: Double): Double {
        if (count == 0) return 0.0
        val copy = values.copyOf(count).also { it.sort() }
        val idx = ((count - 1) * p).toInt().coerceIn(0, count - 1)
        return copy[idx] / 1000.0 // µs → ms
    }

    /** 音画偏差 P50/P95（毫秒，绝对值）。 */
    fun avSkewP50Ms(): Double = synchronized(avSkewSamplesUs) {
        percentile(LongArray(avSkewCount) { kotlin.math.abs(avSkewSamplesUs[it]) }, avSkewCount, 0.50)
    }

    fun avSkewP95Ms(): Double = synchronized(avSkewSamplesUs) {
        percentile(LongArray(avSkewCount) { kotlin.math.abs(avSkewSamplesUs[it]) }, avSkewCount, 0.95)
    }

    fun renderLateP95Ms(): Double = synchronized(renderLateSamplesUs) {
        percentile(LongArray(lateCount) { kotlin.math.abs(renderLateSamplesUs[it]) }, lateCount, 0.95)
    }

    /** 完整指标快照（诊断面板用）。 */
    fun snapshot(): List<Metric> {
        val p = profile
        return buildList {
            add(Metric("时钟 RTT", clockRttNanos / 1e6, "ms", Kind.MEASURED))
            add(Metric("时钟偏移", clockOffsetNanos / 1e6, "ms", Kind.MEASURED))
            add(Metric("时钟可信", if (clockTrusted) 1.0 else 0.0, "", Kind.MEASURED))
            add(Metric("时钟漂移", driftPpm, "ppm", Kind.ESTIMATED))
            add(Metric("音画偏差 P50", avSkewP50Ms(), "ms", Kind.ESTIMATED))
            add(Metric("音画偏差 P95", avSkewP95Ms(), "ms", Kind.ESTIMATED))
            add(Metric("渲染迟到 P95", renderLateP95Ms(), "ms", Kind.MEASURED))
            add(Metric("音频缓冲", audioBufferMs, "ms", Kind.MEASURED))
            add(Metric("已渲染帧", framesRendered.toDouble(), "", Kind.MEASURED))
            add(Metric("丢帧", framesDropped.toDouble(), "", Kind.MEASURED))
            add(Metric("重锚次数", resyncCount.toDouble(), "", Kind.MEASURED))
            add(Metric("丢包率", packetLossRate * 100, "%", Kind.MEASURED))
            add(Metric("实测发送码率", measuredBitrateBps / 1e6, "Mbps", Kind.MEASURED))
            add(Metric("端到端延迟", e2eLatencyMs, "ms", Kind.ESTIMATED))
            if (p != null) {
                add(Metric("抖动缓冲(目标)", p.jitterBufferMs.toDouble(), "ms", Kind.CONFIGURED))
                add(Metric("视频丢弃阈值(目标)", p.videoLateDropMs.toDouble(), "ms", Kind.CONFIGURED))
                add(Metric("重锚阈值(目标)", p.videoResyncMs.toDouble(), "ms", Kind.CONFIGURED))
            }
        }
    }

    private companion object { const val WINDOW = 120 }
}
