package ru.oprawa.kinozal

import androidx.media3.common.PlaybackException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class LiveRecoveryTest {
    @Test fun missingWindowQueuesOneImmediateEdgeSeekAfterTheErrorCallback() {
        val s = LiveRecovery(true)
        val attempt = checkNotNull(s.fail(LiveProblem.WINDOW,200))
        assertEquals(1,attempt.number)
        assertEquals(LiveAction.EDGE,attempt.action)
        assertSame(attempt,s.fail(LiveProblem.WINDOW,201))
        assertSame(attempt,s.take(201,true))
        assertNull(s.take(202,true))
    }

    @Test fun noActionWhilePausedOrOffscreenAndNoStallTimeAccumulatesThere() {
        val s = LiveRecovery(true)
        assertFalse(s.stalled(0,0,true,true))
        assertFalse(s.stalled(14000,0,false,true))
        assertFalse(s.stalled(90000,0,true,true))
        assertFalse(s.stalled(104999,0,true,true))
        val retry = s.fail(LiveProblem.WINDOW,105000)
        assertNull(s.take(205000,false))
        assertSame(retry,s.take(205001,true))
    }

    @Test fun stuckLoadingAndFrozenMediaClockBothTriggerButMovementResetsTheTimer() {
        for (buffering in listOf(false,true)) {
            val s = LiveRecovery(true)
            assertFalse(s.stalled(200,1200,true,buffering))
            assertFalse(s.stalled(15199,1200,true,buffering))
            assertTrue(s.stalled(15200,1200,true,buffering))
            assertFalse(s.stalled(15300,1500,true,false))
            assertFalse(s.stalled(15400,1500,true,buffering))
            assertFalse(s.stalled(30000,1500,true,buffering))
        }
    }

    @Test fun networkFailuresAndFailedRenewalsShareABoundedBudget() {
        val s = LiveRecovery(true)
        s.fail(LiveProblem.NETWORK,0)
        assertNull(s.take(999,true))
        assertEquals(LiveAction.EDGE,s.take(1000,true)?.action)
        s.fail(LiveProblem.STALLED,16000)
        assertNull(s.take(17999,true))
        assertEquals(LiveAction.REFRESH,s.take(18000,true)?.action)
        s.fail(LiveProblem.NETWORK,20000)
        assertNull(s.take(24999,true))
        assertEquals(LiveAction.REFRESH,s.take(25000,true)?.action)
        assertNull(s.fail(LiveProblem.NETWORK,26000))
        assertTrue(s.terminal)
        assertNull(s.take(100000,true))
        assertNull(s.fail(LiveProblem.WINDOW,100001))
        s.manualRetry()
        assertFalse(s.terminal)
        assertEquals(1,s.fail(LiveProblem.EXPIRED,100002)?.number)
    }

    @Test fun briefPlaybackDoesNotResetAttemptsButOneHealthyMinuteDoes() {
        val s = LiveRecovery(true)
        s.fail(LiveProblem.EXPIRED,0)
        assertEquals(LiveAction.REFRESH,s.take(0,true)?.action)
        for (t in 1L..50001 step 1000) assertFalse(s.stalled(t,t,true,false))
        assertEquals(2,s.fail(LiveProblem.NETWORK,50002)?.number)
        assertNotNull(s.take(52002,true))
        for (t in 53000L..115000 step 1000) assertFalse(s.stalled(t,t,true,false))
        assertEquals(1,s.fail(LiveProblem.NETWORK,115001)?.number)
    }

    @Test fun finishedUnavailableAndClosedStreamsNeverReconnectAutomatically() {
        val s = LiveRecovery(true)
        s.fail(LiveProblem.NETWORK,0)
        s.finish()
        assertNull(s.take(99999,true))
        assertNull(s.fail(LiveProblem.WINDOW,100000))
        assertFalse(s.stalled(100001,0,true,true))
        assertFalse(s.stalled(130001,0,true,true))
        val denied = LiveRecovery(true)
        assertNull(denied.fail(LiveProblem.UNAVAILABLE,0))
        assertTrue(denied.terminal)
        val standalone = LiveRecovery(false)
        assertNull(standalone.fail(LiveProblem.EXPIRED,0))
        assertTrue(standalone.terminal)
    }

    @Test fun transientAndExpiredUrlsAreDistinctFromTerminalResponsesAndDecoderErrors() {
        val http = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        for (status in listOf(403,404,410)) assertEquals(LiveProblem.EXPIRED,liveProblem(http,status))
        for (status in listOf(408,500,502,503,504)) assertEquals(LiveProblem.NETWORK,liveProblem(http,status))
        for (status in listOf(400,401,429,451)) assertEquals(LiveProblem.UNAVAILABLE,liveProblem(http,status))
        assertEquals(LiveProblem.WINDOW,liveProblem(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,null))
        assertEquals(LiveProblem.NETWORK,liveProblem(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,null))
        assertEquals(LiveProblem.UNAVAILABLE,liveProblem(PlaybackException.ERROR_CODE_DECODING_FAILED,null))
    }

    @Test fun aFreshSourceMustBeLiveFromTheSameVideoAndTrustedHost() {
        val hls = "https://manifest.googlevideo.com/list.m3u8"
        assertTrue(liveSource("a","a",true,hls) is LiveSource.Updated)
        assertSame(LiveSource.Finished,liveSource("a","a",false,null))
        assertSame(LiveSource.Unavailable,liveSource("a","b",false,hls))
        assertSame(LiveSource.Unavailable,liveSource("a","b",true,hls))
        for (url in listOf(null,"https://other.example/test","http://manifest.googlevideo.com/test",
            "https://fake.googlevideo.com.example/test","https://user@manifest.googlevideo.com/test"))
            assertSame(LiveSource.Unavailable,liveSource("a","a",true,url))
    }

    @Test fun resolverTimeoutAndDnsAreRetryableButCancellationPropagates() = runBlocking {
        assertSame(LiveSource.Temporary,renewLive("a") { throw SocketTimeoutException() })
        assertSame(LiveSource.Temporary,renewLive("a") { throw UnknownHostException() })
        assertSame(LiveSource.Temporary,renewLive("a") { throw TubeHttpError(503) })
        assertSame(LiveSource.Unavailable,renewLive("a") { throw TubeHttpError(403) })
        assertSame(LiveSource.Unavailable,renewLive("a") { throw NoTubeStream() })
        val cancelled = runCatching { renewLive("a") { throw CancellationException() } }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }
}
