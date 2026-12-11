package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.data.*
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageBreakerPersistenceTest {
    @Test fun settingsSurviveStorageAndOldDataDefaultsToOff() {
        val settings = DigitalWellbeingSettings(breaker = UsageBreakerSettings(true, setOf("video", "social"), listOf(3, 7), showDuringDnd = true))
        assertEquals(settings, DigitalWellbeingSettings.decode(settings.encode()))
        assertEquals(UsageBreakerSettings(), DigitalWellbeingSettings.decode("""{"enabled":true}""").breaker)
        // Removing every time is a choice, not missing data.
        val none = DigitalWellbeingSettings(breaker = UsageBreakerSettings(minutes = emptyList()))
        assertEquals(none, DigitalWellbeingSettings.decode(none.encode()))
    }
}
