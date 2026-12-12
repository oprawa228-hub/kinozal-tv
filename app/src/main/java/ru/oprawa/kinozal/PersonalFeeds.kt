package ru.oprawa.kinozal

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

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
    e is AccountSignInRequired -> "YouTube не открыл этот раздел. Попробуйте ещё раз."
    e is LoginFailure && e.issue == LoginIssue.REVOKED ->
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
            if(!home || !item.short) items.putIfAbsent(item.key,item)
        }
        page = result.next?.takeUnless { it in seen }
        if((items.size >= minimum && (!home || start != null || accountHero(items.values.toList()) != null)) || page == null) return AccountPage(items.values.toList(),page)
    }
    return AccountPage(items.values.toList(),page)
}

// If YouTube supplied recent videos but no directory, keep their real authors reachable.
// Never borrow suggestions from Home, search, watch history or the guest's saved lists.
internal fun recentSubscriptionAuthors(videos: List<Film>): List<Film> = videos.asSequence()
    .filter { it.kind == Kind.VIDEO && it.youtube && it.author.isNotBlank() && Resource(Kind.CHANNEL,it.channelId).valid }
    .mapNotNull { it.channel() }.distinctBy { it.id }.toList()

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
    LaunchedEffect(h,h.page == Page.SUBS,retry) {
        if(h.page != Page.SUBS) return@LaunchedEffect
        h.channelsFailed = false
        h.channelsLoading = true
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
            if(channels.isNotEmpty() && h.channel !in channels) h.channel = ""
            h.fetched["channels"] = channels.values.toList()
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) {
            h.channelsFailed = true
        } finally { h.channelsLoading = false }
    }

    suspend fun loadPage(token: String?): AccountPage = nextAccountPage(token, home = group == "HOME") { next ->
        if(owner != null) {
            // Some TV channel endpoints contain only the featured shelf. Prefer the
            // channel's public upload feed to unrelated shelves in that case.
            if(owner.kind == Kind.CHANNEL && !owner.id.startsWith("tvtab:") && next == null) {
                val rows = try { Catalog.videos(owner) }
                    catch(e: CancellationException) { throw e }
                    catch(_: Exception) { emptyList() }
                if(rows.isNotEmpty()) return@nextAccountPage AccountPage(rows)
            }
            tv.collection(owner,next)
        } else if(section == AccountFeed.SUBSCRIPTIONS && (next == null || next.startsWith("uploads/"))) {
            var error: Exception? = null
            if(next == null) {
                try {
                    val result = tv.fetch(section)
                    if(result.items.isNotEmpty() || result.next != null) return@nextAccountPage result
                } catch(e: CancellationException) { throw e }
                catch(e: LoginFailure) { throw e }
                catch(e: Exception) { error = e }
                if(h.subscriptions.isEmpty() && h.channelsLoading)
                    snapshotFlow { !h.channelsLoading || h.subscriptions.size >= FEED_BATCH }.first { it }
            }
            val channels = h.fetched["channels"].orEmpty()
            if(channels.isEmpty()) {
                if(error != null || h.channelsFailed) throw (error ?: java.io.IOException())
                return@nextAccountPage AccountPage(emptyList())
            }
            val start = next?.substringAfter('/')?.toIntOrNull() ?: 0
            val owners = channels.drop(start).take(FEED_BATCH)
            var posts: List<Film> = emptyList()
            val loaded = collectSubscriptions(owners,ProviderAccess(),{ channel,access ->
                if(channel.id.startsWith("tvtab:")) tv.collection(channel).items else Catalog.videos(channel,access)
            }) { posts = it }
            if(!loaded) throw java.io.IOException()
            val more = start + owners.size
            AccountPage(posts,if(more < channels.size || h.channelsLoading && owners.isNotEmpty()) "uploads/$more" else null)
        } else tv.fetch(checkNotNull(section),next)
    }

    suspend fun display(result: AccountPage, append: Boolean) {
        val existing = if(!append) emptyList() else if(group == "HOME") h.online else h.fetched[group].orEmpty()
        val items = (existing + result.items).distinctBy { it.key }
        if(group == "HOME") {
            h.online = items
            h.rank(resetHero = !append)
            if(h.picks().isEmpty()) {
                if(h.area == Area.WALL) h.area = Area.HERO
                if(h.origin == Area.WALL) h.origin = Area.HERO
            }
        } else {
            h.fetched[group] = if(group.startsWith("subs/")) withContext(Dispatchers.Default) {
                chronologicalSubscriptions(items)
            } else items
            if(group == "subs/all" && !append && h.channel != "" && h.selectedChannel == null) h.channel = ""
        }
        if(result.next == null || (append && items.size == existing.size)) h.continuations.remove(group)
        else h.continuations[group] = result.next
    }

    LaunchedEffect(h,group,retry) {
        if(h.inChannel) return@LaunchedEffect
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
        if(h.inChannel || h.busy || !atEnd || cursor == null || h.failure) return@LaunchedEffect
        try {
            val result = loadPage(cursor)
            ensureActive()
            if(h.group == group) display(result,true)
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { h.message = problem(e) }
    }
}
