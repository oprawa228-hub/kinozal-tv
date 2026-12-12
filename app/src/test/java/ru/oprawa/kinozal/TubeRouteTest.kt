package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ParsingException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class TubeRouteTest {
    private val playlist = "https://manifest.googlevideo.com/api/manifest/hls_playlist"
    private val clip = TubeAlternative("https://rr1.googlevideo.com/videoplayback?id=1",
        "https://rr1.googlevideo.com/videoplayback?id=2", 1080)
    private val tracks = listOf(clip,clip.copy(height=720),clip.copy(height=360))

    @Test fun noExtraLookupOnHealthyHls() {
        val pick = selectTubeTransport(false,TubeRoute.AUTO,0,{ playlist }) { error("eager extraction") }
        assertEquals(playlist,pick.hls)
        assertEquals(TubeRoute.ONLY_DIRECT,pick.recovery)
    }

    @Test fun missingOrBrokenPlaylistFallsBackImmediatelyWithLimit() {
        for (read in listOf<() -> String?>({ null },{ "" },{ "http://bad.example" },{ throw ParsingException("bad HLS") })) {
            val pick = selectTubeTransport(false,TubeRoute.AUTO,720,read) { tracks }
            assertEquals(720,pick.direct!!.height)
            assertNull(pick.recovery)
            assertEquals("PAIRED",pick.kind)
        }
    }

    @Test fun liveIgnoresDirectPreferenceAndNeverTouchesIndividualTracks() {
        val pick = selectTubeTransport(true,TubeRoute.PREFER_DIRECT,0,{playlist}) { error("live fallback") }
        assertEquals(playlist,pick.hls)
        assertNull(pick.recovery)
        assertThrows(NoTubeStream::class.java) {
            selectTubeTransport(true,TubeRoute.AUTO,0,{null}) { tracks }
        }
    }

    @Test fun onlyOneRecoveryInEitherDirection() {
        val direct = selectTubeTransport(false,TubeRoute.PREFER_DIRECT,0,{ playlist }) { tracks }
        assertEquals(clip,direct.direct)
        assertEquals(TubeRoute.ONLY_HLS,direct.recovery)
        val again = selectTubeTransport(false,direct.recovery!!,0,{ playlist }) { error("unnecessary") }
        assertNull(again.recovery)
        val fallback = selectTubeTransport(false,TubeRoute.ONLY_DIRECT,0,{ error("HLS loop") }) { tracks }
        assertNull(fallback.recovery)
        assertEquals(clip,fallback.direct)
    }

    @Test fun rejectUntrustedAudioAndKeepUsableHls() {
        val unsafe = listOf(clip.copy(audioUrl="https://attacker.example/file"))
        val result = selectTubeTransport(false,TubeRoute.PREFER_DIRECT,0,{ playlist }) { unsafe }
        assertEquals(playlist,result.hls)
        assertNull(result.recovery)
        assertThrows(NoTubeStream::class.java) {
            selectTubeTransport(false,TubeRoute.AUTO,0,{null}) { unsafe }
        }
    }

    @Test fun cancellationIsNotMissingHls() {
        assertThrows(CancellationException::class.java) {
            selectTubeTransport(false,TubeRoute.AUTO,0,{ throw CancellationException() }) { tracks }
        }
    }

    @Test fun typedErrorsPreserveNetworkMeaningAndDoNotDiscloseDetails() {
        val secret = "PRIVATE-VALUE"
        assertTrue(tubeFailure(IllegalStateException(NoSuchMethodError(secret)),30).contains("API 30"))
        assertTrue(tubeFailure(UnknownHostException(secret),26).contains("DNS"))
        assertTrue(tubeFailure(SSLHandshakeException(secret),26).contains("TLS"))
        assertTrue(tubeFailure(TubeHttpError(429),36).contains("429"))
        assertFalse(tubeFailure(ParsingException(secret),36).contains(secret))
        assertTrue(temporaryTubeFailure(IOException(SocketTimeoutException())))
        assertFalse(temporaryTubeFailure(TubeHttpError(403)))
        assertFalse(temporaryTubeFailure(NoTubeStream()))
    }
}
