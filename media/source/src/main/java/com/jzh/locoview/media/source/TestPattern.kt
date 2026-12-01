package com.jzh.locoview.media.source

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.sin

/**
 * 「测试图样共享」的合成音源（诊断用）。
 *
 * 为什么需要它：观看端卡顿时，最难判断的是问题出在**屏幕采集**（MediaProjection /
 * VirtualDisplay / AudioPlaybackCapture）还是后面的编码、传输、解码、渲染。
 * 测试图样模式用本机合成的画面与声音替代采集，链路其余部分完全不变：
 *
 * - 图样流畅 → 问题在采集；
 * - 图样仍卡 → 问题在编码 / 传输 / 解码 / 渲染。
 *
 * 声音是 440Hz 正弦，每秒开头有 80ms 的 1760Hz「滴」声。画面左上角每秒闪一次，
 * 两者对齐，方便用耳朵/眼睛判断测试音没有成为卡顿的来源。
 *
 * 这里是纯 Kotlin（不碰 Android API），有 JVM 单测覆盖。
 */
object TestPattern {

    const val TONE_HZ = 440.0
    const val TICK_HZ = 1760.0
    /** 每秒开头「滴」声的时长。 */
    const val TICK_MS = 80.0
    /** 底噪正弦幅度（相对满刻度）。 */
    const val TONE_AMPLITUDE = 0.08
    /** 「滴」声幅度。 */
    const val TICK_AMPLITUDE = 0.30

    private const val TWO_PI = 2.0 * Math.PI

    /** 第 [frame] 个采样点的归一化幅度（-1..1），左右声道相同。 */
    fun sampleAt(frame: Long, sampleRate: Int): Double {
        val t = frame.toDouble() / sampleRate
        val intoSecondMs = (t - floor(t)) * 1000.0
        return if (intoSecondMs < TICK_MS) {
            sin(TWO_PI * TICK_HZ * t) * TICK_AMPLITUDE
        } else {
            sin(TWO_PI * TONE_HZ * t) * TONE_AMPLITUDE
        }
    }

    /**
     * 把从 [startFrame] 开始的 16-bit LE PCM 填进 [buffer]。
     *
     * [buffer] 长度必须恰好是 `帧数 × 声道数 × 2`；不足一帧的尾部按一帧处理会被忽略。
     */
    fun fillPcm16(buffer: ByteArray, startFrame: Long, sampleRate: Int, channelCount: Int) {
        require(sampleRate > 0) { "sampleRate 必须为正" }
        require(channelCount in 1..2) { "只支持单/双声道" }
        val shorts = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = buffer.size / (2 * channelCount)
        for (n in 0 until frames) {
            val value = sampleAt(startFrame + n, sampleRate)
            val s = (value * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767).toShort()
            repeat(channelCount) { shorts.put(s) }
        }
    }

    /** 20ms 一块，与 [com.jzh.locoview.media.capture.InternalAudioCapture] 的量级一致。 */
    fun framesPerChunk(sampleRate: Int): Int = (sampleRate / 50).coerceAtLeast(1)
}
