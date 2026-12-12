package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class PosterLoaderTest {
    private val id = "h0aG5Ki6tbg"
    private val path = "https://i.ytimg.com/vi/$id/"
    private val movie = Film(id, "Видео", "Автор", thumb = path + "hqdefault.jpg")
    private val request = PosterRequest(path + "maxresdefault.jpg", movie.thumb, true)

    @Test fun videoSizesSearchAndPlaylistShareOneValidatedImageKey() {
        assertEquals(request, posterRequest(movie))
        assertEquals(request, posterRequest(movie.copy(thumb = "")))
        assertEquals(request, posterRequest(movie.copy(thumb = "https://example.net/$id")))
        assertEquals(request, posterRequest(movie.copy(id = "PLBCF2DAC6FFB574DE", kind = Kind.PLAYLIST)))
        assertEquals(request, posterRequest(movie.copy(short = true)))
        assertEquals(path + "oardefault.jpg", posterRequest(movie.copy(short = true,
            thumb = path + "oardefault.jpg"))?.fallback)
    }

    @Test fun preservesRealAvatarsAndDoesNotUseForeignHosts() {
        val avatar = "https://yt3.ggpht.com/image"
        val owner = Film("UCLA_DiR1FfKNvjuUpBHmylQ", "NASA", "NASA", kind = Kind.CHANNEL, thumb = avatar)
        assertEquals(PosterRequest(avatar), posterRequest(owner))
        for (invalid in listOf("https://i.ytimg.com.example.org/test", "http://i.ytimg.com/thumb",
            "https://user@yt3.ggpht.com/image", "https://i.ytimg.com:81/image", "file:///data/example")) {
            assertNull(posterRequest(owner.copy(thumb = invalid)))
        }
        assertNull(posterRequest(movie.copy(id = "../other", thumb = "")))
    }

    @Test fun tinyYouTubeTilesAreRejectedButAvatarsAndVerticalShortsRemainValid() {
        assertNull(posterSample(120,90,true,true))
        assertNull(posterSample(120,90,true,false))
        assertEquals(1,posterSample(90,90,false,false))
        assertEquals(1,posterSample(360,640,true,false))
        assertEquals(1,posterSample(480,360,true,false))
        assertNull(posterSample(-1,720,true,true))
        assertNull(posterSample(8000,8000,false,true))
        assertNull(posterSample(Int.MAX_VALUE,Int.MAX_VALUE,true,true))
    }

    @Test fun cardsAndFullCoversHaveDifferentBoundedDecodeBudgets() {
        assertEquals(2,posterSample(1280,720,true,false))
        assertEquals(1,posterSample(1280,720,true,true))
        assertEquals(1,posterSample(1920,1080,true,true))
        assertEquals(4,posterSample(3840,2160,true,false))
        assertEquals(2,posterSample(3840,2160,true,true))
    }

    @Test fun successfulFullCoverCostsOneRequestAndMissingCoverOnlyOneBackup() = runBlocking {
        val calls = mutableListOf<String>()
        val first = posterChoice(request, { calls.add(it); it }, { fail() })
        assertEquals(request.primary, first)
        assertEquals(listOf(request.primary), calls)
        calls.clear()
        val second = posterChoice(request, { calls.add(it); it.takeUnless { url -> url == request.primary } }, { fail() })
        assertEquals(request.fallback, second)
        assertEquals(listOf(request.primary,request.fallback), calls)
    }

    @Test fun aSlowFullSizeRequestCanReplaceAnEarlyBackup() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val shown = mutableListOf<String>()
        val result = withTimeout(3000) {
            posterChoice(request, { url ->
                if (url == request.primary) gate.await()
                url
            }, { shown.add(it); gate.complete(Unit) }, waitMs = 0)
        }
        assertEquals(listOf(request.fallback), shown)
        assertEquals(request.primary, result)
    }

    @Test fun callerCancellationDoesNotStartFallback() {
        val calls = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                posterChoice<String>(request, { calls.add(it); throw CancellationException() }, { fail() })
            }
        }
        assertEquals(listOf(request.primary),calls)
    }
}
