package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class NavigationTest {
    @Test fun upLeavesOnlyTheFirstRowOfThePlaybackGuide() {
        assertNull(moveInGuide(0, Remote.UP, 4, true))
        assertEquals(0, moveInGuide(1, Remote.UP, 4, true))
        assertEquals(0, moveInGuide(0, Remote.UP, 4, false))
        assertEquals(1, moveInGuide(0, Remote.DOWN, 4, true))
        assertNull(moveInGuide(0, Remote.UP, 1, true))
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
