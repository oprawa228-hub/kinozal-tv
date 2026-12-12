package ru.oprawa.kinozal

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import org.schabi.newpipe.extractor.Page as ChannelCursor
import java.io.IOException

// Keep each continuation bound to the exact account feed or channel tab that issued it.
internal fun interface ShortSource {
    suspend fun read(): ShortFeedPage
}

internal class ShortFeedPage(val items: List<Film>, val next: ShortSource? = null)

internal fun newShorts(items: List<Film>, previous: List<Film>, hidden: (Film) -> Boolean = { false }): List<Film> {
    val ids = previous.mapTo(hashSetOf()) { it.id }
    return items.filter {
        it.youtube && it.short && !it.live && it.kind == Kind.VIDEO &&
            Resource(Kind.VIDEO,it.id).valid && it.title.isNotBlank() && !hidden(it) && ids.add(it.id)
    }
}

internal fun accountShorts(
    feed: AccountFeed = AccountFeed.SHORTS,
    cursor: String? = null,
    recent: List<String> = emptyList(),
    fetch: suspend (AccountFeed, String?) -> AccountPage
): ShortSource = ShortSource {
    val first = feed == AccountFeed.SHORTS && cursor == null
    val page = try { fetch(feed,cursor) }
    catch(e: IOException) {
        if(!first || e is AccountSignInRequired) throw e
        AccountPage(emptyList())
    }
    currentCoroutineContext().ensureActive()
    // Some TV clients have no FEshorts shelf. Only the same account's explicitly
    // marked Shorts are eligible as a fallback, and only before the very first row.
    if(first && page.next == null && page.items.none { it.short })
        return@ShortSource accountShorts(AccountFeed.HOME,fetch=fetch).read()
    val next = page.next?.takeIf { it.isNotBlank() && it != cursor && it !in recent }
    ShortFeedPage(page.items, next?.let {
        accountShorts(feed,it,if(cursor == null) recent else (recent + cursor).takeLast(8),fetch)
    })
}

private suspend fun channelShorts(directory: ChannelCatalog, cursor: ChannelCursor?): ShortFeedPage {
    if(ChannelSection.SHORTS !in directory.sections) return ShortFeedPage(emptyList())
    val batch = directory.load(ChannelSection.SHORTS,cursor)
    return ShortFeedPage(batch.items, batch.next?.let { next -> ShortSource { channelShorts(directory,next) } })
}

private fun guestSources(h: HomeState): List<ShortSource> {
    val known = h.online.filter { it.short }.mapNotNull { it.channel() }
    val owners = known + h.pins + h.subscriptions + Catalog.channels
    val excluded = h.lib.list("excluded").mapTo(hashSetOf()) { it.id }
    return owners.asSequence()
        .filter { it.youtube && it.kind == Kind.CHANNEL && it.id !in excluded && Resource(it.kind,it.id).valid }
        .distinctBy { it.id }.take(8)
        .map { owner -> ShortSource { channelShorts(channelDirectory(owner),null) } }.toList()
}

internal fun needShortPage(items: List<Film>, playingId: String?, saved: Selection?): Boolean {
    if(items.size <= 6) return true
    val playing = playingId?.let { id -> items.indexOfFirst { it.id == id } } ?: -1
    val at = if(playing >= 0) playing else indexFor(items,saved?.id,saved?.fallback ?: 0)
    return at >= items.size - 6
}

/** Owned by HomeState. Neither the queue nor its cursors outlive the selected account. */
internal class ShortFeedState {
    private var sources: List<ShortSource>? = null
    private var request by mutableStateOf<Job?>(null)
    val loading get() = request != null
    var failed by mutableStateOf(false)
        private set
    var hasMore by mutableStateOf(true)
        private set
    var attempt by mutableIntStateOf(0)
        private set

    fun retry() {
        if(loading) return
        if(!hasMore) sources = null
        hasMore = true
        failed = false
        attempt++
    }

    suspend fun load(
        existing: List<Film>, hidden: (Film) -> Boolean = { false },
        start: () -> List<ShortSource>
    ): List<Film> {
        if(request?.isActive == true || failed || !hasMore) return emptyList()
        val owner = currentCoroutineContext().job
        owner.ensureActive()
        request = owner
        try {
            var pending = sources ?: start()
            val unavailable = mutableListOf<ShortSource>()
            var added = emptyList<Film>()
            // Skip a bounded number of duplicate/empty pages. Never spin on a broken
            // cursor. In guest mode a missing tab must not block another channel.
            for(pageNumber in 1..4) {
                val source = pending.firstOrNull() ?: break
                owner.ensureActive()
                pending = pending.drop(1)
                val page = try { source.read() }
                catch(e: CancellationException) { throw e }
                catch(_: Exception) {
                    owner.ensureActive()
                    unavailable += source
                    continue
                }
                owner.ensureActive()
                page.next?.let { pending = pending + it }
                added = newShorts(page.items,existing,hidden)
                if(added.isNotEmpty()) break
            }
            sources = pending + unavailable
            hasMore = pending.isNotEmpty() || unavailable.isNotEmpty()
            failed = added.isEmpty() && hasMore
            return added
        } finally {
            // A re-entry may already own the feed while a cancelled network read unwinds.
            if(request === owner) request = null
        }
    }
}

@Composable
internal fun ShortFeed(h: HomeState, tv: TvAccount, active: Boolean, playingId: String? = null) {
    if(!active) return
    val state = h.shortFeed
    val current = h.fetched["SHORTS"].orEmpty()
    val nearEnd = needShortPage(current,playingId,h.selections["SHORTS"])
    // A move within the preload window must not cancel an in-flight continuation.
    LaunchedEffect(h,tv,state.attempt,nearEnd,current.size) {
        if(!nearEnd || state.failed || !state.hasMore) return@LaunchedEffect
        if(!h.connected && current.isEmpty()) {
            val seed = newShorts(h.online,emptyList(),h::muted)
            if(seed.isNotEmpty()) {
                h.fetched["SHORTS"] = seed
                report("Shorts seed count=${seed.size}")
                return@LaunchedEffect
            }
        }
        val added = state.load(current,{ !h.connected && h.muted(it) }) {
            if(h.connected) listOf(accountShorts(fetch=tv::fetch)) else guestSources(h)
        }
        currentCoroutineContext().ensureActive()
        if(added.isNotEmpty()) h.fetched["SHORTS"] = current + added
        if(!h.connected) report("Shorts page added=${added.size} total=${current.size+added.size} more=${state.hasMore} failed=${state.failed}")
    }
}
