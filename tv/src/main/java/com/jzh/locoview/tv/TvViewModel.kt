package com.jzh.locoview.tv

import android.app.Application
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jzh.locoview.core.common.AndroidMonotonicClock
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.core.network.LanAddress
import com.jzh.locoview.core.storage.UserStore
import com.jzh.locoview.core.update.ApkDownloader
import com.jzh.locoview.core.update.ApkInstaller
import com.jzh.locoview.core.update.UpdateChannel
import com.jzh.locoview.core.update.UpdateCheckResult
import com.jzh.locoview.core.update.UpdateClient
import com.jzh.locoview.core.update.UpdateInfo
import com.jzh.locoview.core.update.UpdateUiState
import com.jzh.locoview.media.decoder.VideoDecoder
import com.jzh.locoview.room.client.RoomClient
import com.jzh.locoview.room.discovery.RoomScanner
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.sync.multidevice.SyncMode
import com.jzh.locoview.sync.multidevice.SyncProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** TV 端精简画质档位（点击后通知共享端无缝热切）。 */
enum class TvQualityPreset(val label: String, val wirePreset: String) {
    SMOOTH("流畅 720P30", "SMOOTH"),
    HD("高清 1080P30", "HD"),
    UHD("超清 1080P60", "UHD"),
    EXTREME("极清 1440P60", "EXTREME"),
    ORIGINAL("原画", "ORIGINAL"),
}

/** TV 端渲染步调模式：默认 VSync 相位吸附，即时直出用于兼容/排查老电视补帧冲突。 */
enum class TvRenderMode(val label: String) {
    VSYNC("VSync 对齐"),
    IMMEDIATE("即时直出");

    companion object {
        fun fromName(raw: String?): TvRenderMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: VSYNC
    }
}

data class TvPrefs(
    val displayMode: MessageDisplayMode = MessageDisplayMode.LIVE,
    val danmaku: DanmakuSettings = DanmakuSettings(fontSizeSp = 18, showNickname = true),
    val syncMode: SyncMode = SyncMode.SYNC,
    val renderMode: TvRenderMode = TvRenderMode.VSYNC,
    val scaleModeName: String = "AUTO_CROP",
)

data class TvRoomUiState(
    val room: RoomState? = null,
    val chat: List<ChatMessage> = emptyList(),
    val reconnecting: Boolean = false,
    val watching: Boolean = false,
    val busy: Boolean = false,
)

data class TvPendingJoin(
    val host: String,
    val port: Int,
    val name: String,
    val hasPassword: Boolean,
    val error: String? = null,
)

sealed interface TvUiEvent {
    data class Message(val text: String) : TvUiEvent
    data object EnteredRoom : TvUiEvent
    data object LeftRoom : TvUiEvent
    data object RoomClosed : TvUiEvent
    data class NeedsPassword(val pending: TvPendingJoin) : TvUiEvent
}

/**
 * TV 端精简 ViewModel：只保留「局域网发现 + 加入房间 + 硬件解码观看 + 快捷聊天 + 精简设置」，
 * 不包含房间服务端、屏幕采集、编码器或浏览器门户，降低 TV 内存与后台线程占用。
 */
class TvViewModel(application: Application) : AndroidViewModel(application) {
    private val clock = AndroidMonotonicClock
    private val userStore = UserStore(application)
    private val discoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mediaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanner = RoomScanner(discoveryScope, application.applicationContext)

    private var client: RoomClient? = null
    private var mediaSession: TvMediaSession? = null
    private var sessionLifecycleJob: Job? = null
    private var observerJobs: List<Job> = emptyList()
    private var leaving = false
    @Volatile private var activeSurface: Surface? = null

    private val _profile = MutableStateFlow<UserProfile?>(null)
    val profile: StateFlow<UserProfile?> = _profile.asStateFlow()

    private val _prefs = MutableStateFlow(TvPrefs())
    val prefs: StateFlow<TvPrefs> = _prefs.asStateFlow()

