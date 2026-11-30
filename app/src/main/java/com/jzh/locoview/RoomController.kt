package com.jzh.locoview

import android.content.Intent
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.diagnostics.DiagnosticsCollector
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.SourceConfig
import com.jzh.locoview.core.model.SourceInfo
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.media.source.ScreenSharePipeline
import com.jzh.locoview.service.ScreenShareService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 房间控制器：把「UI 事件」翻译成「房间/媒体操作」，并把状态收敛成 UI 能直接用的形式。
 *
 * 为什么要有这一层（而不是让 Composable 直接调 RoomServer/RoomClient）：
 * - Composable 需要的是**扁平状态**（当前房间、聊天列表、是否在共享、错误提示）；
 * - 而底层是两套不同形态的对象（房主是 RoomServer、成员是 RoomClient），
 *   让 UI 去判断"我是哪种"会把分支散落到每个页面；
 * - 这里统一成"房主/成员只是内部实现差异"，UI 只看到 [RoomState]。
 *
 * 线程：所有方法都是 suspend 或在内部 scope 上 launch，主线程只做状态写入。
 */
class RoomController(
    private val container: AppContainer,
    private val profile: UserProfile,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var session: RoomSession? = null

    private val _room = MutableStateFlow<RoomState?>(null)
    val room: StateFlow<RoomState?> = _room.asStateFlow()

    private val _chat = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chat: StateFlow<List<ChatMessage>> = _chat.asStateFlow()

    private val _reconnecting = MutableStateFlow(false)
    val reconnecting: StateFlow<Boolean> = _reconnecting.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _createdRoom = MutableStateFlow<com.jzh.locoview.core.model.RoomSummary?>(null)
    /** 房主创建房间后的摘要（含真实端口），用于邀请面板展示地址。 */
    val createdRoom: StateFlow<com.jzh.locoview.core.model.RoomSummary?> = _createdRoom.asStateFlow()

    /** 共享管线（仅共享者非 null）。 */
    private var sharePipeline: ScreenSharePipeline? = null

    /** 共享者侧媒体枢纽（分发编码帧给观看者）。 */
    private var mediaHub: com.jzh.locoview.media.transport.MediaHub? = null

    /** 浏览器模式（局域网内浏览器作为观看者）。 */
    private var browserBridge: com.jzh.locoview.media.transport.web.BrowserModeBridge? = null
    private var browserServer: com.jzh.locoview.media.transport.web.BrowserStreamServer? = null
    private var browserPort: Int = 0

    private val _browserMode = MutableStateFlow(BrowserModeState())
    /** 浏览器模式状态：是否开启、端口、观看人数、URL 提示。 */
    val browserMode: StateFlow<BrowserModeState> = _browserMode.asStateFlow()

    private val mediaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _shareInfo = MutableStateFlow<SourceInfo?>(null)
    val shareInfo: StateFlow<SourceInfo?> = _shareInfo.asStateFlow()

    private val _shareError = MutableStateFlow<String?>(null)
    val shareError: StateFlow<String?> = _shareError.asStateFlow()

    val isHost: Boolean get() = session?.isHost == true
    val selfId: UserId get() = profile.id

    // ---------------- 房主：创建房间 ----------------

    suspend fun createRoom(name: String, password: String?, maxMembers: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                // 房间名兜底：允许空，但为空时用昵称
                val finalName = name.trim().ifEmpty { "${profile.nickname} 的放映厅" }
                val s = container.createSession()
                session = s
                val summary = s.startAsHost(profile, finalName, password, maxMembers)
                _createdRoom.value = summary
                _room.value = s.server?.state?.value
                observeHostState(s)
                Result.success(Unit)
            } catch (t: Throwable) {
                L.w(TAG, "创建房间失败: ${t.message}", t)
                _error.value = t.message ?: "创建房间失败"
                Result.failure(t)
            }
        }

    private fun observeHostState(s: RoomSession) {
        val srv = s.server ?: return
        scope.launch {
            srv.state.collect { room ->
                _room.value = room
                // 成员数/共享状态变化后立即更新局域网广播，否则首页卡片会一直是旧数据。
                runCatching { s.updateAdvertisement(room.summary) }
            }
        }
        scope.launch {
            srv.chat.collect { _chat.value = it }
        }
        scope.launch {
            srv.closed.collect { closed ->
                if (closed) {
                    _error.value = "房间已关闭"
                    _room.value = null
                }
            }
        }
    }

    // ---------------- 成员：加入房间 ----------------

    suspend fun joinRoom(host: String, port: Int, password: String?): JoinOutcome =
        withContext(Dispatchers.IO) {
            val s = container.createSession()
            session = s
            val outcome = s.startAsMember(profile, host, port, password)
            when (outcome) {
                is JoinOutcome.Success -> {
                    observeClientState(s)
                    _room.value = outcome.room
                }
                else -> {
                    container.endSession()
                    session = null
                }
            }
            outcome
        }

    private fun observeClientState(s: RoomSession) {
        val c = s.client ?: return
        scope.launch { c.room.collect { _room.value = it } }
        scope.launch { c.chat.collect { _chat.value = it } }
        scope.launch {
            c.connection.collect { st ->
                _reconnecting.value = st == com.jzh.locoview.room.client.RoomClient.ConnectionState.RECONNECTING
                if (st == com.jzh.locoview.room.client.RoomClient.ConnectionState.CLOSED) {
                    _error.value = "与房主的连接已断开"
                }
            }
        }
    }

    // ---------------- 共享 ----------------

    /**
     * 启动屏幕共享。
     *
     * 调用前必须：
     * 1. 已经 `ScreenShareService.start()`（前台服务，Android 14+ 硬要求）；
     * 2. 拿到用户的授权结果（resultCode + data）。
     */
    fun startSharing(
        resultCode: Int,
        data: Intent,
        config: SourceConfig,
        /** 是否同时开启局域网浏览器模式（浏览器作为观看者）。 */
        enableBrowserMode: Boolean = false,
    ) {
        val ctx = container.let { com.jzh.locoview.LoCoViewApp.instance }
        val pipeline = ScreenSharePipeline(
            context = ctx,
            clock = container.clock,
            // 真正的分发在下方 bindSink() 接入 MediaHub；这里的回调保持为空，
            // 避免同一帧被发送两次。
            onVideoFrame = { _, _, _, _ -> },
            onAudioFrame = { _, _, _ -> },
            onStopped = { reason ->
                _shareError.value = reason
                stopSharing()
            },
        )
        sharePipeline = pipeline
        try {
            val info = pipeline.start(resultCode, data, config)
            _shareInfo.value = info
            _shareError.value = null

            // 启动媒体枢纽：观看者凭票据向这里订阅
            val hub = com.jzh.locoview.media.transport.MediaHub(
                scope = mediaScope,
                clock = container.clock,
                port = 0, // 系统分配
                // 房间级媒体令牌：任何成员都持有同一个令牌，因此成员共享时
                // 观看者也能通过共享者本机的校验（旧实现只认共享者自己的票据）。
                validateTicket = { token ->
                    val expected = _room.value?.mediaToken.orEmpty()
                    expected.isNotBlank() && token == expected
                },
                onNeedKeyFrame = {
                    sharePipeline?.requestKeyFrame()
                    container.diagnostics.inc(DiagnosticsCollector.Names.KEYFRAME_REQUESTS)
                },
            )
            val hubPort = hub.start()
            mediaHub = hub
            // 把采集管线接到枢纽：**这一步是之前缺失的接线**
            pipeline.bindSink(
                onVideo = { bytes, captureNanos, keyFrame, isConfig ->
                    // ① 分发给 App 观众（自定义 UDP 通道）
                    hub.submitVideo(bytes, captureNanos, keyFrame, isConfig)
                    // ② 分发给浏览器观众（fMP4 over HTTP）
                    //    browserBridge 可能还没创建（下面才 startBrowserMode），
                    //    用可空引用判断，第一帧丢了也没关系——fMP4 本来就从 IDR 开始。
                    browserBridge?.onEncodedFrame(bytes, captureNanos, keyFrame, isConfig)
                    container.diagnostics.inc("count.videoFramesSent")
                },
                onAudio = { pcm, frames, tsNanos ->
                    hub.submitAudio(pcm, tsNanos)
                    // 浏览器模式第一版只推视频：音频需要独立的 SourceBuffer 与
                    // 音画同步，复杂度高一个量级，留到后续版本（见 docs/KNOWN_ISSUES.md）
                },
            )
            // 浏览器模式：如果用户在开始共享时勾选了，就一起开
            if (enableBrowserMode) startBrowserMode(info)

            // 通知房间：我开始共享了（上报**真实参数 + 枢纽端口**）
            notifyShareStarted(info, hubPort)
        } catch (t: Throwable) {
            L.w(TAG, "启动共享失败: ${t.message}", t)
            _shareError.value = t.message ?: "无法开始共享"
            runCatching { mediaHub?.stop() }
            mediaHub = null
            sharePipeline = null
        }
    }

    private fun notifyShareStarted(info: SourceInfo, mediaPort: Int) {
        val s = session ?: return
        val hasAudio = info.audioEnabled
        val address = com.jzh.locoview.core.network.LanAddress.primaryHostAddress().orEmpty()
        when {
            s.isHost ->
                s.server?.hostSelfStartSharing(
                    width = info.width,
                    height = info.height,
                    fps = info.fps,
                    codec = info.videoMime,
                    bitrate = info.videoBitrateBps,
                    hasAudio = hasAudio,
                    sampleRate = info.audioSampleRate,
                    channels = info.audioChannels,
                    mediaPort = mediaPort,
                    sharerAddress = address,
                )
            else ->
                s.client?.startSharing(
                    width = info.width,
                    height = info.height,
                    fps = info.fps,
                    codec = info.videoMime,
                    bitrate = info.videoBitrateBps,
                    hasAudio = hasAudio,
                    sampleRate = info.audioSampleRate,
                    channels = info.audioChannels,
                    mediaPort = mediaPort,
                    sharerAddress = address,
                )
        }
    }

    fun stopSharing() {
        stopBrowserMode()
        runCatching { sharePipeline?.stop() }
        sharePipeline = null
        runCatching { mediaHub?.stop() }
        mediaHub = null
        _shareInfo.value = null
        session?.let { s ->
            if (s.isHost) s.server?.hostSelfStopSharing() else s.client?.stopSharing()
        }
        ScreenShareService.stop(com.jzh.locoview.LoCoViewApp.instance)
    }

    fun requestKeyFrame() {
        sharePipeline?.requestKeyFrame()
        browserBridge?.keyFrameCallback?.invoke()
    }

    // ---------------- 浏览器模式 ----------------

    /**
     * 开启局域网浏览器模式。
     *
     * 浏览器访问 `http://<手机IP>:<port>/?t=<ticket>` 即可观看。
     * 为什么用浏览器 + MSE 而不是 WebRTC：局域网直连不需要信令/ICE，
     * 而 MSE 能精确控制缓冲（见 BrowserStreamServer 的注释）。
     */
    private fun startBrowserMode(info: SourceInfo) {
        try {
            val srv = com.jzh.locoview.media.transport.web.BrowserStreamServer(
                validateTicket = { token ->
                    // 与 App 内的媒体票据同源；房主侧用 server 的校验，
                    // 成员共享者侧用 client 的当前票据比对。
                    session?.server?.validateMediaTicket(token) != null ||
                        session?.client?.currentTicket()?.let { it == token } == true
                },
                roomInfo = { buildRoomInfoJson() },
                onChatFromBrowser = { nick, text ->
                    // 浏览器观众发的消息进入房间聊天
                    sendChat("[$nick] $text")
                },
                recentChatJson = { buildChatJson() },
            )
            browserServer = srv
            val bridge = com.jzh.locoview.media.transport.web.BrowserModeBridge(
                clock = container.clock,
                server = srv,
            )
            browserBridge = bridge
            bridge.keyFrameCallback = { sharePipeline?.requestKeyFrame() }

            val port = srv.start()
            browserPort = port
            bridge.start(
                width = info.width,
                height = info.height,
                fps = info.fps,
                validateTicket = { token ->
                    session?.server?.validateMediaTicket(token) != null ||
                        session?.client?.currentTicket()?.let { it == token } == true
                },
                roomInfo = { buildRoomInfoJson() },
                onChat = { nick, text -> sendChat("[$nick] $text") },
                recentChat = { buildChatJson() },
                port = port,
            )

            val ip = com.jzh.locoview.core.network.LanAddress.primaryHostAddress() ?: "127.0.0.1"
            val ticket = session?.server?.let { "_" } ?: session?.client?.currentTicket() ?: ""
            _browserMode.value = BrowserModeState(
                enabled = true,
                port = port,
                host = ip,
                ticketHint = ticket,
                viewers = 0,
            )
            L.i(TAG, "浏览器模式已开启 http://$ip:$port")
        } catch (t: Throwable) {
            L.w(TAG, "浏览器模式启动失败: ${t.message}", t)
            _browserMode.value = BrowserModeState(error = t.message ?: "浏览器模式启动失败")
        }
    }

    /** 停止浏览器模式（共享结束时自动调用）。 */
    private fun stopBrowserMode() {
        runCatching { browserBridge?.stop() }
        browserBridge = null
        runCatching { browserServer?.stop() }
        browserServer = null
        browserPort = 0
        _browserMode.value = BrowserModeState()
    }

    /** 浏览器模式状态快照（给 UI 用）。 */
    data class BrowserModeState(
        val enabled: Boolean = false,
        val port: Int = 0,
        val host: String = "",
        val ticketHint: String = "",
        val viewers: Int = 0,
        val error: String? = null,
    ) {
        /** 给用户看的完整地址（浏览器里直接打开）。 */
        val url: String get() = if (enabled && host.isNotEmpty()) "http://$host:$port" else ""
    }

    private fun buildRoomInfoJson(): String {
        val room = _room.value ?: return """{"name":"未加入房间","members":0}"""
        val sharing = room.summary.sharing
        val quality = sharing.qualityLabel.replace("\"", "")
        val name = room.summary.name.replace("\"", "")
        return buildString {
            append("{"); append("\"name\":\""); append(name); append("\",")
            append("\"members\":"); append(room.members.size); append(",")
            append("\"sharing\":"); append(sharing.active); append(",")
            append("\"quality\":\""); append(quality); append("\",")
            append("\"width\":"); append(sharing.captureWidth); append(",")
            append("\"height\":"); append(sharing.captureHeight)
            append("}")
        }
    }

    private fun buildChatJson(): String {
        val list = _chat.value
        return buildString {
            append("[")
            list.takeLast(20).forEachIndexed { i, m ->
                if (i > 0) append(",")
                append("{\"id\":\""); append(m.id); append("\",")
                append("\"nick\":\""); append(m.senderNickname.replace("\"", "")); append("\",")
                append("\"avatar\":\""); append(m.senderAvatar.replace("\"", "")); append("\",")
                append("\"text\":\""); append(m.text.replace("\"", "\\\"").replace("\n", " ")); append("\"}")
            }
            append("]")
        }
    }

    // ---------------- 聊天 ----------------

    fun sendChat(text: String) {
        val s = session ?: return
        if (s.isHost) s.server?.hostSay(text) else s.client?.sendChat(text)
    }

    // ---------------- 共享申请 ----------------

    fun requestShare() {
        val s = session ?: return
        if (!s.isHost) s.client?.requestShare()
    }

    fun respondShare(applicantId: UserId, accept: Boolean) {
        val s = session ?: return
        if (s.isHost) {
            s.server?.hostRespondShare(applicantId, accept)
        } else {
            s.client?.respondShare(applicantId, accept)
        }
    }

    /** 房间内修改昵称/头像：房主与成员走不同通道，改完立即广播。 */
    fun updateProfile(nickname: String, avatar: String) {
        val s = session ?: return
        if (s.isHost) s.server?.hostUpdateProfile(nickname, avatar)
        else s.client?.updateProfile(nickname, avatar)
    }

    // ---------------- 管理 ----------------

    fun kick(userId: UserId) {
        val s = session ?: return
        if (s.isHost) s.server?.hostKick(userId) else s.client?.kick(userId)
    }

    fun closeRoom() {
        session?.server?.close("房主关闭了房间")
        session?.client?.closeRoom()
        container.endSession()
        session = null
        _room.value = null
        _createdRoom.value = null
    }

    fun leave() {
        stopSharing()
        stopBrowserMode()
        session?.client?.let { c -> scope.launch { c.leave() } }
        runCatching { session?.server?.close("所有人已离开") }
        container.endSession()
        session = null
        _room.value = null
        _chat.value = emptyList()
        _createdRoom.value = null
    }

    fun clearError() {
        _error.value = null
        _shareError.value = null
    }

    /** 当前共享状态（来自房间状态，而不是本地 pipeline）。 */
    fun sharingState(): SharingState = _room.value?.summary?.sharing ?: SharingState()

    fun isSelfSharer(): Boolean = _room.value?.sharerId == selfId

    fun isSelfHost(): Boolean =
        _room.value?.members?.firstOrNull { it.userId == selfId }?.role == RoomRole.HOST

    /**
     * 观众侧的时钟同步实例（由 RoomClient 持有，走控制通道的 PING/PONG）。
     * 房主自己没有"与自己对钟"的需求，此时返回一个空实例（RoomClock 会退化为不受信）。
     */
    /** 观看者向共享者订阅媒体时用的票据（房主自己不需要）。 */
    fun currentTicket(): String? = _room.value?.mediaToken?.takeIf { it.isNotBlank() }
        ?: session?.client?.currentTicket()

    fun clockSyncForViewer(): com.jzh.locoview.sync.clock.ClockSync =
        session?.client?.clockSync ?: com.jzh.locoview.sync.clock.ClockSync(container.clock)

    private companion object { const val TAG = "RoomController" }
}
