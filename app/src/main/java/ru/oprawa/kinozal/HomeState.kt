package ru.oprawa.kinozal

import androidx.compose.runtime.*

enum class Area { HERO, MORE, WALL, MENU, LIST, GRID, SEARCH, SETTINGS, EDIT_PINS, EDIT_SECTIONS, FIND, WITHIN, ACCOUNT }
enum class Page(val title: String) {
    SEARCH("Поиск"), HOME("Главная"), SUBS("Подписки"), LIBRARY("Библиотека"), SHORTS("Shorts"),
    TEST(if (BuildConfig.DEBUG) "Проверка плеера" else ""), SETTINGS("Настройки"), COLLECTION("Канал"), ACCOUNT("Аккаунт YouTube")
}
internal fun editableSections(debug: Boolean): List<Page> = buildList {
    add(Page.SUBS)
    add(Page.LIBRARY)
    add(Page.SHORTS)
    if (debug) add(Page.TEST)
}
val editable = editableSections(BuildConfig.DEBUG && BuildConfig.LOCAL_SAMPLES)

internal fun restoreSectionOrder(raw: String?, available: List<Page> = editable): List<Page> {
    val custom = raw.orEmpty().split(",").mapNotNull { name -> available.find { it.name == name } }
    return (custom + available).distinct()
}

val accountShelves = linkedMapOf("history" to "История","later" to "Смотреть позже","liked" to "Понравившиеся","playlists" to "Плейлисты")
val shelves = linkedMapOf("history" to "История","later" to "Смотреть позже","saved" to "Сохранённые")
fun Library.order(): List<Page> {
    revision
    return restoreSectionOrder(prefs.getString("order",null))
}
fun Library.sections() = listOf(Page.SEARCH,Page.HOME) + order().filter { flag(it.name) }
fun indexFor(items: List<Film>, key: String?, fallback: Int): Int {
    val at = fallback.coerceIn(0,items.lastIndex.coerceAtLeast(0))
    if (key == null || items.getOrNull(at)?.key == key) return at
    return items.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: at
}
fun nextIndex(index: Int, key: Remote, count: Int, columns: Int): Int {
    if(count < 1) return 0
    return when(key) {
        Remote.LEFT -> if(index % columns != 0) index-1 else index
        Remote.RIGHT -> if(index % columns < columns-1) index+1 else index
        Remote.DOWN -> if(index / columns < (count-1)/columns) index+columns else index
        Remote.UP -> index-columns
        else -> index
    }.coerceIn(0,count-1)
}

internal const val LOGIN_ROW = "login"
internal const val MORE_ROW = "more"
internal const val FEED_BATCH = 12

internal fun subscriptionRows(items: List<Film>, loaded: Int): List<String> = buildList {
    add(LOGIN_ROW)
    if (items.isNotEmpty()) {
        add("")
        if (items.size > loaded) add(MORE_ROW)
        items.forEach { add(it.id) }
    }
    add("+")
}

internal fun moveSubscription(rows: List<String>, current: String, delta: Int): String {
    val index = rows.indexOf(current).coerceAtLeast(0)
    return rows.getOrNull((index + delta).coerceIn(0,rows.lastIndex.coerceAtLeast(0))).orEmpty()
}

