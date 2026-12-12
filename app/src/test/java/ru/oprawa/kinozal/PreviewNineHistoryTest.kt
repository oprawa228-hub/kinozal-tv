package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.URI

class PreviewNineHistoryTest {
    private val id = beast.id
    private val old = TvPlaybackConfig(TV_VERSION,20480)
    private fun response(source: String = id, ref: String = "value%3D") = JSONObject()
        .put("videostatsPlaybackUrl",JSONObject().put("baseUrl",
            "https://s.youtube.com/api/stats/playback?docid=$source&ns=yt&vm=different"))
        .put("videostatsWatchtimeUrl",JSONObject().put("baseUrl",
            "https://s.youtube.com/api/stats/watchtime?docid=$source&ns=yt&vm=$ref&ei=event&of=code&cl=123&fexp=unrelated"))
    private fun params(address: String) = URI(address).rawQuery.split('&')
        .associate { it.substringBefore('=') to it.substringAfter('=') }

    @Test fun compatibleTVSuppliesAPairedStartAndPositionFromOneSession() = runBlocking {
        var reads = 0
        val out = mutableListOf<String>()
        val sender = HistorySender(id,{ cpn ->
            tvHistoryMetadata(old) { config ->
                reads++
                val body = historyBody(id,cpn,config,"test")
                val client = body.getJSONObject("context").getJSONObject("client")
                assertEquals(HISTORY_TV_VERSION,client.getString("clientVersion"))
                assertEquals("ru",client.getString("hl"))
                assertEquals("RU",client.getString("gl"))
                assertEquals(HISTORY_TV_AGENT,client.getString("userAgent"))
                assertEquals("test",client.getString("visitorData"))
                assertEquals(20480,body.getJSONObject("playbackContext")
                    .getJSONObject("contentPlaybackContext").getInt("signatureTimestamp"))
                val json = JSONObject().put("videoDetails",JSONObject().put("videoId",id))
                    .put("playbackTracking",response())
                pairedTracking(readHistoryPlayer("200$json",id),id,false)
            }
        },{ out += watchRecord(it) },{ HISTORY_TV_VERSION })
        sender.report(WatchEvent(true,false,21000,false,20000,130000))
        sender.report(WatchEvent(false,false,35000,true,20000,130000))
        assertEquals(1,reads)
        assertEquals(listOf("/api/stats/playback","/api/stats/watchtime"),out.map { URI(it).path })
        val rows = out.map(::params)
        assertEquals(rows[0]["cpn"],rows[1]["cpn"])
        for(row in rows) {
            assertEquals("value%3D",row["vm"])
            assertEquals("code",row["of"])
            assertEquals("event",row["ei"])
            assertEquals(id,row["docid"])
            assertEquals("130.000",row["len"])
            assertFalse(row.keys.any { it in setOf("fexp","cl","final","cbrver") })
        }
        assertEquals("20.000",rows[0]["cmt"])
        assertEquals("20.000",rows[1]["st"])
        assertEquals("35.000",rows[1]["et"])
        assertEquals("35.000",rows[1]["cmt"])
    }

    @Test fun badDescriptorDoesNotStartAWrite() {
        for(data in listOf(response(lofi.id),response(ref=""),response(ref="x&vm=y"),JSONObject())) {
            assertThrows(HistoryIssue::class.java) { pairedTracking(data,id,false) }
        }
    }

    @Test fun metadataFallbackDoesNotRetryAuthOrNetworkFailure() = runBlocking {
        var reads = 0
        val result = tvHistoryMetadata(old) {
            reads++
            if(it.version == HISTORY_TV_VERSION) throw HistoryIssue(HistoryState.PLAYER)
            response()
        }
        assertTrue(result.has("videostatsWatchtimeUrl"))
        assertEquals(2,reads)
        for(problem in listOf(HistoryIssue(HistoryState.ACCOUNT), IOException(), CancellationException())) {
            reads = 0
            val error = runCatching { tvHistoryMetadata(old) { reads++; throw problem } }.exceptionOrNull()
            assertSame(problem,error)
            assertEquals(1,reads)
        }
    }

    @Test fun aDelayedHistoryIsVerifiedByReadingNeverByWritingAgain() = runBlocking {
        val stale = AccountPage(listOf(nasa))
        val fresh = AccountPage(listOf(beast,nasa))
        var reads = 0
        assertEquals(fresh,observedHistory(id,{}) { if(++reads==1) stale else fresh })
        assertEquals(2,reads)
        assertEquals(stale,observedHistory(id,{}) { if(++reads==3) stale else throw IOException() })
        assertEquals(4,reads)
        assertEquals(fresh,observedHistory(id,{ fail() }) { fresh })
        assertEquals(stale,observedHistory(null,{ fail() }) { stale })
        val interrupted = runCatching { observedHistory(id,{ throw CancellationException() }) { stale } }
        assertTrue(interrupted.exceptionOrNull() is CancellationException)
    }

    @Test fun onlyYouTubePositionFromThisVideoIsUsed() = runBlocking {
        suspend fun read(startId: String,percent: Int): Film {
            val root = JSONObject("""{"contents":{"tileRenderer":{"contentId":"$id","title":"Test","lengthSeconds":100,
                "metadata":{"tileMetadataRenderer":{"title":{"simpleText":"Name"}}},
                "onSelectCommand":{"watchEndpoint":{"videoId":"$startId","startTimeSeconds":"18"}},
                "header":{"tileHeaderRenderer":{"thumbnailOverlays":[{"thumbnailOverlayResumePlaybackRenderer":
                {"percentDurationWatched":$percent}}]}}}}}""")
            return accountBrowse(AccountFeed.HISTORY) { root }.items.single()
        }
        assertEquals(18000L,read(id,20).remotePosition)
        assertEquals(20000L,read(nasa.id,20).remotePosition)
        assertEquals(0L,read(id,100).remotePosition)
        assertEquals(0L,accountResume(60000,60,99))
        assertEquals(0L,accountResume(0,10,50))
        assertEquals(0L,decodeFilms(encodeFilms(listOf(read(id,20)))).single().remotePosition)
    }

