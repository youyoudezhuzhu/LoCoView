package com.jzh.locoview.tv.ui

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TvScaleTest {
    private val eps = 0.01f

    private fun assertClose(expected: Float, actual: Float) {
        assertTrue(abs(expected - actual) < eps, "expected $expected, got $actual")
    }

    private fun assertAspect(expected: Float, size: TvSurfaceSize) {
        assertClose(expected, size.widthDp / size.heightDp)
    }

    @Test
    fun fitContainsWholePicture() {
        val size = computeTvSurfaceSize(
            videoAspect = 4f / 3f,
            viewWidthDp = 1600f,
            viewHeightDp = 900f,
            mode = TvScaleMode.FIT,
            zoomPercent = 100,
        )
        assertClose(1200f, size.widthDp)
        assertClose(900f, size.heightDp)
        assertAspect(4f / 3f, size)
    }

    @Test
    fun cropCoversScreenWithoutDistortion() {
        val size = computeTvSurfaceSize(
            videoAspect = 4f / 3f,
            viewWidthDp = 1600f,
            viewHeightDp = 900f,
            mode = TvScaleMode.CROP,
            zoomPercent = 100,
        )
        assertClose(1600f, size.widthDp)
        assertClose(1200f, size.heightDp)
        assertAspect(4f / 3f, size)
    }

    @Test
    fun stretchFillsExactViewDimensions() {
        val size = computeTvSurfaceSize(
            videoAspect = 4f / 3f,
            viewWidthDp = 1600f,
            viewHeightDp = 900f,
            mode = TvScaleMode.STRETCH,
            zoomPercent = 100,
        )
        assertClose(1600f, size.widthDp)
        assertClose(900f, size.heightDp)
    }

    @Test
    fun autoCropScalesUpToRemoveLetterboxAndCenters() {
        // 16:9 录屏中上下各有 12.5% 黑边（有效高度 75%），去黑边后高度放大 1/0.75 倍
        val size = computeTvSurfaceSize(
            videoAspect = 16f / 9f,
            viewWidthDp = 1600f,
            viewHeightDp = 900f,
            mode = TvScaleMode.AUTO_CROP,
            zoomPercent = 100,
            crop = TvContentCrop(left = 0f, top = 0.125f, right = 0f, bottom = 0.125f),
        )
        assertClose(1600f, size.widthDp)
        assertClose(900f, size.heightDp) // 宽受限：有效内容 21.33:9 贴合 16:9 左右边
        assertClose(0f, size.offsetXDp)
        assertClose(0f, size.offsetYDp)

        // 左右各有 12.5% 竖黑边，且上下各有 12.5% 黑边（双边黑边）：放大到 1/0.75 倍填满全屏
        val doubleBars = computeTvSurfaceSize(
            videoAspect = 16f / 9f,
            viewWidthDp = 1600f,
            viewHeightDp = 900f,
            mode = TvScaleMode.AUTO_CROP,
            zoomPercent = 100,
            crop = TvContentCrop(left = 0.125f, top = 0.125f, right = 0.125f, bottom = 0.125f),
        )
        assertClose(1600f / 0.75f, doubleBars.widthDp)
        assertClose(900f / 0.75f, doubleBars.heightDp)
        assertAspect(16f / 9f, doubleBars)
    }

    @Test
    fun zoomKeepsAspectRatio() {
        val size = computeTvSurfaceSize(
            videoAspect = 16f / 9f,
            viewWidthDp = 1600f,
            viewHeightDp = 900f,
            mode = TvScaleMode.FIT,
            zoomPercent = 150,
        )
        assertClose(2400f, size.widthDp)
        assertClose(1350f, size.heightDp)
        assertAspect(16f / 9f, size)
    }

    @Test
    fun zoomIsClampedAndStillKeepsAspectRatio() {
        val size = computeTvSurfaceSize(
            videoAspect = 4f / 3f,
            viewWidthDp = 1600f,
            viewHeightDp = 900f,
            mode = TvScaleMode.CROP,
            zoomPercent = 200,
        )
        assertTrue(size.widthDp <= 1600f * 2.5f + eps)
        assertTrue(size.heightDp <= 900f * 2.5f + eps)
        assertAspect(4f / 3f, size)
    }

    @Test
    fun invalidInputFallsBackSafely() {
        assertEquals(TvSurfaceSize(0f, 0f), computeTvSurfaceSize(16f / 9f, 0f, 900f, TvScaleMode.FIT, 100))
        val size = computeTvSurfaceSize(Float.NaN, 1600f, 900f, TvScaleMode.FIT, 100)
        assertAspect(16f / 9f, size)
    }
}
