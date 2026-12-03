package com.jzh.locoview.web

import com.jzh.locoview.AppContainer
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.PortalPeer
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.network.LanAddress
import com.jzh.locoview.room.discovery.PortalAdvertiser
import com.jzh.locoview.room.discovery.PortalLeaderElection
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
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * 去中心化应用级 Web 门户：每台 Android 端默认启动轻量 HTTP 节点，
 * 浏览器打开任意节点或局域网统一域名即可发现全部房间并直连观看。
 *
 * 去中心化机制：
 * - **全员平等节点**：每台 Android 端都在监听端口并通过 [PortalAdvertiser] 互相发现；
 * - **自动选主**：通过 [PortalLeaderElection] 确定性选出唯一 Leader 同时响应 mDNS
 *   （`locoview.local`）与 LLMNR（`locoview`，供 Windows 使用），Leader 离线后其余节点自动接管；
 * - **直连去中转**：加入房间时浏览器优先直连共享者或房主的门户节点（同属局域网 HTTP + CORS），
 *   避免 `B → A → 浏览器` 的三角路由；若目标未开启门户，则透明回退到当前节点代理；
 * - **前端故障转移**：`/api/rooms` 下发所有在线门户节点，当前入口失联时网页自动切换备用节点；
 * - **成熟离线播放器**：静态资源托管于 `assets/web/`，内置 Artplayer（MIT，无 CDN 依赖），
 *   画面裁剪、缩放、弹幕、实时追帧、画中画与全屏全部收口在播放器内部。
 */
