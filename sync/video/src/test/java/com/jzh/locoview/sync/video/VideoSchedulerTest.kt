package com.jzh.locoview.sync.video

import com.jzh.locoview.core.common.FakeMonotonicClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VideoSchedulerTest {

    private fun sched(clock: FakeMonotonicClock = FakeMonotonicClock()) =
        VideoScheduler(clock, maxLateMs = 40, resyncThresholdMs = 400, maxConsecutiveDrops = 12)

    private fun ms(v: Long) = v * 1_000_000L

    @Test
    fun `视频提前时应当等待`() {
        val r = sched().decide(frameMediaNs = ms(1000), audioMediaNs = ms(960))
        assertEquals(VideoScheduler.Decision.WAIT, r.decision)
        assertEquals(40, r.deltaMs)
        assertEquals(40, r.waitMs)
    }

    @Test
    fun `轻微落后仍然立即渲染`() {
        val r = sched().decide(frameMediaNs = ms(1000), audioMediaNs = ms(1020))
        assertEquals(VideoScheduler.Decision.RENDER_NOW, r.decision)
        assertEquals(-20, r.deltaMs)
    }

    @Test
    fun `超过一帧的落后被丢弃`() {
        val s = sched()
        val r = s.decide(frameMediaNs = ms(1000), audioMediaNs = ms(1100))
        assertEquals(VideoScheduler.Decision.DROP, r.decision)
        assertEquals(1, s.stats().dropped)
    }

    @Test
    fun `落后超过阈值应重锚`() {
        val s = sched()
        val r = s.decide(frameMediaNs = ms(1000), audioMediaNs = ms(1500))
        assertEquals(VideoScheduler.Decision.RESYNC, r.decision)
        assertEquals(1, s.stats().resyncs)
    }

    @Test
    fun `连续丢帧超限也触发重锚`() {
        val s = sched()
        var last: VideoScheduler.Result? = null
        repeat(13) {
            last = s.decide(frameMediaNs = ms(1000), audioMediaNs = ms(1100))
        }
        assertEquals(VideoScheduler.Decision.RESYNC, last!!.decision)
    }

    @Test
    fun `渲染成功后连续丢帧计数清零`() {
        val s = sched()
        s.decide(ms(1000), ms(1100))
        s.decide(ms(1000), ms(1100))
        val ok = s.decide(ms(1000), ms(1010))
        assertEquals(VideoScheduler.Decision.RENDER_NOW, ok.decision)
        assertEquals(0, ok.consecutiveDrops)
    }

    @Test
    fun `统计能反映渲染与丢弃数量`() {
        val s = sched()
        s.decide(ms(1000), ms(1000))
        s.decide(ms(1000), ms(1000))
        s.decide(ms(1000), ms(1200))
        s.decide(ms(1000), ms(1200))
        val st = s.stats()
        assertEquals(2, st.rendered)
        assertEquals(2, st.dropped)
        assertTrue(st.resyncs == 0L)
    }

    @Test
    fun `恰好等于阈值边界按立即渲染处理`() {
        val r = sched().decide(frameMediaNs = ms(1000), audioMediaNs = ms(1040))
        assertEquals(VideoScheduler.Decision.RENDER_NOW, r.decision)
    }
}
