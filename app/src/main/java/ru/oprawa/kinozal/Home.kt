package ru.oprawa.kinozal

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.ceil

internal data class GuestFeedStamp(val authors: List<String>, val access: ProviderAccess, val attempt: Int, val at: Long) {
    fun current(ids: List<String>, access: ProviderAccess, attempt: Int, now: Long) =
        now - at in 0L until 90_000L && ids == authors && access == this.access && attempt == this.attempt
}

@Composable
private fun Feeds(h: HomeState) {
    val lib = h.lib
    val authors = remember(h,lib.revision) {
        (h.pins.take(2) + h.subscriptions.take(2) +
            lib.list("history").asSequence().mapNotNull { it.channel() }.take(2) + Catalog.channels)
            .distinctBy { it.id }.take(4)
    }
    val access = lib.access
    val feedAttempt = h.retry
    LaunchedEffect(h,feedAttempt,authors,access) {
        if(h.leavePlayerChannel != null) return@LaunchedEffect
        val t = clockMs()
        val ids = authors.map { it.id }
        if(!h.feedFailed && h.online.isNotEmpty() && h.guestFeedStamp?.current(ids,access,feedAttempt,t) == true) {
            h.rank()
            return@LaunchedEffect
        }
        try {
            h.feedFailed = false
            val response = Catalog.home(authors, access)
            ensureActive()
            if(h.retry != feedAttempt) return@LaunchedEffect
            if(response.isNotEmpty()) {
                h.online = response
                h.guestFeedStamp = GuestFeedStamp(ids,access,feedAttempt,clockMs())
                lib.replace("feed.v3", response.take(48).map { it.copy(info = it.info.take(260)) })
                h.rank()
            } else h.feedFailed = true
            report("catalog loaded count=${response.size} ms=${clockMs()-t}")
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) {
            ensureActive()
            if(h.retry == feedAttempt) {
                h.feedFailed = true
                report("catalog failed ${e.javaClass.simpleName}")
            }
        }
    }
    val current = h.group
    val move = h.shelfMove
    val owners = h.subscriptions
    LaunchedEffect(owners) {
        if(h.previousOwners == owners) return@LaunchedEffect
        h.previousOwners = owners
        if (h.selectedChannel == null && h.channel !in listOf("+",LOGIN_ROW)) h.channel = ""
        h.nextBatch = 0
        h.loadedOwners = 0
        h.fetched.remove("subs/all")
    }
    LaunchedEffect(h.area,h.page,h.grid().size) {
        if(h.page in listOf(Page.SUBS,Page.LIBRARY,Page.COLLECTION) && h.area == Area.GRID && h.grid().isEmpty()) h.area = Area.LIST
        if(h.area == Area.WALL && h.picks().isEmpty()) h.home()
    }
    LaunchedEffect(current,owners,h.retry,access,move) {
        // ChannelContent owns all channel requests and their loading/error state.
        if(h.inChannel) return@LaunchedEffect
        h.failure = false
        h.busy = false
        h.pagingFailure = null
        if(h.page == Page.SUBS && h.selectedChannel != null) {
            if(h.area == Area.GRID && !h.fetched[current].isNullOrEmpty()) return@LaunchedEffect
            h.uploadArchive = null
        }
        val toLoad: List<Film> = when(h.page) {
            Page.COLLECTION -> listOfNotNull(h.collection)
            Page.SUBS -> if(current == "subs/actions") emptyList() else h.selectedChannel?.let(::listOf) ?: owners
            else -> emptyList()
        }
        if(toLoad.isEmpty()) return@LaunchedEffect
        h.busy = true
        try {
            delay(180)
            if(current == "subs/all") {
                val start = h.nextBatch.coerceIn(0,owners.lastIndex)
                val page = owners.drop(start).take(FEED_BATCH)
                val previous = if(start == 0) emptyList() else h.fetched[current].orEmpty()
                val success = subscriptionFeed(page,access) { batch ->
                    if(h.group == current && move == h.shelfMove) h.fetched[current] = newestVideos(previous + batch)
                }
                ensureActive()
                if(current != h.group || move != h.shelfMove) return@LaunchedEffect
                h.failure = !success
                if(success) {
                    h.loadedOwners = start + page.size
                    if(h.channel == MORE_ROW) h.channel = ""
                } else if(previous.isNotEmpty()) h.message = "Не удалось получить ещё видео. Нажмите ОК для повтора."
                return@LaunchedEffect
            }
            val rows = toLoad.chunked(4).flatMap { batch ->
                batch.map { owner ->
                    async {
                        try { Catalog.videos(owner,access) }
                        catch(e: CancellationException) { throw e }
                        catch(e: Exception) { null }
                    }
                }.awaitAll()
            }.filterNotNull()
            ensureActive()
            if(current != h.group || move != h.shelfMove) return@LaunchedEffect
            h.failure = rows.isEmpty()
            if(!h.failure) {
                val unique = rows.flatten().distinctBy { it.id }
                h.fetched[current] = if(h.collection?.kind == Kind.PLAYLIST && h.page == Page.COLLECTION) unique
                    else if(h.page == Page.SUBS) subscriptionUploads(toLoad.single(),unique)
                    else unique.sortedByDescending { it.published }
                if(unique.isEmpty() && h.area == Area.GRID) h.area = Area.LIST
            }
        } finally { if(isActive && current == h.group && move == h.shelfMove) h.busy = false }
    }
    LaunchedEffect(h.message) {
        if (h.message.isNotEmpty()) { delay(2700); h.message = "" }
    }
}

