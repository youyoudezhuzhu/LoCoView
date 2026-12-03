package com.jzh.locoview.core.network

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * LLMNR 应答报文的逐字节校验。
 *
 * 背景：Windows 浏览器（Edge / Chrome）对单段主机名走系统解析器并触发 LLMNR。
 * 锁定"查询 → 应答"的线上格式，确保去中心化主节点能可靠应答 `locoview`。
 */
class LlmnrAnswerTest {

    private val ip = byteArrayOf(192.toByte(), 168.toByte(), 31, 60)

    private fun short(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun query(name: String, type: Int, id: Int = 0x1234, flags: Int = 0): ByteArray {
        val out = ByteArrayOutputStream(64)
        short(out, id)
        short(out, flags)  // 查询 flags
        short(out, 1)      // QDCOUNT
        short(out, 0)
        short(out, 0)
        short(out, 0)
        name.split('.').filter { it.isNotEmpty() }.forEach { label ->
            out.write(label.length)
            out.write(label.toByteArray(Charsets.UTF_8))
        }
        out.write(0)
        short(out, type)
        short(out, 1)      // IN
        return out.toByteArray()
    }

    private fun u16(data: ByteArray, at: Int): Int =
        ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)

    @Test
    fun `A 查询得到回显 ID 与问题段的 A 记录`() {
        val q = query("locoview", LlmnrAnswer.TYPE_A, id = 0xBEEF)
        val r = LlmnrAnswer.answer(q, q.size, "locoview", ip)
        assertNotNull(r)

        assertEquals(0xBEEF, u16(r, 0))          // ID 与查询一致
        assertEquals(0x8000, u16(r, 2))          // QR=1，无错误
        assertEquals(1, u16(r, 4))               // QDCOUNT
        assertEquals(1, u16(r, 6))               // ANCOUNT

        val qName = LlmnrAnswer.readName(r, r.size, 12)
        assertNotNull(qName)
        assertEquals("locoview", qName.first)
        assertEquals(LlmnrAnswer.TYPE_A, u16(r, qName.second))

        // 答案段
        var at = qName.second + 4
        val aName = LlmnrAnswer.readName(r, r.size, at)
        assertNotNull(aName)
        assertEquals("locoview", aName.first)
        at = aName.second
        assertEquals(LlmnrAnswer.TYPE_A, u16(r, at))
        assertEquals(1, u16(r, at + 2))          // IN
        val ttl = ((r[at + 4].toInt() and 0xFF) shl 24) or
            ((r[at + 5].toInt() and 0xFF) shl 16) or
            ((r[at + 6].toInt() and 0xFF) shl 8) or
            (r[at + 7].toInt() and 0xFF)
        assertEquals(30, ttl)
        assertEquals(4, u16(r, at + 8))
        assertEquals(ip.toList(), r.copyOfRange(at + 10, at + 14).toList())
        assertEquals(at + 14, r.size)
    }

    @Test
    fun `名字比较不区分大小写`() {
        val q = query("LoCoView", LlmnrAnswer.TYPE_A)
        assertNotNull(LlmnrAnswer.answer(q, q.size, "locoview", ip))
    }

    @Test
    fun `ANY 查询也返回 A 记录`() {
        val q = query("locoview", LlmnrAnswer.TYPE_ANY)
        assertNotNull(LlmnrAnswer.answer(q, q.size, "locoview", ip))
    }

    @Test
    fun `AAAA 查询不回答`() {
        val q = query("locoview", LlmnrAnswer.TYPE_AAAA)
        assertNull(LlmnrAnswer.answer(q, q.size, "locoview", ip))
    }

    @Test
    fun `别的名字不回答`() {
        val q = query("othername", LlmnrAnswer.TYPE_A)
        assertNull(LlmnrAnswer.answer(q, q.size, "locoview", ip))
    }

    @Test
    fun `带后缀的名字不算单段名字`() {
        val q = query("locoview.local", LlmnrAnswer.TYPE_A)
        assertNull(LlmnrAnswer.answer(q, q.size, "locoview", ip))
    }

    @Test
    fun `响应报文与截断查询不会再回答`() {
        val q = query("locoview", LlmnrAnswer.TYPE_A)
        val r = LlmnrAnswer.answer(q, q.size, "locoview", ip)
        assertNotNull(r)
        assertNull(LlmnrAnswer.answer(r, r.size, "locoview", ip))

        val truncated = query("locoview", LlmnrAnswer.TYPE_A, flags = 0x0200)
        assertNull(LlmnrAnswer.answer(truncated, truncated.size, "locoview", ip))
    }

    @Test
    fun `畸形报文不崩也不回答`() {
        assertNull(LlmnrAnswer.answer(ByteArray(0), 0, "locoview", ip))
        assertNull(LlmnrAnswer.answer(ByteArray(5), 5, "locoview", ip))
        val q = query("locoview", LlmnrAnswer.TYPE_A)
        // 名字被截断
        assertNull(LlmnrAnswer.answer(q, 14, "locoview", ip))
        // 非 4 字节地址
        assertNull(LlmnrAnswer.answer(q, q.size, "locoview", byteArrayOf(1, 2, 3)))
    }
}
