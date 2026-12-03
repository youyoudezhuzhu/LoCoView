package com.jzh.locoview.room.discovery

import com.jzh.locoview.core.model.PortalPeer
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PortalMeshDiscoveryTest {

    @Test
    fun `RoomBeacon 编解码门户节点公告与下线报文`() {
        val peer = PortalPeer(
            nodeId = "node-alpha",
            hostAddress = "192.168.1.25",
            portalPort = 45763,
            startedAtMs = 123456789L,
        )
        val announceBytes = RoomBeacon.encodePortal(RoomBeacon.TYPE_PORTAL_ANNOUNCE, peer)
        val decodedAnnounce = RoomBeacon.decode(announceBytes, announceBytes.size)
        assertNotNull(decodedAnnounce)
        assertEquals(RoomBeacon.TYPE_PORTAL_ANNOUNCE, decodedAnnounce.type)
        assertNull(decodedAnnounce.summary)
        assertEquals(peer, decodedAnnounce.portal)

        val byeBytes = RoomBeacon.encodePortal(RoomBeacon.TYPE_PORTAL_BYE, peer)
        val decodedBye = RoomBeacon.decode(byeBytes, byeBytes.size)
        assertNotNull(decodedBye)
        assertEquals(RoomBeacon.TYPE_PORTAL_BYE, decodedBye.type)
        assertEquals(peer, decodedBye.portal)
    }

    @Test
    fun `RoomBeacon 房间摘要保留门户端口与共享者门户端口`() {
        val summary = RoomSummary(
            roomId = "ABC123",
            name = "客厅放映厅",
            hostId = UserId("host-1"),
            hostNickname = "房主",
            hostAvatar = "🐼",
            memberCount = 2,
            maxMembers = 8,
            hasPassword = false,
            sharing = SharingState(
                active = true,
                sharerId = UserId("member-2"),
                sharerAddress = "192.168.1.33",
                mediaPort = 51000,
                sharerPortalPort = 45763,
            ),
            hostAddress = "192.168.1.20",
            controlPort = 47800,
            mediaPort = 0,
            portalPort = 45763,
        )
        val raw = RoomBeacon.encode(RoomBeacon.TYPE_ANNOUNCE, summary)
        val decoded = RoomBeacon.decode(raw, raw.size)
        assertNotNull(decoded)
        assertEquals(RoomBeacon.TYPE_ANNOUNCE, decoded.type)
        assertNull(decoded.portal)
        assertEquals(45763, decoded.summary?.portalPort)
        assertEquals(45763, decoded.summary?.sharing?.sharerPortalPort)
        assertEquals("192.168.1.33", decoded.summary?.sharing?.sharerAddress)
    }

    @Test
    fun `PortalLeaderElection 确定性选主、优先默认端口并在主节点下线后自动切换`() {
        val nodeA = PortalPeer("aaa-node", "192.168.1.10", 45763)
        val nodeB = PortalPeer("bbb-node", "192.168.1.11", 45763)
        val nodeFallbackPort = PortalPeer("000-node", "192.168.1.12", 52100)
        val invalidNode = PortalPeer("000-invalid", "", 45763)

        // 无论输入顺序如何，优先默认端口 45763 且 nodeId 最小者当选
        val elected1 = PortalLeaderElection.electLeader(listOf(nodeB, nodeFallbackPort, nodeA, invalidNode), 45763)
        val elected2 = PortalLeaderElection.electLeader(listOf(nodeA, nodeB, nodeFallbackPort), 45763)
        assertEquals(nodeA.nodeId, elected1?.nodeId)
        assertEquals(elected1, elected2)

        assertTrue(PortalLeaderElection.isLeader(nodeA, listOf(nodeA, nodeB, nodeFallbackPort), 45763))
        assertFalse(PortalLeaderElection.isLeader(nodeB, listOf(nodeA, nodeB, nodeFallbackPort), 45763))

        // nodeA 离线后，nodeB 自动接管 Leader
        assertTrue(PortalLeaderElection.isLeader(nodeB, listOf(nodeFallbackPort), 45763))

        // 所有默认端口节点都离线后，回退到剩余有效节点
        assertEquals(nodeFallbackPort.nodeId, PortalLeaderElection.electLeader(listOf(nodeFallbackPort), 45763)?.nodeId)
    }
}
