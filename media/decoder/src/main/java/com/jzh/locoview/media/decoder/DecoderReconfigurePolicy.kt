package com.jzh.locoview.media.decoder

/**
 * 判断收到配置帧时是否需要重建解码器。
 *
 * 规则（按优先级）：
 * 1. 还没有解码器 → 必须初始化；
 * 2. 码流尺寸与解码器配置尺寸不一致 → 必须重建（旧尺寸的硬件解码器吃新尺寸码流会卡死）；
 * 3. CSD 内容变了但还没输出过画面 → 用真实 CSD 重建（首帧前拿到的 CSD 才有意义）；
 * 4. 其余情况（尺寸相同、CSD 没变，或已经在正常播放）→ 不重建。
 *
 * 第 4 条很关键：编码器每个关键帧前都会重发同一份 SPS/PPS，
 * 若每次都重建解码器，画面会每 2 秒黑一次。
 */
object DecoderReconfigurePolicy {

    fun needsRebuild(
        hasDecoder: Boolean,
        configuredWidth: Int,
        configuredHeight: Int,
        streamWidth: Int,
        streamHeight: Int,
        csdChanged: Boolean,
        framesRendered: Long,
        /**
         * 首段 CSD 到达时是否重建解码器。
         *
         * 手机端默认 true（部分解码器没拿到 CSD 会配置失败）；
         * 电视端传 false——OMX 解码器销毁重建代价高，带内下发 SPS/PPS 即可，
         * 只有真实尺寸变化才值得重建。
         */
        rebuildOnInitialCsd: Boolean = true,
    ): Boolean {
        if (!hasDecoder) return true
        if (configuredWidth != streamWidth || configuredHeight != streamHeight) return true
        return rebuildOnInitialCsd && csdChanged && framesRendered == 0L
    }
}
