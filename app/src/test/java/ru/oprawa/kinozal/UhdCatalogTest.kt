package ru.oprawa.kinozal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UhdCatalogTest {
    @Test fun onlyStreamerWithFullHdWindowAndActiveUhdOutputUsesTheSurface() {
        assertTrue(supportsUhdCatalog("kirkwood", 320, 1920, 1080, 3840, 2160))
        assertFalse(supportsUhdCatalog("other", 320, 1920, 1080, 3840, 2160))
        assertFalse(supportsUhdCatalog("kirkwood", 240, 1920, 1080, 3840, 2160))
        assertFalse(supportsUhdCatalog("kirkwood", 320, 3840, 2160, 3840, 2160))
        assertFalse(supportsUhdCatalog("kirkwood", 320, 1920, 1080, 1920, 1080))
        assertFalse(supportsUhdCatalog("kirkwood", 320, 1920, 1080, 4096, 2160))
        assertFalse(supportsUhdCatalog("kirkwood", 320, 1920, 1024, 3840, 2160))
    }

    @Test fun neverCoverPlayerOrShortsWithAnOpaqueLayer() {
        for (area in Area.entries) {
            assertFalse(catalogScene(true, false, area))
            assertFalse(catalogScene(false, true, area))
        }
    }

    @Test fun catalogAndSettingsUseUhdButAndroidInputStaysInTheStandardWindow() {
        for (area in listOf(Area.HERO, Area.MENU, Area.WALL, Area.GRID, Area.SETTINGS, Area.ACCOUNT)) {
            assertTrue(catalogScene(false, false, area))
        }
        for (area in listOf(Area.SEARCH, Area.FIND, Area.WITHIN)) {
            assertFalse(catalogScene(false, false, area))
        }
    }
}
