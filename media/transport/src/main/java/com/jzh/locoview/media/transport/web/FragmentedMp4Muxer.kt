package com.jzh.locoview.media.transport.web

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 把 H.264/H.265 的 Annex-B 码流封装成**分片 MP4（fMP4）**，供浏览器 MSE 播放。
 *
 * ## 为什么浏览器必须走 fMP4
 *
 * 浏览器不能直接"收 H.264 裸码流然后解码"——没有那个 API。
 * 唯一的路径是把码流封装成 MP4，通过 `MediaSource` + `SourceBuffer` 喂给 `<video>`。
 * 而点播 MP4 需要完整的 moov（索引在前），直播场景必须用 **fragmented MP4**
 * （moov + 连续的 moof+mdat 分片），才能边收边播。
 *
 * ## 结构
 *
 * ```
 * ftyp | moov(含 trak/avcC) | [moof + mdat] | [moof + mdat] | ...
 * ```
 *
 * - `ftyp` + `moov` 只发一次（初始化段，IniteSegment）；
 * - 之后每个"帧组"发一个 `moof + mdat`（MediaSegment）；
 * - 浏览器 `SourceBuffer.appendBuffer()` 吃这两段就能播。
 *
 * ## 局限（必须写清楚，不能假装支持）
 *
 * - 只支持 **单视频轨**。音频要另开一条（LoCoView 的浏览器模式第一版
 *   **只推视频**，音频后续用独立 SourceBuffer 或直接让浏览器放系统声音）。
 *   原因：音视频双轨的 muxer 复杂度高一个量级，且浏览器端要做音画同步。
 * - 只支持 H.264（`avc1`）。H.265（`hev1`）在浏览器 MSE 上支持极差
 *   （Chrome 基本不支持），所以浏览器模式**强制用 H.264**。
 * - 不做 B 帧重排（我们本来就没有 B 帧）。
 * - 时间戳用毫秒（`mvhd`/`mdhd` 用 1000 时基），够用且好算。
 *
 * ## 这是"从零写"，不是抄
 *
 * 实现依据 ISO/IEC 14496-12（ISOBMFF）与 14496-15（AVC in ISOBMFF）的公开规范，
 * 不依赖任何第三方 muxer 代码。
 */
