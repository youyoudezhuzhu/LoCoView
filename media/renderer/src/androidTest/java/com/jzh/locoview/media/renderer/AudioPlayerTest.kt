package com.jzh.locoview.media.renderer

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jzh.locoview.core.common.MonotonicClock
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * AudioPlayer 的写入解耦契约（instrumented：需要真实 AudioTrack）。
 *
 * 背景：以前 `write()` 在 UDP 接收线程上直接写 AudioTrack，屏幕采集的音频块
 * 大时一次写入会占住接收线程近百毫秒，期间到达的视频帧全部迟到被丢。
 * 现在 write() 只入队，这里验证两件事：
 * 1. 突发写入不会长时间阻塞调用方，也不会丢块（队列上限 0.5 秒）；
 * 2. 真正超限时丢最旧的块并计数，而不是无限积压。
 */
@RunWith(AndroidJUnit4::class)
class AudioPlayerTest {
    private val clock = object : MonotonicClock {
        override fun nanos(): Long = SystemClock.elapsedRealtimeNanos()
        override fun millis(): Long = SystemClock.elapsedRealtime()
    }

    @Test
    fun burstyWritesEnqueueWithoutBlocking() {
        val player = AudioPlayer(clock, 48_000, 2, bufferMs = 80)
        player.start()
        try {
            val framesPerChunk = 960 // 20ms
            val chunk = ByteArray(framesPerChunk * 2 * 2)
            val startedAt = SystemClock.elapsedRealtime()
            // 模拟网络突发：每 60ms 一次到达 4 块（共 1.2 秒墙钟、1.6 秒音频）。
            repeat(20) {
                repeat(4) {
                    assertEquals(framesPerChunk, player.write(chunk, 0, chunk.size))
                }
                Thread.sleep(60)
            }
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            assertTrue(
                elapsed < 1_600,
                "入队耗时 ${elapsed}ms：write 仍在阻塞调用线程",
            )
            assertEquals(0L, player.stats().droppedFrames, "未超过队列上限时不应丢弃")
        } finally {
            player.release()
        }
    }

    @Test
    fun overflowDropsOldestChunks() {
        val player = AudioPlayer(clock, 48_000, 2, bufferMs = 80)
        player.start()
        try {
            val chunk = ByteArray(960 * 2 * 2)
            // 不等待地灌入 2 秒音频：队列上限约 0.5 秒，必须丢块。
            repeat(100) { player.write(chunk, 0, chunk.size) }
            assertTrue(
                player.stats().droppedFrames > 0,
                "超过队列上限时应丢弃最旧的块，而不是无限积压",
            )
        } finally {
            player.release()
        }
    }
}
