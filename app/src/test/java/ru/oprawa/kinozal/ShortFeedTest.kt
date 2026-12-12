package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ShortFeedTest {
    private fun clip(n: Int) = Film("s" + n.toString().padStart(10,'0'),"Ролик $n","Автор",short=true)

    @Test fun onlyPlayableShortIdsAreAppendedWithoutReplacingEarlierCards() {
        val first = clip(1)
        val second = clip(2)
        val rows = listOf(first.copy(title="Обновление"),second,second.copy(title="Дубль"),
            clip(3).copy(short=false),clip(4).copy(live=true),clip(5).copy(youtube=false),
            clip(6).copy(kind=Kind.CHANNEL),clip(7).copy(id="bad"),clip(8).copy(title=" "),
            clip(9),clip(10))
        assertEquals(listOf(second,clip(10)),newShorts(rows,listOf(first)) { it.id == clip(9).id })
    }

    @Test fun preloadsBeforeLastClipAndUsesPlayerIdBeforeStaleMenuPosition() {
        val queue = (0..20).map(::clip)
        val selected = Selection(clip(18).key,1)
        assertTrue(needShortPage(emptyList(),null,null))
        assertFalse(needShortPage(queue,clip(14).id,selected))
        assertTrue(needShortPage(queue,clip(15).id,null))
        assertTrue(needShortPage(queue,null,selected))
        assertFalse(needShortPage(queue,"unrelated",null))
    }

    @Test fun tvShelfShortsKeepPortraitArtAndItsOnlyCarouselToken() = runBlocking {
        val portrait = "https://i.ytimg.com/vi/s0000000001/oar2.jpg"
        val data = JSONObject("""{
          "contents":{"tvBrowseRenderer":{"content":{"shelfRenderer":{
            "tvhtml5ShelfRendererType":"TVHTML5_SHELF_RENDERER_TYPE_SHORTS",
            "content":{"horizontalListRenderer":{
              "items":[{"tileRenderer":{"contentId":"s0000000001","title":"Шорт",
                "thumbnail":{"thumbnails":[{"width":720,"url":"$portrait"}]}}},
                {"tileRenderer":{"contentId":"s0000000002","title":"Эфир","contentType":"TILE_CONTENT_TYPE_LIVE"}}],
              "continuations":[{"nextContinuationData":{"continuation":"continue-vertical"}}]
            }}
          }}}}
        }""")
        val page = accountBrowse(AccountFeed.SHORTS) { data }
        assertEquals("continue-vertical",page.next)
        assertTrue(page.items.single().short)
        assertEquals(portrait,page.items.single().thumb)
        assertNull(accountBrowse(AccountFeed.HOME) { data }.next)
    }

    @Test fun signedInFallbackOnlyReadsMarkedShortsFromTheSameFeed() = runBlocking {
        val calls = mutableListOf<Pair<AccountFeed,String?>>()
        val source = accountShorts { feed,key ->
            calls += feed to key
            when(feed) {
                AccountFeed.SHORTS -> throw AccountFeedNudge()
                AccountFeed.HOME -> if(key == null) AccountPage(listOf(clip(1).copy(short=false),clip(2)),"a")
                    else AccountPage(listOf(clip(3)))
                else -> error("wrong feed")
            }
        }
        val state = ShortFeedState()
        val first = state.load(emptyList()) { listOf(source) }
        assertEquals(listOf(clip(2)),first)
        assertEquals(listOf(clip(3)),state.load(first) { error("must resume") })
        assertEquals(listOf(AccountFeed.SHORTS to null,AccountFeed.HOME to null,AccountFeed.HOME to "a"),calls)
        assertFalse(state.hasMore)
    }

    @Test fun noOtherSourceOnSignInFailureAndOnlyExplicitRetryStartsAnotherRead() = runBlocking {
        val calls = mutableListOf<AccountFeed>()
        val source = accountShorts { feed,_ ->
            calls += feed
            if(calls.size == 1) throw AccountSignInRequired()
            AccountPage(listOf(clip(4)))
        }
        val state = ShortFeedState()
        assertTrue(state.load(emptyList()) { listOf(source) }.isEmpty())
        assertTrue(state.failed)
        assertFalse(state.loading)
        assertTrue(state.load(emptyList()) { error("retry must be explicit") }.isEmpty())
        assertEquals(listOf(AccountFeed.SHORTS),calls)
        state.retry()
        assertEquals(listOf(clip(4)),state.load(emptyList()) { error("same source") })
        assertFalse(state.failed)
    }

    @Test fun followsDuplicatesWithoutRepeatingACyclicAccountContinuation() = runBlocking {
        val keys = mutableListOf<String?>()
        val source = accountShorts { _,key ->
            keys += key
            when(key) {
                null -> AccountPage(listOf(clip(1)),"a")
                "a" -> AccountPage(listOf(clip(1)),"b")
                "b" -> AccountPage(listOf(clip(2)),"a")
                else -> error("unknown token")
            }
        }
        val state = ShortFeedState()
        val first = state.load(emptyList()) { listOf(source) }
        assertEquals(listOf(clip(2)),state.load(first) { error("must resume") })
        assertFalse(state.hasMore)
        assertFalse(state.failed)
        assertEquals(listOf(null,"a","b"),keys)
    }

    @Test fun boundedEmptyPagesPauseUntilRetryAndResumeAtTheNextCursor() = runBlocking {
        var calls = 0
        val source = accountShorts { _,key ->
            calls++
            val n = key?.toInt() ?: 0
            if(n < 4) AccountPage(emptyList(),(n+1).toString()) else AccountPage(listOf(clip(2)))
        }
        val state = ShortFeedState()
        assertTrue(state.load(emptyList()) { listOf(source) }.isEmpty())
        assertEquals(4,calls)
        assertTrue(state.failed)
        state.retry()
        assertEquals(listOf(clip(2)),state.load(emptyList()) { error("do not restart at page one") })
        assertEquals(5,calls)
    }

    @Test fun guestContinuationsRotateAndOneUnavailableChannelDoesNotLoseOtherRows() = runBlocking {
        val state = ShortFeedState()
        val failed = ShortSource { throw IOException() }
        val sourceA = ShortSource { ShortFeedPage(listOf(clip(1)),ShortSource { ShortFeedPage(listOf(clip(3))) }) }
        val sourceB = ShortSource { ShortFeedPage(listOf(clip(1),clip(2))) }
        val a = state.load(emptyList()) { listOf(failed,sourceA,sourceB) }
        val b = state.load(a) { error("restart") }
        val c = state.load(a+b) { error("restart") }
        assertEquals(listOf(clip(1),clip(2),clip(3)),a+b+c)
        assertFalse(state.failed)
    }

    @Test fun cancelledReadCannotPublishOrConsumeTheNextCursorOnReentry() = runBlocking {
        val state = ShortFeedState()
        val gate = CompletableDeferred<Unit>()
        val old = launch(start=CoroutineStart.UNDISPATCHED) {
            state.load(emptyList()) {
                listOf(ShortSource {
                    withContext(NonCancellable) { gate.await() }
                    ShortFeedPage(listOf(clip(1)))
                })
            }
            fail("cancelled load returned normally")
        }
        assertTrue(state.loading)
        old.cancel()
        val fresh = state.load(emptyList()) {
            listOf(ShortSource { ShortFeedPage(listOf(clip(2)),ShortSource { ShortFeedPage(listOf(clip(3))) }) })
        }
        gate.complete(Unit)
        old.join()
        assertEquals(listOf(clip(2)),fresh)
        assertFalse(state.failed)
        assertFalse(state.loading)
        assertEquals(listOf(clip(3)),state.load(fresh) { error("cursor was lost") })
    }
}
