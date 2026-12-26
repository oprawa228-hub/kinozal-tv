package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class UhdSlidesTest {
    @Test fun anInterruptedPanKeepsTheActualVisibleDistance() {
        assertEquals(-478,slideStart(-972,0,494))
        assertEquals(-494,slideStart(0,-972,-494))
        assertEquals(612,slideStart(792,0,-180))
        assertEquals(720,slideStart(0,792,720))
        assertEquals(0,slideStart(0,792,-20))
    }

    @Test fun stalledSurfaceFallsBackAndASuccessStartsAFreshBudget() {
        val retry = FrameRetries()
        repeat(6) { assertTrue(retry.retry()) }
        assertFalse(retry.retry())
        retry.reset()
        assertTrue(retry.retry())
    }

    @Test fun scrollFollowsNativePixelsInsideATightBufferInEitherDirection() {
        for (size in listOf(4,664,972,1052,1084)) {
            val down = SlideBounds(size)
            val up = SlideBounds(-size)
            assertEquals(size,down.inset)
            assertEquals(0,up.inset)
            assertEquals(0,down.top(-1f))
            assertEquals(0,up.top(2f))
            assertEquals(-size,down.top(1f))
            assertEquals(-size,up.top(0f))
            for (step in 0..100) {
                val p = step / 100f
                for (bounds in listOf(up,down)) {
                    val y = bounds.top(p)
                    assertTrue(-y in 0..bounds.travel)
                    assertTrue(y + 2160 + bounds.travel >= 2160)
                }
                assertEquals(down.top(p).toFloat(), up.top(1f-p).toFloat(),1f)
            }
        }
    }

    @Test fun highlightedShelfKeepsBothNeighboursWithoutComposingInterveningRows() {
        assertEquals(0..3, shelfWindow(0,4,50,false))
        assertEquals(0..5, shelfWindow(1,4,50,true))
        assertEquals(0..4, shelfWindow(0,4,50,true))
        assertEquals(9..11, shelfWindow(9,4,12,false))
        assertEquals(148..153,shelfWindow(149,4,2000,true))
        assertEquals(148..157,shelfWindow(149,8,2000,true))
        assertEquals(0..0,shelfWindow(0,4,1,true))
        assertEquals(4..7,shelfWindow(4,4,40,false))
        assertEquals(3..7,shelfWindow(4,4,40,false,1084))
        assertEquals(4..8,shelfWindow(4,4,40,false,-1084))
    }

    @Test fun savedHintIsExclusiveToAnEmptyGuestShelfAfterLoading() {
        assertTrue(showSavedHelp(Page.LIBRARY,"saved",false,false,false))
        assertFalse(showSavedHelp(Page.LIBRARY,"saved",true,false,false))
        assertFalse(showSavedHelp(Page.LIBRARY,"saved",false,true,false))
        assertFalse(showSavedHelp(Page.LIBRARY,"saved",false,false,true))
        assertFalse(showSavedHelp(Page.LIBRARY,"later",false,false,false))
        assertFalse(showSavedHelp(Page.COLLECTION,"saved",false,false,false))
    }
}
