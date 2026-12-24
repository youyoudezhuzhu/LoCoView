package com.jzh.locoview.room.client

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.core.network.FrameCodec
import com.jzh.locoview.core.network.MediaSourceTypeJson
import com.jzh.locoview.core.network.Msg
import com.jzh.locoview.core.network.WireProtocol
import com.jzh.locoview.core.network.bool
import com.jzh.locoview.core.network.int
import com.jzh.locoview.core.network.long
import com.jzh.locoview.core.network.parseEnvelope
import com.jzh.locoview.core.network.str
import com.jzh.locoview.core.network.textFrame
import com.jzh.locoview.room.chat.ChatStore
import com.jzh.locoview.sync.clock.ClockSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 成员侧房间客户端。
 *
 * 责任边界：
 * - 只管"与房主的控制通道"（加入、聊天、共享申请、状态订阅、时钟同步）；
 * - **不碰媒体数据**（媒体由 media:transport 独立连接，用票据授权）；
 * - 不持有 UI 状态机（由 feature 层的 ViewModel 组合）。
 *
 * 断线重连策略（需求 8）：
 * - 心跳 10s 一次；连续 3 次失败或 socket 关闭 → 进入重连；
 * - 指数退避 0.5→1→2→4→8s（上限 8s）；
 * - 重连成功后用**同一 UUID** 重新 join，房主复用旧成员记录；
 * - 重连必须 `ClockSync.reset()`，因为网络路径变了。
 */