// Split pages reserve space for their list. The Home scene uses a fixed
// viewport instead, so a moving rail never changes its text constraints.
private fun Modifier.catalogueSpace(edge: State<Dp>) = layout { measurable, limits ->
    val start = edge.value.roundToPx().coerceIn(0, limits.maxWidth)
    val width = limits.maxWidth - start
    val child = measurable.measure(limits.copy(minWidth = width,maxWidth = width))
    layout(limits.maxWidth, child.height) {
        child.placeRelative(start,0)
    }
}

@Composable
private fun PreloadWall(h: HomeState, ahead: Int) {
    val feed = h.homeFeed
    val wall = h.area == Area.WALL || (h.area == Area.MENU && h.origin == Area.WALL)
    val focus = if(wall && feed.items.isNotEmpty()) feed.position(h.index(feed.items)) else null
    val first = if (focus == null) 0 else feed.firstVisibleRow(focus.row,h.wallAnchor)
    val visible = feed.visibleCards(focus,first,h.shelfPositions)
    val queued = feed.previews(focus,ahead,h.shelfPositions)
    PrefetchCards(h,visible+queued,0,visible.size,ahead,feed)
}

@Composable
internal fun Home(h: HomeState, lib: Library, changeProfile: (Int) -> Unit, tv: TvAccount, play: (Film) -> Unit) {
    val host = checkNotNull(androidx.activity.compose.LocalActivity.current)
    val fromSettings = h.area in listOf(Area.SETTINGS,Area.EDIT_PINS,Area.EDIT_SECTIONS) ||
        h.area == Area.FIND && h.fromSettings || h.area == Area.ACCOUNT && h.beforeAccount == Area.SETTINGS
    if(h.area == Area.ACCOUNT && !fromSettings) {
        SettingsIdentity(h,tv)
        AccountPanel(h,tv)
        return
    }
    ChannelContent(h)
    if(h.connected) PersonalFeeds(h,tv) else Feeds(h)
    MoreSubscriptionUploads(h)
    if(h.page == Page.HOME) {
        HomeDiscovery(h)
        if(h.area in listOf(Area.HERO,Area.MORE,Area.WALL,Area.MENU) && h.popup == null && lib.prefetchRows > 0) {
            PreloadWall(h,lib.prefetchRows * 3)
        }
    }
    fun open(film: Film) { if(film.kind == Kind.VIDEO) play(film) else h.openCollection(film) }
    val canvas = if (LocalUhdCatalog.current) Modifier else Modifier.background(Base)
    Box(Modifier.fillMaxSize().then(canvas)) {
        if(fromSettings) {
            SettingsSurface(h,tv,changeProfile) {
                h.rank(resetHero = h.page == Page.HOME && h.origin != Area.WALL)
                h.cursor = h.menu.size + h.pins.size
                if(h.page != Page.COLLECTION && h.page !in h.menu) h.home()
                h.area = Area.MENU
            }
        } else if(h.area == Area.WITHIN) {
            Search(h.within, lib, false, ::open, { h.area = Area.LIST },
                channelPosts = h.grid(), channelName = h.collection?.title)
        } else if(h.area == Area.FIND) {
            Search(h.find,lib,true,{ channel ->
                if(!lib.has("subscriptions",channel)) lib.toggle("subscriptions",channel)
                h.channel = channel.id
                h.area = Area.LIST
            },{ h.area = Area.LIST })
        } else {
            if(h.area != Area.SEARCH) PlayerRemoteHandler(null,{},shelf=h) { h.handle(it,{host.finish()},::open) }
            val expanded = h.area == Area.MENU
            val split = h.page in listOf(Page.SUBS,Page.LIBRARY,Page.COLLECTION)
            val wide = expanded || split
            val target = if(wide) CatalogPaneWidth else CatalogRailWidth
            val nativeRail = supportsSlideMotion(lib.flag("motion")) && h.page == Page.HOME && h.hasHero
            val edge = if(split || nativeRail || !lib.flag("motion")) rememberUpdatedState(target)
                else animateDpAsState(target, animationSpec=tween(RailDurationMs, easing=RailEasing),label="rail")
            val home = h.page == Page.HOME || (h.page == Page.SEARCH && h.area != Area.SEARCH)
            val viewport = if(home) Modifier.padding(start=CatalogRailWidth) else Modifier.catalogueSpace(edge)
            Box(Modifier.fillMaxSize().then(viewport).clipToBounds()) {
                when(h.page) {
                    Page.HOME -> Hero(h,edge,h.area == Area.WALL || (expanded && h.origin==Area.WALL))
                    Page.SEARCH -> if(h.area == Area.SEARCH) {
                        Search(h.search,lib,false,::open,{h.showMenu()},{if(it.kind==Kind.VIDEO) h.popup=Popup(it) else open(it)})
                    } else Hero(h,edge)
                    Page.LIBRARY -> Grid(h,h.shelvesShown.values.elementAt(h.shelf),2)
                    Page.SUBS -> Grid(h,h.selectedChannel?.title ?: "Новое в подписках",2)
                    Page.COLLECTION -> Grid(h,if(h.inChannel) h.channelScreen.section.label else h.collection?.title.orEmpty(),2)
                    else -> Grid(h,h.page.title,3)
                }
            }
            if (h.inChannel) ChannelHeader(h, expanded)
            Row(Modifier.width(CatalogPaneWidth).clipToBounds()) {
                // The strip clips the menu on the same display frame. Read its
                // visibility at draw time so a close never exposes a second card.
                val slides = LocalUhdSlides.current
                val labels = if (nativeRail && !expanded && slides != null) remember(slides) {
                    derivedStateOf { if (slides.closing) CatalogPaneWidth else CatalogRailWidth }
                } else edge
                Rail(h,expanded,edge=if (split) null else labels)
                if(split && !expanded) ListPane(h)
            }
            if(h.popup != null) ContextMenu(h,play)
            if(h.message.isNotEmpty()) {
                Label(h.message,15,White,true,modifier=Modifier.align(Alignment.TopCenter).padding(top=14.dp)
                    .background(Panel,CircleShape).padding(horizontal=20.dp,vertical=10.dp))
            }
            if(h.connected && h.inChannel) h.collection?.let { AccountFollow(h,it,h.channelScreen) }
        }
    }
}