class FragmentedMp4Muxer(
    private val width: Int,
    private val height: Int,
    /** 每秒帧数，用于计算 sample duration。 */
    private val fps: Int = 30,
    /** H.264 的 SPS/PPS（Annex-B 或裸 RBSP 均可，内部会规范化）。 */
    private val sps: ByteArray,
    private val pps: ByteArray,
    /** trackId，单片单轨固定 1。 */
    private val trackId: Int = 1,
) {
    companion object {
        /** 时间基：1000（毫秒）。 */
        const val TIMESCALE = 1000
        /** 兜底采样时长（毫秒）。实际时长按帧间隔算，这个只在拿不到间隔时用。 */
        const val FALLBACK_DURATION_MS = 33
    }

    /** 默认采样时长（毫秒），按 fps 算；fps 非法时退 33ms。 */
    private val defaultDurationMs: Int =
        if (fps in 1..240) maxOf(1, 1000 / fps) else FALLBACK_DURATION_MS

    /** 累积到当前 mdat 的样本（一帧一个）。 */
    private class Sample(val offsetInMdat: Int, val size: Int, val durationMs: Int, val isKey: Boolean)

    private var sequenceNumber = 1
    private var baseMediaDecodeTimeMs = 0L

    /** 每个样本的时长（毫秒）。因为帧率可能抖动，用"实际间隔"更准。 */
    private var lastFrameTimeMs = -1L

    /** 编码器配置是否就绪（没 SPS/PPS 就发不了 init 段）。 */
    val hasInitSegment: Boolean get() = sps.isNotEmpty() && pps.isNotEmpty()

    /**
     * 生成初始化段：`ftyp` + `moov`。
     *
     * 浏览器 `<video>` 拿到这段后就知道"这是什么编码、多大、多少个样轨"。
     */
    fun buildInitSegment(): ByteArray {
        val out = ByteArrayOutputStream(1024)
        out.write(buildFtyp())
        out.write(buildMoov())
        return out.toByteArray()
    }

    /**
     * 生成一个媒体段：`moof` + `mdat`。
     *
     * @param frames 一组连续帧（通常 1 帧也能独立成段，但 1 段含 3–10 帧更省开销）
     * @param startTimeMs 第一帧的时间戳（毫秒，单调递增）
     * @param decodeTimeMs 指定本段 `tfdt`（相对共享时间轴原点）；传负数时沿用
     *   内部累计值。浏览器门户用它把视频与音频对齐到同一个原点。
     */
    fun buildMediaSegment(
        frames: List<Frame>,
        startTimeMs: Long,
        decodeTimeMs: Long = -1L,
    ): ByteArray {
        require(frames.isNotEmpty()) { "frames 不能为空" }
        val out = ByteArrayOutputStream(4096)

        // 1) mdat 内容 + 每个样本的 offset
        val mdatPayload = ByteArrayOutputStream(4096)
        val samples = ArrayList<Sample>(frames.size)
        var durationAccum = 0
        frames.forEachIndexed { i, f ->
            val offset = mdatPayload.size()
            mdatPayload.write(f.data)
            val duration = nextDurationMs(f, startTimeMs, i)
            durationAccum += duration
            samples.add(Sample(offset, f.data.size, duration, f.keyFrame))
        }

        // 2) moof（先算大小，因为 trun 里要写 dataOffset = moof 长度 + 8）
        val baseTime = if (decodeTimeMs >= 0) decodeTimeMs else baseMediaDecodeTimeMs
        val moof = buildMoof(samples, durationAccum, baseTime)
        out.write(moof)
        // 3) mdat：8 字节头 + payload
        out.write(box("mdat", mdatPayload.toByteArray()))

        // 4) 推进时间基（下一段的 baseMediaDecodeTime）
        baseMediaDecodeTimeMs = baseTime + durationAccum
        sequenceNumber++
        return out.toByteArray()
    }

    /** 一帧。 */
    class Frame(
        /** AVCC 格式（长度前缀）的样本数据，**不含** 4 字节长度前缀。 */
        val data: ByteArray,
        /** 采集时刻（毫秒），用于算时长。 */
        val captureTimeMs: Long,
        val keyFrame: Boolean,
    )

    private fun nextDurationMs(frame: Frame, startTimeMs: Long, index: Int): Int {
        // 用"当前帧与上一帧的时间差"作为上一帧的时长；
        // 最后一帧用默认时长（下段来了会修正——MSE 对少量误差很宽容）。
        val currentMs = if (index == 0) startTimeMs else frame.captureTimeMs
        val dur = if (lastFrameTimeMs >= 0) (currentMs - lastFrameTimeMs).toInt().coerceIn(1, 200) else defaultDurationMs
        lastFrameTimeMs = currentMs
        return dur
    }

    // ════════════════════════ 盒子构造 ════════════════════════

    private fun buildFtyp(): ByteArray {
        val payload = ByteArrayOutputStream(32)
        payload.write("isom".toByteArray(Charsets.US_ASCII))
        payload.write(intBytes(0x200))       // minor version
        payload.write("isom".toByteArray(Charsets.US_ASCII))
        payload.write("iso2".toByteArray(Charsets.US_ASCII))
        payload.write("avc1".toByteArray(Charsets.US_ASCII))
        payload.write("mp41".toByteArray(Charsets.US_ASCII))
        return box("ftyp", payload.toByteArray())
    }

    private fun buildMoov(): ByteArray {
        val moov = ByteArrayOutputStream(1024)
        moov.write(buildMvhd())
        moov.write(buildTrak())
        moov.write(buildMvex())
        return box("moov", moov.toByteArray())
    }

    private fun buildMvhd(): ByteArray {
        val b = ByteArrayOutputStream(120)
        b.write(byteArrayOf(0, 0, 0, 0))     // version 0 + flags
        b.write(intBytes(0))                  // creation_time
        b.write(intBytes(0))                  // modification_time
        b.write(intBytes(TIMESCALE))          // timescale
        b.write(intBytes(0))                  // duration（分片模式下为 0）
        b.write(intBytes(0x00010000))         // rate 1.0
        b.write(shortBytes(0x0100))           // volume 1.0
        b.write(shortBytes(0))                // reserved
        b.write(intBytes(0)); b.write(intBytes(0)) // reserved
        // unity matrix
        repeat(9) { i ->
            b.write(intBytes(if (i == 0 || i == 4 || i == 8) 0x00010000 else 0))
        }
        b.write(repeatBytes(0, 24))           // pre_defined
        b.write(intBytes(trackId + 1))        // next_track_ID
        return box("mvhd", b.toByteArray())
    }

    private fun buildTrak(): ByteArray {
        val trak = ByteArrayOutputStream(512)
        trak.write(buildTkhd())
        trak.write(buildMdia())
        return box("trak", trak.toByteArray())
    }

    private fun buildTkhd(): ByteArray {
        val b = ByteArrayOutputStream(96)
        b.write(byteArrayOf(0, 0, 0, 7))  // version 0, flags = 7 (enabled|in movie|in preview)
        b.write(intBytes(0)); b.write(intBytes(0))
        b.write(intBytes(trackId))
        b.write(intBytes(0))              // reserved
        b.write(intBytes(0))              // duration
        b.write(repeatBytes(0, 8))        // reserved
        b.write(shortBytes(0))            // layer
        b.write(shortBytes(0))            // alternate_group
        b.write(shortBytes(0))            // volume（视频为 0）
        b.write(shortBytes(0))            // reserved
        repeat(9) { i -> b.write(intBytes(if (i == 0 || i == 4 || i == 8) 0x00010000 else 0)) }
        b.write(intBytes(width.toLong() shl 16))   // 16.16 fixed
        b.write(intBytes(height.toLong() shl 16))
        return box("tkhd", b.toByteArray())
    }

    private fun buildMdia(): ByteArray {
        val mdia = ByteArrayOutputStream(512)
        mdia.write(buildMdhd())
        mdia.write(buildHdlr())
        mdia.write(buildMinf())
        return box("mdia", mdia.toByteArray())
    }

    private fun buildMdhd(): ByteArray {
        val b = ByteArrayOutputStream(32)
        b.write(byteArrayOf(0, 0, 0, 0))
        b.write(intBytes(0)); b.write(intBytes(0))
        b.write(intBytes(TIMESCALE))
        b.write(intBytes(0))              // duration（分片模式 0）
        b.write(shortBytes(0x55C4))       // language = und
        b.write(shortBytes(0))            // pre_defined
        return box("mdhd", b.toByteArray())
    }

    private fun buildHdlr(): ByteArray {
        val b = ByteArrayOutputStream(48)
        b.write(byteArrayOf(0, 0, 0, 0))
        b.write(intBytes(0))              // pre_defined
        b.write("vide".toByteArray(Charsets.US_ASCII))
        b.write(repeatBytes(0, 12))       // reserved
        b.write("LoCoView".toByteArray(Charsets.US_ASCII))
        b.write(byteArrayOf(0))           // null 结尾
        return box("hdlr", b.toByteArray())
    }

    private fun buildMinf(): ByteArray {
        val minf = ByteArrayOutputStream(256)
        // vmhd：视频媒体头
        val vmhd = ByteArrayOutputStream(16)
        vmhd.write(byteArrayOf(0, 0, 0, 1))
        vmhd.write(repeatBytes(0, 8))
        minf.write(box("vmhd", vmhd.toByteArray()))
        // dinf/dref：单 URL 且自包含
        val dref = ByteArrayOutputStream(32)
        dref.write(byteArrayOf(0, 0, 0, 0))
        dref.write(intBytes(1))           // entry_count
        dref.write(box("url ", byteArrayOf(0, 0, 0, 1)))  // self-contained
        val dinf = ByteArrayOutputStream(48)
        dinf.write(box("dref", dref.toByteArray()))
        minf.write(box("dinf", dinf.toByteArray()))
        minf.write(buildStbl())
        return box("minf", minf.toByteArray())
    }

    private fun buildStbl(): ByteArray {
        val stbl = ByteArrayOutputStream(256)
        // stsd：一个 avc1 条目
        val stsd = ByteArrayOutputStream(200)
        stsd.write(byteArrayOf(0, 0, 0, 0))
        stsd.write(intBytes(1))           // entry_count
        stsd.write(buildAvc1())
        stbl.write(box("stsd", stsd.toByteArray()))
        // 分片模式下这些表都是空的
        stbl.write(box("stts", byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0)))
        stbl.write(box("stsc", byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0)))
        stbl.write(box("stsz", byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)))
        stbl.write(box("stco", byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0)))
        return box("stbl", stbl.toByteArray())
    }

    private fun buildAvc1(): ByteArray {
        val b = ByteArrayOutputStream(160)
        b.write(repeatBytes(0, 6))        // reserved
        b.write(shortBytes(1))            // data_reference_index
        b.write(repeatBytes(0, 16))       // pre_defined + reserved
        b.write(shortBytes(width))
        b.write(shortBytes(height))
        b.write(intBytes(0x00480000))     // horizresolution 72dpi
        b.write(intBytes(0x00480000))     // vertresolution
        b.write(intBytes(0))              // reserved
        b.write(shortBytes(1))            // frame_count
        b.write(repeatBytes(0, 32))       // compressorname
        b.write(shortBytes(0x0018))       // depth 24
        b.write(shortBytes(0xFFFF))       // pre_defined = -1
        b.write(buildAvcC())
        return box("avc1", b.toByteArray())
    }

    /** AVCDecoderConfigurationRecord（ISO 14496-15 §5.2.4.1）。 */
    private fun buildAvcC(): ByteArray {
        val spsPayload = stripStartCode(sps)
        val ppsPayload = stripStartCode(pps)
        val profileIdc = (if (spsPayload.size >= 4) spsPayload[1].toInt() else 0x42) and 0xFF
        val b = ByteArrayOutputStream(64)
        b.write(byteArrayOf(1))                       // configurationVersion
        // AVCProfileIndication / profile_compatibility / AVCLevelIndication 从 SPS 里取
        b.write(profileIdc)
        b.write((if (spsPayload.size >= 4) spsPayload[2].toInt() else 0x00) and 0xFF)
        b.write((if (spsPayload.size >= 4) spsPayload[3].toInt() else 0x1F) and 0xFF)
        b.write(byteArrayOf(0xFF.toByte()))           // lengthSizeMinusOne = 3（4 字节长度前缀）
        b.write(byteArrayOf(0xE1.toByte()))           // numOfSequenceParameterSets = 1
        b.write(shortBytes(spsPayload.size))
        b.write(spsPayload)
        b.write(byteArrayOf(1))                       // numOfPictureParameterSets
        b.write(shortBytes(ppsPayload.size))
        b.write(ppsPayload)
        // High Profile 需附加 4 字节 chroma/bit-depth/spsExt，兼容 Safari/Firefox。
        if (profileIdc == 100 || profileIdc == 110 || profileIdc == 122 || profileIdc == 144 || profileIdc == 244) {
            b.write(byteArrayOf(0xFD.toByte(), 0xF8.toByte(), 0xF8.toByte(), 0x00))
        }
        return box("avcC", b.toByteArray())
    }

    private fun buildMvex(): ByteArray {
        val trex = ByteArrayOutputStream(32)
        trex.write(byteArrayOf(0, 0, 0, 0))
        trex.write(intBytes(trackId))
        trex.write(intBytes(1))           // default_sample_description_index
        trex.write(intBytes(defaultDurationMs))  // default_sample_duration
        trex.write(intBytes(0))           // default_sample_size
        trex.write(intBytes(0))           // default_sample_flags
        val mvex = ByteArrayOutputStream(48)
        mvex.write(box("trex", trex.toByteArray()))
        return box("mvex", mvex.toByteArray())
    }

    private fun buildMoof(samples: List<Sample>, totalDuration: Int, baseTimeMs: Long): ByteArray {
        val mfhd = ByteArrayOutputStream(16)
        mfhd.write(byteArrayOf(0, 0, 0, 0))
        mfhd.write(intBytes(sequenceNumber))
        val mfhdBox = box("mfhd", mfhd.toByteArray())

        // 两遍构造：第一遍 dataOffset 写 0 占位，拿到 moof 的**稳定**长度；
        // 第二遍填入真实值。
        //
        // 这里曾经有过一个 bug：第一遍完全不写 dataOffset 字段（省 4 字节），
        // 导致算出的 moof 长度比实际小 4，dataOffset 偏移整段错位，
        // 浏览器会因越界读而整个不播且不给有意义的报错。
        // 修法就是"永远写出该字段"——尺寸恒定，两遍结果一致。
        // 单测「trun 的 dataOffset 正好指向 mdat 内第一帧数据」锁住了这个行为。
        val probeTraf = buildTraf(samples, totalDuration, baseTimeMs, dataOffset = 0)
        val moofLen = 8 + mfhdBox.size + probeTraf.size
        // dataOffset 是**相对 moof 起点**的偏移：moof 全长 + mdat 的 8 字节头
        val realDataOffset = moofLen + 8
        val finalTraf = buildTraf(samples, totalDuration, baseTimeMs, realDataOffset)

        check(finalTraf.size == probeTraf.size) {
            "traf 尺寸必须稳定（探测=${probeTraf.size}, 最终=${finalTraf.size}）"
        }

        val moof = ByteArrayOutputStream(moofLen)
        moof.write(mfhdBox)
        moof.write(finalTraf)
        val result = box("moof", moof.toByteArray())
        check(result.size == moofLen) { "moof 实际长度 ${result.size} 与计算值 $moofLen 不符" }
        return result
    }

    private fun buildTraf(
        samples: List<Sample>,
        totalDuration: Int,
        baseTimeMs: Long,
        dataOffset: Int,
    ): ByteArray {
        val b = ByteArrayOutputStream(256)
        // tfhd：default-base-is-moof
        val tfhd = ByteArrayOutputStream(24)
        tfhd.write(byteArrayOf(0, 0x02, 0, 0))  // flags 0x020000 = default-base-is-moof
        tfhd.write(intBytes(trackId))
        b.write(box("tfhd", tfhd.toByteArray()))

        // tfdt：baseMediaDecodeTime
        val tfdt = ByteArrayOutputStream(24)
        tfdt.write(byteArrayOf(1, 0, 0, 0))     // version 1（64 位时间）
        tfdt.write(longBytes(baseTimeMs))
        b.write(box("tfdt", tfdt.toByteArray()))

        // trun：样本列表
        val trun = ByteArrayOutputStream(64 + samples.size * 16)
        // version 0, flags = 0x000001(data-offset) | 0x000100(sample-duration)
        //   | 0x000200(sample-size) | 0x000400(sample-flags)
        trun.write(byteArrayOf(0, 0x00, 0x07, 0x01))
        trun.write(intBytes(samples.size))
        // 始终写出 dataOffset（见 buildMoof 的说明：尺寸必须恒定）
        trun.write(intBytes(dataOffset))
        samples.forEach { s ->
            trun.write(intBytes(s.durationMs))
            trun.write(intBytes(s.size))
            // sample_flags：关键帧 0x02000000（depends_on=2），非关键 0x01010000
            trun.write(intBytes(if (s.isKey) 0x02000000 else 0x01010000))
        }
        b.write(box("trun", trun.toByteArray()))
        return box("traf", b.toByteArray())
    }

    // ════════════════════════ 工具 ════════════════════════

    /** MP4 box：4 字节大小 + 4 字节类型 + payload。 */
    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + payload.size)
        out.write(intBytes(8 + payload.size))
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun intBytes(v: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()

    private fun intBytes(v: Long): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v.toInt()).array()

    private fun shortBytes(v: Int): ByteArray =
        ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(v.toShort()).array()

    private fun longBytes(v: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()

    private fun repeatBytes(b: Int, n: Int): ByteArray = ByteArray(n) { b.toByte() }

    /** 去掉 Annex-B 起始码（00 00 01 或 00 00 00 01）。 */
    private fun stripStartCode(data: ByteArray): ByteArray {
        var i = 0
        while (i + 2 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                return data.copyOfRange(i + 3, data.size)
            }
            if (i + 3 < data.size && data[i].toInt() == 0 && data[i + 1].toInt() == 0 &&
                data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1
            ) {
                return data.copyOfRange(i + 4, data.size)
            }
            i++
        }
        return data
    }
}
