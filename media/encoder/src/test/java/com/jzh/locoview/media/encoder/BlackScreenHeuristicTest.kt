package com.jzh.locoview.media.encoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BlackScreenHeuristicTest {

    private fun heuristic() = BlackScreenHeuristic(
        BlackScreenHeuristic.Config(
            windowMs = 4_000,
            minWindowFrames = 20,
            evaluateIntervalMs = 1_500,
            blackStreak = 2,
            brightStreak = 2,
        )
    ).apply { updateSize(1920, 1080) }

    /** 以 30fps 喂 [seconds] 秒；每 30 帧一个关键帧。 */
    private fun feed(
        h: BlackScreenHeuristic,
        startMs: Long,
        seconds: Int,
        bytes: Int,
        keyBytes: Int = bytes,
    ): Long {
        var t = startMs
        var frame = 0
        repeat(seconds * 30) {
            val key = frame % 30 == 0
            h.onFrame(if (key) keyBytes else bytes, key, t)
            t += 33
            frame++
        }
        return t
    }

    @Test
    fun `tiny frames for several seconds report black once`() {
        val h = heuristic()
        var t = 0L
        var reported = false
        repeat(6) {
            t = feed(h, t, 1, bytes = 120, keyBytes = 400)
            if (h.isBlack) reported = true
        }
        assertTrue(reported)
    }

    @Test
    fun `normal frames never report black`() {
        val h = heuristic()
        var t = 0L
        repeat(6) {
            t = feed(h, t, 1, bytes = 20_000, keyBytes = 90_000)
        }
        assertTrue(!h.isBlack)
    }

    @Test
    fun `too few frames do not decide`() {
        val h = heuristic()
        h.onFrame(100, true, 0)
        h.onFrame(100, false, 33)
        assertNull(h.onFrame(100, false, 66))
        assertTrue(!h.isBlack)
    }

    @Test
    fun `black clears after normal frames`() {
        val h = heuristic()
        var t = 0L
        repeat(6) { t = feed(h, t, 1, bytes = 120, keyBytes = 400) }
        assertTrue(h.isBlack)
        repeat(4) { t = feed(h, t, 1, bytes = 20_000, keyBytes = 90_000) }
        assertTrue(!h.isBlack)
    }

    @Test
    fun `resolution scales thresholds`() {
        // 720p 下 2KB/帧对 1080p 阈值算“正常”，但按 720p 缩放后仍是“偏大”，不应误报
        val h = BlackScreenHeuristic(
            BlackScreenHeuristic.Config(minWindowFrames = 20, evaluateIntervalMs = 1_500)
        ).apply { updateSize(1280, 720) }
        var t = 0L
        repeat(4) { t = feed(h, t, 1, bytes = 2_000, keyBytes = 8_000) }
        assertEquals(false, h.isBlack)
    }
}
