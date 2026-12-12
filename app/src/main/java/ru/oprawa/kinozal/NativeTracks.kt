@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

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
    val speed: Float = 1f,
    val detail: String = "",
    val compact: String = label
) {
    val description get() = listOf(label,detail).filter(String::isNotBlank).joinToString(" · ")
}

internal fun speedLabel(speed: Float) = speed.toString().removeSuffix(".0").replace('.', ',') + "×"

internal data class NativeLanguageTrack(
    val tag: String? = null,
    val label: String? = null,
    val channels: Int = 0,
    val roles: Int = 0,
    val flags: Int = 0,
    val selected: Boolean = false,
    val bitrate: Int = 0,
    val override: TrackSelectionOverride? = null
)

private val russian = Locale.forLanguageTag("ru")
private val languageTag = Regex("[a-zA-Z]{2}(?:[-_][a-zA-Z0-9]{2,8})*")
private val trackSuffix = Regex("(?i)[-_](orig|drc|asr)$")
private val codecLabel = Regex(
    """(?i)\b(?:audio|track|subtitles?|default|mp4a(?:\.\d+)*|aac(?:-lc)?|ac-?3|e-?ac-?3|opus|webvtt|vtt|stereo|mono|\d+(?:\.\d+)?\s*(?:kbit/s|kbps|k|hz)?)\b"""
)
private val delimiters = " \t\n-–—_.,:/()[]·".toCharArray()

private fun NativeLanguageTrack.option(audio: Boolean): NativeOption {
    val raw = label.orEmpty().trim().take(100).takeUnless { "://" in it }.orEmpty()
    val code = tag?.trim()?.substringBefore('.')?.takeUnless { it.isBlank() || it.equals("und",true) }
        ?: raw.takeIf(languageTag::matches)
    val suffix = code?.let { trackSuffix.find(it)?.groupValues?.get(1)?.lowercase() }
    val locale = code?.replace(trackSuffix,"")?.replace('_','-')?.let(Locale::forLanguageTag)
    val language = locale?.getDisplayLanguage(russian).orEmpty().takeUnless {
        it.isBlank() || it == locale?.language || it == "und"
    }?.replaceFirstChar { it.uppercaseChar() }
    val detail = linkedSetOf<String>()
    var title = language
    if (language != null && locale != null) {
        if (locale.script.isNotBlank()) detail.add(locale.getDisplayScript(russian))
        if (locale.country.isNotBlank()) detail.add(locale.getDisplayCountry(russian))
    }

    // HLS usually repeats the BCP 47 name in English or in the language itself.
    // Keep distinct named voiceovers, but discard codec/bitrate renditions.
    var extra = raw
    if (locale != null && language != null) {
        val aliases = listOf(russian,Locale.ENGLISH,locale).flatMap {
            listOf(locale.getDisplayName(it),locale.getDisplayLanguage(it))
        } + listOf(locale.toLanguageTag(),locale.language)
        val prefix = aliases.filter { it.isNotBlank() && raw.startsWith(it,true) &&
            (it.length == raw.length || raw[it.length] in delimiters) }.maxByOrNull { it.length }
        if (prefix != null) extra = raw.drop(prefix.length).trim(*delimiters)
    }

    fun role(flag: Int) = roles and flag != 0
    val hint = extra.lowercase()
    val variant = when {
        audio && (role(C.ROLE_FLAG_DESCRIBES_VIDEO) || "audio description" in hint || "descriptive" in hint) -> "Тифлокомментарий"
        audio && (role(C.ROLE_FLAG_COMMENTARY) || "commentary" in hint) -> "Комментарий"
        audio && ("auto-dub" in hint || "auto dub" in hint) -> "Автодубляж"
        audio && (role(C.ROLE_FLAG_DUB) || "dubbed" in hint) -> "Дубляж"
        !audio && (flags and C.SELECTION_FLAG_FORCED != 0 || "forced" in hint) -> "Принудительные"
        !audio && ("auto-generated" in hint || "auto generated" in hint || hint == "asr" || suffix == "asr") -> "Автоматические"
        !audio && (role(C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND) || hint in setOf("cc","sdh")) -> "Для слабослышащих"
        "original" in hint || "оригинал" in hint || suffix == "orig" || hint == "orig" -> "Оригинал"
        else -> null
    }
    if (variant != null) detail += variant
    if (audio && (role(C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY) || "drc" in hint || suffix == "drc"))
        detail += if ("drc" in hint || suffix == "drc") "Ровная громкость" else "Чёткая речь"
    val custom = extra.replace('_',' ').replace(codecLabel,"").trim(*delimiters)
    if ((variant == null || role(C.ROLE_FLAG_DUB) && "dub" !in hint) &&
        "drc" !in hint && custom.isNotBlank() && !custom.equals("und",true) && !custom.equals(title,true)) {
        if (title == null) title = custom else detail += custom
    }
    if (audio) when (channels) {
        1 -> detail += "Моно"
        2 -> detail += "Стерео"
        6 -> detail += "5.1"
        8 -> detail += "7.1"
    }
    val main = title ?: detail.firstOrNull()?.also { detail.remove(it) }
        ?: if (audio) "Аудиодорожка" else "Субтитры"
    return NativeOption(main,selected,override,detail = detail.filter(String::isNotBlank).joinToString(" · "),
        compact = if (title == null && variant == null && channels <= 0) "Вкл." else main)
}

