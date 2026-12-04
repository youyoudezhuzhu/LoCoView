package com.jzh.locoview.core.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateVersionTest {
    @Test
    fun `alpha 15 is older than alpha 16`() {
        assertTrue(compareVersions("0.1.0-alpha.16", "0.1.0-alpha.15") > 0)
        assertTrue(compareVersions("0.1.0-alpha.15", "0.1.0-alpha.16") < 0)
    }

    @Test
    fun `alpha 9 is older than alpha 10`() {
        assertTrue(compareVersions("v0.1.0-alpha.10", "v0.1.0-alpha.9") > 0)
    }

    @Test
    fun `version with v prefix equals without it`() {
        assertEquals(0, compareVersions("v0.1.0-alpha.15", "0.1.0-alpha.15"))
    }

    @Test
    fun `stable release is newer than its prerelease`() {
        assertTrue(compareVersions("0.1.0", "0.1.0-alpha.15") > 0)
        assertTrue(compareVersions("0.1.0-alpha.15", "0.1.0") < 0)
    }

    @Test
    fun `same version is not newer`() {
        assertFalse(isNewerVersion("0.1.0-alpha.15", "0.1.0-alpha.15"))
    }

    @Test
    fun `build metadata is ignored`() {
        assertEquals(0, compareVersions("0.1.0-alpha.15+abc", "0.1.0-alpha.15"))
    }
}
