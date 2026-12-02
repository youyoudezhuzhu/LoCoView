package com.jzh.locoview.core.network

import com.jzh.locoview.core.model.MediaSourceType
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * JSON 小工具。
 *
 * 为什么要单独抽出来：server 与 client 两端都要解析同一批字段，
 * 各写一份 Kotlin 扩展容易漂移（一边 `toIntOrNull()` 另一边 `toInt()` 会崩）。
 * 这里统一成"宽松解析，非法值返回 null"，让调用方决定默认值。
 */
fun JsonObjectLite.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

/** 让 [JsonObject] 的扩展可以在两个包都用（避免重复定义）。 */
typealias JsonObjectLite = kotlinx.serialization.json.JsonObject

/**
 * 媒体来源类型解析。
 *
 * 服务端发的是枚举名（`SCREEN`），若未来新增类型而客户端版本旧，
 * 这里回退到 [MediaSourceType.SCREEN] 而不是抛异常——**未知来源不应该让整个房间崩**。
 */
object MediaSourceTypeJson {
    fun parse(raw: String?): MediaSourceType =
        runCatching { MediaSourceType.valueOf(raw ?: "SCREEN") }
            .getOrDefault(MediaSourceType.SCREEN)

    fun encode(type: MediaSourceType): String = type.name
}

fun kotlinx.serialization.json.JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.toLongOrNull()

fun kotlinx.serialization.json.JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.toIntOrNull()

fun kotlinx.serialization.json.JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.toBooleanStrictOrNull()
