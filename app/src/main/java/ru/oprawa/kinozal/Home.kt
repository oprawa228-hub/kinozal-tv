package ru.oprawa.kinozal

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.*

@Composable
private fun Feeds(h: HomeState) {
    val lib = h.lib
    val authors = (h.pins.take(2) + h.subscriptions.take(2) +
        lib.list("history").mapNotNull { it.channel() }.take(2) + Catalog.channels)
        .distinctBy { it.id }.take(4)
    val access = lib.access
    LaunchedEffect(h,h.retry,authors,access) {
        val t = clockMs()
        try {
            h.feedFailed = false
            val response = Catalog.home(authors, access)
            ensureActive()
            if(response.isNotEmpty()) {
                h.online = response
                lib.replace("feed.v3", response.take(48).map { it.copy(info = it.info.take(260)) })
                h.rank()
            } else h.feedFailed = true
            report("catalog loaded count=${response.size} ms=${clockMs()-t}")
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { h.feedFailed = true; report("catalog failed ${e.javaClass.simpleName}") }
    }
    val current = h.group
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
        if(h.inChannel && h.grid().isEmpty()) h.collectionAction = 0
        if(h.page in listOf(Page.SUBS,Page.LIBRARY,Page.COLLECTION) && h.area == Area.GRID && h.grid().isEmpty()) h.area = Area.LIST
        if(h.area == Area.WALL && h.picks().isEmpty()) h.home()
    }
    LaunchedEffect(current,owners,h.retry,access) {
        h.failure = false
        h.busy = false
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
                    if(h.group == current) h.fetched[current] = newestVideos(previous + batch)
                }
                ensureActive()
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
            if(current != h.group) return@LaunchedEffect
            h.failure = rows.isEmpty()
            if(!h.failure) {
                val unique = rows.flatten().distinctBy { it.id }
                h.fetched[current] = if(h.collection?.kind == Kind.PLAYLIST && h.page == Page.COLLECTION) unique
                    else unique.sortedByDescending { it.published }
                if(unique.isEmpty() && h.area == Area.GRID) h.area = Area.LIST
            }
        } finally { if(current == h.group) h.busy = false }
    }
    LaunchedEffect(h.message) {
        if (h.message.isNotEmpty()) { delay(2700); h.message = "" }
    }
}

