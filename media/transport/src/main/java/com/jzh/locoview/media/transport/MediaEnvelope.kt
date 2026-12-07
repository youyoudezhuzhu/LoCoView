package com.jzh.locoview.media.transport

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 媒体数据包的线格式（UDP 载荷）。
 *
 * 为什么不用标准 RTP：
 * - 标准 RTP 的 SSRC/CSRC/RTCP 一套是为"多方会议 + 跨网关"设计的，
 *   LoCoView 是房间内 1→N 的点对点局域网分发，房间 ID + 成员索引就够了；
 * - 但 **H.264/H.265 的 NAL 分片规则必须复用 RTP 的 FU-A/FU**，
 *   因为接收端可能用 MediaCodec 直接吃 Annex-B，也可能接标准 RTP 栈——
 *   沿用 FU 分片能让我们以后加 RTP 兼容层而不改编码侧。
 *
 * 头部（24 字节，大端）：
 * ```
 *  0..3   magic "LCV1"
 *  4      version(4bit) | flags(4bit)
 *  5      track (0=video, 1=audio)
 *  6..7   seq (u16)          每个 track 独立计数，用于丢包检测
 *  8..11  frameId (u32)      同一帧的所有分片共享
 *  12..13 fragIndex (u16)
 *  14..15 fragCount (u16)
 *  16..23 captureNanos (i64)  采集时刻（发送方单调时钟，纳秒）
 * ```
 * 注意：**没有"发送时刻"字段**——发送时刻由接收方用本机时钟打点，
 * 因为发送方与接收方时钟不同源；需要跨设备对齐时走 sync:clock 的 offset。
 * 采集时刻是"媒体时间基准"，是所有播放调度的唯一权威。
 */
object MediaEnvelope {
    const val MAGIC = 0x4C435631 // "LCV1"
    const val VERSION = 1
    const val HEADER_BYTES = 24

    /** 单个 UDP 载荷上限。以太网 MTU 1500 - IP 20 - UDP 8 = 1472，留余量给未来加密头。 */
    const val MAX_DATAGRAM_BYTES = 1200
    const val MAX_PAYLOAD_BYTES = MAX_DATAGRAM_BYTES - HEADER_BYTES
    /** 启用帧内 XOR FEC 时每个数据分片上限（预留 2 字节存储分片真实长度的异或值）。 */
    const val MAX_FEC_DATA_BYTES = MAX_PAYLOAD_BYTES - 2
    const val FEC_GROUP_SIZE = 8

    const val TRACK_VIDEO = 0
    const val TRACK_AUDIO = 1

    // flags 位定义
    const val FLAG_KEY_FRAME = 0x1
    const val FLAG_CONFIG = 0x2      // SPS/PPS/VPS 等解码器配置
    const val FLAG_DISCONTINUITY = 0x4 // 采集重启/编码器重建，接收端需重置时间轴
    const val FLAG_END_OF_FRAME = 0x8

    data class Header(
        val version: Int,
        val flags: Int,
        val track: Int,
        val seq: Int,
        val frameId: Long,
        val fragIndex: Int,
        val fragCount: Int,
        val captureNanos: Long,
    ) {
        val isKeyFrame get() = flags and FLAG_KEY_FRAME != 0
        val isConfig get() = flags and FLAG_CONFIG != 0
        val isDiscontinuity get() = flags and FLAG_DISCONTINUITY != 0
        val isEndOfFrame get() = flags and FLAG_END_OF_FRAME != 0
        /** fragIndex >= fragCount 表示帧内第 (fragIndex - fragCount) 组的 XOR FEC 校验包。 */
        val isFec get() = fragIndex >= fragCount
        val fecGroupIndex get() = fragIndex - fragCount
    }

    fun write(header: Header, payload: ByteArray, offset: Int = 0, length: Int = payload.size): ByteArray {
        require(length <= MAX_PAYLOAD_BYTES) { "分片过大: $length" }
        val buf = ByteArray(HEADER_BYTES + length)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(MAGIC)
        bb.put(((VERSION shl 4) or (header.flags and 0x0F)).toByte())
        bb.put(header.track.toByte())
        bb.putShort(header.seq.toShort())
        bb.putInt(header.frameId.toInt())
        bb.putShort(header.fragIndex.toShort())
        bb.putShort(header.fragCount.toShort())
        bb.putLong(header.captureNanos)
        System.arraycopy(payload, offset, buf, HEADER_BYTES, length)
        return buf
    }

    /** 解析失败返回 null（畸形包不能崩接收端）。 */
    fun parse(data: ByteArray, length: Int = data.size): Parsed? {
        if (length < HEADER_BYTES) return null
        val bb = ByteBuffer.wrap(data, 0, length).order(ByteOrder.BIG_ENDIAN)
        if (bb.int != MAGIC) return null
        val vb = bb.get().toInt() and 0xFF
        val version = (vb ushr 4) and 0x0F
        if (version != VERSION) return null
        val flags = vb and 0x0F
        val track = bb.get().toInt() and 0xFF
        val seq = bb.short.toInt() and 0xFFFF
        val frameId = bb.int.toLong() and 0xFFFF_FFFFL
        val fragIndex = bb.short.toInt() and 0xFFFF
        val fragCount = bb.short.toInt() and 0xFFFF
        val captureNanos = bb.long
        if (fragCount == 0) return null
        val maxFecGroups = (fragCount + FEC_GROUP_SIZE - 1) / FEC_GROUP_SIZE
        val isValidFec = track == TRACK_VIDEO && fragCount >= 2 && fragIndex in fragCount until (fragCount + maxFecGroups)
        if (fragIndex >= fragCount && !isValidFec) return null
        val payloadLen = length - HEADER_BYTES
        val payload = ByteArray(payloadLen)
        System.arraycopy(data, HEADER_BYTES, payload, 0, payloadLen)
        return Parsed(
            Header(version, flags, track, seq, frameId, fragIndex, fragCount, captureNanos),
            payload,
        )
    }

    data class Parsed(val header: Header, val payload: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Parsed) return false
            return header == other.header && payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int = 31 * header.hashCode() + payload.contentHashCode()
    }
}
