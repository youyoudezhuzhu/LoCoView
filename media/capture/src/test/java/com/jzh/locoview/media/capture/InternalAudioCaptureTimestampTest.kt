package com.jzh.locoview.media.capture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 内部音频时间戳换算单元测试。
 *
 * 覆盖 Android HAL 低频刷新 AudioTimestamp 时的典型坑：
 * 如果忽略 framePosition 直接用 timestamp.nanoTime，相邻多块 PCM 会拿到相同时间戳，
 * 在 fMP4 封装或同步调度里引起 1ms/42ms 剧烈抖动。
 */
class InternalAudioCaptureTimestampTest {

    @Test
    fun `HAL 锚点不变时仍按 framePosition 均匀推进时间戳`() {
        val rate = 48_000
        val chunkFrames = 1024
        val chunkNs = chunkFrames.toLong() * 1_000_000_000L / rate // 21_333_333 ns
        val sleepOffsetNs = 5_000_000_000L // BOOTTIME - MONOTONIC = 5s
        val halPos = 0L
        val halMono = 10_000_000_000L

        val timestamps = ArrayList<Long>()
        var lastTs = -1L
        for (i in 0 until 4) {
            val nowMono = halMono + (i + 1) * chunkNs
            val nowBoot = nowMono + sleepOffsetNs
            val ts = InternalAudioCapture.computeAudioTimestampNanos(
                sampleRate = rate,
                chunkStartFrame = i.toLong() * chunkFrames,
                chunkFrames = chunkFrames,
                hasHalTimestamp = true,
                halFramePosition = halPos,
                halNanoTime = halMono,
                elapsedRealtimeNanos = nowBoot,
                systemNanoTime = nowMono,
                lastTsNanos = lastTs,
                lastChunkFrames = if (i == 0) 0 else chunkFrames,
            )
            timestamps.add(ts)
            lastTs = ts
        }

        assertEquals(halMono + sleepOffsetNs, timestamps[0])
        for (i in 1 until timestamps.size) {
            val delta = timestamps[i] - timestamps[i - 1]
            // 1024 / 48000 = 21.333333... ms，每 3 块多 1ns（零累计漂移）
            assertTrue(
                kotlin.math.abs(delta - chunkNs) <= 1L,
                "第 $i 块应按采样率精确前进约 1024 帧时长（期望 $chunkNs±1，实际 $delta）",
            )
        }
        assertEquals(64_000_000L, timestamps[3] - timestamps[0], "3 块 1024 采样 @48kHz 严格等于 64ms")
    }

    @Test
    fun `HAL 时间戳异常漂移超过阈值时自动回退到墙钟并保持单调`() {
        val rate = 48_000
        val chunkFrames = 1024
        val chunkNs = chunkFrames.toLong() * 1_000_000_000L / rate
        val nowBoot = 100_000_000_000L
        val nowMono = 90_000_000_000L

        // HAL 报了一个偏离 10 秒的脏时间戳
        val ts1 = InternalAudioCapture.computeAudioTimestampNanos(
            sampleRate = rate,
            chunkStartFrame = 0L,
            chunkFrames = chunkFrames,
            hasHalTimestamp = true,
            halFramePosition = 0L,
            halNanoTime = nowMono - 10_000_000_000L,
            elapsedRealtimeNanos = nowBoot,
            systemNanoTime = nowMono,
            lastTsNanos = -1L,
            lastChunkFrames = 0,
        )
        assertEquals(nowBoot - chunkNs, ts1)

        // 下一块墙钟略回退（模拟极端调度），仍必须单调递增
        val ts2 = InternalAudioCapture.computeAudioTimestampNanos(
            sampleRate = rate,
            chunkStartFrame = chunkFrames.toLong(),
            chunkFrames = chunkFrames,
            hasHalTimestamp = false,
            halFramePosition = 0L,
            halNanoTime = 0L,
            elapsedRealtimeNanos = nowBoot,
            systemNanoTime = nowMono,
            lastTsNanos = ts1,
            lastChunkFrames = chunkFrames,
        )
        assertTrue(ts2 > ts1, "时间戳必须严格单调递增")
        assertEquals(ts1 + chunkNs, ts2)
    }
}
