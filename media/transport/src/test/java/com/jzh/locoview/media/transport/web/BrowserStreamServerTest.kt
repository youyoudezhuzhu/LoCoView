package com.jzh.locoview.media.transport.web

import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BrowserStreamServerTest {

    private fun server() = BrowserStreamServer(
        port = 0,
        validateTicket = { it == "good" },
        roomInfo = { """{"name":"test"}""" },
        onChatFromBrowser = { _, _ -> },
        recentChatJson = { "[]" },
    )

    private fun readHeaders(socket: Socket): String {
        val out = StringBuilder()
        while (!out.contains("\r\n\r\n")) {
            val b = socket.getInputStream().read()
            if (b < 0) break
            out.append(b.toChar())
        }
        return out.toString()
    }

    @Test
    fun `live stream stays open and receives pushed segments`() {
        val s = server()
        val port = s.start()
        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 3_000
                val req = "GET /stream/live.mp4?t=good HTTP/1.1\r\nHost: localhost\r\n\r\n"
                socket.getOutputStream().write(req.toByteArray())
                socket.getOutputStream().flush()
                val headers = readHeaders(socket)
                assertTrue(headers.startsWith("HTTP/1.1 200"), headers)
                assertTrue(headers.contains("Transfer-Encoding: chunked"), headers)

                // 等待服务端把连接登记为流客户端
                Thread.sleep(200)
                val payload = byteArrayOf(1, 2, 3, 4, 5)
                s.pushVideoSegment(payload)

                val input = socket.getInputStream()
                val sizeLine = StringBuilder()
                while (!sizeLine.endsWith("\r\n")) {
                    val b = input.read()
                    if (b < 0) break
                    sizeLine.append(b.toChar())
                }
                assertEquals("5\r\n", sizeLine.toString())
                val body = ByteArray(5)
                var read = 0
                while (read < 5) {
                    val n = input.read(body, read, 5 - read)
                    if (n < 0) break
                    read += n
                }
                assertTrue(body.contentEquals(payload))
                // 尾部 CRLF
                assertEquals('\r', input.read().toChar())
                assertEquals('\n', input.read().toChar())
            }
        } finally {
            s.stop()
        }
    }

    @Test
    fun `invalid token is rejected`() {
        val s = server()
        val port = s.start()
        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 3_000
                val req = "GET /api/room?t=bad HTTP/1.1\r\nHost: localhost\r\n\r\n"
                socket.getOutputStream().write(req.toByteArray())
                socket.getOutputStream().flush()
                val headers = readHeaders(socket)
                assertTrue(headers.startsWith("HTTP/1.1 403"), headers)
            }
        } finally {
            s.stop()
        }
    }
}
