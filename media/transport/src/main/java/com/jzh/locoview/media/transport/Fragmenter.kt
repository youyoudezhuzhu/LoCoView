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
    private val maxPayloadBytes: Int = if (track == MediaEnvelope.TRACK_VIDEO) {
        MediaEnvelope.MAX_FEC_DATA_BYTES
    } else {
        MediaEnvelope.MAX_PAYLOAD_BYTES
    },
    private val enableFec: Boolean = (track == MediaEnvelope.TRACK_VIDEO),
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
        // 为多片视频帧生成每 8 片一组的 XOR FEC 校验包：
        // 组内任意丢 1 个分片时接收端可 0ms 当场恢复，消除 Wi-Fi 随机丢包引发的断流重置卡顿。
        if (enableFec && !config && fragCount >= 2) {
            val groupSize = MediaEnvelope.FEC_GROUP_SIZE
            val groupCount = (fragCount + groupSize - 1) / groupSize
            for (g in 0 until groupCount) {
                val start = g * groupSize
                val end = minOf(start + groupSize, fragCount)
                var maxLen = 0
                for (i in start until end) {
                    val len = minOf(maxPayloadBytes, length - i * maxPayloadBytes)
                    if (len > maxLen) maxLen = len
                }
                val fecPayload = ByteArray(2 + maxLen)
                for (i in start until end) {
                    val off = offset + i * maxPayloadBytes
                    val len = minOf(maxPayloadBytes, length - i * maxPayloadBytes)
                    fecPayload[0] = (fecPayload[0].toInt() xor ((len ushr 8) and 0xFF)).toByte()
                    fecPayload[1] = (fecPayload[1].toInt() xor (len and 0xFF)).toByte()
                    for (b in 0 until len) {
                        fecPayload[2 + b] = (fecPayload[2 + b].toInt() xor data[off + b].toInt()).toByte()
                    }
                }
                val fh = MediaEnvelope.Header(
                    version = MediaEnvelope.VERSION,
                    flags = flags,
                    track = track,
                    seq = seq++ and 0xFFFF,
                    frameId = fid,
                    fragIndex = fragCount + g,
                    fragCount = fragCount,
                    captureNanos = captureNanos,
                )
                out += Fragment(MediaEnvelope.write(fh, fecPayload), fh)
            }
        }
        return out
    }

    fun reset() {
        seq = 0
        frameId = 0
    }
}
