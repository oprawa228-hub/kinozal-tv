package ru.oprawa.kinozal

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

// No IDs, tokens, URLs or implicit toString() containing playback details.
internal class WatchEvent(val first: Boolean, val live: Boolean, val positionMs: Long, val final: Boolean)

internal fun canReportWatch(film: Film, resolvedId: String?, signedIn: Boolean, enabled: Boolean) =
    signedIn && enabled && film.youtube && film.kind == Kind.VIDEO && film.stream.isBlank() &&
        resolvedId == film.id && Resource(Kind.VIDEO, film.id).valid

internal fun TvAccount.watchHistory(id: String): WatchHistory =
    WatchHistory(watchScope + Dispatchers.IO) { watchReporter(id) }

/**
 * One instance per actual player, sampled on the player thread. Opening a video, rendering a
 * paused frame or skipping to another timestamp cannot by itself create a history record.
 */
internal class WatchHistory(
    private val scope: CoroutineScope,
    private val reporter: () -> (suspend (WatchEvent) -> Unit)
) {
    private val points = Channel<WatchEvent>(Channel.CONFLATED)
    private var worker: Job? = null
    private var closed = false
    private var stream = false
    private var lastTime = -1L
    private var lastPosition = 0L
    private var played = 0L
    private var verified = -1L
    private var reported = -1L

    fun sample(now: Long, position: Long, rendered: Boolean, playing: Boolean, live: Boolean) {
        if (closed || !scope.isActive || (stream && worker != null)) return
        stream = stream || live
        if (!rendered || !playing || position < 0 || now < 0) {
            interrupt()
            return
        }
        val hasBaseline = lastTime >= 0
        val dt = now - lastTime
        val movement = position - lastPosition
        lastTime = now
        lastPosition = position
        if (!hasBaseline) return

        // Also reject jumps if a device misses a discontinuity callback. Count elapsed
        // playback, never the gap traversed by a seek, speed change or SponsorBlock.
        if (dt !in 1L..2000L || movement <= 0 || movement > 4 * dt + 150) {
            if (worker == null) played = 0
            return
        }
        played += minOf(dt, movement * 4)
        if (worker == null) {
            if (played < 1000) return
            played = 0
            start(WatchEvent(true, stream, if (stream) 0L else position, false))
        }
        if (!stream) {
            verified = position
            if (played >= 30000) publish(false)
        }
    }

    /** A seek, including an automatic one, must be followed by actual playback. */
    fun interrupt() {
        lastTime = -1
        if (worker == null) played = 0
    }

    fun checkpoint(ended: Boolean = false) {
        interrupt()
        if (!closed) publish(ended)
    }

    private fun publish(ended: Boolean) {
        if (stream || verified <= 0 || verified == reported || !scope.isActive) return
        if (points.trySend(WatchEvent(false, false, verified, ended)).isSuccess) {
            played = 0
            reported = verified
        }
    }

    // The initial event cannot be overwritten by a progress update. Keep just the newest
    // pending point when the network is slow. The account owns cancellation on sign-out.
    private fun start(first: WatchEvent) {
        worker = scope.launch {
            try {
                ensureActive()
                val send = reporter()
                ensureActive()
                send(first)
                if (!first.live) for (point in points) {
                    ensureActive()
                    try {
                        send(point)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Never retry an ambiguous write. A later fresh point is independent.
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Initial request failed. Playback remains independent of account history.
            } finally {
                points.cancel()
            }
        }
    }

    fun finish() {
        if (closed) return
        checkpoint(ended = true)
        closed = true
        points.close()
    }

    fun cancel() {
        closed = true
        worker?.cancel()
        points.cancel()
    }
}
