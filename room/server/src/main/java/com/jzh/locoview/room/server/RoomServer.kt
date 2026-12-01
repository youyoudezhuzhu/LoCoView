package com.jzh.locoview.room.server

import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.MediaSourceType
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.core.network.FrameCodec
import com.jzh.locoview.core.network.Msg
import com.jzh.locoview.core.network.WireError
import com.jzh.locoview.core.network.WireProtocol
import com.jzh.locoview.core.network.parseEnvelope
import com.jzh.locoview.core.network.textFrame
import com.jzh.locoview.room.chat.ChatRateLimiter
import com.jzh.locoview.room.chat.ChatStore
import com.jzh.locoview.room.membership.PasswordGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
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
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 房主设备上的房间服务端。
 *
 * 职责（需求 8）：
 * - 接受成员加入（含密码校验）、维护成员表；
 * - 广播房间状态、聊天、共享状态；
 * - 审批共享申请、踢人、关房；
 * - 签发媒体访问票据（防止绕过房间密码直连媒体端口，需求 14）；
 * - 回答时钟同步 ping（sync:clock 的对端）。
 *
 * 架构约束（为什么不是"中心服务器"）：
 * - 单房间单实例，进程内单例，没有数据库、没有用户表；
 * - 状态只存在于内存，进程结束即消失（房间是临时的）；
 * - 媒体数据**不经这里**：这里只发票据，媒体走独立端口，
 *   共享者直连观看者（需求 8"避免房主二次转发"）。
 */
