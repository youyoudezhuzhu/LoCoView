package com.jzh.locoview.media.transport

/**
 * 分片 → 帧 的重组缓冲。
 *
 * 策略（面向"实时优先，不追求完整"）：
 * - 同一 [MediaEnvelope.Header.frameId] 的分片收进一个槽位；
 * - 槽位有 TTL（默认 200ms）：实时场景下，一帧超过 200ms 还没齐，
 *   等它已经没有意义——播放调度早就过了它的显示时刻；
 * - 只保留最近的 [maxInFlight] 帧，避免乱序/重放导致的无限增长；
 * - 收齐即交付，收不齐则到期丢弃并计入 [stats]（供诊断使用）。
 *
 * **不按 frameId 提前丢弃**：同一帧的分片可能与后续帧的分片交错到达
 * （关键帧分片最多、常常最后收齐）。如果在看到更大的 frameId 后就丢掉旧帧的
 * 分片，关键帧会永远收不齐，画面只能等下一个 IDR。内存由 TTL 与在飞帧上限
 * 约束，顺序由 [FrameOrderer] 恢复。
 */
class Reassembler(
    private val maxInFlight: Int = 24,
    private val ttlNanos: Long = 200_000_000L,
) {
    class Frame(
        val track: Int,
        val frameId: Long,
        val captureNanos: Long,
        val keyFrame: Boolean,
        val config: Boolean,
        val discontinuity: Boolean,
        val payload: ByteArray,
    )

    data class Stats(
        val deliveredFrames: Long = 0,
        val droppedIncomplete: Long = 0,
        val duplicateFragments: Long = 0,
        val reorderedFragments: Long = 0,
    )

    private class Slot(
        val header: MediaEnvelope.Header,
        val parts: Array<ByteArray?>,
        var received: Int = 0,
        val createdAtNanos: Long,
    ) {
        var lastSeq: Int = -1
    }

    private val slots = object : LinkedHashMap<Long, Slot>(maxInFlight, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Slot>?): Boolean =
            size > maxInFlight
    }

    private var stats = Stats()

    /**
     * @param nowNanos 当前单调纳秒（用于 TTL 与乱序统计），由调用方注入便于测试
     * @return 收齐的帧；未收齐返回 null
     */
    @Synchronized
    fun onPacket(parsed: MediaEnvelope.Parsed, nowNanos: Long): Frame? {
        val h = parsed.header
        val slot = slots.getOrPut(h.frameId) {
            Slot(h, arrayOfNulls(h.fragCount), 0, nowNanos)
        }
        if (slot.header.fragCount != h.fragCount) {
            // 分片数不一致：协议错误，丢弃该槽
            slots.remove(h.frameId)
            return null
        }
        if (slot.parts[h.fragIndex] != null) {
            stats = stats.copy(duplicateFragments = stats.duplicateFragments + 1)
            return null
        }
        if (h.seq != ((slot.lastSeq + 1) and 0xFFFF) && slot.lastSeq >= 0) {
            stats = stats.copy(reorderedFragments = stats.reorderedFragments + 1)
        }
        slot.lastSeq = h.seq
        slot.parts[h.fragIndex] = parsed.payload
        slot.received++

        if (slot.received == slot.header.fragCount) {
            slots.remove(h.frameId)
            val total = slot.parts.sumOf { it?.size ?: 0 }
            val buf = ByteArray(total)
            var off = 0
            for (p in slot.parts) {
                val part = p ?: continue
                System.arraycopy(part, 0, buf, off, part.size)
                off += part.size
            }
            stats = stats.copy(deliveredFrames = stats.deliveredFrames + 1)
            return Frame(
                track = slot.header.track,
                frameId = slot.header.frameId,
                captureNanos = slot.header.captureNanos,
                keyFrame = slot.header.isKeyFrame,
                config = slot.header.isConfig,
                discontinuity = slot.header.isDiscontinuity,
                payload = buf,
            )
        }
        return null
    }

    /** 定期调用：清理超时未收齐的槽位（实时场景不等重传，直接丢）。 */
    @Synchronized
    fun evictExpired(nowNanos: Long): Int {
        val it = slots.entries.iterator()
        var evicted = 0
        while (it.hasNext()) {
            val e = it.next()
            if (nowNanos - e.value.createdAtNanos > ttlNanos) {
                it.remove()
                evicted++
                stats = stats.copy(droppedIncomplete = stats.droppedIncomplete + 1)
            }
        }
        return evicted
    }

    @Synchronized
    fun stats(): Stats = stats

    @Synchronized
    fun reset() {
        slots.clear()
        stats = Stats()
    }
}
