package com.jzh.locoview.room.server

import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId
import kotlinx.serialization.json.JsonArray
import com.jzh.locoview.core.network.bool
import com.jzh.locoview.core.network.int
import com.jzh.locoview.core.network.long
import com.jzh.locoview.core.network.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 领域对象 → 线格式（手写 JSON，不用 @Serializable 的 generated serializer）。
 *
 * 为什么手写：线协议字段是**对外契约**，改动需要显式 diff 审查；
 * 用 kotlinx.serialization 的派生序列化会让"加一个字段"变成不可见的
 * 二进制兼容性问题（客户端旧版本会因 ignoreUnknownKeys 静默忽略，
 * 反而掩盖问题）。手写能保证：字段名、可空性、默认值都在一处可见。
 */
fun encodeMember(m: Member): JsonObject = buildJsonObject {
    put("userId", JsonPrimitive(m.userId.value))
    put("nickname", JsonPrimitive(m.nickname))
    put("avatar", JsonPrimitive(m.avatar))
    put("role", JsonPrimitive(m.role.name))
    put("joinedAtMs", JsonPrimitive(m.joinedAtMs))
    put("watchingMedia", JsonPrimitive(m.watchingMedia))
    put("isBrowser", JsonPrimitive(m.isBrowser))
}

fun encodeSharing(s: SharingState): JsonObject = buildJsonObject {
    put("active", JsonPrimitive(s.active))
    s.sharerId?.let { put("sharerId", JsonPrimitive(it.value)) }
    put("sourceType", JsonPrimitive(s.sourceType.name))
    put("width", JsonPrimitive(s.captureWidth))
    put("height", JsonPrimitive(s.captureHeight))
    put("fps", JsonPrimitive(s.captureFps))
    put("codec", JsonPrimitive(s.codecMime))
    put("bitrate", JsonPrimitive(s.bitrateBps))
    put("hasAudio", JsonPrimitive(s.hasAudio))
    put("sampleRate", JsonPrimitive(s.audioSampleRate))
    put("channels", JsonPrimitive(s.audioChannels))
    put("sharerAddress", JsonPrimitive(s.sharerAddress))
    put("startedAtMs", JsonPrimitive(s.startedAtMs))
    put("mediaPort", JsonPrimitive(s.mediaPort))
    put("sharerPortalPort", JsonPrimitive(s.sharerPortalPort))
}

fun encodeRoomState(st: RoomState): JsonObject = buildJsonObject {
    put("roomId", JsonPrimitive(st.summary.roomId))
    put("name", JsonPrimitive(st.summary.name))
    put("hostId", JsonPrimitive(st.summary.hostId.value))
    put("hostNickname", JsonPrimitive(st.summary.hostNickname))
    put("hostAvatar", JsonPrimitive(st.summary.hostAvatar))
    put("memberCount", JsonPrimitive(st.summary.memberCount))
    put("maxMembers", JsonPrimitive(st.summary.maxMembers))
    put("hasPassword", JsonPrimitive(st.summary.hasPassword))
    put("hostAddress", JsonPrimitive(st.summary.hostAddress))
    put("controlPort", JsonPrimitive(st.summary.controlPort))
    put("mediaPort", JsonPrimitive(st.summary.mediaPort))
    put("portalPort", JsonPrimitive(st.summary.portalPort))
    put("open", JsonPrimitive(st.summary.open))
    put("sharing", encodeSharing(st.summary.sharing))
    putJsonArray("members") { st.members.forEach { add(encodeMember(it)) } }
    st.sharerId?.let { put("sharerId", JsonPrimitive(it.value)) }
    st.pendingShareRequest?.let { put("pendingShareRequest", JsonPrimitive(it.value)) }
    put("createdAtMs", JsonPrimitive(st.createdAtMs))
    put("revision", JsonPrimitive(st.revision))
    put("mediaToken", JsonPrimitive(st.mediaToken))
    put("syncMode", JsonPrimitive(st.syncMode))
}

fun decodeMembers(arr: JsonArray): List<Member> = arr.mapNotNull { el ->
    val o = el as? JsonObject ?: return@mapNotNull null
    val id = o.str("userId") ?: return@mapNotNull null
    Member(
        userId = UserId(id),
        nickname = o.str("nickname") ?: "",
        avatar = o.str("avatar") ?: "🐼",
        role = runCatching { RoomRole.valueOf(o.str("role") ?: "MEMBER") }.getOrDefault(RoomRole.MEMBER),
        joinedAtMs = o.long("joinedAtMs") ?: 0L,
        lastSeenMs = o.long("lastSeenMs") ?: 0L,
        watchingMedia = o.bool("watchingMedia") ?: false,
        isBrowser = o.bool("isBrowser") ?: false,
    )
}

