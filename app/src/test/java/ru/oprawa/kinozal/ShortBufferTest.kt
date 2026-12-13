package ru.oprawa.kinozal

import java.io.Closeable
import org.junit.Assert.*
import org.junit.Test

class ShortBufferTest {
    private val film = Film("short000001","Short","Author",length=120000L,short=true)
    private fun source(f: Film = film) = TubePlayback(f,
        TubeTransport("https://example.invalid/video.m3u8",null,null),emptyList(),null,emptyList())
    private class Resource : Closeable {
        var releases = 0
        override fun close() { releases++ }
    }

    @Test fun thePlayerTakesOwnershipOfTheExactResumedSourceOnlyOnce() {
        val slot = ShortBufferSlot<Resource>()
        val playback = source()
        val segment = Resource()
        slot.stage(playback,66835) { segment }
        assertSame(segment, slot.claim(playback,66835))
        assertNull(slot.claim(playback,66835))
        slot.clear()
        assertEquals(0,segment.releases)
    }

    @Test fun newUrlOrChangedResumePointDropsStaleSamplesEvenForSameId() {
        val slot = ShortBufferSlot<Resource>()
        val playback = source()
        val first = Resource()
        slot.stage(playback,1000) { first }
        assertNull(slot.claim(source(),1000))
        assertEquals(1,first.releases)
        val second = Resource()
        slot.stage(playback,1000) { second }
        assertNull(slot.claim(playback,0))
        assertEquals(1,second.releases)
    }

    @Test fun fastScrollingAndClosingNeverLeakThePreviousSlot() {
        val slot = ShortBufferSlot<Resource>()
        val first = Resource()
        val second = Resource()
        slot.stage(source(),0) { first }
        slot.stage(source(film.copy(id="short000002")),0) { second }
        assertEquals(1,first.releases)
        slot.clear()
        slot.clear()
        assertEquals(1,second.releases)
    }

    @Test fun liveLongFormAndInvalidPositionsDoNotOpenSpeculativeStreams() {
        val slot = ShortBufferSlot<Resource>()
        slot.stage(source(film.copy(live=true)),0) { error("live") }
        slot.stage(source(film.copy(short=false)),0) { error("long form") }
        slot.stage(source(),-1) { error("negative") }
        slot.stage(source(),film.length) { error("end") }
    }

    @Test fun currentClipGetsPriorityWhenRunningLowUnlessAlreadyBufferedToTheEnd() {
        assertFalse(canBufferShort(0,0))
        assertFalse(canBufferShort(2500,10000))
        assertFalse(canBufferShort(500,-1))
        assertTrue(canBufferShort(3000,60000))
        assertTrue(canBufferShort(1500,1550))
    }
}
