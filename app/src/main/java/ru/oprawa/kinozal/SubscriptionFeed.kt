package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private const val PAGE_CHANNELS = 12
private const val PARALLEL = 4
private const val MAX_POSTS = 120
private val subscriptionRequests = Semaphore(PARALLEL)

// Ordering is independent of network completion. Ties use subscription order, then feed order.
// Keep only the best 120 entries, including when merging pages or reading a large channel.
private class RecentVideos {
    private class Row(val film: Film, val owner: Int)
    private val rows = ArrayList<Row>(MAX_POSTS)
    val size get() = rows.size
    var revision = 0
        private set

    fun add(items: List<Film>, owner: Int) {
        for (film in items) {
            if (film.kind != Kind.VIDEO || film.id.isBlank()) continue
            fun aheadOf(row: Row) = film.published > row.film.published ||
                film.published == row.film.published && owner < row.owner
            if (size == MAX_POSTS && !aheadOf(rows.last())) continue
            val previous = rows.indexOfFirst { it.film.id == film.id }
            if (previous >= 0) {
                if (!aheadOf(rows[previous])) continue
                rows.removeAt(previous)
            }
            if (size == MAX_POSTS) rows.removeAt(rows.lastIndex)
            val index = rows.indexOfFirst(::aheadOf)
            rows.add(if (index < 0) size else index, Row(film, owner))
            revision++
        }
    }

    fun snapshot() = rows.map { it.film }
}

internal fun newestVideos(items: List<Film>): List<Film> =
    RecentVideos().apply { add(items, 0) }.snapshot()

/** One explicitly requested page. The caller retains the previous page when loading more. */
internal suspend fun subscriptionFeed(
    owners: List<Film>, access: ProviderAccess, onBatch: (List<Film>) -> Unit
): Boolean = collectSubscriptions(owners, access, Catalog::videos, onBatch)

internal suspend fun collectSubscriptions(
    owners: List<Film>, access: ProviderAccess,
    read: suspend (Film, ProviderAccess) -> List<Film>,
    onBatch: (List<Film>) -> Unit
): Boolean = coroutineScope {
    val page = owners.asSequence().filter { it.youtube && it.kind == Kind.CHANNEL && it.id.isNotBlank() }
        .distinctBy { it.id }.take(PAGE_CHANNELS).toList()
    val pending = linkedMapOf<Int, Deferred<List<Film>?>>()
    val recent = RecentVideos()
    var next = 0
    var completed = 0
    var success = false
    var displayedRevision = -1
    while (next < page.size || pending.isNotEmpty()) {
        ensureActive()
        while (next < page.size && pending.size < PARALLEL) {
            val index = next++
            pending[index] = async {
                subscriptionRequests.withPermit {
                    ensureActive()
                    try {
                        read(page[index], access)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ensureActive()
                        null
                    }
                }
            }
        }
        // Replace a completed request without waiting for the slowest channel of the four.
        val (index, posts) = select<Pair<Int, List<Film>?>> {
            pending.forEach { (owner, job) -> job.onAwait { owner to it } }
        }
        pending.remove(index)
        ensureActive()
        completed++
        if (posts != null) {
            success = true
            // A channel response may also contain recommendations. The feed itself
            // is authoritative only when a video has no explicit, different owner.
            recent.add(posts.filter { it.youtube && (it.channelId.isBlank() || it.channelId == page[index].id) }, index)
        }
        val finished = completed == page.size
        val firstScreen = displayedRevision < 0 && recent.size >= 4
        val batchReady = completed % PARALLEL == 0 && recent.size > 0
        if (success && displayedRevision != recent.revision && (finished || firstScreen || batchReady)) {
            onBatch(recent.snapshot())
            displayedRevision = recent.revision
        }
    }
    success
}
