package ru.oprawa.kinozal

internal class HomeShelf(val key: String, val title: String, val cards: List<Film>) {
    val channels get() = key == "channels"
}

internal data class HomePosition(val row: Int, val column: Int)

// Selection and pagination still refer to the same Film IDs as the rest of the
// catalogue. Row lengths, including the compact channel strip, are independent.
internal class HomeShelves(val rows: List<HomeShelf>) {
    val items = rows.flatMap { it.cards }
    private val starts = rows.runningFold(0) { start, row -> start + row.cards.size }

    fun position(index: Int): HomePosition {
        val at = index.coerceIn(0,items.lastIndex.coerceAtLeast(0))
        val row = (starts.indexOfFirst { it > at } - 1).coerceAtLeast(0)
        return HomePosition(row,at - starts[row])
    }

    fun index(at: HomePosition) = starts[at.row] + at.column

    // Share one cache budget between the next shelf and the active carousel.
    // Avoid enqueuing the strip already peeking into view below the channels.
    fun previews(focus: HomePosition?, limit: Int, memory: Map<String,Selection>): List<Film> {
        if(limit <= 0 || rows.isEmpty()) return emptyList()
        val active = focus?.let { rows.getOrNull(it.row) }
        val firstHidden = when {
            focus == null -> 1
            active?.channels == true || rows.getOrNull(focus.row+1)?.channels == true -> focus.row+3
            else -> focus.row+2
        }
        val below = rows.asSequence().drop(firstHidden).flatMap { row ->
            val saved = memory[row.key]
            val start = if(saved == null) 0 else
                (indexFor(row.cards,saved.id,saved.fallback)-1).coerceIn(0,(row.cards.size-3).coerceAtLeast(0))
            row.cards.asSequence().drop(start).take(3)
        }.take(limit).toList()
        if(focus == null || active == null || active.channels) return below
        val right = active.cards.asSequence().drop((focus.column-1).coerceAtLeast(0)+4)
        val reserve = minOf(below.size,(limit+1)/2)
        return (below.take(reserve) + right.take(limit-reserve) + below.drop(reserve)).take(limit)
    }

    fun move(at: HomePosition, key: Remote, memory: Map<String,Selection>): HomePosition? {
        val row = rows.getOrNull(at.row) ?: return null
        return when(key) {
            Remote.LEFT -> if(at.column == 0) null else at.copy(column = at.column-1)
            Remote.RIGHT -> at.copy(column = minOf(at.column+1,row.cards.lastIndex))
            Remote.UP, Remote.DOWN -> {
                val target = at.row + if(key == Remote.UP) -1 else 1
                if(target < 0) return null
                val next = rows.getOrNull(target) ?: return at
                val selected = memory[next.key]
                HomePosition(target,indexFor(next.cards,selected?.id,selected?.fallback ?: 0))
            }
            else -> at
        }
    }

    fun nearEnd(index: Int): Boolean {
        if(items.isEmpty()) return false
        val at = position(index)
        // Appending another page to the last row must eventually stop the loader.
        return at.row >= rows.lastIndex - 1 && index >= items.size - 10
    }
}

