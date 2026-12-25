package ru.oprawa.kinozal

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

private val portraits = Semaphore(3)
private val cardLocks = Array(64) { Mutex() }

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
            val label = if(meta.optString("videoId") == f.id) meta.optJSONObject("title")?.caption() else null
            return f.copy(channelId=id, title = localizedVideoTitle(f.title,label),
                author = owner.optJSONObject("title")?.caption().orEmpty().ifBlank { f.author },
                authorThumb = f.authorThumb.ifBlank { thumb },
                publishedText = f.publishedText.ifBlank { meta.optJSONObject("dateText")?.caption().orEmpty() })
        }
    }
    return f
}

// Enrichment must never overwrite a refreshed, translated title or newer feed metadata.
internal fun Film.withCardDetails(extra: Film?): Film {
    if(extra == null || extra.key != key || extra === this ||
        channelId.isNotBlank() && extra.channelId.isNotBlank() && extra.channelId != channelId) return this
    val russian = extra.title.takeIf { it.hasRussian() && !title.hasRussian() }
    return copy(title = russian ?: title, author = author.ifBlank { extra.author }, channelId = channelId.ifBlank { extra.channelId },
        authorThumb = authorThumb.ifBlank { extra.authorThumb },
        publishedText = publishedText.ifBlank { extra.publishedText })
}

private fun Film.needsDetails() = youtube && kind == Kind.VIDEO && !short &&
    (authorThumb.isBlank() || author.isBlank() || !live && published == 0L && publishedText.isBlank())

// Two uploads by the same author share an avatar, never a translation. If the
// second card finished first, don't let its avatar suppress the lead title.
internal fun Film.needsBylineLookup(resolved: Film, lead: Boolean) =
    needsDetails() && (resolved.needsDetails() ||
        lead && !live && scheduledAt == 0L && !resolved.title.hasRussian() &&
        resolved.title.any { it in 'A'..'Z' || it in 'a'..'z' })

// A card can become visible in the middle of preloading. Both paths join the same lookup
// and retain only the public byline in this profile's in-memory cache.
internal suspend fun resolveCardDetails(h: HomeState, film: Film, lead: Boolean = false): Film {
    if(!film.needsDetails()) return film
    val lockId = film.channelId.ifBlank { film.id }
    return cardLocks[lockId.hashCode() and 63].withLock {
        if(h.metadata[film.key] == null && film.needsBylineLookup(h.detailed(film),lead)) {
            try {
                val fresh = portraits.withPermit {
                    withContext(Dispatchers.Default) { completeByline(film,publicVideoData(film.id,true)) }
                }
                currentCoroutineContext().ensureActive()
                h.rememberDetails(fresh)
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { currentCoroutineContext().ensureActive() }
        }
        h.detailed(film)
    }
}

@Composable
internal fun CardDetails(h: HomeState, film: Film, lead: Boolean = false): Film {
    if(!film.needsDetails()) return film
    if (LocalHomePanelVisible.current) LaunchedEffect(h,film,lead) {
        if(h.metadata[film.key] != null) return@LaunchedEffect
        delay(380)
        resolveCardDetails(h,film,lead)
    }
    // Completion of a different card's request must not invalidate this whole row.
    val enriched by remember(h,film) { derivedStateOf(structuralEqualityPolicy()) { h.detailed(film) } }
    return enriched
}
