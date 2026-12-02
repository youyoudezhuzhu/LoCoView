package com.jzh.locoview.sync.clock

import com.jzh.locoview.core.common.MonotonicClock
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 类 NTP 的四时间戳时钟同步。
 *
 * 背景（来自 MiPlay/AirPlay 2 的实测结论）：
 * - 多设备同步的前提是**统一时间基准**；墙钟不可用（会被 NTP 步进）；
 * - 官方 MiPlay 用 40 字节 UDP timer 包做四时间戳往返，源端时钟跨 sink 误差 <1ms；
 * - 浏览器/JVM 拿不到 PTP，但 LAN 上四时间戳可以做到 1–5ms。
 *
 * 协议（一次往返）：
 * ```
 *  A (viewer)                      B (host)
 *  t1 = clock.nanos()
 *      ---- ping(t1) ------------------>
 *                              t2 = clock.nanos()  // 收到
 *                              t3 = clock.nanos()  // 发出
 *      <--- pong(t1,t2,t3) -------------
 *  t4 = clock.nanos()
 * ```
 *
 * 推导（假设上下行对称）：
 * ```
 * RTT    = (t4 - t1) - (t3 - t2)
 * offset = ((t2 - t1) + (t3 - t4)) / 2      // B 的时钟 - A 的时钟
 * ```
 *
 * 关键工程细节（都是踩坑得来的）：
 * 1. **丢最小 RTT 的样本之外的都保留**，但取 offset 时用 **min-RTT 滤波**
 *    （NTP 标准做法）：排队延迟只让 RTT 变大，不会让 RTT 变小，
 *    所以最小 RTT 的那次最接近真实偏移；
 * 2. **窗口内还要做线性回归估漂移（ppm）**，否则 20–100ppm 的晶振差
 *    在 10 分钟后就是 12–60ms 的偏移；
 * 3. **clock offset 必须能"过期"**：网络切换（Wi-Fi↔热点）后旧样本作废。
 */
