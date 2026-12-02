package com.jzh.locoview.media.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 帧顺序恢复的单元测试。
 *
 * 这些用例对应真机上"解码有问题、画面拖影"的根因：
 * UDP 分片让帧的收齐顺序不等于发送顺序，关键帧因为分片多反而常常最后收齐。
 */
class FrameOrdererTest {

    private fun frame(
        id: Long,
        keyFrame: Boolean = false,
        config: Boolean = false,
    ) = Reassembler.Frame(
        track = MediaEnvelope.TRACK_VIDEO,
        frameId = id,
        captureNanos = id * 1_000_000,
        keyFrame = keyFrame,
        config = config,
        discontinuity = false,
        payload = ByteArray(1),
    )

    private fun FrameOrderer.ids(out: FrameOrderer.Output) = out.frames.map { it.frameId }

    @Test
    fun `顺序到达的帧立即交付且不增加延迟`() {
        val o = FrameOrderer()
        assertEquals(listOf(10L), o.ids(o.push(frame(10, keyFrame = true), 0)))
        assertEquals(listOf(11L), o.ids(o.push(frame(11), 0)))
        assertEquals(listOf(12L), o.ids(o.push(frame(12), 0)))
    }

    @Test
    fun `后到的帧先收齐时按 frameId 重新排序`() {
        val o = FrameOrderer()
        o.push(frame(10, keyFrame = true), 0)
        // 12 先收齐：必须等 11，不能先送进解码器。
        assertTrue(o.push(frame(12), 0).frames.isEmpty())
        val out = o.push(frame(11), 0)
        assertEquals(listOf(11L, 12L), o.ids(out))
        assertFalse(out.gap)
    }

    @Test
    fun `空洞超过等待时间后跳过并报告 gap`() {
        val o = FrameOrderer(maxWaitMs = 30)
        o.push(frame(10, keyFrame = true), 0)
        assertTrue(o.push(frame(12), 0).frames.isEmpty())
        assertTrue(o.poll(10).frames.isEmpty())
        val out = o.poll(31)
        assertEquals(listOf(12L), o.ids(out))
        assertTrue(out.gap)
    }

    @Test
    fun `已经交付过的迟到帧被丢弃`() {
        val o = FrameOrderer()
        o.push(frame(10, keyFrame = true), 0)
        assertTrue(o.push(frame(10), 0).frames.isEmpty())
        assertEquals(listOf(11L), o.ids(o.push(frame(11), 0)))
        assertTrue(o.push(frame(10), 0).frames.isEmpty())
    }

    @Test
    fun `关键帧迟到也能作为新的顺序基准`() {
        val o = FrameOrderer()
        // P 帧先收齐：作为临时基准立即交付（上层还在等 IDR，会丢掉它）。
        assertEquals(listOf(11L), o.ids(o.push(frame(11), 0)))
        // 关键帧 10 后到：不能被当成老帧丢弃，否则永远等不到 IDR。
        assertEquals(listOf(10L), o.ids(o.push(frame(10, keyFrame = true), 0)))
        assertEquals(listOf(12L), o.ids(o.push(frame(12), 0)))
    }

    @Test
    fun `关键帧跨过空洞时直接以它重新起头`() {
        val o = FrameOrderer()
        o.push(frame(10, keyFrame = true), 0)
        o.push(frame(12), 0) // 11 丢了，12 在等
        val out = o.push(frame(15, keyFrame = true), 1)
        assertEquals(listOf(15L), o.ids(out))
        // 关键帧之前的帧已经无意义，不应再出队。
        assertTrue(o.push(frame(12), 20).frames.isEmpty())
    }

    @Test
    fun `缓冲过多说明空洞太大直接清空并报告 gap`() {
        val o = FrameOrderer(maxWaitMs = 10_000, maxBuffered = 4)
        o.push(frame(10, keyFrame = true), 0)
        val outs = (12L..18L).map { o.push(frame(it), 0) }
        // 清空的那一刻报 gap 且不交付任何帧。
        assertTrue(outs.any { it.gap && it.frames.isEmpty() })
        // 清空后重新起头，不要求等到缺失的那一帧。
        assertEquals(listOf(19L), o.ids(o.push(frame(19), 0)))
    }

    @Test
    fun `重置后从新序列重新开始`() {
        val o = FrameOrderer()
        o.push(frame(100, keyFrame = true), 0)
        o.push(frame(102), 0)
        o.reset()
        assertEquals(listOf(500L), o.ids(o.push(frame(500, keyFrame = true), 0)))
        assertEquals(listOf(501L), o.ids(o.push(frame(501), 0)))
    }

    @Test
    fun `配置帧同样可以重新起头`() {
        val o = FrameOrderer()
        assertEquals(listOf(8L), o.ids(o.push(frame(8, config = true), 0)))
        assertEquals(listOf(9L), o.ids(o.push(frame(9, keyFrame = true), 0)))
    }

    @Test
    fun `关键帧迟到于已交付的 P 帧时报告 gap 以尽快补齐参考链`() {
        val o = FrameOrderer()
        val first = o.push(frame(11), 0)
        assertEquals(listOf(11L), o.ids(first))
        assertFalse(first.gap)
        val lateIdr = o.push(frame(10, keyFrame = true), 0)
        assertEquals(listOf(10L), o.ids(lateIdr))
        assertTrue(lateIdr.gap, "已提前交付更大 frameId 的 P 帧后，迟到 IDR 与后续 P 帧间存在缺口，必须报 gap")
        val next = o.push(frame(12), 0)
        assertEquals(listOf(12L), o.ids(next))
        assertFalse(next.gap)
    }
}
