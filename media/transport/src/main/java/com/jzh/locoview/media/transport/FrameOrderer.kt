package com.jzh.locoview.media.transport

import java.util.TreeMap

/**
 * 按 `frameId` 恢复视频帧的发送顺序。
 *
 * 为什么需要它：UDP 分片让"帧收齐"的顺序不等于"帧发出的"顺序。关键帧通常被拆成
 * 几十个分片，后一个小的 P 帧很可能先收齐。如果直接按收齐顺序送进解码器，
 * P 帧会先于它的参考帧解码，画面出现花屏、拖影，而且这种错误会沿参考链一直
 * 传播到下一个 IDR。
 *
 * 策略（面向实时，不做无限等待）：
 * - 顺序到达的帧立即交付，**不增加延迟**；
 * - 出现空洞时最多等 [maxWaitMs]；超时则跳过缺失帧并把 [Output.gap] 置位，
 *   由上层请求关键帧；
 * - 关键帧/配置帧不依赖前面的帧，**无条件交付**并成为新的顺序基准——
 *   否则它分片多、收齐得晚，会被当成"老帧"丢掉，等 IDR 的码流就永远起不来；
 * - 缓冲超过 [maxBuffered] 帧说明缺的不止一帧，直接清空并报 gap。
 *
 * 只在收发线程上调用，不需要额外定时器：下一个包到达就会把超时的空洞冲掉。
 */
class FrameOrderer(
    @Volatile var maxWaitMs: Long = 30,
    private val maxBuffered: Int = 8,
) {
    class Output(
        val frames: List<Reassembler.Frame> = emptyList(),
        /** 跳过了缺失帧，画面参考链已断，上层应请求关键帧并等 IDR。 */
        val gap: Boolean = false,
    )

    private class Entry(val frame: Reassembler.Frame, val arrivalMs: Long)

    private val pending = TreeMap<Long, Entry>()
    private var nextId: Long? = null
    /** 已交付过的最大 frameId：迟到的关键帧不能把顺序基准拉回到它之前。 */
    private var deliveredMax: Long? = null

    @Synchronized
    fun reset() {
        pending.clear()
        nextId = null
        deliveredMax = null
    }

    @Synchronized
    fun push(frame: Reassembler.Frame, nowMs: Long): Output {
        if (frame.keyFrame || frame.config) {
            // 它之前的帧已经没有意义（新的 GOP 从它开始）。
            pending.headMap(frame.frameId, false).clear()
            pending.remove(frame.frameId)
            val ready = ArrayList<Reassembler.Frame>(4)
            ready.add(frame)
            val prevMax = deliveredMax
            // 若 frameId 发生大幅回退（例如共享者重连/重订阅后 Fragmenter 从 1 重新计数），
            // 不能把旧的 deliveredMax（如 5356）继续当成基准——否则后续所有 P 帧都会被丢弃，
            // 且每个 IDR 都会反复触发 localGap 形成 500ms 无限风暴。
            if (frame.keyFrame && !frame.config && prevMax != null && frame.frameId + RESTART_RESET_GAP < prevMax) {
                pending.clear()
                deliveredMax = frame.frameId
                nextId = frame.frameId + 1
                return drainLocked(nowMs, ready, initialGap = false)
            }
            // 若新帧已经先于该 IDR 交付，IDR 之后跳过的中间 P 帧会造成参考链缺口，
            // 需通知上层尽快补一个新 IDR 恢复连续性。
            val lateIdrGap = frame.keyFrame && !frame.config && prevMax != null && frame.frameId < prevMax
            deliveredMax = maxOf(prevMax ?: Long.MIN_VALUE, frame.frameId)
            // 基准不能低于已交付的帧：迟到的 IDR 仍然要交付，但不应让它后面的
            // 帧重新回到"等待"。
            nextId = (deliveredMax ?: frame.frameId) + 1
            return drainLocked(nowMs, ready, initialGap = lateIdrGap)
        }
        val next = nextId
        if (next == null) {
            nextId = frame.frameId
        } else if (frame.frameId < next) {
            // 已经交付过的帧（迟到的重复/乱序），丢弃。
            return Output()
        }
        if (pending.containsKey(frame.frameId)) return Output()
        pending[frame.frameId] = Entry(frame, nowMs)
        return drainLocked(nowMs, ArrayList(4))
    }

    @Synchronized
    fun poll(nowMs: Long): Output = drainLocked(nowMs, ArrayList(4))

    private fun drainLocked(
        nowMs: Long,
        ready: MutableList<Reassembler.Frame>,
        initialGap: Boolean = false,
    ): Output {
        var gap = initialGap
        while (pending.isNotEmpty()) {
            val first = pending.firstEntry()
            val next = nextId ?: first.key.also { nextId = it }
            when {
                first.key == next -> {
                    pending.remove(first.key)
                    ready.add(first.value.frame)
                    deliveredMax = maxOf(deliveredMax ?: Long.MIN_VALUE, first.key)
                    nextId = next + 1
                }
                first.key > next -> {
                    // 等缺失帧；等不到就跳过它，让后面的帧继续播。
                    if (nowMs - first.value.arrivalMs < maxWaitMs) break
                    nextId = first.key
                    gap = true
                }
                else -> {
                    // nextId 之前的老帧，直接丢。
                    pending.remove(first.key)
                }
            }
        }
        if (pending.size > maxBuffered) {
            // 空洞太大，继续等只会让延迟无限增长。
            pending.clear()
            nextId = null
            gap = true
        }
        return Output(ready, gap)
    }

    companion object {
        /** 关键帧 frameId 回退超过该阈值时视为发送端序号重置（而非正常乱序）。 */
        private const val RESTART_RESET_GAP = 30L
    }
}