data class Selection(val id: String, val fallback: Int)
data class Location(val page: Page,val area: Area,val cursor: Int)
data class Popup(val film: Film, val extra: Boolean = false, val index: Int = 0, val why: Boolean = false)
class HomeState(val lib: Library) {
    val connected = lib.signedIn
    internal val shortFeed = ShortFeedState()
    internal var shortEntry by mutableStateOf(ShortEntry.IDLE)
    internal var menuVisit by mutableIntStateOf(0)
        private set
    internal val shortSelected by derivedStateOf {
        area == Area.MENU && menu.getOrNull(cursor) == Page.SHORTS
    }
    val shelvesShown get() = if(connected) accountShelves else shelves
    var beforeAccount by mutableStateOf(Area.MENU)
    fun account() { beforeAccount = area; area = Area.ACCOUNT }
    var page by mutableStateOf(Page.HOME)
    var area by mutableStateOf(Area.HERO)
    var cursor by mutableIntStateOf(1)
    var origin by mutableStateOf(Area.HERO)
    var shelf by mutableIntStateOf(0)
    internal var shelfMove by mutableIntStateOf(0)
        private set
    var channel by mutableStateOf("")
    var previousOwners by mutableStateOf<List<Film>?>(null)
    var loadedOwners by mutableIntStateOf(0)
    var nextBatch by mutableIntStateOf(0)
    val loginRow get() = !connected && (channel == LOGIN_ROW || subscriptions.isEmpty() && channel != "+")
    val hasMore get() = !connected && loadedOwners < subscriptions.size && subscriptions.size > FEED_BATCH
    var collection by mutableStateOf<Film?>(null)
    // Only installed on the channel opened over a paused player.
    var leavePlayerChannel: (() -> Unit)? = null
    internal val fields = SearchFields()
    var within: SearchState
        get() = fields.within
        set(value) { fields.within = value }
    var collectionAction by mutableIntStateOf(0)
    internal var channelScreen by mutableStateOf(ChannelScreen())
    internal val channelActions get() = channelActions(connected,channelScreen.section,grid().isNotEmpty(),channelScreen.membership)
    private var parentChannel: Film? = null
    private var parentArea = Area.GRID
    var oldest by mutableStateOf(false)
    val inChannel get() = page == Page.COLLECTION && collection?.kind == Kind.CHANNEL
    var previous by mutableStateOf<Location?>(null)
    var search: SearchState
        get() = fields.general
        set(value) { fields.general = value }
    var find: SearchState
        get() = fields.pins
        set(value) { fields.pins = value }
    var fromSettings by mutableStateOf(false)
    var pinIndex by mutableIntStateOf(0)
    var popup by mutableStateOf<Popup?>(null)
    var message by mutableStateOf("")
    var online by mutableStateOf(lib.list("feed.v3").filterNot { it.live || it.scheduledAt > 0 })
    private var slate by mutableStateOf(emptyList<Suggestion>())
    private fun candidates() = if(connected) online else (online + featured).distinctBy { it.key }
    private fun hero() = if (connected) accountHero(online) else lib.unfinished()?.takeUnless(::muted) ?:
        (online + featured).firstOrNull { it.kind == Kind.VIDEO && !it.short && it.scheduledAt == 0L && !muted(it) }
    var featuredFilm by mutableStateOf(hero() ?: beast)
    val hasHero by derivedStateOf(structuralEqualityPolicy()) {
        if (connected) online.any { it == featuredFilm && !it.short && it.kind == Kind.VIDEO }
        else {
            lib.revision
            !muted(featuredFilm)
        }
    }
    fun rank(resetHero: Boolean = false) {
        if(resetHero || !hasHero) featuredFilm = hero() ?: beast
        if(connected) return
        val ranked = recommendations(candidates(), lib.list("history"), lib.list("later") + lib.list("saved"),
            pins, subscriptions, lib.list("excluded").map { it.id }.toSet(), lib.list("hidden").map { it.key }.toSet(),
            featuredFilm.key)
        val locked = area == Area.WALL || (area == Area.MENU && origin == Area.WALL) ||
            popup != null
        slate = mergeRecommendations(slate, ranked, locked)
    }
    fun reason(f: Film): String = when {
        connected -> "На главной YouTube"
        featuredFilm.key == f.key && lib.start(f) > 0 -> "Вы остановились на " + stamp(lib.start(f)) + "."
        else -> slate.firstOrNull { it.video.key == f.key }?.reason ?: "Из начальной подборки OprawaTube."
    }
    var accountError by mutableStateOf("")
    val continuations = mutableStateMapOf<String,String>()
    // Pressing Down on a long last shelf may request ONE page even if the
    // horizontal selection is far from its end. Never chase the next cursor.
    internal var requestedHomePage by mutableStateOf<HomeAdvance?>(null)
    internal var pagingFailure by mutableStateOf<String?>(null)
    internal var uploadArchive by mutableStateOf<UploadArchive?>(null)
    var busy by mutableStateOf(false)
    var failure by mutableStateOf(false)
    var retry by mutableIntStateOf(0)
    var channelsFailed by mutableStateOf(false)
    var channelsLoading by mutableStateOf(false)
    internal var profiles by mutableStateOf(emptyList<AccountProfile>())
    internal var identity by mutableStateOf<AccountIdentity?>(null)
    var identityLoading by mutableStateOf(false)
    internal val metadata = mutableStateMapOf<String,Film>()
    private val byChannel = mutableStateMapOf<String,String>()
    internal fun rememberDetails(item: Film) {
        if(metadata.size >= 180) metadata.keys.firstOrNull()?.let { metadata.remove(it) }
        metadata[item.key] = item
        if(item.channelId.isNotBlank() && item.authorThumb.isNotBlank()) {
            if(byChannel.size >= 100) byChannel.keys.firstOrNull()?.let { byChannel.remove(it) }
            byChannel[item.channelId] = item.authorThumb
        }
    }
    fun detailed(item: Film): Film {
        val film = item.withCardDetails(metadata[item.key])
        if(film.authorThumb.isNotBlank() || film.channelId.isBlank()) return film
        return byChannel[film.channelId]?.let { film.copy(authorThumb=it) } ?: film
    }
    var feedFailed by mutableStateOf(false)
    internal var guestFeedStamp: GuestFeedStamp? = null
    val fetched = mutableStateMapOf<String,List<Film>>()
    val selections = mutableStateMapOf<String,Selection>()
    private val authors by derivedStateOf { recentSubscriptionAuthors(fetched["subs/all"].orEmpty().map(::detailed)) }
    val partialChannels get() = connected && fetched["channels"].isNullOrEmpty() && authors.isNotEmpty()
    val subscriptions get() = if(connected) fetched["channels"].orEmpty().ifEmpty { authors } else lib.list("subscriptions")
    val pins get() = lib.list("pins")
    val menu by derivedStateOf { lib.sections() }
    val selectedChannel get() = subscriptions.find { it.id == channel }
    val listIndex get() = if(page == Page.LIBRARY) shelf else subscriptions.indexOfFirst { it.id == channel }+1
    val group: String get() = when(page) {
        Page.LIBRARY -> shelvesShown.keys.elementAt(shelf)
        Page.SUBS -> "subs/" + (selectedChannel?.id ?: if(loginRow || channel == "+") "actions" else "all")
        Page.COLLECTION -> "open/" + collection?.key + if(inChannel) "/"+channelScreen.section.name else ""
        else -> page.name
    }
    fun muted(f: Film) = lib.has("hidden",f) || lib.list("excluded").any { it.id == f.channelId }
    init { lib.attach(this); rank() }

