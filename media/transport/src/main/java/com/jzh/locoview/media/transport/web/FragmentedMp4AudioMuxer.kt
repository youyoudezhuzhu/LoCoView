package com.jzh.locoview.media.transport.web

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 把 AAC 编码帧封装成**纯音频 fMP4**，供浏览器 MSE 的第二个 SourceBuffer 播放。
 *
 * 为什么单独一条轨而不是和视频塞进同一个 fMP4：
 * - 视频 muxer 已经稳定，改多轨会同时动初始化段、tfdt 与样本表；
 * - MSE 允许一个 MediaSource 上挂多个 SourceBuffer，音频、视频各一条，
 *   时间轴按 `tfdt` 对齐即可；
 * - 音频帧到达节奏与视频不同（AAC 一帧约 21ms，视频一批 4 帧），
 *   分开打段更简单，也不会互相阻塞。
 *
 * 时间基使用 1000（毫秒）。音频与视频的 `tfdt` 都由共享者上报的采集时刻
 * 减去同一个 `MediaTimeline` 原点得到，因此两条 SourceBuffer 能对齐。
 */
class FragmentedMp4AudioMuxer(
    private val sampleRate: Int,
    private val channels: Int,
    /** MediaCodec 输出格式里的 `csd-0`（AudioSpecificConfig）。 */
    private val audioSpecificConfig: ByteArray,
    private val bitrate: Int = 128_000,
    private val trackId: Int = 1,
) {
    companion object {
        const val TIMESCALE = 1000
    }

    private class Sample(val offsetInMdat: Int, val size: Int, val durationMs: Int)

    private var sequenceNumber = 1

    /** AAC 一帧固定 1024 个采样；没有下一帧时间戳时用它兜底。 */
    private val defaultDurationMs: Int =
        ((1024L * TIMESCALE + sampleRate / 2) / sampleRate).toInt().coerceAtLeast(1)

    class Frame(
        /** 裸 AAC access unit（不含 ADTS 头）。 */
        val data: ByteArray,
        /** 采集时刻（毫秒，与视频共用同一时钟）。 */
        val captureTimeMs: Long,
    )

    fun buildInitSegment(): ByteArray {
        require(sampleRate > 0) { "sampleRate 必须大于 0" }
        require(channels > 0) { "channels 必须大于 0" }
        require(audioSpecificConfig.isNotEmpty()) { "缺少 AudioSpecificConfig" }
        val out = ByteArrayOutputStream(1024)
        out.write(buildFtyp())
        out.write(buildMoov())
        return out.toByteArray()
    }

    /**
     * @param decodeTimeMs 本段第一个样本的呈现时刻，**相对共享时间轴原点**。
     */
    fun buildMediaSegment(frames: List<Frame>, decodeTimeMs: Long): ByteArray {
        require(frames.isNotEmpty()) { "frames 不能为空" }
        val out = ByteArrayOutputStream(4096)
        val mdatPayload = ByteArrayOutputStream(4096)
        val samples = ArrayList<Sample>(frames.size)
        frames.forEachIndexed { i, f ->
            val offset = mdatPayload.size()
            mdatPayload.write(f.data)
            val endMs = if (i + 1 < frames.size) frames[i + 1].captureTimeMs else f.captureTimeMs + defaultDurationMs
            val duration = (endMs - f.captureTimeMs).toInt().coerceIn(1, 200)
            samples.add(Sample(offset, f.data.size, duration))
        }
        val moof = buildMoof(samples, decodeTimeMs.coerceAtLeast(0))
        out.write(moof)
        out.write(box("mdat", mdatPayload.toByteArray()))
        sequenceNumber++
        return out.toByteArray()
    }

    // ════════════════════════ 初始化段 ════════════════════════

    private fun buildFtyp(): ByteArray {
        val payload = ByteArrayOutputStream(32)
        payload.write("isom".toByteArray(Charsets.US_ASCII))
        payload.write(intBytes(0x200))
        payload.write("isom".toByteArray(Charsets.US_ASCII))
        payload.write("iso2".toByteArray(Charsets.US_ASCII))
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
        b.write(byteArrayOf(0, 0, 0, 0))
        b.write(intBytes(0)); b.write(intBytes(0))
        b.write(intBytes(TIMESCALE))
        b.write(intBytes(0))
        b.write(intBytes(0x00010000))
        b.write(shortBytes(0x0100))
        b.write(shortBytes(0))
        b.write(intBytes(0)); b.write(intBytes(0))
        repeat(9) { i -> b.write(intBytes(if (i == 0 || i == 4 || i == 8) 0x00010000 else 0)) }
        b.write(repeatBytes(0, 24))
        b.write(intBytes(trackId + 1))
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
        b.write(byteArrayOf(0, 0, 0, 7))
        b.write(intBytes(0)); b.write(intBytes(0))
        b.write(intBytes(trackId))
        b.write(intBytes(0))
        b.write(intBytes(0))
        b.write(repeatBytes(0, 8))
        b.write(shortBytes(0))        // layer
        b.write(shortBytes(0))        // alternate_group
        b.write(shortBytes(0x0100))   // volume 1.0（音频轨）
        b.write(shortBytes(0))
        repeat(9) { i -> b.write(intBytes(if (i == 0 || i == 4 || i == 8) 0x00010000 else 0)) }
        b.write(intBytes(0)); b.write(intBytes(0)) // width / height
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
        b.write(intBytes(0))
        b.write(shortBytes(0x55C4))   // und
        b.write(shortBytes(0))
        return box("mdhd", b.toByteArray())
    }

    private fun buildHdlr(): ByteArray {
        val b = ByteArrayOutputStream(48)
        b.write(byteArrayOf(0, 0, 0, 0))
        b.write(intBytes(0))
        b.write("soun".toByteArray(Charsets.US_ASCII))
        b.write(repeatBytes(0, 12))
        b.write("LoCoView".toByteArray(Charsets.US_ASCII))
        b.write(byteArrayOf(0))
        return box("hdlr", b.toByteArray())
    }

    private fun buildMinf(): ByteArray {
        val minf = ByteArrayOutputStream(256)
        // smhd：version/flags + balance + reserved
        minf.write(box("smhd", ByteArray(8)))
        val dref = ByteArrayOutputStream(32)
        dref.write(byteArrayOf(0, 0, 0, 0))
        dref.write(intBytes(1))
        dref.write(box("url ", byteArrayOf(0, 0, 0, 1)))
        val dinf = ByteArrayOutputStream(48)
        dinf.write(box("dref", dref.toByteArray()))
        minf.write(box("dinf", dinf.toByteArray()))
        minf.write(buildStbl())
        return box("minf", minf.toByteArray())
    }

    private fun buildStbl(): ByteArray {
        val stbl = ByteArrayOutputStream(256)
        val stsd = ByteArrayOutputStream(200)
        stsd.write(byteArrayOf(0, 0, 0, 0))
        stsd.write(intBytes(1))
        stsd.write(buildMp4a())
        stbl.write(box("stsd", stsd.toByteArray()))
        stbl.write(box("stts", ByteArray(8)))
        stbl.write(box("stsc", ByteArray(8)))
        stbl.write(box("stsz", ByteArray(12)))
        stbl.write(box("stco", ByteArray(8)))
        return box("stbl", stbl.toByteArray())
    }

    private fun buildMp4a(): ByteArray {
        val b = ByteArrayOutputStream(128)
        b.write(repeatBytes(0, 6))     // reserved
        b.write(shortBytes(1))         // data_reference_index
        b.write(repeatBytes(0, 8))     // reserved
        b.write(shortBytes(channels))
        b.write(shortBytes(16))        // samplesize
        b.write(shortBytes(0))         // pre_defined
        b.write(shortBytes(0))         // reserved
        b.write(intBytes(sampleRate shl 16)) // 16.16
        b.write(buildEsds())
        return box("mp4a", b.toByteArray())
    }

    /**
     * ESDS：ES_Descriptor → DecoderConfigDescriptor → DecoderSpecificInfo，
     * 末尾带 SLConfigDescriptor。AAC 的 objectTypeIndication 为 0x40，
     * streamType 为 Audio（0x05），字节组合是 0x15。
     */
    private fun buildEsds(): ByteArray {
        val dsi = descriptor(0x05, audioSpecificConfig)
        val dcdPayload = ByteArrayOutputStream(32)
        dcdPayload.write(0x40)
        dcdPayload.write(0x15)
        dcdPayload.write(byteArrayOf(0, 0, 0))          // bufferSizeDB
        dcdPayload.write(intBytes(bitrate))             // maxBitrate
        dcdPayload.write(intBytes(bitrate))             // avgBitrate
        dcdPayload.write(dsi)
        val dcd = descriptor(0x04, dcdPayload.toByteArray())
        val sl = descriptor(0x06, byteArrayOf(0x02))
        val esPayload = ByteArrayOutputStream(64)
        esPayload.write(shortBytes(trackId))            // ES_ID
        esPayload.write(byteArrayOf(0))                 // flags
        esPayload.write(dcd)
        esPayload.write(sl)
        val es = descriptor(0x03, esPayload.toByteArray())
        return box("esds", ByteArray(4) + es)
    }

    private fun descriptor(tag: Int, payload: ByteArray): ByteArray {
        // 本实现里所有 descriptor 都远小于 128 字节，用单字节长度即可。
        require(payload.size < 128) { "descriptor 过长: ${payload.size}" }
        return byteArrayOf(tag.toByte(), payload.size.toByte()) + payload
    }

    private fun buildMvex(): ByteArray {
        val trex = ByteArrayOutputStream(32)
        trex.write(byteArrayOf(0, 0, 0, 0))
        trex.write(intBytes(trackId))
        trex.write(intBytes(1))
        trex.write(intBytes(defaultDurationMs))
        trex.write(intBytes(0))
        trex.write(intBytes(0))
        return box("mvex", box("trex", trex.toByteArray()))
    }

    // ════════════════════════ 媒体段 ════════════════════════

    private fun buildMoof(samples: List<Sample>, decodeTimeMs: Long): ByteArray {
        val mfhd = ByteArrayOutputStream(16)
        mfhd.write(byteArrayOf(0, 0, 0, 0))
        mfhd.write(intBytes(sequenceNumber))
        val mfhdBox = box("mfhd", mfhd.toByteArray())

        val probeTraf = buildTraf(samples, decodeTimeMs, dataOffset = 0)
        val moofLen = 8 + mfhdBox.size + probeTraf.size
        val realDataOffset = moofLen + 8
        val finalTraf = buildTraf(samples, decodeTimeMs, realDataOffset)
        check(finalTraf.size == probeTraf.size) { "traf 尺寸不稳定" }

        val moof = ByteArrayOutputStream(moofLen)
        moof.write(mfhdBox)
        moof.write(finalTraf)
        val result = box("moof", moof.toByteArray())
        check(result.size == moofLen)
        return result
    }

    private fun buildTraf(samples: List<Sample>, decodeTimeMs: Long, dataOffset: Int): ByteArray {
        val b = ByteArrayOutputStream(256)
        val tfhd = ByteArrayOutputStream(16)
        tfhd.write(byteArrayOf(0, 0x02, 0, 0)) // default-base-is-moof
        tfhd.write(intBytes(trackId))
        b.write(box("tfhd", tfhd.toByteArray()))

        val tfdt = ByteArrayOutputStream(16)
        tfdt.write(byteArrayOf(1, 0, 0, 0))
        tfdt.write(longBytes(decodeTimeMs))
        b.write(box("tfdt", tfdt.toByteArray()))

        val trun = ByteArrayOutputStream(64 + samples.size * 16)
        trun.write(byteArrayOf(0, 0x00, 0x07, 0x01))
        trun.write(intBytes(samples.size))
        trun.write(intBytes(dataOffset))
        samples.forEach { s ->
            trun.write(intBytes(s.durationMs))
            trun.write(intBytes(s.size))
            // 音频样本都可独立解码，按同步样本标记。
            trun.write(intBytes(0x02000000))
        }
        b.write(box("trun", trun.toByteArray()))
        return box("traf", b.toByteArray())
    }

    // ════════════════════════ 工具 ════════════════════════

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + payload.size)
        out.write(intBytes(8 + payload.size))
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun intBytes(v: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()

    private fun shortBytes(v: Int): ByteArray =
        ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(v.toShort()).array()

    private fun longBytes(v: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()

    private fun repeatBytes(b: Int, n: Int): ByteArray = ByteArray(n) { b.toByte() }
}