class ClockSync(
    private val clock: MonotonicClock,
    /** 保留的样本数，8 个足够做 min-RTT 且不过度迟钝。 */
    private val windowSize: Int = 8,
    /** 样本有效期：超过这个时间的样本不参与计算。 */
    private val sampleMaxAgeMs: Long = 60_000,
) {
    data class Sample(
        val t1: Long,
        val t2: Long,
        val t3: Long,
        val t4: Long,
        val atMs: Long,
    ) {
        /** 往返延迟（纳秒）；扣除对端处理时间。 */
        val rttNanos: Long get() = (t4 - t1) - (t3 - t2)

        /** 时钟偏移（纳秒）：对端时钟 - 本地时钟。 */
        val offsetNanos: Long get() = ((t2 - t1) + (t3 - t4)) / 2
    }

    /** 当前估计结果。`valid=false` 时调用方必须退化为"只用本地时钟"。 */
    data class Estimate(
        val valid: Boolean,
        val offsetNanos: Long,
        val rttNanos: Long,
        val uncertaintyNanos: Long,
        val driftPpm: Double,
        val sampleCount: Int,
        /** 本次估计相对于上次的变化量，用于诊断"时钟被调整"的告警。 */
        val jumped: Boolean,
        /** min-RTT 样本采集时的本地单调毫秒，用于漂移线性外推基准。 */
        val anchorAtMs: Long = 0L,
    ) {
        companion object {
            val INVALID = Estimate(false, 0, 0, Long.MAX_VALUE, 0.0, 0, false, 0L)
        }
    }

    private val samples = ArrayDeque<Sample>()

    /**
     * 发起一次测量的第一拍：返回 t1。
     * 调用方把 t1 放进 ping 报文，对端回带 t2/t3。
     */
    fun beginPing(): Long = clock.nanos()

    /** 收到 pong 后完成一次测量。 */
    @Synchronized
    fun onPong(t1: Long, t2: Long, t3: Long): Sample {
        val t4 = clock.nanos()
        val sample = Sample(t1 = t1, t2 = t2, t3 = t3, t4 = t4, atMs = clock.millis())
        // 丢弃异常的负 RTT 样本（例如对端时间戳错乱或乱序回包）
        if (sample.rttNanos >= 0L) {
            samples.addLast(sample)
            while (samples.size > windowSize) samples.removeFirst()
        }
        return sample
    }

    /** 计算当前最优估计。无有效样本时返回 [Estimate.INVALID]。 */
    @Synchronized
    fun estimate(): Estimate {
        val now = clock.millis()
        val valid = samples.filter { it.rttNanos >= 0L && now - it.atMs <= sampleMaxAgeMs }
        if (valid.isEmpty()) return Estimate.INVALID

        // min-RTT 滤波：排队只会让 RTT 变大
        val best = valid.minByOrNull { it.rttNanos } ?: return Estimate.INVALID
        val drift = estimateDriftPpm(valid)
        val rtt = best.rttNanos
        return Estimate(
            valid = true,
            offsetNanos = best.offsetNanos,
            rttNanos = rtt,
            // 不确定度 ≈ RTT/2（上下行不对称时最多差一个单程）
            uncertaintyNanos = max(1_000_000L, rtt / 2),
            driftPpm = drift,
            sampleCount = valid.size,
            jumped = false,
            anchorAtMs = best.atMs,
        )
    }

    /**
     * 用窗口内的样本做 offset-时间 线性回归，斜率即相对漂移（ppm）。
     *
     * 为什么要它：min-RTT 滤波给出的是"某个时刻"的偏移，随时间会漂。
     * 有漂移率就能做**预测式补偿**（`offset(t) = offset0 + drift*t`），
     * 而不是每次等下一次测量再跳一次（那会造成周期性音视频卡顿）。
     */
    private fun estimateDriftPpm(valid: List<Sample>): Double {
        if (valid.size < 3) return 0.0
        val meanT = valid.map { (it.atMs - valid.first().atMs).toDouble() }.average()
        val meanO = valid.map { it.offsetNanos.toDouble() }.average()
        var num = 0.0
        var den = 0.0
        valid.forEach { s ->
            val x = (s.atMs - valid.first().atMs).toDouble() - meanT
            val y = s.offsetNanos.toDouble() - meanO
            num += x * y
            den += x * x
        }
        if (den <= 0.0) return 0.0
        // 单位推导：x 以毫秒、y 以纳秒。斜率 = 纳秒/毫秒。
        // ppm = (纳秒/毫秒) / (1e6 纳秒/毫秒) × 1e6 = 纳秒/毫秒，即斜率本身就是 ppm。
        val ppm = num / den
        return if (abs(ppm) > 500.0) 0.0 else ppm
    }

    /**
     * 把本地单调纳秒换算成对端时钟。
     * 未同步时返回本地值（宁可不同步也不要错乱）。
     */
    @Synchronized
    fun toRemoteNanos(localNanos: Long, est: Estimate = estimate()): Long {
        if (!est.valid || est.driftPpm == 0.0) return localNanos + est.offsetNanos
        // 漂移补偿：相对最优样本采集时刻线性外推，而非可能已过期的队首样本
        val anchor = if (est.anchorAtMs > 0L) est.anchorAtMs else clock.millis()
        val elapsedMs = (clock.millis() - anchor).coerceAtLeast(0L).toDouble()
        // ppm 的定义就是"每毫秒偏移多少纳秒"，所以直接乘 elapsedMs
        val extraNanos = elapsedMs * est.driftPpm
        return localNanos + est.offsetNanos + extraNanos.toLong()
    }

    /** 对端时钟 → 本地时钟（播放调度最常用）。 */
    @Synchronized
    fun toLocalNanos(remoteNanos: Long, est: Estimate = estimate()): Long {
        if (!est.valid || est.driftPpm == 0.0) return remoteNanos - est.offsetNanos
        val anchor = if (est.anchorAtMs > 0L) est.anchorAtMs else clock.millis()
        val elapsedMs = (clock.millis() - anchor).coerceAtLeast(0L).toDouble()
        val extraNanos = elapsedMs * est.driftPpm
        return remoteNanos - est.offsetNanos - extraNanos.toLong()
    }

    /** 网络切换/重连时必须调用：旧样本的路径已经完全变了。 */
    @Synchronized
    fun reset() = samples.clear()

    @Synchronized
    fun sampleCount(): Int = samples.size
}

/** 相对漂移量的便捷换算。 */
object DriftMath {
    /** ppm → 每小时毫秒。30ppm ≈ 108ms/h，这就是为什么必须持续闭环。 */
    fun ppmToMsPerHour(ppm: Double): Double = ppm * 3600.0 / 1000.0

    /** 给定预算（毫秒）与漂移（ppm），算出多长时间会超预算。 */
    fun secondsUntilBudgetMs(budgetMs: Double, ppm: Double): Double =
        if (ppm <= 0.0) Double.MAX_VALUE else budgetMs / (ppm / 1000.0)

    /** 把"要修正的时间差"转成限幅的播放速率。 */
    fun rateForCorrection(errorSec: Double, gain: Double, limit: Double): Double =
        (1.0 + (errorSec * gain)).coerceIn(1.0 - limit, 1.0 + limit)

    /**
     * 由"误差 + 剩余时间"反解需要的速率差。
     * 用于需要"在 N 秒内消化 X 毫秒误差"的策略。
     */
    fun rateToCorrectWithin(errorSec: Double, withinSec: Double): Double =
        if (withinSec <= 0.0) 1.0 else 1.0 + errorSec / withinSec

    fun clampRate(rate: Double, min: Double = 0.97, max: Double = 1.03): Double =
        min(max(rate, min), max)
}
