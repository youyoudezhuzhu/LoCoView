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
 * - **自动选主**：通过 [PortalLeaderElection] 确定性选出唯一 Leader 响应 `locoview.local`，
 *   Leader 离线后其余节点自动接管，无单点故障；
 * - **直连去中转**：加入房间时浏览器优先直连共享者或房主的门户节点（同属局域网 HTTP + CORS），
 *   避免 `B → A → 浏览器` 的三角路由；若目标未开启门户，则透明回退到当前节点代理；
 * - **前端故障转移**：`/api/rooms` 下发所有在线门户节点，当前入口失联时网页自动切换备用节点；
 * - **只观看不共享**：浏览器不提供共享入口，且在控制协议层标记 `isBrowser=true`。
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
        /** 本机当前是否担任局域网统一入口主节点（响应 locoview.local）。 */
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
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var ticker: Job? = null
    private var electionJob: Job? = null
    private var mdns: MdnsPortalResponder? = null
    private val leaderLock = Any()
    @Volatile private var leaderActive = false
    @Volatile private var running = false
    @Volatile private var nodeId: String = ""
    @Volatile private var startedAtMs: Long = 0L

    private val advertiser = PortalAdvertiser(container.discoveryScope)
    private val sessions = ConcurrentHashMap<String, WebRoomSession>()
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
        // 去中心化选主：短暂停顿等待邻居响应，随后根据发现集合决定是否启用 mDNS。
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
            } else if (leader != null) {
                domain = DEFAULT_DOMAIN
            }
        }

        _state.value = _state.value.copy(
            enabled = true,
            host = host,
            port = port,
            sessions = sessions.size,
            viewers = sessions.values.sumOf { it.streamCount() },
            domain = domain,
            isLeader = shouldLead,
            peerCount = allPeers.size,
            leaderHost = leader?.hostAddress.orEmpty(),
            leaderPort = leader?.portalPort ?: port,
        )
    }

    private fun startRespondersLocked(port: Int) {
        // mDNS 域名是可选增强：绑定失败（端口被系统 mdnsd 占用等）时仍然保留 IP 入口。
        mdns = runCatching {
            MdnsPortalResponder(container.appContext, nodeId, port)
                .takeIf { it.start() != null }
        }.onFailure { L.w(TAG, "mDNS 域名启动失败: ${it.message}") }.getOrNull()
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

        when {
            method == "OPTIONS" ->
                sendCorsPreflight(socket)

            method == "GET" && (path == "/" || path == "/index.html") ->
                sendHtml(socket, PORTAL_HTML)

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

    private fun sendHtml(socket: Socket, html: String) {
        sendBytes(socket, 200, "text/html; charset=utf-8", html.toByteArray(), cache = false)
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
                if (!cache) append("Cache-Control: no-store\r\n")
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
        502 -> "Bad Gateway"; 503 -> "Service Unavailable"; else -> "OK"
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

        /** 把局域网地址与端口构造成浏览器可用的 HTTP origin；过滤带 zone id 的 IPv6 链路本地地址。 */
        internal fun portalOriginOf(host: String, port: Int): String {
            val clean = host.trim().removePrefix("[").removeSuffix("]")
            if (clean.isBlank() || port !in 1..65535) return ""
            if (clean.contains('%') || clean.startsWith("fe80:", ignoreCase = true)) return ""
            return "http://${LanAddress.formatHostPort(clean, port)}"
        }

        /**
         * 门户页面。单文件、无外部依赖（局域网可能没有外网）。
         *
         * 播放器是标准 `<video>` + MSE：原生控制条、全屏 API、画中画 API
         * 都由浏览器提供，和"通用播放器接口"的预期一致。
         */
        val PORTAL_HTML: String = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#0E1014">
<link rel="icon" type="image/svg+xml" href="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='18 18 72 72'%3E%3Cdefs%3E%3ClinearGradient id='g' x1='0' y1='0' x2='1' y2='1'%3E%3Cstop offset='0' stop-color='%23FFDA9E'/%3E%3Cstop offset='.5' stop-color='%23FFB45C'/%3E%3Cstop offset='1' stop-color='%23DA791C'/%3E%3C/linearGradient%3E%3C/defs%3E%3Crect x='18' y='18' width='72' height='72' rx='18' fill='%2311151D'/%3E%3Crect x='37' y='32' width='44' height='32' rx='9' fill='%232D3648' stroke='%23FFE2BB' stroke-opacity='.35' stroke-width='1.4'/%3E%3Ccircle cx='73.2' cy='39.8' r='2.5' fill='%2379D7C6'/%3E%3Crect x='27.5' y='40.5' width='46' height='34' rx='9.5' fill='url(%23g)'/%3E%3Cpath fill='%2311151D' d='M44,51.3 Q44,48.7 46.25,50 L57.05,56.2 Q59.3,57.5 57.05,58.8 L46.25,65 Q44,66.3 44,63.7 Z'/%3E%3C/svg%3E">
<title>LoCoView · 局域网同屏</title>
<style>
  :root{
    --bg:#0E1014;--surface:#171A20;--high:#1D2128;--text:#E8EBEF;--muted:#A8B0BC;
    --faint:#78818F;--accent:#E0A34D;--accent2:#F2C078;--live:#E5484D;--hairline:#262B33;
    --mint:#7FD6B0;--radius:18px;
  }
  *{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
  html,body{margin:0;height:100%;background:var(--bg);color:var(--text);
    font-family:system-ui,-apple-system,"PingFang SC","Noto Sans CJK SC",sans-serif}
  body{overflow-x:hidden}
  button,input{font-family:inherit}
  button{cursor:pointer;border:none;background:none;color:inherit}
  .page{max-width:1080px;margin:0 auto;padding:0 18px 110px}
  header.top{position:sticky;top:0;z-index:20;display:flex;align-items:center;gap:12px;
    padding:calc(env(safe-area-inset-top) + 16px) 0 14px;background:rgba(14,16,20,.86);
    backdrop-filter:blur(14px)}
  .brand{display:flex;flex-direction:column;gap:1px;flex:1}
  .brand b{font-size:19px;letter-spacing:.4px;font-weight:650}
  .brand span{font-size:11px;color:var(--faint);letter-spacing:2.6px;text-transform:uppercase}
  .identity{display:flex;align-items:center;gap:9px;background:var(--surface);
    border:1px solid var(--hairline);border-radius:999px;padding:5px 12px 5px 5px;max-width:46vw}
  .identity .av{width:30px;height:30px;border-radius:50%;display:grid;place-items:center;
    background:var(--high);font-size:17px}
  .identity .nm{font-size:12.5px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
  .hero{margin:8px 0 22px;border-radius:24px;padding:22px;background:
    radial-gradient(120% 140% at 100% 0%,rgba(224,163,77,.18),transparent 55%),
    linear-gradient(160deg,#1B1E24,#13161B);border:1px solid var(--hairline)}
  .hero h1{margin:0 0 6px;font-size:25px;font-weight:600;letter-spacing:.2px}
  .hero p{margin:0;color:var(--muted);font-size:13.5px;line-height:1.65;max-width:560px}
  .hero .pill{display:inline-flex;align-items:center;gap:6px;margin-top:14px;padding:5px 10px;
    border-radius:999px;background:rgba(224,163,77,.12);color:var(--accent2);font-size:11.5px;
    border:1px solid rgba(224,163,77,.25)}
  .dot{width:6px;height:6px;border-radius:50%;background:var(--live);animation:breath 2.4s infinite}
  @keyframes breath{0%,100%{opacity:1}50%{opacity:.3}}
  .section-head{display:flex;align-items:baseline;justify-content:space-between;margin:0 0 12px}
  .section-head h2{font-size:15px;margin:0;font-weight:600}
  .section-head .auto{font-size:10.5px;color:var(--faint);font-weight:400;margin-left:7px}
  .section-head button{font-size:12px;color:var(--accent2)}
  .rooms{display:grid;grid-template-columns:repeat(auto-fill,minmax(250px,1fr));gap:12px}
  .room{background:var(--surface);border:1px solid var(--hairline);border-radius:var(--radius);
    padding:16px;display:flex;flex-direction:column;gap:10px;transition:.18s}
  .room:hover{transform:translateY(-2px);border-color:#3A404A}
  .room .top{display:flex;align-items:center;gap:10px}
  .room .av{width:40px;height:40px;border-radius:12px;background:var(--high);display:grid;
    place-items:center;font-size:21px;flex:none}
  .room .t{flex:1;min-width:0}
  .room .t b{display:block;font-size:14.5px;font-weight:600;white-space:nowrap;
    overflow:hidden;text-overflow:ellipsis}
  .room .t span{display:block;font-size:11.5px;color:var(--faint);white-space:nowrap;
    overflow:hidden;text-overflow:ellipsis}
  .room .meta{display:flex;gap:8px;flex-wrap:wrap;font-size:11px;color:var(--muted)}
  .tag{padding:3px 8px;border-radius:999px;background:var(--high);border:1px solid var(--hairline)}
  .tag.live{color:#FFB4B6;background:rgba(229,72,77,.12);border-color:rgba(229,72,77,.25)}
  .tag.quality{color:var(--mint);background:rgba(127,214,176,.1);border-color:rgba(127,214,176,.2)}
  .room .go{margin-top:auto;padding:10px;border-radius:12px;background:var(--accent);
    color:#26190A;font-weight:650;font-size:13px;text-align:center}
  .room .go.off{background:var(--high);color:var(--faint)}
  .empty{padding:36px 18px;text-align:center;color:var(--faint);font-size:13px;
    border:1px dashed var(--hairline);border-radius:var(--radius)}
  .manual{margin-top:20px;background:var(--surface);border:1px solid var(--hairline);
    border-radius:var(--radius);padding:16px}
  .manual h3{margin:0 0 10px;font-size:13px;color:var(--muted);font-weight:500}
  .manual .row{display:flex;gap:8px}
  .manual input{flex:1;min-width:0;background:var(--high);border:1px solid var(--hairline);
    border-radius:12px;color:var(--text);padding:11px 12px;font-size:13px;outline:none}
  .manual button{padding:0 16px;border-radius:12px;background:var(--accent);color:#26190A;
    font-weight:650;font-size:13px}
  .note{margin-top:16px;font-size:11.5px;color:var(--faint);line-height:1.6}
  /* room：播放器在上、聊天在下（B 站式布局） */
  #view-room{display:none;position:fixed;inset:0;background:var(--bg);z-index:30;overflow-y:auto}
  .room-shell{max-width:1080px;min-height:100%;margin:0 auto;
    padding:calc(env(safe-area-inset-top) + 10px) 14px calc(env(safe-area-inset-bottom) + 14px);
    display:flex;flex-direction:column;gap:12px}
  .player-card{position:relative;width:100%;aspect-ratio:16/9;flex:none;background:#000;
    border:1px solid var(--hairline);border-radius:16px;overflow:hidden}
  .player-card:fullscreen{aspect-ratio:auto;width:100vw;height:100vh;border:0;border-radius:0}
  #stage{position:absolute;inset:0;display:flex;align-items:center;justify-content:center;overflow:hidden}
  #stage video{width:100%;height:100%;object-fit:contain;background:#000;
    transform-origin:center center;transition:transform .12s ease-out}
  #stage video.fit-cover{object-fit:cover}
  #stage video.fit-fill{object-fit:fill}
  #roomtop{position:absolute;top:0;left:0;right:0;z-index:12;display:flex;align-items:center;
    gap:10px;padding:calc(env(safe-area-inset-top) + 12px) 14px 12px;
    background:linear-gradient(180deg,rgba(0,0,0,.78),transparent);transition:.2s}
  #roomtop .back{width:38px;height:38px;border-radius:50%;background:rgba(255,255,255,.08);
    display:grid;place-items:center;font-size:18px;color:#fff;flex:none}
  #roomtop .rt{flex:1;min-width:0}
  #roomtop .rt b{display:block;font-size:14.5px;white-space:nowrap;overflow:hidden;
    text-overflow:ellipsis;color:#fff}
  #roomtop .rt span{font-size:11px;color:#B9C0CA}
  #roomtop .tools{display:flex;gap:6px}
  #roomtop .tools button{width:34px;height:34px;border-radius:50%;background:rgba(255,255,255,.08);
    color:#fff;font-size:14px}
  #danmaku{position:absolute;inset:0;pointer-events:none;overflow:hidden;z-index:8}
  .dm{position:absolute;left:100%;white-space:nowrap;color:#fff;font-weight:500;
    text-shadow:0 1px 3px rgba(0,0,0,.9);will-change:transform;animation:dm linear forwards}
  @keyframes dm{to{transform:translateX(calc(-100% - 100vw))}}
  .room-info{background:var(--surface);border:1px solid var(--hairline);border-radius:16px;
    padding:13px 16px;display:flex;flex-direction:column;gap:11px;flex:none}
  .room-info .line{display:flex;align-items:center;gap:10px;min-width:0}
  .room-info .grow{flex:1;min-width:0}
  .room-info b{display:block;font-size:16px;color:var(--text);white-space:nowrap;
    overflow:hidden;text-overflow:ellipsis}
  .room-info .sub{font-size:12px;color:var(--muted)}
  .player-bar{display:flex;align-items:center;gap:7px;flex-wrap:wrap}
  .pbtn{padding:7px 12px;border-radius:999px;background:var(--high);
    border:1px solid var(--hairline);font-size:12px;color:var(--muted);white-space:nowrap}
  .pbtn.on{background:rgba(224,163,77,.16);border-color:rgba(224,163,77,.45);color:var(--accent2)}
  .zoom-wrap{display:flex;align-items:center;gap:6px;margin-left:2px}
  #zoomRange{width:104px;accent-color:var(--accent)}
  .zoom-val{font-size:11px;color:var(--faint);min-width:36px;text-align:right}
  .chat-panel{background:var(--surface);border:1px solid var(--hairline);border-radius:16px;
    display:flex;flex-direction:column;flex:1;min-height:260px;overflow:hidden}
  .chat-head{display:flex;align-items:center;gap:8px;padding:11px 14px;
    border-bottom:1px solid var(--hairline);font-size:12px;color:var(--muted)}
  .chat-head b{font-size:13.5px;color:var(--text)}
  #chatlist{flex:1;min-height:170px;max-height:46vh;overflow:auto;display:flex;
    flex-direction:column;gap:6px;padding:12px 14px;scrollbar-width:thin}
  #chatlist::-webkit-scrollbar{width:6px}
  #chatlist::-webkit-scrollbar-thumb{background:var(--hairline);border-radius:3px}
  .msg{font-size:12.5px;line-height:1.5;word-break:break-word;
    background:rgba(20,23,28,.72);border-radius:12px;padding:7px 11px;
    align-self:flex-start;max-width:88%}
  .msg .who{color:var(--accent2);font-size:11px;margin-right:6px}
  #composer{display:flex;gap:8px;padding:10px 12px;border-top:1px solid var(--hairline)}
  #composer input{flex:1;min-width:0;background:var(--high);border:1px solid var(--hairline);
    border-radius:999px;color:var(--text);padding:10px 15px;font-size:13px;outline:none}
  #composer button{padding:0 18px;border-radius:999px;background:var(--accent);
    color:#26190A;font-size:13px;font-weight:650}
  #roomoverlay{position:absolute;inset:0;z-index:15;display:none;place-items:center;
    background:rgba(8,9,12,.88);text-align:center;padding:30px}
  #roomoverlay.show{display:grid}
  @media (max-width:700px){
    .room-shell{padding:calc(env(safe-area-inset-top) + 6px) 10px
      calc(env(safe-area-inset-bottom) + 10px);gap:10px}
    .player-card{border-radius:12px}
    .room-info{padding:12px}
    #chatlist{max-height:42vh}
    #zoomRange{width:84px}
  }
  #roomoverlay .box{max-width:340px}
  #roomoverlay h2{font-size:17px;margin:14px 0 6px;font-weight:550}
  #roomoverlay p{font-size:13px;color:var(--muted);line-height:1.6;margin:0}
  .spinner{width:26px;height:26px;border:2.5px solid var(--hairline);border-top-color:var(--accent);
    border-radius:50%;animation:spin .8s linear infinite;margin:0 auto}
  @keyframes spin{to{transform:rotate(360deg)}}
  /* settings */
  #view-settings{display:none}
  .card{background:var(--surface);border:1px solid var(--hairline);border-radius:var(--radius);
    padding:18px;margin-bottom:14px}
  .card h3{margin:0 0 14px;font-size:13.5px;font-weight:600}
  .field{margin-bottom:14px}
  .field label{display:block;font-size:11.5px;color:var(--faint);margin-bottom:7px}
  .field input{width:100%;background:var(--high);border:1px solid var(--hairline);
    border-radius:12px;color:var(--text);padding:11px 12px;font-size:14px;outline:none}
  .avatars{display:grid;grid-template-columns:repeat(8,1fr);gap:6px}
  .avatars button{aspect-ratio:1;border-radius:11px;background:var(--high);font-size:19px;
    border:2px solid transparent}
  .avatars button.on{border-color:var(--accent);background:rgba(224,163,77,.14)}
  .seg{display:flex;gap:6px;background:var(--high);padding:4px;border-radius:12px}
  .seg button{flex:1;padding:9px 6px;border-radius:9px;font-size:12.5px;color:var(--muted)}
  .seg button.on{background:var(--surface);color:var(--text);box-shadow:0 2px 8px rgba(0,0,0,.25)}
  .range{display:flex;align-items:center;gap:10px}
  .range input{flex:1;accent-color:var(--accent)}
  .range span{font-size:12px;color:var(--muted);min-width:44px;text-align:right}
  .primary{width:100%;padding:13px;border-radius:13px;background:var(--accent);
    color:#26190A;font-weight:650;font-size:14px;margin-top:4px}
  .hint{font-size:11.5px;color:var(--faint);line-height:1.65}
  .tabs{position:fixed;left:50%;transform:translateX(-50%);bottom:calc(env(safe-area-inset-bottom) + 14px);
    z-index:25;display:flex;gap:4px;background:rgba(23,26,32,.92);backdrop-filter:blur(16px);
    border:1px solid var(--hairline);padding:5px;border-radius:999px;box-shadow:0 12px 40px rgba(0,0,0,.5)}
  .tabs button{padding:9px 22px;border-radius:999px;font-size:12.5px;color:var(--muted)}
  .tabs button.on{background:var(--accent);color:#26190A;font-weight:650}
  /* modal */
  #modal{position:fixed;inset:0;z-index:60;display:none;place-items:center;padding:24px;
    background:rgba(5,6,9,.7);backdrop-filter:blur(8px)}
  #modal.show{display:grid}
  .modal-card{width:100%;max-width:360px;background:var(--surface);border:1px solid var(--hairline);
    border-radius:22px;padding:22px}
  .modal-card h3{margin:0 0 6px;font-size:16px}
  .modal-card p{margin:0 0 16px;font-size:12.5px;color:var(--muted);line-height:1.55}
  .modal-card input{width:100%;background:var(--high);border:1px solid var(--hairline);
    border-radius:12px;color:var(--text);padding:12px;font-size:14px;outline:none;margin-bottom:12px}
  .modal-card .err{color:#FF9A9C;font-size:12px;margin:-4px 0 10px;min-height:16px}
  @media (max-width:640px){
    .hero h1{font-size:22px}
    .rooms{grid-template-columns:1fr}
    .identity{max-width:42vw}
    .avatars{grid-template-columns:repeat(6,1fr)}
  }
</style>
</head>
<body>
<div id="view-home" class="page">
  <header class="top">
    <div class="brand"><b>LoCoView</b><span>LOCAL · CO-WATCH</span></div>
    <button class="identity" id="identityBtn">
      <span class="av" id="myAvatar">🐼</span><span class="nm" id="myName">浏览器观众</span>
    </button>
  </header>
  <section class="hero">
    <h1>局域网一起看</h1>
    <p>选择附近房间加入观看。浏览器只负责观看，不能发起共享；改昵称、发表情、看弹幕都可以。</p>
    <span class="pill" id="meshPill"><span class="dot"></span>仅同一局域网 · 去中心化 · 无账号</span>
  </section>
  <div class="section-head"><h2>附近房间<span class="auto">每 3 秒自动刷新</span></h2><button id="refreshBtn">刷新</button></div>
  <div class="rooms" id="rooms"></div>
  <div class="manual">
    <h3>手动加入</h3>
    <div class="row">
      <input id="manualAddr" placeholder="192.168.1.23:47800" autocomplete="off">
      <button id="manualBtn">加入</button>
    </div>
  </div>
  <p class="note">发现依赖局域网 UDP 广播 / mDNS，所有在线手机节点协同工作；加入房间时自动直连目标房主/共享者，当前入口离线时自动切换至备用节点。</p>
</div>

<div id="view-room">
  <div class="room-shell">
    <div class="player-card" id="playerCard">
      <div id="stage"><video id="video" playsinline controls muted></video></div>
      <div id="danmaku"></div>
      <div id="roomtop">
        <button class="back" id="backBtn">‹</button>
        <div class="rt"><b id="roomNameTop">放映厅</b><span id="roomMetaTop">正在连接…</span></div>
        <div class="tools">
          <button id="moreBtn" title="设置">⋯</button>
        </div>
      </div>
      <div id="roomoverlay" class="show">
        <div class="box"><div class="spinner" id="waitSpin"></div>
          <h2 id="waitTitle">正在进入放映厅</h2><p id="waitText">等待共享者开始共享…</p></div>
      </div>
    </div>

    <div class="room-info">
      <div class="line">
        <div class="grow"><b id="roomName">放映厅</b><span class="sub" id="roomMeta">正在连接…</span></div>
        <span class="tag live" id="liveTag">● 正在共享</span>
      </div>
      <div class="player-bar">
        <button class="pbtn on" id="fitBtn">适应</button>
        <button class="pbtn" id="fillBtn">填充</button>
        <button class="pbtn" id="stretchBtn">拉伸</button>
        <div class="zoom-wrap">
          <input type="range" id="zoomRange" min="100" max="200" step="5" value="100">
          <span class="zoom-val" id="zoomVal">100%</span>
        </div>
        <button class="pbtn" id="roomFullBtn">全屏</button>
        <button class="pbtn" id="roomPipBtn">画中画</button>
      </div>
    </div>

    <div class="chat-panel" id="chatpanel">
      <div class="chat-head"><b>聊天</b><span>手机与浏览器观众同步</span></div>
      <div id="chatlist"></div>
      <div id="composer">
        <input id="chatInput" maxlength="200" placeholder="说点什么…" autocomplete="off">
        <button id="sendBtn">发送</button>
      </div>
    </div>
  </div>
</div>

<div id="view-settings" class="page">
  <header class="top">
    <div class="brand"><b>设置</b><span>PROFILE · DANMAKU</span></div>
    <button class="identity" id="settingsBack"><span class="av" id="setAvatar">🐼</span><span class="nm">返回</span></button>
  </header>
  <div class="card">
    <h3>我的身份</h3>
    <div class="field"><label>昵称（1–16 字）</label><input id="nickInput" maxlength="16"></div>
    <div class="field"><label>头像</label><div class="avatars" id="avatarGrid"></div></div>
    <button class="primary" id="saveProfile">保存身份</button>
  </div>
  <div class="card">
    <h3>弹幕显示</h3>
    <div class="field"><label>显示方式</label>
      <div class="seg" id="modeSeg">
        <button data-mode="live">直播浮层</button>
        <button data-mode="danmaku">弹幕</button>
        <button data-mode="off">纯净</button>
      </div>
    </div>
    <div class="field"><label>不透明度</label>
      <div class="range"><input type="range" id="opacity" min="20" max="100" step="5"><span id="opacityVal"></span></div>
    </div>
    <div class="field"><label>字号</label>
      <div class="range"><input type="range" id="fontSize" min="14" max="36" step="1"><span id="fontSizeVal"></span></div>
    </div>
    <p class="hint">弹幕与直播浮层只影响本浏览器，不会改变其他观众或手机端的设置。</p>
  </div>
  <p class="note">浏览器只能观看视频，不能共享屏幕；修改昵称头像会同步到当前房间。当入口手机离线时，本页会自动切换到局域网内其他在线节点。</p>
</div>

<nav class="tabs" id="tabs">
  <button data-tab="home" class="on">房间</button>
  <button data-tab="settings">设置</button>
</nav>

<div id="modal">
  <div class="modal-card">
    <h3 id="modalTitle">加入房间</h3>
    <p id="modalDesc">这个房间需要密码</p>
    <input id="modalInput" type="password" maxlength="32" placeholder="房间密码">
    <div class="err" id="modalErr"></div>
    <button class="primary" id="modalGo">加入</button>
  </div>
</div>

<script>
(function(){
'use strict';
var LS_UID='lv_uid', LS_NICK='lv_nick', LS_AV='lv_avatar', SS_SID='lv_tab_sid', SS_ORIGIN='lv_tab_origin';
var LS_PEERS='lv_portal_peers';
var LS_MODE='lv_dm_mode', LS_OPACITY='lv_dm_opacity', LS_FONT='lv_dm_font';
var AVATARS=['🐼','🦊','🐱','🐶','🐨','🐯','🦁','🐮','🐷','🐸','🐵','🐰','🦉','🦄','🐙','🐳','🍿','🎬','🎧','🎮','☕','🍜','🌙','⭐️'];
var S={joined:false, sid:'', apiOrigin:location.origin, roomOrigin:'', directMode:false,
  peers:[], failoverActive:false, peerCount:1, pollFails:0, failingOver:false,
  streamGen:0, inRoomSettings:false, room:null, self:null, video:null, chat:[], mode:'live',
  opacity:80, fontSize:22, myAvatar:'🐼', myName:'浏览器观众', uid:'', lastChat:'',
  fit:'contain', zoom:100, roomsKey:'',
  started:false, starting:false, pendingJoin:null, pollTimer:null, dmTimers:[]};
var video=document.getElementById('video');
var stage=document.getElementById('stage');
video.addEventListener('playing',function(){overlay.classList.remove('show')});
var overlay=document.getElementById('roomoverlay');
var waitTitle=document.getElementById('waitTitle');
var waitText=document.getElementById('waitText');
var waitSpin=document.getElementById('waitSpin');
var chatlist=document.getElementById('chatlist');
var danmaku=document.getElementById('danmaku');
var modal=document.getElementById('modal');
var modalErr=document.getElementById('modalErr');
// 自动播放被拦截时，点一下遮罩继续（浏览器要求在用户手势里播放有声媒体）。
overlay.addEventListener('click',function(){if(S.needTap)resumePlayback()});

function $(id){return document.getElementById(id)}
function esc(s){return String(s==null?'':s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;')}
function buildOrigin(host,port){
  if(!host||!port||port<=0)return '';
  var h=String(host).trim().replace(/^\[|\]$/g,'');
  if(!h||h.indexOf('%')>=0||/^fe80:/i.test(h))return '';
  return 'http://'+(h.indexOf(':')>=0?'['+h+']':h)+':'+port;
}
function isValidOrigin(o){return typeof o==='string'&&/^https?:\/\/[^\/\s]+$/i.test(o)}
function setRoomSession(id,origin){
  S.sid=id||'';
  S.roomOrigin=S.sid?(origin||S.apiOrigin||location.origin):'';
  try{
    if(S.sid){
      sessionStorage.setItem(SS_SID,S.sid);
      sessionStorage.setItem(SS_ORIGIN,S.roomOrigin);
    }else{
      sessionStorage.removeItem(SS_SID);
      sessionStorage.removeItem(SS_ORIGIN);
    }
  }catch(e){}
}
function authHeaders(extra){
  var h={};
  if(extra){for(var k in extra){if(Object.prototype.hasOwnProperty.call(extra,k))h[k]=extra[k]}}
  if(S.sid) h['X-LV-SID']=S.sid;
  return h;
}
function mergePeers(incoming){
  var seen={}, next=[];
  function add(o){
    if(isValidOrigin(o)&&!seen[o]){seen[o]=true;next.push(o)}
  }
  add(S.apiOrigin);
  add(location.origin);
  (incoming||[]).forEach(function(p){
    if(typeof p==='string') add(p);
    else if(p&&p.origin) add(p.origin);
    else if(p&&p.host&&p.port) add(buildOrigin(p.host,p.port));
  });
  (S.peers||[]).forEach(add);
  S.peers=next.slice(0,16);
  try{localStorage.setItem(LS_PEERS,JSON.stringify(S.peers))}catch(e){}
}
function updateMeshPill(){
  var el=$('meshPill'); if(!el)return;
  var n=Math.max(1,S.peerCount||S.peers.length||1);
  var text=S.failoverActive
    ?('已切换至备用节点 · 局域网 '+n+' 个在线节点')
    :('仅同一局域网 · 去中心化 · '+n+' 个在线节点');
  el.innerHTML='<span class="dot"></span>'+esc(text);
}
function randomId(){
  if(window.crypto&&crypto.randomUUID) return crypto.randomUUID();
  var a=new Uint8Array(16); crypto.getRandomValues(a);
  return Array.prototype.map.call(a,function(b){return ('0'+b.toString(16)).slice(-2)}).join('');
}
function loadIdentity(){
  try{
    S.sid=sessionStorage.getItem(SS_SID)||'';
    var savedOrigin=sessionStorage.getItem(SS_ORIGIN)||'';
    S.roomOrigin=isValidOrigin(savedOrigin)?savedOrigin:'';
    var savedPeers=JSON.parse(localStorage.getItem(LS_PEERS)||'[]');
    if(Array.isArray(savedPeers)) mergePeers(savedPeers);
    else mergePeers([]);
    S.uid=localStorage.getItem(LS_UID)||''; if(!S.uid){S.uid=randomId();localStorage.setItem(LS_UID,S.uid)}
    S.myName=localStorage.getItem(LS_NICK)||('浏览器'+(Math.floor(Math.random()*900)+100));
    S.myAvatar=localStorage.getItem(LS_AV)||AVATARS[0];
    S.mode=localStorage.getItem(LS_MODE)||'live';
    S.opacity=parseInt(localStorage.getItem(LS_OPACITY)||'80',10);
    S.fontSize=parseInt(localStorage.getItem(LS_FONT)||'22',10);
  }catch(e){S.uid=S.uid||randomId();mergePeers([])}
  if(!localStorage.getItem(LS_NICK)){try{localStorage.setItem(LS_NICK,S.myName)}catch(e){}}
  if(!localStorage.getItem(LS_AV)){try{localStorage.setItem(LS_AV,S.myAvatar)}catch(e){}}
  renderIdentity(); renderSettings(); applyDanmakuMode(); updateMeshPill();
  $('nickInput').value=S.myName;
}
function renderIdentity(){
  $('myAvatar').textContent=S.myAvatar; $('myName').textContent=S.myName;
  $('setAvatar').textContent=S.myAvatar;
}
function syncAvatarSelection(){
  $('avatarGrid').querySelectorAll('button').forEach(function(b){
    b.classList.toggle('on',b.textContent===S.myAvatar);
  });
}
function renderSettings(){
  var g=$('avatarGrid'); g.innerHTML='';
  AVATARS.forEach(function(a){
    var b=document.createElement('button'); b.textContent=a;
    b.onclick=function(){S.myAvatar=a;renderIdentity();syncAvatarSelection()};
    g.appendChild(b);
  });
  syncAvatarSelection();
  $('modeSeg').querySelectorAll('button').forEach(function(b){
    b.classList.toggle('on',b.dataset.mode===S.mode);
  });
  $('opacity').value=S.opacity; $('opacityVal').textContent=S.opacity+'%';

  $('fontSize').value=S.fontSize; $('fontSizeVal').textContent=S.fontSize+' px';
  danmaku.style.fontSize=S.fontSize+'px';
}
function applyDanmakuMode(){
  // 聊天面板始终保留；显示方式只控制画面上的弹幕浮层。
  danmaku.style.display=(S.mode==='danmaku')?'block':'none';
}
function saveIdentity(){
  S.myName=$('nickInput').value.trim()||S.myName;
  try{localStorage.setItem(LS_NICK,S.myName);localStorage.setItem(LS_AV,S.myAvatar)}catch(e){}
  renderIdentity(); renderSettings();
  if(S.joined){roomApi('/api/profile',{nickname:S.myName,avatar:S.myAvatar}).catch(function(){})}
}
function apiAt(origin,path,body,timeoutMs){
  var base=origin||S.apiOrigin||location.origin;
  var sameOrigin=(base===location.origin);
  var url=sameOrigin?path:(base+path);
  var headers=path==='/api/rooms'?{}:authHeaders(body?{'Content-Type':'application/json'}:null);
  var opts={method:body?'POST':'GET',credentials:sameOrigin?'same-origin':'omit',headers:headers};
  if(body){opts.body=JSON.stringify(body)}
  var timer=null;
  if(timeoutMs&&typeof AbortController!=='undefined'){
    var ac=new AbortController();
    opts.signal=ac.signal;
    timer=setTimeout(function(){ac.abort()},timeoutMs);
  }
  return fetch(url,opts).then(function(r){
    if(timer)clearTimeout(timer);
    return r.json().catch(function(){return {}}).then(function(j){j.httpStatus=r.status;return j});
  },function(e){
    if(timer)clearTimeout(timer);
    throw e;
  });
}
function api(path,body){return apiAt(S.apiOrigin,path,body,5000)}
function roomApi(path,body){return apiAt(S.roomOrigin||S.apiOrigin,path,body,5000)}

// ── 房间列表 & 去中心化故障转移（列表没变就不重绘） ─────────
function renderRoomsData(j,force){
  if(j&&Array.isArray(j.peers)) mergePeers(j.peers);
  if(j&&j.self&&typeof j.self.peerCount==='number') S.peerCount=j.self.peerCount;
  updateMeshPill();
  var list=(j&&j.rooms)||[]; var box=$('rooms');
  var key=JSON.stringify(list);
  if(!force&&key===S.roomsKey&&box.children.length)return;
  S.roomsKey=key;
  if(!list.length){box.innerHTML='<div class="empty">还没有发现房间。确认房主已开房、设备在同一 Wi-Fi / 热点。</div>';return}
  box.innerHTML='';
  list.forEach(function(r){
    var d=document.createElement('div'); d.className='room';
    var hasDirect=!!(buildOrigin(r.sharerAddress,r.sharerPortalPort)||buildOrigin(r.hostAddress,r.portalPort));
    d.innerHTML='<div class="top"><div class="av">'+esc(r.hostAvatar||'🎬')+'</div><div class="t"><b>'+esc(r.name)+'</b><span>'+esc(r.host||'房主')+' 的放映厅</span></div></div>'+
      '<div class="meta"><span class="tag">'+((r.members||1))+'/'+(r.maxMembers||8)+' 人</span>'+
      (r.sharing?'<span class="tag live">● 正在共享</span>':'<span class="tag">待开始</span>')+
      (r.sharing?'<span class="tag quality">'+esc(r.quality||'')+'</span>':'')+
      (hasDirect?'<span class="tag">⚡ 直连</span>':'')+
      (r.hasPassword?'<span class="tag">🔒 密码</span>':'')+'</div>';
    var go=document.createElement('button'); go.className='go'+(r.open===false?' off':'');
    go.textContent=r.open===false?'已关闭':'加入观看';
    if(r.open!==false) go.onclick=function(){beginJoin(r)};
    d.appendChild(go); box.appendChild(d);
  });
}
function failoverLobby(){
  if(S.failingOver)return Promise.resolve(false);
  var candidates=(S.peers||[]).filter(function(o){return o&&o!==S.apiOrigin});
  if(S.apiOrigin!==location.origin&&candidates.indexOf(location.origin)<0) candidates.unshift(location.origin);
  if(!candidates.length)return Promise.resolve(false);
  S.failingOver=true;
  var idx=0;
  function next(){
    if(idx>=candidates.length){S.failingOver=false;return Promise.resolve(false)}
    var origin=candidates[idx++];
    return apiAt(origin,'/api/rooms',null,2200).then(function(j){
      if(j&&Array.isArray(j.rooms)){
        S.apiOrigin=origin;
        S.failoverActive=(origin!==location.origin);
        S.failingOver=false;
        renderRoomsData(j);
        return true;
      }
      return next();
    }).catch(function(){return next()});
  }
  return next();
}
function loadRooms(force){
  apiAt(S.apiOrigin,'/api/rooms',null,3500).then(function(j){
    if(j&&Array.isArray(j.rooms)){
      renderRoomsData(j,force);
    }else{
      failoverLobby();
    }
  }).catch(function(){
    failoverLobby().then(function(ok){
      if(!ok&&!S.joined){
        var box=$('rooms');
        if(box&&!box.children.length){
          box.innerHTML='<div class="empty">当前入口节点暂时不可达，正在等待其他局域网节点上线…</div>';
        }
      }
    });
  });
}
function preferredJoinOrigins(room){
  var out=[], seen={};
  function add(o,direct){
    if(isValidOrigin(o)&&!seen[o]){seen[o]=true;out.push({origin:o,direct:direct})}
  }
  if(room){
    // 1) 优先直连当前共享者门户（视频零跳直出，避免三角路由）
    if(room.sharing&&room.sharerAddress&&room.sharerPortalPort>0){
      add(buildOrigin(room.sharerAddress,room.sharerPortalPort),true);
    }
    // 2) 次优直连房主门户
    if(room.hostAddress&&room.portalPort>0){
      add(buildOrigin(room.hostAddress,room.portalPort),true);
    }
  }
  // 3) 兜底：由当前活跃门户节点作为网关代理
  add(S.apiOrigin||location.origin,false);
  add(location.origin,false);
  return out;
}
// 首页每 3 秒自动发现新房间；切到后台或进入房间后暂停。
setInterval(function(){
  if(S.joined||document.hidden)return;
  var home=document.getElementById('view-home');
  if(home&&home.style.display!=='none')loadRooms(false);
},3000);
function beginJoin(r){
  if(!r.hostAddress||!r.controlPort){alert('没有拿到这个房间的地址，请手动输入 IP:端口');return}
  if(r.hasPassword){
    S.pendingJoin=r;
    $('modalTitle').textContent='加入「'+r.name+'」';
    $('modalDesc').textContent='这个房间需要密码';
    $('modalInput').value=''; modalErr.textContent=''; modal.classList.add('show');
    setTimeout(function(){$('modalInput').focus()},50);
  }else doJoin(r.hostAddress,r.controlPort,'',r);
}
function doJoin(host,port,password,room){
  var payload={host:host,port:port,password:password,nickname:S.myName,avatar:S.myAvatar,userId:S.uid};
  var candidates=preferredJoinOrigins(room);
  $('modalGo').disabled=true;
  var idx=0;
  function tryNext(){
    if(idx>=candidates.length){
      $('modalGo').disabled=false;
      modalErr.textContent='连接失败，确认在同一局域网';
      if(!modal.classList.contains('show')) alert('连接失败，确认在同一局域网');
      return;
    }
    var item=candidates[idx++];
    apiAt(item.origin,'/api/join',payload,4500).then(function(j){
      if(j.ok){
        $('modalGo').disabled=false;
        modal.classList.remove('show');
        S.directMode=!!item.direct;
        mergePeers([item.origin]);
        setRoomSession(j.sid||S.sid,item.origin);
        S.joined=true; S.room=j.room; S.self=j.self; S.pollFails=0;
        enterRoom();
        return;
      }
      var fatalErrors={wrong_password:1,room_full:1,room_closed:1,rejected:1,too_many_sessions:1};
      if(fatalErrors[j.error]||idx>=candidates.length){
        $('modalGo').disabled=false;
        var map={wrong_password:'密码错误',room_full:'房间人数已满',room_closed:'房间已关闭',rejected:'房主拒绝了加入',too_many_sessions:'浏览器会话已满'};
        var msg=map[j.error]||j.message||'加入失败';
        if(j.error==='wrong_password'){modalErr.textContent=msg;modal.classList.add('show');}
        else alert(msg);
      }else{
        tryNext();
      }
    }).catch(function(){ tryNext() });
  }
  tryNext();
}
function manualJoin(){
  var raw=$('manualAddr').value.trim();
  if(!raw)return;
  var host=raw,port=47800;
  var m=raw.match(/^\[([^\]]+)\]:(\d+)$/);
  if(m){host=m[1];port=parseInt(m[2],10)}
  else { m=raw.match(/^([^:]+):(\d+)$/); if(m){host=m[1];port=parseInt(m[2],10)} }
  doJoin(host,port,'',null);
}

// ── 房间内 ───────────────────────────────────────────
function enterRoom(){
  stopPlayer();
  S.inRoomSettings=false;
  S.pollFails=0;
  document.getElementById('view-home').style.display='none';
  document.getElementById('view-settings').style.display='none';
  document.getElementById('view-room').style.display='block';
  document.getElementById('tabs').style.display='none';
  S.started=false; S.lastChat=''; chatlist.innerHTML=''; danmaku.innerHTML='';
  overlay.classList.add('show'); waitTitle.textContent='正在进入放映厅'; waitText.textContent='等待共享者开始共享…';
  waitSpin.style.display='block';
  applyFit(S.fit); setZoom(S.zoom);
  poll();
  if(S.pollTimer)clearInterval(S.pollTimer);
  S.pollTimer=setInterval(poll,1500);
}
function leaveRoom(){
  if(S.pollTimer){clearInterval(S.pollTimer);S.pollTimer=null}
  if(S.sid) roomApi('/api/leave',{}).catch(function(){});
  setRoomSession('','');
  S.joined=false;S.inRoomSettings=false;S.room=null;S.self=null;S.started=false;S.streamGen=0;S.directMode=false;
  stopPlayer(); document.getElementById('view-room').style.display='none';
  document.getElementById('tabs').style.display='flex';
  showTab('home'); loadRooms(true);
}
function showTab(tab){
  document.getElementById('view-home').style.display=tab==='home'?'block':'none';
  document.getElementById('view-settings').style.display=tab==='settings'?'block':'none';
  document.getElementById('tabs').querySelectorAll('button').forEach(function(b){
    b.classList.toggle('on',b.dataset.tab===tab);
  });
  if(tab==='home') loadRooms(true);
}
function poll(){
  roomApi('/api/session').then(function(j){
    S.pollFails=0;
    if(!j.ok||!j.joined){leaveRoom();return}
    S.room=j.room;S.self=j.self;
    var title=j.room.name||'放映厅';
    var meta=(j.room.memberCount||1)+' 人在线'+(j.sharing&&j.sharing.quality?' · '+j.sharing.quality:'')+
      (j.sharing&&j.sharing.hasAudio?' · 有声':'')+(S.directMode?' · 直连':'');
    $('roomName').textContent=title; $('roomNameTop').textContent=title;
    $('roomMeta').textContent=meta; $('roomMetaTop').textContent=meta;
    var live=$('liveTag');
    if(live) live.style.display=(j.sharing&&j.sharing.active)?'':'none';
    renderChat(j.chat||[]);
    updateVideo(j);
  }).catch(function(){
    S.pollFails++;
    if(S.pollFails>=4){
      if(!S.started){
        overlay.classList.add('show'); waitSpin.style.display='block';
        waitTitle.textContent='节点连接中断'; waitText.textContent='正在检测局域网内其他节点…';
      }
      failoverLobby();
    }
  });
}
function updateVideo(j){
  var v=j.video||{}; var sharing=j.sharing||{};
  var gen=typeof v.gen==='number'?v.gen:0;
  if(v.status==='playing'){
    if((S.started||S.starting)&&S.streamGen!==gen) stopPlayer();
    if(!S.started&&!S.starting) startPlayer(v.mime||'', sharing.hasAudio===true, gen);
    // 共享刚启动时状态可能在 connecting/playing 之间跳变；一旦确认在播，
    // 主动收起等待层，避免 playing 事件已经错过、遮罩却一直盖在画面上。
    if(S.started&&!S.needTap) overlay.classList.remove('show');
  }else{
    if(S.started||S.starting) stopPlayer();
    if(v.status==='unsupported'||v.status==='error'){
      overlay.classList.add('show'); waitSpin.style.display='none';
      waitTitle.textContent='无法播放'; waitText.textContent=v.error||'共享者暂不可观看';
    }else if(!sharing.active){
      overlay.classList.add('show'); waitSpin.style.display='block';
      waitTitle.textContent='等待共享开始'; waitText.textContent='共享者还没有开始共享，稍等一下…';
    }else{
      overlay.classList.add('show'); waitSpin.style.display='block';
      waitTitle.textContent='正在连接画面'; waitText.textContent='正在订阅共享者的媒体流…';
    }
  }
}

// ── 聊天 / 弹幕 ──────────────────────────────────────
function renderChat(list){
  if(!list.length)return;
  var key=list.map(function(m){return m.id}).join('|');
  if(key===S.lastChat)return;
  var fresh=S.lastChat?list.filter(function(m){return !S.lastChat.split('|').includes(m.id)}):[];
  S.lastChat=key;
  chatlist.innerHTML='';
  list.slice(-30).forEach(function(m){
    var d=document.createElement('div');d.className='msg';
    d.innerHTML='<span class="who">'+esc(m.avatar||'')+' '+esc(m.nickname||'')+'</span>'+esc(m.text||'');
    chatlist.appendChild(d);
  });
  chatlist.scrollTop=chatlist.scrollHeight;
  if(S.mode==='danmaku'){fresh.forEach(fireDanmaku)}
}
function fireDanmaku(m){
  var d=document.createElement('div');d.className='dm';
  d.textContent=(m.avatar||'')+' '+(m.nickname||'')+': '+(m.text||'');
  d.style.top=(8+Math.random()*62)+'%';
  d.style.animationDuration=(7+Math.random()*4)+'s';
  d.style.opacity=(S.opacity/100);
  danmaku.appendChild(d);
  setTimeout(function(){if(d.parentNode)d.parentNode.removeChild(d)},12000);
}
function sendChat(){
  var input=$('chatInput'); var text=input.value.trim(); if(!text)return;
  input.value='';
  roomApi('/api/chat',{text:text}).catch(function(){});
}

// ── MSE 播放器：一条 SourceBuffer，音视频在同一个 fMP4 里 ──────
var ms=null,sb=null,queue=[],appending=false,reader=null,streamAbort=null,rxBuf=new Uint8Array(0);
var stats={segmentsAppended:0,segmentsDropped:0,gapsJumped:0,hardSeeks:0,quotaErrors:0};
window.__lvStats=function(){
  var ranges=[];
  for(var i=0;i<video.buffered.length;i++){
    ranges.push([+video.buffered.start(i).toFixed(3),+video.buffered.end(i).toFixed(3)]);
  }
  var q=video.getVideoPlaybackQuality?video.getVideoPlaybackQuality():null;
  var end=video.buffered.length?video.buffered.end(video.buffered.length-1):0;
  return {
    currentTime:+video.currentTime.toFixed(3),
    readyState:video.readyState,
    playbackRate:video.playbackRate,
    lag:+(end-video.currentTime).toFixed(3),
    buffered:ranges,
    queueLen:queue.length,
    segmentsAppended:stats.segmentsAppended,
    segmentsDropped:stats.segmentsDropped,
    gapsJumped:stats.gapsJumped,
    hardSeeks:stats.hardSeeks,
    quotaErrors:stats.quotaErrors,
    droppedVideoFrames:q?q.droppedVideoFrames:-1,
    totalVideoFrames:q?q.totalVideoFrames:-1,
    apiOrigin:S.apiOrigin,
    roomOrigin:S.roomOrigin,
    directMode:S.directMode
  };
};
function readU32(b,o){return (((b[o]<<24)|(b[o+1]<<16)|(b[o+2]<<8)|b[o+3])>>>0)}
function boxType(b,o){return String.fromCharCode(b[o+4],b[o+5],b[o+6],b[o+7])}
function enqueueSegment(seg){
  queue.push(seg);
  // 队列满时按完整 fMP4 段丢弃最旧段，绝不截断 box 边界。
  while(queue.length>40){queue.shift();stats.segmentsDropped++}
}
function feedBytes(chunk){
  if(!chunk||!chunk.length)return;
  var merged;
  if(rxBuf.length===0){
    merged=chunk;
  }else{
    merged=new Uint8Array(rxBuf.length+chunk.length);
    merged.set(rxBuf,0);
    merged.set(chunk,rxBuf.length);
  }
  var off=0,len=merged.length;
  while(off+8<=len){
    var sz=readU32(merged,off);
    if(sz<8){rxBuf=new Uint8Array(0);onPlayerError(new Error('fmp4 box size '+sz));return}
    var tp=boxType(merged,off);
    if(tp==='moof'){
      if(off+sz+8>len)break;
      var sz2=readU32(merged,off+sz);
      if(sz2<8){rxBuf=new Uint8Array(0);onPlayerError(new Error('fmp4 mdat size '+sz2));return}
      var tp2=boxType(merged,off+sz);
      if(tp2==='mdat'){
        var total=sz+sz2;
        if(off+total>len)break;
        enqueueSegment(merged.slice(off,off+total));
        off+=total;
      }else{
        if(off+sz>len)break;
        enqueueSegment(merged.slice(off,off+sz));
        off+=sz;
      }
    }else{
      if(off+sz>len)break;
      enqueueSegment(merged.slice(off,off+sz));
      off+=sz;
    }
  }
  rxBuf=(off<len)?merged.slice(off):new Uint8Array(0);
}
function streamUrl(path){
  var base=S.roomOrigin||S.apiOrigin||location.origin;
  return base===location.origin?path:(base+path);
}
function streamCreds(){
  var base=S.roomOrigin||S.apiOrigin||location.origin;
  return base===location.origin?'same-origin':'omit';
}
function startPlayer(mime,hasAudio,gen){
  if(S.started||S.starting)return;
  S.starting=true; S.streamGen=gen||0;
  var myGen=S.streamGen;
  rxBuf=new Uint8Array(0);
  stats={segmentsAppended:0,segmentsDropped:0,gapsJumped:0,hardSeeks:0,quotaErrors:0};
  fetch(streamUrl('/stream/init.mp4'),{credentials:streamCreds(),headers:authHeaders()}).then(function(r){
    if(r.ok)return r.arrayBuffer();
    if(r.status===503){
      // 共享刚开始时合流初始化段可能还没就绪，稍后重试。
      S.starting=false;
      setTimeout(function(){if(S.joined&&!S.started&&S.streamGen===myGen)startPlayer(mime,hasAudio,myGen)},600);
      return null;
    }
    throw new Error('init '+r.status);
  }).then(function(init){
    if(!init){S.starting=false;return}
    if(!S.joined||S.started||!S.starting||S.streamGen!==myGen)return;
    S.starting=false; S.started=true;
    if(!mime)mime='video/mp4; codecs="avc1.42E01F"';
    if(!('MediaSource' in window))throw new Error('浏览器不支持 MSE');
    var myMs=new MediaSource(); ms=myMs; video.src=URL.createObjectURL(myMs);
    myMs.addEventListener('sourceopen',function(){
      if(!S.started||ms!==myMs||S.streamGen!==myGen)return;
      try{
        sb=myMs.addSourceBuffer(mime);
        sb.mode='segments';
        sb.addEventListener('updateend',function(){appending=false;trimBuffer();flush()});
        sb.addEventListener('error',function(){
          console.warn('media source error',sb&&sb.error&&sb.error.message);
          onPlayerError(new Error(sb&&sb.error&&sb.error.message||'媒体解码失败'));
        });
        queue.push(new Uint8Array(init)); flush();
        fetchLive(myGen);
        // 自动播放先静音最稳；播放成功后再取消静音，音轨本来就在这个视频里。
        video.muted=true;
        video.playbackRate=1.0;
        video.play().then(function(){
          if(hasAudio)video.muted=false;
        }).catch(function(e){
          console.warn('play blocked',e);
          showPlayHint();
        });
      }catch(e){onPlayerError(e)}
    },{once:true});
  }).catch(function(e){if(S.streamGen===myGen)onPlayerError(e)});
}
function showPlayHint(){
  S.needTap=true;
  overlay.classList.add('show'); waitSpin.style.display='none';
  waitTitle.textContent='点击开始播放';
  waitText.textContent='浏览器阻止了自动播放，点一下画面即可继续。';
}
function resumePlayback(){
  S.needTap=false;
  overlay.classList.remove('show');
  video.muted=false;
  video.play().catch(function(e){console.warn('play',e)});
}
function fetchLive(myGen){
  if(streamAbort)streamAbort.abort();
  streamAbort=new AbortController();
  fetch(streamUrl('/stream/live.mp4'),{credentials:streamCreds(),headers:authHeaders(),signal:streamAbort.signal}).then(function(r){
    if(!r.ok)throw new Error('live '+r.status);
    reader=r.body.getReader();
    function pump(){
      reader.read().then(function(res){
        if(S.streamGen!==myGen)return;
        if(res.done){
          onPlayerError(new Error('stream ended'));
          if(S.joined) setTimeout(poll,300);
          return;
        }
        feedBytes(res.value); flush(); pump();
      }).catch(function(e){if(e.name!=='AbortError'&&S.streamGen===myGen)onPlayerError(e)});
    }
    pump();
  }).catch(function(e){if(e.name!=='AbortError'&&S.streamGen===myGen)onPlayerError(e)});
}
function flush(){
  if(appending||!sb||!queue.length||sb.updating)return;
  var seg=queue[0];
  appending=true;
  try{
    sb.appendBuffer(seg);
    queue.shift();
    stats.segmentsAppended++;
  }catch(e){
    appending=false;
    if(e&&e.name==='QuotaExceededError'){
      stats.quotaErrors++;
      if(video.buffered.length&&!sb.updating){
        var s=video.buffered.start(0),cut=Math.max(s,video.currentTime-2.0);
        if(cut>s+0.2){try{sb.remove(s,cut);return}catch(e2){}}
      }
      queue.shift();stats.segmentsDropped++;
      if(queue.length)setTimeout(flush,0);
    }else{
      queue.shift();stats.segmentsDropped++;
      if(!ms||ms.readyState!=='open'){onPlayerError(e)}
      else if(queue.length){setTimeout(flush,0)}
    }
  }
}
var lastSeekAt=0, KEEP_S=8.0, MIN_BEHIND_S=5.0, MAX_HARD_LAG_S=2.5, CATCHUP_LAG_S=0.8, NORMAL_LAG_S=0.35;
function trimBuffer(){
  if(!sb||!video.buffered.length)return;
  var count=video.buffered.length;
  var start=video.buffered.start(0),end=video.buffered.end(count-1);
  var ct=video.currentTime;
  // 1) 起播或重连后首个分片 tfdt > 0：若播放头落在缓冲起点之前，立刻对齐进有效区间。
  if(ct<start-0.05){
    var initTarget=Math.max(start,end-0.35);
    video.currentTime=initTarget;
    ct=initTarget;
    stats.hardSeeks++;
    lastSeekAt=Date.now();
  }
  // 2) 若 buffered 因偶发丢帧裂成多段，且播放头停在空洞里或边缘，立即跨过空洞。
  if(!video.paused&&count>1){
    for(var i=0;i<count-1;i++){
      var rEnd=video.buffered.end(i),nextStart=video.buffered.start(i+1);
      if(ct>=rEnd-0.05&&ct<nextStart){
        video.currentTime=nextStart+0.01;
        ct=video.currentTime;
        stats.gapsJumped++;
        break;
      }
    }
  }
  // 3) 缓冲裁剪：至少保留播放头前 5 秒（覆盖 VFR 下 2–4 秒 GOP），
  //    避免 MSE 级联删掉当前 GOP 的依赖 P 帧导致 readyState 掉落、画面冻住。
  var cut=Math.min(end-KEEP_S,ct-MIN_BEHIND_S);
  if(cut>start+0.5&&!appending&&!sb.updating){try{sb.remove(start,cut)}catch(e){}}
  // 4) 直播边缘追帧：中度落后用播放速率微调平滑追赶，仅严重落后才硬 seek。
  if(!video.paused){
    var lag=end-ct,now=Date.now();
    if(lag>MAX_HARD_LAG_S&&now-lastSeekAt>2000){
      lastSeekAt=now;
      video.playbackRate=1.0;
      video.currentTime=Math.max(start,end-0.35);
      stats.hardSeeks++;
    }else if(lag>CATCHUP_LAG_S){
      if(video.playbackRate!==1.08)video.playbackRate=1.08;
    }else if(lag<NORMAL_LAG_S){
      if(video.playbackRate!==1.0)video.playbackRate=1.0;
    }
  }
}
function onPlayerError(e){
  console.warn(e); S.needTap=false; S.starting=false; overlay.classList.add('show'); waitSpin.style.display='none';
  waitTitle.textContent='画面连接中断'; waitText.textContent='正在重新连接或等待共享状态更新…';
  S.started=false;
}
function stopPlayer(){
  if(streamAbort){streamAbort.abort();streamAbort=null}
  queue=[];rxBuf=new Uint8Array(0);appending=false;sb=null;S.needTap=false;S.starting=false;
  try{video.pause();video.playbackRate=1.0}catch(e){}
  video.removeAttribute('src'); video.load();
  if(ms){try{ms.endOfStream()}catch(e){};ms=null}
  S.started=false;
}
function fullscreen(){
  // 只全屏播放器区域，聊天栏留在页面里；退出全屏后聊天仍在。
  var el=document.getElementById('playerCard');
  if(document.fullscreenElement){document.exitFullscreen().catch(function(){})}
  else if(el.requestFullscreen){el.requestFullscreen().then(function(){
    if(screen.orientation&&screen.orientation.lock){screen.orientation.lock('landscape').catch(function(){})}
  }).catch(function(){})}
}
function applyFit(mode){
  S.fit=mode;
  video.classList.toggle('fit-cover',mode==='cover');
  video.classList.toggle('fit-fill',mode==='fill');
  $('fitBtn').classList.toggle('on',mode==='contain');
  $('fillBtn').classList.toggle('on',mode==='cover');
  $('stretchBtn').classList.toggle('on',mode==='fill');
}
function setZoom(value){
  S.zoom=Math.max(100,Math.min(200,value||100));
  video.style.transform='scale('+(S.zoom/100)+')';
  $('zoomVal').textContent=S.zoom+'%';
  $('zoomRange').value=S.zoom;
}
function pip(){
  if(document.pictureInPictureElement){document.exitPictureInPicture().catch(function(){})}
  else if(video.requestPictureInPicture){video.requestPictureInPicture().catch(function(){alert('当前浏览器不支持画中画')})}
  else alert('当前浏览器不支持画中画');
}

// ── 事件 ─────────────────────────────────────────────
document.getElementById('identityBtn').onclick=function(){S.inRoomSettings=false;showTab('settings');document.getElementById('view-home').style.display='none';document.getElementById('view-settings').style.display='block'};
document.getElementById('settingsBack').onclick=function(){
  if(S.joined&&S.inRoomSettings){
    S.inRoomSettings=false;
    document.getElementById('view-settings').style.display='none';
    document.getElementById('view-room').style.display='block';
    document.getElementById('tabs').style.display='none';
  }else{
    S.inRoomSettings=false;
    showTab('home');
  }
};
document.getElementById('saveProfile').onclick=saveIdentity;
document.getElementById('refreshBtn').onclick=function(){loadRooms(true)};
document.getElementById('manualBtn').onclick=manualJoin;
$('manualAddr').addEventListener('keydown',function(e){if(e.key==='Enter')manualJoin()});
document.getElementById('modeSeg').querySelectorAll('button').forEach(function(b){
  b.onclick=function(){S.mode=b.dataset.mode;try{localStorage.setItem(LS_MODE,S.mode)}catch(e){};applyDanmakuMode();renderSettings()};
});
$('opacity').oninput=function(){S.opacity=parseInt(this.value,10);$('opacityVal').textContent=S.opacity+'%';try{localStorage.setItem(LS_OPACITY,String(S.opacity))}catch(e){}};
$('fontSize').oninput=function(){S.fontSize=parseInt(this.value,10);$('fontSizeVal').textContent=S.fontSize+' px';danmaku.style.fontSize=S.fontSize+'px';try{localStorage.setItem(LS_FONT,String(S.fontSize))}catch(e){}};
document.getElementById('tabs').querySelectorAll('button').forEach(function(b){
  b.onclick=function(){showTab(b.dataset.tab)};
});
document.getElementById('backBtn').onclick=leaveRoom;
document.getElementById('moreBtn').onclick=function(){
  S.inRoomSettings=true;
  document.getElementById('view-room').style.display='none';
  document.getElementById('view-home').style.display='none';
  document.getElementById('view-settings').style.display='block';
  document.getElementById('tabs').style.display='none';
};
document.getElementById('roomFullBtn').onclick=fullscreen;
document.getElementById('roomPipBtn').onclick=pip;
document.getElementById('fitBtn').onclick=function(){applyFit('contain')};
document.getElementById('fillBtn').onclick=function(){applyFit('cover')};
document.getElementById('stretchBtn').onclick=function(){applyFit('fill')};
document.getElementById('zoomRange').oninput=function(){setZoom(parseInt(this.value,10))};
document.getElementById('sendBtn').onclick=sendChat;
$('chatInput').addEventListener('keydown',function(e){if(e.key==='Enter')sendChat()});
document.getElementById('modalGo').onclick=function(){
  if(!S.pendingJoin)return;
  var pw=$('modalInput').value; doJoin(S.pendingJoin.hostAddress,S.pendingJoin.controlPort,pw,S.pendingJoin);
};
$('modalInput').addEventListener('keydown',function(e){if(e.key==='Enter')$('modalGo').click()});
modal.addEventListener('click',function(e){if(e.target===modal)modal.classList.remove('show')});
// 点击画面切换控制层
stage.addEventListener('click',function(){
  var t=document.getElementById('roomtop');
  t.style.opacity=t.style.opacity==='0'?'1':'0';
  t.style.pointerEvents=t.style.opacity==='0'?'none':'auto';
});
// 仅在当前标签页已有 sessionStorage 会话 ID 时恢复（避免新标签页劫持其他标签页的会话，也保证 F5 刷新可重连）。
loadIdentity(); loadRooms(true);
if(S.sid){
  roomApi('/api/session').then(function(j){
    if(j&&j.ok&&j.joined){S.joined=true;S.room=j.room;S.self=j.self;enterRoom()}
    else{setRoomSession('','')}
  }).catch(function(){});
}
})();
</script>
</body>
</html>
""".trimIndent()
    }
}
