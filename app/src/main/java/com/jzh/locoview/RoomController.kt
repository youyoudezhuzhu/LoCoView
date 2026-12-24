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
import kotlinx.coroutines.cancel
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

    /** 动态画质调节器（只在共享期间运行）。 */
    // 弱网自动调节只降码率，不自动降分辨率：分辨率突变会打断所有观看端，
    // 分辨率只由用户显式选择或屏幕旋转决定。
    private val adaptive = com.jzh.locoview.media.encoder.AdaptiveQuality(
        com.jzh.locoview.media.encoder.AdaptiveQuality.Config(allowResolutionDegrade = false),
    )
    private var qualityJob: Job? = null
    /** 共享端每秒指标采样（只在共享期间运行）。 */
    private var statsJob: Job? = null
    private var mediaPort: Int = 0
    private var initialWidth = 0
    private var initialHeight = 0
    private var initialBitrate = 0
    private var resolutionChangeUnavailable = false
    private var browserCodecSwitchAttempted = false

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
                maybeSwitchCodecForBrowser(room)
                // 成员数/共享状态变化后立即更新局域网广播，否则首页卡片会一直是旧数据。
                runCatching { s.updateAdvertisement(room.summary) }
            }
        }
        scope.launch {
            srv.chat.collect { _chat.value = it }
        }
        scope.launch {
            srv.qualityRequests.collect { preset ->
                applyRequestedQuality(preset)
            }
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
        scope.launch {
            c.room.collect { room ->
                _room.value = room
                if (room != null) maybeSwitchCodecForBrowser(room)
            }
        }
        scope.launch { c.chat.collect { _chat.value = it } }
        scope.launch {
            c.qualityRequests.collect { preset ->
                applyRequestedQuality(preset)
            }
        }
        scope.launch {
            var wasReconnecting = false
            c.connection.collect { st ->
                val reconnectingNow = st == com.jzh.locoview.room.client.RoomClient.ConnectionState.RECONNECTING
                _reconnecting.value = reconnectingNow
                if (wasReconnecting && st == com.jzh.locoview.room.client.RoomClient.ConnectionState.JOINED) {
                    // 成员作为共享者断网重连后，房主已在其掉线时清空了 sharing；
                    // 若本地采集仍在运行，自动重新上报共享参数，无需重进房间或重授权。
                    val info = _shareInfo.value
                    if (sharePipeline != null && info != null && mediaPort > 0) {
                        L.i(TAG, "控制通道重连成功，自动恢复共享状态上报")
                        notifyShareStarted(info, mediaPort)
                    }
                }
                wasReconnecting = reconnectingNow
                if (st == com.jzh.locoview.room.client.RoomClient.ConnectionState.CLOSED) {
                    stopSharing()
                    _error.value = "与房主的连接已断开"
                    _room.value = null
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
    ) {
        startSharingInternal(config) { pipeline, effective ->
            pipeline.start(resultCode, data, effective)
        }
    }

    private fun startSharingInternal(
        config: SourceConfig,
        start: (ScreenSharePipeline, SourceConfig) -> SourceInfo,
    ) {
        val ctx = container.appContext
        // 诊断计数器按「本次共享」计，避免上一次观看留下的计数混进共享端报告。
        container.diagnostics.reset()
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
            onInfoChanged = { info ->
                // 横竖屏切换会重建编码器/VirtualDisplay；宽高必须立刻同步给
                // 房间成员和浏览器，否则它们仍按旧方向解码，PC 端画面会变小。
                _shareInfo.value = info
                if (mediaPort > 0) notifyShareStarted(info, mediaPort)
            },
        )
        sharePipeline = pipeline
        // 房间里已有浏览器观众时必须用 H.264；若本机门户已开启且编码为自动（默认），
        // 也优先选 H.264，避免后续浏览器中途接入时再重建编码器。
        val roomHasBrowser = _room.value?.hasBrowserViewer == true
        val portalActive = container.webPortal.state.value.enabled
        val forceH264 = roomHasBrowser || (portalActive && config.codec == VideoCodecPreference.AUTO)
        val effectiveConfig = if (forceH264 && config.codec != VideoCodecPreference.H264) {
            config.copy(codec = VideoCodecPreference.H264)
        } else {
            config
        }
        browserCodecSwitchAttempted = false
        try {
            val info = start(pipeline, effectiveConfig)
            _shareInfo.value = info
            _shareError.value = null
            _shareWarning.value = null
            ScreenShareService.onStopRequested = { stopSharing() }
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
                    // 分发给 App 观众（自定义 UDP 通道）；浏览器观众由应用级
                    // Web 门户通过 RoomClient 订阅同一条流，不在这里重复推送。
                    hub.submitVideo(bytes, captureNanos, keyFrame, isConfig)
                    container.diagnostics.inc("count.videoFramesSent")
                },
                onAudio = { pcm, frames, tsNanos ->
                    hub.submitAudio(pcm, tsNanos)
                },
            )

            // 通知房间：我开始共享了（上报**真实参数 + 枢纽端口**）
            mediaPort = hubPort
            initialWidth = info.width
            initialHeight = info.height
            initialBitrate = info.videoBitrateBps
            resolutionChangeUnavailable = false
            notifyShareStarted(info, hubPort)
            startAdaptiveQuality()
            startSenderStats()
        } catch (t: Throwable) {
            L.w(TAG, "启动共享失败: ${t.message}", t)
            _shareError.value = t.message ?: "无法开始共享"
            ScreenShareService.onStopRequested = null
            runCatching { pipeline.stop() }
            runCatching { mediaHub?.stop() }
            mediaHub = null
            sharePipeline = null
            _shareInfo.value = null
            ScreenShareService.stop(ctx)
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

    /**
     * 当房间内接入浏览器观众而当前共享使用 H.265 时，尝试无缝热切换编码器到 H.264，
     * 让跨设备门户或手动选择了 H.265 的场景也能被浏览器直接观看。
     */
    private fun maybeSwitchCodecForBrowser(room: RoomState) {
        if (!room.hasBrowserViewer || room.sharerId != profile.id) return
        if (browserCodecSwitchAttempted) return
        val pipeline = sharePipeline ?: return
        val info = _shareInfo.value ?: return
        if (info.videoMime.contains("avc", ignoreCase = true)) return
        browserCodecSwitchAttempted = true
        mediaScope.launch {
            L.i(TAG, "检测到浏览器观众加入房间，正在将共享编码从 ${info.videoMime} 切换为 H.264")
            val updated = runCatching {
                pipeline.changeQuality(
                    width = info.width,
                    height = info.height,
                    fps = info.fps,
                    bitrateBps = info.videoBitrateBps,
                    codec = VideoCodecPreference.H264,
                )
            }.getOrNull()
            if (updated != null && sharePipeline === pipeline) {
                _shareInfo.value = updated
                notifyShareStarted(updated, mediaPort)
            }
        }
    }

    private fun notifyShareStarted(info: SourceInfo, mediaPort: Int) {
        val s = session ?: return
        val hasAudio = info.audioEnabled
        val address = com.jzh.locoview.core.network.LanAddress.primaryHostAddress().orEmpty()
        val sharerPortalPort = container.webPortal.activePort()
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
                    sharerPortalPort = sharerPortalPort,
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
                    sharerPortalPort = sharerPortalPort,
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
                runCatching { adaptQualityTick() }
                    .onFailure { L.d(TAG, "动态画质采样失败: ${it.message}") }
            }
        }
    }

    /**
     * 共享端每秒采样：编码帧率、发送队列深度、实际发送码率、发送丢弃数。
     *
     * 观看端报告里的卡顿必须能和这里对上：编码器仍在出帧、队列没堆积、
     * 码率正常 → 卡顿在接收/解码/调度；否则问题在编码或发送队列。
     */
    private fun startSenderStats() {
        statsJob?.cancel()
        statsJob = scope.launch {
            var prevAtMs = 0L
            var prevEncoded = 0L
            var prevBytes = 0L
            var prevDropped = 0L
            while (isActive) {
                delay(STATS_INTERVAL_MS)
                val pipeline = sharePipeline ?: continue
                val hub = mediaHub ?: continue
                val nowMs = container.clock.millis()
                val encoded = pipeline.stats().video?.encodedFrames ?: 0L
                val viewers = hub.stats()
                val bytes = viewers.sumOf { it.bytesSent }
                val dropped = viewers.sumOf { it.dropped }
                val queue = viewers.maxOfOrNull { it.queued } ?: 0
                val diagnostics = container.diagnostics
                diagnostics.record(DiagnosticsCollector.Names.SEND_QUEUE, queue.toDouble())
                val dtMs = nowMs - prevAtMs
                if (prevAtMs > 0 && dtMs > 0) {
                    val dtSec = dtMs / 1000.0
                    // 换档重建编码器/观看者进出会让累计值回退，按 0 处理。
                    diagnostics.record(
                        DiagnosticsCollector.Names.ENCODE_FPS,
                        (encoded - prevEncoded).coerceAtLeast(0) / dtSec,
                    )
                    diagnostics.record(
                        DiagnosticsCollector.Names.SEND_BITRATE,
                        (bytes - prevBytes).coerceAtLeast(0) * 8.0 / dtSec,
                    )
                    if (dropped > prevDropped) {
                        diagnostics.inc(
                            DiagnosticsCollector.Names.SEND_DROPPED,
                            dropped - prevDropped,
                        )
                    }
                }
                prevAtMs = nowMs
                prevEncoded = encoded
                prevBytes = bytes
                prevDropped = dropped

                // 若共享者 Wi-Fi 断线重连导致局域网 IP 变化，自动刷新房间内的 sharerAddress，
                // 让观看端与浏览器能无缝切到新地址恢复收流。
                val currentAddr = com.jzh.locoview.core.network.LanAddress.primaryHostAddress().orEmpty()
                val recordedAddr = _room.value?.summary?.sharing?.sharerAddress.orEmpty()
                val info = _shareInfo.value
                if (currentAddr.isNotBlank() && recordedAddr.isNotBlank() &&
                    currentAddr != recordedAddr && info != null && mediaPort > 0
                ) {
                    L.i(TAG, "检测到本机局域网 IP 变更 $recordedAddr → $currentAddr，自动刷新共享地址")
                    notifyShareStarted(info, mediaPort)
                }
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
            it.id to com.jzh.locoview.media.encoder.AdaptiveQuality.Sample(it.framesSent, it.dropped)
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
                _shareInfo.value = updated
                notifyShareStarted(updated, mediaPort)
                L.i(TAG, "动态分辨率 → ${updated.width}x${updated.height}")
            }
        }
    }

    fun stopSharing() {
        ScreenShareService.onStopRequested = null
        qualityJob?.cancel()
        qualityJob = null
        statsJob?.cancel()
        statsJob = null
        adaptive.reset()
        blackScreenJob?.cancel()
        blackScreenJob = null
        _shareWarning.value = null
        mediaPort = 0
        resolutionChangeUnavailable = false
        runCatching { sharePipeline?.stop() }
        sharePipeline = null
        runCatching { mediaHub?.stop() }
        mediaHub = null
        _shareInfo.value = null
        session?.let { s ->
            if (s.isHost) s.server?.hostSelfStopSharing() else s.client?.stopSharing()
        }
        ScreenShareService.stop(container.appContext)
    }

    fun requestKeyFrame() {
        sharePipeline?.requestKeyFrame()
    }

    /**
     * 播放端（或共享者本人）请求切换清晰度：
     * - 若本机就是共享者，直接无缝热重建编码器；
     * - 若本机是观看者，经控制通道把档位发给房主/共享者，免重新授权秒切画质。
     */
    fun requestQuality(quality: com.jzh.locoview.media.encoder.VideoEncoderConfig.Quality) {
        if (sharePipeline != null) {
            applyRequestedQuality(quality.name)
            return
        }
        val s = session ?: return
        if (s.isHost) s.server?.hostRequestQuality(quality.name)
        else s.client?.requestQuality(quality.name)
    }

    private fun applyRequestedQuality(presetName: String) {
        val pipeline = sharePipeline ?: return
        val quality = runCatching {
            com.jzh.locoview.media.encoder.VideoEncoderConfig.Quality.valueOf(presetName.uppercase())
        }.getOrNull() ?: return
        mediaScope.launch {
            L.i(TAG, "收到播放端画质切换请求 → ${quality.label}")
            val updated = runCatching {
                pipeline.changeQuality(
                    width = quality.width,
                    height = quality.height,
                    fps = quality.fps,
                    bitrateBps = quality.bitrate,
                )
            }.getOrNull()
            if (updated != null && sharePipeline === pipeline) {
                initialWidth = updated.width
                initialHeight = updated.height
                initialBitrate = updated.videoBitrateBps
                resolutionChangeUnavailable = false
                adaptive.reset()
                _shareInfo.value = updated
                if (mediaPort > 0) notifyShareStarted(updated, mediaPort)
                L.i(TAG, "画质已切换为 ${updated.width}x${updated.height}@${updated.fps} ${updated.videoBitrateBps / 1000}kbps")
            }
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

    /** 房间内修改同步/稳定性模式：全房广播，确保所有接收端蓄水池水位一致。 */
    fun setSyncMode(mode: String) {
        val s = session ?: return
        if (s.isHost) s.server?.hostSetSyncMode(mode)
        else s.client?.updateSyncMode(mode)
    }

    // ---------------- 管理 ----------------

    fun kick(userId: UserId) {
        val s = session ?: return
        if (s.isHost) s.server?.hostKick(userId) else s.client?.kick(userId)
    }

    fun closeRoom() {
        val s = session
        if (s != null && !s.isHost) {
            leave()
            return
        }
        stopSharing()
        s?.server?.close("房主关闭了房间")
        container.endSession()
        session = null
        _room.value = null
        _chat.value = emptyList()
        _createdRoom.value = null
        scope.cancel()
        mediaScope.cancel()
    }

    fun leave() {
        stopSharing()
        val s = session
        session = null
        runCatching { s?.server?.close("所有人已离开") }
        // container.endSession() 会调用 RoomSession.close()，在独立 IO 协程里安全执行 client.leave() 和 advertiser.stop()。
        container.endSession()
        _room.value = null
        _chat.value = emptyList()
        _createdRoom.value = null
        scope.cancel()
        mediaScope.cancel()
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
        const val STATS_INTERVAL_MS = 1_000L
        const val MIN_BITRATE_BPS = 1_500_000
    }
}
