package com.jzh.locoview.media.renderer

/**
 * 画面比例模式（需求 15.4：提供原始比例 / 适应屏幕 / 填充屏幕，**不得默认拉伸**）。
 */
enum class AspectRatioMode(val labelZh: String) {
    /** 原始比例：视频按自身宽高比，不做任何缩放（可能留边）。 */
    ORIGINAL("原始比例"),
    /** 适应屏幕：完整显示，四周留黑边（**默认**）。 */
    FIT("适应屏幕"),
    /** 填充屏幕：铺满屏幕，可能裁切边缘。 */
    FILL("填充屏幕");

    companion object {
        val DEFAULT = FIT
        fun fromName(name: String?): AspectRatioMode =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** 计算给定容器与视频尺寸下的显示区域（避免 UI 层重复推导）。 */
object AspectRatioCalc {
    data class Size(val width: Int, val height: Int)

    fun compute(
        containerWidth: Int,
        containerHeight: Int,
        videoWidth: Int,
        videoHeight: Int,
        mode: AspectRatioMode,
    ): Size {
        if (videoWidth <= 0 || videoHeight <= 0 || containerWidth <= 0 || containerHeight <= 0) {
            return Size(containerWidth, containerHeight)
        }
        return when (mode) {
            AspectRatioMode.FILL -> Size(containerWidth, containerHeight)
            AspectRatioMode.FIT, AspectRatioMode.ORIGINAL -> {
                val containerRatio = containerWidth.toDouble() / containerHeight
                val videoRatio = videoWidth.toDouble() / videoHeight
                if (videoRatio > containerRatio) {
                    // 视频更宽：以宽为准
                    val h = (containerWidth / videoRatio).toInt()
                    Size(containerWidth, h.coerceAtLeast(1))
                } else {
                    val w = (containerHeight * videoRatio).toInt()
                    Size(w.coerceAtLeast(1), containerHeight)
                }
            }
        }
    }
}
