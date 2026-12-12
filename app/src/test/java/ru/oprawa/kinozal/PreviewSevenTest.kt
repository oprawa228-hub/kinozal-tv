package ru.oprawa.kinozal

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class PreviewSevenTest {
    private val id = "DemoVid_01-"
    private val version = "7.20261209.18.00"
    private val path = "/s/player/abc123/tv-player-ias.vflset/tv-player-ias.js"

    @Test fun publicPlayerUsesOnlyConfigurationScalarsAndAllowedPath() {
        val page = JSONObject().put("INNERTUBE_CLIENT_VERSION",version).put("jsUrl",path).toString()
        val config = playbackConfig(page) {
            assertEquals("https://www.youtube.com$path",it)
            "signatureTimestamp:20002,other:'ignored'"
        }
        assertEquals(version,config.version)
        assertEquals(20002,config.timestamp)
        for(bad in listOf("https://other.invalid/test.js","//bad.invalid/test.js",
            "/s/player/abc123/../tv.js","/tv","/s/player/abc123/folder/tv.js?id=12")) {
            val ignored = playbackConfig(JSONObject().put("jsUrl",bad).toString()) { fail(); "" }
            assertNull(ignored.timestamp)
        }
    }

    @Test fun viewerDataMustFitOneHeader() {
        fun read(v: String) = visitorForTv(JSONObject().put("responseContext",JSONObject().put("visitorData",v)))
        assertEquals("aBc123_-=%2F",read("aBc123_-=%2F"))
        for(v in listOf("", "a\nvalue", "x:y","a".repeat(2050),"привет")) assertNull(read(v))
    }

    @Test fun nonceAndDurationMatchPlayerAndBothRequests() = runBlocking {
        val config = TvPlaybackConfig(version,20002)
        var nonce = ""
        val urls = mutableListOf<String>()
        val sender = HistorySender(id, { cpn ->
            val query = historyBody(id,cpn,config,"dummy")
            assertEquals(id,query.getString("videoId"))
            val client = query.getJSONObject("context").getJSONObject("client")
            assertEquals(version,client.getString("clientVersion"))
            assertEquals("dummy",client.getString("visitorData"))
            assertEquals(20002,query.getJSONObject("playbackContext").getJSONObject("contentPlaybackContext")
                .getInt("signatureTimestamp"))
            nonce = query.getString("cpn")
            fun address(type: String) = JSONObject().put("baseUrl",
                "https://s.youtube.com/api/stats/$type?ns=yt&docid=$id&ei=event&of=code&vm=sample&len=999999")
            JSONObject().put("videostatsPlaybackUrl",address("playback")).put("videostatsWatchtimeUrl",address("watchtime"))
        },{ urls += it },{ version })
        sender.report(WatchEvent(true,false,4500,false,3500,100000))
        sender.report(WatchEvent(false,false,8500,false,3500,100000))
        sender.report(WatchEvent(false,false,61500,true,60000,100000))
        assertEquals(3,urls.size)
        val fields = urls.map { URI(it).rawQuery.split('&').associate { p -> p.substringBefore('=') to p.substringAfter('=') } }
        for(row in fields) {
            assertEquals(nonce,row["cpn"])
            assertEquals("100.000",row["len"])
            assertEquals(config.version,row["cver"])
            assertEquals("sample",row["vm"])
        }
        assertEquals("3.500",fields[0]["cmt"])
        assertEquals("3.500",fields[1]["st"])
        assertEquals("8.500",fields[1]["et"])
        assertEquals("60.000",fields[2]["st"])
        assertEquals("61.500",fields[2]["et"])
        assertTrue(fields[2]["final"] == "1")
    }

    @Test fun failureStateIsSpecificAndContainsNoPlayerText() {
        fun outcome(raw: String) = assertThrows(HistoryIssue::class.java) { readHistoryPlayer(raw,id) }.state
        assertEquals(HistoryState.ACCOUNT,outcome("401{}"))
        assertEquals(HistoryState.UNAVAILABLE,outcome("200{}"))
        assertEquals(HistoryState.PLAYER,outcome("""200{"playabilityStatus":{"status":"UNPLAYABLE"}}"""))
        assertEquals(HistoryState.ACCOUNT,outcome("""200{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""))
    }

    @Test fun watchTimeOnlyMetadataIsBoundToTheSameVideo() {
        val link = "https://s.youtube.com/api/stats/watchtime?ns=yt&docid=$id&ei=event&of=code&vm=abc%3D&cmt=9"
        fun from(url: String): String? {
            val response = JSONObject().put("videoDetails",JSONObject().put("videoId",id))
                .put("playbackTracking",JSONObject().put("videostatsWatchtimeUrl",JSONObject().put("baseUrl",url)))
            return trackingData(response,id)?.getJSONObject("videostatsPlaybackUrl")?.getString("baseUrl")
        }
        val value = checkNotNull(from(link))
        assertTrue(isHistoryTarget(value))
        assertTrue(value.contains("vm=abc%3D"))
        assertTrue(value.contains("/stats/playback?"))
        assertFalse(value.contains("cmt="))
        assertNull(from(link.replace(id,"DemoVid_02-")))
        assertNull(from(link.replace("s.youtube.com","other.invalid")))
        assertNull(from(link.replace("vm=","wrong=")))
        assertNull(from("$link&ei=fake"))
    }

    @Test fun alternateUsesWebMetadataOnlyForTheSameChannel() = runBlocking {
        fun account(handle: String): DetailsRequest = { path, _ ->
            val row = JSONObject().put("isSelected",true).put("accountName","Display name").put("channelHandle",handle)
            JSONObject().put(if(path == "account/accounts_list") "accountItem" else "activeAccountHeaderRenderer",row)
        }
        assertFalse(sameHistoryChannel(null,account("@a"),account("@b")))
        assertFalse(sameHistoryChannel(null,account(""),account("")))
        assertFalse(sameHistoryChannel("1234",account("@a"),account("@a")))
        assertTrue(sameHistoryChannel(null,account("@a"),account("@A")))
        val web = webPlaybackConfig("""{"INNERTUBE_CLIENT_VERSION":"2.20261210.10.00","STS":20022}""")
        assertTrue(web.web)
        val body = historyBody(id,"DemoNonce_123-45",web,"tvOnly")
        val context = body.getJSONObject("context").getJSONObject("client")
        assertFalse(context.has("visitorData"))
        assertEquals("WEB",context.getString("clientName"))
        assertEquals("2.20261210.10.00",context.getString("clientVersion"))
        assertEquals(20022,web.timestamp)
        val url = historyTarget("https://s.youtube.com/api/stats/playback?ns=yt&docid=$id",id,
            "DemoNonce_123-45",WatchEvent(true,false,1000,false,0,5000),web.version)
        assertTrue(url.contains("&c=web&"))
    }

    @Test fun alternateNeverRetriesAnAuthRejectionOrAnAmbiguousWrite() = runBlocking {
        var count = 0
        suspend fun route(state: HistoryState, verified: Boolean): JSONObject =
            historyMetadata({ throw HistoryIssue(state) },{ verified },{ count++; JSONObject() })
        for(state in listOf(HistoryState.ACCOUNT,HistoryState.DENIED,HistoryState.FAILED)) {
            assertEquals(state,(runCatching { route(state,true) }.exceptionOrNull() as HistoryIssue).state)
        }
        val mismatch = runCatching { route(HistoryState.PLAYER,false) }.exceptionOrNull()
        assertEquals(HistoryState.MISMATCH,(mismatch as HistoryIssue).state)
        assertEquals(0,count)
        route(HistoryState.PLAYER,true)
        assertEquals(1,count)
    }

    @Test fun relativeChannelLabelsDoNotSuggestAnExactDate() {
        assertEquals("1 год назад",relativeUploadLabel("1 year ago"))
        assertEquals("2 года назад",relativeUploadLabel("2 years ago"))
        assertEquals("11 лет назад",relativeUploadLabel("11 years ago"))
        assertEquals("4 мес. назад",relativeUploadLabel("4 months ago"))
        assertEquals("19 мая 2026",relativeUploadLabel("19 мая 2026"))
    }

    @Test fun receivedTransportDoesNotImplyPresenceInAccount() {
        assertEquals(HistoryState.ABSENT,historyResult(listOf(beast,lofi),id))
        assertEquals(HistoryState.ABSENT,historyResult(listOf(beast.copy(youtube=false)),beast.id))
        assertEquals(HistoryState.LISTED,historyResult(listOf(beast,lofi),beast.id))
    }

    @Test fun channelPagePreservesPlaylistOrderAndDropsDuplicateCursors() {
        val first = beast.copy(published=10)
        val second = nasa.copy(live=false,published=25)
        assertEquals(listOf(second,first),channelItems(ChannelSection.VIDEOS,listOf(first),listOf(second,first)))
        assertEquals(listOf(first,second),channelItems(ChannelSection.PLAYLISTS,listOf(first),listOf(second,first)))
        assertEquals(listOf(ChannelAction.SECTION),channelActions(true,ChannelSection.PLAYLISTS,true))
        assertFalse(ChannelAction.FOLLOW in channelActions(true,ChannelSection.VIDEOS,true))
        assertTrue(ChannelAction.SEARCH in channelActions(true,ChannelSection.LIVE,true))
    }
}
