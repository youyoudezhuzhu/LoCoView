package com.jzh.locoview.media.encoder

import kotlin.math.roundToInt

/**
 * 共享者侧的动态画质调节器（纯逻辑，不依赖 Android）。
 *
 * 输入是 [MediaSender] 给每个观看者的累计计数（已发送 / 已丢弃），
 * 输出三种决策之一：
 * - [Decision.Keep]：不动；
 * - [Decision.Bitrate]：只调码率（编码器运行中即可生效，不中断画面）；
 * - [Decision.Resolution]：降分辨率（必须重建编码器与 VirtualDisplay）。
 *
 * 为什么看"丢弃比"而不是 RTT/丢包率：
 * - UDP 媒体没有重传，发送端能看到的最直接拥塞信号就是自己的发送队列丢弃；
 * - 丢包率需要接收端回报，而观看端在解复用/解码前无法区分"网络丢包"与
 *   "这个包本来就不属于我"，做可靠统计要额外协议，收益不成正比。
 *
 * 调节策略是"慢降快升"的反面——**降得快、升得慢**：
 * - 连续 [Config.degradeStreak] 个采样周期丢弃比超过阈值才降，但每次降一档；
 * - 恢复需要连续 [Config.recoverStreak] 个周期低于阈值，避免在临界点抖动；
 * - 任何变更后 [Config.cooldownMs] 内不再变更（编码器重建有成本）。
 *
 * 分辨率只降不升：一次共享中途反复重建 VirtualDisplay 会打断观看者，
 * 而"降下去之后网络变好"在局域网里通常意味着用户已经靠近路由器，
 * 码率恢复已经足够；要更高分辨率请停止后重新开始共享。
 */
class AdaptiveQuality(private val config: Config = Config()) {

    data class Config(
        /** 丢弃比超过此值视为拥塞。 */
        val degradeDropRatio: Double = 0.05,
        /** 丢弃比低于此值视为健康。 */
        val recoverDropRatio: Double = 0.01,
        val degradeStreak: Int = 2,
        val recoverStreak: Int = 4,
        val cooldownMs: Long = 5_000,
        val minBitrateBps: Int = 1_500_000,
        val bitrateDownFactor: Double = 0.75,
        val bitrateUpFactor: Double = 1.15,
        /** 一个采样周期内至少要有这么多帧才做判断，避免小样本误判。 */
        val minSampleFrames: Long = 60,
        /** 降到这个高度就停止降分辨率。 */
        val fallbackHeight: Int = 720,
        /**
         * 是否允许自动降分辨率。
         *
         * 产品默认关闭：分辨率变化会让所有观看端重建解码器（电视芯片尤其慢），
         * 用户也会觉得"画面自己在跳"。弱网只降码率；分辨率由用户显式选择/旋转决定。
         */
        val allowResolutionDegrade: Boolean = true,
    )

    /** 当前生效的编码参数；[maxBitrateBps] 是恢复时的上限。 */
    data class Settings(
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrateBps: Int,
        val maxBitrateBps: Int,
    )

    /** 某个观看者的累计计数（直接来自 MediaSender.ViewerStat）。 */
    data class Sample(val sent: Long, val dropped: Long)

    sealed interface Decision {
        data object Keep : Decision
        data class Bitrate(val bitrateBps: Int) : Decision
        data class Resolution(val settings: Settings) : Decision
    }

    private val previous = HashMap<String, Sample>()
    private var degradeStreak = 0
    private var recoverStreak = 0
    private var lastChangeMs: Long? = null

    /**
     * 喂一个采样周期的数据。
     *
     * @param nowMs 单调时钟毫秒（调用方保证单调）
     * @param samples 观看者 id → 累计计数；新出现的观看者第一次只记录不判断
     */
    @Synchronized
    fun update(nowMs: Long, settings: Settings, samples: Map<String, Sample>): Decision {
        previous.keys.retainAll(samples.keys)
        var sentDelta = 0L
        var droppedDelta = 0L
        var observed = 0
        for ((id, sample) in samples) {
            val prev = previous.put(id, sample)
            if (prev == null) continue // 新观看者：没有基线，跳过这一轮
            val sent = (sample.sent - prev.sent).coerceAtLeast(0)
            val dropped = (sample.dropped - prev.dropped).coerceAtLeast(0)
            if (sent + dropped == 0L) continue
            sentDelta += sent
            droppedDelta += dropped
            observed++
        }
        val total = sentDelta + droppedDelta
        if (observed == 0 || total < config.minSampleFrames) return Decision.Keep

        val dropRatio = droppedDelta.toDouble() / total
        val sinceChange = lastChangeMs?.let { nowMs - it } ?: Long.MAX_VALUE

        return when {
            dropRatio > config.degradeDropRatio -> {
                recoverStreak = 0
                degradeStreak++
                if (degradeStreak < config.degradeStreak || sinceChange < config.cooldownMs) {
                    Decision.Keep
                } else {
                    degradeStreak = 0
                    degrade(settings, nowMs)
                }
            }
            dropRatio < config.recoverDropRatio -> {
                degradeStreak = 0
                recoverStreak++
                if (recoverStreak < config.recoverStreak || sinceChange < config.cooldownMs) {
                    Decision.Keep
                } else {
                    recoverStreak = 0
                    recover(settings, nowMs)
                }
            }
            else -> {
                degradeStreak = 0
                recoverStreak = 0
                Decision.Keep
            }
        }
    }

    private fun degrade(settings: Settings, nowMs: Long): Decision {
        val stepped = (settings.bitrateBps * config.bitrateDownFactor).roundToInt()
        val newBitrate = maxOf(config.minBitrateBps, stepped)
        if (newBitrate < settings.bitrateBps) {
            lastChangeMs = nowMs
            return Decision.Bitrate(newBitrate)
        }
        if (!config.allowResolutionDegrade) return Decision.Keep
        val shortSide = minOf(settings.width, settings.height)
        if (shortSide > config.fallbackHeight && settings.width > 0 && settings.height > 0) {
            val scale = config.fallbackHeight.toDouble() / shortSide.toDouble()
            val newW = (((settings.width * scale).roundToInt()) / 2 * 2).coerceAtLeast(16)
            val newH = (((settings.height * scale).roundToInt()) / 2 * 2).coerceAtLeast(16)
            lastChangeMs = nowMs
            return Decision.Resolution(
                settings.copy(
                    width = newW,
                    height = newH,
                    bitrateBps = newBitrate,
                )
            )
        }
        return Decision.Keep
    }

    private fun recover(settings: Settings, nowMs: Long): Decision {
        if (settings.bitrateBps >= settings.maxBitrateBps) return Decision.Keep
        val stepped = (settings.bitrateBps * config.bitrateUpFactor).roundToInt()
        val newBitrate = minOf(settings.maxBitrateBps, maxOf(stepped, settings.bitrateBps + 1))
        lastChangeMs = nowMs
        return Decision.Bitrate(newBitrate)
    }

    /** 停止共享或重新开始共享时清空历史，避免旧观看者的计数污染新会话。 */
    @Synchronized
    fun reset() {
        previous.clear()
        degradeStreak = 0
        recoverStreak = 0
        lastChangeMs = null
    }
}
