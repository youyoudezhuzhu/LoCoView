package com.jzh.locoview.media.transport.web

import com.jzh.locoview.core.common.L
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * 局域网浏览器模式的服务端：让**浏览器**作为观看者加入房间。
 *
 * ## 为什么不做 WebRTC
 *
 * 浏览器与手机之间做 WebRTC 需要信令、SDP 交换、ICE——而我们本来就已经
 * 有一条局域网直连通道。对一个"局域网内看同一部片"的场景，
 * 最简单可靠的方案是：**手机开一个 HTTP 服务，浏览器直接打开**。
 *
 * ## 技术路线
 *
 * ```
 * 手机端：MediaCodec(H.264) → fMP4 封装 → HTTP 分块传输（chunked）
 * 浏览器：fetch + ReadableStream → MediaSource.SourceBuffer.appendBuffer()
 * ```
 *
 * 这是标准的"低延迟直播 fMP4 over HTTP"做法，不需要 WebSocket、
 * 不需要 HLS 切片（HLS 至少 2–6 秒延迟）。
 *
 * ## 接口
 *
 * | 路径 | 方法 | 说明 |
 * |---|---|---|
 * | `/` | GET | 播放页（内嵌 HTML/CSS/JS，单文件） |
 * | `/api/room` | GET | 房间信息 JSON（名称、人数、共享者、分辨率） |
 * | `/api/chat` | GET | 聊天消息（长轮询或 SSE，第一版用 SSE） |
 * | `/stream/init.mp4` | GET | fMP4 初始化段（ftyp+moov） |
 * | `/stream/live.mp4` | GET | fMP4 媒体段（chunked，持续推送） |
 * | `/api/chat/send` | POST | 浏览器发消息 |
 *
 * ## 安全边界（很重要）
 *
 * - 这是一个**局域网内**的服务，绑定在 0.0.0.0 的随机端口上；
 * - 必须带**房间令牌**才能看流：URL 里带 `?t=<ticket>`，否则 403；
 * - 令牌与 App 内的媒体票据同源，房主关房时一起失效；
 * - **不暴露任何系统信息**，不做目录遍历，路径严格白名单匹配；
 * - 单个 IP 最多 3 个并发连接（防止误开一堆标签页把手机拖垮）。
 */
