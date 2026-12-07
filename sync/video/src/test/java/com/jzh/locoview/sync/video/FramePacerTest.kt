package com.jzh.locoview.sync.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FramePacerTest {

    @Test
    fun `smooths 60fps stream with heavy wifi jitter without bursts or jank`() {
        val pacer = FramePacer()
        val framePeriodUs = 16_667L
        // 模拟真实 Wi-Fi 抖动：部分帧晚到 22ms，下一帧紧接着 1ms 后到达
        val jitterMs = longArrayOf(0, 2, 18, 19, 1, 0, 22, 23, 24, 3, 0, 15, 16, 2, 0, 1, 20, 21, 0, 0)
        var prevRenderNs = 0L
        var bursts = 0
        var janks = 0
        for (i in 0 until 120) {
            val ptsUs = 1_000_000L + i * framePeriodUs
            val arrivalNs = i * framePeriodUs * 1_000L + jitterMs[i % jitterMs.size] * 1_000_000L
            val renderNs = pacer.schedule(arrivalNs, ptsUs)
            if (i > 0) {
                val deltaMs = (renderNs - prevRenderNs) / 1e6
                if (deltaMs < 10.0) bursts++
                if (deltaMs > 24.0) janks++
            }
            prevRenderNs = renderNs
        }
        assertEquals(0, bursts, "Should have zero VSync burst collisions")
        assertEquals(0, janks, "Should have zero jank frames under +/-24ms Wi-Fi jitter")
    }

    @Test
    fun `keeps 30fps cadence steady at 33ms without collisions`() {
        val pacer = FramePacer()
        val framePeriodUs = 33_333L
        val jitterMs = longArrayOf(0, 20, 21, 2, 0, 18, 19, 1)
        var prevRenderNs = 0L
        var bursts = 0
        for (i in 0 until 60) {
            val ptsUs = 2_000_000L + i * framePeriodUs
            val arrivalNs = i * framePeriodUs * 1_000L + jitterMs[i % jitterMs.size] * 1_000_000L
            val renderNs = pacer.schedule(arrivalNs, ptsUs)
            if (i > 0) {
                val deltaMs = (renderNs - prevRenderNs) / 1e6
                if (deltaMs < 20.0) bursts++
                assertTrue(deltaMs in 30.0..36.0, "30fps render delta should stay ~33.3ms, got $deltaMs")
            }
            prevRenderNs = renderNs
        }
        assertEquals(0, bursts)
    }

    @Test
    fun `reanchors cleanly after stream pause`() {
        val pacer = FramePacer()
        val r1 = pacer.schedule(100_000_000L, 1_000_000L)
        // 800ms 停顿后恢复
        val r2 = pacer.schedule(900_000_000L, 1_800_000L)
        assertTrue(r2 >= 930_000_000L && r2 <= 940_000_000L, "Should reanchor ~35ms ahead of new arrival, got $r2 (prev $r1)")
    }
}
