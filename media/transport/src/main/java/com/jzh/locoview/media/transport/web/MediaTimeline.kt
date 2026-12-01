package com.jzh.locoview.media.transport.web

/**
 * 视频与音频共用的媒体时间轴原点。
 *
 * 共享者上报的 `captureNanos` 对视频、音频是同一个单调时钟。浏览器端
 * 视频轨与音频轨装在**同一个** SourceBuffer 里，只有把两条轨的 `tfdt`
 * 都减去**同一个原点**，浏览器才会按原始采集时刻对齐它们。
 *
 * 原点取第一条真正进入播放的数据（视频关键帧或音频帧）。另一条轨如果
 * 比它更早，会得到负时间；调用方应丢弃这些帧，而不是写负的 tfdt。
 */
class MediaTimeline {
    @Volatile
    private var originMs: Long = -1L

    /** 首次调用锁定原点；之后始终返回同一个值。 */
    @Synchronized
    fun originFor(captureMs: Long): Long {
        if (originMs < 0) originMs = captureMs
        return originMs
    }

    val current: Long
        get() = originMs
}
