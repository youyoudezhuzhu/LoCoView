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

    @Test
    fun `RoomScanner 真实 UDP 收发门户节点公告、BYE 立即摘除与 QUERY 回调`() = kotlinx.coroutines.runBlocking {
        // 先找两个空闲端口，避免与宿主机端口冲突
        val portV4 = java.net.DatagramSocket(0).use { it.localPort }
        val portV6 = java.net.DatagramSocket(0).use { it.localPort }
        val scope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
        )
        val scanner = RoomScanner(scope, context = null, port = portV4, portV6 = portV6)
        val querySeen = java.util.concurrent.CountDownLatch(1)
        scanner.onQuery = { querySeen.countDown() }
        scanner.start()
        try {
            // 等待监听协程绑定完成
            var waited = 0
            while (!scanner.status.value.running && waited < 40) {
                kotlinx.coroutines.delay(50)
                waited++
            }
            assertTrue(scanner.status.value.running, "RoomScanner 应成功绑定测试端口")

            val sender = java.net.DatagramSocket()
            sender.use { sock ->
                val loop = java.net.InetAddress.getByName("127.0.0.1")
                val peerA = PortalPeer("peer-a", "192.168.1.50", 45763)
                val peerB = PortalPeer("peer-b", "", 45763) // 空地址应由来源 IP 127.0.0.1 兜底

                val pktA = RoomBeacon.encodePortal(RoomBeacon.TYPE_PORTAL_ANNOUNCE, peerA)
                val pktB = RoomBeacon.encodePortal(RoomBeacon.TYPE_PORTAL_ANNOUNCE, peerB)
                sock.send(java.net.DatagramPacket(pktA, pktA.size, loop, portV4))
                sock.send(java.net.DatagramPacket(pktB, pktB.size, loop, portV4))

                val deadline = System.currentTimeMillis() + 2_000L
                while (scanner.portalPeers.value.size < 2 && System.currentTimeMillis() < deadline) {
                    kotlinx.coroutines.delay(30)
                }
                val peers = scanner.portalPeers.value
                assertEquals(2, peers.size, "应发现 2 个门户节点: $peers")
                assertEquals("192.168.1.50", peers.first { it.nodeId == "peer-a" }.hostAddress)
                assertEquals("127.0.0.1", peers.first { it.nodeId == "peer-b" }.hostAddress)

                // 发送 TYPE_PORTAL_BYE 应立刻摘除 peer-a
                val byeA = RoomBeacon.encodePortal(RoomBeacon.TYPE_PORTAL_BYE, peerA)
                sock.send(java.net.DatagramPacket(byeA, byeA.size, loop, portV4))
                val byeDeadline = System.currentTimeMillis() + 2_000L
                while (scanner.portalPeers.value.any { it.nodeId == "peer-a" } && System.currentTimeMillis() < byeDeadline) {
                    kotlinx.coroutines.delay(30)
                }
                assertFalse(scanner.portalPeers.value.any { it.nodeId == "peer-a" }, "收到 BYE 后应立即移除 peer-a")
                assertEquals(1, scanner.portalPeers.value.size)

                // 发送 TYPE_QUERY 应触发 onQuery 回调
                val q = RoomBeacon.encode(RoomBeacon.TYPE_QUERY, null)
                sock.send(java.net.DatagramPacket(q, q.size, loop, portV4))
                assertTrue(querySeen.await(2, java.util.concurrent.TimeUnit.SECONDS), "收到 TYPE_QUERY 应触发 onQuery")
            }
        } finally {
            scanner.stop()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }
}
