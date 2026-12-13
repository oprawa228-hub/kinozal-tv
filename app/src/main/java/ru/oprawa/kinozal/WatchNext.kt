package ru.oprawa.kinozal

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private fun JSONObject?.branch(vararg path: String): JSONObject? {
    var node = this
    for (name in path) node = node?.optJSONObject(name) ?: return null
    return node
}

private fun JSONArray.relatedObjects(): List<JSONObject> {
    if (length() > 8192) throw IOException()
    return (0 until length()).mapNotNull { optJSONObject(it) }
}

private fun JSONObject.shelfTitle(): String {
    val title = branch("headerRenderer", "shelfHeaderRenderer", "title") ?: optJSONObject("title")
    return title?.optString("simpleText").orEmpty().ifBlank {
        title?.optJSONArray("runs")?.relatedObjects()?.take(8)?.joinToString("") { it.optString("text") }.orEmpty()
    }.trim().lowercase()
}

private fun videoPage(content: JSONObject): AccountPage =
    parseAccountCollection(JSONObject().put("contents", content))

private val relatedTitles = listOf("следующее", "далее", "рекоменду", "похожие", "для вас",
    "up next", "suggested", "related", "recommended", "for you")

// TV currently returns a grid split into unnamed horizontal strips. These share
// one section cursor. A named carousel is a separate topic with its own cursor.
private fun tvSection(section: JSONObject): AccountPage {
    val rows = section.optJSONArray("contents")?.relatedObjects() ?: throw IOException()
    val eligible = rows.mapNotNull { row ->
        val shelf = row.optJSONObject("shelfRenderer") ?: return@mapNotNull null
        if ("SHORTS" in shelf.optString("tvhtml5ShelfRendererType")) return@mapNotNull null
        val content = shelf.optJSONObject("content") ?: return@mapNotNull null
        if (listOf("horizontalListRenderer", "gridRenderer", "expandedShelfContentsRenderer").none(content::has))
            return@mapNotNull null
        row to shelf.shelfTitle()
    }
    val grid = eligible.filter { it.second.isBlank() }
    if (grid.isEmpty() && eligible.isNotEmpty()) {
        val selected = eligible.firstOrNull { (_, title) -> relatedTitles.any(title::startsWith) }
            ?: eligible.first()
        return videoPage(selected.first)
    }
    val items = if (eligible.isEmpty()) rows.filterNot { it.has("shelfRenderer") } else grid.map { it.first }
    val body = JSONObject().put("contents", JSONArray(items))
        .put("continuations", section.optJSONArray("continuations"))
    return videoPage(JSONObject().put("sectionListRenderer", body))
}

private fun tvPivot(watch: JSONObject): AccountPage {
    val pivot = watch.optJSONObject("pivot") ?: throw IOException()
    return tvSection(pivot.optJSONObject("sectionListRenderer") ?: pivot.optJSONObject("pivot") ?: pivot)
}

internal fun relatedCards(response: JSONObject): List<Film> =
    if (response.has("pivot")) tvPivot(response).items else emptyList()

private fun tvMore(root: JSONObject): AccountPage {
    val content = root.optJSONObject("continuationContents") ?: throw IOException()
    val surface = content.branch("tvSurfaceContentContinuation", "content")
    val section = content.optJSONObject("sectionListContinuation") ?: surface.branch("sectionListRenderer")
    if (section != null) return tvSection(section)
    for (name in listOf("horizontalListContinuation", "gridContinuation", "playlistVideoListContinuation")) {
        content.optJSONObject(name)?.let { return videoPage(JSONObject().put(name, it)) }
    }
    surface.branch("gridRenderer")?.let { return videoPage(JSONObject().put("gridRenderer", it)) }
    throw IOException()
}

private fun webPage(root: JSONObject, more: Boolean): AccountPage {
    val feed = if (!more) root.branch("contents", "twoColumnWatchNextResults",
        "secondaryResults", "secondaryResults")?.optJSONArray("results")
    else sequenceOf("onResponseReceivedEndpoints", "onResponseReceivedActions", "onResponseReceivedCommands")
        .flatMap { root.optJSONArray(it)?.relatedObjects().orEmpty() }
        .mapNotNull { it.optJSONObject("appendContinuationItemsAction") }
        .firstOrNull { it.optString("targetId") == "watch-next-feed" }
        ?.optJSONArray("continuationItems")
    if (feed == null) throw IOException()
    return videoPage(JSONObject().put("itemSectionRenderer", JSONObject().put("contents", feed)))
}

internal class RelatedCursor(val token: String, val web: Boolean)
internal class RelatedPage(val items: List<Film>, val next: RelatedCursor?)

/** Immutable playback-scoped pages. Appends never displace a visible card. */
internal class RelatedShelf(
    val items: List<Film> = emptyList(),
    val cursor: RelatedCursor? = null,
    private val visited: Set<String> = emptySet(),
    private val emptyPages: Int = 0,
    val hasMore: Boolean = true
) {
    fun append(page: RelatedPage, muted: (Film) -> Boolean): RelatedShelf {
        val keys = items.mapTo(HashSet()) { it.key }
        val added = page.items.filter { keys.add(it.key) && !muted(it) }
        // Only a deliberate move towards the visible end triggers another page.
        // Stop on exhaustion or a stalled cursor, not halfway through a page.
        val result = items + added
        val empty = if (added.isEmpty()) emptyPages + 1 else 0
        val next = page.next?.takeIf { it.token !in visited && empty < 3 }
        return RelatedShelf(result, next, if (next == null) emptySet() else visited + next.token, empty, next != null)
    }
}

// The first response fixes the client for all continuations. A signed-in viewer
// never falls back to public suggestions, even on a timeout or revoked session.
internal suspend fun watchSuggestions(
    video: Film,
    cursor: RelatedCursor?,
    guest: suspend (JSONObject) -> JSONObject,
    account: (suspend (JSONObject, Boolean) -> JSONObject)?
): RelatedPage {
    require(video.youtube && Resource(Kind.VIDEO,video.id).valid)
    require(account != null || cursor?.web != true)
    suspend fun read(web: Boolean): RelatedPage {
        currentCoroutineContext().ensureActive()
        val query = if (cursor == null) JSONObject().put("videoId", video.id)
            else JSONObject().put("continuation", cursor.token)
        val root = if (account == null) guest(query) else account(query, web)
        currentCoroutineContext().ensureActive()
        if (account != null && (root.branch("responseContext","mainAppWebResponseContext")?.optBoolean("loggedOut") == true ||
                root.branch("error")?.optInt("code") == 401)) throw AccountSignInRequired()
        if (root.has("error")) throw IOException()
        val id = root.branch("currentVideoEndpoint", "watchEndpoint")?.optString("videoId").orEmpty()
        if (id.isNotBlank() && id != video.id) throw IOException()
        val page = when {
            web -> webPage(root, cursor != null)
            cursor != null -> tvMore(root)
            else -> tvPivot(root.branch("contents","singleColumnWatchNextResults") ?: throw IOException())
        }
        val next = page.next?.takeIf { it != cursor?.token }?.let { RelatedCursor(it, web) }
        return RelatedPage(forPlayback(video, page.items), next)
    }
    if (cursor != null || account == null) return read(cursor?.web == true)
    try {
        val tv = read(false)
        if (tv.items.isNotEmpty() || tv.next != null) return tv
    } catch (e: AccountSignInRequired) {
        throw e
    } catch (_: IOException) {
        // Some TV clients have no usable related shelf. Try the same account on WEB.
    }
    return read(true)
}