@Composable
internal fun Hero(h:HomeState, edge:State<Dp>, wall: Boolean = false) {
    if (!h.hasHero) {
        Column(Modifier.fillMaxSize().slideWithRail(edge).padding(end=CatalogListWidth).padding(40.dp),
            verticalArrangement = Arrangement.Center) {
            if(h.connected) {
                Label(if(h.busy) "Получаем рекомендации…" else h.accountError.ifEmpty { emptyShelfText("HOME") },22,bold=true,lines=2)
                if(!h.busy) {
                    Spacer(Modifier.height(18.dp))
                    Chip("Повторить", h.area == Area.HERO)
                }
                return@Column
            }
            Label("Все рекомендации скрыты", 24, bold=true)
            Spacer(Modifier.height(15.dp))
            Label("Вернуть их можно в настройках главной.", 16, Muted)
            Spacer(Modifier.height(18.dp))
            Chip("Меню", h.area == Area.HERO)
        }
        return
    }
    HomeScene(h,edge,wall)
}

@Composable
internal fun HeroArtwork(f: Film, image: PosterData, edge: State<Dp>, modifier: Modifier = Modifier) {
    val uhd = LocalUhdCatalog.current
    val stationary = supportsSlideMotion(true)
    // Keep the 4K artwork and both static gradients in one retained render layer.
    // Blend it directly onto the opaque canvas. No second full-size dimming fill in 4K.
    val artwork = if (uhd) Modifier.graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
        alpha = if (stationary) 1f else 1f - railExpansion(edge.value) * .28f
    } else Modifier
    Box(modifier.fillMaxWidth().height(348.dp).drawWithContent {
        val reveal = railExpansion(edge.value)
        val hidden = if (uhd && !stationary) CatalogListWidth.toPx() * reveal else 0f
        clipRect(left = hidden) {
            this@drawWithContent.drawContent()
            if (!uhd && reveal > 0f) drawRect(Base, alpha = reveal * .28f)
        }
    }.then(artwork)) {
        PosterContent(image,f,Modifier.matchParentSize(),true)
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            0f to Base,.38f to Base.copy(.92f),.76f to Base.copy(.45f),1f to Base.copy(.28f))))
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Base.copy(.32f),.3f to Color.Transparent,.63f to Color.Transparent,1f to Base)))
    }
}

