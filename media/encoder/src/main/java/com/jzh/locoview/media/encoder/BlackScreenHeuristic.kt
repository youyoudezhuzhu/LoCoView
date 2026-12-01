package com.jzh.locoview.media.encoder

/**
 * 黑屏启发式检测（纯逻辑，**只提示，不绕过任何内容保护**）。
 *
 * ## 为什么不用第二个 VirtualDisplay
 *
 * Android 14 明确禁止在同一个 MediaProjection 上创建多个 VirtualDisplay
 * （实测会抛 `IllegalStateException` 并让系统直接停止整个投屏授权），
 * 所以“另开一路低分辨率采集去读像素”这条路走不通。
 *
 * ## 这里的做法
 *
 * 统计编码器输出的**帧大小**：受版权保护的内容被系统剔除后，画面几乎全黑，
 * H.264/H.265 编码后的帧（包括关键帧）会异常小并持续数秒。
 * 窗口内平均帧大小与关键帧大小同时低于“按分辨率缩放”的阈值，
 * 才判定为疑似黑屏；画面恢复后自动解除。
 *
 * ## 边界（必须诚实）
 *
 * - 这是启发式，**无法区分**“DRM 黑屏”与“用户真的在看全黑画面”；
 * - 静止的深色界面也可能命中阈值，所以文案只能写“可能”；
 * - 不解密、不捕获受保护内容，也不做任何绕过。
 */
class BlackScreenHeuristic(private val config: Config = Config()) {

    data class Config(
        /** 统计窗口长度。 */
        val windowMs: Long = 4_000,
        /** 窗口内至少多少帧才判断（约 4 秒 30fps 的一半）。 */
        val minWindowFrames: Int = 24,
        /** 平均帧大小阈值 = 像素数 / 该值（1080p 约 1.3KB）。 */
        val averageDivisor: Int = 1_500,
        /** 关键帧大小阈值 = 像素数 / 该值（1080p 约 6.9KB）。 */
        val keyFrameDivisor: Int = 300,
        /** 连续多少次黑色评估才确认。 */
        val blackStreak: Int = 2,
        /** 连续多少次正常评估才解除。 */
        val brightStreak: Int = 2,
        /** 两次评估的最小间隔。 */
        val evaluateIntervalMs: Long = 1_500,
        val minimumAverageBytes: Int = 300,
        val minimumKeyFrameBytes: Int = 1_000,
    )

    private data class Sample(val timeMs: Long, val bytes: Int, val keyFrame: Boolean)

    private val samples = ArrayDeque<Sample>()
    private var width = 1920
    private var height = 1080
    private var lastEvaluateMs = 0L
    private var blackStreak = 0
    private var brightStreak = 0
    private var black = false

    fun updateSize(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            this.width = width
            this.height = height
        }
    }

    /**
     * 喂一帧编码结果。
     *
     * @param bytes 编码后字节数（不含 SPS/PPS 配置帧）
     * @param keyFrame 是否关键帧
     * @param nowMs 单调时钟毫秒
     * @return 状态发生变化时返回新状态，否则 null
     */
    @Synchronized
    fun onFrame(bytes: Int, keyFrame: Boolean, nowMs: Long): Boolean? {
        if (bytes <= 0) return null
        samples.addLast(Sample(nowMs, bytes, keyFrame))
        val cutoff = nowMs - config.windowMs
        while (samples.isNotEmpty() && samples.first().timeMs < cutoff) samples.removeFirst()

        if (lastEvaluateMs != 0L && nowMs - lastEvaluateMs < config.evaluateIntervalMs) return null
        lastEvaluateMs = nowMs
        return evaluate()
    }

    private fun evaluate(): Boolean? {
        if (samples.size < config.minWindowFrames) return null
        val pixels = width.toLong() * height
        val averageThreshold = maxOf(config.minimumAverageBytes, (pixels / config.averageDivisor).toInt())
        val keyThreshold = maxOf(config.minimumKeyFrameBytes, (pixels / config.keyFrameDivisor).toInt())

        val average = samples.sumOf { it.bytes.toLong() } / samples.size
        val largestKey = samples.filter { it.keyFrame }.maxOfOrNull { it.bytes } ?: 0
        val looksBlack = average <= averageThreshold &&
            (largestKey == 0 || largestKey <= keyThreshold)

        return if (looksBlack) {
            brightStreak = 0
            blackStreak++
            if (black || blackStreak < config.blackStreak) null else {
                black = true
                blackStreak = 0
                samples.clear()
                true
            }
        } else {
            blackStreak = 0
            brightStreak++
            if (!black || brightStreak < config.brightStreak) null else {
                black = false
                brightStreak = 0
                samples.clear()
                false
            }
        }
    }

    /** 重新开始共享时清空历史。 */
    @Synchronized
    fun reset() {
        samples.clear()
        lastEvaluateMs = 0
        blackStreak = 0
        brightStreak = 0
        black = false
    }

    val isBlack: Boolean get() = black
}
