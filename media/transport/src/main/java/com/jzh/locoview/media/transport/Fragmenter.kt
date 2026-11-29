package com.jzh.locoview.media.transport

/**
 * 帧 → 分片。
 *
 * 输入一帧编码数据（MediaCodec 输出的一个 output buffer），输出若干个
 * ≤ [MediaEnvelope.MAX_DATAGRAM_BYTES] 的 UDP 载荷。
 *
 * 关键设计：
 * - **不在这里做 NAL 感知**。H.264 的 FU-A / H.265 的 FU 分片是"RTP 兼容层"
 *   的事；本层只保证"帧可分片、片可重组、帧边界清晰"。这样编码器输出
 *   无论含不含 Annex-B 起始码都能走同一条路。
 * - [frameId] 单调递增，接收端用它做重组与丢帧判定（不是 seq）。
 * - 每片都带完整的 [captureNanos]，接收端**不需要等齐所有片**就能知道
 *   这一帧该在什么时候播（丢片时也能立刻决定是丢弃还是等重传）。
 */
class Fragmenter(
    private val track: Int,
    private val maxPayloadBytes: Int = MediaEnvelope.MAX_PAYLOAD_BYTES,
) {
    private var seq: Int = 0
    private var frameId: Long = 0

    data class Fragment(val datagram: ByteArray, val header: MediaEnvelope.Header)

    /**
     * @param data 一帧编码数据
     * @param captureNanos 采集时刻（单调时钟纳秒）
     */
    fun fragment(
        data: ByteArray,
        offset: Int,
        length: Int,
        captureNanos: Long,
        keyFrame: Boolean,
        config: Boolean = false,
        discontinuity: Boolean = false,
    ): List<Fragment> {
        require(length >= 0) { "length 不能为负" }
        val fragCount = if (length == 0) 1 else (length + maxPayloadBytes - 1) / maxPayloadBytes
        require(fragCount <= 0xFFFF) { "帧过大，分片数超限" }
        val fid = ++frameId
        val out = ArrayList<Fragment>(fragCount)
        var flags = 0
        if (keyFrame) flags = flags or MediaEnvelope.FLAG_KEY_FRAME
        if (config) flags = flags or MediaEnvelope.FLAG_CONFIG
        if (discontinuity) flags = flags or MediaEnvelope.FLAG_DISCONTINUITY
        flags = flags or MediaEnvelope.FLAG_END_OF_FRAME // 单片即完整帧时也要标记
        for (i in 0 until fragCount) {
            val off = offset + i * maxPayloadBytes
            val len = minOf(maxPayloadBytes, length - i * maxPayloadBytes)
            val h = MediaEnvelope.Header(
                version = MediaEnvelope.VERSION,
                flags = flags,
                track = track,
                seq = seq++ and 0xFFFF,
                frameId = fid,
                fragIndex = i,
                fragCount = fragCount,
                captureNanos = captureNanos,
            )
            out += Fragment(MediaEnvelope.write(h, data, off, len), h)
        }
        return out
    }

    fun reset() {
        seq = 0
        frameId = 0
    }
}
