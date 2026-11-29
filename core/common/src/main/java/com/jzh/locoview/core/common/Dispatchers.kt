package com.jzh.locoview.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 线程调度集中定义，便于测试替换。
 *
 * 约定：
 * - 网络 IO（Socket、NSD）→ [io]
 * - 编解码（MediaCodec 阻塞 drain）→ [codec]（专用单线程，避免抢占 Default）
 * - UI → Main
 */
interface AppDispatchers {
    val io: CoroutineDispatcher
    val codec: CoroutineDispatcher
    val compute: CoroutineDispatcher
}

object DefaultAppDispatchers : AppDispatchers {
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val codec: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(2)
    override val compute: CoroutineDispatcher = Dispatchers.Default
}
