package com.jzh.locoview.room.chat

import com.jzh.locoview.core.model.ChatMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 房间内聊天记录的**内存环形缓冲**。
 *
 * 设计决策（对应需求 9.4）：
 * - 默认不落盘：离开房间即丢，不永久保存他人聊天记录；
 * - 上限 [capacity] 条，超出丢弃最旧（房间是临时的，长历史没有价值）；
 * - 消息按 [ChatMessage.id] 去重，重连后重复投递不会显示两遍。
 */
class ChatStore(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    /** 已见消息 ID 集合，用于去重。故意用 HashSet 而不是 List.contains（O(1)）。 */
    private val seenIds = HashSet<String>(capacity * 2)

    @Synchronized
    fun append(message: ChatMessage): Boolean {
        if (!seenIds.add(message.id)) return false
        _messages.update { current ->
            if (current.size >= capacity) current.subList(1, current.size) + message
            else current + message
        }
        // 同步裁剪 seenIds：只保留当前列表里的 id，防止无限增长
        if (seenIds.size > capacity * 2) {
            val alive = _messages.value.mapTo(HashSet()) { it.id }
            seenIds.retainAll(alive)
        }
        return true
    }

    @Synchronized
    fun clear() {
        seenIds.clear()
        _messages.value = emptyList()
    }

    /** 最近 [limit] 条，按时间正序（渲染层直接用）。 */
    fun recent(limit: Int): List<ChatMessage> = _messages.value.takeLast(limit)

    companion object {
        const val DEFAULT_CAPACITY = 200
    }
}
