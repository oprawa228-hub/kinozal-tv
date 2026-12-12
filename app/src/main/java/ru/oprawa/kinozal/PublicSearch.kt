package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import java.util.concurrent.TimeUnit

internal suspend fun publicOrLimited(
    notify: (String) -> Unit, load: suspend () -> List<Film>
): List<Film>? = try {
    load()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    currentCoroutineContext().ensureActive()
    notify("Поиск YouTube недоступен. Показан ограниченный каталог")
    null
}

/** An explicitly initiated, guest-only read of one results page. Never execute page scripts,
 * reuse profile credentials, accept a consent prompt, follow redirects or store page contents.
 * This HTML format has no compatibility guarantee. A changed format is not an empty result.
 */
internal suspend fun publicSearch(
    query: String, channelsOnly: Boolean = false, channelId: String? = null
): List<Film> = withContext(Dispatchers.IO) {
    if (query.isBlank()) return@withContext emptyList()
    val address = publicSearchAddress(query, channelsOnly, channelId)
    val request = URL(address).openConnection() as HttpURLConnection
    try {
        ensureActive()
        request.instanceFollowRedirects = false
        request.useCaches = false
        request.connectTimeout = 4000
        request.readTimeout = 5000
        request.setRequestProperty("User-Agent", "OprawaTube/0.4")
        request.setRequestProperty("Accept-Language", "ru,en;q=0.5")
        request.setRequestProperty("Accept", "text/html")
        val begin = System.nanoTime()
        val status = request.responseCode
        if (status != 200) throw CatalogHttpError(status)
        if (!request.contentType.orEmpty().startsWith("text/html", true)) throw IOException("Неизвестный ответ")
        val fragment = request.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val part = CharArray(16384)
            val html = StringBuilder()
            var start = -1
            var end = -1
            while (end < 0 && html.length < 4 * 1024 * 1024) {
                currentCoroutineContext().ensureActive()
                if (System.nanoTime() - begin > TimeUnit.SECONDS.toNanos(10)) throw IOException("Таймаут поиска")
                val n = reader.read(part)
                if (n < 0) break
                val offset = html.length
                html.append(part, 0, n)
                if (start < 0) {
                    val marker = html.indexOf(ASSIGNMENT, (offset - ASSIGNMENT.length).coerceAtLeast(0))
                    if (marker >= 0) start = marker + ASSIGNMENT.length
                }
                if (start >= 0) end = html.indexOf("</script>", maxOf(start, offset - 9))
            }
            if (start < 0 || end <= start) throw IOException("Нет данных полной выдачи")
            html.substring(start, end)
        }
        ensureActive()
        parsePublicSearch(initialResults(fragment), channelsOnly, channelId)
    } finally { request.disconnect() }
}

private const val ASSIGNMENT = "var ytInitialData = "

internal fun publicSearchAddress(query: String, channelsOnly: Boolean, channelId: String?): String {
    val term = URLEncoder.encode(query.trim(), "UTF-8")
    return if (channelId != null) {
        require(Resource(Kind.CHANNEL, channelId).valid)
        "https://www.youtube.com/channel/$channelId/search?query=$term&hl=ru"
    } else {
        val filter = if (channelsOnly) "&sp=EgIQAg%253D%253D" else ""
        "https://www.youtube.com/results?search_query=$term&hl=ru$filter"
    }
}

internal fun initialResults(fragment: String): JSONObject {
    val json = fragment.trim().removeSuffix(";").trim()
    if (!json.startsWith("{") || !json.endsWith("}")) throw IOException("Формат поиска изменился")
    return JSONObject(json).getJSONObject("contents")
}

private fun JSONObject.path(vararg parts: String): JSONObject? {
    var node = this
    for (part in parts) node = node.optJSONObject(part) ?: return null
    return node
}
private fun JSONObject?.items(key: String) = this?.optJSONArray(key)?.objects().orEmpty()
private fun JSONObject?.str(key: String) = this?.optString(key)?.takeUnless { it == "null" }?.trim().orEmpty()
private fun JSONObject?.label() = str("simpleText").ifBlank { str("content") }.ifBlank {
    items("runs").joinToString("") { it.optString("text") }.trim()
}

