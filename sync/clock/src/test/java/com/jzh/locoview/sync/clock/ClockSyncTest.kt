package com.jzh.locoview.sync.clock

import com.jzh.locoview.core.common.FakeMonotonicClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNotNull

/**
 * ClockSync 的单元测试。
 *
 * 这些测试把"真实网络"抽象成可控的 t1..t4，用来锁死算法而不是锁死实现：
 * - 对称链路：offset 必须精确等于真实偏移；
 * - 非对称链路：min-RTT 滤波必须挑出最干净的那次；
 * - 漂移：8 个样本的回归要能把 50ppm 估出来（±15% 容差）；
 * - 过期：超过 sampleMaxAge 后必须 invalid。
 */
class ClockSyncTest {

    @Test
    fun `对称链路下 offset 精确等于真实偏移`() {
        val clock = FakeMonotonicClock()
        val sync = ClockSync(clock)
        // 真实情况：对端时钟比本地快 2.5ms
        val trueOffset = 2_500_000L
        // 本地 t1 = 1000ms
        clock.advanceMs(1000)
        val t1 = sync.beginPing()
        val oneWay = 4_000_000L // 单程 4ms
        val t2 = t1 + oneWay + trueOffset
        val t3 = t2 + 100_000L // 对端处理 0.1ms
        // 本地时钟前进"RTT"：t4 - t1 = 8.1ms（两个单程 + 对端处理）
        clock.advanceNanos(oneWay * 2 + 100_000L)
        val sample = sync.onPong(t1, t2, t3)

        assertEquals(oneWay * 2, sample.rttNanos)
        // NTP 公式在对称链路下精确等于真实偏移（对端处理时间被 (t3-t2) 抵消）
        assertEquals(trueOffset, sample.offsetNanos)

        val est = sync.estimate()
        assertTrue(est.valid)
        assertEquals(1, est.sampleCount)
        assertTrue(est.uncertaintyNanos >= 4_000_000L)
    }

    @Test
    fun `min-RTT 滤波挑选最干净的样本`() {
        val clock = FakeMonotonicClock()
        val sync = ClockSync(clock)
        val trueOffset = 1_000_000L

        // 样本 1：拥塞，单程 30ms
        run {
            clock.advanceMs(100)
            val t1 = sync.beginPing()
            val t2 = t1 + 30_000_000L + trueOffset
            val t3 = t2
            clock.advanceMs(60)
            sync.onPong(t1, t2, t3)
        }
        // 样本 2：干净，单程 1ms
        run {
            clock.advanceMs(100)
            val t1 = sync.beginPing()
            val t2 = t1 + 1_000_000L + trueOffset
            val t3 = t2
            clock.advanceMs(2)
            sync.onPong(t1, t2, t3)
        }

        val est = sync.estimate()
        assertTrue(est.valid)
        // 应选中 RTT=2ms 的那次，offset≈trueOffset
        assertTrue(est.rttNanos < 5_000_000L, "rtt=${est.rttNanos}")
        assertTrue(kotlin.math.abs(est.offsetNanos - trueOffset) < 1_000_000L)
        assertEquals(2, est.sampleCount)
    }

    @Test
    fun `漂移回归能估出 50ppm 量级`() {
        val clock = FakeMonotonicClock()
        val sync = ClockSync(clock, windowSize = 8)
        val baseOffset = 1_000_000L
        val ppm = 50.0
        var elapsedMs = 0L
        repeat(8) {
            clock.advanceMs(10_000) // 每 10s 一次
            elapsedMs += 10_000
            // ppm = 每毫秒偏移多少纳秒：50ppm ⇒ 每毫秒 50ns
            val driftNanos = (elapsedMs * ppm).toLong()
            val t1 = sync.beginPing()
            val t2 = t1 + 500_000L + baseOffset + driftNanos
            val t3 = t2
            clock.advanceMs(1)
            sync.onPong(t1, t2, t3)
        }
        val est = sync.estimate()
        assertTrue(est.valid)
        assertTrue(kotlin.math.abs(est.driftPpm - ppm) < 8.0, "drift=${est.driftPpm}")
    }

