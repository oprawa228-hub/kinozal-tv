package ru.oprawa.kinozal

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.NativePanel.*
import ru.oprawa.kinozal.PlayerButton.*
import ru.oprawa.kinozal.PlayerGesture.*

class PlayerRemoteTest {
    private val chapters = listOf(0L,30000L,90000L,145000L).map { NativeChapter(it,"") }

    @Test fun physicalMediaKeysUseTheIntendedAction() {
        assertEquals(NEXT, playerButton(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(NEXT, playerButton(KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD))
        assertEquals(PREVIOUS, playerButton(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertEquals(PREVIOUS, playerButton(KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD))
        assertEquals(FORWARD, playerButton(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        assertEquals(FORWARD, playerButton(KeyEvent.KEYCODE_MEDIA_STEP_FORWARD))
        assertEquals(REWIND, playerButton(KeyEvent.KEYCODE_MEDIA_REWIND))
        assertEquals(REWIND, playerButton(KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD))
        assertNull(playerButton(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertNull(playerButton(KeyEvent.KEYCODE_DPAD_CENTER))
        assertNull(playerButton(KeyEvent.KEYCODE_BACK))
    }

    @Test fun oneArrowStartsPreviewButButtonsRemainNavigable() {
        for (button in listOf(LEFT,RIGHT)) {
            assertEquals(SCRUB,playerGesture(button,HIDDEN,false,false,0))
            assertEquals(SCRUB,playerGesture(button,SEEK,false,false,0))
            assertEquals(PASS,playerGesture(button,BAR,false,false,0))
            assertEquals(PASS,playerGesture(button,CHAPTERS,false,false,0))
        }
        assertEquals(SCRUB,playerGesture(FORWARD,BAR,false,false,0))
        assertEquals(SCRUB,playerGesture(REWIND,BAR,false,false,0))
        assertEquals(22345L,seekCursor(12345,200000,1,0))
        assertEquals(2345L,seekCursor(12345,200000,-1,0))
    }

    @Test fun noPlayerInterceptionInShortsLiveOrReadingAndMenus() {
        for (button in PlayerButton.entries) {
            for (panel in NativePanel.entries) {
                assertEquals(PASS,playerGesture(button,panel,true,false,0))
                assertEquals(PASS,playerGesture(button,panel,false,true,0))
            }
            for (panel in listOf(CHOICES,DISCUSSION,INFO)) {
                assertEquals(PASS,playerGesture(button,panel,false,false,0))
            }
        }
    }

    @Test fun acceleratedStepsAreBoundedAndDoNotOverflow() {
        val expected = mapOf(0L to 10000L,1299L to 10000L,1300L to 20000L,2400L to 30000L,4000L to 60000L)
        for ((time,step) in expected) {
            assertEquals(100000L + step,seekCursor(100000,500000,1,time))
            assertEquals(100000L - step,seekCursor(100000,500000,-1,time))
        }
        assertEquals(0L,seekCursor(500,5000,-1,2000))
        assertEquals(5000L,seekCursor(100,5000,1,5000))
        assertEquals(0L,seekCursor(100,-1,1,5000))
        assertEquals(Long.MAX_VALUE,seekCursor(Long.MAX_VALUE-5,Long.MAX_VALUE,1,5000))
    }

    @Test fun releaseStopsMovementWithoutAnExtraStep() {
        val calls = mutableListOf<Long>()
        val target = PlayerInput { key, elapsed ->
            assertEquals(RIGHT,key)
            calls += elapsed
            true
        }
        val hold = PlayerHold()
        assertTrue(hold.start(KeyEvent.KEYCODE_DPAD_RIGHT,target,1000))
        assertTrue(hold.owns(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertFalse(hold.owns(KeyEvent.KEYCODE_DPAD_LEFT))
        assertTrue(hold.repeat(target,1419))
        assertEquals(listOf(0L),calls)
        assertTrue(hold.repeat(target,1420))
        assertTrue(hold.repeat(target,2400))
        hold.cancel()
        assertFalse(hold.repeat(target,5000))
        assertEquals(listOf(0L,420L,1400L),calls)
    }

    @Test fun changingThePlayerOrOpeningAnOverlayStopsTheOriginalHold() {
        val calls = mutableListOf<PlayerButton>()
        val target = PlayerInput { key,_ -> calls += key; true }
        val other = PlayerInput { _,_ -> error("repeat must not transfer") }
        val hold = PlayerHold()
        assertTrue(hold.start(KeyEvent.KEYCODE_DPAD_RIGHT,target,0))
        assertFalse(hold.repeat(other,500))
        assertFalse(hold.repeat(target,900))
        assertTrue(hold.start(KeyEvent.KEYCODE_DPAD_LEFT,target,1000))
        assertFalse(hold.repeat(null,1500))
        assertFalse(hold.owns(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(listOf(RIGHT,LEFT),calls)
    }

    @Test fun changingDirectionResetsAccelerationAndReachingAnEdgeStopsRepeats() {
        val calls = mutableListOf<Pair<PlayerButton,Long>>()
        val target = PlayerInput { key,time ->
            calls += key to time
            key != LEFT || time == 0L
        }
        val hold = PlayerHold()
        assertTrue(hold.start(KeyEvent.KEYCODE_DPAD_RIGHT,target,0))
        assertTrue(hold.repeat(target,5000))
        assertTrue(hold.start(KeyEvent.KEYCODE_DPAD_LEFT,target,5100))
        assertFalse(hold.repeat(target,5520))
        assertTrue(hold.owns(KeyEvent.KEYCODE_DPAD_LEFT))
        assertFalse(hold.repeating)
        assertFalse(hold.repeat(target,5900))
        assertEquals(listOf(RIGHT to 0L,RIGHT to 5000L,LEFT to 0L,LEFT to 420L),calls)
    }

    @Test fun nextAndPreviousMeanAdjacentChaptersNotRepeatedSeeks() {
        assertEquals(90000L,chapterTarget(chapters,30000,200000,1))
        assertEquals(30000L,chapterTarget(chapters,120000,200000,-1))
        assertEquals(0L,chapterTarget(chapters,10000,200000,-1))
        assertNull(chapterTarget(chapters,0,200000,-1))
        assertNull(chapterTarget(chapters,145000,200000,1))
        assertNull(chapterTarget(chapters,90000,145000,1))
        assertNull(chapterTarget(emptyList(),10000,200000,-1))
        val hold = PlayerHold()
        val owner = PlayerInput { _,_ -> true }
        assertTrue(hold.start(KeyEvent.KEYCODE_MEDIA_NEXT,owner,0))
        assertTrue(hold.owns(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertFalse(hold.repeating)
        assertFalse(hold.repeat(owner,1000))
        hold.cancel()
        assertFalse(hold.owns(KeyEvent.KEYCODE_MEDIA_NEXT))
    }

    @Test fun chapterKeysRespectExistingPreviewAndArrowsCannotReopenAfterCancel() {
        for (key in listOf(NEXT,PREVIOUS)) {
            assertEquals(CHAPTER_PREVIEW,playerGesture(key,SEEK,false,false,0))
            assertEquals(CHAPTER_FOCUS,playerGesture(key,CHAPTERS,false,false,0))
            assertEquals(CHAPTER_SEEK,playerGesture(key,HIDDEN,false,false,0))
            assertEquals(CHAPTER_SEEK,playerGesture(key,BAR,false,false,0))
        }
        assertEquals(PASS,playerGesture(LEFT,HIDDEN,false,false,800))
        assertEquals(PASS,playerGesture(FORWARD,BAR,false,false,800))
        assertEquals(SCRUB,playerGesture(RIGHT,SEEK,false,false,800))
    }
}
