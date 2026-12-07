package com.jzh.locoview.core.diagnostics

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

/**
 * 全链路性能指标采集（需求 16）。
 *
 * **核心约束：必须能区分四种数值类型**，否则用户/开发者会把配置值当实测值。
 * 这里用 [MetricKind] 强制标注，UI 上要能看出来（例如实测带单位、目标带目标后缀）。
 *
 * 为什么用环形缓冲 + 快照，而不是直接暴露 live 数字：
 * - 诊断面板需要 p50/p95 这类分位数，必须有历史；
 * - 但历史不能无限增长（长片 4 小时），所以固定窗口 300 个采样点（每 200ms 一个 = 60s）。
 */
class DiagnosticsCollector(
    private val clock: MonotonicClock,
    private val windowSize: Int = 300,
) {
    enum class MetricKind {
        /** 实际测量值（如丢包率、RTT、解码耗时）。 */
        MEASURED,
        /** 软件估算值（如端到端延迟、漂移）。 */
        ESTIMATED,
        /** 配置目标值（如目标码率、缓冲设置）。 */
        CONFIGURED,
        /** 模拟测试值（仅测试工具使用，线上不得出现）。 */
        SIMULATED,
    }

    data class Sample(val atMs: Long, val value: Double)

    private class Series(val capacity: Int) {
        private val values = ArrayDeque<Sample>(capacity)

        @Synchronized
        fun add(s: Sample) {
            if (values.size >= capacity) values.removeFirst()
            values.addLast(s)
        }

        @Synchronized
        fun snapshot(): List<Sample> = values.toList()
    }

    private val series = java.util.concurrent.ConcurrentHashMap<String, Series>()
    private val counters = java.util.concurrent.ConcurrentHashMap<String, AtomicLong>()
    private val gauges = java.util.concurrent.ConcurrentHashMap<String, Double>()

    private val _version = MutableStateFlow(0L)
    /** UI 用来触发刷新的版本号（避免每 200ms 全量重算）。 */
    val version: StateFlow<Long> = _version.asStateFlow()

    /** 记录一个时序采样点。 */
    fun record(name: String, value: Double) {
        series.getOrPut(name) { Series(windowSize) }
            .add(Sample(clock.millis(), value))
        _version.value = clock.millis()
    }

    /** 累加计数器（丢帧数、重锚次数等）。 */
    fun inc(name: String, delta: Long = 1) {
        counters.getOrPut(name) { AtomicLong(0) }.addAndGet(delta)
    }

    fun counter(name: String): Long = counters[name]?.get() ?: 0L

    /** 设置瞬时值（当前码率、队列深度）。 */
    fun gauge(name: String, value: Double) {
        gauges[name] = value
        _version.value = clock.millis()
    }

    fun gauge(name: String): Double = gauges[name] ?: 0.0

    /** 统计：min/max/avg/p50/p95/p99（毫秒或原单位）。 */
    data class Summary(
        val name: String,
        val count: Int,
        val min: Double,
        val max: Double,
        val avg: Double,
        val p50: Double,
        val p95: Double,
        val p99: Double,
    )

    fun summary(name: String): Summary? {
        val values = series[name]?.snapshot()?.map { it.value }?.sorted() ?: return null
        if (values.isEmpty()) return null
        fun pct(p: Double): Double {
            val idx = ((values.size - 1) * p).toInt().coerceIn(0, values.size - 1)
            return values[idx]
        }
        return Summary(
            name = name,
            count = values.size,
            min = values.first(),
            max = values.last(),
            avg = values.average(),
            p50 = pct(0.50),
            p95 = pct(0.95),
            p99 = pct(0.99),
        )
    }

    fun allSummaries(): List<Summary> = series.keys.mapNotNull { summary(it) }.sortedBy { it.name }

    /** 最近 N 个采样点（画曲线用）。 */
    fun recent(name: String, limit: Int = 60): List<Sample> =
        series[name]?.snapshot()?.takeLast(limit).orEmpty()

    /**
     * 导出诊断日志（纯文本，不含任何敏感信息）。
     *
     * 注意：**不能包含聊天内容、房间密码、媒体数据**。
     * 这里只导出指标名、分位数、计数器、瞬时值。
     */
    fun exportReport(header: Map<String, String> = emptyMap()): String = buildString {
        appendLine("# LoCoView 诊断报告")
        appendLine()
        header.forEach { (k, v) -> appendLine("$k: $v") }
        appendLine("生成时间(单调 ms): ${clock.millis()}")
        appendLine()
        appendLine("## 时序指标（数值 = 原单位，样本窗口 ${windowSize}）")
        appendLine("| 指标 | 样本数 | min | p50 | avg | p95 | p99 | max |")
        appendLine("|---|---|---|---|---|---|---|---|")
        allSummaries().forEach { s ->
            appendLine(
                "| ${s.name} | ${s.count} | ${fmt(s.min)} | ${fmt(s.p50)} | ${fmt(s.avg)} " +
                    "| ${fmt(s.p95)} | ${fmt(s.p99)} | ${fmt(s.max)} |"
            )
        }
        appendLine()
        appendLine("## 计数器")
        counters.toSortedMap().forEach { (k, v) -> appendLine("- $k = ${v.get()}") }
        appendLine()
        appendLine("## 瞬时值")
        gauges.toSortedMap().forEach { (k, v) -> appendLine("- $k = ${fmt(v)}") }
        val logs = L.recentLogs(80)
        if (logs.isNotEmpty()) {
            appendLine()
            appendLine("## 近期关键运行日志（最近 ${logs.size} 条）")
            appendLine("```")
            logs.forEach { appendLine(it) }
            appendLine("```")
        }
        appendLine()
        appendLine("> 说明：本报告不含聊天内容、房间密码、媒体数据。")
    }

    fun reset() {
        series.clear()
        counters.clear()
        gauges.clear()
        _version.value = clock.millis()
    }

    private fun fmt(v: Double): String =
        if (v == v.toLong().toDouble()) v.toLong().toString()
        else String.format("%.2f", v)

    /** 标准指标名常量：避免各处写错字符串。 */
    object Names {
        // 发送端
        const val CAPTURE_FPS = "capture.fps"
        const val ENCODE_FPS = "encode.fps"
        const val ENCODE_MS = "encode.ms"
        const val SEND_QUEUE = "send.queue"
        const val SEND_BITRATE = "send.bitrateBps"

        // 接收端
        const val RECV_BITRATE = "recv.bitrateBps"
        const val DECODE_MS = "decode.ms"
        const val RENDER_FPS = "render.fps"
        const val RECV_FPS = "recv.fps"
        const val SCHED_DROP_FPS = "sched.dropFps"
        const val SCHED_WAIT_MS = "sched.waitMs"
        const val AUDIO_BUFFER_MS = "audio.bufferMs"
        const val JITTER_MS = "net.jitterMs"
        const val LOSS_PCT = "net.lossPct"
        const val AV_SKEW_MS = "sync.avSkewMs"
        const val CLOCK_OFFSET_MS = "sync.clockOffsetMs"
        const val CLOCK_RTT_MS = "sync.clockRttMs"
        const val DRIFT_PPM = "sync.driftPpm"
        const val E2E_LATENCY_MS = "sync.e2eLatencyMs"
        /** 接收端 PCM 录音已写入的字节数（调试开关开启时才有）。 */

        // 计数器
        const val DROPPED_FRAMES = "count.droppedFrames"
        const val RESYNCS = "count.resyncs"
        const val UNDERRUNS = "count.underruns"
        const val AUDIO_DROPPED = "count.audioDropped"
        const val STREAM_BROKEN = "count.streamBroken"
        const val RECV_INCOMPLETE = "count.recvIncomplete"
        const val SEND_DROPPED = "count.sendDropped"
        const val VIDEO_FRAMES_DECODED = "count.videoFramesDecoded"
        const val KEYFRAME_REQUESTS = "count.keyframeRequests"
        const val RECONNECTS = "count.reconnects"
        /** 接收端录音因停止/超时/队列溢出丢弃的字节数。 */
    }
}
