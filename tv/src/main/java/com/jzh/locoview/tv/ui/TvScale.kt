package com.jzh.locoview.tv.ui

import android.graphics.Bitmap

/**
 * TV 端画幅模式（与手机端 VideoScaleMode 完全对齐）。
 */
internal enum class TvScaleMode(val label: String, val hint: String) {
    FIT("适应", "保持原始比例完整显示"),
    AUTO_CROP("去黑边", "播放中自动持续识别并去除内嵌黑边（过滤弹幕/角标，不裁有效画面）"),
    CROP("裁剪", "保持比例铺满屏幕，超出部分裁掉"),
    STRETCH("拉伸", "宽高严格贴合屏幕四边，无黑边");

    companion object {
        fun fromName(raw: String?): TvScaleMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: FIT
    }
}

/** 检测到的有效画面四边黑边占比（各边 0f..0.38f）。 */
internal data class TvContentCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
) {
    fun hasAnyBar(): Boolean = left > 0.015f || top > 0.015f || right > 0.015f || bottom > 0.015f

    fun summaryText(): String {
        if (!hasAnyBar()) return "未检测到内嵌黑边"
        val parts = ArrayList<String>(4)
        if (top > 0.015f) parts += "上 ${(top * 100).toInt()}%"
        if (bottom > 0.015f) parts += "下 ${(bottom * 100).toInt()}%"
        if (left > 0.015f) parts += "左 ${(left * 100).toInt()}%"
        if (right > 0.015f) parts += "右 ${(right * 100).toInt()}%"
        return parts.joinToString(" · ")
    }
}

/** 统一倍率档位（百分比），可叠加在任意画幅模式上。 */
internal val TV_ZOOM_PRESETS = listOf(100, 110, 125, 140, 160, 180, 200)

internal data class TvSurfaceSize(
    val widthDp: Float,
    val heightDp: Float,
    val offsetXDp: Float = 0f,
    val offsetYDp: Float = 0f,
)

/**
 * 扫描低分辨率缩略图（如 96x54）四边的纯黑/近黑像素行与列，定位录屏内嵌黑边。
 *
 * 与手机端算法完全一致；若有效区域小于 30%（例如纯黑转场画面），返回 null 避免暗场误裁。
 */
internal fun detectTvBlackBars(bitmap: Bitmap): TvContentCrop? {
    val w = bitmap.width
    val h = bitmap.height
    if (w < 16 || h < 16) return null
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

    fun isDark(px: Int): Boolean {
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        val luma = (77 * r + 150 * g + 29 * b) ushr 8
        return luma <= 20
    }

    fun isRowBlack(y: Int): Boolean {
        val rowOff = y * w
        var dark = 0
        for (x in 0 until w) if (isDark(pixels[rowOff + x])) dark++
        return dark >= (w * 92) / 100
    }

    fun isColBlack(x: Int): Boolean {
        var dark = 0
        for (y in 0 until h) if (isDark(pixels[y * w + x])) dark++
        return dark >= (h * 92) / 100
    }

    val maxTop = (h * 0.38f).toInt()
    val maxSide = (w * 0.38f).toInt()
    var topPx = 0
    while (topPx < maxTop && isRowBlack(topPx)) topPx++
    var bottomPx = 0
    while (bottomPx < maxTop && isRowBlack(h - 1 - bottomPx)) bottomPx++
    var leftPx = 0
    while (leftPx < maxSide && isColBlack(leftPx)) leftPx++
    var rightPx = 0
    while (rightPx < maxSide && isColBlack(w - 1 - rightPx)) rightPx++

    val contentW = (w - leftPx - rightPx).toFloat() / w
    val contentH = (h - topPx - bottomPx).toFloat() / h
    if (contentW < 0.30f || contentH < 0.30f) return null

    val l = if (leftPx <= 1) 0f else leftPx.toFloat() / w
    val r = if (rightPx <= 1) 0f else rightPx.toFloat() / w
    val t = if (topPx <= 1) 0f else topPx.toFloat() / h
    val b = if (bottomPx <= 1) 0f else bottomPx.toFloat() / h
    return TvContentCrop(left = l, top = t, right = r, bottom = b)
}

/**
 * 计算 SurfaceView 需要占据的尺寸与居中偏移（dp），由外层容器 `clipToBounds` 负责裁切。
 *
 * 不能使用 `Modifier.size`：它会被父容器的最大约束夹住，导致"裁剪/放大/去黑边"永远不起作用。
 */
internal fun computeTvSurfaceSize(
    videoAspect: Float,
    viewWidthDp: Float,
    viewHeightDp: Float,
    mode: TvScaleMode,
    zoomPercent: Int,
    crop: TvContentCrop = TvContentCrop(),
    maxScreenFactor: Float = 2.5f,
): TvSurfaceSize {
    if (viewWidthDp <= 0f || viewHeightDp <= 0f) return TvSurfaceSize(0f, 0f)

    val aspect = videoAspect.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f)
    val zoom = (zoomPercent.coerceIn(100, 200) / 100f)
    val viewAspect = viewWidthDp / viewHeightDp

    var w: Float
    var h: Float
    when (mode) {
        TvScaleMode.FIT -> {
            if (viewAspect > aspect) {
                h = viewHeightDp
                w = viewHeightDp * aspect
            } else {
                w = viewWidthDp
                h = viewWidthDp / aspect
            }
        }
        TvScaleMode.CROP -> {
            if (viewAspect > aspect) {
                w = viewWidthDp
                h = viewWidthDp / aspect
            } else {
                h = viewHeightDp
                w = viewHeightDp * aspect
            }
        }
        TvScaleMode.STRETCH -> {
            w = viewWidthDp
            h = viewHeightDp
        }
        TvScaleMode.AUTO_CROP -> {
            val cw = (1f - crop.left - crop.right).coerceIn(0.30f, 1f)
            val ch = (1f - crop.top - crop.bottom).coerceIn(0.30f, 1f)
            val contentAspect = aspect * (cw / ch)
            if (viewAspect > contentAspect) {
                h = viewHeightDp / ch
                w = h * aspect
            } else {
                w = viewWidthDp / cw
                h = w / aspect
            }
        }
    }

    w *= zoom
    h *= zoom

    // 防止 4K 电视上生成过大的硬件图层（同时保持宽高比，拉伸模式按自身比例缩）。
    val maxW = viewWidthDp * maxScreenFactor
    val maxH = viewHeightDp * maxScreenFactor
    if (w > maxW || h > maxH) {
        val k = minOf(maxW / w, maxH / h).coerceIn(0f, 1f)
        w *= k
        h *= k
    }

    val offsetX = if (mode == TvScaleMode.AUTO_CROP) {
        val cx = (crop.left + (1f - crop.right)) / 2f
        (0.5f - cx) * w
    } else 0f
    val offsetY = if (mode == TvScaleMode.AUTO_CROP) {
        val cy = (crop.top + (1f - crop.bottom)) / 2f
        (0.5f - cy) * h
    } else 0f

    return TvSurfaceSize(w, h, offsetX, offsetY)
}
