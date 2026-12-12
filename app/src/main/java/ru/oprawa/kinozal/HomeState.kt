package ru.oprawa.kinozal

import androidx.compose.runtime.*

enum class Area { HERO, MORE, WALL, MENU, LIST, GRID, SEARCH, SETTINGS, EDIT_PINS, EDIT_SECTIONS, FIND, WITHIN, GUIDE, IMPORT }
enum class Page(val title: String) {
    SEARCH("Поиск"), HOME("Главная"), SUBS("Подписки"), LIBRARY("Библиотека"), SHORTS("Shorts"),
    TEST(if (BuildConfig.DEBUG) "Проверка плеера" else ""), SETTINGS("Настройки"), COLLECTION("Канал")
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

val shelves = linkedMapOf("history" to "История","later" to "Смотреть позже","saved" to "Сохранённые")
fun Library.order(): List<Page> {
    revision
    return restoreSectionOrder(prefs.getString("order",null))
}
fun Library.sections() = listOf(Page.SEARCH,Page.HOME) + order().filter { flag(it.name) }
fun indexFor(items: List<Film>, key: String?, fallback: Int): Int =
    items.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: fallback.coerceIn(0,items.lastIndex.coerceAtLeast(0))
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

internal const val IMPORT_ROW = "import"
internal const val MORE_ROW = "more"
internal const val FEED_BATCH = 12

internal fun subscriptionRows(items: List<Film>, loaded: Int): List<String> = buildList {
    add(IMPORT_ROW)
    if (items.isNotEmpty()) {
        add("")
        if (items.size > loaded) add(MORE_ROW)
        items.forEach { add(it.id) }
    }
    add("+")
}

data class Selection(val id: String, val fallback: Int)
data class Location(val page: Page,val area: Area,val cursor: Int)
data class Popup(val film: Film, val extra: Boolean = false, val index: Int = 0, val why: Boolean = false)
class HomeState(val lib: Library) {
    var page by mutableStateOf(Page.HOME)
    var area by mutableStateOf(Area.HERO)
    var cursor by mutableIntStateOf(1)
    var origin by mutableStateOf(Area.HERO)
    var shelf by mutableIntStateOf(0)
    var channel by mutableStateOf("")
    var previousOwners by mutableStateOf<List<Film>?>(null)
    var loadedOwners by mutableIntStateOf(0)
    var nextBatch by mutableIntStateOf(0)
    val importRow get() = channel == IMPORT_ROW || subscriptions.isEmpty() && channel != "+"
    val hasMore get() = loadedOwners < subscriptions.size && subscriptions.size > FEED_BATCH
    var collection by mutableStateOf<Film?>(null)
    var within by mutableStateOf(SearchState())
    var collectionAction by mutableIntStateOf(0)
    var oldest by mutableStateOf(false)
    val inChannel get() = page == Page.COLLECTION && collection?.kind == Kind.CHANNEL
    var previous by mutableStateOf<Location?>(null)
    var search by mutableStateOf(SearchState())
    var find by mutableStateOf(SearchState())
    var fromSettings by mutableStateOf(false)
    var pinIndex by mutableIntStateOf(0)
    var guideSource by mutableStateOf(Area.WALL)
    var popup by mutableStateOf<Popup?>(null)
    var message by mutableStateOf("")
    var online by mutableStateOf(lib.list("feed.v3"))
    private var slate by mutableStateOf(emptyList<Suggestion>())
    private fun candidates() = (online + featured).distinctBy { it.key }
    private fun hero() = lib.unfinished()?.takeUnless(::muted) ?:
        (featured + online).firstOrNull { !it.short && !muted(it) }
    var featuredFilm by mutableStateOf(hero() ?: nasa)
    val hasHero get() = !muted(featuredFilm)
    fun rank(resetHero: Boolean = false) {
        if(resetHero || !hasHero) featuredFilm = hero() ?: nasa
        val ranked = recommendations(candidates(), lib.list("history"), lib.list("later") + lib.list("saved"),
            pins, subscriptions, lib.list("excluded").map { it.id }.toSet(), lib.list("hidden").map { it.key }.toSet(),
            featuredFilm.key)
        val locked = area == Area.WALL || (area == Area.MENU && origin == Area.WALL) ||
            area == Area.GUIDE || popup != null
        slate = mergeRecommendations(slate, ranked, locked)
    }
    fun reason(f: Film): String = when {
        featuredFilm.key == f.key && lib.start(f) > 0 -> "Вы остановились на " + stamp(lib.start(f)) + "."
        else -> slate.firstOrNull { it.video.key == f.key }?.reason ?: "Из начальной подборки Кинозала."
    }
    var busy by mutableStateOf(false)
    var failure by mutableStateOf(false)
    var retry by mutableIntStateOf(0)
    var guideKey by mutableStateOf<String?>(null)
    var feedFailed by mutableStateOf(false)
    val fetched = mutableStateMapOf<String,List<Film>>()
    val selections = mutableStateMapOf<String,Selection>()
    val subscriptions get() = lib.list("subscriptions")
    val pins get() = lib.list("pins")
    val menu get() = lib.sections()
    val selectedChannel get() = subscriptions.find { it.id == channel }
    val listIndex get() = if(page == Page.LIBRARY) shelf else subscriptions.indexOfFirst { it.id == channel }+1
    val group: String get() = when(page) {
        Page.LIBRARY -> shelves.keys.elementAt(shelf)
        Page.SUBS -> "subs/" + (selectedChannel?.id ?: if(importRow || channel == "+") "actions" else "all")
        Page.COLLECTION -> "open/" + collection?.key
        else -> page.name
    }
    fun muted(f: Film) = lib.has("hidden",f) || lib.list("excluded").any { it.id == f.channelId }
    init { rank() }
    fun picks(): List<Film> = slate.map { it.video }.filterNot { muted(it) || it.key == featuredFilm.key }
    fun grid(): List<Film> = when(page) {
        Page.LIBRARY -> lib.list(group)
        Page.SUBS, Page.COLLECTION -> fetched[group].orEmpty().let { if(inChannel && oldest) it.asReversed() else it }
        Page.SHORTS -> online.filter { it.short }
        Page.TEST -> playerChecks
        else -> picks()
    }
    fun index(items: List<Film> = grid()): Int {
        val selection = selections[group]
        return indexFor(items,selection?.id,selection?.fallback ?: 0)
    }
    fun select(items: List<Film>, at: Int) { items.getOrNull(at)?.let { selections[group] = Selection(it.key,at) } }
    fun showMenu() {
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
        previous = Location(page,area,cursor)
        page = Page.COLLECTION
        collectionAction = 0
        oldest = false
        collection = item
        area = Area.LIST
    }
    fun leaveCollection() {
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
    fun guide() { guideKey = null; guideSource = area; area = Area.GUIDE }
    fun enterMenu() {
        val chosen = menu.getOrNull(cursor)
        if(chosen == null) {
            val pinned = pins.getOrNull(cursor - menu.size)
            if (pinned != null) openCollection(pinned) else area = Area.SETTINGS
            return
        }
        page = chosen
        when(chosen) {
            Page.SEARCH -> { search = SearchState(); area = Area.SEARCH }
            Page.HOME -> home()
            Page.TEST,Page.SHORTS -> area = Area.GRID
            else -> area = Area.LIST
        }
    }
    fun handle(key: Remote, exit: () -> Unit, play: (Film) -> Unit) {
        val items = grid()
        val at = index(items)
        val current = items.getOrNull(at)
        when(area) {
            Area.MENU -> when(key) {
                Remote.UP -> cursor = (cursor-1).coerceAtLeast(0)
                Remote.DOWN -> cursor = (cursor+1).coerceAtMost(menu.size + pins.size)
                Remote.RIGHT,Remote.OK -> enterMenu()
                Remote.BACK -> if(page == Page.HOME) area = origin else home()
                else -> Unit
            }
            Area.HERO,Area.MORE -> when(key) {
                Remote.LEFT  -> if(area == Area.MORE) area = Area.HERO else showMenu()
                Remote.RIGHT -> if(!hasHero) showMenu() else if(area == Area.HERO) area = Area.MORE else guide()
                Remote.DOWN -> if(items.isNotEmpty()) area = Area.WALL
                Remote.OK, Remote.HOLD -> if(!hasHero) showMenu() else if(key == Remote.HOLD || area == Area.MORE) popup = Popup(featuredFilm) else play(featuredFilm)
                Remote.BACK -> if(area == Area.MORE) area = Area.HERO else exit()
                else -> Unit
            }
            Area.LIST -> {
                val sub = page == Page.SUBS
                val libPage = page == Page.LIBRARY
                val add = sub && channel == "+"
                when(key) {
                    Remote.LEFT,Remote.BACK -> if(page == Page.COLLECTION) leaveCollection() else showMenu()
                    Remote.UP,Remote.DOWN -> {
                        val delta = if(key == Remote.UP) -1 else 1
                        if(inChannel && items.isNotEmpty()) collectionAction = (collectionAction+delta).coerceIn(0,2)
                        if(libPage) shelf = (shelf+delta).coerceIn(0,2)
                        if(sub) {
                            val rows = subscriptionRows(subscriptions, maxOf(loadedOwners, FEED_BATCH))
                            val row = rows.indexOf(if(importRow) IMPORT_ROW else channel).coerceAtLeast(0)
                            channel = rows[(row + delta).coerceIn(0,rows.lastIndex)]
                        }
                    }
                    Remote.HOLD -> selectedChannel?.takeIf { sub }?.let {
                        lib.toggle("pins",it)
                        message = if(lib.isPinned(it.id)) "Канал закреплён" else "Канал откреплён"
                    }
                    Remote.OK,Remote.RIGHT -> when {
                        sub && importRow -> area = Area.IMPORT
                        add -> findPin(false)
                        sub && channel == MORE_ROW -> if(!busy) { nextBatch = loadedOwners; retry++ }
                        failure && items.isEmpty() -> retry++
                        inChannel && key == Remote.OK && collectionAction == 1 && items.isNotEmpty() -> {
                            within = SearchState()
                            area = Area.WITHIN
                        }
                        inChannel && key == Remote.OK && collectionAction == 2 && items.isNotEmpty() -> {
                            oldest = !oldest
                            selections.remove(group)
                        }
                        inChannel && key == Remote.OK -> {
                            lib.toggle("subscriptions",collection!!)
                            message = if(lib.has("subscriptions",collection!!)) "Канал добавлен в подписки" else "Подписка отменена"
                        }
                        items.isNotEmpty() -> area = Area.GRID
                        failure -> retry++
                    }
                    else -> Unit
                }
            }
            Area.WALL, Area.GRID -> {
                val wall = area == Area.WALL
                val wide = page in listOf(Page.TEST, Page.SHORTS)
                val columns = if(wall || wide) 3 else 2
                when {
                    key == Remote.BACK -> area = when { wall -> Area.HERO; wide -> { showMenu(); Area.MENU }; else -> Area.LIST }
                    key == Remote.LEFT && at%columns == 0 -> if(wall || wide) showMenu() else area = Area.LIST
                    wall && key == Remote.RIGHT && (at%3 == 2 || at == items.lastIndex) -> guide()
                    wall && key == Remote.UP && at<3 -> area = Area.HERO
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
