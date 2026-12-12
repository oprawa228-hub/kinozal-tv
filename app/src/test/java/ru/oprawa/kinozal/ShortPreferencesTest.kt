package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.Setting.*

class ShortPreferencesTest {
    @Test fun panelAndMenuChoicesPersistIndependentlyOfRepeatHintAndBoost() {
        assertEquals(listOf("По OK","2 секунды","Всегда"),SHORT_PANEL.options())
        assertEquals(listOf("Выкл.","Без звука","Со звуком"),SHORT_PREVIEW.options())
        for (mode in ShortPanelMode.entries) {
            val (key,value) = requireNotNull(SHORT_PANEL.choice(mode.ordinal,null))
            assertEquals("shortPanel",key)
            assertEquals(mode,ShortPanelMode.read(value as Int))
        }
        for (mode in ShortPreviewMode.entries) {
            val (key,value) = requireNotNull(SHORT_PREVIEW.choice(mode.ordinal,null))
            assertEquals("shortPreview",key)
            assertEquals(mode,ShortPreviewMode.read(value as Int))
        }
        assertEquals("shortAhead",AHEAD.toggle)
        assertTrue(AHEAD.default)
        assertEquals("shortHint",HINT.toggle)
        assertEquals("shortRepeat" to false,REPEAT.choice(0,null))
        assertEquals("shortBoost" to 2,BOOST.choice(2,null))
    }

    @Test fun unknownValuesNeverStartAudioOrExposeThePanel() {
        for (invalid in listOf(-1,3,Int.MAX_VALUE)) {
            assertEquals(ShortPanelMode.ON_OK,ShortPanelMode.read(invalid))
            assertEquals(ShortPreviewMode.MUTED,ShortPreviewMode.read(invalid))
        }
    }

    @Test fun menuExampleWaitsBeforeShowingTheSelectedAudioMode() {
        for (mode in listOf(ShortPreviewMode.SOUND,ShortPreviewMode.MUTED)) {
            assertNull(shortMenuPlayhead(799L,mode,true))
            assertEquals(0L,requireNotNull(shortMenuPlayhead(800L,mode,true)))
            assertEquals(500L,requireNotNull(shortMenuPlayhead(1300L,mode,true)))
            assertEquals(shortMenuPlayhead(0L,mode,false),shortMenuPlayhead(1300L,mode,false))
            assertNotNull(shortMenuPlayhead(0L,mode,false))
        }
        for (motion in listOf(true,false)) assertNull(shortMenuPlayhead(8000L,ShortPreviewMode.OFF,motion))
    }

    @Test fun timedPanelCountsDownAndReopensAtEachNewClip() {
        fun frame(t: Long) = shortPanelFrame(t,ShortPanelMode.TWO_SECONDS,true)
        for (start in listOf(0L,4000L,8000L)) {
            assertEquals(ShortPanelFrame(true,false,2),frame(start))
            assertEquals(ShortPanelFrame(true,false,1),frame(start+1000L))
            assertTrue(frame(start+1999L).visible)
            assertEquals(ShortPanelFrame(false,false,0),frame(start+2000L))
            assertFalse(frame(start+3999L).visible)
        }
    }

    @Test fun manualPanelOpensOnlyOnIllustratedOkAndAlwaysModeStaysVisible() {
        fun frame(t: Long) = shortPanelFrame(t,ShortPanelMode.ON_OK,true)
        assertFalse(frame(0).visible)
        assertTrue(frame(1200).okPressed)
        assertTrue(frame(1200).visible)
        assertFalse(frame(2000).okPressed)
        assertTrue(frame(2000).visible)
        assertFalse(frame(4000).visible)
        for (t in 0L..8000L step 100) {
            assertEquals(ShortPanelFrame(true,false,0),shortPanelFrame(t,ShortPanelMode.ALWAYS,true))
        }
    }

    @Test fun stillExamplesRemainStableAndDistinctForAllThreePanelModes() {
        val samples = ShortPanelMode.entries.map { mode ->
            val first = shortPanelFrame(0L,mode,false)
            assertEquals(first,shortPanelFrame(2850L,mode,false))
            first
        }
        assertEquals(3,samples.distinct().size)
    }
}
