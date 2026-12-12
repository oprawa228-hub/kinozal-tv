package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountSearchTest {
    @Test fun onlyConfirmedPhrasesCanUseAccountSearch() {
        assertTrue(accountSearchAllowed("Документальный фильм",true))
        assertTrue(accountSearchAllowed("NASA",true))
        assertFalse(accountSearchAllowed("NASA",false))
        for(query in listOf(" ", "@NASA", "https://example.org", "youtu.be/"+beast.id,
            beast.id,"  @NASA  ","  ${beast.id}  ", "x".repeat(513),"one\nline")) assertFalse(accountSearchAllowed(query,true))
    }

    @Test fun tvSearchReadsLockupCardsAndDoesNotInterpretClustersOrPromosAsResults() = runBlocking {
        val lookup = """{"lockupViewModel":{"contentId":"${beast.id}","contentType":"LOCKUP_CONTENT_TYPE_VIDEO","metadata":{"lockupMetadataViewModel":{"title":{"content":"Проверка"}}}}}"""
        val response = JSONObject("""{"contents":{"sectionListRenderer":{"contents":[
          {"shelfRenderer":{"content":{"horizontalListRenderer":{"items":[$lookup,$lookup]}}}},
          {"clusterShelfRenderer":{"content":{"videoRenderer":{"videoId":"${nasa.id}","title":{"simpleText":"Подсказка"}}}}},
          {"adSlotRenderer":{"videoRenderer":{"videoId":"${lofi.id}","title":{"simpleText":"Реклама"}}}}
        ]}}}""")
        val film = parseSearchResponse(response).single()
        assertEquals(beast.id,film.id)
        assertEquals("Проверка",film.title)
    }

    @Test fun twoColumnSearchUsesOnlyPrimaryResults() = runBlocking {
        val response = JSONObject("""{"contents":{"twoColumnSearchResultsRenderer":{
          "primaryContents":{"gridRenderer":{"items":[{"videoRenderer":{"videoId":"${nasa.id}","title":"Результат"}}]}},
          "secondaryContents":{"videoRenderer":{"videoId":"${lofi.id}","title":"Подсказка"}}
        }}}""")
        assertEquals(listOf(nasa.id),parseSearchResponse(response).map { it.id })
    }

    @Test fun signedSearchUsesTheActualResponseAndDoesNotRepeatTheQuery() = runBlocking {
        val rows = searchWithAccount("NASA",{ listOf(nasa) },{ fail(); emptyList() },{ fail() })
        assertEquals(listOf(nasa),rows)
    }

    @Test fun searchFallbackIsVisibleAndCancellationNeverFallsBack() = runBlocking {
        var count = 0
        val rows = searchWithAccount("NASA",{ throw AccountSignInRequired() },{ listOf(nasa) },{ count++ })
        assertEquals(listOf(nasa),rows)
        assertEquals(1,count)
        val cancelled = runCatching {
            searchWithAccount("NASA",{ throw CancellationException() },{ fail(); emptyList() },{ fail() })
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }
}
