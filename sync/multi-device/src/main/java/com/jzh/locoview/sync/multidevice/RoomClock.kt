package com.jzh.locoview.sync.multidevice

import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.sync.clock.ClockSync

/**
 * 房间媒体时钟（多端同步的核心映射）。
 *
 * 定义：房间时间轴 = **共享者的单调时钟**。每一帧携带 `captureNanos`（共享者时钟），
 * 观看者要回答的问题是"这个 captureNanos 应该在我本地的哪个时刻呈现"。
 *
 * ```
 * localTargetNanos = captureNanos - offsetNanos - driftCorrection
 * ```
 * 其中 offset 来自 [ClockSync]（viewer 与 host 的四时间戳测量），
 * drift 是 offset 随时间的线性变化。
 *
 * 注意这里**不包含渲染延迟补偿**：解码/显示管线延迟由 V26（待真机验证）单独测量，
 * 第一阶段不把它揉进时间轴（否则会掩盖问题）。
 */
class RoomClock(
    private val clock: MonotonicClock,
    private val clockSync: ClockSync,
    private val profile: SyncProfile,
) {
    data class Mapping(
        val offsetNanos: Long,
        val rttNanos: Long,
        val driftPpm: Double,
        val uncertaintyNanos: Long,
        /** 当前映射是否可信；false 时调用方必须退化为"只用本地时钟"。 */
        val trusted: Boolean,
    )

    private data class Snapshot(
        val mapping: Mapping,
        val anchorAtMs: Long,
    )

    @Volatile
    private var snapshot = Snapshot(
        mapping = Mapping(0, 0, 0.0, Long.MAX_VALUE, false),
        anchorAtMs = 0L,
    )

    /** 周期性刷新（建议每 2s 调一次）。 */
    fun refresh() {
        val est = clockSync.estimate()
        val m = Mapping(
            offsetNanos = est.offsetNanos,
            rttNanos = est.rttNanos,
            driftPpm = est.driftPpm,
            uncertaintyNanos = est.uncertaintyNanos,
            // 信任门槛：RTT 必须小于当前模式的抖动缓冲，否则时钟估计本身就没意义
            trusted = est.valid && est.rttNanos / 1_000_000 <= profile.jitterBufferMs * 2,
        )
        val anchor = if (est.anchorAtMs > 0L) est.anchorAtMs else clock.millis()
        snapshot = Snapshot(m, anchor)
    }

    fun mapping(): Mapping = snapshot.mapping

    /**
     * 把"共享者的采集时刻"换算成本地应呈现时刻。
     *
     * 若时钟未同步（trusted=false），退化为"立即播放"（返回当前本地时间），
     * 这是有意的降级：宁可不同步，也不要按错误偏移调度导致画面乱跳。
     */
    fun toLocalPresentationNanos(captureNanos: Long): Long {
        val snap = snapshot
        val m = snap.mapping
        if (!m.trusted) return clock.nanos()
        val driftNanos = if (m.driftPpm == 0.0) 0L else {
            val sinceMs = (clock.millis() - snap.anchorAtMs).coerceAtLeast(0L)
            (sinceMs * m.driftPpm).toLong()
        }
        return captureNanos - m.offsetNanos - driftNanos
    }

    /** 本地时刻 → 共享者时刻（用于诊断"我现在落后多少"）。 */
    fun toRemoteNanos(localNanos: Long): Long = localNanos + snapshot.mapping.offsetNanos

    /** 当前估计端到端偏移（毫秒），用于 UI 诊断显示。 */
    fun currentOffsetMs(): Double = snapshot.mapping.offsetNanos / 1_000_000.0

    val isTrusted: Boolean get() = snapshot.mapping.trusted
}
