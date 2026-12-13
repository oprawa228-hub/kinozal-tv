package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AccountSubscriptionsTest {
    private fun box(name: String, data: Any) = JSONObject().put(name,data)
    private fun list(name: String, vararg items: JSONObject) = box(name,JSONArray(items.toList()))
    private fun browse(id: String) = box("browseEndpoint",box("browseId",id))
    private fun video(film: Film) = box("videoRenderer",box("videoId",film.id).put("title",film.title))
    private fun channel(film: Film) = box("channelRenderer",box("channelId",film.channelId).put("title",film.author))
    private fun grid(vararg cards: JSONObject) = box("contents",box("gridRenderer",list("items",*cards)))
    private fun token(value: String) = box("continuationItemRenderer",
        box("continuationEndpoint",box("continuationCommand",box("token",value))))
    private fun guideEntry(film: Film) = box("guideEntryRenderer",box("formattedTitle",film.author)
        .put("navigationEndpoint",browse(film.channelId)))
    private fun guide() = list("items",
        box("guideSectionRenderer",list("items",guideEntry(lofi))),
        box("guideSubscriptionsSectionRenderer",list("items",guideEntry(nasa),
            box("guideCollapsibleEntryRenderer",list("items",guideEntry(nasa),guideEntry(beast))),
            guideEntry(games.copy(channelId="FEwhat_to_watch")),video(google))))

    private fun load(feed: AccountFeed, page: String? = null,
        send: suspend (String,JSONObject,Boolean) -> JSONObject) =
        runBlocking { subscriptionPage(feed,page,send) }

    @Test fun videosTryWebAfterEmptyOrFailedTvAndKeepWebContinuation() {
        for (error in listOf(false,true)) {
            val calls = mutableListOf<Boolean>()
            val opaque = "t/unchanged+value%3D"
            val first = load(AccountFeed.SUBSCRIPTIONS) { path,body,web ->
                calls.add(web)
                assertEquals("browse",path)
                assertEquals("FEsubscriptions",body.getString("browseId"))
                if (!web && error) throw IOException()
                if (web) grid(video(nasa),token(opaque)) else grid()
            }
            assertEquals(listOf(false,true),calls)
            assertEquals(nasa.id,first.items.single().id)
            assertEquals("w/$opaque",first.next)
            val second = load(AccountFeed.SUBSCRIPTIONS,first.next) { path,body,web ->
                assertTrue(web)
                assertEquals("browse",path)
                assertEquals(1,body.length())
                assertEquals(opaque,body.getString("continuation"))
                grid(video(beast),token(opaque))
            }
            assertEquals(beast.id,second.items.single().id)
            assertNull(second.next)
        }
    }

    @Test fun directoryPrefersWebThenFallsBackToTvAndKeepsTheTvCursor() {
        for (error in listOf(false,true)) {
            val calls = mutableListOf<Boolean>()
            val first = load(AccountFeed.CHANNELS) { path,body,web ->
                calls.add(web)
                assertEquals("browse",path)
                assertEquals("FEchannels",body.getString("browseId"))
                if (web && error) throw IOException()
                if (web) grid() else grid(channel(nasa),token("more"))
            }
            assertEquals(listOf(true,false),calls)
            assertEquals(nasa.channelId,first.items.single().id)
            assertEquals("t/more",first.next)
            val second = load(AccountFeed.CHANNELS,first.next) { _,body,web ->
                assertFalse(web)
                assertEquals("more",body.getString("continuation"))
                grid(channel(beast))
            }
            assertEquals(beast.channelId,second.items.single().id)
            assertNull(second.next)
        }
    }

    @Test fun successfulFirstSourceDoesNotSpendAnExtraRequest() {
        for (feed in listOf(AccountFeed.CHANNELS,AccountFeed.SUBSCRIPTIONS)) {
            var requests = 0
            val result = load(feed) { _,_,web ->
                requests++
                assertEquals(feed == AccountFeed.CHANNELS,web)
                if (web) grid(channel(nasa)) else grid(video(nasa))
            }
            assertEquals(1,requests)
            assertEquals(1,result.items.size)
        }
    }

    @Test fun doNotSendOpaqueCursorToOtherClientAfterFailure() {
        for (prefix in listOf("t/","w/")) {
            var requests = 0
            assertThrows(IOException::class.java) {
                load(AccountFeed.SUBSCRIPTIONS,prefix+"more") { _,body,web ->
                    requests++
                    assertEquals(prefix == "w/",web)
                    assertEquals("more",body.getString("continuation"))
                    throw IOException()
                }
            }
            assertEquals(1,requests)
        }
        for (invalid in listOf("unknown","w/","t/bad value")) {
            assertThrows(IllegalArgumentException::class.java) {
                load(AccountFeed.CHANNELS,invalid) { _,_,_ -> fail(); JSONObject() }
            }
        }
    }

    @Test fun tvMenuFallbackReadsOnlyTheChannelTabs() {
        val calls = mutableListOf<Pair<String,Boolean>>()
        val result = load(AccountFeed.CHANNELS) { path,body,web ->
            assertEquals("browse",path)
            val id = body.getString("browseId")
            calls.add(id to web)
            if (id == "FEchannels") throw IOException()
            val tab = box("tabRenderer",box("title","NASA").put("endpoint",browse(nasa.channelId)))
            val nav = list("tabs",tab,tab).put("content",grid(channel(lofi),video(beast)))
            box("contents",box("tvSecondaryNavRenderer",nav))
        }
        assertEquals(listOf("FEchannels" to true,"FEchannels" to false,"FEsubscriptions" to false),calls)
        assertEquals(nasa.channelId,result.items.single().id)
        assertNull(result.next)
    }

    @Test fun guideFallbackReadsOnlySubscribedEntriesAndIgnoresGuestOrErrorData() {
        val paths = mutableListOf<String>()
        val result = load(AccountFeed.CHANNELS) { path,body,web ->
            paths.add(path)
            if (path == "browse") grid() else {
                assertTrue(web)
                assertEquals(0,body.length())
                guide()
            }
        }
        assertEquals(listOf("browse","browse","browse","guide"),paths)
        assertEquals(listOf(nasa.channelId,beast.channelId),result.items.map { it.id })
        assertTrue(result.items.all { it.kind == Kind.CHANNEL && it.channelId == it.id })
        val guest = guide().put("responseContext",box("mainAppWebResponseContext",box("loggedOut",true)))
        assertTrue(guideSubscriptions(guest).isEmpty())
        assertTrue(guideSubscriptions(guide().put("error",JSONObject())).isEmpty())
    }

    @Test fun failedSourcesDoNotBecomeSuccessfulEmptyFeed() {
        for (feed in listOf(AccountFeed.SUBSCRIPTIONS,AccountFeed.CHANNELS)) {
            var attempts = 0
            assertThrows(IOException::class.java) {
                load(feed) { _,_,_ -> attempts++; throw IOException() }
            }
            assertEquals(if(feed == AccountFeed.CHANNELS) 4 else 2,attempts)
        }
        assertEquals(AccountPage(emptyList()),load(AccountFeed.SUBSCRIPTIONS) { _,_,_ -> grid() })
    }

    @Test fun firstSubscriptionInvitationCoversBothPanesWhenNoDirectoryExists() = runBlocking {
        val tabs = SubscriptionTabs()
        for(kind in listOf("feedNudgeRenderer","genericPromoRenderer")) {
            val invitation = grid(box(kind,box("title",box("simpleText","Подпишитесь на каналы"))))
            for(feed in listOf(AccountFeed.CHANNELS,AccountFeed.SUBSCRIPTIONS)) {
                val page = subscriptionPage(feed,null,tabs) { _,query,web ->
                    if(!web && query.optString("browseId")=="FEsubscriptions") invitation
                    else throw IOException()
                }
                assertEquals(SyncResult.EMPTY,page.syncResult())
            }
        }
        assertEquals("Пока нет подписок",emptyShelfText("subs/all"))
        assertEquals("Пока нет новых видео",emptyShelfText("subs/all",true))
        assertNotEquals("Пока нет подписок",emptyShelfText("subs/channel"))
    }

    @Test fun subscriptionInviteNeverDisplacesRealVideosOrChannels() = runBlocking {
        val tabs = SubscriptionTabs()
        val invitation = grid(box("feedNudgeRenderer",box("title","Подпишитесь на каналы")))
        val channels = subscriptionPage(AccountFeed.CHANNELS,null,tabs) { _,query,_ ->
            if(query.optString("browseId")=="FEsubscriptions") invitation else grid(channel(nasa))
        }
        assertEquals(nasa.channelId,channels.items.single().id)
        val videos = subscriptionPage(AccountFeed.SUBSCRIPTIONS,null,tabs) { _,_,web ->
            if(web) grid(video(nasa)) else invitation
        }
        assertEquals(nasa.id,videos.items.single().id)
    }

    @Test fun blankVideoGridOrUnrelatedPromoDoesNotExcuseDirectoryFailure() {
        val responses = listOf(grid(),grid(box("genericPromoRenderer",box("title","YouTube Premium"))),
            grid(box("feedNudgeRenderer",box("title","Ошибка подключения"))),
            grid(box("feedNudgeRenderer",box("title","Неизвестный ответ"))),JSONObject())
        for(response in responses) assertThrows(IOException::class.java) {
            runBlocking {
                subscriptionPage(AccountFeed.CHANNELS,null,SubscriptionTabs()) { _,query,web ->
                    if(!web && query.optString("browseId")=="FEsubscriptions") response
                    else throw IOException()
                }
            }
        }
        assertNotEquals(emptyShelfText("subs/all"),personalFeedError(IOException()))
    }

    @Test fun expandedGuideUsesReadableTitleAndOnlyTrustedAvatar() {
        fun entry(film: Film, label: JSONObject, image: String) = guideEntry(film).also {
            it.getJSONObject("guideEntryRenderer").put("formattedTitle",label)
                .put("thumbnail",list("thumbnails",box("url",image)))
        }
        val avatar = "https://yt3.ggpht.com/nasa"
        val channels = list("expandableItems",
            entry(nasa,box("simpleText","NASA"),avatar),
            entry(beast,list("runs",box("text","Автор")),"https://ggpht.com.invalid.test/no"))
        val group = box("guideCollapsibleSectionEntryRenderer",channels)
        val root = list("items",box("guideSubscriptionsSectionRenderer",list("items",group)))
        val result = guideSubscriptions(root)
        assertEquals(listOf("NASA","Автор"),result.map { it.title })
        assertEquals(listOf(avatar,""),result.map { it.thumb })
    }

    @Test fun cancellationAndLostCredentialsStopFurtherRequests() {
        for (failure in listOf(CancellationException(),LoginFailure(LoginIssue.REVOKED))) {
            var attempts = 0
            assertThrows(failure.javaClass) {
                load(AccountFeed.CHANNELS) { _,_,_ -> attempts++; throw failure }
            }
            assertEquals(1,attempts)
        }
    }
    @Test fun emptyCursorChainOrSingleRouteRejectionStillTriesAlternate() {
        for(rejected in listOf(false,true)) {
            var count = 0
            val result = load(AccountFeed.SUBSCRIPTIONS) { _,body,web ->
                count++
                when {
                    web -> grid(video(google))
                    rejected -> throw AccountSignInRequired()
                    body.has("continuation") -> grid()
                    else -> grid(token("empty-then-end"))
                }
            }
            assertEquals(if(rejected) 2 else 3,count)
            assertEquals(google.id,result.items.single().id)
        }
    }

    @Test fun emptyDirectoryPagesDoNotPreventRealMenuFromLoading() {
        val channels = load(AccountFeed.CHANNELS) { path,body,_ ->
            when {
                path == "guide" -> guide()
                body.has("continuation") -> grid()
                else -> grid(token("nothing"))
            }
        }
        assertEquals(listOf(nasa.channelId,beast.channelId),channels.items.map { it.id })
    }

    private fun reload(token: String) = box("reloadContinuationData",box("continuation",token))
    private fun tvTab(name: String, key: String, image: Boolean = true): JSONObject {
        val surface = box("tvSurfaceContentRenderer",box("continuation",reload(key)))
        val node = box("title",name).put("content",surface)
        if(image) node.put("thumbnail",list("thumbnails",box("url","https://yt3.ggpht.com/a=s88")))
        return box("expandableTabRenderer",node)
    }

    private fun tvMenu(vararg channels: JSONObject): JSONObject {
        val main = tvTab("Все каналы","all",false)
        main.getJSONObject("expandableTabRenderer").put("endpoint",browse("FEsubscriptions"))
        val rows = box("tvSecondaryNavSectionRenderer",list("tabs",main,*channels))
        val unrelated = box("tvSecondaryNavSectionRenderer",list("tabs",tvTab("Чужая вкладка","unrelated")))
        val nav = box("tvSecondaryNavRenderer",list("sections",rows,unrelated))
        return box("contents",box("tvBrowseRenderer",box("content",nav)))
    }

    private fun continued(vararg cards: JSONObject): JSONObject {
        val grid = box("gridRenderer",list("items",*cards))
        return box("continuationContents",box("tvSurfaceContentContinuation",box("content",grid)))
    }

    private fun directory(tabs: SubscriptionTabs, root: JSONObject): List<Film> = runBlocking {
        subscriptionPage(AccountFeed.CHANNELS,null,tabs) { path,body,web ->
            assertEquals("browse",path)
            assertFalse(web)
            assertEquals("FEsubscriptions",body.getString("browseId"))
            root
        }.items
    }

    @Test fun reloadOnlyTabsAreLocalStableAndNeverLeakCommandsIntoCards() {
        val tabs = SubscriptionTabs()
        val secret = "opaque+reload/unrelated-to-label"
        val entry = tvTab("Архив",secret)
        val root = tvMenu(entry,entry,tvTab("Архив","second",false),tvTab("Архив","third",false),
            tvTab("Сбой","not a token"),box("tabRenderer",box("title","NASA").put("endpoint",browse(nasa.channelId))))
        val list = directory(tabs,root)
        assertEquals(listOf("Архив","Архив","Архив","NASA"),list.map { it.title })
        assertEquals(4,list.distinctBy { it.id }.size)
        assertTrue(list.take(3).all { it.kind == Kind.CHANNEL && it.id.startsWith("tvtab:") && it.channelId.isEmpty() })
        assertEquals(nasa.channelId,list.last().id)
        assertFalse(list.toString().contains(secret))
        assertFalse(tabs.toString().contains(secret))
        val owner = list.first()
        val refreshed = directory(tabs,tvMenu(tvTab("Архив","rotated"))).single()
        assertEquals(owner.id,refreshed.id)
        val first = runBlocking {
            tabs.open(owner,null) { body ->
                assertEquals(1,body.length())
                assertEquals("rotated",body.getString("continuation"))
                continued(video(beast),token("more"))
            }
        }
        assertEquals(beast.id,first.items.single().id)
        val second = runBlocking {
            tabs.open(owner,first.next) { body ->
                assertEquals("more",body.getString("continuation"))
                continued(video(lofi))
            }
        }
        assertEquals(lofi.id,second.items.single().id)
        assertNull(second.next)
    }

    @Test fun allChannelsFollowsReloadAndNestedSurfaceContinuation() {
        val requests = mutableListOf<String>()
        val page = runBlocking {
            subscriptionPage(AccountFeed.SUBSCRIPTIONS,null,SubscriptionTabs()) { _,body,web ->
                assertFalse(web)
                val value = body.optString("browseId").ifEmpty { body.getString("continuation") }
                requests.add(value)
                when(value) {
                    "FEsubscriptions" -> tvMenu(tvTab("Автор","not-the-feed"))
                    "all" -> continued(token("uploads"))
                    else -> continued(video(nasa),token("next"))
                }
            }
        }
        assertEquals(listOf("FEsubscriptions","all","uploads"),requests)
        assertEquals(nasa.id,page.items.single().id)
        assertTrue(page.next?.endsWith("/SUBSCRIPTIONS/t/next") == true)
    }

    @Test fun sharedTvRequestProducesIndependentVideoAndChannelLists() = runBlocking {
        val tabs = SubscriptionTabs()
        val response = CompletableDeferred<JSONObject>()
        var calls = 0
        suspend fun read(feed: AccountFeed) = subscriptionPage(feed,null,tabs) { _,body,web ->
            assertFalse(web)
            if(body.has("continuation")) continued(video(nasa)) else {
                calls++
                response.await()
            }
        }
        val owners = async(start=CoroutineStart.UNDISPATCHED) { read(AccountFeed.CHANNELS) }
        val videos = async(start=CoroutineStart.UNDISPATCHED) { read(AccountFeed.SUBSCRIPTIONS) }
        response.complete(tvMenu(tvTab("Автор","load")))
        assertEquals("Автор",owners.await().items.single().title)
        assertEquals(nasa.id,videos.await().items.single().id)
        assertEquals(1,calls)
    }

    @Test fun changingProfileForgetsCommandsAndCancelsLateDirectory() {
        val tabs = SubscriptionTabs()
        val root = tvMenu(tvTab("Канал","owner"))
        val owner = directory(tabs,root).single()
        val cancelled = runBlocking {
            val response = CompletableDeferred<JSONObject>()
            val late = async(start=CoroutineStart.UNDISPATCHED) {
                subscriptionPage(AccountFeed.CHANNELS,null,tabs) { _,_,_ -> response.await() }
            }
            tabs.clear()
            response.complete(root)
            try { late.await(); false } catch (_: CancellationException) { true }
        }
        assertTrue(cancelled)
        assertThrows(IOException::class.java) {
            runBlocking { tabs.open(owner,null) { fail(); JSONObject() } }
        }
        assertNotEquals(owner.id,directory(tabs,root).single().id)
        assertThrows(IOException::class.java) {
            runBlocking { tabs.open(owner,"more") { fail(); JSONObject() } }
        }
    }

    @Test fun directoryCanFallBackToPagedWebIfNoRealChannelTabs() {
        val tabs = SubscriptionTabs()
        val first = runBlocking {
            subscriptionPage(AccountFeed.CHANNELS,null,tabs) { _,body,web ->
                if(web) {
                    assertEquals("FEchannels",body.getString("browseId"))
                    grid(channel(nasa),token("second"))
                } else tvMenu()
            }
        }
        assertEquals(nasa.channelId,first.items.single().id)
        assertTrue(first.next?.endsWith("/CHANNELS/w/second") == true)
        val last = runBlocking {
            subscriptionPage(AccountFeed.CHANNELS,first.next,tabs) { _,body,web ->
                assertTrue(web)
                assertEquals("second",body.getString("continuation"))
                grid(channel(lofi))
            }
        }
        assertEquals(lofi.channelId,last.items.single().id)
    }

    @Test fun continuationCannotMoveAcrossSessionOrFeed() {
        val tabs = SubscriptionTabs()
        val key = runBlocking {
            subscriptionPage(AccountFeed.SUBSCRIPTIONS,null,tabs) { _,_,_ -> grid(video(nasa),token("more")) }.next
        }
        fun rejected(feed: AccountFeed) {
            assertThrows(IOException::class.java) {
                runBlocking { subscriptionPage(feed,key,tabs) { _,_,_ -> fail(); JSONObject() } }
            }
        }
        rejected(AccountFeed.CHANNELS)
        tabs.clear()
        rejected(AccountFeed.SUBSCRIPTIONS)
    }

    @Test fun commandOnlyTvTabOpensTheOfferedChannelWithoutFollowingAmbiguousTargets() {
        val tabs = SubscriptionTabs()
        fun row(label: String,vararg commands: JSONObject): JSONObject {
            val executor = box("commandExecutorCommand",list("commands",*commands))
            return box("tvTabRenderer",box("title",label).put("onSelectCommand",executor))
        }
        fun opaque(key: String) = box("innertubeCommand",box("continuationCommand",box("token",key)))
        val directory = directory(tabs,tvMenu(row("Первый",opaque("one")),
            row("Неясный",opaque("two"),opaque("three")),row("Канал",box("innertubeCommand",browse(nasa.channelId)))))
        assertEquals(listOf("Первый","Канал"),directory.map { it.title })
        assertEquals(nasa.channelId,directory.last().id)
        val page = runBlocking {
            tabs.open(directory.first(),null) { body ->
                assertEquals("one",body.getString("continuation"))
                continued(video(beast))
            }
        }
        assertEquals(beast.id,page.items.single().id)
    }

    @Test fun channelCursorCannotMoveToAnotherTab() {
        val tabs = SubscriptionTabs()
        val (a,b) = directory(tabs,tvMenu(tvTab("Первый","one"),tvTab("Второй","two")))
        val key = runBlocking { tabs.open(a,null) { continued(video(beast),token("more")) }.next }
        assertThrows(IOException::class.java) {
            runBlocking { tabs.open(b,key) { fail(); JSONObject() } }
        }
    }

    @Test fun guideCombinesVisibleAndCollapsedRowsIgnoringExplicitUnsubscribes() {
        val removed = guideEntry(beast).also { it.getJSONObject("guideEntryRenderer").put("subscribed",false) }
        val body = list("items",guideEntry(nasa),removed)
            .put("expandableItems",JSONArray().put(guideEntry(nasa)).put(guideEntry(lofi)))
        val response = list("items",box("guideSubscriptionsSectionRenderer",body))
        assertEquals(listOf(nasa.channelId,lofi.channelId),guideSubscriptions(response).map { it.id })
    }
}
