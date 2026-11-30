package com.jzh.locoview.media.transport.web

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * fMP4 muxer 的结构验证。
 *
 * MSE 对结构错误极敏感——一个 box 长度写错，浏览器就整个不播且没有有用的报错。
 * 所以这里**逐 box 遍历**验证：
 * - 每个 box 的 size 字段与实际跨越的字节数一致；
 * - 顶层 box 顺序符合 isomff（ftyp → moov → moof/mdat）；
 * - moov 里该有的子 box 都在；
 * - trun.dataOffset 指向的确实是 mdat 里的第一帧数据。
 *
 * 这些断言直接对应浏览器解析器的期望，比"能跑起来"更有意义。
 */
class FragmentedMp4MuxerTest {

    /** 一个最小的"看起来像"的 SPS/PPS（结构校验用，不真解码）。 */
    private val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1F, 0x8C.toByte(), 0x8D.toByte())
    private val pps = byteArrayOf(0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())

    private fun muxer() = FragmentedMp4Muxer(
        width = 1920, height = 1080, fps = 30, sps = sps, pps = pps,
    )

    /** 遍历一段字节里的 box，返回 (type, size, payloadStart, payloadEnd)。 */
    private data class BoxInfo(val type: String, val size: Int, val start: Int)

    private fun parseBoxes(data: ByteArray, from: Int = 0, to: Int = data.size): List<BoxInfo> {
        val out = ArrayList<BoxInfo>()
        var i = from
        while (i + 8 <= to) {
            val size = readInt(data, i)
            val type = String(data, i + 4, 4, Charsets.US_ASCII)
            if (size < 8 || i + size > to) {
                throw AssertionError("box $type 大小非法: size=$size at $i (上限 $to)")
            }
            out.add(BoxInfo(type, size, i))
            i += size
        }
        assertEquals(to, i, "box 序列没有刚好填满区间（尾部有多余或截断）")
        return out
    }

    private fun readInt(d: ByteArray, off: Int): Int =
        ((d[off].toInt() and 0xFF) shl 24) or
            ((d[off + 1].toInt() and 0xFF) shl 16) or
            ((d[off + 2].toInt() and 0xFF) shl 8) or
            (d[off + 3].toInt() and 0xFF)

    private fun readShort(d: ByteArray, off: Int): Int =
        ((d[off].toInt() and 0xFF) shl 8) or (d[off + 1].toInt() and 0xFF)

    @Test
    fun `初始化段顶层顺序是 ftyp 然后 moov`() {
        val init = muxer().buildInitSegment()
        val boxes = parseBoxes(init)
        assertEquals(listOf("ftyp", "moov"), boxes.map { it.type })
    }

    @Test
    fun `moov 包含 mvhd trak 与 mvex`() {
        val init = muxer().buildInitSegment()
        val moov = parseBoxes(init).first { it.type == "moov" }
        val children = parseBoxes(init, moov.start + 8, moov.start + moov.size)
        assertEquals(listOf("mvhd", "trak", "mvex"), children.map { it.type })
    }

    @Test
    fun `trak 包含 tkhd 与 mdia`() {
        val init = muxer().buildInitSegment()
        val moov = parseBoxes(init).first { it.type == "moov" }
        val trak = parseBoxes(init, moov.start + 8, moov.start + moov.size).first { it.type == "trak" }
        val kids = parseBoxes(init, trak.start + 8, trak.start + trak.size)
        assertEquals(listOf("tkhd", "mdia"), kids.map { it.type })
    }

    @Test
    fun `mdia 里有 mdhd hdlr minf`() {
        val init = muxer().buildInitSegment()
        val moov = parseBoxes(init).first { it.type == "moov" }
        val trak = parseBoxes(init, moov.start + 8, moov.start + moov.size).first { it.type == "trak" }
        val mdia = parseBoxes(init, trak.start + 8, trak.start + trak.size).first { it.type == "mdia" }
        val kids = parseBoxes(init, mdia.start + 8, mdia.start + mdia.size)
        assertEquals(listOf("mdhd", "hdlr", "minf"), kids.map { it.type })
    }

    @Test
    fun `minf 里有 vmhd dinf stbl`() {
        val init = muxer().buildInitSegment()
        val moov = parseBoxes(init).first { it.type == "moov" }
        val trak = parseBoxes(init, moov.start + 8, moov.start + moov.size).first { it.type == "trak" }
        val mdia = parseBoxes(init, trak.start + 8, trak.start + trak.size).first { it.type == "mdia" }
        val minf = parseBoxes(init, mdia.start + 8, mdia.start + mdia.size).first { it.type == "minf" }
        val kids = parseBoxes(init, minf.start + 8, minf.start + minf.size)
        assertEquals(listOf("vmhd", "dinf", "stbl"), kids.map { it.type })
    }

    @Test
    fun `stbl 里有 stsd 且 stsd 里是 avc1 含 avcC`() {
        val init = muxer().buildInitSegment()
        val moov = parseBoxes(init).first { it.type == "moov" }
        val trak = parseBoxes(init, moov.start + 8, moov.start + moov.size).first { it.type == "trak" }
        val mdia = parseBoxes(init, trak.start + 8, trak.start + trak.size).first { it.type == "mdia" }
        val minf = parseBoxes(init, mdia.start + 8, mdia.start + mdia.size).first { it.type == "minf" }
        val stbl = parseBoxes(init, minf.start + 8, minf.start + minf.size).first { it.type == "stbl" }
        val stsd = parseBoxes(init, stbl.start + 8, stbl.start + stbl.size).first { it.type == "stsd" }
        // stsd 有 4 字节 version+flags 与 4 字节 entry_count
        val avc1 = parseBoxes(init, stsd.start + 16, stsd.start + stsd.size).first()
        assertEquals("avc1", avc1.type)
        // avc1 的固定字段长度是 78 字节，之后是子 box
        val avcC = parseBoxes(init, avc1.start + 8 + 78, avc1.start + avc1.size).first()
        assertEquals("avcC", avcC.type)
    }

    @Test
    fun `媒体段顶层是 moof 然后 mdat`() {
        val m = muxer()
        val f = FragmentedMp4Muxer.Frame(ByteArray(100) { 1 }, captureTimeMs = 1000, keyFrame = true)
        val seg = m.buildMediaSegment(listOf(f), startTimeMs = 1000)
        val boxes = parseBoxes(seg)
        assertEquals(listOf("moof", "mdat"), boxes.map { it.type })
    }

    @Test
    fun `moof 里有 mfhd 与 traf，traf 里有 tfhd tfdt trun`() {
        val m = muxer()
        val f = FragmentedMp4Muxer.Frame(ByteArray(50), captureTimeMs = 1000, keyFrame = true)
        val seg = m.buildMediaSegment(listOf(f), startTimeMs = 1000)
        val moof = parseBoxes(seg).first { it.type == "moof" }
        val kids = parseBoxes(seg, moof.start + 8, moof.start + moof.size)
        assertEquals(listOf("mfhd", "traf"), kids.map { it.type })
        val traf = kids.first { it.type == "traf" }
        val trafKids = parseBoxes(seg, traf.start + 8, traf.start + traf.size)
        assertEquals(listOf("tfhd", "tfdt", "trun"), trafKids.map { it.type })
    }

    @Test
    fun `trun 的 dataOffset 正好指向 mdat 内第一帧数据`() {
        val m = muxer()
        val payload = ByteArray(64) { (it * 3).toByte() }
        val f = FragmentedMp4Muxer.Frame(payload, captureTimeMs = 1000, keyFrame = true)
        val seg = m.buildMediaSegment(listOf(f), startTimeMs = 1000)

        val boxes = parseBoxes(seg)
        val moof = boxes[0]
        val mdat = boxes[1]
        assertEquals("moof", moof.type)
        assertEquals("mdat", mdat.type)

        // 找到 trun，读 dataOffset（version 0, flags 含 0x000001）
        val traf = parseBoxes(seg, moof.start + 8, moof.start + moof.size).first { it.type == "traf" }
        val trun = parseBoxes(seg, traf.start + 8, traf.start + traf.size).first { it.type == "trun" }
        val flags = readInt(seg, trun.start + 8) and 0xFFFFFF
        assertTrue(flags and 0x000001 != 0, "trun 必须带 data-offset")
        val sampleCount = readInt(seg, trun.start + 12)
        assertEquals(1, sampleCount)
        val dataOffset = readInt(seg, trun.start + 16)

        // dataOffset 是相对 moof 起点的偏移，应等于 moof.size + 8（mdat 头）
        assertEquals(moof.size + 8, dataOffset, "dataOffset 必须指向 mdat payload 起点")

        // 验证 mdat payload 里确实是我们给的帧
        val payloadStart = mdat.start + 8
        val actual = seg.copyOfRange(payloadStart, payloadStart + payload.size)
        assertTrue(actual.contentEquals(payload), "mdat 里的数据必须与输入帧一致")
    }

    @Test
    fun `多帧媒体段的样本数与数据长度正确`() {
        val m = muxer()
        val frames = (0 until 5).map { i ->
            FragmentedMp4Muxer.Frame(ByteArray(20 + i) { i.toByte() }, captureTimeMs = 1000L + i * 33, keyFrame = i == 0)
        }
        val seg = m.buildMediaSegment(frames, startTimeMs = 1000)
        val boxes = parseBoxes(seg)
        val mdat = boxes[1]
        val expectedPayload = frames.sumOf { it.data.size }
        assertEquals(expectedPayload, mdat.size - 8, "mdat payload 长度应等于所有帧之和")
    }

    @Test
    fun `连续两段的 baseMediaDecodeTime 递增`() {
        val m = muxer()
        val f1 = FragmentedMp4Muxer.Frame(ByteArray(10), 1000, true)
        val seg1 = m.buildMediaSegment(listOf(f1), 1000)
        val f2 = FragmentedMp4Muxer.Frame(ByteArray(10), 1033, false)
        val seg2 = m.buildMediaSegment(listOf(f2), 1033)

        fun tfdtOf(seg: ByteArray): Long {
            val moof = parseBoxes(seg).first { it.type == "moof" }
            val traf = parseBoxes(seg, moof.start + 8, moof.start + moof.size).first { it.type == "traf" }
            val tfdt = parseBoxes(seg, traf.start + 8, traf.start + traf.size).first { it.type == "tfdt" }
            // version 1 → 8 字节 baseMediaDecodeTime
            val p = tfdt.start + 8 + 4
            var v = 0L
            for (k in 0 until 8) v = (v shl 8) or (seg[p + k].toLong() and 0xFF)
            return v
        }
        val t1 = tfdtOf(seg1)
        val t2 = tfdtOf(seg2)
        assertEquals(0L, t1, "第一段从 0 开始")
        assertTrue(t2 > t1, "第二段的 baseMediaDecodeTime 必须更大（实际 $t1 -> $t2）")
    }

    @Test
    fun `没有 SPS 时 hasInitSegment 为 false`() {
        val m = FragmentedMp4Muxer(640, 480, 30, ByteArray(0), ByteArray(0))
        assertTrue(!m.hasInitSegment, "缺 SPS/PPS 时不应声称能出初始化段")
    }

    @Test
    fun `avcC 的 lengthSizeMinusOne 是 3`() {
        val init = muxer().buildInitSegment()
        // 找到 avcC 的字节位置：搜索 'avcC' 标记
        val idx = indexOfAscii(init, "avcC")
        assertTrue(idx > 0, "应能找到 avcC")
        // avcC payload 第 5 个字节（offset +4 是 payload 起点）是 lengthSizeMinusOne
        val payloadStart = idx + 4
        val lengthSizeMinusOne = init[payloadStart + 4].toInt() and 0x03
        assertEquals(3, lengthSizeMinusOne, "必须是 4 字节长度前缀，MSE 才能解析")
    }

    private fun indexOfAscii(data: ByteArray, s: String): Int {
        val target = s.toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..data.size - target.size) {
            for (j in target.indices) if (data[i + j] != target[j]) continue@outer
            return i
        }
        return -1
    }
}