class RoomClient(
    private val clock: MonotonicClock,
    initialProfile: UserProfile,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val isBrowser: Boolean = false,
    /** 可选：显式绑定到 Wi-Fi/以太网 Network 的 Socket 工厂，避免手机双通道/蜂窝/VPN 劫持局域网直连。 */
    private val socketFactory: (() -> Socket)? = null,
) {
    @Volatile
    var profile: UserProfile = initialProfile
        private set

    private val chatStore = ChatStore()
    val chat: StateFlow<List<ChatMessage>> = chatStore.messages

    private val _room = MutableStateFlow<RoomState?>(null)
    val room: StateFlow<RoomState?> = _room.asStateFlow()

    private val _connection = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _ticket = MutableStateFlow<MediaTicketInfo?>(null)
    val ticket: StateFlow<MediaTicketInfo?> = _ticket.asStateFlow()

    /** 房主转发来的观众画质切换请求（仅当本机是共享者时生效）。 */
    private val _qualityRequests = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
    val qualityRequests: kotlinx.coroutines.flow.SharedFlow<String> = _qualityRequests

    val clockSync = ClockSync(clock)

    enum class ConnectionState { DISCONNECTED, CONNECTING, JOINED, RECONNECTING, CLOSED }

    data class MediaTicketInfo(val ticket: String, val expiresAtMs: Long, val mediaPort: Int)

    private var host: String = ""
    private var port: Int = 0
    private var password: String? = null

    private val sendDispatcher = Dispatchers.IO.limitedParallelism(1)
    @Volatile private var socket: Socket? = null
    private val outLock = Any()
    @Volatile private var out: java.io.OutputStream? = null

    /**
     * 加入阶段和读循环必须共用同一个缓冲输入流。
     *
     * 曾经每次 `getInputStream().buffered()` 都新建一个缓冲区：加入时
     * BufferedInputStream 可能一次读进 join_result 之后的若干字节（甚至是
     * 半个下一帧），这些字节随旧缓冲区丢弃；读循环从 socket 剩余位置继续，
     * 就落在帧中间，把 "avatar" 之类的字符串当成帧长度（1635017074）——
     * 客户端报"帧过大"并重连，成员列表/状态随之错乱。
     */
    @Volatile private var input: java.io.BufferedInputStream? = null
    private var readerJob: Job? = null
    private var heartbeatJob: Job? = null
    private var clockJob: Job? = null
    private var reconnectJob: Job? = null
    private val closing = AtomicBoolean(false)

    /** 重连计数（诊断用）。 */
    @Volatile var reconnectCount: Int = 0
        private set

    val selfId: UserId get() = profile.id

    /**
     * 加入房间。挂起直到拿到 join_result（成功或失败）。
     * @return 加入结果；失败时不抛异常（用 [JoinOutcome] 表达），网络异常抛 IOException
     */
    suspend fun join(host: String, port: Int, password: String?): JoinOutcome {
        this.host = host
        this.port = port
        this.password = password
        closing.set(false)
        _connection.value = ConnectionState.CONNECTING
        val outcome = connectAndJoin()
        if (outcome is JoinOutcome.Success) {
            _connection.value = ConnectionState.JOINED
            startLoops()
        } else {
            _connection.value = ConnectionState.DISCONNECTED
            closeCurrentSocket()
        }
        return outcome
    }

    private fun closeCurrentSocket() {
        val old = socket
        socket = null
        out = null
        input = null
        runCatching { old?.close() }
    }

    private suspend fun connectAndJoin(): JoinOutcome = withContext(Dispatchers.IO) {
        closeCurrentSocket()
        var s: Socket? = null
        try {
            // 先用 Wi-Fi/以太网绑定的 Socket 连接；若首次因 DTIM 休眠/ARP 过期或网络句柄陈旧失败，
            // 250ms 后自动退回默认 Socket 重试一次，大幅降低“同局域网偶发连不上”的概率。
            var created: Socket? = null
            var lastConnectErr: Throwable? = null
            val factories: List<() -> Socket> = if (socketFactory != null) {
                listOf(socketFactory, { Socket() })
            } else {
                listOf({ Socket() }, { Socket() })
            }
            for ((idx, make) in factories.withIndex()) {
                val candidate = runCatching { make() }.getOrElse { Socket() }
                try {
                    candidate.tcpNoDelay = true
                    candidate.keepAlive = true
                    candidate.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    created = candidate
                    break
                } catch (e: IOException) {
                    runCatching { candidate.close() }
                    lastConnectErr = e
                    L.w(TAG, "TCP 连接 $host:$port 第 ${idx + 1} 次失败: ${e.javaClass.simpleName}: ${e.message}")
                    if (idx + 1 < factories.size) delay(250)
                }
            }
            val connected = created ?: throw (lastConnectErr ?: IOException("connect failed"))
            s = connected
            // 握手阶段加读超时，避免对端挂起时永久卡死
            connected.soTimeout = CONNECT_TIMEOUT_MS
            socket = connected
            val streamOut = connected.getOutputStream()
            out = streamOut
            val buffered = connected.getInputStream().buffered()
            input = buffered
            val currentProfile = profile
            // 先发 join，再同步等第一个响应（不等 reader 协程，避免竞态）
            sendTextSync(Msg.JOIN_REQUEST, buildJsonObject {
                put("user", buildJsonObject {
                    put("id", JsonPrimitive(currentProfile.id.value))
                    put("nickname", JsonPrimitive(currentProfile.nickname))
                    put("avatar", JsonPrimitive(currentProfile.avatar))
                })
                password?.let { put("password", JsonPrimitive(it)) }
                if (isBrowser) put("isBrowser", JsonPrimitive(true))
            })
            // 读直到 join_result（期间可能先收到别的广播，忽略）
            while (true) {
                val frame = FrameCodec.read(buffered) ?: run {
                    closeCurrentSocket()
                    return@withContext JoinOutcome.Failed("连接被关闭")
                }
                if (frame.type != WireProtocol.TYPE_TEXT) continue
                val (type, payload) = parseEnvelope(frame.payloadAsString()) ?: continue
                if (type != Msg.JOIN_RESULT) continue
                if (payload.bool("ok") == true) {
                    val roomJson = payload["room"] as? JsonObject
                    val selfJson = payload["self"] as? JsonObject
                    val state = roomJson?.let { decodeRoomState(it) }
                        ?: run {
                            closeCurrentSocket()
                            return@withContext JoinOutcome.Failed("房间状态解析失败")
                        }
                    val self = selfJson?.let { decodeMember(it) }
                    // 握手完成：取消读超时，进入长连接读循环
                    connected.soTimeout = 0
                    _room.value = state
                    return@withContext JoinOutcome.Success(state, self ?: state.members.first())
                }
                closeCurrentSocket()
                val code = payload.str("code") ?: "failed"
                return@withContext when (code) {
                    "wrong_password" -> JoinOutcome.WrongPassword
                    "room_full" -> JoinOutcome.RoomFull
                    "room_closed" -> JoinOutcome.RoomClosed
                    "rejected" -> JoinOutcome.Rejected
                    else -> JoinOutcome.Failed(payload.str("message") ?: "加入失败")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            JoinOutcome.Failed("未知状态")
        } catch (ce: kotlinx.coroutines.CancellationException) {
            runCatching { s?.close() }
            closeCurrentSocket()
            throw ce
        } catch (t: Throwable) {
            runCatching { s?.close() }
            closeCurrentSocket()
            val detail = describeConnectFailure(host, port, t)
            L.w(TAG, "连接房主失败: ${t.javaClass.simpleName}: ${t.message}")
            JoinOutcome.Failed(detail)
        }
    }

    private fun describeConnectFailure(host: String, port: Int, t: Throwable): String {
        val msg = t.message.orEmpty()
        return when {
            t is java.net.SocketTimeoutException ->
                "连接房主 $host:$port 超时，请确认同一局域网且房主未休眠/隔离"
            t is java.net.ConnectException && msg.contains("ECONNREFUSED", ignoreCase = true) ->
                "房主 $host:$port 拒绝连接（房间可能已关闭）"
            t is java.net.ConnectException && msg.contains("EHOSTUNREACH", ignoreCase = true) ->
                "无法到达房主 $host:$port（无路由/ARP 无响应，请排查 Wi-Fi 隔离或房主网络）"
            t is java.net.UnknownHostException ->
                "无法解析房主地址 $host"
            else ->
                "无法连接到房主 $host:$port（${t.javaClass.simpleName}）"
        }
    }

    private fun startLoops() {
        readerJob?.cancel()
        readerJob = scope.launch { readLoop() }
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(HEARTBEAT_MS)
                runCatching { sendTextSync(Msg.HEARTBEAT, buildJsonObject {}) }
            }
        }
        clockJob?.cancel()
        clockJob = scope.launch {
            // 贪心 3 次 → 常规 60s
            repeat(3) {
                measureClock()
                delay(1_000)
            }
            while (isActive) {
                delay(CLOCK_INTERVAL_MS)
                measureClock()
                // 定期重新申请票据（过期才会真正换新）
                runCatching { sendTextSync(Msg.MEDIA_TICKET_REQUEST, buildJsonObject {}) }
            }
        }
    }

    private fun cancelAuxLoops() {
        heartbeatJob?.cancel(); heartbeatJob = null
        clockJob?.cancel(); clockJob = null
    }

    private suspend fun measureClock() {
        val t1 = clockSync.beginPing()
        val stream = out ?: return
        runCatching {
            synchronized(outLock) {
                FrameCodec.write(
                    stream,
                    WireProtocol.TYPE_PING,
                    buildJsonObject { put("t1", JsonPrimitive(t1)) }.toString().toByteArray(),
                )
            }
        }
    }

    private suspend fun readLoop() {
        // 必须复用 join 阶段建立的同一个缓冲流（见 input 字段注释）。
        val buffered = input ?: return
        try {
            while (scope.isActive) {
                val frame = FrameCodec.read(buffered) ?: break
                when (frame.type) {
                    WireProtocol.TYPE_TEXT -> handleText(frame.payloadAsString())
                    WireProtocol.TYPE_PONG -> handlePong(frame.payloadAsString())
                    WireProtocol.TYPE_BYE -> break
                }
            }
        } catch (t: IOException) {
            L.d(TAG, "读循环结束: ${t.message}")
        } finally {
            onDisconnected()
        }
    }

    private fun handlePong(raw: String) {
        val obj = runCatching {
            WireProtocol.json.parseToJsonElement(raw) as JsonObject
        }.getOrNull() ?: return
        val t1 = obj.long("t1") ?: return
        val t2 = obj.long("t2") ?: return
        val t3 = obj.long("t3") ?: return
        clockSync.onPong(t1, t2, t3)
    }

    private fun handleText(raw: String) {
        val (type, payload) = parseEnvelope(raw) ?: return
        when (type) {
            Msg.ROOM_STATE -> {
                // revision 单调：旧版本丢弃
                val incoming = decodeRoomState(payload)
                val current = _room.value
                if (current == null || incoming.revision >= current.revision) {
                    _room.value = incoming
                }
            }
            Msg.CHAT_RECEIVE -> {
                val id = payload.str("id") ?: return
                val senderId = payload.str("senderId") ?: return
                val msg = ChatMessage(
                    id = id,
                    senderId = UserId(senderId),
                    senderNickname = payload.str("senderNickname") ?: "",
                    senderAvatar = payload.str("senderAvatar") ?: "🐼",
                    text = payload.str("text") ?: return,
                    sentAtMs = payload.long("sentAtMs") ?: 0L,
                    isReaction = payload.bool("isReaction") ?: false,
                )
                chatStore.append(msg) // 内部按 id 去重
            }
            Msg.MEDIA_TICKET -> {
                val token = payload.str("ticket") ?: return
                _ticket.value = MediaTicketInfo(
                    ticket = token,
                    expiresAtMs = payload.long("expiresAtMs") ?: 0L,
                    mediaPort = payload.int("mediaPort") ?: 0,
                )
            }
            Msg.SHARE_QUALITY -> {
                val preset = payload.str("preset")?.trim().orEmpty()
                if (preset.isNotEmpty()) _qualityRequests.tryEmit(preset)
            }
            Msg.MEMBER_JOINED, Msg.MEMBER_LEFT -> { /* room_state 会带来完整信息 */ }
            Msg.KICKED, Msg.ROOM_CLOSED -> {
                cancelAuxLoops()
                _connection.value = ConnectionState.CLOSED
                _room.value = null
                _ticket.value = null
                closeCurrentSocket()
            }
            Msg.ERROR -> L.d(TAG, "服务端错误: ${payload.str("code")} ${payload.str("message")}")
        }
    }

    private fun onDisconnected() {
        cancelAuxLoops()
        closeCurrentSocket()
        if (closing.get()) return
        if (_connection.value == ConnectionState.CLOSED) return
        _connection.value = ConnectionState.RECONNECTING
        // 重连：指数退避
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            var attempt = 0
            while (scope.isActive && !closing.get()) {
                val backoff = minOf(8_000L, 500L shl minOf(attempt, 4))
                delay(backoff)
                attempt++
                reconnectCount++
                L.d(TAG, "尝试重连 #$attempt")
                clockSync.reset()
                val outcome = runCatching { connectAndJoin() }.getOrNull()
                if (outcome is JoinOutcome.Success) {
                    _connection.value = ConnectionState.JOINED
                    startLoops()
                    L.i(TAG, "重连成功（尝试 $attempt 次）")
                    return@launch
                }
                if (outcome is JoinOutcome.RoomClosed ||
                    outcome is JoinOutcome.Rejected ||
                    outcome is JoinOutcome.WrongPassword
                ) {
                    _connection.value = ConnectionState.CLOSED
                    _room.value = null
                    _ticket.value = null
                    return@launch
                }
            }
        }
    }

    // ---------------- 发送 ----------------

    private fun sendTextSync(type: String, payload: JsonObject) {
        val stream = out ?: return
        val text = textFrame(type, payload).toString()
        runCatching {
            synchronized(outLock) {
                FrameCodec.writeText(stream, text)
            }
        }.onFailure { L.d(TAG, "发送失败: ${it.message}") }
    }

    /** UI 线程可安全调用：所有对外控制消息在串行 IO 调度器上写出，避免 NetworkOnMainThreadException 与乱序。 */
    private fun sendTextAsync(type: String, payload: JsonObject) {
        scope.launch(sendDispatcher) { sendTextSync(type, payload) }
    }

    fun sendChat(text: String): Boolean {
        val clean = ChatMessage.sanitizeText(text) ?: return false
        sendTextAsync(Msg.CHAT_SEND, buildJsonObject { put("text", JsonPrimitive(clean)) })
        return true
    }

    fun requestShare() = sendTextAsync(Msg.SHARE_REQUEST, buildJsonObject {})

    fun respondShare(applicantId: UserId, accept: Boolean) = sendTextAsync(
        Msg.SHARE_RESPONSE,
        buildJsonObject {
            put("userId", JsonPrimitive(applicantId.value))
            put("accept", JsonPrimitive(accept))
        },
    )

    fun startSharing(
        width: Int, height: Int, fps: Int, codec: String, bitrate: Int,
        hasAudio: Boolean, sampleRate: Int, channels: Int, mediaPort: Int,
        sharerAddress: String = "",
        sharerPortalPort: Int = 0,
    ) = sendTextAsync(Msg.SHARE_START, buildJsonObject {
        put("width", JsonPrimitive(width))
        put("height", JsonPrimitive(height))
        put("fps", JsonPrimitive(fps))
        put("codec", JsonPrimitive(codec))
        put("bitrate", JsonPrimitive(bitrate))
        put("hasAudio", JsonPrimitive(hasAudio))
        put("sampleRate", JsonPrimitive(sampleRate))
        put("channels", JsonPrimitive(channels))
        put("mediaPort", JsonPrimitive(mediaPort))
        put("sharerAddress", JsonPrimitive(sharerAddress))
        put("sharerPortalPort", JsonPrimitive(sharerPortalPort))
    })

    fun stopSharing() = sendTextAsync(Msg.SHARE_STOP, buildJsonObject {})

    /** 播放端请求切换共享清晰度（如 SMOOTH / HD / UHD / EXTREME / ORIGINAL）。 */
    fun requestQuality(preset: String) = sendTextAsync(
        Msg.SHARE_QUALITY,
        buildJsonObject { put("preset", JsonPrimitive(preset)) },
    )

    fun updateProfile(nickname: String, avatar: String) {
        val clean = UserProfile.sanitizeNickname(nickname) ?: return
        val safeAvatar = avatar.trim().ifBlank { profile.avatar }
        // 同步更新本地 profile，确保后续断线重连不会回退到旧昵称/头像。
        profile = profile.copy(nickname = clean, avatar = safeAvatar)
        sendTextAsync(Msg.PROFILE_UPDATE, buildJsonObject {
            put("nickname", JsonPrimitive(clean))
            put("avatar", JsonPrimitive(safeAvatar))
        })
    }

    fun kick(userId: UserId) = sendTextAsync(Msg.KICK_MEMBER, buildJsonObject {
        put("userId", JsonPrimitive(userId.value))
    })

    fun closeRoom() = sendTextAsync(Msg.CLOSE_ROOM, buildJsonObject {})

    /** 广播房间级同步/稳定性模式（REALTIME / SYNC / STABLE），使全房所有接收端统一蓄水池水位。 */
    fun updateSyncMode(mode: String) = sendTextAsync(
        Msg.ROOM_SETTINGS_UPDATE,
        buildJsonObject { put("syncMode", JsonPrimitive(mode.trim().uppercase())) },
    )

    fun requestTicket() = sendTextAsync(Msg.MEDIA_TICKET_REQUEST, buildJsonObject {})

    /**
     * 当前票据文本（观看者用它向共享者的 MediaHub 订阅）。
     * 未拿到票据时返回 null。
     */
    fun currentTicket(): String? = _ticket.value?.ticket

    suspend fun leave() {
        closing.set(true)
        withContext(Dispatchers.IO) {
            out?.let { stream ->
                runCatching {
                    synchronized(outLock) {
                        FrameCodec.write(stream, WireProtocol.TYPE_BYE, ByteArray(0))
                    }
                }
            }
            closeCurrentSocket()
        }
        reconnectJob?.cancel(); reconnectJob = null
        readerJob?.cancel(); readerJob = null
        cancelAuxLoops()
        _connection.value = ConnectionState.DISCONNECTED
        _room.value = null
        _ticket.value = null
        chatStore.clear()
        scope.cancel()
    }

    /** 非挂起强制关闭（用于门户超时回收或强制销毁，立即关闭 socket 解除读线程阻塞）。 */
    fun closeNow() {
        closing.set(true)
        reconnectJob?.cancel(); reconnectJob = null
        readerJob?.cancel(); readerJob = null
        cancelAuxLoops()
        val old = socket
        socket = null
        out = null
        input = null
        if (old != null) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { runCatching { old.close() } }
        }
        _connection.value = ConnectionState.DISCONNECTED
        _room.value = null
        _ticket.value = null
        chatStore.clear()
        scope.cancel()
    }

    // ---------------- 解码 ----------------

    private fun decodeMember(o: JsonObject): Member? {
        val id = o.str("userId") ?: return null
        return Member(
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

    private fun decodeSharing(o: JsonObject?): SharingState {
        if (o == null) return SharingState()
        return SharingState(
            active = o.bool("active") ?: false,
            sharerId = o.str("sharerId")?.let { UserId(it) },
            sourceType = MediaSourceTypeJson.parse(o.str("sourceType")),
            captureWidth = o.int("width") ?: 0,
            captureHeight = o.int("height") ?: 0,
            captureFps = o.int("fps") ?: 0,
            codecMime = o.str("codec") ?: "",
            bitrateBps = o.int("bitrate") ?: 0,
            hasAudio = o.bool("hasAudio") ?: false,
            audioSampleRate = o.int("sampleRate") ?: 0,
            audioChannels = o.int("channels") ?: 0,
            sharerAddress = o.str("sharerAddress") ?: "",
            startedAtMs = o.long("startedAtMs") ?: 0L,
            mediaPort = o.int("mediaPort") ?: 0,
            sharerPortalPort = o.int("sharerPortalPort") ?: 0,
        )
    }

    private fun decodeRoomState(o: JsonObject): RoomState {
        val members = (o["members"] as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(::decodeMember) } ?: emptyList()
        return RoomState(
            summary = com.jzh.locoview.core.model.RoomSummary(
                roomId = o.str("roomId") ?: "",
                name = o.str("name") ?: "",
                hostId = UserId(o.str("hostId") ?: ""),
                hostNickname = o.str("hostNickname") ?: "",
                hostAvatar = o.str("hostAvatar") ?: "🐼",
                memberCount = o.int("memberCount") ?: members.size,
                maxMembers = o.int("maxMembers") ?: 8,
                hasPassword = o.bool("hasPassword") ?: false,
                sharing = decodeSharing(o["sharing"] as? JsonObject),
                hostAddress = o.str("hostAddress") ?: "",
                controlPort = o.int("controlPort") ?: 0,
                mediaPort = o.int("mediaPort") ?: 0,
                open = o.bool("open") ?: true,
                updatedAtMs = clock.millis(),
                portalPort = o.int("portalPort") ?: 0,
            ),
            members = members,
            sharerId = o.str("sharerId")?.let { UserId(it) },
            pendingShareRequest = o.str("pendingShareRequest")?.let { UserId(it) },
            createdAtMs = o.long("createdAtMs") ?: 0L,
            revision = o.long("revision") ?: 0L,
            mediaToken = o.str("mediaToken") ?: "",
            syncMode = o.str("syncMode")?.takeIf { it.isNotBlank() } ?: "SYNC",
        )
    }

    companion object {
        private const val TAG = "RoomClient"
        private const val CONNECT_TIMEOUT_MS = 3_500
        private const val HEARTBEAT_MS = 10_000L
        private const val CLOCK_INTERVAL_MS = 60_000L
    }
}
