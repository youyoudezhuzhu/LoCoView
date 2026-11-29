package com.jzh.locoview.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DanmakuEngine] 的轨道分配与推进逻辑。
 *
 * 为什么这些测试值得写：弹幕"两块字叠在一起"是最容易被用户一眼看穿的 bug，
 * 而它完全由这里的数学决定。轨道数、进场条件、离场回收三件事一旦写错，
 * 在真机上表现为随机重叠或弹幕卡死在屏幕上——都不容易复现，必须在纯逻辑层锁住。
 *
 * 测试里不需要 TextLayoutResult：引擎只接收调用方量好的宽度，
 * 这正是把测量与分轨分开的收益。
 */
class DanmakuEngineTest {

    private val lineHeight = 20f
    private val viewportWidth = 1000f
    private val viewportHeight = 200f

    /** 造一个已按给定密度初始化好的引擎。 */
    private fun engineWith(density: Float): DanmakuEngine = DanmakuEngine().apply {
        updateLayout(
            viewportWidthPx = viewportWidth,
            viewportHeightPx = viewportHeight,
            lineHeightPx = lineHeight,
            density = density,
        )
    }

    @Test
    fun `轨道数按可用高度乘密度计算`() {
        // 200 / 20 = 10 行；密度 0.6 → 6 轨（正好等于上限）。
        assertEquals(6, engineWith(0.6f).laneCount())
        // 密度下限：10 * 0.3 = 3 轨。
        assertEquals(3, engineWith(0.3f).laneCount())
        // 密度 1.0 想取 10 轨，但设计稿上限是 6。
        assertEquals(DanmakuEngine.MAX_LANES, engineWith(1.0f).laneCount())
    }

    @Test
    fun `密度极低时仍然保留至少一条轨道`() {
        // 视口只放得下 1 行、密度 0.3 → 0.3 取整为 0，必须夹到 1，
        // 否则弹幕永远无法入场（表现为"开了弹幕但什么都不显示"）。
        val engine = DanmakuEngine().apply {
            updateLayout(
                viewportWidthPx = viewportWidth,
                viewportHeightPx = lineHeight,
                lineHeightPx = lineHeight,
                density = 0.3f,
            )
        }
        assertEquals(1, engine.laneCount())
    }

    @Test
    fun `新弹幕从屏幕右边缘外进入`() {
        val engine = engineWith(0.3f)
        val entered = engine.tryEnter("a", "hello", 100f)
        assertTrue(entered)
        // 左边缘贴着右边界：可见区域外，尚未盖住任何像素。
        assertEquals(viewportWidth, engine.items.single().x, 0.01f)
    }

    @Test
    fun `第二条弹幕会被分配到不同轨道`() {
        val engine = engineWith(0.3f)
        engine.tryEnter("a", "first", 100f)
        engine.tryEnter("b", "second", 100f)
        val lanes = engine.items.map { it.lane }
        assertEquals(2, lanes.size)
        assertEquals("同一时刻两条弹幕不能落在同一轨", 2, lanes.distinct().size)
    }

    @Test
    fun `轨道被占满后新弹幕被丢弃而不是重叠`() {
        // 密度 0.3 → 3 轨。
        val engine = engineWith(0.3f)
        repeat(3) { index ->
            assertTrue(
                "第 ${index + 1} 条应该能进场",
                engine.tryEnter("m$index", "text", 100f),
            )
        }
        // 第 4 条：所有轨道上的弹幕都还没完全进入屏幕（x 仍等于 viewportWidth），
        // 此时必须拒绝，而不是叠在第 0 轨上。
        assertFalse(engine.tryEnter("overflow", "text", 100f))
        assertEquals(3, engine.items.size)
    }

    @Test
    fun `旧弹幕完全进场后该轨道可复用`() {
        val engine = engineWith(0.3f)
        engine.tryEnter("a", "text", 100f)
        // 推进足够长时间，让第一条完全进入屏幕：x + width < viewportWidth。
        engine.advance(dtSec = 1f, speedPxPerSec = 200f)
        assertEquals(800f, engine.items.single().x, 0.01f)
        // 尾部 (800 + 100) = 900 < 1000，可以安全接第二条。
        assertTrue(engine.tryEnter("b", "next", 100f))
        assertEquals(2, engine.items.size)
    }

    @Test
    fun `整条滑出左边界后才移除`() {
        val engine = engineWith(0.3f)
        engine.tryEnter("a", "text", 100f)
        // 走 4 秒 = 800px：x 从 1000 → 200，尾部 300 仍在屏幕内。
        repeat(4) { engine.advance(1f, 200f) }
        assertEquals(200f, engine.items.single().x, 0.01f)
        // 再走 1 秒 → x = 0，尾部 100 还没出界，必须保留。
        engine.advance(1f, 200f)
        assertEquals(1, engine.items.size)
        // 再走 1 秒 → x = -200，尾部 -100 < 0，整条离场。
        engine.advance(1f, 200f)
        assertTrue("整条出界后应被移除", engine.items.isEmpty())
    }

    @Test
    fun `离场后轨道尾部引用被清掉`() {
        val engine = engineWith(0.3f)
        engine.tryEnter("a", "text", 100f)
        // 走 6 秒让第一条彻底离场（x = 1000 - 1200 = -200）。
        repeat(6) { engine.advance(1f, 200f) }
        assertTrue(engine.items.isEmpty())
        // 关键断言：若 laneTail 残留，新弹幕会被一条"已经看不见的弹幕"挡住，
        // 表现为"弹幕发出去却不显示"。
        assertTrue(engine.tryEnter("b", "next", 100f))
        assertEquals(1, engine.items.size)
    }

    @Test
    fun `视口为 0 时不接受弹幕`() {
        val engine = DanmakuEngine()
        // 还没测量出尺寸：应拒绝，否则弹幕会以 x=0 入场并立刻被判定离场。
        assertFalse(engine.tryEnter("a", "text", 100f))
    }

    @Test
    fun `clear 清空全部状态`() {
        val engine = engineWith(0.3f)
        engine.tryEnter("a", "text", 100f)
        engine.clear()
        assertTrue(engine.items.isEmpty())
        // 清空后轨道应重新可用。
        assertTrue(engine.tryEnter("b", "text", 100f))
    }
}
