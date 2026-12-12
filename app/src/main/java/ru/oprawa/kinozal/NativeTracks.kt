package ru.oprawa.kinozal

import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import java.util.Locale

internal enum class NativeAction(val title: String, val type: Int = C.TRACK_TYPE_UNKNOWN) {
    SAVE("Сохранить"), DETAILS("Описание"), COMMENTS("Комментарии"), DIM("Затемнение"), EDGE("К эфиру"), PLAY("Воспроизведение"),
    QUALITY("Качество", C.TRACK_TYPE_VIDEO), SPEED("Скорость"),
    CAPTIONS("Субтитры", C.TRACK_TYPE_TEXT), AUDIO("Звук", C.TRACK_TYPE_AUDIO)
}

internal data class NativeOption(
    val label: String,
    val active: Boolean,
    val override: TrackSelectionOverride? = null,
    val speed: Float = 1f
)

internal fun speedLabel(speed: Float) = speed.toString().removeSuffix(".0").replace('.', ',') + "×"

internal fun nativeOptions(
    action: NativeAction, tracks: Tracks, preferred: TrackSelectionOverride?, speed: Float
): List<NativeOption> {
    if (action == NativeAction.SPEED) return listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        .map { NativeOption(speedLabel(it), it == speed, speed = it) }
    val choices = ArrayList<NativeOption>()
    for (group in tracks.groups) {
        if (group.type != action.type) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            val label = when {
                action == NativeAction.QUALITY -> {
                    if (format.height <= 0) continue
                    "${format.height}p"
                }
                !format.label.isNullOrBlank() -> format.label.orEmpty()
                format.language != null && format.language != "und" ->
                    Locale.forLanguageTag(format.language.orEmpty()).getDisplayLanguage(Locale.forLanguageTag("ru"))
                else -> "${action.title} ${choices.size + 1}"
            }
            val override = TrackSelectionOverride(group.mediaTrackGroup, i)
            choices += NativeOption(label, if (action == NativeAction.QUALITY) override == preferred
                else group.isTrackSelected(i), override)
        }
    }
    return when (action) {
        NativeAction.QUALITY -> {
            val heights = choices.sortedByDescending { it.active }.distinctBy { it.label }
                .sortedByDescending { it.label.removeSuffix("p").toInt() }
            if (heights.size < 2) emptyList() else
                listOf(NativeOption("Авто", heights.none { it.active })) + heights
        }
        NativeAction.CAPTIONS -> if (choices.isEmpty()) emptyList() else
            listOf(NativeOption("Выкл.", choices.none { it.active })) + choices
        NativeAction.AUDIO -> if (choices.size > 1) choices else emptyList()
        else -> emptyList()
    }
}
