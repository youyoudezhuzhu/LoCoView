package com.jzh.locoview

import android.content.Intent
import com.jzh.locoview.core.common.L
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
            srv.state.collect { _room.value = it }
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
    ) {
        val ctx = container.let { com.jzh.locoview.LoCoViewApp.instance }
        val pipeline = ScreenSharePipeline(
            context = ctx,
            clock = container.clock,
            onVideoFrame = { bytes, captureNanos, keyFrame, isConfig ->
                // TODO(1B): 接入 MediaSender 的 UDP 分发
                // 目前媒体分发通道尚未接线，帧在这里被丢弃——这是已知未完成项，
                // 见 docs/ACCEPTANCE_REPORT.md §7 与 docs/KNOWN_ISSUES.md K-ENG-3。
            },
            onAudioFrame = { pcm, frames, tsNanos ->
                // 同上：音频分发待接线
            },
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
            // 通知房间：我开始共享了（上报真实参数）
            notifyShareStarted(info)
        } catch (t: Throwable) {
            L.w(TAG, "启动共享失败: ${t.message}", t)
            _shareError.value = t.message ?: "无法开始共享"
            sharePipeline = null
        }
    }

    private fun notifyShareStarted(info: SourceInfo) {
        val s = session ?: return
        val hasAudio = info.audioEnabled
        when {
            s.isHost -> {
                // 房主自己共享：直接改服务端状态（RoomServer 的公开 API 里没有
                // 直接的 share_start，这里通过 client 语义不可用，所以走服务端内部方法）
                s.server?.let { srv ->
                    // RoomServer 没有暴露给"自己"的注入入口，第一阶段先只记日志。
                    // 真正接线需要加一个 hostSelfShare(info) 方法，已记入 KNOWN_ISSUES。
                    L.i(TAG, "房主开始共享 ${info.width}x${info.height}@${info.fps} audio=$hasAudio")
                }
            }
            else -> {
                s.client?.startSharing(
                    width = info.width,
                    height = info.height,
                    fps = info.fps,
                    codec = info.videoMime,
                    bitrate = info.videoBitrateBps,
                    hasAudio = hasAudio,
                    sampleRate = info.audioSampleRate,
                    channels = info.audioChannels,
                )
            }
        }
    }

    fun stopSharing() {
        runCatching { sharePipeline?.stop() }
        sharePipeline = null
        _shareInfo.value = null
        session?.let { s ->
            if (!s.isHost) s.client?.stopSharing()
        }
        ScreenShareService.stop(com.jzh.locoview.LoCoViewApp.instance)
    }

    fun requestKeyFrame() = sharePipeline?.requestKeyFrame()

    // ---------------- 聊天 ----------------

    fun sendChat(text: String) {
        val s = session ?: return
        when {
            s.isHost -> s.server?.let { /* 房主发言走服务端本地记录 */ }
            else -> s.client?.sendChat(text)
        }
    }

    // ---------------- 共享申请 ----------------

    fun requestShare() {
        val s = session ?: return
        if (!s.isHost) s.client?.requestShare()
    }

    fun respondShare(applicantId: UserId, accept: Boolean) {
        session?.client?.respondShare(applicantId, accept)
    }

    // ---------------- 管理 ----------------

    fun kick(userId: UserId) {
        session?.let { s ->
            if (s.isHost) {
                // 房主踢人：RoomServer 内部按 socketId 处理，需要按 userId 查找。
                // 第一阶段暴露的是 handleKick（需 host session），这里复用 client 不可用。
                // 记入 KNOWN_ISSUES：房主自我操作的 API 入口待补。
                L.i(TAG, "踢人请求（房主）：$userId —— 待补 RoomServer 公开 API")
            } else {
                s.client?.kick(userId)
            }
        }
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

    private companion object { const val TAG = "RoomController" }
}
