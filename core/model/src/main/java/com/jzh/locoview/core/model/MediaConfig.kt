package com.jzh.locoview.core.model

import kotlinx.serialization.Serializable

/** 采集配置。所有字段都可能被设备能力裁剪，最终以 [SourceInfo] 为准。 */
data class SourceConfig(
    val targetWidth: Int = 0,
    val targetHeight: Int = 0,
    val targetFps: Int = 60,
    val videoBitrateBps: Int = 12_000_000,
    val codec: VideoCodecPreference = VideoCodecPreference.AUTO,
    val captureAudio: Boolean = true,
    val audioSampleRate: Int = 48_000,
    val audioChannels: Int = 2,
    val audioFormat: AudioFormatPreference = AudioFormatPreference.PCM_16BIT,
)

enum class VideoCodecPreference { AUTO, H264, H265 }

enum class AudioFormatPreference { PCM_16BIT, PCM_FLOAT, OPUS, AAC }

/** 实际生效的参数（必须来自编码器/采集器的真实返回值）。 */
data class SourceInfo(
    val width: Int,
    val height: Int,
    val fps: Int,
    val videoMime: String,
    val videoBitrateBps: Int,
    val audioEnabled: Boolean,
    val audioSampleRate: Int,
    val audioChannels: Int,
    val audioBytesPerSample: Int,
    /** 编码器名称（诊断用，如 "c2.qti.avc.encoder"）。 */
    val encoderName: String = "",
)

