package com.jzh.locoview.media.transport.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 音视频合流 fMP4 的结构验证。
 *
 * 浏览器只挂一条 SourceBuffer，视频轨和音频轨必须在**同一个** moov 里声明，
 * 每段的 tfdt 又必须来自同一个时间轴，否则 `<video>` 要么没声音，要么
 * 音画不同步。这里逐 box 检查这些前提。
 */
class FragmentedMp4AvMuxerTest {

    private val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x2A, 0x8C.toByte())
    private val pps = byteArrayOf(0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
    private val asc = byteArrayOf(0x11, 0x90.toByte()) // AAC LC, 48kHz, stereo

    private fun audio() = FragmentedMp4AvMuxer.AudioConfig(48_000, 2, asc)
    private fun muxer(withAudio: Boolean = true) = FragmentedMp4AvMuxer(
        width = 1920, height = 1080, fps = 30, sps = sps, pps = pps,
        audio = if (withAudio) audio() else null,
    )

    private data class BoxInfo(val type: String, val size: Int, val start: Int)

    private fun readInt(d: ByteArray, off: Int): Int =
        ((d[off].toInt() and 0xFF) shl 24) or
            ((d[off + 1].toInt() and 0xFF) shl 16) or
            ((d[off + 2].toInt() and 0xFF) shl 8) or
            (d[off + 3].toInt() and 0xFF)

    private fun readLong(d: ByteArray, off: Int): Long {
        var v = 0L
        for (k in 0 until 8) v = (v shl 8) or (d[off + k].toLong() and 0xFF)
        return v
    }

    private fun parseBoxes(data: ByteArray, from: Int = 0, to: Int = data.size): List<BoxInfo> {
        val out = ArrayList<BoxInfo>()
        var i = from
        while (i + 8 <= to) {
            val size = readInt(data, i)
            val type = String(data, i + 4, 4, Charsets.US_ASCII)
            if (size < 8 || i + size > to) throw AssertionError("box $type 大小非法: $size at $i")
            out.add(BoxInfo(type, size, i))
            i += size
        }
        assertEquals(to, i, "box 序列没有刚好填满区间")
        return out
    }

    private fun BoxInfo.children(data: ByteArray) = parseBoxes(data, start + 8, start + size)
    private fun List<BoxInfo>.firstOf(type: String) = first { it.type == type }

    private fun trafTrackId(seg: ByteArray, traf: BoxInfo): Int {
        val tfhd = traf.children(seg).firstOf("tfhd")
        return readInt(seg, tfhd.start + 12)
    }

    private fun trafTfdt(seg: ByteArray, traf: BoxInfo): Long {
        val tfdt = traf.children(seg).firstOf("tfdt")
        assertEquals(1, seg[tfdt.start + 8].toInt(), "tfdt 应为 version 1")
        return readLong(seg, tfdt.start + 12)
    }

    private fun trafTrun(seg: ByteArray, traf: BoxInfo): BoxInfo =
        traf.children(seg).firstOf("trun")

    @Test
    fun `有音频时 MIME 带 mp4a 编码`() {
        assertEquals("video/mp4; codecs=\"avc1.42002a,mp4a.40.2\"", muxer().codecMime)
        assertEquals("video/mp4; codecs=\"avc1.42002a\"", muxer(withAudio = false).codecMime)
    }

    @Test
    fun `初始化段顺序是 ftyp moov`() {
        assertEquals(listOf("ftyp", "moov"), parseBoxes(muxer().buildInitSegment()).map { it.type })
    }

    @Test
    fun `moov 同时包含视频轨与音频轨`() {
        val init = muxer().buildInitSegment()
        val moov = parseBoxes(init).firstOf("moov")
        val kids = moov.children(init)
        assertEquals(listOf("mvhd", "trak", "trak", "mvex"), kids.map { it.type })

        val videoTrak = kids[1]
        val audioTrak = kids[2]
        val videoMinf = videoTrak.children(init).firstOf("mdia").children(init).firstOf("minf")
        val audioMinf = audioTrak.children(init).firstOf("mdia").children(init).firstOf("minf")
        assertEquals("vmhd", videoMinf.children(init).first().type)
        assertEquals("smhd", audioMinf.children(init).first().type)

        val audioStsd = audioMinf.children(init).firstOf("stbl").children(init).firstOf("stsd")
        val mp4a = parseBoxes(init, audioStsd.start + 16, audioStsd.start + audioStsd.size).first()
        assertEquals("mp4a", mp4a.type)
        assertTrue(init.indexOfAscii("esds") > 0, "mp4a 里必须有 esds 描述 AAC 配置")
    }

    @Test
    fun `mvex 为两条轨各写一个 trex`() {
        val init = muxer().buildInitSegment()
        val moov = parseBoxes(init).firstOf("moov")
        val mvex = moov.children(init).firstOf("mvex")
        val trex = mvex.children(init)
        assertEquals(listOf("trex", "trex"), trex.map { it.type })
        assertEquals(1, readInt(init, trex[0].start + 12))
        assertEquals(2, readInt(init, trex[1].start + 12))
    }

    @Test
    fun `纯视频初始化段没有音频轨`() {
        val init = muxer(withAudio = false).buildInitSegment()
        val moov = parseBoxes(init).firstOf("moov")
        assertEquals(1, moov.children(init).count { it.type == "trak" })
    }

    @Test
    fun `合流媒体段的 moof 里有两条 traf`() {
        val m = muxer()
        val seg = m.buildMediaSegment(
            videoSamples = listOf(FragmentedMp4AvMuxer.VideoSample(ByteArray(40), 1000, true)),
            videoDecodeTimeMs = 0,
            audioSamples = listOf(FragmentedMp4AvMuxer.AudioSample(ByteArray(20), 1000)),
            audioDecodeTimeMs = 0,
        )
        val boxes = parseBoxes(seg)
        assertEquals(listOf("moof", "mdat"), boxes.map { it.type })
        val trafs = boxes[0].children(seg).filter { it.type == "traf" }
        assertEquals(2, trafs.size, "一个 moof 应同时带视频与音频 traf")
        assertEquals(1, trafTrackId(seg, trafs[0]))
        assertEquals(2, trafTrackId(seg, trafs[1]))
    }

    @Test
    fun `两条 traf 的 tfdt 来自同一时间轴`() {
        val m = muxer()
        val seg = m.buildMediaSegment(
            videoSamples = listOf(FragmentedMp4AvMuxer.VideoSample(ByteArray(8), 1000, true)),
            videoDecodeTimeMs = 250,
            audioSamples = listOf(FragmentedMp4AvMuxer.AudioSample(ByteArray(8), 1000)),
            audioDecodeTimeMs = 250,
        )
        val trafs = parseBoxes(seg)[0].children(seg).filter { it.type == "traf" }
        assertEquals(250L, trafTfdt(seg, trafs[0]))
        // 音频轨 mdhd timescale 为采样率 48000，250ms = 12000 ticks。
        assertEquals(12_000L, trafTfdt(seg, trafs[1]))
    }

    @Test
    fun `音频轨 mdhd 使用采样率作 timescale 且每帧固定 1024 ticks`() {
        val init = muxer().buildInitSegment()
        val moov = parseBoxes(init).firstOf("moov")
        val audioTrak = moov.children(init).filter { it.type == "trak" }[1]
        val mdhd = audioTrak.children(init).firstOf("mdia").children(init).firstOf("mdhd")
        // mdhd version 0: 8B header + 4B ver/flags + 4B creation + 4B modification + 4B timescale
        val audioTimescale = readInt(init, mdhd.start + 20)
        assertEquals(48_000, audioTimescale)

        val seg = muxer().buildMediaSegment(
            videoSamples = emptyList(),
            videoDecodeTimeMs = 0,
            audioSamples = listOf(
                FragmentedMp4AvMuxer.AudioSample(ByteArray(12), 1000),
                FragmentedMp4AvMuxer.AudioSample(ByteArray(12), 1000), // 即使时间戳重复
            ),
            audioDecodeTimeMs = 0,
        )
        val traf = parseBoxes(seg)[0].children(seg).first { it.type == "traf" }
        val trun = trafTrun(seg, traf)
        assertEquals(2, readInt(seg, trun.start + 12))
        assertEquals(1024, readInt(seg, trun.start + 20))
        assertEquals(1024, readInt(seg, trun.start + 32))
    }

    @Test
    fun `音频 trun 的偏移落在视频数据之后`() {
        val m = muxer()
        val video = ByteArray(64) { 0x11 }
        val audio = ByteArray(32) { 0x22 }
        val seg = m.buildMediaSegment(
            videoSamples = listOf(FragmentedMp4AvMuxer.VideoSample(video, 1000, true)),
            videoDecodeTimeMs = 0,
            audioSamples = listOf(FragmentedMp4AvMuxer.AudioSample(audio, 1000)),
            audioDecodeTimeMs = 0,
        )
        val boxes = parseBoxes(seg)
        val moof = boxes[0]
        val mdat = boxes[1]
        val trafs = moof.children(seg).filter { it.type == "traf" }

        val videoOffset = readInt(seg, trafTrun(seg, trafs[0]).start + 16)
        val audioOffset = readInt(seg, trafTrun(seg, trafs[1]).start + 16)
        assertEquals(moof.size + 8, videoOffset)
        assertEquals(moof.size + 8 + video.size, audioOffset)

        val payload = mdat.start + 8
        assertTrue(seg.copyOfRange(payload, payload + video.size).contentEquals(video))
        assertTrue(seg.copyOfRange(payload + video.size, payload + video.size + audio.size).contentEquals(audio))
    }

    @Test
    fun `只有音频的段只写音频 traf 与 mdat`() {
        val m = muxer()
        val audio = ByteArray(24) { 0x33 }
        val seg = m.buildMediaSegment(
            videoSamples = emptyList(),
            videoDecodeTimeMs = 0,
            audioSamples = listOf(FragmentedMp4AvMuxer.AudioSample(audio, 1200)),
            audioDecodeTimeMs = 200,
        )
        val boxes = parseBoxes(seg)
        val trafs = boxes[0].children(seg).filter { it.type == "traf" }
        assertEquals(1, trafs.size)
        assertEquals(2, trafTrackId(seg, trafs[0]))
        assertEquals(9_600L, trafTfdt(seg, trafs[0]))
        assertEquals(audio.size, boxes[1].size - 8)
    }

    @Test
    fun `没有音频配置时只写视频 traf`() {
        val m = muxer(withAudio = false)
        val seg = m.buildMediaSegment(
            videoSamples = listOf(FragmentedMp4AvMuxer.VideoSample(ByteArray(16), 1000, true)),
            videoDecodeTimeMs = 0,
            audioSamples = emptyList(),
            audioDecodeTimeMs = 0,
        )
        val trafs = parseBoxes(seg)[0].children(seg).filter { it.type == "traf" }
        assertEquals(1, trafs.size)
        assertEquals(1, trafTrackId(seg, trafs[0]))
    }

    @Test
    fun `序列号逐段递增`() {
        val m = muxer()
        fun seqOf(seg: ByteArray): Int {
            val mfhd = parseBoxes(seg)[0].children(seg).firstOf("mfhd")
            return readInt(seg, mfhd.start + 12)
        }
        val first = m.buildMediaSegment(
            listOf(FragmentedMp4AvMuxer.VideoSample(ByteArray(4), 1000, true)), 0,
            emptyList(), 0,
        )
        val second = m.buildMediaSegment(
            listOf(FragmentedMp4AvMuxer.VideoSample(ByteArray(4), 1033, false)), 33,
            emptyList(), 0,
        )
        assertEquals(seqOf(first) + 1, seqOf(second))
    }

    @Test
    fun `段内样本时长按采集间隔填写`() {
        val m = muxer()
        val seg = m.buildMediaSegment(
            videoSamples = listOf(
                FragmentedMp4AvMuxer.VideoSample(ByteArray(4), 1000, true),
                FragmentedMp4AvMuxer.VideoSample(ByteArray(4), 1040, false),
            ),
            videoDecodeTimeMs = 0,
            audioSamples = emptyList(),
            audioDecodeTimeMs = 0,
        )
        val traf = parseBoxes(seg)[0].children(seg).first { it.type == "traf" }
        val trun = trafTrun(seg, traf)
        assertEquals(2, readInt(seg, trun.start + 12))
        val firstDuration = readInt(seg, trun.start + 20)
        assertEquals(40, firstDuration)
    }

    @Test
    fun `Segmenter 把同一窗口的音视频合成一段`() {
        val segments = ArrayList<ByteArray>()
        val seg = FragmentedMp4AvSegmenter(
            muxer(), MediaTimeline(), onSegment = { segments.add(it) },
        )
        seg.addVideo(ByteArray(16), 1000, true)
        seg.addAudio(ByteArray(8), 1000)
        assertTrue(segments.isEmpty(), "窗口未满时不应提前发送")
        seg.addAudio(ByteArray(8), 1105)
        assertEquals(1, segments.size)

        val boxes = parseBoxes(segments[0])
        val trafs = boxes[0].children(segments[0]).filter { it.type == "traf" }
        assertEquals(2, trafs.size)
        assertEquals(0L, trafTfdt(segments[0], trafs[0]))
        assertEquals(0L, trafTfdt(segments[0], trafs[1]))
    }

    @Test
    fun `Segmenter 的后续段沿用同一时间轴原点`() {
        val segments = ArrayList<ByteArray>()
        val seg = FragmentedMp4AvSegmenter(
            muxer(), MediaTimeline(), onSegment = { segments.add(it) }, flushSpanMs = 10,
        )
        seg.addVideo(ByteArray(8), 1000, true)
        seg.addAudio(ByteArray(8), 1000)
        seg.flush()
        seg.addAudio(ByteArray(8), 1200)
        seg.flush()
        assertEquals(2, segments.size)

        val second = segments[1]
        val traf = parseBoxes(second)[0].children(second).first { it.type == "traf" }
        assertEquals(2, trafTrackId(second, traf))
        // 超过 120ms 真实断点时重新对齐到共享时间轴原点（200ms = 9600 ticks @ 48kHz）。
        assertEquals(9_600L, trafTfdt(second, traf), "第二段 tfdt 必须是相对第一段原点的 200ms (9600 ticks)")
    }

    @Test
    fun `Segmenter 在 VFR 屏幕采集下视频段间零空洞零重叠`() {
        val segments = ArrayList<ByteArray>()
        val m = FragmentedMp4AvMuxer(1920, 1080, 60, sps, pps, null)
        val seg = FragmentedMp4AvSegmenter(m, MediaTimeline(), onSegment = { segments.add(it) }, flushSpanMs = 100)
        // 60fps -> 100ms 静态画面 -> 30fps -> 60fps
        val timestamps = listOf(
            1000L, 1017L, 1033L, 1050L, 1067L, 1083L, 1100L,
            1200L, 1233L, 1267L, 1300L, 1317L, 1333L, 1350L, 1367L, 1383L, 1400L,
        )
        timestamps.forEachIndexed { idx, ts ->
            seg.addVideo(ByteArray(32), ts, keyFrame = idx == 0)
        }
        assertTrue(segments.size >= 3, "应产出多个连续视频段，实际 ${segments.size}")

        var expectedNextTfdt = 0L
        segments.forEachIndexed { i, bytes ->
            val traf = parseBoxes(bytes)[0].children(bytes).first { it.type == "traf" }
            val tfdt = trafTfdt(bytes, traf)
            assertEquals(expectedNextTfdt, tfdt, "第 $i 段视频 tfdt 必须紧接上一段结尾，不能出现空洞或重叠")
            val trun = trafTrun(bytes, traf)
            val count = readInt(bytes, trun.start + 12)
            var sumDur = 0L
            for (k in 0 until count) {
                sumDur += readInt(bytes, trun.start + 20 + k * 12).toLong()
            }
            expectedNextTfdt = tfdt + sumDur
        }
    }

    @Test
    fun `Segmenter 音视频采集时刻偏差大于窗口时不会退化成每帧一段`() {
        val segments = ArrayList<ByteArray>()
        val seg = FragmentedMp4AvSegmenter(
            muxer(), MediaTimeline(), onSegment = { segments.add(it) }, flushSpanMs = 100,
        )
        // 音频时间戳比视频早 150ms（常见于编码管线缓冲差）
        seg.addAudio(ByteArray(16), 1000)
        seg.addVideo(ByteArray(32), 1150, true)
        seg.addAudio(ByteArray(16), 1021)
        seg.addVideo(ByteArray(32), 1167, false)
        seg.addAudio(ByteArray(16), 1043)
        seg.addVideo(ByteArray(32), 1183, false)
        assertTrue(segments.isEmpty(), "单轨窗口均未满 100ms，不应被跨轨时间戳差击穿而提前切段")
    }

    @Test
    fun `Segmenter 音频时间戳重复或抖动时仍保持 1024 采样严格连续`() {
        val segments = ArrayList<ByteArray>()
        val seg = FragmentedMp4AvSegmenter(
            muxer(), MediaTimeline(), onSegment = { segments.add(it) }, flushSpanMs = 60,
        )
        // 模拟 HAL 重复/抖动时间戳：每两帧时间戳相同再跳 42ms
        val audioTimes = listOf(1000L, 1000L, 1042L, 1042L, 1085L, 1085L, 1128L, 1128L, 1170L, 1170L)
        audioTimes.forEach { seg.addAudio(ByteArray(16), it) }
        seg.flush()
        assertTrue(segments.size >= 2, "应产出多个音频段")

        var expectedTicks = 0L
        segments.forEachIndexed { i, bytes ->
            val traf = parseBoxes(bytes)[0].children(bytes).first { it.type == "traf" }
            assertEquals(2, trafTrackId(bytes, traf))
            val tfdt = trafTfdt(bytes, traf)
            assertEquals(expectedTicks, tfdt, "第 $i 段音频 tfdt 必须严格按 1024 ticks 连续")
            val trun = trafTrun(bytes, traf)
            val count = readInt(bytes, trun.start + 12)
            for (k in 0 until count) {
                assertEquals(1024, readInt(bytes, trun.start + 20 + k * 12))
            }
            expectedTicks += count.toLong() * 1024L
        }
    }

    @Test
    fun `Segmenter 定时器不提前切出单帧 P 帧，静止超时后刷出且恢复后无缝衔接`() {
        var nowWall = 0L
        val segments = ArrayList<ByteArray>()
        val m = FragmentedMp4AvMuxer(1920, 1080, 60, sps, pps, null)
        val seg = FragmentedMp4AvSegmenter(
            m, MediaTimeline(), onSegment = { segments.add(it) },
            flushSpanMs = 100, maxVideoHoldMs = 250, wallClockMs = { nowWall },
        )
        // 首段：IDR + P 帧刷出，留 1 帧 P 帧前瞻（1100ms）
        seg.addVideo(ByteArray(16), 1000, true)
        seg.addVideo(ByteArray(16), 1100, false)
        assertEquals(1, segments.size)

        // 100ms 后定时器触发：不应把单帧 P 帧提前刷出
        nowWall = 100L
        seg.flush()
        assertEquals(1, segments.size)

        // 300ms 静止超时：刷出滞留的单个 P 帧，避免静态画面卡住
        nowWall = 300L
        seg.flush()
        assertEquals(2, segments.size)

        // 随后画面恢复，新帧到来应与前一段无缝拼接（零空洞）
        nowWall = 450L
        seg.addVideo(ByteArray(16), 1450, false)
        seg.addVideo(ByteArray(16), 1550, false)
        assertEquals(3, segments.size)

        var expectedNextTfdt = 0L
        segments.forEachIndexed { i, bytes ->
            val traf = parseBoxes(bytes)[0].children(bytes).first { it.type == "traf" }
            val tfdt = trafTfdt(bytes, traf)
            assertEquals(expectedNextTfdt, tfdt, "第 $i 段应与前一段无缝衔接")
            val trun = trafTrun(bytes, traf)
            val count = readInt(bytes, trun.start + 12)
            var sum = 0L
            for (k in 0 until count) sum += readInt(bytes, trun.start + 20 + k * 12)
            expectedNextTfdt = tfdt + sum
        }
    }

    @Test
    fun `Segmenter 空转 flush 不产生空段`() {
        val segments = ArrayList<ByteArray>()
        val seg = FragmentedMp4AvSegmenter(
            muxer(), MediaTimeline(), onSegment = { segments.add(it) },
        )
        seg.flush()
        assertTrue(segments.isEmpty())
    }

    @Test
    fun `缺少 SPS PPS 时构造初始化段会失败`() {
        val bad = FragmentedMp4AvMuxer(640, 480, 30, ByteArray(0), ByteArray(0), null)
        var failed = false
        runCatching { bad.buildInitSegment() }.onFailure { failed = true }
        assertTrue(failed)
        assertFalse(bad.codecMime.contains("mp4a"))
    }

    @Test
    fun `Segmenter 丢弃早于已锁定原点的迟到音频帧，避免音画永久偏移`() {
        val segments = ArrayList<ByteArray>()
        val timeline = MediaTimeline()
        val seg = FragmentedMp4AvSegmenter(
            muxer(), timeline, onSegment = { segments.add(it) }, flushSpanMs = 100,
        )
        // 视频 IDR 先锁定原点在 2000ms
        seg.addVideo(ByteArray(16), 2000, true)
        seg.flush()
        assertEquals(1, segments.size)
        assertEquals(2000L, timeline.current)

        // 异步 AAC 编码滞后吐出一批早于 2000ms 的音频帧 + 之后的正常音频帧
        for (ts in listOf(1500L, 1521L, 1542L, 1980L, 2010L, 2031L)) {
            seg.addAudio(ByteArray(16), ts)
        }
        seg.flush()
        assertEquals(2, segments.size)

        val audioSeg = segments[1]
        val traf = parseBoxes(audioSeg)[0].children(audioSeg).first { it.type == "traf" }
        assertEquals(2, trafTrackId(audioSeg, traf))
        // 只保留 2010ms 和 2031ms 两帧，tfdt = 10ms = 480 ticks @ 48kHz
        assertEquals(480L, trafTfdt(audioSeg, traf))
        val trun = trafTrun(audioSeg, traf)
        assertEquals(2, readInt(audioSeg, trun.start + 12))
    }

    @Test
    fun `High Profile SPS 在 avcC 尾部附加 4 字节扩展`() {
        val highSps = byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x2A, 0xAC.toByte())
        val baseInit = muxer(withAudio = false).buildInitSegment()
        val highInit = FragmentedMp4AvMuxer(
            width = 1920, height = 1080, fps = 30, sps = highSps, pps = pps, audio = null,
        ).buildInitSegment()

        fun findAvcC(data: ByteArray): ByteArray {
            val idx = data.indexOfAscii("avcC")
            assertTrue(idx >= 4, "应包含 avcC box")
            val size = readInt(data, idx - 4)
            return data.copyOfRange(idx - 4, idx - 4 + size)
        }

        val baseAvcC = findAvcC(baseInit)
        val highAvcC = findAvcC(highInit)
        assertEquals(baseAvcC.size + 4, highAvcC.size, "High Profile avcC 应比同长度 Baseline 多 4 字节")
        assertEquals(0xFD.toByte(), highAvcC[highAvcC.size - 4])
        assertEquals(0xF8.toByte(), highAvcC[highAvcC.size - 3])
        assertEquals(0xF8.toByte(), highAvcC[highAvcC.size - 2])
        assertEquals(0x00.toByte(), highAvcC[highAvcC.size - 1])
    }

    private fun ByteArray.indexOfAscii(s: String): Int {
        val target = s.toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..size - target.size) {
            for (j in target.indices) if (this[i + j] != target[j]) continue@outer
            return i
        }
        return -1
    }
}