@Composable
internal fun HeroHeader(h: HomeState, edge: State<Dp>, f: Film, image: PosterData, withArtwork: Boolean) {
    val duration = h.lib.duration(f)
    val pos = h.lib.start(f)
    val resume = pos > 0 && duration > pos
    Box(Modifier.fillMaxWidth().height(348.dp)) {
        if (withArtwork) HeroArtwork(f,image,edge)
        // Reserve the open menu's width for both states. The poster and
        // clock stay anchored, even for a two-line title at 115%.
        Box(Modifier.fillMaxWidth().height(257.dp).slideWithRail(edge).padding(start=25.dp,end=CatalogListWidth + 30.dp)) {
            Box(Modifier.padding(top=25.dp).height(24.dp),contentAlignment=Alignment.CenterStart) {
                Label("Главная",18,bold=true)
            }
            Column(Modifier.align(Alignment.BottomStart).padding(bottom=18.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                    Avatar(f)
                    Label(f.author,16,bold=true,modifier=Modifier.weight(1f,fill=false))
                    if(f.youtube) Label("·   YouTube",14,Muted)
                    if(f.live) Label("Эфир",12,White,true,modifier=Modifier.background(Red,Corner).padding(horizontal=8.dp,vertical=3.dp))
                }
                Spacer(Modifier.height(9.dp))
                // Public bylines can replace a one-line title with a longer translation.
                // Anchor the byline and actions independently of text wrapping.
                Box(Modifier.fillMaxWidth().height(94.dp),contentAlignment=Alignment.CenterStart) {
                    Label(f.title,if(LocalDensity.current.fontScale > 1f) 36 else 39,White,true,2,Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(15.dp))
                Row(horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
                    Chip(if(resume) "Продолжить" else "Смотреть",h.area==Area.HERO,true)
                    Chip("•••",h.area==Area.MORE)
                    if(resume) {
                        Meter(pos.toFloat()/duration, Modifier.size(72.dp,4.dp))
                        Label("Ещё ${stamp(duration-pos)}",14)
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(title:String, clock:Boolean) {
    Row(Modifier.fillMaxWidth().height(36.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
        Label(title,23,White,true,modifier=Modifier.weight(1f))
        if(clock) WatchClock()
    }
}

@Composable
private fun CardRow(h:HomeState, data:List<Film>, count:Int, focus:Int, split: SplitGridSize? = null) {
    val row = if(split != null) Modifier.height(split.row.dp).clipToBounds() else Modifier
    Row(Modifier.fillMaxWidth().then(row),horizontalArrangement=Arrangement.spacedBy(if(split != null) SplitGap.dp else 16.dp)) {
        repeat(count) { i ->
            val film = data.getOrNull(i)
            if(film != null) key(film) {
                RichCard(CardDetails(h,film), focus == i,h.lib,Modifier.weight(1f),count==2,split=split)
            }
            else Spacer(Modifier.weight(1f))
        }
    }
}

private const val SplitGap = 18
private const val SplitRowGap = 14
internal const val SplitCaptionGap = 8
internal data class SplitGridSize(val row: Float, val poster: Float, val titleLines: Int)

/** Dp available below the heading. Both rows reserve the same caption even before metadata arrives. */
internal fun splitGridSize(width: Float, height: Float, fontScale: Float): SplitGridSize {
    val row = (height - SplitRowGap - 8f).coerceAtLeast(0f) / 2
    val naturalPoster = (width - SplitGap).coerceAtLeast(0f) / 2 * 9f / 16
    // Label uses 1.2 line spacing. Allow for separate rounding of both labels and the row.
    fun caption(lines: Int) = maxOf(30f, ceil(18f * fontScale) * lines + 3f + ceil(15.6f * fontScale) + 2f)
    val lines = if(naturalPoster + SplitCaptionGap + caption(2) <= row) 2 else 1
    val poster = minOf(naturalPoster,(row - SplitCaptionGap - caption(lines)).coerceAtLeast(0f))
    return SplitGridSize(row,poster,lines)
}

@Composable
internal fun SplitVideoRows(
    h: HomeState, items: List<Film>, index: Int, focused: Boolean, modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val size = splitGridSize(maxWidth.value,maxHeight.value,LocalDensity.current.fontScale)
        val first = (index / 2 - 1).coerceAtLeast(0) * 2
        Column(verticalArrangement=Arrangement.spacedBy(SplitRowGap.dp)) {
            repeat(2) { row ->
                val start = first + row * 2
                if(start < items.size) key(items[start].key) {
                    CardRow(h,items.subList(start,minOf(start+2,items.size)),2,
                        if(focused) index-start else -1,split=size)
                }
            }
        }
    }
}

@Composable
private fun Grid(h:HomeState, title:String, columns:Int) {
    val items = h.grid()
    val index = h.index(items)
    val active = h.area in listOf(Area.WALL,Area.GRID)
    val first = firstGridItem(index,columns)
    Column(Modifier.fillMaxSize().background(Base).padding(start=25.dp,top=15.dp,end=30.dp)) {
        if (h.inChannel) Spacer(Modifier.height((ChannelTop - 15).dp))
        else {
            Heading(title,h.page == Page.HOME && h.lib.flag("clock"))
            Spacer(Modifier.height(10.dp))
        }
        if(items.isEmpty()) {
            if (showSavedHelp(h.page, h.group, h.connected, h.busy, h.failure)) {
                EmptySaved()
                return@Column
            }
            val text = when {
                h.busy -> "Получаем видео…"
                h.connected && h.accountError.isNotEmpty() -> h.accountError
                h.failure || h.page == Page.SHORTS && h.feedFailed -> "Не удалось загрузить видео"
                h.page == Page.SUBS && h.loginRow -> "Войдите на телефоне, чтобы открыть подписки YouTube."
                h.page == Page.SUBS && h.channel == "+" -> "Найдите канал по названию или ссылке."
                h.page == Page.SHORTS -> if(h.online.isEmpty()) "Загружаем Shorts…" else "В подборке пока нет Shorts"
                else -> emptyShelfText(h.group, h.page == Page.SUBS && h.subscriptions.isNotEmpty())
            }
            Spacer(Modifier.height(40.dp))
            Label(text,18,Muted,lines=3)
            if(h.failure || h.page==Page.SHORTS && h.feedFailed) { Spacer(Modifier.height(15.dp)); Chip("Повторить",h.area == Area.LIST || h.area == Area.GRID) }
        } else if(columns == 2) {
            SplitVideoRows(h,items,index,active)
        } else for(row in 0..1) {
            val at = first + row*columns
            if(at < items.size) {
                key(items[at].key) {
                    CardRow(h,items.subList(at,minOf(items.size,at+columns)),columns,if(active) index-at else -1)
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

internal fun showSavedHelp(page: Page, group: String, connected: Boolean, busy: Boolean, failed: Boolean) =
    page == Page.LIBRARY && group == "saved" && !connected && !busy && !failed

@Composable
private fun EmptySaved() {
    Column(Modifier.fillMaxSize().padding(bottom=56.dp), horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.Center) {
        Canvas(Modifier.size(38.dp)) {
            val w = size.width
            val h = size.height
            val bookmark = Path().apply {
                moveTo(w*.18f, h*.9f)
                lineTo(w*.18f,h*.18f)
                quadraticTo(w*.18f,h*.09f,w*.27f,h*.09f)
                lineTo(w*.73f,h*.09f)
                quadraticTo(w*.82f,h*.09f,w*.82f,h*.18f)
                lineTo(w*.82f,h*.9f)
                lineTo(w*.5f,h*.69f)
                close()
            }
            drawPath(bookmark,Muted,style=Stroke(2.8.dp.toPx(),join=StrokeJoin.Round))
        }
        Spacer(Modifier.height(20.dp))
        Label("Здесь появятся сохранённые видео",22,bold=true)
        Spacer(Modifier.height(17.dp))
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Label("Удерживайте",17,Muted)
            Label("ОК",14,bold=true,modifier=Modifier.border(1.dp,Muted.copy(.64f),RoundedCornerShape(5.dp))
                .padding(horizontal=5.dp,vertical=2.dp))
            Label("на карточке видео.",17,Muted)
        }
        Spacer(Modifier.height(5.dp))
        Label("Выберите «Ещё» → «В сохранённые».",17,Muted)
    }
}
