package com.jzh.locoview.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 房间控制通道的线协议。
 *
 * 传输：TCP + 长度前缀分帧（4 字节大端长度 + 1 字节类型 + payload）。
 * 为什么不用 WebSocket：
 * - LoCoView 没有中心服务器，房主手机就是服务端，WebSocket 的 HTTP 握手
 *   和 Upgrade 过程在局域网直连下没有收益，反而多一个依赖与一坨状态；
 * - 但 WebSocket **帧格式**（opcode + mask + length）有成熟语义，我们借鉴其
 *   思路，简化成"类型 + 长度 + JSON"，双方都是我们自己，没有互通需求。
 *
 * 为什么 payload 用 JSON：
 * - 控制消息频率低（< 20/s），JSON 的可读性对诊断与调试价值远大于那点开销；
 * - 媒体数据**不走这条通道**，走独立的二进制 TCP 流（见 media:transport）。
 *
 * 帧类型：
 * - [TEXT]  JSON 文本帧（长度前缀就是字节数）
 * - [PING]  保活 + 时钟测量的载体（payload 是 [ClockPing]）
 * - [PONG]  时钟测量响应
 * - [BYE]   主动断开（带原因）
 */
object WireProtocol {
    /** 单帧上限 256 KiB：控制消息远小于此，超过即视为异常报文（需求 14）。 */
    const val MAX_FRAME_BYTES = 256 * 1024

    const val TYPE_TEXT: Byte = 0x01
    const val TYPE_PING: Byte = 0x02
    const val TYPE_PONG: Byte = 0x03
    const val TYPE_BYE: Byte = 0x04

    /** 长度前缀 4 字节 + 类型 1 字节。 */
    const val HEADER_BYTES = 5

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}

/** 控制消息的顶层信封：`type` 决定 payload 的具体形态。 */
object Msg {
    // ---- 客户端 → 房主 ----
    const val JOIN_REQUEST = "join_request"
    const val LEAVE = "leave"
    const val CHAT_SEND = "chat_send"
    const val SHARE_REQUEST = "share_request"
    const val SHARE_RESPONSE = "share_response"
    const val SHARE_START = "share_start"
    const val SHARE_STOP = "share_stop"
    const val SHARE_QUALITY = "share_quality"
    const val HEARTBEAT = "heartbeat"
    const val PROFILE_UPDATE = "profile_update"
    const val ROOM_SETTINGS_UPDATE = "room_settings_update"
    const val KICK_MEMBER = "kick_member"
    const val CLOSE_ROOM = "close_room"
    const val MEDIA_TICKET_REQUEST = "media_ticket_request"

    // ---- 房主 → 客户端 ----
    const val JOIN_RESULT = "join_result"
    const val ROOM_STATE = "room_state"
    const val CHAT_RECEIVE = "chat_receive"
    const val MEMBER_JOINED = "member_joined"
    const val MEMBER_LEFT = "member_left"
    const val SHARE_STATE = "share_state"
    const val MEDIA_TICKET = "media_ticket"
    const val ROOM_CLOSED = "room_closed"
    const val KICKED = "kicked"
    const val ERROR = "error"
}

/** 通用错误码。用枚举而不是自由文本，便于客户端做本地化与重试策略。 */
enum class WireError(val code: String, val userMessageZh: String) {
    BAD_FRAME("bad_frame", "收到无法解析的数据"),
    TOO_LARGE("too_large", "数据包过大"),
    NOT_JOINED("not_joined", "尚未加入房间"),
    WRONG_PASSWORD("wrong_password", "房间密码错误"),
    ROOM_FULL("room_full", "房间人数已满"),
    ROOM_CLOSED("room_closed", "房间已关闭"),
    NOT_HOST("not_host", "只有房主可以执行此操作"),
    NOT_SHARER("not_sharer", "只有共享者可以执行此操作"),
    RATE_LIMITED("rate_limited", "操作太频繁，请稍后再试"),
    BAD_TICKET("bad_ticket", "媒体授权已失效"),
    UNSUPPORTED("unsupported", "对方版本不支持此操作"),
}

/** 构造一个最小 TEXT 帧 JSON。 */
fun textFrame(type: String, payload: JsonObject = JsonObject(emptyMap())): JsonObject =
    buildJsonObject {
        put("type", JsonPrimitive(type))
        put("payload", payload)
    }

/** 解析信封，失败返回 null（调用方必须当作协议错误处理，不能崩）。 */
fun parseEnvelope(raw: String): Pair<String, JsonObject>? = try {
    val obj = WireProtocol.json.parseToJsonElement(raw).jsonObject
    val type = obj["type"]?.jsonPrimitive?.content ?: return null
    val payload = (obj["payload"] as? JsonObject) ?: JsonObject(emptyMap())
    type to payload
} catch (t: Throwable) {
    null
}