private val homeTopics = listOf(
    "Искусственный интеллект" to """ии|ai|нейросет\p{L}*|искусственн\p{L}* интеллект\p{L}*|нейронн\p{L}* сет\p{L}*|chatgpt|openai|llm|машинн\p{L}* обучени\p{L}*|artificial intelligence""",
    "История" to """истори[яию]|историческ\p{L}*|импери[яию]|древн\p{L}*|средневеков\p{L}*|археолог\p{L}*|history|ancient""",
    "Космос" to """космо\p{L}*|мкс|астроном\p{L}*|nasa|spacex|space|astronauts?|artemis|iss""",
    "Игры" to """игры|игра|геймплей|видеоигр\p{L}*|геймер\p{L}*|playstation|xbox|minecraft|gaming|stopgame""",
    "Кино и сериалы" to """фильм\p{L}*|сериал\p{L}*|кино|кинотеатр\p{L}*|трейлер\p{L}*|кинопоиск|netflix|movies?""",
    "Музыка" to """музык\p{L}*|песн[ияю]|концерт\p{L}*|клип|джаз|music|lofi|lo-fi|concert""",
    "Наука" to """наук[аиу]|научн\p{L}*|физик[аиу]|биологи[яию]|клетк\p{L}*|мозг\p{L}*|днк|эволюци\p{L}*|постнаука|science""",
    "Технологии" to """программи\p{L}*|технологи\p{L}*|гаджет\p{L}*|смартфон\p{L}*|android|iphone|python|developer\p{L}*|linux""",
    "Путешествия" to """путешеств\p{L}*|экспедиц\p{L}*|туризм|travel|путеводител\p{L}*""",
    "Спорт" to """футбол\p{L}*|хокке\p{L}*|спорт\p{L}*|баскетбол\p{L}*|теннис\p{L}*|ufc|nba|football""",
    "Кулинария" to """рецепт\p{L}*|готовим|приготовить|кулинари\p{L}*|cooking|recipe"""
).map { (title,words) -> title to Regex("""(?<![\p{L}\d])(?:$words)(?![\p{L}\d])""") }

private val genericHeadings = setOf("для вас","рекомендации","рекомендуем","главная","все","всё",
    "for you","recommended","recommended for you","home","all")
private val spaces = Regex("""\s+""")

private fun topicOf(video: Film): String? {
    if(video.live) return "В эфире"
    val title = video.title.take(220).lowercase()
    val author = video.author.take(80).lowercase()
    return homeTopics.firstOrNull { it.second.containsMatchIn(title) }?.first ?:
        homeTopics.firstOrNull { it.second.containsMatchIn(author) }?.first
}

// No synthetic search requests. Keep YouTube's named shelves. Where the source
// only has a flat list, group recurring subjects, then recurring authors.
internal fun homeShelves(input: List<Film>, headings: Map<String,String> = emptyMap()): HomeShelves {
    val cards = input.filterNot { it.short }.distinctBy { it.key }
    val videos = cards.filter { it.kind == Kind.VIDEO }
    val channels = linkedMapOf<String,Film>()
    for(item in cards.filter { it.kind == Kind.CHANNEL } + videos.mapNotNull { it.channel() }) {
        if(!Resource(Kind.CHANNEL,item.id).valid || item.title.isBlank()) continue
        val prior = channels[item.id]
        if(prior == null || prior.thumb.isBlank() && item.thumb.isNotBlank()) channels[item.id] = item
    }
    val playlists = cards.filter { it.kind == Kind.PLAYLIST }
    val topics = linkedMapOf<String,MutableList<Film>>()
    val loose = mutableListOf<Film>()
    for(video in videos) {
        val name = headings[video.key]?.replace(spaces," ")?.trim().orEmpty()
        if(name.isBlank() || name.lowercase() in genericHeadings) loose += video
        else topics.getOrPut(name) { mutableListOf() } += video
    }
    val assigned = hashSetOf<String>()
    val candidates = loose.drop(if(loose.size >= 8) 3 else 0)
    fun group(source: List<Film>, minimum: Int, title: (Film) -> String?) {
        for((name,batch) in source.groupBy(title)) {
            if(name.isNullOrBlank() || batch.size < minimum) continue
            topics.getOrPut(name) { mutableListOf() }.addAll(batch)
            batch.forEach { assigned += it.key }
        }
    }
    group(candidates, 2, ::topicOf)
    group(candidates.filterNot { it.key in assigned }, 3) { it.author.takeIf { name -> name.isNotBlank() } }
    val plain = loose.filterNot { it.key in assigned }
    val rows = mutableListOf<HomeShelf>()
    fun add(key: String, title: String, films: List<Film>) {
        if(films.isNotEmpty()) rows += HomeShelf(key,title,films)
    }
    add("picks","Для вас",plain.take(9))
    topics.forEach { (title,films) -> add("topic/$title", title, films) }
    add("playlists","Плейлисты",playlists)
    add("more","Ещё для вас",plain.drop(9))
    if(channels.isNotEmpty()) rows.add(minOf(1,rows.size),HomeShelf("channels","Каналы",channels.values.toList()))
    return HomeShelves(rows)
}
