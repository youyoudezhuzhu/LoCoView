package com.jzh.locoview.media.source

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 测试图样音源的逐采样校验。
 *
 * 这段声音不是"随便放点动静"：它要能在观看端被听出来源端是否卡顿，
 * 因此相位必须连续、每秒的「滴」必须落在整秒上、幅度不能削顶。
 */
class TestPatternTest {

    private val rate = 48_000

    private fun samples(buffer: ByteArray): ShortArray {
        val sb = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val out = ShortArray(sb.remaining())
        sb.get(out)
        return out
    }

    @Test
    fun `PCM 长度正确且左右声道相同`() {
        val frames = 960
        val buffer = ByteArray(frames * 2 * 2)
        TestPattern.fillPcm16(buffer, 0, rate, 2)
        val s = samples(buffer)
        assertEquals(frames * 2, s.size)
        for (i in 0 until frames) {
            assertEquals(s[i * 2], s[i * 2 + 1], "第 $i 帧左右声道不一致")
        }
    }

    @Test
    fun `跨块拼接与整段生成逐采样一致`() {
        val frames = 480
        val whole = ByteArray(frames * 2 * 2)
        TestPattern.fillPcm16(whole, 0, rate, 2)
        val first = ByteArray(frames / 2 * 2 * 2)
        val second = ByteArray(frames / 2 * 2 * 2)
        TestPattern.fillPcm16(first, 0, rate, 2)
        TestPattern.fillPcm16(second, (frames / 2).toLong(), rate, 2)

        val head = whole.copyOfRange(0, first.size)
        val tail = whole.copyOfRange(first.size, whole.size)
        assertContentEquals(head, first)
        assertContentEquals(tail, second)
    }

    @Test
    fun `整秒开头的滴声明显高于底噪`() {
        // 0.00–0.08s 是滴声，0.10–0.90s 是 440Hz 底噪
        fun rms(fromMs: Int, toMs: Int): Double {
            val start = rate * fromMs / 1000L
            val end = rate * toMs / 1000L
            var sum = 0.0
            for (f in start until end) {
                val v = TestPattern.sampleAt(f, rate)
                sum += v * v
            }
            return sqrt(sum / (end - start))
        }
        assertTrue(rms(0, 80) > rms(100, 900) * 2.0, "滴声应比底噪响至少一倍")
    }

    @Test
    fun `幅度不削顶`() {
        val frames = rate * 2
        val buffer = ByteArray(frames * 2 * 2)
        TestPattern.fillPcm16(buffer, 0, rate, 2)
        val s = samples(buffer)
        val peak = s.maxOf { abs(it.toInt()) } / 32767.0
        assertTrue(peak <= TestPattern.TICK_AMPLITUDE + 0.01, "峰值 $peak 超出预期")
        assertTrue(peak > 0.2, "峰值 $peak 太小，滴声可能没生成")
    }

    @Test
    fun `非滴声段是 440Hz`() {
        // 取 0.2s 到 0.7s（50ms，约 22 个周期），数符号翻转
        val start = rate * 200 / 1000L
        val frames = rate * 500 / 1000L
        var crossings = 0
        var prev = TestPattern.sampleAt(start, rate)
        for (i in 1 until frames) {
            val v = TestPattern.sampleAt(start + i, rate)
            if (prev <= 0.0 && v > 0.0) crossings++
            prev = v
        }
        val expected = 440.0 * 0.5
        assertTrue(abs(crossings - expected) <= 2, "0.5 秒内 $crossings 个周期，预期约 $expected")
    }

    @Test
    fun `每秒都会重新出现滴声`() {
        fun peakAround(second: Int): Double {
            val base = rate.toLong() * second
            var peak = 0.0
            for (f in 0 until rate / 50) {
                peak = maxOf(peak, abs(TestPattern.sampleAt(base + f, rate)))
            }
            return peak
        }
        for (second in 0..3) {
            assertTrue(peakAround(second) > 0.25, "第 $second 秒没有滴声")
        }
    }
}