private fun JSONObject?.images(key: String): String {
    return items(key).asReversed().firstNotNullOfOrNull {
        val url = it.str("url").let { value -> if (value.startsWith("//")) "https:$value" else value }
        url.takeIf { value -> value.startsWith("https://") }
    }.orEmpty()
}

internal fun publicDuration(value: String): Long {
    val digits = value.trim().split(':')
    if (digits.size !in 2..3 || digits.any { it.isBlank() || it.length > 4 || it.any { c -> c !in '0'..'9' } }) return 0
    val numbers = digits.map(String::toInt)
    if (numbers.drop(1).any { it >= 60 }) return 0
    return numbers.fold(0L) { total, n -> total * 60L + n } * 1000L
}

private fun JSONObject.ownerKey() = listOf("ownerText","longBylineText","shortBylineText")
    .asSequence().flatMap { optJSONObject(it).items("runs") }
    .map { it.path("navigationEndpoint","browseEndpoint").str("browseId") }
    .firstOrNull { Resource(Kind.CHANNEL,it).valid }.orEmpty()

private fun JSONObject.authorName() = listOf("ownerText","longBylineText","shortBylineText")
    .firstNotNullOfOrNull { optJSONObject(it).label().takeIf(String::isNotBlank) }.orEmpty()

private fun publicVideo(item: JSONObject, isShort: Boolean): Film? {
    if (!item.optBoolean("isPlayable", true) || item.has("unplayableText")) return null
    val id = item.str("videoId")
    val title = item.optJSONObject("title").label().ifBlank { item.optJSONObject("headline").label() }
    if (!Resource(Kind.VIDEO,id).valid || title.isBlank()) return null
    val overlays = item.items("thumbnailOverlays").mapNotNull { it.optJSONObject("thumbnailOverlayTimeStatusRenderer") }
    val broadcast = item.cardBroadcast(overlays.any { it.str("style") == "UPCOMING" }) ?: return null
    if (isShort && (broadcast.upcoming || broadcast.replay)) return null
    val live = !broadcast.upcoming && !broadcast.replay && (item.items("badges").any {
        it.optJSONObject("metadataBadgeRenderer").str("style") == "BADGE_STYLE_TYPE_LIVE_NOW"
    } || overlays.any { it.str("style") == "LIVE" })
    val duration = item.optJSONObject("lengthText").label().ifBlank {
        overlays.firstOrNull()?.optJSONObject("text").label()
    }
    val short = !live && !broadcast.upcoming && !broadcast.replay &&
        (isShort || overlays.any { it.str("style") == "SHORTS" } ||
            item.path("navigationEndpoint","commandMetadata","webCommandMetadata").str("url").startsWith("/shorts/"))
    val details = item.items("detailedMetadataSnippets").firstOrNull()?.optJSONObject("snippetText").label()
    return Film(id, title, item.authorName(), live = live, length = if (live || broadcast.upcoming) 0L else publicDuration(duration),
        scheduledAt = broadcast.scheduledAt, replay = broadcast.replay,
        thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg", short = short, channelId = item.ownerKey(),
        info = details.ifEmpty { item.optJSONObject("descriptionSnippet").label() }.take(5000))
}

