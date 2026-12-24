package com.jzh.locoview.ui.screens

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * 手机/平板端长期时序 + 抗弹幕/字幕/角标干扰的自动黑边识别器（与 TV 端 AutoCropDetector 同算法）。
 */
internal class MobileAutoCropDetector(
    private val width: Int = SAMPLE_WIDTH,
    private val height: Int = SAMPLE_HEIGHT,
    private val windowSize: Int = DEFAULT_WINDOW_SIZE,
    private val darkLumaThreshold: Int = DARK_LUMA_THRESHOLD,
    private val pixelBarFrac: Float = 0.55f,
    private val lineBarRatio: Float = 0.85f,
    private val maxEdgeFraction: Float = 0.38f,
) {
    data class Snapshot(
        val crop: ContentCrop,
        val validSamples: Int,
        val locked: Boolean,
        val changed: Boolean,
    )

    private val pixelCount = width * height
    private val frames = Array(windowSize) { ByteArray(pixelCount) }
    private val darkCounts = IntArray(pixelCount)
    private var ringCursor = 0
    private var validCount = 0

    private var lockedCrop = ContentCrop()
    private var isLocked = false
    private var pendingCrop: ContentCrop? = null
    private var pendingStreak = 0

    fun reset() {
        for (f in frames) f.fill(0)
        darkCounts.fill(0)
        ringCursor = 0
        validCount = 0
        lockedCrop = ContentCrop()
        isLocked = false
        pendingCrop = null
        pendingStreak = 0
    }

    fun pushLumaFrame(luma: IntArray): Snapshot {
        require(luma.size == pixelCount) { "luma size ${luma.size} != $pixelCount" }

        var litCount = 0
        var lumaSum = 0L
        for (i in 0 until pixelCount) {
            val v = luma[i]
            lumaSum += v
            if (v > darkLumaThreshold) litCount++
        }
        if (litCount.toFloat() / pixelCount < MIN_FRAME_LIT_RATIO ||
            lumaSum.toFloat() / pixelCount < MIN_FRAME_MEAN_LUMA
        ) {
            return Snapshot(lockedCrop, validCount, isLocked, changed = false)
        }

        val slot = frames[ringCursor]
        val replacingOld = validCount == windowSize
        for (i in 0 until pixelCount) {
            val oldDark = slot[i].toInt()
            val newDark = if (luma[i] <= darkLumaThreshold) 1 else 0
            if (replacingOld) darkCounts[i] += (newDark - oldDark) else darkCounts[i] += newDark
            slot[i] = newDark.toByte()
        }
        ringCursor = (ringCursor + 1) % windowSize
        if (validCount < windowSize) validCount++

        val estimate = if (validCount >= MIN_TEMPORAL_FRAMES) {
            estimateTemporalCrop()
        } else {
            estimateSingleFrameDanmakuResistant(slot)
        } ?: return Snapshot(lockedCrop, validCount, isLocked, changed = false)

        val changed = applyWithHysteresis(estimate)
        return Snapshot(lockedCrop, validCount, isLocked, changed)
    }

    private fun estimateTemporalCrop(): ContentCrop? {
        val minDarkFrames = kotlin.math.ceil(validCount * pixelBarFrac).toInt().coerceIn(1, validCount)
        val minRowBarPx = kotlin.math.ceil(width * lineBarRatio).toInt()
        val minColBarPx = kotlin.math.ceil(height * lineBarRatio).toInt()

        fun isRowBar(y: Int): Boolean {
            val off = y * width
            var barPx = 0
            for (x in 0 until width) if (darkCounts[off + x] >= minDarkFrames) barPx++
            return barPx >= minRowBarPx
        }

        fun isColBar(x: Int): Boolean {
            var barPx = 0
            for (y in 0 until height) if (darkCounts[y * width + x] >= minDarkFrames) barPx++
            return barPx >= minColBarPx
        }

        return scanEdges(::isRowBar, ::isColBar, maxGapLines = 3)
    }

    private fun estimateSingleFrameDanmakuResistant(darkMask: ByteArray): ContentCrop? {
        val minRowBarPx = (width * 0.72f).toInt()
        val minColBarPx = (height * 0.72f).toInt()

        fun isRowBar(y: Int): Boolean {
            val off = y * width
            var barPx = 0
            for (x in 0 until width) if (darkMask[off + x].toInt() == 1) barPx++
            return barPx >= minRowBarPx
        }

        fun isColBar(x: Int): Boolean {
            var barPx = 0
            for (y in 0 until height) if (darkMask[y * width + x].toInt() == 1) barPx++
            return barPx >= minColBarPx
        }

        return scanEdges(::isRowBar, ::isColBar, maxGapLines = 3)
    }

    private fun scanEdges(
        isRowBar: (Int) -> Boolean,
        isColBar: (Int) -> Boolean,
        maxGapLines: Int,
    ): ContentCrop? {
        val maxTop = (height * maxEdgeFraction).toInt()
        val maxSide = (width * maxEdgeFraction).toInt()

        fun scanInward(limit: Int, predicate: (Int) -> Boolean): Int {
            var lastBar = -1
            var consecutiveNonBar = 0
            for (i in 0 until limit) {
                if (predicate(i)) {
                    lastBar = i
                    consecutiveNonBar = 0
                } else {
                    consecutiveNonBar++
                    if (consecutiveNonBar > maxGapLines) break
                }
            }
            return lastBar + 1
        }

        val topPx = scanInward(maxTop) { y -> isRowBar(y) }
        val bottomPx = scanInward(maxTop) { d -> isRowBar(height - 1 - d) }
        val leftPx = scanInward(maxSide) { x -> isColBar(x) }
        val rightPx = scanInward(maxSide) { d -> isColBar(width - 1 - d) }

        val contentW = (width - leftPx - rightPx).toFloat() / width
        val contentH = (height - topPx - bottomPx).toFloat() / height
        if (contentW < 0.30f || contentH < 0.30f) return null

        return ContentCrop(
            left = if (leftPx <= 1) 0f else leftPx.toFloat() / width,
            top = if (topPx <= 1) 0f else topPx.toFloat() / height,
            right = if (rightPx <= 1) 0f else rightPx.toFloat() / width,
            bottom = if (bottomPx <= 1) 0f else bottomPx.toFloat() / height,
        )
    }

    private fun applyWithHysteresis(estimate: ContentCrop): Boolean {
        val prev = lockedCrop
        val maxDiff = maxEdgeDiff(prev, estimate)

        if (!isLocked) {
            val prevPending = pendingCrop
            if (prevPending != null && maxEdgeDiff(prevPending, estimate) <= EDGE_TOLERANCE) {
                pendingStreak++
            } else {
                pendingCrop = estimate
                pendingStreak = 1
            }
            if (validCount >= MIN_LOCK_SAMPLES && pendingStreak >= LOCK_STREAK) {
                lockedCrop = estimate
                isLocked = true
                pendingCrop = null
                pendingStreak = 0
                return maxEdgeDiff(prev, estimate) > 0.005f
            }
            return false
        }

        if (maxDiff <= EDGE_TOLERANCE) {
            pendingCrop = null
            pendingStreak = 0
            return false
        }

        val prevPending = pendingCrop
        if (prevPending != null && maxEdgeDiff(prevPending, estimate) <= EDGE_TOLERANCE) {
            pendingStreak++
        } else {
            pendingCrop = estimate
            pendingStreak = 1
        }

        val shrinkingAnyEdge = estimate.left + EDGE_TOLERANCE < prev.left ||
            estimate.right + EDGE_TOLERANCE < prev.right ||
            estimate.top + EDGE_TOLERANCE < prev.top ||
            estimate.bottom + EDGE_TOLERANCE < prev.bottom
        val neededStreak = if (shrinkingAnyEdge) SHRINK_STREAK else GROW_STREAK
        if (pendingStreak >= neededStreak) {
            lockedCrop = estimate
            pendingCrop = null
            pendingStreak = 0
            return true
        }
        return false
    }

    private fun maxEdgeDiff(a: ContentCrop, b: ContentCrop): Float = maxOf(
        abs(a.left - b.left),
        abs(a.top - b.top),
        abs(a.right - b.right),
        abs(a.bottom - b.bottom),
    )

    companion object {
        const val SAMPLE_WIDTH = 96
        const val SAMPLE_HEIGHT = 54
        const val DEFAULT_WINDOW_SIZE = 16
        private const val DARK_LUMA_THRESHOLD = 24
        private const val MIN_FRAME_LIT_RATIO = 0.22f
        private const val MIN_FRAME_MEAN_LUMA = 18f
        private const val MIN_TEMPORAL_FRAMES = 4
        private const val MIN_LOCK_SAMPLES = 4
        private const val LOCK_STREAK = 3
        private const val SHRINK_STREAK = 2
        private const val GROW_STREAK = 4
        private const val EDGE_TOLERANCE = 0.025f

        fun extractLuma(bitmap: Bitmap, out: IntArray): Boolean {
            val w = bitmap.width
            val h = bitmap.height
            if (w * h != out.size) return false
            bitmap.getPixels(out, 0, w, 0, 0, w, h)
            for (i in out.indices) {
                val px = out[i]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                out[i] = (77 * r + 150 * g + 29 * b) ushr 8
            }
            return true
        }
    }
}
