package ru.oprawa.kinozal

import android.app.Activity
import android.speech.RecognizerIntent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import org.json.JSONArray
import org.json.JSONException

internal const val HISTORY_KEY = "search.history"
internal const val SAVE_KEY = "search.save"

internal fun readQueries(json: String): List<String> = try {
    val items = JSONArray(json)
    (0 until items.length()).mapNotNull { items.opt(it) as? String }
        .map(String::trim).filter(String::isNotEmpty).distinctBy { it.lowercase() }.take(30)
} catch (_: JSONException) {
    emptyList()
}

internal fun rememberQuery(list: List<String>, input: String, enabled: Boolean): List<String> {
    val query = input.trim()
    if (!enabled || query.isEmpty()) return list
    return listOf(query) + list.filterNot { it.equals(query, ignoreCase = true) }.take(29)
}

// Owned by one Library, which is recreated on sign-in, channel change and sign-out.
// Never share this list with the guest's saved queries or Android saved state.
internal class SearchSession {
    var phrases by mutableStateOf(emptyList<String>())
        private set

    fun submitted(input: String) {
        val query = input.trim()
        if (query.length !in 1..512 || query.any { it.isISOControl() }) return
        phrases = rememberQuery(phrases, query, enabled = true)
    }

    fun restore(previous: SearchSession) {
        phrases = previous.phrases
    }

    // Keep the session first so a delayed account response cannot move the focused row.
    fun withYouTube(confirmed: List<String>): List<String> =
        (phrases + confirmed).distinctBy { it.lowercase() }
}

internal fun spokenQuery(success: Boolean, phrases: List<String>?): String? =
    if (success) phrases?.firstOrNull { it.isNotBlank() }?.trim() else null

internal data class Recognition(val query: String? = null, val notice: String? = null) {
    override fun toString() = "Recognition(<redacted>)"
}

internal fun voiceResult(code: Int, phrases: List<String>?): Recognition {
    val result = spokenQuery(code == Activity.RESULT_OK, phrases)
    if (result != null) return Recognition(query = result)
    val message = when (code) {
        Activity.RESULT_CANCELED -> null
        Activity.RESULT_OK, RecognizerIntent.RESULT_NO_MATCH -> "Не удалось разобрать речь. Попробуйте ещё раз"
        RecognizerIntent.RESULT_AUDIO_ERROR -> "Микрофон недоступен. Выберите поле справа"
        RecognizerIntent.RESULT_CLIENT_ERROR -> "Не удалось запустить распознавание. Выберите поле справа"
        RecognizerIntent.RESULT_NETWORK_ERROR -> "Распознавание недоступно без сети. Можно ввести текст"
        RecognizerIntent.RESULT_SERVER_ERROR -> "Служба распознавания не отвечает. Можно ввести текст"
        else -> "Голосовой ввод недоступен. Выберите поле справа"
    }
    return Recognition(notice = message)
}

internal fun groupMatches(input: String, channelsOnly: Boolean, items: List<Film>): Map<Kind, List<Film>> {
    val unique = items.filter { it.id.isNotBlank() && (!channelsOnly || it.kind == Kind.CHANNEL) }
        .distinctBy { it.kind to it.id }
    if (!channelsOnly) return unique.groupBy { it.kind }.toSortedMap()
    val prefix = input.trim().removePrefix("@")
    return unique.sortedByDescending {
        it.title.trimStart().removePrefix("@").startsWith(prefix, true) ||
            it.author.trimStart().removePrefix("@").startsWith(prefix, true)
    }.groupBy { it.kind }
}

internal enum class SearchFocus {
    MICROPHONE, FIELD, ERASE, QUERY, REMOVE, SAVE, CLEAR, CONFIRM, CATEGORY, RESULT, RETRY
}

internal class SearchResponse(val matches: List<Film>?, val notice: String?)

// Identity matters even for two identical queries separated by another one.
internal class SearchRequest(val query: String, val delayed: Boolean, val fromAccount: Boolean = false) {
    var started = false
    private var running: Deferred<SearchResponse>? = null

    // Called on the main thread. A replacement screen can await the same search.
    suspend fun once(scope: CoroutineScope, search: suspend () -> SearchResponse): SearchResponse {
        started = true
        val work = running ?: scope.async { search() }.also { running = it }
        return work.await()
    }

    fun cancel() {
        running?.cancel()
        running = null
    }
}

