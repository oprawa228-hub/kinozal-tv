package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Public feeds are read by ID. They cover recent uploads, not all YouTube search results. */
object Catalog {
    val channels = listOf(
        channel("UCSPd93is2UQsd_jZ6yHBfqQ", "ПостНаука"),
        channel("UClI9aidW3X044NeB4QS-yxw", "Антон Птушкін"),
        channel("UCq7JZ8ATgQWeu6sDM1czjhg", "StopGame"),
        channel("UC2Ru64PHqW4FxoP0xhQRvJg", "ТОПЛЕС"),
        channel("UCLA_DiR1FfKNvjuUpBHmylQ", "NASA"),
        channel("UCSJ4gkVC6NrvII8umztf0Ow", "Lofi Girl"),
        channel("UCmeHX75iiqezgdKgYfrFKSA", "АНТРОПОГЕНЕЗ.РУ"),
        channel("UCoO28dF7ebUqqsdI4xtQ1uw", "Моя Планета"),
        channel("UCX6OQ3DkcsbYNE6H8uQQuVA", "MrBeast"),
        channel("UC_x5XG1OV2P6uZZ5FSM9Ttw", "Google for Developers"),
        channel("UCXIQo6IAxAcxMn40KwZj7aA", "Макашенец"),
        channel("UCbhMGG0ZievPtK8mzLH5jhQ", "Parfenon")
    )
    private val aliases = mapOf(
        "Антон Птушкін" to "Антон Птушкин Патагония путешествия",
        "StopGame" to "Стопгейм Стопгеймру игры StopGameRu",
        "ПостНаука" to "Пост Наука Postnauka",
        "NASA" to "НАСА МКС космос космическая станция",
        "Lofi Girl" to "Лофи гёрл музыка lo-fi",
        "MrBeast" to "Мистер Бист МистерБист МрБист",
        "Моя Планета" to "Природа животные",
        "ТОПЛЕС" to "Toples Ян",
        "Parfenon" to "Парфенон Парфёнов"
    )
    private val playlists = listOf(
        playlist("PLBCF2DAC6FFB574DE", "Google Search Stories", "Google Search Stories", "GvgqDSnpRQM"),
        playlist("PLsyeobzWxl7poL9JTVyndKe62ieoN-MZ3", "Python for Beginners (Full Course) | Programming Tutorial", "Telusko", "QXeEoD0pB3E"),
        playlist("PLhV3K_DS5YfIVrrFicxveMQlnmUq3xXbs", "Wikimania 2017", "Wikimedia Foundation", "xyBy7pIZS2M"),
        playlist("PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf", "Select Lectures", "Lex Fridman", "0VH1Lim8gL8")
    )

    private fun channel(id: String, title: String) = Film(id, title, title, kind = Kind.CHANNEL, channelId = id)
    private fun playlist(id: String, title: String, author: String, first: String) =
        Film(id, title, author, thumb = "https://i.ytimg.com/vi/$first/hqdefault.jpg", kind = Kind.PLAYLIST)

    private data class Cached(val saved: Long, val feed: Feed)
    private val cache = LinkedHashMap<Resource, Cached>(32, 0.75f, true)
    private val locks = Array(32) { Mutex() }

    // Only public feeds are cached. Never store a user's text or a personalized result list here.
    private suspend fun feed(ref: Resource): Feed {
        require(ref.kind != Kind.VIDEO && ref.valid)
        return locks[ref.hashCode().and(31)].withLock {
            val current = synchronized(cache) { cache[ref] }
            if (current != null && System.nanoTime() - current.saved < TimeUnit.MINUTES.toNanos(5)) {
                return@withLock current.feed
            }
            val result = loadFeed(ref)
            synchronized(cache) {
                cache[ref] = Cached(System.nanoTime(), result)
                if (cache.size > 32) cache.remove(cache.keys.first())
            }
            result
        }
    }

    internal suspend fun loadFeed(
        ref: Resource, atom: suspend (Resource) -> Feed = ::fetchFeed, alternate: suspend (Resource) -> Feed = ::tubeFeed
    ): Feed {
        require(ref.kind != Kind.VIDEO && ref.valid)
        val primary = attempt { atom(ref) }
        if (primary != null && primary.entries.isNotEmpty()) return primary
        return attempt { alternate(ref) } ?: primary ?: throw IOException("Не удалось загрузить ленту YouTube")
    }

