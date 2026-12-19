package com.jzh.locoview.tv.ui

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * 长期时序 + 抗弹幕/字幕/角标干扰的自动黑边识别器。
 *
 * 设计要点（纯算法不依赖 Android Bitmap，便于 JVM 单测）：
 * 1. **像素级时序暗帧统计**：维护最近 [windowSize] 帧（默认 16 帧，96×54 约 82KB）的有效帧环形缓冲。
 *    对每个像素统计“有多大比例的帧是暗的”（`luma <= darkLumaThreshold`）：
 *    - 黑边区域即便有弹幕持续飞过，多数帧仍为黑（`darkFrac >= pixelBarFrac`），不会把弹幕误判为画面；
 *    - 静态角标/小水印只占单行/单列的一小段宽度（`< 15%`），通过 `lineBarRatio >= 0.85f` 自动忽略；
 * 2. **单帧全黑门控**：淡入淡出、切场黑屏、纯黑加载页整帧跳过，不污染历史窗口；
 * 3. **单帧抗孤立弹幕兜底**：早期样本较少（< 4 帧）时也能通过“允许跳过 3 行以内孤立亮带”的扫描规则
 *    快速识别出明显黑边；
 * 4. **非对称滞后锁定（防抖 + 不裁画面）**：
 *    - 当真实画面扩大（黑边变小/消失）时仅需 2 次一致结果就立即放宽裁切，避免误裁有效画面；
 *    - 当黑边变大（需要更深缩放）时需更高置信度（至少 4 帧一致），避免暗场镜头引起画面乱跳。
 */
