package com.jzh.locoview.media.transport.web

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 单文件、单 MediaSource 的**音视频合流** fMP4 封装器。
 *
 * 浏览器端只挂一个 SourceBuffer（`video/mp4; codecs="avc1...,mp4a.40.2"`），
 * `<video>` 元素同时输出画面和声音，因此音量、静音、画中画、全屏都由
 * 浏览器原生播放器统一处理。独立的 `<audio>` 元素不再需要。
 *
 * ## 结构
 * ```
 * ftyp | moov(mvhd, video trak, audio trak, mvex) | [moof(video traf?, audio traf?) + mdat]...
 * ```
 * - 两条轨的 timescale 都是 1000（毫秒），`tfdt` 由上层减去同一个
 *   共享时间轴原点后传入；
 * - 每个媒体段的 `moof` 可以只含其中一条轨（例如纯音频段），
 *   浏览器允许这种稀疏分片；
 * - 视频样本是 AVCC（4 字节长度前缀），音频样本是裸 AAC access unit。
 */
class FragmentedMp4AvMuxer(
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val sps: ByteArray,
    private val pps: ByteArray,
    private val audio: AudioConfig?,
) {
    class AudioConfig(
        val sampleRate: Int,
        val channels: Int,
        val audioSpecificConfig: ByteArray,
        val bitrate: Int = 128_000,
    )

    class VideoSample(
        val data: ByteArray,
        val captureTimeMs: Long,
        val keyFrame: Boolean,
    )

    class AudioSample(
        val data: ByteArray,
        val captureTimeMs: Long,
    )

    companion object {
        const val TIMESCALE = 1000
        /** AAC-LC 每帧严格对应 1024 个 PCM 采样点；音频轨 mdhd 使用采样率作 timescale 即可零舍入误差。 */
        const val AAC_FRAME_SAMPLES = 1024
        private const val VIDEO_TRACK_ID = 1
        private const val AUDIO_TRACK_ID = 2
    }

    private data class Sample(val size: Int, val durationMs: Int, val flags: Int)

    private var sequenceNumber = 1
    private val defaultVideoDurationMs: Int =
        if (fps in 1..240) maxOf(1, 1000 / fps) else 33

    val audioSampleRate: Int? get() = audio?.sampleRate
    val defaultVideoFrameDurationMs: Int get() = defaultVideoDurationMs

    /** 浏览器 `addSourceBuffer()` 需要的完整 MIME。 */
    val codecMime: String
        get() {
            val payload = stripStartCode(sps)
            val hex = { n: Int -> "%02x".format(n and 0xFF) }
            val avc = "avc1." + hex(if (payload.size >= 4) payload[1].toInt() else 0x42) +
                hex(if (payload.size >= 4) payload[2].toInt() else 0x00) +
                hex(if (payload.size >= 4) payload[3].toInt() else 0x1F)
            return if (audio != null) "video/mp4; codecs=\"$avc,mp4a.40.2\""
            else "video/mp4; codecs=\"$avc\""
        }

    fun buildInitSegment(): ByteArray {
        require(width > 0 && height > 0) { "视频尺寸不可用" }
        require(sps.isNotEmpty() && pps.isNotEmpty()) { "缺少 SPS/PPS" }
        val out = ByteArrayOutputStream(2048)
        out.write(buildFtyp())
        out.write(buildMoov())
        return out.toByteArray()
    }

    /**
     * @param videoDecodeTimeMs 本段首个视频样本相对共享时间轴原点的时刻（视频 timescale=1000）
     * @param audioDecodeTimeMs 本段首个音频样本相对共享时间轴原点的时刻（ms；若提供 [audioDecodeTimeTicks] 则优先用后者）
     * @param videoDurationsMs 可选：上层已按下一帧时刻算好的每帧时长（ms），避免段尾帧猜测时长留下空洞
     * @param audioDecodeTimeTicks 可选：音频轨精确采样点时刻（单位 = audio sampleRate），消除毫秒截断
     */
    fun buildMediaSegment(
        videoSamples: List<VideoSample>,
        videoDecodeTimeMs: Long,
        audioSamples: List<AudioSample>,
        audioDecodeTimeMs: Long,
        videoDurationsMs: List<Int>? = null,
        audioDecodeTimeTicks: Long? = null,
    ): ByteArray {
        require(videoSamples.isNotEmpty() || audioSamples.isNotEmpty()) { "媒体段不能为空" }
        val video = if (videoDurationsMs != null) {
            require(videoDurationsMs.size == videoSamples.size) { "视频时长数量与样本数不一致" }
            videoDurationsMs
        } else {
            samplesOf(videoSamples.map { it.captureTimeMs }, defaultVideoDurationMs)
        }
        val audioRate = audio?.sampleRate ?: 48_000
        val audioBaseTicks = (
            audioDecodeTimeTicks ?: (audioDecodeTimeMs.coerceAtLeast(0) * audioRate / TIMESCALE)
        ).coerceAtLeast(0)

        val videoPayload = ByteArrayOutputStream(videoSamples.sumOf { it.data.size })
        videoSamples.forEach { videoPayload.write(it.data) }
        val audioPayload = ByteArrayOutputStream(audioSamples.sumOf { it.data.size })
        audioSamples.forEach { audioPayload.write(it.data) }

        val videoTrafProbe = if (videoSamples.isEmpty()) null else buildVideoTraf(
            samples = video.mapIndexed { i, d ->
                Sample(videoSamples[i].data.size, d, if (videoSamples[i].keyFrame) 0x02000000 else 0x01010000)
            },
            baseTimeMs = videoDecodeTimeMs.coerceAtLeast(0),
            dataOffset = 0,
        )
        val audioTrafProbe = if (audioSamples.isEmpty()) null else buildAudioTraf(
            samples = audioSamples.map { s -> Sample(s.data.size, AAC_FRAME_SAMPLES, 0x02000000) },
            baseTimeTicks = audioBaseTicks,
            dataOffset = 0,
        )

        val mfhd = box("mfhd", ByteArrayOutputStream(16).apply {
            write(byteArrayOf(0, 0, 0, 0))
            write(intBytes(sequenceNumber))
        }.toByteArray())
        val moofLen = 8 + mfhd.size + (videoTrafProbe?.size ?: 0) + (audioTrafProbe?.size ?: 0)
        val videoDataOffset = moofLen + 8
        val audioDataOffset = moofLen + 8 + videoPayload.size()

        val videoTraf = if (videoSamples.isEmpty()) null else buildVideoTraf(
            samples = video.mapIndexed { i, d ->
                Sample(videoSamples[i].data.size, d, if (videoSamples[i].keyFrame) 0x02000000 else 0x01010000)
            },
            baseTimeMs = videoDecodeTimeMs.coerceAtLeast(0),
            dataOffset = videoDataOffset,
        )
        val audioTraf = if (audioSamples.isEmpty()) null else buildAudioTraf(
            samples = audioSamples.map { s -> Sample(s.data.size, AAC_FRAME_SAMPLES, 0x02000000) },
            baseTimeTicks = audioBaseTicks,
            dataOffset = audioDataOffset,
        )
        check((videoTraf?.size ?: 0) == (videoTrafProbe?.size ?: 0))
        check((audioTraf?.size ?: 0) == (audioTrafProbe?.size ?: 0))

        val moofBody = ByteArrayOutputStream(moofLen)
        moofBody.write(mfhd)
        videoTraf?.let { moofBody.write(it) }
        audioTraf?.let { moofBody.write(it) }

        val out = ByteArrayOutputStream(moofLen + 8 + videoPayload.size() + audioPayload.size())
        out.write(box("moof", moofBody.toByteArray()))
        val mdat = ByteArrayOutputStream(8 + videoPayload.size() + audioPayload.size())
        mdat.write(intBytes(8 + videoPayload.size() + audioPayload.size()))
        mdat.write("mdat".toByteArray(Charsets.US_ASCII))
        mdat.write(videoPayload.toByteArray())
        mdat.write(audioPayload.toByteArray())
        out.write(mdat.toByteArray())
        sequenceNumber++
        return out.toByteArray()
    }

    /** 样本时长取"到下一个样本的间隔"；最后一条沿用前一个间隔，避免每段末尾留缝。 */
    private fun samplesOf(captures: List<Long>, defaultMs: Int): List<Int> {
        if (captures.isEmpty()) return emptyList()
        if (captures.size == 1) return listOf(defaultMs)
        val durations = ArrayList<Int>(captures.size)
        for (i in 0 until captures.size - 1) {
            durations.add((captures[i + 1] - captures[i]).toInt().coerceIn(1, 1000))
        }
        durations.add(durations.last())
        return durations
    }

    // ════════════════════════ 初始化段 ════════════════════════

    private fun buildFtyp(): ByteArray {
        val payload = ByteArrayOutputStream(32)
        payload.write("isom".toByteArray(Charsets.US_ASCII))
        payload.write(intBytes(0x200))
        payload.write("isom".toByteArray(Charsets.US_ASCII))
        payload.write("iso2".toByteArray(Charsets.US_ASCII))
        payload.write("avc1".toByteArray(Charsets.US_ASCII))
        payload.write("mp41".toByteArray(Charsets.US_ASCII))
        return box("ftyp", payload.toByteArray())
    }

    private fun buildMoov(): ByteArray {
        val moov = ByteArrayOutputStream(2048)
        moov.write(buildMvhd())
        moov.write(buildVideoTrak())
        audio?.let { moov.write(buildAudioTrak(it)) }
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
        b.write(intBytes(if (audio != null) 3 else 2))
        return box("mvhd", b.toByteArray())
    }

    private fun buildVideoTrak(): ByteArray {
        val trak = ByteArrayOutputStream(512)
        trak.write(buildTkhd(VIDEO_TRACK_ID, volume = 0, w = width, h = height))
        val mdia = ByteArrayOutputStream(512)
        mdia.write(buildMdhd(TIMESCALE))
        mdia.write(buildHdlr("vide"))
        val minf = ByteArrayOutputStream(256)
        val vmhd = ByteArrayOutputStream(16)
        vmhd.write(byteArrayOf(0, 0, 0, 1))
        vmhd.write(repeatBytes(0, 8))
        minf.write(box("vmhd", vmhd.toByteArray()))
        minf.write(buildDinf())
        val stbl = ByteArrayOutputStream(256)
        val stsd = ByteArrayOutputStream(200)
        stsd.write(byteArrayOf(0, 0, 0, 0))
        stsd.write(intBytes(1))
        stsd.write(buildAvc1())
        stbl.write(box("stsd", stsd.toByteArray()))
        stbl.write(box("stts", ByteArray(8)))
        stbl.write(box("stsc", ByteArray(8)))
        stbl.write(box("stsz", ByteArray(12)))
        stbl.write(box("stco", ByteArray(8)))
        minf.write(box("stbl", stbl.toByteArray()))
        mdia.write(box("minf", minf.toByteArray()))
        trak.write(box("mdia", mdia.toByteArray()))
        return box("trak", trak.toByteArray())
    }

    private fun buildAudioTrak(cfg: AudioConfig): ByteArray {
        val trak = ByteArrayOutputStream(512)
        trak.write(buildTkhd(AUDIO_TRACK_ID, volume = 0x0100, w = 0, h = 0))
        val mdia = ByteArrayOutputStream(512)
        mdia.write(buildMdhd(cfg.sampleRate))
        mdia.write(buildHdlr("soun"))
        val minf = ByteArrayOutputStream(256)
        minf.write(box("smhd", ByteArray(8)))
        minf.write(buildDinf())
        val stbl = ByteArrayOutputStream(256)
        val stsd = ByteArrayOutputStream(200)
        stsd.write(byteArrayOf(0, 0, 0, 0))
        stsd.write(intBytes(1))
        stsd.write(buildMp4a(cfg))
        stbl.write(box("stsd", stsd.toByteArray()))
        stbl.write(box("stts", ByteArray(8)))
        stbl.write(box("stsc", ByteArray(8)))
        stbl.write(box("stsz", ByteArray(12)))
        stbl.write(box("stco", ByteArray(8)))
        minf.write(box("stbl", stbl.toByteArray()))
        mdia.write(box("minf", minf.toByteArray()))
        trak.write(box("mdia", mdia.toByteArray()))
        return box("trak", trak.toByteArray())
    }

    private fun buildTkhd(trackId: Int, volume: Int, w: Int, h: Int): ByteArray {
        val b = ByteArrayOutputStream(96)
        b.write(byteArrayOf(0, 0, 0, 7))
        b.write(intBytes(0)); b.write(intBytes(0))
        b.write(intBytes(trackId))
        b.write(intBytes(0))
        b.write(intBytes(0))
        b.write(repeatBytes(0, 8))
        b.write(shortBytes(0))
        b.write(shortBytes(0))
        b.write(shortBytes(volume))
        b.write(shortBytes(0))
        repeat(9) { i -> b.write(intBytes(if (i == 0 || i == 4 || i == 8) 0x00010000 else 0)) }
        b.write(intBytes(w shl 16))
        b.write(intBytes(h shl 16))
        return box("tkhd", b.toByteArray())
    }

    private fun buildMdhd(timescale: Int): ByteArray {
        val b = ByteArrayOutputStream(32)
        b.write(byteArrayOf(0, 0, 0, 0))
        b.write(intBytes(0)); b.write(intBytes(0))
        b.write(intBytes(timescale))
        b.write(intBytes(0))
        b.write(shortBytes(0x55C4))
        b.write(shortBytes(0))
        return box("mdhd", b.toByteArray())
    }

    private fun buildHdlr(type: String): ByteArray {
        val b = ByteArrayOutputStream(48)
        b.write(byteArrayOf(0, 0, 0, 0))
        b.write(intBytes(0))
        b.write(type.toByteArray(Charsets.US_ASCII))
        b.write(repeatBytes(0, 12))
        b.write("LoCoView".toByteArray(Charsets.US_ASCII))
        b.write(byteArrayOf(0))
        return box("hdlr", b.toByteArray())
    }

    private fun buildDinf(): ByteArray {
        val dref = ByteArrayOutputStream(32)
        dref.write(byteArrayOf(0, 0, 0, 0))
        dref.write(intBytes(1))
        dref.write(box("url ", byteArrayOf(0, 0, 0, 1)))
        val dinf = ByteArrayOutputStream(48)
        dinf.write(box("dref", dref.toByteArray()))
        return box("dinf", dinf.toByteArray())
    }

    private fun buildAvc1(): ByteArray {
        val b = ByteArrayOutputStream(160)
        b.write(repeatBytes(0, 6))
        b.write(shortBytes(1))
        b.write(repeatBytes(0, 16))
        b.write(shortBytes(width))
        b.write(shortBytes(height))
        b.write(intBytes(0x00480000))
        b.write(intBytes(0x00480000))
        b.write(intBytes(0))
        b.write(shortBytes(1))
        b.write(repeatBytes(0, 32))
        b.write(shortBytes(0x0018))
        b.write(shortBytes(0xFFFF))
        b.write(buildAvcC())
        return box("avc1", b.toByteArray())
    }

    private fun buildAvcC(): ByteArray {
        val spsPayload = stripStartCode(sps)
        val ppsPayload = stripStartCode(pps)
        val profileIdc = (if (spsPayload.size >= 4) spsPayload[1].toInt() else 0x42) and 0xFF
        val b = ByteArrayOutputStream(64)
        b.write(byteArrayOf(1))
        b.write(profileIdc)
        b.write((if (spsPayload.size >= 4) spsPayload[2].toInt() else 0x00) and 0xFF)
        b.write((if (spsPayload.size >= 4) spsPayload[3].toInt() else 0x1F) and 0xFF)
        b.write(byteArrayOf(0xFF.toByte()))
        b.write(byteArrayOf(0xE1.toByte()))
        b.write(shortBytes(spsPayload.size))
        b.write(spsPayload)
        b.write(byteArrayOf(1))
        b.write(shortBytes(ppsPayload.size))
        b.write(ppsPayload)
        // ISO/IEC 14496-15 §5.2.4.1.1：High Profile 需附加 4 字节 chroma/bit-depth/spsExt，
        // 否则 Safari/Firefox 严格解析器会拒播。
        if (profileIdc == 100 || profileIdc == 110 || profileIdc == 122 || profileIdc == 144 || profileIdc == 244) {
            b.write(byteArrayOf(0xFD.toByte(), 0xF8.toByte(), 0xF8.toByte(), 0x00))
        }
        return box("avcC", b.toByteArray())
    }

    private fun buildMp4a(cfg: AudioConfig): ByteArray {
        val b = ByteArrayOutputStream(160)
        b.write(repeatBytes(0, 6))
        b.write(shortBytes(1))
        b.write(repeatBytes(0, 8))
        b.write(shortBytes(cfg.channels))
        b.write(shortBytes(16))
        b.write(shortBytes(0))
        b.write(shortBytes(0))
        b.write(intBytes(cfg.sampleRate shl 16))
        b.write(buildEsds(cfg))
        return box("mp4a", b.toByteArray())
    }

    private fun buildEsds(cfg: AudioConfig): ByteArray {
        val dsi = descriptor(0x05, cfg.audioSpecificConfig)
        val dcdPayload = ByteArrayOutputStream(32)
        dcdPayload.write(0x40)
        dcdPayload.write(0x15)
        dcdPayload.write(byteArrayOf(0, 0, 0))
        dcdPayload.write(intBytes(cfg.bitrate))
        dcdPayload.write(intBytes(cfg.bitrate))
        dcdPayload.write(dsi)
        val dcd = descriptor(0x04, dcdPayload.toByteArray())
        val sl = descriptor(0x06, byteArrayOf(0x02))
        val esPayload = ByteArrayOutputStream(64)
        esPayload.write(shortBytes(AUDIO_TRACK_ID))
        esPayload.write(byteArrayOf(0))
        esPayload.write(dcd)
        esPayload.write(sl)
        val es = descriptor(0x03, esPayload.toByteArray())
        return box("esds", ByteArray(4) + es)
    }

    private fun buildMvex(): ByteArray {
        val mvex = ByteArrayOutputStream(96)
        mvex.write(trex(VIDEO_TRACK_ID, defaultVideoDurationMs))
        audio?.let { mvex.write(trex(AUDIO_TRACK_ID, AAC_FRAME_SAMPLES)) }
        return box("mvex", mvex.toByteArray())
    }

    private fun trex(trackId: Int, defaultDuration: Int): ByteArray {
        val b = ByteArrayOutputStream(32)
        b.write(byteArrayOf(0, 0, 0, 0))
        b.write(intBytes(trackId))
        b.write(intBytes(1))
        b.write(intBytes(defaultDuration))
        b.write(intBytes(0))
        b.write(intBytes(0))
        return box("trex", b.toByteArray())
    }

    // ════════════════════════ 媒体段 ════════════════════════

    private fun buildVideoTraf(
        samples: List<Sample>,
        baseTimeMs: Long,
        dataOffset: Int,
    ): ByteArray {
        val b = ByteArrayOutputStream(256 + samples.size * 16)
        b.write(buildTfhd(VIDEO_TRACK_ID))
        b.write(buildTfdt(baseTimeMs))
        b.write(buildTrun(samples, dataOffset))
        return box("traf", b.toByteArray())
    }

    private fun buildAudioTraf(
        samples: List<Sample>,
        baseTimeTicks: Long,
        dataOffset: Int,
    ): ByteArray {
        val b = ByteArrayOutputStream(256 + samples.size * 16)
        b.write(buildTfhd(AUDIO_TRACK_ID))
        b.write(buildTfdt(baseTimeTicks))
        b.write(buildTrun(samples, dataOffset))
        return box("traf", b.toByteArray())
    }

    private fun buildTfhd(trackId: Int): ByteArray {
        val b = ByteArrayOutputStream(16)
        b.write(byteArrayOf(0, 0x02, 0, 0)) // default-base-is-moof
        b.write(intBytes(trackId))
        return box("tfhd", b.toByteArray())
    }

    private fun buildTfdt(baseTimeMs: Long): ByteArray {
        val b = ByteArrayOutputStream(16)
        b.write(byteArrayOf(1, 0, 0, 0))
        b.write(longBytes(baseTimeMs))
        return box("tfdt", b.toByteArray())
    }

    private fun buildTrun(samples: List<Sample>, dataOffset: Int): ByteArray {
        val b = ByteArrayOutputStream(64 + samples.size * 16)
        b.write(byteArrayOf(0, 0x00, 0x07, 0x01))
        b.write(intBytes(samples.size))
        b.write(intBytes(dataOffset))
        samples.forEach {
            b.write(intBytes(it.durationMs))
            b.write(intBytes(it.size))
            b.write(intBytes(it.flags))
        }
        return box("trun", b.toByteArray())
    }

    // ════════════════════════ 工具 ════════════════════════

    private fun descriptor(tag: Int, payload: ByteArray): ByteArray {
        require(payload.size < 128) { "descriptor 过长: ${payload.size}" }
        return byteArrayOf(tag.toByte(), payload.size.toByte()) + payload
    }

    private fun stripStartCode(data: ByteArray): ByteArray {
        var i = 0
        while (i + 1 < data.size && data[i] == 0.toByte()) i++
        return if (i < data.size && data[i] == 1.toByte()) data.copyOfRange(i + 1, data.size) else data
    }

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
