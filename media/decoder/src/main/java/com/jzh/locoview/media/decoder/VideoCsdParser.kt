package com.jzh.locoview.media.decoder

/**
 * 从编码器下发的配置帧（Annex-B SPS）解析视频显示尺寸。
 *
 * 用途：共享端旋转/切画质/换视频后会重建编码器并下发新的 SPS/PPS。
 * 接收端只有解析出真实尺寸，才能在**不重启整个观看会话**的前提下重建解码器——
 * 继续把新尺寸的码流灌进按旧尺寸配置的解码器，多数硬件解码器会直接停住（黑屏/卡死）。
 *
 * 纯 Kotlin、无 Android 依赖，便于单元测试。解析失败返回 `null`，调用方应保守处理
 * （继续按已知尺寸工作），绝不能猜一个尺寸。
 */
object VideoCsdParser {

    data class VideoSize(val width: Int, val height: Int)

    /**
     * @param mime `video/avc` 或 `video/hevc`
     * @param csd 配置帧原始字节（Annex-B，可包含多段 SPS/PPS/VPS）
     * @return 显示尺寸（已扣掉 frame cropping / conformance window）；无法解析返回 null
     */
    fun parseSize(mime: String, csd: ByteArray): VideoSize? {
        if (csd.isEmpty()) return null
        return when {
            mime.contains("avc", ignoreCase = true) ||
                mime.contains("h264", ignoreCase = true) -> {
                annexBNals(csd)
                    .firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == NAL_AVC_SPS }
                    ?.let(::parseAvcSps)
            }
            mime.contains("hevc", ignoreCase = true) ||
                mime.contains("h265", ignoreCase = true) -> {
                annexBNals(csd)
                    .firstOrNull { it.size >= 2 && ((it[0].toInt() shr 1) and 0x3F) == NAL_HEVC_SPS }
                    ?.let(::parseHevcSps)
            }
            else -> null
        }
    }

    // ---------------- H.264 ----------------

    /** ITU-T H.264 7.3.2.1.1 Sequence parameter set data syntax（只解析到尺寸字段）。 */
    private fun parseAvcSps(nal: ByteArray): VideoSize? = runCatching {
        if (nal.size < 4) return null
        val r = BitReader(rbsp(nal, skip = 1))
        val profileIdc = r.u(8)
        r.skip(8) // constraint_set flags + reserved_zero_2bits
        r.u(8) // level_idc
        r.ue() // seq_parameter_set_id

        var chromaFormatIdc = 1 // 未出现 high profile 语法时默认 4:2:0
        var separateColourPlane = false
        if (profileIdc in HIGH_PROFILES) {
            chromaFormatIdc = r.ue()
            if (chromaFormatIdc == 3) separateColourPlane = r.u1() == 1
            r.ue() // bit_depth_luma_minus8
            r.ue() // bit_depth_chroma_minus8
            r.u1() // qpprime_y_zero_transform_bypass_flag
            if (r.u1() == 1) { // seq_scaling_matrix_present_flag
                val lists = if (chromaFormatIdc != 3) 8 else 12
                for (i in 0 until lists) {
                    if (r.u1() == 1) skipScalingList(r, if (i < 6) 16 else 64)
                }
            }
        }
        r.ue() // log2_max_frame_num_minus4
        when (r.ue()) { // pic_order_cnt_type
            0 -> r.ue() // log2_max_pic_order_cnt_lsb_minus4
            1 -> {
                r.u1() // delta_pic_order_always_zero_flag
                r.se() // offset_for_non_ref_pic
                r.se() // offset_for_top_to_bottom_field
                repeat(r.ue()) { r.se() } // offset_for_ref_frame[i]
            }
        }
        r.ue() // max_num_ref_frames
        r.u1() // gaps_in_frame_num_value_allowed_flag

        val widthInMbs = r.ue() + 1
        val heightInMapUnits = r.ue() + 1
        val frameMbsOnly = r.u1()
        if (frameMbsOnly == 0) r.u1() // mb_adaptive_frame_field_flag
        r.u1() // direct_8x8_inference_flag
        var cropLeft = 0
        var cropRight = 0
        var cropTop = 0
        var cropBottom = 0
        if (r.u1() == 1) { // frame_cropping_flag
            cropLeft = r.ue()
            cropRight = r.ue()
            cropTop = r.ue()
            cropBottom = r.ue()
        }
        val cropUnitX = if (separateColourPlane || chromaFormatIdc == 0) 1 else if (chromaFormatIdc == 3) 1 else 2
        val cropUnitY = when {
            separateColourPlane || chromaFormatIdc == 0 || chromaFormatIdc == 3 -> 1
            chromaFormatIdc == 1 -> 2
            else -> 1
        }
        val width = widthInMbs * 16 - (cropLeft + cropRight) * cropUnitX
        val height = (2 - frameMbsOnly) * heightInMapUnits * 16 -
            (cropTop + cropBottom) * cropUnitY * (2 - frameMbsOnly)
        if (width > 0 && height > 0) VideoSize(width, height) else null
    }.getOrNull()

    private fun skipScalingList(r: BitReader, size: Int) {
        var lastScale = 8
        var nextScale = 8
        repeat(size) {
            if (nextScale != 0) {
                nextScale = (lastScale + r.se() + 256) % 256
            }
            if (nextScale != 0) lastScale = nextScale
        }
    }

    // ---------------- H.265 / HEVC ----------------

    /** ITU-T H.265 7.3.2.2 Sequence parameter set RBSP syntax（只解析到尺寸字段）。 */
    private fun parseHevcSps(nal: ByteArray): VideoSize? = runCatching {
        if (nal.size < 6) return null
        val r = BitReader(rbsp(nal, skip = 2))
        r.u(4) // sps_video_parameter_set_id
        val maxSubLayersMinus1 = r.u(3)
        r.u1() // sps_temporal_id_nesting_flag
        skipProfileTierLevel(r, maxSubLayersMinus1)
        r.ue() // sps_seq_parameter_set_id
        val chromaFormatIdc = r.ue()
        val separateColourPlane = chromaFormatIdc == 3 && r.u1() == 1
        val widthInLuma = r.ue()
        val heightInLuma = r.ue()
        var winLeft = 0
        var winRight = 0
        var winTop = 0
        var winBottom = 0
        if (r.u1() == 1) { // conformance_window_flag
            winLeft = r.ue()
            winRight = r.ue()
            winTop = r.ue()
            winBottom = r.ue()
        }
        val subWidthC = if (separateColourPlane) 1 else if (chromaFormatIdc == 1 || chromaFormatIdc == 2) 2 else 1
        val subHeightC = if (!separateColourPlane && chromaFormatIdc == 1) 2 else 1
        val width = widthInLuma - subWidthC * (winLeft + winRight)
        val height = heightInLuma - subHeightC * (winTop + winBottom)
        if (width > 0 && height > 0) VideoSize(width, height) else null
    }.getOrNull()

    private fun skipProfileTierLevel(r: BitReader, maxSubLayersMinus1: Int) {
        r.skip(2) // general_profile_space
        r.skip(1) // general_tier_flag
        r.skip(5) // general_profile_idc
        r.skip(32) // general_profile_compatibility_flag[32]
        r.skip(4) // progressive / interlaced / non_packed / frame_only constraint flags
        r.skip(43) // general_reserved_zero_43bits
        r.skip(1) // general_inbld_flag
        val profilePresent = BooleanArray(8)
        val levelPresent = BooleanArray(8)
        for (i in 0 until maxSubLayersMinus1) {
            profilePresent[i] = r.u1() == 1
            levelPresent[i] = r.u1() == 1
        }
        if (maxSubLayersMinus1 > 0) {
            for (i in maxSubLayersMinus1 until 8) r.skip(2) // reserved_zero_2bits
        }
        for (i in 0 until maxSubLayersMinus1) {
            if (profilePresent[i]) r.skip(88)
            if (levelPresent[i]) r.skip(8)
        }
    }

    // ---------------- 位流工具 ----------------

    /** 按 Annex-B 起始码切出 NAL 单元（返回内容不含起始码）。 */
    private fun annexBNals(data: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>(4)
        var i = 0
        var nalStart = -1
        while (i < data.size) {
            val is4 = i + 4 <= data.size &&
                data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
                data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()
            val is3 = i + 3 <= data.size &&
                data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()
            if (is4 || is3) {
                if (nalStart >= 0 && i > nalStart) out.add(data.copyOfRange(nalStart, i))
                i += if (is4) 4 else 3
                nalStart = i
            } else {
                i++
            }
        }
        if (nalStart in 0 until data.size) out.add(data.copyOfRange(nalStart, data.size))
        return out
    }

    /** 去掉 NAL 头并移除防竞争字节（0x000003），得到 RBSP。 */
    private fun rbsp(nal: ByteArray, skip: Int): ByteArray {
        if (nal.size <= skip) return ByteArray(0)
        val out = ByteArray(nal.size - skip)
        var o = 0
        var zeros = 0
        for (i in skip until nal.size) {
            val v = nal[i].toInt() and 0xFF
            if (zeros >= 2 && v == 0x03) {
                zeros = 0
                continue
            }
            out[o++] = nal[i]
            zeros = if (v == 0) zeros + 1 else 0
        }
        return out.copyOf(o)
    }

    private class BitReader(private val data: ByteArray) {
        private var bitPos = 0

        private val bitsLeft: Int get() = data.size * 8 - bitPos

        fun u1(): Int {
            require(bitsLeft >= 1) { "SPS 位流越界" }
            val b = (data[bitPos ushr 3].toInt() ushr (7 - (bitPos and 7))) and 1
            bitPos++
            return b
        }

        fun u(n: Int): Int {
            var v = 0
            repeat(n) { v = (v shl 1) or u1() }
            return v
        }

        fun skip(n: Int) {
            require(bitsLeft >= n) { "SPS 位流越界" }
            bitPos += n
        }

        /** 无符号指数哥伦布（ue(v)）。 */
        fun ue(): Int {
            var zeros = 0
            while (u1() == 0) {
                zeros++
                require(zeros <= 31) { "Exp-Golomb 前缀过长" }
            }
            if (zeros == 0) return 0
            return ((1 shl zeros) - 1) + u(zeros)
        }

        /** 有符号指数哥伦布（se(v)）。 */
        fun se(): Int {
            val v = ue()
            return if ((v and 1) == 1) (v + 1) / 2 else -(v / 2)
        }
    }

    private const val NAL_AVC_SPS = 7
    private const val NAL_HEVC_SPS = 33

    /** H.264 中携带 chroma_format_idc 等扩展语法的高 profile。 */
    private val HIGH_PROFILES = setOf(
        100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135,
    )
}
