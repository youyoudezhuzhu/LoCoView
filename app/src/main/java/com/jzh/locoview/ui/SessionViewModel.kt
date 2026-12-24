package com.jzh.locoview.ui

import android.app.Application
import android.os.Build
import android.content.Intent
import android.os.SystemClock
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jzh.locoview.AppContainer
import com.jzh.locoview.BuildConfig
import com.jzh.locoview.LoCoViewApp
import com.jzh.locoview.MediaSession
import com.jzh.locoview.RoomController
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.SourceConfig
import com.jzh.locoview.core.model.SourceInfo
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.core.model.VideoCodecPreference
import com.jzh.locoview.core.network.LanAddress
import com.jzh.locoview.core.storage.UserStore
import com.jzh.locoview.core.update.ApkDownloader
import com.jzh.locoview.core.update.ApkInstaller
import com.jzh.locoview.core.update.UpdateChannel
import com.jzh.locoview.core.update.UpdateCheckResult
import com.jzh.locoview.core.update.UpdateClient
import com.jzh.locoview.core.update.UpdateInfo
import com.jzh.locoview.core.update.UpdateUiState
import com.jzh.locoview.media.encoder.VideoEncoderConfig
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.sync.multidevice.SyncMode
import com.jzh.locoview.sync.multidevice.SyncProfile
import com.jzh.locoview.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AppPreferences(
    val displayMode: MessageDisplayMode = MessageDisplayMode.LIVE,
    val danmaku: DanmakuSettings = DanmakuSettings(),
    val quality: String = VideoEncoderConfig.Quality.UHD.name,
    val syncMode: SyncMode = SyncMode.SYNC,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val captureAudio: Boolean = true,
    val videoCodec: String = "AUTO",
    /** 共享时用悬浮窗显示浏览器端聊天/弹幕。 */
    val chatOverlay: Boolean = false,
) {
    val qualityPreset: VideoEncoderConfig.Quality
        get() = runCatching { VideoEncoderConfig.Quality.valueOf(quality) }
            .getOrDefault(VideoEncoderConfig.Quality.UHD)

    val codecPreference: VideoCodecPreference
        get() = runCatching { VideoCodecPreference.valueOf(videoCodec) }
            .getOrDefault(VideoCodecPreference.AUTO)

    fun toSourceConfig(): SourceConfig {
        val q = qualityPreset
        return SourceConfig(
            targetWidth = q.width,
            targetHeight = q.height,
            targetFps = q.fps,
            videoBitrateBps = q.bitrate,
            codec = codecPreference,
            captureAudio = captureAudio,
            audioSampleRate = 48_000,
            audioChannels = 2,
        )
    }
}

data class RoomUiState(
    val room: RoomState? = null,
    val chat: List<ChatMessage> = emptyList(),
    val reconnecting: Boolean = false,
    val createdRoom: RoomSummary? = null,
    val shareInfo: SourceInfo? = null,
    /** 共享画面非致命提示（DRM 黑屏检测）。 */
    val shareWarning: String? = null,
    val watching: Boolean = false,
    val shareStartedAtMs: Long = 0L,
    val busy: Boolean = false,
)

data class PendingJoin(
    val host: String,
    val port: Int,
    val name: String = "",
    val hasPassword: Boolean = false,
    val error: String? = null,
)

sealed interface UiEvent {
    data class Message(val text: String) : UiEvent
    data object EnteredRoom : UiEvent
    data object LeftRoom : UiEvent
    data object RoomClosed : UiEvent
    data class NeedsPassword(val pending: PendingJoin) : UiEvent
}

/**
 * 应用级会话状态机。
 *
 * 负责：本地身份/偏好、局域网发现、房间会话、共享、观看、导航事件。
 * UI 只订阅 StateFlow，不直接碰 RoomServer / RoomClient / MediaCodec。
 */
class SessionViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as LoCoViewApp
    private val container: AppContainer = app.container
    private val userStore: UserStore = app.userStore

    private val mediaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var controller: RoomController? = null
    private var mediaSession: MediaSession? = null
    /** 串行化观看会话的启动/停止：旧订阅必须先发完 UNSUBSCRIBE，新会话再 SUBSCRIBE。 */
    private var sessionLifecycleJob: Job? = null
    private var observerJobs: List<Job> = emptyList()
    private var leaving = false

    private val _profile = MutableStateFlow<UserProfile?>(null)
    val profile: StateFlow<UserProfile?> = _profile.asStateFlow()

    private val _prefs = MutableStateFlow(AppPreferences())
    val prefs: StateFlow<AppPreferences> = _prefs.asStateFlow()

    private val _room = MutableStateFlow(RoomUiState())
    val room: StateFlow<RoomUiState> = _room.asStateFlow()

    private val _pendingJoin = MutableStateFlow<PendingJoin?>(null)
    val pendingJoin: StateFlow<PendingJoin?> = _pendingJoin.asStateFlow()

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    val nearbyRooms = container.scanner.rooms
    val scanStatus = container.scanner.status

    /** 应用级浏览器门户状态（设置页开关与地址）。 */
    val webPortal: StateFlow<com.jzh.locoview.web.WebPortalServer.State> = container.webPortal.state

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()
    private var launchUpdateChecked = false
    private var updateDownloadJob: Job? = null
    private var pendingUpdate: UpdateInfo? = null

    /** 下载进度来自 IO 线程；用锁 + 代数保证取消后不会再写回 Downloading。 */
    private val updateLock = Any()
    private var updateGeneration = 0

    val selfId: String? get() = _profile.value?.id?.value

    init {
        viewModelScope.launch {
            val p = userStore.ensureProfile()
            _profile.value = p
            userStore.webPortalEnabled.collect { enabled ->
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    if (enabled) {
                        container.webPortal.start(p.id.value)
                        container.scanner.start()
                    } else {
                        container.webPortal.stop()
                    }
                }
            }
        }
        viewModelScope.launch {
            userStore.displayMode.collect { _prefs.value = _prefs.value.copy(displayMode = it) }
        }
        viewModelScope.launch {
            userStore.danmaku.collect { _prefs.value = _prefs.value.copy(danmaku = it) }
        }
        viewModelScope.launch {
            userStore.defaultQuality.collect { _prefs.value = _prefs.value.copy(quality = it) }
        }
        viewModelScope.launch {
            userStore.syncMode.collect { _prefs.value = _prefs.value.copy(syncMode = SyncMode.fromName(it)) }
        }
        viewModelScope.launch {
            userStore.themeMode.collect {
                _prefs.value = _prefs.value.copy(
                    themeMode = runCatching { ThemeMode.valueOf(it) }.getOrDefault(ThemeMode.SYSTEM),
                )
            }
        }
        viewModelScope.launch {
            userStore.captureAudio.collect { _prefs.value = _prefs.value.copy(captureAudio = it) }
        }
        viewModelScope.launch {
            userStore.chatOverlay.collect { _prefs.value = _prefs.value.copy(chatOverlay = it) }
        }
        viewModelScope.launch {
            userStore.videoCodec.collect { _prefs.value = _prefs.value.copy(videoCodec = it) }
        }
        container.scanner.start()
    }

    // ---------------- 房间生命周期 ----------------

    fun createRoom(name: String, password: String?, maxMembers: Int) {
        val p = _profile.value ?: return
        if (_room.value.busy) return
        viewModelScope.launch {
            _room.value = _room.value.copy(busy = true)
            val c = RoomController(container, p).also { controller = it }
            bind(c)
            val result = c.createRoom(name, password, maxMembers)
            _room.value = _room.value.copy(busy = false)
            if (result.isSuccess) {
                leaving = false
                // 门户开启时继续扫描，浏览器才能看到附近其它房间。
                if (!container.webPortal.state.value.enabled) container.scanner.stop()
                _room.value = _room.value.copy(
                    room = c.room.value,
                    createdRoom = c.createdRoom.value,
                )
                _events.tryEmit(UiEvent.EnteredRoom)
            } else {
                runCatching { c.leave() }
                detach()
                _events.tryEmit(UiEvent.Message(result.exceptionOrNull()?.message ?: "创建失败"))
            }
        }
    }

    fun join(summary: RoomSummary, password: String? = null) {
        join(summary.hostAddress, summary.controlPort, password, summary.name, summary.hasPassword)
    }

    fun join(host: String, port: Int, password: String? = null, name: String = "", hasPassword: Boolean = false) {
        val p = _profile.value ?: return
        if (_room.value.busy) return
        val cleanHost = host.trim().removePrefix("[").removeSuffix("]")
        if (cleanHost.isBlank() || port !in 1..65535) {
            _events.tryEmit(UiEvent.Message("地址格式不正确"))
            return
        }
        viewModelScope.launch {
            _room.value = _room.value.copy(busy = true)
            val c = RoomController(container, p).also { controller = it }
            val outcome = c.joinRoom(cleanHost, port, password)
            _room.value = _room.value.copy(busy = false)
            when (outcome) {
                is JoinOutcome.Success -> {
                    bind(c)
                    leaving = false
                    if (!container.webPortal.state.value.enabled) container.scanner.stop()
                    _room.value = _room.value.copy(room = outcome.room, chat = c.chat.value)
                    _pendingJoin.value = null
                    _events.tryEmit(UiEvent.EnteredRoom)
                }
                JoinOutcome.WrongPassword -> {
                    runCatching { c.leave() }
                    detach()
                    val pending = PendingJoin(cleanHost, port, name, true, "密码错误，请重试")
                    _pendingJoin.value = pending
                    _events.tryEmit(UiEvent.NeedsPassword(pending))
                }
                JoinOutcome.RoomFull -> failJoin("房间人数已满")
                JoinOutcome.RoomClosed -> failJoin("房间已关闭")
                JoinOutcome.Rejected -> failJoin("房主拒绝了你的加入")
                is JoinOutcome.Failed -> failJoin(outcome.reason.ifBlank { "连接失败" })
            }
        }
    }

    fun submitJoinPassword(password: String) {
        val pending = _pendingJoin.value ?: return
        join(pending.host, pending.port, password, pending.name, pending.hasPassword)
    }

    fun dismissJoinPassword() {
        _pendingJoin.value = null
    }

    fun joinFromQr(raw: String) {
        val info = QrPayload.decode(raw)
        if (info == null) {
            _events.tryEmit(UiEvent.Message("这不是 LoCoView 的邀请二维码"))
            return
        }
        join(info.host, info.port, null, info.name, info.hasPassword)
    }

    private fun failJoin(message: String) {
        controller?.let { runCatching { it.leave() } }
        detach()
        _room.value = _room.value.copy(busy = false)
        _events.tryEmit(UiEvent.Message(message))
    }

    fun closeRoom() {
        leaving = true
        stopWatching()
        controller?.let { c ->
            runCatching { c.closeRoom() }
        }
        detach()
        _room.value = RoomUiState()
        _pendingJoin.value = null
        container.scanner.start()
        _events.tryEmit(UiEvent.LeftRoom)
    }

    /** 播放端主动切换清晰度（通过控制通道通知共享端无缝重配编码器）。 */
    fun requestQuality(quality: VideoEncoderConfig.Quality) {
        controller?.requestQuality(quality)
    }

    fun leaveRoom() {
        leaving = true
        stopWatching()
        controller?.let { c ->
            runCatching { c.leave() }
        }
        detach()
        _room.value = RoomUiState()
        _pendingJoin.value = null
        container.scanner.start()
        _events.tryEmit(UiEvent.LeftRoom)
    }

    private fun detach() {
        observerJobs.forEach { it.cancel() }
        observerJobs = emptyList()
        controller = null
    }

    private fun bind(c: RoomController) {
        observerJobs.forEach { it.cancel() }
        controller = c
        var lastSharingFingerprint: String? = null
        var wasReconnecting = false
        observerJobs = listOf(
            viewModelScope.launch {
                c.room.collect { st ->
                    val hadRoom = _room.value.room != null
                    _room.value = _room.value.copy(room = st)
                    if (st == null && hadRoom && !leaving) {
                        stopWatching()
                        runCatching { c.stopSharing() }
                        runCatching { c.leave() }
                        detach()
                        _room.value = RoomUiState()
                        container.scanner.start()
                        _events.tryEmit(UiEvent.RoomClosed)
                        return@collect
                    }
                    if (st != null) {
                        val roomSyncMode = SyncMode.fromName(st.syncMode)
                        if (_prefs.value.syncMode != roomSyncMode) {
                            _prefs.value = _prefs.value.copy(syncMode = roomSyncMode)
                        }
                        mediaSession?.updateSyncProfile(SyncProfile.of(roomSyncMode))
                        val sh = st.summary.sharing
                        val fp = if (sh.active && st.sharerId?.value != selfId) {
                            // 只包含「必须重建会话」的参数：共享者、地址、端口、编码格式、音频参数。
                            // 分辨率/帧率不进指纹——旋转或切画质时由配置帧驱动解码器原地重建，不再重启整个会话。
                            "${st.sharerId?.value}|${sh.sharerAddress}|${sh.mediaPort}|${sh.codecMime}|${sh.audioSampleRate}x${sh.audioChannels}"
                        } else null
                        if (mediaSession != null) {
                            if (fp == null) {
                                stopWatching()
                            } else if (lastSharingFingerprint != null && fp != lastSharingFingerprint) {
                                // 共享者断联恢复/换网改 IP/切编码格式：重启接收端。
                                stopWatching()
                                startWatching()
                            } else if (sh.captureWidth > 0 && sh.captureHeight > 0) {
                                // 旋转/切画质：只更新期望尺寸，解码器等下一条 SPS 到达后再重建。
                                mediaSession?.updateVideoSize(sh.captureWidth, sh.captureHeight, sh.captureFps)
                            }
                        }
                        lastSharingFingerprint = fp
                    }
                }
            },
            viewModelScope.launch {
                c.chat.collect { _room.value = _room.value.copy(chat = it) }
            },
            viewModelScope.launch {
                c.reconnecting.collect { reconnectingNow ->
                    _room.value = _room.value.copy(reconnecting = reconnectingNow)
                    if (wasReconnecting && !reconnectingNow && mediaSession != null) {
                        // 控制通道刚从断联恢复：立刻触发 UDP 媒体重订阅与关键帧请求。
                        mediaSession?.resubscribe()
                    }
                    wasReconnecting = reconnectingNow
                }
            },
            viewModelScope.launch {
                c.createdRoom.collect { _room.value = _room.value.copy(createdRoom = it) }
            },
            viewModelScope.launch {
                c.shareInfo.collect { info ->
                    if (info != null) {
                        val existingStart = _room.value.shareStartedAtMs
                        _room.value = _room.value.copy(
                            shareInfo = info,
                            // 动态调码率/降分辨率会更新 shareInfo，保留首次开始时间。
                            shareStartedAtMs = if (existingStart > 0L) existingStart else SystemClock.elapsedRealtime(),
                        )
                    } else {
                        _room.value = _room.value.copy(shareInfo = null, shareStartedAtMs = 0L)
                    }
                }
            },
            viewModelScope.launch {
                c.shareWarning.collect { warning ->
                    _room.value = _room.value.copy(shareWarning = warning)
                }
            },
            viewModelScope.launch {
                c.error.collect { err ->
                    if (!err.isNullOrBlank()) {
                        _events.tryEmit(UiEvent.Message(err))
                        c.clearError()
                    }
                }
            },
            viewModelScope.launch {
                c.shareError.collect { err ->
                    if (!err.isNullOrBlank()) {
                        _events.tryEmit(UiEvent.Message(err))
                        c.clearError()
                    }
                }
            },
        )
    }

    // ---------------- 聊天 / 共享申请 ----------------

    fun sendChat(text: String) {
        val clean = ChatMessage.sanitizeText(text) ?: return
        controller?.sendChat(clean)
    }

    fun requestShare() = controller?.requestShare()

    fun respondShare(applicantId: String, accept: Boolean) {
        controller?.respondShare(com.jzh.locoview.core.model.UserId(applicantId), accept)
    }

    fun kick(userId: String) {
        controller?.kick(com.jzh.locoview.core.model.UserId(userId))
    }

    // ---------------- 屏幕共享 ----------------

    fun startSharing(resultCode: Int, data: Intent) {
        val c = controller ?: return
        runCatching {
            c.startSharing(resultCode, data, _prefs.value.toSourceConfig())
        }.onFailure {
            _events.tryEmit(UiEvent.Message(it.message ?: "无法开始共享"))
        }
    }

    /** 开关去中心化浏览器门户（持久化偏好，并在 IO 线程启停服务）。 */
    fun setWebPortalEnabled(enabled: Boolean) {
        val id = selfId.orEmpty()
        viewModelScope.launch(Dispatchers.IO) {
            userStore.setWebPortalEnabled(enabled)
            if (enabled) {
                container.webPortal.start(id)
                container.scanner.start()
            } else {
                container.webPortal.stop()
            }
        }
    }

    fun stopSharing() {
        controller?.stopSharing()
        _room.value = _room.value.copy(shareInfo = null)
    }

    fun requestKeyFrame() = controller?.requestKeyFrame()

    // ---------------- 观看 ----------------

    fun startWatching() {
        val c = controller ?: return
        val room = _room.value.room ?: return
        val sharing = room.summary.sharing
        if (!sharing.active || mediaSession != null) return
        if (room.sharerId?.value == selfId) return
        val session = MediaSession(
            scope = mediaScope,
            clock = container.clock,
            diagnostics = container.diagnostics,
            profile = SyncProfile.of(_prefs.value.syncMode),
            // MediaSession 内部已通过 subscriber（UDP 直达共享者）在 IO 线程请求关键帧；
            // 这里仅保留房主本地共享回退，避免空调用。
            onNeedKeyFrame = { c.requestKeyFrame() },
            context = getApplication(),
        )
        session.onError = { msg -> _events.tryEmit(UiEvent.Message(msg)) }
        mediaSession = session
        _room.value = _room.value.copy(watching = true, shareInfo = null)
        val prevJob = sessionLifecycleJob
        // 订阅媒体流要发 UDP：在 Android 上不能在主线程做网络 IO
        // （否则 NetworkOnMainThreadException，观看必然失败）。
        sessionLifecycleJob = mediaScope.launch(Dispatchers.IO) {
            // 关键：必须等旧会话完全释放（发完 UNSUBSCRIBE、关掉解码器）再订阅。
            // 否则旧会话迟到的 UNSUBSCRIBE 会把新订阅从共享端移除，表现为换分辨率后画面永久卡住。
            runCatching { prevJob?.join() }
            if (mediaSession !== session) return@launch
            session.start(
                port = sharing.mediaPort,
                sharing = sharing,
                clockSync = c.clockSyncForViewer(),
                host = sharing.sharerAddress.ifBlank { room.summary.hostAddress },
                ticket = c.currentTicket(),
                userId = selfId,
            )
            activeSurface?.takeIf { it.isValid }?.let { session.attachSurface(it) }
        }
    }

    fun stopWatching() {
        val session = mediaSession
        mediaSession = null
        if (_room.value.watching) _room.value = _room.value.copy(watching = false)
        if (session != null) {
            session.markStopping()
            // MediaSubscriber.close() 会发 UDP UNSUBSCRIBE，AudioPlayer.release() 会 join 写线程，
            // 放到 IO 线程避免主线程 NetworkOnMainThreadException 与卡顿。
            val prevJob = sessionLifecycleJob
            sessionLifecycleJob = mediaScope.launch(Dispatchers.IO) {
                runCatching { prevJob?.join() }
                runCatching { session.stop() }
            }
        }
    }

    @Volatile private var activeSurface: Surface? = null

    fun attachSurface(surface: Surface?) {
        if (surface != null) {
            activeSurface = surface
            mediaSession?.attachSurface(surface)
        } else {
            activeSurface = null
            mediaSession?.detachSurface()
        }
    }

    /** 仅当销毁的 Surface 仍是当前活跃 Surface 时才解绑，防止半屏/全屏/PiP 切换时旧页面踩死新 Surface。 */
    fun detachSurfaceIfSame(surface: Surface) {
        if (activeSurface === surface) {
            activeSurface = null
            mediaSession?.detachSurface()
        }
    }

    fun setVolume(value: Float) = mediaSession?.setVolume(value)

    fun setMuted(muted: Boolean) = mediaSession?.setMuted(muted)

    fun mediaMetrics(): SyncMetrics? = mediaSession?.selfMetrics

    // ---------------- 个人资料 / 偏好 ----------------

    fun updateProfile(nickname: String, avatar: String) {
        val current = _profile.value ?: return
        val clean = UserProfile.sanitizeNickname(nickname) ?: run {
            _events.tryEmit(UiEvent.Message("昵称需为 1–16 个字符"))
            return
        }
        val safeAvatar = avatar.trim().takeIf { it.isNotEmpty() } ?: current.avatar
        val updated = current.copy(nickname = clean, avatar = safeAvatar)
        _profile.value = updated
        controller?.updateProfile(clean, safeAvatar)
        viewModelScope.launch { userStore.saveProfile(updated) }
    }

    fun setDisplayMode(mode: MessageDisplayMode) {
        viewModelScope.launch { userStore.setDisplayMode(mode) }
    }

    fun setDanmaku(settings: DanmakuSettings) {
        viewModelScope.launch { userStore.setDanmaku(settings) }
    }

    fun setQuality(quality: VideoEncoderConfig.Quality) {
        viewModelScope.launch {
            userStore.setDefaultQuality(quality.name)
            if (controller?.sharingState()?.active == true) {
                _events.tryEmit(UiEvent.Message("画质将在下次开始共享时生效"))
            }
        }
    }

    fun setSyncMode(mode: SyncMode) {
        _prefs.value = _prefs.value.copy(syncMode = mode)
        mediaSession?.updateSyncProfile(SyncProfile.of(mode))
        controller?.setSyncMode(mode.name)
        viewModelScope.launch { userStore.setSyncMode(mode.name) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { userStore.setThemeMode(mode.name) }
    }

    fun setCaptureAudio(enabled: Boolean) {
        viewModelScope.launch { userStore.setCaptureAudio(enabled) }
    }

    fun setChatOverlay(enabled: Boolean) {
        viewModelScope.launch { userStore.setChatOverlay(enabled) }
    }

    fun setVideoCodec(codec: VideoCodecPreference) {
        viewModelScope.launch { userStore.setVideoCodec(codec.name) }
    }

    fun localAddressLabel(): String =
        LanAddress.primaryHostAddress() ?: "未连接局域网"

    /** 手动刷新附近房间（停掉再重开发现，不改变已加入的房间）。 */
    fun rescan() {
        if (_room.value.room != null) return
        container.scanner.stop()
        container.scanner.start()
    }

    fun appVersion(): String = BuildConfig.VERSION_NAME

    // ---------------- 在线更新 ----------------

    /** 每次进程启动只自动检查一次；手动检查不受限制。 */
    fun checkForUpdatesOnLaunch() {
        if (launchUpdateChecked) return
        launchUpdateChecked = true
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean) {
        val state = _updateState.value
        if (state is UpdateUiState.Checking || state is UpdateUiState.Downloading) return
        _updateState.value = UpdateUiState.Checking
        viewModelScope.launch {
            when (val result = UpdateClient.checkForUpdate(BuildConfig.VERSION_NAME, UpdateChannel.APP)) {
                is UpdateCheckResult.Available -> {
                    pendingUpdate = result.info
                    _updateState.value = UpdateUiState.Available(result.info)
                }
                UpdateCheckResult.UpToDate -> {
                    pendingUpdate = null
                    _updateState.value = UpdateUiState.Idle
                    if (manual) _events.tryEmit(UiEvent.Message("已是最新版本 v${BuildConfig.VERSION_NAME}"))
                }
                is UpdateCheckResult.Failed -> {
                    _updateState.value = UpdateUiState.Idle
                    if (manual) _events.tryEmit(UiEvent.Message("检查更新失败：${result.message}"))
                }
            }
        }
    }

    fun downloadUpdate() {
        val info = pendingUpdate ?: (_updateState.value as? UpdateUiState.Available)?.info ?: return
        pendingUpdate = info
        val generation = synchronized(updateLock) {
            updateDownloadJob?.cancel()
            val current = ++updateGeneration
            _updateState.value = UpdateUiState.Downloading(info, 0)
            current
        }
        updateDownloadJob = viewModelScope.launch {
            try {
                val file = ApkDownloader.download(getApplication(), info) { progress ->
                    synchronized(updateLock) {
                        if (generation == updateGeneration) {
                            _updateState.value = UpdateUiState.Downloading(info, progress)
                        }
                    }
                }
                synchronized(updateLock) {
                    if (generation != updateGeneration) return@launch
                    _updateState.value = UpdateUiState.Idle
                }
                ApkInstaller.install(getApplication(), file).onFailure {
                    _events.tryEmit(UiEvent.Message("无法启动安装：${it.message ?: "未知错误"}"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                synchronized(updateLock) {
                    if (generation == updateGeneration) {
                        _updateState.value = UpdateUiState.Failed(e.message ?: "下载失败", info)
                    }
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        synchronized(updateLock) {
            updateGeneration++
            updateDownloadJob?.cancel()
            updateDownloadJob = null
            _updateState.value = pendingUpdate
                ?.let { UpdateUiState.Available(it) }
                ?: UpdateUiState.Idle
        }
    }

    fun dismissUpdate() {
        synchronized(updateLock) {
            updateGeneration++
            updateDownloadJob?.cancel()
            updateDownloadJob = null
            _updateState.value = UpdateUiState.Idle
        }
    }

    /** 诊断报告：只包含设备/房间元信息与指标，不含聊天内容或密码。 */
    fun diagnosticsReport(): String {
        val st = _room.value
        val room = st.room
        val role = room?.members?.firstOrNull { it.userId.value == selfId }?.role
        val header = linkedMapOf(
            "应用版本" to BuildConfig.VERSION_NAME,
            "设备" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "Android" to "API ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})",
            "本机地址" to localAddressLabel(),
            "房间" to (room?.summary?.name ?: "未加入房间"),
            "角色" to when (role) {
                com.jzh.locoview.core.model.RoomRole.HOST -> "房主"
                com.jzh.locoview.core.model.RoomRole.SHARER -> "共享者"
                com.jzh.locoview.core.model.RoomRole.MEMBER -> "观众"
                null -> "无"
            },
            "共享状态" to (room?.summary?.sharing?.qualityLabel ?: "未共享"),
            "观看会话" to if (st.watching) "是" else "否",
            "同步模式" to _prefs.value.syncMode.labelZh,
        )
        return container.diagnostics.exportReport(header)
    }

    // ---------------- 导航辅助 ----------------

    fun roomController(): RoomController? = controller

    override fun onCleared() {
        val activeSession = mediaSession
        mediaSession = null
        activeSession?.markStopping()
        val activeController = controller
        detach()
        // 不关闭应用级单例 container（保留 WebPortal 与应用级扫描器），仅清理本次 Activity 会话资源。
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            runCatching { activeSession?.stop() }
            runCatching { activeController?.leave() }
            mediaScope.cancel()
        }
        super.onCleared()
    }
}
