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

    @Test fun historyAcceptsOnlyMarkedModernCommandsAndIgnoresErrors() {
        val entry = JSONObject("""{"searchSuggestionViewModel":{"fromHistory":true,
            "rendererContext":{"commandContext":{"onTap":{"innertubeCommand":{
              "searchEndpoint":{"query":"Северное сияние"}}}}}}}""")
        val other = JSONObject("""{"searchSuggestionViewModel":{"searchQuery":"Подсказка"}}""")
        val denied = JSONObject("""{"searchHistoryItemViewModel":{"isHistory":false,"query":"Нет"}}""")
        val response = page(entry,other,denied)
        assertEquals(listOf("Северное сияние"),parseAccountSearches(response))
        assertTrue(parseAccountSearches(response.put("error",JSONObject())).isEmpty())
    }

    @Test fun webSearchHistoryRequiresTheSameProfileAndOnlyChecksOnce() = runBlocking {
        var verified = 0
        val empty = channelSearches({ 1L },{ _,_ -> JSONObject() },{ _,_ -> error("Другой канал") }) { false }
        assertTrue(empty.isEmpty())
        val queries = channelSearches({ 1L },{ _,_ -> JSONObject() },{ _,body ->
            if(body.has("params")) page(history("Недавнее"))
            else page(JSONObject("""{"expandableTabRenderer":{"title":"История поиска",
                "onSelectCommand":{"innertubeCommand":{"browseEndpoint":{"browseId":"FEhistory","params":"q"}}}}}"""))
        }) { verified++; true }
        assertEquals(listOf("Недавнее"),queries)
        assertEquals(1,verified)
    }

    @Test fun latePersonalSearchHistoryIsDroppedWhenProfileChanges() {
        var version = 0L
        assertThrows(CancellationException::class.java) {
            runBlocking {
                channelSearches({ version },{ _,_ -> version++; page(history("Другой канал")) },
                    { _,_ -> error("Unexpected request") }) { error("Unexpected check") }
            }
        }
    }

    private val pageId = "1" + "2".repeat(20)
    private fun channel(handle: String, id: String? = null, active: Boolean = false): JSONObject {
        val tokens = JSONArray().put(JSONObject("""{"accountStateToken":{"hasChannel":true}}"""))
        if (id != null) tokens.put(JSONObject().put("pageIdToken", JSONObject().put("pageId", id)))
        return JSONObject().put("accountName", "Одинаковое имя").put("channelHandle", handle)
            .put("hasChannel", true).put("isSelected", active)
            .put("serviceEndpoint", JSONObject().put("selectActiveIdentityEndpoint",
                JSONObject().put("supportedTokens", tokens)))
    }

    private fun profiles(vararg channels: JSONObject): JSONObject {
        val items = channels.map { JSONObject().put("accountItem", it) }
        val section = JSONObject().put("accountItemSectionRenderer", page(*items.toTypedArray()))
        return page(JSONObject().put("accountSectionListRenderer", page(section)))
    }

    @Test fun listRequestsAskForOwnerAndBrandChannelsOnly() = runBlocking {
        val result = loadAccountProfiles({ path, body ->
            assertEquals("account/accounts_list", path)
            val mask = body.getJSONObject("accountReadMask")
            assertTrue(mask.getBoolean("returnOwner"))
            assertTrue(mask.getBoolean("returnBrandAccounts"))
            assertFalse(mask.getBoolean("returnPersonaAccounts"))
            profiles(channel("@brand", pageId), channel("@owner", active = true))
        }, { _, _ -> error("Unexpected second request") })
        assertEquals(listOf(pageId, null), result.map { it.pageId })
        assertEquals("@owner", result.single { it.selected }.identity.handle)
        assertFalse(result.toString().contains(pageId))
        assertFalse(result.toString().contains("@owner"))
    }

    @Test fun confirmationRequiresSelectedChannelRegardlessOfOrderOrDisplayName() {
        val initial = parseAccountProfiles(profiles(channel("@owner", active = true), channel("@brand", pageId)))
        val target = initial.last()
        assertFalse(initial.confirmsProfile(target))
        val switched = parseAccountProfiles(profiles(channel("@brand", pageId, active = true), channel("@owner")))
        assertTrue(switched.confirmsProfile(target))
        assertFalse(switched.confirmsProfile(initial.first()))
        assertTrue(initial.confirmsProfile(switched.last()))
        assertFalse(switched.confirmsProfile(target.copy(pageId = "123")))
        assertFalse(switched.confirmsProfile(target.copy(identity = target.identity.copy(handle = "@other"))))
        assertFalse(switched.map { it.copy(selected = false) }.confirmsProfile(target))
        assertFalse(switched.map { it.copy(selected = true) }.confirmsProfile(target))
    }

    @Test fun ownerNeedsAnUnambiguousRowAndAMatchingHandle() {
        val owner = channel("@owner", active = true)
        assertTrue(parseAccountProfiles(profiles(owner, channel("@other"))).isEmpty())
        val known = parseAccountProfiles(profiles(owner.put("isOwner", true), channel("@other")))
        assertEquals(1, known.size)
        assertTrue(known.confirmsProfile(known.single()))
        assertFalse(parseAccountProfiles(profiles(channel("@other", active = true))).confirmsProfile(known.single()))
        val noHandle = parseAccountProfiles(profiles(channel("", active = true)))
        assertFalse(noHandle.confirmsProfile(noHandle.single()))
    }

    @Test fun disabledUnavailableAndChannelCreationRowsAreNotTargets() {
        val result = parseAccountProfiles(profiles(
            channel("@owner", active = true),
            channel("@blocked", "10").put("isDisabled", true),
            channel("@signedout", "11").put("isSignedOut", true),
            channel("@create").put("hasChannel", false),
            channel("@brand").put("isBrandAccount", true),
            channel("@unknown").put("isOwner", false)
        ))
        assertEquals("@owner", result.single().identity.handle)
    }

    @Test fun malformedDelegationCannotSilentlyBecomeAnOwnerOrAnotherChannel() {
        for (bad in listOf("", "0", "012", "UC123", "12\n34", "12 ", "١٢", "1".repeat(33))) {
            assertFalse(validAccountPageId(bad))
            assertTrue(parseAccountProfiles(profiles(channel("@bad", bad, active = true))).isEmpty())
        }
        val malformed = channel("@one", "12", active = true)
        malformed.getJSONObject("serviceEndpoint").getJSONObject("selectActiveIdentityEndpoint")
            .getJSONArray("supportedTokens").put(JSONObject("""{"pageIdToken":{"pageId":"13"}}"""))
        assertTrue(parseAccountProfiles(profiles(malformed, channel("@two", "14"))).isEmpty())
        assertTrue(parseAccountProfiles(profiles(channel("@one", "1"), channel("@two", "1"))).isEmpty())
        assertTrue(parseAccountProfiles(profiles(channel("@one", "1", true), channel("@two", "2", true))).isEmpty())
    }

    @Test fun confirmationNeverFallsBackToPageIdFromAnUnrelatedField() {
        val row = channel("@brand", active = true).put("pageId", pageId)
            .put("channelId", "UC123").put("delegatedSessionId", pageId)
        val result = parseAccountProfiles(profiles(row))
        assertNull(result.single().pageId)
        assertFalse(result.confirmsProfile(result.single().copy(pageId = pageId)))
    }

    @Test fun oauthMayExposeOneChannelAndWebMustAgreeBeforeExpanding() = runBlocking {
        val tv: DetailsRequest = { _, _ -> profiles(channel("@owner", active = true)) }
        val same = loadAccountProfiles(tv) { path, body ->
            assertEquals("account/accounts_list", path)
            assertEquals("ACCOUNTS_LIST_REQUEST_TYPE_CHANNEL_SWITCHER", body.getString("requestType"))
            assertEquals("SWITCHING_USERS_FULL", body.getString("callCircumstance"))
            JSONObject().put("actions", JSONArray().put(JSONObject().put("getMultiPageMenuAction",
                profiles(channel("@owner", active = true), channel("@brand", pageId)))))
        }
        assertEquals(2, same.size)
        val different = loadAccountProfiles(tv) { _, _ ->
            profiles(channel("@other", active = true), channel("@brand", pageId))
        }
        assertEquals("@owner", different.single().identity.handle)
        val unavailable = loadAccountProfiles(tv) { _, _ -> throw IOException() }
        assertEquals(different, unavailable)
    }

    @Test fun signedOutTrackingAndServiceCommandsNeverSupplyProfiles() {
        val rows = profiles(channel("@other", pageId, true))
        val wrapper = JSONObject().put("serviceEndpoint", rows).put("responseContext", rows)
        assertTrue(parseAccountProfiles(wrapper).isEmpty())
        val out = JSONObject("""{"mainAppWebResponseContext":{"loggedOut":true}}""")
        assertTrue(parseAccountProfiles(rows.put("responseContext", out)).isEmpty())
    }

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

    @Test fun previousSearchMarkerCannotOverrideExplicitNonHistoryFlag() {
        val input = page(
            JSONObject("""{"searchSuggestionRenderer":{"isHistory":false,"icon":{"iconType":"HISTORY"},"suggestion":"Чужое"}}"""),
            JSONObject("""{"searchSuggestionRenderer":{"fromHistory":false,"isHistory":true,"suggestion":"Противоречие"}}"""),
            JSONObject("""{"searchSuggestionRenderer":{"icon":{"iconType":"SEARCH_HISTORY"},"suggestion":"Поиск"}}"""),
            JSONObject("""{"videoRenderer":{"icon":{"iconType":"HISTORY"},"title":"Просмотр"}}""")
        )
        assertEquals(listOf("Поиск"), parseAccountSearches(input))
    }

    @Test fun tvHistoryRejectionAllowsSameSessionWebHistoryFilter() = runBlocking {
        val calls = mutableListOf<String>()
        val queries = loadAccountSearches({ _, _ -> throw AccountSignInRequired() }, { path, body ->
            assertEquals("browse", path)
            assertEquals("FEhistory", body.getString("browseId"))
            calls.add(body.optString("params", ""))
            if (body.has("params")) page(history("Недавнее"))
            else JSONObject("""{
                "chipViewModel":{"text":{"content":"Недавние запросы"},"onTap":{
                    "innertubeCommand":{"browseEndpoint":{"browseId":"FEhistory","params":"offered"}}
                }}
            }""")
        })
        assertEquals(listOf("", "offered"), calls)
        assertEquals(listOf("Недавнее"), queries)
    }

    @Test fun unrelatedFiltersAndUnmarkedSuggestionsAreNotAHistorySource() = runBlocking {
        val results = loadAccountSearches({ _, _ -> JSONObject() }, { _, body ->
            assertFalse(body.has("params"))
            page(
                JSONObject("""{"chipCloudChipRenderer":{"text":"Search history","navigationEndpoint":{
                    "browseEndpoint":{"browseId":"FEwhat_to_watch","params":"other"}}}}"""),
                JSONObject("""{"searchSuggestionRenderer":{"suggestion":"Рекомендации"}}""")
            )
        })
        assertTrue(results.isEmpty())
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
        val identity = loadAccountIdentity { path, body ->
            assertEquals(0, body.length())
            calls.add(path)
            if (path == "account/account_menu") throw IOException()
            page(JSONObject().put("accountItem", selected))
        }
        assertEquals("@example", identity?.handle)
        assertEquals(listOf("account/account_menu", "account/accounts_list"), calls)
    }

    @Test fun webCannotNameTheActiveChannelWithoutTvConfirmation() = runBlocking {
        val result = loadChannelDetails({ _, _ -> JSONObject() }) { _, _ ->
            error("No active TV identity to compare with WEB")
        }
        assertNull(result.identity)
        assertTrue(result.profiles.isEmpty())
    }

    @Test fun optionalWebRejectionKeepsSelectedTvChannel() = runBlocking {
        val tv: DetailsRequest = { _, _ -> profiles(channel("@owner", active = true)) }
        val denied = loadChannelDetails(tv) { _, _ -> throw AccountSignInRequired() }
        assertEquals("@owner", denied.identity?.handle)
        assertEquals(denied.identity, denied.profiles.single().identity)
        val malformed = loadChannelDetails(tv) { _, _ -> throw org.json.JSONException("invalid") }
        assertEquals(denied.profiles, malformed.profiles)
    }

    @Test fun deniedTvSwitcherCanUseTvMenuAndMatchingWebDestinations() = runBlocking {
        val tv: DetailsRequest = { path, _ ->
            if (path == "account/accounts_list") throw AccountSignInRequired()
            assertEquals("account/account_menu", path)
            menu()
        }
        val matching = loadChannelDetails(tv) { _, _ ->
            profiles(channel("@brand", pageId), channel("@EXAMPLE", active = true))
        }
        assertEquals("Тестовый канал", matching.identity?.name)
        assertEquals(matching.identity, matching.profiles.single { it.selected }.identity)
        assertEquals("@brand", matching.profiles.single { !it.selected }.identity.handle)

        val different = loadChannelDetails(tv) { _, _ ->
            profiles(channel("@brand", pageId), channel("@other", active = true))
        }
        assertEquals("@example", different.identity?.handle)
        assertTrue(different.profiles.isEmpty())
        val denied = loadChannelDetails(tv) { _, _ -> throw AccountSignInRequired() }
        assertEquals(different.identity, denied.identity)
        assertTrue(denied.profiles.isEmpty())
    }

    @Test fun sameNameCannotOverrideConflictingPageIdOrMissingHandle() = runBlocking {
        val brand = loadChannelDetails({ _, _ -> profiles(channel("@brand", pageId, true)) }) { _, _ ->
            profiles(channel("@brand", "988", true), channel("@owner"))
        }
        assertEquals(pageId, brand.profiles.single().pageId)
        val owner = loadChannelDetails({ _, _ -> profiles(channel("", active = true)) }) { _, _ ->
            error("Display name is not an identifier")
        }
        assertEquals("Одинаковое имя", owner.identity?.name)
        assertEquals(1, owner.profiles.size)
    }

    @Test fun revokedSessionAndCancellationAreNotOptionalWebFailures() {
        val tv: DetailsRequest = { _, _ -> profiles(channel("@owner", active = true)) }
        val revoked = assertThrows(LoginFailure::class.java) {
            runBlocking { loadChannelDetails(tv) { _, _ -> throw LoginFailure(LoginIssue.REVOKED) } }
        }
        assertEquals(LoginIssue.REVOKED, revoked.issue)
        assertThrows(CancellationException::class.java) {
            runBlocking { loadChannelDetails(tv) { _, _ -> throw CancellationException() } }
        }
        var revision = 1L
        assertThrows(CancellationException::class.java) {
            runBlocking {
                readChannelDetails({ revision }, tv, { _, _ ->
                    revision++
                    throw AccountSignInRequired()
                }, ::loadChannelDetails)
            }
        }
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
