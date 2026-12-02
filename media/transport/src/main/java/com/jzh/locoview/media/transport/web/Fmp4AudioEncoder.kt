package com.jzh.locoview.media.transport.web

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import com.jzh.locoview.core.common.L

/**
 * 把共享者传来的 PCM 编成 AAC，并封装成浏览器 MSE 可播放的纯音频 fMP4。
 *
 * 为什么会在这里转码，而不是让共享者直接发 AAC：
 * - App 内观众仍然吃原始 PCM（音画同步与 AudioTrack 都依赖它）；
 * - 浏览器 MSE 不支持 PCM，必须 AAC / Opus；
 * - 门户是应用级代理，替浏览器做一次转码，不需要改共享协议，
 *   也不会影响 Android 观众。
 *
 * 每个浏览器会话一条编码器。AAC 编码延迟很低，单会话 CPU 占用可接受；
 * 会话上限 8，实际并发通常只有 1–2 个浏览器。
 *
 * 时间戳：输入 PTS 取自共享者的 `captureNanos`，输出 PTS 原样交给 muxer。
 * 视频与音频共用一个 [MediaTimeline] 原点，同一 SourceBuffer 里的两条轨才能对齐。
 */
class Fmp4AudioEncoder(
    private val onInit: (ByteArray) -> Unit = {},
    private val onSegment: (ByteArray) -> Unit = {},
    private val onError: (String) -> Unit = {},
    private val timeline: MediaTimeline = MediaTimeline(),
    /**
     * 原始样本模式：只把 AudioSpecificConfig 和 AAC 帧交给上层，由上层与视频合流。
     */
    private val onRawConfig: ((audioSpecificConfig: ByteArray) -> Unit)? = null,
    private val onRawSample: ((aac: ByteArray, captureMs: Long) -> Unit)? = null,
) {
    private var codec: MediaCodec? = null
    private var muxer: FragmentedMp4AudioMuxer? = null
    private var sampleRate = 48_000
    private var channels = 2
    private var bitrate = 128_000
    private var audioSpecificConfig: ByteArray? = null
    private var carry = ByteArray(0)
    private var pending = ArrayList<FragmentedMp4AudioMuxer.Frame>(16)
    private var early = ArrayList<FragmentedMp4AudioMuxer.Frame>(16)
    private var errorReported = false
    private var framesOutput = 0L
    private var axisLogged = false

    private val rawMode: Boolean
        get() = onRawConfig != null && onRawSample != null

    /** 诊断计数：定位浏览器音频无声音时，卡在采集、编码还是封装。 */
    var pcmCalls = 0L
        private set
    var inputsQueued = 0L
        private set
    var outputsSeen = 0L
        private set
    var framesDroppedOld = 0L
        private set

    val isConfigured: Boolean
        @Synchronized get() = codec != null

    @Synchronized
    fun configure(sampleRate: Int, channels: Int, bitrate: Int = 128_000): Boolean {
        if (codec != null) return true
        if (sampleRate <= 0 || channels !in 1..2) {
            reportError("共享者的音频参数不可用（${sampleRate}Hz x$channels）")
            return false
        }
        this.sampleRate = sampleRate
        this.channels = channels
        this.bitrate = bitrate.coerceIn(48_000, 256_000)
        return try {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                sampleRate,
                channels,
            ).apply {
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, this@Fmp4AudioEncoder.bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            codec = c
            L.i(TAG, "AAC 编码器就绪 ${sampleRate}Hz x$channels ${this.bitrate}bps")
            true
        } catch (t: Throwable) {
            L.w(TAG, "AAC 编码器不可用: ${t.message}", t)
            reportError("浏览器音频转码不可用：${t.message ?: "设备缺少 AAC 编码器"}")
            false
        }
    }

    /**
     * 送入一批 PCM 16-bit LE（共享者的采集缓冲，可能不是 AAC 帧长的整数倍）。
     */
    @Synchronized
    fun onPcm(pcm: ByteArray, captureMs: Long) {
        val c = codec ?: return
        if (pcm.isEmpty()) return
        pcmCalls++
        val bytesPerFrame = channels * 2
        val data = if (carry.isEmpty()) pcm else carry + pcm
        carry = ByteArray(0)
        val usable = data.size - data.size % bytesPerFrame
        if (usable <= 0) {
            carry = data
            return
        }
        var offset = 0
        var stalled = 0
        while (offset < usable) {
            val index = try {
                c.dequeueInputBuffer(10_000)
            } catch (t: Throwable) {
                reportError("AAC 编码失败：${t.message}")
                return
            }
            if (index < 0) {
                drainLocked(c)
                stalled++
                if (stalled > 8) {
                    // 编码器持续不接收输入：丢掉这批，避免接收线程卡死。
                    L.w(TAG, "AAC 输入缓冲长时间不可用，丢弃 ${usable - offset} 字节")
                    break
                }
                continue
            }
            stalled = 0
            val input = c.getInputBuffer(index)
            if (input == null) {
                runCatching { c.queueInputBuffer(index, 0, 0, ptsUs(captureMs, offset, bytesPerFrame), 0) }
                break
            }
            input.clear()
            var n = minOf(usable - offset, input.remaining())
            n -= n % bytesPerFrame
            if (n <= 0) {
                c.queueInputBuffer(index, 0, 0, ptsUs(captureMs, offset, bytesPerFrame), 0)
                break
            }
            input.put(data, offset, n)
            c.queueInputBuffer(index, 0, n, ptsUs(captureMs, offset, bytesPerFrame), 0)
            inputsQueued++
            offset += n
            drainLocked(c)
        }
        if (usable < data.size) carry = data.copyOfRange(usable, data.size)
    }

    /** 把攒着的 AAC 帧刷成媒体段（静态/低帧率时由定时器调用）。 */
    @Synchronized
    fun flushPending() {
        flushLocked()
    }

    @Synchronized
    fun reset() {
        val c = codec
        codec = null
        runCatching { c?.stop() }
        runCatching { c?.release() }
        muxer = null
        audioSpecificConfig = null
        carry = ByteArray(0)
        pending.clear()
        early.clear()
        framesOutput = 0
        errorReported = false
    }

    private fun ptsUs(captureMs: Long, byteOffset: Int, bytesPerFrame: Int): Long {
        val base = captureMs.coerceAtLeast(0) * 1000
        val frames = byteOffset / bytesPerFrame
        return base + frames.toLong() * 1_000_000L / sampleRate
    }

    private fun drainLocked(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var guard = 0
        while (guard++ < 64) {
            val index = try {
                c.dequeueOutputBuffer(info, 0)
            } catch (t: Throwable) {
                reportError("AAC 输出失败：${t.message}")
                return
            }
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    applyFormat(c.outputFormat)
                }
                index >= 0 -> {
                    outputsSeen++
                    val out = c.getOutputBuffer(index)
                    if (out != null && info.size > 0) {
                        val data = ByteArray(info.size)
                        out.position(info.offset)
                        out.get(data)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            applyCsd(data)
                        } else {
                            acceptOutput(data, info.presentationTimeUs)
                        }
                    }
                    c.releaseOutputBuffer(index, false)
                }
            }
        }
    }

    private fun applyFormat(format: MediaFormat) {
        val buf = runCatching { format.getByteBuffer("csd-0") }.getOrNull() ?: return
        val csd = ByteArray(buf.remaining())
        buf.get(csd)
        applyCsd(csd)
    }

    private fun applyCsd(csd: ByteArray) {
        if (csd.isEmpty()) return
        if (audioSpecificConfig?.contentEquals(csd) == true) return
        audioSpecificConfig = csd.copyOf()
        if (rawMode) {
            onRawConfig?.invoke(csd)
            // 编码器在拿到 CSD 之前可能已经吐出几帧，按时间顺序补发。
            early.sortedBy { it.captureTimeMs }.forEach { onRawSample?.invoke(it.data, it.captureTimeMs) }
            early.clear()
            return
        }
        runCatching {
            muxer = FragmentedMp4AudioMuxer(
                sampleRate = sampleRate,
                channels = channels,
                audioSpecificConfig = csd,
                bitrate = bitrate,
            ).also { onInit(it.buildInitSegment()) }
            val origin = timeline.current
            if (origin >= 0) {
                early.filter { it.captureTimeMs >= origin }.forEach { pending.add(it) }
            } else {
                pending.addAll(early)
            }
            early.clear()
            flushLocked()
        }.onFailure {
            L.w(TAG, "音频初始化段失败: ${it.message}", it)
            reportError("浏览器音频初始化失败：${it.message}")
        }
    }

    private fun acceptOutput(data: ByteArray, ptsUs: Long) {
        val captureMs = if (ptsUs >= 0) ptsUs / 1000 else System.nanoTime() / 1_000_000
        val frame = FragmentedMp4AudioMuxer.Frame(data, captureMs)
        if (rawMode) {
            if (audioSpecificConfig == null) {
                if (early.size < 32) early.add(frame)
                return
            }
            onRawSample?.invoke(frame.data, frame.captureTimeMs)
            return
        }
        val origin = timeline.originFor(captureMs)
        if (!axisLogged) {
            axisLogged = true
            L.i(TAG, "音频时间轴 capture=$captureMs origin=$origin")
        }
        if (muxer == null) {
            if (early.size < 32) early.add(frame)
            return
        }
        if (captureMs < origin) {
            framesDroppedOld++
            return
        }
        pending.add(frame)
        framesOutput++
        if (pending.size >= FRAMES_PER_SEGMENT) flushLocked()
    }

    private fun flushLocked() {
        val m = muxer ?: return
        if (pending.isEmpty()) return
        val batch = pending
        pending = ArrayList(16)
        val origin = timeline.originFor(batch.first().captureTimeMs)
        val decodeMs = (batch.first().captureTimeMs - origin).coerceAtLeast(0)
        runCatching { onSegment(m.buildMediaSegment(batch, decodeMs)) }
            .onFailure { L.w(TAG, "生成音频段失败: ${it.message}", it) }
    }

    private fun reportError(message: String) {
        if (errorReported) return
        errorReported = true
        L.w(TAG, message)
        onError(message)
    }

    private companion object {
        const val TAG = "Fmp4AudioEncoder"
        const val FRAMES_PER_SEGMENT = 8
    }
}
