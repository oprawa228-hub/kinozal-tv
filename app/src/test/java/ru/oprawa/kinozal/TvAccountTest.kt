package ru.oprawa.kinozal

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TvAccountTest {
    @Test fun neverSendLoginToAnArbitraryTargetOrIncludeCredentialsInUrls() {
        val path = "https://www.youtube.com/o/oauth2/token"
        assertTrue(tvLoginAddress(path,true))
        assertTrue(tvLoginAddress("https://www.youtube.com/tv",false))
        assertTrue(tvLoginAddress("https://www.youtube.com/s/tv/scripts/tv.js",false))
        for(url in listOf(path + "?private", path + "#fragment", path.replace("https","http"),
            path.replace(".com",".com.evil.test"),path.replace(".com",".com:8443"),
            path.replace("www","evil.test@www"),path.replace("token","../token"),
            path.replace("token","%74oken"),"https://www.youtube.com/s/tv.js")) {
            assertFalse(tvLoginAddress(url,true))
        }
        assertFalse(tvLoginAddress(path,false))
    }

    private fun challenge(site: String) = JSONObject().put("address",site).put("code","EXAMPLE CODE")
        .put("seconds",1800)
    @Test fun activationMustBeARealFirstPartyUrlAndIsRedacted() {
        val ok = challenge("https://www.google.com/device")
        val code = checkedCode(ok,710)
        assertEquals(1800710L,code.expiresAtMs)
        assertFalse(code.toString().contains("EXAMPLE"))
        for(address in listOf("https://google.com/device?redirect=1","https://www.google.com.example.com/device",
            "https://youtube.com@evil.test/activate","intent://www.google.com/device","https://google.com/url")) {
            assertThrows(LoginFailure::class.java) { checkedCode(challenge(address),0) }
        }
        assertThrows(LoginFailure::class.java) { checkedCode(ok.put("seconds",-1),0) }
        assertThrows(LoginFailure::class.java) { checkedCode(ok.put("seconds",1200).put("code","example?"),0) }
    }
    @Test fun personalKeysNeverFallBackToSavedVideos() {
        assertEquals(AccountFeed.HOME,personalShelf("HOME"))
        assertEquals(AccountFeed.SUBSCRIPTIONS,personalShelf("subs/all"))
        assertEquals(AccountFeed.HISTORY,personalShelf("history"))
        assertEquals(AccountFeed.LATER,personalShelf("later"))
        assertEquals(AccountFeed.LIKED,personalShelf("liked"))
        assertEquals(AccountFeed.PLAYLISTS,personalShelf("playlists"))
        assertNull(personalShelf("saved"))
        assertNull(personalShelf("subs/test-channel"))
        assertEquals("TVHTML5",accountBody(JSONObject()).getJSONObject("context").getJSONObject("client").getString("clientName"))
    }
    @Test fun pagesSkipEmptyAndStopDuplicateCursors() = runBlocking {
        var requests = 0
        val page = nextAccountPage(null) {
            requests++
            if(it == null) AccountPage(emptyList(),"first") else AccountPage(listOf(beast),"first")
        }
        assertEquals(2, requests)
        assertEquals(beast,page.items.single())
        assertNull(page.next)
        val empty = nextAccountPage(null) { AccountPage(emptyList(), if(it=="x") "y" else "x") }
        assertTrue(empty.items.isEmpty())
        assertNull(empty.next)
    }
    @Test fun signedInHeroOnlyUsesRealRecommendations() {
        assertNull(accountHero(emptyList()))
        assertNull(accountHero(listOf(beast.copy(short=true), nasa.copy(kind=Kind.CHANNEL))))
        assertEquals(google,accountHero(listOf(beast.copy(short=true),google,nasa)))
    }

    @Test fun shortHomePagesStillReachTheWall() = runBlocking {
        val page = nextAccountPage(null,home=true) {
            when(it) {
                null -> AccountPage(listOf(google,lofi.copy(short=true)),"second")
                "second" -> AccountPage(listOf(google),"third")
                else -> AccountPage(listOf(beast),"fourth")
            }
        }
        assertEquals(listOf(google,beast),page.items)
        assertEquals("fourth",page.next)
    }

    @Test fun emptyOrFinalFeedDoesNotResurrectDeletedItems() {
        val cache = listOf(google,beast)
        assertTrue(retainSelection(beast.key,cache,AccountPage(listOf(google),"page2")))
        assertFalse(retainSelection(beast.key,cache,AccountPage(listOf(google))))
        assertFalse(retainSelection(beast.key,cache,AccountPage(emptyList())))
    }
}
