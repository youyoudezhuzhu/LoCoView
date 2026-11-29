package com.jzh.locoview.core.network

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * 长度前缀帧编解码。
 *
 * 帧格式（大端）：
 * ```
 * +--------+--------+------------------+
 * | len:4  | type:1 | payload: len-1   |
 * +--------+--------+------------------+
 * ```
 * `len` 是 **type+payload 的总长度**，最小 1。
 *
 * 防御（需求 14"防止异常报文导致内存耗尽"）：
 * - 读到 `len > MAX_FRAME_BYTES` 直接抛异常并断开，不分配内存；
 * - `len <= 0` 视为协议错误；
 * - 读取用 [readNBytes] 循环，避免半包。
 */
object FrameCodec {

    class Frame(val type: Byte, val payload: ByteArray) {
        fun payloadAsString(): String = payload.toString(Charsets.UTF_8)
    }

    class ProtocolViolation(message: String) : java.io.IOException(message)

    fun write(out: OutputStream, type: Byte, payload: ByteArray) {
        val len = payload.size + 1
        if (len > WireProtocol.MAX_FRAME_BYTES) {
            throw ProtocolViolation("帧过大: $len")
        }
        val header = ByteArray(WireProtocol.HEADER_BYTES)
        header[0] = (len ushr 24).toByte()
        header[1] = (len ushr 16).toByte()
        header[2] = (len ushr 8).toByte()
        header[3] = len.toByte()
        header[4] = type
        synchronized(out) {
            out.write(header)
            out.write(payload)
            out.flush()
        }
    }

    fun writeText(out: OutputStream, text: String) =
        write(out, WireProtocol.TYPE_TEXT, text.toByteArray(Charsets.UTF_8))

    /** @return null 表示流正常结束（EOF）。 */
    fun read(input: InputStream): Frame? {
        val header = ByteArray(WireProtocol.HEADER_BYTES)
        if (!readFully(input, header, allowCleanEof = true)) return null
        val len = ((header[0].toInt() and 0xFF) shl 24) or
            ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or
            (header[3].toInt() and 0xFF)
        if (len <= 0) throw ProtocolViolation("非法帧长度: $len")
        if (len > WireProtocol.MAX_FRAME_BYTES) throw ProtocolViolation("帧过大: $len")
        val payload = ByteArray(len - 1)
        if (!readFully(input, payload, allowCleanEof = false)) {
            throw EOFException("帧负载不完整")
        }
        return Frame(header[4], payload)
    }

    private fun readFully(input: InputStream, buf: ByteArray, allowCleanEof: Boolean): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) {
                if (off == 0 && allowCleanEof) return false
                throw EOFException("读取中断: $off/${buf.size}")
            }
            off += n
        }
        return true
    }
}