    // Keep the same caller contract as home/search. Feed IDs are public and have no profile permissions.
    @Suppress("UNUSED_PARAMETER")
    internal suspend fun videos(item: Film, access: ProviderAccess = ProviderAccess()): List<Film> = withContext(Dispatchers.IO) {
        feed(Resource(item.kind, item.id)).entries
    }

    internal suspend fun home(authors: List<Film> = channels.take(4), access: ProviderAccess = ProviderAccess()): List<Film> = withContext(Dispatchers.IO) {
        val preferred = authors.filter { it.youtube && it.kind == Kind.CHANNEL && Resource(it.kind, it.id).valid }
        val byAuthor = (preferred + channels).distinctBy { it.id }.take(4).fetchAvailable { videos(it, access) }
        if (byAuthor.isEmpty()) throw IOException("Нет доступных лент")
        byAuthor.flatMap { rows ->
            rows.groupBy { it.short }.values.flatMap { group -> group.mapIndexed { i, film -> i to film } }
        }.sortedWith(compareBy<Pair<Int, Film>> { it.second.short }.thenBy { it.first }
            .thenByDescending { it.second.published }).map { it.second }.distinctBy { it.id }
    }

    private suspend fun resolve(ref: Resource): List<Film> {
        if (ref.kind != Kind.VIDEO) {
            val result = feed(ref)
            return listOf(result.owner) + result.entries
        }
        return listOfNotNull(attempt { fetchEmbed(ref.id) } ?: attempt { tubeVideo(ref.id) })
    }