internal fun languageOptions(action: NativeAction, tracks: List<NativeLanguageTrack>): List<NativeOption> {
    val audio = action == NativeAction.AUDIO
    val rows = tracks.map { it.option(audio) to it }
        .groupBy { it.first.description.lowercase() }
        .values.map { group ->
            group.maxWith(compareBy<Pair<NativeOption, NativeLanguageTrack>> { it.second.selected }
                .thenBy { it.second.flags and C.SELECTION_FLAG_DEFAULT != 0 }
                .thenBy { it.second.bitrate }).first
        }
    // Keep major choices within one press of each other even for multilingual releases.
    val ordered = if (rows.size <= 5) rows else rows.sortedBy {
        when (it.label) { "Русский" -> 0; "Английский" -> 1; else -> 2 }
    }
    if (audio) return if (rows.size > 1) ordered else emptyList()
    if (rows.isEmpty()) return emptyList()
    return listOf(NativeOption("Выкл.",rows.none { it.active })) + ordered
}

internal fun nativeOptions(
    action: NativeAction, tracks: Tracks, preferred: TrackSelectionOverride?, speed: Float
): List<NativeOption> {
    if (action == NativeAction.SPEED) return listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        .map { NativeOption(speedLabel(it), it == speed, speed = it) }
    val choices = ArrayList<NativeOption>()
    val languages = ArrayList<NativeLanguageTrack>()
    for (group in tracks.groups) {
        if (group.type != action.type) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            val override = TrackSelectionOverride(group.mediaTrackGroup, i)
            if (action == NativeAction.QUALITY) {
                if (format.height > 0) choices += NativeOption("${format.height}p",override == preferred,override)
            } else {
                languages += NativeLanguageTrack(format.language, format.label, format.channelCount,
                    format.roleFlags, format.selectionFlags, group.isTrackSelected(i), format.averageBitrate, override)
            }
        }
    }
    return when (action) {
        NativeAction.QUALITY -> {
            val heights = choices.sortedByDescending { it.active }.distinctBy { it.label }
                .sortedByDescending { it.label.removeSuffix("p").toInt() }
            if (heights.size < 2) emptyList() else
                listOf(NativeOption("Авто", heights.none { it.active })) + heights
        }
        NativeAction.CAPTIONS, NativeAction.AUDIO -> languageOptions(action,languages)
        else -> emptyList()
    }
}
