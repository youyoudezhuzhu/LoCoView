package com.jzh.locoview.core.network

import java.io.ByteArrayOutputStream

/**
 * LLMNR（RFC 4795）查询应答的纯逻辑部分。
 *
 * 只做"收到查询 → 判断是不是问自己 → 生成响应报文"，不碰 socket，
 * 因此可以在 JVM 单测里逐字节校验；Android 侧由 `LlmnrPortalResponder` 收发包。
 *
 * 报文格式与 DNS 相同：12 字节头 + 问题段 + 答案段。
 * 响应必须**回显查询 ID 与问题段**，Windows 才会接受。
 */
object LlmnrAnswer {

    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val TYPE_ANY = 255
    private const val CLASS_IN = 1

    /**
     * 解析查询并生成响应。
     *
     * @param name 本机发布的名字（单段，例如 `locoview`）
     * @param ipv4 本机 IPv4 地址的 4 个字节
     * @return 响应报文；不是问本机、不是 A 查询或报文畸形时返回 null
     */
    fun answer(query: ByteArray, length: Int, name: String, ipv4: ByteArray): ByteArray? {
        if (length < 12 || ipv4.size != 4) return null
        val flags = u16(query, 2)
        // QR=1 是响应，TC=1 是截断报文；只处理完整查询
        if (flags and 0x8200 != 0) return null
        if (u16(query, 4) < 1) return null

        val parsed = readName(query, length, 12) ?: return null
        val nameEnd = parsed.second
        if (nameEnd + 4 > length) return null
        val qType = u16(query, nameEnd)
        val questionEnd = nameEnd + 4
        if (!parsed.first.trimEnd('.').equals(name, ignoreCase = true)) return null
        // IPv4 门户：A / ANY 才回答，AAAA 不回（没有 IPv6 地址可给）
        if (qType != TYPE_A && qType != TYPE_ANY) return null

        val out = ByteArrayOutputStream(64)
        writeShort(out, u16(query, 0))   // ID：必须与查询一致
        writeShort(out, 0x8000)          // QR=1、标准查询、无错误码
        writeShort(out, 1)               // QDCOUNT
        writeShort(out, 1)               // ANCOUNT
        writeShort(out, 0)               // NSCOUNT
        writeShort(out, 0)               // ARCOUNT
        out.write(query, 12, questionEnd - 12) // 回显问题段
        out.write(query, 12, nameEnd - 12)     // 答案用同一个名字
        writeShort(out, TYPE_A)
        writeShort(out, CLASS_IN)
        writeInt(out, 30)                // TTL 秒
        writeShort(out, 4)
        out.write(ipv4)
        return out.toByteArray()
    }

    /** 解析名字，返回 (名字, 名字结束后的偏移)；支持压缩指针。 */
    fun readName(data: ByteArray, len: Int, start: Int): Pair<String, Int>? {
        val labels = ArrayList<String>(2)
        var i = start
        var next = -1
        var guard = 0
        while (i in 0 until len && guard++ < 128) {
            val n = data[i].toInt() and 0xFF
            if (n == 0) {
                i++
                return labels.joinToString(".") to (if (next >= 0) next else i)
            }
            if (n and 0xC0 == 0xC0) {
                if (i + 1 >= len) return null
                val ptr = ((n and 0x3F) shl 8) or (data[i + 1].toInt() and 0xFF)
                if (next < 0) next = i + 2
                i = ptr
                continue
            }
            if (i + 1 + n > len) return null
            labels.add(String(data, i + 1, n, Charsets.UTF_8))
            i += 1 + n
        }
        return null
    }

    private fun u16(data: ByteArray, at: Int): Int =
        ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)

    private fun writeShort(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeInt(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }
}
