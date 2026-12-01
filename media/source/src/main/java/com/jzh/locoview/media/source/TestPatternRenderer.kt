package com.jzh.locoview.media.source

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Process
import android.view.Surface
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import kotlin.math.sin

/**
 * 把「测试图样」直接画进编码器的 InputSurface。
 *
 * 这条路径**完全不经过 MediaProjection / VirtualDisplay**：不申请投屏授权，
 * 没有屏幕采集，画面上的一切都是本机按固定帧率合成的。用来把「采集」从媒体
 * 链路里摘掉做对照诊断（见 [TestPattern] 的类注释）。
 *
 * 图样里刻意放了这些元素：
 * - **大号帧号**：每帧 +1，观看端丢了哪几帧一眼能看出来；
 * - **2 秒一屏的竖线扫过**：匀速横移最能暴露卡顿与拖影；
 * - **1Hz 上下弹跳的圆点**：判断运动是否连续；
 * - **每秒闪一次的方块 + 每秒一声「滴」**：核对音画是否对齐；
 * - **彩条与网格**：方便看颜色与撕裂。
 *
 * 时间基准用 [MonotonicClock]（BOOTTIME），与真实采集帧的 `captureNanos` 同源；
 * 绘制节拍按「起始时刻 + 帧序号 × 帧时长」计算，画慢了会记为「源端迟到」并重新
 * 对齐，**不会**把补画的一串帧挤在一起发出去。
 */