    @Test
    fun `样本过期后估计失效`() {
        val clock = FakeMonotonicClock()
        val sync = ClockSync(clock, sampleMaxAgeMs = 1_000)
        clock.advanceMs(10)
        val t1 = sync.beginPing()
        sync.onPong(t1, t1 + 1_000_000, t1 + 1_000_000)
        assertTrue(sync.estimate().valid)
        clock.advanceMs(5_000)
        assertFalse(sync.estimate().valid)
    }

    @Test
    fun `reset 后必须重新同步`() {
        val clock = FakeMonotonicClock()
        val sync = ClockSync(clock)
        clock.advanceMs(10)
        val t1 = sync.beginPing()
        sync.onPong(t1, t1, t1)
        assertNotNull(sync.estimate().takeIf { it.valid })
        sync.reset()
        assertEquals(0, sync.sampleCount())
        assertFalse(sync.estimate().valid)
    }

    @Test
    fun `未同步时 toLocalNanos 退化为恒等`() {
        val clock = FakeMonotonicClock()
        val sync = ClockSync(clock)
        val local = 123_456_789L
        // INVALID 估计的 offsetNanos=0，应原样返回
        assertEquals(local, sync.toLocalNanos(local, ClockSync.Estimate.INVALID))
    }

    @Test
    fun `漂移预算换算`() {
        // 30ppm ≈ 108ms/h
        assertEquals(108.0, DriftMath.ppmToMsPerHour(30.0), 0.01)
        // 40ms 预算 / 30ppm => 1333 秒
        assertEquals(1333.33, DriftMath.secondsUntilBudgetMs(40.0, 30.0), 0.5)
    }

    @Test
    fun `丢弃负 RTT 异常样本`() {
        val clock = FakeMonotonicClock()
        val sync = ClockSync(clock)
        clock.advanceMs(100)
        val t1 = sync.beginPing()
        // 模拟对端处理时间 (t3 - t2) 大于总往返 (t4 - t1)，导致负 RTT
        clock.advanceMs(2)
        sync.onPong(t1, t1 + 1_000_000L, t1 + 10_000_000L)
        assertFalse(sync.estimate().valid, "负 RTT 样本不应参与同步估计")
        assertEquals(0, sync.sampleCount())
    }

    @Test
    fun `漂移外推以最优样本时刻为锚点而非已过期队首样本`() {
        val clock = FakeMonotonicClock()
        val sync = ClockSync(clock, windowSize = 8, sampleMaxAgeMs = 30_000)
        // 早期样本（随后会过期）
        clock.advanceMs(1_000)
        val oldT1 = sync.beginPing()
        clock.advanceMs(20)
        sync.onPong(oldT1, oldT1 + 10_000_000L, oldT1 + 10_000_000L)

        // 推进 40s，使早期样本过期；记录 3 个新样本，漂移 50ppm
        clock.advanceMs(40_000)
        val baseOffset = 5_000_000L
        var tBest = 0L
        repeat(3) { idx ->
            clock.advanceMs(5_000)
            val t1 = sync.beginPing()
            val drift = (idx * 5_000L * 50.0).toLong()
            val oneWay = if (idx == 2) 500_000L else 3_000_000L
            clock.advanceNanos(oneWay * 2)
            val s = sync.onPong(t1, t1 + oneWay + baseOffset + drift, t1 + oneWay + baseOffset + drift)
            if (idx == 2) tBest = s.atMs
        }
        val est = sync.estimate()
        assertTrue(est.valid)
        assertEquals(tBest, est.anchorAtMs, "锚点应等于最优 min-RTT 样本的采集时刻")
        // 在 tBest 同一时刻调用 toLocalNanos 不应叠加额外漂移
        val remote = 100_000_000L
        assertEquals(remote - est.offsetNanos, sync.toLocalNanos(remote, est))
    }
}
