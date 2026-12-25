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

internal fun emptyShelfText(group: String, hasSubscriptions: Boolean = false): String = when(group) {
    "HOME" -> "Пока нет рекомендаций"
    "subs/all" -> if(hasSubscriptions) "Пока нет новых видео" else "Пока нет подписок"
    "history" -> "История просмотров пока пуста"
    "later" -> "В списке «Смотреть позже» пока нет видео"
    "liked" -> "Здесь появятся видео, которые вам понравились"
    "playlists" -> "Пока нет плейлистов"
    "saved" -> "Пока нет сохранённых видео"
    else -> "Здесь пока нет видео"
}

internal fun personalFeedError(e: Exception): String = when {
    e is AccountSignInRequired -> "YouTube запросил вход. Проверьте аккаунт в настройках."
    e is LoginFailure && e.issue == LoginIssue.REVOKED ->
        "YouTube требует повторного входа. Отключите аккаунт и войдите снова."
    e is LoginFailure && e.issue == LoginIssue.STORAGE ->
        "Не удалось открыть ключ входа. Отключите аккаунт и войдите снова."
    e is AccountFeedNudge -> "YouTube не вернул список. Попробуйте ещё раз."
    else -> "Не удалось загрузить раздел YouTube"
}

internal fun accountHero(items: List<Film>) = items.firstOrNull { it.kind == Kind.VIDEO && !it.short }

internal fun retainSelection(focused: String?, previous: List<Film>, result: AccountPage): Boolean =
    result.next != null && previous.size > result.items.size && focused != null &&
        previous.any { it.key == focused } && result.items.none { it.key == focused }

internal suspend fun nextAccountPage(
    start: String?, home: Boolean = false, existing: Set<String> = emptySet(),
    load: suspend (String?) -> AccountPage
): AccountPage {
    var page = start
    val seen = hashSetOf<String?>()
    val items = linkedMapOf<String,Film>()
    val headings = mutableMapOf<String,String>()
    val minimum = if(home && start == null) 2 else 1
    repeat(4) {
        currentCoroutineContext().ensureActive()
        seen.add(page)
        val result = load(page)
        currentCoroutineContext().ensureActive()
        for(item in result.items) {
            if(home && item.short || item.key in existing || items.putIfAbsent(item.key,item) != null) continue
            if(home) result.homeHeadings[item.key]?.let { headings[item.key] = it }
        }
        page = result.next?.takeUnless { it in seen }
        if((items.size >= minimum && (!home || start != null || accountHero(items.values.toList()) != null)) || page == null)
            return AccountPage(items.values.toList(),page,homeHeadings=headings)
    }
    return AccountPage(items.values.toList(),page,homeHeadings=headings)
}

internal fun needNextPage(area: Area, home: Boolean, size: Int, index: Int): Boolean {
    if(size < 1) return false
    return when {
        home && (area == Area.HERO || area == Area.MORE) -> size <= 9
        home && area == Area.WALL -> firstGridItem(index,3) + 12 >= size
        else -> area == Area.GRID && index >= size - 6
    }
}