class WebPortalServer(
    private val container: AppContainer,
    private val preferredPort: Int = DEFAULT_PORT,
) {
    data class State(
        val enabled: Boolean = false,
        val host: String = "",
        val port: Int = DEFAULT_PORT,
        val sessions: Int = 0,
        val viewers: Int = 0,
        val error: String? = null,
        /** mDNS 域名（`locoview.local`，仅在存在入口主节点时非空）。 */
        val domain: String = "",
        /** Windows LLMNR 简短主机名（`locoview`，仅在存在入口主节点时非空）。 */
        val windowsHost: String = "",
        /** 本机当前是否担任局域网统一入口主节点（响应 mDNS / LLMNR）。 */
        val isLeader: Boolean = false,
        /** 当前局域网内在线的去中心化门户节点总数（含本机）。 */
        val peerCount: Int = 0,
        /** 当前入口主节点的局域网 IP（协同节点模式下展示给用户）。 */
        val leaderHost: String = "",
        /** 当前入口主节点的门户端口。 */
        val leaderPort: Int = DEFAULT_PORT,
    ) {
        val url: String
            get() = if (enabled && host.isNotBlank() && port > 0) {
                "http://${LanAddress.formatHostPort(host, port)}/"
            } else ""

        val domainUrl: String
            get() {
                val p = if (isLeader) port else leaderPort
                return if (enabled && domain.isNotBlank() && p > 0) "http://$domain:$p/" else ""
            }

        val windowsUrl: String
            get() {
                val p = if (isLeader) port else leaderPort
                return if (enabled && windowsHost.isNotBlank() && p > 0) "http://$windowsHost:$p/" else ""
            }
    }

    private data class StaticAsset(
        val assetPath: String,
        val contentType: String,
        val cache: Boolean,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var ticker: Job? = null
    private var electionJob: Job? = null
    private var mdns: MdnsPortalResponder? = null
    private var llmnr: LlmnrPortalResponder? = null
    private val leaderLock = Any()
    @Volatile private var leaderActive = false
    @Volatile private var running = false
    @Volatile private var nodeId: String = ""
    @Volatile private var startedAtMs: Long = 0L

    private val advertiser = PortalAdvertiser(container.discoveryScope)
    private val sessions = ConcurrentHashMap<String, WebRoomSession>()
    private val assetCache = ConcurrentHashMap<String, ByteArray>()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** 当前门户监听端口（未启动时返回 0）。 */
    fun activePort(): Int = if (running) serverSocket?.localPort ?: 0 else 0

    fun start(deviceId: String = ""): State {
        if (running) return _state.value
        val bound = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(preferredPort))
            }
        } catch (t: Throwable) {
            L.w(TAG, "端口 $preferredPort 不可用，改用随机端口: ${t.message}")
            try {
                ServerSocket(0)
            } catch (t2: Throwable) {
                _state.value = State(error = "无法启动浏览器入口：${t2.message}")
                return _state.value
            }
        }
        serverSocket = bound
        running = true
        nodeId = deviceId.trim().ifBlank { randomId() }
        startedAtMs = System.currentTimeMillis()
        // 门户需要持续发现附近房间与其它门户节点；即使 App 已进入某个房间也要继续扫描。
        runCatching { container.scanner.start() }
        container.scanner.onQuery = { advertiser.announceNow() }
        val host = LanAddress.primaryHostAddress().orEmpty()
        _state.value = State(
            enabled = true,
            host = host,
            port = bound.localPort,
            peerCount = if (host.isNotBlank()) 1 else 0,
            leaderPort = bound.localPort,
        )
        // 若本机当前是房主，立即把门户端口写入房间摘要，方便浏览器直连。
        runCatching { container.session?.server?.updatePortalPort(bound.localPort) }
        // 广播本机门户节点，并催促在线邻居立刻回复，加速选主收敛。
        scope.launch {
            advertiser.publish(
                PortalPeer(
                    nodeId = nodeId,
                    hostAddress = host,
                    portalPort = bound.localPort,
                    startedAtMs = startedAtMs,
                ),
                hostSupplier = { LanAddress.primaryHostAddress().orEmpty() },
            )
            container.scanner.requestRefresh()
        }
        // 去中心化选主：短暂停顿等待邻居响应，随后根据发现集合决定是否启用 mDNS / LLMNR。
        electionJob = scope.launch {
            delay(ELECTION_SETTLE_MS)
            if (!isActive || !running) return@launch
            reconcileLeadership()
            container.scanner.portalPeers.collect {
                if (running) reconcileLeadership()
            }
        }
        acceptThread = thread(name = "locoview-portal-accept", isDaemon = true) {
            acceptLoop(bound)
        }
        ticker = scope.launch {
            while (isActive && running) {
                delay(2_000)
                // 浏览器直接关标签页不会发 /api/leave；靠轮询心跳回收会话，
                // 否则它会一直占着房间名额和一条媒体订阅。
                val now = System.currentTimeMillis()
                sessions.values.filter { now - it.lastSeenMs > SESSION_IDLE_MS }.forEach { s ->
                    sessions.remove(s.id)
                    s.closeNow()
                    L.i(TAG, "回收闲置浏览器会话 ${s.id.take(8)}（${s.browserAddress}）")
                }
                reconcileLeadership()
            }
        }
        L.i(TAG, "去中心化浏览器门户已启动 ${_state.value.url} (nodeId=${nodeId.take(8)})")
        return _state.value
    }

    fun stop() {
        running = false
        container.scanner.onQuery = null
        electionJob?.cancel(); electionJob = null
        ticker?.cancel(); ticker = null
        stopResponders()
        runCatching { container.session?.server?.updatePortalPort(0) }
        scope.launch { runCatching { advertiser.stop() } }
        sessions.values.forEach { it.closeNow() }
        sessions.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
        _state.value = State()
        L.i(TAG, "浏览器门户已停止")
    }

    private fun selfPeer(host: String = LanAddress.primaryHostAddress().orEmpty()): PortalPeer? {
        val port = activePort()
        if (!running || port !in 1..65535 || host.isBlank() || nodeId.isBlank()) return null
        return PortalPeer(
            nodeId = nodeId,
            hostAddress = host,
            portalPort = port,
            startedAtMs = startedAtMs,
        )
    }

    private fun reconcileLeadership() {
        val port = activePort()
        if (!running || port !in 1..65535) return
        val host = LanAddress.primaryHostAddress().orEmpty()
        val self = selfPeer(host)
        val allPeers = PortalLeaderElection.mergePeers(self, container.scanner.portalPeers.value)
        val leader = PortalLeaderElection.electLeader(allPeers, preferredPort)
        val shouldLead = self != null && leader?.nodeId == self.nodeId

        var domain = ""
        var windowsHost = ""
        synchronized(leaderLock) {
            if (!running) {
                stopRespondersLocked()
                return
            }
            if (shouldLead && !leaderActive) {
                startRespondersLocked(port)
                leaderActive = true
                L.i(TAG, "当选局域网门户入口主节点 (${nodeId.take(8)}, 共 ${allPeers.size} 个节点)")
            } else if (!shouldLead && leaderActive) {
                stopRespondersLocked()
                leaderActive = false
                L.i(TAG, "转为协同节点，当前入口主节点为 ${leader?.hostAddress}:${leader?.portalPort}")
            }
            if (shouldLead) {
                domain = mdns?.hostname.orEmpty()
                windowsHost = llmnr?.name.orEmpty()
            } else if (leader != null) {
                domain = DEFAULT_DOMAIN
                windowsHost = LlmnrPortalResponder.DEFAULT_NAME
            }
        }

        _state.value = _state.value.copy(
            enabled = true,
            host = host,
            port = port,
            sessions = sessions.size,
            viewers = sessions.values.sumOf { it.streamCount() },
            domain = domain,
            windowsHost = windowsHost,
            isLeader = shouldLead,
            peerCount = allPeers.size,
            leaderHost = leader?.hostAddress.orEmpty(),
            leaderPort = leader?.portalPort ?: port,
        )
    }

    private fun startRespondersLocked(port: Int) {
        // mDNS 与 LLMNR 均属可选增强：绑定失败时仍保留 IP 入口。
        mdns = runCatching {
            MdnsPortalResponder(container.appContext, nodeId, port)
                .takeIf { it.start() != null }
        }.onFailure { L.w(TAG, "mDNS 域名启动失败: ${it.message}") }.getOrNull()

        llmnr = runCatching {
            LlmnrPortalResponder(container.appContext, LlmnrPortalResponder.DEFAULT_NAME, port)
                .takeIf { it.start() != null }
        }.onFailure { L.w(TAG, "LLMNR 主机名启动失败: ${it.message}") }.getOrNull()
    }

    private fun stopResponders() {
        synchronized(leaderLock) {
            stopRespondersLocked()
            leaderActive = false
        }
    }

    private fun stopRespondersLocked() {
        runCatching { mdns?.stop() }
        mdns = null
        runCatching { llmnr?.stop() }
        llmnr = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running && !ss.isClosed) {
            val socket = try {
                ss.accept()
            } catch (t: Throwable) {
                if (!running) break
                L.d(TAG, "accept 结束: ${t.message}")
                break
            }
            val ip = socket.inetAddress?.hostAddress ?: "?"
            thread(name = "locoview-portal-conn", isDaemon = true) {
                try {
                    socket.tcpNoDelay = true
                    handle(socket, ip)
                } catch (e: IOException) {
                    // 浏览器关标签页是常态
                } catch (e: Throwable) {
                    L.d(TAG, "门户连接异常: ${e.message}")
                } finally {
                    val streaming = sessions.values.any { it.isStreaming(socket) }
                    if (!streaming) runCatching { socket.close() }
                }
            }
        }
    }

    private fun handle(socket: Socket, ip: String) {
        val input = BufferedInputStream(socket.getInputStream(), 8 * 1024)
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) return sendText(socket, 400, "Bad Request")
        val method = parts[0]
        val fullPath = parts[1]
        var contentLength = 0
        var cookie: String? = null
        var sidHeader: String? = null
        var line: String?
        do {
            line = readLine(input)
            if (line == null) break
            if (line.startsWith("Content-Length:", true)) {
                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
            } else if (line.startsWith("Cookie:", true)) {
                cookie = line.substringAfter(':').trim()
            } else if (line.startsWith("X-LV-SID:", true)) {
                sidHeader = line.substringAfter(':').trim()
            }
        } while (line.isNotEmpty())
        val path = fullPath.substringBefore('?')
        val querySid = fullPath.substringAfter('?', "")
            .split('&')
            .firstOrNull { it.startsWith("sid=") }
            ?.substringAfter('=')

        val staticAsset = if (method == "GET") STATIC_ASSETS[path] else null

        when {
            method == "OPTIONS" ->
                sendCorsPreflight(socket)

            staticAsset != null -> {
                val bytes = loadStaticAsset(staticAsset)
                if (bytes == null) sendText(socket, 500, "门户前端资源缺失")
                else sendBytes(socket, 200, staticAsset.contentType, bytes, cache = staticAsset.cache)
            }

            method == "GET" && path == "/api/rooms" ->
                sendJson(socket, 200, roomsJson().toString())

            method == "POST" && path == "/api/join" -> {
                val body = parseBody(readBody(input, contentLength))
                handleJoin(socket, ip, body)
            }

            method == "GET" && path == "/api/session" -> {
                val session = sessionOf(sidHeader, querySid, cookie) ?: return sendJson(socket, 401, err("no_session"))
                sendJson(socket, 200, session.toJson().toString())
            }

            method == "POST" && path == "/api/chat" -> {
                val session = sessionOf(sidHeader, querySid, cookie) ?: return sendJson(socket, 401, err("no_session"))
                val obj = parseBody(readBody(input, contentLength))
                val text = obj.optString("text")
                val ok = session.sendChat(text)
                sendJson(socket, if (ok) 200 else 400, JSONObject().put("ok", ok).toString())
            }

            method == "POST" && path == "/api/quality" -> {
                val session = sessionOf(sidHeader, querySid, cookie) ?: return sendJson(socket, 401, err("no_session"))
                val obj = parseBody(readBody(input, contentLength))
                val preset = obj.optString("preset")
                val ok = session.requestQuality(preset)
                sendJson(socket, if (ok) 200 else 400, JSONObject().put("ok", ok).toString())
            }

            method == "POST" && path == "/api/profile" -> {
                val session = sessionOf(sidHeader, querySid, cookie) ?: return sendJson(socket, 401, err("no_session"))
                val obj = parseBody(readBody(input, contentLength))
                val ok = session.updateProfile(
                    obj.optString("nickname"),
                    obj.optString("avatar"),
                )
                sendJson(socket, if (ok) 200 else 400, JSONObject().put("ok", ok).toString())
            }

            method == "POST" && path == "/api/leave" -> {
                val session = sessionOf(sidHeader, querySid, cookie)
                if (session != null) {
                    L.i(TAG, "收到浏览器 leave ${session.id.take(8)}")
                    runBlocking { runCatching { session.leave() } }
                    sessions.remove(session.id)
                }
                sendJson(socket, 200, JSONObject().put("ok", true).toString())
            }

            method == "GET" && path == "/stream/init.mp4" -> {
                val session = sessionOf(sidHeader, querySid, cookie) ?: return sendText(socket, 403, "forbidden")
                val init = session.initSegment
                if (init == null) return sendText(socket, 503, "编码器尚未就绪")
                sendBytes(socket, 200, "video/mp4", init)
            }

            method == "GET" && path == "/stream/live.mp4" -> {
                val session = sessionOf(sidHeader, querySid, cookie) ?: return sendText(socket, 403, "forbidden")
                session.registerStream(socket)
            }

            else -> sendText(socket, 404, "Not Found")
        }
    }

    private fun loadStaticAsset(asset: StaticAsset): ByteArray? {
        assetCache[asset.assetPath]?.let { return it }
        return runCatching {
            container.appContext.assets.open(asset.assetPath).use { it.readBytes() }
        }.onSuccess { bytes ->
            assetCache[asset.assetPath] = bytes
        }.onFailure {
            L.e(TAG, "读取门户静态资源失败 (${asset.assetPath}): ${it.message}")
        }.getOrNull()
    }

    private fun handleJoin(socket: Socket, ip: String, body: JSONObject) {
        if (sessions.size >= MAX_SESSIONS) {
            return sendJson(socket, 429, err("too_many_sessions"))
        }
        val host = body.optString("host").trim().removePrefix("[").removeSuffix("]")
        val port = body.optInt("port", 0)
        if (host.isBlank() || port !in 1..65535) {
            return sendJson(socket, 400, err("bad_address"))
        }
        // 每个浏览器会话（标签页）分配独立 UserId：同一浏览器的两个标签页
        // 就是两个观众，否则会被房间的"同一身份只保留一个连接"逻辑互相踢下线。
        // 昵称/头像仍然来自浏览器本地存储，展示身份保持稳定。
        val profile = WebRoomSession.profileFrom(
            rawId = null,
            nickname = body.optString("nickname"),
            avatar = body.optString("avatar"),
        )
        val password = body.optString("password").takeIf { it.isNotBlank() }
        val id = randomId()
        val session = WebRoomSession(
            id = id,
            clock = container.clock,
            initialProfile = profile,
            host = host,
            port = port,
            password = password,
            browserAddress = ip,
        )
        val outcome = runBlocking { session.join() }
        when (outcome) {
            is JoinOutcome.Success -> {
                sessions[id] = session
                session.startObserving()
                val headers = "Set-Cookie: lv_sid=$id; Path=/; HttpOnly; SameSite=Lax\r\n"
                sendJson(socket, 200, session.toJson().put("sid", id).toString(), extraHeaders = headers)
                L.i(TAG, "浏览器 $ip 加入房间 ${outcome.room.summary.name}")
            }
            JoinOutcome.WrongPassword -> sendJson(socket, 401, err("wrong_password"))
            JoinOutcome.RoomFull -> sendJson(socket, 409, err("room_full"))
            JoinOutcome.RoomClosed -> sendJson(socket, 410, err("room_closed"))
            JoinOutcome.Rejected -> sendJson(socket, 403, err("rejected"))
            is JoinOutcome.Failed -> sendJson(socket, 502, err("failed", outcome.reason))
        }
        if (outcome !is JoinOutcome.Success) session.closeNow()
    }

    private fun roomsJson(): JSONObject {
        val list = LinkedHashMap<String, RoomSummary>()
        container.scanner.rooms.value.forEach { list[it.roomId] = it }
        val current = container.session?.let { s ->
            s.server?.summary() ?: s.client?.room?.value?.summary
        }
        if (current != null) list[current.roomId] = current
        val fallbackHost = LanAddress.primaryHostAddress().orEmpty()
        val self = selfPeer(fallbackHost)
        val allPeers = PortalLeaderElection.mergePeers(self, container.scanner.portalPeers.value)
        val peerPortByHost = allPeers.associate { it.hostAddress to it.portalPort }
        val st = _state.value

        val peersArr = JSONArray()
        allPeers.forEach { p ->
            val origin = portalOriginOf(p.hostAddress, p.portalPort)
            if (origin.isNotEmpty()) {
                peersArr.put(JSONObject().apply {
                    put("nodeId", p.nodeId)
                    put("host", p.hostAddress)
                    put("port", p.portalPort)
                    put("origin", origin)
                })
            }
        }

        val arr = JSONArray()
        list.values.forEach { r ->
            val resolvedHost = r.hostAddress.ifBlank { fallbackHost }
            val resolvedPortalPort = when {
                r.portalPort in 1..65535 -> r.portalPort
                else -> peerPortByHost[resolvedHost] ?: 0
            }
            val sharerAddr = r.sharing.sharerAddress
            val resolvedSharerPortalPort = when {
                r.sharing.sharerPortalPort in 1..65535 -> r.sharing.sharerPortalPort
                sharerAddr.isNotBlank() -> peerPortByHost[sharerAddr] ?: 0
                else -> 0
            }
            arr.put(JSONObject().apply {
                put("roomId", r.roomId)
                put("name", r.name)
                put("host", r.hostNickname)
                put("hostAvatar", r.hostAvatar)
                put("hostAddress", resolvedHost)
                put("controlPort", r.controlPort)
                put("portalPort", resolvedPortalPort)
                put("sharerAddress", sharerAddr)
                put("sharerPortalPort", resolvedSharerPortalPort)
                put("members", r.memberCount)
                put("maxMembers", r.maxMembers)
                put("hasPassword", r.hasPassword)
                put("open", r.open)
                put("sharing", r.sharing.active)
                put("quality", r.sharing.qualityLabel)
                put("codec", r.sharing.codecMime)
            })
        }
        return JSONObject()
            .put("rooms", arr)
            .put("peers", peersArr)
            .put("self", JSONObject().apply {
                put("nodeId", nodeId)
                put("host", fallbackHost)
                put("port", activePort())
                put("isLeader", st.isLeader)
                put("peerCount", allPeers.size)
                put("domain", st.domain)
                put("windowsHost", st.windowsHost)
            })
    }

    private fun sessionOf(sidHeader: String?, querySid: String?, cookie: String?): WebRoomSession? {
        val cookieSid = cookie?.split(';')
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("lv_sid=") }
            ?.substringAfter('=')
        val sid = listOf(sidHeader, querySid, cookieSid)
            .mapNotNull { it?.trim() }
            .firstOrNull { it.matches(SID_REGEX) }
            ?: return null
        return sessions[sid]?.also { it.touch() }
    }

    // ---------------- HTTP 工具 ----------------

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.endsWith("\r")) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            if (sb.length > 16 * 1024) return null
            sb.append(b.toChar())
        }
    }

    private fun readBody(input: InputStream, length: Int): String {
        if (length <= 0) return ""
        val n = length.coerceAtMost(16 * 1024)
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(buf, read, n - read)
            if (r < 0) break
            read += r
        }
        return String(buf, 0, read, Charsets.UTF_8)
    }

    private fun parseBody(raw: String): JSONObject =
        runCatching { JSONObject(raw) }.getOrElse { JSONObject() }

    private fun err(code: String, message: String = code): String =
        JSONObject().put("ok", false).put("error", code).put("message", message).toString()

    private fun sendCorsPreflight(socket: Socket) {
        runCatching {
            val head = buildString {
                append("HTTP/1.1 204 No Content\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
                append("Access-Control-Allow-Headers: Content-Type, X-LV-SID\r\n")
                append("Access-Control-Max-Age: 600\r\n")
                append("Connection: close\r\n\r\n")
            }
            val out = BufferedOutputStream(socket.getOutputStream())
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.flush()
        }
        runCatching { socket.close() }
    }

    private fun sendJson(socket: Socket, code: Int, body: String, extraHeaders: String = "") {
        sendBytes(socket, code, "application/json; charset=utf-8", body.toByteArray(), extraHeaders)
    }

    private fun sendText(socket: Socket, code: Int, message: String) {
        sendBytes(socket, code, "text/plain; charset=utf-8", message.toByteArray())
    }

    private fun sendBytes(
        socket: Socket,
        code: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: String = "",
        cache: Boolean = false,
    ) {
        runCatching {
            val head = buildString {
                append("HTTP/1.1 $code ${reason(code)}\r\n")
                append("Content-Type: $contentType\r\n")
                append("Content-Length: ${body.size}\r\n")
                append("X-Content-Type-Options: nosniff\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Allow-Headers: Content-Type, X-LV-SID\r\n")
                if (cache) append("Cache-Control: public, max-age=86400\r\n")
                else append("Cache-Control: no-store\r\n")
                append(extraHeaders)
                append("Connection: close\r\n\r\n")
            }
            val out = BufferedOutputStream(socket.getOutputStream())
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.write(body)
            out.flush()
        }
        runCatching { socket.close() }
    }

    private fun reason(code: Int): String = when (code) {
        200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
        404 -> "Not Found"; 409 -> "Conflict"; 410 -> "Gone"; 429 -> "Too Many Requests"
        500 -> "Internal Server Error"; 502 -> "Bad Gateway"; 503 -> "Service Unavailable"; else -> "OK"
    }

    private fun randomId(): String {
        val b = ByteArray(16)
        SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "WebPortal"
        const val DEFAULT_PORT = 45763
        private const val DEFAULT_DOMAIN = "locoview.local"
        private const val MAX_SESSIONS = 8
        private val SID_REGEX = Regex("[0-9a-f]{32}")
        /** 启动后等待邻居回复 TYPE_QUERY 的选主稳定窗口。 */
        private const val ELECTION_SETTLE_MS = 1_200L
        /** 浏览器关标签页后不再轮询，超过这个时间就回收会话。 */
        private const val SESSION_IDLE_MS = 30_000L

        /** 静态资源严格白名单（无目录遍历风险，全部打包在 APK assets 内零外网依赖）。 */
        private val STATIC_ASSETS: Map<String, StaticAsset> = mapOf(
            "/" to StaticAsset("web/index.html", "text/html; charset=utf-8", cache = false),
            "/index.html" to StaticAsset("web/index.html", "text/html; charset=utf-8", cache = false),
            "/assets/portal.css" to StaticAsset("web/portal.css", "text/css; charset=utf-8", cache = false),
            "/assets/portal.js" to StaticAsset("web/portal.js", "application/javascript; charset=utf-8", cache = false),
            "/assets/artplayer.js" to StaticAsset("web/artplayer.js", "application/javascript; charset=utf-8", cache = true),
        )

        /** 把局域网地址与端口构造成浏览器可用的 HTTP origin；过滤带 zone id 的 IPv6 链路本地地址。 */
        internal fun portalOriginOf(host: String, port: Int): String {
            val clean = host.trim().removePrefix("[").removeSuffix("]")
            if (clean.isBlank() || port !in 1..65535) return ""
            if (clean.contains('%') || clean.startsWith("fe80:", ignoreCase = true)) return ""
            return "http://${LanAddress.formatHostPort(clean, port)}"
        }
    }
}
