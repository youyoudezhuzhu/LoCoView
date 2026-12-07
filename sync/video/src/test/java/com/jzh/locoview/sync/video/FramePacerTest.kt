package com.jzh.locoview.sync.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FramePacerTest {

    @Test
    fun `smooths 60fps stream with heavy wifi jitter without bursts or reanchors`() {
        val pacer = FramePacer.forTargetBufferMs(110L)
        val framePeriodUs = 16_667L
        // 模拟重度 Wi-Fi 抖动（高达 45ms 突发延迟 + 紧随 1ms 到达）
        val jitterMs = longArrayOf(0, 5, 35, 36, 45, 2, 0, 28, 29, 30, 3, 0, 40, 41, 2, 0, 1, 20, 21, 0)
        var prevRenderNs = 0L
        var bursts = 0
        var janks = 0
        for (i in 0 until 180) {
            val ptsUs = 1_000_000L + i * framePeriodUs
            val arrivalNs = i * framePeriodUs * 1_000L + jitterMs[i % jitterMs.size] * 1_000_000L
            val decision = pacer.schedule(arrivalNs, ptsUs)
            assertFalse(decision.drop, "Frame $i should not be dropped")
            if (i > 0) {
                val deltaMs = (decision.renderNs - prevRenderNs) / 1e6
                if (deltaMs < 12.0) bursts++
                if (deltaMs > 22.0) janks++
            }
            prevRenderNs = decision.renderNs
        }
        assertEquals(0, bursts, "Should have zero VSync burst collisions")
        assertEquals(0, janks, "Should have zero jank frames under 45ms Wi-Fi jitter")
        assertEquals(0L, pacer.reanchorCount, "Should never reanchor during normal Wi-Fi jitter")
    }

    @Test
    fun `keeps 30fps cadence steady at 33ms without collisions`() {
        val pacer = FramePacer.forTargetBufferMs(110L)
        val framePeriodUs = 33_333L
        val jitterMs = longArrayOf(0, 25, 26, 2, 0, 35, 36, 1)
        var prevRenderNs = 0L
        var bursts = 0
        for (i in 0 until 60) {
            val ptsUs = 2_000_000L + i * framePeriodUs
            val arrivalNs = i * framePeriodUs * 1_000L + jitterMs[i % jitterMs.size] * 1_000_000L
            val decision = pacer.schedule(arrivalNs, ptsUs)
            assertFalse(decision.drop)
            if (i > 0) {
                val deltaMs = (decision.renderNs - prevRenderNs) / 1e6
                if (deltaMs < 25.0) bursts++
                assertTrue(deltaMs in 31.0..36.0, "30fps render delta should stay ~33.3ms, got $deltaMs")
            }
            prevRenderNs = decision.renderNs
        }
        assertEquals(0, bursts)
        assertEquals(0L, pacer.reanchorCount)
    }

    @Test
    fun `reanchors cleanly after stream pause`() {
        val pacer = FramePacer.forTargetBufferMs(110L)
        val d1 = pacer.schedule(100_000_000L, 1_000_000L)
        // 800ms 停顿后恢复
        val d2 = pacer.schedule(900_000_000L, 1_800_000L)
        assertTrue(d2.reanchored)
        assertEquals(1L, pacer.reanchorCount)
        assertTrue(
            d2.renderNs >= 1_000_000_000L && d2.renderNs <= 1_020_000_000L,
            "Should reanchor ~110ms ahead of new arrival, got ${d2.renderNs} (prev ${d1.renderNs})",
        )
    }
}
