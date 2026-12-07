package com.jzh.locoview.media.encoder

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import com.jzh.locoview.core.model.MediaSourceType
import com.jzh.locoview.core.model.SourceConfig
import com.jzh.locoview.core.model.VideoCodecPreference

/**
 * 编码器配置与能力协商。
 *
 * 设计原则（依据 TECHNICAL_RESEARCH §R03）：
 * - **不假设任何参数一定生效**：配完必须回读 `codec.getOutputFormat()` 校验；
 * - 优先 H.264（兼容性最好），H.265 仅在明确可用时使用；
 * - 低延迟优先：`KEY_LATENCY=1`、`KEY_PRIORITY=0`、`KEY_REPEAT_PREVIOUS_FRAME_AFTER`；
 * - 不使用 B 帧（实时场景 B 帧会引入额外重排延迟）。
 */
object VideoEncoderConfig {

    /** 画质档位。 */
    enum class Quality(val label: String, val width: Int, val height: Int, val fps: Int, val bitrate: Int) {
        SMOOTH("流畅 720P30", 1280, 720, 30, 5_000_000),
        HD("高清 1080P30", 1920, 1080, 30, 10_000_000),
        UHD("超清 1080P60", 1920, 1080, 60, 16_000_000),
        EXTREME("极清 1440P60", 2560, 1440, 60, 28_000_000),
        ORIGINAL("原画", 0, 0, 60, 24_000_000),
    }

    data class Negotiated(
        val mime: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrate: Int,
        val encoderName: String,
        /** 该编码器是否声明支持低延迟相关 key（不是所有设备都认）。 */
        val supportsLatencyKey: Boolean,
        /** 被裁剪的项（用于 UI 诚实告知用户）。 */
        val adjustments: List<String> = emptyList(),
    )

    /**
     * 选择编码器并协商参数。
     *
     * @param screenWidth/screenHeight 屏幕真实尺寸（用于"原画"与对齐）
     */
    fun negotiate(
        config: SourceConfig,
        screenWidth: Int,
        screenHeight: Int,
    ): Negotiated {
        val adjustments = mutableListOf<String>()
        var width = if (config.targetWidth > 0) config.targetWidth else screenWidth
        var height = if (config.targetHeight > 0) config.targetHeight else screenHeight
        var fps = config.targetFps
        var bitrate = config.videoBitrateBps

        // 对齐到 2 的倍数（H.264 要求偶数宽高；部分编码器还要求 16 对齐）
        val alignedW = (width / 2) * 2
        val alignedH = (height / 2) * 2
        if (alignedW != width || alignedH != height) {
            adjustments += "分辨率对齐到偶数（${width}x$height → ${alignedW}x$alignedH）"
            width = alignedW; height = alignedH
        }

        val mime = chooseMime(config.codec, width, height, fps, bitrate)
        if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC && config.codec == VideoCodecPreference.AUTO) {
            adjustments += "自动选择 H.265（更省带宽）"
        }
        val info = findEncoder(mime, width, height, fps)
        if (info == null) {
            // H.265 不可用 → 退回 H.264
            if (mime != MediaFormat.MIMETYPE_VIDEO_AVC) {
                adjustments += "设备不支持 H.265，已回退 H.264"
                return negotiate(config.copy(codec = VideoCodecPreference.H264), screenWidth, screenHeight)
                    .let { it.copy(adjustments = adjustments + it.adjustments) }
            }
            throw IllegalStateException("设备没有可用的 H.264 硬件编码器")
        }

