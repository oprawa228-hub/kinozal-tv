package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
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
}