    private val _room = MutableStateFlow(TvRoomUiState())
    val room: StateFlow<TvRoomUiState> = _room.asStateFlow()

    private val _pendingJoin = MutableStateFlow<TvPendingJoin?>(null)
    val pendingJoin: StateFlow<TvPendingJoin?> = _pendingJoin.asStateFlow()

    private val _events = MutableSharedFlow<TvUiEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<TvUiEvent> = _events.asSharedFlow()

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()
    private var launchUpdateChecked = false
    private var updateDownloadJob: Job? = null
    private var pendingUpdate: UpdateInfo? = null

    /** 下载进度来自 IO 线程；用锁 + 代数保证取消后不会再写回 Downloading。 */
    private val updateLock = Any()
    private var updateGeneration = 0

    val nearbyRooms: StateFlow<List<RoomSummary>> = scanner.rooms
    val selfId: String? get() = _profile.value?.id?.value

    init {
        viewModelScope.launch {
            _profile.value = userStore.ensureProfile()
        }
        viewModelScope.launch {
            userStore.displayMode.collect { _prefs.value = _prefs.value.copy(displayMode = it) }
        }
        viewModelScope.launch {
            userStore.danmaku.collect { _prefs.value = _prefs.value.copy(danmaku = it) }
        }
        viewModelScope.launch {
            userStore.syncMode.collect { raw ->
                _prefs.value = _prefs.value.copy(syncMode = SyncMode.fromName(raw))
            }
        }
        viewModelScope.launch {
            userStore.tvRenderMode.collect { raw ->
                val mode = TvRenderMode.fromName(raw)
                _prefs.value = _prefs.value.copy(renderMode = mode)
                mediaSession?.setImmediateRender(mode == TvRenderMode.IMMEDIATE)
            }
        }
        viewModelScope.launch {
            userStore.tvScaleMode.collect { raw ->
                _prefs.value = _prefs.value.copy(scaleModeName = raw)
            }
        }
        scanner.start()
    }

    fun startDiscovery() = scanner.start()
    fun stopDiscovery() = scanner.stop()
    fun refreshDiscovery() = scanner.requestRefresh()

