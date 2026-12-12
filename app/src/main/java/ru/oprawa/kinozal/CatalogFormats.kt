package ru.oprawa.kinozal

import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.time.Instant
import javax.xml.parsers.DocumentBuilderFactory

private val videoId = Regex("[A-Za-z0-9_-]{11}")
private val channelId = Regex("UC[A-Za-z0-9_-]{22}")
private val playlistId = Regex("(?:PL|OLAK5uy_|RDCLAK|UU|LL|FL|EL)[A-Za-z0-9_-]{10,64}")

internal data class Resource(val kind: Kind, val id: String) {
    val valid get() = when (kind) {
        Kind.VIDEO -> videoId.matches(id)
        Kind.CHANNEL -> channelId.matches(id)
        Kind.PLAYLIST -> playlistId.matches(id)
    }
}

// Only extract identifiers. A pasted URL must never become a network destination.
internal fun resource(text: String): Resource? {
    if (channelId.matches(text)) return Resource(Kind.CHANNEL, text)
    if (playlistId.matches(text)) return Resource(Kind.PLAYLIST, text)
    if (videoId.matches(text)) return Resource(Kind.VIDEO, text)
    if (!text.contains('/')) return null
    val uri = runCatching { URI(if ("://" in text) text else "https://$text") }.getOrNull() ?: return null
    if (uri.userInfo != null || uri.scheme?.lowercase() !in setOf("https", "http")) return null
    val path = uri.rawPath?.trim('/')?.split('/') ?: return null
    fun param(name: String) = uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("$name=") }
        ?.substringAfter('=') ?: ""
    val next = path.getOrNull(1).orEmpty()
    val result = when (uri.host?.lowercase()?.removePrefix("www.")) {
        "youtu.be" -> Resource(Kind.VIDEO, path.first())
        "youtube.com", "m.youtube.com", "music.youtube.com" -> when (path.first()) {
            "watch" -> Resource(Kind.VIDEO, param("v"))
            "live", "shorts", "embed" -> Resource(Kind.VIDEO, next)
            "channel" -> Resource(Kind.CHANNEL, next)
            "playlist" -> Resource(Kind.PLAYLIST, param("list"))
            else -> null
        }
        else -> null
    }
    return result?.takeIf { it.valid }
}

internal data class Feed(val owner: Film, val entries: List<Film>)

private fun timestamp(value: String) = runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)

private fun Element.first(tag: String) = getElementsByTagName(tag).item(0) as? Element
private fun Element.text(tag: String) = first(tag)?.textContent?.trim().orEmpty()

internal fun parseFeed(ref: Resource, xml: String): Feed {
    // DOM on API 26 does not support all JAXP features. Reject every DTD up front.
    if ("<!DOCTYPE" in xml || "<!ENTITY" in xml) throw IOException("DTD")
    val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    parser.setEntityResolver { _, _ -> throw IOException("External entity") }
    val root = parser.parse(InputSource(StringReader(xml))).documentElement
    if (root.tagName != "feed" || root.text("title").isBlank()) throw IOException("Atom")
    val title = root.text("title")
    val entries = root.getElementsByTagName("entry")
    val rows = buildList {
        for (i in 0 until entries.length) {
            val node = entries.item(i) as Element
            val id = node.text("yt:videoId")
            val authorId = node.text("yt:channelId")
            val name = node.text("title")
            if (!videoId.matches(id) || name.isEmpty() || !channelId.matches(authorId)) continue
            if (ref.kind == Kind.CHANNEL && ref.id != authorId) continue
            val known = featured.firstOrNull { it.id == id }
            add(Film(id, name, node.text("name"), live = known?.live == true || id == "1NnJYU17ulc",
                length = known?.length ?: 0L, thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                channelId = authorId, info = node.text("media:description").take(5000),
                published = timestamp(node.text("published")),
                short = node.first("link")?.getAttribute("href")?.contains("/shorts/") == true))
        }
    }.distinctBy { it.id }
    val channel = ref.kind == Kind.CHANNEL
    val owner = Film(ref.id, title, root.text("name").ifEmpty { title }, kind = ref.kind,
        channelId = if (channel) ref.id else root.text("yt:channelId").takeIf(channelId::matches).orEmpty(),
        thumb = if (channel) "" else rows.firstOrNull()?.thumb.orEmpty())
    return Feed(owner, if (channel) rows.sortedByDescending { it.published } else rows)
}

internal fun parseEmbed(id: String, raw: String): Film? {
    val item = JSONObject(raw)
    val title = item.optString("title").takeIf { it.isNotBlank() } ?: return null
    val author = item.optString("author_name")
    val channel = resource(item.optString("author_url"))?.takeIf { it.kind == Kind.CHANNEL }
    // A name alone is not proof of authorship. Only associate a known, verified video ID.
    val known = featured.firstOrNull { it.id == id }
    return Film(id, title, author, live = known?.live == true || id == "1NnJYU17ulc",
        length = known?.length ?: 0L, channelId = channel?.id ?: known?.channelId.orEmpty(),
        thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg")
}

internal fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