class BrowserStreamServer(
    private val port: Int = 0,
    /** 校验房间令牌；返回 null 表示无效。 */
    private val validateTicket: (String) -> Boolean,
    /** 提供房间信息（每次请求时实时取，保证人数/状态是新的）。 */
    private val roomInfo: () -> String,
    /** 浏览器发来的聊天消息。 */
    private val onChatFromBrowser: (nickname: String, text: String) -> Unit,
    /** 最近的聊天消息（SSE 推送用）。 */
    private val recentChatJson: () -> String,
) {
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    @Volatile private var running = false

    /** 正在等待媒体数据的浏览器连接。 */
    private val streamClients = ConcurrentHashMap.newKeySet<StreamClient>()

    private val totalBytesSent = AtomicLong(0)
    private val connectionCountByIp = ConcurrentHashMap<String, Int>()

    val isRunning: Boolean get() = running
    val actualPort: Int get() = serverSocket?.localPort ?: port
    fun connectedViewers(): Int = streamClients.size
    fun bytesSent(): Long = totalBytesSent.get()

    /** 一个浏览器观看连接。 */
    inner class StreamClient(val socket: Socket, val ip: String) {
        val out: OutputStream = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
        @Volatile var closed = false
        val sentBytes = AtomicLong(0)

        fun writeChunk(data: ByteArray) {
            if (closed) return
            try {
                // HTTP chunked 编码：<hex 长度>\r\n<data>\r\n
                out.write("%x\r\n".format(data.size).toByteArray(Charsets.US_ASCII))
                out.write(data)
                out.write("\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
                sentBytes.addAndGet(data.size.toLong())
                totalBytesSent.addAndGet(data.size.toLong())
            } catch (e: IOException) {
                closed = true
            }
        }

        fun close() {
            closed = true
            runCatching { socket.close() }
            decrementIp(ip)
        }
    }

    fun start(): Int {
        if (running) return actualPort
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        serverSocket = ss
        running = true
        acceptThread = thread(name = "locoview-web-accept", isDaemon = true) {
            acceptLoop(ss)
        }
        L.i(TAG, "浏览器模式已启动 http://<本机IP>:${ss.localPort}")
        return ss.localPort
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running && !ss.isClosed) {
            val socket = try {
                ss.accept()
            } catch (e: Throwable) {
                if (!running) break
                L.d(TAG, "accept 结束: ${e.message}")
                break
            }
            val ip = socket.inetAddress?.hostAddress ?: "?"
            val count = connectionCountByIp.merge(ip, 1) { a, b -> a + b } ?: 1
            if (count > MAX_CONNECTIONS_PER_IP) {
                L.d(TAG, "拒绝 $ip：连接数 $count 超限")
                decrementIp(ip)
                runCatching {
                    socket.getOutputStream().write(
                        "HTTP/1.1 429 Too Many Requests\r\nConnection: close\r\n\r\n".toByteArray()
                    )
                    socket.close()
                }
                continue
            }
            thread(name = "locoview-web-conn", isDaemon = true) {
                try {
                    socket.tcpNoDelay = true
                    handleConnection(socket, ip)
                } catch (e: SocketException) {
                    // 浏览器关闭标签页是常态，不当错误
                } catch (e: Throwable) {
                    L.d(TAG, "连接处理异常: ${e.message}")
                } finally {
                    // 媒体流连接在 registerStreamClient 里交给 StreamClient 长期持有，
                    // 这里不能关——否则浏览器刚连上就被关掉，live 流永远 0 字节。
                    val streaming = streamClients.any { it.socket === socket }
                    if (!streaming) {
                        decrementIp(ip)
                        runCatching { socket.close() }
                    }
                }
            }
        }
    }

    private fun decrementIp(ip: String) {
        connectionCountByIp.computeIfPresent(ip) { _, v -> if (v <= 1) null else v - 1 }
    }

    private fun handleConnection(socket: Socket, ip: String) {
        val raw = BufferedInputStream(socket.getInputStream(), 8 * 1024)
        val requestLine = readLine(raw) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) return sendSimple(socket, 400, "Bad Request")
        val method = parts[0]
        val fullPath = parts[1]

        // 读完请求头（我们只需要 Content-Length 与 token）
        var contentLength = 0
        var headerLine: String?
        do {
            headerLine = readLine(raw)
            if (headerLine == null) break
            if (headerLine.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = headerLine.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        } while (headerLine.isNotEmpty())

        val path = fullPath.substringBefore('?')
        val query = parseQuery(fullPath.substringAfter('?', ""))

        // 路径白名单（不允许任何其它路径，防目录遍历）
        when {
            method == "GET" && path == "/" -> {
                if (!isAuthorized(query)) return sendSimple(socket, 403, "房间令牌无效或已过期")
                sendHtml(socket, PLAYER_HTML)
            }
            method == "GET" && path == "/api/room" -> {
                if (!isAuthorized(query)) return sendJson(socket, 403, """{"error":"forbidden"}""")
                sendJson(socket, 200, roomInfo())
            }
            method == "GET" && path == "/api/chat" -> {
                if (!isAuthorized(query)) return sendJson(socket, 403, """{"error":"forbidden"}""")
                handleChatSse(socket, ip)
            }
            method == "POST" && path == "/api/chat/send" -> {
                if (!isAuthorized(query)) return sendJson(socket, 403, """{"error":"forbidden"}""")
                val body = readBody(raw, contentLength)
                handleChatSend(socket, body, query)
            }
            method == "GET" && path == "/stream/init.mp4" -> {
                if (!isAuthorized(query)) return sendSimple(socket, 403, "forbidden")
                sendInitSegment(socket)
            }
            method == "GET" && path == "/stream/live.mp4" -> {
                if (!isAuthorized(query)) return sendSimple(socket, 403, "forbidden")
                registerStreamClient(socket, ip)
            }
            else -> sendSimple(socket, 404, "Not Found")
        }
    }

    private fun isAuthorized(query: Map<String, String>): Boolean {
        val token = query["t"] ?: return false
        return validateTicket(token)
    }

    // ══════════ 流 ══════════

    /**
     * 浏览器请求媒体流：升级成 chunked 响应，然后把连接交给 [pushVideoSegment]。
     *
     * **连接会一直保持**，直到浏览器关闭或调用 [stop]。
     * 这期间服务端通过 pushVideoSegment 持续写数据。
     */
    private fun registerStreamClient(socket: Socket, ip: String) {
        val client = StreamClient(socket, ip)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: video/mp4\r\n")
            append("Transfer-Encoding: chunked\r\n")
            append("Cache-Control: no-store\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: keep-alive\r\n")
            append("X-Accel-Buffering: no\r\n")   // 明确告诉中间层别缓冲
            append("\r\n")
        }
        runCatching {
            client.out.write(header.toByteArray(Charsets.US_ASCII))
            client.out.flush()
        }.onFailure {
            client.close(); decrementIp(ip); return
        }
        streamClients.add(client)
        L.i(TAG, "浏览器观看者接入 $ip（共 ${streamClients.size} 个）")
        // 立即请求关键帧，让浏览器尽快出画面
        keyFrameRequester?.invoke()
    }

    /** 由采集侧注入：请求编码器立即产出 IDR。 */
    var keyFrameRequester: (() -> Unit)? = null

    /** 初始化段缓存（SPS/PPS 变化时重建）。 */
    private var initSegment: ByteArray? = null

    fun setInitSegment(segment: ByteArray) {
        initSegment = segment
        L.i(TAG, "fMP4 初始化段已更新（${segment.size} 字节）")
    }

    private fun sendInitSegment(socket: Socket) {
        val seg = initSegment
        if (seg == null) {
            sendSimple(socket, 503, "编码器尚未就绪")
            return
        }
        val out = BufferedOutputStream(socket.getOutputStream())
        out.write(
            buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: video/mp4\r\n")
                append("Content-Length: ${seg.size}\r\n")
                append("Cache-Control: no-store\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("\r\n")
            }.toByteArray(Charsets.US_ASCII)
        )
        out.write(seg)
        out.flush()
        runCatching { socket.close() }
    }

    /**
     * 把一段 fMP4 媒体段推给**所有**浏览器观看者。
     *
     * 由共享者侧的媒体管线在每帧/每组帧编码完成后调用。
     */
    fun pushVideoSegment(segment: ByteArray) {
        if (streamClients.isEmpty()) return
        val dead = ArrayList<StreamClient>()
        for (c in streamClients) {
            c.writeChunk(segment)
            if (c.closed) dead.add(c)
        }
        dead.forEach {
            streamClients.remove(it)
            it.close()
            L.i(TAG, "浏览器观看者断开（剩 ${streamClients.size} 个）")
        }
    }

    // ══════════ 聊天 ══════════

    private fun handleChatSse(socket: Socket, ip: String) {
        val out = BufferedOutputStream(socket.getOutputStream())
        out.write(
            buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/event-stream\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: keep-alive\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("\r\n")
            }.toByteArray(Charsets.US_ASCII)
        )
        // 先发一次当前快照
        out.write("data: ${recentChatJson()}\n\n".toByteArray(Charsets.UTF_8))
        out.flush()
        // 之后每秒推一次；浏览器断开时 write 会抛异常，自然退出
        try {
            while (running) {
                Thread.sleep(1_000)
                out.write("data: ${recentChatJson()}\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }
        } catch (e: Throwable) {
            // 断开
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun handleChatSend(socket: Socket, body: String, query: Map<String, String>) {
        val nickname = query["n"]?.take(24)?.ifBlank { "浏览器观众" } ?: "浏览器观众"
        val text = extractJsonString(body, "text")
        if (text.isNullOrBlank() || text.length > 200) {
            sendJson(socket, 400, """{"ok":false,"error":"invalid_text"}""")
            return
        }
        onChatFromBrowser(nickname, text)
        sendJson(socket, 200, """{"ok":true}""")
    }

    // ══════════ HTTP 工具 ══════════

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.endsWith("\r")) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
            prev = b
        }
    }

    private fun readBody(input: InputStream, length: Int): String {
        if (length <= 0) return ""
        val buf = ByteArray(length.coerceAtMost(64 * 1024))
        var read = 0
        while (read < buf.size) {
            val n = input.read(buf, read, buf.size - read)
            if (n < 0) break
            read += n
        }
        return String(buf, 0, read, Charsets.UTF_8)
    }

    private fun sendSimple(socket: Socket, code: Int, message: String) {
        runCatching {
            val body = message.toByteArray(Charsets.UTF_8)
            val head = buildString {
                append("HTTP/1.1 $code ${httpReason(code)}\r\n")
                append("Content-Type: text/plain; charset=utf-8\r\n")
                append("Content-Length: ${body.size}\r\n")
                append("Connection: close\r\n\r\n")
            }
            val out = BufferedOutputStream(socket.getOutputStream())
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.write(body)
            out.flush()
        }
        runCatching { socket.close() }
    }

    private fun sendJson(socket: Socket, code: Int, json: String) {
        runCatching {
            val body = json.toByteArray(Charsets.UTF_8)
            val head = buildString {
                append("HTTP/1.1 $code ${httpReason(code)}\r\n")
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ${body.size}\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Connection: close\r\n\r\n")
            }
            val out = BufferedOutputStream(socket.getOutputStream())
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.write(body)
            out.flush()
        }
        runCatching { socket.close() }
    }

    private fun sendHtml(socket: Socket, html: String) {
        runCatching {
            val body = html.toByteArray(Charsets.UTF_8)
            val head = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/html; charset=utf-8\r\n")
                append("Content-Length: ${body.size}\r\n")
                append("Cache-Control: no-store\r\n")
                append("X-Content-Type-Options: nosniff\r\n")
                append("Connection: close\r\n\r\n")
            }
            val out = BufferedOutputStream(socket.getOutputStream())
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.write(body)
            out.flush()
        }
        runCatching { socket.close() }
    }

    private fun httpReason(code: Int): String = when (code) {
        200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"
        404 -> "Not Found"; 429 -> "Too Many Requests"; 503 -> "Service Unavailable"
        else -> "OK"
    }

    private fun parseQuery(q: String): Map<String, String> {
        if (q.isBlank()) return emptyMap()
        return q.split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null
            else it.substring(0, i) to urlDecode(it.substring(i + 1))
        }.toMap()
    }

    private fun urlDecode(s: String): String = try {
        java.net.URLDecoder.decode(s, "UTF-8")
    } catch (e: Throwable) {
        s
    }

    /** 极简 JSON 字符串提取（避免引入完整 JSON 解析器到服务端路径）。 */
    private fun extractJsonString(json: String, key: String): String? {
        val marker = "\"$key\""
        val idx = json.indexOf(marker)
        if (idx < 0) return null
        val colon = json.indexOf(':', idx + marker.length)
        if (colon < 0) return null
        val start = json.indexOf('"', colon + 1)
        if (start < 0) return null
        val sb = StringBuilder()
        var i = start + 1
        while (i < json.length) {
            val c = json[i]
            when {
                c == '\\' && i + 1 < json.length -> {
                    when (val n = json[i + 1]) {
                        '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'u' -> {
                            if (i + 5 < json.length) {
                                val hex = json.substring(i + 2, i + 6)
                                hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                                i += 4
                            }
                        }
                        else -> sb.append(n)
                    }
                    i += 2
                }
                c == '"' -> return sb.toString()
                else -> { sb.append(c); i++ }
            }
        }
        return null
    }

    fun stop() {
        running = false
        streamClients.forEach { it.close() }
        streamClients.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
        L.i(TAG, "浏览器模式已停止（累计发送 ${totalBytesSent.get()} 字节）")
    }

    companion object {
        private const val TAG = "BrowserStream"
        private const val MAX_CONNECTIONS_PER_IP = 3

        /**
         * 播放页。**单文件**，不引用任何 CDN——局域网可能完全没有外网。
         *
         * 用 MSE 而不是 `<video src>`：MSE 能 appendBuffer 边收边播，
         * `<video src>` 会等整个文件（我们是无限长的流）。
         *
         * 延迟控制：`SourceBuffer.mode = "segments"`，并且**只保留最后 ~2 秒缓冲**
         * （remove 掉旧的），否则浏览器会越播越落后——这是直播 fMP4 的关键技巧。
         */
        val PLAYER_HTML: String = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#0E1014">
<title>LoCoView</title>
<style>
  :root{
    --bg:#0E1014; --surface:#171A20; --high:#1D2128;
    --text:#E8EBEF; --muted:#A8B0BC; --faint:#78818F;
    --accent:#E0A34D; --live:#E5484D; --hairline:#262B33;
  }
  *{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
  html,body{margin:0;height:100%;background:var(--bg);color:var(--text);
    font-family:system-ui,-apple-system,"PingFang SC","Noto Sans CJK SC",sans-serif;overflow:hidden}
  #stage{position:fixed;inset:0;display:flex;align-items:center;justify-content:center;background:#000}
  video{width:100%;height:100%;object-fit:contain;display:block;background:#000}
  #topbar{position:fixed;top:0;left:0;right:0;padding:calc(env(safe-area-inset-top) + 12px) 16px 12px;
    display:flex;align-items:center;gap:10px;
    background:linear-gradient(180deg,rgba(0,0,0,.72),rgba(0,0,0,0));
    transition:opacity .24s ease;z-index:10}
  #topbar.hide{opacity:0;pointer-events:none}
  #roomname{font-size:15px;font-weight:500;flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
  #meta{font-size:12px;color:var(--muted);display:flex;align-items:center;gap:8px}
  .dot{width:7px;height:7px;border-radius:50%;background:var(--live);animation:breath 2.4s ease-in-out infinite}
  @keyframes breath{0%,100%{opacity:1}50%{opacity:.35}}
  #chat{position:fixed;left:0;bottom:0;width:min(56%,520px);padding:12px 16px calc(env(safe-area-inset-bottom) + 84px);
    display:flex;flex-direction:column;gap:6px;pointer-events:none;z-index:5}
  .msg{background:rgba(16,19,23,.80);backdrop-filter:blur(6px);border-radius:14px;
    padding:7px 11px;font-size:13px;line-height:1.45;max-width:100%;
    animation:slidein .24s cubic-bezier(.2,0,0,1);word-break:break-word}
  .msg .who{color:var(--accent);font-size:11.5px;margin-right:6px}
  @keyframes slidein{from{opacity:0;transform:translateY(8px)}to{opacity:1;transform:none}}
  #composer{position:fixed;left:0;right:0;bottom:0;padding:10px 16px calc(env(safe-area-inset-bottom) + 10px);
    display:flex;gap:8px;background:linear-gradient(0deg,rgba(0,0,0,.72),rgba(0,0,0,0));z-index:10}
  #input{flex:1;background:var(--surface);border:.5px solid var(--hairline);border-radius:22px;
    color:var(--text);padding:11px 16px;font-size:14px;outline:none}
  #input::placeholder{color:var(--faint)}
  #send{width:44px;height:44px;border-radius:50%;border:none;background:var(--accent);
    color:#26190A;font-size:18px;font-weight:600;cursor:pointer}
  #send:active{transform:scale(.94)}
  #overlay{position:fixed;inset:0;display:flex;align-items:center;justify-content:center;
    flex-direction:column;gap:14px;background:rgba(14,16,20,.94);z-index:50;text-align:center;padding:32px}
  #overlay h1{font-size:19px;font-weight:500;margin:0}
  #overlay p{font-size:13.5px;color:var(--muted);margin:0;line-height:1.6;max-width:320px}
  .spinner{width:26px;height:26px;border:2.5px solid var(--hairline);border-top-color:var(--accent);
    border-radius:50%;animation:spin .8s linear infinite}
  @keyframes spin{to{transform:rotate(360deg)}}
  .hidden{display:none!important}
