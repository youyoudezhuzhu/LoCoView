package com.jzh.locoview.sync.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DisplayModeSelectorTest {

    @Test
    fun `prefers exact 60Hz over 50Hz and 120Hz for 60fps stream`() {
        val modes = listOf(
            DisplayModeSelector.ModeCandidate(1, 1920, 1080, 50f),
            DisplayModeSelector.ModeCandidate(2, 1920, 1080, 60f),
            DisplayModeSelector.ModeCandidate(3, 1920, 1080, 120f),
        )
        val picked = DisplayModeSelector.selectBestMode(modes, 1920, 1080, 60)
        assertNotNull(picked)
        assertEquals(2, picked.modeId)
    }

    @Test
    fun `prefers 60Hz integer multiple over 120Hz and 50Hz for 30fps stream`() {
        val modes = listOf(
            DisplayModeSelector.ModeCandidate(1, 1920, 1080, 50f),
            DisplayModeSelector.ModeCandidate(2, 1920, 1080, 60f),
            DisplayModeSelector.ModeCandidate(3, 1920, 1080, 120f),
        )
        val picked = DisplayModeSelector.selectBestMode(modes, 1920, 1080, 30)
        assertNotNull(picked)
        assertEquals(2, picked.modeId)
    }

    @Test
    fun `prefers 50Hz for 25fps stream and preserves resolution`() {
        val modes = listOf(
            DisplayModeSelector.ModeCandidate(1, 3840, 2160, 50f),
            DisplayModeSelector.ModeCandidate(2, 3840, 2160, 60f),
            DisplayModeSelector.ModeCandidate(3, 1920, 1080, 25f),
        )
        val picked = DisplayModeSelector.selectBestMode(modes, 3840, 2160, 25)
        assertNotNull(picked)
        assertEquals(1, picked.modeId)
    }

    @Test
    fun `matches NTSC 59_94Hz for 60fps stream`() {
        val modes = listOf(
            DisplayModeSelector.ModeCandidate(1, 1920, 1080, 50f),
            DisplayModeSelector.ModeCandidate(2, 1920, 1080, 59.94f),
        )
        val picked = DisplayModeSelector.selectBestMode(modes, 1920, 1080, 60)
        assertNotNull(picked)
        assertEquals(2, picked.modeId)
    }

    @Test
    fun `returns null for invalid fps`() {
        val modes = listOf(DisplayModeSelector.ModeCandidate(1, 1920, 1080, 60f))
        assertNull(DisplayModeSelector.selectBestMode(modes, 1920, 1080, 0))
    }
}
