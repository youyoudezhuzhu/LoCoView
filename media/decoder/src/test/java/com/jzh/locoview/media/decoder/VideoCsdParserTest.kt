package com.jzh.locoview.media.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VideoCsdParserTest {

    @Test
    fun `parses landscape H264 SPS with bottom cropping`() {
        val csd = annexB(avcSps(1920, 1080))
        val size = VideoCsdParser.parseSize("video/avc", csd)
        assertEquals(1920, size?.width)
        assertEquals(1080, size?.height)
    }

    @Test
    fun `parses portrait H264 SPS with right cropping`() {
        val csd = annexB(avcSps(1080, 1920))
        val size = VideoCsdParser.parseSize("video/avc", csd)
        assertEquals(1080, size?.width)
        assertEquals(1920, size?.height)
    }

    @Test
    fun `finds SPS inside combined SPS PPS config`() {
        val sps = annexB(avcSps(1920, 1080))
        val pps = byteArrayOf(0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        val size = VideoCsdParser.parseSize("video/avc", sps + pps)
        assertEquals(1920, size?.width)
        assertEquals(1080, size?.height)
    }

    @Test
    fun `parses landscape HEVC SPS`() {
        val csd = annexB(hevcSps(1920, 1080))
        val size = VideoCsdParser.parseSize("video/hevc", csd)
        assertEquals(1920, size?.width)
        assertEquals(1080, size?.height)
    }

    @Test
    fun `parses portrait HEVC SPS`() {
        val csd = annexB(hevcSps(1080, 1920))
        val size = VideoCsdParser.parseSize("video/hevc", csd)
        assertEquals(1080, size?.width)
        assertEquals(1920, size?.height)
    }

    @Test
    fun `applies HEVC conformance window cropping`() {
        // 编码尺寸 1920x1088，下边缘裁 8 行 → 显示 1920x1080。
        val csd = annexB(hevcSps(1920, 1080, codedHeight = 1088))
        val size = VideoCsdParser.parseSize("video/hevc", csd)
        assertEquals(1920, size?.width)
        assertEquals(1080, size?.height)
    }

    @Test
    fun `returns null for unknown mime`() {
        assertNull(VideoCsdParser.parseSize("video/vp8", annexB(avcSps(1280, 720))))
    }

    @Test
    fun `returns null for truncated SPS`() {
        val truncated = annexB(avcSps(1920, 1080)).copyOfRange(0, 7)
        assertNull(VideoCsdParser.parseSize("video/avc", truncated))
    }

    @Test
    fun `returns null for garbage`() {
        assertNull(VideoCsdParser.parseSize("video/avc", byteArrayOf(1, 2, 3, 4, 5, 6)))
    }

    // ---------------- 测试用码流构造 ----------------

    private fun annexB(nal: ByteArray, fourByteStartCode: Boolean = true): ByteArray {
        val start = if (fourByteStartCode) byteArrayOf(0, 0, 0, 1) else byteArrayOf(0, 0, 1)
        return start + nal
    }

    /** Baseline profile SPS：只包含解析尺寸所必需的语法元素。 */
    private fun avcSps(width: Int, height: Int): ByteArray {
        val widthInMbs = (width + 15) / 16
        val heightInMbs = (height + 15) / 16
        val cropRight = (widthInMbs * 16 - width) / 2
        val cropBottom = (heightInMbs * 16 - height) / 2
        val w = BitWriter()
        w.u(66, 8) // profile_idc = Baseline
        w.u(0, 8) // constraint flags
        w.u(51, 8) // level_idc
        w.ue(0) // seq_parameter_set_id
        w.ue(0) // log2_max_frame_num_minus4
        w.ue(2) // pic_order_cnt_type = 2（无附加字段）
        w.ue(1) // max_num_ref_frames
        w.u(0, 1) // gaps_in_frame_num_value_allowed_flag
        w.ue(widthInMbs - 1) // pic_width_in_mbs_minus1
        w.ue(heightInMbs - 1) // pic_height_in_map_units_minus1
        w.u(1, 1) // frame_mbs_only_flag
        w.u(1, 1) // direct_8x8_inference_flag
        if (cropRight > 0 || cropBottom > 0) {
            w.u(1, 1) // frame_cropping_flag
            w.ue(0) // crop_left
            w.ue(cropRight)
            w.ue(0) // crop_top
            w.ue(cropBottom)
        } else {
            w.u(0, 1)
        }
        w.u(0, 1) // vui_parameters_present_flag
        return byteArrayOf(0x67) + escape(w.finish()) // nal_ref_idc=3, nal_unit_type=7
    }

    /** Main profile SPS：profile_tier_level 按规范填够 88 位。 */
    private fun hevcSps(width: Int, height: Int, codedHeight: Int = height): ByteArray {
        val codedWidth = width + (width % 2)
        val w = BitWriter()
        w.u(0, 4) // sps_video_parameter_set_id
        w.u(0, 3) // sps_max_sub_layers_minus1
        w.u(1, 1) // sps_temporal_id_nesting_flag
        // profile_tier_level(1, 0)
        w.u(0, 2) // general_profile_space
        w.u(0, 1) // general_tier_flag
        w.u(1, 5) // general_profile_idc = Main
        w.u(0, 32) // general_profile_compatibility_flag[32]
        w.u(0, 4) // progressive / interlaced / non_packed / frame_only
        w.u(0, 43) // general_reserved_zero_43bits
        w.u(0, 1) // general_inbld_flag
        w.ue(0) // sps_seq_parameter_set_id
        w.ue(1) // chroma_format_idc = 4:2:0
        w.ue(codedWidth) // pic_width_in_luma_samples
        w.ue(codedHeight) // pic_height_in_luma_samples
        if (width != codedWidth || height != codedHeight) {
            w.u(1, 1) // conformance_window_flag
            w.ue(0) // conf_win_left_offset
            w.ue((codedWidth - width) / 2) // conf_win_right_offset
            w.ue(0) // conf_win_top_offset
            w.ue((codedHeight - height) / 2) // conf_win_bottom_offset
        } else {
            w.u(0, 1)
        }
        return byteArrayOf(0x42, 0x01) + escape(w.finish()) // nal_unit_type = 33 (SPS)
    }

    /** 按 H.264/H.265 规则插入防竞争字节 0x03。 */
    private fun escape(rbsp: ByteArray): ByteArray {
        val out = ArrayList<Byte>(rbsp.size + 4)
        var zeros = 0
        for (b in rbsp) {
            val v = b.toInt() and 0xFF
            if (zeros >= 2 && v <= 0x03) {
                out.add(0x03)
                zeros = 0
            }
            out.add(b)
            zeros = if (v == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private class BitWriter {
        private val bits = ArrayList<Int>()

        fun u(value: Int, n: Int) {
            for (i in n - 1 downTo 0) bits.add((value ushr i) and 1)
        }

        fun ue(value: Int) {
            val code = value + 1
            val len = 32 - Integer.numberOfLeadingZeros(code)
            repeat(len - 1) { bits.add(0) }
            for (i in len - 1 downTo 0) bits.add((code ushr i) and 1)
        }

        /** rbsp_trailing_bits：停止位 1 + 补齐到字节。 */
        fun finish(): ByteArray {
            bits.add(1)
            while (bits.size % 8 != 0) bits.add(0)
            val out = ByteArray(bits.size / 8)
            for (i in bits.indices) {
                if (bits[i] == 1) {
                    val byteIdx = i / 8
                    out[byteIdx] = (out[byteIdx].toInt() or (1 shl (7 - (i % 8)))).toByte()
                }
            }
            return out
        }
    }
}
