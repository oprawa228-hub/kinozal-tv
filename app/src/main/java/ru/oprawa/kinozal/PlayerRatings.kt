package ru.oprawa.kinozal

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject

// One playback, one first TV response. Do not retain the response, its commands
// or tokens. Recommendation continuations and WEB retries cannot change a rating.
internal class PlayerRatings {
    private class State(val id: String, val revision: Long, val action: AccountAction?)
    private var current by mutableStateOf<State?>(null)

    fun rating(id: String, revision: Long): AccountAction? =
        current?.takeIf { it.id == id && it.revision == revision }?.action

    fun accountReader(tv: TvAccount, id: String): suspend (JSONObject, Boolean) -> JSONObject =
        reader(id, { tv.version.value }, tv::watchNext)

    fun reader(id: String, version: () -> Long, request: suspend (JSONObject, Boolean) -> JSONObject):
        suspend (JSONObject, Boolean) -> JSONObject = { query, web ->
        val revision = version()
        val response = request(query,web)
        currentCoroutineContext().ensureActive()
        if (revision != version()) throw CancellationException()
        if (!web && !query.has("continuation") && query.opt("videoId") == id) {
            current = State(id,revision,likeButton(response,id)?.action)
        }
        response
    }
}

internal val LocalPlayerRatings = staticCompositionLocalOf<PlayerRatings?> { null }

@Composable
internal fun menuAccountActions(item: Film): List<AccountAction> {
    if (!LocalLibrary.current.signedIn || !item.youtube || item.kind != Kind.VIDEO ||
        !Resource(Kind.VIDEO,item.id).valid) return emptyList()
    val tv = LocalTvAccount.current
    val revision by tv.version.collectAsState()
    var buttons by remember(tv,revision,item.key) { mutableStateOf(emptyList<AccountAction>()) }
    LaunchedEffect(tv,revision,item.key) {
        try {
            withContext(Dispatchers.Default) {
                val response = tv.watchNext(JSONObject().put("videoId",item.id),false)
                val rating = likeButton(response,item.id)?.action
                fun active() = revision == tv.version.value
                ensureActive()
                if (!active()) return@withContext
                buttons = listOfNotNull(rating)
                // Publish the rating first. A failed secondary read must not
                // remove or reorder the already focused rows.
                val later = watchLaterButton(response,item.id,tv::readAccount)?.action
                ensureActive()
                if (active()) buttons = listOfNotNull(rating,later)
            }
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* Only confirmed controls are actionable. */ }
    }
    return buttons
}
