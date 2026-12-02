package com.jzh.locoview.media.source

import com.jzh.locoview.core.model.SourceConfig

/**
 * 屏幕旋转后的编码目标尺寸。
 *
 * - 原画（target 为 0×0）继续按当前屏幕尺寸协商；
 * - 固定档位保持短边/长边不变，只跟随横竖屏交换，例如 1080P 竖屏为 1080×1920。
 */
internal object RotationSizing {
    fun target(
        config: SourceConfig,
        screenWidth: Int,
        screenHeight: Int,
    ): Pair<Int, Int> {
        if (config.targetWidth <= 0 || config.targetHeight <= 0) return 0 to 0
        val short = minOf(config.targetWidth, config.targetHeight)
        val long = maxOf(config.targetWidth, config.targetHeight)
        return if (screenHeight > screenWidth) short to long else long to short
    }
}
