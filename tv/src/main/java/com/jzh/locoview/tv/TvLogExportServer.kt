package com.jzh.locoview.tv

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * TV 端临时本地日志导出 HTTP 服务：
 * 仅在打开「扫码导出日志」弹窗时启动，关闭弹窗立即释放端口，零常驻开销。
 * 手机与 TV 在同一局域网下，扫码即可直接下载纯文本诊断日志。
 */
internal class TvLogExportServer(
    private val hostIp: String,
    private val reportProvider: () -> String,
) {
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    @Volatile private var running = false

    val url: String?
        get() {
            val port = serverSocket?.localPort ?: return null
            if (port <= 0) return null
            return "http://$hostIp:$port/locoview-tv-diag.txt"
        }

    fun start(): String {
        stop()
        val ss = ServerSocket(0)
        serverSocket = ss
        running = true
        executor.execute {
            while (running && !ss.isClosed) {
                val client = try {
                    ss.accept()
                } catch (_: Throwable) {
                    break
                }
                executor.execute { handleClient(client) }
            }
        }
        return "http://$hostIp:${ss.localPort}/locoview-tv-diag.txt"
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = 3_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII))
                // 读完请求头即可，避免浏览器复用连接卡住
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val body = reportProvider().toByteArray(StandardCharsets.UTF_8)
                val headers = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: text/plain; charset=utf-8\r\n")
                    append("Content-Disposition: attachment; filename=\"locoview-tv-diag.txt\"\r\n")
                    append("Content-Length: ${body.size}\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(StandardCharsets.US_ASCII)
                sock.getOutputStream().apply {
                    write(headers)
                    write(body)
                    flush()
                }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    companion object {
        fun generateQrBitmap(content: String, sizePx: Int = 480): Bitmap? = runCatching {
            val hints = mapOf(EncodeHintType.MARGIN to 1)
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            for (y in 0 until sizePx) {
                for (x in 0 until sizePx) {
                    bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
            bmp
        }.getOrNull()
    }
}
