package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class TabLessonTest {
    private val id = "FWWppuONlsU"
    private val url = "https://www.youtube.com/watch?v=$id"
    private val tabs = "tv.oprawa.tabs"

    @Test fun opensTheSelectedVideoWithItsOwnCover() {
        val video = checkNotNull(tabLesson(tabs, url, " Muse\nHysteria ", "Studio"))
        assertEquals(id, video.id)
        assertTrue(video.youtube)
        assertEquals(Kind.VIDEO, video.kind)
        assertEquals("Muse Hysteria", video.title)
        assertEquals("Studio", video.author)
        assertEquals("https://i.ytimg.com/vi/$id/hqdefault.jpg", video.thumb)
        assertTrue(video.stream.isEmpty())
    }

    @Test fun requiresTheCallingApp() {
        for (caller in listOf(null, "", "tv.oprawa.tabs.example", "other"))
            assertNull(tabLesson(caller, url, "title", null))
        assertNotNull(tabLesson("$tabs.dev", url, null, null))
    }

    @Test fun acceptsOnlyTheSingleVideoContract() {
        for (address in listOf(null, "", id, "$url&list=PL123", "$url#t=3", url.dropLast(1),
            url.replace("https:", "http:"), url.replace(".com", ".com.example"),
            url.replace(id, "invalid?123"), url.replace("watch", "redirect")))
            assertNull(tabLesson(tabs, address, "title", "author"))
    }

    @Test fun labelsAreOptionalAndBounded() {
        assertEquals("YouTube · $id", tabLesson(tabs, url, "  ", null)?.title)
        assertEquals(180, tabLesson(tabs, url, "a".repeat(300), null)?.title?.length)
    }
}
