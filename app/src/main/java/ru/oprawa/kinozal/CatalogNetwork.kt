package ru.oprawa.kinozal

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

private const val YOUTUBE = "https://www.youtube.com"
private const val WIKIDATA = "https://www.wikidata.org/w/api.php"
private const val WDQS = "https://query-next.wikidata.org/sparql"
private val slots = Semaphore(6)
private val wikiSlots = Semaphore(2)
@Volatile private var wikiRetryAfter = 0L

private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

internal class CatalogHttpError(val status: Int) : IOException("HTTP $status")

private suspend fun get(url: String, access: ProviderAccess = ProviderAccess(), optional: Boolean = false): String? = slots.withPermit {
    val context = currentCoroutineContext()
    context.ensureActive()
    val wiki = url.startsWith(WIKIDATA) || url.startsWith(WDQS) || ".wikipedia.org/w/api.php?" in url
    if (wiki && (!access.wiki || wikiRetryAfter > System.currentTimeMillis())) throw IOException("Индекс недоступен")
    val request = URL(url).openConnection() as HttpURLConnection
    try {
        request.instanceFollowRedirects = false
        request.connectTimeout = 3200
        request.readTimeout = 4000
        request.useCaches = false
        request.setRequestProperty("User-Agent", "OprawaTube/0.4 (https://github.com/oprawa228-hub; Android TV app)")
        val begin = System.nanoTime()
        val status = request.responseCode
        if (wiki && (status == 429 || status == 503)) {
            val sec = request.getHeaderField("Retry-After")?.toLongOrNull() ?: 60L
            wikiRetryAfter = System.currentTimeMillis() + 1000L * sec.coerceIn(5L, 86400L)
        }
        if (optional && status in listOf(401, 404, 410)) return@withPermit null
        if (status != 200) throw CatalogHttpError(status)
        // Limit the decoded size as well as read and connection times. Do not log request URLs.
        request.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val part = CharArray(8192)
            val body = StringBuilder()
            while (true) {
                context.ensureActive()
                if (System.nanoTime() - begin > TimeUnit.SECONDS.toNanos(8)) throw IOException("Таймаут")
                val n = reader.read(part)
                if (n < 0) break
                if (body.length + n > 524288) throw IOException("Слишком большой ответ")
                body.append(part, 0, n)
            }
            body.toString()
        }
    } finally {
        request.disconnect()
    }
}

internal suspend fun fetchFeed(ref: Resource): Feed {
    val resource = if (ref.kind == Kind.CHANNEL) "channel_id" else "playlist_id"
    return parseFeed(ref, get("$YOUTUBE/feeds/videos.xml?$resource=${ref.id}")!!)
}

internal suspend fun fetchEmbed(id: String): Film? {
    val link = encode("$YOUTUBE/watch?v=$id")
    return get("$YOUTUBE/oembed?url=$link&format=json", optional = true)?.let { parseEmbed(id, it) }
}

internal data class WikiResults(val ids: List<String>, val links: List<Resource> = emptyList())

internal fun wikipediaHits(body: JSONObject, channelsOnly: Boolean): WikiResults {
    if (body.has("error")) throw IOException("Википедия не ответила")
    val pages = body.optJSONObject("query")?.optJSONArray("pages")?.objects()
        ?.sortedBy { it.optInt("index") }.orEmpty()
    val ids = pages.mapNotNull { it.optJSONObject("pageprops")?.optString("wikibase_item") }
        .filter { it.matches(Regex("Q[0-9]+")) }
    val links = pages.take(3).flatMap { page ->
        page.optJSONArray("extlinks")?.objects().orEmpty().mapNotNull { item ->
            val url = item.optString("url")
            if (!url.startsWith("https://")) null else resource(url)
        }.filter { !channelsOnly || it.kind == Kind.CHANNEL }.distinct().take(4)
    }.distinct()
    return WikiResults(ids, links)
}

private suspend fun <T> directoryRequest(access: ProviderAccess, url: String, parse: (JSONObject) -> T): T? = try {
    wikiSlots.withPermit { parse(JSONObject(get(url, access)!!)) }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) { null }

// Only confirmed searches with explicit per-profile consent use these two Wikimedia indexes.
// Send text to search, validated QIDs to SPARQL and only individual public IDs to YouTube.
internal suspend fun wikidata(text: String, channelsOnly: Boolean, access: ProviderAccess): List<Resource> = coroutineScope {
    if (!access.wiki) return@coroutineScope emptyList()
    val words = Regex("[\\p{L}\\p{N}]+").findAll(text).map { it.value }.take(12).joinToString(" ").take(180)
    if (words.length < 3) return@coroutineScope emptyList()
    val props = if (channelsOnly) "P2397" else "P2397|P1651|P4300"
    val q = encode("$words* haswbstatement:$props")
    val lang = if (words.any { it.lowercaseChar() in 'а'..'я' || it.lowercaseChar() == 'ё' }) "ru" else "en"
    val wikiLookup = async {
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=${encode(words)}" +
            "&gsrlimit=8&gsrnamespace=0&prop=pageprops%7Cextlinks&ppprop=wikibase_item&elprotocol=https&ellimit=200&format=json&formatversion=2"
        directoryRequest(access, url) { wikipediaHits(it, channelsOnly) }
    }
    val wd = directoryRequest(access, "$WIKIDATA?action=query&list=search&srsearch=$q&srprop=&srlimit=8&format=json") { json ->
        json.getJSONObject("query").getJSONArray("search").objects()
            .map { it.optString("title") }.filter { it.matches(Regex("Q[0-9]+")) }.take(8)
    }
    val wiki = wikiLookup.await()
    if (wd == null && wiki == null) throw IOException("Индексы недоступны")
    val links = wiki?.links.orEmpty()
    val ids = (wd.orEmpty() + wiki?.ids.orEmpty()).distinct().take(16)
    if (ids.isEmpty()) return@coroutineScope links.take(6)
    val items = ids.joinToString(" ") { "wd:$it" }
    val fields = props.replace("|", " wdt:")
    val query = "SELECT ?item ?prop ?id WHERE { VALUES ?item { $items } " +
        "VALUES ?prop { wdt:$fields } ?item ?prop ?id . } LIMIT 32"
    val raw = directoryRequest(access, "$WDQS?format=json&query=${encode(query)}") {
        it.getJSONObject("results").getJSONArray("bindings").objects()
    }
    if (raw == null && links.isEmpty()) throw IOException("Индекс недоступен")
    val all = parseClaims(ids, raw.orEmpty(), channelsOnly)
    // Keep room for a direct video or playlist linked by an article.
    (all.take(3) + links.take(3) + all.drop(3) + links.drop(3)).distinct().take(6)
}

internal fun parseClaims(ids: List<String>, results: List<JSONObject>, channelsOnly: Boolean): List<Resource> {
    fun JSONObject.itemId() = optJSONObject("item")?.optString("value")?.substringAfterLast('/').orEmpty()
    return results.filter { it.itemId() in ids }.sortedBy { ids.indexOf(it.itemId()) }.mapNotNull { item ->
        val kind = when (item.optJSONObject("prop")?.optString("value")?.substringAfterLast('/')) {
            "P2397" -> Kind.CHANNEL
            "P1651" -> Kind.VIDEO
            "P4300" -> Kind.PLAYLIST
            else -> return@mapNotNull null
        }
        val value = item.optJSONObject("id")?.optString("value") ?: return@mapNotNull null
        Resource(kind, value).takeIf { it.valid && (!channelsOnly || kind == Kind.CHANNEL) }
    }.distinct()
}
