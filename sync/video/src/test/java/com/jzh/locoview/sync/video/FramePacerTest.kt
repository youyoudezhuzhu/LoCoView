package com.jzh.locoview.sync.video

import kotlin.math.abs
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
    fun `snaps 30fps onto exact 2-vsync cadence on 60Hz display with zero pulldown jitter`() {
        val vsyncPeriodNs = 16_666_667L
        val pacer = FramePacer.forTargetBufferMs(110L, vsyncPeriodNs)
        val phaseNs = 5_000_000L // arbitrary hardware VSync phase
        pacer.updateVsyncSample(phaseNs, 60f)

        var prevVsyncNs = 0L
        val ptsJitterUs = longArrayOf(0, 400, -400, 300, -300, 200, -200, 0)
        for (i in 0 until 90) {
            val ptsUs = 1_000_000L + i * 33_333L + ptsJitterUs[i % ptsJitterUs.size]
            val arrivalNs = i * 33_333_000L + 1_000_000L
            val decision = pacer.schedule(arrivalNs, ptsUs)
            assertFalse(decision.drop)
            // snappedVsyncNs 必须严格落在 phase + k * period
            val phaseErr = abs((decision.snappedVsyncNs - phaseNs) % vsyncPeriodNs)
            assertTrue(
                phaseErr == 0L || phaseErr == vsyncPeriodNs,
                "Expected exact VSync alignment, got err=$phaseErr",
            )
            // 提交时间必须严格早于目标 VSync（留出安全提前量）
            assertTrue(decision.renderNs < decision.snappedVsyncNs)
            if (i > 0) {
                val vsyncSteps = ((decision.snappedVsyncNs - prevVsyncNs).toDouble() / vsyncPeriodNs)
                assertTrue(
                    abs(vsyncSteps - 2.0) < 0.01,
                    "30fps on 60Hz must hit strict 2-VSync cadence, got $vsyncSteps at frame $i",
                )
            }
            prevVsyncNs = decision.snappedVsyncNs
        }
        assertTrue(pacer.vsyncSnapCount > 80L)
    }

    @Test
    fun `snaps 60fps onto exact 1-vsync cadence on 60Hz display under clock jitter`() {
        val vsyncPeriodNs = 16_666_667L
        val pacer = FramePacer.forTargetBufferMs(110L, vsyncPeriodNs)
        val phaseNs = 8_333_333L
        pacer.updateVsyncSample(phaseNs, 60f)

        var prevVsyncNs = 0L
        val arrivalJitterMs = longArrayOf(0, 12, 25, 4, 30, 1, 18, 0)
        for (i in 0 until 120) {
            val ptsUs = 5_000_000L + i * 16_667L
            val arrivalNs = i * 16_667_000L + arrivalJitterMs[i % arrivalJitterMs.size] * 1_000_000L
            val decision = pacer.schedule(arrivalNs, ptsUs)
            assertFalse(decision.drop)
            if (i > 0) {
                val steps = (decision.snappedVsyncNs - prevVsyncNs).toDouble() / vsyncPeriodNs
                assertTrue(
                    abs(steps - 1.0) < 0.01,
                    "60fps on 60Hz must hit strict 1-VSync cadence, got $steps at frame $i",
                )
            }
            prevVsyncNs = decision.snappedVsyncNs
        }
        assertEquals(0L, pacer.reanchorCount)
    }

    @Test
    fun `preDecodeWait holds jitter buffer ahead of decode and bypasses startup and backlog`() {
        val pacer = FramePacer.forTargetBufferMs(110L)
        // 启动阶段（前 4 帧）不等待，快速填满硬解流水线
        val d0 = pacer.schedule(0L, 1_000_000L)
        assertTrue(d0.reanchored)
        assertEquals(0L, pacer.preDecodeWaitNs(1_000_000L, 1_016_667L, queuedFrames = 1))

        // 推进 5 帧进入稳定态
        for (i in 1..5) {
            pacer.schedule(i * 16_667_000L, 1_000_000L + i * 16_667L)
        }
        // 下一帧刚提前到达（约超前 110ms），应返回正等待时长（约 55ms）
        val waitNs = pacer.preDecodeWaitNs(6 * 16_667_000L, 1_000_000L + 6 * 16_667L, queuedFrames = 2)
        assertTrue(waitNs in 35_000_000L..65_000_000L, "Expected ~55ms pre-decode wait, got ${waitNs / 1e6}ms")
        // 队列积压时立即放行解码
        assertEquals(0L, pacer.preDecodeWaitNs(6 * 16_667_000L, 1_000_000L + 6 * 16_667L, queuedFrames = 12))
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
