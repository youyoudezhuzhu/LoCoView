package com.jzh.locoview.web

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 浏览器流写线程与有界队列的单元测试（对应 Issue #1 H1）。
 *
 * 验证慢浏览器阻塞 TCP write 时：
 * 1. enqueue() 立即返回，不卡死调用线程（UDP 接收线程）；
 * 2. 溢出按完整段丢弃最旧段并计数，随后仍输出合法的 HTTP chunked 帧。
 */
class WebStreamClientTest {

    @Test
    fun `慢浏览器阻塞写时 enqueue 不阻塞且按完整段丢最旧`() {
        val writeStarted = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        val captured = ByteArrayOutputStream()
        val slowOut = object : OutputStream() {
            override fun write(b: Int) {
                writeStarted.countDown()
                allowWrite.await(5, TimeUnit.SECONDS)
                synchronized(captured) { captured.write(b) }
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                writeStarted.countDown()
                allowWrite.await(5, TimeUnit.SECONDS)
                synchronized(captured) { captured.write(b, off, len) }
            }
        }

        val dropped = AtomicInteger(0)
        val closedLatch = CountDownLatch(1)
        val client = WebRoomSession.StreamClient(
            socket = Socket(),
            out = slowOut,
            onSegmentDropped = { dropped.incrementAndGet() },
            onClosed = { closedLatch.countDown() },
            queueCapacity = 3,
        )

        try {
            // 第一段进入写线程并卡在 slowOut.write()
            client.enqueue("seg-0".toByteArray())
            assertTrue(writeStarted.await(2, TimeUnit.SECONDS), "写线程应开始写出首段")

            // 连续塞入 20 段：必须立刻返回，不能被慢 socket 阻塞
            val t0 = System.nanoTime()
            for (i in 1..20) {
                client.enqueue("seg-$i".toByteArray())
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue(elapsedMs < 200, "enqueue 不应被阻塞写拖慢（耗时 ${elapsedMs}ms）")
            assertEquals(17, dropped.get(), "容量 3 塞入 20 段应丢弃最旧的 17 段")

            // 放行慢写并等待余下 3 段写完
            allowWrite.countDown()
            val deadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < deadline) {
                val text = synchronized(captured) { captured.toString(Charsets.US_ASCII.name()) }
                if (text.contains("seg-20")) break
                Thread.sleep(10)
            }
            val text = synchronized(captured) { captured.toString(Charsets.US_ASCII.name()) }
            // 首段（已出队阻塞中的 seg-0）+ 队列保留的最新 3 段（seg-18, seg-19, seg-20），均为完整 chunked 帧
            assertTrue(text.contains("5\r\nseg-0\r\n"), "首段应完整写出: $text")
            assertTrue(text.contains("6\r\nseg-18\r\n"), "应保留最新段 seg-18: $text")
            assertTrue(text.contains("6\r\nseg-19\r\n"), "应保留最新段 seg-19: $text")
            assertTrue(text.contains("6\r\nseg-20\r\n"), "应保留最新段 seg-20: $text")
            assertTrue(!text.contains("seg-1\r\n"), "最旧溢出段 seg-1 应已丢弃")
        } finally {
            allowWrite.countDown()
            client.close()
            assertTrue(closedLatch.await(2, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `BufferedOutputStream 阻塞写时 close 不会死锁`() {
        val writeStarted = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        val blockingRaw = object : OutputStream() {
            override fun write(b: Int) {
                writeStarted.countDown()
                allowWrite.await(5, TimeUnit.SECONDS)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                writeStarted.countDown()
                allowWrite.await(5, TimeUnit.SECONDS)
            }
        }
        val buffered = java.io.BufferedOutputStream(blockingRaw, 64)
        val closedLatch = CountDownLatch(1)
        val client = WebRoomSession.StreamClient(
            socket = Socket(),
            out = buffered,
            onSegmentDropped = {},
            onClosed = { closedLatch.countDown() },
            queueCapacity = 4,
        )

        try {
            client.enqueue(ByteArray(128) { 0x41 })
            assertTrue(writeStarted.await(2, TimeUnit.SECONDS), "写线程应阻塞在 BufferedOutputStream.flush/write")

            val t0 = System.nanoTime()
            client.close()
            val closeMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue(closeMs < 300, "close() 必须立刻返回，不能与 BufferedOutputStream 互锁（耗时 ${closeMs}ms）")
        } finally {
            allowWrite.countDown()
            assertTrue(closedLatch.await(2, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `portalOriginOf 正确格式化 IPv4 与 IPv6 并过滤链路本地带 zone 的地址`() {
        assertEquals("http://192.168.1.25:45763", WebPortalServer.portalOriginOf("192.168.1.25", 45763))
        assertEquals("http://[fd00::12]:45763", WebPortalServer.portalOriginOf("fd00::12", 45763))
        assertEquals("", WebPortalServer.portalOriginOf("fe80::1%wlan0", 45763))
        assertEquals("", WebPortalServer.portalOriginOf("fe80::1234", 45763))
        assertEquals("", WebPortalServer.portalOriginOf("", 45763))
        assertEquals("", WebPortalServer.portalOriginOf("192.168.1.25", 0))
    }

    @Test
    fun `WebPortalServer State 正确构造主节点与协同节点的域名和 Windows 地址`() {
        val leader = WebPortalServer.State(
            enabled = true,
            host = "192.168.31.60",
            port = 45763,
            domain = "locoview.local",
            windowsHost = "locoview",
            isLeader = true,
            leaderPort = 45763,
        )
        assertEquals("http://192.168.31.60:45763/", leader.url)
        assertEquals("http://locoview.local:45763/", leader.domainUrl)
        assertEquals("http://locoview:45763/", leader.windowsUrl)

        val follower = WebPortalServer.State(
            enabled = true,
            host = "192.168.31.61",
            port = 52000,
            domain = "locoview.local",
            windowsHost = "locoview",
            isLeader = false,
            leaderHost = "192.168.31.60",
            leaderPort = 45763,
        )
        assertEquals("http://192.168.31.61:52000/", follower.url)
        assertEquals("http://locoview.local:45763/", follower.domainUrl)
        assertEquals("http://locoview:45763/", follower.windowsUrl)
    }
}
