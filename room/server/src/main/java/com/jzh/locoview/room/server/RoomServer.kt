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
    private val portalPort: Int = 0,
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

    /** 观看端发来的画质切换请求（仅当房主自己是共享者时触发）。 */
    private val _qualityRequests = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
    val qualityRequests: kotlinx.coroutines.flow.SharedFlow<String> = _qualityRequests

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
                portalPort = portalPort,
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
    private val stateLock = Any()
    private val sendDispatcher = Dispatchers.IO.limitedParallelism(1)

    private var serverSocket: ServerSocket? = null
    private var acceptJob: kotlinx.coroutines.Job? = null

    class Session(
        val socketId: String,
        val socket: Socket,
        val out: java.io.OutputStream,
        val remote: String,
        @Volatile var userId: UserId? = null,
        @Volatile var profile: UserProfile? = null,
        val rateLimiter: ChatRateLimiter,
        val outLock: Any = Any(),
    )

    /** 启动监听。返回实际控制端口（支持传 0 让系统分配）。 */
    suspend fun start(): Int = withContext(Dispatchers.IO) {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(controlPort))
        serverSocket = ss
        val actualPort = ss.localPort
        synchronized(stateLock) {
            _state.value = _state.value.copy(
                summary = _state.value.summary.copy(controlPort = actualPort, mediaPort = mediaPort)
            )
        }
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
        // 未认证前 10s 必须完成 JOIN；认证后切为 35s（3.5 倍心跳周期）回收静默断网僵尸连接。
        runCatching { socket.soTimeout = PRE_JOIN_TIMEOUT_MS }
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
        if (session.userId == null) {
            sendError(session, WireError.NOT_JOINED)
            return
        }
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
        writeFrame(session, WireProtocol.TYPE_PONG, payload.toString().toByteArray(Charsets.UTF_8))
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
            Msg.SHARE_QUALITY -> handleShareQuality(session, payload)
            Msg.PROFILE_UPDATE -> handleProfileUpdate(session, payload)
            Msg.ROOM_SETTINGS_UPDATE -> handleRoomSettingsUpdate(session, payload)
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
            ?: payload
        val idRaw = (userJson["id"] as? JsonPrimitive)?.content?.trim().orEmpty()
        if (idRaw.isEmpty()) {
            sendError(session, WireError.BAD_FRAME)
            runCatching { session.socket.close() }
            return
        }
        val nickname = UserProfile.sanitizeNickname((userJson["nickname"] as? JsonPrimitive)?.content.orEmpty())
            ?: run {
                sendError(session, WireError.BAD_FRAME)
                runCatching { session.socket.close() }
                return
            }
        val avatar = sanitizeAvatar((userJson["avatar"] as? JsonPrimitive)?.content)
        val passwordGuess = (payload["password"] as? JsonPrimitive)?.content
        val isBrowser = (payload["isBrowser"] as? JsonPrimitive)?.content?.toBoolean()
            ?: (userJson["isBrowser"] as? JsonPrimitive)?.content?.toBoolean()
            ?: false

        if (_closed.value) {
            sendJoinResult(session, JoinOutcome.RoomClosed)
            runCatching { session.socket.close() }
            return
        }
        // 密码校验在本地做；不下发、不记录明文；失败后立即关 socket 防止滞留/窃听
        if (gate != null && (passwordGuess == null || !gate.verify(passwordGuess))) {
            L.d(TAG, "密码错误 from ${session.remote} pw=${L.redact(passwordGuess)}")
            sendJoinResult(session, JoinOutcome.WrongPassword)
            runCatching { session.socket.close() }
            return
        }

        val userId = UserId(idRaw)
        // 禁止客户端冒充房主 UUID 加入（房主在本机不走 TCP，冒充会获得踢人/关房权限并把真房主踢掉）。
        if (userId == profile.id) {
            L.w(TAG, "拒绝冒充房主身份的连接 from ${session.remote}")
            sendJoinResult(session, JoinOutcome.Rejected)
            runCatching { session.socket.close() }
            return
        }

        var oldSession: Session? = null
        val joinedResult: Pair<RoomState, Member>? = synchronized(stateLock) {
            if (_closed.value) return@synchronized null
            val currentState = _state.value
            val prevMember = currentState.members.firstOrNull { it.userId == userId }
            val isReconnect = prevMember != null
            if (!isReconnect && currentState.members.size >= maxMembers) {
                return@synchronized null
            }
            // 同 UUID 重连：先清空旧会话的 userId 再关旧 socket，防止旧 serve() 的 finally
            // 把刚刚重连成功的新成员删掉或撤销票据。
            val existing = sessions.values.firstOrNull { it.userId == userId && it.socketId != session.socketId }
            if (existing != null) {
                existing.userId = null
                sessions.remove(existing.socketId)
                oldSession = existing
            }
            session.userId = userId
            session.profile = UserProfile(userId, nickname, avatar)
            val now = clock.millis()
            val member = Member(
                userId = userId,
                nickname = nickname,
                avatar = avatar,
                role = prevMember?.role ?: RoomRole.MEMBER,
                joinedAtMs = prevMember?.joinedAtMs ?: now,
                lastSeenMs = now,
                isBrowser = isBrowser || (prevMember?.isBrowser == true),
            )
            val next = updateStateLocked { st ->
                val others = st.members.filterNot { it.userId == userId }
                st.copy(members = others + member)
            }
            next to member
        }

        oldSession?.let { runCatching { it.socket.close() } }

        if (joinedResult == null) {
            val outcome = if (_closed.value) JoinOutcome.RoomClosed else JoinOutcome.RoomFull
            sendJoinResult(session, outcome)
            runCatching { session.socket.close() }
            return
        }

        val (roomState, member) = joinedResult
        runCatching { session.socket.soTimeout = IDLE_TIMEOUT_MS }
        sendJoinResult(session, JoinOutcome.Success(roomState, member))
        broadcastExcept(session.socketId, Msg.MEMBER_JOINED, encodeMember(member))
        broadcastRoomState()
        L.i(TAG, "成员加入 ${nickname}($userId) 共 ${roomState.members.size} 人")
    }

    private fun handleLeave(session: Session) {
        removeMember(session, kicked = false)
        runCatching { session.socket.close() }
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
        // 广播给所有已认证成员（含发送者，用于统一渲染顺序与确认）
        broadcastAll(Msg.CHAT_RECEIVE, encodeChat(msg))
    }

    private fun handleShareRequest(session: Session) {
        val uid = session.userId ?: run { sendError(session, WireError.NOT_JOINED); return }
        val rejection = synchronized(stateLock) {
            val cur = _state.value
            val requester = cur.members.firstOrNull { it.userId == uid }
            when {
                requester?.isBrowser == true -> WireError.UNSUPPORTED
                cur.summary.sharing.active -> WireError.NOT_SHARER
                else -> {
                    updateStateLocked { it.copy(pendingShareRequest = uid) }
                    null
                }
            }
        }
        if (rejection != null) {
            sendError(session, rejection)
            return
        }
        broadcastRoomState()
    }

    private fun handleShareResponse(session: Session, payload: JsonObject) {
        if (session.userId != profile.id) { sendError(session, WireError.NOT_HOST); return }
        val targetId = (payload["userId"] as? JsonPrimitive)?.content ?: return
        val accept = (payload["accept"] as? JsonPrimitive)?.content?.toBoolean() ?: false
        val target = UserId(targetId)
        updateState { st ->
            if (accept && !st.summary.sharing.active) {
                st.copy(
                    pendingShareRequest = null,
                    sharerId = target,
                    members = st.members.map {
                        when (it.userId) {
                            target -> it.copy(role = RoomRole.SHARER)
                            profile.id -> it.copy(role = RoomRole.HOST)
                            else -> if (it.role == RoomRole.SHARER) it.copy(role = RoomRole.MEMBER) else it
                        }
                    }.distinctBy { it.userId },
                )
            } else {
                st.copy(pendingShareRequest = null)
            }
        }
        broadcastRoomState()
    }

    private fun handleShareStart(session: Session, payload: JsonObject) {
        val uid = session.userId ?: return
        val ok = synchronized(stateLock) {
            val cur = _state.value
            if (cur.sharerId != uid) return@synchronized false
            // 动态调画质会重复上报 share_start；同一个人继续共享时保留原始开始时间，
            // 否则观看者 UI 上的"已观看时长"每次都会被重置。
            val previous = cur.summary.sharing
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
                sharerPortalPort = (payload["sharerPortalPort"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
            )
            updateStateLocked { it.copy(summary = it.summary.copy(sharing = sharing)) }
            true
        }
        if (!ok) {
            sendError(session, WireError.NOT_SHARER)
            return
        }
        broadcastRoomState()
    }

    private fun handleShareStop(session: Session) {
        val uid = session.userId ?: return
        val ok = synchronized(stateLock) {
            val hostIsAsking = uid == profile.id
            if (!hostIsAsking && _state.value.sharerId != uid) return@synchronized false
            updateStateLocked { st ->
                st.copy(
                    sharerId = null,
                    summary = st.summary.copy(sharing = SharingState()),
                    members = st.members.map {
                        if (it.role == RoomRole.SHARER) it.copy(role = RoomRole.MEMBER) else it
                    },
                )
            }
            true
        }
        if (!ok) {
            sendError(session, WireError.NOT_SHARER)
            return
        }
        broadcastRoomState()
    }

    private fun handleProfileUpdate(session: Session, payload: JsonObject) {
        val uid = session.userId ?: return
        val nickname = UserProfile.sanitizeNickname((payload["nickname"] as? JsonPrimitive)?.content.orEmpty())
            ?: return
        val rawAvatar = (payload["avatar"] as? JsonPrimitive)?.content ?: return
        val avatar = sanitizeAvatar(rawAvatar)
        session.profile = UserProfile(uid, nickname, avatar)
        updateState { st ->
            st.copy(members = st.members.map {
                if (it.userId == uid) it.copy(nickname = nickname, avatar = avatar) else it
            })
        }
        broadcastRoomState()
    }

    private fun handleRoomSettingsUpdate(session: Session, payload: JsonObject) {
        if (session.userId == null) { sendError(session, WireError.NOT_JOINED); return }
        val mode = (payload["syncMode"] as? JsonPrimitive)?.content?.trim()?.uppercase().orEmpty()
        if (mode !in ALLOWED_SYNC_MODES) return
        val changed = synchronized(stateLock) {
            if (_state.value.syncMode == mode) false
            else {
                updateStateLocked { it.copy(syncMode = mode) }
                true
            }
        }
        if (changed) broadcastRoomState()
    }

    /** 房主自己修改房间级稳定性/同步模式（广播给全房所有接收端统一水位）。 */
    fun hostSetSyncMode(mode: String) {
        val normalized = mode.trim().uppercase()
        if (normalized !in ALLOWED_SYNC_MODES) return
        val changed = synchronized(stateLock) {
            if (_state.value.syncMode == normalized) false
            else {
                updateStateLocked { it.copy(syncMode = normalized) }
                true
            }
        }
        if (changed) broadcastRoomStateAsync()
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

    private fun handleShareQuality(session: Session, payload: JsonObject) {
        if (session.userId == null) {
            sendError(session, WireError.NOT_JOINED); return
        }
        val preset = (payload["preset"] as? JsonPrimitive)?.content?.trim().orEmpty()
        if (preset.isEmpty()) return
        routeQualityRequest(preset)
    }

    /** 房主作为观众时也可一键调节当前共享者的画质。 */
    fun hostRequestQuality(preset: String) {
        val clean = preset.trim()
        if (clean.isEmpty()) return
        routeQualityRequest(clean)
    }

    private fun routeQualityRequest(preset: String) {
        val sharerId = _state.value.sharerId ?: return
        if (sharerId == profile.id) {
            _qualityRequests.tryEmit(preset)
        } else {
            val sharerSession = sessions.values.firstOrNull { it.userId == sharerId } ?: return
            val json = buildJsonObject { put("preset", JsonPrimitive(preset)) }
            scope.launch(sendDispatcher) {
                sendText(sharerSession, Msg.SHARE_QUALITY, json)
            }
        }
    }

    // ---------------- 状态与广播 ----------------

    /** 媒体票据：连接媒体端口时必须出示，防止绕过房间密码（需求 14）。 */
    private val tickets = TicketRegistry(clock)

    fun validateTicket(token: String): UserId? = tickets.validate(token)

    private fun updateState(block: (RoomState) -> RoomState): RoomState =
        synchronized(stateLock) { updateStateLocked(block) }

    private fun updateStateLocked(block: (RoomState) -> RoomState): RoomState {
        val next = block(_state.value).let { st ->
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
        _state.value = next
        return next
    }

    private fun broadcastRoomState() {
        val json = encodeRoomState(_state.value)
        broadcastAll(Msg.ROOM_STATE, json)
    }

    private fun broadcastRoomStateAsync() {
        val json = encodeRoomState(_state.value)
        scope.launch(sendDispatcher) { broadcastAll(Msg.ROOM_STATE, json) }
    }

    private fun onSessionGone(session: Session) {
        removeMember(session, kicked = false)
    }

    private fun removeMember(session: Session, kicked: Boolean) {
        val removed = synchronized(stateLock) {
            val uid = session.userId ?: return
            // 立刻清空 session.userId，保证 handleLeave + finally 不会重复删除或误删后续重连。
            session.userId = null
            // 若该 uid 已被更新的会话接管，绝不动新会话的成员记录。
            val hasNewerSession = sessions.values.any { it.userId == uid && it.socketId != session.socketId }
            if (hasNewerSession) return
            val wasSharer = _state.value.sharerId == uid
            val next = updateStateLocked { st ->
                st.copy(
                    members = st.members.filterNot { it.userId == uid },
                    sharerId = if (wasSharer) null else st.sharerId,
                    summary = st.summary.copy(
                        sharing = if (wasSharer) SharingState() else st.summary.sharing,
                    ),
                    pendingShareRequest = if (st.pendingShareRequest == uid) null else st.pendingShareRequest,
                )
            }
            uid to next
        }
        val (uid, nextState) = removed
        tickets.revokeAll(uid)
        if (nextState.members.isNotEmpty()) {
            broadcastAll(Msg.MEMBER_LEFT, buildJsonObject { put("userId", JsonPrimitive(uid.value)) })
            broadcastRoomState()
        }
        L.i(TAG, "成员离开 ${session.profile?.nickname ?: uid} 剩 ${nextState.members.size} 人")
    }

    /** 房主主动关房：通知所有人并关闭（网络写切到 IO 线程，避免主线程 NetworkOnMainThreadException）。 */
    fun close(reason: String) {
        val alreadyClosed = synchronized(stateLock) {
            if (_closed.value) true
            else {
                _closed.value = true
                false
            }
        }
        if (alreadyClosed) return
        val liveSessions = sessions.values.toList()
        sessions.clear()
        tickets.revokeAll()
        acceptJob?.cancel()
        runCatching { serverSocket?.close() }
        val payload = buildJsonObject { put("reason", JsonPrimitive(reason)) }
        val text = textFrame(Msg.ROOM_CLOSED, payload).toString()
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            liveSessions.forEach { s ->
                if (s.userId != null) {
                    runCatching {
                        synchronized(s.outLock) { FrameCodec.writeText(s.out, text) }
                    }
                }
                runCatching { s.socket.close() }
            }
            scope.cancel()
        }
        L.i(TAG, "房间已关闭: $reason")
    }

    // ---------------- 发送 ----------------

    private fun writeFrame(session: Session, type: Byte, payload: ByteArray) {
        runCatching {
            synchronized(session.outLock) {
                FrameCodec.write(session.out, type, payload)
            }
        }.onFailure { L.d(TAG, "发送帧失败: ${it.message}") }
    }

    private fun sendText(session: Session, type: String, payload: JsonObject) {
        val text = textFrame(type, payload).toString()
        runCatching {
            synchronized(session.outLock) {
                FrameCodec.writeText(session.out, text)
            }
        }.onFailure { L.d(TAG, "发送失败: ${it.message}") }
    }

    private fun broadcastAll(type: String, payload: JsonObject) {
        val text = textFrame(type, payload).toString()
        // 只向已完成认证（userId != null）的会话广播，防止未过密码校验的连接窃听聊天和 mediaToken。
        sessions.values.forEach { s ->
            if (s.userId == null) return@forEach
            runCatching {
                synchronized(s.outLock) { FrameCodec.writeText(s.out, text) }
            }.onFailure {
                L.d(TAG, "广播失败(${s.remote}): ${it.message}")
                sessions.remove(s.socketId)
                runCatching { s.socket.close() }
            }
        }
    }

    private fun broadcastExcept(excludeSocketId: String, type: String, payload: JsonObject) {
        val text = textFrame(type, payload).toString()
        sessions.values.forEach { s ->
            if (s.socketId == excludeSocketId || s.userId == null) return@forEach
            runCatching {
                synchronized(s.outLock) { FrameCodec.writeText(s.out, text) }
            }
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

    private fun encodeChat(msg: ChatMessage) = buildJsonObject {
        put("id", JsonPrimitive(msg.id))
        put("senderId", JsonPrimitive(msg.senderId.value))
        put("senderNickname", JsonPrimitive(msg.senderNickname))
        put("senderAvatar", JsonPrimitive(msg.senderAvatar))
        put("text", JsonPrimitive(msg.text))
        put("sentAtMs", JsonPrimitive(msg.sentAtMs))
        put("isReaction", JsonPrimitive(msg.isReaction))
    }

    /** 当前房间摘要（用于发现广播）。 */
    fun summary(): RoomSummary = _state.value.summary

    /** 本机门户启停时更新房间摘要中的门户端口。 */
    fun updatePortalPort(port: Int) {
        val changed = synchronized(stateLock) {
            val cur = _state.value
            if (cur.summary.portalPort == port) return@synchronized false
            val sh = cur.summary.sharing
            val nextSharing = if (sh.active && sh.sharerId == profile.id) {
                sh.copy(sharerPortalPort = port)
            } else sh
            updateStateLocked {
                it.copy(summary = it.summary.copy(portalPort = port, sharing = nextSharing))
            }
            true
        }
        if (changed) broadcastRoomStateAsync()
    }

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
        sharerPortalPort: Int = 0,
    ) {
        updateState { st ->
            val previous = st.summary.sharing
            val startedAt = if (previous.active && previous.sharerId == profile.id) previous.startedAtMs else clock.millis()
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
                        sharerPortalPort = sharerPortalPort,
                    )
                ),
            )
        }
        broadcastRoomStateAsync()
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
        broadcastRoomStateAsync()
    }

    /**
     * 房主审批共享申请。
     *
     * 说明：房主就是服务端，没有 RoomClient 连接，因此不能走 `SHARE_RESPONSE`
     * 线协议；这里直接改状态并广播。旧版 UI 误用 client 导致房主点"同意"无效。
     */
    fun hostRespondShare(applicantId: UserId, accept: Boolean) {
        val changed = synchronized(stateLock) {
            val cur = _state.value
            if (cur.pendingShareRequest != applicantId) return@synchronized false
            if (accept && cur.summary.sharing.active) {
                updateStateLocked { it.copy(pendingShareRequest = null) }
            } else {
                updateStateLocked { st ->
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
            }
            true
        }
        if (changed) broadcastRoomStateAsync()
    }

    /** 房主更新自己的昵称/头像（房主没有客户端连接，不能走 PROFILE_UPDATE）。 */
    fun hostUpdateProfile(nickname: String, avatar: String) {
        val clean = UserProfile.sanitizeNickname(nickname) ?: return
        val safeAvatar = sanitizeAvatar(avatar)
        updateState { st ->
            st.copy(members = st.members.map {
                if (it.userId == profile.id) it.copy(nickname = clean, avatar = safeAvatar) else it
            })
        }
        broadcastRoomStateAsync()
    }

    /** 房主移除成员（不经过客户端事件通道）。 */
    fun hostKick(userId: UserId) {
        val victim = sessions.values.firstOrNull { it.userId == userId } ?: return
        scope.launch(sendDispatcher) {
            sendText(victim, Msg.KICKED, buildJsonObject { put("reason", JsonPrimitive("房主将你移出房间")) })
            runCatching { victim.socket.close() }
        }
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
        val payload = encodeChat(msg)
        scope.launch(sendDispatcher) { broadcastAll(Msg.CHAT_RECEIVE, payload) }
    }

    /** 校验票据（供 MediaHub 回调）。 */
    fun validateMediaTicket(token: String): String? = tickets.validate(token)?.value

    companion object {
        private const val TAG = "RoomServer"
        private const val MAX_SESSIONS = 16
        private const val PRE_JOIN_TIMEOUT_MS = 10_000
        private const val IDLE_TIMEOUT_MS = 35_000
        private val ALLOWED_SYNC_MODES = setOf("REALTIME", "SYNC", "STABLE")

        /** 保留完整 ZWJ/肤色组合 Emoji，不按 UTF-16 `.take(8)` 硬切产生孤代理。 */
        internal fun sanitizeAvatar(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return "🐼"
            com.jzh.locoview.core.model.EmojiAvatar.sanitize(trimmed)?.let { return it }
            // 兜底：按完整码点截断最多 4 个码点，绝不切断 UTF-16 代理对
            var idx = 0
            var cps = 0
            while (idx < trimmed.length && cps < 4) {
                idx += Character.charCount(trimmed.codePointAt(idx))
                cps++
            }
            return trimmed.substring(0, idx).ifBlank { "🐼" }
        }

        private fun randomRoomId(): String {
            // 6 位短码：人能口头念、能进二维码；不以 0 开头避免与"无房间"混淆
            val alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
            val rnd = SecureRandom()
            return buildString { repeat(6) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
        }
    }
}
