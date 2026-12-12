package ru.oprawa.kinozal

import android.content.res.Resources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URLDecoder

private val spaces = Regex("\\s+")
internal fun canonicalSearch(text: String) = text.trim().removePrefix("@").lowercase()
    .replace('ё','е').replace('і','и').replace(spaces, " ")

internal fun channelHandle(raw: String): String? {
    val value = if (raw.startsWith('@')) raw else {
        if ('/' !in raw) return null
        val link = runCatching { URI(if ("://" in raw) raw else "https://$raw") }.getOrNull() ?: return null
        if (link.scheme !in listOf("https", "http") || link.userInfo != null ||
            link.host?.lowercase()?.removePrefix("www.") !in setOf("youtube.com","m.youtube.com","music.youtube.com")) return null
        val first = link.rawPath?.trimStart('/')?.substringBefore('/') ?: return null
        runCatching { URLDecoder.decode(first, "UTF-8") }.getOrNull() ?: return null
    }
    return value.takeIf { it.matches(Regex("@[\\p{L}\\p{N}_.-]{1,60}")) }
}

internal data class ChannelRecord(val id: String, val title: String, val keys: List<String>) {
    fun rank(query: String): Int = keys.minOf { key ->
        when {
            key == query -> 0
            key.startsWith(query) -> 1
            key.contains(" $query") -> 2
            query.length > 1 && key.contains(query) -> 3
            else -> 4
        }
    }
    fun film() = Film(id, title, title, kind = Kind.CHANNEL, channelId = id)
}

// Local CC0 names and IDs from Wikidata. Only the best matches are resolved with public feeds.
// The generator, queries, date and source attribution are in evidence/second/search.
internal object ChannelDirectory {
    private val lock = Mutex()
    @Volatile private var entries: List<ChannelRecord>? = null
    private val aliases = mapOf(
        "UCf31Gf5nCU8J6eUlr7QSU0w" to "мармок",
        "UCt7sv-NKh44rHAEb-qCCxvA" to "вилсаком",
        "UC6cqazSR6CnVMClY0bJI0Lg" to "бэдкомедиан",
        "UCdKuE7a2QZeHPhDntXVZ91w" to "kuplinovplay",
        "UCXuqSBlHAE6Xw-yeJA0Tunw" to "linustechtips",
        "UCU_yU4xGT9hrVFo6euH8LLw" to "сливки шоу"
    )

    suspend fun prepare(resources: Resources) {
        if (entries != null) return
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (entries == null) entries = resources.openRawResource(R.raw.catalog_channels)
                    .bufferedReader().useLines(::read)
            }
        }
    }

    fun read(lines: Sequence<String>): List<ChannelRecord> = lines.mapNotNull { row ->
        val columns = row.split('\t')
        val id = columns.first()
        if (!Resource(Kind.CHANNEL, id).valid) return@mapNotNull null
        val names = columns.drop(1).filter { it.isNotBlank() }
        val title = names.firstOrNull() ?: return@mapNotNull null
        val keys = (names + listOfNotNull(aliases[id])).map(::canonicalSearch)
        ChannelRecord(id, title, (keys + keys.map { it.replace(" ", "") }).distinct())
    }.distinctBy { it.id }.toList()

    fun ranked(term: String, source: List<ChannelRecord> = entries.orEmpty()): List<ChannelRecord> {
        if (term.isBlank()) return emptyList()
        return source.mapNotNull { row ->
            val rank = row.rank(term)
            if (rank == 4) null else rank to row
        }.sortedBy { it.first }.map { it.second }.distinctBy { it.title }.take(18)
    }
}