@Composable
internal fun Home(h: HomeState, lib: Library, changeProfile: (Int) -> Unit, tv: TvAccount, play: (Film) -> Unit) {
    val host = checkNotNull(androidx.activity.compose.LocalActivity.current)
    val needsIdentity = h.connected && (h.area == Area.SETTINGS || h.area == Area.ACCOUNT)
    LaunchedEffect(h,needsIdentity) {
        if(needsIdentity && (h.identity == null || h.profiles.isEmpty())) {
            h.identityLoading = true
            try {
                h.profiles = tv.profiles()
                h.identity = h.profiles.singleOrNull { it.selected }?.identity ?: tv.identity()
            }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { /* Session actions remain available when the name is unavailable. */ }
            finally { h.identityLoading = false }
        }
    }
    if(h.area == Area.ACCOUNT) {
        if(h.connected) ChannelSettings(h,tv) { h.area = h.beforeAccount }
        else AccountScreen(false, tv::login, tv::logout, h.identity) { h.area = h.beforeAccount }
        return
    }
    if(h.connected) PersonalFeeds(h,tv) else Feeds(h)
    if(h.page == Page.HOME) HomeDiscovery(h)
    fun open(film: Film) { if(film.kind == Kind.VIDEO) play(film) else h.openCollection(film) }
    val fromSettings = h.area in listOf(Area.SETTINGS,Area.EDIT_PINS,Area.EDIT_SECTIONS) || h.area==Area.FIND && h.fromSettings
    Box(Modifier.fillMaxSize().background(Base)) {
        if(fromSettings) {
            Box(if (h.area == Area.SETTINGS) Modifier else Modifier.clearAndSetSemantics {}) {
                Settings(lib,{ h.area = Area.EDIT_PINS },changeProfile,{
                    h.rank(resetHero = h.page == Page.HOME && h.origin != Area.WALL)
                    h.cursor = h.menu.size + h.pins.size
                    if(h.page != Page.COLLECTION && h.page !in h.menu) h.home()
                    h.area = Area.MENU
                },{ h.area = Area.EDIT_SECTIONS },h::account,h.identity,h.identityLoading)
            }
            if(h.area in listOf(Area.EDIT_PINS,Area.EDIT_SECTIONS)) {
                Editor(h,h.area == Area.EDIT_SECTIONS) { h.area = Area.SETTINGS }
            }
        }
        if(h.area == Area.WITHIN) {
            Search(h.within, lib, false, ::open, { h.area = Area.LIST },
                channelPosts = h.grid(), channelName = h.collection?.title)
        } else if(h.area == Area.FIND) {
            Search(h.find,lib,true,{ channel ->
                if(h.fromSettings) {
                    lib.pin(channel)
                    h.pinIndex = h.pins.indexOfFirst { it.id==channel.id }+1
                    h.area = Area.EDIT_PINS
                } else {
                    if(!lib.has("subscriptions",channel)) lib.toggle("subscriptions",channel)
                    h.channel = channel.id
                    h.area = Area.LIST
                }
            },{ h.area = if(h.fromSettings) Area.EDIT_PINS else Area.LIST })
        } else if(!fromSettings) {
            if(h.area != Area.SEARCH) RemoteHandler { h.handle(it,{host.finish()},::open) }
            val expanded = h.area == Area.MENU
            val split = h.page in listOf(Page.SUBS,Page.LIBRARY,Page.COLLECTION)
            val wide = expanded || split
            val width by animateDpAsState(if(wide) 265.dp else 67.dp,
                animationSpec=tween(if(lib.flag("motion")) 192 else 0),label="rail")
            Box(Modifier.fillMaxSize().padding(start=if(split) 265.dp else width)) {
                when(h.page) {
                    Page.HOME -> if(h.area == Area.WALL || (expanded && h.origin==Area.WALL)) {
                        Grid(h,"Для вас",3)
                    } else Hero(h,expanded)
                    Page.SEARCH -> if(h.area == Area.SEARCH) {
                        Search(h.search,lib,false,::open,{h.showMenu()},{if(it.kind==Kind.VIDEO) h.popup=Popup(it) else open(it)})
                    } else Hero(h,true)
                    Page.LIBRARY -> Grid(h,h.shelvesShown.values.elementAt(h.shelf),2)
                    Page.SUBS -> Grid(h,h.selectedChannel?.title ?: "Новое в подписках",2)
                    Page.COLLECTION -> Grid(h,h.collection?.title.orEmpty(),2)
                    else -> Grid(h,h.page.title,3)
                }
            }
            Row(Modifier.width(if(split) 265.dp else width).clipToBounds()) {
                Box(Modifier.wrapContentWidth(Alignment.Start,unbounded=true)) {
                    Rail(h,expanded)
                }
                if(split && !expanded) ListPane(h)
            }
            if(h.popup != null) ContextMenu(h,play)
            if(h.message.isNotEmpty()) {
                Label(h.message,15,White,true,modifier=Modifier.align(Alignment.TopCenter).padding(top=14.dp)
                    .background(Panel,CircleShape).padding(horizontal=20.dp,vertical=10.dp))
            }
        }
    }
}