    @Test fun onlyTheServerHistoryNotARecommendationCanConfirmTheEntry() = runBlocking {
        val result = accountBrowse(AccountFeed.HISTORY) {
            JSONObject("""{"contents":{"sectionListRenderer":{"contents":[
                {"itemSectionRenderer":{"contents":[{"videoRenderer":{"videoId":"${nasa.id}","title":{"simpleText":"History"}}}]}},
                {"shelfRenderer":{"title":{"simpleText":"Рекомендуем"},"content":{"horizontalListRenderer":{"items":[
                {"videoRenderer":{"videoId":"$id","title":{"simpleText":"Related"}}}]}}}}]}}}""")
        }
        assertEquals(HistoryState.ABSENT,historyResult(result.items,id))
        assertEquals(HistoryState.LISTED,historyResult(result.items,nasa.id))
    }

    @Test fun localeAppliesToPublicMetadataWithoutChangingOtherRequests() {
        val raw = """{"context":{"client":{"hl":"en-GB","gl":"US","clientVersion":"abc"}},"continuation":"a+b=="}""".toByteArray()
        val url = "https://www.youtube.com/youtubei/v1/"
        for(path in listOf("browse","search","player","next")) {
            val result = JSONObject(localizeMetadata(url + path + "?prettyPrint=false",raw).decodeToString())
            val client = result.getJSONObject("context").getJSONObject("client")
            assertEquals("ru",client.getString("hl"))
            assertEquals("RU",client.getString("gl"))
            assertEquals("abc",client.getString("clientVersion"))
            assertEquals("a+b==",result.getString("continuation"))
        }
        assertSame(raw,localizeMetadata(url + "log_event",raw))
        assertSame(raw,localizeMetadata("https://example.com/youtubei/v1/browse",raw))
    }

    @Test fun preferRussianTitleAndLockNextQueries() {
        assertEquals("Кино",localizedVideoTitle("Кино","Movie"))
        assertEquals("Кино",localizedVideoTitle("Movie","Кино"))
        assertEquals("NASA",localizedVideoTitle("NASA",""))
        assertEquals("Название",localizedVideoTitle("Кино","Название"))
        val query = nextQuery(JSONObject().put("videoId",id).put("arbitrary","ignored"))
        assertEquals(id,query.getString("videoId"))
        assertFalse(query.has("arbitrary"))
        assertThrows(IllegalArgumentException::class.java) { nextQuery(JSONObject().put("continuation","x\ny")) }
        assertThrows(IllegalArgumentException::class.java) { nextQuery(JSONObject().put("videoId","other")) }
    }

    @Test fun namesAdvertisedBeforeTheChannelDoNotHideItsOwnHeader() {
        val raw = """{"types":["pageHeaderRenderer","pageHeaderViewModel"],
            "metadataRows":[{"content":"178 тыс. просмотров"}],
            "pageHeaderRenderer" : {"metadataRows":[{"content":"@kinopoisk"},
                {"content":"1,55\u00a0млн подписчиков"}]}}"""
        val response = JSONObject(normalizeChannelCount(raw))
        assertEquals("178 тыс. просмотров", response.getJSONArray("metadataRows").getJSONObject(0).getString("content"))
        assertEquals("1550000 subscribers", response.getJSONObject("pageHeaderRenderer")
            .getJSONArray("metadataRows").getJSONObject(1).getString("content"))
    }

    @Test fun decimalRussianAudienceIsNotOneSubscriber() {
        val raw = """{"pageHeaderRenderer":{"metadataRows":[{"content":"1,55 млн подписчиков"}]},
            "title":{"content":"1,55 млн подписчиков"}}"""
        val fixed = JSONObject(normalizeChannelCount(raw))
        val count = fixed.getJSONObject("pageHeaderRenderer").getJSONArray("metadataRows")
            .getJSONObject(0).getString("content")
        assertEquals("1550000 subscribers",count)
        assertEquals("1,55 млн подписчиков",fixed.getJSONObject("title").getString("content"))
        assertEquals("1,55 млн подписчиков",channelAudience(1550000))
    }

    @Test fun onlyFreshMatchingActionsMayChangeAnAccount() = runBlocking {
        var sent = 0
        fun b(action: AccountAction, key: String = id) = AccountButton(action,key,JSONObject())
        suspend fun apply(first: AccountButton?,second: AccountButton?): Boolean {
            var n = 0
            return confirmAction(beast,AccountAction.LIKE,{ if(++n==1) first else second }) { sent++ }
        }
        assertFalse(apply(null,null))
        assertFalse(apply(b(AccountAction.LIKE,nasa.id),null))
        assertFalse(apply(b(AccountAction.REMOVE_LIKE),null))
        assertEquals(0,sent)
        assertFalse(apply(b(AccountAction.LIKE),null))
        assertFalse(apply(b(AccountAction.LIKE),b(AccountAction.LIKE)))
        assertTrue(apply(b(AccountAction.LIKE),b(AccountAction.REMOVE_LIKE)))
        assertEquals(3,sent)
        val ambiguous = runCatching {
            confirmAction(beast,AccountAction.LIKE,{b(AccountAction.LIKE)}) { sent++; throw IOException() }
        }
        assertTrue(ambiguous.exceptionOrNull() is IOException)
        assertEquals(4,sent)
    }
}