    fun join(host: String, port: Int, password: String? = null, name: String = "", hasPassword: Boolean = false) {
        if (_room.value.busy) return
        val cleanHost = host.trim().removePrefix("[").removeSuffix("]")
        if (cleanHost.isEmpty() || port !in 1..65535) {
            _events.tryEmit(TvUiEvent.Message("请输入正确的地址和端口"))
            return
        }
        val p = _profile.value ?: return
        viewModelScope.launch {
            _room.value = _room.value.copy(busy = true)
            leaving = false
            val rc = RoomClient(clock, p, socketFactory = { createLanSocket() })
            val outcome = withContext(Dispatchers.IO) { rc.join(cleanHost, port, password) }
            when (outcome) {
                is JoinOutcome.Success -> {
                    _pendingJoin.value = null
                    scanner.stop()
                    bindClient(rc, outcome.room)
                    _room.value = TvRoomUiState(room = outcome.room, busy = false)
                    _events.tryEmit(TvUiEvent.EnteredRoom)
                }
                JoinOutcome.WrongPassword -> {
                    runCatching { rc.leave() }
                    val pending = TvPendingJoin(
                        host = cleanHost,
                        port = port,
                        name = name,
                        hasPassword = true,
                        error = if (password != null) "密码错误，请重试" else null,
                    )
                    _pendingJoin.value = pending
                    _room.value = _room.value.copy(busy = false)
                    _events.tryEmit(TvUiEvent.NeedsPassword(pending))
                }
                JoinOutcome.RoomFull -> failJoin(rc, "房间人数已满")
                JoinOutcome.RoomClosed -> failJoin(rc, "房间已关闭")
                JoinOutcome.Rejected -> failJoin(rc, "房主拒绝了你的加入")
                is JoinOutcome.Failed -> failJoin(rc, outcome.reason.ifBlank { "连接失败" })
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

    private fun failJoin(rc: RoomClient, message: String) {
        viewModelScope.launch(Dispatchers.IO) { runCatching { rc.leave() } }
        _room.value = _room.value.copy(busy = false)
        _events.tryEmit(TvUiEvent.Message(message))
    }

    fun leaveRoom() {
        leaving = true
        stopWatching()
        val rc = client
        detachClient()
        if (rc != null) {
            viewModelScope.launch(Dispatchers.IO) { runCatching { rc.leave() } }
        }
        _room.value = TvRoomUiState()
        _pendingJoin.value = null
        scanner.start()
        _events.tryEmit(TvUiEvent.LeftRoom)
    }

    private fun detachClient() {
        observerJobs.forEach { it.cancel() }
        observerJobs = emptyList()
        client = null
    }

    private fun bindClient(rc: RoomClient, initial: RoomState) {
        observerJobs.forEach { it.cancel() }
        client = rc
        var lastFp: String? = sharingFingerprint(initial)
        var wasReconnecting = false
        observerJobs = listOf(
            viewModelScope.launch {
                rc.room.collect { st ->
                    val had = _room.value.room != null
                    _room.value = _room.value.copy(room = st)
                    if (st == null && had && !leaving) {
                        stopWatching()
                        detachClient()
                        _room.value = TvRoomUiState()
                        scanner.start()
                        _events.tryEmit(TvUiEvent.RoomClosed)
                        return@collect
                    }
                    if (st != null) {
                        val roomSyncMode = SyncMode.fromName(st.syncMode)
                        if (_prefs.value.syncMode != roomSyncMode) {
                            _prefs.value = _prefs.value.copy(syncMode = roomSyncMode)
                        }
                        mediaSession?.updateSyncProfile(SyncProfile.of(roomSyncMode))
                        val fp = sharingFingerprint(st)
                        if (mediaSession != null) {
                            if (fp == null) {
                                stopWatching()
                            } else if (lastFp != null && fp != lastFp) {
                                stopWatching()
                                startWatching()
                            } else {
                                val sh = st.summary.sharing
                                // 旋转/切画质只更新期望尺寸：配置帧里的新 SPS 到达后再原地重建解码器，
                                // 不再为分辨率变化重启整个会话（重启会黑屏数秒）。
                                if (sh.captureWidth > 0 && sh.captureHeight > 0) {
                                    mediaSession?.updateVideoSize(sh.captureWidth, sh.captureHeight, sh.captureFps)
                                }
                            }
                        }
                        lastFp = fp
                    }
                }
            },
            viewModelScope.launch {
                rc.chat.collect { _room.value = _room.value.copy(chat = it) }
            },
            viewModelScope.launch {
                rc.connection.collect { conn ->
                    val reconnectingNow = conn == RoomClient.ConnectionState.RECONNECTING
                    _room.value = _room.value.copy(reconnecting = reconnectingNow)
                    if (wasReconnecting && conn == RoomClient.ConnectionState.JOINED) {
                        mediaSession?.resubscribe()
                    }
                    wasReconnecting = reconnectingNow
                    if (conn == RoomClient.ConnectionState.CLOSED && !leaving) {
                        stopWatching()
                        detachClient()
                        _room.value = TvRoomUiState()
                        scanner.start()
                        _events.tryEmit(TvUiEvent.RoomClosed)
                    }
                }
            },
        )
    }

    private fun sharingFingerprint(st: RoomState): String? {
        val sh = st.summary.sharing
        if (!sh.active) return null
        // 分辨率/帧率不进指纹：旋转或切画质时由配置帧驱动解码器原地重建，不重启会话。
        return "${st.sharerId?.value}|${sh.sharerAddress}|${sh.mediaPort}|${sh.codecMime}|${sh.audioSampleRate}x${sh.audioChannels}"
    }

    fun startWatching() {
        val rc = client ?: return
        val room = _room.value.room ?: return
        val sharing = room.summary.sharing
        if (!sharing.active || mediaSession != null) return
        val session = TvMediaSession(
            scope = mediaScope,
            clock = clock,
            profile = SyncProfile.of(_prefs.value.syncMode),
            context = getApplication(),
            immediateRender = _prefs.value.renderMode == TvRenderMode.IMMEDIATE,
        )
        session.onError = { msg -> _events.tryEmit(TvUiEvent.Message(msg)) }
        mediaSession = session
        _room.value = _room.value.copy(watching = true)
        val prevJob = sessionLifecycleJob
        sessionLifecycleJob = viewModelScope.launch(Dispatchers.IO) {
            // 关键：切画质/重启会话时必须等旧 TvMediaSession 完全释放解码器与 Surface，
            // 否则新旧 OMX 解码器并发抢占同一个 Surface 会抛 IllegalArgumentException 导致黑屏。
            runCatching { prevJob?.join() }
            if (mediaSession !== session) return@launch
            val ticket = rc.currentTicket() ?: room.mediaToken.takeIf { it.isNotBlank() }
            activeSurface?.takeIf { it.isValid }?.let { VideoDecoder.SurfaceProvider.set(it) }
            session.start(
                port = sharing.mediaPort,
                sharing = sharing,
                clockSync = rc.clockSync,
                host = sharing.sharerAddress.ifBlank { room.summary.hostAddress },
                ticket = ticket,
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
            val prevJob = sessionLifecycleJob
            sessionLifecycleJob = mediaScope.launch(Dispatchers.IO) {
                runCatching { prevJob?.join() }
                runCatching { session.stop() }
            }
        }
    }

    fun attachSurface(surface: Surface?) {
        if (surface != null) {
            activeSurface = surface
            mediaSession?.attachSurface(surface)
        } else {
            activeSurface = null
            mediaSession?.detachSurface()
        }
    }

    fun detachSurfaceIfSame(surface: Surface) {
        if (activeSurface === surface) {
            activeSurface = null
            mediaSession?.detachSurface()
        }
    }

    fun setMuted(muted: Boolean) = mediaSession?.setMuted(muted)

    fun sendChat(text: String) {
        val clean = ChatMessage.sanitizeText(text) ?: return
        client?.sendChat(clean)
    }

    fun requestQuality(preset: TvQualityPreset) {
        client?.requestQuality(preset.wirePreset)
        _events.tryEmit(TvUiEvent.Message("已请求切换清晰度：${preset.label}"))
    }

    fun setDisplayMode(mode: MessageDisplayMode) {
        viewModelScope.launch { userStore.setDisplayMode(mode) }
    }

    fun setSyncMode(mode: SyncMode) {
        _prefs.value = _prefs.value.copy(syncMode = mode)
        mediaSession?.updateSyncProfile(SyncProfile.of(mode))
        client?.updateSyncMode(mode.name)
        viewModelScope.launch { userStore.setSyncMode(mode.name) }
    }

    fun setRenderMode(mode: TvRenderMode) {
        _prefs.value = _prefs.value.copy(renderMode = mode)
        mediaSession?.setImmediateRender(mode == TvRenderMode.IMMEDIATE)
        viewModelScope.launch { userStore.setTvRenderMode(mode.name) }
    }

    fun setScaleMode(name: String) {
        _prefs.value = _prefs.value.copy(scaleModeName = name)
        viewModelScope.launch { userStore.setTvScaleMode(name) }
    }

    fun updateDanmaku(settings: DanmakuSettings) {
        viewModelScope.launch { userStore.setDanmaku(settings) }
    }

    fun updateProfile(nickname: String, avatar: String) {
        val cur = _profile.value ?: return
        val clean = UserProfile.sanitizeNickname(nickname) ?: return
        val safeAv = avatar.trim().ifBlank { cur.avatar }
        val updated = cur.copy(nickname = clean, avatar = safeAv)
        _profile.value = updated
        viewModelScope.launch { userStore.saveProfile(updated) }
        client?.updateProfile(clean, safeAv)
    }

    fun mediaMetrics(): SyncMetrics? = mediaSession?.metrics

    private fun createLanSocket(): java.net.Socket {
        val ctx = getApplication<Application>()
        val cm = ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            ?: return java.net.Socket()
        fun isLanNonVpn(net: android.net.Network?): Boolean {
            net ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            val isLan = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            return isLan && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        val lanNet = runCatching {
            val active = cm.activeNetwork
            if (isLanNonVpn(active)) active
            else cm.allNetworks.firstOrNull { isLanNonVpn(it) }
        }.getOrNull()
        return runCatching { lanNet?.socketFactory?.createSocket() }.getOrNull() ?: java.net.Socket()
    }
    fun mediaDiagnostics(): TvMediaSession.Diagnostics? = mediaSession?.diagnostics()
    fun localAddressLabel(): String = LanAddress.primaryHostAddress() ?: "未连接 Wi-Fi / 有线网"
    fun appVersion(): String = BuildConfig.VERSION_NAME

    fun buildDiagnosticsReport(): String = buildString {
        appendLine("# LoCoView TV 诊断报告")
        appendLine()
        appendLine("应用版本: ${BuildConfig.VERSION_NAME}")
        appendLine("设备: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        appendLine("Android: API ${android.os.Build.VERSION.SDK_INT} (${android.os.Build.VERSION.RELEASE})")
        appendLine("本机地址: ${localAddressLabel()}")
        val r = _room.value.room
        appendLine("房间: ${r?.summary?.name ?: "未加入"}")
        appendLine("同步模式: ${_prefs.value.syncMode.labelZh}")
        appendLine("渲染步调: ${_prefs.value.renderMode.label}")
        appendLine("生成时间(单调 ms): ${clock.millis()}")
        appendLine()
        val d = mediaSession?.diagnostics(includeNativeHeap = true)
        if (d != null) {
            appendLine("## 媒体播放快照")
            appendLine("- 渲染帧数: ${d.framesRendered}")
            appendLine("- 丢帧数: ${d.framesDropped}")
            appendLine("- 解码错误: ${d.decoderErrors}")
            appendLine("- 收包/丢包: ${d.packetsReceived} / ${d.packetsLost} (丢包率 ${String.format("%.2f", d.lossRate * 100)}%)")
            appendLine("- 音频缓冲: ${d.audioBufferMs.toInt()}ms (欠载 ${d.audioUnderruns}, anchored=${d.audioAnchored})")
            appendLine("- 端到端延迟: ${d.endToEndLatencyMs.toInt()}ms (clockTrusted=${d.clockTrusted})")
            appendLine("- 内存: Java堆 ${d.javaHeapMb}MB / Native堆 ${d.nativeHeapMb}MB")
            appendLine()
        }
        val logs = L.recentLogs(100)
        if (logs.isNotEmpty()) {
            appendLine("## 近期关键运行日志（最近 ${logs.size} 条）")
            appendLine("```")
            logs.forEach { appendLine(it) }
            appendLine("```")
            appendLine()
        }
        appendLine("> 说明：本报告不含聊天内容、房间密码、媒体数据。")
    }

    // ---------------- 在线更新 ----------------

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
            when (val result = UpdateClient.checkForUpdate(BuildConfig.VERSION_NAME, UpdateChannel.TV)) {
                is UpdateCheckResult.Available -> {
                    pendingUpdate = result.info
                    _updateState.value = UpdateUiState.Available(result.info)
                }
                UpdateCheckResult.UpToDate -> {
                    pendingUpdate = null
                    _updateState.value = UpdateUiState.Idle
                    if (manual) _events.tryEmit(TvUiEvent.Message("已是最新版本 v${BuildConfig.VERSION_NAME}"))
                }
                is UpdateCheckResult.Failed -> {
                    _updateState.value = UpdateUiState.Idle
                    if (manual) _events.tryEmit(TvUiEvent.Message("检查更新失败：${result.message}"))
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
                    _events.tryEmit(TvUiEvent.Message("无法启动安装：${it.message ?: "未知错误"}"))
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

    override fun onCleared() {
        super.onCleared()
        stopWatching()
        scanner.stop()
        detachClient()
    }
}
