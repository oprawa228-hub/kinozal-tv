package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class LiveTransitionTest {
    private val id = "s0000000001"
    private val live = Film(id, "Трансляция", "Канал", live = true)
    private val replay = live.copy(live = false,replay = true,length = 82_000)
    private val scheduled = live.copy(live = false,scheduledAt = 1_800_000_000_000L)
    private val offline = """{"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE"},"videoDetails":{"videoId":"$id"}}"""
    private val final = """{"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE"},"videoDetails":{"videoId":"$id"},
        "microformat":{"playerMicroformatRenderer":{"liveBroadcastDetails":{
        "startTimestamp":"2021-03-19T10:00:00Z","endTimestamp":"2021-03-19T11:00:00Z"}}}}"""
    private val hls = "https://manifest.googlevideo.com/list.m3u8"
    private fun playback(card: Film) = TubePlayback(card,TubeTransport(hls,null,null),emptyList(),null,emptyList())

    @Test fun oneEventCanStartEndAndOfferAnArchiveWithoutAutoplay() = runBlocking {
        val intent = BroadcastIntent.initial(scheduled)
        assertEquals(BroadcastIntent.LIVE,intent)
        assertNull(broadcastOffer(id,intent,live))
        assertSame(LiveSource.Finished,renewLive(id) { playback(replay) })
        val option = checkNotNull(broadcastOffer(id,BroadcastIntent.CHECK_ARCHIVE,replay))
        assertSame(BroadcastOffer.RECORDING,option)
        assertNull(broadcastOffer(id,option.intent,replay))
    }

    @Test fun aTimerOrStaleCardCannotAutoStartTheWrongType() {
        assertSame(BroadcastOffer.RECORDING,broadcastOffer(id,BroadcastIntent.initial(scheduled),replay))
        assertSame(BroadcastOffer.RECORDING,broadcastOffer(id,BroadcastIntent.initial(live),replay))
        assertSame(BroadcastOffer.ON_AIR,broadcastOffer(id,BroadcastIntent.initial(replay),live))
        val resumed = checkNotNull(broadcastOffer(id,BroadcastIntent.CHECK_ARCHIVE,live))
        assertSame(BroadcastOffer.ON_AIR,resumed)
        assertNull(broadcastOffer(id,resumed.intent,live))
        assertNull(broadcastOffer(id,BroadcastIntent.OPEN,replay))
        assertNull(broadcastOffer(id,BroadcastIntent.initial(replay),replay))
    }

    @Test fun archiveChecksRejectForeignOrNonPlayableRows() {
        for (row in listOf(replay.copy(id = "s0000000002"), replay.copy(youtube = false),
            scheduled, replay.copy(kind = Kind.CHANNEL))) {
            assertThrows(IOException::class.java) { broadcastOffer(id,BroadcastIntent.CHECK_ARCHIVE,row) }
        }
    }

    @Test fun confirmedOfflineAndNotPlayableIsAnEndEvenWithoutAnArchive() = runBlocking {
        val ended = assertThrows(BroadcastEnded::class.java) {
            fetchBroadcast(id) {
                observeTubePlayer(final,null)
                throw ContentNotAvailableException("not yet")
            }
        }
        assertSame(LiveSource.Finished,renewLive(id) { throw ended })
        assertSame(LiveSource.Unavailable,renewLive("s0000000002") { throw ended })
        assertTrue(archiveUnavailable(ended,id,BroadcastIntent.LIVE))
        assertFalse(archiveUnavailable(ended,"s0000000002",BroadcastIntent.CHECK_ARCHIVE))
    }

    @Test fun aBlankOfflineSlateOrBadTimestampDoesNotEndALiveStream() {
        for (response in listOf(offline,final.replace(id,"s0000000002"),final.replace("11:00","09:00"),
            final.replace("2021-03-19T11","2098-03-19T11"),final.replace("LIVE_STREAM_OFFLINE","LOGIN_REQUIRED"))) {
            val info = fetchBroadcast(id) { observeTubePlayer(response,null) }
            assertFalse(info.endedOffline)
        }
        val info = fetchBroadcast(id) {
            observeTubePlayer(final,null)
            observeTubePlayer("""{"videoDetails":{"videoId":"$id","isLive":true}}""",null)
            observeTubePlayer(final,null)
        }
        assertFalse(info.endedOffline)
        assertFalse(info.replay)
    }

    @Test fun preserveRestrictionsAndNetworkFailuresEvenAfterAnOfflineSignal() {
        val errors = listOf(PrivateContentException("private"),SocketTimeoutException(),
            ContentNotAvailableException("wrapped",TubeHttpError(403)),
            TubeHttpError(403),CancellationException())
        for (error in errors) {
            val thrown = runCatching {
                fetchBroadcast(id) {
                    observeTubePlayer(final,null)
                    throw error
                }
            }.exceptionOrNull()
            assertSame(error,thrown)
            assertFalse(archiveUnavailable(error,id,BroadcastIntent.CHECK_ARCHIVE))
        }
        assertTrue(archiveUnavailable(NoTubeStream(),id,BroadcastIntent.CHECK_ARCHIVE))
        assertFalse(archiveUnavailable(NoTubeStream(),id,BroadcastIntent.LIVE))
    }

    @Test fun archiveCanBeReadyEvenIfTheUserMissedTheEntireStream() {
        val fetched = fetchBroadcast(id) {}
        assertTrue(fetched.isRecording(scheduled,StreamType.VIDEO_STREAM))
        assertFalse(fetched.isRecording(scheduled,StreamType.LIVE_STREAM))
    }

    @Test fun boundedReconnectWhileWaitingThenManualRetry() {
        assertEquals(1,waitingRetry(UnknownHostException(),0))
        assertEquals(2,waitingRetry(null,1))
        assertEquals(3,waitingRetry(TubeHttpError(503),2))
        assertNull(waitingRetry(SocketTimeoutException(),3))
        for (error in listOf(PrivateContentException("private"), TubeHttpError(403), TubeHttpError(429),
            CancellationException(), BroadcastEnded(id))) assertNull(waitingRetry(error,0))
        assertEquals(listOf(10_000L,30_000L,60_000L),(1..3).map { nextBroadcastCheck(0,0,it) })
        assertEquals(120_000L,nextBroadcastCheck(600_000,0,0))
    }

    @Test fun scheduledStartCanBrieflyLackHlsOnlyAfterThePlayerConfirmedWaiting() {
        val missing = assertThrows(NoTubeStream::class.java) {
            selectTubeTransport(true,TubeRoute.AUTO,0,{ null },{ error("No live fallback to direct VOD") })
        }
        assertNull(waitingRetry(missing,0,confirmedWait = false))
        assertFalse(temporaryTubeFailure(missing))
        val first = checkNotNull(waitingRetry(missing,0,confirmedWait = true))
        val second = checkNotNull(waitingRetry(UnknownHostException(),first,confirmedWait = true))
        val third = checkNotNull(waitingRetry(missing,second,confirmedWait = true))
        assertEquals(listOf(10_000L,30_000L,60_000L),listOf(first,second,third).map { nextBroadcastCheck(0,0,it) })
        assertNull(waitingRetry(missing,third,confirmedWait = true))
        assertNull(broadcastOffer(id,BroadcastIntent.LIVE,live))
    }

    @Test fun confirmedWaitNeverExtendsToAnAccessDenialOrEnd() {
        for (error in listOf(PrivateContentException("private"),ContentNotAvailableException("removed"),
            ContentNotAvailableException("blocked",SocketTimeoutException()), TubeHttpError(401),
            TubeHttpError(403), TubeHttpError(404), TubeHttpError(429), CancellationException(),
            BroadcastEnded(id),IOException(NoTubeStream()),NoTubeStream().initCause(TubeHttpError(403)))) {
            assertNull(waitingRetry(error,0,confirmedWait = true))
        }
    }
}
