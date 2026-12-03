package com.jzh.locoview.room.discovery

import com.jzh.locoview.core.model.PortalPeer
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.network.WireProtocol
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/**
 * 房间发现（UDP 广播 + mDNS 双通道）。
 *
 * 为什么两条腿走路：
 * - **UDP 广播**：最普适。家用路由器基本都放行同网段广播，实现简单、延迟低；
 *   但部分路由器开了 AP 隔离/客户端隔离会拦截广播。
 * - **mDNS/NSD**：适合 AP 隔离场景（多播组 224.0.0.251 有时被单独放行），
 *   且能被系统 NSD 管理；但 Android 的 NsdManager 在各 OEM 上行为差异大，
 *   且 Android 12+ 需要 NEARBY_WIFI_DEVICES 相关权限。
 * - **二维码/手动 IP**：兜底，永远可用（需求 7）。
 *
 * 本文件实现 UDP 广播这一条，mDNS 在 [NsdRoomPublisher] 里。
 *
 * 报文设计（单包，必须能塞进 512 字节以免分片）：
 * ```
 *  0..3   magic "LCVD"
 *  4      type: 1=ANNOUNCE(房主播), 2=QUERY(客户端查), 3=BYE(房主下线),
 *               4=PORTAL_ANNOUNCE(门户节点在线), 5=PORTAL_BYE(门户节点下线)
 *  5      version
 *  6..7   payloadLength (u16)
 *  8..    payload: JSON(RoomSummary 或 PortalPeer)
 * ```
 * **注意**：报文里绝对不能有房间密码或其哈希（需求 14），只有 [RoomSummary.hasPassword]。
 */
object RoomBeacon {
    const val MAGIC = 0x4C435644 // "LCVD"
    const val VERSION = 1

    const val TYPE_ANNOUNCE: Byte = 1
    const val TYPE_QUERY: Byte = 2
    const val TYPE_BYE: Byte = 3
    const val TYPE_PORTAL_ANNOUNCE: Byte = 4
    const val TYPE_PORTAL_BYE: Byte = 5

    const val DISCOVERY_PORT = 47810

    /**
     * IPv6 发现端口。
     *
     * 单独端口而不是复用 [DISCOVERY_PORT]：多数 Android/Linux 实现里
     * IPv4 0.0.0.0:port 与 IPv6 :::port 同时 bind 会冲突；分开端口最简单可靠，
     * 也让 IPv4 广播与 IPv6 多播互不影响。
     */
    const val DISCOVERY_PORT_V6 = 47811

    /** IPv6 链路本地"所有节点"多播地址。 */
    const val IPV6_ALL_NODES = "ff02::1"

    const val HEADER_BYTES = 8

    /** 单包上限：避免 IP 分片，同时也限制恶意报文（需求 14）。 */
    const val MAX_BEACON_BYTES = 1200

    fun encode(type: Byte, summary: RoomSummary?): ByteArray {
        val payload = if (summary == null) ByteArray(0)
        else WireProtocol.json.encodeToString(RoomSummary.serializer(), summary).toByteArray(Charsets.UTF_8)
        return pack(type, payload)
    }

    fun encodePortal(type: Byte, peer: PortalPeer): ByteArray {
        require(type == TYPE_PORTAL_ANNOUNCE || type == TYPE_PORTAL_BYE) { "非门户报文类型: $type" }
        val payload = WireProtocol.json.encodeToString(PortalPeer.serializer(), peer).toByteArray(Charsets.UTF_8)
        return pack(type, payload)
    }

    private fun pack(type: Byte, payload: ByteArray): ByteArray {
        require(payload.size + HEADER_BYTES <= MAX_BEACON_BYTES) { "发现报文过大: ${payload.size}" }
        val buf = ByteArray(HEADER_BYTES + payload.size)
        buf[0] = (MAGIC ushr 24).toByte()
        buf[1] = (MAGIC ushr 16).toByte()
        buf[2] = (MAGIC ushr 8).toByte()
        buf[3] = MAGIC.toByte()
        buf[4] = type
        buf[5] = VERSION.toByte()
        buf[6] = ((payload.size ushr 8) and 0xFF).toByte()
        buf[7] = (payload.size and 0xFF).toByte()
        System.arraycopy(payload, 0, buf, HEADER_BYTES, payload.size)
        return buf
    }

    data class Decoded(val type: Byte, val summary: RoomSummary?, val portal: PortalPeer? = null)

    fun decode(data: ByteArray, length: Int): Decoded? {
        if (length < HEADER_BYTES || length > MAX_BEACON_BYTES) return null
        val magic = ((data[0].toInt() and 0xFF) shl 24) or
            ((data[1].toInt() and 0xFF) shl 16) or
            ((data[2].toInt() and 0xFF) shl 8) or
            (data[3].toInt() and 0xFF)
        if (magic != MAGIC) return null
        if (data[5].toInt() != VERSION) return null
        val type = data[4]
        val plen = ((data[6].toInt() and 0xFF) shl 8) or (data[7].toInt() and 0xFF)
        if (plen + HEADER_BYTES > length) return null
        if (type == TYPE_PORTAL_ANNOUNCE || type == TYPE_PORTAL_BYE) {
            if (plen == 0) return null
            val peer = try {
                WireProtocol.json.decodeFromString(
                    PortalPeer.serializer(),
                    String(data, HEADER_BYTES, plen, Charsets.UTF_8),
                )
            } catch (t: Throwable) {
                return null
            }
            return Decoded(type, summary = null, portal = peer)
        }
        val summary = if (plen == 0) null else try {
            WireProtocol.json.decodeFromString(
                RoomSummary.serializer(),
                String(data, HEADER_BYTES, plen, Charsets.UTF_8),
            )
        } catch (t: Throwable) {
            return null
        }
        return Decoded(type, summary, portal = null)
    }
}
