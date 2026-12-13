package ru.oprawa.kinozal

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import ru.oprawa.kinozal.NativeAction.*

private val liveDate = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.forLanguageTag("ru"))
internal fun broadcastDate(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    liveDate.format(Instant.ofEpochMilli(at).atZone(zone))

internal fun broadcastBadge(film: Film): String? = when {
    film.scheduledAt > 0 -> broadcastDate(film.scheduledAt)
    film.live -> "В эфире"
    film.replay -> if (film.length > 0) "Запись · " + stamp(film.length) else "Запись эфира"
    else -> null
}

internal fun recheckBroadcast(at: Long, now: Long): Long {
    val remaining = at - now
    return if (remaining <= 0) 30_000L else remaining.coerceIn(5_000L,120_000L)
}

internal fun broadcastStart(at: Long, now: Long): String {
    if (at <= 0 || at <= now) return "Ждём начала трансляции"
    val remaining = at - now
    return if (remaining > 3_600_000) "Начало · " + broadcastDate(at)
    else "До начала · " + stamp(remaining + 999)
}

internal fun broadcastActions(
    chat: Boolean, quality: Boolean, delayed: Boolean, captions: Boolean = false, audio: Boolean = false
) = buildList {
    add(NIGHT)
    if (chat) add(DIM)
    if (delayed) add(EDGE)
    if (chat) add(CHAT)
    add(PLAY)
    if (quality) add(QUALITY)
    if (captions) add(CAPTIONS)
    if (audio) add(AUDIO)
}

// The HLS window slides during selection. Keep the requested distance from its
// playable default position, never a stale timestamp or the end of the playlist.
internal class LiveCursor {
    var behind = 0L
        private set

    fun start(edge: Long, position: Long) {
        behind = behindBroadcast(edge,position)
    }

    fun move(edge: Long, direction: Int, heldMs: Long): Boolean {
        val old = behind
        behind = seekCursor(old,edge,-direction,heldMs)
        return old != behind
    }

    fun target(edge: Long) = (edge - behind.coerceAtMost(edge)).coerceAtLeast(0)
}

internal fun broadcastEdge(seekable: Boolean, defaultMs: Long, duration: Long): Long =
    if (!seekable || defaultMs <= 0 || duration <= 0) 0 else minOf(defaultMs,duration)

internal fun liveGesture(button: PlayerButton, panel: NativePanel, edge: Long, heldMs: Long) =
    if (button.chapter || edge <= 0) PlayerGesture.PASS
    else playerGesture(button,panel,short = false,live = false,heldMs = heldMs)
