package com.jzh.locoview.media.decoder

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DecoderReconfigurePolicyTest {

    @Test
    fun `initializes when no decoder exists`() {
        assertTrue(
            DecoderReconfigurePolicy.needsRebuild(
                hasDecoder = false,
                configuredWidth = 0,
                configuredHeight = 0,
                streamWidth = 1920,
                streamHeight = 1080,
                csdChanged = true,
                framesRendered = 0,
            )
        )
    }

    @Test
    fun `rebuilds on resolution change even after frames rendered`() {
        assertTrue(
            DecoderReconfigurePolicy.needsRebuild(
                hasDecoder = true,
                configuredWidth = 1080,
                configuredHeight = 1920,
                streamWidth = 1920,
                streamHeight = 1080,
                csdChanged = true,
                framesRendered = 10_000,
            )
        )
    }

    @Test
    fun `rebuilds when first real CSD arrives before any frame`() {
        assertTrue(
            DecoderReconfigurePolicy.needsRebuild(
                hasDecoder = true,
                configuredWidth = 1920,
                configuredHeight = 1080,
                streamWidth = 1920,
                streamHeight = 1080,
                csdChanged = true,
                framesRendered = 0,
            )
        )
    }

    @Test
    fun `keeps decoder for the first CSD when platform prefers in-band config`() {
        assertFalse(
            DecoderReconfigurePolicy.needsRebuild(
                hasDecoder = true,
                configuredWidth = 1920,
                configuredHeight = 1080,
                streamWidth = 1920,
                streamHeight = 1080,
                csdChanged = true,
                framesRendered = 0,
                rebuildOnInitialCsd = false,
            )
        )
    }

    @Test
    fun `keeps decoder for the repeated CSD that precedes every keyframe`() {
        assertFalse(
            DecoderReconfigurePolicy.needsRebuild(
                hasDecoder = true,
                configuredWidth = 1920,
                configuredHeight = 1080,
                streamWidth = 1920,
                streamHeight = 1080,
                csdChanged = false,
                framesRendered = 10_000,
            )
        )
    }

    @Test
    fun `keeps decoder when CSD bytes change but size is identical after playback started`() {
        assertFalse(
            DecoderReconfigurePolicy.needsRebuild(
                hasDecoder = true,
                configuredWidth = 1920,
                configuredHeight = 1080,
                streamWidth = 1920,
                streamHeight = 1080,
                csdChanged = true,
                framesRendered = 500,
            )
        )
    }
}