    internal suspend fun directVideo(
        id: String, raw: String, notify: (String) -> Unit,
        metadata: suspend (String) -> Film = ::tubeVideo, embed: suspend (String) -> Film? = ::fetchEmbed
    ): Film? {
        require(Resource(Kind.VIDEO, id).valid)
        val link = '/' in raw
        val short = link && raw.substringBefore('?').contains("/shorts/")
        // Ordinary words can have eleven letters too. Never replace a text search with an
        // unverified card just because its length is compatible with a YouTube identifier.
        val looksLikeId = link || id.any { it == '-' || it == '_' } ||
            (id.any(Char::isDigit) && id.any(Char::isLetter)) || id.drop(1).any(Char::isUpperCase) && id.any(Char::isLowerCase)
        if (!looksLikeId && id.last() !in "AEIMQUYcgkosw048") return null
        val row = attempt { metadata(id) } ?: attempt { embed(id) } ?: featured.firstOrNull { it.id == id }
        if (row != null) return if (short && !row.short) row.copy(short = true) else row
        if (!looksLikeId) return null
        notify("Не удалось получить название. Можно открыть видео по ID")
        return Film(id, "YouTube · $id", "", thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg", short = short)
    }

    internal suspend fun searchGroups(
        rows: List<Film>, moreLists: suspend () -> List<Film>
    ): List<Film> {
        if (rows.isEmpty()) return emptyList()
        // The mixed results page often omits individual channel cards. The verified uploader
        // link on a video is sufficient to open its channel without another search request.
        val authors = rows.filter { it.kind == Kind.VIDEO && it.author.isNotBlank() &&
            Resource(Kind.CHANNEL, it.channelId).valid }.map { channel(it.channelId, it.author) }
        val collections = if (rows.any { it.kind == Kind.PLAYLIST }) emptyList()
            else withTimeoutOrNull(3000L) { attempt(moreLists) }.orEmpty().filter { it.kind == Kind.PLAYLIST }
        return (rows + authors + collections).distinctBy { it.key }.sortedBy { it.kind }
    }

    internal suspend fun search(
        query: String, channelsOnly: Boolean = false, confirmed: Boolean = true,
        access: ProviderAccess = ProviderAccess(), notify: (String) -> Unit = {}
    ): List<Film> = withContext(Dispatchers.IO) {
        val raw = query.trim()
        if (raw.isEmpty()) return@withContext emptyList()
        val direct = resource(raw)
        if (confirmed && direct != null && (!channelsOnly || direct.kind == Kind.CHANNEL)) {
            if (direct.kind == Kind.VIDEO) {
                val row = directVideo(direct.id, raw, notify)
                if (row != null) return@withContext listOf(row)
            } else {
                val rows = resolve(direct)
                return@withContext if (channelsOnly) rows.take(1) else rows
            }
        }
        val handle = channelHandle(raw)
        if (raw.contains("://") && handle == null) return@withContext emptyList()
        if (confirmed && handle != null) {
            val owner = attempt { tubeChannel(handle) }
            if (owner != null) return@withContext channelResult(owner, channelsOnly, notify) { videos(owner) }
        }
        val term = canonical(handle ?: raw)
        if (term.isEmpty()) return@withContext emptyList()
        if (confirmed) {
            val publicRows = publicOrLimited(notify) { publicSearch(handle ?: raw, channelsOnly) }
            if (publicRows != null) {
                return@withContext if (channelsOnly) publicRows
                    else searchGroups(publicRows) { tubePlaylists(handle ?: raw) }
            }
        }
        val directory = ChannelDirectory.ranked(term)
        val owners = (matchingChannels(term) + directory.map { it.film() }).distinctBy { it.id }
            .sortedByDescending { canonical(it.title).startsWith(term) }
        val lists = if (channelsOnly) emptyList() else playlists.filter { matches(term, it.title + " " + it.author) }
        val highlights = if (channelsOnly) emptyList() else featured.filter {
            matches(term, it.title + " " + it.author) || owners.any { owner -> owner.title == it.author }
        }.map { film -> channels.find { it.title == film.author }?.let { film.copy(channelId = it.id) } ?: film }
        // While typing, show the on-device index immediately. No typed query or speculative feed request leaves the TV.
        if (!confirmed) return@withContext highlights + owners + lists
        val needsWiki = access.wiki && term.length >= 3 && owners.none { canonical(it.title) == term }
        val extras = async {
            if (!needsWiki) emptyList() else attempt {
                wikidata(handle ?: raw, channelsOnly, ProviderAccess(wiki = access.wiki)).fetchAvailable { resolve(it) }.flatten()
            }
        }
        val first = term.substringBefore(' ')
        val combined = if (first.length >= 3 && first != term && owners.isEmpty() && lists.isEmpty())
            (matchingChannels(first) + ChannelDirectory.ranked(first).map { it.film() }).distinctBy { it.id }.take(3)
            else emptyList()
        val sources = when {
            owners.isNotEmpty() || lists.isNotEmpty() -> owners.take(3) + lists.take(1)
            channelsOnly -> emptyList()
            else -> combined.ifEmpty { channels.take(4) }
        }
        val lookedUp = sources.fetchAvailable { feed(Resource(it.kind, it.id)) }
        val channelRows = lookedUp.map { it.owner }.filter { it.kind == Kind.CHANNEL && owners.isNotEmpty() }
        val feedVideos = if (channelsOnly) emptyList() else lookedUp.flatMap { it.entries }.filter { film ->
            owners.isNotEmpty() || lists.isNotEmpty() || matches(term, film.title + " " + film.author) ||
                (combined.isNotEmpty() && matches(term.substringAfter(' '), film.title))
        }.sortedWith(compareBy<Film> { it.short }.thenByDescending { it.published })
        val external = extras.await()
        val local = (highlights + feedVideos + channelRows + owners + lists).distinctBy { it.key }
        val all = (local + external.orEmpty()).distinctBy { it.key }
        if (all.isEmpty() && (external == null || sources.isNotEmpty() && lookedUp.isEmpty())) {
            throw IOException("Не удалось загрузить каталог")
        }
        if (channelsOnly) all.filter { it.kind == Kind.CHANNEL }
            .sortedByDescending { canonical(it.title).startsWith(term) } else all
    }

    internal fun matchingChannels(input: String): List<Film> {
        val term = canonical(input)
        if (term.isEmpty()) return emptyList()
        return channels.filter { matches(term, it.title + " " + aliases[it.title].orEmpty()) }
            .sortedByDescending { canonical(it.title).startsWith(term) }
    }

    private fun canonical(input: String) = input.trim().removePrefix("@").lowercase()
        .replace('ё', 'е').replace('і', 'и').replace(Regex("\\s+"), " ")
    private fun matches(term: String, text: String): Boolean {
        val source = canonical(text)
        return if (' ' in term) term.split(' ').all { it in source } else term in source || term in source.replace(" ", "")
    }

    internal suspend fun channelResult(
        owner: Film, channelsOnly: Boolean, notify: (String) -> Unit, load: suspend () -> List<Film>
    ): List<Film> {
        if (channelsOnly) return listOf(owner)
        val posts = attempt(load)
        if (posts == null) notify("Канал найден. Публикации пока недоступны")
        return listOf(owner) + posts.orEmpty()
    }

    private suspend fun <T> attempt(action: suspend () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    private suspend fun <T, R : Any> List<T>.fetchAvailable(action: suspend (T) -> R): List<R> =
        coroutineScope { map { item -> async { attempt { action(item) } } }.awaitAll().filterNotNull() }
}
