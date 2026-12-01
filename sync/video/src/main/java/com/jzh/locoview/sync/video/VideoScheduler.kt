package com.jzh.locoview.sync.video

import com.jzh.locoview.core.common.MonotonicClock

/**
 * 视频渲染调度（以音频为主时钟）。
 *
 * 三种决策（对应需求 12.2）：
 * | 情况 | 决策 | 理由 |
 * |---|---|---|
 * | 视频帧时间 > 音频时间（视频提前） | [Decision.WAIT] | 等音频走到该帧；不能提前显示（会造成"画面先到"） |
 * | 视频落后 0 < late ≤ [maxLateMs] | [Decision.RENDER_NOW]（可微调节奏） | 小幅落后正常，立刻渲染追上 |
 * | 视频落后 > [maxLateMs] | [Decision.DROP] | 严重落后：丢弃过期帧；连续丢弃过多则 [Decision.RESYNC] 回关键帧 |
 *
 * 为什么阈值这么定：
 * - [maxLateMs] 默认 40ms ≈ 1 帧@25fps / 2.4 帧@60fps。超过一帧的落后
 *   再渲染出来就是"视觉滞后"，不如丢弃——实时场景宁可少一帧也不要越来越慢。
 * - [resyncThresholdMs] 默认 400ms：到这个程度已经不是抖动而是真失步，
 *   继续丢帧会让解码依赖链断裂（P 帧依赖丢掉的参考帧），必须重锚。
 *
 * 重锚后有一个 [RESYNC_COOLDOWN_MS] 的冷却期：期间落后帧一律立即呈现。
 * 没有冷却期的话，链路本身慢了几百毫秒时每一帧都会再次触发重锚，
 * 结果是一直重置解码器、画面永远出不来。冷却期让画面先恢复，再由上层
 * 的重锚逻辑去消除积压。
 */
class VideoScheduler(
    private val clock: MonotonicClock,
    private val maxLateMs: Long = 40,
    private val resyncThresholdMs: Long = 400,
    /** 连续丢弃多少帧后判定需要重锚。 */
    private val maxConsecutiveDrops: Int = 12,
) {
    enum class Decision {
        /** 等（视频提前）。 */
        WAIT,
        /** 立即渲染。 */
        RENDER_NOW,
        /** 丢弃这一帧（落后太多）。 */
        DROP,
        /** 严重失步：请求重锚（回关键帧/重置）。 */
        RESYNC,
    }

    data class Result(
        val decision: Decision,
        /** 视频相对音频的偏差，毫秒，正=视频提前，负=视频落后。 */
        val deltaMs: Long,
        /** 建议的等待时长（仅 WAIT 时有意义）。 */
        val waitMs: Long,
        val consecutiveDrops: Int,
    )

    private var consecutiveDrops = 0
    private var stats = Stats()
    /** 重锚冷却期截止时刻（毫秒）；期间不再丢弃/重锚。 */
    private var resyncCooldownUntilMs = 0L

    data class Stats(
        val rendered: Long = 0,
        val dropped: Long = 0,
        val resyncs: Long = 0,
        val waitedMs: Long = 0,
    )

    /**
     * @param frameMediaNs 帧的媒体时间（来自发送方采集时间戳，已换算到本地时间轴）
     * @param audioMediaNs 当前音频播放到的媒体时间
     */
    @Synchronized
    fun decide(frameMediaNs: Long, audioMediaNs: Long): Result {
        val deltaMs = (frameMediaNs - audioMediaNs) / 1_000_000
        if (deltaMs > 0) {
            // 视频提前：等到该帧的时刻
            stats = stats.copy(waitedMs = stats.waitedMs + deltaMs)
            consecutiveDrops = 0
            return Result(Decision.WAIT, deltaMs, deltaMs, consecutiveDrops)
        }
        val lateMs = -deltaMs
        if (lateMs <= maxLateMs || clock.millis() < resyncCooldownUntilMs) {
            // 冷却期内：宁可画面比声音晚一点，也不要一直不显示。
            consecutiveDrops = 0
            stats = stats.copy(rendered = stats.rendered + 1)
            return Result(Decision.RENDER_NOW, deltaMs, 0, consecutiveDrops)
        }
        consecutiveDrops++
        if (lateMs > resyncThresholdMs || consecutiveDrops > maxConsecutiveDrops) {
            stats = stats.copy(resyncs = stats.resyncs + 1, dropped = stats.dropped + 1)
            consecutiveDrops = 0
            resyncCooldownUntilMs = clock.millis() + RESYNC_COOLDOWN_MS
            return Result(Decision.RESYNC, deltaMs, 0, consecutiveDrops)
        }
        stats = stats.copy(dropped = stats.dropped + 1)
        return Result(Decision.DROP, deltaMs, 0, consecutiveDrops)
    }

    @Synchronized
    fun stats(): Stats = stats

    @Synchronized
    fun reset() {
        consecutiveDrops = 0
        resyncCooldownUntilMs = 0
        stats = Stats()
    }

    private companion object {
        /** 重锚后的冷却期：这段时间内落后帧直接呈现，避免无限重置。 */
        const val RESYNC_COOLDOWN_MS = 3_000L
    }
}
