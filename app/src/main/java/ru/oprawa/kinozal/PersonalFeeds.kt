package ru.oprawa.kinozal

import androidx.compose.runtime.*
import kotlinx.coroutines.*

internal fun personalShelf(key: String) = when(key) {
    "HOME" -> AccountFeed.HOME
    "subs/all" -> AccountFeed.SUBSCRIPTIONS
    "history" -> AccountFeed.HISTORY
    "later" -> AccountFeed.LATER
    "liked" -> AccountFeed.LIKED
    "playlists" -> AccountFeed.PLAYLISTS
    "SHORTS" -> AccountFeed.SHORTS
    else -> null
}

private fun problem(e: Exception): String = when {
    e is AccountSignInRequired || (e is LoginFailure && e.issue == LoginIssue.REVOKED) ->
        "YouTube требует повторного входа. Отключите аккаунт и войдите снова."
    e is LoginFailure && e.issue == LoginIssue.STORAGE ->
        "Не удалось открыть ключ входа. Отключите аккаунт и войдите снова."
    e is AccountFeedNudge -> "В этом разделе YouTube пока нет доступной ленты."
    else -> "Не удалось загрузить раздел YouTube"
}

internal fun accountHero(items: List<Film>) = items.firstOrNull { it.kind == Kind.VIDEO && !it.short }

internal fun retainSelection(focused: String?, previous: List<Film>, result: AccountPage): Boolean =
    result.next != null && previous.size > result.items.size && focused != null &&
        previous.any { it.key == focused } && result.items.none { it.key == focused }

internal suspend fun nextAccountPage(
    start: String?, home: Boolean = false, load: suspend (String?) -> AccountPage
): AccountPage {
    var page = start
    val seen = hashSetOf<String?>()
    val items = linkedMapOf<String,Film>()
    val minimum = if(home && start == null) 2 else 1
    repeat(4) {
        currentCoroutineContext().ensureActive()
        seen.add(page)
        val result = load(page)
        for(item in result.items) {
            if(!home || (item.kind == Kind.VIDEO && !item.short)) items.putIfAbsent(item.key,item)
        }
        page = result.next?.takeUnless { it in seen }
        if(items.size >= minimum || page == null) return AccountPage(items.values.toList(),page)
    }
    return AccountPage(items.values.toList(),page)
}

/** Pages only live in the current account's composition. Never cache or merge with guest feeds. */
@Composable
internal fun PersonalFeeds(h: HomeState, tv: TvAccount) {
    val group = h.group
    val retry = h.retry
    val section = personalShelf(group)
    val owner = when(h.page) {
        Page.COLLECTION -> h.collection
        Page.SUBS -> h.selectedChannel
        else -> null
    }
    LaunchedEffect(h.message) {
        if(h.message.isNotEmpty()) { delay(3300); h.message = "" }
    }
    LaunchedEffect(h,h.page == Page.SUBS,retry,h.channelRetry) {
        if(h.page != Page.SUBS) return@LaunchedEffect
        var token: String? = null
        val seen = hashSetOf<String>()
        val channels = linkedMapOf<String,Film>()
        try {
            do {
                val result = tv.fetch(AccountFeed.CHANNELS,token)
                ensureActive()
                result.items.filter { it.kind == Kind.CHANNEL }.forEach { channels[it.id] = it }
                // During refresh, keep the selected channel reachable until its own page arrives.
                if(h.selectedChannel == null || h.channel in channels) h.fetched["channels"] = channels.values.toList()
                token = result.next
                if(token != null) delay(150)
            } while(token != null && seen.add(token) && seen.size < 150)
            if(h.channel !in channels) h.channel = ""
            h.fetched["channels"] = channels.values.toList()
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) {
            h.message = "Не удалось загрузить список каналов"
        }
    }

    suspend fun loadPage(token: String?): AccountPage = nextAccountPage(token, home = group == "HOME") { next ->
        if(owner != null) tv.collection(owner,next)
        else tv.fetch(checkNotNull(section),next)
    }

    fun display(result: AccountPage, append: Boolean) {
        val existing = if(!append) emptyList() else if(group == "HOME") h.online else h.fetched[group].orEmpty()
        val items = (existing + result.items).distinctBy { it.key }
        if(group == "HOME") {
            h.online = items.filter { it.kind == Kind.VIDEO }
            h.rank(resetHero = !append)
            if(h.picks().isEmpty()) {
                if(h.area == Area.WALL) h.area = Area.HERO
                if(h.origin == Area.WALL) h.origin = Area.HERO
                if(h.guideSource == Area.WALL) h.guideSource = Area.HERO
            }
        } else h.fetched[group] = items
        if(result.next == null || (append && items.size == existing.size)) h.continuations.remove(group)
        else h.continuations[group] = result.next
    }

    LaunchedEffect(h,group,retry) {
        h.failure = false
        h.accountError = ""
        h.busy = false
        if(section == null && owner == null) return@LaunchedEffect
        h.busy = true
        try {
            if(owner != null) delay(160)
            val result = loadPage(null)
            ensureActive()
            if(h.group != group) return@LaunchedEffect
            val maintain = if(group == "HOME") h.online else h.fetched[group].orEmpty()
            val focused = h.selections[group]?.id
            // Returning from playback shouldn't lose a card on a later page.
            if(!retainSelection(focused,maintain,result))
                display(result,false)
            if(group == "HOME" && !h.hasHero) h.failure = true
            if(h.area == Area.GRID && h.page in listOf(Page.SUBS,Page.LIBRARY,Page.COLLECTION) && h.grid().isEmpty()) h.area = Area.LIST
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) {
            if(h.group == group) {
                h.failure = true
                h.accountError = problem(e)
                if(h.grid().isNotEmpty()) h.message = h.accountError
            }
        } finally { if(h.group == group) h.busy = false }
    }
    val data = h.grid()
    val cursor = h.continuations[group]
    val atEnd = h.area in listOf(Area.WALL,Area.GRID) && data.isNotEmpty() && h.index(data) >= data.size - 6
    LaunchedEffect(h,group,cursor,atEnd,h.busy) {
        if(h.busy || !atEnd || cursor == null || h.failure) return@LaunchedEffect
        try {
            val result = loadPage(cursor)
            ensureActive()
            if(h.group == group) display(result,true)
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { h.message = problem(e) }
    }
}
