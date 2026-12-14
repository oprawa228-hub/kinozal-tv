package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class TabLessonTest {
    @Test fun oldAndNewRequestsRequireTheLessonPath() {
        assertTrue(lessonAction("ru.oprawa.kinozal.PLAY_TAB"))
        assertTrue(lessonAction("ru.oprawa.kinozal.PLAY_TAB_GUEST"))
        assertFalse(lessonAction("android.intent.action.VIEW"))
        assertFalse(lessonAction(null))
    }

    @Test fun lessonDoesNotOpenAnyLocalOrAccountHistory() {
        val isolated = Library.lesson()
        assertTrue(isolated.isolatedLesson)
        assertFalse(isolated.signedIn)
        assertFalse(isolated.hasLegacyProfiles)
        for (flag in listOf("record","resume","youtubeHistory","youtubeSearch")) {
            isolated.set(flag,true)
            assertFalse(isolated.flag(flag))
        }
        val film = checkNotNull(tabLesson(tabs, url, "Test", "Artist")).copy(length = 80000, remotePosition = 43000)
        assertFalse(canReportWatch(film,film.id,isolated.signedIn,isolated.flag("youtubeHistory")))
        isolated.watched(film)
        isolated.save(film,40000,80000)
        isolated.replace("feed.v3",listOf(film))
        assertNull(isolated.unfinished())
        assertEquals(0L, isolated.start(film))
        assertTrue(isolated.list("history").isEmpty())
        assertTrue(isolated.list("feed.v3").isEmpty())
        assertTrue(isolated.prefs.all.isEmpty())
    }

    @Test fun evenDirectPreferencesCannotRetainProgress() {
        val prefs = Library.lesson().prefs
        prefs.edit().putString("history","[1]").putLong("pos/test",12223L).apply()
        assertFalse(prefs.contains("history"))
        assertEquals(0L, prefs.getLong("pos/test",0L))
        assertTrue(Library.lesson().prefs.all.isEmpty())
    }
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
