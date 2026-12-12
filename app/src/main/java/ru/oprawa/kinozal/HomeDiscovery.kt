package ru.oprawa.kinozal

import androidx.compose.runtime.*
import kotlinx.coroutines.*

internal fun withDiscovery(rows: List<Film>, suggestions: List<Film>): List<Film> {
    if(rows.isEmpty() || suggestions.isEmpty()) return rows
    val items = rows.toMutableList()
    for(kind in listOf(Kind.CHANNEL,Kind.PLAYLIST)) {
        if(items.any { it.kind == kind }) continue
        val extra = suggestions.firstOrNull { it.kind == kind } ?: continue
        items.add(minOf(if(kind == Kind.CHANNEL) 7 else 13,items.size),extra)
    }
    return items
}

// Keep YouTube's own discovery cards. If it only supplied videos, offer one of
// their channels and a real playlist from that channel, below the first screen.
@Composable
internal fun HomeDiscovery(h: HomeState) {
    val rows = h.homeRows()
    val anchor = rows.take(6).asSequence().filter { it.kind == Kind.VIDEO }.map { h.detailed(it) }
        .firstOrNull { it.author.isNotBlank() && Resource(Kind.CHANNEL,it.channelId).valid }
    val channel = anchor?.channel()
    val wantChannel = rows.none { it.kind == Kind.CHANNEL }
    val wantList = rows.none { it.kind == Kind.PLAYLIST }
    LaunchedEffect(h,channel?.id,channel?.thumb,wantChannel,wantList) {
        if(channel == null || (!wantChannel && !wantList)) {
            h.discovery = emptyList()
            return@LaunchedEffect
        }
        val prior = h.discovery
        if(prior.firstOrNull()?.id == channel.id && prior.any { it.kind == Kind.PLAYLIST }) {
            h.discovery = listOf(channel,prior.last())
            return@LaunchedEffect
        }
        h.discovery = listOf(channel)
        if(!wantList) return@LaunchedEffect
        delay(1200)
        try {
            val playlist = featuredPlaylist(channel.id) ?: return@LaunchedEffect
            ensureActive()
            h.discovery = listOf(channel,playlist)
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* Playlists are optional on a channel. */ }
    }
}
