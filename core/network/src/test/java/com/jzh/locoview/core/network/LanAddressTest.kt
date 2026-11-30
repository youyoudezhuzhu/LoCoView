package com.jzh.locoview.core.network

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LanAddressTest {

    @Test
    fun formatsIpv4HostPort() {
        assertEquals("192.168.1.10:8899", LanAddress.formatHostPort("192.168.1.10", 8899))
    }

    @Test
    fun bracketsIpv6Host() {
        assertEquals("[fd00::1]:8899", LanAddress.formatHostPort("fd00::1", 8899))
    }

    @Test
    fun doesNotDoubleBracket() {
        assertEquals("[fd00::1]:8899", LanAddress.formatHostPort("[fd00::1]", 8899))
    }

    @Test
    fun sameSubnetUsesSlash24ForIpv4() {
        val a = InetAddress.getByName("192.168.1.10")
        val b = InetAddress.getByName("192.168.1.200")
        val c = InetAddress.getByName("192.168.2.10")
        assertTrue(LanAddress.likelySameSubnet(a, b))
        assertFalse(LanAddress.likelySameSubnet(a, c))
    }

    @Test
    fun ipv6SubnetCheckDoesNotReject() {
        val a = InetAddress.getByName("fd00::1")
        val b = InetAddress.getByName("fd00::2")
        assertTrue(LanAddress.likelySameSubnet(a, b))
    }
}
