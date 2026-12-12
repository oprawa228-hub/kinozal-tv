package ru.oprawa.kinozal

/** Measure DVR delay from the start position the live button would actually seek to.
 * HLS already allows for network delay there. A negative default means it is unknown. */
internal fun behindBroadcast(defaultMs: Long, positionMs: Long): Long {
    if (defaultMs <= 0 || positionMs < 0 || positionMs >= defaultMs) return 0
    return (defaultMs - positionMs).takeIf { it >= 6_000 } ?: 0L
}

internal enum class LiveProblem { WINDOW, NETWORK, STALLED, EXPIRED, UNAVAILABLE }
internal enum class LiveAction { EDGE, REFRESH }
internal class LiveAttempt(val number: Int, val action: LiveAction, val dueAt: Long) {
    val label get() = if (action == LiveAction.EDGE && number == 1) "Возвращаемся к эфиру…"
        else "Восстанавливаем эфир · $number из $LIVE_ATTEMPTS"
}

private const val LIVE_ATTEMPTS = 3
private const val STALL_MS = 15_000L
private const val HEALTHY_MS = 60_000L

/** One budget per viewing session, including failures of replacement playlists. */
internal class LiveRecovery(private val refreshable: Boolean) {
    var pending: LiveAttempt? = null
        private set
    var terminal = false
        private set
    private var attempts = 0
    private var stalledSince = -1L
    private var movingSince = -1L
    private var previousPosition = -1L

    private fun resetTimers() {
        stalledSince = -1
        movingSince = -1
        previousPosition = -1
    }

    fun fail(problem: LiveProblem, now: Long): LiveAttempt? {
        if (terminal) return null
        if (problem == LiveProblem.UNAVAILABLE || problem == LiveProblem.EXPIRED && !refreshable) {
            finish()
            return null
        }
        pending?.let { return it }
        if (attempts >= LIVE_ATTEMPTS) {
            finish()
            return null
        }
        resetTimers()
        attempts++
        val renew = refreshable && (problem == LiveProblem.EXPIRED || attempts > 1)
        val delay = when {
            attempts == 3 -> 5000L
            attempts == 2 -> 2000L
            problem == LiveProblem.NETWORK -> 1000L
            else -> 0L
        }
        return LiveAttempt(attempts, if (renew) LiveAction.REFRESH else LiveAction.EDGE, now + delay)
            .also { pending = it }
    }

    /** Do not consume a queued repair while paused, suppressed or in the background. */
    fun take(now: Long, allowed: Boolean): LiveAttempt? {
        val next = pending ?: return null
        if (!allowed || terminal || now < next.dueAt) return null
        pending = null
        resetTimers()
        return next
    }

    /** Detect both endless buffering and a READY player whose media clock stopped. */
    fun stalled(now: Long, position: Long, enabled: Boolean, buffering: Boolean): Boolean {
        if (!enabled || terminal || pending != null) {
            resetTimers()
            return false
        }
        val moving = !buffering && previousPosition >= 0 && previousPosition != position
        previousPosition = position
        if (moving) {
            stalledSince = -1
            if (movingSince < 0) movingSince = now
            if (now - movingSince >= HEALTHY_MS) attempts = 0
            return false
        }
        movingSince = -1
        if (stalledSince < 0) stalledSince = now
        return now - stalledSince >= STALL_MS
    }

    fun finish() {
        pending = null
        terminal = true
        resetTimers()
    }

    fun manualRetry() {
        pending = null
        attempts = 0
        terminal = false
        resetTimers()
    }
}
