package ru.oprawa.kinozal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

internal data class SponsorStatus(val markers: List<Segment> = emptyList(), val label: String = "")

internal fun sponsorLabel(mode: SkipMode, marks: Boolean, response: Lookup?): String {
    val prefix = "SponsorBlock · "
    if (mode == SkipMode.OFF && !marks) return prefix + "Выкл."
    if (response == null) return prefix + "Поиск меток…"
    if (response.failed) return prefix + "Нет связи"
    if (response.markers.isEmpty()) return prefix + "Нет меток"
    val count = response.markers.size
    val unit = when {
        count % 100 in 11..14 -> "меток"
        count % 10 == 1 -> "метка"
        count % 10 in 2..4 -> "метки"
        else -> "меток"
    }
    val action = when (mode) {
        SkipMode.AUTO -> "Авто"
        SkipMode.ASK -> "Спрашивать"
        SkipMode.OFF -> "Только метки"
    }
    return prefix + "$count $unit · $action"
}

@Composable
internal fun rememberSponsorStatus(film: Film, library: Library): SponsorStatus {
    if (film.live) return SponsorStatus()
    val marks = library.marks
    val mode = library.mode
    if (mode == SkipMode.OFF && !marks) return SponsorStatus(label = sponsorLabel(mode, marks, null))
    if (!film.youtube && film.id == "segment-test" && film.stream.isEmpty()) {
        return remember { SponsorStatus(listOf(Segment(5000, 12000), Segment(20000, 24000))) }
    }
    if (!film.youtube || !SponsorBlock.shouldLoad(film.id, false, mode, marks)) return SponsorStatus()
    var response by remember(film.id, library) { mutableStateOf<Lookup?>(null) }
    LaunchedEffect(film.id, library) {
        val started = clockMs()
        val result = SponsorBlock.read(film.id)
        response = result
        report("SponsorBlock count=${result.markers.size} error=${result.failed} elapsedMs=${clockMs() - started}")
    }
    return SponsorStatus(response?.markers.orEmpty(), sponsorLabel(mode, marks, response))
}