private fun publicShort(item: JSONObject): Film? {
    val id = item.path("onTap","innertubeCommand","reelWatchEndpoint").str("videoId")
    val title = item.path("overlayMetadata","primaryText").label()
    if (!Resource(Kind.VIDEO, id).valid || title.isBlank()) return null
    return Film(id, title, "", thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg", short = true)
}

private fun publicChannel(item: JSONObject): Film? {
    val id = item.str("channelId")
    val title = item.optJSONObject("title").label()
    if (!Resource(Kind.CHANNEL,id).valid || title.isBlank()) return null
    val handle = item.optJSONObject("subscriberCountText").label().takeIf { it.startsWith("@") }
    return Film(id, title, handle ?: title, channelId = id, kind = Kind.CHANNEL,
        thumb = item.optJSONObject("thumbnail").images("thumbnails"), info = item.optJSONObject("descriptionSnippet").label())
}

private fun publicCollection(item: JSONObject): Film? {
    val id = item.str("contentId").ifEmpty { item.str("playlistId") }
    if (!Resource(Kind.PLAYLIST,id).valid) return null
    val metadata = item.path("metadata","lockupMetadataViewModel")
    val title = metadata?.optJSONObject("title").label().ifBlank { item.optJSONObject("title").label() }
    if (title.isBlank()) return null
    val fields = metadata?.path("metadata","contentMetadataViewModel").items("metadataRows")
        .flatMap { it.items("metadataParts") }.mapNotNull { it.optJSONObject("text") }
    val creator = fields.firstNotNullOfOrNull { label ->
        label.items("commandRuns").map { it.path("onTap","innertubeCommand","browseEndpoint").str("browseId") }
            .firstOrNull { Resource(Kind.CHANNEL,it).valid }?.let { it to label.label() }
    }
    val image = item.path("contentImage","collectionThumbnailViewModel","primaryThumbnail",
        "thumbnailViewModel","image").images("sources").ifEmpty {
        item.items("thumbnails").firstOrNull().images("thumbnails")
    }
    return Film(id,title,creator?.second ?: item.authorName(),kind = Kind.PLAYLIST,
        channelId = creator?.first ?: item.ownerKey(),thumb = image)
}

internal fun parsePublicSearch(contents: JSONObject, channelsOnly: Boolean, channelId: String? = null): List<Film> {
    val section = if (channelId == null)
        contents.path("twoColumnSearchResultsRenderer","primaryContents","sectionListRenderer")
    else contents.optJSONObject("twoColumnBrowseResultsRenderer").items("tabs").firstNotNullOfOrNull {
        it.path("expandableTabRenderer","content","sectionListRenderer")
    }
    if (section == null) throw IOException("Формат поиска изменился")
    val found = linkedMapOf<String,Film>()
    var empty = false
    fun accept(row: Film?) {
        if (row == null || channelsOnly && row.kind != Kind.CHANNEL) return
        if (channelId != null && (row.kind != Kind.VIDEO || row.channelId.isNotBlank() && row.channelId != channelId)) return
        found.putIfAbsent(row.key, if (channelId != null) row.copy(channelId = channelId) else row)
    }
    fun scan(entry: JSONObject, depth: Int) {
        if (depth > 5 || found.size >= 80) return
        when {
            entry.has("videoRenderer") -> accept(publicVideo(entry.getJSONObject("videoRenderer"),false))
            entry.has("reelItemRenderer") -> accept(publicVideo(entry.getJSONObject("reelItemRenderer"),true))
            entry.has("shortsLockupViewModel") -> accept(publicShort(entry.getJSONObject("shortsLockupViewModel")))
            entry.has("channelRenderer") -> accept(publicChannel(entry.getJSONObject("channelRenderer")))
            entry.has("playlistRenderer") -> accept(publicCollection(entry.getJSONObject("playlistRenderer")))
            entry.has("lockupViewModel") -> accept(publicCollection(entry.getJSONObject("lockupViewModel")))
            entry.has("messageRenderer") || entry.has("backgroundPromoRenderer") -> empty = true
            else -> {
                // Deliberately ignore ads, tracking payloads and unrelated navigation links.
                val nested = entry.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")
                    ?: entry.optJSONObject("gridShelfViewModel")?.optJSONArray("contents")
                    ?: entry.optJSONObject("reelShelfRenderer")?.optJSONArray("items")
                    ?: entry.path("shelfRenderer","content","verticalListRenderer")?.optJSONArray("items")
                nested?.objects()?.forEach { scan(it, depth + 1) }
            }
        }
    }
    section.items("contents").forEach { scan(it,0) }
    if (found.isEmpty() && !empty) throw IOException("Формат выдачи не распознан")
    return found.values.sortedBy { it.short }
}
