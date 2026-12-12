package ru.oprawa.kinozal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.localization.DateWrapper
import org.schabi.newpipe.extractor.stream.ContentAvailability
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.time.Instant

class UpcomingBroadcastTest {
    private val id = "zY-ep8L9KGQ"
    private val start = Instant.parse("2035-03-19T10:00:00Z")
    private val seconds = start.epochSecond
    private val at = start.toEpochMilli()
    private val film = Film(id, "Анонс", "NASA")
    private val offline = """{"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE","liveStreamability":{
        "liveStreamabilityRenderer":{"offlineSlate":{"liveStreamOfflineSlateRenderer":{
        "scheduledStartTime":"$seconds"}}}}},"videoDetails":{"videoId":"$id","title":"Анонс","author":"NASA"}}"""

    private fun entry(type: StreamType = StreamType.VIDEO_STREAM) =
        StreamInfoItem(0, "https://www.youtube.com/watch?v=$id", film.title, type).apply {
            uploadDate = DateWrapper(start)
            duration = 120
        }

    @Test fun extractorRequiresExactTimeAndExplicitUpcomingStatus() {
        val item = entry()
        assertEquals(0L, item.catalogVideo()!!.scheduledAt)
        item.contentAvailability = ContentAvailability.UPCOMING
        val event = item.catalogVideo()!!
        assertTrue(event.scheduledAt == at && !event.live && !event.short && !event.replay)
        assertEquals(0L, event.length)
        assertEquals(0L, event.published)
        item.uploadDate = DateWrapper(start, true)
        assertNull(item.catalogVideo())
        item.uploadDate = null
        assertNull(item.catalogVideo())
        item.uploadDate = DateWrapper(start)
        item.contentAvailability = ContentAvailability.MEMBERSHIP
        assertNull(item.catalogVideo())
    }

    @Test fun liveTabRecognizesFinishedArchivesEvenAfterDvrProcessing() {
        val channel = ChannelCatalog(nasa.channel()!!, "", 0, emptyMap(), 0)
        fun row(item: StreamInfoItem) =
            channel.batch(ChannelSection.LIVE, listOf(item), null, emptyList()).items.single()
        assertFalse(entry().catalogVideo()!!.replay)
        assertTrue(row(entry()).replay)
        assertTrue(entry(StreamType.POST_LIVE_STREAM).catalogVideo()!!.replay)
        val now = row(entry(StreamType.LIVE_STREAM))
        assertTrue(now.live && !now.replay)
        val next = row(entry().apply { contentAvailability = ContentAvailability.UPCOMING })
        assertTrue(next.scheduledAt == at && !next.replay && !next.live)
    }

    @Test fun accountAndPublicSearchDistinguishScheduleFromResumeAndMalformedCards() {
        val rows = """
            {"videoRenderer":{"videoId":"$id","title":{"simpleText":"Анонс"},"lengthText":{"simpleText":"10:00"},
                "navigationEndpoint":{"watchEndpoint":{"videoId":"$id","startTimeSeconds":"300"}},
                "upcomingEventData":{"startTime":"$seconds"}}},
            {"videoRenderer":{"videoId":"s0000000001","title":{"simpleText":"Запись"},"isPostLiveDvr":true}},
            {"videoRenderer":{"videoId":"s0000000002","title":{"simpleText":"Видео"},
                "navigationEndpoint":{"watchEndpoint":{"videoId":"s0000000002","startTimeSeconds":"$seconds"}}}},
            {"videoRenderer":{"videoId":"s0000000003","title":{"simpleText":"Нет даты"},"upcomingEventData":{}}},
            {"videoRenderer":{"videoId":"s0000000004","title":{"simpleText":"Закрыто"},"isPlayable":false,
                "upcomingEventData":{"startTime":"$seconds"}}},
            {"videoRenderer":{"videoId":"s0000000005","title":{"simpleText":"Некорректная дата"},
                "upcomingEventData":{"startTime":"$at"}}}
        """
        val account = parseAccountCollection(JSONObject("""{"contents":{"gridRenderer":{"items":[$rows]}}}""")).items
        val search = parsePublicSearch(JSONObject("""{"twoColumnSearchResultsRenderer":{"primaryContents":{
            "sectionListRenderer":{"contents":[$rows]}}}}"""), false)
        for (page in listOf(account, search)) {
            assertEquals(listOf(id, "s0000000001", "s0000000002"), page.map { it.id })
            assertEquals(at, page.first().scheduledAt)
            assertEquals(0L, page.first().length)
            assertEquals(0L, page.first().remotePosition)
            assertTrue(page[1].replay)
            assertFalse(page[2].replay)
            assertEquals(0L, page[2].scheduledAt)
        }
    }

