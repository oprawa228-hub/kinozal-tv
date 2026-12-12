package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.URI

class WatchTransportTest {
    private val id = "DemoVid_01-"
    private val nonce = "DemoNonce_123-45"
    private val opaque = "a%2Fb%3D%26x+z="
    private val playback = "https://s.youtube.com/api/stats/playback?ns=yt&docid=$id&opaque=$opaque"
    private val progress = playback.replace("/playback?", "/watchtime?")
    private val start = WatchEvent(true, false, 1500, false)
    private val point = WatchEvent(false, false, 72005, false)
    private val end = WatchEvent(false, false, 3040, true)

    private fun tracking(first: String = playback, next: String = progress) = JSONObject()
        .put("videostatsPlaybackUrl", JSONObject().put("baseUrl", first))
        .put("videostatsWatchtimeUrl", JSONObject().put("baseUrl", next))

    private fun response() = JSONObject()
        .put("playabilityStatus", JSONObject().put("status","OK"))
        .put("videoDetails", JSONObject().put("videoId",id))
        .put("playbackTracking", tracking())

    private fun fields(target: String): Map<String,String> {
        val pairs = URI(target).rawQuery.split('&')
        val result = pairs.associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals(pairs.size, result.size)
        return result
    }

    private suspend fun refused(block: suspend () -> Unit) {
        try {
            block()
            fail("Invalid request was accepted")
        } catch (_: Exception) {
            // Different guards reject invalid input before the injected transport is invoked.
        }
    }

    @Test fun onlyCanonicalHttpsStatsTargetsCanBeSentWithAuthentication() {
        for (raw in listOf(playback, progress)) {
            val url = raw.replace("s.youtube.com", "www.youtube.com")
            assertTrue(isHistoryTarget(url))
            assertFalse(isHistoryTarget(raw))
            for (bad in listOf(
                url.replace("https:", "http:"),
                url.replace(".com/", ".com.example.test/"),
                url.replace(".com/", ".com:443/"),
                url.replace("www.", "guest@www."),
                url.replace(".com/", ".com@other.test/"),
                url.replace("/api/", "/../api/"),
                url.replace("/stats/", "/%73tats/"),
                url.replace("/stats/", "/stats%2F"),
                url.replace("/api/stats/", "/youtubei/v1/"),
                url.substringBefore('?'), url.substringBefore('?') + "?",
                "$url#fragment", "$url&x=%", "$url&x=" + "a".repeat(16384)
            )) {
                assertFalse(isHistoryTarget(bad))
                assertThrows(Exception::class.java) {
                    historyTarget(bad, id, nonce, if (raw == playback) start else point)
                }
            }
        }
    }

    @Test fun signedParametersSurviveButInjectedProgressAndClientValuesDoNot() {
        val raw = playback + "&cpn=wrong&rt=8&rtn=9&st=20&et=80&cmt=80&final=1&ver=4&c=other&cver=old&cbrver=old"
        val target = historyTarget(raw, id, nonce, start)
        assertTrue(isHistoryTarget(target))
        assertEquals("/api/stats/playback", URI(target).rawPath)
        assertEquals(mapOf(
            "ns" to "yt", "docid" to id, "opaque" to opaque, "cpn" to nonce, "ver" to "2",
            "c" to "tvhtml5", "cver" to TV_VERSION, "cbrver" to TV_VERSION, "cmt" to "1.500", "rt" to "0", "rtn" to "0"
        ), fields(target))
    }

    @Test fun wrongVideoNamespaceCredentialsDuplicateFieldsAndWrongEndpointsAreRejected() {
        for (raw in listOf(
            playback.replace("s.youtube.com", "s.youtube.com.example.test"),
            playback.replace("ns=yt", "ns=other"),
            playback.replace("docid=$id", "docid=DemoVid_02-"),
            playback.replace("docid=$id", "unknown=$id"),
            "$playback&docid=$id", "$playback&opaque=second", "$playback&%64ocid=bad",
            "$playback&=missing", "$playback&" + "k".repeat(81) + "=bad", progress
        )) assertThrows(Exception::class.java) { historyTarget(raw, id, nonce, start) }
        for (key in listOf("AUTH","access_TOKEN","oauth_token","key","Authorization","pageid","cookie","redirect_uri")) {
            assertThrows(Exception::class.java) { historyTarget("$playback&$key=fake",id,nonce,start) }
        }
        assertThrows(Exception::class.java) { historyTarget(playback,id,nonce,point) }
        assertThrows(Exception::class.java) { historyTarget(playback,"bad",nonce,start) }
        for (bad in listOf("",nonce.drop(1),nonce + "x",nonce.replace("-","&"))) {
            assertThrows(Exception::class.java) { historyTarget(playback,id,bad,start) }
        }
    }

    @Test fun watchtimeCarriesAnInstantWithMillisecondPrecisionIncludingAfterABackwardSeek() {
        val raw = progress.replace("s.youtube.com","www.youtube.com") + "&st=1&et=9999&rt=40&rtn=41&final=1"
        for ((event,time) in listOf(point to "72.005", end to "3.040")) {
            val target = historyTarget(raw,id,nonce,event)
            assertTrue(isHistoryTarget(target))
            assertEquals("/api/stats/watchtime",URI(target).rawPath)
            val values = fields(target)
            for (field in listOf("st","et","cmt")) assertEquals(time, values[field])
            assertEquals(if (event.final) "1" else null, values["final"])
            assertFalse(values.containsKey("rt"))
            assertFalse(values.containsKey("rtn"))
        }
        for (invalid in listOf(WatchEvent(false,false,0,false), WatchEvent(false,false,-1,true),
            WatchEvent(false,true,10000,false))) {
            assertThrows(Exception::class.java) { historyTarget(progress,id,nonce,invalid) }
        }
    }

