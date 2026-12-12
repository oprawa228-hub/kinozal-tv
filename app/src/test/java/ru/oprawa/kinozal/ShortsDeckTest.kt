package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ShortsDeckTest {
    private val rows = (1..4).map { Film("short00000$it","№$it","Автор",short=true) }
    private val key = ShortSourceKey(rows[0].id, TubeRoute.AUTO,1080,"ru")

    private fun source(film: Film = rows[0]) =
        TubePlayback(film,TubeTransport("https://example.invalid/media",null,null),emptyList(),null,emptyList())

    @Test fun delayedPreviewNeverStartsWhenTheViewerLeftOrAlreadyPressedBack() {
        for(mode in ShortPreviewMode.entries) {
            assertFalse(previewAllowed(mode,false,true,false))
            assertFalse(previewAllowed(mode,true,true,true))
            assertFalse(previewAllowed(mode,true,false,false))
            assertEquals(mode != ShortPreviewMode.OFF,previewAllowed(mode,true,true,false))
        }
    }

    @Test fun twoSecondAndAlwaysModesAreIndependentOfTheOrdinaryVideoTimeout() {
        assertEquals(0L,shortPanelTimeout(ShortPanelMode.ALWAYS,5))
        assertEquals(2000L,shortPanelTimeout(ShortPanelMode.TWO_SECONDS,0))
        assertEquals(3000L,shortPanelTimeout(ShortPanelMode.ON_OK,3))
    }

    @Test fun restorePositionByIdAndNeverJumpFromUnknownIdToFirst() {
        assertEquals(2,shortAt(rows,Selection(rows[2].key,1)))
        assertEquals(3,shortAt(rows,Selection("missing",7)))
        assertNull(shortNeighbor(rows,"missing",1))
        assertNull(shortNeighbor(rows,rows.first().id,-1))
        assertNull(shortNeighbor(rows,rows.last().id,1))
        assertEquals(rows[1],shortNeighbor(rows,rows[2].id,-1))
        assertEquals(rows[3],shortNeighbor(rows,rows[2].id,1))
    }

    @Test fun onlyOneRequestPerTargetAndPreparedSourceIsConsumedOnlyOnce() = runBlocking {
        val warm = ShortWarmup(this)
        val ready = source()
        warm.stage(key,1) { ready }
        warm.stage(key,10) { error("duplicate") }
        assertSame(ready,warm.take(key,20))
        assertNull(warm.take(key,21))
    }

    @Test fun aChangeOfDirectionCancelsWorkAndNeverReturnsTheWrongVideo() = runBlocking {
        val warm = ShortWarmup(this)
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        warm.stage(key,1) {
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled = true }
        }
        started.await()
        val other = key.copy(id=rows[1].id)
        warm.stage(other,2) { source() }
        assertNull(warm.take(other,3))
        assertTrue(cancelled)
    }

    @Test fun expiredSourcesLanguageQualityAndRouteChangesFallBackToFreshResolution() = runBlocking {
        val warm = ShortWarmup(this)
        for(variant in listOf(key.copy(language="fr"),key.copy(cap=480),key.copy(route=TubeRoute.ONLY_DIRECT))) {
            warm.stage(key,1) { source() }
            assertNull(warm.take(variant,3))
        }
        warm.stage(key,1) { source() }
        assertNull(warm.take(key,60002))
        warm.stage(key,1) { throw java.io.IOException() }
        assertNull(warm.take(key,10))
        warm.stage(key,1) { source(rows[0].copy(live=true)) }
        assertNull(warm.take(key,11))
    }

    @Test fun cancellationOfTheConsumerCancelsAnInFlightResolution() = runBlocking {
        val warm = ShortWarmup(this)
        val stopped = CompletableDeferred<Unit>()
        warm.stage(key,0) { try { awaitCancellation() } finally { stopped.complete(Unit) } }
        yield()
        val waiting = launch(start=CoroutineStart.UNDISPATCHED) { warm.take(key,1) }
        waiting.cancelAndJoin()
        withTimeout(1500) { stopped.await() }
        assertNull(warm.take(key,2))
    }
}
