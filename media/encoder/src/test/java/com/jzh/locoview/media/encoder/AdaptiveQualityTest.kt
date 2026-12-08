package com.jzh.locoview.media.encoder

import com.jzh.locoview.media.encoder.AdaptiveQuality.Decision
import com.jzh.locoview.media.encoder.AdaptiveQuality.Sample
import com.jzh.locoview.media.encoder.AdaptiveQuality.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AdaptiveQualityTest {

    private val base = Settings(
        width = 1920,
        height = 1080,
        fps = 30,
        bitrateBps = 12_000_000,
        maxBitrateBps = 12_000_000,
    )

    private fun governor() = AdaptiveQuality(
        AdaptiveQuality.Config(
            degradeStreak = 2,
            recoverStreak = 3,
            cooldownMs = 5_000,
            minSampleFrames = 10,
        )
    )

    @Test
    fun `no decision without a baseline sample`() {
        val q = governor()
        // 第一轮只建立基线，即使丢弃比 100% 也不应该动作
        assertSame(Decision.Keep, q.update(10_000, base, mapOf("a" to Sample(0, 1000))))
    }

    @Test
    fun `small sample does not trigger`() {
        val q = governor()
        q.update(10_000, base, mapOf("a" to Sample(0, 0)))
        // 只有 5 帧，低于 minSampleFrames=10
        assertSame(Decision.Keep, q.update(12_000, base, mapOf("a" to Sample(5, 5))))
    }

    @Test
    fun `sustained drops step bitrate down after streak and cooldown`() {
        val q = governor()
        q.update(10_000, base, mapOf("a" to Sample(0, 0)))
        // 第一次连续计数达到 1，还没到 2
        assertSame(Decision.Keep, q.update(12_000, base, mapOf("a" to Sample(50, 50))))
        // 第二次达到阈值 → 降码率
        val d = q.update(14_000, base, mapOf("a" to Sample(100, 100)))
        val bitrate = assertIs<Decision.Bitrate>(d)
        assertEquals(9_000_000, bitrate.bitrateBps)
    }

    @Test
    fun `drops during cooldown do not change twice`() {
        val q = governor()
        q.update(10_000, base, mapOf("a" to Sample(0, 0)))
        q.update(12_000, base, mapOf("a" to Sample(50, 50)))
        assertIs<Decision.Bitrate>(q.update(14_000, base, mapOf("a" to Sample(100, 100))))
        // 冷却期内即使继续拥塞也不再变
        assertSame(Decision.Keep, q.update(15_000, base, mapOf("a" to Sample(200, 200))))
        assertSame(Decision.Keep, q.update(16_000, base, mapOf("a" to Sample(300, 300))))
    }

    @Test
    fun `falls back to 720p when bitrate is already at floor`() {
        val q = governor()
        val floored = base.copy(bitrateBps = 1_500_000)
        q.update(10_000, floored, mapOf("a" to Sample(0, 0)))
        q.update(12_000, floored, mapOf("a" to Sample(50, 50)))
        val d = q.update(14_000, floored, mapOf("a" to Sample(100, 100)))
        val r = assertIs<Decision.Resolution>(d)
        assertEquals(720, r.settings.height)
        assertEquals(1280, r.settings.width)
        assertEquals(1_500_000, r.settings.bitrateBps)
    }

    @Test
    fun `resolution degrade can be disabled while bitrate floor is respected`() {
        val q = AdaptiveQuality(
            AdaptiveQuality.Config(
                degradeStreak = 2,
                cooldownMs = 5_000,
                minSampleFrames = 10,
                allowResolutionDegrade = false,
            )
        )
        val floored = base.copy(bitrateBps = 1_500_000)
        q.update(10_000, floored, mapOf("a" to Sample(0, 0)))
        q.update(12_000, floored, mapOf("a" to Sample(50, 50)))
        // 码率已到底且明确禁止自动降分辨率 → 保持现状，不重建编码器
        assertSame(Decision.Keep, q.update(14_000, floored, mapOf("a" to Sample(100, 100))))
    }

    @Test
    fun `stable samples recover bitrate slowly and stop at ceiling`() {
        val q = governor()
        val low = base.copy(bitrateBps = 6_000_000)
        q.update(10_000, low, mapOf("a" to Sample(0, 0)))
        assertSame(Decision.Keep, q.update(12_000, low, mapOf("a" to Sample(100, 0))))
        assertSame(Decision.Keep, q.update(14_000, low, mapOf("a" to Sample(200, 0))))
        // recoverStreak=3，这一轮才动作
        val d = q.update(16_000, low, mapOf("a" to Sample(300, 0)))
        val b = assertIs<Decision.Bitrate>(d)
        assertTrue(b.bitrateBps > 6_000_000)
        assertEquals(6_900_000, b.bitrateBps)

        // 已经到上限时不再产生变更
        val atCeiling = low.copy(bitrateBps = 12_000_000)
        val q2 = governor()
        q2.update(10_000, atCeiling, mapOf("a" to Sample(0, 0)))
        repeat(5) { i ->
            assertSame(
                Decision.Keep,
                q2.update(12_000L + i * 2_000, atCeiling, mapOf("a" to Sample(100L * (i + 1), 0))),
            )
        }
    }

    @Test
    fun `a newly joined viewer does not cause a false degrade`() {
        val q = governor()
        q.update(10_000, base, mapOf("a" to Sample(0, 0)))
        // b 是新观看者，累计 dropped 很高也只建立基线
        assertSame(
            Decision.Keep,
            q.update(12_000, base, mapOf("a" to Sample(100, 0), "b" to Sample(1000, 999))),
        )
    }

    @Test
    fun `viewer leaving clears its baseline`() {
        val q = governor()
        q.update(10_000, base, mapOf("a" to Sample(0, 0), "b" to Sample(0, 0)))
        q.update(12_000, base, mapOf("a" to Sample(60, 0))) // b 离开
        val d = q.update(14_000, base, mapOf("a" to Sample(120, 0)))
        assertSame(Decision.Keep, d)
        // 若基线没清干净，b 重新出现时会被当成"老观看者"，用巨大的累计值误判
        val q2 = governor()
        q2.update(10_000, base, mapOf("b" to Sample(5000, 5000)))
        assertSame(Decision.Keep, q2.update(12_000, base, mapOf("b" to Sample(5100, 5100))))
    }

    @Test
    fun `portrait resolution scales short side to 720p preserving aspect ratio`() {
        val q = governor()
        val portrait = Settings(
            width = 1080,
            height = 2400,
            fps = 30,
            bitrateBps = 1_500_000,
            maxBitrateBps = 12_000_000,
        )
        q.update(10_000, portrait, mapOf("a" to Sample(0, 0)))
        q.update(12_000, portrait, mapOf("a" to Sample(50, 50)))
        val d = q.update(14_000, portrait, mapOf("a" to Sample(100, 100)))
        val r = assertIs<Decision.Resolution>(d)
        assertEquals(720, r.settings.width)
        assertEquals(1600, r.settings.height)
    }
}
