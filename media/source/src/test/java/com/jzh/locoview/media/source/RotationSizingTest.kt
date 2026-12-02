package com.jzh.locoview.media.source

import com.jzh.locoview.core.model.SourceConfig
import kotlin.test.Test
import kotlin.test.assertEquals

class RotationSizingTest {

    @Test
    fun `原画横竖屏都按当前屏幕协商`() {
        val base = SourceConfig(targetWidth = 0, targetHeight = 0)
        assertEquals(0 to 0, RotationSizing.target(base, 2400, 1080))
        assertEquals(0 to 0, RotationSizing.target(base, 1080, 2400))
    }

    @Test
    fun `固定档位在竖屏时交换长短边`() {
        val base = SourceConfig(targetWidth = 1920, targetHeight = 1080)
        assertEquals(1920 to 1080, RotationSizing.target(base, 2400, 1080))
        assertEquals(1080 to 1920, RotationSizing.target(base, 1080, 2400))
    }
}
