package ru.oprawa.kinozal

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class NativeChaptersTest {
    @Test fun chapterBoundariesAreOrderedAndInsideDuration() {
        val text = "Introduction\r\n00:00 Intro\r\n00:44 Sponsor\n01:45 – Topic\n00:44 Repeat\n01:45 Duplicate\n30:00 End"
        assertEquals(listOf(NativeChapter(0,"Intro"),NativeChapter(44000,"Sponsor"),NativeChapter(105000,"Topic")),
            parseChapters(text,1800000))
    }

    @Test fun invalidLinesDoNotCreateFakeNavigation() {
        assertTrue(parseChapters("No times at all",30000).isEmpty())
        assertTrue(parseChapters("0:33 Not the start\n00:57 Item",120000).isEmpty())
        assertTrue(parseChapters("00:00 Intro\n00:69 Invalid",120000).isEmpty())
        assertTrue(parseChapters("0:00 Intro\n0:20 End",0).isEmpty())
    }

    @Test fun hourScaleTimestampsUseMilliseconds() {
        val chapters = parseChapters("0:00 Intro\n1:08:42 – Глава",7200000)
        assertEquals(NativeChapter(4122000L,"Глава"),chapters.last())
    }

    @Test fun tileSelectionIsClampedAtBothEnds() {
        val layout = SpriteLayout(2112,1188,16000,192,108)
        assertTrue(layout.valid())
        assertEquals(0,layout.offset(-1000).x)
        assertEquals(0,layout.offset(15999).x)
        assertEquals(192,layout.offset(16000).x)
        assertEquals(108,layout.offset(176000).y)
        assertEquals(1920,layout.offset(9999999).x)
        assertEquals(1080,layout.offset(9999999).y)
    }

    @Test fun wideAndLetterboxedSpritesAreCroppedWithinTheCurrentTile() {
        val tv = IntSize(416,234)
        assertEquals(IntSize(320,180), chapterCrop(IntSize(320,180),tv))
        assertEquals(IntSize(160,90), chapterCrop(IntSize(160,120),tv))
        assertEquals(IntSize(160,90), chapterCrop(IntSize(200,90),tv))
    }

    @Test fun invalidGridsAreNotDecoded() {
        assertFalse(SpriteLayout(2200,1188,16000,192,108).valid())
        assertFalse(SpriteLayout(2112,1188,0,192,108).valid())
        assertFalse(SpriteLayout(2112,1188,16000,0,108).valid())
        assertFalse(SpriteLayout(99999,1188,16000,192,108).valid())
    }
}
