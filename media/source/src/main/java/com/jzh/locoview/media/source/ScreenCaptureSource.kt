package com.jzh.locoview.media.source

import com.jzh.locoview.core.model.MediaSourceType
import com.jzh.locoview.core.model.SourceConfig
import com.jzh.locoview.core.model.SourceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 屏幕共享来源（第一阶段唯一实现）。
 *
 * 真正的 MediaProjection + VirtualDisplay + MediaCodec 在 media:capture /
 * media:encoder 里；本类只负责把"来源"的语义（可 seek 吗、时间轴是什么）
 * 与 UI 状态暴露出来，采集管线通过构造参数注入，便于替换与测试。
 */
class ScreenCaptureSource(
    private val pipelineFactory: () -> CapturePipeline,
) : MediaSource {
    override val type: MediaSourceType = MediaSourceType.SCREEN
    override val seekable: Boolean = false
    override val durationMs: Long? = null
    override val timeline: MediaSource.TimelineKind = MediaSource.TimelineKind.MONOTONIC_ABSOLUTE

    private val _state = MutableStateFlow<SourceState>(SourceState.Idle)
    override val state: StateFlow<SourceState> = _state.asStateFlow()

    private var pipeline: CapturePipeline? = null
    private var current: SourceConfig? = null

    /** 采集管线的最小接口：采集模块实现它，本类不关心细节。 */
    interface CapturePipeline {
        suspend fun start(config: SourceConfig): SourceInfo
        suspend fun stop()
        suspend fun reconfigure(config: SourceConfig)
    }

    override suspend fun start(config: SourceConfig): SourceInfo {
        _state.value = SourceState.Starting
        current = config
        return try {
            val p = pipelineFactory()
            pipeline = p
            val info = p.start(config)
            _state.value = SourceState.Running(info, System.nanoTime() / 1_000_000)
            info
        } catch (t: Throwable) {
            _state.value = SourceState.Failed(
                userMessage = "无法开始屏幕共享，请检查授权后重试",
                detail = t.message,
            )
            throw t
        }
    }

    override suspend fun stop() {
        runCatching { pipeline?.stop() }
        pipeline = null
        _state.value = SourceState.Stopped
    }

    override suspend fun reconfigure(config: SourceConfig) {
        current = config
        pipeline?.reconfigure(config)
    }

    val lastConfig: SourceConfig? get() = current
}

/** 预留：本地视频。第一阶段不实现，但保留类型以免下游泛型化。 */
class LocalVideoSource : MediaSource {
    override val type = MediaSourceType.LOCAL_FILE
    override val seekable = true
    override val durationMs: Long? = null
    override val timeline = MediaSource.TimelineKind.MEDIA_RELATIVE
    private val _s = MutableStateFlow<SourceState>(SourceState.Idle)
    override val state: StateFlow<SourceState> = _s.asStateFlow()
    override suspend fun start(config: SourceConfig): SourceInfo =
        throw UnsupportedOperationException("第一阶段不实现本地视频来源")
    override suspend fun stop() = Unit
    override suspend fun reconfigure(config: SourceConfig) =
        throw UnsupportedOperationException("第一阶段不实现本地视频来源")
}

/** 预留：网络视频。 */
class NetworkVideoSource : MediaSource {
    override val type = MediaSourceType.NETWORK
    override val seekable = true
    override val durationMs: Long? = null
    override val timeline = MediaSource.TimelineKind.MEDIA_RELATIVE
    private val _s = MutableStateFlow<SourceState>(SourceState.Idle)
    override val state: StateFlow<SourceState> = _s.asStateFlow()
    override suspend fun start(config: SourceConfig): SourceInfo =
        throw UnsupportedOperationException("第一阶段不实现网络视频来源")
    override suspend fun stop() = Unit
    override suspend fun reconfigure(config: SourceConfig) =
        throw UnsupportedOperationException("第一阶段不实现网络视频来源")
}
