package com.jzh.locoview.room.chat

import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.model.ChatMessage

/**
 * 聊天限流：滑动窗口。
 *
 * 为什么需要：房间是局域网 P2P，没有中心服务器兜底，恶意/失控客户端
 * 可以直接刷消息把所有人的 UI 打爆。限流必须在**接收端也做一次**——
 * 不能只信发送端的自我约束。
 *
 * 算法：环形记录最近 [ChatMessage.RATE_LIMIT_COUNT] 条消息的时间戳，
 * 若最老的仍在窗口内则拒绝。O(1) 均摊，无定时器。
 */
class ChatRateLimiter(
    private val clock: MonotonicClock,
    private val windowMs: Long = ChatMessage.RATE_LIMIT_WINDOW_MS,
    private val maxCount: Int = ChatMessage.RATE_LIMIT_COUNT,
) {
    private val timestamps = LongArray(maxCount)
    private var count = 0
    private var cursor = 0

    /** @return true 表示允许，false 表示已被限流。 */
    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock.millis()
        // 清理窗口外的旧记录
        while (count > 0) {
            val oldestIdx = (cursor - count + timestamps.size) % timestamps.size
            if (now - timestamps[oldestIdx] <= windowMs) break
            count--
        }
        if (count >= maxCount) return false
        timestamps[cursor] = now
        cursor = (cursor + 1) % timestamps.size
        count++
        return true
    }

    @Synchronized
    fun reset() {
        count = 0
        cursor = 0
    }
}
