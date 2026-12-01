package com.jzh.locoview.media.transport.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 纯音频 fMP4 的结构验证。
 *
 * 浏览器把这条流放进第二个 SourceBuffer（`audio/mp4; codecs="mp4a.40.2"`），
 * 因此初始化段里的 `mp4a`/`esds`、分片的 `tfdt` 与 `trun.dataOffset`
 * 必须严格正确；否则 MSE 会静默拒绝，表现为"有画面没声音"。
 */
class FragmentedMp4AudioMuxerTest {

    private val asc = byteArrayOf(0x11, 0x90.toByte()) // AAC LC 48kHz stereo

    private fun muxer() = FragmentedMp4AudioMuxer(
        sampleRate = 48_000,
        channels = 2,
        audioSpecificConfig = asc,
        bitrate = 128_000,
    )

    private data class BoxInfo(val type: String, val size: Int, val start: Int)

    private fun parseBoxes(data: ByteArray, from: Int = 0, to: Int = data.size): List<BoxInfo> {
        val out = ArrayList<BoxInfo>()
        var i = from
        while (i + 8 <= to) {
            val size = readInt(data, i)
            val type = String(data, i + 4, 4, Charsets.US_ASCII)
            if (size < 8 || i + size > to) throw AssertionError("box $type size=$size at $i")
            out.add(BoxInfo(type, size, i))
            i += size
        }
        assertEquals(to, i, "box 序列应刚好填满区间")
        return out
    }

    private fun readInt(d: ByteArray, off: Int): Int =
        ((d[off].toInt() and 0xFF) shl 24) or
            ((d[off + 1].toInt() and 0xFF) shl 16) or
            ((d[off + 2].toInt() and 0xFF) shl 8) or
            (d[off + 3].toInt() and 0xFF)

    @Test
    fun `初始化段包含 ftyp 与 moov`() {
        val boxes = parseBoxes(muxer().buildInitSegment())
        assertEquals(listOf("ftyp", "moov"), boxes.map { it.type })
    }

    @Test
    fun `moov 结构与音频轨正确`() {
        val init = muxer().buildInitSegment()
        val moov = parseBoxes(init).first { it.type == "moov" }
        assertEquals(
            listOf("mvhd", "trak", "mvex"),
            parseBoxes(init, moov.start + 8, moov.start + moov.size).map { it.type },
        )
        val trak = parseBoxes(init, moov.start + 8, moov.start + moov.size).first { it.type == "trak" }
        val mdia = parseBoxes(init, trak.start + 8, trak.start + trak.size).first { it.type == "mdia" }
        assertEquals(
            listOf("mdhd", "hdlr", "minf"),
            parseBoxes(init, mdia.start + 8, mdia.start + mdia.size).map { it.type },
        )
        val minf = parseBoxes(init, mdia.start + 8, mdia.start + mdia.size).first { it.type == "minf" }
        assertEquals(
            listOf("smhd", "dinf", "stbl"),
            parseBoxes(init, minf.start + 8, minf.start + minf.size).map { it.type },
        )
        val stbl = parseBoxes(init, minf.start + 8, minf.start + minf.size).first { it.type == "stbl" }
        val stsd = parseBoxes(init, stbl.start + 8, stbl.start + stbl.size).first { it.type == "stsd" }
        val mp4a = parseBoxes(init, stsd.start + 16, stsd.start + stsd.size).first()
        assertEquals("mp4a", mp4a.type)
        // mp4a 固定字段 28 字节之后是 esds。
        val esds = parseBoxes(init, mp4a.start + 8 + 28, mp4a.start + mp4a.size).first()
        assertEquals("esds", esds.type)
    }

    @Test
    fun `esds 里有 AudioSpecificConfig`() {
        val init = muxer().buildInitSegment()
        val idx = indexOfAscii(init, "esds")
        assertTrue(idx > 0)
        // esds box：8 字节头 + 4 字节 FullBox + ES_Descriptor
        val payload = idx + 8
        // ES_Descriptor tag 0x03，随后是 DecoderConfig(0x04)、DSI(0x05)
        assertEquals(0x03, init[payload].toInt() and 0xFF)
        val dsi = indexOfSequence(init, byteArrayOf(0x05, asc.size.toByte()), payload)
        assertTrue(dsi > 0, "应能找到 DecoderSpecificInfo")
        assertTrue(init.copyOfRange(dsi + 2, dsi + 2 + asc.size).contentEquals(asc))
    }

    @Test
    fun `媒体段顶层是 moof 然后 mdat`() {
        val f = FragmentedMp4AudioMuxer.Frame(ByteArray(10), captureTimeMs = 1000)
        val seg = muxer().buildMediaSegment(listOf(f), decodeTimeMs = 0)
        assertEquals(listOf("moof", "mdat"), parseBoxes(seg).map { it.type })
    }

    @Test
    fun `trun dataOffset 指向 mdat 数据`() {
        val payload = ByteArray(32) { (it * 7).toByte() }
        val f = FragmentedMp4AudioMuxer.Frame(payload, captureTimeMs = 5000)
        val seg = muxer().buildMediaSegment(listOf(f), decodeTimeMs = 200)
        val boxes = parseBoxes(seg)
        val moof = boxes[0]
        val mdat = boxes[1]
        val traf = parseBoxes(seg, moof.start + 8, moof.start + moof.size).first { it.type == "traf" }
        val trun = parseBoxes(seg, traf.start + 8, traf.start + traf.size).first { it.type == "trun" }
        val dataOffset = readInt(seg, trun.start + 16)
        assertEquals(moof.size + 8, dataOffset)
        assertTrue(seg.copyOfRange(mdat.start + 8, mdat.start + 8 + payload.size).contentEquals(payload))
    }

    @Test
    fun `tfdt 使用传入的共享时间轴时刻`() {
        fun tfdtOf(seg: ByteArray): Long {
            val moof = parseBoxes(seg).first { it.type == "moof" }
            val traf = parseBoxes(seg, moof.start + 8, moof.start + moof.size).first { it.type == "traf" }
            val tfdt = parseBoxes(seg, traf.start + 8, traf.start + traf.size).first { it.type == "tfdt" }
            val p = tfdt.start + 8 + 4
            var v = 0L
            for (k in 0 until 8) v = (v shl 8) or (seg[p + k].toLong() and 0xFF)
            return v
        }
        val seg = muxer().buildMediaSegment(
            listOf(FragmentedMp4AudioMuxer.Frame(ByteArray(8), 10_000)),
            decodeTimeMs = 1_234,
        )
        assertEquals(1_234L, tfdtOf(seg))
    }

    private fun indexOfAscii(data: ByteArray, s: String): Int =
        indexOfSequence(data, s.toByteArray(Charsets.US_ASCII), 0)

    private fun indexOfSequence(data: ByteArray, target: ByteArray, from: Int): Int {
        outer@ for (i in from..data.size - target.size) {
            for (j in target.indices) if (data[i + j] != target[j]) continue@outer
            return i
        }
        return -1
    }
}
