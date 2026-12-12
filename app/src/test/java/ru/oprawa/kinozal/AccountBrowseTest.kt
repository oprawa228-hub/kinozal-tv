package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AccountBrowseTest {
    private fun box(name: String, value: Any) = JSONObject().put(name,value)
    private fun list(name: String, vararg values: JSONObject) = box(name, JSONArray(values.toList()))
    private fun text(value: String) = box("simpleText",value)
    private fun browse(id: String) = box("browseEndpoint", box("browseId",id))
    private fun tv(body: JSONObject) = box("contents",box("tvBrowseRenderer",
        box("content",box("tvSurfaceContentRenderer",box("content",body)))))
    private fun web(body: JSONObject, selected: Boolean = true) = box("contents",box("twoColumnBrowseResultsRenderer",
        list("tabs",box("tabRenderer",box("selected",selected).put("content",body)))))
    private fun grid(vararg cards: JSONObject) = box("gridRenderer",list("items", *cards))
    private fun tile(id: String, type: String, title: String): JSONObject {
        val link = when (type) {
            "VIDEO" -> box("watchEndpoint",box("videoId",id))
            "SHORTS" -> box("reelWatchEndpoint",box("videoId",id))
            else -> browse(id)
        }
        return box("tileRenderer",box("contentId",id).put("contentType","TILE_CONTENT_TYPE_$type")
            .put("onSelectCommand",link).put("metadata",box("tileMetadataRenderer",box("title",text(title)))))
    }

    private fun read(feed: AccountFeed, root: JSONObject, continuation: String? = null) =
        runBlocking { accountBrowse(feed, continuation) { root } }

    @Test fun destinationsAreReadOnlyAndNeverSupplyContextOrCredentials() {
        val feeds = mapOf(AccountFeed.HOME to "FEwhat_to_watch", AccountFeed.SUBSCRIPTIONS to "FEsubscriptions",
            AccountFeed.CHANNELS to "FEchannels", AccountFeed.HISTORY to "FEhistory", AccountFeed.LATER to "VLWL",
            AccountFeed.LIKED to "VLLL", AccountFeed.PLAYLISTS to "FEplaylist_aggregation", AccountFeed.SHORTS to "FEshorts")
        for ((feed, id) in feeds) {
            var calls = 0
            val result = runBlocking {
                accountBrowse(feed) { request ->
                    calls++
                    assertEquals(1,request.length())
                    assertEquals(id,request.getString("browseId"))
                    tv(grid())
                }
            }
            assertEquals(1,calls)
            assertTrue(result.items.isEmpty())
            assertNull(result.next)
        }
    }

    @Test fun tvPlaylistUsesRightColumnOnlyAndReadsHeaderTimeAndByline() {
        val entry = tile(beast.id,"VIDEO","Заголовок")
        val item = entry.getJSONObject("tileRenderer")
        item.put("style","TILE_STYLE_YTLR_VERTICAL_LIST")
        item.put("header",box("tileHeaderRenderer",list("thumbnailOverlays",
            box("thumbnailOverlayTimeStatusRenderer",box("text",text("25:41"))))))
        item.getJSONObject("metadata").getJSONObject("tileMetadataRenderer").put("lines",
            JSONArray().put(box("lineRenderer",list("items",box("lineItemRenderer",box("text",text("Автор")))))))
        val body = box("twoColumnRenderer",box("leftColumn",grid(tile(lofi.id,"VIDEO","Исключить")))
            .put("rightColumn",box("playlistVideoListRenderer",list("contents",entry,entry))))
        val film = read(AccountFeed.LATER,tv(body)).items.single()
        assertEquals(beast.id,film.id)
        assertEquals("Автор",film.author)
        assertEquals(1541000L,film.length)
        assertFalse(film.live)
    }

    @Test fun tvShelvesKeepServerOrderWithoutAdOrCarouselPagination() {
        val video = tile(beast.id,"VIDEO","Первый")
        val short = tile(google.id,"SHORTS","Короткий")
        val live = tile(nasa.id,"VIDEO","Эфир")
        live.getJSONObject("tileRenderer").put("header",box("tileHeaderRenderer",
            list("thumbnailOverlays",box("thumbnailOverlayTimeStatusRenderer",box("style","LIVE")))))
        val ad = box("adSlotRenderer",grid(tile(games.id,"VIDEO","Реклама")))
        val horizontal = list("items",short,video,live,ad,video,tile(nasa.channelId,"CHANNEL","Канал"))
            .put("continuations", JSONArray().put(box("nextContinuationData",box("continuation","carousel"))))
        val section = list("contents",box("shelfRenderer",box("content",box("horizontalListRenderer",horizontal))))
        val root = tv(box("sectionListRenderer",section))
        val first = read(AccountFeed.HOME, root)
        assertNull(first.next)
        assertEquals(listOf(google.id,beast.id,nasa.id),first.items.map { it.id })
        assertTrue(first.items.last().live)
        assertTrue(first.items.first().short)
        assertEquals(google.id,read(AccountFeed.SHORTS,root).items.single().id)
        section.put("continuations",JSONArray().put(box("nextContinuationData",box("continuation","next-page"))))
        assertEquals("next-page",read(AccountFeed.HOME,root).next)
    }

    @Test fun channelsUseOnlySubscribedListNotNearbyBylinesPromosOrFalseSubscriptions() {
        fun channel(id: String, state: Boolean) = box("channelRenderer",box("channelId",id).put("title",text("Канал"))
            .put("subscribeButton",box("subscribeButtonRenderer",box("subscribed",state))))
        val entries = box("expandedShelfContentsRenderer",list("items",channel(nasa.channelId,true),
            channel(lofi.channelId,false),channel("invalid",true),tile(beast.channelId,"CHANNEL","Другой канал")))
        val subscribed = box("shelfRenderer",box("content",entries).put("title",text("Все подписки")))
        val unrelated = box("shelfRenderer",box("content",grid(channel(games.channelId,true))).put("title",text("Похожие каналы")))
        val promo = box("richSectionRenderer",box("content",grid(channel(lofi.channelId,true))))
        val video = box("videoRenderer",box("videoId",google.id).put("channelId",google.channelId).put("title",text("Ролик")))
        val root = web(box("sectionListRenderer",list("contents",subscribed,unrelated,promo,video)))
        val channels = read(AccountFeed.CHANNELS,root).items
        assertEquals(listOf(nasa.channelId,beast.channelId),channels.map { it.id })
        assertTrue(channels.all { it.kind == Kind.CHANNEL && it.channelId == it.id })
    }

    @Test fun webHistoryReadsClassicAndModernCardsAndRejectsBrokenRows() {
        val byline = list("runs",box("text","NASA").put("navigationEndpoint",browse(nasa.channelId)))
        val classic = box("videoRenderer",box("videoId",nasa.id).put("title",text("Земля"))
            .put("lengthText",text("1:32")).put("shortBylineText",byline))
        val label = box("content","Канал").put("commandRuns",JSONArray().put(
            box("onTap",box("innertubeCommand",browse(beast.channelId)))))
        val rows = list("metadataRows",list("metadataParts",box("text",label)))
        val metadata = box("lockupMetadataViewModel",box("title",box("content","Запись"))
            .put("metadata",box("contentMetadataViewModel",rows)))
        val modern = box("lockupViewModel",box("contentId",beast.id).put("contentType","LOCKUP_CONTENT_TYPE_VIDEO")
            .put("metadata",metadata))
        val body = box("richGridRenderer",list("contents",box("richItemRenderer",box("content",modern)),
            box("videoRenderer",box("videoId","broken")),classic,modern,box("adSlotRenderer",modern)))
        val history = read(AccountFeed.HISTORY,web(body)).items
        assertEquals(listOf(beast.channelId,nasa.channelId),history.map { it.channelId })
        assertEquals("Канал",history.first().author)
        assertEquals(92000L,history.last().length)
    }

    @Test fun playlistsAndShortsUseTypedIdsNotWatchLinksToOtherContent() {
        val playlist = "PLBCF2DAC6FFB574DE"
        val collection = tile("VL$playlist","PLAYLIST","Список")
        val short = box("shortsLockupViewModel",box("onTap",box("innertubeCommand",box("reelWatchEndpoint",
            box("videoId",games.id)))).put("overlayMetadata",box("primaryText",box("content","Игра"))))
        val page = tv(grid(short,collection,tile(beast.id,"VIDEO","Видео"),tile("VLWL","PLAYLIST","Отложенные")))
        assertEquals(playlist,read(AccountFeed.PLAYLISTS,page).items.single().id)
        assertEquals(games.id,read(AccountFeed.SHORTS,page).items.single().id)
    }

    @Test fun nextIsOpaqueAndIsNotReusedOrExposedInDiagnostics() {
        val key = "test+sentence/next%3D"
        val token = box("continuationItemRenderer",box("continuationEndpoint",box("continuationCommand",box("token",key))))
        val body = list("onResponseReceivedActions",box("appendContinuationItemsAction",
            list("continuationItems",tile(nasa.id,"VIDEO","Космос"),token)))
        val first = read(AccountFeed.SUBSCRIPTIONS,body)
        assertEquals(key,first.next)
        assertFalse(first.toString().contains(key))
        val page = runBlocking {
            accountBrowse(AccountFeed.SUBSCRIPTIONS,first.next) { request ->
                assertEquals(1,request.length())
                assertEquals(key,request.getString("continuation"))
                body
            }
        }
        assertNull(page.next)
        assertEquals(nasa.id,page.items.single().id)
        val gridContinuation = box("continuationContents",box("gridContinuation",
            list("items",tile(nasa.channelId,"CHANNEL","NASA"))))
        assertEquals(nasa.channelId,read(AccountFeed.CHANNELS,gridContinuation,key).items.single().id)
    }

    @Test fun permissionFailureOrGuestResponseNeverBecomesSuccessfulAccountData() {
        val guest = tv(grid(tile(nasa.id,"VIDEO","Публичный ролик")))
        guest.put("responseContext",box("mainAppWebResponseContext",box("loggedOut",true)))
        for (root in listOf(guest,box("error",box("message","private response")),JSONObject())) {
            val error = assertThrows(IOException::class.java) { read(AccountFeed.HOME,root) }
            assertFalse(error.message.orEmpty().contains("private"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { accountBrowse(AccountFeed.LIKED," ") { fail(); JSONObject() } }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { accountBrowse(AccountFeed.HOME) { throw CancellationException() } }
        }
    }

    @Test fun collectionKeepsOnlyActualPlaylistEntriesAndItsOwnContinuation() {
        val token = box("continuationItemRenderer",box("continuationEndpoint",
            box("continuationCommand",box("token","more-entries"))))
        val row = box("playlistVideoRenderer",box("videoId",google.id).put("title",text("В списке"))
            .put("lengthSeconds","83"))
        val unavailable = box("playlistVideoRenderer",box("videoId",nasa.id).put("title",text("Скрыто"))
            .put("isPlayable",false))
        val extra = grid(tile(lofi.id,"VIDEO","Предложение"))
        val queue = box("playlistVideoListRenderer",list("contents",row,unavailable,token))
        val page = parseAccountCollection(web(box("sectionListRenderer",list("contents",extra,queue,extra))))
        assertEquals(google.id,page.items.single().id)
        assertEquals(83000L,page.items.single().length)
        assertEquals("more-entries",page.next)
        val next = box("continuationContents",box("playlistVideoListContinuation",
            list("contents",tile(beast.id,"VIDEO","Следующая запись"))))
        assertEquals(beast.id,parseAccountCollection(next).items.single().id)
    }

    @Test fun standaloneTvChannelAndWebContinuationReturnVideosInOrder() {
        val clips = list("items",tile(beast.id,"VIDEO","Ролик"),tile(google.id,"SHORTS","Shorts"),
            tile(nasa.channelId,"CHANNEL","Другое"),tile(beast.id,"VIDEO","Повтор"))
        clips.put("continuations", JSONArray().put(box("nextContinuationData",box("continuation","more-posts"))))
        val tvPage = parseAccountCollection(tv(box("horizontalListRenderer",clips)))
        assertEquals(listOf(beast.id,google.id),tvPage.items.map { it.id })
        assertEquals("more-posts",tvPage.next)
        val webPage = list("onResponseReceivedEndpoints",box("appendContinuationItemsAction",
            list("continuationItems",tile(nasa.id,"VIDEO","Запись"))))
        assertEquals(nasa.id,parseAccountCollection(webPage).items.single().id)
    }

    @Test fun confirmedEmptyPageIsDifferentFromInterstitialOrUnknownFormat() {
        val empty = AccountPage(emptyList())
        assertEquals(empty,parseAccountCollection(tv(grid())))
        assertEquals(empty,parseAccountCollection(web(box("playlistVideoListRenderer",list("contents")))))
        assertEquals(empty,parseAccountCollection(box("continuationContents",box("gridContinuation",list("items")))))
        val nudge = tv(box("sectionListRenderer",list("contents",box("searchBarRenderer",JSONObject()),
            box("feedNudgeRenderer",box("title",text("Приглашение"))))))
        assertThrows(AccountFeedNudge::class.java) { parseAccountCollection(nudge) }
        assertThrows(AccountFeedNudge::class.java) { read(AccountFeed.HOME,nudge) }
        assertThrows(IOException::class.java) { parseAccountCollection(JSONObject()) }
    }

    @Test fun explicitAuthenticationGatesCannotBeMistakenForEmptyOrPublicResults() {
        val guest = tv(grid(tile(nasa.id,"VIDEO","Гостевое видео")))
            .put("responseContext",box("mainAppWebResponseContext",box("loggedOut",true)))
        val login = box("button",box("buttonRenderer",box("navigationEndpoint",box("signInEndpoint",JSONObject()))))
        for (page in listOf(guest, tv(box("feedNudgeRenderer",login)), web(box("backgroundPromoRenderer",login)),
            box("error",box("code",401)), box("error",box("status","UNAUTHENTICATED")))) {
            assertThrows(AccountSignInRequired::class.java) { parseAccountCollection(page) }
            assertThrows(AccountSignInRequired::class.java) { read(AccountFeed.CHANNELS,page) }
        }
        val privateError = box("error",box("code",403))
        val failure = assertThrows(IOException::class.java) { parseAccountCollection(privateError) }
        assertFalse(failure is AccountSignInRequired)
    }
    @Test fun singleHistoryAndSubscriptionsRowsHaveTheirOwnNextPage() {
        val entries = list("items",tile(google.id,"VIDEO","Просмотрено"))
            .put("continuations", JSONArray().put(box("nextContinuationData",box("continuation","next-items"))))
        val row = box("shelfRenderer",box("content",box("horizontalListRenderer",entries)))
        val body = tv(box("tvSecondaryNavRenderer",box("content",box("sectionListRenderer",list("contents",row)))))
        for (feed in listOf(AccountFeed.HISTORY,AccountFeed.SUBSCRIPTIONS)) {
            assertEquals("next-items",read(feed,body).next)
            assertNull(read(feed,tv(box("sectionListRenderer",list("contents",row,row)))).next)
        }
    }

    @Test fun unknownListIsNotAConfirmedEmptyAccountAndContinuationsKeepChannels() {
        val cards = list("items",tile(nasa.channelId,"CHANNEL","Канал"))
        val row = box("shelfRenderer",box("content",box("horizontalListRenderer",cards)).put("title",text("Другое")))
        assertThrows(IOException::class.java) { read(AccountFeed.CHANNELS,tv(row)) }
        val more = box("continuationContents",box("horizontalListContinuation",cards))
        assertEquals(nasa.channelId,read(AccountFeed.CHANNELS,more,"next-items").items.single().id)
    }
}
