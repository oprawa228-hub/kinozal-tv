package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class ShortVisitsTest {
    private val request = ShortSourceKey("short000001",TubeRoute.AUTO,1080,"ru")
    private val film = Film(request.id,"Первый","Автор",short=true)
    private fun source(item: Film = film) = TubePlayback(item,
        TubeTransport("https://example.invalid/media",null,null),emptyList(),null,emptyList())

    @Test fun neverReuseBeforeTheFirstFrameOrAcrossStreamSettings() {
        val history = ShortVisits()
        val first = source()
        history.resolved(request,first,1)
        assertNull(history.find(request,2))
        history.displayed(source(),3)
        assertNull(history.find(request,4))
        history.displayed(first,5)
        assertSame(first,history.find(request,6)?.source)
        for (different in listOf(request.copy(id="short000002"),request.copy(route=TubeRoute.PREFER_DIRECT),
            request.copy(cap=720),request.copy(language="en"))) assertNull(history.find(different,7))
        history.forget(request.id)
        assertNull(history.find(request,8))
    }

    @Test fun aReturnDoesNotRenewTheOriginalExpiry() {
        val history = ShortVisits()
        val first = source()
        history.resolved(request,first,200)
        history.displayed(first,300)
        history.resolved(request,first,40_000)
        history.displayed(first,40_300)
        assertSame(first,history.find(request,60_199)?.source)
        assertNull(history.find(request,60_200))
    }

    @Test fun aDisplayedShortCanReturnAfterAMinuteWhenTheServerAllowsIt() {
        val wall = 1_800_000_000_000L
        val playback = TubePlayback(film,TubeTransport(
            "https://example.invalid/hls/expire/1800003600/stream",null,null),emptyList(),null,emptyList())
        val visit = ShortVisit(request,playback,100,wall)
        assertTrue(visit.matches(request,61_100))
        assertTrue(visit.matches(request,180_100))
        assertFalse(visit.matches(request,240_100))
        assertFalse(visit.matches(request,99))
        assertFalse(visit.matches(request.copy(cap=480),61_100))
    }

    @Test fun aNearExpiryCutsTheWindowAndUnknownLinksKeepTheShortTimeout() {
        val wall = 1_800_000_000_000L
        assertEquals(5000L,displayedLifetime("https://example.invalid/hls?expire=1800000035&v=1",wall))
        assertEquals(0L,displayedLifetime("https://example.invalid/hls/expire/1800000029/list",wall))
        assertEquals(0L,displayedLifetime("https://example.invalid/hls?expire=1799999999",wall))
        assertEquals(60_000L,displayedLifetime("https://example.invalid/hls?expire=bad",wall))
        assertEquals(60_000L,displayedLifetime(null,wall))
    }

    @Test fun limitIsTwoRealClipsInTheCurrentVisit() {
        val history = ShortVisits()
        for (item in listOf(film.copy(short=false),film.copy(live=true),film.copy(scheduledAt=100),
            film.copy(id="short000002"))) {
            val result = source(item)
            history.resolved(request,result,1)
            history.displayed(result,2)
            assertNull(history.find(request,3))
        }
        val ordered = (1..3).map { request.copy(id="short00000$it") }
        ordered.forEach {
            val result = source(film.copy(id=it.id))
            history.resolved(it,result,4)
            history.displayed(result,5)
        }
        assertNull(history.find(ordered[0],6))
        assertNotNull(history.find(ordered[1],6))
        assertNotNull(history.find(ordered[2],6))
        history.clear()
        assertNull(history.find(ordered[2],7))
    }

    @Test fun loadingTimerCountsThroughStreamAndDecoderStartup() {
        assertEquals(1000L,shortLoadingDelay(100,100))
        assertEquals(350L,shortLoadingDelay(100,750))
        assertEquals(1L,shortLoadingDelay(100,1099))
        assertEquals(0L,shortLoadingDelay(100,1100))
        assertEquals(0L,shortLoadingDelay(100,5100))
    }
}