        // 按编码器能力裁剪（包括竖屏/高分「原画」超出单个维度上限或像素面积上限的场景）
        val vc = info.getCapabilitiesForType(mime).videoCapabilities
        val wAlign = runCatching { vc.widthAlignment }.getOrDefault(2).coerceAtLeast(2)
        val hAlign = runCatching { vc.heightAlignment }.getOrDefault(2).coerceAtLeast(2)
        val maxW: Int = runCatching { vc.supportedWidths.upper.toInt() }.getOrNull() ?: 4096
        val maxH: Int = runCatching { vc.supportedHeights.upper.toInt() }.getOrNull() ?: 4096
        val minW: Int = runCatching { vc.supportedWidths.lower.toInt() }.getOrNull() ?: 16
        val minH: Int = runCatching { vc.supportedHeights.lower.toInt() }.getOrNull() ?: 16
        val origW = width
        val origH = height
        if (width > maxW || height > maxH || !runCatching { vc.isSizeSupported(width, height) }.getOrDefault(true)) {
            var scale = minOf(1.0, maxW.toDouble() / width, maxH.toDouble() / height)
            // 先按宽高上限缩放，若因总宏块面积超限仍不支持，逐步缩小直到 isSizeSupported 通过
            var candidateW = ((width * scale).toInt() / wAlign * wAlign).coerceIn(minW, maxW)
            var candidateH = ((height * scale).toInt() / hAlign * hAlign).coerceIn(minH, maxH)
            var guard = 0
            while (guard++ < 8 && !runCatching { vc.isSizeSupported(candidateW, candidateH) }.getOrDefault(true)) {
                scale *= 0.85
                candidateW = ((width * scale).toInt() / wAlign * wAlign).coerceIn(minW, maxW)
                candidateH = ((height * scale).toInt() / hAlign * hAlign).coerceIn(minH, maxH)
            }
            width = candidateW
            height = candidateH
            if (width != origW || height != origH) {
                adjustments += "超出编码器上限，已降到 ${width}x$height"
            }
        }
        // 公开 API 只有 getAchievableFrameRatesFor(w, h)，返回 Range<Integer>?；
        // 部分设备/尺寸上返回 null，拿不到就按 60 保守处理（编码器自己会裁剪）
        val maxRate: Int = achievableFps(vc, width, height)
        if (fps > maxRate) {
            adjustments += "帧率从 $fps 降到 $maxRate"
            fps = maxRate
        }
        val brLower: Int = runCatching { vc.bitrateRange.lower.toInt() }.getOrNull() ?: 1_000_000
        val brUpper: Int = runCatching { vc.bitrateRange.upper.toInt() }.getOrNull() ?: 50_000_000
        if (bitrate > brUpper) {
            adjustments += "码率从 $bitrate 降到 $brUpper"
            bitrate = brUpper
        }
        if (bitrate < brLower) bitrate = brLower

