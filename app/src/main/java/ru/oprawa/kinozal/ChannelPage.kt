package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal enum class ChannelAction { FOLLOW, SECTION, SEARCH, ORDER }

internal fun channelActions(connected: Boolean, section: ChannelSection, hasItems: Boolean,
                            membership: Boolean? = null): List<ChannelAction> = buildList {
    if(!connected) add(ChannelAction.FOLLOW)
    add(ChannelAction.SECTION)
    if(hasItems && section != ChannelSection.PLAYLISTS) {
        add(ChannelAction.SEARCH)
        add(ChannelAction.ORDER)
    }
    if(connected && membership != null) add(ChannelAction.FOLLOW)
}

internal fun channelItems(section: ChannelSection, current: List<Film>, more: List<Film>): List<Film> {
    val items = (current + more).distinctBy { it.key }
    if(section == ChannelSection.PLAYLISTS) return items
    return chronologicalSubscriptions(items).sortedByDescending { it.live }
}

internal fun updatedActionIndex(before: List<ChannelAction>, after: List<ChannelAction>, index: Int): Int {
    val selected = before.getOrNull(index) ?: ChannelAction.SECTION
    return after.indexOf(selected).takeIf { it >= 0 } ?: after.indexOf(ChannelAction.SECTION).coerceAtLeast(0)
}

internal class ChannelScreen {
    var membership by mutableStateOf<Boolean?>(null)
    var confirmFollow by mutableStateOf(false)
    var catalog by mutableStateOf<ChannelCatalog?>(null)
    var section by mutableStateOf(ChannelSection.VIDEOS)
    var choosing by mutableIntStateOf(-1)
    val sections get() = catalog?.sections.orEmpty()
    val pages = mutableStateMapOf<ChannelSection,ChannelBatch>()
    val active get() = pages[section]
    var failedMore by mutableStateOf(false)
    var retryMore by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
}

internal fun HomeState.handleSectionChoice(key: Remote) {
    val page = channelScreen
    val choices = page.sections
    if(choices.isEmpty()) { page.choosing = -1; return }
    when(key) {
        Remote.LEFT,Remote.BACK -> page.choosing = -1
        Remote.UP -> page.choosing = (page.choosing-1).coerceAtLeast(0)
        Remote.DOWN -> page.choosing = (page.choosing+1).coerceAtMost(choices.lastIndex)
        Remote.OK,Remote.RIGHT -> {
            val selected = choices.getOrNull(page.choosing) ?: return
            if(page.section != selected) {
                page.section = selected
                page.failedMore = false
                oldest = false
                failure = false
            }
            page.choosing = -1
            if(key == Remote.RIGHT && grid().isNotEmpty()) area = Area.GRID
        }
        else -> Unit
    }
}

// Share the top inset between the two panes. It stays fixed as channel art arrives.
internal const val ChannelTop = 106

internal fun channelAudience(count: Long): String {
    if (count < 1L) return ""
    if (count < 1000) {
        val form = when {
            count % 100 in 11L..14L -> "подписчиков"
            count % 10 == 1L -> "подписчик"
            count % 10 in 2L..4L -> "подписчика"
            else -> "подписчиков"
        }
        return "$count $form"
    }
    val (unit, label) = when {
        count >= 1_000_000_000 -> 1_000_000_000L to "млрд"
        count >= 1_000_000 -> 1_000_000L to "млн"
        else -> 1_000L to "тыс."
    }
    val whole = count / unit
    val decimals = if (whole < 10) count % unit * 100 / unit else count % unit * 10 / unit * 10
    val number = if (decimals == 0L) whole.toString() else
        "$whole," + decimals.toString().padStart(2,'0').trimEnd('0')
    return "$number $label подписчиков"
}

