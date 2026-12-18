package com.jzh.locoview.sync.video

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 纯函数显示模式选择器：为目标视频帧率挑选最不容易引起 judder / TV MEMC 补帧抖动的刷新率模式。
 *
 * 优先级：
 * 1. 保持当前分辨率（避免无谓切分辨率导致电视黑屏闪烁）；
 * 2. 精确匹配源帧率（容差 ±0.5Hz，如 60fps→60/59.94Hz、50fps→50Hz）；
 * 3. 源帧率的整数倍（如 30fps→60Hz/120Hz、25fps→50Hz/100Hz、60fps→120Hz），
 *    在同为整数倍时优先最低足够倍频（减少电视端不必要的倍频与功耗，30fps→60Hz 优于 120Hz）；
 * 4. 其余模式下选择对源帧率余数最小、且 >= 源帧率的刷新率。
 */
object DisplayModeSelector {

    data class ModeCandidate(
        val modeId: Int,
        val width: Int,
        val height: Int,
        val refreshRateHz: Float,
    )

    fun selectBestMode(
        modes: List<ModeCandidate>,
        currentWidth: Int,
        currentHeight: Int,
        targetFps: Int,
    ): ModeCandidate? {
        if (modes.isEmpty() || targetFps !in 15..240) return null
        val sameRes = modes.filter {
            it.width == currentWidth && it.height == currentHeight &&
                it.refreshRateHz.isFinite() && it.refreshRateHz in 24f..240f
        }
        val pool = sameRes.ifEmpty {
            modes.filter { it.refreshRateHz.isFinite() && it.refreshRateHz in 24f..240f }
        }
        if (pool.isEmpty()) return null

        val target = targetFps.toFloat()

        // 1. 精确匹配（允许 NTSC 59.94 / 29.97 误差）
        pool.filter { abs(it.refreshRateHz - target) <= 0.6f }
            .minByOrNull { abs(it.refreshRateHz - target) }
            ?.let { return it }

        // 2. 精确整数倍（如 30fps -> 60Hz, 25fps -> 50Hz, 60fps -> 120Hz）
        val integerMultiples = pool.filter { mode ->
            val ratio = mode.refreshRateHz / target
            val rounded = ratio.roundToInt()
            rounded in 2..4 && abs(ratio - rounded) <= 0.03f
        }
        if (integerMultiples.isNotEmpty()) {
            // 优先最小整数倍，其次误差最小
            return integerMultiples.minWithOrNull(
                compareBy<ModeCandidate> { (it.refreshRateHz / target).roundToInt() }
                    .thenBy { abs(it.refreshRateHz / target - (it.refreshRateHz / target).roundToInt()) },
            )
        }

        // 3. 退而求其次：不低于目标帧率且最接近整数倍
        val aboveOrEqual = pool.filter { it.refreshRateHz >= target - 0.6f }
        val fallbackPool = aboveOrEqual.ifEmpty { pool }
        return fallbackPool.minByOrNull { mode ->
            val ratio = mode.refreshRateHz / target
            val nearest = ratio.roundToInt().coerceAtLeast(1)
            abs(ratio - nearest)
        }
    }
}
