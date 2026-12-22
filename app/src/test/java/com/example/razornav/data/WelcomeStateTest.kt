package com.example.razornav.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WelcomeStateTest {

    @Test
    fun welcomeAndOpenDataOnlyChoicesPersistAcrossReload() {
        val prefs = mutableMapOf<String, Boolean>()
        fun store() = WelcomeStateStore(
            read = { key, default -> prefs[key] ?: default },
            write = { key, value -> prefs[key] = value }
        )

        val first = store()
        assertFalse("welcome must show once", first.completed)
        assertFalse("Google-backed services stay allowed by default", first.openDataOnly)
        assertTrue("Live Waze reports default on", first.liveWazeReports)

        first.complete(openDataOnly = true, liveWazeReports = false)

        // Reload from the same backing map, like a new app process.
        val reloaded = store()
        assertTrue(reloaded.completed)
        assertTrue(reloaded.openDataOnly)
        assertFalse(reloaded.liveWazeReports)

        assertTrue(
            "keys match SettingsManager/WelcomeStateStore contract",
            prefs[WelcomeStateStore.KEY_WELCOME_COMPLETED] == true &&
                prefs[WelcomeStateStore.KEY_USE_WITHOUT_GOOGLE] == true &&
                prefs[WelcomeStateStore.KEY_LIVE_WAZE_REPORTS] == false
        )
    }
}
