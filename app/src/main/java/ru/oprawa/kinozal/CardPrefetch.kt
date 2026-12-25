package ru.oprawa.kinozal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal fun firstGridItem(index: Int, columns: Int) = (index/columns - 1).coerceAtLeast(0) * columns

internal data class PreviewSlot(val film: Film, val ahead: Boolean)

// Keep visible slots alive so a download isn't cancelled and restarted as it scrolls into view.
internal fun previewSlots(items: List<Film>, first: Int, visible: Int, ahead: Int): List<PreviewSlot> {
    if(first !in items.indices || visible < 0 || ahead <= 0) return emptyList()
    val count = minOf(items.size - first, visible + ahead.coerceAtMost(6))
    return (0 until count).map { PreviewSlot(items[first + it], it >= visible) }
        .filter { it.film.youtube }.distinctBy { it.film.key }
}

// Share the existing bounded bitmap cache. Reserve at least half the image transfers
// and two of the three public metadata requests for the foreground.
private val previewImages = Semaphore(2)
private val previewBylines = Semaphore(1)

// Match the decode used by the next two UHD cards. More distant cards keep the
// smaller tier, leaving space in the existing LRU for the currently visible shelf.
internal fun prefetchFullPoster(uhd: Boolean, kind: Kind, distance: Int, cacheBytes: Int) =
    uhd && kind != Kind.CHANNEL && distance in 0..1 && cacheBytes >= (24 shl 20)

private suspend fun prepareImage(film: Film, full: Boolean = false) {
    val request = posterRequest(film) ?: return
    if(PosterStore.cached(request, full) != null) return
    previewImages.withPermit {
        currentCoroutineContext().ensureActive()
        if(PosterStore.cached(request, full) == null) {
            val bitmap = PosterStore.load(request, large = full)
            if(BuildConfig.DEBUG && bitmap != null) report("prefetch " +
                if(film.kind == Kind.CHANNEL) "avatar" else "poster")
        }
    }
}

@Composable
internal fun PrefetchCards(h: HomeState, items: List<Film>, first: Int, visible: Int, ahead: Int,
                           home: HomeShelves? = null) {
    val slots = remember(items,first,visible,ahead) { previewSlots(items,first,visible,ahead) }
    val uhd = LocalUhdCatalog.current
    for((index, slot) in slots.withIndex()) key(h,slot.film.key) {
        val film = slot.film
        val queued = remember { slot.ahead }
        // A queued card that just entered the viewport keeps its in-flight decode.
        val full = prefetchFullPoster(uhd, film.kind, (index - visible).coerceAtLeast(0), PosterStore.budget)
        if(queued) LaunchedEffect(film, full) {
            delay(150)
            if(film.kind == Kind.CHANNEL && film.thumb.isBlank()) {
                val sample = home?.sample(film.id) ?: return@LaunchedEffect
                val channel = previewBylines.withPermit { resolveCardDetails(h,sample) }.channel()
                if(channel != null && channel.id == film.id && channel.thumb.isNotBlank()) prepareImage(channel)
                return@LaunchedEffect
            }
            if(film.kind != Kind.CHANNEL) launch {
                var poster = h.detailed(film).portrait()
                if(poster.thumb.isBlank() && film.kind == Kind.VIDEO && !film.short) {
                    // Avoid resolving bylines for cards skipped with a held D-pad.
                    delay(380)
                    poster = previewBylines.withPermit { resolveCardDetails(h,film) }.portrait()
                }
                if(poster.thumb.isNotBlank()) prepareImage(poster)
            }
            prepareImage(film, full)
        }
    }
}
