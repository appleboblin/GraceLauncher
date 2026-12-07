package com.galaxyrio.gracelauncher.data

import com.galaxyrio.gracelauncher.data.icons.IconPackStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import java.time.LocalDate

class LauncherCatalogMemoryTest {
    private fun app(key: String): LauncherApp = mock(LauncherApp::class.java).also {
        `when`(it.key).thenReturn(key)
    }

    private fun snapshot(entries: List<LauncherApp>) = LauncherCatalogMemory.Snapshot(
        key = "cache-key",
        entryKeys = emptyMap(),
        repositoryRevision = 1,
        iconPackRevision = 1,
        profiles = LauncherProfileSnapshot(emptyList(), complete = true),
        day = LocalDate.of(2026, 12, 7),
        shortcutAccess = true,
        entries = entries,
        iconPackStatus = IconPackStatus.System,
        complete = true,
    )

    @Test fun shownShortcutIsStoredOnceWhenItIsAlsoInTheShortcutRows() {
        val shortcut = app("shortcut:app.vanadium.browser/3d29ab83-010a-4ef4-934a-6eae8c9ef9e2")
        val ordinary = app("app.vanadium.browser/BrowserActivity")

        LauncherCatalogMemory.publish(snapshot(listOf(ordinary, shortcut, shortcut)))

        assertEquals(listOf(ordinary.key, shortcut.key),
            LauncherCatalogMemory.read("cache-key")!!.entries.map(LauncherApp::key))
    }
}
