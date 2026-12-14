package ru.oprawa.kinozal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UhdRedrawTest {
    private val scheduled = mutableListOf<Pair<Runnable, Long>>()
    private var draws = 0
    private var completions = 0
    private val callback = Runnable { completions++ }
    private val redraw = UhdRedraw(
        later = { task, at -> scheduled.add(task to at) },
        remove = { task -> scheduled.removeAll { it.first === task } },
        request = { draws++ }
    )

    private fun drain() {
        while (scheduled.isNotEmpty()) {
            val next = scheduled.minBy { it.second }
            scheduled.remove(next)
            next.first.run()
            check(draws < 20) { "Unexpected render loop" }
        }
    }

    @Test fun oneImmediateAndThreeDelayedRequestsOnly() {
        redraw.start()
        assertEquals(1, draws)
        assertEquals(listOf(160L, 450L, 900L), scheduled.map { it.second })
        drain()
        assertEquals(4, draws)
    }

    @Test fun postedFrameCompletesCallbacksWithoutCancellingTransitionRetries() {
        redraw.start(callback)
        redraw.start(callback)
        assertEquals(0, completions)
        redraw.posted()
        redraw.posted()
        assertEquals(2, completions)
        assertEquals(listOf(160L, 450L, 900L), scheduled.map { it.second })
        drain()
        assertEquals(5, draws)
    }

    @Test fun hiddenSurfaceCancelsRetriesAndReleasesCallbacksExactlyOnce() {
        redraw.start(callback)
        redraw.stop()
        redraw.stop()
        redraw.posted()
        assertTrue(scheduled.isEmpty())
        assertEquals(1, completions)
        assertEquals(1, draws)
    }

    @Test fun lostFocusCancelsDrawsAndStalledSyncIsReleasedByWatchdog() {
        redraw.start(callback)
        redraw.cancelRetries()
        assertEquals(listOf(1200L), scheduled.map { it.second })
        drain()
        redraw.posted()
        assertEquals(1, draws)
        assertEquals(1, completions)
    }
}
