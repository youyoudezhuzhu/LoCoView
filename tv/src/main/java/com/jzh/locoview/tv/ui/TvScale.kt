package com.jzh.locoview.tv.ui

/**
 * TV 端画幅策略。
 *
 * 三种模式都**不改变视频宽高比**，只改变"以哪条边为基准铺满"以及额外的统一倍率：
 * - [FIT_WIDTH]：左右贴边，视频可能上下超出（裁掉）或留上下黑边；
 * - [FIT_HEIGHT]：上下贴边，视频可能左右超出（裁掉）或留左右黑边；
 * - [FREE]：完整画面（contain）为 100%，再按倍率自由缩放，用于手动处理黑边。
 */
internal enum class TvScaleMode(val label: String, val hint: String) {
    FIT_WIDTH("左右贴边", "铺满左右，上下多余部分裁掉"),
    FIT_HEIGHT("上下贴边", "铺满上下，左右多余部分裁掉"),
    FREE("自由缩放", "完整画面为 100%，按倍率缩放"),
}

/** 统一倍率档位（百分比）。贴边模式也可以叠加倍率，100% 即刚好贴边。 */
internal val TV_ZOOM_PRESETS = listOf(100, 110, 125, 140, 160, 180, 200)

internal data class TvSurfaceSize(val widthDp: Float, val heightDp: Float)

/**
 * 计算 SurfaceView 需要占据的尺寸（dp），由外层容器负责裁切。
 *
 * 不能使用 `Modifier.size`：它会被父容器的最大约束夹住，导致"裁剪/放大"永远不起作用。
 * 调用方必须用 `Modifier.requiredSize`，让 SurfaceView 可以大于屏幕，再靠父容器
 * `clipToBounds` 只显示屏幕内的部分。
 *
 * @param videoAspect 视频宽 / 高
 * @param viewWidthDp 屏幕可用宽（dp）
 * @param viewHeightDp 屏幕可用高（dp）
 * @param mode 画幅模式
 * @param zoomPercent 统一倍率，范围 [100, 200]
 * @param maxScreenFactor 单个方向最多放大到屏幕的多少倍（防止 4K 电视上生成超大图层）
 */
internal fun computeTvSurfaceSize(
    videoAspect: Float,
    viewWidthDp: Float,
    viewHeightDp: Float,
    mode: TvScaleMode,
    zoomPercent: Int,
    maxScreenFactor: Float = 2f,
): TvSurfaceSize {
    if (viewWidthDp <= 0f || viewHeightDp <= 0f) return TvSurfaceSize(0f, 0f)

    val aspect = videoAspect.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f)
    val zoom = (zoomPercent.coerceIn(100, 200) / 100f)
    val viewAspect = viewWidthDp / viewHeightDp

    var w: Float
    var h: Float
    when (mode) {
        TvScaleMode.FIT_WIDTH -> {
            w = viewWidthDp
            h = viewWidthDp / aspect
        }
        TvScaleMode.FIT_HEIGHT -> {
            h = viewHeightDp
            w = viewHeightDp * aspect
        }
        TvScaleMode.FREE -> {
            // 完整画面（contain）作为 100%。
            if (viewAspect > aspect) {
                h = viewHeightDp
                w = viewHeightDp * aspect
            } else {
                w = viewWidthDp
                h = viewWidthDp / aspect
            }
        }
    }

    w *= zoom
    h *= zoom

    // 统一缩放，保持宽高比；贴边模式在极端画幅 + 高倍率下也不会生成超大图层。
    val maxW = viewWidthDp * maxScreenFactor
    val maxH = viewHeightDp * maxScreenFactor
    if (w > maxW || h > maxH) {
        val k = minOf(maxW / w, maxH / h).coerceIn(0f, 1f)
        w *= k
        h *= k
    }
    return TvSurfaceSize(w, h)
}
