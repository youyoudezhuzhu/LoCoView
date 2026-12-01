package com.jzh.locoview.web

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.media.transport.MediaReceiver
import com.jzh.locoview.media.transport.MediaSubscriber
import com.jzh.locoview.media.transport.Reassembler
import com.jzh.locoview.media.transport.web.Fmp4VideoEncoder
import com.jzh.locoview.room.client.RoomClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * 一个浏览器观众的完整会话：控制通道 + 媒体订阅 + fMP4 转封装。
 *
 * 浏览器通过应用级 Web 门户加入房间；门户在手机侧替它建立一条真正的
 * [RoomClient] 连接（出现在成员列表里、能聊天、能改昵称头像），
 * 并在房间开始共享后向共享者订阅 H.264 流，转成 fMP4 推给浏览器。
 *
 * 浏览器**只能观看**：这里没有任何申请共享/开始共享的入口。
 */
class WebRoomSession(
    val id: String,
    private val clock: MonotonicClock,
    initialProfile: UserProfile,
    private val host: String,
    private val port: Int,
    private val password: String?,
    val browserAddress: String,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = RoomClient(clock, initialProfile, scope)

    @Volatile
    var profile: UserProfile = initialProfile
        private set

    val room: RoomState? get() = client.room.value
    val chat: List<ChatMessage> get() = client.chat.value

    @Volatile
    var videoStatus: String = "waiting" // waiting / connecting / playing / unsupported / error
        private set

    @Volatile
    var videoError: String? = null
        private set

    @Volatile
    var initSegment: ByteArray? = null
        private set

    @Volatile
    private var closed = false

    /** 最近一次浏览器请求的时间；用于回收关闭标签页后残留的会话。 */
    @Volatile
    var lastSeenMs: Long = System.currentTimeMillis()
        private set

    fun touch() {
        lastSeenMs = System.currentTimeMillis()
    }

    private var observerJob: Job? = null
    private var flushJob: Job? = null
    private var mediaJob: Job? = null
    private var retryJob: Job? = null
    private var subscriber: MediaSubscriber? = null
    private var receiver: MediaReceiver? = null
    private var encoder: Fmp4VideoEncoder? = null
    private var sharingKey: String? = null

    private class StreamClient(val socket: Socket, val out: OutputStream)

    private val streams = ConcurrentHashMap.newKeySet<StreamClient>()

    suspend fun join(): JoinOutcome = client.join(host, port, password)

    fun startObserving() {
        if (observerJob != null) return
        observerJob = scope.launch {
            client.room.collect { state ->
                if (state == null) {
                    stopMedia()
                    videoStatus = "closed"
                } else {
                    reconcile(state)
                }
            }
        }
        flushJob = scope.launch {
            while (isActive && !closed) {
                delay(100)
                encoder?.flushPending()
            }
        }
    }

    fun sendChat(text: String): Boolean {
        val clean = ChatMessage.sanitizeText(text) ?: return false
        return client.sendChat(clean)
    }

    fun updateProfile(nickname: String, avatar: String): Boolean {
        val clean = UserProfile.sanitizeNickname(nickname) ?: return false
        val safeAvatar = avatar.trim().take(8).ifBlank { profile.avatar }
        profile = profile.copy(nickname = clean, avatar = safeAvatar)
        client.updateProfile(clean, safeAvatar)
        return true
    }

    // ---------------- 媒体 ----------------

    private fun reconcile(state: RoomState) {
        val sharing = state.summary.sharing
        if (!sharing.active) {
            stopMedia()
            videoStatus = "waiting"
            videoError = null
            return
        }
        if (!sharing.codecMime.contains("avc", ignoreCase = true)) {
            stopMedia()
            videoStatus = "unsupported"
            videoError = "共享者正在使用 H.265，浏览器无法播放。请让共享者在设置里选择 H.264 后重新开始共享。"
            return
        }
        val key = sharingKeyOf(state)
        if (key == sharingKey && (mediaJob?.isActive == true || videoStatus == "playing")) return
        sharingKey = key
        startMedia(state, sharing)
    }

    /** 共享参数指纹：任何一项变化才需要重新订阅，否则保持现有流。 */
    private fun sharingKeyOf(state: RoomState): String {
        val sharing = state.summary.sharing
        return buildString {
            append(sharing.sharerId?.value).append('|')
            append(sharing.mediaPort).append('|')
            append(sharing.sharerAddress).append('|')
            append(state.mediaToken).append('|')
            append(sharing.captureWidth).append('x').append(sharing.captureHeight).append('@')
            append(sharing.captureFps)
        }
    }

    private fun startMedia(state: RoomState, sharing: SharingState) {
        stopMedia(clearStatus = false)
        // stopMedia 会清空指纹；这里重新写回，避免下一轮房间状态把它当成"参数变化"
        // 而每秒重启一次订阅（会造成媒体会话抖动）。
        sharingKey = sharingKeyOf(state)
        videoStatus = "connecting"
        videoError = null
        initSegment = null
        val key = sharingKey
        mediaJob = scope.launch {
            val mediaHost = sharing.sharerAddress.ifBlank { state.summary.hostAddress }
            if (mediaHost.isBlank() || sharing.mediaPort <= 0) {
                videoStatus = "error"
                videoError = "共享者没有上报可用的媒体地址"
                scheduleRetry(key)
                return@launch
            }
            val sub = MediaSubscriber(mediaHost, sharing.mediaPort, state.mediaToken)
            val localPort = try {
                sub.subscribe(profile.id.value)
            } catch (t: Throwable) {
                L.w(TAG, "浏览器会话订阅失败: ${t.message}")
                runCatching { sub.close() }
                videoStatus = "error"
                videoError = t.message ?: "无法订阅共享者的媒体流"
                scheduleRetry(key)
                return@launch
            }
            if (closed) {
                sub.close()
                return@launch
            }
            subscriber = sub
            val enc = Fmp4VideoEncoder(
                onInit = {
                    initSegment = it
                    videoStatus = "playing"
                },
                onSegment = { pushSegment(it) },
                onUnsupported = { msg ->
                    videoStatus = "unsupported"
                    videoError = msg
                },
            )
            enc.setVideoSize(sharing.captureWidth, sharing.captureHeight, sharing.captureFps)
            encoder = enc
            val recv = MediaReceiver(
                scope = scope,
                clock = clock,
                listener = object : MediaReceiver.Listener {
                    override fun onVideoFrame(frame: Reassembler.Frame) {
                        if (frame.config) {
                            if (!enc.onConfig(frame.payload)) {
                                if (videoStatus != "unsupported") {
                                    videoStatus = "unsupported"
                                    videoError = "共享者的编码格式无法在浏览器播放"
                                }
                            }
                            return
                        }
                        enc.onFrame(frame.payload, frame.captureNanos / 1_000_000, frame.keyFrame)
                    }

                    override fun onAudioFrame(frame: Reassembler.Frame, receivedNanos: Long) = Unit

                    override fun onNeedKeyFrame() {
                        subscriber?.requestKeyFrame()
                    }
                },
                port = localPort,
                // 复用订阅 socket：媒体包只会回到订阅包的源端口。
                sharedSocket = sub.receiveSocket,
            )
            receiver = recv
            recv.start()
            sub.requestKeyFrame()
            L.i(TAG, "浏览器会话开始收流 $mediaHost:${sharing.mediaPort} 本地 :$localPort")
        }
    }

    private fun scheduleRetry(expectedKey: String?) {
        if (closed) return
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(5_000)
            val state = client.room.value ?: return@launch
            if (expectedKey != sharingKey) return@launch
            if (!state.summary.sharing.active) return@launch
            startMedia(state, state.summary.sharing)
        }
    }

    private fun stopMedia(clearStatus: Boolean = true) {
        mediaJob?.cancel(); mediaJob = null
        retryJob?.cancel(); retryJob = null
        // 先发 UNSUBSCRIBE 再关 socket：反过来的话共享者会留下一个"幽灵观众"。
        L.i(TAG, "停媒体：关闭订阅")
        runCatching { subscriber?.close() }
        subscriber = null
        L.i(TAG, "停媒体：停止接收")
        runCatching { receiver?.stop() }
        receiver = null
        L.i(TAG, "停媒体：完成")
        encoder?.reset()
        encoder = null
        initSegment = null
        sharingKey = null
        if (clearStatus) {
            videoStatus = "waiting"
            videoError = null
        }
    }

    // ---------------- 浏览器视频流 ----------------

    fun registerStream(socket: Socket) {
        val out = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: video/mp4\r\n")
            append("Transfer-Encoding: chunked\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: keep-alive\r\n")
            append("X-Accel-Buffering: no\r\n")
            append("\r\n")
        }
        try {
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.flush()
        } catch (t: Throwable) {
            runCatching { socket.close() }
            return
        }
        streams.add(StreamClient(socket, out))
        subscriber?.requestKeyFrame()
        L.i(TAG, "浏览器流接入 $browserAddress（${streams.size} 个）")
    }

    fun isStreaming(socket: Socket): Boolean = streams.any { it.socket === socket }

    private fun pushSegment(segment: ByteArray) {
        if (streams.isEmpty()) return
        val dead = ArrayList<StreamClient>()
        for (client in streams) {
            try {
                client.out.write("%x\r\n".format(segment.size).toByteArray(Charsets.US_ASCII))
                client.out.write(segment)
                client.out.write("\r\n".toByteArray(Charsets.US_ASCII))
                client.out.flush()
            } catch (t: Throwable) {
                dead.add(client)
            }
        }
        dead.forEach {
            streams.remove(it)
            runCatching { it.out.close() }
            runCatching { it.socket.close() }
        }
    }

    fun streamCount(): Int = streams.size

    // ---------------- 状态 ----------------

    fun toJson(): JSONObject {
        val state = client.room.value
        val obj = JSONObject()
        obj.put("ok", true)
        if (state == null) {
            obj.put("joined", false)
            obj.put("connection", client.connection.value.name)
            return obj
        }
        obj.put("joined", true)
        obj.put("connection", client.connection.value.name)
        obj.put("self", profileJson(profile))
        val summary = state.summary
        obj.put("room", JSONObject().apply {
            put("id", summary.roomId)
            put("name", summary.name)
            put("hostNickname", summary.hostNickname)
            put("hostAvatar", summary.hostAvatar)
            put("memberCount", state.members.size)
            put("maxMembers", summary.maxMembers)
            put("hasPassword", summary.hasPassword)
            put("sharerId", summary.sharing.sharerId?.value ?: "")
        })
        obj.put("members", JSONArray().apply {
            state.members.forEach { m ->
                put(JSONObject().apply {
                    put("id", m.userId.value)
                    put("nickname", m.nickname)
                    put("avatar", m.avatar)
                    put("role", m.role.name)
                })
            }
        })
        val sharing = summary.sharing
        obj.put("sharing", JSONObject().apply {
            put("active", sharing.active)
            put("codec", sharing.codecMime)
            put("width", sharing.captureWidth)
            put("height", sharing.captureHeight)
            put("fps", sharing.captureFps)
            put("quality", sharing.qualityLabel)
            put("hasAudio", sharing.hasAudio)
        })
        obj.put("video", JSONObject().apply {
            put("status", videoStatus)
            put("error", videoError ?: "")
        })
        obj.put("chat", JSONArray().apply {
            chat.takeLast(50).forEach { m -> put(chatJson(m)) }
        })
        return obj
    }

    private fun profileJson(p: UserProfile) = JSONObject().apply {
        put("id", p.id.value)
        put("nickname", p.nickname)
        put("avatar", p.avatar)
    }

    private fun chatJson(m: ChatMessage) = JSONObject().apply {
        put("id", m.id)
        put("senderId", m.senderId.value)
        put("nickname", m.senderNickname)
        put("avatar", m.senderAvatar)
        put("text", m.text)
        put("at", m.sentAtMs)
        put("reaction", m.isReaction)
    }

    suspend fun leave() {
        if (closed) return
        closed = true
        L.i(TAG, "浏览器会话 leave：停媒体")
        stopMedia()
        L.i(TAG, "浏览器会话 leave：关流")
        streams.forEach {
            runCatching { it.out.close() }
            runCatching { it.socket.close() }
        }
        streams.clear()
        observerJob?.cancel(); observerJob = null
        flushJob?.cancel(); flushJob = null
        L.i(TAG, "浏览器会话 leave：退出房间")
        runCatching { client.leave() }
        L.i(TAG, "浏览器会话 leave：取消协程")
        scope.cancel()
        L.i(TAG, "浏览器会话 leave 完成")
    }

    fun closeNow() {
        if (closed) return
        closed = true
        stopMedia()
        streams.forEach {
            runCatching { it.out.close() }
            runCatching { it.socket.close() }
        }
        streams.clear()
        observerJob?.cancel(); observerJob = null
        flushJob?.cancel(); flushJob = null
        scope.cancel()
    }

    companion object {
        private const val TAG = "WebRoomSession"

        /** 由浏览器传来的 UUID 生成稳定身份；非法值则随机生成。 */
        fun profileFrom(rawId: String?, nickname: String?, avatar: String?): UserProfile {
            val id = rawId?.takeIf { it.matches(Regex("[0-9a-fA-F-]{16,40}")) }?.let { UserId(it) }
                ?: UserId.generate()
            val nick = UserProfile.sanitizeNickname(nickname.orEmpty())
                ?: UserProfile.default().nickname
            val av = avatar?.trim()?.take(8)?.ifBlank { null } ?: UserProfile.AVATAR_CHOICES.random()
            return UserProfile(id = id, nickname = nick, avatar = av)
        }
    }
}