class RoomServer(
    private val clock: MonotonicClock,
    private val profile: UserProfile,
    val roomName: String,
    password: String? = null,
    private val maxMembers: Int = 8,
    private val controlPort: Int = 0,
    private val mediaPort: Int = 0,
    private val hostAddress: String = "",
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val gate: PasswordGate? = password?.let { PasswordGate.create(it) }
    private val roomId: String = randomRoomId()
    private val createdAtMs = clock.millis()

    /** 仅下发给房间成员的媒体令牌（不进入 UDP 广播摘要）。 */
    val mediaToken: String = java.security.SecureRandom()
        .let { r -> ByteArray(18).also { r.nextBytes(it) } }
        .joinToString("") { "%02x".format(it) }
    private val revision = AtomicLong(0)

    private val chatStore = ChatStore()
    val chat: StateFlow<List<ChatMessage>> = chatStore.messages

    private val _state = MutableStateFlow(
        RoomState(
            summary = RoomSummary(
                roomId = roomId,
                name = roomName,
                hostId = profile.id,
                hostNickname = profile.nickname,
                hostAvatar = profile.avatar,
                memberCount = 1,
                maxMembers = maxMembers,
                hasPassword = gate != null,
                sharing = SharingState(),
                hostAddress = hostAddress,
                controlPort = controlPort,
                mediaPort = mediaPort,
                updatedAtMs = createdAtMs,
            ),
            members = listOf(
                Member(
                    userId = profile.id,
                    nickname = profile.nickname,
                    avatar = profile.avatar,
                    role = RoomRole.HOST,
                    joinedAtMs = createdAtMs,
                    lastSeenMs = createdAtMs,
                )
            ),
            createdAtMs = createdAtMs,
            revision = 0,
            mediaToken = mediaToken,
        )
    )
    val state: StateFlow<RoomState> = _state.asStateFlow()

    private val _closed = MutableStateFlow(false)
    val closed: StateFlow<Boolean> = _closed.asStateFlow()

    /** 已连接会话：socketId → 会话。 */
    private val sessions = ConcurrentHashMap<String, Session>()

    private var serverSocket: ServerSocket? = null
    private var acceptJob: kotlinx.coroutines.Job? = null

    class Session(
        val socketId: String,
        val socket: Socket,
        val out: java.io.OutputStream,
        val remote: String,
        var userId: UserId? = null,
        var profile: UserProfile? = null,
        val rateLimiter: ChatRateLimiter,
    )

    /** 启动监听。返回实际控制端口（支持传 0 让系统分配）。 */
    suspend fun start(): Int = withContext(Dispatchers.IO) {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(controlPort))
        serverSocket = ss
        val actualPort = ss.localPort
        _state.value = _state.value.copy(
            summary = _state.value.summary.copy(controlPort = actualPort, mediaPort = mediaPort)
        )
        acceptJob = scope.launch { acceptLoop(ss) }
        L.i(TAG, "房间服务已启动 roomId=$roomId port=$actualPort")
        actualPort
    }

    private suspend fun acceptLoop(ss: ServerSocket) {
        while (scope.isActive && !ss.isClosed) {
            val socket = try {
                ss.accept()
            } catch (t: Throwable) {
                if (!ss.isClosed) L.w(TAG, "accept 失败: ${t.message}")
                break
            }
            if (sessions.size >= MAX_SESSIONS) {
                runCatching { socket.close() }
                continue
            }
            L.d(TAG, "新连接 ${socket.inetAddress?.hostAddress}")
            scope.launch { serve(socket) }
        }
    }

    private suspend fun serve(socket: Socket) {
        val socketId = java.util.UUID.randomUUID().toString()
        socket.tcpNoDelay = true
        val input = socket.getInputStream().buffered()
        val out = socket.getOutputStream()
        val session = Session(
            socketId = socketId,
            socket = socket,
            out = out,
            remote = socket.inetAddress?.hostAddress.orEmpty(),
            rateLimiter = ChatRateLimiter(clock),
        )
        sessions[socketId] = session
        try {
            while (scope.isActive) {
                val frame = FrameCodec.read(input) ?: break
                when (frame.type) {
                    WireProtocol.TYPE_TEXT -> handleText(session, frame.payloadAsString())
                    WireProtocol.TYPE_PING -> handlePing(session, frame.payloadAsString())
                    WireProtocol.TYPE_BYE -> break
                    else -> sendError(session, WireError.BAD_FRAME)
                }
            }
        } catch (t: IOException) {
            L.d(TAG, "会话结束(${session.remote}): ${t.message}")
        } catch (t: Throwable) {
            L.w(TAG, "会话异常: ${t.message}", t)
        } finally {
            sessions.remove(socketId)
            runCatching { socket.close() }
            onSessionGone(session)
        }
    }

    // ---------------- 时钟同步 ----------------

    private fun handlePing(session: Session, raw: String) {
        // payload: {"t1":<nanos>}
        val t1 = runCatching {
            WireProtocol.json.parseToJsonElement(raw).let { el ->
                (el as JsonObject)["t1"]?.let { (it as JsonPrimitive).content.toLong() } ?: 0L
            }
        }.getOrDefault(0L)
        val t2 = clock.nanos()
        val t3 = clock.nanos()
        val payload = buildJsonObject {
            put("t1", JsonPrimitive(t1))
            put("t2", JsonPrimitive(t2))
            put("t3", JsonPrimitive(t3))
        }
        FrameCodec.write(out = session.out, type = WireProtocol.TYPE_PONG,
            payload = payload.toString().toByteArray(Charsets.UTF_8))
    }

    // ---------------- 文本消息 ----------------

    private fun handleText(session: Session, raw: String) {
        val (type, payload) = parseEnvelope(raw) ?: run {
            sendError(session, WireError.BAD_FRAME); return
        }
        when (type) {
            Msg.JOIN_REQUEST -> handleJoin(session, payload)
            Msg.LEAVE -> handleLeave(session)
            Msg.HEARTBEAT -> handleHeartbeat(session)
            Msg.CHAT_SEND -> handleChat(session, payload)
            Msg.SHARE_REQUEST -> handleShareRequest(session)
            Msg.SHARE_RESPONSE -> handleShareResponse(session, payload)
            Msg.SHARE_START -> handleShareStart(session, payload)
            Msg.SHARE_STOP -> handleShareStop(session)
            Msg.PROFILE_UPDATE -> handleProfileUpdate(session, payload)
            Msg.KICK_MEMBER -> handleKick(session, payload)
            Msg.CLOSE_ROOM -> handleClose(session)
            Msg.MEDIA_TICKET_REQUEST -> handleTicketRequest(session)
            else -> sendError(session, WireError.UNSUPPORTED)
        }
    }

    private fun handleJoin(session: Session, payload: JsonObject) {
        if (session.userId != null) {
            sendError(session, WireError.BAD_FRAME); return
        }
        val userJson = payload["user"] as? JsonObject
            ?: payload.also { it } // 兼容：也允许 user 字段内联
        val idRaw = (userJson["id"] as? JsonPrimitive)?.content ?: run {
            sendError(session, WireError.BAD_FRAME); return
        }
        val nickname = UserProfile.sanitizeNickname((userJson["nickname"] as? JsonPrimitive)?.content.orEmpty())
            ?: run { sendError(session, WireError.BAD_FRAME); return }
        val avatar = (userJson["avatar"] as? JsonPrimitive)?.content?.take(8) ?: "🐼"
        val passwordGuess = (payload["password"] as? JsonPrimitive)?.content

        // 密码校验在本地做；不下发、不记录明文
        if (gate != null && (passwordGuess == null || !gate.verify(passwordGuess))) {
            L.d(TAG, "密码错误 from ${session.remote} pw=${L.redact(passwordGuess)}")
            sendJoinResult(session, JoinOutcome.WrongPassword); return
        }
        if (_state.value.members.size >= maxMembers) {
            sendJoinResult(session, JoinOutcome.RoomFull); return
        }
        if (_closed.value) {
            sendJoinResult(session, JoinOutcome.RoomClosed); return
        }

        val userId = UserId(idRaw)
        // 同 UUID 重连：复用旧成员记录（保留加入时间），替换 socket
        val existing = sessions.values.firstOrNull { it.userId == userId && it.socketId != session.socketId }
        existing?.let {
            runCatching { it.socket.close() }
            sessions.remove(it.socketId)
        }
        session.userId = userId
        session.profile = UserProfile(userId, nickname, avatar)
        val now = clock.millis()
        val member = Member(
            userId = userId,
            nickname = nickname,
            avatar = avatar,
            role = RoomRole.MEMBER,
            joinedAtMs = now,
            lastSeenMs = now,
        )
        updateState { st ->
            val others = st.members.filterNot { it.userId == userId }
            st.copy(members = others + member)
        }
        sendJoinResult(session, JoinOutcome.Success(_state.value, member))
        broadcastExcept(session.socketId, Msg.MEMBER_JOINED, encodeMember(member))
        broadcastRoomState()
        L.i(TAG, "成员加入 ${nickname}($userId) 共 ${_state.value.members.size} 人")
    }

    private fun handleLeave(session: Session) {
        removeMember(session, kicked = false)
    }

    private fun handleHeartbeat(session: Session) {
        val uid = session.userId ?: return
        updateState { st ->
            st.copy(members = st.members.map {
                if (it.userId == uid) it.copy(lastSeenMs = clock.millis()) else it
            })
        }
    }

    private fun handleChat(session: Session, payload: JsonObject) {
        val uid = session.userId ?: run { sendError(session, WireError.NOT_JOINED); return }
        if (!session.rateLimiter.tryAcquire()) {
            sendError(session, WireError.RATE_LIMITED); return
        }
        val textRaw = (payload["text"] as? JsonPrimitive)?.content.orEmpty()
        val text = ChatMessage.sanitizeText(textRaw) ?: run {
            sendError(session, WireError.BAD_FRAME); return
        }
        val me = _state.value.members.firstOrNull { it.userId == uid } ?: return
        val msg = ChatMessage(
            id = "$uid-${clock.nanos()}",
            senderId = uid,
            senderNickname = me.nickname,
            senderAvatar = me.avatar,
            text = text,
            sentAtMs = clock.millis(),
            isReaction = ChatMessage.looksLikeEmojiOnly(text),
        )
        chatStore.append(msg)
        // 广播给所有人（含发送者，用于统一渲染顺序与确认）
        broadcastAll(Msg.CHAT_RECEIVE, buildJsonObject {
            put("id", JsonPrimitive(msg.id))
            put("senderId", JsonPrimitive(msg.senderId.value))
            put("senderNickname", JsonPrimitive(msg.senderNickname))
            put("senderAvatar", JsonPrimitive(msg.senderAvatar))
            put("text", JsonPrimitive(msg.text))
            put("sentAtMs", JsonPrimitive(msg.sentAtMs))
            put("isReaction", JsonPrimitive(msg.isReaction))
        })
    }

    private fun handleShareRequest(session: Session) {
        val uid = session.userId ?: run { sendError(session, WireError.NOT_JOINED); return }
        if (_state.value.summary.sharing.active) {
            sendError(session, WireError.NOT_SHARER); return
        }
        updateState { it.copy(pendingShareRequest = uid) }
        broadcastRoomState()
    }

    private fun handleShareResponse(session: Session, payload: JsonObject) {
        if (session.userId != profile.id) { sendError(session, WireError.NOT_HOST); return }
        val targetId = (payload["userId"] as? JsonPrimitive)?.content ?: return
        val accept = (payload["accept"] as? JsonPrimitive)?.content?.toBoolean() ?: false
        val target = UserId(targetId)
        updateState { st ->
            if (accept && st.summary.sharing.active) st.copy(pendingShareRequest = null)
            else st.copy(pendingShareRequest = null)
        }
        if (accept) {
            updateState { st ->
                st.copy(
                    sharerId = target,
                    members = st.members.map {
                        when (it.userId) {
                            target -> it.copy(role = RoomRole.SHARER)
                            profile.id -> it.copy(role = RoomRole.HOST)
                            else -> it.copy(role = RoomRole.MEMBER)
                        }
                    }.distinctBy { it.userId }
                )
            }
        }
        broadcastRoomState()
    }

    private fun handleShareStart(session: Session, payload: JsonObject) {
        val uid = session.userId ?: return
        if (_state.value.sharerId != uid) { sendError(session, WireError.NOT_SHARER); return }
        // 动态调画质会重复上报 share_start；同一个人继续共享时保留原始开始时间，
        // 否则观看者 UI 上的"已观看时长"每次都会被重置。
        val previous = _state.value.summary.sharing
        val startedAt = if (previous.active && previous.sharerId == uid) previous.startedAtMs else clock.millis()
        val sharing = SharingState(
            active = true,
            sharerId = uid,
            sourceType = MediaSourceType.SCREEN,
            captureWidth = (payload["width"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
            captureHeight = (payload["height"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
            captureFps = (payload["fps"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
            codecMime = (payload["codec"] as? JsonPrimitive)?.content.orEmpty(),
            bitrateBps = (payload["bitrate"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
            hasAudio = (payload["hasAudio"] as? JsonPrimitive)?.content?.toBoolean() ?: false,
            audioSampleRate = (payload["sampleRate"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
            audioChannels = (payload["channels"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
            sharerAddress = (payload["sharerAddress"] as? JsonPrimitive)?.content.orEmpty(),
            startedAtMs = startedAt,
            mediaPort = (payload["mediaPort"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
        )
        updateState { it.copy(summary = it.summary.copy(sharing = sharing)) }
        broadcastRoomState()
    }

    private fun handleShareStop(session: Session) {
        val uid = session.userId ?: return
        val hostIsAsking = uid == profile.id
        if (!hostIsAsking && _state.value.sharerId != uid) {
            sendError(session, WireError.NOT_SHARER); return
        }
        updateState { st ->
            st.copy(
                sharerId = null,
                summary = st.summary.copy(sharing = SharingState()),
                members = st.members.map {
                    if (it.role == RoomRole.SHARER) it.copy(role = RoomRole.MEMBER) else it
                },
            )
        }
        broadcastRoomState()
    }

    private fun handleProfileUpdate(session: Session, payload: JsonObject) {
        val uid = session.userId ?: return
        val nickname = UserProfile.sanitizeNickname((payload["nickname"] as? JsonPrimitive)?.content.orEmpty())
            ?: return
        val avatar = (payload["avatar"] as? JsonPrimitive)?.content?.take(8) ?: return
        updateState { st ->
            st.copy(members = st.members.map {
                if (it.userId == uid) it.copy(nickname = nickname, avatar = avatar) else it
            })
        }
        broadcastRoomState()
    }

    private fun handleKick(session: Session, payload: JsonObject) {
        if (session.userId != profile.id) { sendError(session, WireError.NOT_HOST); return }
        val target = (payload["userId"] as? JsonPrimitive)?.content ?: return
        val victim = sessions.values.firstOrNull { it.userId?.value == target } ?: return
        sendText(victim, Msg.KICKED, buildJsonObject { put("reason", JsonPrimitive("房主将你移出房间")) })
        runCatching { victim.socket.close() }
    }

    private fun handleClose(session: Session) {
        if (session.userId != profile.id) { sendError(session, WireError.NOT_HOST); return }
        close(reason = "房主关闭了房间")
    }

    private fun handleTicketRequest(session: Session) {
        val uid = session.userId ?: run { sendError(session, WireError.NOT_JOINED); return }
        val ticket = tickets.issue(uid)
        sendText(session, Msg.MEDIA_TICKET, buildJsonObject {
            put("ticket", JsonPrimitive(ticket.token))
            put("expiresAtMs", JsonPrimitive(ticket.expiresAtMs))
            put("mediaPort", JsonPrimitive(_state.value.summary.mediaPort))
        })
    }

    // ---------------- 状态与广播 ----------------

    /** 媒体票据：连接媒体端口时必须出示，防止绕过房间密码（需求 14）。 */
    private val tickets = TicketRegistry(clock)

    fun validateTicket(token: String): UserId? = tickets.validate(token)

    private fun updateState(block: (RoomState) -> RoomState) {
        _state.value = block(_state.value).let { st ->
            val now = clock.millis()
            st.copy(
                revision = revision.incrementAndGet(),
                summary = st.summary.copy(
                    memberCount = st.members.size,
                    updatedAtMs = now,
                    hostNickname = st.members.firstOrNull { it.userId == profile.id }?.nickname
                        ?: st.summary.hostNickname,
                    hostAvatar = st.members.firstOrNull { it.userId == profile.id }?.avatar
                        ?: st.summary.hostAvatar,
                ),
            )
        }
    }

    private fun broadcastRoomState() {
        val json = encodeRoomState(_state.value)
        broadcastAll(Msg.ROOM_STATE, json)
    }

    private fun onSessionGone(session: Session) {
        removeMember(session, kicked = false)
    }

    private fun removeMember(session: Session, kicked: Boolean) {
        val uid = session.userId ?: return
        val wasSharer = _state.value.sharerId == uid
        updateState { st ->
            st.copy(
                members = st.members.filterNot { it.userId == uid },
                sharerId = if (wasSharer) null else st.sharerId,
                summary = st.summary.copy(
                    sharing = if (wasSharer) SharingState() else st.summary.sharing,
                ),
                pendingShareRequest = if (st.pendingShareRequest == uid) null else st.pendingShareRequest,
            )
        }
        tickets.revokeAll(uid)
        if (_state.value.members.isNotEmpty()) {
            broadcastAll(Msg.MEMBER_LEFT, buildJsonObject { put("userId", JsonPrimitive(uid.value)) })
            broadcastRoomState()
        }
        L.i(TAG, "成员离开 ${session.profile?.nickname ?: uid} 剩 ${_state.value.members.size} 人")
    }

    /** 房主主动关房：通知所有人并关闭。 */
    fun close(reason: String) {
        if (_closed.value) return
        _closed.value = true
        val payload = buildJsonObject { put("reason", JsonPrimitive(reason)) }
        broadcastAll(Msg.ROOM_CLOSED, payload)
        sessions.values.forEach { runCatching { it.socket.close() } }
        sessions.clear()
        tickets.revokeAll()
        runCatching { serverSocket?.close() }
        acceptJob?.cancel()
        scope.cancel()
        L.i(TAG, "房间已关闭: $reason")
    }

    // ---------------- 发送 ----------------

    private fun sendText(session: Session, type: String, payload: JsonObject) {
        runCatching {
            FrameCodec.writeText(session.out, textFrame(type, payload).toString())
        }.onFailure { L.d(TAG, "发送失败: ${it.message}") }
    }

    private fun broadcastAll(type: String, payload: JsonObject) {
        val text = textFrame(type, payload).toString()
        sessions.values.forEach { s ->
            runCatching { FrameCodec.writeText(s.out, text) }
                .onFailure {
                    L.d(TAG, "广播失败(${s.remote}): ${it.message}")
                    sessions.remove(s.socketId)
                    runCatching { s.socket.close() }
                }
        }
    }

    private fun broadcastExcept(excludeSocketId: String, type: String, payload: JsonObject) {
        val text = textFrame(type, payload).toString()
        sessions.values.filter { it.socketId != excludeSocketId }.forEach { s ->
            runCatching { FrameCodec.writeText(s.out, text) }
        }
    }

    private fun sendError(session: Session, error: WireError) {
        sendText(session, Msg.ERROR, buildJsonObject {
            put("code", JsonPrimitive(error.code))
            put("message", JsonPrimitive(error.userMessageZh))
        })
    }

    private fun sendJoinResult(session: Session, outcome: JoinOutcome) {
        val payload = when (outcome) {
            is JoinOutcome.Success -> encodeRoomState(outcome.room).let {
                buildJsonObject {
                    put("ok", JsonPrimitive(true))
                    put("room", it)
                    put("self", encodeMember(outcome.self))
                }
            }
            JoinOutcome.WrongPassword -> failJson("wrong_password", "房间密码错误")
            JoinOutcome.RoomFull -> failJson("room_full", "房间人数已满")
            JoinOutcome.RoomClosed -> failJson("room_closed", "房间已关闭")
            JoinOutcome.Rejected -> failJson("rejected", "房主拒绝了你的加入")
            is JoinOutcome.Failed -> failJson("failed", outcome.reason)
        }
        sendText(session, Msg.JOIN_RESULT, payload)
    }

    private fun failJson(code: String, message: String) = buildJsonObject {
        put("ok", JsonPrimitive(false))
        put("code", JsonPrimitive(code))
        put("message", JsonPrimitive(message))
    }

    /** 当前房间摘要（用于发现广播）。 */
    fun summary(): RoomSummary = _state.value.summary

    /**
     * 房主**自己**开始共享（不经过客户端事件通道）。
     *
     * 为什么需要单独一个方法：房主就是服务端，它的 `share_start` 没有 socket 可发，
     * 但房间状态必须与"成员共享"完全一致（否则观看者的 UI 分支会错）。
     */
    fun hostSelfStartSharing(
        width: Int, height: Int, fps: Int, codec: String, bitrate: Int,
        hasAudio: Boolean, sampleRate: Int, channels: Int, mediaPort: Int,
        sharerAddress: String = "",
    ) {
        val previous = _state.value.summary.sharing
        val startedAt = if (previous.active && previous.sharerId == profile.id) previous.startedAtMs else clock.millis()
        updateState { st ->
            st.copy(
                sharerId = profile.id,
                members = st.members.map {
                    if (it.userId == profile.id) it.copy(role = RoomRole.HOST) else it
                },
                summary = st.summary.copy(
                    sharing = SharingState(
                        active = true,
                        sharerId = profile.id,
                        sourceType = MediaSourceType.SCREEN,
                        captureWidth = width,
                        captureHeight = height,
                        captureFps = fps,
                        codecMime = codec,
                        bitrateBps = bitrate,
                        hasAudio = hasAudio,
                        audioSampleRate = sampleRate,
                        audioChannels = channels,
                        sharerAddress = sharerAddress,
                        startedAtMs = startedAt,
                        mediaPort = mediaPort,
                    )
                ),
            )
        }
        broadcastRoomState()
    }

    /** 房主**自己**停止共享。 */
    fun hostSelfStopSharing() {
        updateState { st ->
            st.copy(
                sharerId = null,
                summary = st.summary.copy(sharing = SharingState()),
                members = st.members.map {
                    if (it.role == RoomRole.SHARER) it.copy(role = RoomRole.MEMBER) else it
                },
            )
        }
        broadcastRoomState()
    }

    /**
     * 房主审批共享申请。
     *
     * 说明：房主就是服务端，没有 RoomClient 连接，因此不能走 `SHARE_RESPONSE`
     * 线协议；这里直接改状态并广播。旧版 UI 误用 client 导致房主点"同意"无效。
     */
    fun hostRespondShare(applicantId: UserId, accept: Boolean) {
        if (_state.value.pendingShareRequest != applicantId) return
        if (accept && _state.value.summary.sharing.active) {
            updateState { it.copy(pendingShareRequest = null) }
            broadcastRoomState()
            return
        }
        updateState { st ->
            st.copy(
                pendingShareRequest = null,
                sharerId = if (accept) applicantId else null,
                members = if (!accept) st.members else st.members.map {
                    when (it.userId) {
                        applicantId -> it.copy(role = RoomRole.SHARER)
                        profile.id -> it.copy(role = RoomRole.HOST)
                        else -> if (it.role == RoomRole.SHARER) it.copy(role = RoomRole.MEMBER) else it
                    }
                },
            )
        }
        broadcastRoomState()
    }

    /** 房主更新自己的昵称/头像（房主没有客户端连接，不能走 PROFILE_UPDATE）。 */
    fun hostUpdateProfile(nickname: String, avatar: String) {
        val clean = UserProfile.sanitizeNickname(nickname) ?: return
        val safeAvatar = avatar.trim().take(8)
        if (safeAvatar.isEmpty()) return
        updateState { st ->
            st.copy(members = st.members.map {
                if (it.userId == profile.id) it.copy(nickname = clean, avatar = safeAvatar) else it
            })
        }
        broadcastRoomState()
    }

    /** 房主移除成员（不经过客户端事件通道）。 */
    fun hostKick(userId: UserId) {
        val victim = sessions.values.firstOrNull { it.userId == userId } ?: return
        sendText(victim, Msg.KICKED, buildJsonObject { put("reason", JsonPrimitive("房主将你移出房间")) })
        runCatching { victim.socket.close() }
    }

    /** 房主在房间内发言（不经过客户端事件通道）。 */
    fun hostSay(text: String) {
        val clean = ChatMessage.sanitizeText(text) ?: return
        val me = _state.value.members.firstOrNull { it.userId == profile.id } ?: return
        val msg = ChatMessage(
            id = "${profile.id.value}-${clock.nanos()}",
            senderId = profile.id,
            senderNickname = me.nickname,
            senderAvatar = me.avatar,
            text = clean,
            sentAtMs = clock.millis(),
            isReaction = ChatMessage.looksLikeEmojiOnly(clean),
        )
        chatStore.append(msg)
        broadcastAll(Msg.CHAT_RECEIVE, buildJsonObject {
            put("id", JsonPrimitive(msg.id))
            put("senderId", JsonPrimitive(msg.senderId.value))
            put("senderNickname", JsonPrimitive(msg.senderNickname))
            put("senderAvatar", JsonPrimitive(msg.senderAvatar))
            put("text", JsonPrimitive(msg.text))
            put("sentAtMs", JsonPrimitive(msg.sentAtMs))
            put("isReaction", JsonPrimitive(msg.isReaction))
        })
    }

    /** 校验票据（供 MediaHub 回调）。 */
    fun validateMediaTicket(token: String): String? = tickets.validate(token)?.value

    companion object {
        private const val TAG = "RoomServer"
        private const val MAX_SESSIONS = 16

        private fun randomRoomId(): String {
            // 6 位短码：人能口头念、能进二维码；不以 0 开头避免与"无房间"混淆
            val alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
            val rnd = SecureRandom()
            return buildString { repeat(6) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
        }
    }
}
