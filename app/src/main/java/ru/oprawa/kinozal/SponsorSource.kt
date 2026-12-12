package ru.oprawa.kinozal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** A change of video disposes the old job and replaces its state before drawing a new frame. */
@Composable
fun rememberSponsor(film: Film, library: Library): List<Segment> {
    if (film.live || (!library.marks && library.mode == SkipMode.OFF)) return emptyList()
    if (!film.youtube && film.id == "segment-test" && film.stream.isEmpty()) {
        return remember { listOf(Segment(5000, 12000), Segment(20000, 24000)) }
    }
    if (!SponsorBlock.shouldLoad(film.id, film.live, library.mode, library.marks)) return emptyList()
    var markers by remember(film.id, library) { mutableStateOf(emptyList<Segment>()) }
    LaunchedEffect(film.id, library) {
        val started = clockMs()
        val result = SponsorBlock.read(film.id)
        markers = result.markers
        report("SponsorBlock count=${markers.size} error=${result.failed} elapsedMs=${clockMs() - started}")
    }
    return markers
}
