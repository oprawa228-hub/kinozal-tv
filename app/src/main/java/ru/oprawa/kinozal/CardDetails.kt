package ru.oprawa.kinozal

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

private val portraits = Semaphore(3)

private fun JSONObject.caption(): String = optString("simpleText").ifBlank {
    optJSONArray("runs")?.optJSONObject(0)?.optString("text").orEmpty()
}.trim().take(200)

internal fun completeByline(f: Film, data: JSONObject): Film {
    val items = data.optJSONObject("results")?.optJSONObject("results")?.optJSONArray("contents") ?: return f
    for(i in 0 until minOf(8,items.length())) {
        val section = items.optJSONObject(i)?.optJSONObject("itemSectionRenderer")?.optJSONArray("contents") ?: continue
        for(j in 0 until minOf(8,section.length())) {
            val meta = section.optJSONObject(j)?.optJSONObject("videoMetadataRenderer") ?: continue
            val owner = meta.optJSONObject("owner")?.optJSONObject("videoOwnerRenderer") ?: continue
            val id = owner.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
            if(!Resource(Kind.CHANNEL,id).valid || f.channelId.isNotBlank() && f.channelId != id) continue
            val images = owner.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val art = images?.optJSONObject(images.length()-1)?.optString("url").orEmpty()
            val thumb = posterRequest(Film(id,"","",kind=Kind.CHANNEL,thumb=art))?.primary.orEmpty()
            return f.copy(channelId=id,
                author = owner.optJSONObject("title")?.caption().orEmpty().ifBlank { f.author },
                authorThumb = f.authorThumb.ifBlank { thumb },
                publishedText = f.publishedText.ifBlank { meta.optJSONObject("dateText")?.caption().orEmpty() })
        }
    }
    return f
}

// Resolve only visible cards after the remote settles. No account data or tokens leave this screen.
@Composable
internal fun CardDetails(h: HomeState, film: Film): Film {
    if(!film.youtube || film.kind != Kind.VIDEO || film.short) return film
    val known = h.metadata[film.key]
    val missing = film.authorThumb.isBlank() || film.author.isBlank() ||
        (!film.live && film.published == 0L && film.publishedText.isBlank())
    if(!missing) return film
    LaunchedEffect(h,film) {
        if(known != null) return@LaunchedEffect
        delay(380)
        try {
            val fresh = portraits.withPermit { completeByline(film,publicVideoData(film.id,true)) }
            ensureActive()
            if(h.metadata.size >= 180) h.metadata.keys.firstOrNull()?.let { h.metadata.remove(it) }
            h.metadata[film.key] = fresh
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* Keep the original label and initials. */ }
    }
    return known?.let { film.copy(author=it.author.ifBlank { film.author }, channelId=it.channelId.ifBlank { film.channelId },
        authorThumb=it.authorThumb.ifBlank { film.authorThumb }, publishedText=film.publishedText.ifBlank { it.publishedText }) } ?: film
}
