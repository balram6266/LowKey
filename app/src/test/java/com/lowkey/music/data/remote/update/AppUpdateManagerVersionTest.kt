package com.lowkey.music.data.remote.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerVersionTest {

    @Test
    fun isNewerVersion_handlesSemanticVersionsCorrectly() {
        assertTrue(AppUpdateManager.isNewerVersion("1.0.9", "1.0.8"))
        assertTrue(AppUpdateManager.isNewerVersion("1.0.8", "1.0.7"))
        assertTrue(AppUpdateManager.isNewerVersion("1.1.0", "1.0.9"))
        assertTrue(AppUpdateManager.isNewerVersion("2.0", "1.9.9"))
        assertFalse(AppUpdateManager.isNewerVersion("1.0.9", "1.0.9"))
        assertFalse(AppUpdateManager.isNewerVersion("1.0.8", "1.0.9"))
        assertFalse(AppUpdateManager.isNewerVersion("1.0.7", "1.0.7"))
        assertFalse(AppUpdateManager.isNewerVersion("1.0.6", "1.0.7"))
        assertFalse(AppUpdateManager.isNewerVersion("1.0.7-beta", "1.0.7"))
    }
}
