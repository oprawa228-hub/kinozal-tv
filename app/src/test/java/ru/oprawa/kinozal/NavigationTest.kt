package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class NavigationTest {
    private val suggestions = List(15) { nasa.copy(id=it.toString().padStart(11,'0')) }

    @Test fun stripMovesOneAtATimeWithTheFirstSlotFocusedAndNeverWraps() {
        var focus = SuggestionFocus().restore(suggestions)
        assertEquals(4,focus.visible)
        assertEquals(focus,moveInSuggestions(focus,Remote.LEFT,suggestions))
        for(i in 1 until suggestions.size) {
            focus = checkNotNull(moveInSuggestions(focus,Remote.RIGHT,suggestions))
            assertEquals(i,focus.first)
            assertEquals(focus.first,focus.index)
            assertEquals(suggestions[i].key,focus.id)
        }
        assertEquals(focus,moveInSuggestions(focus,Remote.RIGHT,suggestions))
        assertEquals(13,moveInSuggestions(focus,Remote.LEFT,suggestions)?.first)
        assertNull(moveInSuggestions(focus,Remote.UP,suggestions))
        assertNull(moveInSuggestions(focus,Remote.BACK,suggestions))
    }

    @Test fun gridOpensOnSameVideoScrollsAndReturnsToStripBeforePlayback() {
        val strip = SuggestionFocus(7).restore(suggestions)
        val top = checkNotNull(moveInSuggestions(strip,Remote.DOWN,suggestions))
        assertEquals(8,top.visible)
        assertEquals(4,top.first)
        assertEquals(strip.id,top.id)
        assertEquals(strip,moveInSuggestions(top,Remote.UP,suggestions))
        val below = checkNotNull(moveInSuggestions(top,Remote.DOWN,suggestions))
        assertEquals(11,below.index)
        assertEquals(top,moveInSuggestions(below,Remote.UP,suggestions))
        val end = checkNotNull(moveInSuggestions(below,Remote.DOWN,suggestions))
        assertEquals(8,end.first)
        assertEquals(14,end.index)
        assertEquals(end,moveInSuggestions(end,Remote.DOWN,suggestions))
        val collapsed = checkNotNull(moveInSuggestions(end,Remote.BACK,suggestions))
        assertFalse(collapsed.expanded)
        assertEquals(end.index,collapsed.first)
        assertEquals(suggestions.last().key,collapsed.id)
        assertNull(moveInSuggestions(collapsed,Remote.BACK,suggestions))
    }

    @Test fun appendingToTheShelfKeepsTheChosenIdAndMakesTheNewPageReachable() {
        val start = suggestions.take(6)
        val strip = SuggestionFocus(5).restore(start)
        assertEquals(Remote.RIGHT,strip.retryKey(start.size))
        val grid = checkNotNull(moveInSuggestions(strip,Remote.DOWN,start))
        assertEquals(Remote.DOWN,grid.retryKey(start.size))
        assertEquals(grid,grid.restore(suggestions))
        assertNull(grid.retryKey(suggestions.size))
        assertEquals(9,moveInSuggestions(grid,Remote.DOWN,suggestions)?.index)
        assertEquals(6,moveInSuggestions(strip,Remote.RIGHT,suggestions)?.first)
        assertEquals(4,strip.restore(suggestions.drop(1)).index)
    }

    @Test fun emptyOrFailedSuggestionsLeaveThePlayerAccessibleAndCanRetry() {
        val empty = SuggestionFocus()
        assertEquals(empty,moveInSuggestions(empty,Remote.DOWN,emptyList()))
        assertEquals(Remote.OK,empty.retryKey(0))
        assertNull(moveInSuggestions(empty,Remote.UP,emptyList()))
        assertNull(moveInSuggestions(empty,Remote.BACK,emptyList()))
        assertEquals(listOf(google),forPlayback(beast,listOf(beast,google,nasa.channel()!!,lofi.copy(short=true),google)))
    }
    @Test fun changingRowsPreservesColumn() {
        assertEquals(3,nextIndex(1,Remote.DOWN,7,2))
        assertEquals(1,nextIndex(3,Remote.UP,7,2))
        assertEquals(4,nextIndex(2,Remote.DOWN,5,3))
        assertEquals(2,nextIndex(2,Remote.RIGHT,5,3))
        assertEquals(0,nextIndex(0,Remote.LEFT,5,2))
        assertEquals(0,nextIndex(0,Remote.DOWN,0,2))
    }
    @Test fun restoringAfterRefreshUsesKeyThenNearestIndex() {
        val before = listOf(beast,nasa,lofi)
        val chosen = before[1].key
        assertEquals(2,indexFor(listOf(games,beast,nasa,lofi),chosen,1))
        assertEquals(1,indexFor(listOf(beast,lofi),chosen,1))
        assertEquals(0,indexFor(listOf(beast),chosen,1))
        assertEquals(0,indexFor(emptyList(),chosen,1))
    }
    @Test fun neverResumeLastSecondOrEndedVideo() {
        assertEquals(0L,resumePoint(6000,10000,true))
        assertEquals(0L,resumePoint(9000,10000,false))
        assertEquals(0L,resumePoint(100,0,false))
        assertEquals(8999L,resumePoint(8999,10000,false))
    }
    @Test fun separateStorageIdentityForOriginAndKind() {
        val mirror = controls.first { it.id=="fmDvykGJqhs" }
        assertNotEquals(mirror.key,mirror.copy(youtube=true).key)
        assertNotEquals(nasa.key,nasa.copy(kind=Kind.CHANNEL).key)
        assertEquals(mirror,decodeFilms(encodeFilms(listOf(mirror))).single())
    }
    @Test fun profileListsRoundTripWithoutDuplicatesOrTrustingArbitraryStream() {
        val channel = nasa.channel()!!
        val mixed = listOf(channel,beast,nasa,iceland,google)
        assertEquals(mixed,decodeFilms(encodeFilms(mixed+mixed)))
        assertTrue(decodeFilms("invalid").isEmpty())
        assertTrue(decodeFilms("""[{"id":"custom","yt":false,"stream":"https://example.com/v"}]""").isEmpty())
    }
}
