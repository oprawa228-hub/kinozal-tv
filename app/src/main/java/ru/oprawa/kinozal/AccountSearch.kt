package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

// Do not send incremental keystrokes, links, direct watch IDs or channel handles as a search.
internal fun accountSearchAllowed(query: String, confirmed: Boolean): Boolean =
    confirmed && query.isNotBlank() && query.length <= 512 && query.none { it.isISOControl() } &&
        !query.contains("://") && !query.trimStart().startsWith('@') && resource(query.trim()) == null

internal suspend fun parseSearchResponse(response: JSONObject): List<Film> {
    val result = accountBrowse(AccountFeed.HOME,null) { response }
    return Catalog.searchGroups(result.items) { emptyList() }
}

internal suspend fun searchWithAccount(
    query: String,
    personal: suspend (String) -> List<Film>,
    fallback: suspend () -> List<Film>,
    limited: () -> Unit
): List<Film> {
    require(accountSearchAllowed(query,true))
    currentCoroutineContext().ensureActive()
    try {
        val rows = personal(query)
        currentCoroutineContext().ensureActive()
        if(rows.isNotEmpty()) return rows
    } catch(e: CancellationException) { throw e }
    catch(_: Exception) { currentCoroutineContext().ensureActive() }
    limited()
    currentCoroutineContext().ensureActive()
    return fallback().also { currentCoroutineContext().ensureActive() }
}
