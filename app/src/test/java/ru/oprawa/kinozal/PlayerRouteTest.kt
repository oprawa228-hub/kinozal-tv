package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class PlayerRouteTest {
    @Test fun manifestIsConfinedToYouTubeHttpsMediaHosts() {
        assertTrue(tubeAddress("https://manifest.googlevideo.com/api/manifest/hls_playlist", true))
        assertTrue(tubeAddress("https://www.youtube.com/watch?v=abc"))
        for (link in listOf("https://www.youtube.com/watch", "https://evilgooglevideo.com/a",
            "https://googlevideo.com.attacker.invalid/a", "https://name@rr.googlevideo.com/a",
            "file:///data/example","http://rr.googlevideo.com","https://rr.googlevideo.com:8443/path")) {
            assertFalse(tubeAddress(link,true))
        }
    }

    private val posts = listOf(Film("3","Токио весной","Города"), Film("2","Ночь в Токио","Города"), Film("1","Париж весной","Города"))

    @Test fun withinChannelUsesEveryWordInAnyOrder() {
        assertEquals(listOf(posts[0]), filterChannelPosts("  ВесНОй   токио ",posts))
        assertTrue(filterChannelPosts("Города",posts).isEmpty())
    }

    @Test fun withinChannelKeepsChosenSort() {
        assertEquals(posts.reversed(),filterChannelPosts(" ",posts.reversed()))
        assertEquals(posts.take(2).reversed(),filterChannelPosts("Ток",posts.reversed()))
    }
}
