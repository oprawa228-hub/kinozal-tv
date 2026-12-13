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

    @Test fun homeKeepsTvShelfNamesWithoutLeakingIntoSiblingsOrSearchResults() {
        fun shelf(heading: String,video: Film) = box("shelfRenderer",
            box("headerRenderer",box("shelfHeaderRenderer",box("title",text(heading))))
                .put("content",grid(tile(video.id,"VIDEO",video.title))))
        val root = tv(grid(shelf("История",nasa),tile(beast.id,"VIDEO",beast.title),
            shelf("Искусственный интеллект",google),shelf("Повтор",nasa)))
        val page = read(AccountFeed.HOME,root)
        assertEquals(listOf(nasa.id,beast.id,google.id),page.items.map { it.id })
        assertEquals(mapOf(nasa.key to "История",google.key to "Искусственный интеллект"),page.homeHeadings)
        assertTrue(read(AccountFeed.LATER,root).homeHeadings.isEmpty())
        assertTrue(parseAccountCollection(root).homeHeadings.isEmpty())
    }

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
        assertEquals(listOf(google.id,beast.id,nasa.id,nasa.channelId),first.items.map { it.id })
        assertTrue(first.items[2].live)
        assertEquals(Kind.CHANNEL,first.items.last().kind)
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

    private fun tab(id: String, title: String, body: JSONObject? = null, active: Boolean = false) =
        box("tabRenderer",box("endpoint",browse(id)).put("title",title).put("selected",active).put("content",body))

    private fun channels(root: JSONObject) = runBlocking { extractSubscriptionChannels(root) }

    @Test fun subscriptionsReadSelectedSurfaceAndMenuSeparately() {
        val video = tile(google.id,"VIDEO","Из подписок")
        val more = box("continuationItemRenderer",box("continuationEndpoint",box("continuationCommand",box("token","more"))))
        val content = box("tvSurfaceContentRenderer",box("content",grid(video,more)))
        val foreign = grid(tile(lofi.id,"VIDEO","Канал"),tile(lofi.channelId,"CHANNEL","Другая рекомендация"))
        val nav = list("tabs",tab("FEsubscriptions","Все",content,true),
            tab(nasa.channelId,"NASA",foreign),tab(beast.channelId,"Канал"),tab(nasa.channelId,"Дубль"),
            tab("FEwhat_to_watch","Главная",foreign),tab("UCinvalid","Сломано"))
        val root = box("contents",box("tvBrowseRenderer",box("content",box("tvSecondaryNavRenderer",nav))))
        val page = read(AccountFeed.SUBSCRIPTIONS,root)
        assertEquals(google.id,page.items.single().id)
        assertEquals("more",page.next)
        assertEquals(listOf(nasa.channelId,beast.channelId),channels(root).map { it.id })
        assertEquals("NASA",channels(root).first().title)
        assertTrue(channels(root).all { it.kind == Kind.CHANNEL && it.channelId == it.id })
    }

    @Test fun menuIgnoresPromosBylinesOtherFeedsAndUnsubscribedChannels() {
        fun item(id: String, name: String, subscribed: Boolean) = box("tvSecondaryNavItemRenderer",
            box("onSelectCommand",browse(id)).put("title",text(name)).put("subscribed",subscribed))
        val section = box("tvSecondaryNavSectionRenderer",list("items",item(nasa.channelId,"NASA",true),
            item(beast.channelId,"Исключить",false),item("FEchannels","Все",true)))
        val promo = box("tvSecondaryNavSectionRenderer",list("items",item(beast.channelId,"Не подписка",true))
            .put("title",text("Рекомендуемые каналы")))
        val entries = box("menuRenderer",list("sections",section,promo))
        val guide = box("tvSecondaryNavRenderer",box("menu",entries).put("content",
            grid(tile(lofi.channelId,"CHANNEL","Вне меню"),tile(lofi.id,"VIDEO","Ролик"))))
        val root = tv(guide)
        assertEquals(nasa.channelId,channels(root).single().id)
        assertEquals(lofi.id,read(AccountFeed.SUBSCRIPTIONS,root).items.single().id)
        assertTrue(channels(tv(grid(tile(lofi.channelId,"CHANNEL","Вне меню")))).isEmpty())
        val other = box("tvSecondaryNavRenderer",list("tabs",tab("FEwhat_to_watch","Главная",
            grid(tile(lofi.id,"VIDEO","Чужая лента")),true)))
        assertThrows(IOException::class.java) { read(AccountFeed.SUBSCRIPTIONS,tv(other)) }
    }

    @Test fun libraryInvitationsAreEmptyShelvesWithIndividualLabels() {
        val sections = mapOf("history" to "История просмотров", "later" to "Смотреть позже",
            "liked" to "Понравившиеся", "playlists" to "Плейлисты")
        for((group,title) in sections) {
            val invitation = tv(box("genericPromoRenderer",box("title",text(title))))
            val page = read(checkNotNull(personalShelf(group)),invitation)
            assertEquals(SyncResult.EMPTY,page.syncResult())
        }
        assertEquals(sections.size,sections.keys.map { emptyShelfText(it) }.distinct().size)
    }

    @Test fun unnamedEmptyPlaylistPromptIsScopedToTheTwoVideoLists() {
        fun prompt(message: String) = tv(box("genericPromoRenderer",box("bodyText",text(message))))
        for(feed in listOf(AccountFeed.LATER, AccountFeed.LIKED)) {
            for(message in listOf("В плейлисте нет видео", "There are no videos in this playlist"))
                assertEquals(SyncResult.EMPTY,read(feed,prompt(message)).syncResult())
            assertThrows(AccountFeedNudge::class.java) {
                read(feed,prompt("Плейлист недоступен. Нет видео"))
            }
        }
        assertThrows(AccountFeedNudge::class.java) {
            read(AccountFeed.SUBSCRIPTIONS,prompt("В плейлисте нет видео"))
        }
    }

    @Test fun signInOrErrorOnAPersonalShelfMustNotBeDisplayedAsEmpty() {
        val action = box("buttonViewModel",box("onTap",box("innertubeCommand",box("signInEndpoint",JSONObject()))))
        val login = box("title",text("Подпишитесь на каналы")).put("buttons",JSONArray().put(action))
        val invite = tv(box("feedNudgeRenderer",box("title",text("Подпишитесь на каналы"))))
        for(feed in listOf(AccountFeed.SUBSCRIPTIONS,AccountFeed.CHANNELS,AccountFeed.HISTORY)) {
            assertThrows(AccountSignInRequired::class.java) { read(feed,tv(box("feedNudgeRenderer",login))) }
            assertThrows(IOException::class.java) { read(feed,invite.put("error",box("code",503))) }
        }
        assertTrue(personalFeedError(AccountSignInRequired()).contains("вход"))
    }

    @Test fun genericTvPromoRequiresLoginAndNeverBecomesSubscriptions() {
        val button = box("buttonRenderer",box("navigationEndpoint",box("signInEndpoint",JSONObject())))
        val root = tv(box("genericPromoRenderer",box("actionButton",button)))
        assertThrows(AccountSignInRequired::class.java) { read(AccountFeed.SUBSCRIPTIONS,root) }
        assertThrows(AccountSignInRequired::class.java) { channels(root) }
        assertThrows(AccountSignInRequired::class.java) {
            channels(tv(grid()).put("responseContext",box("mainAppWebResponseContext",box("loggedOut",true))))
        }
    }

    @Test fun directSurfaceTabsAndNestedRailEntriesUseTypedChannelIds() {
        val main = tab("FEsubscriptions","Все",grid(tile(google.id,"VIDEO","Из ленты")),true)
        val keyed = tab("FEsubscriptions","NASA").also {
            it.getJSONObject("tabRenderer").put("tabIdentifier",nasa.channelId)
        }
        val conflict = tab(beast.channelId,"Другое").also {
            it.getJSONObject("tabRenderer").put("channelId",lofi.channelId)
        }
        val item = box("tvSecondaryNavMenuItemRenderer",box("navigationEndpoint",browse(games.channelId))
            .put("text",text("StopGame")))
        val tabs = list("tabs",main,keyed,conflict).put("menu",list("items",item))
        val root = box("contents",box("tvSurfaceContentRenderer",tabs))
        assertEquals(google.id,read(AccountFeed.SUBSCRIPTIONS,root).items.single().id)
        assertEquals(setOf(games.channelId,nasa.channelId),channels(root).map { it.id }.toSet())
    }

    @Test fun selectedTabCanPointToItsInitialContinuationOnly() {
        val command = box("continuationCommand",box("token","first"))
        val tab = box("tabRenderer",box("selected",true).put("endpoint",command))
        val root = tv(box("tvSecondaryNavRenderer",list("tabs",tab)))
        assertEquals(AccountPage(emptyList(),"first"),read(AccountFeed.SUBSCRIPTIONS,root))
        assertThrows(IOException::class.java) {
            read(AccountFeed.SUBSCRIPTIONS,tv(box("shelfRenderer",box("title","Рекомендуем")
                .put("content",grid(tile(nasa.id,"VIDEO","Другое"))))))
        }
    }

    @Test fun channelCarouselScopeAndOuterContinuationArePreserved() {
        val rowNext = box("continuationItemRenderer",box("continuationEndpoint",
            box("continuationCommand",box("token","only-this-row"))))
        val row = box("horizontalListRenderer",list("items",tile(nasa.id,"VIDEO","Видео"),rowNext))
        val rows = list("contents",row,row)
        assertEquals("only-this-row",read(AccountFeed.SUBSCRIPTIONS,tv(row)).next)
        assertNull(read(AccountFeed.SUBSCRIPTIONS,tv(box("sectionListRenderer",rows))).next)
        rows.put("continuations", JSONArray().put(box("nextContinuationData",box("continuation","outer"))))
        assertEquals("outer",read(AccountFeed.SUBSCRIPTIONS,tv(box("sectionListRenderer",rows))).next)
        assertNull(read(AccountFeed.HOME,tv(row)).next)
    }

    @Test fun mixedHomeRetainsRealRecommendationsInOrderEvenIfNotSubscribed() {
        val id = "PLBCF2DAC6FFB574DE"
        val channel = box("channelRenderer",box("channelId",nasa.channelId).put("title",text("NASA")).put("subscribed",false))
        val playlist = tile(id,"PLAYLIST","Подборка")
        playlist.getJSONObject("tileRenderer").put("onSelectCommand",browse("VL$id"))
        val watch = tile(beast.id,"VIDEO","Первый")
        watch.getJSONObject("tileRenderer").put("channelId",lofi.channelId)
            .put("onSelectCommand",box("watchEndpoint",box("videoId",beast.id).put("playlistId",id)))
        val root = tv(grid(watch,channel,playlist,watch,tile(nasa.id,"VIDEO","Второй"),channel))
        val items = read(AccountFeed.HOME,root).items
        assertEquals(listOf(beast.id,nasa.channelId,id,nasa.id),items.map { it.id })
        assertEquals(listOf(Kind.VIDEO,Kind.CHANNEL,Kind.PLAYLIST,Kind.VIDEO),items.map { it.kind })
        assertEquals(listOf(beast.id,nasa.id),read(AccountFeed.SUBSCRIPTIONS,root).items.map { it.id })
        assertThrows(IOException::class.java) { read(AccountFeed.CHANNELS,root) }
    }

    @Test fun tvBylineIsNotConfusedWithDateViewsOrNonTextBadges() {
        fun line(vararg values: String) = box("lineRenderer",list("items",
            *values.map { box("lineItemRenderer",box("text",text(it))) }.toTypedArray()))
        fun card(id: String, vararg lines: JSONObject) = tile(id,"VIDEO","Заголовок").also {
            it.getJSONObject("tileRenderer").getJSONObject("metadata").getJSONObject("tileMetadataRenderer")
                .put("lines",JSONArray(lines.toList()))
        }
        val root = tv(grid(card(beast.id,line("Автор"),line("","763 тыс. просмотров","•","2 месяца назад")),
            card(nasa.id,line("1.2M views • 5 days ago")),card(lofi.id,line("Вчера"))))
        val items = read(AccountFeed.SUBSCRIPTIONS,root).items
        assertEquals(listOf("Автор","",""),items.map { it.author })
        assertEquals(listOf("2 месяца назад","5 days ago","Вчера"),items.map { it.publishedText })
    }

    @Test fun webAttributionUsesAvatarInsteadOfVideoThumbnail() {
        val avatar = "https://yt3.ggpht.com/avatar"
        val image = list("thumbnails",box("url",avatar).put("width",88),box("url","https://invalid.test/x").put("width",256))
        val link = box("channelThumbnailWithLinkRenderer",box("thumbnail",image).put("navigationEndpoint",browse(nasa.channelId)))
        val video = box("videoRenderer",box("videoId",nasa.id).put("title",text("Космос")).put("ownerText",text("NASA"))
            .put("channelThumbnailSupportedRenderers",link).put("publishedTimeText",text("вчера")))
        val film = read(AccountFeed.HISTORY,web(grid(video))).items.single()
        assertEquals(nasa.channelId,film.channelId)
        assertEquals(avatar,film.authorThumb)
        assertEquals("вчера",film.publishedText)
        assertNotEquals(film.authorThumb,film.thumb)
    }

    @Test fun webLockupCanUseAvatarAndDateWithoutClassicFields() {
        val src = "https://yt3.googleusercontent.com/author"
        val image = box("avatarViewModel",box("image",list("sources",box("url",src))))
        val avatar = box("decoratedAvatarViewModel",box("avatar",image))
        val rows = list("metadataRows",list("metadataParts",box("text",box("content","NASA"))),
            list("metadataParts",box("text",box("content","400 views")),box("text",box("content","4 hours ago"))))
        val metadata = box("title",box("content","Космос")).put("image",avatar)
            .put("metadata",box("contentMetadataViewModel",rows))
        val modern = box("lockupViewModel",box("contentId",nasa.id).put("contentType","LOCKUP_CONTENT_TYPE_VIDEO")
            .put("metadata",box("lockupMetadataViewModel",metadata)))
        val film = read(AccountFeed.HOME,web(grid(modern))).items.single()
        assertEquals("NASA",film.author)
        assertEquals(src,film.authorThumb)
        assertEquals("4 hours ago",film.publishedText)
    }

    @Test fun tvSubscriptionsSkipSeparateHighlightsAndShortsButKeepPartialFinalRow() {
        fun video(id: String) = tile(id,"VIDEO","Заголовок")
        val strip = grid(video(lofi.id),video(games.id),video(google.id),video(beast.id),video(nasa.id))
        val reel = box("shelfRenderer",box("tvhtml5ShelfRendererType","TVHTML5_SHELF_RENDERER_TYPE_SHORTS")
            .put("content",grid(tile(lofi.id,"SHORTS","Не из основной сетки"))))
        val main = box("shelfRenderer",box("content",grid(video(nasa.id),video(beast.id),video(google.id))))
        val last = list("items",tile(games.id,"SHORTS","В общей сетке"))
            .put("continuations",JSONArray().put(box("nextContinuationData",box("continuation","last-page"))))
        val end = box("shelfRenderer",box("content",box("horizontalListRenderer",last)))
        val rows = box("sectionListRenderer",list("contents",strip,reel,main,end))
        val page = read(AccountFeed.SUBSCRIPTIONS,tv(rows))
        assertEquals(listOf(nasa.id,beast.id,google.id,games.id),page.items.map { it.id })
        assertTrue(page.items.last().short)
        assertEquals("last-page",page.next)
        assertEquals(lofi.id,read(AccountFeed.HOME,tv(rows)).items.first().id)
    }

    @Test fun surfaceContinuationUsesTheUploadGridNotRankedShelfCursor() {
        val top = grid(tile(nasa.id,"VIDEO","Выбор")).also {
            it.getJSONObject("gridRenderer").put("showMoreText",text("Самое актуальное"))
                .put("continuations",JSONArray().put(box("nextContinuationData",box("continuation","wrong"))))
        }
        val picks = box("shelfRenderer",box("headerRenderer",box("shelfHeaderRenderer",box("title",text("Most relevant"))))
            .put("content",grid(tile(games.id,"VIDEO","Популярное"))))
        val early = box("shelfRenderer",box("content",box("horizontalListRenderer",list("items",tile(beast.id,"VIDEO","Сегодня")))))
        val last = list("items",tile(google.id,"VIDEO","Вчера"))
            .put("continuations",JSONArray().put(box("nextContinuationData",box("continuation","correct"))))
        val end = box("shelfRenderer",box("content",box("horizontalListRenderer",last)))
        val rows = box("sectionListRenderer",list("contents",top,picks,early,end))
        val body = box("continuationContents",box("tvSurfaceContentContinuation",box("content",rows)))
        val page = read(AccountFeed.SUBSCRIPTIONS,body,"prior")
        assertEquals(listOf(beast.id,google.id),page.items.map { it.id })
        assertEquals("correct",page.next)
    }

    @Test fun reloadButtonIsNotPaginationWhenTvSurfaceAlreadyContainsResults() {
        val data = box("content",grid(tile(nasa.id,"VIDEO","Видео")))
            .put("continuation",box("reloadContinuationData",box("continuation","refresh")))
        val root = box("contents",box("tvSurfaceContentRenderer",data))
        val page = read(AccountFeed.SUBSCRIPTIONS,root)
        assertEquals(nasa.id,page.items.single().id)
        assertNull(page.next)
    }

    @Test fun webSubscriptionContinuationIgnoresHeaderReloadAndUnwrapsCommandList() {
        val header = list("continuationItems",tile(games.id,"VIDEO","Не видео из списка"))
            .put("slot","RELOAD_CONTINUATION_SLOT_HEADER")
        val command = box("commandExecutorCommand",list("commands",box("continuationCommand",box("token","more"))))
        val more = box("continuationItemRenderer",box("continuationEndpoint",command))
        val page = list("onResponseReceivedActions",box("reloadContinuationItemsCommand",header),
            box("appendContinuationItemsAction",list("continuationItems",tile(lofi.id,"VIDEO","Видео"),more)))
        val result = read(AccountFeed.SUBSCRIPTIONS,page)
        assertEquals(lofi.id,result.items.single().id)
        assertEquals("more",result.next)
    }

    @Test fun onlyRowCursorSurvivesATrailingShelfWithNoCursor() {
        val command = box("innertubeCommand",box("continuationCommand",box("token","after")))
        val button = box("button",box("buttonViewModel",box("onTap",command)))
        val more = box("continuationItemRenderer",button)
        fun row(vararg cards: JSONObject) =
            box("shelfRenderer",box("content",box("horizontalListRenderer",list("items",*cards))))
        val rows = box("sectionListRenderer",list("contents",row(tile(nasa.id,"VIDEO","Первое"),more),
            row(tile(lofi.id,"VIDEO","Второе"))))
        val page = read(AccountFeed.SUBSCRIPTIONS,tv(rows))
        assertEquals("after",page.next)
        assertEquals(listOf(nasa.id,lofi.id),page.items.map { it.id })
    }

    @Test fun modernProgressOverlayRestoresPositionOnlyWhileUnfinished() {
        fun video(id: String,percent: Int) = tile(id,"VIDEO","Просмотр").also {
            val progress = box("thumbnailOverlayProgressBarViewModel",box("percentDurationWatched",percent))
            val image = box("thumbnailViewModel",list("overlays",progress))
            it.getJSONObject("tileRenderer").put("lengthSeconds",600).put("contentImage",image)
        }
        val page = read(AccountFeed.HISTORY,tv(grid(video(nasa.id,50),video(beast.id,100))))
        assertEquals(listOf(300_000L,0L),page.items.map { it.remotePosition })
    }

    @Test fun conflictingCardIdsAreRejectedButStaleWatchCommandsCannotReplaceTheCard() {
        val a = tile(nasa.id,"VIDEO","Ложная запись")
        a.getJSONObject("tileRenderer").put("videoId",lofi.id)
        val b = tile(nasa.id,"VIDEO","Устаревшая команда")
        b.getJSONObject("tileRenderer").put("contentId",google.id)
        val page = read(AccountFeed.HISTORY,tv(grid(a,b,tile(beast.id,"VIDEO","Настоящая запись"))))
        assertEquals(listOf(google.id,beast.id),page.items.map { it.id })
    }

    @Test fun shortDateLabelsAreKeptOutOfTheAuthor() {
        fun item(film: Film, date: String) = tile(film.id,"VIDEO","Запись").also {
            val line = list("items",box("lineItemRenderer",box("text",text(date))))
            it.getJSONObject("tileRenderer").getJSONObject("metadata").getJSONObject("tileMetadataRenderer")
                .put("lines",JSONArray().put(box("lineRenderer",line)))
        }
        val videos = read(AccountFeed.SUBSCRIPTIONS,tv(grid(item(nasa,"2 ч. назад"),item(games,"5 мин. назад")))).items
        assertEquals(listOf("2 ч. назад","5 мин. назад"),videos.map { it.publishedText })
        assertTrue(videos.all { it.author.isEmpty() })
    }
}
