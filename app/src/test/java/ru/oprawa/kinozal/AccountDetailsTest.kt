package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AccountDetailsTest {
    private val selected = JSONObject("""{
      "accountName":{"runs":[{"text":"Тестовый "},{"text":"канал"}]},
      "channelHandle":{"simpleText":"@example"},
      "accountPhoto":{"thumbnails":[
        {"url":"//yt3.ggpht.com/example","width":88},
        {"url":"https://ggpht.com.invalid/pic","width":256}
      ]},"isSelected":true
    }""")
    private fun menu() = JSONObject().put("header", JSONObject().put("activeAccountHeaderRenderer", selected))
    private fun history(text: String) = JSONObject().put("historySuggestionRenderer",
        JSONObject().put("suggestion", JSONObject().put("simpleText", text)))
    private fun page(vararg rows: JSONObject) = JSONObject().put("contents", JSONArray(rows.toList()))

    @Test fun activeHeaderContainsOnlyPublicDisplayFields() {
        val result = parseAccountIdentity(menu())!!
        assertEquals(AccountIdentity("Тестовый канал", "@example", "https://yt3.ggpht.com/example"), result)
        assertFalse(result.toString().contains("Тестовый"))
        assertFalse(result.toString().contains("@example"))
        assertFalse(result.toString().contains("ggpht"))
    }

    @Test fun picksOnlyExplicitlySelectedChannelAndNeverUsesEmail() {
        val other = JSONObject("""{"accountItem":{"accountName":"Другой","isSelected":false}}""")
        assertNull(parseAccountIdentity(page(other)))
        val rows = page(other, JSONObject().put("accountItem", selected))
        assertEquals("@example", parseAccountIdentity(rows)!!.handle)
        assertNull(parseAccountIdentity(JSONObject("""{"activeAccountHeaderRenderer":{"email":"private@example.invalid"}}""")))
        assertNull(parseAccountIdentity(JSONObject("""{"accountItem":{"accountName":"private@example.invalid","isSelected":true}}""")))
    }

    @Test fun avatarRequiresTrustedHttpsWithoutUserInfo() {
        for (link in listOf("http://yt3.ggpht.com/pic", "https://u@yt3.ggpht.com/pic", "file:///avatar",
            "https://evil.invalid/avatar", "https://yt3.ggpht.com:8080/a")) {
            selected.put("accountPhoto", JSONObject().put("thumbnails",
                JSONArray().put(JSONObject().put("url", link))))
            assertEquals("", parseAccountIdentity(menu())!!.avatar)
        }
    }

    @Test fun historyDropsPublicSuggestionsRelatedQueriesAndVideoTitles() {
        val input = page(
            JSONObject("""{"videoRenderer":{"title":{"simpleText":"Просмотрено"}}}"""),
            JSONObject("""{"searchSuggestionRenderer":{"suggestion":"Популярное"}}"""),
            JSONObject("""{"navigationEndpoint":{"searchEndpoint":{"query":"Случайный запрос"}}}"""),
            history("  Леса "), history("леса"), history(" "),
            JSONObject("""{"historySuggestionRenderer":{"navigationEndpoint":{"searchEndpoint":{"query":"Тайга"}}}}"""),
            JSONObject("""{"historySuggestionRenderer":{"endpoint":{"searchEndpoint":{"query":"Поле"}}}}"""),
            JSONObject("""{"searchSuggestionRenderer":{"fromHistory":true,"suggestion":{"runs":[{"text":"Лужайки"}]}}}""")
        )
        assertEquals(listOf("Леса","Тайга","Поле","Лужайки"), parseAccountSearches(input))
    }

    @Test fun invalidDisplayTextAndUnboundedResponsesAreRejectedOrCapped() {
        val input = page(history("\u202Eобман"), history("a".repeat(513)), history("a\nb"))
        assertTrue(parseAccountSearches(input).isEmpty())
        val many = page(*(1..90).map { history("Поиск $it") }.toTypedArray())
        assertEquals((1..30).map { "Поиск $it" }, parseAccountSearches(many))
    }

    @Test fun signedOutResponseCannotSupplyHistoryOrName() {
        val out = JSONObject("""{"mainAppWebResponseContext":{"loggedOut":true}}""")
        assertNull(parseAccountIdentity(menu().put("responseContext", out)))
        assertTrue(parseAccountSearches(page(history("Фраза")).put("responseContext", out)).isEmpty())
    }

    @Test fun accountRequestsStopAfterFindingAnActiveChannel() = runBlocking {
        val calls = mutableListOf<String>()
        val identity = loadAccountIdentity({ path, body ->
            assertEquals(0, body.length())
            calls.add(path)
            if (path == "account/account_menu") throw IOException()
            page(JSONObject().put("accountItem", selected))
        }, { _, _ -> error("Unexpected fallback") })
        assertEquals("@example", identity?.handle)
        assertEquals(listOf("account/account_menu", "account/accounts_list"), calls)
    }

    @Test fun webFallbackUsesAccountMenuOnly() = runBlocking {
        val result = loadAccountIdentity({ _, _ -> JSONObject() }, { path, _ ->
            assertEquals("account/account_menu", path)
            menu()
        })
        assertEquals("Тестовый канал", result?.name)
    }

    @Test fun followsOnlyServiceAdvertisedSearchHistoryParams() = runBlocking {
        val calls = mutableListOf<String>()
        val result = loadAccountSearches({ path, body ->
            assertEquals("browse", path)
            assertEquals("FEhistory", body.getString("browseId"))
            calls.add(body.optString("params", ""))
            if (!body.has("params")) JSONObject("""{
              "tabRenderer":{"title":"История поиска","endpoint":{
                "browseEndpoint":{"browseId":"FEhistory","params":"opaque"}
              }}
            }""") else page(history("Недавнее"))
        }, { _, _ -> error("Unexpected web request") })
        assertEquals(listOf("", "opaque"), calls)
        assertEquals(listOf("Недавнее"), result)
    }

    @Test fun unrelatedTabsAndOrdinaryVideosAreNeverSearchHistory() = runBlocking {
        var calls = 0
        val result = loadAccountSearches({ path, body ->
            calls++
            assertEquals("browse", path)
            assertEquals("FEhistory", body.getString("browseId"))
            JSONObject("""{"tabRenderer":{"title":"Search history","endpoint":{
                "browseEndpoint":{"browseId":"FEwhat_to_watch","params":"unrelated"}
            }}}""")
        }, { path, body ->
            calls++
            assertEquals("browse", path)
            assertEquals(1, body.length())
            JSONObject("""{"videoRenderer":{"title":"Не запрос"}}""")
        })
        assertEquals(2, calls)
        assertTrue(result.isEmpty())
    }

    @Test fun cancellationDoesNotStartWebRequests() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                loadAccountSearches({ _, _ -> throw CancellationException() },
                    { _, _ -> error("Unexpected fallback") })
            }
        }
    }
}
