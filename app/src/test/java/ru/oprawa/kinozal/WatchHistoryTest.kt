package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WatchHistoryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val events = mutableListOf<WatchEvent>()
    private var opened = 0
    private fun reporter(): suspend (WatchEvent) -> Unit {
        opened++
        return { events += it }
    }

    private val history = WatchHistory(scope, ::reporter)

    @After fun cleanup() = scope.cancel()

    private fun WatchHistory.play(now: Long, position: Long = now, live: Boolean = false) =
        sample(now, position, rendered = true, playing = true, live = live)

    @Test fun onlyEnabledSignedInPlaybackFromTheResolvedVideoIsEligible() {
        val f = Film("abc12345_-Z", "Sample", "Example")
        assertTrue(canReportWatch(f, f.id, true, true))
        assertTrue(canReportWatch(f.copy(short = true), f.id, true, true))
        assertFalse(canReportWatch(f, f.id, false, true))
        assertFalse(canReportWatch(f, f.id, true, false))
        assertFalse(canReportWatch(f, null, true, true))
        assertFalse(canReportWatch(f, "abc12345_-Y", true, true))
        assertFalse(canReportWatch(f.copy(id = "bad"), "bad", true, true))
        assertFalse(canReportWatch(f.copy(stream = "local.mp4"), f.id, true, true))
        assertFalse(canReportWatch(f.copy(youtube = false), f.id, true, true))
        assertFalse(canReportWatch(f.copy(kind = Kind.PLAYLIST), f.id, true, true))
        assertFalse(canReportWatch(f.copy(kind = Kind.CHANNEL), f.id, true, true))
    }

    @Test fun audioOnlyStillFramesBufferingAndBriefOpenDoNotEvenCreateAReporter() {
        for (t in 0L..4000 step 200) history.sample(t,t,false,true,false)
        for (t in 4200L..7000 step 200) history.sample(t,t,true,false,false)
        for (t in 7200L..10000 step 200) history.play(t,7000)
        history.interrupt()
        history.play(11000)
        history.play(11999)
        history.checkpoint()
        history.finish()
        history.play(12000)
        history.play(14000)
        assertEquals(0,opened)
        assertTrue(events.isEmpty())
    }

    @Test fun periodicProgressCountsPlaybackOnlyAndPauseDoesNotKeepReporting() {
        for (t in 0L..16000 step 200) history.play(t)
        assertEquals(1,events.size)
        assertTrue(events.single().first)
        assertFalse(events.single().live)
        history.checkpoint()
        history.checkpoint()
        for (t in 17000L..99000 step 1000) history.sample(t,16000,true,false,false)
        assertEquals(listOf(1000L,16000L), events.map { it.positionMs })
        for (t in 100000L..130000 step 1000) history.play(t,16000 + t - 100000)
        assertEquals(listOf(1000L,16000L,46000L), events.map { it.positionMs })
        history.play(130500,46500)
        history.finish()
        history.finish()
        assertTrue(events.last().final)
        assertEquals(46500L,events.last().positionMs)
        assertEquals(1,opened)
        assertEquals(1,events.count { it.first })
    }

    @Test fun discontinuitiesDoNotCountAsPlaybackOrPublishAnUnplayedDestination() {
        history.play(0)
        history.play(800)
        history.interrupt()
        history.play(1000,50000)
        history.play(1800,50800)
        history.play(1900,90000) // Missed discontinuity callback.
        history.play(2000,90100)
        assertTrue(events.isEmpty())
        history.play(2900,91000)
        history.interrupt()
        history.play(3000,350000)
        history.checkpoint()
        assertEquals(listOf(91000L,91000L),events.map { it.positionMs })
        history.play(4000,20000)
        history.play(4400,20400)
        history.interrupt()
        history.play(4500,280000)
        history.finish()
        assertEquals(20400L,events.last().positionMs)
        assertEquals(1,events.count { it.first })
    }

    @Test fun endAndReplayNeverInventTheDurationOrAnotherView() {
        history.play(0)
        history.play(1000)
        history.play(1400)
        history.checkpoint(ended = true)
        history.checkpoint(ended = true)
        history.interrupt()
        history.play(1800,0)
        history.play(2800,1000)
        history.finish()
        assertEquals(listOf(1000L,1400L,1000L),events.map { it.positionMs })
        assertEquals(listOf(false,true,true),events.map { it.final })
        assertEquals(1,events.count { it.first })
    }

    @Test fun livePlaybackSendsOneStartAndNoSlidingWindowPosition() {
        for (t in 0L..65000 step 1000) history.play(t,t + 600000,live = true)
        history.checkpoint()
        history.play(67000,1000)
        history.finish()
        assertTrue(events.single().first)
        assertTrue(events.single().live)
        assertEquals(0L,events.single().positionMs)
    }

    @Test fun slowNetworkKeepsTheInitialEventAndOnlyTheNewestPendingPosition() {
        val gate = CompletableDeferred<Unit>()
        val slow = WatchHistory(scope) {
            { event ->
                events += event
                if (event.first) gate.await()
            }
        }
        for (t in 0L..63000 step 1000) slow.play(t)
        slow.finish()
        assertTrue(events.single().first)
        gate.complete(Unit)
        assertEquals(listOf(1000L,63000L),events.map { it.positionMs })
        assertTrue(events.last().final)
    }

    @Test fun cancellingOrChangingAccountDropsAllPendingWrites() {
        for (logout in listOf(false,true)) {
            val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val gate = CompletableDeferred<Unit>()
            val slow = WatchHistory(owner) {
                { event ->
                    gate.await()
                    events += event
                }
            }
            slow.play(0)
            slow.play(1000)
            slow.checkpoint()
            if (logout) owner.cancel() else slow.cancel()
            gate.complete(Unit)
            slow.play(3000)
            slow.play(4000)
            slow.finish()
            owner.cancel()
        }
        assertTrue(events.isEmpty())
    }

    @Test fun initialNetworkFailureIsNotRetriedAfterSeekingOrReleasing() {
        val failing = WatchHistory(scope) {
            { event ->
                events += event
                throw IOException()
            }
        }
        for (t in 0L..65000 step 1000) failing.play(t)
        failing.interrupt()
        failing.play(66000,0)
        failing.play(67000,1000)
        failing.finish()
        assertTrue(events.single().first)
    }

    @Test fun aFailedCheckpointDoesNotBlockALaterFreshPoint() {
        val intermittent = WatchHistory(scope) {
            { event ->
                events += event
                if (!event.first && !event.final) throw IOException()
            }
        }
        for (t in 0L..32500 step 500) intermittent.play(t)
        intermittent.finish()
        assertEquals(listOf(1000L,31000L,32500L),events.map { it.positionMs })
        assertTrue(events.last().final)
    }
}