        return Negotiated(
            mime = mime,
            width = width,
            height = height,
            fps = fps,
            bitrate = bitrate,
            encoderName = info.name,
            supportsLatencyKey = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
            adjustments = adjustments,
        )
    }

    /** 构造 MediaFormat。 */
    fun buildFormat(n: Negotiated): MediaFormat = MediaFormat.createVideoFormat(n.mime, n.width, n.height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, n.bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, n.fps)
        // 关键：120Hz/144Hz 高刷手机通过 VirtualDisplay 会按屏幕原生刷新率向编码器灌帧，
        // KEY_FRAME_RATE 仅作码控参考并不会抽帧；必须设置 KEY_MAX_FPS_TO_ENCODER（API 29+）
        // 在 GraphicBufferSource 阶段硬限输入帧率，防止推流飙到 120fps/22Mbps 压垮 60Hz 电视硬解。
        runCatching { setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, n.fps.toFloat()) }
        // GOP 2s：观看者随机加入时需要尽快拿到关键帧（scrcpy 默认 10s 太长）
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        // 显式关闭 B 帧（API 29+），避免实时推流引入重排延迟与 PTS 乱序。
        runCatching { setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0) }
        // CBR 不是所有编码器都支持；不支持的设备上强行设置会让 configure 直接抛异常。
        val encoderInfo = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .firstOrNull { it.name == n.encoderName }
        val bitrateModeOk = runCatching {
            encoderInfo?.getCapabilitiesForType(n.mime)?.encoderCapabilities
                ?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true
        }.getOrDefault(false)
        if (bitrateModeOk) {
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        }
        // 低延迟相关（设备不支持时会被忽略，不报错）
        if (n.supportsLatencyKey) {
            runCatching { setInteger(MediaFormat.KEY_LATENCY, 1) }
            runCatching { setInteger(MediaFormat.KEY_PRIORITY, 0) } // 0 = realtime
            runCatching { setInteger(MediaFormat.KEY_OPERATING_RATE, n.fps) }
        }
        // 静态画面时最多 100ms 重发一帧，避免接收端长时间无数据
        runCatching { setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L) }
        // 首帧带 SPS/PPS，便于接收端中途加入即时解码
        runCatching { setInteger("prepend-sps-pps-to-idr-frames", 1) }
    }

    private fun chooseMime(
        pref: VideoCodecPreference, width: Int, height: Int, fps: Int, bitrate: Int,
    ): String = when (pref) {
        VideoCodecPreference.H264 -> MediaFormat.MIMETYPE_VIDEO_AVC
        VideoCodecPreference.H265 -> MediaFormat.MIMETYPE_VIDEO_HEVC
        VideoCodecPreference.AUTO -> {
            val hevcOk = findEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height, fps) != null
            // 只在"高码率 + 高分辨率"时优先 H.265；低档位 H.264 兼容性更好
            if (hevcOk && (width * height >= 1920 * 1080) && bitrate >= 12_000_000)
                MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        }
    }

    /**
     * 找硬件编码器（跳过软编 `OMX.google`，除非没有别的）。
     *
     * 优先选原生支持 `(width, height)` 的编码器；若竖屏/高分原画超出所有编码器直接上限，
     * 退回同 MIME 最佳硬件编码器，交给 [negotiate] 等比缩放到其上限而不是直接崩溃。
     */
    fun findEncoder(mime: String, width: Int, height: Int, fps: Int): MediaCodecInfo? {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val allForMime = list.codecInfos.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        if (allForMime.isEmpty()) return null
        val exactMatch = allForMime.filter { info ->
            runCatching {
                val vc = info.getCapabilitiesForType(mime).videoCapabilities
                vc.isSizeSupported(width, height)
            }.getOrDefault(false)
        }
        fun pickBest(pool: List<MediaCodecInfo>): MediaCodecInfo? =
            pool.firstOrNull { !it.name.startsWith("OMX.google") && !it.name.startsWith("c2.android") }
                ?: pool.firstOrNull()
        return pickBest(exactMatch) ?: pickBest(allForMime)
    }

    /** 供诊断显示：设备能力摘要。 */
    fun deviceCapabilities(): List<String> {
        val out = mutableListOf<String>()
        listOf(MediaFormat.MIMETYPE_VIDEO_AVC to "H.264", MediaFormat.MIMETYPE_VIDEO_HEVC to "H.265")
            .forEach { (mime, label) ->
                val info = findEncoder(mime, 1920, 1080, 30)
                if (info == null) {
                    out += "$label: 不支持"
                } else {
                    val vc = runCatching { info.getCapabilitiesForType(mime).videoCapabilities }.getOrNull()
                    out += "$label: ${info.name} " +
                        "(${runCatching { vc?.supportedWidths?.upper?.toInt() }.getOrNull() ?: "?"}x" +
                        "${runCatching { vc?.supportedHeights?.upper?.toInt() }.getOrNull() ?: "?"}" +
                        " @${vc?.let { achievableFps(it, 1920, 1080) } ?: "?"}fps)"
                }
            }
        return out
    }
    /**
     * 取该编码器在某尺寸下可达的最大帧率。
     *
     * 为什么单独包一层：`VideoCapabilities.getAchievableFrameRatesFor` 的返回类型
     * 是平台泛型 `Range<Integer>?`，Kotlin 侧 `upper` 被推断成 `Number & Comparable<*>`，
     * 直接赋值给 Int 会编译失败。这里显式 `toInt()` 并兜底 60。
     */
    private fun achievableFps(vc: MediaCodecInfo.VideoCapabilities, width: Int, height: Int): Int =
        runCatching {
            vc.getAchievableFrameRatesFor(width, height)?.upper?.toInt()
        }.getOrNull() ?: 60

}