    @Test fun directIdMapsOnlyTheCurrentPlayerResponseAndClearsOnFailure() {
        val pending = assertThrows(UpcomingLive::class.java) {
            fetchBroadcast(id) { observeTubePlayer(offline, null) }
        }
        assertEquals(at, pending.at)
        val card = requireNotNull(pending.card)
        assertEquals("Анонс", card.title)
        assertEquals(id, card.id)
        assertFalse(temporaryTubeFailure(pending))
        assertFalse(tubeFailure(pending, 36).contains("Сеть"))
        observeTubePlayer(offline, null) // No observer left on this thread.
        fetchBroadcast(id) { observeTubePlayer(offline.replace(id, "s0000000002"), null) }
        val noDetails = JSONObject(offline).apply { remove("videoDetails") }.toString()
        fetchBroadcast(id) { observeTubePlayer(noDetails, null) }
        assertThrows(UpcomingLive::class.java) {
            fetchBroadcast(id) { observeTubePlayer(noDetails, """{"videoId":"$id"}""".toByteArray()) }
        }
    }

    @Test fun disconnectedLiveRestrictedOrEndedBroadcastIsNotAFutureStream() {
        val status = """{"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE"},"videoDetails":{"videoId":"$id"}}"""
        val ended = JSONObject(offline).put("microformat", JSONObject("""{"playerMicroformatRenderer":{
            "liveBroadcastDetails":{"endTimestamp":"2026-03-19T08:00:00-03:00"}}}""")).toString()
        val info = fetchBroadcast(id) {
            observeTubePlayer(status, null)
            observeTubePlayer(offline.replace("LIVE_STREAM_OFFLINE", "LOGIN_REQUIRED"), null)
            observeTubePlayer(offline.replace(seconds.toString(), "-1"), null)
            observeTubePlayer(ended, null)
        }
        assertTrue(info.isRecording(film, StreamType.VIDEO_STREAM))
        assertFalse(info.isRecording(film, StreamType.LIVE_STREAM))
        val next = fetchBroadcast(id) {}
        assertFalse(next.isRecording(film, StreamType.VIDEO_STREAM))
        assertTrue(next.isRecording(film.copy(live = true), StreamType.VIDEO_STREAM))
        assertTrue(next.isRecording(film, StreamType.POST_LIVE_STREAM))
    }

    @Test fun explicitUpcomingCanUseOffsetDateOrStayUndated() {
        val response = JSONObject("""{"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE"},
            "videoDetails":{"videoId":"$id","isUpcoming":true}}""")
        val unknown = assertThrows(UpcomingLive::class.java) { TubeBroadcast(id).inspect(response.toString(), null) }
        assertEquals(0L, unknown.at)
        assertNull(unknown.card)
        response.put("microformat", JSONObject("""{"playerMicroformatRenderer":{
            "liveBroadcastDetails":{"startTimestamp":"2035-03-19T13:00:00+03:00"}}}"""))
        val known = assertThrows(UpcomingLive::class.java) { TubeBroadcast(id).inspect(response.toString(), null) }
        assertEquals(at, known.at)
    }
}
