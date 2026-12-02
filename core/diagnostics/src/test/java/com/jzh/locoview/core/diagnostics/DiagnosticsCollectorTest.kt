package com.jzh.locoview.core.diagnostics

import com.jzh.locoview.core.common.FakeMonotonicClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 诊断采集器的契约测试。
 *
 * 重点不是分位数算法本身，而是**报告里必须能看到的东西**：
 * 计数器、瞬时值与指标行都要出现在导出文本里，`reset()` 必须真的清空——
 * 否则「按会话计数」就会退化成跨会话累积（alpha.5 的报告就踩过这个坑）。
 */
class DiagnosticsCollectorTest {
    private val clock = FakeMonotonicClock()
    private val collector = DiagnosticsCollector(clock)

    @Test
    fun summaryReportsQuantiles() {
        listOf(10.0, 20.0, 30.0, 40.0).forEach {
            collector.record("m", it)
            clock.advanceMs(1)
        }
        val s = assertNotNull(collector.summary("m"))
        assertEquals(4, s.count)
        assertEquals(10.0, s.min)
        assertEquals(40.0, s.max)
        assertEquals(25.0, s.avg)
    }

    @Test
    fun countersAndGaugesAppearInExport() {
        collector.inc(DiagnosticsCollector.Names.SEND_DROPPED)
        collector.inc(DiagnosticsCollector.Names.SEND_DROPPED, 2)
        collector.record(DiagnosticsCollector.Names.RENDER_FPS, 59.0)
        collector.gauge(DiagnosticsCollector.Names.SEND_QUEUE, 3.0)

        val report = collector.exportReport(mapOf("设备" to "test"))

        assertEquals(3L, collector.counter(DiagnosticsCollector.Names.SEND_DROPPED))
        assertTrue(report.contains("count.sendDropped = 3"), report)
        assertTrue(report.contains("| render.fps | 1 |"), report)
        assertTrue(report.contains("send.queue = 3"), report)
        assertTrue(report.contains("设备: test"), report)
    }

    @Test
    fun resetClearsSessionData() {
        collector.record("m", 1.0)
        collector.inc("c")
        collector.gauge("g", 2.0)

        collector.reset()

        assertNull(collector.summary("m"))
        assertEquals(0L, collector.counter("c"))
        assertEquals(0.0, collector.gauge("g"))
    }

    @Test
    fun windowDropsOldestSamples() {
        repeat(310) { collector.record("w", it.toDouble()) }
        val s = assertNotNull(collector.summary("w"))
        assertEquals(300, s.count)
        assertEquals(10.0, s.min)
        assertEquals(309.0, s.max)
    }

    @Test
    fun concurrentRecordAndExportDoesNotCrash() {
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val writers = List(4) { id ->
            Thread {
                runCatching {
                    repeat(500) { i ->
                        collector.record("metric.$id", i.toDouble())
                        collector.record("shared", i.toDouble())
                    }
                }.onFailure { errors.add(it) }
            }
        }
        val reader = Thread {
            runCatching {
                repeat(200) {
                    collector.exportReport()
                    collector.recent("shared", 30)
                }
            }.onFailure { errors.add(it) }
        }
        writers.forEach { it.start() }
        reader.start()
        writers.forEach { it.join(5_000) }
        reader.join(5_000)
        assertTrue(errors.isEmpty(), "并发写入和导出不应抛异常: $errors")
    }
}
