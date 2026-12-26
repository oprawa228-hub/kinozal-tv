package ru.oprawa.kinozal

internal const val SHORT_SOURCE_TTL = 60_000L
private const val DISPLAYED_LIMIT = 4 * 60_000L
private val expiry = Regex("(?:/expire/|[?&]expire=)([0-9]{9,11})(?:[/&#?]|$)")

// A speculative request gets at most one minute. After an actual frame a
// signed HLS source can cover a full Short and a quick return. Stay clear
// of the declared expiry and keep the original limit on unknown links.
internal fun displayedLifetime(hls: String?, wallMs: Long): Long {
    val seconds = hls?.let { expiry.find(it) }?.groupValues?.get(1)?.toLongOrNull() ?: return SHORT_SOURCE_TTL
    return (seconds * 1000L - wallMs - 30_000L).coerceIn(0L,DISPLAYED_LIMIT)
}

internal class ShortVisit(val key: ShortSourceKey, val source: TubePlayback, val born: Long,
                          wallMs: Long = System.currentTimeMillis()) {
    val lifetime = displayedLifetime(source.transport.hls,wallMs)
    fun matches(request: ShortSourceKey, now: Long) = request == key &&
        now - born in 0 until lifetime && source.film.id == key.id && source.film.short &&
        !source.film.live && source.film.scheduledAt == 0L
}

// No persistence. Keep only the two most recently displayed clips, within
// the current deck and account. A hit never extends a signed link's lifetime.
internal class ShortVisits {
    private val seen = ArrayDeque<ShortVisit>(2)
    private var candidate: ShortVisit? = null

    fun resolved(request: ShortSourceKey, source: TubePlayback, born: Long) {
        val known = seen.firstOrNull { it.source === source && it.key == request }
        candidate = known ?: ShortVisit(request,source,born)
    }

    fun displayed(source: TubePlayback, now: Long) {
        val visit = candidate?.takeIf { it.source === source && it.matches(it.key,now) } ?: return
        seen.removeAll { it.key.id == visit.key.id || !it.matches(it.key,now) }
        seen.addFirst(visit)
        if (seen.size > 2) seen.removeLast()
    }

    fun find(request: ShortSourceKey, now: Long): ShortVisit? {
        seen.removeAll { !it.matches(it.key,now) }
        return seen.firstOrNull { it.matches(request,now) }
    }

    fun forget(id: String) {
        if (candidate?.key?.id == id) candidate = null
        seen.removeAll { it.key.id == id }
    }

    fun clear() {
        candidate = null
        seen.clear()
    }
}
