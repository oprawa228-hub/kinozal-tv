package ru.oprawa.kinozal

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

// No IDs, tokens, URLs or implicit toString() containing playback details.
internal class WatchEvent(
    val first: Boolean, val live: Boolean, val positionMs: Long, val final: Boolean,
    val startMs: Long = positionMs, val durationMs: Long = 0
)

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
    private val points = Channel<List<WatchEvent>>(Channel.CONFLATED)
    private var worker: Job? = null
    private var closed = false
    private var stream = false
    private var lastTime = -1L
    private var lastPosition = 0L
    private var played = 0L
    private var spanStart = 0L
    private var length = 0L
    private var continuing = false
    private var interval = 5000L

    fun sample(now: Long, position: Long, rendered: Boolean, playing: Boolean, live: Boolean, durationMs: Long = 0) {
        if (closed || !scope.isActive || worker?.isCompleted == true || (stream && worker != null)) return
        stream = stream || live
        if (!rendered || !playing || position < 0 || now < 0) {
            interrupt()
            return
        }
        if (!stream && durationMs > 0) {
            if (lastTime >= 0 && lastPosition > durationMs) interrupt()
            length = durationMs
        }
        val at = if (!stream && length > 0) minOf(position,length) else position
        val dt = now - lastTime
        val movement = at - lastPosition
        if (dt == 0L && movement == 0L) return

        // A missing seek callback must not turn a jump into watch time. The player
        // supports 0.5x to 2x, with some tolerance for timestamp quantisation.
        if (lastTime < 0 || dt !in 1L..2000L || movement < 0 || movement > 2 * dt + 150) {
            if (lastTime >= 0) interrupt()
            lastTime = now
            spanStart = at
            lastPosition = at
            return
        }
        lastTime = now
        if (movement == 0L) {
            if (worker == null) {
                played = 0
                spanStart = at
            }
            return
        }
        lastPosition = at
        played += minOf(dt, movement * 2)
        if (worker == null) {
            if (played < 1000) return
            start(if (stream) WatchEvent(true, true, 0, false)
                else WatchEvent(true, false, at, false, spanStart, length))
        }
        if (played >= interval) publish(false)
    }

    /** A seek, including an automatic one, must be followed by actual playback. */
    fun interrupt() = checkpoint()

    fun checkpoint(ended: Boolean = false) {
        if (closed) return
        publish(ended)
        lastTime = -1
        played = 0
        continuing = false
    }

    private fun publish(ended: Boolean) {
        if (stream || worker?.isActive != true || lastTime < 0 || lastPosition <= spanStart || !scope.isActive) return
        // Only the player thread produces batches. Coalesce consecutive checkpoints
        // while offline, but never bridge a pause, a replay or a skipped range.
        val pending = points.tryReceive().getOrNull().orEmpty()
        val previous = pending.lastOrNull()?.takeIf { continuing && it.positionMs == spanStart && !it.final }
        val from = previous?.startMs ?: spanStart
        val point = WatchEvent(false, false, lastPosition, ended, from, length)
        val keep = if (previous != null) pending.dropLast(1) else pending.takeLast(3)
        if (points.trySend(keep + point).isSuccess) {
            played = 0
            interval = 30000
            continuing = true
            spanStart = lastPosition
        }
    }

    // The initial event cannot be overwritten by a progress update. The account
    // owns cancellation on sign-out, including any pending batch in memory.
    private fun start(first: WatchEvent) {
        worker = scope.launch {
            try {
                ensureActive()
                val send = reporter()
                ensureActive()
                send(first)
                if (!first.live) for (batch in points) for (point in batch) {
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