    @Test fun missingTrackingWrongVideoAndSignedOutResponsesCannotStartHistory() {
        assertNotNull(trackingData(response(), id))
        assertNull(trackingData(response(), "DemoVid_02-"))
        assertNull(trackingData(JSONObject(), id))
        assertNull(trackingData(response().put("videoDetails",JSONObject()), id))
        assertNull(trackingData(response().put("playbackTracking",JSONObject()), id))
        assertNull(trackingData(response().put("playbackTracking",tracking(first = "")), id))
        assertNull(trackingData(response().put("responseContext",JSONObject()
            .put("mainAppWebResponseContext",JSONObject().put("loggedOut",true))), id))
        for (status in listOf("LOGIN_REQUIRED", "UNPLAYABLE", "ERROR", "LIVE_STREAM_OFFLINE", "")) {
            assertNull(trackingData(response().put("playabilityStatus", JSONObject().put("status", status)),id))
        }
    }

    @Test fun onlySuccessfulHttpStatusesCountAsReceived() {
        for (code in listOf(200,201,202,204,299)) assertTrue(historyAccepted(code))
        for (code in listOf(-1,0,100,199,300,301,302,307,308,400,401,403,429,500,503,600)) {
            assertFalse(historyAccepted(code))
        }
    }

    @Test fun oneStartPerPlaybackWithTheSameNonceForEveryPoint() = runBlocking {
        var reads = 0
        val sent = mutableListOf<String>()
        fun sender() = HistorySender(id, { reads++; tracking() }, { sent += it })
        val session = sender()
        refused { session.report(point) }
        session.report(start)
        refused { session.report(start) }
        session.report(point)
        session.report(end)
        assertEquals(1,reads)
        assertEquals(3,sent.size)
        val cpn = fields(sent.first()).getValue("cpn")
        assertTrue(cpn.matches(Regex("[a-zA-Z0-9_-]{16}")))
        assertEquals(listOf(cpn,cpn,cpn),sent.map { fields(it)["cpn"] })
        assertEquals(listOf("1.500","72.005","3.040"),sent.map { fields(it)["cmt"] })
        sender().report(start)
        assertNotEquals(cpn, fields(sent.last())["cpn"])
    }

    @Test fun liveStartNeedsNoWatchtimeUrlAndHasNoWindowPosition() = runBlocking {
        for (data in listOf(tracking(),tracking().apply { remove("videostatsWatchtimeUrl") })) {
            val sent = mutableListOf<String>()
            val sender = HistorySender(id,{ data }, { sent += it })
            sender.report(WatchEvent(true,true,0,false))
            refused { sender.report(WatchEvent(false,true,8000,false)) }
            refused { sender.report(point) }
            val params = fields(sent.single())
            assertFalse(params.keys.any { it in setOf("st","et","cmt","final") })
        }
    }

    @Test fun invalidFirstAndProgressTargetsAreNeverPassedToTheFakeTransport() = runBlocking {
        val sent = mutableListOf<String>()
        val wrong = playback.replace("s.youtube.com","other.test")
        val invalid = HistorySender(id,{ tracking(first = wrong) },{ sent += it })
        refused { invalid.report(start) }
        refused { invalid.report(point) }
        assertTrue(sent.isEmpty())
        val swapped = HistorySender(id,{ tracking(next = progress.replace(id,"DemoVid_02-")) },{ sent += it })
        swapped.report(start)
        refused { swapped.report(point) }
        assertEquals("/api/stats/playback", URI(sent.single()).rawPath)
    }

    @Test fun missingDataOrFailedPlaybackWriteCannotBeRetriedOrFollowedByAPoint() = runBlocking {
        for (missing in listOf(true,false)) {
            var reads = 0
            var writes = 0
            val sender = HistorySender(id, { reads++; if (missing) null else tracking() },
                { writes++; throw IOException() })
            refused { sender.report(start) }
            refused { sender.report(start) }
            refused { sender.report(point) }
            assertEquals(1,reads)
            assertEquals(if (missing) 0 else 1,writes)
        }
    }

    @Test fun cancellationReachesTheOwnerWithoutStartingAnotherRequest() = runBlocking {
        var writes = 0
        val sender = HistorySender(id,{ tracking() },{ writes++; throw CancellationException() })
        val failure = runCatching { sender.report(start) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        refused { sender.report(point) }
        assertEquals(1,writes)
    }

    @Test fun serverFailureOnProgressDoesNotRecreatePlaybackOrRetryTheSamePoint() = runBlocking {
        val statuses = listOf(204,503,200)
        val requests = mutableListOf<String>()
        val sender = HistorySender(id,{ tracking() }, { url ->
            val status = statuses[requests.size]
            requests += url
            if (!historyAccepted(status)) throw IOException()
        })
        sender.report(start)
        assertTrue(runCatching { sender.report(point) }.exceptionOrNull() is IOException)
        sender.report(end)
        assertEquals(listOf("1.500","72.005","3.040"),requests.map { fields(it)["cmt"] })
        assertEquals(1,requests.map { fields(it)["cpn"] }.distinct().size)
    }
}