class TestPatternRenderer(
    private val surface: Surface,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val clock: MonotonicClock,
    /** 连续绘制失败到无法恢复时回调一次（回调在绘制线程上，停止管线请另起线程）。 */
    private val onFatal: (String) -> Unit = {},
) {
    data class Stats(
        val framesPosted: Long = 0,
        val lateTargets: Long = 0,
        val lastDrawMs: Double = 0.0,
    )

    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    private val posted = AtomicLong(0)
    private val late = AtomicLong(0)

    @Volatile private var lastDrawMs = 0.0
    @Volatile var lastError: String? = null
        private set

    val stats: Stats
        get() = Stats(posted.get(), late.get(), lastDrawMs)

    fun start() {
        if (!running.compareAndSet(false, true)) return
        lastError = null
        thread = Thread({ loop() }, "locoview-test-pattern").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        thread?.join(800)
        thread = null
    }

    private fun loop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
        val frameNs = 1_000_000_000L / fps.coerceAtLeast(1)
        var startNs = clock.nanos()
        var index = 0L
        var failures = 0
        while (running.get()) {
            val target = startNs + index * frameNs
            val now = clock.nanos()
            if (now < target) {
                LockSupport.parkNanos(target - now)
                if (!running.get()) break
            } else if (now - target > frameNs) {
                // 已经落后超过一帧：把起点挪到当前，避免之后每帧都追着补。
                startNs = now - index * frameNs
                late.incrementAndGet()
            }
            val t0 = clock.nanos()
            val ok = drawFrame(index)
            val t1 = clock.nanos()
            if (!ok) {
                failures++
                if (failures >= 5) {
                    lastError = "无法在编码器画布上绘制测试图样"
                    L.w(TAG, lastError!!)
                    running.set(false)
                    onFatal(lastError!!)
                    break
                }
                LockSupport.parkNanos(frameNs)
            } else {
                failures = 0
                posted.incrementAndGet()
                lastDrawMs = (t1 - t0) / 1e6
            }
            index++
        }
    }

    private fun drawFrame(index: Long): Boolean {
        val canvas = runCatching { surface.lockHardwareCanvas() }.getOrNull()
            ?: runCatching { surface.lockCanvas(null) }.getOrNull()
            ?: return false
        return try {
            draw(canvas, index)
            true
        } catch (t: Throwable) {
            L.d(TAG, "测试图样绘制失败: ${t.message}")
            false
        } finally {
            runCatching { surface.unlockCanvasAndPost(canvas) }
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
    }

    private fun draw(c: Canvas, index: Long) {
        val w = width.toFloat()
        val h = height.toFloat()
        val f = fps.coerceAtLeast(1).toFloat()

        c.drawColor(0xFF0B0E13.toInt())
        drawGrid(c, w, h)
        drawColorBars(c, w, h)

        // 2 秒一屏的竖线：匀速横移
        val sweepFrames = (fps * 2).coerceAtLeast(1).toLong()
        val sweep = (index % sweepFrames).toFloat() / sweepFrames
        fill.color = 0xFFFFB547.toInt()
        c.drawRect(w * (0.08f + sweep * 0.88f), 0f, w * (0.08f + sweep * 0.88f) + w * 0.006f, h, fill)

        // 1Hz 上下弹跳的圆点
        val bounce = sin(2.0 * Math.PI * index / f).toFloat()
        fill.color = 0xFFFFD08A.toInt()
        val radius = h * 0.055f
        val cx = w * 0.82f
        val cy = h * 0.5f + bounce * h * 0.30f
        c.drawCircle(cx, cy, radius, fill)

        // 每秒闪一次的方块（与测试音的「滴」声对齐）
        val second = (index / fps.coerceAtLeast(1)).toLong()
        fill.color = if (second % 2 == 0L) 0xFFFFB547.toInt() else 0xFF2A2F38.toInt()
        c.drawRect(w * 0.06f, h * 0.05f, w * 0.06f + h * 0.06f, h * 0.05f + h * 0.06f, fill)

        // 大号帧号与时间码
        text.textSize = h * 0.17f
        text.color = Color.WHITE
        c.drawText(String.format(Locale.US, "%06d", index % 1_000_000), w * 0.5f, h * 0.47f, text)
        text.textSize = h * 0.045f
        text.color = 0xFFB9C2CF.toInt()
        val secs = index / fps.coerceAtLeast(1)
        val millis = ((index % fps.coerceAtLeast(1)) * 1000L / fps.coerceAtLeast(1))
        c.drawText(
            String.format(Locale.US, "%02d:%02d.%03d", secs / 60, secs % 60, millis),
            w * 0.5f, h * 0.535f, text,
        )

        // 标题与参数
        text.textAlign = Paint.Align.LEFT
        text.color = 0xFFB9C2CF.toInt()
        text.textSize = h * 0.032f
        c.drawText("LoCoView 测试图样（不采集屏幕）", w * 0.15f, h * 0.085f, text)
        text.textSize = h * 0.026f
        c.drawText(
            String.format(Locale.US, "%dx%d @%dfps · 迟到 %d", width, height, fps, late.get()),
            w * 0.15f, h * 0.125f, text,
        )
        text.textAlign = Paint.Align.CENTER

        // 底部滚动刻度：每 1/10 秒一格，方便目测节拍
        val ticks = 10
        val tickIndex = (index * ticks / fps.coerceAtLeast(1)) % ticks
        for (i in 0 until ticks) {
            val x = w * (0.1f + 0.8f * i / (ticks - 1))
            fill.color = if (i <= tickIndex) 0xFFFFB547.toInt() else 0xFF2A2F38.toInt()
            val size = h * 0.012f
            c.drawRect(x - size / 2, h * 0.90f, x + size / 2, h * 0.90f + size, fill)
        }
    }

    private fun drawGrid(c: Canvas, w: Float, h: Float) {
        line.color = 0x16FFFFFF
        line.strokeWidth = (h * 0.0015f).coerceAtLeast(1f)
        for (i in 1..11) {
            val x = w * i / 12f
            c.drawLine(x, 0f, x, h, line)
        }
        for (i in 1..7) {
            val y = h * i / 8f
            c.drawLine(0f, y, w, y, line)
        }
    }

    private fun drawColorBars(c: Canvas, w: Float, h: Float) {
        val colors = intArrayOf(
            0xFFBFBFBF.toInt(), // 75% 白
            0xFFBFBF00.toInt(), // 黄
            0xFF00BFBF.toInt(), // 青
            0xFF00BF00.toInt(), // 绿
            0xFFBF00BF.toInt(), // 品红
            0xFFBF0000.toInt(), // 红
            0xFF0000BF.toInt(), // 蓝
        )
        val bw = w * 0.012f
        colors.forEachIndexed { i, color ->
            fill.color = color
            c.drawRect(i * bw, 0f, (i + 1) * bw, h, fill)
        }
    }

    private companion object {
        const val TAG = "TestPattern"
    }
}
