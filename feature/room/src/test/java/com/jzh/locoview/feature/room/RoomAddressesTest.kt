package com.jzh.locoview.feature.room

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RoomAddresses.parse] 的边界用例。
 *
 * 这些用例存在的理由：手动输入 IP 是**发现失败后的唯一兜底路径**（需求 §5），
 * 而这一屏的失败模式几乎全是"输入格式不对"。如果解析器在边界上出错，
 * 用户会看到"连接失败"而不是"你少写了端口"，兜底路径就等于没有。
 */
class RoomAddressesTest {

    @Test
    fun `IPv4 带端口正常解析`() {
        val result = RoomAddresses.parse("192.168.1.20:8888")
        assertEquals(AddressParseResult.Valid(RoomAddress("192.168.1.20", 8888)), result)
    }

    @Test
    fun `方括号 IPv6 正常解析`() {
        val result = RoomAddresses.parse("[fe80::1]:8888")
        assertEquals(AddressParseResult.Valid(RoomAddress("fe80::1", 8888)), result)
    }

    @Test
    fun `完整 IPv6 正常解析`() {
        val raw = "[2001:db8::8a2e:370:7334]:47810"
        val result = RoomAddresses.parse(raw)
        assertTrue(result is AddressParseResult.Valid)
        assertEquals("2001:db8::8a2e:370:7334", (result as AddressParseResult.Valid).address.host)
        assertEquals(47810, result.address.port)
    }

    @Test
    fun `主机名也接受`() {
        // 局域网里存在 `nas.local` 这类 mDNS 名，不能只认 IP 字面量
        val result = RoomAddresses.parse("nas.local:9000")
        assertEquals(AddressParseResult.Valid(RoomAddress("nas.local", 9000)), result)
    }

    @Test
    fun `首尾空白被裁掉`() {
        val result = RoomAddresses.parse("  192.168.1.20:8888  ")
        assertEquals(AddressParseResult.Valid(RoomAddress("192.168.1.20", 8888)), result)
    }

    @Test
    fun `空输入`() {
        assertEquals(AddressParseResult.Empty, RoomAddresses.parse(""))
        assertEquals(AddressParseResult.Empty, RoomAddresses.parse("   "))
    }

    @Test
    fun `缺端口`() {
        assertEquals(AddressParseResult.MissingPort, RoomAddresses.parse("192.168.1.20"))
    }

    @Test
    fun `端口非数字`() {
        assertEquals(AddressParseResult.BadPort, RoomAddresses.parse("192.168.1.20:abc"))
    }

    @Test
    fun `端口越界`() {
        assertEquals(AddressParseResult.BadPort, RoomAddresses.parse("192.168.1.20:0"))
        assertEquals(AddressParseResult.BadPort, RoomAddresses.parse("192.168.1.20:65536"))
        assertEquals(AddressParseResult.BadPort, RoomAddresses.parse("192.168.1.20:-1"))
    }

    @Test
    fun `端口边界值可用`() {
        assertEquals(
            AddressParseResult.Valid(RoomAddress("10.0.0.1", 1)),
            RoomAddresses.parse("10.0.0.1:1"),
        )
        assertEquals(
            AddressParseResult.Valid(RoomAddress("10.0.0.1", 65535)),
            RoomAddresses.parse("10.0.0.1:65535"),
        )
    }

    @Test
    fun `裸 IPv6 被判定为缺方括号`() {
        // 这是最常见的错法：用户从系统设置里直接抄了 fe80::1:8888
        assertEquals(AddressParseResult.BadIpv6, RoomAddresses.parse("fe80::1:8888"))
    }

    @Test
    fun `方括号未闭合`() {
        assertEquals(AddressParseResult.BadIpv6, RoomAddresses.parse("[fe80::1:8888"))
        assertEquals(AddressParseResult.BadIpv6, RoomAddresses.parse("[]:8888"))
    }

    @Test
    fun `主机部分含空格视为非法`() {
        assertEquals(AddressParseResult.BadHost, RoomAddresses.parse("192.168 .1.20:8888"))
    }

    @Test
    fun `主机为空`() {
        assertEquals(AddressParseResult.Empty, RoomAddresses.parse(":8888"))
    }

    @Test
    fun `display 对 IPv6 补方括号`() {
        assertEquals("[fe80::1]:8888", RoomAddress("fe80::1", 8888).display)
        assertEquals("192.168.1.20:8888", RoomAddress("192.168.1.20", 8888).display)
    }

    @Test
    fun `display 结果可以再被 parse 回来`() {
        // 最近使用列表会把这个字符串回填进输入框，往返必须稳定
        val address = RoomAddress("fe80::1", 8888)
        assertEquals(AddressParseResult.Valid(address), RoomAddresses.parse(address.display))
    }
}

/**
 * 密码规则必须与 [com.jzh.locoview.room.membership.PasswordGate] 一致。
 *
 * 这里直接引用它的常量，所以规则改了两边一起动；如果哪天有人只改了 UI 的
 * 数字，这组用例会在边界上红。
 */
class PasswordProblemTest {

    @Test
    fun `空密码按太短处理`() {
        // passwordProblem 只回答"这串字符串是否符合规则"；"开关刚打开、还没输入时
        // 不要立刻飘红"是界面层的关切，由 CreateRoomForm 里的 visibleProblem 处理。
        assertEquals(PasswordProblem.TooShort, passwordProblem(""))
    }

    @Test
    fun `少于最短长度`() {
        assertEquals(PasswordProblem.TooShort, passwordProblem("123"))
    }

    @Test
    fun `正好最短长度`() {
        assertNull(passwordProblem("1234"))
    }

    @Test
    fun `正好最长长度`() {
        assertNull(passwordProblem("a".repeat(com.jzh.locoview.room.membership.PasswordGate.MAX_LENGTH)))
    }

    @Test
    fun `超过最长长度`() {
        val tooLong = "a".repeat(com.jzh.locoview.room.membership.PasswordGate.MAX_LENGTH + 1)
        assertEquals(PasswordProblem.TooLong, passwordProblem(tooLong))
    }

    @Test
    fun `包含控制字符`() {
        assertEquals(PasswordProblem.ControlCharacter, passwordProblem("12\n34"))
        assertEquals(PasswordProblem.ControlCharacter, passwordProblem("12\u000034"))
    }

    @Test
    fun `中文密码合法`() {
        // 按字符数算（Kotlin String.length 是 UTF-16 码元，中文 BMP 字符各占 1）
        assertNull(passwordProblem("一起看电影"))
        // 三个字仍然太短——规则是 4 位起，不因为是中文就放水
        assertEquals(PasswordProblem.TooShort, passwordProblem("看电影"))
    }
}
