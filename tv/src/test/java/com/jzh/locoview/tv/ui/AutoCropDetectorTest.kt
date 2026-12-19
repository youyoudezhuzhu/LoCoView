package com.jzh.locoview.tv.ui

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoCropDetectorTest {
    private val w = AutoCropDetector.SAMPLE_WIDTH
    private val h = AutoCropDetector.SAMPLE_HEIGHT

    private fun makeFrame(
        leftBar: Int = 0,
        rightBar: Int = 0,
        topBar: Int = 0,
        bottomBar: Int = 0,
        contentLuma: Int = 130,
        barLuma: Int = 12,
    ): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inBar = x < leftBar || x >= w - rightBar || y < topBar || y >= h - bottomBar
                out[y * w + x] = if (inBar) barLuma else contentLuma
            }
        }
        return out
    }

    private fun paintRect(buf: IntArray, x0: Int, y0: Int, x1: Int, y1: Int, luma: Int) {
        for (y in y0.coerceAtLeast(0) until y1.coerceAtMost(h)) {
            for (x in x0.coerceAtLeast(0) until x1.coerceAtMost(w)) {
                buf[y * w + x] = luma
            }
        }
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.03f, msg: String = "") {
        assertTrue(abs(expected - actual) <= tol, "$msg expected=$expected actual=$actual (tol=$tol)")
    }

    @Test
    fun locksLetterboxWithinFirstFewSeconds() {
        val detector = AutoCropDetector()
        var snap: AutoCropDetector.Snapshot? = null
        // top=8/54 (~14.8%), bottom=8/54 (~14.8%)
        repeat(8) {
            snap = detector.pushLumaFrame(makeFrame(topBar = 8, bottomBar = 8))
        }
        val res = checkNotNull(snap)
        assertTrue(res.locked)
        assertNear(8f / h, res.crop.top, msg = "top")
        assertNear(8f / h, res.crop.bottom, msg = "bottom")
        assertEquals(0f, res.crop.left)
        assertEquals(0f, res.crop.right)
    }

    @Test
    fun ignoresMovingDanmakuAcrossTopAndBottomBlackBars() {
        val detector = AutoCropDetector()
        var snap: AutoCropDetector.Snapshot? = null
        // 模拟密集弹幕持续横穿上下黑边（每帧有白色亮条遮住黑边不同位置，甚至覆盖 50% 行宽）
        for (f in 0 until 12) {
            val frame = makeFrame(topBar = 9, bottomBar = 9, contentLuma = 140)
            val dx = (f * 13) % (w - 28)
            // 顶部黑边上飞过的弹幕（第 2..5 行）
            paintRect(frame, dx, 2, dx + 28, 5, 240)
            // 底部黑边上飞过的字幕/弹幕（第 h-6..h-3 行）
            val dx2 = ((f * 17) + 20) % (w - 34)
            paintRect(frame, dx2, h - 6, dx2 + 34, h - 3, 235)
            snap = detector.pushLumaFrame(frame)
        }
        val res = checkNotNull(snap)
        assertTrue(res.locked, "Detector should lock despite moving danmaku")
        assertNear(9f / h, res.crop.top, msg = "top should ignore moving danmaku")
        assertNear(9f / h, res.crop.bottom, msg = "bottom should ignore moving danmaku")
    }

    @Test
    fun ignoresStaticCornerLogoInsideBlackBar() {
        val detector = AutoCropDetector()
        var snap: AutoCropDetector.Snapshot? = null
        // 模拟 20:9 手机播放 16:9 视频：左右各 12px 黑边，右上角黑边上有常驻台标水印
        repeat(10) {
            val frame = makeFrame(leftBar = 12, rightBar = 12, contentLuma = 120)
            // 右侧黑边上的静态图标（占 4/54 ≈ 7.4% 列高）
            paintRect(frame, w - 10, 3, w - 2, 7, 220)
            snap = detector.pushLumaFrame(frame)
        }
        val res = checkNotNull(snap)
        assertTrue(res.locked)
        assertNear(12f / w, res.crop.left, msg = "left")
        assertNear(12f / w, res.crop.right, msg = "right ignoring static logo")
    }

    @Test
    fun skipsPureBlackFadeFramesWithoutCorruptingCrop() {
        val detector = AutoCropDetector()
        repeat(8) {
            detector.pushLumaFrame(makeFrame(leftBar = 10, rightBar = 10))
        }
        val lockedBefore = detector.currentCrop()
        assertNear(10f / w, lockedBefore.left)

        // 插入连续 6 帧全黑转场画面
        repeat(6) {
            val fade = detector.pushLumaFrame(IntArray(w * h) { 5 })
            assertEquals(lockedBefore, fade.crop)
            assertFalse(fade.changed)
        }
        assertEquals(8, detector.validSampleCount())
    }

    @Test
    fun relaxesCropWhenRealVideoContentExpands() {
        val detector = AutoCropDetector()
        // 先锁定上下 9px 黑边
        repeat(8) {
            detector.pushLumaFrame(makeFrame(topBar = 9, bottomBar = 9))
        }
        assertNear(9f / h, detector.currentCrop().top)

        // 随后切换到满屏无黑边视频：窗口推进后应自动放宽回 0
        var last: AutoCropDetector.Snapshot? = null
        repeat(16) {
            last = detector.pushLumaFrame(makeFrame(contentLuma = 135))
        }
        val res = checkNotNull(last)
        assertTrue(res.crop.top < 0.02f, "Expected crop to relax to 0, got ${res.crop.top}")
        assertTrue(res.crop.bottom < 0.02f, "Expected crop to relax to 0, got ${res.crop.bottom}")
    }

    @Test
    fun resetsCleanlyOnStreamChange() {
        val detector = AutoCropDetector()
        repeat(8) {
            detector.pushLumaFrame(makeFrame(topBar = 8, bottomBar = 8))
        }
        assertTrue(detector.isLocked())
        detector.reset()
        assertFalse(detector.isLocked())
        assertEquals(0, detector.validSampleCount())
        assertEquals(TvContentCrop(), detector.currentCrop())
    }
}