internal class AutoCropDetector(
    private val width: Int = SAMPLE_WIDTH,
    private val height: Int = SAMPLE_HEIGHT,
    private val windowSize: Int = DEFAULT_WINDOW_SIZE,
    private val darkLumaThreshold: Int = DARK_LUMA_THRESHOLD,
    /** 单像素在窗口内至少多少比例的有效帧为暗，才认为属于黑边底色（留出 45% 给密集滚动弹幕/字幕）。 */
    private val pixelBarFrac: Float = 0.55f,
    /** 一整行/一列中至少多少比例的像素属于黑边底色，才判定为黑边（留出 15% 给静态角标/台标）。 */
    private val lineBarRatio: Float = 0.85f,
    /** 最大单边裁切比例，避免极端画面裁成条状。 */
    private val maxEdgeFraction: Float = 0.38f,
) {
    data class Snapshot(
        /** 当前已稳定锁定并建议应用的裁切值。 */
        val crop: TvContentCrop,
        /** 已累计的有效（非纯黑过场）采样帧数。 */
        val validSamples: Int,
        /** 当前帧最新估计值（未经过滞后平滑，诊断用）。 */
        val rawEstimate: TvContentCrop?,
        /** 是否已达到稳定锁定置信度（通常在播放前 2–10 秒内达成）。 */
        val locked: Boolean,
        /** 本次更新是否导致 [crop] 发生了需要 UI 应用的变化。 */
        val changed: Boolean,
    )

    private val pixelCount = width * height
    /** 每帧仅保存 1 bit 的暗像素标记（Byte 0/1），16 帧 96×54 共 ~82KB，零额外 GC 压力。 */
    private val frames = Array(windowSize) { ByteArray(pixelCount) }
    private val darkCounts = IntArray(pixelCount)
    private var ringCursor = 0
    private var validCount = 0

    private var lockedCrop = TvContentCrop()
    private var isLocked = false
    private var lastRaw: TvContentCrop? = null

    private var pendingCrop: TvContentCrop? = null
    private var pendingStreak = 0

    fun reset() {
        for (f in frames) f.fill(0)
        darkCounts.fill(0)
        ringCursor = 0
        validCount = 0
        lockedCrop = TvContentCrop()
        isLocked = false
        lastRaw = null
        pendingCrop = null
        pendingStreak = 0
    }

    fun currentCrop(): TvContentCrop = lockedCrop
    fun validSampleCount(): Int = validCount
    fun isLocked(): Boolean = isLocked

    /**
     * 注入一帧灰度亮度数组（长度须为 `width * height`，范围 `0..255`）。
     */
    fun pushLumaFrame(luma: IntArray): Snapshot {
        require(luma.size == pixelCount) { "luma size ${luma.size} != $pixelCount" }

        // 1. 全黑/极暗过场门控：有效亮像素占比 < 22% 或平均亮度极低，跳过本帧不污染历史。
        var litCount = 0
        var lumaSum = 0L
        for (i in 0 until pixelCount) {
            val v = luma[i]
            lumaSum += v
            if (v > darkLumaThreshold) litCount++
        }
        val litRatio = litCount.toFloat() / pixelCount
        val meanLuma = lumaSum.toFloat() / pixelCount
        if (litRatio < MIN_FRAME_LIT_RATIO || meanLuma < MIN_FRAME_MEAN_LUMA) {
            return Snapshot(
                crop = lockedCrop,
                validSamples = validCount,
                rawEstimate = null,
                locked = isLocked,
                changed = false,
            )
        }

        // 2. 更新环形缓冲与像素级暗帧计数（O(W*H)，96x54 仅 5184 次整数操作）。
        val slot = frames[ringCursor]
        val replacingOld = validCount == windowSize
        for (i in 0 until pixelCount) {
            val oldDark = slot[i].toInt()
            val newDark = if (luma[i] <= darkLumaThreshold) 1 else 0
            if (replacingOld) {
                darkCounts[i] += (newDark - oldDark)
            } else {
                darkCounts[i] += newDark
            }
            slot[i] = newDark.toByte()
        }
        ringCursor = (ringCursor + 1) % windowSize
        if (validCount < windowSize) validCount++

        // 3. 计算抗弹幕/角标的边缘估计。
        val estimate = if (validCount >= MIN_TEMPORAL_FRAMES) {
            estimateTemporalCrop()
        } else {
            estimateSingleFrameDanmakuResistant(slot)
        }
        lastRaw = estimate

        if (estimate == null) {
            return Snapshot(
                crop = lockedCrop,
                validSamples = validCount,
                rawEstimate = null,
                locked = isLocked,
                changed = false,
            )
        }

        // 4. 非对称滞后锁定：放宽裁切响应快（防裁画面），加深裁切需高置信度（防暗场乱跳）。
        val changed = applyWithHysteresis(estimate)
        return Snapshot(
            crop = lockedCrop,
            validSamples = validCount,
            rawEstimate = estimate,
            locked = isLocked,
            changed = changed,
        )
    }

    /** 基于多帧像素级暗帧占比统计四边黑边（强抗弹幕、字幕、台标）。 */
    private fun estimateTemporalCrop(): TvContentCrop? {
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

        return scanEdges(
            isRowBar = ::isRowBar,
            isColBar = ::isColBar,
            // 允许跨过最多 3 行密集持续的弹幕/字幕带，只要其内侧重新出现连续纯黑带直到真正画面边缘。
            maxGapLines = 3,
        )
    }

    /** 早期单帧兜底（允许跳过 <=3 行孤立亮带，如一行横穿黑边的弹幕/字幕）。 */
    private fun estimateSingleFrameDanmakuResistant(darkMask: ByteArray): TvContentCrop? {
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

        return scanEdges(
            isRowBar = ::isRowBar,
            isColBar = ::isColBar,
            maxGapLines = 3,
        )
    }

    private fun scanEdges(
        isRowBar: (Int) -> Boolean,
        isColBar: (Int) -> Boolean,
        maxGapLines: Int,
    ): TvContentCrop? {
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

        val l = if (leftPx <= 1) 0f else leftPx.toFloat() / width
        val r = if (rightPx <= 1) 0f else rightPx.toFloat() / width
        val t = if (topPx <= 1) 0f else topPx.toFloat() / height
        val b = if (bottomPx <= 1) 0f else bottomPx.toFloat() / height
        return TvContentCrop(left = l, top = t, right = r, bottom = b)
    }

    private fun applyWithHysteresis(estimate: TvContentCrop): Boolean {
        val prev = lockedCrop
        val maxDiff = maxEdgeDiff(prev, estimate)

        // 首次锁定前需要 >= MIN_LOCK_SAMPLES 帧且连续稳定，保证在播放前 ~2–5 秒即可精准收敛。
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

        // 已锁定后若与当前值差异极小，直接视为稳定。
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

        // 若新候选使任意一边裁切变小（真实画面扩大），仅需 2 帧确认即快速放宽以防误裁有效画面；
        // 若只是加深裁切（黑边变宽），需 4 帧确认以防暗场波动。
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

    private fun maxEdgeDiff(a: TvContentCrop, b: TvContentCrop): Float = maxOf(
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
        /** 约 2% 边缘容差（96×54 上约 ±1.5px），过滤轻微编码振铃。 */
        private const val EDGE_TOLERANCE = 0.025f

        /** 从 Android Bitmap 提取灰度数组（供 TvPlayerScreen 使用）。 */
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
