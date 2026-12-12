package ru.oprawa.kinozal

private val topicWords = Regex("[\\p{L}\\p{N}]{4,}")
private val common = setOf("про", "этот", "когда", "есть", "почему", "который", "видео", "the", "that", "this", "from",
    "your", "what", "with", "have", "will", "2026", "2025", "часть", "выпуск", "shorts")
private fun topics(film: Film) = topicWords.findAll(film.title.lowercase().replace('ё','е'))
    .map { it.value }.filterNot { it in common || it.all(Char::isDigit) }.take(14).toSet()
internal data class Suggestion(val video: Film, val reason: String)
private data class Candidate(val film: Film, val match: Film?, val saved: Boolean, val seen: Boolean, val weight: Int) {
    val author = film.channelId.ifBlank { film.author }
}

// Calculate once per feed snapshot. The wall keeps this order while a viewer browses it.
internal fun recommendations(
    entries: List<Film>, history: List<Film>, saved: List<Film>, pinned: List<Film>, subs: List<Film>,
    excluded: Set<String>, hidden: Set<String>, hero: String?
): List<Suggestion> {
    val seen = history.map { it.key }.toSet()
    val pinIds = pinned.map { it.id }.toSet()
    val subIds = subs.map { it.id }.toSet()
    val savedKeys = saved.map { it.key }.toSet()
    val interests = (history.filter { it.youtube && !it.live && !it.short }.take(12) + saved.take(12))
        .distinctBy { it.key }.map { it to topics(it) }
    val authors = interests.map { it.first.channelId }.toSet() - ""
    val eligible = entries.distinctBy { it.key }.filter {
        it.youtube && !it.short && it.kind == Kind.VIDEO && it.key != hero && it.key !in hidden && it.channelId !in excluded
    }
    val pool = eligible.map { video ->
        val tokens = topics(video)
        val match = interests.firstOrNull { (prior, words) -> prior.key != video.key && words.any(tokens::contains) }?.first
        val score = (if(match != null) 4 else 0) + (if(video.channelId in authors) 2 else 0) +
            (if(video.channelId in subIds) 1 else 0)
        Candidate(video,match,video.key in savedKeys,video.key in seen,score)
    }.sortedWith(compareBy<Candidate> { it.seen }.thenByDescending { it.weight }.thenByDescending { it.film.published }).toMutableList()
    val out = ArrayList<Suggestion>()
    var last: String? = null
    fun choose(item: Candidate?, discovery: Boolean = false) {
        if(item==null) return
        pool.remove(item)
        last = item.author
        val f = item.film
        val why = when {
            item.seen -> "Вы уже смотрели это видео. Оно осталось в конце подборки."
            discovery -> "Другой автор и тема за пределами ваших недавних просмотров."
            item.match != null -> "Похожая тема в названии «" + item.match.title.take(85) + "»."
            item.saved -> "Видео из ваших сохранённых или отложенных."
            f.channelId in pinIds -> "Новая публикация закреплённого канала «" + f.author + "»."
            f.channelId in subIds -> "Вы подписаны на канал «" + f.author + "»."
            f.channelId in authors -> "В ваших просмотрах или закладках есть канал «" + f.author + "»."
            f.published > 0 -> "Недавняя публикация канала «" + f.author + "»."
            else -> "Из начальной подборки OprawaTube."
        }
        out.add(Suggestion(f,why))
    }
    fun freshPin() = pool.filter { !it.seen && it.film.channelId in pinIds }.maxByOrNull { it.film.published }
    fun backup() = pool.firstOrNull { !it.seen && it.author != last && it.film.channelId in subIds }
        ?: pool.firstOrNull { !it.seen && it.author != last } ?: pool.firstOrNull { !it.seen }
    val reserved = freshPin()
    val related = pool.firstOrNull { !it.seen && it.weight >= 2 && it != reserved }
    choose(related ?: pool.firstOrNull { !it.seen && it.film.channelId in subIds && it != reserved }
        ?: pool.firstOrNull { !it.seen && it != reserved } ?: backup())
    val explore = pool.firstOrNull { !it.seen && it.match == null && it.film.channelId !in authors &&
        it.author != last && it != reserved && !it.saved }
    choose(explore ?: pool.firstOrNull { !it.seen && it != reserved && it.author != last } ?: backup(),
        explore != null && interests.isNotEmpty())
    choose(freshPin() ?: backup())
    while (pool.isNotEmpty()) {
        val watched = pool.first().seen
        choose(pool.firstOrNull { it.seen == watched && it.author != last } ?: pool.first())
    }
    return out
}

internal fun mergeRecommendations(current: List<Suggestion>, update: List<Suggestion>, freeze: Boolean): List<Suggestion> {
    if (!freeze) return update
    val existing = current.mapTo(HashSet()) { it.video.key }
    return current + update.filter { it.video.key !in existing }
}
