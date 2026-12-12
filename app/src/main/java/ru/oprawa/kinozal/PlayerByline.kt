package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal fun playerChannel(film: Film): Film? {
    if (!film.youtube || film.kind != Kind.VIDEO || !Resource(Kind.CHANNEL,film.channelId).valid) return null
    return film.channel()
}

/** Reuse the resolved stream owner and the card's image before requesting any more data.
 * A late portrait must never cause the media item or its playback session to be rebuilt. */
internal suspend fun playerByline(
    film: Film, lookup: suspend (String) -> JSONObject = { publicVideoData(it,true) }
): Film {
    if (!film.youtube || film.kind != Kind.VIDEO || !Resource(Kind.VIDEO,film.id).valid) return film
    val owner = playerChannel(film)
    val portrait = owner ?: Film("",film.author,film.author,kind=Kind.CHANNEL,thumb=film.authorThumb)
    val image = posterRequest(portrait)?.primary.orEmpty()
    if (owner != null && image.isNotBlank() && film.author.isNotBlank()) return film
    val base = film.copy(channelId = owner?.id.orEmpty(), authorThumb = image)
    return try {
        val data = lookup(film.id)
        currentCoroutineContext().ensureActive()
        completeByline(base,data)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        base
    }
}