</style>
</head>
<body>
<div id="stage"><video id="v" playsinline muted autoplay></video></div>

<div id="topbar">
  <div class="dot" id="livedot"></div>
  <div id="roomname">正在连接…</div>
  <div id="meta"></div>
</div>

<div id="chat"></div>

<div id="composer">
  <input id="input" placeholder="说点什么…" maxlength="200" autocomplete="off">
  <button id="send">↑</button>
</div>

<div id="overlay">
  <div class="spinner"></div>
  <h1>正在连接放映厅</h1>
  <p id="hint">等待共享者开始共享…</p>
</div>

<script>
(function(){
  'use strict';
  var TOKEN = new URLSearchParams(location.search).get('t') || '';
  var NICK = new URLSearchParams(location.search).get('n') || '浏览器观众';
  var video = document.getElementById('v');
  var overlay = document.getElementById('overlay');
  var hint = document.getElementById('hint');
  var chatBox = document.getElementById('chat');
  var topbar = document.getElementById('topbar');
  var roomname = document.getElementById('roomname');
  var meta = document.getElementById('meta');

  var ms = null, sb = null, queue = [], appending = false;
  var started = false;
  var lastChatKey = '';

  if (!('MediaSource' in window)) {
    hint.textContent = '这个浏览器不支持 MSE（MediaSource），请用 Chrome / Edge / Safari 的较新版本。';
    document.querySelector('.spinner').classList.add('hidden');
    return;
  }

  // ── 播放 ────────────────────────────────────────────
  // 从 fMP4 初始化段里读 avcC，拼出真实的 codec 字符串。
  // 写死 "avc1.42E01F"（Baseline 3.1）会在 1080p（Level 4.x）时
  // 被 Chrome 的 MSE 拒绝或拒绝追加，表现为画面一直黑。
  function codecString(buf){
    var u = new Uint8Array(buf);
    for (var i = 0; i + 8 < u.length; i++) {
      if (u[i] === 0x61 && u[i+1] === 0x76 && u[i+2] === 0x63 && u[i+3] === 0x43) { // 'avcC'
        var hex = function(n){ return ('0' + n.toString(16)).slice(-2); };
        return 'avc1.' + hex(u[i+5]) + hex(u[i+6]) + hex(u[i+7]);
      }
    }
    return 'avc1.42E01F';
  }

  function startPlayback(){
    if (started) return;
    started = true;
    fetchInitBuffer().then(function(init){
      var codec = codecString(init);
      ms = new MediaSource();
      video.src = URL.createObjectURL(ms);
      ms.addEventListener('sourceopen', function(){
        try {
          sb = ms.addSourceBuffer('video/mp4; codecs="' + codec + '"');
          sb.mode = 'segments';
          sb.addEventListener('updateend', function(){
            appending = false;
            // 关键：只保留最后 ~2.5 秒，否则缓冲越积越多、延迟越来越大
            trimBuffer();
            flush();
          });
          queue.push(new Uint8Array(init));
          flush();
          fetchLive();
        } catch(e){ onFatal(e); }
      }, {once:true});
    }).catch(onFatal);
  }

  function trimBuffer(){
    if (!sb || !video.buffered.length) return;
    var start = video.buffered.start(0);
    var end = video.buffered.end(video.buffered.length - 1);
    if (end - start > 2.5 && !appending) {
      try { sb.remove(start, end - 2.0); } catch(e){}
    }
    // 让播放头贴近直播边缘（落后太多就跳过去）
    if (end - video.currentTime > 1.2) {
      video.currentTime = end - 0.35;
    }
  }

  function fetchInitBuffer(){
    return fetch('/stream/init.mp4?t=' + encodeURIComponent(TOKEN))
      .then(function(r){
        if (!r.ok) throw new Error('init ' + r.status);
        return r.arrayBuffer();
      });
  }

  function fetchLive(){
    fetch('/stream/live.mp4?t=' + encodeURIComponent(TOKEN))
      .then(function(r){
        if (!r.ok) throw new Error('live ' + r.status);
        overlay.classList.add('hidden');
        var reader = r.body.getReader();
        function pump(){
          reader.read().then(function(res){
            if (res.done) { onFatal(new Error('stream ended')); return; }
            queue.push(res.value);
            if (queue.length > 240) queue.shift();  // 防止堆积拖慢
            flush();
            pump();
          }).catch(onFatal);
        }
        pump();
      })
      .catch(onFatal);
  }

  function flush(){
    if (appending || !sb || !queue.length || sb.updating) return;
    appending = true;
    try {
      sb.appendBuffer(queue.shift());
    } catch(e){
      appending = false;
      if (e.name === 'QuotaExceededError') { queue.shift(); }
    }
  }

  function onFatal(e){
    console.warn(e);
    overlay.classList.remove('hidden');
    document.querySelector('.spinner').classList.add('hidden');
    hint.textContent = '连接已断开。刷新页面可重新连上。';
  }

  // ── 房间信息与自动开始 ───────────────────────────────
  function pollRoom(){
    fetch('/api/room?t=' + encodeURIComponent(TOKEN))
      .then(function(r){ return r.json(); })
      .then(function(info){
        roomname.textContent = info.name || '放映厅';
        meta.textContent = (info.members || 0) + ' 人在线' + (info.quality ? ' · ' + info.quality : '');
        if (info.sharing && !started) startPlayback();
        if (!info.sharing && !started) {
          overlay.classList.remove('hidden');
          hint.textContent = '共享者还没有开始共享，稍等一下…';
        }
      })
      .catch(function(){});
  }
  pollRoom();
  setInterval(pollRoom, 3000);

  // ── 聊天 ────────────────────────────────────────────
  function renderChat(list){
    var key = list.map(function(m){ return m.id; }).join('|');
    if (key === lastChatKey) return;
    lastChatKey = key;
    chatBox.innerHTML = '';
    list.slice(-4).forEach(function(m){
      var d = document.createElement('div');
      d.className = 'msg';
      var who = document.createElement('span');
      who.className = 'who';
      who.textContent = (m.avatar || '') + ' ' + (m.nick || '');
      var txt = document.createElement('span');
      txt.textContent = m.text || '';
      d.appendChild(who); d.appendChild(txt);
      chatBox.appendChild(d);
    });
  }
  if (window.EventSource) {
    var es = new EventSource('/api/chat?t=' + encodeURIComponent(TOKEN));
    es.onmessage = function(ev){
      try { renderChat(JSON.parse(ev.data) || []); } catch(e){}
    };
  }

  var input = document.getElementById('input');
  var send = document.getElementById('send');
  function doSend(){
    var text = input.value.trim();
    if (!text) return;
    input.value = '';
    fetch('/api/chat/send?t=' + encodeURIComponent(TOKEN) + '&n=' + encodeURIComponent(NICK), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ text: text })
    }).catch(function(){});
  }
  send.addEventListener('click', doSend);
  input.addEventListener('keydown', function(e){ if (e.key === 'Enter') doSend(); });

  // ── 点击画面：切换控制层 ──────────────────────────────
  var hideTimer = null;
  document.getElementById('stage').addEventListener('click', function(){
    topbar.classList.remove('hide');
    if (hideTimer) clearTimeout(hideTimer);
    hideTimer = setTimeout(function(){ topbar.classList.add('hide'); }, 3000);
  });
})();
</script>
</body>
</html>
""".trimIndent()
    }
}
