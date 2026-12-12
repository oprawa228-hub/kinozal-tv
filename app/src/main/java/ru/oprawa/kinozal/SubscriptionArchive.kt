package ru.oprawa.kinozal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page as UploadCursor

// Keep at most one public channel tab alive across a trip into the player. A TV-only
// subscription or authenticated playlist uses its own continuation in PersonalFeeds.
internal class UploadArchive(val owner: String, val catalog: ChannelCatalog,
                             val section: ChannelSection, val next: UploadCursor?)

internal fun subscriptionUploads(owner: Film, items: List<Film>, requireIdentity: Boolean = false): List<Film> {
    if(!owner.youtube || owner.kind != Kind.CHANNEL || !Resource(Kind.CHANNEL,owner.id).valid) return emptyList()
    return items.asSequence().filter { it.kind == Kind.VIDEO && it.youtube &&
        (it.channelId == owner.id || it.channelId.isBlank() && !requireIdentity) }
        .distinctBy { it.key }.map { film ->
            film.copy(channelId=owner.id,author=film.author.ifBlank { owner.title },
                authorThumb=film.authorThumb.ifBlank { owner.thumb })
        }.toList()
}

@Composable
internal fun MoreSubscriptionUploads(h: HomeState) {
    if(h.page != Page.SUBS) return
    val owner = h.selectedChannel?.takeIf { Resource(Kind.CHANNEL,it.id).valid } ?: return
    val group = h.group
    val retry = h.retry
    val move = h.shelfMove
    val current = h.fetched[group].orEmpty()
    val history = h.uploadArchive?.takeIf { it.owner == owner.id }
    val nearEnd = h.area == Area.GRID && current.isNotEmpty() && h.index(current) >= current.size - 6
    if(!nearEnd || h.busy || h.failure || h.pagingFailure == group || h.continuations[group] != null ||
        history != null && history.next == null) return
    LaunchedEffect(h,group,retry,history,move) {
        try {
            val catalog = history?.catalog ?: channelDirectory(owner)
            val section = history?.section ?: catalog.sections.firstOrNull { it != ChannelSection.PLAYLISTS }
                ?: return@LaunchedEffect
            var page = catalog.load(section,history?.next)
            // The first page may be the same recent uploads already returned by Atom.
            val known = current.mapTo(hashSetOf()) { it.key }
            var skipped = 0
            var uploads = subscriptionUploads(catalog.owner,page.items)
            while(page.next != null && uploads.none { it.key !in known } && skipped++ < 2) {
                ensureActive()
                page = catalog.load(section,page.next)
                uploads = subscriptionUploads(catalog.owner,page.items)
            }
            val merged = withContext(Dispatchers.Default) {
                chronologicalSubscriptions((current + uploads).distinctBy { it.key })
            }
            ensureActive()
            if(h.group != group || h.retry != retry || move != h.shelfMove || h.busy || h.fetched[group] !== current) return@LaunchedEffect
            h.select(current,h.index(current))
            h.fetched[group] = merged
            val next = page.next.takeIf { merged.size > current.size }
            h.uploadArchive = UploadArchive(owner.id,catalog,section,next)
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) {
            ensureActive()
            if(h.group == group && h.retry == retry && move == h.shelfMove) {
                h.pagingFailure = group
                h.message = "Не удалось загрузить ещё. Нажмите ↓ у края списка."
            }
        }
    }
}