    internal fun forgetGuestHistory() {
        if(connected) return
        selections.remove("history")
        selections.remove("HOME")
        shelfPositions.clear()
        // The guest home feed and its reasons depend on recently watched authors.
        online = emptyList()
        slate = emptyList()
        rank(resetHero = true)
        retry++
    }
    var discovery by mutableStateOf(emptyList<Film>())
    // D-pad focus does not change the feed. Keep the same rows while the catalogue,
    // featured item and user's visibility preferences stay the same.
    private val baseRows by derivedStateOf {
        val heroKey = featuredFilm.key
        if(connected) online.filter { !it.short && it.key != heroKey }
        else {
            lib.revision
            val hidden = lib.list("hidden").mapTo(hashSetOf()) { it.key }
            val excluded = lib.list("excluded").mapTo(hashSetOf()) { it.id }
            slate.mapNotNull { item ->
                item.video.takeUnless { it.key == heroKey || it.key in hidden || it.channelId in excluded }
            }
        }
    }
    internal var accountHome by mutableStateOf<HomeShelves?>(null)
    internal var wallAnchor by mutableStateOf<String?>(null)
        private set
    private var anchoredShelf: String? = null
    internal val shelfPositions = mutableStateMapOf<String,Selection>()
    // Some TV cards carry the author's name but no channel endpoint. Only use
    // a verified public byline for the exact video when it becomes available.
    private val resolvedOwners by derivedStateOf(structuralEqualityPolicy()) {
        baseRows.take(24).mapNotNull {
            if(it.kind == Kind.VIDEO && it.channelId.isBlank()) metadata[it.key]?.channel() else null
        }.distinctBy { it.id }
    }
    internal val homeFeed by derivedStateOf {
        accountHome?.withExtraCards(discovery + resolvedOwners)
            ?: homeShelves(withDiscovery(baseRows,discovery) + resolvedOwners)
    }
    fun picks(): List<Film> = homeFeed.items
    fun homeRows(): List<Film> = baseRows
    internal fun repeatWithinShelf(key: Remote) {
        if (area != Area.WALL || popup != null || homeFeed.rows.isEmpty()) return
        val here = homeFeed.position(index(homeFeed.items))
        // Holding Left stops at the first card. Opening the rail takes a fresh press.
        homeFeed.move(here,key,shelfPositions)?.takeIf { it != here }?.let(::pickHome)
    }
    internal fun pickHome(at: HomePosition) {
        val row = homeFeed.rows.getOrNull(at.row) ?: return
        val item = row.cards.getOrNull(at.column) ?: return
        requestedHomePage = null
        if (anchoredShelf != row.key) {
            anchoredShelf = row.key
            wallAnchor = homeFeed.rows[minOf(at.row,(homeFeed.rows.size-2).coerceAtLeast(0))].key
        }
        shelfPositions[row.key] = Selection(item.key,at.column)
        selections["HOME"] = Selection(item.key,homeFeed.index(at))
    }
    fun grid(): List<Film> = when(page) {
        Page.LIBRARY -> if(connected) fetched[group].orEmpty() else lib.list(group)
        Page.SUBS, Page.COLLECTION -> if(inChannel) channelScreen.active?.items.orEmpty().let {
            if(oldest) it.asReversed() else it
        } else fetched[group].orEmpty()
        Page.SHORTS -> fetched["SHORTS"].orEmpty()
        Page.TEST -> playerChecks
        else -> picks()
    }
    fun index(items: List<Film> = grid()): Int {
        val selection = selections[group]
        return indexFor(items,selection?.id,selection?.fallback ?: 0)
    }
    fun select(items: List<Film>, at: Int) { items.getOrNull(at)?.let { selections[group] = Selection(it.key,at) } }
    fun showMenu() {
        shortEntry = ShortEntry.IDLE
        menuVisit++
        origin = area
        cursor = menu.indexOf(page).takeIf { it>=0 } ?: 1
        area = Area.MENU
    }
    fun home() {
        page = Page.HOME
        area = Area.HERO
        rank(resetHero = true)
    }
    fun openCollection(item: Film) {
        if(inChannel && item.kind == Kind.PLAYLIST) {
            parentChannel = collection
            parentArea = if(area == Area.WITHIN) Area.LIST else area
            collection = item
            area = Area.LIST
            return
        }
        parentChannel = null
        channelScreen = ChannelScreen()
        previous = Location(page,area,cursor)
        page = Page.COLLECTION
        collectionAction = 0
        oldest = false
        collection = item
        area = Area.LIST
    }
    fun leaveCollection() {
        parentChannel?.let {
            collection = it
            parentChannel = null
            area = parentArea
            return
        }
        leavePlayerChannel?.let { it(); return }
        channelScreen = ChannelScreen()
        val p = previous
        if(p == null) home() else { page = p.page; area = p.area; cursor = p.cursor }
        previous = null
        collection = null
    }
    fun findPin(settings: Boolean) {
        fromSettings = settings
        find = SearchState()
        area = Area.FIND
    }
    fun enterMenu() {
        val chosen = menu.getOrNull(cursor)
        if (chosen == Page.SHORTS) {
            shortEntry = ShortEntry.OPEN
            return
        }
        if(chosen == null) {
            val pinned = pins.getOrNull(cursor - menu.size)
            when {
                pinned != null -> openCollection(pinned)
                else -> area = Area.SETTINGS
            }
            return
        }
        if (!connected && (chosen == Page.SUBS && subscriptions.isEmpty() ||
                chosen == Page.LIBRARY && shelves.keys.all { lib.list(it).isEmpty() })) {
            account()
            return
        }
        if(connected && chosen == page && (chosen == Page.SUBS || chosen == Page.LIBRARY)) retry++
        page = chosen
        when(chosen) {
            Page.SEARCH -> { search = SearchState(); area = Area.SEARCH }
            Page.HOME -> home()
            Page.TEST -> area = Area.GRID
            else -> area = Area.LIST
        }
    }
    fun handle(key: Remote, exit: () -> Unit, play: (Film) -> Unit) {
        if (key != Remote.DOWN || area != Area.WALL) requestedHomePage = null
        if (area == Area.MENU) {
            val before = cursor
            when(key) {
                Remote.UP -> cursor = (cursor-1).coerceAtLeast(0)
                Remote.DOWN -> cursor = (cursor+1).coerceAtMost(menu.size + pins.size)
                Remote.RIGHT -> if (page == Page.HOME && menu.getOrNull(cursor) == page) area = origin else enterMenu()
                Remote.OK -> enterMenu()
                Remote.BACK -> if(page == Page.HOME) area = origin else home()
                else -> Unit
            }
            if (cursor != before || area != Area.MENU) {
                // Invalidate even a fast out-and-back before the next Compose frame.
                shortEntry = ShortEntry.IDLE
                menuVisit++
            }
            return
        }
        val items = grid()
        val at = index(items)
        val current = if (key == Remote.OK || key == Remote.HOLD) items.getOrNull(at)?.let(::detailed) else null
        when(area) {
            Area.HERO,Area.MORE -> when(key) {
                Remote.LEFT  -> if(area == Area.MORE) area = Area.HERO else showMenu()
                Remote.RIGHT -> if(!hasHero) showMenu() else if(area == Area.HERO) area = Area.MORE
                Remote.DOWN -> if(items.isNotEmpty()) {
                    pickHome(homeFeed.position(at))
                    area = Area.WALL
                }
                Remote.OK, Remote.HOLD -> if(!hasHero && connected && !busy) retry++ else if(!hasHero) showMenu() else if(key == Remote.HOLD || area == Area.MORE) popup = Popup(detailed(featuredFilm)) else play(detailed(featuredFilm))
                Remote.BACK -> if(area == Area.MORE) area = Area.HERO else exit()
                else -> Unit
            }
            Area.LIST -> {
                if(inChannel && channelScreen.choosing >= 0) return handleSectionChoice(key)
                val action = if(inChannel) channelActions.getOrNull(collectionAction) else null
                val sub = page == Page.SUBS
                val libPage = page == Page.LIBRARY
                val add = sub && channel == "+"
                when(key) {
                    Remote.LEFT,Remote.BACK -> if(page == Page.COLLECTION) leaveCollection() else showMenu()
                    Remote.UP,Remote.DOWN -> {
                        val oldGroup = group
                        val delta = if(key == Remote.UP) -1 else 1
                        if(inChannel) collectionAction = (collectionAction+delta).coerceIn(0,channelActions.lastIndex)
                        if(libPage) shelf = (shelf+delta).coerceIn(0,shelvesShown.size-1)
                        if(sub) {
                            val rows = if(connected) listOf("") + subscriptions.map { it.id }
                            else subscriptionRows(subscriptions, maxOf(loadedOwners, FEED_BATCH))
                            channel = moveSubscription(rows,if(loginRow) LOGIN_ROW else channel,delta)
                        }
                        if(group != oldGroup) {
                            // A rapid A → B → A may happen before Compose sees B.
                            // Invalidate A's earlier request even if the final group matches.
                            shelfMove++
                            failure = false
                            accountError = ""
                            busy = group != "subs/actions" && (connected || sub)
                        }
                    }
                    Remote.HOLD -> selectedChannel?.takeIf { sub && !connected }?.let {
                        lib.toggle("pins",it)
                        message = if(lib.isPinned(it.id)) "Канал закреплён" else "Канал откреплён"
                    }
                    Remote.OK,Remote.RIGHT -> when {
                        sub && connected && channel == "" && !busy && (items.isEmpty() || (channelsFailed && key == Remote.OK)) -> retry++
                        sub && loginRow -> account()
                        add -> findPin(false)
                        sub && channel == MORE_ROW -> if(!busy) { nextBatch = loadedOwners; retry++ }
                        action == ChannelAction.SECTION && key == Remote.OK && channelScreen.sections.size > 1 ->
                            channelScreen.choosing = channelScreen.sections.indexOf(channelScreen.section).coerceAtLeast(0)
                        key == Remote.OK && action == ChannelAction.FOLLOW && connected ->
                            channelScreen.confirmFollow = true
                        failure && items.isEmpty() -> retry++
                        key == Remote.OK && action == ChannelAction.SEARCH -> {
                            within = SearchState()
                            area = Area.WITHIN
                        }
                        key == Remote.OK && action == ChannelAction.ORDER -> {
                            oldest = !oldest
                            if(oldest && channelScreen.active?.next != null) message = "От старых к новым среди загруженных видео"
                            selections.remove(group)
                        }
                        key == Remote.OK && action == ChannelAction.FOLLOW -> {
                            lib.toggle("subscriptions",collection!!)
                            message = if(lib.has("subscriptions",collection!!)) "Канал добавлен в подписки" else "Подписка отменена"
                        }
                        items.isNotEmpty() -> area = Area.GRID
                        failure -> retry++
                    }
                    else -> Unit
                }
            }
            Area.WALL -> {
                val here = homeFeed.position(at)
                when(key) {
                    Remote.BACK -> area = Area.HERO
                    Remote.OK -> if(current != null) play(current) else if(failure || feedFailed) retry++
                    Remote.HOLD -> if(current != null) popup = Popup(current)
                    Remote.LEFT,Remote.RIGHT,Remote.DOWN,Remote.UP -> {
                        val next = homeFeed.move(here,key,shelfPositions)
                        when {
                            next == null -> if(key == Remote.LEFT) showMenu() else area = Area.HERO
                            next == here && key == Remote.DOWN && connected -> {
                                val token = continuations[group]
                                if (token != null && items.isNotEmpty()) requestedHomePage = HomeAdvance(token,items[at].key)
                                if (pagingFailure == group) pagingFailure = null
                            }
                            next == here && pagingFailure == group && key == Remote.RIGHT -> pagingFailure = null
                            else -> pickHome(next)
                        }
                    }
                    else -> Unit
                }
            }
            Area.GRID -> {
                val wide = page in listOf(Page.TEST, Page.SHORTS)
                val columns = if(wide) 3 else 2
                when {
                    key == Remote.BACK || key == Remote.LEFT && at%columns == 0 -> if(wide) showMenu() else area = Area.LIST
                    pagingFailure == group && key == Remote.DOWN && at + columns >= items.size ->
                        pagingFailure = null
                    inChannel && channelScreen.failedMore && (if(oldest) key == Remote.UP && at < 2 else key == Remote.DOWN && at + 2 >= items.size) -> {
                        channelScreen.failedMore = false
                        channelScreen.retryMore++
                    }
                    key == Remote.HOLD && current != null -> popup = Popup(current)
                    key == Remote.OK && current != null -> play(current)
                    key == Remote.OK && (failure || feedFailed) -> retry++
                    else -> select(items,nextIndex(at,key,items.size,columns))
                }
            }
            else -> Unit
        }
    }
}
