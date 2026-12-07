package com.jzh.locoview.media.transport

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class FecTransportTest {

    @Test
    fun `recovers missing middle and trailing unequal-length fragments via XOR FEC`() {
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val reasm = Reassembler()
        // 15_000 bytes -> 13 个数据分片 (2 组 FEC: 0..7, 8..12)，最后一片长度不等
        val original = ByteArray(15_000) { ((it * 31 + 7) and 0xFF).toByte() }
        val parts = frag.fragment(
            data = original,
            offset = 0,
            length = original.size,
            captureNanos = 123_456_789L,
            keyFrame = true,
        )
        // 13 数据片 + 2 FEC 片 = 15
        assertEquals(15, parts.size)

        // 模拟第 0 组丢第 3 片，第 1 组丢最后一片 (第 12 片)
        var delivered: Reassembler.Frame? = null
        for (i in parts.indices) {
            if (i == 3 || i == 12) continue
            val parsed = MediaEnvelope.parse(parts[i].datagram)
            assertNotNull(parsed, "Packet $i should parse cleanly")
            val frame = reasm.onPacket(parsed, 1_000_000_000L + i)
            if (frame != null) delivered = frame
        }

        assertNotNull(delivered, "Frame should be recovered via FEC without dropping")
        assertContentEquals(original, delivered.payload)
        assertEquals(2L, reasm.stats().fecRecoveredPackets)
    }

    @Test
    fun `recovers when FEC packet arrives before missing data packet`() {
        val frag = Fragmenter(MediaEnvelope.TRACK_VIDEO)
        val reasm = Reassembler()
        val original = ByteArray(5_000) { ((it * 13) and 0xFF).toByte() }
        val parts = frag.fragment(original, 0, original.size, 999L, keyFrame = false)
        // 乱序且丢第 0 片：先收 FEC，再收其余数据片
        val reordered = listOf(parts.last()) + parts.drop(1).dropLast(1)
        var delivered: Reassembler.Frame? = null
        for (p in reordered) {
            val parsed = MediaEnvelope.parse(p.datagram)!!
            delivered = reasm.onPacket(parsed, 1000L) ?: delivered
        }
        assertNotNull(delivered)
        assertContentEquals(original, delivered.payload)
        assertEquals(1L, reasm.stats().fecRecoveredPackets)
    }
}
