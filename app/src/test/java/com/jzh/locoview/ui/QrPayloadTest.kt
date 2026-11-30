package com.jzh.locoview.ui

import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QrPayloadTest {

    private fun summary(
        host: String = "192.168.1.23",
        port: Int = 8899,
        roomId: String = "room-1",
        name: String = "今晚放映室",
        hasPassword: Boolean = false,
    ) = RoomSummary(
        roomId = roomId,
        name = name,
        hostId = UserId("host-1"),
        hostNickname = "房主",
        hostAvatar = "🐰",
        memberCount = 2,
        maxMembers = 8,
        hasPassword = hasPassword,
        sharing = SharingState(),
        hostAddress = host,
        controlPort = port,
        mediaPort = port + 1,
    )

    @Test
    fun roundTripPreservesRoom() {
        val encoded = QrPayload.encode(summary(name = "周末 & 电影 🍿"))
        val decoded = assertNotNull(QrPayload.decode(encoded))
        assertEquals("192.168.1.23", decoded.host)
        assertEquals(8899, decoded.port)
        assertEquals("room-1", decoded.roomId)
        assertEquals("周末 & 电影 🍿", decoded.name)
        assertFalse(decoded.hasPassword)
    }

    @Test
    fun passwordIsNeverEncoded() {
        val encoded = QrPayload.encode(summary(hasPassword = true))
        assertTrue(encoded.contains("lock=1"))
        assertFalse(encoded.contains("password", ignoreCase = true))
        assertFalse(encoded.contains("pw=", ignoreCase = true))
        assertTrue(assertNotNull(QrPayload.decode(encoded)).hasPassword)
    }

    @Test
    fun ipv6HostRoundTrips() {
        val decoded = assertNotNull(
            QrPayload.decode(QrPayload.encode(summary(host = "fd00::1")))
        )
        assertEquals("fd00::1", decoded.host)
        assertEquals("[fd00::1]:8899", decoded.addressLabel)
    }

    @Test
    fun rejectsForeignSchemeAndHost() {
        assertNull(QrPayload.decode("https://example.com/join?h=1.2.3.4&p=8899"))
        assertNull(QrPayload.decode("locoview://other?h=1.2.3.4&p=8899"))
        assertNull(QrPayload.decode("just some text"))
    }

    @Test
    fun rejectsMissingHostOrInvalidPort() {
        assertNull(QrPayload.decode("locoview://join?p=8899"))
        assertNull(QrPayload.decode("locoview://join?h=1.2.3.4"))
        assertNull(QrPayload.decode("locoview://join?h=1.2.3.4&p=0"))
        assertNull(QrPayload.decode("locoview://join?h=1.2.3.4&p=70000"))
        assertNull(QrPayload.decode("locoview://join?h=1.2.3.4&p=abc"))
    }

    @Test
    fun toleratesUnknownParameters() {
        val decoded = assertNotNull(
            QrPayload.decode("locoview://join?h=10.0.0.8&p=9000&x=1&n=Room")
        )
        assertEquals("10.0.0.8", decoded.host)
        assertEquals(9000, decoded.port)
        assertEquals("Room", decoded.name)
    }
}
