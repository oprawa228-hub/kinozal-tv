package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import java.io.IOException
import java.net.UnknownHostException

/** A matching offline response with an explicit end, but no playable archive yet. */
internal class BroadcastEnded(val id: String) : IOException()

// Keep only the viewer's intent while waiting. Resolve the same ID again after OK,
// since even a recently usable playlist may have expired or gone back on air.
internal enum class BroadcastIntent {
    OPEN, LIVE, CHECK_ARCHIVE, REPLAY;

    companion object {
        fun initial(card: Film): BroadcastIntent = when {
            card.live || card.scheduledAt > 0L -> LIVE
            card.replay -> REPLAY
            else -> OPEN
        }
    }
}

internal enum class BroadcastOffer(val message: String, val button: String, val intent: BroadcastIntent) {
    RECORDING("Эфир завершён", "Смотреть запись", BroadcastIntent.REPLAY),
    ON_AIR("Трансляция в эфире", "Смотреть эфир", BroadcastIntent.LIVE)
}

/** Never start a recording as a side effect of a timer or a reconnect. */
internal fun broadcastOffer(id: String, intent: BroadcastIntent, actual: Film): BroadcastOffer? {
    if (actual.id != id || !actual.youtube || actual.kind != Kind.VIDEO || actual.scheduledAt > 0)
        throw IOException("Unexpected video")
    return when (intent) {
        BroadcastIntent.OPEN -> null
        BroadcastIntent.LIVE -> BroadcastOffer.RECORDING.takeUnless { actual.live }
        BroadcastIntent.REPLAY -> BroadcastOffer.ON_AIR.takeIf { actual.live }
        BroadcastIntent.CHECK_ARCHIVE -> if (actual.live) BroadcastOffer.ON_AIR else BroadcastOffer.RECORDING
    }
}

internal fun Throwable.isGenericUnavailable() =
    javaClass == ContentNotAvailableException::class.java && cause == null

internal fun archiveUnavailable(error: Throwable, id: String, intent: BroadcastIntent): Boolean {
    if (error is BroadcastEnded) return error.id == id
    if (intent != BroadcastIntent.CHECK_ARCHIVE && intent != BroadcastIntent.REPLAY) return false
    // Keep specific errors such as private video or age restriction intact.
    return error is NoTubeStream || error.isGenericUnavailable()
}

/** Scheduled streams should survive a transient outage, but never poll a denial. */
internal fun waitingRetry(error: Throwable?, previous: Int, confirmedWait: Boolean = false): Int? {
    if (previous !in 0..2 || error is CancellationException || error is ContentNotAvailableException ||
        error is BroadcastEnded || error is TubeHttpError && error.code !in 502..504) return null
    // At the start of a scheduled live stream YouTube can remove its offline slate
    // before supplying the HLS URL. Share the outage budget, never retry ordinary VOD.
    if (error is NoTubeStream) return (previous + 1).takeIf { confirmedWait && error.cause == null }
    val temporary = error == null || temporaryTubeFailure(error) ||
        generateSequence(error) { it.cause }.take(8).any { it is UnknownHostException }
    return if (temporary) previous + 1 else null
}

internal fun nextBroadcastCheck(at: Long, now: Long, interruptions: Int): Long =
    when (interruptions) {
        1 -> 10_000L
        2 -> 30_000L
        3 -> 60_000L
        else -> recheckBroadcast(at,now)
    }
