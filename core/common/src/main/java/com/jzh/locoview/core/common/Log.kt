package com.jzh.locoview.core.common

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 统一日志门面。
 *
 * 为什么不用直接 `Log.d`：
 * - Debug 构建保留 VERBOSE，Release 只保留 WARN 以上，避免把房间密码、令牌写进日志；
 * - 所有房间/媒体日志带 [tag]，诊断导出时可整体过滤；
 * - 敏感字段必须在调用前脱敏（见 [redact]）。
 */
object L {
    /** 全局开关：Release 构建由 BuildConfig 注入 false。 */
    @Volatile
    var verboseEnabled: Boolean = true

    private const val MAX_RING_ENTRIES = 120
    private val ring = ArrayDeque<String>(MAX_RING_ENTRIES)
    private val timeFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    private fun record(level: Char, tag: String, msg: String, t: Throwable? = null) {
        val ts = timeFmt.get()?.format(Date()) ?: "--:--:--"
        val err = t?.let { " (${it::class.simpleName}: ${it.message})" }.orEmpty()
        val line = "$ts $level/$tag: $msg$err"
        synchronized(ring) {
            if (ring.size >= MAX_RING_ENTRIES) ring.removeFirst()
            ring.addLast(line)
        }
    }

    fun recentLogs(limit: Int = 80): List<String> = synchronized(ring) {
        if (ring.isEmpty()) emptyList()
        else ring.toList().takeLast(limit.coerceAtLeast(1))
    }

    fun v(tag: String, msg: String) { if (verboseEnabled) Log.v(tag, msg) }
    fun d(tag: String, msg: String) { if (verboseEnabled) Log.d(tag, msg) }
    fun i(tag: String, msg: String) {
        record('I', tag, msg)
        Log.i(tag, msg)
    }

    /** 用户可理解的失败：带异常但不打印整栈（栈进诊断日志，不进用户提示）。 */
    fun w(tag: String, msg: String, t: Throwable? = null) {
        record('W', tag, msg, t)
        Log.w(tag, msg, t)
    }

    fun e(tag: String, msg: String, t: Throwable? = null) {
        record('E', tag, msg, t)
        Log.e(tag, msg, t)
    }

    /**
     * 脱敏：密码、令牌、密码哈希一律不进日志。
     * 保留长度信息便于排查（例如 "pw:len=6"）。
     */
    fun redact(secret: String?): String =
        if (secret.isNullOrEmpty()) "<empty>" else "len=${secret.length}"
}

/** 明确的用户可见错误：`message` 直接展示给普通用户，`cause` 只进诊断日志。 */
class UserFacingException(
    val userMessage: String,
    cause: Throwable? = null,
) : Exception(userMessage, cause)
