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

    private fun WatchHistory.play(now: Long, position: Long = now, live: Boolean = false, duration: Long = 0) =
        sample(now, position, rendered = true, playing = true, live = live, durationMs = duration)

    private fun spans() = events.filterNot { it.first }.map { it.startMs to it.positionMs }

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
        assertEquals(2,events.size)
        assertTrue(events.first().first)
        assertFalse(events.first().live)
        history.checkpoint()
        history.checkpoint()
        for (t in 17000L..99000 step 1000) history.sample(t,16000,true,false,false)
        assertEquals(listOf(1000L,5000L,16000L), events.map { it.positionMs })
        for (t in 100000L..130000 step 1000) history.play(t,16000 + t - 100000)
        assertEquals(listOf(1000L,5000L,16000L,46000L), events.map { it.positionMs })
        history.play(130500,46500)
        history.finish()
        history.finish()
        assertTrue(events.last().final)
        assertEquals(46500L,events.last().positionMs)
        assertEquals(listOf(0L to 5000L,5000L to 16000L,16000L to 46000L,46000L to 46500L),spans())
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
        assertEquals(listOf(90000L to 91000L,20000L to 20400L),spans())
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
        for (t in 0L..65000 step 1000) history.play(t,t + 600000,live = true,duration = 800000)
        history.checkpoint()
        history.play(67000,1000)
        history.finish()
        assertTrue(events.single().first)
        assertTrue(events.single().live)
        assertEquals(0L,events.single().positionMs)
        assertEquals(0L,events.single().startMs)
        assertEquals(0L,events.single().durationMs)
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
        assertEquals(listOf(0L to 63000L),spans())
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

    @Test fun revokingConsentBeforeFirstProofNeverCreatesTheReporter() {
        history.play(0)
        history.play(900)
        history.cancel()
        history.play(1200)
        history.checkpoint()
        history.finish()
        assertEquals(0,opened)
        assertTrue(events.isEmpty())
    }

    @Test fun exitBetweenTicksSendsTheLastRealSampleOnlyOnce() {
        history.play(0,12500)
        history.play(1000,13500)
        history.play(1300,13800)
        history.play(1300,13800)
        history.play(1420,13920)
        history.finish()
        assertEquals(listOf(12500L to 13920L),spans())
        assertTrue(events.last().final)
        assertEquals(0L,events.last().durationMs)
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
        assertEquals(listOf(1000L,5000L,32500L),events.map { it.positionMs })
        assertEquals(5000L,events.last().startMs)
        assertTrue(events.last().final)
    }

    @Test fun startUsesObservedPositionAndRealDurationWithFastPlayback() {
        for (t in 0L..65000 step 500) history.play(t,40000 + 2 * t,duration = 250000)
        history.finish()
        assertEquals(40000L,events.first().startMs)
        assertEquals(42000L,events.first().positionMs)
        assertEquals(listOf(40000L to 50000L,50000L to 110000L,110000L to 170000L),spans())
        assertTrue(events.all { it.durationMs == 250000L })
    }

    @Test fun seeksBufferingAndAMissedDiscontinuityNeverBridgeAnUnwatchedRange() {
        history.play(0)
        history.play(1000)
        history.play(1600)
        history.interrupt()
        history.play(1700,80000)
        history.play(2000,80300)
        history.sample(2200,80300,true,false,false)
        history.play(6000,80300)
        history.play(6400,80700)
        history.play(6500,170000)
        history.play(6900,170400)
        history.play(7000,10000)
        history.finish()
        assertEquals(listOf(0L to 1600L,80000L to 80300L,80300L to 80700L,170000L to 170400L),spans())
        assertEquals(1,events.count { it.first })
    }

    @Test fun pendingIntervalsStaySeparateAcrossSeekAndPauseEvenIfNetworkIsSlow() {
        val gate = CompletableDeferred<Unit>()
        val slow = WatchHistory(scope) {
            { event ->
                events += event
                if (event.first) gate.await()
            }
        }
        for (t in 0L..7000 step 500) slow.play(t)
        slow.interrupt()
        slow.play(7100,58000)
        slow.play(7500,58400)
        slow.checkpoint()
        slow.play(10000,58400)
        slow.play(10500,58900)
        slow.finish()
        gate.complete(Unit)
        assertEquals(listOf(0L to 7000L,58000L to 58400L,58400L to 58900L),spans())
        assertTrue(events.last().final)
    }

    @Test fun lastFrameIsClampedToReportedMediaDurationAndOnlySentOnce() {
        history.play(0,6000,duration = 7900)
        history.play(1000,7000,duration = 7900)
        history.play(2000,8000,duration = 7900)
        history.checkpoint(ended = true)
        history.finish()
        assertEquals(listOf(6000L to 7900L),spans())
        assertTrue(events.last().final)
        assertEquals(7900L,events.last().durationMs)
    }
}
