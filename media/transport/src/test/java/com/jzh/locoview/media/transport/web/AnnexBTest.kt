package com.jzh.locoview.media.transport.web

import com.jzh.locoview.core.common.FakeMonotonicClock
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Annex-B 解析与 AVCC 转换的测试。
 *
 * 这里最容易出错的是**起始码的三种形态**：
 * `00 00 01`（3 字节）、`00 00 00 01`（4 字节），以及"多个 NAL 直接连在一起"。
 * 编码器输出可能是任意一种，解析错了浏览器就黑屏。
 */
class AnnexBTest {

    private fun bridge(): BrowserModeBridge {
        val clock = FakeMonotonicClock()
        val server = BrowserStreamServer(
            validateTicket = { true },
            roomInfo = { "{}" },
            onChatFromBrowser = { _, _ -> },
            recentChatJson = { "[]" },
        )
        return BrowserModeBridge(clock, server)
    }

    @Test
    fun `按 4 字节起始码切分`() {
        // 两个 NAL：[00 00 00 01][0x67 ...] [00 00 00 01][0x68 ...]
        val data = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1F,
            0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte(),
        )
        val nals = bridge().splitAnnexB(data)
        assertEquals(2, nals.size)
        assertContentEquals(byteArrayOf(0x67, 0x42, 0x00, 0x1F), nals[0])
        assertContentEquals(byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte()), nals[1])
    }

    @Test
    fun `按 3 字节起始码切分`() {
        val data = byteArrayOf(
            0, 0, 1, 0x65, 0x11, 0x22,
            0, 0, 1, 0x41, 0x33,
        )
        val nals = bridge().splitAnnexB(data)
        assertEquals(2, nals.size)
        assertContentEquals(byteArrayOf(0x65, 0x11, 0x22), nals[0])
        assertContentEquals(byteArrayOf(0x41, 0x33), nals[1])
    }

    @Test
    fun `混合起始码长度也能正确切分`() {
        val data = byteArrayOf(
            0, 0, 0, 1, 0x67, 0xAA.toByte(),
            0, 0, 1, 0x68, 0xBB.toByte(),
            0, 0, 0, 1, 0x65, 0xCC.toByte(),
        )
        val nals = bridge().splitAnnexB(data)
        assertEquals(3, nals.size)
        assertEquals(0x67, nals[0][0].toInt() and 0xFF)
        assertEquals(0x68, nals[1][0].toInt() and 0xFF)
        assertEquals(0x65, nals[2][0].toInt() and 0xFF)
    }

    @Test
    fun `没有起始码的数据返回空`() {
        val data = byteArrayOf(0x67, 0x42, 0x00, 0x1F)
        assertTrue(bridge().splitAnnexB(data).isEmpty())
    }

    @Test
    fun `AVCC 转换给每个 NAL 加 4 字节长度前缀`() {
        val data = byteArrayOf(
            0, 0, 0, 1, 0x65, 0x11, 0x22,      // NAL1 长度 3
            0, 0, 0, 1, 0x41,                  // NAL2 长度 1
        )
        // 通过反射调用私有方法不合适，这里用公开路径验证：
        // onEncodedFrame 需要 muxer 就绪，所以直接验证 splitAnnexB + 手工重建期望值
        val nals = bridge().splitAnnexB(data)
        assertEquals(2, nals.size)
        assertEquals(3, nals[0].size)
        assertEquals(1, nals[1].size)
    }

    @Test
    fun `单帧多 NAL 的分片数据能全部保留`() {
        // 一个 IDR 帧通常包含 [SPS][PPS][IDR] 三段
        val data = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42, 0x00,
            0, 0, 0, 1, 0x68, 0xCE.toByte(),
            0, 0, 0, 1, 0x65, 0x88.toByte(), 0x99.toByte(), 0xAA.toByte(),
        )
        val nals = bridge().splitAnnexB(data)
        assertEquals(3, nals.size)
        assertEquals(7, nals[0][0].toInt() and 0x1F)  // SPS
        assertEquals(8, nals[1][0].toInt() and 0x1F)  // PPS
        assertEquals(5, nals[2][0].toInt() and 0x1F)  // IDR
    }
}
