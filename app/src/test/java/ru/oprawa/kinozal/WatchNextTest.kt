package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WatchNextTest {
    private fun obj(name: String, value: Any) = JSONObject().put(name, value)
    private fun list(name: String, vararg items: JSONObject) = obj(name, JSONArray(items.toList()))
    private fun video(film: Film) = obj("videoRenderer", obj("videoId", film.id)
        .put("title", obj("simpleText", film.title)))
    private fun more(key: String) = JSONArray().put(obj("nextContinuationData", obj("continuation", key)))
    private fun row(vararg films: Film, title: String = " ", token: String? = null): JSONObject {
        val content = list("items", *films.map(::video).toTypedArray())
        if (token != null) content.put("continuations", more(token))
        return obj("shelfRenderer", obj("content", obj("horizontalListRenderer", content))
            .put("headerRenderer",obj("shelfHeaderRenderer", obj("title", obj("simpleText",title)))))
    }
    private fun tv(section: JSONObject) = obj("contents", obj("singleColumnWatchNextResults",
        obj("pivot", obj("sectionListRenderer", section))))
    private suspend fun noGuest(query: JSONObject): JSONObject = error("Unexpected public request with ${query.length()} fields")

    @Test fun signedInViewerUsesAuthenticatedNextAndItsSectionContinuation() = runBlocking {
        var calls = 0
        val top = tv(list("contents", row(beast,nasa), row(google,google), row(lofi,title="В тренде"))
            .put("continuations",more("page+A%3D")))
        val first = watchSuggestions(beast,null,::noGuest) { body, web ->
            assertFalse(web)
            assertEquals(1,body.length())
            assertEquals(beast.id,body.getString("videoId"))
            calls++
            top
        }
        assertEquals(listOf(nasa.id,google.id),first.items.map { it.id })
        val next = watchSuggestions(beast,first.next,::noGuest) { body, web ->
            assertFalse(web)
            assertEquals(1,body.length())
            assertEquals("page+A%3D",body.getString("continuation"))
            calls++
            obj("continuationContents",obj("sectionListContinuation",
                list("contents",row(google,games),row(beast)).put("continuations",more("page+A%3D"))))
        }
        val shelf = RelatedShelf().append(first) { false }.append(next) { false }
        assertEquals(2,calls)
        assertEquals(listOf(nasa.id,google.id,games.id),shelf.items.map { it.id })
        assertSame(first.items[1],shelf.items[1])
        assertFalse(shelf.hasMore)
    }

    @Test fun guestReadsOnlyPivotAndContinuesNamedShelfOnItsOwnCursor() = runBlocking {
        val section = list("contents", row(lofi,title="Музыка",token="music"),
            row(nasa,title="Следующее",token="related"), row(games,title="Популярное"))
            .put("continuations",more("other-shelves"))
        val first = watchSuggestions(beast,null,{
            obj("contents", obj("singleColumnWatchNextResults",obj("pivot",obj("pivot",section))
                .put("playlist",list("contents",video(games))))).put("engagementPanels",list("contents",video(google)))
        },null)
        assertEquals(listOf(nasa.id),first.items.map { it.id })
        assertEquals("related",first.next?.token)
        val next = watchSuggestions(beast,first.next,{ query ->
            assertEquals("related",query.getString("continuation"))
            obj("continuationContents",obj("horizontalListContinuation",
                list("items",video(google)).put("continuations",more("next-row"))))
        },null)
        assertEquals(listOf(google.id),next.items.map { it.id })
        assertEquals("next-row",next.next?.token)
    }

    @Test fun signedInWebFallbackStaysSignedInAndDoesNotTakeCommentsOrAutoplay() = runBlocking {
        val attempts = mutableListOf<Boolean>()
        val first = watchSuggestions(beast,null,::noGuest) { body,web ->
            attempts.add(web)
            assertEquals(beast.id,body.getString("videoId"))
            if (!web) JSONObject() else {
                val marker = obj("continuationItemRenderer", obj("continuationEndpoint",
                    obj("continuationCommand",obj("token","web-page"))))
                val feed = obj("secondaryResults",list("results", video(google), marker))
                obj("contents",obj("twoColumnWatchNextResults",obj("secondaryResults",feed)
                    .put("autoplay",video(lofi)).put("results",list("contents",video(nasa)))))
            }
        }
        assertEquals(listOf(google.id),first.items.map { it.id })
        val next = watchSuggestions(beast,first.next,::noGuest) { body,web ->
            attempts.add(web)
            assertEquals("web-page",body.getString("continuation"))
            fun action(target: String, film: Film) = obj("appendContinuationItemsAction",
                list("continuationItems",video(film)).put("targetId",target))
            list("onResponseReceivedEndpoints",action("comments-section",lofi), action("watch-next-feed",games))
        }
        assertEquals(listOf(false,true,true),attempts)
        assertEquals(listOf(games.id),next.items.map { it.id })
        assertNull(next.next)
    }

    @Test fun unauthorizedCancelledAndFailedRequestsNeverFallBackToGuest() {
        assertThrows(AccountSignInRequired::class.java) {
            runBlocking {
                watchSuggestions(beast,null,::noGuest) { _, web ->
                    assertFalse(web)
                    tv(list("contents",row(nasa))).put("responseContext",
                        obj("mainAppWebResponseContext",obj("loggedOut",true)))
                }
            }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking {
                watchSuggestions(beast,null,::noGuest) { _, web ->
                    assertFalse(web)
                    throw CancellationException()
                }
            }
        }
        assertThrows(IOException::class.java) {
            runBlocking { watchSuggestions(beast,null,::noGuest) { _, _ -> throw IOException() } }
        }
        assertThrows(IOException::class.java) {
            runBlocking {
                watchSuggestions(beast,RelatedCursor("page",false),::noGuest) { _,web ->
                    assertFalse(web)
                    throw IOException()
                }
            }
        }
    }

    @Test fun longSuggestionStripRetainsBothEndsUntilTheSourceIsExhausted() {
        val videos = (0..420).map { nasa.copy(id=it.toString().padStart(11,'0')) }
        var result = RelatedShelf()
        videos.take(420).chunked(30).forEachIndexed { index, batch ->
            result = result.append(RelatedPage(batch,RelatedCursor("page$index",false))) { false }
            assertTrue(result.hasMore)
        }
        result = result.append(RelatedPage(videos.takeLast(2),null)) { false }
        assertEquals(videos,result.items)
        assertFalse(result.hasMore)
    }

    @Test fun duplicatePagesCannotMoveSelectionOrCreateAnEndlessRequestLoop() {
        fun page(film: Film, token: String) = RelatedPage(listOf(film),RelatedCursor(token,false))
        val first = RelatedShelf().append(page(nasa,"A")) { false }
        val second = first.append(page(games,"B")) { true }
        val cycle = second.append(page(nasa.copy(title="Повторно"),"A")) { false }
        assertFalse(cycle.hasMore)
        assertEquals(listOf(nasa),cycle.items)
        val empty = second.append(page(nasa,"C")) { false }.append(page(nasa,"D")) { false }
        assertFalse(empty.hasMore)
    }

    @Test fun collaboratorPortraitMustMatchTheLeadingChannel() {
        val photo = "https://yt3.ggpht.com/portrait"
        val owner = obj("title",obj("content","NASA"))
            .put("leadingAccessory",obj("avatarViewModel", obj("image",list("sources",obj("url",photo)))))
            .put("rendererContext",obj("commandContext",obj("onTap",obj("innertubeCommand",
                obj("browseEndpoint",obj("browseId",nasa.channelId))))))
        val sheet = obj("content",obj("listViewModel",list("listItems",obj("listItemViewModel",owner))))
        val command = obj("showSheetCommand",obj("panelLoadingStrategy",obj("inlineContent",obj("sheetViewModel",sheet))))
        fun parse(name: String): Film {
            val text = list("runs",obj("text",name).put("navigationEndpoint",command))
            val line = obj("lineRenderer",list("items",obj("lineItemRenderer",obj("text",text))))
            val metadata = list("lines",line).put("title",obj("simpleText","Тест"))
            val tile = obj("tileRenderer",obj("contentId",nasa.id).put("metadata",obj("tileMetadataRenderer",metadata)))
            return parseAccountCollection(obj("contents",obj("gridRenderer",list("items",tile)))).items.single()
        }
        val film = parse("NASA и Google")
        assertEquals(nasa.channelId,film.channelId)
        assertEquals(photo,film.authorThumb)
        assertEquals("NASA и Google",film.author)
        assertTrue(parse("Google и NASA").authorThumb.isBlank())
    }
}
