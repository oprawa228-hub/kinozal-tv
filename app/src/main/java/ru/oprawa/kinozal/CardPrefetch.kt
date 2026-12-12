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

private suspend fun prepareImage(film: Film) {
    val request = posterRequest(film) ?: return
    if(PosterStore.cached(request) != null) return
    previewImages.withPermit {
        currentCoroutineContext().ensureActive()
        if(PosterStore.cached(request) == null) {
            val bitmap = PosterStore.load(request,large=false)
            if(BuildConfig.DEBUG && bitmap != null) report("prefetch " +
                if(film.kind == Kind.CHANNEL) "avatar" else "poster")
        }
    }
}

@Composable
internal fun PrefetchCards(h: HomeState, items: List<Film>, first: Int, visible: Int, ahead: Int) {
    val slots = remember(items,first,visible,ahead) { previewSlots(items,first,visible,ahead) }
    for(slot in slots) key(h,slot.film.key) {
        val film = slot.film
        val queued = remember { slot.ahead }
        if(queued) LaunchedEffect(film) {
            delay(150)
            if(film.kind != Kind.CHANNEL) launch {
                var poster = h.detailed(film).portrait()
                if(poster.thumb.isBlank() && film.kind == Kind.VIDEO && !film.short) {
                    // Avoid resolving bylines for cards skipped with a held D-pad.
                    delay(380)
                    poster = previewBylines.withPermit { resolveCardDetails(h,film) }.portrait()
                }
                if(poster.thumb.isNotBlank()) prepareImage(poster)
            }
            prepareImage(film)
        }
    }
}
