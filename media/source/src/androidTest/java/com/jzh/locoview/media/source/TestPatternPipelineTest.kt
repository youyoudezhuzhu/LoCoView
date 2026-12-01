package com.jzh.locoview.media.source

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jzh.locoview.core.common.AndroidMonotonicClock
import com.jzh.locoview.core.model.SourceConfig
import com.jzh.locoview.core.model.VideoCodecPreference
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertTrue

/**
 * 测试图样模式的**设备侧**验证（需要真实编解码器，跑在模拟器/真机上）。
 *
 * 只回答一个问题：不经过 MediaProjection，把合成图样直接画进编码器 InputSurface
 * 之后，编码器是否真的持续出帧、合成音是否持续进管线。
 *
 * 断言刻意宽松（720p30、5 秒内至少若干帧）：慢设备上也能通过，
 * 它证明的是"这条诊断通路可用"，不是性能指标。
 */
@RunWith(AndroidJUnit4::class)
class TestPatternPipelineTest {

    @Test
    fun 测试图样持续产出视频与音频() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val video = CopyOnWriteArrayList<Pair<Boolean, Boolean>>() // keyFrame to config
        val videoFrames = AtomicInteger(0)
        val audioChunks = AtomicInteger(0)
        val stopReason = java.util.concurrent.atomic.AtomicReference<String?>(null)

        val pipeline = ScreenSharePipeline(
            context = ctx,
            clock = AndroidMonotonicClock,
            onVideoFrame = { _, _, key, config ->
                video.add(key to config)
                if (!config) videoFrames.incrementAndGet()
            },
            onAudioFrame = { _, _, _ -> audioChunks.incrementAndGet() },
            onStopped = { stopReason.set(it) },
        )
        try {
            val info = pipeline.startTestPattern(
                SourceConfig(
                    targetWidth = 1280,
                    targetHeight = 720,
                    targetFps = 30,
                    videoBitrateBps = 4_000_000,
                    codec = VideoCodecPreference.H264,
                    captureAudio = true,
                    audioSampleRate = 48_000,
                    audioChannels = 2,
                )
            )
            assertTrue(info.audioEnabled, "合成音应当启动")
            assertTrue(info.width > 0 && info.height > 0, "编码器应协商出尺寸")

            val deadline = SystemClock.elapsedRealtime() + 6_000
            while (SystemClock.elapsedRealtime() < deadline &&
                (videoFrames.get() < 20 || audioChunks.get() < 10)
            ) {
                Thread.sleep(100)
            }

            assertTrue(stopReason.get() == null, "管线不应被错误停止: ${stopReason.get()}")
            assertTrue(videoFrames.get() >= 20, "视频帧太少: ${videoFrames.get()}")
            assertTrue(audioChunks.get() >= 10, "音频块太少: ${audioChunks.get()}")
            assertTrue(video.any { it.second }, "应当至少收到一次编码配置帧（SPS/PPS）")
            assertTrue(video.any { it.first }, "应当至少收到一个关键帧")
        } finally {
            pipeline.stop()
        }
    }
}
