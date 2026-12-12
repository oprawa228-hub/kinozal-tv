@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package ru.oprawa.kinozal

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal fun liveProblem(error: PlaybackException): LiveProblem {
    val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
    if (causes.any { it is SSLException }) return LiveProblem.UNAVAILABLE
    return liveProblem(error.errorCode,
        causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode)
}

internal fun liveProblem(code: Int, status: Int?): LiveProblem = when {
    code == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> LiveProblem.WINDOW
    status == 403 || status == 404 || status == 410 -> LiveProblem.EXPIRED
    status == 408 || status != null && status in 500..599 -> LiveProblem.NETWORK
    status != null -> LiveProblem.UNAVAILABLE
    code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
        code == PlaybackException.ERROR_CODE_TIMEOUT ||
        code == PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> LiveProblem.NETWORK
    else -> LiveProblem.UNAVAILABLE
}

internal sealed interface LiveSource {
    class Updated(val hls: String) : LiveSource
    data object Finished : LiveSource
    data object Temporary : LiveSource
    data object Unavailable : LiveSource
}

internal fun liveSource(id: String, actualId: String, live: Boolean, hls: String?): LiveSource = when {
    actualId != id -> LiveSource.Unavailable
    !live -> LiveSource.Finished
    hls != null && tubeAddress(hls, media = true) -> LiveSource.Updated(hls)
    else -> LiveSource.Unavailable
}

/** Resolve anew, never persist or log the expiring link, and never autoplay an archive. */
internal suspend fun renewLive(id: String, resolve: suspend () -> TubePlayback): LiveSource {
    return try {
        val result = withTimeoutOrNull(18000) { resolve() } ?: return LiveSource.Temporary
        currentCoroutineContext().ensureActive()
        liveSource(id,result.film.id,result.film.live,result.transport.hls)
    } catch (e: CancellationException) {
        throw e
    } catch (e: BroadcastEnded) {
        currentCoroutineContext().ensureActive()
        if (e.id == id) LiveSource.Finished else LiveSource.Unavailable
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        if (temporaryTubeFailure(e) || generateSequence<Throwable>(e) { it.cause }.take(8).any { it is UnknownHostException })
            LiveSource.Temporary else LiveSource.Unavailable
    } catch (_: LinkageError) {
        LiveSource.Unavailable
    }
}