@Composable
private fun Hero(h:HomeState, narrow:Boolean) {
    if (!h.hasHero) {
        Column(Modifier.fillMaxSize().padding(40.dp), verticalArrangement = Arrangement.Center) {
            if(h.connected) {
                Label(if(h.busy) "Получаем рекомендации…" else h.accountError.ifEmpty { "YouTube не вернул рекомендации" },22,bold=true,lines=2)
                if(!h.busy) {
                    Spacer(Modifier.height(18.dp))
                    Chip("Повторить", !narrow)
                }
                return@Column
            }
            Label("Все рекомендации скрыты", 24, bold=true)
            Spacer(Modifier.height(15.dp))
            Label("Вернуть их можно в настройках главной.", 16, Muted)
            Spacer(Modifier.height(18.dp))
            Chip("Меню", !narrow)
        }
        return
    }
    val f = CardDetails(h,h.featuredFilm)
    val duration = h.lib.duration(f)
    val pos = h.lib.start(f)
    val resume = pos > 0 && duration > pos
    val heroHeight = if(narrow) 229 else 257
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(348.dp)) {
            Poster(f,Modifier.matchParentSize(),true)
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to Base,.38f to Base.copy(.92f),.76f to Base.copy(.45f),1f to Base.copy(.28f))))
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to Base.copy(.32f),.3f to Color.Transparent,.63f to Color.Transparent,1f to Base)))
        }
        Column(Modifier.fillMaxSize().padding(start=25.dp,end=30.dp)) {
            Box(Modifier.fillMaxWidth().height(heroHeight.dp)) {
                Row(Modifier.padding(top=25.dp).fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    Label("Главная",18,bold=true)
                    if(h.lib.flag("clock")) WatchClock()
                }
                Column(Modifier.align(Alignment.BottomStart).padding(bottom=18.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                        Avatar(f)
                        Label(f.author,16,bold=true)
                        if(f.youtube) Label("·   YouTube",14,Muted)
                        if(f.live) Label("Эфир",12,White,true,modifier=Modifier.background(Red,Corner).padding(horizontal=8.dp,vertical=3.dp))
                    }
                    Spacer(Modifier.height(9.dp))
                    Label(f.title,if(narrow) 34 else 39,White,true,2,Modifier.fillMaxWidth(if(narrow) .92f else .77f))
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
            Heading("Для вас",false)
            Spacer(Modifier.height(9.dp))
            CardRow(h,h.picks().take(if(narrow) 2 else 3),if(narrow) 2 else 3,-1)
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
private fun CardRow(h:HomeState, data:List<Film>, count:Int, focus:Int) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
        repeat(count) { i ->
            val film = data.getOrNull(i)
            if(film != null) key(film) { RichCard(CardDetails(h,film), focus == i,h.lib,Modifier.weight(1f),count==2) }
            else Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun Grid(h:HomeState, title:String, columns:Int) {
    val items = h.grid()
    val index = h.index(items)
    val active = h.area in listOf(Area.WALL,Area.GRID)
    val first = ((index/columns)-1).coerceAtLeast(0)*columns
    Column(Modifier.fillMaxSize().background(Base).padding(start=25.dp,top=15.dp,end=30.dp)) {
        Heading(title,h.page == Page.HOME && h.lib.flag("clock"))
        Spacer(Modifier.height(10.dp))
        if(items.isEmpty()) {
            val text = when {
                h.busy -> "Получаем видео…"
                h.connected && h.accountError.isNotEmpty() -> h.accountError
                h.connected && !h.failure -> "В этом разделе YouTube пока нет видео"
                h.failure || h.page == Page.SHORTS && h.feedFailed -> "Не удалось загрузить видео"
                h.page == Page.SUBS && h.loginRow -> "Войдите на телефоне, чтобы открыть подписки YouTube."
                h.page == Page.SUBS && h.channel == "+" -> "Найдите канал по названию или ссылке."
                h.page == Page.SHORTS -> if(h.online.isEmpty()) "Загружаем Shorts…" else "В подборке пока нет Shorts"
                else -> "Здесь пока нет видео"
            }
            Spacer(Modifier.height(40.dp))
            Label(text,18,Muted,lines=3)
            if(h.failure || h.page==Page.SHORTS && h.feedFailed) { Spacer(Modifier.height(15.dp)); Chip("Повторить",h.area == Area.LIST || h.area == Area.GRID) }
        } else for(row in 0..1) {
            val at = first + row*columns
            if(at < items.size) {
                CardRow(h,items.drop(at).take(columns),columns,if(active) index-at else -1)
                Spacer(Modifier.height(if(columns == 2) 12.dp else 16.dp))
            }
        }
    }
}
