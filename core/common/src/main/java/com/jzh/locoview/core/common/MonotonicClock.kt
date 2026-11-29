package com.jzh.locoview.core.common

/**
 * 单调时钟抽象。
 *
 * 原则（来自 MiPlay/AirPlay 2 的教训）：**媒体与同步一律不用墙钟**。
 * `System.currentTimeMillis()` 会被 NTP 步进、用户改时间、休眠恢复影响，
 * 一旦跳变会让时间轴错乱；`elapsedRealtimeNanos()` 是 Android 上跨休眠
 * 仍然单调的时钟（含深睡），适合做房间时间轴基准。
 *
 * 这里把"取时间"收敛成接口，测试可注入假的时钟。
 */
interface MonotonicClock {
    /**
     * 单调纳秒。Android 实现用 [android.os.SystemClock.elapsedRealtimeNanos]，
     * 原因：它在设备休眠期间也继续走，且不受系统时间调整影响。
     */
    fun nanos(): Long = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(millis())

    /** 单调毫秒，等价于 nanos()/1e6。 */
    fun millis(): Long = System.nanoTime() / 1_000_000

    /** 便于把纳秒转秒的精度友好形式。 */
    fun seconds(): Double = nanos() / 1_000_000_000.0
}

/** Android 生产实现：`elapsedRealtimeNanos`（含休眠、单调）。 */
object AndroidMonotonicClock : MonotonicClock {
    override fun nanos(): Long = android.os.SystemClock.elapsedRealtimeNanos()
    override fun millis(): Long = android.os.SystemClock.elapsedRealtime()
}

/** 纯 JVM 测试实现：可手动推进。 */
class FakeMonotonicClock(private var nanosValue: Long = 0L) : MonotonicClock {
    override fun nanos(): Long = nanosValue
    override fun millis(): Long = nanosValue / 1_000_000
    fun advanceMs(deltaMs: Long) { nanosValue += deltaMs * 1_000_000 }
    fun advanceNanos(deltaNanos: Long) { nanosValue += deltaNanos }
    fun setNanos(value: Long) { nanosValue = value }
}
