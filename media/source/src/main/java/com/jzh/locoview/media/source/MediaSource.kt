package com.jzh.locoview.media.source

import com.jzh.locoview.core.model.MediaSourceType

/**
 * 媒体来源抽象（需求 5 的 MediaSource 预留位）。
 *
 * 第一阶段只实现 [ScreenCaptureSource]（屏幕共享 + 系统内部音频）。
 * 其余实现类留空壳，保证**编译期就能看到扩展点**，而不是等到二期
 * 才去重构采集层。
 *
 * 为什么抽象放在"来源"而不是"采集器"：
 * - 屏幕共享是"实时采集"，本地视频是"按需读取"，NAS 是"网络拉流"，
 *   三者的**时间戳来源**和**可 seek 性**完全不同；
 * - 但下游（编码、分发、同步）只关心"有没有帧、帧的时间戳是多少"。
 *   所以抽象边界定在"产出带时间戳的帧"，而不是"怎么采集"。
 */
interface MediaSource {
    val type: MediaSourceType

    /** 是否能被观看者 seek（屏幕共享不能，本地视频能）。 */
    val seekable: Boolean

    /** 来源的自然时长（毫秒）；实时源为 null。 */
    val durationMs: Long?

    /**
     * 该来源的媒体时间基准。
     * - 实时源：采集时刻（发送方单调时钟纳秒）
     * - 文件源：相对文件起点的媒体时间
     */
    val timeline: TimelineKind

    enum class TimelineKind {
        /** 绝对单调时钟（实时采集）。 */
        MONOTONIC_ABSOLUTE,

        /** 相对媒体时间轴（文件/点播）。 */
        MEDIA_RELATIVE,
    }

    /** 启动采集。返回实际的视频参数（必须是真实值，不是配置目标）。 */
    suspend fun start(config: SourceConfig): SourceInfo

    /** 停止采集并释放所有资源（幂等）。 */
    suspend fun stop()

    /** 动态调整（分辨率/码率/帧率），不支持时抛 UnsupportedOperationException。 */
    suspend fun reconfigure(config: SourceConfig)

    /** 采集状态流。 */
    val state: kotlinx.coroutines.flow.StateFlow<SourceState>
}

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

/** 采集状态。UI 只依赖这个流，不接触底层对象。 */
sealed interface SourceState {
    data object Idle : SourceState
    data object Starting : SourceState
    data class Running(val info: SourceInfo, val startedAtMs: Long) : SourceState
    data class Failed(val userMessage: String, val detail: String? = null) : SourceState
    data object Stopped : SourceState
}
