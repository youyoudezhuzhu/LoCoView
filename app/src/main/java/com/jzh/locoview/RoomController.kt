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
import com.jzh.locoview.core.model.VideoCodecPreference
import com.jzh.locoview.media.source.ScreenSharePipeline
import com.jzh.locoview.service.ScreenShareService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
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

    /**
     * 用户是否希望在**下一次开始共享时**开启浏览器观看。
     *
     * 浏览器 MSE 只能放 H.264，而默认「自动」在 1080p 高码率下会选 H.265；
     * 共享一旦开始就无法在 Android 14+ 复用授权改编码。所以这个开关要在
     * 共享开始前就决定编码格式，并在开始共享时强制 H.264。
     */
    private var browserModeRequested = false

    /** 动态画质调节器（只在共享期间运行）。 */
    private val adaptive = com.jzh.locoview.media.encoder.AdaptiveQuality()
    private var qualityJob: Job? = null
    private var mediaPort: Int = 0
    private var initialWidth = 0
    private var initialHeight = 0
    private var initialBitrate = 0
    private var resolutionChangeUnavailable = false

    private val _browserMode = MutableStateFlow(BrowserModeState())
    /** 浏览器模式状态：是否开启、端口、观看人数、URL 提示。 */
    val browserMode: StateFlow<BrowserModeState> = _browserMode.asStateFlow()

    private val mediaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _shareInfo = MutableStateFlow<SourceInfo?>(null)
    val shareInfo: StateFlow<SourceInfo?> = _shareInfo.asStateFlow()

    private val _shareError = MutableStateFlow<String?>(null)
    val shareError: StateFlow<String?> = _shareError.asStateFlow()

    /** 共享画面相关的非致命提示（目前用于 DRM 黑屏检测）。 */
    private val _shareWarning = MutableStateFlow<String?>(null)
    val shareWarning: StateFlow<String?> = _shareWarning.asStateFlow()
    private var blackScreenJob: Job? = null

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
        // 浏览器观看（MSE）只支持 H.264：用户在开始共享前打开了开关时，
        // 这里把编码固定为 H.264。共享开始后无法再改（Android 14+ 不能复用
        // MediaProjection 授权），所以必须在进管线之前决定。
        val wantsBrowser = enableBrowserMode || browserModeRequested
        val effectiveConfig = if (wantsBrowser && config.codec != VideoCodecPreference.H264) {
            config.copy(codec = VideoCodecPreference.H264)
        } else {
            config
        }
        try {
            val info = pipeline.start(resultCode, data, effectiveConfig)
            _shareInfo.value = info
            _shareError.value = null
            _shareWarning.value = null
            observeBlackScreen(pipeline)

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
            // 浏览器模式：如果用户在开始共享前勾选了，就一起开
            if (wantsBrowser) startBrowserMode(info)

            // 通知房间：我开始共享了（上报**真实参数 + 枢纽端口**）
            mediaPort = hubPort
            initialWidth = info.width
            initialHeight = info.height
            initialBitrate = info.videoBitrateBps
            resolutionChangeUnavailable = false
            notifyShareStarted(info, hubPort)
            startAdaptiveQuality()
        } catch (t: Throwable) {
            L.w(TAG, "启动共享失败: ${t.message}", t)
            _shareError.value = t.message ?: "无法开始共享"
            runCatching { pipeline.stop() }
            runCatching { mediaHub?.stop() }
            mediaHub = null
            sharePipeline = null
        }
    }

    /**
     * 黑屏检测只做提示：受 DRM 保护的内容被系统从采集结果中剔除，
     * 我们既不能也不应绕过。检测器连续数秒看不到亮像素时才提示用户。
     */
    private fun observeBlackScreen(pipeline: ScreenSharePipeline) {
        blackScreenJob?.cancel()
        blackScreenJob = scope.launch {
            pipeline.blackScreen.collect { black ->
                _shareWarning.value = if (black) {
                    "共享画面可能是黑屏。受版权保护的内容不会被系统录屏，这是 Android 的限制，无法绕过。"
                } else null
            }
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

    /**
     * 每 2 秒采样一次每个观看者的发送/丢弃计数，交给 [AdaptiveQuality] 决策。
     *
     * 只基于**发送端自己的队列丢弃**，不假设网络状况；没有观看者时不做任何事。
     */
    private fun startAdaptiveQuality() {
        qualityJob?.cancel()
        adaptive.reset()
        qualityJob = scope.launch {
            while (isActive) {
                delay(QUALITY_SAMPLE_INTERVAL_MS)
                val viewers = browserServer?.connectedViewers() ?: 0
                if (_browserMode.value.enabled && _browserMode.value.viewers != viewers) {
                    _browserMode.value = _browserMode.value.copy(viewers = viewers)
                }
                runCatching { adaptQualityTick() }
                    .onFailure { L.d(TAG, "动态画质采样失败: ${it.message}") }
            }
        }
    }

    private suspend fun adaptQualityTick() {
        val pipeline = sharePipeline ?: return
        val hub = mediaHub ?: return
        val info = _shareInfo.value ?: return
        if (initialWidth <= 0 || initialHeight <= 0) return
        val stats = hub.stats()
        if (stats.isEmpty()) return

        // 分辨率降低后，码率上限也按像素数同比降低；否则 720P 会占着 1080P 的码率。
        val pixelRatio = info.width.toDouble() * info.height /
            (initialWidth.toDouble() * initialHeight)
        val ceiling = (initialBitrate * pixelRatio).toInt()
            .coerceIn(MIN_BITRATE_BPS, initialBitrate)
        val settings = com.jzh.locoview.media.encoder.AdaptiveQuality.Settings(
            width = info.width,
            height = info.height,
            fps = info.fps,
            bitrateBps = info.videoBitrateBps,
            maxBitrateBps = ceiling,
        )
        val samples = stats.associate {
            it.id to com.jzh.locoview.media.encoder.AdaptiveQuality.Sample(it.sent, it.dropped)
        }
        when (val decision = adaptive.update(container.clock.millis(), settings, samples)) {
            is com.jzh.locoview.media.encoder.AdaptiveQuality.Decision.Keep -> Unit
            is com.jzh.locoview.media.encoder.AdaptiveQuality.Decision.Bitrate -> {
                pipeline.setBitrate(decision.bitrateBps)
                val updated = info.copy(videoBitrateBps = decision.bitrateBps)
                _shareInfo.value = updated
                notifyShareStarted(updated, mediaPort)
                L.i(TAG, "动态码率 → ${decision.bitrateBps / 1000}kbps")
            }
            is com.jzh.locoview.media.encoder.AdaptiveQuality.Decision.Resolution -> {
                if (resolutionChangeUnavailable) return
                val s = decision.settings
                val updated = pipeline.changeQuality(s.width, s.height, s.fps, s.bitrateBps)
                if (updated == null) {
                    // 设备不支持中途重建编码器时，后续不再尝试，避免每 5 秒抖动一次。
                    resolutionChangeUnavailable = true
                    L.w(TAG, "动态降分辨率不可用，保持当前分辨率")
                    return
                }
                browserBridge?.updateVideoSize(updated.width, updated.height, updated.fps)
                _shareInfo.value = updated
                notifyShareStarted(updated, mediaPort)
                L.i(TAG, "动态分辨率 → ${updated.width}x${updated.height}")
            }
        }
    }

    fun stopSharing() {
        qualityJob?.cancel()
        qualityJob = null
        adaptive.reset()
        blackScreenJob?.cancel()
        blackScreenJob = null
        _shareWarning.value = null
        mediaPort = 0
        resolutionChangeUnavailable = false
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
                // 与 App 内的媒体枢纽使用同一个房间级令牌；不能用 TicketRegistry，
                // 那是"观看者向共享者订阅"的一次性票据，不是房间媒体令牌。
                validateTicket = { token -> isValidBrowserTicket(token) },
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
                validateTicket = { token -> isValidBrowserTicket(token) },
                roomInfo = { buildRoomInfoJson() },
                onChat = { nick, text -> sendChat("[$nick] $text") },
                recentChat = { buildChatJson() },
                port = port,
            )

            val ip = com.jzh.locoview.core.network.LanAddress.primaryHostAddress() ?: "127.0.0.1"
            _browserMode.value = BrowserModeState(
                enabled = true,
                port = port,
                host = ip,
                ticketHint = _room.value?.mediaToken.orEmpty(),
                viewers = srv.connectedViewers(),
            )
            L.i(TAG, "浏览器模式已开启 ${_browserMode.value.url}")
        } catch (t: Throwable) {
            L.w(TAG, "浏览器模式启动失败: ${t.message}", t)
            _browserMode.value = BrowserModeState(error = t.message ?: "浏览器模式启动失败")
        }
    }

    /**
     * 邀请面板里的「浏览器观看」开关。
     *
     * 有两种时机：
     * - **共享开始前**打开：记下选择，开始共享时强制 H.264 并自动开服务；
     * - **共享中**打开：仅当当前编码是 H.264 才能立即开，否则给出可操作的
     *   提示（H.265 无法在共享中途切换，Android 14+ 不能复用投屏授权）。
     */
    fun setBrowserModeEnabled(enabled: Boolean) {
        if (!enabled) {
            browserModeRequested = false
            stopBrowserMode()
            return
        }
        if (_browserMode.value.enabled && _browserMode.value.url.isNotEmpty()) return
        val info = _shareInfo.value
        if (info == null) {
            browserModeRequested = true
            val ip = com.jzh.locoview.core.network.LanAddress.primaryHostAddress() ?: "127.0.0.1"
            _browserMode.value = BrowserModeState(enabled = true, host = ip, pending = true)
            return
        }
        if (!info.videoMime.contains("avc", ignoreCase = true)) {
            browserModeRequested = false
            _browserMode.value = BrowserModeState(
                error = "当前共享使用 H.265，浏览器无法播放。请先停止共享，重新打开这个开关，" +
                    "再开始共享——那一次会自动改用 H.264。",
            )
            return
        }
        startBrowserMode(info)
    }

    /** 停止浏览器模式（共享结束时自动调用）。 */
    private fun stopBrowserMode() {
        runCatching { browserBridge?.stop() }
        browserBridge = null
        runCatching { browserServer?.stop() }
        browserServer = null
        browserPort = 0
        // 如果用户已经选了"下次共享也开浏览器观看"，开关保持打开（等待中）。
        val wasRequested = browserModeRequested
        val ip = com.jzh.locoview.core.network.LanAddress.primaryHostAddress() ?: "127.0.0.1"
        _browserMode.value = if (wasRequested) {
            BrowserModeState(enabled = true, host = ip, pending = true)
        } else {
            BrowserModeState()
        }
    }

    /** 浏览器模式状态快照（给 UI 用）。 */
    data class BrowserModeState(
        val enabled: Boolean = false,
        val port: Int = 0,
        val host: String = "",
        val ticketHint: String = "",
        val viewers: Int = 0,
        val error: String? = null,
        /** 已选择开启，但要等到下一次开始共享才真正生效。 */
        val pending: Boolean = false,
    ) {
        /** 给用户看的完整地址（浏览器里直接打开，必须带房间令牌）。 */
        val url: String
            get() = if (enabled && host.isNotEmpty() && ticketHint.isNotEmpty()) {
                "http://${com.jzh.locoview.core.network.LanAddress.formatHostPort(host, port)}/?t=$ticketHint"
            } else ""
    }

    /** 浏览器模式是否可用（媒体令牌存在且服务器已启动）。 */
    fun browserTicket(): String = _room.value?.mediaToken.orEmpty()

    private fun isValidBrowserTicket(token: String): Boolean {
        val expected = _room.value?.mediaToken.orEmpty()
        return token.isNotBlank() && expected.isNotBlank() && token == expected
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
        browserModeRequested = false
        stopSharing()
        session?.server?.close("房主关闭了房间")
        session?.client?.closeRoom()
        container.endSession()
        session = null
        _room.value = null
        _createdRoom.value = null
    }

    fun leave() {
        browserModeRequested = false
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

    private companion object {
        const val TAG = "RoomController"
        const val QUALITY_SAMPLE_INTERVAL_MS = 2_000L
        const val MIN_BITRATE_BPS = 1_500_000
    }
}
