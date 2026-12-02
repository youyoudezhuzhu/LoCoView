package com.jzh.locoview.sync.audio

import com.jzh.locoview.core.common.FakeMonotonicClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioClockTest {

    @Test
    fun `未写入任何帧时媒体时间为 0`() {
        val clock = FakeMonotonicClock()
        val ac = AudioClock(clock, 48_000)
        assertFalse(ac.isAnchored)
        assertEquals(0, ac.mediaTimeNanos())
    }

    @Test
    fun `写入帧后按采样率推进媒体时间`() {
        val clock = FakeMonotonicClock()
        val ac = AudioClock(clock, 48_000)
        // 写 4800 帧 = 100ms
        ac.onFramesWritten(4_800)
        clock.advanceMs(50)
        val t = ac.mediaTimeNanos()
        // 已锚定：推进 50ms；但上限是已写入的 100ms
        assertTrue(t in 45_000_000..55_000_000, "t=$t")
    }

    @Test
    fun `媒体时间不超已写入量`() {
        val clock = FakeMonotonicClock()
        val ac = AudioClock(clock, 48_000)
        ac.onFramesWritten(480) // 10ms
        clock.advanceMs(500)    // 时钟走了 500ms，但没有新数据
        assertEquals(10_000_000L, ac.mediaTimeNanos())
    }

    @Test
    fun `timestamp 锚定后漂移被估算`() {
        val clock = FakeMonotonicClock()
        val ac = AudioClock(clock, 48_000)
        ac.onFramesWritten(48_000) // 1s
        clock.advanceMs(10)
        ac.onTimestamp(framePosition = 0, nanoTime = clock.nanos())
        // 模拟硬件时钟偏慢：走 100ms 只播放了 99ms
        repeat(5) {
            clock.advanceMs(20)
            ac.onTimestamp(framePosition = it * 4_800L + 4_752, nanoTime = clock.nanos())
        }
        val d = ac.diagnostics()
        assertTrue(d.anchored)
        assertTrue(d.reanchors >= 5)
    }

    @Test
    fun `缓冲深度由写入与已播放差计算`() {
        val clock = FakeMonotonicClock()
        val ac = AudioClock(clock, 48_000)
        ac.onFramesWritten(9_600) // 200ms
        ac.onTimestamp(framePosition = 4_800, nanoTime = clock.nanos()) // 已播 100ms
        assertEquals(100.0, ac.bufferDepthMs(), 1.0)
    }

    @Test
    fun `重置后回到未锚定`() {
        val clock = FakeMonotonicClock()
        val ac = AudioClock(clock, 48_000)
        ac.onFramesWritten(480)
        assertTrue(ac.isAnchored)
        ac.resetFrames()
        assertFalse(ac.isAnchored)
        assertEquals(0, ac.mediaTimeNanos())
    }

    @Test
    fun `underrun 计数`() {
        val clock = FakeMonotonicClock()
        val ac = AudioClock(clock, 48_000)
        ac.onUnderrun(); ac.onUnderrun()
        assertEquals(2, ac.diagnostics().underruns)
    }

    @Test
    fun `首次硬件时间戳锚定不会把缓冲深度误算成时钟漂移`() {
        val clock = FakeMonotonicClock()
        val ac = AudioClock(clock, 48_000)
        ac.onFramesWritten(4_800) // 100ms 写入
        clock.advanceMs(80)       // 缓冲 80ms 后硬件刚播放到 0 帧
        ac.onTimestamp(framePosition = 0, nanoTime = clock.nanos())
        assertEquals(0.0, ac.diagnostics().driftPpm, 0.001, "首个硬件时间戳不应污染 driftPpm")
        assertEquals(0L, ac.mediaTimeNanos())
        clock.advanceMs(20)
        assertEquals(20_000_000L, ac.mediaTimeNanos())
    }
}
