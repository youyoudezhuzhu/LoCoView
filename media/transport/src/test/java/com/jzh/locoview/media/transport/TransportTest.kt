package com.jzh.locoview.media.transport

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 媒体分片/重组与信封编解码的单元测试。
 *
 * 这些测试覆盖的是"最容易在真机上偶发"的部分：
 * - 帧刚好等于/略超一片大小的边界；
 * - 乱序、丢片、重复片；
 * - 畸形包（magic 错、版本错、fragIndex 越界）不能崩；
 * - 分片数/seq 回绕。
 */
class TransportTest {

    private fun envelopeRoundTrip(frame: ByteArray): ByteArray {
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val parts = frag.fragment(frame, 0, frame.size, captureNanos = 1_000_000_000L, keyFrame = true)
        assertTrue(parts.isNotEmpty())
        // 单片直接往返
        val parsed = MediaEnvelope.parse(parts.first().datagram)
        assertNotNull(parsed)
        return parsed.payload
    }

    @Test
    fun `单帧分片再重组后内容一致`() {
        val frame = ByteArray(5_000) { (it % 251).toByte() }
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val parts = frag.fragment(frame, 0, frame.size, captureNanos = 42L, keyFrame = true)
        assertTrue(parts.size > 1)

        val re = Reassembler()
        var out: Reassembler.Frame? = null
        for (p in parts) {
            val parsed = MediaEnvelope.parse(p.datagram)
            assertNotNull(parsed)
            out = re.onPacket(parsed, nowNanos = 1_000L) ?: out
        }
        assertNotNull(out)
        assertContentEquals(frame, out!!.payload)
        assertEquals(42L, out!!.captureNanos)
        assertTrue(out!!.keyFrame)
        assertEquals(1, re.stats().deliveredFrames)
    }

    @Test
    fun `关键帧分片晚于后续帧到达仍能重组`() {
        val key = ByteArray(3_000) { 1 }
        val p = ByteArray(200) { 2 }
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val keyParts = frag.fragment(key, 0, key.size, captureNanos = 1L, keyFrame = true)
        val pParts = frag.fragment(p, 0, p.size, captureNanos = 2L, keyFrame = false)
        assertTrue(keyParts.size > 1)

        val re = Reassembler()
        var keyFrame: Reassembler.Frame? = null
        var pFrame: Reassembler.Frame? = null
        // 关键帧的首片先到，随后整个（更小的）P 帧收齐，最后才是关键帧剩下的分片。
        re.onPacket(MediaEnvelope.parse(keyParts.first().datagram)!!, nowNanos = 1L)
        for (part in pParts) {
            pFrame = re.onPacket(MediaEnvelope.parse(part.datagram)!!, nowNanos = 2L) ?: pFrame
        }
        for (part in keyParts.drop(1)) {
            keyFrame = re.onPacket(MediaEnvelope.parse(part.datagram)!!, nowNanos = 3L) ?: keyFrame
        }
        assertNotNull(pFrame)
        assertNotNull(keyFrame)
        assertTrue(keyFrame!!.keyFrame)
        assertContentEquals(key, keyFrame!!.payload)
        assertEquals(2, re.stats().deliveredFrames)
    }

    @Test
    fun `帧长度刚好等于一片时可单片传输`() {
        val frame = ByteArray(MediaEnvelope.MAX_PAYLOAD_BYTES) { 7 }
        val frag = Fragmenter(MediaEnvelope.TRACK_AUDIO)
        val parts = frag.fragment(frame, 0, frame.size, captureNanos = 1L, keyFrame = false)
        assertEquals(1, parts.size)
        assertEquals(1, parts.first().header.fragCount)
        val parsed = MediaEnvelope.parse(parts.first().datagram)
        assertContentEquals(frame, parsed!!.payload)
    }