@Composable
internal fun ChannelHeader(h: HomeState, expanded: Boolean) {
    val catalog = h.channelScreen.catalog
    val owner = catalog?.owner ?: h.collection ?: return
    val banner = remember(owner, catalog) {
        catalog?.banner?.takeIf { it.isNotBlank() }?.let { url ->
            owner.copy(thumb = url, title = "").takeIf { posterRequest(it) != null }
        }
    }
    val audience = channelAudience(catalog?.subscribers ?: -1)
    val ground = Color(0xff151719)
    // Keep the channel identity over an opaque field, with a soft transition to the
    // panorama. The bottom fades into the film grid, including on channels without art.
    Box(Modifier.fillMaxWidth().padding(start = if (expanded) CatalogPaneWidth else CatalogRailWidth)
        .height(ChannelTop.dp).background(ground)) {
        Box(Modifier.matchParentSize().padding(start = if (expanded) 60.dp else 175.dp)) {
            if (banner != null) Poster(banner, Modifier.matchParentSize(), large = true)
            else Box(Modifier.matchParentSize().background(coverGradient))
        }
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            0f to ground, .21f to ground, .40f to ground.copy(alpha=.65f),
            .60f to Color.Transparent)))
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color.Transparent, .64f to Color.Transparent, 1f to Base)))
        Row(Modifier.padding(start=19.dp, bottom=9.dp).align(Alignment.CenterStart),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Avatar(owner, 58)
            Column(Modifier.widthIn(max = if (expanded) 210.dp else 258.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Label(owner.title, if (owner.title.length > 19) 20 else 24,
                    bold=true, lines=2)
                if (audience.isNotEmpty()) Label(audience, 14, Color(0xffd3d5d9))
            }
        }
    }
}

@Composable
internal fun ChannelContent(h: HomeState) {
    if(!h.inChannel) return
    val owner = h.collection ?: return
    val screen = h.channelScreen
    val section = screen.section
    val group = h.group
    val actions = h.channelActions
    var before by remember(screen) { mutableStateOf(actions) }
    LaunchedEffect(screen,actions) {
        h.collectionAction = updatedActionIndex(before,actions,h.collectionAction)
        before = actions
    }
    LaunchedEffect(screen,section,h.retry) {
        h.failure = false
        h.accountError = ""
        h.busy = screen.active == null
        screen.failedMore = false
        try {
            if(screen.active != null) return@LaunchedEffect
            val result = try {
                val catalog = screen.catalog ?: channelDirectory(owner).also { screen.catalog = it }
                if(section !in catalog.sections) {
                    screen.section = catalog.sections.first()
                    return@LaunchedEffect
                }
                catalog.load(section)
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                if(section != ChannelSection.VIDEOS) throw e
                val recent = Catalog.videos(owner).filter { it.kind == Kind.VIDEO &&
                    (it.channelId.isBlank() || it.channelId == owner.id) && !it.live && !it.short }
                if(recent.isEmpty()) throw e
                ChannelBatch(recent,null)
            }
            ensureActive()
            if(!h.inChannel || h.channelScreen !== screen || screen.section != section) return@LaunchedEffect
            screen.pages[section] = ChannelBatch(channelItems(section,emptyList(),result.items),result.next)
            if(h.grid().isEmpty() && h.area == Area.GRID) h.area = Area.LIST
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) {
            if(h.group == group) {
                h.failure = true
                h.accountError = "Не удалось открыть раздел канала"
                if(h.area == Area.GRID) h.area = Area.LIST
            }
        } finally { if(h.group == group) h.busy = false }
    }

    val page = screen.active
    val cursor = page?.next
    val rows = h.grid()
    val index = h.index(rows)
    val nearEnd = h.area == Area.GRID && rows.isNotEmpty() &&
        (if(h.oldest) index < 6 else index >= rows.size-6)
    LaunchedEffect(screen,section,cursor,nearEnd,screen.retryMore) {
        if(!nearEnd || cursor == null || screen.failedMore) return@LaunchedEffect
        val catalog = screen.catalog ?: return@LaunchedEffect
        screen.loading = true
        try {
            val next = catalog.load(section,cursor)
            val combined = withContext(Dispatchers.Default) { channelItems(section,page.items,next.items) }
            ensureActive()
            if(h.group != group || screen.active !== page) return@LaunchedEffect
            val before = h.grid()
            h.select(before,h.index(before))
            screen.pages[section] = ChannelBatch(combined,next.next.takeIf { combined.size > page.items.size })
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) {
            screen.failedMore = true
            h.message = "Не удалось загрузить ещё. Нажмите стрелку у края списка."
        } finally { screen.loading = false }
    }
}
