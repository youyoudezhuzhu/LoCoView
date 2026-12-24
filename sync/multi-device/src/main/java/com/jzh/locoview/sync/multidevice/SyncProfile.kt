package com.jzh.locoview.sync.multidevice

/**
 * 三种同步模式（需求 12.5）。
 *
 * **必须真实改变缓冲、调度与同步策略**，不能只是三个名字。
 * 诊断面板展示的是"当前生效值"，所以用户在三种模式之间切换时能观察到数字变化。
 *
 * 当前实际生效的字段：[jitterBufferMs]（时钟信任门槛）、[videoLateDropMs]、
 * [videoResyncMs]、[audioBufferMs]（音频输出缓冲，直接决定端到端延迟）。
 * [sendQueueFrames] 属于共享者侧的发送队列，观看者无法影响对方，暂未接入；
 * [alignment] / [favorSlowest] / [audioRateCorrectionPercent] / [heartbeatMs]
 * 尚未接入，见 `docs/KNOWN_ISSUES.md`。
 */
enum class SyncMode(val labelZh: String) {
    /** 低延迟模式：缓冲最小，优先跟手，允许更多丢帧。 */
    REALTIME("低延迟"),

    /** 均衡模式（默认）：兼顾缓冲、延迟与多端同步。 */
    SYNC("均衡"),

    /** 大缓冲模式：蓄水池更大，抗网络波动、更少卡顿。 */
    STABLE("大缓冲");

    companion object {
        val DEFAULT = SYNC
        fun fromName(name: String?): SyncMode = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** 每种模式的完整参数集。改这里就是改行为。 */
data class SyncProfile(
    val mode: SyncMode,
    /** 接收侧抖动缓冲（毫秒）。越大越抗抖动，但延迟越高。 */
    val jitterBufferMs: Int,
    /** 视频"晚到"允许阈值（毫秒）：超过即丢弃该帧。 */
    val videoLateDropMs: Int,
    /** 视频重锚阈值（毫秒）：超过即请求关键帧/重置解码器。 */
    val videoResyncMs: Int,
    /** 音频输出缓冲目标深度（毫秒）；音频是主时钟，这个值会直接加到端到端延迟上。 */
    val audioBufferMs: Int,
    /** 音频速率消化能力（百分比）：0 表示不调速率。 */
    val audioRateCorrectionPercent: Int,
    /** 发送侧观看队列容量（帧）。 */
    val sendQueueFrames: Int,
    /** 控制通道心跳间隔（毫秒）。 */
    val heartbeatMs: Long,
    /** 多端对齐策略。 */
    val alignment: Alignment,
    /** 是否允许为最慢成员降低整体播放延迟。 */
    val favorSlowest: Boolean,
) {
    enum class Alignment {
        /** 最小等待：谁快谁播，不等待。 */
        MIN_WAIT,
        /** 中位对齐：多数人的节奏。 */
        MEDIAN,
        /** 最慢者对齐：所有人都等最慢的（最稳但延迟最高）。 */
        SLOWEST,
    }

    companion object {
        fun of(mode: SyncMode): SyncProfile = when (mode) {
            SyncMode.REALTIME -> SyncProfile(
                mode = mode,
                jitterBufferMs = 30,
                videoLateDropMs = 25,
                videoResyncMs = 250,
                audioBufferMs = 60,
                audioRateCorrectionPercent = 0,
                sendQueueFrames = 20,
                heartbeatMs = 5_000,
                alignment = Alignment.MIN_WAIT,
                favorSlowest = false,
            )
            SyncMode.SYNC -> SyncProfile(
                mode = mode,
                jitterBufferMs = 80,
                videoLateDropMs = 40,
                videoResyncMs = 400,
                audioBufferMs = 80,
                audioRateCorrectionPercent = 3,
                sendQueueFrames = 30,
                heartbeatMs = 10_000,
                alignment = Alignment.MEDIAN,
                favorSlowest = false,
            )
            SyncMode.STABLE -> SyncProfile(
                mode = mode,
                jitterBufferMs = 200,
                videoLateDropMs = 80,
                videoResyncMs = 800,
                audioBufferMs = 120,
                audioRateCorrectionPercent = 1,
                sendQueueFrames = 60,
                heartbeatMs = 15_000,
                alignment = Alignment.SLOWEST,
                favorSlowest = true,
            )
        }
    }
}