class SearchState {
    internal val voice = VoiceInput()
    internal var notice by mutableStateOf<String?>(null)
    internal var text by mutableStateOf("")
        private set
    internal var pending by mutableStateOf<SearchRequest?>(null)
        private set
    internal var failed by mutableStateOf(false)
        private set
    internal var groups by mutableStateOf<Map<Kind, List<Film>>>(emptyMap())
        private set
    internal var focus by mutableStateOf(SearchFocus.MICROPHONE)
    internal var category by mutableIntStateOf(0)
    internal var index by mutableIntStateOf(0)
    internal var recent by mutableIntStateOf(0)
    internal val results get() = groups.values.elementAtOrNull(category).orEmpty()
    internal val selected get() = results.getOrNull(index)

    private var selectOnArrival = false
    private var confirmedQuery = false
    private var fromAccount = false

    internal fun hideHistory() {
        recent = 0
        when (focus) {
            SearchFocus.QUERY, SearchFocus.REMOVE, SearchFocus.SAVE, SearchFocus.CLEAR, SearchFocus.CONFIRM ->
                focus = SearchFocus.MICROPHONE
            else -> Unit
        }
    }

    internal fun intoList(localHistory: Boolean, hasRecent: Boolean) {
        focus = when {
            text.isBlank() && hasRecent -> SearchFocus.QUERY
            text.isBlank() && !localHistory -> focus
            text.isBlank() -> SearchFocus.SAVE
            failed -> SearchFocus.RETRY
            results.isNotEmpty() -> SearchFocus.RESULT
            else -> focus
        }
    }

    internal fun nextRecent(lastIndex: Int, localHistory: Boolean) {
        if (recent < lastIndex) recent++
        else if (localHistory) focus = if (focus == SearchFocus.REMOVE) SearchFocus.CLEAR else SearchFocus.SAVE
    }

    internal fun submit(input: String, session: SearchSession?, accountSearch: Boolean = false) {
        change(input, confirmed = true, expanded = true, accountSearch = accountSearch)
        if (session != null) {
            session.submitted(text)
            recent = 0
        }
    }

    internal fun change(value: String, confirmed: Boolean, expanded: Boolean = false, accountSearch: Boolean = false) {
        val query = value.trim()
        val same = text.trim() == query
        if (!same || accountSearch) fromAccount = accountSearch
        text = if (confirmed) query else value
        focus = SearchFocus.FIELD
        selectOnArrival = confirmed && query.isNotEmpty()
        val expandPreview = confirmed && expanded && !confirmedQuery
        if (same && !failed && !expandPreview) {
            val current = pending
            if (confirmed && current?.delayed == true && !current.started) {
                pending = SearchRequest(query, false, fromAccount)
            } else if (confirmed && results.isNotEmpty()) focus = SearchFocus.RESULT
            return
        }
        confirmedQuery = confirmed
        pending = if (query.isEmpty()) null else SearchRequest(query, !confirmed, fromAccount)
        failed = false
        groups = emptyMap()
        category = 0
        index = 0
    }

    internal fun complete(request: SearchRequest, channelsOnly: Boolean, matches: List<Film>?) {
        if (request !== pending) return
        pending = null
        failed = matches == null
        groups = groupMatches(request.query, channelsOnly, matches.orEmpty())
        if (selectOnArrival && focus == SearchFocus.FIELD) {
            if (failed) focus = SearchFocus.RETRY
            else if (results.isNotEmpty()) focus = SearchFocus.RESULT
        }
        selectOnArrival = false
    }

    internal fun enterEditor() {
        focus = SearchFocus.FIELD
        selectOnArrival = false
    }

    internal fun switchCategory(step: Int) {
        val target = category + step
        if (target !in groups.keys.indices) return
        category = target
        index = 0
    }

    internal fun moveCard(key: Remote) {
        when (key) {
            Remote.LEFT -> if (index % 2 == 1) index--
            Remote.RIGHT -> if (index % 2 == 0 && index < results.lastIndex) index++
            Remote.UP -> if (index >= 2) index -= 2 else {
                focus = if (groups.size > 1) SearchFocus.CATEGORY else SearchFocus.FIELD
            }
            Remote.DOWN -> if (index / 2 < results.lastIndex / 2) index = minOf(index + 2, results.lastIndex)
            else -> Unit
        }
    }
}