internal fun keepAccountPage(section: AccountFeed?, focused: String?, previous: List<Film>,
                             result: AccountPage): Boolean =
    section != AccountFeed.HISTORY && retainSelection(focused,previous,result)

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
    val move = h.shelfMove
    fun stillSelected() = h.group == group && h.retry == retry && h.shelfMove == move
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
                val result = withTimeoutOrNull(25_000L) { tv.fetch(AccountFeed.CHANNELS,token) }
                    ?: throw java.io.IOException()
                ensureActive()
                result.items.filter { it.kind == Kind.CHANNEL }.forEach { channels[it.id] = it }
                // During refresh, keep the selected channel reachable until its own page arrives.
                if(h.selectedChannel == null || h.channel in channels) h.fetched["channels"] = channels.values.toList()
                token = result.next
                if(token != null) delay(150)
            } while(token != null && seen.add(token) && seen.size < 150)
            h.fetched["channels"] = channels.values.toList()
            if(h.selectedChannel == null) h.channel = ""
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) {
            h.channelsFailed = true
        } finally { h.channelsLoading = false }
    }

    suspend fun loadPage(token: String?, existing: Set<String> = emptySet()): AccountPage =
        nextAccountPage(token, home = group == "HOME",existing = existing) { next ->
        if(owner != null) {
            // Some TV channel endpoints contain only the featured shelf. Prefer the
            // channel's public upload feed to unrelated shelves in that case.
            if(owner.kind == Kind.CHANNEL && !owner.id.startsWith("tvtab:") && next == null) {
                val rows = try { Catalog.videos(owner) }
                    catch(e: CancellationException) { throw e }
                    catch(_: Exception) { emptyList() }
                if(rows.isNotEmpty()) return@nextAccountPage AccountPage(subscriptionUploads(owner,rows))
            }
            val page = tv.collection(owner,next)
            if(owner.kind == Kind.CHANNEL && !owner.id.startsWith("tvtab:"))
                page.copy(items=subscriptionUploads(owner,page.items,requireIdentity=true))
            else page
        } else if(section == AccountFeed.SUBSCRIPTIONS && (next == null || next.startsWith("uploads/"))) {
            var error: Exception? = null
            if(next == null) {
                try {
                    val result = tv.fetch(section)
                    if(result.items.isNotEmpty() || result.next != null) return@nextAccountPage result
                } catch(e: CancellationException) { throw e }
                catch(e: LoginFailure) { throw e }
                catch(e: Exception) { error = e }
            }
            val start = next?.substringAfter('/')?.toIntOrNull() ?: 0
            if(h.channelsLoading && h.fetched["channels"].orEmpty().size < start + FEED_BATCH)
                snapshotFlow { !h.channelsLoading || h.fetched["channels"].orEmpty().size >= start + FEED_BATCH }.first { it }
            val channels = h.fetched["channels"].orEmpty()
            if(channels.isEmpty()) {
                if(error != null || h.channelsFailed) throw (error ?: java.io.IOException())
                return@nextAccountPage AccountPage(emptyList())
            }
            if(start >= channels.size) return@nextAccountPage AccountPage(emptyList())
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

    suspend fun display(result: AccountPage, append: Boolean, token: String? = null) {
        val existing = if(!append) emptyList() else if(group == "HOME") h.online else h.fetched[group].orEmpty()
        val prior = if(append && group == "HOME") h.homeFeed else null
        val (items,layout) = withContext(Dispatchers.Default) {
            val merged = (existing + result.items).distinctBy { it.key }
            val ordered = if(group.startsWith("subs/")) chronologicalSubscriptions(merged) else merged
            val rows = if(group == "HOME") accountHomeShelves(prior,merged.drop(existing.size),
                result.homeHeadings,accountHero(merged)?.key) else null
            ordered to rows
        }
        currentCoroutineContext().ensureActive()
        if(!stillSelected() || append && (h.busy || h.continuations[group] != token)) return
        if(!append && section == AccountFeed.HISTORY) {
            val saved = h.selections[group]?.id
            // A fresh history head must be visible even when the previous cursor was
            // on a later page. Don't reinsert entries from the old account snapshot.
            if(h.area == Area.LIST || items.none { it.key == saved }) h.selections.remove(group)
        }
        if(append && h.area in listOf(Area.WALL,Area.GRID)) {
            val visible = h.grid()
            h.select(visible,h.index(visible))
        }
        if(group == "HOME") {
            h.accountHome = layout
            h.online = items
            h.rank(resetHero = !append)
            val advance = h.requestedHomePage
            h.requestedHomePage = null
            if (h.popup == null) advance?.resolve(token,h.area,h.selections[group]?.id,h.homeFeed,h.shelfPositions)?.let(h::pickHome)
            if(h.picks().isEmpty()) {
                if(h.area == Area.WALL) h.area = Area.HERO
                if(h.origin == Area.WALL) h.origin = Area.HERO
            }
        } else {
            h.fetched[group] = items
            if(group == "subs/all" && !append && h.channel != "" && h.selectedChannel == null) h.channel = ""
        }
        if(result.next == null || (append && items.size == existing.size)) h.continuations.remove(group)
        else h.continuations[group] = result.next
    }

    LaunchedEffect(h,group,retry,move) {
        if(h.inChannel) return@LaunchedEffect
        h.failure = false
        h.accountError = ""
        h.busy = false
        h.pagingFailure = null
        // The short queue stays mounted while playback replaces the catalogue.
        // A second first-page request here would overwrite its position on Back.
        if(section == AccountFeed.SHORTS || section == null && owner == null) return@LaunchedEffect
        if(section == AccountFeed.HOME && h.hasHero &&
            (h.area == Area.WALL || h.area == Area.MENU && h.origin == Area.WALL)) return@LaunchedEffect
        if(h.page == Page.SUBS && owner != null && Resource(Kind.CHANNEL,owner.id).valid) {
            if(h.area == Area.GRID && !h.fetched[group].isNullOrEmpty()) return@LaunchedEffect
            h.uploadArchive = null
        }
        h.busy = true
        try {
            if(owner != null) delay(160)
            val result = if(section == AccountFeed.HISTORY) tv.historyPage() else loadPage(null)
            ensureActive()
            if(!stillSelected()) return@LaunchedEffect
            val maintain = if(group == "HOME") h.online else h.fetched[group].orEmpty()
            val focused = h.selections[group]?.id
            // Returning from playback shouldn't lose a card on a later page.
            if(!keepAccountPage(section,focused,maintain,result))
                display(result,false)
            if(!stillSelected()) return@LaunchedEffect
            if(section == AccountFeed.HISTORY) {
                if(!h.lib.flag("youtubeHistory",false)) {
                    h.message = "Отправка просмотров выключена в настройках аккаунта"
                } else when(tv.historyStatus.value) {
                    HistoryState.DENIED, HistoryState.ACCOUNT, HistoryState.MISMATCH,
                    HistoryState.UNAVAILABLE, HistoryState.FAILED, HistoryState.PLAYER ->
                        h.message = "Не удалось записать просмотр. Подробности в настройках аккаунта"
                    else -> Unit
                }
            }
            if(group == "HOME" && !h.hasHero) h.failure = true
            if(h.area == Area.GRID && h.page in listOf(Page.SUBS,Page.LIBRARY,Page.COLLECTION) && h.grid().isEmpty()) h.area = Area.LIST
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) {
            ensureActive()
            if(stillSelected()) {
                h.failure = true
                h.accountError = if(section == AccountFeed.HOME && e is AccountFeedNudge)
                    emptyShelfText(group) else personalFeedError(e)
                if(h.grid().isNotEmpty()) h.message = h.accountError
            }
        } finally { if(isActive && stillSelected()) h.busy = false }
    }
    val data = h.grid()
    val cursor = h.continuations[group]
    val atEnd = if(group == "HOME" && h.area == Area.WALL)
        h.homeFeed.nearEnd(h.index(data)) || (cursor != null && cursor == h.requestedHomePage?.token)
        else needNextPage(h.area,group == "HOME",data.size,h.index(data))
    LaunchedEffect(h,group,cursor,atEnd,h.busy,h.pagingFailure,retry,move) {
        if(section == AccountFeed.SHORTS || h.inChannel || h.busy || !atEnd || cursor == null || h.failure || h.pagingFailure == group) return@LaunchedEffect
        try {
            val existing = if(group == "HOME") h.online else h.fetched[group].orEmpty()
            val result = loadPage(cursor,existing.mapTo(hashSetOf()) { it.key })
            ensureActive()
            if(stillSelected() && h.continuations[group] == cursor) display(result,true,cursor)
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) {
            ensureActive()
            if(stillSelected()) {
                h.pagingFailure = group
                if (group == "HOME") h.requestedHomePage = null
                h.message = "Не удалось загрузить ещё. Нажмите ↓ у края списка."
            }
        }
    }
}