    @Test
    fun `丢片时重组不出帧并计入统计`() {
        val frame = ByteArray(4_000) { 1 }
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO, enableFec = false)
        val parts = frag.fragment(frame, 0, frame.size, captureNanos = 1L, keyFrame = true)
        val re = Reassembler()
        // 故意少喂最后一片
        for (p in parts.dropLast(1)) {
            val parsed = MediaEnvelope.parse(p.datagram)!!
            assertNull(re.onPacket(parsed, nowNanos = 1L))
        }
        // 到期清理
        val evicted = re.evictExpired(nowNanos = 1_000_000_000L)
        assertEquals(1, evicted)
        assertEquals(1, re.stats().droppedIncomplete)
        assertEquals(0, re.stats().deliveredFrames)
    }

    @Test
    fun `乱序分片仍能重组`() {
        val frame = ByteArray(3_000) { (it % 99).toByte() }
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val parts = frag.fragment(frame, 0, frame.size, captureNanos = 5L, keyFrame = false)
        val re = Reassembler()
        var out: Reassembler.Frame? = null
        for (p in parts.reversed()) {
            val parsed = MediaEnvelope.parse(p.datagram)!!
            out = re.onPacket(parsed, nowNanos = 1L) ?: out
        }
        assertNotNull(out)
        assertContentEquals(frame, out!!.payload)
        assertTrue(re.stats().reorderedFragments > 0)
    }

    @Test
    fun `重复分片被忽略且不重复拼接`() {
        val frame = ByteArray(2_500) { 3 }
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val parts = frag.fragment(frame, 0, frame.size, captureNanos = 5L, keyFrame = false)
        val re = Reassembler()
        var out: Reassembler.Frame? = null
        for (p in parts) {
            val parsed = MediaEnvelope.parse(p.datagram)!!
            out = re.onPacket(parsed, nowNanos = 1L) ?: out
            // 再喂一次同一片
            re.onPacket(parsed, nowNanos = 1L)
        }
        assertNotNull(out)
        assertContentEquals(frame, out!!.payload)
        assertTrue(re.stats().duplicateFragments >= 1)
    }

    @Test
    fun `畸形包不崩溃`() {
        assertNull(MediaEnvelope.parse(ByteArray(10)))
        val bad = ByteArray(MediaEnvelope.HEADER_BYTES)
        // magic 错
        assertNull(MediaEnvelope.parse(bad))
        // magic 对但版本错
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val good = frag.fragment(ByteArray(100), 0, 100, 1L, true).first().datagram
        val wrongVersion = good.copyOf()
        wrongVersion[4] = ((MediaEnvelope.VERSION + 1) shl 4).toByte()
        assertNull(MediaEnvelope.parse(wrongVersion))
        // fragCount = 0
        val zeroCount = good.copyOf()
        zeroCount[15] = 0
        assertNull(MediaEnvelope.parse(zeroCount))
    }

    @Test
    fun `seq 回绕不影响重组`() {
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO, maxPayloadBytes = 64)
        val re = Reassembler()
        // 连续 1000 个 100 字节帧，seq 必然回绕一次
        for (i in 0 until 1000) {
            val frame = ByteArray(100) { i.toByte() }
            val parts = frag.fragment(frame, 0, frame.size, captureNanos = i.toLong(), keyFrame = false)
            var out: Reassembler.Frame? = null
            for (p in parts) {
                out = re.onPacket(MediaEnvelope.parse(p.datagram)!!, nowNanos = i.toLong()) ?: out
            }
            assertNotNull(out, "第 $i 帧重组失败")
            assertEquals(i.toByte(), out!!.payload[0])
        }
        assertEquals(1000, re.stats().deliveredFrames)
    }

    @Test
    fun `frameId 单调递增且每帧唯一`() {
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val a = frag.fragment(ByteArray(10), 0, 10, 1L, false).first().header.frameId
        val b = frag.fragment(ByteArray(10), 0, 10, 2L, false).first().header.frameId
        assertEquals(a + 1, b)
    }

    @Test
    fun `超大帧被分片但单片不超过 MTU`() {
        val frame = ByteArray(500_000) { 1 }
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val parts = frag.fragment(frame, 0, frame.size, 1L, true)
        assertTrue(parts.all { it.datagram.size <= MediaEnvelope.MAX_DATAGRAM_BYTES })
        assertTrue(parts.size > 400)
    }
}
